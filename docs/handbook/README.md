# Magic-IoC-Container 3.0 — Complete Architecture & Internals Handbook (Учебник)

Welcome to the **Magic-IoC-Container 3.0 Handbook**. This textbook explains every layer of Magic-IoC from `MagicInjector.run(...)` to runtime method dispatch—how classes are discovered, how dependencies are resolved and topologically ordered, how Java 25 ByteBuddy + Objenesis proxies work without `--add-opens`, how custom scopes (`REQUEST`, `SESSION`) achieve zero-lock concurrency, and how Spring-style `@Enable*` integrations are built on top of four clean SPIs.

Magic-IoC is intentionally small (~65 source files, zero heavy runtime bloat) so you can read the entire container in an afternoon and understand **every line** powering **[Javache & Summer 1.4](https://github.com/Cyecize/Java-Web-Server)** or any standalone Java 25 application.

---

## Chapters

1. **[Main Overview & Quick Reference](README.md)** *(this document)* — Architecture map, full bootstrap & runtime pipeline, annotation & scope reference, 2.0 → 3.0 evolution, and Spring Core comparison.
2. **[Chapter 1 — Bootstrap Pipeline, Scanning, Dependency Graph & Lifecycle](01-container-pipeline-and-di.md)** — `MagicInjector`, directory/JAR scanning, `AliasFinder`, `@Import` BFS, constructor & `@Bean` discovery, DFS topological sort & cycle detection, sibling `@Bean` ordering, `DependencyContainerCached`, atomic `reload()`/`update()`, and `AutoCloseable` `@PreDestroy`.
3. **[Chapter 2 — ByteBuddy+Objenesis Proxies, Custom Scopes, AOP & `@Enable*` Plugins](02-proxies-scopes-aop-and-enable-plugins.md)** — `ClassValue` proxy caching, `ScopeProvider` SPI, `ServiceMethodAspectHandler` AOP chains, `ServiceRegistrar`, `ServicePostProcessor`, `MagicPlugin`, `addAnnotationAlias`, and real-world walkthroughs of Summer's `@EnableMapStruct`, `@EnableAsync`, `@EnableScheduling`, and `@EnableWebSocket`.

---

## 1. The Big Picture — Full Container Pipeline

Every Magic-IoC container goes through **seven deterministic phases** during startup, after which the returned `DependencyContainer` operates completely lock-free for normal lookups and scoped proxy invocations:

```mermaid
flowchart TD
    A["MagicInjector.run(StartupClass, MagicConfiguration)"] --> B["Phase 1: ServiceLoader (MagicPlugin)
    (if serviceLoaderPluginsEnabled)"]
    B --> C["Phase 2: Class Discovery
    DirectoryResolverImpl + ClassLocator
    (Directory or JAR + additionalScanDirectories)"]
    C --> D["Phase 3: ServicesScanningServiceImpl.mapServices()
    1. BFS @Import / @Enable* -> classes + ServiceRegistrars
    2. Filter @Service / meta-annotations + additionalClasses
    3. Build ServiceDetails + @Bean methods + ServiceDetailsCreated callbacks
    4. Invoke ServiceRegistrars (ServiceRegistry)
    5. Match ServiceMethodAspectHandlers -> auto-promote SINGLETON to PROXY"]
    D --> E["Phase 4: DependencyResolveServiceImpl.resolveDependencies()
    DFS topological sort across constructor, @Autowired fields,
    aspect handlers, and @Bean params + Cycle detection"]
    E --> F["Phase 5: ServicesInstantiationServiceImpl
    1. Instantiate services & sibling @Beans in topological order
    2. Inject @Autowired fields & call @PostConstruct
    3. Wrap PROXY / ScopeProvider beans via ByteBuddy + Objenesis / JDK Proxy
    4. Run ServicePostProcessor (Before + After Initialization)"]
    F --> G["Phase 6: DependencyContainerCached
    Bind late-bound DependencyContainer self-proxy"]
    G --> H["Phase 7: Invoke @StartUp method on StartupClass
    (resolving @StartUp parameters from container)"]
    H --> I["Runtime: Lock-Free Lookups & Proxy Dispatch
    getService / getNewInstance / ScopeProvider / AOP / reload / close"]
```

### Why Magic-IoC Is Easy to Reason About

Unlike massive containers with dozens of hidden bean-factory post-processor stages, Magic-IoC separates **metadata discovery** (`ServicesScanningService`), **graph resolution** (`DependencyResolveService`), **object creation** (`ServicesInstantiationService`), and **runtime lookup** (`DependencyContainerCached`) into four self-contained services with a single shared descriptor model: `ServiceDetails` (and its subclass `ServiceBeanDetails` for `@Bean` factory methods).

---

## 2. Package & Class Anatomy

Every class in `com.cyecize.ioc` has one focused responsibility:

| Package | Key Classes | Responsibility |
| :--- | :--- | :--- |
| `com.cyecize.ioc` | `MagicInjector` | Static entry points (`run(Class<?>)`, `run(Class<?>, MagicConfiguration)`, `run(File[], MagicConfiguration)`), `ServiceLoader<MagicPlugin>` bootstrap, `DependencyContainer` self-proxy wiring, optional runner thread/TCCL setup, and `@StartUp` invocation. |
| `com.cyecize.ioc.config` | `MagicConfiguration`, `ScanningConfiguration`, `InstantiationConfiguration`, `GeneralConfiguration` | Fluent builder configuration split into scanning (`addCustomServiceAnnotation`, `addAnnotationAlias`, `addServiceRegistrar`, `addServiceDetailsCreatedCallback`, `addAdditionalScanRoot`, `setClassLoader`), instantiation (`addProvidedServices`, `addDependencyResolver`, `addServicePostProcessor`), and general (`runInNewThread`). |
| `com.cyecize.ioc.services` | `DirectoryResolverImpl`, `ClassLocatorForDirectory`, `ClassLocatorForJarFile` | Resolves startup directories or `.jar` files and loads `Class<?>` entries using the configured `ClassLoader`. |
| `com.cyecize.ioc.services` | `ServicesScanningServiceImpl` | Turns raw `Set<Class<?>>` into `Set<ServiceDetails>`: collects `@Import`/`@Enable*`, filters service classes, discovers constructors/`@Autowired` fields/`@Bean` methods/`@PostConstruct`/`@PreDestroy`/`@Primary`/`@Order`, invokes `ServiceRegistrar`s, and binds `ServiceMethodAspectHandler`s. |
| `com.cyecize.ioc.services` | `DependencyResolveServiceImpl` | DFS topological ordering of all dependencies (including aspect handlers and `@Bean` parameters), circular dependency detection, `@Qualifier`/`@Primary`/`@Nullable`/`DependencyResolver` resolution. |
| `com.cyecize.ioc.services` | `ServicesInstantiationServiceImpl` | Instantiates services in dependency order, topologically instantiates sibling `@Bean` methods within the same class, creates ByteBuddy/JDK proxies, and runs `ServicePostProcessor` hooks. |
| `com.cyecize.ioc.services` | `DependencyContainer`, `DependencyContainerInternal`, `DependencyContainerCached` | Runtime container API (`AutoCloseable`): lock-free cached metadata lookups, `getService`, non-mutating `getNewInstance`, atomic `reload`/`update`, `getImplementations`, `getServicesByAnnotation`, and reverse-order `close()`. |
| `com.cyecize.ioc.models` | `ServiceDetails`, `ServiceBeanDetails`, `DependencyParam`, `DependencyParamCollection`, `EnqueuedServiceDetails`, `MethodInvocationHandlerImpl`, `InvocationHandlerImpl` | Core runtime metadata, instance/proxy holders, `@Order`-sorted collection parameter resolution, and the unified proxy/AOP invocation dispatcher. |
| `com.cyecize.ioc.utils` | `ProxyUtils`, `ObjectInstantiationUtils`, `AliasFinder`, `DependencyParamUtils`, `AnnotationUtils`, `GenericsUtils`, `CollectionUtils` | ByteBuddy + Objenesis `ClassValue`-cached proxy factory, reflection instantiation + `@PostConstruct`/`@PreDestroy`, recursive annotation alias matching, and safe type compatibility checks. |
| `com.cyecize.ioc.handlers` | `ScopeProvider`, `ServiceRegistrar`, `ServiceRegistry`, `ServicePostProcessor`, `ServiceMethodAspectHandler`, `MethodInvocationChain`, `DependencyResolver`, `MagicPlugin` | Public extension SPIs used by frameworks (Summer 1.4) and third-party plugins. |
| `com.cyecize.ioc.events` | `ServiceDetailsCreated` | Callback fired immediately after each `ServiceDetails` (and `ServiceBeanDetails`) is created during scanning—used by Summer's `ComponentScopeHandler` to attach `ScopeProvider`s. |

---

## 3. Complete Annotations & Scopes Reference

### Core Annotations (`com.cyecize.ioc.annotations`)

| Annotation | Target | Purpose |
| :--- | :--- | :--- |
| `@Service` | Class | Marks a concrete class as a container-managed service. Also works transitively via meta-annotations (e.g., Summer's `@Component`, `@Controller`, `@RestController`, `@BeanConfig`). |
| `@Bean` | Method | Declares a factory method inside a managed service/config class. Method parameters are injected by Magic-IoC just like constructors, including sibling `@Bean`s from the same class. |
| `@Autowired` | Constructor, Field | Explicitly selects a constructor (when multiple exist) or marks a field for injection (including inherited fields from superclasses). Also bridged automatically from `jakarta.inject.Inject` / `javax.inject.Inject` when aliased. |
| `@Qualifier("name")` | Parameter, Field | Disambiguates among multiple implementations by matching `@NamedInstance("name")` (case-insensitive). |
| `@NamedInstance("name")` | Class, `@Bean` method | Assigns a logical name to a service or bean for `@Qualifier` lookup. |
| `@Primary` | Class, `@Bean` method | Marks the default implementation when multiple compatible services exist and no `@Qualifier` is specified. |
| `@Order(int)` | Class, `@Bean` method | Controls deterministic ordering when injecting `List<T>` / `Collection<T>` (lower value = earlier; default `Integer.MAX_VALUE`). |
| `@Nullable` | Parameter, Field | Marks a dependency optional (`null` if missing instead of throwing `ServiceInstantiationException`; when combined with a missing `@Qualifier`, yields `null` cleanly rather than falling back to another bean). |
| `@Scope(ScopeType)` | Class, `@Bean` method | Sets the lifecycle scope (`SINGLETON`, `PROTOTYPE`, or `PROXY`). Defaults to `SINGLETON`. |
| `@PostConstruct` | Method (`void`, 0 params) | Invoked immediately after constructor & `@Autowired` field injection (searched up the superclass hierarchy). |
| `@PreDestroy` | Method (`void`, 0 params) | Invoked during `DependencyContainer.close()` (in reverse initialization order) or when `reload()`/`update()` replaces an instance. |
| `@StartUp` | Method (`void`, any DI params) | Entry hook on the `startupClass` passed to `MagicInjector.run(StartupClass)`—invoked once the container is fully wired. |
| `@Import({...})` | Class, Annotation | Imports additional service classes or `ServiceRegistrar` implementations directly or transitively via `@Enable*` meta-annotations. |
| `@AliasFor(Target.class)` | Annotation | Declares that a custom annotation acts as an alias for a Magic-IoC annotation (also supports direct meta-annotation composition). |

### Built-In Scopes (`ScopeType`) + Pluggable `ScopeProvider`

| Scope | How Instances Are Created | Thread Safety & Use Case |
| :--- | :--- | :--- |
| `SINGLETON` *(default)* | Created once at startup; exact same instance returned everywhere. | Best for stateless services, repositories, mappers, config beans. |
| `PROTOTYPE` | Fresh instance created on every injection point or `getService(...)` call. Initial startup instance is released on first hand-off so it is never leaked. | Stateful per-use objects (e.g., Summer's 10 constraint validators). |
| `PROXY` | A single ByteBuddy (class) or JDK (interface) proxy object is injected everywhere. Every method call delegates to `ServiceDetails.resolveTargetInstance()` and runs any `ServiceMethodAspectHandler` chain. | Enables AOP (`@PreAuthorize`, `@Async`), hot-reloading (`container.reload(...)`), and—when paired with a `ScopeProvider`—concurrent `REQUEST` and `SESSION` scopes. |
| `PROXY` + `ScopeProvider` | No global instance is stored in `ServiceDetails.instance`. On every method call through the proxy, `ScopeProvider.get(serviceDetails, objectFactory)` resolves the instance for the **current thread/request/session**. | Summer 1.4's `HttpSoletRequest`, `HttpSoletResponse`, `HttpSession`, `Model`, `BindingResult`, `Principal`, `RedirectAttributes`, and `@Service(lifespan = SESSION)` beans. |

---

## 4. What Changed from Magic-IoC 2.0 → 3.0

Magic-IoC 3.0 preserves the familiar `MagicInjector.run(...)` and `DependencyContainer` programming model while removing every Java 11/single-threaded limitation:

| Area | Magic-IoC 2.0 (Java 11) | Magic-IoC 3.0 (Java 25 LTS) |
| :--- | :--- | :--- |
| **Proxy Engine** | Javassist / CGLIB (`--add-opens java.base/java.lang=ALL-UNNAMED` fragility, invoked real constructor when creating proxy shell). | **ByteBuddy 1.17.5 + Objenesis 3.4** with `ClassValue`-cached proxy classes and `MethodHandles.privateLookupIn`—zero `--add-opens`, supports concrete classes without no-arg constructors, constructor runs **once**. |
| **Scoped Concurrency** | Frameworks (Summer 1.3) had to call `container.update(...)` globally per request under a `synchronized` lock. | First-class **`ScopeProvider` SPI**: proxies delegate per-invocation to thread-local/session storage with **zero global mutation and zero locks**. |
| **Extensibility** | Only `addCustomServiceAnnotation`, `DependencyResolver`, `ServiceDetailsCreated`. | Added **`@Import` / `@Enable*`**, **`ServiceRegistrar` + `ServiceRegistry`**, **`ServicePostProcessor`**, **`MagicPlugin`** (`ServiceLoader`), and **`addAnnotationAlias`**. |
| **Disambiguation & Ordering** | `@Qualifier` only; collection injection order was nondeterministic. | Added **`@Primary`** and **`@Order`** (deterministic sorted `List<T>`/`Collection<T>` injection). |
| **Sibling `@Bean` Methods** | Depended on JVM reflection ordering (`getDeclaredMethods()`). | **DFS topological sort** within each config class with circular `@Bean` detection. |
| **AOP Exceptions** | Wrapped in `InvocationTargetException` or raw reflection wrappers. | `MethodInvocationHandlerImpl.invokeUnwrapped` unwraps target exceptions cleanly for both callers and aspects. |
| **Runtime Safety** | `isServiceCompatible` could accidentally trigger `PROTOTYPE` creation; `reload()` cleared instance before creating replacement; no container `close()`. | Side-effect-free compatibility checks; **atomic `reload()`/`update()` swap** before `@PreDestroy`; `DependencyContainer` extends **`AutoCloseable`** with reverse-order `@PreDestroy`; `DependencyContainer` itself is injectable anywhere. |

---

## 5. Magic-IoC 3.0 vs. Spring Framework Core (`spring-context`)

If you already know Spring Core, every Magic-IoC 3.0 concept maps directly onto a Spring counterpart—without XML, classpath-scanning magic, or 50+ internal post-processors:

| Responsibility | Spring Framework Core | Magic-IoC 3.0 |
| :--- | :--- | :--- |
| Bootstrap entry | `SpringApplication.run(...)` / `AnnotationConfigApplicationContext` | `MagicInjector.run(StartupClass.class, config)` |
| Container API | `ApplicationContext` / `BeanFactory` | `DependencyContainer` (`DependencyContainerCached`) |
| Stereotype & meta-annotations | `@Component`, `@Service`, `@AliasFor` | `@Service`, `@AliasFor`, direct meta-annotation composition, `addAnnotationAlias(...)` |
| Factory methods | `@Configuration` + `@Bean` | Any `@Service` (or custom stereotype like `@BeanConfig`) + `@Bean` |
| Disambiguation / ordering | `@Qualifier`, `@Primary`, `@Order`, `@Nullable` | `@Qualifier` + `@NamedInstance`, `@Primary`, `@Order`, `@Nullable` |
| Lifecycle callbacks | `@PostConstruct`, `@PreDestroy`, `ApplicationRunner` | `@PostConstruct`, `@PreDestroy` (via `container.close()`), `@StartUp` |
| Feature enablement | `@Enable*` + `@Import(ImportBeanDefinitionRegistrar)` | `@Enable*` + `@Import(ServiceRegistrar / @Service)` |
| Bean post-processing | `BeanPostProcessor` | `ServicePostProcessor` (`postProcessBeforeInitialization` / `postProcessAfterInitialization`) |
| Auto-configuration modules | `AutoConfiguration.imports` | `ServiceLoader<MagicPlugin>` (`META-INF/services/com.cyecize.ioc.handlers.MagicPlugin`) |
| Custom scopes | `org.springframework.beans.factory.config.Scope` + Scoped Proxy | `ScopeProvider` attached via `ServiceDetailsCreated` + ByteBuddy/JDK Proxy |
| Method AOP | Spring AOP / AspectJ `@Around` | `ServiceMethodAspectHandler<A extends Annotation>` |

---

## Where to Go Next

- Read **[Chapter 1 — Bootstrap Pipeline, Scanning, Dependency Graph & Lifecycle](01-container-pipeline-and-di.md)** to trace every step from `.class` discovery to `close()`.
- Read **[Chapter 2 — ByteBuddy+Objenesis Proxies, Custom Scopes, AOP & `@Enable*` Plugins](02-proxies-scopes-aop-and-enable-plugins.md)** to see how proxies, `ScopeProvider`, AOP, and Summer's `@Enable*` integrations actually work under the hood.
