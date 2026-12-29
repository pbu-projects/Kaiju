# Kaiju Style Guide

Where this guide does not state a specific decision, follow the [Google Java Style Guide](https://google.github.io/styleguide/javaguide.html). See [AGENTS.md](AGENTS.md) for a quick contributor index, the [Glossary](docs/glossary.md) for domain terms, and [Architecture Decision Records](docs/adr/README.md) for key design decisions.

---

## 1. Naming Conventions

Name classes, methods, and files so anyone can tell what they do without opening them.

* **No `Impl` suffixes:**
  * For new services with one implementation, use a concrete `@Singleton` class without an interface (for example, `AuthorizationService`, `BoundaryIngestionService`).
  * Only add an interface and a `Default<Name>` class when you need multiple implementations or a clear test boundary. Existing `Default*Service` classes (such as `DefaultUserService` and `DefaultShiftService`) predate this rule and stay for their existing interfaces.
* **No `Dto`, `Utils`, or `Helper` suffixes:**
  * Name read models and value records after what they represent (`Coordinates`, `CoveringRegion`).
  * Name HTTP request payloads `<Action><Entity>Request` (for example, `CreateUserRequest`, `UpdateUserRoleRequest`), not `*Command`, and keep them inside their feature package.
  * Name utility classes after what they provide (`PageRequests` instead of `PageableUtils`).
* **Package Layout by Feature:** Organize code into feature packages (`project`, `location`, `shift`, `tag`, `signup`, `organization`, `region`, `boundary`, `moderation`, `user`, `audit`, `notification`, `plan`, `savedproject`, `security`) and keep each feature's entities, `*Request` and `*Response` records, view models, enums, and validators together inside the feature package (see [ADR 0002](docs/adr/0002-restructure-existing-packages-by-feature.md)). Put small cross-feature helpers in `lol.pbu.kaiju.shared`, and keep framework wiring in `config`, `converter`, and `serde`. Keep helpers [package-private](https://docs.oracle.com/javase/tutorial/java/javaOO/accesscontrol.html) (visible only inside their own package) by default, and add a short `package-info.java` to each main feature and `shared` package.
* **Spell out non-obvious abbreviations:**
  * Prefer `IdentityProviderRoleMapper` over `IdpRoleMapper`.
  * Standard, well-known abbreviations are fine when they are clearer (for example, `UsSyncResult`).
* **Rename when scope grows:**
  * If a class outgrows its original feature, rename it to match its full job (for example, `AuthorizationService` instead of `ProjectSecurityService`, `PermissionQueryRepository` instead of `SecurityQueryRepository`).
* **Plainspoken identifiers and comments:**
  * Avoid wordy academic buzzwords in class, method, variable, and test names.
  * Skip comments when the code is clear on its own. When a comment is needed to explain *why*, keep it brief and direct, and never use em dashes.

---

## 2. Import Standards

* **No Wildcard Imports:** Wildcard imports (`import foo.bar.*`) are not allowed (Google Java Style §3.3.1).
* **No Inline FQDNs / FQCNs:** Never write fully qualified class names (such as `java.util.List`, `jakarta.validation.constraints.NotNull`, or `org.slf4j.Logger`) inline inside Java or Groovy code bodies, method signatures, return types, fields, or annotations.
* **Always Declare Explicit Imports:** Declare explicit `import` statements at the top of every file.
* **Name Collisions Exception:** Only use a fully qualified name inline when two imported types in the same file have the same simple name (such as `java.util.Date` vs `java.sql.Date`).

---

## 3. Quality & Reliability Standards (SonarClean)

* **Functional Idioms:** Prefer Java Streams and method references over imperative loops when transforming, filtering, or aggregating collections.
* **Thread-Safety & Lifecycle:** Avoid unmanaged `ThreadLocal` allocations in singleton beans (Sonar rule `java:S5164`). Prefer lightweight direct instantiation or managed container lifecycles.
* **Control Flow:** Avoid nested ternary operators (Sonar rule `java:S3358`) and collapsible nested `if` statements (Sonar rule `java:S1066`).
* **Null Safety:** Use [JSpecify](https://jspecify.dev/) nullability annotations (`org.jspecify.annotations.Nullable` and `org.jspecify.annotations.NonNull`) in all new and updated code instead of `io.micronaut.core.annotation.Nullable` or `io.micronaut.core.annotation.NonNull`. Return empty collections or empty arrays rather than `null` from query and builder methods.
* **Serialization (`Micronaut Serde`, No `jackson-databind`):** Never use `jackson-databind` or `com.fasterxml.jackson.databind.ObjectMapper` in `src/main/`. Use `io.micronaut.serde.ObjectMapper`, `@Serdeable`, and Jackson annotations supported at compile time by `micronaut-serde-jackson` (such as `@JsonInclude(NON_NULL)`) so serialization stays reflection-free for AOT and GraalVM native builds.

---

## 4. Testing Conventions

* **One Behavior Per Test & Plain 8th-Grade English:** Each test method must test only one behavior so any failure points directly to what broke. Keep one `when:` and one `then:` (or a single `expect:`) per test, with no stacked `and:` blocks or chained `when:`/`then:` steps testing extra actions. Use Spock `@Unroll` and `where:` data-driven tables when checking multiple inputs for the same behavior, and write test names and `given:`/`when:`/`then:` labels in plain 8th-grade English without technical jargon.
* **Data-Driven Combinations:** When a Spock `where:` block tests more than a couple of values across two or more variables, use Groovy `combinations()` (for example, `[roles, statuses].combinations()`) instead of large hand-maintained tables.
* **Assertions:** Use Spock `verifyAll` blocks when checking multiple fields or conditions on an object or response. Never write loose consecutive assertions on the same target.
* **Real Containers Over Mocks:** Prefer full HTTP pipeline integration tests against live PostgreSQL + PostGIS Testcontainers over mocking repositories or services.
* **Never Fix Failing Tests by Weakening Them:** Fix the underlying code bug rather than deleting or relaxing a failing test, unless requirements explicitly changed.
* **Fixtures & Journeys:** See [Testing Guidelines](TESTING.md) for data builders, personas, and spatial test rules.
