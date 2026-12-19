# Chapter 2 — ByteBuddy+Objenesis Proxies, Custom Scopes, AOP & `@Enable*` Plugins

This chapter explains the runtime machinery that makes Magic-IoC 3.0 powerful enough to host a modern, lock-free web framework like **Summer 1.4**: how proxies work on Java 25, how `ScopeProvider` powers concurrent HTTP requests and sessions, how AOP chains compose, and how `@Enable*` annotations work end-to-end.

---

## 1. Proxy Architecture (ByteBuddy 1.17.5 + Objenesis 3.4)

Whenever a `ServiceDetails` or `ServiceBeanDetails` has `ScopeType.PROXY` (explicitly via `@Scope(ScopeType.PROXY)`, automatically because it has method aspects, or because a `ScopeProvider` is attached), Magic-IoC injects a **proxy shell** into every consumer instead of the raw target object.

```mermaid
flowchart LR
    Caller["Consumer Service
    (holds single immutable proxy ref)"] -->|method call| Proxy{"Proxy Shell
    Interface: JDK Proxy
    Concrete Class: ByteBuddy + Objenesis"}
    Proxy --> Handler["MethodInvocationHandlerImpl.invoke()"]
    Handler --> Resolve["1. serviceDetails.resolveTargetInstance()"]
    Resolve -->|has ScopeProvider| SP["ScopeProvider.get(sd, factory)
    (e.g. ThreadLocal RequestContext / HttpSession)"]
    Resolve -->|no ScopeProvider| Inst["serviceDetails.getActualInstance()
    (volatile field)"]
    SP --> Aspects{"2. Method has
    ServiceMethodAspectHandlers?"}
    Inst --> Aspects
    Aspects -->|No| Direct["invokeUnwrapped(method, target, args)"]
    Aspects -->|Yes| Chain["Build MethodInvocationChain
    Aspect N -> ... -> Aspect 1 -> target method"]
```

### Interface vs. Concrete Class Proxies (`ProxyUtils`)

1. **Interface types** (e.g., `HttpSoletRequest`, `HttpSoletResponse`, `HttpSession`, or an interface-typed `@Bean`):
   Uses standard `java.lang.reflect.Proxy.newProxyInstance(...)` backed by `InvocationHandlerImpl` → `MethodInvocationHandlerImpl`. Zero bytecode generation needed.
2. **Concrete classes** (e.g., `Model`, `Principal`, `BindingResultImpl`, or any `@Service` with `@PreAuthorize` / `@Async`):
   Uses **ByteBuddy + Objenesis**:
   - **One generated subclass per target `Class<?>` (`ClassValue<CachedProxyClass>`)**:
     ```java
     private static final ClassValue<CachedProxyClass> PROXY_CLASS_CACHE = new ClassValue<>() {
         @Override
         protected CachedProxyClass computeValue(Class<?> targetType) {
             Class<?> proxyClass = new ByteBuddy()
                     .subclass(targetType)
                     .defineField("__magic_ioc_interceptor", MethodInvocationHandlerImpl.class, Visibility.PUBLIC)
                     .method(ElementMatchers.any()
                             .and(ElementMatchers.not(ElementMatchers.isDeclaredBy(Object.class)
                                     .and(ElementMatchers.named("finalize")))))
                     .intercept(MethodDelegation.toField("__magic_ioc_interceptor"))
                     .make()
                     .load(classLoader, strategy)
                     .getLoaded();
             ...
         }
     };
     ```
     Why `ClassValue` + `MethodDelegation.toField(...)` matters:
     - **Zero Metaspace leaks**: Even if an aspected `PROTOTYPE` service is instantiated 1,000,000 times, ByteBuddy generates **one** subclass per `Class<?>` and reuses it forever—each instance simply stores its own `MethodInvocationHandlerImpl` in `__magic_ioc_interceptor`.
     - **Webapp `ClassLoader` GC-safe**: Unlike a static `ConcurrentHashMap<Class<?>, Class<?>>`, `java.lang.ClassValue` holds weak associations tied to the target `Class<?>`, so undeploying a webapp in standalone Javache lets its `URLClassLoader` be garbage-collected cleanly.
     - **Java 25 module-friendly class loading**: `resolveLoadingStrategy` tries `MethodHandles.privateLookupIn(targetType, MethodHandles.lookup())` (`ClassLoadingStrategy.UsingLookup`) so package-private classes and methods work without `--add-opens`, falling back cleanly to `ClassLoadingStrategy.Default.WRAPPER` for JDK/sealed modules.
   - **Objenesis instantiation (`OBJENESIS.newInstance(cached.proxyClass())`)**:
     Allocates the proxy shell **without executing `targetType`'s constructor**!
     - Concrete services with constructor arguments (and no default constructor) can be proxied effortlessly.
     - Constructors with side effects (logging, DB connections, opening files) run **exactly once** (on the real target instance)—never a second time when creating the proxy shell!

### What Cannot Be Subclass-Proxied?
- **`final` classes and Java `record`s** cannot be subclassed by JVM bytecode rules.
  - For `@Service` classes, `ProxyUtils.createProxyInstance` throws `IllegalArgumentException` immediately.
  - For `@Bean` methods returning a `final` type: if a `ScopeProvider` (`REQUEST`/`SESSION`) is attached, `ProxyUtils.createBeanProxyInstance` **fails fast** with `IllegalArgumentException` rather than silently leaking a non-proxied instance across concurrent requests! Return an interface or non-final class instead.
- **`private`, `static`, and `final` methods** cannot be overridden by a subclass proxy and therefore cannot be intercepted by `ServiceMethodAspectHandler` (and `ServicesScanningServiceImpl.collectOverridableMethods` explicitly skips them).

---

## 2. Custom Scopes via `ScopeProvider`

The `ScopeProvider` SPI is a single-method functional interface:

```java
@FunctionalInterface
public interface ScopeProvider {
    Object get(ServiceDetails serviceDetails, Supplier<Object> objectFactory);
}
```

Whenever any method is invoked on a proxied bean, `MethodInvocationHandlerImpl` calls `serviceDetails.resolveTargetInstance()`:

```java
public Object resolveTargetInstance() {
    final ScopeProvider provider = this.scopeProvider;
    if (provider != null) {
        return provider.get(this, () -> ObjectInstantiationUtils.createNewInstance(this));
    }
    return this.instance;
}
```

### How Summer 1.4 Uses `ScopeProvider` for Lock-Free Concurrency

In Summer 1.3, `DispatcherSolet.service()` was `synchronized` because every request overwrote `container.update(HttpSoletRequest.class, req)` on a single shared `ServiceDetails.instance` field.

In Summer 1.4, **zero fields on `ServiceDetails` are mutated per request**. Instead, Summer registers `ComponentScopeHandler` as a Magic-IoC `ServiceDetailsCreated` callback:

1. **Platform objects (`HttpSoletRequest`, `HttpSoletResponse`, `HttpSession`)**:
   Attached to `PlatformRequestScopeProvider.REQUEST` / `.RESPONSE` / `.SESSION`, which read directly from `RequestContextHolder.getContext()` (a `ThreadLocal<RequestContext>` bound per Virtual Thread in `DispatcherSolet.service()` and cleared in `finally`).
2. **Request-scoped components (`@Component(lifespan = ServiceLifeSpan.REQUEST)`)** — e.g., `Model`, `ModelAndView`, `RedirectAttributes`, `BindingResultImpl`, `Principal`, `SecurityInterceptor`:
   Attached to `RequestScopeProvider.INSTANCE`, which looks up (or lazily creates via `objectFactory.get()`) the instance inside `RequestContext.getOrCreateBean(serviceDetails, objectFactory)` — a map private to that single HTTP request!
3. **Session-scoped components (`@Service(lifespan = ServiceLifeSpan.SESSION)`)**:
   Attached to `SessionScopeProvider`, which stores/retrieves the instance inside the current user's `HttpSession` via `SessionScopeManager` (and guards cleanly against `null` sessions in `STATELESS` mode).

**Result:** A `@Controller` singleton holds immutable references to proxied `Model`, `Principal`, and `HttpSoletRequest` fields. When 10,000 Virtual Threads execute that controller simultaneously, every method call on those proxies transparently routes to each thread's own isolated `RequestContext` or `HttpSession`.

---

## 3. Method Interception & AOP (`ServiceMethodAspectHandler`)

Magic-IoC includes built-in annotation-driven AOP without AspectJ bytecode weaving:

```java
public interface ServiceMethodAspectHandler<T extends Annotation> {
    Object proceed(T annotation, Method method, Object[] params, MethodInvocationChain invocationChain) throws Exception;
}
```

### How It Works End-to-End

1. **Declare an aspect handler** as a managed `@Service` (or `@Component`) implementing `ServiceMethodAspectHandler<MyAnnotation>`.
2. During scanning, `ServicesScanningServiceImpl` reflects the generic type argument `MyAnnotation`, finds every overridable method on every service carrying `@MyAnnotation`, binds the handler to that method, and promotes `SINGLETON` services to `ScopeType.PROXY`.
3. During dependency resolution, the aspect handler service is added as a dependency of the target service so it is always instantiated before the target is used.
4. At runtime, `MethodInvocationHandlerImpl.invoke(...)`:
   - Resolves the real `target` instance (`resolveTargetInstance()`).
   - Looks up matching `MethodAspectHandlerDto`s (supporting interface/bridge fallback by method name + parameter types).
   - Builds an onion-layered `MethodInvocationChain` whose innermost link calls `invokeUnwrapped(thisMethod, target, args)`.
   - Executes the outermost aspect handler. Each aspect decides whether to run code before/after `invocationChain.proceed()`, modify the return value, dispatch onto another thread (`@Async`), or short-circuit by throwing an exception (`@PreAuthorize`).
5. **Unwrapped Exceptions**: `invokeUnwrapped` catches Java's reflection `InvocationTargetException` and rethrows `ex.getTargetException()` directly—so domain exceptions (such as Summer's `HttpNotAuthorizedException` or custom business exceptions) arrive intact without reflection wrappers!

---

## 4. The Four Extensibility SPIs (How `@Enable*` Works)

Magic-IoC 3.0 provides **four orthogonal extension points** that combine cleanly to implement Spring-style `@Enable*` annotations and zero-config plugins:

| SPI | When It Runs | Best Used For |
| :--- | :--- | :--- |
| **`@Import({...})`** | Phase 3 (Scanning BFS) | Importing feature `@Service` classes or `ServiceRegistrar`s via `@Enable*` meta-annotations. |
| **`ServiceRegistrar` + `ServiceRegistry`** | Phase 3 (After scanning, before DI resolution) | Programmatically discovering & registering classes, factories, or instances that don't carry `@Service` (e.g., generated MapStruct `*Impl` mappers). |
| **`ServicePostProcessor`** | Phase 5 (During & after instantiation) | Inspecting, wrapping, or registering already-initialized beans (e.g., scanning `@Scheduled` methods and starting background timers). |
| **`MagicPlugin` (`ServiceLoader`)** | Phase 1 (Before scanning) | Zero-code classpath auto-configuration: adding custom annotations, `addAnnotationAlias`, `DependencyResolver`s, or `ServiceRegistrar`s automatically when a JAR is added. |

---

## 5. Real-World Walkthroughs — How Summer 1.4 Uses Magic-IoC 3.0

Every new feature in Summer 1.4 is built purely on top of Magic-IoC 3.0's SPIs—**zero special-casing inside Magic-IoC itself**:

### 5.1 `@EnableMapStruct` (`@Import` + `ServiceRegistrar` + `addAnnotationAlias`)

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import(MapStructServiceRegistrar.class)
public @interface EnableMapStruct {}
```

How all three pieces cooperate:
1. **Alias bridge**: `MagicConfigurationProducer` calls `addAnnotationAlias` for optional `jakarta.inject.Inject → Autowired` and `jakarta.inject.Named → NamedInstance` (loaded via `Class.forName` so Jakarta isn't even a required dependency!).
2. **`@Import` discovery**: User puts `@EnableMapStruct` on their app class → Magic-IoC's BFS imports and instantiates `MapStructServiceRegistrar`.
3. **Programmatic registration**: `MapStructServiceRegistrar.registerServices(...)` scans `scannedClasses` for MapStruct-generated `*Impl` classes across all component models (`default`, `jsr330`, `jakarta`, `jakarta-cdi`)—checking both runtime Jakarta/JSR-330 annotations and the `Lorg/mapstruct/Mapper;` bytecode descriptor on the base interface—and calls `registry.registerClass(candidate)`.
4. **Full DI wiring**: Because `registerClass` runs before Phase 4 (`DependencyResolveService`), mappers using `@Mapper(uses = OtherMapper.class)` have their `@Inject` / `@Autowired` fields or constructors automatically wired by Magic-IoC!

### 5.2 `@EnableAsync` (`@Import` + `ServiceMethodAspectHandler` + `@PreDestroy`)

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import(AsyncAspectHandler.class)
public @interface EnableAsync {}
```

1. `@EnableAsync` imports `AsyncAspectHandler` (`@Service implements ServiceMethodAspectHandler<Async>`).
2. Magic-IoC automatically detects that `AsyncAspectHandler` intercepts `@Async` methods, promotes every service with an `@Async` method to `ScopeType.PROXY`, and wires the AOP chain.
3. On invocation, `AsyncAspectHandler.proceed(...)` captures the caller's read-only `UserDetails`, dispatches `invocationChain.proceed()` on a Java 25 Virtual Thread executor (`summer-async-*`), and returns `null` (for `void`) or a `CompletableFuture<Object>`.
4. On container shutdown (`container.close()`), Magic-IoC invokes `AsyncAspectHandler`'s `@PreDestroy` `close()` method to drain the executor cleanly.

### 5.3 `@EnableScheduling` (`@Import` + `ServicePostProcessor` + `@PreDestroy`)

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import(ScheduledTaskPostProcessor.class)
public @interface EnableScheduling {}
```

1. `@EnableScheduling` imports `ScheduledTaskPostProcessor` (`@Service implements ServicePostProcessor`).
2. During Phase 5, Magic-IoC instantiates `ScheduledTaskPostProcessor`, detects that it implements `ServicePostProcessor`, and runs its `postProcessAfterInitialization(instance, serviceDetails)` across **every** initialized service and `@Bean` in the container.
3. For each zero-arg `@Scheduled(fixedRate / fixedDelay / initialDelay)` method found, it schedules a task (dispatching fixed-rate runs on Virtual Threads) invoking `serviceDetails.getInstance()` (so AOP/proxies on the bean are respected!).
4. On shutdown, `@PreDestroy` cancels every `ScheduledFuture` and shuts down the scheduler daemon cleanly.

### 5.4 `@EnableWebSocket` (`@Import` + `DependencyContainer.getImplementations` + `@PreDestroy`)

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import(WebSocketBootstrap.class)
public @interface EnableWebSocket {}
```

1. `@EnableWebSocket` imports `WebSocketBootstrap` (`@Service`).
2. During Summer startup, `DispatcherSolet` asks the container for `WebSocketBootstrap` (if present) and calls `initialize(dependencyContainer, soletConfig)`.
3. `WebSocketBootstrap` calls `dependencyContainer.getImplementations(WebSocketConfigurer.class)`, collects all user-registered WebSocket handlers and `HandshakeInterceptor`s, wraps interceptors with Summer's `RequestContextHolder`/`UserDetailsContextHolder`, and registers them into `WebSocketEndpointRegistry`.
4. On shutdown, `@PreDestroy` unregisters all endpoints belonging to that application.

---

## 6. Building Your Own `@Enable*` Feature or `MagicPlugin`

### Recipe A — Custom `@Enable*` Annotation (Opt-In)

Suppose you want an `@EnableMetrics` feature that logs execution time of any `@Timed` method:

```java
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Timed {}

@Service
public class TimedAspectHandler implements ServiceMethodAspectHandler<Timed> {
    @Override
    public Object proceed(Timed ann, Method method, Object[] params, MethodInvocationChain chain) throws Exception {
        long start = System.nanoTime();
        try {
            return chain.proceed();
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            System.out.printf("[METRICS] %s.%s took %d ms%n",
                    method.getDeclaringClass().getSimpleName(), method.getName(), ms);
        }
    }
}

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Import(TimedAspectHandler.class)
public @interface EnableMetrics {}
```

Now any application just adds `@EnableMetrics` to its startup class (or any `@Service`/`@BeanConfig` class)—no manual `MagicConfiguration` editing required!

### Recipe B — Zero-Config Library via `MagicPlugin` (`ServiceLoader`)

If you are shipping a reusable Maven library JAR and want Magic-IoC to configure it automatically whenever the JAR is on the classpath:

1. Implement `com.cyecize.ioc.handlers.MagicPlugin`:
   ```java
   public class MyLibraryPlugin implements MagicPlugin {
       @Override
       public void configure(MagicConfiguration config) {
           config.scanning()
                 .addAnnotationAlias(MyExternalInject.class, Autowired.class)
                 .addServiceRegistrar(new MyDynamicClientRegistrar())
                 .addAdditionalScanRoot(MyLibraryPlugin.class);
       }
   }
   ```
2. Register the fully qualified class name in:
   `src/main/resources/META-INF/services/com.cyecize.ioc.handlers.MagicPlugin`
3. Magic-IoC discovers and invokes `configure(...)` automatically during Phase 1 of `MagicInjector.run(...)`.

---

**Back to:** **[Main Handbook Overview](README.md)** | **[Chapter 1 — Bootstrap Pipeline, Scanning, Dependency Graph & Lifecycle](01-container-pipeline-and-di.md)**
