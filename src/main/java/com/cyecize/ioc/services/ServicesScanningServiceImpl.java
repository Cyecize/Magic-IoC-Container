package com.cyecize.ioc.services;

import com.cyecize.ioc.annotations.Autowired;
import com.cyecize.ioc.annotations.Bean;
import com.cyecize.ioc.annotations.Import;
import com.cyecize.ioc.annotations.NamedInstance;
import com.cyecize.ioc.annotations.Order;
import com.cyecize.ioc.annotations.PostConstruct;
import com.cyecize.ioc.annotations.PreDestroy;
import com.cyecize.ioc.annotations.Primary;
import com.cyecize.ioc.annotations.Scope;
import com.cyecize.ioc.annotations.Service;
import com.cyecize.ioc.config.MagicConfiguration;
import com.cyecize.ioc.config.configurations.ScanningConfiguration;
import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.events.ServiceDetailsCreated;
import com.cyecize.ioc.exceptions.ClassLocationException;
import com.cyecize.ioc.exceptions.ServiceInstantiationException;
import com.cyecize.ioc.handlers.ServiceMethodAspectHandler;
import com.cyecize.ioc.handlers.ServiceRegistrar;
import com.cyecize.ioc.handlers.ServiceRegistry;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * {@link ServicesScanningService} implementation supporting meta-annotations, {@code @Import}/{@code @Enable*},
 * {@link ServiceRegistrar}, {@code @Primary}, {@code @Order}, and method aspects.
 */
public class ServicesScanningServiceImpl implements ServicesScanningService {

    private final ScanningConfiguration configuration;
    private final MagicConfiguration rootConfiguration;
    private final Set<Class<? extends Annotation>> effectiveServiceAnnotations;
    private final Set<Class<? extends Annotation>> effectiveBeanAnnotations;

    public ServicesScanningServiceImpl(ScanningConfiguration configuration) {
        this(configuration, configuration.and());
    }

    public ServicesScanningServiceImpl(ScanningConfiguration configuration, MagicConfiguration rootConfiguration) {
        this.configuration = configuration;
        this.rootConfiguration = rootConfiguration;
        this.effectiveServiceAnnotations = new LinkedHashSet<>(configuration.getCustomServiceAnnotations());
        this.effectiveServiceAnnotations.add(Service.class);
        this.effectiveBeanAnnotations = new LinkedHashSet<>(configuration.getCustomBeanAnnotations());
        this.effectiveBeanAnnotations.add(Bean.class);
    }

    @Override
    public Set<ServiceDetails> mapServices(Set<Class<?>> locatedClasses) {
        // 1. Collect @Import targets (directly & via @Enable* meta-annotations)
        final List<ServiceRegistrar> discoveredRegistrars = new ArrayList<>(this.configuration.getServiceRegistrars());
        final Set<Class<?>> importedServiceClasses = new LinkedHashSet<>();
        this.collectImports(locatedClasses, importedServiceClasses, discoveredRegistrars);

        // 2. Filter scanned classes + additionalClasses + imported classes
        final Map<Class<?>, Annotation> onlyServiceClasses = this.filterServiceClasses(locatedClasses, importedServiceClasses);

        final Set<ServiceDetails> serviceDetailsStorage = new LinkedHashSet<>();
        final Map<Class<? extends Annotation>, List<ServiceDetails>> aspectHandlerServices = new HashMap<>();

        for (Map.Entry<Class<?>, Annotation> entry : onlyServiceClasses.entrySet()) {
            final ServiceDetails sd = this.buildServiceDetails(entry.getKey(), entry.getValue());
            this.maybeAddAspectHandlerService(sd, aspectHandlerServices);
            this.notifyServiceDetailsCreated(sd);
            serviceDetailsStorage.add(sd);
        }

        // 3. Invoke all ServiceRegistrars (registered via config or @Import/@Enable*)
        if (!discoveredRegistrars.isEmpty()) {
            final ServiceRegistry registry = this.createRegistry(serviceDetailsStorage, aspectHandlerServices);
            for (ServiceRegistrar registrar : discoveredRegistrars) {
                registrar.registerServices(Collections.unmodifiableSet(locatedClasses), registry, this.rootConfiguration);
            }
        }

        // 4. Attach aspect handlers across all discovered & programmatically registered services
        this.applyAspectHandlerServices(aspectHandlerServices, serviceDetailsStorage);
        return serviceDetailsStorage;
    }

    private ServiceRegistry createRegistry(Set<ServiceDetails> storage,
                                           Map<Class<? extends Annotation>, List<ServiceDetails>> aspectHandlerServices) {
        return new ServiceRegistry() {
            @Override
            public ServiceDetails registerClass(Class<?> serviceType) {
                return this.registerClass(serviceType, findServiceAnnotation(serviceType));
            }

            @Override
            public ServiceDetails registerClass(Class<?> serviceType, Annotation annotation) {
                final ServiceDetails sd = buildServiceDetails(serviceType, annotation);
                this.addServiceDetails(sd);
                return sd;
            }

            @Override
            public <T> ServiceDetails registerInstance(Class<T> serviceType, T instance) {
                return this.registerInstance(serviceType, null, instance);
            }

            @Override
            public <T> ServiceDetails registerInstance(Class<T> serviceType, String instanceName, T instance) {
                final ServiceDetails sd = new ServiceDetails(
                        serviceType, null, null, instanceName, null, null, ScopeType.SINGLETON, new Field[0]
                );
                sd.setInstance(instance);
                this.addServiceDetails(sd);
                return sd;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> ServiceDetails registerFactory(Class<T> serviceType, Supplier<T> factory, ScopeType scopeType) {
                final ServiceDetails sd = new ServiceDetails(
                        serviceType, null, null, null, null, null,
                        scopeType != null ? scopeType : ScopeType.SINGLETON,
                        new Field[0]
                );
                sd.setInstanceFactory((Supplier<Object>) factory);
                this.addServiceDetails(sd);
                return sd;
            }

            @Override
            public void addServiceDetails(ServiceDetails serviceDetails) {
                maybeAddAspectHandlerService(serviceDetails, aspectHandlerServices);
                notifyServiceDetailsCreated(serviceDetails);
                storage.add(serviceDetails);
            }

            @Override
            public boolean containsServiceType(Class<?> serviceType) {
                return storage.stream().anyMatch(sd -> sd.getServiceType().equals(serviceType));
            }

            @Override
            public Collection<ServiceDetails> getRegisteredServices() {
                return Collections.unmodifiableCollection(storage);
            }
        };
    }

    private void collectImports(Set<Class<?>> locatedClasses,
                                Set<Class<?>> importedServiceClasses,
                                List<ServiceRegistrar> discoveredRegistrars) {
        final Deque<Class<?>> queue = new ArrayDeque<>(locatedClasses);
        queue.addAll(this.configuration.getAdditionalClasses().keySet());
        final Set<Class<?>> visited = new HashSet<>();
        final Set<Class<?>> registeredRegistrarTypes = new HashSet<>();
        for (ServiceRegistrar existing : discoveredRegistrars) {
            registeredRegistrarTypes.add(existing.getClass());
        }

        while (!queue.isEmpty()) {
            final Class<?> cls = queue.poll();
            if (cls == null || !visited.add(cls)) {
                continue;
            }

            final List<Import> imports = AliasFinder.findAllMetaAnnotations(cls.getAnnotations(), Import.class);
            for (Import imp : imports) {
                for (Class<?> imported : imp.value()) {
                    if (ServiceRegistrar.class.isAssignableFrom(imported) && !Modifier.isAbstract(imported.getModifiers())) {
                        if (registeredRegistrarTypes.add(imported)) {
                            discoveredRegistrars.add(this.instantiateRegistrar(imported));
                        }
                    } else if (!this.shouldSkipClass(imported)) {
                        importedServiceClasses.add(imported);
                        queue.add(imported);
                    }
                }
            }
        }
    }

    private ServiceRegistrar instantiateRegistrar(Class<?> registrarClass) {
        try {
            final Constructor<?> ctor = registrarClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            return (ServiceRegistrar) ctor.newInstance();
        } catch (Exception e) {
            throw new ServiceInstantiationException(
                    "Failed to instantiate @Import ServiceRegistrar: " + registrarClass.getName(), e
            );
        }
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
        serviceDetails.setPrimary(AliasFinder.isAnnotationPresent(cls.getDeclaredAnnotations(), Primary.class));
        serviceDetails.setOrder(this.findOrder(cls.getDeclaredAnnotations()));
        serviceDetails.setBeans(this.findBeans(serviceDetails));
        return serviceDetails;
    }

    private Map<Class<?>, Annotation> filterServiceClasses(Collection<Class<?>> scannedClasses,
                                                           Set<Class<?>> importedServiceClasses) {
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

        for (Class<?> imported : importedServiceClasses) {
            if (!locatedClasses.containsKey(imported) && !this.shouldSkipClass(imported)) {
                locatedClasses.put(imported, this.findServiceAnnotation(imported));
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
                    final ServiceBeanDetails bean = new ServiceBeanDetails(
                            method.getReturnType(),
                            method,
                            rootService,
                            AliasFinder.getAnnotation(methodDeclaredAnnotations, beanAnnotation),
                            this.findScope(method),
                            this.findInstanceName(methodDeclaredAnnotations)
                    );
                    bean.setPrimary(AliasFinder.isAnnotationPresent(methodDeclaredAnnotations, Primary.class));
                    bean.setOrder(this.findOrder(methodDeclaredAnnotations));
                    beans.add(bean);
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

    private int findOrder(Annotation[] annotations) {
        final Annotation orderAnn = AliasFinder.getAnnotation(annotations, Order.class);
        if (orderAnn instanceof Order order) {
            return order.value();
        }
        return Integer.MAX_VALUE;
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
