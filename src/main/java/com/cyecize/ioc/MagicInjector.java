package com.cyecize.ioc;

import com.cyecize.ioc.annotations.Nullable;
import com.cyecize.ioc.annotations.Qualifier;
import com.cyecize.ioc.annotations.StartUp;
import com.cyecize.ioc.config.MagicConfiguration;
import com.cyecize.ioc.enums.DirectoryType;
import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.exceptions.ServiceInstantiationException;
import com.cyecize.ioc.handlers.MagicPlugin;
import com.cyecize.ioc.models.Directory;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.services.ClassLocator;
import com.cyecize.ioc.services.ClassLocatorForDirectory;
import com.cyecize.ioc.services.ClassLocatorForJarFile;
import com.cyecize.ioc.services.DependencyContainer;
import com.cyecize.ioc.services.DependencyContainerCached;
import com.cyecize.ioc.services.DependencyResolveServiceImpl;
import com.cyecize.ioc.services.DirectoryResolver;
import com.cyecize.ioc.services.DirectoryResolverImpl;
import com.cyecize.ioc.services.ServicesInstantiationService;
import com.cyecize.ioc.services.ServicesInstantiationServiceImpl;
import com.cyecize.ioc.services.ServicesScanningService;
import com.cyecize.ioc.services.ServicesScanningServiceImpl;
import com.cyecize.ioc.utils.AliasFinder;
import com.cyecize.ioc.utils.AnnotationUtils;
import com.cyecize.ioc.utils.CollectionUtils;
import com.cyecize.ioc.utils.GenericsUtils;

import java.io.File;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Application starting point for Magic IoC Container.
 */
public class MagicInjector {

    public static DependencyContainer run(Class<?> startupClass) {
        return run(startupClass, new MagicConfiguration());
    }

    public static DependencyContainer run(Class<?> startupClass, MagicConfiguration configuration) {
        final DependencyContainer dependencyContainer = run(new File[]{
                new File(new DirectoryResolverImpl().resolveDirectory(startupClass).getDirectory()),
        }, configuration);

        runStartUpMethod(startupClass, dependencyContainer);

        return dependencyContainer;
    }

    public static DependencyContainer run(File[] startupDirectories, MagicConfiguration configuration) {
        // Load ServiceLoader MagicPlugins if enabled
        if (configuration.scanning().isServiceLoaderPluginsEnabled()) {
            final ServiceLoader<MagicPlugin> plugins = ServiceLoader.load(
                    MagicPlugin.class,
                    configuration.scanning().getClassLoader()
            );
            for (MagicPlugin plugin : plugins) {
                plugin.configure(configuration);
            }
        }

        // Late-bound DependencyContainer proxy so any @Service or @Bean can inject DependencyContainer directly
        final AtomicReference<DependencyContainer> containerRef = new AtomicReference<>();
        final DependencyContainer containerProxy = createContainerSelfProxy(containerRef);
        final ServiceDetails selfDetails = new ServiceDetails(
                DependencyContainer.class, null, null, null, null, null, ScopeType.SINGLETON, new Field[0]
        );
        selfDetails.setInstance(containerProxy);

        final Set<File> allDirectories = new LinkedHashSet<>(Arrays.asList(startupDirectories));
        allDirectories.addAll(configuration.scanning().getAdditionalScanDirectories());

        final ServicesScanningService scanningService = new ServicesScanningServiceImpl(
                configuration.scanning(), configuration
        );
        final ServicesInstantiationService instantiationService = new ServicesInstantiationServiceImpl(
                new DependencyResolveServiceImpl(configuration.instantiations(), selfDetails),
                configuration.instantiations().getServicePostProcessors()
        );

        final Set<Class<?>> locatedClasses = new HashSet<>();
        final List<ServiceDetails> serviceDetails = new ArrayList<>();
        final Runnable runnable = () -> AliasFinder.withAliases(
                configuration.scanning().getAnnotationAliases(),
                () -> {
                    locatedClasses.addAll(locateClasses(allDirectories.toArray(new File[0])));
                    final Set<ServiceDetails> mappedServices = new LinkedHashSet<>(scanningService.mapServices(locatedClasses));
                    serviceDetails.addAll(instantiationService.instantiateServicesAndBeans(mappedServices));
                    return null;
                }
        );

        if (configuration.general().isRunInNewThread()) {
            final AtomicReference<Throwable> failure = new AtomicReference<>();
            final Thread runner = new Thread(() -> {
                try {
                    runnable.run();
                } catch (Throwable t) {
                    failure.set(t);
                }
            });

            runner.setContextClassLoader(configuration.scanning().getClassLoader());
            runner.start();
            try {
                runner.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }

            if (failure.get() != null) {
                final Throwable t = failure.get();
                if (t instanceof RuntimeException re) {
                    throw re;
                }
                if (t instanceof Error err) {
                    throw err;
                }
                throw new RuntimeException(t);
            }
        } else {
            final ClassLoader oldCl = Thread.currentThread().getContextClassLoader();
            try {
                Thread.currentThread().setContextClassLoader(configuration.scanning().getClassLoader());
                runnable.run();
            } finally {
                Thread.currentThread().setContextClassLoader(oldCl);
            }
        }

        final DependencyContainer container = new DependencyContainerCached(locatedClasses, serviceDetails);
        containerRef.set(container);
        return container;
    }

    private static DependencyContainer createContainerSelfProxy(AtomicReference<DependencyContainer> ref) {
        return (DependencyContainer) Proxy.newProxyInstance(
                DependencyContainer.class.getClassLoader(),
                new Class<?>[]{DependencyContainer.class},
                (proxy, method, args) -> {
                    final DependencyContainer delegate = ref.get();
                    if (delegate == null) {
                        throw new IllegalStateException("DependencyContainer is not initialized yet.");
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getTargetException();
                    }
                }
        );
    }

    private static Set<Class<?>> locateClasses(File[] startupDirectories) {
        final Set<Class<?>> locatedClasses = new HashSet<>();
        final DirectoryResolver directoryResolver = new DirectoryResolverImpl();

        for (File startupDirectory : startupDirectories) {
            final Directory directory = directoryResolver.resolveDirectory(startupDirectory);

            ClassLocator classLocator = new ClassLocatorForDirectory();
            if (directory.getDirectoryType() == DirectoryType.JAR_FILE) {
                classLocator = new ClassLocatorForJarFile();
            }

            locatedClasses.addAll(classLocator.locateClasses(directory.getDirectory()));
        }

        return locatedClasses;
    }

    private static void runStartUpMethod(Class<?> startupClass, DependencyContainer dependencyContainer) {
        final ServiceDetails serviceDetails = dependencyContainer.getServiceDetails(startupClass, null);

        if (serviceDetails == null) {
            return;
        }

        for (Method declaredMethod : serviceDetails.getServiceType().getDeclaredMethods()) {
            if ((declaredMethod.getReturnType() != void.class &&
                    declaredMethod.getReturnType() != Void.class)
                    || !AliasFinder.isAnnotationPresent(declaredMethod.getDeclaredAnnotations(), StartUp.class)) {
                continue;
            }

            declaredMethod.setAccessible(true);
            final Object[] params = resolveStartUpParams(declaredMethod, dependencyContainer);

            try {
                declaredMethod.invoke(serviceDetails.getInstance(), params);
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            } catch (InvocationTargetException e) {
                final Throwable cause = e.getTargetException();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                throw new RuntimeException(cause);
            }

            return;
        }
    }

    private static Object[] resolveStartUpParams(Method method, DependencyContainer container) {
        final Parameter[] parameters = method.getParameters();
        final Object[] resolved = new Object[parameters.length];

        for (int i = 0; i < parameters.length; i++) {
            final Parameter p = parameters[i];
            final Annotation[] anns = p.getDeclaredAnnotations();
            final boolean required = !AliasFinder.isAnnotationPresent(anns, Nullable.class);
            final Annotation qualifier = AliasFinder.getAnnotation(anns, Qualifier.class);
            final String instanceName = qualifier != null ? String.valueOf(AnnotationUtils.getAnnotationValue(qualifier)) : null;

            if (Collection.class.isAssignableFrom(p.getType()) && p.getParameterizedType() instanceof ParameterizedType pt) {
                final Class<?> elemType = GenericsUtils.getRawType(pt);
                final Collection<Object> col = CollectionUtils.createInstanceOfCollection(p.getType());
                for (ServiceDetails sd : container.getImplementations(elemType)) {
                    if (instanceName == null || instanceName.equalsIgnoreCase(sd.getInstanceName())) {
                        col.add(sd.getInstance());
                    }
                }
                resolved[i] = col;
                continue;
            }

            final Object svc = container.getService(p.getType(), instanceName);
            if (svc == null && required) {
                throw new ServiceInstantiationException(String.format(
                        "Cannot resolve @StartUp parameter '%s' on '%s.%s'.",
                        p.getType().getName(), method.getDeclaringClass().getName(), method.getName()
                ));
            }
            resolved[i] = svc;
        }

        return resolved;
    }
}
