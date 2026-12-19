# Magic-IoC-Container (3.0 — Java 25 LTS)

Lightweight, pure-Java 25 dependency injection & AOP container powering **[Javache & Summer 1.4](https://github.com/Cyecize/Java-Web-Server)**.

> **Complete Architecture & Internals Handbook (Учебник):** Start with [docs/handbook/README.md](docs/handbook/README.md) for visual diagrams and full written explanations of every bootstrap phase, ByteBuddy+Objenesis proxies, `ScopeProvider`, AOP chains, and how Summer 1.4 builds `@Enable*` integrations on Magic-IoC 3.0.

## Maven Repository (`https://mvn.cyecize.fun`)

- **v3.0 (Java 25 LTS):** `com.cyecize:ioc:3.0`
- **v2.0 (Java 11 legacy archive):** `com.cyecize:ioc:2.0`

```xml
<repositories>
    <repository>
        <id>cyecize-releases</id>
        <name>Cyecize Releases</name>
        <url>https://mvn.cyecize.fun/releases</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>com.cyecize</groupId>
        <artifactId>ioc</artifactId>
        <version>3.0</version>
    </dependency>
</dependencies>
```

---

## What's New in 3.0

- **Java 25 LTS & ByteBuddy + Objenesis:** Replaces legacy CGLIB/Javassist (`--add-opens` hackery) with **ByteBuddy 1.17.5 + Objenesis 3.4**, supporting concrete-class proxies without requiring no-arg constructors and executing constructors exactly once.
- **Thread-Safe Container & True Concurrency:** Concurrent `ScopeProvider` SPI for custom scopes (`REQUEST`, `SESSION`, thread-local, etc.), non-mutating `getNewInstance(...)`, atomic proxy reload, and zero spurious `PROTOTYPE` instantiations on unrelated lookups.
- **Spring-Style Extensibility SPIs:**
  - `@Import(...)` meta-annotation enabling `@Enable*` feature annotations (`@EnableMapStruct`, `@EnableWebSocket`, `@EnableAsync`, `@EnableScheduling`).
  - `ServiceRegistrar` for programmatic bean registration (e.g., generated MapStruct mappers).
  - `ServicePostProcessor` (`postProcessBeforeInitialization` / `postProcessAfterInitialization`).
  - `MagicPlugin` bundle SPI + `addAnnotationAlias` (auto-bridging `jakarta.inject.Inject` / `Named` without hard dependencies).
- **`@Primary` & `@Order`:** Deterministic disambiguation and ordered `List<T>` / `Collection<T>` injection.
- **Sibling `@Bean` Topological Ordering:** Intra-config `@Bean` methods depending on one another instantiate cleanly in dependency order regardless of JVM reflection order.
- **`AutoCloseable` Lifecycle:** `DependencyContainer.close()` invokes `@PreDestroy` hooks reliably on shutdown, and AOP `ServiceMethodAspectHandler` receives unwrapped target exceptions.

---

## Quick Start

```java
@Service
public class Application {
    public static void main(String[] args) {
        try (DependencyContainer container = MagicInjector.run(Application.class)) {
            container.getService(MyService.class).run();
        }
    }
}
```

### Supported Annotations

- `@Service`, `@Bean`, `@Autowired`, `@Qualifier`, `@NamedInstance`, `@Nullable`
- `@Primary`, `@Order`, `@Scope` (`SINGLETON`, `PROTOTYPE`, `PROXY`)
- `@PostConstruct`, `@PreDestroy`, `@StartUp`
- `@Import`, `@AliasFor`

---

## Building & Publishing

```bash
# Run unit tests
./mvnw clean test

# Build, test, and publish to https://mvn.cyecize.fun/releases
./mvnw clean deploy
```

Integration test suite: [Magic-IoC-Container-Tests](https://github.com/Cyecize/Magic-IoC-Container-Tests).
