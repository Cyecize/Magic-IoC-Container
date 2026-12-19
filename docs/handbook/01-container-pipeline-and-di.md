# Chapter 1 — Bootstrap Pipeline, Scanning, Dependency Graph & Lifecycle

This chapter walks line-by-line through everything that happens between calling `MagicInjector.run(...)` and closing the `DependencyContainer` on shutdown.

---

## 1. Entry Point: `MagicInjector.run(...)`

`MagicInjector` exposes three overloaded entry points:

```java
// 1. Minimal startup — scans the directory or JAR containing StartupClass
DependencyContainer c1 = MagicInjector.run(MyApp.class);

// 2. Configured startup — scans StartupClass's root + applies MagicConfiguration + invokes @StartUp
DependencyContainer c2 = MagicInjector.run(MyApp.class, configuration);

// 3. Multi-root startup — scans explicit directories/JARs (does not auto-invoke @StartUp)
DependencyContainer c3 = MagicInjector.run(new File[]{ rootDir, pluginJar }, configuration);
```

When `run(File[] startupDirectories, MagicConfiguration configuration)` executes, it performs six tightly orchestrated setup steps:

### Step 1A — Auto-Discovered `MagicPlugin`s (`ServiceLoader`)

Unless explicitly disabled via `configuration.scanning().enableServiceLoaderPlugins(false)`, Magic-IoC runs:

```java
ServiceLoader<MagicPlugin> plugins = ServiceLoader.load(
        MagicPlugin.class,
        configuration.scanning().getClassLoader()
);
for (MagicPlugin plugin : plugins) {
    plugin.configure(configuration);
}
```

Any JAR on the classpath containing `META-INF/services/com.cyecize.ioc.handlers.MagicPlugin` gets a chance to register custom annotations, aliases, `ServiceRegistrar`s, `DependencyResolver`s, `ServicePostProcessor`s, or additional scan directories **before scanning even starts**.

### Step 1B — Late-Bound `DependencyContainer` Self-Proxy

Any `@Service` or `@Bean` can inject `DependencyContainer` directly in its constructor, field, or `@Bean` parameter—even though the `DependencyContainerCached` object does not exist yet while services are being constructed!

Magic-IoC solves this chicken-and-egg problem cleanly:
1. It creates an `AtomicReference<DependencyContainer> containerRef`.
2. It builds a lightweight JDK dynamic proxy (`createContainerSelfProxy(containerRef)`) implementing `DependencyContainer`.
3. It wraps that proxy in a synthetic `ServiceDetails` (`selfDetails`) and passes it into `DependencyResolveServiceImpl`.
4. After all services are instantiated and `new DependencyContainerCached(...)` is constructed, `containerRef.set(container)` binds the real container into the proxy.

> [!NOTE]
> Calling methods on an injected `DependencyContainer` inside a constructor or `@PostConstruct` throws `IllegalStateException("DependencyContainer is not initialized yet.")` because initialization is still in progress. Use it at runtime or inside `@StartUp` (or after `postProcessAfterInitialization`).

### Step 1C — Thread Context ClassLoader & `AliasFinder` Scope

Magic-IoC merges `startupDirectories` with `configuration.scanning().getAdditionalScanDirectories()` into an ordered `LinkedHashSet<File>`. It then runs scanning + instantiation inside:

```java
AliasFinder.withAliases(configuration.scanning().getAnnotationAliases(), () -> {
    locatedClasses.addAll(locateClasses(allDirectories.toArray(new File[0])));
    Set<ServiceDetails> mappedServices = new LinkedHashSet<>(scanningService.mapServices(locatedClasses));
    serviceDetails.addAll(instantiationService.instantiateServicesAndBeans(mappedServices));
    return null;
});
```

- **Thread-scoped aliases (`AliasFinder.withAliases`)**: Programmatic aliases such as `jakarta.inject.Inject → Autowired` live in a `ThreadLocal` cleared in a `finally` block, so two independent containers running in the same JVM never leak aliases into each other.
- **Optional isolated runner thread (`configuration.general().runInNewThread(true)`)**: When enabled, Magic-IoC executes scanning and instantiation on a fresh thread with `runner.setContextClassLoader(configuration.scanning().getClassLoader())`, joins it, and rethrows any startup exception cleanly on the caller thread. Otherwise it temporarily swaps and restores the current thread's TCCL in a `try/finally` block. This is critical in Javache standalone mode where each webapp lives inside its own `URLClassLoader`.

---

## 2. Class Discovery (`DirectoryResolver` & `ClassLocator`)

For each startup root `File`:
1. `DirectoryResolverImpl` inspects the path and classifies it as either `DirectoryType.DIRECTORY` (exploded `target/classes` or webapp `classes/` directory) or `DirectoryType.JAR_FILE` (fat JAR or library `.jar`).
2. `ClassLocatorForDirectory` walks the directory tree recursively for `*.class` files, strips the base path, converts `/` to `.`, and loads each class via the current thread's context `ClassLoader`.
3. `ClassLocatorForJarFile` iterates `JarFile.entries()` for `*.class` entries and loads them similarly.

All discovered `Class<?>` objects are collected into `Set<Class<?>> locatedClasses` and later preserved verbatim in `DependencyContainer.getAllScannedClasses()` (which frameworks like Summer use to inspect non-service classes such as entity models or DTOs if needed).

---

## 3. Annotation Resolution (`AliasFinder`)

Whenever Magic-IoC checks for an annotation (`@Service`, `@Bean`, `@Autowired`, `@Qualifier`, `@NamedInstance`, `@Primary`, `@Order`, `@Scope`, `@Nullable`, `@PostConstruct`, `@PreDestroy`, `@StartUp`), it delegates to `AliasFinder`, which checks **three levels recursively** (with cycle protection):

1. **Programmatic Aliases** (`configuration.scanning().addAnnotationAlias(external, magic)`):
   Bridges third-party annotations you do not own (e.g., Summer registers `jakarta.inject.Inject → Autowired` and `jakarta.inject.Named → NamedInstance` so MapStruct-generated `*Impl` mappers work with zero changes).
2. **`@AliasFor(Target.class)`**:
   Explicit Magic-IoC alias annotation (e.g., `@AliasFor(Service.class)`).
3. **Direct Meta-Annotation Composition**:
   If `@RestController` is annotated with `@Controller`, and `@Controller` is annotated with `@Service` (or registered as a custom service annotation), `AliasFinder` traverses the annotation graph recursively and recognizes `@RestController` as a service automatically.

For `@Import`, `AliasFinder.findAllMetaAnnotations(cls.getAnnotations(), Import.class)` performs a full recursive traversal so multiple `@Enable*` annotations on the same class can each contribute their own `@Import(...)` targets without colliding.

---

## 4. Scanning & Metadata Construction (`ServicesScanningServiceImpl`)

`ServicesScanningServiceImpl.mapServices(Set<Class<?>> locatedClasses)` transforms raw classes into rich `ServiceDetails` descriptors in **four sequential stages**:

```mermaid
flowchart LR
    S1["1. collectImports()
    BFS across locatedClasses +
    additionalClasses for @Import"] --> S2["2. filterServiceClasses()
    Keep concrete @Service classes +
    imported classes + additionalClasses"]
    S2 --> S3["3. buildServiceDetails()
    Constructor, @Autowired fields,
    @PostConstruct/@PreDestroy,
    @Scope, @Primary, @Order, @Beans
    + ServiceDetailsCreated callbacks"]
    S3 --> S4["4. Invoke ServiceRegistrars
    & applyAspectHandlerServices()
    Promote aspected SINGLETON -> PROXY"]
```

### Stage 4.1 — BFS `@Import` Traversal

Starting from all `locatedClasses` and `additionalClasses`:
- Any class annotated directly with `@Import(...)` or meta-annotated with an `@Enable*` annotation carrying `@Import(...)` has its targets inspected.
- If an imported class implements `ServiceRegistrar` (and is concrete), Magic-IoC instantiates it via its no-arg constructor and appends it to `discoveredRegistrars` (deduplicated by class).
- Otherwise, the imported class is added to `importedServiceClasses` **and pushed back onto the BFS queue**—so an imported configuration class can itself carry `@Enable*` or `@Import` annotations transitively!

### Stage 4.2 — Filtering Concrete Service Classes

A class is skipped (`shouldSkipClass`) if it is an interface, enum, annotation, Java `record`, `abstract` class, anonymous/local class, or non-static inner class. Remaining classes enter the container if:
- They match `@Service` or any annotation registered via `addCustomServiceAnnotation(...)` (directly or via `AliasFinder`), OR
- They were explicitly imported via `@Import`, OR
- They were explicitly supplied via `addAdditionalClassesForScanning(...)` (this is how Summer registers built-in framework beans like `Model`, `Principal`, `HttpSecurity`, and the 10 constraint validators even though they live in `summer.jar` outside the user's app package!).

### Stage 4.3 — Building `ServiceDetails` & Discovering `@Bean`s

For each matched service class, `buildServiceDetails(cls, annotation)` extracts:
- **Constructor selection (`findSuitableConstructor`)** — strict 4-step precedence:
  1. First declared constructor annotated with `@Autowired` (or alias like `jakarta.inject.Inject`).
  2. If the class has **only one** declared constructor, use it automatically (no `@Autowired` boilerplate needed—just like Spring!).
  3. Otherwise, the zero-argument declared constructor.
  4. Otherwise, the first `public` constructor (or throw `ServiceInstantiationException`).
- **`@Autowired` fields (`findAutowireAnnotatedFields`)**: walks the class **and all superclasses** up to `Object.class`, marking every matching field accessible.
- **Lifecycle methods**: searches class + superclasses for 0-arg `void` methods annotated with `@PostConstruct` and `@PreDestroy`.
- **Metadata**: `@NamedInstance`, `@Scope` (default `SINGLETON`), `@Primary`, `@Order` (default `Integer.MAX_VALUE`).
- **`@Bean` methods (`findBeans`)**: scans all non-`void`, non-synthetic, non-bridge declared methods matching `@Bean` (or custom bean annotations), building a `ServiceBeanDetails` linked to its `rootService` (with its own `@Scope`, `@NamedInstance`, `@Primary`, `@Order`).
- **Aspect detection (`maybeAddAspectHandlerService`)**: if the class implements `ServiceMethodAspectHandler<A>`, Magic-IoC extracts the generic annotation type `A` via `GenericsUtils.getGenericTypeArguments(...)` and indexes it in `aspectHandlerServices`.
- **`ServiceDetailsCreated` callbacks**: immediately notifies all registered listeners for both the service and every one of its `@Bean`s. *(This is the exact moment Summer's `ComponentScopeHandler` inspects `@Component(lifespan = REQUEST/SESSION)` and attaches `RequestScopeProvider` / `SessionScopeProvider`!)*

### Stage 4.4 — `ServiceRegistrar`s & Aspect Attachment

1. Every `ServiceRegistrar` (from `MagicConfiguration` or `@Import`) runs `registerServices(unmodifiableLocatedClasses, registry, rootConfiguration)`. Anything registered via `registry.registerClass(...)`, `registerInstance(...)`, or `registerFactory(...)` also triggers `maybeAddAspectHandlerService` and `ServiceDetailsCreated` callbacks.
2. Finally, `applyAspectHandlerServices` scans every overridable method (non-`static`, non-`private`, non-`final`) across every `ServiceDetails` class hierarchy. If a method carries an annotation matched by a registered `ServiceMethodAspectHandler`:
   - The handler is recorded in `service.getMethodAspectHandlers()`.
   - If the service's scope was `SINGLETON`, Magic-IoC **automatically promotes it to `ScopeType.PROXY`** so the proxy intercepts calls and runs the aspect chain.

---

## 5. Dependency Graph & Topological Sort (`DependencyResolveServiceImpl`)

Before a single service is instantiated, `DependencyResolveServiceImpl.resolveDependencies(...)` builds a complete dependency order via **Depth-First Search (DFS)**:

1. **Order of edges visited for each service `S`**:
   - First, any `ServiceMethodAspectHandler` services attached to `S`'s methods.
   - Second, `S`'s constructor parameters (`EnqueuedServiceDetails.getConstructorParams()`).
   - Third, `S`'s `@Autowired` fields (`EnqueuedServiceDetails.getFieldDependencies()`).
   - Fourth, parameters of every `@Bean` method declared inside `S` (ignoring self-references to `S` itself; sibling `@Bean` dependencies are handled during instantiation).
2. **Circular dependency detection**:
   `serviceTrace` tracks the active DFS recursion stack. If DFS reaches a service already present in `serviceTrace`, it throws `CircularDependencyException` with a visual ASCII loop showing the exact cycle:
   ```text
   Circular dependency found!
   ↓<----↑
   ↓     ↑ class com.example.ServiceA
   ↓     ↑ class com.example.ServiceB
   ↓---->↑
   ```
3. **Parameter resolution precedence (`resolveParameter`)**:
   For each constructor parameter, `@Autowired` field, or `@Bean` parameter:
   1. Check `@Nullable` → sets `required = false`.
   2. **If `@Qualifier("name")` is present**: look up the service or `@Bean` matching both assignable type and case-insensitive `instanceName`. If missing and `@Nullable`, inject `null` cleanly (do **not** fall back to an unnamed service!). If missing and required, throw `ServiceInstantiationException`.
   3. **If type is `DependencyContainer`**: bind the late-bound self-proxy (`selfContainerService`).
   4. **If type is a `Collection<T>` (`List<T>`, `Set<T>`, etc.)**: create `DependencyParamCollection` containing *all* compatible services and `@Bean`s. At instantiation time, `DependencyParamCollection.getInstance()` sorts them by `Comparator.comparingInt(ServiceDetails::getOrder)`! If zero matches exist, try custom `DependencyResolver`s; otherwise inject an empty collection cleanly.
   5. **Single service lookup**: find all compatible services & `@Bean`s (`DependencyParamUtils.findAllCompatibleServices`):
      - 1 match → bind it.
      - Multiple matches → if **exactly one** is marked `@Primary`, bind it; otherwise fail fast with an ambiguity error listing all candidates.
      - 0 matches → try registered `DependencyResolver` plugins (e.g., Summer's `ConfigurationDependencyResolver` for `@Configuration("prop.key")` values).
      - Still unresolved → `null` if `@Nullable`, otherwise throw `ServiceInstantiationException`.
4. **Post-order emission**: once all dependencies of `S` are visited, `S` is appended to `resolvedDependencies`—guaranteeing every dependency appears strictly before every dependent.

> [!IMPORTANT]
> **No spurious `PROTOTYPE` creation during matching:** `DependencyParamUtils.isServiceCompatible(...)` checks `serviceDetails.getServiceType()`, `getActualInstance()`, and `getProxyInstance()` directly—it **never** calls `getInstance()`, which would wastefully instantiate and discard `PROTOTYPE` beans on unrelated container lookups.

---

## 6. Instantiation, Sibling `@Bean` Ordering & Post-Processors (`ServicesInstantiationServiceImpl`)

Walking `enqueuedServiceDetails` in topological order:

### 6.1 Service Creation
1. Resolved constructor & field `DependencyParam` lists are saved on `ServiceDetails` (so `PROTOTYPE`, `ScopeProvider`, and `reload()` can recreate fresh instances later with the exact same wiring!).
2. **If `serviceDetails.getScopeProvider() != null`**:
   Magic-IoC **does not instantiate** the service at startup—there is no active HTTP request or session yet! Instead, it creates only the proxy shell (`ProxyUtils.createProxyInstance(serviceDetails)`).
3. **Otherwise** (normal `SINGLETON`, `PROTOTYPE`, or non-scoped `PROXY`):
   - If no pre-built instance was already provided (`registerInstance`), `ObjectInstantiationUtils.createNewInstance(...)`:
     - Calls `instanceFactory.get()` (if registered via `ServiceRegistry.registerFactory`) OR invokes `targetConstructor.newInstance(constructorParams)`.
     - Injects all `@Autowired` fields.
     - Invokes `@PostConstruct` (if present).
   - Runs `ServicePostProcessor.postProcessBeforeInitialization(instance, serviceDetails)` for every currently active post-processor (skipping post-processors themselves).
   - Stores `serviceDetails.setInstance(instance)`.
   - If `scopeType == ScopeType.PROXY`, builds the ByteBuddy/JDK proxy shell wrapping `serviceDetails`.

### 6.2 Intra-Class Sibling `@Bean` Topological Ordering

Because Java's `Class.getDeclaredMethods()` returns methods in **arbitrary JVM order**, a `@BeanConfig` class like:

```java
@BeanConfig
public class SecurityBeans {
    @Bean
    public AuthService authService(PasswordEncoder encoder) {
        return new AuthService(encoder);
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptEncoder();
    }
}
```

would fail randomly if `authService()` ran before `passwordEncoder()`.

`ServicesInstantiationServiceImpl.registerBeans(...)` solves this with a dedicated per-class **DFS topological sort** (`instantiateBeanTopologically`):
- Tracks `siblingBeans`, `visiting`, and `instantiated` using `IdentityHashMap` sets.
- Before invoking any `@Bean` method, it recurses into any sibling `ServiceBeanDetails` referenced by its parameters (both single and `Collection<T>` parameters).
- If two sibling `@Bean` methods depend on each other, it immediately throws `BeanInstantiationException("Circular @Bean dependency detected...")`.
- Supports `ScopeProvider` proxies on `@Bean` methods too (`ProxyUtils.createBeanProxyInstance`), failing fast if a scoped `@Bean` returns a `final` class or Java `record`.

### 6.3 Two-Phase `ServicePostProcessor` Execution

Post-processors can be registered either programmatically (`configuration.instantiations().addServicePostProcessor(...)`) **or** discovered automatically as normal `@Service` / `@Bean` classes implementing `ServicePostProcessor` (like Summer's `ScheduledTaskPostProcessor` imported via `@EnableScheduling`).

1. **`postProcessBeforeInitialization`**: runs immediately as each service/bean is constructed for all post-processors active at that point.
2. **`postProcessAfterInitialization`**: runs in a dedicated **second pass** across *all* instantiated non-scoped services and `@Bean`s once every discovered `ServicePostProcessor` has been collected—guaranteeing that a `@Service` post-processor sees **every** service in the container regardless of instantiation order!

---

## 7. Runtime Container (`DependencyContainerCached` & Lifecycle)

Once startup completes, `MagicInjector` returns a `DependencyContainerCached` (subclass of `DependencyContainerInternal`):

### Lock-Free Cached Lookups
- `getServiceDetails(type, name)` caches results in a `ConcurrentHashMap<ServiceKey, Optional<ServiceDetails>>` (using a lowercase normalized `instanceName` record key).
- `getImplementations(type)` and `getServicesByAnnotation(annType)` cache immutable lists in `ConcurrentHashMap`s.
- Lookup priority on uncached `findServiceDetails`: returns the first matching `@Primary` service immediately; otherwise falls back to the first compatible service.

### `PROTOTYPE` Memory Hygiene
When a `PROTOTYPE` service or `@Bean` is requested via `getService(...)`:
- On the very first call (`instanceRequested.compareAndSet(false, true)`), Magic-IoC hands off the startup instance and immediately sets `this.instance = null` so the container never pins a stale prototype instance in memory.
- Every subsequent call allocates a fresh instance via `ObjectInstantiationUtils.createNewInstance(...)` (without mutating `serviceDetails.instance`).
- If the `PROTOTYPE` has method aspects, each fresh instance is wrapped in a lightweight per-instance proxy sharing the **single cached ByteBuddy proxy class** (zero Metaspace growth; see Chapter 2).

### Non-Mutating `getNewInstance(...)`
`container.getNewInstance(type)` always constructs a brand-new instance (running constructor, `@Autowired` fields, and `@PostConstruct`) **without mutating** `serviceDetails.instance`. Multiple threads can call `getNewInstance(...)` concurrently on the same type with zero interference (Summer uses this in `ObjectValidationServiceImpl` for constraint validators).

### Atomic `reload(...)` & `update(...)`
```java
final Object newInstance = this.createFreshInstance(serviceDetails);
final Object oldInstance;
synchronized (serviceDetails) {
    oldInstance = serviceDetails.getActualInstance();
    serviceDetails.setInstance(newInstance);
}
if (oldInstance != null && oldInstance != newInstance) {
    ObjectInstantiationUtils.invokePreDestroy(serviceDetails, oldInstance);
}
```
Notice the sequence:
1. The new instance is constructed **first**, outside the lock.
2. The reference swap happens **atomically** under `synchronized (serviceDetails)` — concurrent readers calling through a `PROXY` never observe a transient `null` window!
3. `@PreDestroy` runs on `oldInstance` **after** the swap completes.

### Graceful Shutdown (`AutoCloseable.close()`)
`DependencyContainer` implements `AutoCloseable`. Calling `container.close()` iterates all managed services and beans in **reverse initialization order**, atomically clears each non-`PROTOTYPE` instance, and invokes its `@PreDestroy` method (catching exceptions per bean so one failing cleanup hook never skips the remaining services). In Summer 1.4, `DispatcherSolet.destroy()` closes the container, cleanly shutting down `@EnableAsync` executors, `@EnableScheduling` timers, and `@EnableWebSocket` registrations.

---

**Next:** **[Chapter 2 — ByteBuddy+Objenesis Proxies, Custom Scopes, AOP & `@Enable*` Plugins](02-proxies-scopes-aop-and-enable-plugins.md)**
