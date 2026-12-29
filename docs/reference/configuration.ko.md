# 설정

모든 설정은 `api.log` 접두사 아래. 스타터는 합리적인 기본값을 제공 — 대부분 프로젝트는 아무것도 설정 안 해도 됩니다.

## 속성

| 속성 | 타입 | 기본값 | 설명 |
|---|---|---|---|
| `api.log.enabled` | `boolean` | `true` | 마스터 스위치. `false`면 `ApiLogAutoConfiguration`이 비활성화되어 어떤 빈도 등록되지 않습니다 (리스너, 서비스, `RestApiClientUtil` 모두 없음). |
| `api.log.schema.management` | `BUILTIN` \| `FLYWAY` \| `NONE` | `BUILTIN` | `api_log` 테이블 생성 방식. `BUILTIN` (기본) — 스타터가 Spring Boot의 `DataSourceScriptDatabaseInitializer`로 부팅 시 `CREATE TABLE IF NOT EXISTS` 실행; 멱등적, 마이그레이션 도구 불필요. `FLYWAY` — `classpath:db/api-log`를 `spring.flyway.locations`에 추가해 번들 마이그레이션이 사용자 마이그레이션과 함께 실행됨 (`org.flywaydb:flyway-core` 클래스패스 필요; 스타터에선 optional). `NONE` — 사용자가 직접 DDL 적용 ([스키마](schema.md) 참고). |
| `api.log.limits.request-id` | `int` | `36` | 저장하는 `request_id`의 최대 길이(문자 수). 더 긴 값은 INSERT 전에 이 길이로 잘립니다. 기본값은 번들 DDL의 컬럼 폭입니다. `api_log.request_id` 컬럼이 더 넓다면(Hibernate `ddl-auto`가 만든 테이블은 `VARCHAR(255)`) 실제 폭으로 설정하세요. `0`이면 자르지 않습니다. [길이 제한](schema.md#length-limits) 참고. |
| `api.log.limits.endpoint` | `int` | `255` | `endpoint`에 대한 같은 설정. |

`api.log` 표면적은 이게 전부입니다 — 스타터는 의도적으로 최소화. 번들된 블로킹 HTTP 클라이언트는 속성 두 개를 더 읽으며, 아래 [HTTP 클라이언트](#http-client)에 정리돼 있습니다.

## 런타임에 비활성화

```yaml title="application.yml"
api:
  log:
    enabled: false
```

비활성화 시:

- `ApiEventListener` 등록 안 됨 → 누군가 이벤트 발행해도 무시됨
- `ApiLogService` 등록 안 됨 → `api_log`에 쓰기 없음
- `RestApiClientUtil` 등록 안 됨 (서비스에 의존)
- Flyway는 여전히 마이그레이션을 적용 (테이블은 어쨌든 생성) — 이것도 건너뛰려면 `db/migration/V1.0__create_api_log.sql`을 Flyway 위치에서 제외

## 운영에서 중요한 표준 Spring Boot 설정들

`api-log` 전용은 아니지만 프로덕션에서 튜닝할 가능성이 높은 것들:

### 비동기 executor {#async-executor}

리스너는 로그 쓰기를 애플리케이션의 executor와 분리된 **전용 executor**에서 실행합니다:

| | 내용 |
|---|---|
| 기본 | 플랫폼 스레드 풀: 코어 10, 최대 20, 큐 100, 스레드 이름 `ApiLogEvent-*` |
| `spring.threads.virtual.enabled=true` | 로그 쓰기마다 virtual thread 하나, 스레드 이름 `ApiLogEvent-*` |

이 executor는 **`ApiLogEventExecutor`** 타입의 빈입니다(빈 이름 `apiLogEventExecutor`). 이 타입은 `Executor`도 `TaskExecutor`도 아니고, 그 뒤의 스레드 풀은 빈이 아닙니다. 그래서 애플리케이션에 끼어들지 않습니다:

- Spring Boot는 스타터가 없을 때와 똑같이 자신의 `applicationTaskExecutor`를 등록하고, 한정자 없는 `Executor` / `TaskExecutor` 주입 지점은 영향을 받지 않습니다.
- 애플리케이션의 `@Async` 메서드는 `ApiLogEvent-*` 스레드에서 실행되지 않습니다. 애플리케이션이 자신의 `ExecutorService`(또는 다른 `Executor`) 빈을 가지고 있거나 `TaskExecutionAutoConfiguration`을 제외해서 Spring Boot가 task executor를 등록하지 않는 경우에도 마찬가지입니다. 그때 `@Async`는 스타터가 없을 때처럼 Spring의 기본 대체 executor를 씁니다.
- `spring.task.execution.*` 속성은 이 executor가 아니라 Spring Boot의 executor를 설정합니다.
- 리스너는 `@Async`를 쓰지 않고 각 쓰기를 이 빈에 직접 넘깁니다. 따라서 `AsyncConfigurer`나 `taskExecutor` 빈은 로그 쓰기가 실행되는 곳에 영향을 주지 않습니다.

3.0.1까지 있던 `apiLogPlatformThreadExecutor`, `apiLogVirtualThreadExecutor` 빈은 더 이상 없습니다.

executor를 교체하려면(풀 크기나 큐 변경) `ApiLogEventExecutor` 빈을 직접 선언하세요. 스타터의 빈은 물러납니다:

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

두 번째 인자는 애플리케이션 컨텍스트가 닫힐 때 실행됩니다. 풀은 예시처럼 메서드 안에서 만드세요. 풀 자체를 빈으로 등록하면 다시 `Executor` 빈이 되어, 위에서 설명한 Spring Boot의 executor와 `@Async`에 대한 영향이 되살아납니다.

executor가 로그 쓰기를 받을 수 없으면(기본 풀의 큐가 가득 찼거나 종료 중일 때) 그 쓰기는 이벤트를 발행한 스레드로 예외를 던지는 대신 경고와 함께 버려집니다(첫 번째와 이후 100번째마다 로그). 이 executor에는 로그 쓰기만 제출되므로 다른 작업이 버려지는 일은 없습니다. 지금까지 버려진 횟수는 `ApiLogEventExecutor.droppedCount()`로 확인할 수 있습니다.

데이터베이스가 내려가 있을 때 기본 풀이 얼마나 빨리 차는지는 [재시도 처리](../guides/retry-handling.md#when-the-listener-cannot-keep-up)에 정리돼 있습니다.

Java 21에서는 virtual thread가 "DB 쓰기 대기가 많은" 워크로드에 잘 맞고, 가득 찰 큐도 없습니다:

```yaml title="application.yml"
spring:
  threads:
    virtual:
      enabled: true
```

### HTTP 클라이언트 {#http-client}

`RestApiClientUtil`(블로킹 클라이언트)은 스타터가 다음 속성으로 구성한 `RestClient` 위에서 동작합니다:

| 속성 | 기본값 | 설명 |
|---|---|---|
| `rest.client.base-url` | *(빈 값)* | 상대 엔드포인트의 기준 URL. |
| `rest.client.read-timeout` | `30000` | 읽기 타임아웃(밀리초). |

`rest.client.connect-timeout`은 **적용되지 않습니다**. 클라이언트는 `java.net.http.HttpClient` 기반인데, 이 클라이언트는 생성할 때 지정하지 않으면 연결 타임아웃이 없습니다. 그래서 닿지 않는 호스트로의 연결 시도는 운영체제의 TCP 타임아웃까지 기다립니다. 제한하려면 `ClientHttpRequestFactory` 빈을 직접 선언하세요. 스타터의 빈은 물러납니다:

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

### Flyway 마이그레이션 위치

`api.log.schema.management=flyway`이면 스타터가 `spring.flyway.locations`에 `classpath:db/api-log`를 추가합니다. 기존 항목은 그대로 유지:

```yaml title="application.yml"
spring:
  flyway:
    locations:
      - classpath:db/migration       # 본인 마이그레이션 (Spring Boot 기본 경로)
      # api-log의 classpath:db/api-log는 스타터가 자동으로 추가
```

`classpath:db/api-log`를 직접 선언할 필요 없습니다. 만약 명시적으로 선언하면 locations 리스트에 두 번 나타남 — Flyway는 문제 없지만 시끄럽습니다. 빼고 customizer에 맡기세요.

### JPA 속성

스타터는 `spring-boot-starter-data-jpa`에 의존합니다. JPA 설정은 직접:

```yaml title="application.yml"
spring:
  jpa:
    hibernate:
      ddl-auto: validate     # 권장 — Flyway가 스키마 주체
    show-sql: false          # 디버깅 때만 true
    properties:
      hibernate:
        jdbc:
          batch_size: 50     # 리스너는 이벤트당 행 하나 쓰므로 배치가 큰 효과 없음
```

### DataSource 풀

기본 설정에서 리스너는 이벤트당 행 하나를 씁니다. HikariCP 풀 사이징:

```yaml title="application.yml"
spring:
  datasource:
    hikari:
      maximum-pool-size: 20
      minimum-idle: 5
```

정확한 숫자는 트래픽에 따라 — 기본 10으로 시작, `hikaricp_connections_active` 메트릭 보면서 조정.

## 자동 구성된 빈 오버라이드

같은 타입의 빈을 직접 정의하면 스타터의 `@ConditionalOnMissingBean`이 양보합니다:

```java
@Configuration
public class CustomApiLogConfig {

    @Bean
    public ApiLogService apiLogService(ApiLogRepository repo, ObjectMapper mapper) {
        return new MyCustomApiLogService(repo, mapper);   // 직접 만든 서브클래스
    }
}
```

`ApiEventListener`와 `RestApiClientUtil`도 같은 패턴.

## 같이 보기

- [스키마 레퍼런스](schema.md) — `api_log` 테이블 컬럼
- [이벤트 레퍼런스](events.md) — 이벤트 타입과 형식
