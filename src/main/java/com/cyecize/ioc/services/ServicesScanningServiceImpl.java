package com.cyecize.ioc.services;

import com.cyecize.ioc.annotations.Autowired;
import com.cyecize.ioc.annotations.Bean;
import com.cyecize.ioc.annotations.NamedInstance;
import com.cyecize.ioc.annotations.PostConstruct;
import com.cyecize.ioc.annotations.PreDestroy;
import com.cyecize.ioc.annotations.Scope;
import com.cyecize.ioc.annotations.Service;
import com.cyecize.ioc.config.configurations.ScanningConfiguration;
import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.events.ServiceDetailsCreated;
import com.cyecize.ioc.exceptions.ClassLocationException;
import com.cyecize.ioc.exceptions.ServiceInstantiationException;
import com.cyecize.ioc.handlers.ServiceMethodAspectHandler;
import com.cyecize.ioc.models.MethodAspectHandlerDto;
import com.cyecize.ioc.models.ServiceBeanDetails;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.utils.AliasFinder;
import com.cyecize.ioc.utils.AnnotationUtils;
import com.cyecize.ioc.utils.GenericsUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@link ServicesScanningService} implementation.
 */
public class ServicesScanningServiceImpl implements ServicesScanningService {

    private final ScanningConfiguration configuration;
    private final Set<Class<? extends Annotation>> effectiveServiceAnnotations;
    private final Set<Class<? extends Annotation>> effectiveBeanAnnotations;

    public ServicesScanningServiceImpl(ScanningConfiguration configuration) {
        this.configuration = configuration;
        this.effectiveServiceAnnotations = new LinkedHashSet<>(configuration.getCustomServiceAnnotations());
        this.effectiveServiceAnnotations.add(Service.class);
        this.effectiveBeanAnnotations = new LinkedHashSet<>(configuration.getCustomBeanAnnotations());
        this.effectiveBeanAnnotations.add(Bean.class);
    }

    @Override
    public Set<ServiceDetails> mapServices(Set<Class<?>> locatedClasses) {
        final Map<Class<?>, Annotation> onlyServiceClasses = this.filterServiceClasses(locatedClasses);

        final Set<ServiceDetails> serviceDetailsStorage = new LinkedHashSet<>();
        final Map<Class<? extends Annotation>, List<ServiceDetails>> aspectHandlerServices = new HashMap<>();

        for (Map.Entry<Class<?>, Annotation> serviceAnnotationEntry : onlyServiceClasses.entrySet()) {
            final Class<?> cls = serviceAnnotationEntry.getKey();
            final Annotation annotation = serviceAnnotationEntry.getValue();

            final ServiceDetails serviceDetails = this.buildServiceDetails(cls, annotation);
            this.maybeAddAspectHandlerService(serviceDetails, aspectHandlerServices);
            this.notifyServiceDetailsCreated(serviceDetails);
            serviceDetailsStorage.add(serviceDetails);
        }

        this.applyAspectHandlerServices(aspectHandlerServices, serviceDetailsStorage);
        return serviceDetailsStorage;
    }

    public ServiceDetails buildServiceDetails(Class<?> cls, Annotation annotation) {
        final ServiceDetails serviceDetails = new ServiceDetails(
                cls,
                annotation,
                this.findSuitableConstructor(cls),
                this.findInstanceName(cls.getDeclaredAnnotations()),
                this.findVoidMethodWithZeroParamsAndAnnotations(PostConstruct.class, cls),
                this.findVoidMethodWithZeroParamsAndAnnotations(PreDestroy.class, cls),
                this.findScope(cls),
                this.findAutowireAnnotatedFields(cls, new ArrayList<>()).toArray(new Field[0])
        );

        serviceDetails.setBeans(this.findBeans(serviceDetails));
        return serviceDetails;
    }

    private Map<Class<?>, Annotation> filterServiceClasses(Collection<Class<?>> scannedClasses) {
        final Map<Class<?>, Annotation> locatedClasses = new LinkedHashMap<>();

        for (Class<?> cls : scannedClasses) {
            if (this.shouldSkipClass(cls)) {
                continue;
            }

            final Annotation matched = this.findServiceAnnotation(cls);
            if (matched != null) {
                locatedClasses.put(cls, matched);
            }
        }

        this.configuration.getAdditionalClasses().forEach((cls, a) -> {
            if (this.shouldSkipClass(cls)) {
                return;
            }
            Annotation annotation = null;
            if (a != null && cls.isAnnotationPresent(a)) {
                annotation = cls.getAnnotation(a);
            }
            locatedClasses.put(cls, annotation);
        });

        return locatedClasses;
    }

    private boolean shouldSkipClass(Class<?> cls) {
        if (cls.isInterface() || cls.isEnum() || cls.isAnnotation() || cls.isRecord()
                || Modifier.isAbstract(cls.getModifiers())) {
            return true;
        }
        return cls.isAnonymousClass() || cls.isLocalClass()
                || (cls.isMemberClass() && !Modifier.isStatic(cls.getModifiers()));
    }

    private Annotation findServiceAnnotation(Class<?> cls) {
        final Annotation[] annotations = cls.getAnnotations();
        for (Class<? extends Annotation> serviceAnn : this.effectiveServiceAnnotations) {
            final Annotation found = AliasFinder.getAnnotation(annotations, serviceAnn);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private Constructor<?> findSuitableConstructor(Class<?> cls) {
        final Constructor<?>[] declared = cls.getDeclaredConstructors();
        for (Constructor<?> ctr : declared) {
            if (AliasFinder.isAnnotationPresent(ctr.getDeclaredAnnotations(), Autowired.class)) {
                ctr.setAccessible(true);
                return ctr;
            }
        }

        if (declared.length == 1) {
            declared[0].setAccessible(true);
            return declared[0];
        }

        // Prefer public no-arg constructor if multiple constructors exist without @Autowired
        for (Constructor<?> ctr : declared) {
            if (ctr.getParameterCount() == 0) {
                ctr.setAccessible(true);
                return ctr;
            }
        }

        final Constructor<?>[] publicConstructors = cls.getConstructors();
        if (publicConstructors.length > 0) {
            return publicConstructors[0];
        }

        throw new ServiceInstantiationException(String.format(
                "No suitable constructor found for service '%s'. Annotate one constructor with @Autowired.",
                cls.getName()
        ));
    }

    private Method findVoidMethodWithZeroParamsAndAnnotations(Class<? extends Annotation> annotation, Class<?> cls) {
        if (cls == null || cls == Object.class) {
            return null;
        }

        for (Method method : cls.getDeclaredMethods()) {
            if (method.getParameterCount() != 0 ||
                    (method.getReturnType() != void.class && method.getReturnType() != Void.class)) {
                continue;
            }

            if (AliasFinder.isAnnotationPresent(method.getDeclaredAnnotations(), annotation)) {
                method.setAccessible(true);
                return method;
            }
        }

        return this.findVoidMethodWithZeroParamsAndAnnotations(annotation, cls.getSuperclass());
    }

    @SuppressWarnings("unchecked")
    private void maybeAddAspectHandlerService(ServiceDetails serviceDetails,
                                              Map<Class<? extends Annotation>, List<ServiceDetails>> aspectHandlerServices) {
        if (!ServiceMethodAspectHandler.class.isAssignableFrom(serviceDetails.getServiceType())) {
            return;
        }

        final Type[] genericTypeArguments = GenericsUtils.getGenericTypeArguments(
                serviceDetails.getServiceType(),
                ServiceMethodAspectHandler.class
        );

        if (genericTypeArguments == null || genericTypeArguments.length != 1
                || !(genericTypeArguments[0] instanceof Class<?>)) {
            throw new ClassLocationException(String.format(
                    "Error while loading Aspect Handler class '%s'.", serviceDetails.getServiceType()
            ));
        }

        final Class<? extends Annotation> annType = (Class<? extends Annotation>) genericTypeArguments[0];
        aspectHandlerServices.computeIfAbsent(annType, k -> new ArrayList<>()).add(serviceDetails);
    }

    private Collection<ServiceBeanDetails> findBeans(ServiceDetails rootService) {
        final List<ServiceBeanDetails> beans = new ArrayList<>();

        for (Method method : rootService.getServiceType().getDeclaredMethods()) {
            if (method.getReturnType() == void.class || method.getReturnType() == Void.class
                    || method.isSynthetic() || method.isBridge()) {
                continue;
            }

            final Annotation[] methodDeclaredAnnotations = method.getDeclaredAnnotations();
            for (Class<? extends Annotation> beanAnnotation : this.effectiveBeanAnnotations) {
                if (AliasFinder.isAnnotationPresent(methodDeclaredAnnotations, beanAnnotation)) {
                    method.setAccessible(true);
                    beans.add(new ServiceBeanDetails(
                            method.getReturnType(),
                            method,
                            rootService,
                            AliasFinder.getAnnotation(methodDeclaredAnnotations, beanAnnotation),
                            this.findScope(method),
                            this.findInstanceName(methodDeclaredAnnotations)
                    ));
                    break;
                }
            }
        }

        return beans;
    }

    private void notifyServiceDetailsCreated(ServiceDetails serviceDetails) {
        for (ServiceDetailsCreated callback : this.configuration.getServiceDetailsCreatedCallbacks()) {
            callback.serviceDetailsCreated(serviceDetails);
            for (ServiceBeanDetails bean : serviceDetails.getBeans()) {
                callback.serviceDetailsCreated(bean);
            }
        }
    }

    private ScopeType findScope(Class<?> cls) {
        final Annotation scopeAnn = AliasFinder.getAnnotation(cls.getDeclaredAnnotations(), Scope.class);
        if (scopeAnn instanceof Scope scope) {
            return scope.value();
        }
        return ScopeType.DEFAULT_SCOPE;
    }

    private ScopeType findScope(Method method) {
        final Annotation scopeAnn = AliasFinder.getAnnotation(method.getDeclaredAnnotations(), Scope.class);
        if (scopeAnn instanceof Scope scope) {
            return scope.value();
        }
        return ScopeType.DEFAULT_SCOPE;
    }

    private String findInstanceName(Annotation[] annotations) {
        if (!AliasFinder.isAnnotationPresent(annotations, NamedInstance.class)) {
            return null;
        }

        final Annotation annotation = AliasFinder.getAnnotation(annotations, NamedInstance.class);
        final Object value = AnnotationUtils.getAnnotationValue(annotation);
        return value != null ? value.toString() : null;
    }

    private List<Field> findAutowireAnnotatedFields(Class<?> cls, List<Field> fields) {
        if (cls == null || cls == Object.class) {
            return fields;
        }

        for (Field declaredField : cls.getDeclaredFields()) {
            if (AliasFinder.isAnnotationPresent(declaredField.getDeclaredAnnotations(), Autowired.class)) {
                declaredField.setAccessible(true);
                fields.add(declaredField);
            }
        }

        return this.findAutowireAnnotatedFields(cls.getSuperclass(), fields);
    }

    private void applyAspectHandlerServices(Map<Class<? extends Annotation>, List<ServiceDetails>> aspectHandlerServices,
                                            Set<ServiceDetails> serviceDetails) {
        if (aspectHandlerServices.isEmpty()) {
            return;
        }

        for (ServiceDetails service : serviceDetails) {
            final Map<Method, List<MethodAspectHandlerDto>> aspectsPerMethod = new HashMap<>();

            for (Method method : collectOverridableMethods(service.getServiceType())) {
                for (Annotation annotation : method.getAnnotations()) {
                    final List<ServiceDetails> handlers = aspectHandlerServices.get(annotation.annotationType());
                    if (handlers != null) {
                        for (ServiceDetails handler : handlers) {
                            aspectsPerMethod.computeIfAbsent(method, k -> new ArrayList<>())
                                    .add(new MethodAspectHandlerDto(handler, annotation.annotationType()));
                        }
                    }
                }
            }

            if (aspectsPerMethod.isEmpty()) {
                continue;
            }

            // Preserve PROTOTYPE scope; upgrade SINGLETON services to PROXY so aspects intercept calls.
            if (service.getScopeType() == ScopeType.SINGLETON) {
                service.setScopeType(ScopeType.PROXY);
            }
            service.setMethodAspectHandlers(aspectsPerMethod);
        }
    }

    private static List<Method> collectOverridableMethods(Class<?> cls) {
        final List<Method> methods = new ArrayList<>();
        final Set<String> seenSignatures = new LinkedHashSet<>();
        Class<?> current = cls;
        while (current != null && current != Object.class) {
            for (Method m : current.getDeclaredMethods()) {
                if (m.isSynthetic() || m.isBridge()
                        || Modifier.isStatic(m.getModifiers())
                        || Modifier.isPrivate(m.getModifiers())
                        || Modifier.isFinal(m.getModifiers())) {
                    continue;
                }
                final String sig = m.getName() + Arrays.toString(m.getParameterTypes());
                if (seenSignatures.add(sig)) {
                    methods.add(m);
                }
            }
            current = current.getSuperclass();
        }
        return methods;
    }
}
