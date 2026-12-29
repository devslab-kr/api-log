# 재시도 처리

외부 API는 실패합니다. 네트워크는 흔들립니다. 벤더에게도 안 좋은 날이 있습니다. `api-log`는 모든 재시도 시도를 볼 수 있게 해줍니다 — 다만 **어떻게** 볼 수 있는지는 재시도가 HTTP 레이어(당신의 코드)에서 일어나는지 로그 쓰기 레이어(리스너)에서 일어나는지에 따라 다릅니다.

## 두 가지 재시도 레이어, 두 가지 이야기

| 레이어 | 누가 재시도 | `api_log`에 보임? |
|---|---|---|
| **HTTP 호출** (벤더로 가는 외부 요청) | 당신의 코드 (`@Retryable`, Resilience4j, 직접 작성한 루프) | **이벤트를 직접 발행할 때만** 가능 — 아래 참고. 번들 `RestApiClientUtil`은 아직 재시도 컨텍스트를 전파하지 않음. |
| **로그 쓰기** (리스너의 `api_log` INSERT) | `ApiEventListener` 자체 — 최대 3회 시도, 1초 간격 (JPA와 MyBatis 백엔드) | 투명. 실패한 로그 쓰기는 자동 재시도; 세 번 다 실패하면 리스너가 실패를 로그로 남기고 포기 (앱은 계속 동작). |

이 가이드는 주로 HTTP 호출 레이어를 다룹니다.

## 주의: `RestApiClientUtil`과 HTTP 재시도

`RestApiClientUtil` 호출을 `@Retryable`로 감싸면:

```java
@Retryable(retryFor = HttpServerErrorException.class, maxAttempts = 3)
public ChargeResult charge(ChargeRequest req) {
    return api.postSyncTyped("/charges", req, ChargeResult.class);  // ← 번들 클라이언트
}
```

…재시도는 동작하지만 `api_log` 행들이 시도 간 **상관관계가 없습니다**:

- 호출마다 **새 `request_id`** (UUID) 생성됨. 시도 1의 행들과 시도 2의 행들이 서로 다른 correlation key 가짐.
- 에러 행은 모두 `retry_count = 0`, `is_retry = false` (재시도 컨텍스트가 전달되지 않음).

재시도 타임라인 가시성이 중요하다면 그 호출은 `RestApiClientUtil` 대신 **이벤트를 직접 발행**하세요 (아래).

(`RestApiClientUtil`에 재시도 컨텍스트를 통합하는 건 로드맵에 있습니다 — [Contributing](../contributing.md#roadmap) 참고.)

## HTTP 재시도 추적 — 이벤트 직접 발행

`requestId`를 당신이 소유하므로 시도 간 재사용 가능합니다. 깔끔한 재시도 타임라인을 얻는 지원되는 방법:

```java
@Service
@RequiredArgsConstructor
public class FlakyVendorClient {

    private final ApplicationEventPublisher publisher;
    private final HttpClient http;   // 자체 HTTP 클라이언트

    public Result call(Request input) {
        ApiRequest req = ApiRequest.builder()
                .endpoint("/vendor/api")
                .payload(input.toJson())
                // 모든 재시도에서 같은 requestId — 이게 correlation key.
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
                // retryCount = attempt; 1, 2번째 시도에서 isRetry = true
                publisher.publishEvent(new ApiCallErrorEvent(this, req, e, attempt, isRetry));
                if (attempt < 2) sleep(backoff(attempt));
            }
        }

        throw new RuntimeException("vendor unreachable after 3 attempts", lastError);
    }
}
```

두 번 실패하고 세 번째에 성공한 호출의 결과 — `request_id`로 상관된 **여섯 행**:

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

타임라인 조회:

```sql
SELECT event_type, retry_count, status_code, timestamp
FROM api_log
WHERE request_id = 'abc-...'
ORDER BY id;
```

## 로그 쓰기 회복력 — `ApiEventListener`가 해주는 것

PostgreSQL 연결이 INSERT 도중 흔들려도, 단 한 번의 로그 행 손실로 트리거 요청 자체가 죽지 않도록 해야 합니다. `ApiEventListener`가 처리:

```java
@EventListener
public void handleApiCallInitiated(ApiCallInitiatedEvent event) {
    executor.execute(() -> {                    // 리스너 전용 executor, 예외를 던지지 않음
        try {
            retryTemplate.execute(context -> {  // 3회 시도, 1초 간격
                writer.writeInitiated(event);
                return null;
            });
        } catch (Exception e) {
            log.error("Failed to save API Call Initiated: ...", e);
        }
    });
}
```

세 핸들러(`handleApiCallInitiated`, `handleApiCallSuccess`, `handleApiCallError`)는 각각 최대 3회, 1초 간격으로 시도합니다(`ApiEventListener.MAX_ATTEMPTS`, `ApiEventListener.BACKOFF_MILLIS`). 마지막 시도까지 실패하면 ERROR 레벨로 로깅하고 버립니다. 비즈니스 경로는 불안정한 로그 테이블에 영향받지 않습니다.

투명함 — 설정 필요 없음. 이게 운영에서 켜둘 수 있게 만드는 핵심.

알아 둘 점:

- **요청 경로 밖에서 돕니다.** 재시도와 대기는 HTTP 호출을 한 스레드가 아니라 리스너의 executor 스레드에서 일어납니다. 리스너는 `@Async`를 쓰지 않고 작업을 자신의 `ApiLogEventExecutor`에 직접 넘깁니다.
- **모든 예외를 재시도합니다.** 일시적으로 보이는 예외만 골라 재시도하지 않습니다. 절대 성공할 수 없는 쓰기(제약 조건 위반, 데이터베이스가 거부하는 값)도 세 번 시도한 뒤에 포기합니다. 둘을 구분하려면 `api-log-core`가 의존하지 않는 백엔드별 예외 타입이 필요하고, 잘못 분류하면 재시도로 살릴 수 있었던 행을 잃게 됩니다.
- **시도 한 번의 비용은 데이터베이스에 닿지 못할 때 writer가 쓰는 시간만큼입니다.** 보통 1초 대기보다 훨씬 깁니다. [리스너가 처리량을 따라가지 못할 때](#when-the-listener-cannot-keep-up)를 보세요.
- **3.0.1까지는 실제로 재시도하지 않았습니다.** 핸들러에 `@Retryable`이 붙어 있었지만 핸들러가 모든 예외를 직접 잡았기 때문에 Spring Retry는 실패를 한 번도 보지 못했습니다. 한 번 실패한 로그 쓰기는 그대로 사라졌습니다. 이제 재시도는 핸들러 안에서 수행됩니다.
- **R2DBC 백엔드는 대상이 아닙니다.** `R2dbcApiLogWriter`는 구독만 걸고 바로 반환합니다. INSERT가 실행되기 전에 호출이 끝나고, INSERT 실패는 예외로 던져지지 않고 writer의 로그에 남습니다. 리스너가 재시도할 것이 없습니다.
- **정책을 바꾸려면** 리스너 빈을 직접 등록하세요. 자동 구성된 리스너는 물러납니다:

    ```java
    @Bean
    ApiEventListener apiEventListener(ApiLogWriter writer) {
        return new ApiEventListener(writer,
                RetryTemplate.builder().maxAttempts(5).exponentialBackoff(200, 2, 5000).build());
    }
    ```

### 리스너가 처리량을 따라가지 못할 때 {#when-the-listener-cannot-keep-up}

로그 쓰기는 리스너의 executor 큐에 쌓입니다([설정](../reference/configuration.md#async-executor) 참고). 큐가 가득 차면 그 쓰기는 **버려지고 경고 로그가 남습니다**. 이벤트를 발행한 스레드에는 영향이 없습니다. 3.0.1까지는 발행 스레드로 `TaskRejectedException`이 던져져 외부 호출 자체가 실패했고, 성공 이벤트를 발행하다 그렇게 되면 성공한 호출이 실패로 보고됐습니다.

데이터베이스 장애 중에 큐를 채우는 것은 재시도이므로 숫자를 알아 둘 만합니다. 기본 풀(최대 스레드 20개, 큐 100) 기준입니다:

- 실패하는 쓰기 하나는 **시도 세 번과 1초 대기 두 번** 동안 스레드 하나를 잡고 있습니다. 각 시도는 writer가 기다리는 만큼 더 기다립니다. JDBC 풀이라면 커넥션 획득 타임아웃입니다. HikariCP의 기본 `connection-timeout`은 30초이므로 이벤트 하나가 스레드를 약 3 × 30초 + 2초 = 92초 동안 잡을 수 있습니다.
- 모든 시도가 즉시 실패해도 이벤트 하나에 스레드가 2초 남짓 묶입니다. 그래서 스레드 20개가 처리하는 양은 대략 **초당 실패 이벤트 10건**입니다. 외부 호출 하나는 이벤트 두 개(시작, 그리고 성공 또는 오류)를 발행하므로 초당 호출 5건 정도입니다.
- 그보다 많이 들어오면 100칸짜리 큐가 차고, 그때부터 데이터베이스가 돌아올 때까지 로그 쓰기가 버려집니다. 커넥션 타임아웃이 30초라면 초당 호출 1건에도 한참 못 미치는 양에서 풀이 포화됩니다.

이 중 어느 것도 외부 호출 자체에는 영향을 주지 않습니다. 발행 스레드는 이벤트를 넘기기만 합니다. 잃는 것은 장애 동안의 로그 행입니다. 그것이 중요하다면:

- 커넥션 시도에 쓸 시간을 줄이세요. 예: `spring.datasource.hikari.connection-timeout=2000`
- 리스너에 시도 횟수가 적거나 대기가 짧은 `RetryTemplate`을 주세요(위의 리스너 빈).
- `ApiLogEventExecutor`를 직접 선언해 큐를 키우세요.
- 또는 virtual thread를 켜세요(`spring.threads.virtual.enabled=true`). 큐가 없어서 버려지는 것이 없고, 대기 중인 쓰기는 각자 자기 virtual thread에서 기다립니다.

## 자주 쓰는 쿼리

**재시도 끝에 성공한 호출:**

```sql
SELECT request_id, endpoint, MAX(retry_count) AS attempts_before_success
FROM api_log
WHERE request_id IN (SELECT request_id FROM api_log WHERE event_type = 'SUCCESS')
  AND request_id IN (SELECT request_id FROM api_log WHERE event_type = 'RETRY_ERROR')
GROUP BY request_id, endpoint;
```

**재시도 모두 소진하고 실패한 호출:**

```sql
SELECT endpoint, request_id, MAX(retry_count) AS final_attempt, MAX(timestamp) AS gave_up_at
FROM api_log
WHERE request_id NOT IN (SELECT request_id FROM api_log WHERE event_type = 'SUCCESS')
  AND event_type = 'RETRY_ERROR'
GROUP BY endpoint, request_id
ORDER BY gave_up_at DESC;
```

**엔드포인트별 재시도율 (최근 24h):**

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

## 같이 보기

- [이벤트 직접 발행](publishing-events.md) — 내부 이벤트 API
- [로그 조회](querying-logs.md) — 더 많은 SQL 패턴
- [레퍼런스 / 이벤트](../reference/events.md) — 이벤트 타입 의미론
