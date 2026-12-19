package com.cyecize.ioc;

import com.cyecize.ioc.annotations.Autowired;
import com.cyecize.ioc.annotations.Bean;
import com.cyecize.ioc.annotations.Import;
import com.cyecize.ioc.annotations.Service;
import com.cyecize.ioc.config.MagicConfiguration;
import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.handlers.ScopeProvider;
import com.cyecize.ioc.handlers.ServicePostProcessor;
import com.cyecize.ioc.handlers.ServiceRegistrar;
import com.cyecize.ioc.handlers.ServiceRegistry;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.services.DependencyContainer;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MagicIoCExtensibilityAndConcurrencyTest {

    // --- @Enable* + @Import + ServiceRegistrar + ServicePostProcessor fixtures ---

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @Import({ImportedConfig.class, DynamicRegistrar.class})
    public @interface EnableDemoFeature {
    }

    public static class ImportedConfig {
        @Bean
        public String importedBean() {
            return "from-imported-config";
        }
    }

    public static class DynamicallyRegisteredService {
        private final String label;

        public DynamicallyRegisteredService(String label) {
            this.label = label;
        }

        public String getLabel() {
            return this.label;
        }
    }

    public static class DynamicRegistrar implements ServiceRegistrar {
        @Override
        public void registerServices(Set<Class<?>> scannedClasses, ServiceRegistry registry, MagicConfiguration config) {
            registry.registerFactory(
                    DynamicallyRegisteredService.class,
                    () -> new DynamicallyRegisteredService("registered-by-plugin"),
                    ScopeType.SINGLETON
            );
        }
    }

    @Service
    @EnableDemoFeature
    public static class FeatureApp {
        final String importedBean;
        final DynamicallyRegisteredService dynamicService;

        @Autowired
        public FeatureApp(String importedBean, DynamicallyRegisteredService dynamicService) {
            this.importedBean = importedBean;
            this.dynamicService = dynamicService;
        }
    }

    // --- Programmatic annotation alias fixtures (simulating jakarta.inject.Inject / Singleton) ---

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    public @interface ExternalSingleton {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.CONSTRUCTOR, ElementType.FIELD})
    public @interface ExternalInject {
    }

    @ExternalSingleton
    public static class ExternalDep {
        public String value() {
            return "external-ok";
        }
    }

    @ExternalSingleton
    public static class ExternalConsumer {
        @ExternalInject
        ExternalDep dep;
    }

    // --- Thread-local ScopeProvider fixtures ---

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    public @interface RequestScoped {
    }

    @Service
    @RequestScoped
    public static class RequestContextBean {
        private String user;

        public String getUser() {
            return this.user;
        }

        public void setUser(String user) {
            this.user = user;
        }
    }

    @Service
    public static class SingletonController {
        private final RequestContextBean requestContext;

        @Autowired
        public SingletonController(RequestContextBean requestContext) {
            this.requestContext = requestContext;
        }

        public String processFor(String user) throws InterruptedException {
            this.requestContext.setUser(user);
            Thread.sleep(25);
            return this.requestContext.getUser();
        }
    }

    @Test
    void enableMetaAnnotationImportsConfigRegistrarAndRunsPostProcessor() {
        List<String> processed = new ArrayList<>();
        MagicConfiguration cfg = new MagicConfiguration()
                .scanning().addAdditionalClassesForScanning(Map.of(FeatureApp.class, Service.class))
                .and()
                .instantiations().addServicePostProcessor(new ServicePostProcessor() {
                    @Override
                    public Object postProcessAfterInitialization(Object instance, ServiceDetails serviceDetails) {
                        processed.add(serviceDetails.getServiceType().getSimpleName());
                        return instance;
                    }
                })
                .and().build();

        try (DependencyContainer container = MagicInjector.run(new File[0], cfg)) {
            FeatureApp app = container.getService(FeatureApp.class);
            assertEquals("from-imported-config", app.importedBean);
            assertEquals("registered-by-plugin", app.dynamicService.getLabel());
            assertTrue(processed.contains("FeatureApp"));
            assertTrue(processed.contains("DynamicallyRegisteredService"));
        }
    }

    @Test
    void programmaticAnnotationAliasesSupportExternalAnnotations() {
        MagicConfiguration cfg = new MagicConfiguration()
                .scanning()
                .addAnnotationAlias(ExternalSingleton.class, Service.class)
                .addAnnotationAlias(ExternalInject.class, Autowired.class)
                .addAdditionalClassesForScanning(Map.of(
                        ExternalDep.class, ExternalSingleton.class,
                        ExternalConsumer.class, ExternalSingleton.class
                ))
                .and().build();

        try (DependencyContainer container = MagicInjector.run(new File[0], cfg)) {
            ExternalConsumer consumer = container.getService(ExternalConsumer.class);
            assertNotNull(consumer.dep, "Aliased @ExternalInject field must be autowired");
            assertEquals("external-ok", consumer.dep.value());
        }
    }

    @Test
    void threadLocalScopeProviderIsolatesConcurrentVirtualThreads() throws Exception {
        ThreadLocal<Map<ServiceDetails, Object>> requestStore = new ThreadLocal<>();
        ScopeProvider requestScope = (sd, factory) -> {
            Map<ServiceDetails, Object> map = requestStore.get();
            assertNotNull(map, "Request scope must be active on current thread");
            return map.computeIfAbsent(sd, k -> factory.get());
        };

        MagicConfiguration cfg = new MagicConfiguration()
                .scanning()
                .addAdditionalClassesForScanning(Map.of(
                        RequestContextBean.class, Service.class,
                        SingletonController.class, Service.class
                ))
                .addServiceDetailsCreatedCallback(sd -> {
                    if (sd.getServiceType().isAnnotationPresent(RequestScoped.class)) {
                        sd.setScopeType(ScopeType.PROXY);
                        sd.setScopeProvider(requestScope);
                    }
                })
                .and().build();

        try (DependencyContainer container = MagicInjector.run(new File[0], cfg);
             ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            SingletonController controller = container.getService(SingletonController.class);
            AtomicInteger concurrentLookups = new AtomicInteger();

            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                final String expectedUser = "user-" + i;
                tasks.add(() -> {
                    requestStore.set(new java.util.HashMap<>());
                    try {
                        // Also exercise concurrent container cache lookups simultaneously
                        assertNotNull(container.getService(SingletonController.class));
                        assertFalse(container.getImplementations(Object.class).isEmpty());
                        concurrentLookups.incrementAndGet();
                        String actual = controller.processFor(expectedUser);
                        assertEquals(expectedUser, actual, "Thread-local scope leaked across concurrent threads!");
                        return actual;
                    } finally {
                        requestStore.remove();
                    }
                });
            }

            List<Future<String>> futures = pool.invokeAll(tasks);
            for (int i = 0; i < futures.size(); i++) {
                assertEquals("user-" + i, futures.get(i).get());
            }
            assertEquals(24, concurrentLookups.get());
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface WrapCall {}

    @Service
    public static class WrapCallAspect implements com.cyecize.ioc.handlers.ServiceMethodAspectHandler<WrapCall> {
        @Override
        public Object proceed(WrapCall ann, java.lang.reflect.Method method, Object[] params,
                              com.cyecize.ioc.handlers.MethodInvocationChain chain) throws Exception {
            return "wrapped:" + chain.proceed();
        }
    }

    @Service
    @com.cyecize.ioc.annotations.Scope(ScopeType.PROTOTYPE)
    public static class AspectedProtoService {
        private static final AtomicInteger SEQ = new AtomicInteger();
        private final int id = SEQ.incrementAndGet();

        @WrapCall
        public String describe() {
            return "proto-" + this.id;
        }
    }

    @Service
    @com.cyecize.ioc.annotations.Scope(ScopeType.PROXY)
    public static class ReloadableProxyService {
        private static final AtomicInteger SEQ = new AtomicInteger();
        private final int generation = SEQ.incrementAndGet();

        public int getGeneration() {
            return this.generation;
        }
    }

    @Test
    void aspectedPrototypeReusesSingleCachedProxyClassAndConcurrentReloadNeverSeesNull() throws Exception {
        MagicConfiguration cfg = new MagicConfiguration()
                .scanning()
                .addAdditionalClassesForScanning(Map.of(
                        WrapCallAspect.class, Service.class,
                        AspectedProtoService.class, Service.class,
                        ReloadableProxyService.class, Service.class
                ))
                .and().build();

        try (DependencyContainer container = MagicInjector.run(new File[0], cfg);
             ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            // 1. Aspected PROTOTYPE must return distinct instances sharing ONE cached ByteBuddy Class<?>
            AspectedProtoService first = container.getService(AspectedProtoService.class);
            Class<?> firstClass = first.getClass();
            assertTrue(first.describe().startsWith("wrapped:proto-"));
            for (int i = 0; i < 30; i++) {
                AspectedProtoService next = container.getService(AspectedProtoService.class);
                assertNotSame(first, next);
                assertSame(firstClass, next.getClass(),
                        "Aspected PROTOTYPE must reuse cached ByteBuddy proxy Class<?> (no Metaspace leak)");
                assertTrue(next.describe().startsWith("wrapped:proto-"));
            }

            // 2. Concurrent reload() must NEVER expose a null target to readers
            ReloadableProxyService proxy = container.getService(ReloadableProxyService.class);
            java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean(true);
            Future<?> reloader = pool.submit(() -> {
                for (int i = 0; i < 50; i++) {
                    container.reload(ReloadableProxyService.class);
                }
                running.set(false);
            });
            List<Future<?>> readers = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                readers.add(pool.submit(() -> {
                    while (running.get()) {
                        assertTrue(proxy.getGeneration() > 0);
                    }
                }));
            }
            reloader.get();
            for (Future<?> r : readers) {
                r.get();
            }
        }
    }
}
