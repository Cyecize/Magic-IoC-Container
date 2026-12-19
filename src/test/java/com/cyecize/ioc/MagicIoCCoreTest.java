package com.cyecize.ioc;

import com.cyecize.ioc.annotations.Autowired;
import com.cyecize.ioc.annotations.Bean;
import com.cyecize.ioc.annotations.NamedInstance;
import com.cyecize.ioc.annotations.Nullable;
import com.cyecize.ioc.annotations.Order;
import com.cyecize.ioc.annotations.PostConstruct;
import com.cyecize.ioc.annotations.PreDestroy;
import com.cyecize.ioc.annotations.Primary;
import com.cyecize.ioc.annotations.Qualifier;
import com.cyecize.ioc.annotations.Scope;
import com.cyecize.ioc.annotations.Service;
import com.cyecize.ioc.config.MagicConfiguration;
import com.cyecize.ioc.enums.ScopeType;
import com.cyecize.ioc.exceptions.CircularDependencyException;
import com.cyecize.ioc.handlers.MethodInvocationChain;
import com.cyecize.ioc.handlers.ServiceMethodAspectHandler;
import com.cyecize.ioc.models.ServiceDetails;
import com.cyecize.ioc.services.DependencyContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MagicIoCCoreTest {

    static final AtomicInteger proxyCtorCalls = new AtomicInteger();
    static final AtomicInteger prototypeCtorCalls = new AtomicInteger();
    static final AtomicInteger preDestroyCalls = new AtomicInteger();

    @BeforeEach
    void resetCounters() {
        proxyCtorCalls.set(0);
        prototypeCtorCalls.set(0);
        preDestroyCalls.set(0);
    }

    private DependencyContainer runWithClasses(MagicConfiguration cfg, Class<?>... classes) {
        for (Class<?> cls : classes) {
            cfg.scanning().addAdditionalClassesForScanning(Map.of(cls, Service.class));
        }
        return MagicInjector.run(new File[0], cfg);
    }

    // --- Fixtures ---

    @Service
    public static class SimpleDep {
        public String ping() {
            return "pong";
        }
    }

    @Service
    @Scope(ScopeType.PROXY)
    public static class ProxyTrackedService {
        private final SimpleDep dep;
        private final int id;

        @Autowired
        public ProxyTrackedService(SimpleDep dep) {
            this.dep = dep;
            this.id = proxyCtorCalls.incrementAndGet();
        }

        public int getId() {
            return this.id;
        }

        public String callDep() {
            return this.dep.ping();
        }

        @PreDestroy
        void destroy() {
            preDestroyCalls.incrementAndGet();
        }
    }

    @Service
    @Scope(ScopeType.PROTOTYPE)
    public static class PrototypeTrackedService {
        private final int id;

        public PrototypeTrackedService() {
            this.id = prototypeCtorCalls.incrementAndGet();
        }

        public int getId() {
            return this.id;
        }
    }

    public interface Greeter {
        String greet();
    }

    @Service
    @Primary
    @Order(2)
    public static class PrimaryGreeter implements Greeter {
        @Override
        public String greet() {
            return "primary";
        }
    }

    @Service
    @Order(1)
    @NamedInstance("secondary")
    public static class SecondaryGreeter implements Greeter {
        @Override
        public String greet() {
            return "secondary";
        }
    }

    @Service
    public static class ConsumerService {
        final Greeter primaryGreeter;
        final Greeter secondaryGreeter;
        final List<Greeter> orderedGreeters;
        final List<Comparable<?>> emptyList;
        final SimpleDep missingQualified;
        final DependencyContainer container;

        @Autowired
        public ConsumerService(Greeter primaryGreeter,
                               @Qualifier("secondary") Greeter secondaryGreeter,
                               List<Greeter> orderedGreeters,
                               List<Comparable<?>> emptyList,
                               @Nullable @Qualifier("doesNotExist") SimpleDep missingQualified,
                               DependencyContainer container) {
            this.primaryGreeter = primaryGreeter;
            this.secondaryGreeter = secondaryGreeter;
            this.orderedGreeters = orderedGreeters;
            this.emptyList = emptyList;
            this.missingQualified = missingQualified;
            this.container = container;
        }
    }

    @Service
    public static class BeanProducerConfig {
        @Bean
        @Primary
        public String formattedGreeting(SimpleDep dep) {
            return "bean:" + dep.ping();
        }

        @Bean
        @NamedInstance("secondString")
        public String secondString() {
            return "second";
        }

        @Bean
        @Scope(ScopeType.PROXY)
        public ConcreteBean concreteProxyBean() {
            return new ConcreteBean("v1");
        }
    }

    public record BeanLevel1(String val) {}
    public record BeanLevel2(BeanLevel1 l1) {}
    public record BeanLevel3(BeanLevel2 l2, BeanLevel1 l1) {}

    @Service
    public static class SiblingBeansConfig {
        @Bean
        public BeanLevel3 zLevel3(BeanLevel2 l2, BeanLevel1 l1) {
            return new BeanLevel3(l2, l1);
        }

        @Bean
        public BeanLevel2 mLevel2(BeanLevel1 l1) {
            return new BeanLevel2(l1);
        }

        @Bean
        public BeanLevel1 aLevel1() {
            return new BeanLevel1("root");
        }
    }

    public static class ConcreteBean {
        private final String value;

        public ConcreteBean(String value) {
            this.value = value;
        }

        public String getValue() {
            return this.value;
        }
    }

    // --- Aspect fixtures ---

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface CatchChecked {
    }

    public static class BusinessException extends Exception {
        public BusinessException(String msg) {
            super(msg);
        }
    }

    @Service
    public static class CatchCheckedAspect implements ServiceMethodAspectHandler<CatchChecked> {
        @Override
        public Object proceed(CatchChecked annotation, Method method, Object[] params, MethodInvocationChain chain) throws Exception {
            try {
                return chain.proceed();
            } catch (BusinessException ex) {
                return "caught:" + ex.getMessage();
            }
        }
    }

    @Service
    public static class AspectedService {
        @CatchChecked
        public String failingCall() throws BusinessException {
            throw new BusinessException("boom");
        }
    }

    // --- Cycle fixtures ---

    @Service
    public static class CycleA {
        public CycleA(CycleB b) {}
    }

    @Service
    public static class CycleB {
        public CycleB(CycleA a) {}
    }

    // --- Lifecycle fixture ---

    @Service
    public static class LifecycleService {
        boolean postConstructed;

        @PostConstruct
        void init() {
            this.postConstructed = true;
        }

        @PreDestroy
        void destroy() {
            preDestroyCalls.incrementAndGet();
        }
    }

    // --- Tests ---

    @Test
    void proxyConstructorExecutesOnlyOnceAndReloadSwapsTarget() {
        try (DependencyContainer container = runWithClasses(new MagicConfiguration(), SimpleDep.class, ProxyTrackedService.class)) {
            assertEquals(1, proxyCtorCalls.get(), "PROXY constructor must execute exactly once, not twice");

            ProxyTrackedService proxy = container.getService(ProxyTrackedService.class);
            assertEquals(1, proxy.getId());
            assertEquals("pong", proxy.callDep());

            // getNewInstance must NOT mutate the live singleton/proxy instance
            ProxyTrackedService fresh = container.getNewInstance(ProxyTrackedService.class);
            assertEquals(2, fresh.getId());
            assertEquals(1, proxy.getId(), "Live proxy target must not be mutated by getNewInstance");

            // reload swaps backing target atomically and destroys old instance
            container.reload(ProxyTrackedService.class);
            assertEquals(3, proxy.getId());
            assertEquals(1, preDestroyCalls.get());
        }
        assertEquals(2, preDestroyCalls.get(), "container.close() must invoke @PreDestroy");
    }

    @Test
    void unrelatedLookupsDoNotInstantiatePrototypeServices() {
        try (DependencyContainer container = runWithClasses(
                new MagicConfiguration(), SimpleDep.class, PrototypeTrackedService.class)) {
            assertEquals(1, prototypeCtorCalls.get());

            // Repeated unrelated lookups must NEVER trigger PrototypeTrackedService creation!
            for (int i = 0; i < 10; i++) {
                assertNotNull(container.getService(SimpleDep.class));
                assertNull(container.getService(String.class));
            }
            assertEquals(1, prototypeCtorCalls.get(), "Lookups must not spuriously create PROTOTYPE instances");

            PrototypeTrackedService first = container.getService(PrototypeTrackedService.class);
            PrototypeTrackedService second = container.getService(PrototypeTrackedService.class);
            assertEquals(1, first.getId());
            assertEquals(2, second.getId());
            assertNotSame(first, second);
        }
    }

    @Test
    void primaryOrderEmptyCollectionNullableQualifierAndContainerSelfInjection() {
        try (DependencyContainer container = runWithClasses(
                new MagicConfiguration(),
                SimpleDep.class,
                PrimaryGreeter.class,
                SecondaryGreeter.class,
                ConsumerService.class)) {
            ConsumerService consumer = container.getService(ConsumerService.class);
            assertEquals("primary", consumer.primaryGreeter.greet());
            assertEquals("secondary", consumer.secondaryGreeter.greet());
            assertEquals(List.of("secondary", "primary"),
                    consumer.orderedGreeters.stream().map(Greeter::greet).toList(),
                    "@Order must sort injected List<T> ascending");
            assertTrue(consumer.emptyList.isEmpty(), "Empty collection must inject empty list");
            assertNull(consumer.missingQualified, "@Nullable with missing @Qualifier must stay null");
            assertSame(container.getService(SimpleDep.class), consumer.container.getService(SimpleDep.class));
        }
    }

    @Test
    void beanParametersConcreteProxyBeansAndProvidedServicesWork() {
        ServiceDetails provided = new ServiceDetails(
                Integer.class, null, null, "magicNumber", null, null, ScopeType.SINGLETON, new Field[0]
        );
        provided.setInstance(42);

        MagicConfiguration cfg = new MagicConfiguration()
                .instantiations().addProvidedServices(List.of(provided))
                .and().build();

        try (DependencyContainer container = runWithClasses(cfg, SimpleDep.class, BeanProducerConfig.class)) {
            assertEquals(Integer.valueOf(42), container.getService(Integer.class, "magicNumber"));
            assertEquals("bean:pong", container.getService(String.class));
            assertEquals("second", container.getService(String.class, "secondString"));

            ConcreteBean proxyBean = container.getService(ConcreteBean.class);
            assertEquals("v1", proxyBean.getValue());
            container.update(ConcreteBean.class, new ConcreteBean("v2"), false);
            assertEquals("v2", proxyBean.getValue(), "Concrete-class PROXY @Bean must reflect updated target");
        }
    }

    @Test
    void aspectReceivesUnwrappedTargetException() throws Exception {
        try (DependencyContainer container = runWithClasses(
                new MagicConfiguration(), CatchCheckedAspect.class, AspectedService.class)) {
            AspectedService svc = container.getService(AspectedService.class);
            assertEquals("caught:boom", svc.failingCall());
        }
    }

    @Test
    void circularDependencyThrowsEvenInNewThread() {
        MagicConfiguration cfg = new MagicConfiguration()
                .general().runInNewThread(true)
                .and().build();

        assertThrows(CircularDependencyException.class,
                () -> runWithClasses(cfg, CycleA.class, CycleB.class));
    }

    @Test
    void closeInvokesPreDestroyOnLifecycleService() {
        DependencyContainer container = runWithClasses(new MagicConfiguration(), LifecycleService.class);
        LifecycleService svc = container.getService(LifecycleService.class);
        assertTrue(svc.postConstructed);
        assertEquals(0, preDestroyCalls.get());
        container.close();
        assertEquals(1, preDestroyCalls.get());
    }

    @Test
    void siblingBeansInSameConfigClassInstantiateTopologically() {
        try (DependencyContainer container = runWithClasses(new MagicConfiguration(), SiblingBeansConfig.class)) {
            BeanLevel3 l3 = container.getService(BeanLevel3.class);
            assertNotNull(l3);
            assertEquals("root", l3.l1().val());
            assertSame(l3.l1(), l3.l2().l1());
        }
    }
}
