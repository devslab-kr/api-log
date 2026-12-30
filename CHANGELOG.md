# Changelog

The full changelog with anchored links is published at
**<https://api-log.devslab.kr/changelog/>** ([한국어](https://api-log.devslab.kr/ko/changelog/)).

The source of truth for the entries below is [docs/changelog.md](docs/changelog.md) — please update there.

## [Unreleased]

## [3.1.0] — The starter stops replacing your JPA scan, executor and Jackson modules

Fixes for problems found in a review of 3.0.1. Several of them change
behaviour that an application may have come to rely on; those are listed first
with what to do about each.

### Behaviour changes — read before upgrading

- **JPA: the starter no longer applies `@EntityScan` and
  `@EnableJpaRepositories`.** Those two annotations on the JPA
  auto-configuration switched off Spring Boot's defaults for the whole
  application: your entities were no longer found without your own
  `@EntityScan`, and your repositories were no longer created without your own
  `@EnableJpaRepositories`. The starter now adds only `ApiLogEntity` (appended
  to your managed types) and an `ApiLogRepository` bean.
  *Migration:* nothing to change in most applications, but check what Spring
  Boot now finds. Its default scanning is active again, so `@Entity` classes
  and Spring Data repository interfaces under your application's package that
  were not registered while the starter's annotations were in effect are
  discovered now: repository beans are created for them, and their tables are
  validated or created according to `spring.jpa.hibernate.ddl-auto`. If some of
  them must stay out (they belong to another persistence unit, for example),
  declare your own `@EntityScan` / `@EnableJpaRepositories`. If you added
  `kr.devslab.apilog...` packages to your own scan annotations as a workaround,
  they keep working (the starter backs off when `ApiLogRepository` is already
  defined) and can be removed. Scan annotations you added only because of this
  problem can be removed too. An application with several
  `PersistenceManagedTypes` beans gets `ApiLogEntity` in one of them only: the
  `@Primary` one, else the one named `persistenceManagedTypes`, else all of
  them (see the JPA backend guide, "Several persistence units").
- **The listener's executor is no longer an `Executor` bean, and the listener
  no longer uses `@Async`.** `apiLogPlatformThreadExecutor` /
  `apiLogVirtualThreadExecutor` used to be the only `Executor` bean, because
  registering them made Spring Boot's `applicationTaskExecutor` back off — so
  every `@Async` method of the application ran on the 20-thread
  `ApiLogEvent-*` pool. Both beans (and the `@Bean` methods of the same names
  on `ApiLogCoreAutoConfiguration`) are **removed**. The logging executor is now
  one bean of type `ApiLogEventExecutor`, named `apiLogEventExecutor`. That
  type is not an `Executor`, the pool behind it is not a bean, and the listener
  submits its log writes to it directly. Nothing the starter registers can be
  picked up as the application's executor any more, including in applications
  where Spring Boot registers no task executor (the application has its own
  `ExecutorService` / `Executor` bean, or excludes
  `TaskExecutionAutoConfiguration`).
  *Migration:*
    - Your `@Async` methods now run where they would run without the starter:
      on Spring Boot's `applicationTaskExecutor` (configured by
      `spring.task.execution.*`; unbounded queue by default), or on whatever
      your own configuration selects. If you relied on the api-log pool's
      limits for your own work, set `spring.task.execution.pool.*`.
    - **`spring.task.execution.*` no longer reaches the logging pool.** Up to
      3.0.1 the documentation suggested tuning the listener with
      `spring.task.execution.pool.*` and `thread-name-prefix: api-log-`. Those
      properties now configure your application's `applicationTaskExecutor`
      only. If you still have them for api-log's sake, remove them (otherwise
      your own `@Async` threads are the ones named `api-log-*`) and size the
      logging pool by declaring an `ApiLogEventExecutor` bean.
    - **`AsyncConfigurer` and a `taskExecutor` bean no longer decide where log
      writes run.** If you used either to move the listener to a particular
      pool, declare an `ApiLogEventExecutor` bean around that pool instead.
    - If you injected `apiLogPlatformThreadExecutor` or
      `apiLogVirtualThreadExecutor` (by name or by type), that injection point
      no longer resolves to an api-log bean. Inject `ApiLogEventExecutor`, or
      better, use an executor of your own: the logging executor drops work when
      it is full.
    - To replace the executor, declare a bean of type `ApiLogEventExecutor`
      (any name); the starter's backs off. Create the thread pool inside that
      `@Bean` method rather than as a bean of its own: an `Executor` bean makes
      Spring Boot's `applicationTaskExecutor` back off again and can become the
      default for `@Async`. See the configuration reference, "Async executor".
    - An `ApiEventListener` you construct yourself outside a Spring context
      (or in a context without an `ApiLogEventExecutor` bean) writes on the
      publishing thread. A listener bean you declare in an application that
      uses the starter finds the executor by itself.
- **Typed HTTP calls return `null` for a response without a body.**
  `getSyncTyped` / `deleteSyncTyped` / `sendTyped` and friends threw
  `IllegalArgumentException` on `204 No Content` or an empty 2xx body and
  logged the call as `ERROR`. They now return `null` (async: complete with
  `null`; `ReactiveApiClientUtil`: complete empty) and log `SUCCESS`.
  *Migration:* code that caught that exception to detect "no content" should
  check for `null` (or an empty `Mono`).
- **`request_id` and `endpoint` are truncated, by default to the widths of the
  bundled table.** Values longer than 36 / 255 characters made PostgreSQL
  reject the INSERT, so the call lost its log row. All three writers now store
  the first 36 / 255 characters. The writers do not look at your real table:
  the limits come from `api.log.limits.request-id` (default `36`) and
  `api.log.limits.endpoint` (default `255`); `0` switches the truncation off
  for that column.
  *Migration:*
    - If your table was created from the bundled DDL (`BUILTIN`, `FLYWAY`, or
      the script applied by hand): nothing to configure. If you pass your own
      `requestId` longer than 36 characters, query by its first 36 characters
      and make sure ids are unique within that length.
    - **If your `api_log` columns are wider, set the limits to the real widths,
      or values that used to be stored whole are now cut.** This is the case
      when you widened the columns yourself, and when the table was created by
      Hibernate (`api.log.schema.management=none` with
      `spring.jpa.hibernate.ddl-auto=create` / `update`): Hibernate makes
      `request_id` a `VARCHAR(255)`. Such an application stored a 60-character
      request id whole up to 3.0.1; after upgrading it stores the first 36
      characters and a lookup by the full id finds nothing, unless you set
      `api.log.limits.request-id=255`.
    - Custom `ApiLogWriter` implementations are not truncated automatically;
      inject the `ApiLogColumnLimits` bean.
- **Your Jackson modules now apply to the `ObjectMapper` (they were silently
  dropped before).** Up to 3.0.1 the starter replaced the module list Spring
  Boot had collected, so the application's `Module` beans and its
  `@JsonComponent` / `@JsonMixin` classes had no effect on Spring Boot's
  `ObjectMapper`. They are installed again, as they are without the starter.
  That is the fix, and it can change JSON your application produces and
  accepts: your HTTP responses and request binding, and the payloads the
  starter itself serialises (request bodies sent by the bundled clients, typed
  response mapping, what is stored in `api_log`). A date or money serializer
  that was registered but never took effect starts to take effect.
  *Migration:* run your response-contract tests (or compare a few real
  responses) before and after the upgrade. If the output changes in a way you
  do not want, the module responsible is one your application registers:
  remove that `Module` bean / `@JsonComponent`, or narrow what it handles.
- **A full logging queue drops the log write instead of failing the call.**
  When the platform-thread pool was saturated, `TaskRejectedException`
  propagated out of `publishEvent` into the caller of `RestApiClientUtil`: the
  outbound call was not made, or a call that had succeeded was reported as
  failed and logged as `ERROR`. The logging executor now drops the write with
  a warning (the first drop and every hundredth after it), and both HTTP
  clients contain any failure to publish an event. Only log writes are ever
  submitted to that executor, so nothing else can be dropped by it.
  *Migration:* none. If you counted on back-pressure from that exception,
  watch for the `api-log executor cannot accept more work` warning, or read
  `ApiLogEventExecutor.droppedCount()`.
- **The bundled clients swallow exceptions from your own event listeners.**
  "Contain any failure to publish an event" includes listeners that are not
  api-log's: if you registered a synchronous `@EventListener` for
  `ApiCallInitiatedEvent`, `ApiCallSuccessEvent` or `ApiCallErrorEvent` and it
  throws, `RestApiClientUtil` / `ReactiveApiClientUtil` now log the exception
  at WARN and carry on. Up to 3.0.1 it propagated to the caller.
  *Migration:* do not use such a listener to veto or fail an outbound call;
  do that check before calling the client. Events you publish yourself with
  `ApplicationEventPublisher` are unaffected.
- **The `retryListener` bean is gone.** `RetryConfig` registered a
  `RetryListener` that read a retry-context attribute nothing ever set, so it
  never did anything, yet Spring Retry attached it to every `@Retryable`
  method of the application. `RetryConfig` still enables `@EnableRetry`.
  *Migration:* none unless you injected the bean by name.
- **Log writes are now really retried.** See below. Every exception is
  retried, and each of the up to three attempts costs what your writer costs
  when the database is unreachable, plus two one-second pauses in between.
  With a JDBC pool an attempt waits for a connection first: at HikariCP's
  default `connection-timeout` of 30 seconds one log write can occupy a
  listener thread for about 92 seconds (3 × 30 s + 2 s) before the failure is
  logged. The default pool (20 threads, queue of 100) then gets through at
  best about 10 failing writes per second, and far fewer with long connection
  waits; beyond that the queue fills and log writes are dropped until the
  database is back. Outbound calls are not slowed down by any of this.
  *Migration:* none required. To lose fewer rows during an outage, lower the
  connection timeout, supply your own `RetryTemplate` or
  `ApiLogEventExecutor`, or enable virtual threads. The retry-handling guide
  has the numbers.

### Fixed

- **Log-write retry never ran.** The listener's handlers carried
  `@Retryable(maxAttempts = 3)` but caught every exception themselves, so
  Spring Retry never saw a failure and a log write that failed once was lost.
  The retry is now done inside the handler with a `RetryTemplate`: up to 3
  attempts, 1 second apart, then the failure is logged and discarded. This
  applies to writers that throw (JPA, MyBatis); the R2DBC writer subscribes
  fire-and-forget and reports failures in its own log.
- **Application Jackson modules were discarded.** The Blackbird customizer
  called `modulesToInstall(new BlackbirdModule())`, which replaces the list
  Spring Boot had collected — the application's `Module` beans and the
  `@JsonComponent` / `@JsonMixin` modules were dropped from the
  `ObjectMapper`. Blackbird is now added to that list.
- **A failure to publish the success event turned a successful call into an
  error.** The success event was published inside the `try` whose `catch`
  publishes the error event and rethrows. It is now published after it.
- **`rest.client.connect-timeout` was read but never used.** The unused field
  is removed and the Javadoc no longer claims the property is applied. The
  comment saying the JDK client has "a sensible default" was wrong: it has no
  connect timeout unless one is configured. The property is still not applied
  (see *Not changed*).

### Added

- `api.log.limits.request-id` and `api.log.limits.endpoint` — the longest
  values the writers store (defaults 36 and 255, `0` = no truncation, a
  negative value stops startup).
- `ApiLogColumnLimits` (`api-log-core`, package `kr.devslab.apilog.spi`) — a
  bean holding those limits and the truncation used by the bundled writers.
  `JpaApiLogWriter`, `MybatisApiLogWriter` and `R2dbcApiLogWriter` have a new
  constructor that takes it as a third argument; the two-argument constructors
  remain and use the defaults.
- `ApiLogEventExecutor` (`api-log-core`, package
  `kr.devslab.apilog.listener`) — the executor the listener writes on. Declare
  your own to replace it.
- `ApiEventListener(ApiLogWriter, RetryTemplate)` and
  `ApiEventListener(ApiLogWriter, RetryTemplate, ApiLogEventExecutor)`
  constructors, plus `ApiEventListener.EXECUTOR_BEAN_NAME`, `MAX_ATTEMPTS`,
  `BACKOFF_MILLIS`.
- Tests that start an application with its own setup next to the starter and
  check the setup survives: its entities and repositories (with and without
  its own scan annotations, real PostgreSQL), Spring Boot's task executor and
  the application's `@Async` methods (also when the application has only an
  `ExecutorService` bean, or excludes Spring Boot's task execution
  auto-configuration), its Jackson modules, and a table whose columns are
  wider than the bundled DDL's.

### Not changed

- `rest.client.connect-timeout` is still not applied, as decided in 3.0.1.
  The configuration reference now says so and shows how to set a connect
  timeout by declaring your own `ClientHttpRequestFactory`.
- No schema migration: in the bundled DDL `request_id` stays `VARCHAR(36)`
  and `endpoint` stays `VARCHAR(255)`.
- The log-write retry is not limited to transient failures. Telling them
  apart needs backend-specific exception types that `api-log-core` does not
  depend on, and a wrong classification would lose rows that a retry would
  have saved. A write that can never succeed is therefore attempted three
  times.
- `ReactiveApiClientUtil`'s typed methods still log `SUCCESS` when a 2xx body
  cannot be mapped to the requested type (the returned `Mono` fails). The
  blocking client logs `ERROR` in that case. The typed methods go through
  `send(...)` so that a subclass overriding `send` sees every call; changing
  the order would have bypassed such overrides. The difference is now
  documented in the reactive guide and the Javadoc.
- `@EnableAsync` is still switched on by the core auto-configuration, although
  the listener no longer needs it: applications may have come to rely on it
  for their own `@Async` methods.
- The MyBatis backend's `@MapperScan` is unchanged.
- The new JPA wiring has not been verified under ahead-of-time (native image)
  processing. The choice of persistence unit in an application with several
  `PersistenceManagedTypes` beans is tested at the bean level, not against an
  application with two real databases.

## [3.0.1] — HTTP client fixes: Content-Type on body + PATCH method support

Two bugs in the HTTP client utilities (`RestApiClientUtil` /
`ReactiveApiClientUtil`) surfaced when the first real downstream consumer
(`devslab-examples`'s `api-log-*-demo` set) exercised the POST/PUT/PATCH paths
through actual `@RequestBody`-annotated Spring controllers:

### Fixed

- **`Content-Type` header missing on POST/PUT/PATCH bodies.** The utils
  serialised the body via Jackson then passed the resulting string to
  `RestClient.body(String)` / `WebClient.bodyValue(String)` — which routes
  through Spring's `StringHttpMessageConverter` and writes
  `Content-Type: text/plain;charset=ISO-8859-1` by default. Downstream services
  binding with `@RequestBody Foo` then rejected the call as Unsupported Media
  Type. Fix sets `application/json` explicitly in both `exchange()` paths.
- **`patchSync*` / `patchAsync*` was broken end-to-end.** The autoconfig used
  `SimpleClientHttpRequestFactory` (backed by `java.net.HttpURLConnection`),
  whose `setRequestMethod` throws `ProtocolException: Invalid HTTP method:
  PATCH` — a long-standing JDK limitation. Swapped to
  `JdkClientHttpRequestFactory` (backed by `java.net.http.HttpClient`, Java
  11+) which supports all five verbs natively. Read-timeout property
  preserved.

### Added

- **End-to-end integration test coverage** for both HTTP client utils
  (`core/src/test/.../util/`):
    - `RestApiClientUtilWireIT` / `ReactiveApiClientUtilWireIT` —
      MockWebServer-driven wire-level assertions: `Content-Type` on every
      body-carrying verb, exact body bytes, UTF-8 encoding (Korean + emoji),
      large bodies (32 KB), HTTP method propagation, no leakage of internal
      `requestId` field into wire headers.
    - `RestApiClientUtilSpringE2EIT` / `ReactiveApiClientUtilSpringE2EIT` —
      `@SpringBootTest` with real `@RestController`s on `@RequestBody Foo`,
      verifies round-trip serialisation through Tomcat / reactor-netty. The
      Servlet IT and the WebFlux IT each pin `spring.main.web-application-type`
      because the test classpath has both starters.

Together: 65 new test cases. The existing `RestApiClientUtilRoutingTest` /
`ReactiveApiClientUtilRoutingTest` (subclass-based, no real HTTP) didn't catch
either bug because they never reached the network layer.

### Compatibility

- **No API changes.** All `RestApiClientUtil` / `ReactiveApiClientUtil` method
  signatures unchanged. Strict drop-in upgrade from `3.0.0`.
- **Behaviour change for callers who pass a non-JSON String body.** Before
  3.0.1, raw String payloads went out as `text/plain`. After 3.0.1, all
  body-carrying calls send `application/json`. If you genuinely need a
  different content type for an outbound call, use Spring's `RestClient` /
  `WebClient` directly — api-log's wrappers are explicitly JSON-only by design
  (the whole library is JSON+JSONB-centric).
- **`ClientHttpRequestFactory` bean swap.** Any consumer that supplied their
  own `ClientHttpRequestFactory` via `@ConditionalOnMissingBean` continues to
  win; only the default factory changed.

### Upgrading from `3.0.0`

```diff
- implementation("kr.devslab:api-log-core:3.0.0")
+ implementation("kr.devslab:api-log-core:3.0.1")
- implementation("kr.devslab:api-log-jpa:3.0.0")
+ implementation("kr.devslab:api-log-jpa:3.0.1")
- implementation("kr.devslab:api-log-r2dbc:3.0.0")
+ implementation("kr.devslab:api-log-r2dbc:3.0.1")
- implementation("kr.devslab:api-log-mybatis:3.0.0")
+ implementation("kr.devslab:api-log-mybatis:3.0.1")
```

Recommended for everyone on `3.0.0` — any consumer that ever calls a
body-carrying method against a real Spring controller is affected.

## [3.0.0] — Spring-major-aligned versioning policy

**Renumbering of `0.6.0`** per the new [Spring-major-aligned versioning policy](https://github.com/devslab-kr/.github/blob/main/.github/VERSIONING.md). No API, behaviour, or dependency changes — the major number is bumped from `0.6` to `3.0` to match the Spring Boot major this line targets (Spring Boot 3). The published JAR bytes are identical to `0.6.0` apart from the version coordinate in the POM.

Going forward, all Spring Boot 3 releases of api-log ship on the `3.x.y` line. When a Spring Boot 4 line ships, it will be `4.x.y`. The previous `0.6.0` artifacts remain on Maven Central as historical references.

### Upgrading from `0.6.0`

```diff
- implementation("kr.devslab:api-log-jpa:0.6.0")
+ implementation("kr.devslab:api-log-jpa:3.0.0")
- implementation("kr.devslab:api-log-r2dbc:0.6.0")
+ implementation("kr.devslab:api-log-r2dbc:3.0.0")
- implementation("kr.devslab:api-log-mybatis:0.6.0")
+ implementation("kr.devslab:api-log-mybatis:3.0.0")
```

No other changes. Same Spring Boot 3 baseline, same `ApiLogWriter` SPI, same auto-configuration.

## [0.6.0] — Multi-module split (Gradle), pluggable JPA / R2DBC / MyBatis backends

### Changed

- **The single `api-log-spring-boot-starter` artifact is split.** Consumers now add `kr.devslab:api-log-core` plus exactly one backend artifact: `api-log-jpa` (drop-in for v0.5.x), `api-log-r2dbc` (reactive), or `api-log-mybatis`.
- **Build system: Maven → Gradle 8.10** with Vanniktech maven-publish per module.
- **Package renames**: `model.dto` → `dto`, `model.ApiLogEntity` → `jpa.model.ApiLogEntity`, `service.ApiLogService` → `jpa.writer.JpaApiLogWriter`. Full mapping in [docs/changelog.md](docs/changelog.md#060--multi-module-split-gradle-pluggable-jpa--r2dbc--mybatis-backends).

### Added

- **`ApiLogWriter` SPI** — backend-agnostic three-method interface (`writeInitiated` / `writeSuccess` / `writeError`). Each backend artifact registers one implementation; the core listener routes events through it.
- **`api-log-r2dbc`** — reactive backend using R2DBC's `DatabaseClient`. Pure-reactive schema initializer; no JDBC pull-in.
- **`api-log-mybatis`** — MyBatis mapper backend with `::jsonb` cast on inserts.

### Fixed

- `V1.0__create_api_log.sql` now uses `IF NOT EXISTS` on both CREATE TABLE and CREATE INDEX — idempotent across boots under BUILTIN mode.

Full migration notes in [docs/changelog.md](docs/changelog.md#060--multi-module-split-gradle-pluggable-jpa--r2dbc--mybatis-backends).

## [0.5.2] — Fix bean registration in real consumer apps

### Fixed

- `RestApiClientUtil` + four `@Configuration` classes were never registered in consumer apps (relied on `@ComponentScan` reaching the starter's package). Fixed by splitting into three `@AutoConfiguration` classes registered via `META-INF/spring/.../AutoConfiguration.imports`.
- `spring-boot-starter-web` is now `<optional>true</optional>` — pure-WebFlux apps no longer get a Servlet stack forced onto their classpath.

Full notes in [docs/changelog.md](docs/changelog.md#052--fix-bean-registration-in-real-consumer-apps).

## [0.5.1] — Reactive (WebFlux) client + end-to-end HTTP tests

### Added

- **`ReactiveApiClientUtil`** — `WebClient`-backed reactive client, returns `Mono<ApiResponse>` / `Mono<T>`. Same API shape as `RestApiClientUtil`. Auto-registered when `spring-webflux` is on the classpath (declared optional).
- MockWebServer + Testcontainers HTTP integration tests for both clients — real HTTP, real DB, real assertions on `api_log`.

### Fixed

- `ApiLogService` now extracts `status_code` / `responseBody` from `WebClientResponseException` (parallel hierarchy to `HttpStatusCodeException`) via reflection. Reactive 4xx/5xx rows previously had `status_code = NULL`.

Full notes in [docs/changelog.md](docs/changelog.md#051--reactive-webflux-client--end-to-end-http-tests).

## [0.5.0] — PUT / DELETE / PATCH + retry-correlation via core API

### Added

- **PUT / DELETE / PATCH** convenience methods on `RestApiClientUtil` (12 new methods).
- **Core `send` / `sendAsync` / `sendTyped` / `sendAsyncTyped`** API taking `(HttpMethod, ApiRequest)` directly. Lets callers supply an explicit `requestId` so retry attempts share a correlation key.

### Changed

- Internal refactor: all 22 convenience methods on `RestApiClientUtil` now funnel through the four core `send*` methods. Public API unchanged.

Fully backward-compatible with v0.4.0.

## [0.4.0] — Bug fixes: real status codes, structured errors, honest retry docs

### Fixed

- `RestApiClientUtil` raw methods: `status_code` was hardcoded to 200; now reflects the actual HTTP response status.
- `ApiLogService.saveApiCallError`: `status_code` on ERROR/RETRY_ERROR rows was always NULL; now lifted from Spring `HttpStatusCodeException` / `RestClientResponseException`.
- `error_message` JSONB column: was a raw message string; now structured `{type, message, responseBody?}` matching the docs.

### Docs

- Retry-handling guide rewritten to be accurate (RestApiClientUtil doesn't propagate retry context — supported path is manual event publishing).
- Schema column types corrected in READMEs (VARCHAR(50)/(36), not VARCHAR(20)/(255)).
- "Production-tested" claim removed; "Spring Retry integration with RETRY_ERROR events" rephrased — that claim was specifically wrong (Spring Retry applies to the listener's DB writes, not HTTP calls).
- Maven Central + CI badges added to READMEs.

Full migration notes from v0.3.0 in [docs/changelog.md](docs/changelog.md#040--bug-fixes-real-status-codes-structured-errors-honest-retry-docs).

## [0.3.0] — BUILTIN schema management is the new default

### Changed

- **`BUILTIN` is now the default for `api.log.schema.management`.** The starter runs `CREATE TABLE IF NOT EXISTS` on startup via Spring Boot's `DataSourceScriptDatabaseInitializer` — no migration tool needed. Flips v0.2.0's `NONE` default which left first-time users with a missing table.
- `V1.0__create_api_log.sql` now uses `IF NOT EXISTS` clauses, idempotent and safe to re-run on every boot.

Three strategies now: `builtin` (default), `flyway`, `none`. See [docs/changelog.md](docs/changelog.md#030--builtin-schema-management-is-the-new-default) for the full v0.2.0 migration guide.

## [0.2.0] — Schema management opt-in

### Changed

- **BREAKING: schema management is now opt-in.** v0.1.0 force-installed Flyway and auto-ran the bundled migration. v0.2.0 makes the consumer choose:
    - `api.log.schema.management=none` (default) — apply the DDL yourself
    - `api.log.schema.management=flyway` — starter customizes Flyway to include its location
- `flyway-core` / `flyway-database-postgresql` now `<optional>true</optional>` — consumers using `management=flyway` must declare Flyway themselves.
- Migration moved: `classpath:db/migration/` → `classpath:db/api-log/` (avoids collision with consumer's default Flyway location).

See [docs/changelog.md](docs/changelog.md#020--schema-management-opt-in) for the full migration guide from v0.1.0.

## [0.1.0] — Initial release

First public release. See [docs/changelog.md](docs/changelog.md#010--initial-release) for details.

[Unreleased]: https://github.com/devslab-kr/api-log/compare/v3.1.0...HEAD
[3.1.0]: https://github.com/devslab-kr/api-log/releases/tag/v3.1.0
[3.0.1]: https://github.com/devslab-kr/api-log/releases/tag/v3.0.1
[3.0.0]: https://github.com/devslab-kr/api-log/releases/tag/v3.0.0
[0.6.0]: https://github.com/devslab-kr/api-log/releases/tag/v0.6.0
[0.5.2]: https://github.com/devslab-kr/api-log/releases/tag/v0.5.2
[0.5.1]: https://github.com/devslab-kr/api-log/releases/tag/v0.5.1
[0.5.0]: https://github.com/devslab-kr/api-log/releases/tag/v0.5.0
[0.4.0]: https://github.com/devslab-kr/api-log/releases/tag/v0.4.0
[0.3.0]: https://github.com/devslab-kr/api-log/releases/tag/v0.3.0
[0.2.0]: https://github.com/devslab-kr/api-log/releases/tag/v0.2.0
[0.1.0]: https://github.com/devslab-kr/api-log/releases/tag/v0.1.0
