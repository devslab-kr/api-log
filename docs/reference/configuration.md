# Configuration

All configuration is under the `api.log` prefix. The starter ships with sensible defaults — most projects don't need to set anything.

## Properties

| Property | Type | Default | Description |
|---|---|---|---|
| `api.log.enabled` | `boolean` | `true` | Master switch. When `false`, `ApiLogAutoConfiguration` short-circuits and no beans are registered (no listener, no service, no `RestApiClientUtil`). |
| `api.log.schema.management` | `BUILTIN` \| `FLYWAY` \| `NONE` | `BUILTIN` | How the `api_log` table is created. `BUILTIN` (default) — the starter runs `CREATE TABLE IF NOT EXISTS` on startup via Spring Boot's `DataSourceScriptDatabaseInitializer`; idempotent, no migration tool required. `FLYWAY` — appends `classpath:db/api-log` to `spring.flyway.locations` so the bundled migration runs alongside yours (requires `org.flywaydb:flyway-core` on the classpath; the starter declares it as optional). `NONE` — you apply the DDL yourself (see [Schema](schema.md)). |
| `api.log.limits.request-id` | `int` | `36` | Longest `request_id` stored, in characters. A longer value is cut to this length before the INSERT. The default is the column width of the bundled DDL. If your `api_log.request_id` column is wider (a table created by Hibernate's `ddl-auto` is `VARCHAR(255)`), set this to the real width; `0` switches the truncation off. See [Length limits](schema.md#length-limits). |
| `api.log.limits.endpoint` | `int` | `255` | The same for `endpoint`. |

That's the entire `api.log` surface area — the starter is intentionally minimal. The bundled blocking HTTP client reads two more properties, listed under [HTTP client](#http-client) below.

## Disabling at runtime

```yaml title="application.yml"
api:
  log:
    enabled: false
```

When disabled:

- `ApiEventListener` is not registered → events are dropped if anyone publishes them
- `ApiLogService` is not registered → no writes to `api_log`
- `RestApiClientUtil` is not registered (it depends on the service)
- Flyway still applies the migration (the table is created either way) — to skip the migration too, exclude `db/migration/V1.0__create_api_log.sql` from your Flyway locations

## Standard Spring Boot knobs that matter

These aren't `api-log` specific, but you'll likely tune them when running the starter in production:

### Async executor

The listener runs its log writes on **its own executor**, separate from your application's:

| | Details |
|---|---|
| Default | A pool of platform threads: 10 core threads, 20 max, queue of 100, thread names `ApiLogEvent-*` |
| `spring.threads.virtual.enabled=true` | One virtual thread per log write, thread names `ApiLogEvent-*` |

It is a bean of type **`ApiLogEventExecutor`** (bean name `apiLogEventExecutor`). That type is neither an `Executor` nor a `TaskExecutor`, and the thread pool behind it is not a bean at all. This is what keeps it out of your application's way:

- Spring Boot registers its `applicationTaskExecutor` exactly as it would without the starter, and an unqualified `Executor` / `TaskExecutor` injection point is not affected.
- Your `@Async` methods never run on `ApiLogEvent-*` threads. That also holds in an application where Spring Boot registers no task executor, because it has its own `ExecutorService` (or other `Executor`) bean or excludes `TaskExecutionAutoConfiguration`: `@Async` then uses Spring's own fallback, as it would without the starter.
- The `spring.task.execution.*` properties configure Spring Boot's executor, not this one.
- The listener does not use `@Async`. It hands each write to this bean directly, so `AsyncConfigurer` and a `taskExecutor` bean have no effect on where log writes run.

The beans `apiLogPlatformThreadExecutor` and `apiLogVirtualThreadExecutor` of versions up to 3.0.1 no longer exist.

To replace the executor (different pool size or queue), declare your own `ApiLogEventExecutor` bean; the starter's backs off:

```java
@Bean
ApiLogEventExecutor apiLogEventExecutor() {
    ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
    pool.setCorePoolSize(4);
    pool.setMaxPoolSize(8);
    pool.setQueueCapacity(1000);
    pool.setThreadNamePrefix("api-log-");
    pool.initialize();
    return new ApiLogEventExecutor(pool, pool::shutdown);
}
```

The second argument runs when the application context closes. Build the pool inside the method as shown: a pool that is itself a bean is an `Executor` bean again, with the effects on Spring Boot's executor and on `@Async` described above.

When the executor cannot accept a log write (the default pool's queue is full, or it is shutting down), the write is dropped with a warning (the first drop and every hundredth after it) instead of throwing into the thread that published the event. Only log writes are submitted to this executor, so nothing else is ever dropped. `ApiLogEventExecutor.droppedCount()` returns the number of drops so far.

How fast the default pool fills when the database is down is described in [Retry handling](../guides/retry-handling.md#when-the-listener-cannot-keep-up).

On Java 21, virtual threads are a good fit for the "lots of waiting on DB writes" workload and have no queue to fill:

```yaml title="application.yml"
spring:
  threads:
    virtual:
      enabled: true
```

### HTTP client

`RestApiClientUtil` (the blocking client) is built on a `RestClient` the starter configures from:

| Property | Default | Description |
|---|---|---|
| `rest.client.base-url` | *(empty)* | Base URL for relative endpoints. |
| `rest.client.read-timeout` | `30000` | Read timeout in milliseconds. |

`rest.client.connect-timeout` is **not applied**. The client is backed by `java.net.http.HttpClient`, which has no connect timeout unless one is set when it is built, so a connection attempt to an unreachable host waits for the operating system's TCP timeout. To bound it, declare your own `ClientHttpRequestFactory` bean; the starter's backs off:

```java
@Bean
ClientHttpRequestFactory apiLogClientHttpRequestFactory() {
    HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
    factory.setReadTimeout(Duration.ofSeconds(30));
    return factory;
}
```

### Flyway migration location

When `api.log.schema.management=flyway`, the starter appends `classpath:db/api-log` to your `spring.flyway.locations`. Your existing entries are preserved:

```yaml title="application.yml"
spring:
  flyway:
    locations:
      - classpath:db/migration       # your own migrations (Spring Boot default)
      # api-log's classpath:db/api-log is appended automatically by the starter
```

You don't need to declare `classpath:db/api-log` yourself. If you do (explicitly), it'll show up twice in the locations list — Flyway is fine with that, but it's noisy. Leave it out and let the customizer handle it.

### JPA properties

The starter relies on `spring-boot-starter-data-jpa`. You bring your own JPA config:

```yaml title="application.yml"
spring:
  jpa:
    hibernate:
      ddl-auto: validate     # recommended — Flyway owns the schema
    show-sql: false          # set true only when debugging
    properties:
      hibernate:
        jdbc:
          batch_size: 50     # the listener writes one row per event; batching rarely helps here
```

### DataSource pool

The listener writes one row per event under default settings. Sizing your HikariCP pool:

```yaml title="application.yml"
spring:
  datasource:
    hikari:
      maximum-pool-size: 20
      minimum-idle: 5
```

The exact numbers depend on traffic — start with the default 10, watch the `hikaricp_connections_active` metric, scale from there.

## Overriding the auto-configured beans

Define your own bean of the same type and the starter's `@ConditionalOnMissingBean` will back off:

```java
@Configuration
public class CustomApiLogConfig {

    @Bean
    public ApiLogService apiLogService(ApiLogRepository repo, ObjectMapper mapper) {
        return new MyCustomApiLogService(repo, mapper);   // your subclass
    }
}
```

Same pattern works for `ApiEventListener` and `RestApiClientUtil`.

## See also

- [Schema reference](schema.md) — `api_log` table columns
- [Events reference](events.md) — event types and shapes
