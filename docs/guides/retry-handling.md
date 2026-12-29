# Retry handling

External APIs fail. Networks blip. Vendors have bad afternoons. `api-log` can make every retry attempt visible — but the **how** depends on whether the retry happens at the HTTP layer (your code) or at the log-write layer (the listener).

## Two retry layers, two stories

| Layer | Who retries | Visible in `api_log`? |
|---|---|---|
| **HTTP call** (the outbound request to a vendor) | Your code (`@Retryable`, Resilience4j, hand-rolled) | Only if **you publish events manually** — see below. The bundled `RestApiClientUtil` does NOT propagate retry context yet. |
| **Log write** (the listener's INSERT into `api_log`) | `ApiEventListener` itself — up to 3 attempts, 1 second apart (JPA and MyBatis backends) | Transparent. Failed log writes are retried automatically; if all three attempts fail, the listener logs the failure and gives up (your app keeps running). |

The rest of this guide covers the HTTP-call layer.

## Heads-up: `RestApiClientUtil` and HTTP retries

If you wrap a `RestApiClientUtil` call with `@Retryable`:

```java
@Retryable(retryFor = HttpServerErrorException.class, maxAttempts = 3)
public ChargeResult charge(ChargeRequest req) {
    return api.postSyncTyped("/charges", req, ChargeResult.class);  // ← bundled client
}
```

…you'll get retries that work, but the `api_log` rows are NOT correlated across attempts:

- Each call generates a **fresh `request_id`** (UUID), so attempt 1's rows and attempt 2's rows have different correlation keys.
- The error rows all read `retry_count = 0`, `is_retry = false` (no retry context is plumbed through).

If retry-timeline visibility matters, **publish events manually** instead of using `RestApiClientUtil` for that call. See below.

(Plumbing retry context into `RestApiClientUtil` is on the roadmap; see [Contributing](../contributing.md#roadmap).)

## Tracking HTTP retries — publish events manually

You own the `requestId`, so you can reuse it across attempts. This is the supported way to get a clean retry timeline:

```java
@Service
@RequiredArgsConstructor
public class FlakyVendorClient {

    private final ApplicationEventPublisher publisher;
    private final HttpClient http;   // your own HTTP client

    public Result call(Request input) {
        ApiRequest req = ApiRequest.builder()
                .endpoint("/vendor/api")
                .payload(input.toJson())
                // Same requestId across all retries — that's the correlation key.
                .requestId(UUID.randomUUID().toString())
                .build();

        Exception lastError = null;

        for (int attempt = 0; attempt < 3; attempt++) {
            boolean isRetry = attempt > 0;
            publisher.publishEvent(new ApiCallInitiatedEvent(this, req));

            try {
                Result result = doHttpCall(req);
                publisher.publishEvent(new ApiCallSuccessEvent(this, req,
                    ApiResponse.builder().data(result.toJson()).statusCode(200).build()));
                return result;
            } catch (Exception e) {
                lastError = e;
                // retryCount = attempt; isRetry = true on attempts 1, 2
                publisher.publishEvent(new ApiCallErrorEvent(this, req, e, attempt, isRetry));
                if (attempt < 2) sleep(backoff(attempt));
            }
        }

        throw new RuntimeException("vendor unreachable after 3 attempts", lastError);
    }
}
```

A call that fails twice then succeeds writes **six rows** correlated by `request_id`:

```text
 id | event_type   | request_id  | retry_count | is_retry | status_code
----+--------------+-------------+-------------+----------+-------------
  6 | SUCCESS      | abc-...     |           0 | false    |         200
  5 | INITIATED    | abc-...     |           0 | false    |
  4 | RETRY_ERROR  | abc-...     |           1 | true     |         503
  3 | INITIATED    | abc-...     |           1 | true     |
  2 | RETRY_ERROR  | abc-...     |           0 | false    |         503
  1 | INITIATED    | abc-...     |           0 | false    |
```

Pull the timeline:

```sql
SELECT event_type, retry_count, status_code, timestamp
FROM api_log
WHERE request_id = 'abc-...'
ORDER BY id;
```

## Log-write resilience — what `ApiEventListener` does for you

If your PostgreSQL connection wobbles mid-INSERT, you don't want a single dropped log row to take down the request that triggered it. `ApiEventListener` handles this:

```java
@EventListener
public void handleApiCallInitiated(ApiCallInitiatedEvent event) {
    executor.execute(() -> {                    // the listener's own executor; never throws
        try {
            retryTemplate.execute(context -> {  // 3 attempts, 1s apart
                writer.writeInitiated(event);
                return null;
            });
        } catch (Exception e) {
            log.error("Failed to save API Call Initiated: ...", e);
        }
    });
}
```

The three handlers (`handleApiCallInitiated`, `handleApiCallSuccess`, `handleApiCallError`) each make up to 3 attempts with a 1-second pause between them (`ApiEventListener.MAX_ATTEMPTS`, `ApiEventListener.BACKOFF_MILLIS`). After the last attempt the failure is logged at ERROR level and discarded — your business path is never affected by a flaky log table.

This is transparent — you don't configure anything. It's what makes the starter safe to leave on in production.

A few things worth knowing:

- **It runs off the request path.** The retries (and their pauses) happen on the listener's executor thread, not on the thread that made the HTTP call. The listener hands the work to its `ApiLogEventExecutor` itself; it does not use `@Async`.
- **Every exception is retried**, not only the ones that look transient. A write that can never succeed (a constraint violation, a value the database rejects) is attempted three times before it is given up. Telling the two apart needs backend-specific exception types that `api-log-core` does not depend on, and a wrong guess would lose rows that a retry would have saved.
- **Each attempt costs whatever your writer costs when the database is unreachable**, and that is usually much more than the one-second pause. See [When the listener cannot keep up](#when-the-listener-cannot-keep-up).
- **Versions up to 3.0.1 did not actually retry.** The handlers were annotated with `@Retryable`, but they also caught every exception themselves, so Spring Retry never saw a failure. A log write that failed once was lost. The retry is now done inside the handler.
- **The R2DBC backend is not covered.** `R2dbcApiLogWriter` subscribes fire-and-forget: the call returns before the INSERT runs, and an INSERT failure is reported in the writer's own log instead of being thrown. The listener has nothing to retry.
- **To change the policy**, register your own listener bean; the auto-configured one backs off:

    ```java
    @Bean
    ApiEventListener apiEventListener(ApiLogWriter writer) {
        return new ApiEventListener(writer,
                RetryTemplate.builder().maxAttempts(5).exponentialBackoff(200, 2, 5000).build());
    }
    ```

### When the listener cannot keep up

Log writes are queued on the listener's executor (see [Configuration](../reference/configuration.md#async-executor)). If that queue is full, the write is **dropped and a warning is logged**; the thread that published the event is not affected. Versions up to 3.0.1 threw `TaskRejectedException` into the publishing thread instead, which failed the outbound call — or, when it happened while publishing the success event, reported a successful call as failed.

The retry is what fills the queue during a database outage, so it is worth knowing the numbers. With the default pool (20 threads at most, a queue of 100):

- One failing write holds a thread for **three attempts plus two one-second pauses**. Each attempt also waits for whatever the writer waits for. With a JDBC pool that is the connection acquisition timeout: HikariCP's default `connection-timeout` is 30 seconds, so one event can hold a thread for about 3 × 30 s + 2 s = 92 seconds.
- Even when every attempt fails immediately, a thread is busy for a little over 2 seconds per event. Twenty threads therefore get through roughly **10 failing events per second**. An outbound call publishes two events (initiated, then success or error), so that is about 5 calls per second.
- Anything above that rate fills the 100-slot queue, and from then on log writes are dropped until the database is back. With a 30-second connection timeout the pool is saturated at well under one call per second.

Nothing here affects the outbound calls themselves: the publishing thread only hands the event over. What you lose is log rows during the outage. If that matters:

- lower the time a connection attempt may take, for example `spring.datasource.hikari.connection-timeout=2000`;
- give the listener a `RetryTemplate` with fewer attempts or a shorter pause (the listener bean above);
- give it a larger queue by declaring your own `ApiLogEventExecutor`;
- or turn on virtual threads (`spring.threads.virtual.enabled=true`), which have no queue: nothing is dropped, and every pending write waits on its own virtual thread instead.

## Common queries

**Calls that needed retries to succeed:**

```sql
SELECT request_id, endpoint, MAX(retry_count) AS attempts_before_success
FROM api_log
WHERE request_id IN (SELECT request_id FROM api_log WHERE event_type = 'SUCCESS')
  AND request_id IN (SELECT request_id FROM api_log WHERE event_type = 'RETRY_ERROR')
GROUP BY request_id, endpoint;
```

**Calls that exhausted all retries and still failed:**

```sql
SELECT endpoint, request_id, MAX(retry_count) AS final_attempt, MAX(timestamp) AS gave_up_at
FROM api_log
WHERE request_id NOT IN (SELECT request_id FROM api_log WHERE event_type = 'SUCCESS')
  AND event_type = 'RETRY_ERROR'
GROUP BY endpoint, request_id
ORDER BY gave_up_at DESC;
```

**Retry rate per endpoint (last 24h):**

```sql
SELECT endpoint,
       COUNT(*) FILTER (WHERE event_type = 'RETRY_ERROR') AS retries,
       COUNT(*) FILTER (WHERE event_type IN ('SUCCESS','ERROR')) AS terminals
FROM api_log
WHERE timestamp > NOW() - INTERVAL '24 hours'
GROUP BY endpoint
HAVING COUNT(*) FILTER (WHERE event_type = 'RETRY_ERROR') > 0
ORDER BY retries DESC;
```

## See also

- [Publishing events manually](publishing-events.md) — the underlying event API
- [Querying logs](querying-logs.md) — more SQL patterns
- [Reference / Events](../reference/events.md) — full event type semantics
