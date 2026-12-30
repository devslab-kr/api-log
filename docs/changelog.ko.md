# 변경 이력

`api-log-spring-boot-starter`의 모든 주요 변경 사항을 기록합니다.

형식은 [Keep a Changelog](https://keepachangelog.com/ko/1.1.0/)를 따르며, 본 프로젝트는 [Semantic Versioning](https://semver.org/lang/ko/)을 준수합니다.

## [Unreleased]

## [3.1.0] — 스타터가 애플리케이션의 JPA 스캔, executor, Jackson 모듈을 바꾸지 않게 수정

3.0.1 리뷰에서 나온 문제들을 고쳤습니다. 그중 몇 가지는
애플리케이션이 의존하고 있었을 수 있는 동작을 바꿉니다. 그런 항목을 먼저
적고 각각 무엇을 하면 되는지 함께 적었습니다.

### 동작 변경 — 업그레이드 전에 읽어 주세요

- **JPA: 스타터가 더 이상 `@EntityScan`과 `@EnableJpaRepositories`를 적용하지
  않습니다.** JPA 자동 구성에 붙어 있던 이 두 어노테이션이 애플리케이션
  전체에 대해 Spring Boot의 기본 동작을 꺼 버렸습니다. 직접 `@EntityScan`을
  선언하지 않으면 애플리케이션의 엔티티가 발견되지 않았고, 직접
  `@EnableJpaRepositories`를 선언하지 않으면 리포지토리가 만들어지지
  않았습니다. 이제 스타터는 `ApiLogEntity`(관리 대상 타입 목록에 덧붙임)와
  `ApiLogRepository` 빈만 더합니다.
  *마이그레이션:* 대부분의 애플리케이션은 바꿀 것이 없지만, Spring Boot가
  이제 무엇을 찾는지는 확인하세요. 기본 스캔이 다시 동작하므로, 스타터의
  어노테이션이 적용되던 동안 등록되지 않던 애플리케이션 패키지 아래의
  `@Entity` 클래스와 Spring Data 리포지토리 인터페이스가 이제 발견됩니다.
  리포지토리 빈이 만들어지고, 테이블은 `spring.jpa.hibernate.ddl-auto` 설정에
  따라 검증되거나 생성됩니다. 그중 빠져 있어야 하는 것이 있다면(예: 다른
  영속성 유닛에 속한 것) `@EntityScan` / `@EnableJpaRepositories`를 직접
  선언하세요. 우회책으로 스캔 어노테이션에 `kr.devslab.apilog...` 패키지를
  추가해 두었다면 그대로 동작하고(스타터는 `ApiLogRepository`가 이미 정의돼
  있으면 물러납니다), 지워도 됩니다. 이 문제 때문에만 추가한 스캔
  어노테이션도 지울 수 있습니다. `PersistenceManagedTypes` 빈이 여러 개인
  애플리케이션에서는 그중 하나만 `ApiLogEntity`를 받습니다. `@Primary`인 빈,
  없으면 이름이 `persistenceManagedTypes`인 빈, 그것도 없으면 전부입니다(JPA
  백엔드 가이드의 "영속성 유닛이 여러 개일 때" 참고).
- **리스너의 executor는 더 이상 `Executor` 빈이 아니고, 리스너는 더 이상
  `@Async`를 쓰지 않습니다.** `apiLogPlatformThreadExecutor` /
  `apiLogVirtualThreadExecutor`가 등록되면 Spring Boot의
  `applicationTaskExecutor`가 물러났기 때문에, 이 빈이 유일한 `Executor`가
  되어 애플리케이션의 모든 `@Async` 메서드가 스레드 20개짜리
  `ApiLogEvent-*` 풀에서 실행됐습니다. 두 빈(그리고
  `ApiLogCoreAutoConfiguration`의 같은 이름의 `@Bean` 메서드)은
  **삭제됐습니다**. 로깅 executor는 이제 `ApiLogEventExecutor` 타입의 빈
  하나이고 이름은 `apiLogEventExecutor`입니다. 이 타입은 `Executor`가 아니고,
  그 뒤의 풀은 빈이 아니며, 리스너는 로그 쓰기를 여기에 직접 제출합니다.
  스타터가 등록하는 어떤 것도 더 이상 애플리케이션의 executor로 선택될 수
  없습니다. Spring Boot가 task executor를 등록하지 않는 애플리케이션(자체
  `ExecutorService` / `Executor` 빈이 있거나
  `TaskExecutionAutoConfiguration`을 제외한 경우)에서도 마찬가지입니다.
  *마이그레이션:*
    - 애플리케이션의 `@Async` 메서드는 이제 스타터가 없을 때 실행되던 곳에서
      실행됩니다. Spring Boot의 `applicationTaskExecutor`(`spring.task.execution.*`로
      설정, 기본 큐는 무제한)이거나, 애플리케이션의 구성이 고른 executor입니다.
      자신의 작업에 api-log 풀의 한도를 기대하고 있었다면
      `spring.task.execution.pool.*`을 설정하세요.
    - **`spring.task.execution.*`은 더 이상 로깅 풀에 닿지 않습니다.**
      3.0.1까지의 문서는 리스너를 `spring.task.execution.pool.*`과
      `thread-name-prefix: api-log-`로 조정하라고 안내했습니다. 이 속성들은
      이제 애플리케이션의 `applicationTaskExecutor`만 설정합니다. api-log
      때문에 넣어 둔 설정이 남아 있다면 지우고(그대로 두면 애플리케이션의
      `@Async` 스레드 이름이 `api-log-*`가 됩니다), 로깅 풀의 크기는
      `ApiLogEventExecutor` 빈을 선언해서 정하세요.
    - **`AsyncConfigurer`와 `taskExecutor` 빈은 더 이상 로그 쓰기가 실행되는
      곳을 정하지 않습니다.** 둘 중 하나로 리스너를 특정 풀에 올려 두었다면,
      그 풀을 감싼 `ApiLogEventExecutor` 빈을 선언하세요.
    - `apiLogPlatformThreadExecutor`나 `apiLogVirtualThreadExecutor`를 이름
      또는 타입으로 주입받고 있었다면 그 주입 지점은 더 이상 api-log 빈으로
      해석되지 않습니다. `ApiLogEventExecutor`를 주입받거나, 더 좋게는 자체
      executor를 쓰세요. 로깅 executor는 가득 차면 작업을 버립니다.
    - executor를 교체하려면 `ApiLogEventExecutor` 타입의 빈(이름은 무엇이든)을
      선언하세요. 스타터의 빈은 물러납니다. 스레드 풀은 별도의 빈으로 만들지
      말고 그 `@Bean` 메서드 안에서 만드세요. `Executor` 빈이 생기면 Spring
      Boot의 `applicationTaskExecutor`가 다시 물러나고 그 빈이 `@Async`의
      기본값이 될 수 있습니다. 설정 레퍼런스의 "비동기 executor" 참고.
    - Spring 컨텍스트 밖에서(또는 `ApiLogEventExecutor` 빈이 없는
      컨텍스트에서) 직접 만든 `ApiEventListener`는 발행 스레드에서 씁니다.
      스타터를 쓰는 애플리케이션에 선언한 리스너 빈은 executor를 스스로
      찾습니다.
- **타입이 지정된 HTTP 호출은 본문 없는 응답에 `null`을 반환합니다.**
  `getSyncTyped` / `deleteSyncTyped` / `sendTyped` 등은 `204 No Content`나
  본문이 빈 2xx에서 `IllegalArgumentException`을 던지고 호출을 `ERROR`로
  기록했습니다. 이제 `null`을 반환하고(비동기는 `null`로 완료,
  `ReactiveApiClientUtil`은 빈 상태로 완료) `SUCCESS`로 기록합니다.
  *마이그레이션:* "본문 없음"을 그 예외로 판별하던 코드는 `null`(또는 빈
  `Mono`)을 확인하도록 바꾸세요.
- **`request_id`와 `endpoint`는 잘립니다. 기본 길이는 번들 테이블의 컬럼
  폭입니다.** 36자 / 255자를 넘는 값은 PostgreSQL이 INSERT를 거부했고, 그
  호출은 로그 행을 잃었습니다. 이제 세 writer 모두 앞 36자 / 255자를
  저장합니다. writer는 실제 테이블을 들여다보지 않습니다. 제한은
  `api.log.limits.request-id`(기본 `36`)와 `api.log.limits.endpoint`(기본
  `255`)에서 오고, `0`이면 그 컬럼은 자르지 않습니다.
  *마이그레이션:*
    - 테이블을 번들 DDL로 만들었다면(`BUILTIN`, `FLYWAY`, 또는 스크립트를
      직접 적용) 설정할 것이 없습니다. 36자를 넘는 `requestId`를 직접
      넘긴다면 앞 36자로 조회하고, ID가 그 길이 안에서 유일하도록 하세요.
    - **`api_log` 컬럼이 더 넓다면 제한을 실제 폭으로 설정하세요. 그렇지
      않으면 지금까지 온전히 저장되던 값이 잘립니다.** 컬럼을 직접 넓힌
      경우와, Hibernate가 테이블을 만든 경우(`api.log.schema.management=none`에
      `spring.jpa.hibernate.ddl-auto=create` / `update`)가 해당합니다.
      Hibernate는 `request_id`를 `VARCHAR(255)`로 만듭니다. 이런
      애플리케이션은 3.0.1까지 60자짜리 요청 ID를 온전히 저장했습니다.
      업그레이드 후에는 `api.log.limits.request-id=255`를 설정하지 않으면 앞
      36자만 저장하고, 전체 ID로 조회하면 아무것도 찾지 못합니다.
    - 직접 구현한 `ApiLogWriter`는 자동으로 잘리지 않습니다.
      `ApiLogColumnLimits` 빈을 주입받아 쓰세요.
- **애플리케이션의 Jackson 모듈이 이제 `ObjectMapper`에 적용됩니다(전에는
  조용히 버려졌습니다).** 3.0.1까지 스타터는 Spring Boot가 모아 둔 모듈
  목록을 통째로 바꿨기 때문에, 애플리케이션의 `Module` 빈과 `@JsonComponent` /
  `@JsonMixin` 클래스가 Spring Boot의 `ObjectMapper`에 아무 영향도 주지
  못했습니다. 이제 스타터가 없을 때와 똑같이 설치됩니다. 이것이 수정이고,
  그 결과 애플리케이션이 만들고 받는 JSON이 달라질 수 있습니다. HTTP 응답과
  요청 바인딩, 그리고 스타터가 직접 직렬화하는 값(번들 클라이언트가 보내는
  요청 본문, 타입 지정 응답 매핑, `api_log`에 저장되는 내용)이 해당합니다.
  등록만 돼 있고 효과가 없던 날짜나 금액 직렬화기가 효과를 내기 시작합니다.
  *마이그레이션:* 업그레이드 전후로 응답 계약 테스트를 돌리세요(또는 실제
  응답 몇 개를 비교하세요). 원하지 않는 방향으로 출력이 달라졌다면 원인은
  애플리케이션이 등록한 모듈입니다. 그 `Module` 빈이나 `@JsonComponent`를
  지우거나 처리 대상을 좁히세요.
- **로깅 큐가 가득 차면 호출을 실패시키는 대신 로그 쓰기를 버립니다.**
  플랫폼 스레드 풀이 포화되면 `TaskRejectedException`이 `publishEvent`를 지나
  `RestApiClientUtil` 호출자에게 전파됐습니다. 외부 호출이 아예 나가지
  않거나, 성공한 호출이 실패로 보고되고 `ERROR`로 기록됐습니다. 이제 로깅
  executor는 경고와 함께 그 쓰기를 버리고(첫 번째와 이후 100번째마다 로그),
  두 HTTP 클라이언트는 이벤트 발행 실패를 밖으로 내보내지 않습니다. 이
  executor에는 로그 쓰기만 제출되므로 다른 작업이 버려지는 일은 없습니다.
  *마이그레이션:* 없습니다. 그 예외를 역압 신호로 쓰고 있었다면
  `api-log executor cannot accept more work` 경고를 지켜보거나
  `ApiLogEventExecutor.droppedCount()`를 읽으세요.
- **번들 클라이언트는 애플리케이션이 등록한 이벤트 리스너의 예외도
  삼킵니다.** "이벤트 발행 실패를 밖으로 내보내지 않는다"에는 api-log의
  리스너가 아닌 것도 포함됩니다. `ApiCallInitiatedEvent`,
  `ApiCallSuccessEvent`, `ApiCallErrorEvent`에 동기 `@EventListener`를 등록해
  두었고 그 리스너가 예외를 던지면, `RestApiClientUtil` /
  `ReactiveApiClientUtil`은 이제 그 예외를 WARN으로 로깅하고 계속
  진행합니다. 3.0.1까지는 호출자에게 전파됐습니다.
  *마이그레이션:* 이런 리스너로 외부 호출을 막거나 실패시키지 마세요. 그
  검사는 클라이언트를 호출하기 전에 하세요. `ApplicationEventPublisher`로
  직접 발행하는 이벤트는 영향이 없습니다.
- **`retryListener` 빈이 사라졌습니다.** `RetryConfig`가 등록하던
  `RetryListener`는 아무도 설정하지 않는 재시도 컨텍스트 속성을 읽었기 때문에
  아무 일도 하지 않았는데, Spring Retry는 이것을 애플리케이션의 모든
  `@Retryable` 메서드에 붙였습니다. `RetryConfig`는 계속 `@EnableRetry`를
  켭니다.
  *마이그레이션:* 그 빈을 이름으로 주입받지 않았다면 없습니다.
- **로그 쓰기가 이제 실제로 재시도됩니다.** 아래 참고. 모든 예외를
  재시도하고, 최대 세 번의 시도마다 데이터베이스에 닿지 못할 때 writer가
  쓰는 시간이 들며, 그 사이에 1초 대기가 두 번 있습니다. JDBC 풀이라면 각
  시도는 먼저 커넥션을 기다립니다. HikariCP의 기본 `connection-timeout`
  30초에서는 로그 쓰기 하나가 실패로 기록되기까지 리스너 스레드를 약
  92초(3 × 30초 + 2초) 동안 잡을 수 있습니다. 그러면 기본 풀(스레드 20개, 큐
  100)은 잘해야 초당 실패 쓰기 10건 정도를 처리하고, 커넥션 대기가 길면
  훨씬 적습니다. 그 이상은 큐가 차서 데이터베이스가 돌아올 때까지 로그
  쓰기가 버려집니다. 외부 호출은 이 때문에 느려지지 않습니다.
  *마이그레이션:* 필요 없습니다. 장애 중에 잃는 행을 줄이려면 커넥션
  타임아웃을 낮추거나, `RetryTemplate` 또는 `ApiLogEventExecutor`를 직접
  제공하거나, virtual thread를 켜세요. 숫자는 재시도 처리 가이드에 있습니다.

### 수정

- **로그 쓰기 재시도가 한 번도 실행되지 않았습니다.** 리스너의 핸들러에
  `@Retryable(maxAttempts = 3)`이 붙어 있었지만 핸들러가 모든 예외를 직접
  잡았기 때문에 Spring Retry는 실패를 보지 못했고, 한 번 실패한 로그 쓰기는
  사라졌습니다. 이제 핸들러 안에서 `RetryTemplate`으로 재시도합니다. 최대
  3회, 1초 간격으로 시도하고 그래도 실패하면 로그로 남기고 버립니다. 예외를
  던지는 writer(JPA, MyBatis)에 해당합니다. R2DBC writer는 구독만 걸고 바로
  반환하며 실패를 자신의 로그에 남깁니다.
- **애플리케이션의 Jackson 모듈이 버려졌습니다.** Blackbird 커스터마이저가
  `modulesToInstall(new BlackbirdModule())`을 호출했는데, 이 호출은 Spring
  Boot가 모아 둔 목록을 통째로 바꿉니다. 그래서 애플리케이션의 `Module` 빈과
  `@JsonComponent` / `@JsonMixin` 모듈이 `ObjectMapper`에서 빠졌습니다. 이제
  Blackbird는 그 목록에 추가됩니다.
- **성공 이벤트 발행 실패가 성공한 호출을 에러로 바꿨습니다.** 성공 이벤트가
  `try` 안에서 발행됐고, 그 `catch`는 에러 이벤트를 발행한 뒤 다시
  던졌습니다. 이제 성공 이벤트는 그 뒤에서 발행됩니다.
- **`rest.client.connect-timeout`을 읽기만 하고 쓰지 않았습니다.** 쓰이지 않던
  필드를 지웠고, Javadoc은 더 이상 이 속성이 적용된다고 말하지 않습니다. JDK
  클라이언트에 "합리적인 기본값"이 있다는 주석은 틀렸습니다. 지정하지 않으면
  연결 타임아웃이 없습니다. 이 속성은 여전히 적용되지 않습니다(*바뀌지 않은
  것* 참고).

### 추가

- `api.log.limits.request-id`와 `api.log.limits.endpoint` — writer가
  저장하는 값의 최대 길이(기본 36과 255, `0`은 자르지 않음, 음수면 시작
  단계에서 멈춤).
- `ApiLogColumnLimits` (`api-log-core`, 패키지 `kr.devslab.apilog.spi`) — 그
  제한과, 번들 writer가 쓰는 자르기를 담은 빈. `JpaApiLogWriter`,
  `MybatisApiLogWriter`, `R2dbcApiLogWriter`에 이것을 세 번째 인자로 받는
  생성자가 추가됐습니다. 인자 두 개짜리 생성자는 그대로 있고 기본값을
  씁니다.
- `ApiLogEventExecutor` (`api-log-core`, 패키지
  `kr.devslab.apilog.listener`) — 리스너가 쓰기를 실행하는 executor. 교체하려면
  직접 선언하세요.
- `ApiEventListener(ApiLogWriter, RetryTemplate)`,
  `ApiEventListener(ApiLogWriter, RetryTemplate, ApiLogEventExecutor)` 생성자와
  `ApiEventListener.EXECUTOR_BEAN_NAME`, `MAX_ATTEMPTS`, `BACKOFF_MILLIS`.
- 자체 구성을 가진 애플리케이션을 스타터와 함께 띄워 그 구성이 살아남는지
  확인하는 테스트: 엔티티와 리포지토리(직접 선언한 스캔 어노테이션이 있는
  경우와 없는 경우, 실제 PostgreSQL), Spring Boot의 task executor와
  애플리케이션의 `@Async` 메서드(애플리케이션에 `ExecutorService` 빈만 있는
  경우와 Spring Boot의 task execution 자동 구성을 제외한 경우 포함), Jackson
  모듈, 번들 DDL보다 컬럼이 넓은 테이블.

### 바뀌지 않은 것

- `rest.client.connect-timeout`은 3.0.1에서 정한 대로 여전히 적용되지
  않습니다. 설정 레퍼런스가 이제 이 사실을 밝히고, `ClientHttpRequestFactory`를
  직접 선언해 연결 타임아웃을 거는 방법을 보여 줍니다.
- 스키마 마이그레이션은 없습니다. 번들 DDL에서 `request_id`는
  `VARCHAR(36)`, `endpoint`는 `VARCHAR(255)` 그대로입니다.
- 로그 쓰기 재시도는 일시적 실패로 한정하지 않았습니다. 둘을 구분하려면
  `api-log-core`가 의존하지 않는 백엔드별 예외 타입이 필요하고, 잘못
  분류하면 재시도로 살릴 수 있었던 행을 잃습니다. 그래서 절대 성공할 수
  없는 쓰기도 세 번 시도합니다.
- `ReactiveApiClientUtil`의 타입 지정 메서드는 2xx 본문을 요청한 타입으로
  매핑할 수 없을 때 여전히 `SUCCESS`로 기록합니다(반환된 `Mono`는
  실패합니다). 블로킹 클라이언트는 이 경우 `ERROR`로 기록합니다. 타입 지정
  메서드는 `send(...)`를 거치도록 돼 있어서 `send`를 재정의한 서브클래스가
  모든 호출을 볼 수 있습니다. 순서를 바꾸면 그런 재정의를 건너뛰게 됩니다.
  이 차이는 이제 리액티브 가이드와 Javadoc에 적혀 있습니다.
- 코어 자동 구성은 여전히 `@EnableAsync`를 켭니다. 리스너에는 더 이상
  필요하지 않지만, 애플리케이션이 자신의 `@Async` 메서드를 위해 여기에
  의존하고 있을 수 있습니다.
- MyBatis 백엔드의 `@MapperScan`은 그대로입니다.
- 새 JPA 구성은 AOT(네이티브 이미지) 처리에서 검증하지 않았습니다.
  `PersistenceManagedTypes` 빈이 여러 개인 애플리케이션에서 영속성 유닛을
  고르는 규칙은 빈 수준에서만 테스트했고, 실제 데이터베이스 두 개를 가진
  애플리케이션으로는 검증하지 않았습니다.

## [3.0.1] — HTTP 클라이언트 버그 픽스: body의 Content-Type + PATCH 메서드 지원

HTTP 클라이언트 유틸 (`RestApiClientUtil` / `ReactiveApiClientUtil`)의 두 가지
버그가 첫 실제 컨슈머인 `devslab-examples`의 `api-log-*-demo` 셋이
`@RequestBody` 어노테이션된 Spring 컨트롤러를 통한 POST/PUT/PATCH 경로를
실행하면서 표면화됨.

### 수정

- **POST/PUT/PATCH body에 `Content-Type` 헤더 누락.** 유틸이 body를 Jackson으로
  직렬화한 후 결과 `String`을 `RestClient.body(String)` /
  `WebClient.bodyValue(String)`에 전달 — Spring의 `StringHttpMessageConverter`가
  raw String body의 기본값인 `Content-Type: text/plain;charset=ISO-8859-1`로
  내보냄. 다운스트림에서 `@RequestBody Foo`로 바인딩하는 서비스가 Unsupported
  Media Type으로 거부. 양쪽 `exchange()` 메서드에서 `application/json` 명시.
- **`patchSync*` / `patchAsync*`가 완전히 깨져 있었음.** auto-config가
  `SimpleClientHttpRequestFactory` (`java.net.HttpURLConnection` 기반) 등록 —
  `setRequestMethod`가 `ProtocolException: Invalid HTTP method: PATCH` 던짐
  (오래된 JDK 한계). `JdkClientHttpRequestFactory` (`java.net.http.HttpClient`
  기반, Java 11+)로 교체, 5개 HTTP verb 모두 지원. read-timeout 속성 유지,
  connect-timeout 기본값은 `HttpClient` 내장 기본값에 위임.

### 추가 — End-to-end 통합 테스트 커버리지

`core/src/test/java/.../util/`에 4개 새 테스트 클래스 (총 65개 케이스):

- **`RestApiClientUtilWireIT`** / **`ReactiveApiClientUtilWireIT`** —
  MockWebServer로 wire-level 검증. body-carrying verb별 `Content-Type`, 정확한
  body 바이트, UTF-8 인코딩 (한글 + 이모지 round-trip), 큰 body (32 KB),
  HTTP 메서드 전파, 내부 필드 (`ApiRequest.requestId` 등)가 wire 헤더로 새지
  않음 — 모두 검증.
- **`RestApiClientUtilSpringE2EIT`** / **`ReactiveApiClientUtilSpringE2EIT`** —
  실제 `@SpringBootTest` + `@RequestBody Foo` 받는 `@RestController` 띄움.
  servlet (Tomcat) / reactor-netty 각각. 테스트 클래스패스에 두 starter 다
  있으니 `spring.main.web-application-type`을 명시 고정. 5개 verb 전체 +
  4xx/5xx propagation + 유니코드/중첩 객체/null 필드 round-trip.

기존 `RestApiClientUtilRoutingTest` / `ReactiveApiClientUtilRoutingTest`
(subclass 기반, 실제 HTTP 안 함)는 두 버그 모두 못 잡았음 — 네트워크 layer에
닿지 않았기 때문. 새 IT 클래스들이 그 갭을 메우고 향후 HTTP 클라이언트
리팩토링에 대한 회귀 보장 역할.

### 호환성

- **API 변경 없음.** `RestApiClientUtil` / `ReactiveApiClientUtil` 메서드 시그니처
  그대로. `3.0.0`에서 엄격한 drop-in 업그레이드.
- **raw non-JSON String body 동작 변경.** `3.0.1` 전엔 raw String payload가
  `text/plain`으로 나갔음. 이제 모든 body-carrying 호출이 `application/json`
  으로. 아웃바운드 호출에 다른 content type이 정말 필요하면 Spring의
  `RestClient` / `WebClient`를 직접 사용 — api-log 래퍼는 설계상 JSON 전용
  (라이브러리 전체가 JSON + JSONB 중심).
- **`ClientHttpRequestFactory` bean swap.** 컨슈머가 `@ConditionalOnMissingBean`
  으로 자체 `ClientHttpRequestFactory`를 제공하면 그게 계속 우선; default
  factory만 바뀜.

### `3.0.0`에서 올라오기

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

`3.0.0` 사용자 모두 권장 — 실제 Spring 컨트롤러로 body-carrying 메서드를
호출하는 모든 컨슈머에 영향.

## [3.0.0] — Spring-major 정렬 버전 정책

**`0.6.0`의 재번호링** — 새 [Spring-major 정렬 버전 정책](https://github.com/devslab-kr/.github/blob/main/.github/VERSIONING.md#한국어)에 따름. API / 동작 / 의존성 변경 전혀 없음 — 메이저 숫자를 `0.6` → `3.0`으로 올려서 이 라인의 타겟 Spring Boot 메이저 (Spring Boot 3)와 일치시킴. 발행된 JAR 바이트는 `0.6.0`과 동일 (POM의 버전 좌표만 다름).

앞으로 모든 Spring Boot 3 릴리즈는 `3.x.y` 라인. 기존 `0.6.0` 아티팩트는 historical reference로 Maven Central에 잔존.

### `0.6.0`에서 올라오기

```diff
- implementation("kr.devslab:api-log-jpa:0.6.0")
+ implementation("kr.devslab:api-log-jpa:3.0.0")
- implementation("kr.devslab:api-log-r2dbc:0.6.0")
+ implementation("kr.devslab:api-log-r2dbc:3.0.0")
- implementation("kr.devslab:api-log-mybatis:0.6.0")
+ implementation("kr.devslab:api-log-mybatis:3.0.0")
```

다른 변경 없음. `ApiLogWriter` SPI 동일, 자동 설정 형태 동일.

## [0.6.0] — 멀티모듈 분리 (Gradle), JPA / R2DBC / MyBatis 백엔드 선택 지원

### Changed

- **단일 `api-log-spring-boot-starter` 아티팩트가 분리됐습니다.** 이제는 멀티모듈 Gradle 빌드입니다. 사용자는 `api-log-core` + 백엔드 1개를 직접 골라 추가:

  | 아티팩트 (Maven 좌표) | 역할 |
  | --- | --- |
  | `kr.devslab:api-log-core` | 이벤트, SPI, async 리스너, HTTP 클라이언트 유틸 |
  | `kr.devslab:api-log-jpa` | JPA + Hibernate 영속화 (v0.5.x 동작 그대로) |
  | `kr.devslab:api-log-r2dbc` | 리액티브 R2DBC 영속화 — JDBC 의존성 없음 |
  | `kr.devslab:api-log-mybatis` | MyBatis mapper 영속화 |

  v0.5.x에서 가장 비슷한 드롭인은 `api-log-jpa`입니다 (자동으로 `api-log-core`를 가져옴).

- **빌드 시스템: Maven → Gradle 8.10**. easy-paging 컨벤션 적용 — 모듈마다 Vanniktech maven-publish, CI에서는 publish 플러그인의 property-driven 설정과 충돌하지 않도록 configuration cache 비활성화. Maven 파일은 사라졌고, `./gradlew build`가 유일한 빌드 경로입니다.

- **패키지 이름 변경** (구조 정리 차원):
  - `kr.devslab.apilog.model.dto.ApiRequest` → `kr.devslab.apilog.dto.ApiRequest`
  - `kr.devslab.apilog.model.dto.ApiResponse` → `kr.devslab.apilog.dto.ApiResponse`
  - `kr.devslab.apilog.model.ApiLogEntity` → `kr.devslab.apilog.jpa.model.ApiLogEntity` (`api-log-jpa`로 이동)
  - `kr.devslab.apilog.repository.ApiLogRepository` → `kr.devslab.apilog.jpa.repository.ApiLogRepository`
  - `kr.devslab.apilog.service.ApiLogService` → `kr.devslab.apilog.jpa.writer.JpaApiLogWriter`로 대체 (새 `ApiLogWriter` SPI 구현)

### Added

- **`ApiLogWriter` SPI** (`kr.devslab.apilog.spi.ApiLogWriter`) — 모든 백엔드가 구현하는 3-메서드 인터페이스 (`writeInitiated`, `writeSuccess`, `writeError`). 코어 리스너는 사용자가 추가한 백엔드 아티팩트가 등록한 writer 빈으로 이벤트를 라우팅합니다.
- **`api-log-r2dbc`** — R2DBC의 `DatabaseClient`로 PostgreSQL과 통신하는 리액티브 백엔드. JSONB 바인딩은 R2DBC PostgreSQL 드라이버의 묵시적 `TEXT → JSONB` 캐스트를 활용, 별도의 `::jsonb` 작업이 필요 없음. 순수 리액티브 스키마 초기화 (`R2dbcScriptDatabaseInitializer`) 제공 — JDBC 끌어들이지 않음.
- **`api-log-mybatis`** — `@Mapper` 인터페이스 기반 MyBatis 백엔드. JSONB 컬럼은 `CAST(#{...,jdbcType=VARCHAR} AS jsonb)` 구문으로 처리해서 별도의 `TypeHandler`가 필요 없음.
- **`:core`에서 공유하는 SPI 헬퍼**:
  - `HttpErrorExtractor` — 던져진 예외에서 HTTP 상태 / 본문 추출 (기존 `ApiLogService` 내부 로직 분리).
  - `PayloadJsonMapper` — 모든 writer가 사용하는 JSON 문자열 / `JsonNode` 변환.

### Fixed

- **`V1.0__create_api_log.sql`이 이제 멱등합니다.** `CREATE TABLE`과 `CREATE INDEX` 둘 다 `IF NOT EXISTS` 추가. 기존에는 BUILTIN 모드에서 두 번째 부팅 시 "relation already exists" 에러가 발생할 수 있었음 (Hibernate `ddl-auto`가 잡아주지 않으면).

### v0.5.2에서 마이그레이션

의존성 좌표 변경:

```xml
<!-- v0.5.x -->
<dependency>
    <groupId>kr.devslab</groupId>
    <artifactId>api-log-spring-boot-starter</artifactId>
    <version>0.5.2</version>
</dependency>

<!-- v0.6.0 — JPA 백엔드 (기존 사용자에게 가장 가까운 드롭인) -->
<dependency>
    <groupId>kr.devslab</groupId>
    <artifactId>api-log-jpa</artifactId>
    <version>0.6.0</version>
</dependency>
```

이동된 타입을 직접 import 하던 경우 패키지 업데이트:

```java
// Before
import kr.devslab.apilog.model.dto.ApiRequest;
import kr.devslab.apilog.model.ApiLogEntity;

// After
import kr.devslab.apilog.dto.ApiRequest;
import kr.devslab.apilog.jpa.model.ApiLogEntity;
```

리액티브 (R2DBC) 또는 MyBatis로 전환하려는 경우: `api-log-jpa` 대신 `api-log-r2dbc` / `api-log-mybatis`만 바꿔 끼우면 됩니다 — 동일한 `ApiLogWriter` 계약, 동일한 `api_log` 테이블.

## [0.5.2] — 실제 consumer 앱에서 빈 등록 문제 픽스

### Fixed

- **`RestApiClientUtil`, `AsyncConfig`, `JacksonConfig`, `RestClientConfig`가 실제 consumer 앱에서 등록되지 않던 버그.** Consumer의 `@ComponentScan`이 `kr.devslab.apilog` 패키지까지 닿아야 했는데, base package가 다른 앱들은 안 닿음. 스타터 테스트만 통과한 이유: `TestApp`이 패키지 루트에 있어서 전체 스캔. 실제 사용 시:
    - `@Autowired RestApiClientUtil` → `NoSuchBeanDefinitionException`
    - Blackbird `ObjectMapper`가 없었음 — Spring Boot 기본값 사용
    - 커스텀 async executor가 없었음 — Spring Boot 기본값 사용
    - 타임아웃·메시지 컨버터 설정된 `RestClient`가 없었음
- 픽스: `ApiLogAutoConfiguration`을 3개의 `@AutoConfiguration`으로 분리, `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` (Spring Boot 3 discovery)에 다 등록:
    - `ApiLogAutoConfiguration` — 코어 (이벤트 리스너, 서비스, 스키마 초기화, async executor, Blackbird `ObjectMapper`, retry config)
    - `RestApiClientAutoConfiguration` — 블로킹 HTTP, `@ConditionalOnClass(RestClient.class)` 게이트 (`RestClient`, `MappingJackson2HttpMessageConverter`, `ClientHttpRequestFactory`, `RestApiClientUtil` 등록)
    - `ReactiveApiClientAutoConfiguration` — 리액티브 HTTP, `@ConditionalOnClass(WebClient.class)` 게이트 (자동 구성된 `WebClient.Builder`에서 `ReactiveApiClientUtil` 등록)
- `RestApiClientUtil`에서 `@Component` 제거. Auto-config의 `@Bean` (`@ConditionalOnMissingBean`)이 등록.

### Changed

- **`spring-boot-starter-web`가 `<optional>true</optional>`로 변경.** 순수 WebFlux 앱에 Servlet 스택을 강제로 들이지 않음. 블로킹 `RestApiClientUtil`을 쓰는 사용자는 직접 `spring-boot-starter-web` (또는 `spring-web`) 추가 — 대부분의 Servlet 앱은 이미 갖고 있음.
- Spring 자체 옵셔널 통합과 같은 패턴이고, easy-paging-spring-boot-starter의 compileOnly 접근과 일치.

### Removed (내부 정리)

- `RestClientConfig`가 우연히 노출하던 미사용 `RestTemplate` 빈. `RestClient` (Spring 6+ 권장) 또는 본인이 직접 선언.
- 독립 `AsyncConfig.java` / `JacksonConfig.java` / `RestClientConfig.java` 파일. 내용이 auto-config들로 이동.

### v0.5.1에서 마이그레이션

- (망가진) `@ComponentScan`에 의존하고 있었다면 — 사실 `RestApiClientUtil`을 제대로 못 받고 있었던 것. 빌드 resolve되면 이제 정상 등장.
- 순수 WebFlux 앱이고 블로킹 클라이언트 안 썼다면, optional 변경으로 Tomcat 등이 더 이상 transitive로 안 옴. 깔끔.
- 조용히 `RestTemplate` 빈에 의존하고 있었다면 — 본인이 직접 선언; 더 이상 등록 안 됨.

## [0.5.1] — 리액티브 (WebFlux) 클라이언트 + end-to-end HTTP 테스트

### Added

- **`ReactiveApiClientUtil`** — `WebClient` 기반 리액티브 클라이언트. `RestApiClientUtil`과 동일한 메서드 표면 (5개 verb × raw / typed + `send()` / `sendTyped()` 코어)이지만 `Mono<ApiResponse>` / `Mono<T>` 반환. 동일한 이벤트 발행 계약, 동일한 `api_log` 행. `spring-webflux`가 클래스패스에 있을 때 `ReactiveApiClientConfig`가 자동 등록. 새 [리액티브 가이드](guides/reactive.md) 참고.
- **`RestApiClientUtilHttpIntegrationTest`** + **`ReactiveApiClientUtilHttpIntegrationTest`** — `MockWebServer` + Testcontainers PostgreSQL로 end-to-end 커버리지. 양쪽 클라이언트로 실제 HTTP 트래픽, 비동기 리스너로 실제 DB INSERT, 그 다음 `api_log` 행에 대한 단언.
- **`ReactiveApiClientUtilRoutingTest`** — 리액티브 verb 라우팅을 위한 빠른 mock 기반 단위 테스트.

### Fixed

- `ApiLogService.saveApiCallError`가 Spring WebFlux의 `WebClientResponseException` (HttpStatusCodeException과 별개 계층)에서 `status_code`와 `responseBody`를 추출하도록 수정. 이전에는 리액티브 4xx/5xx ERROR 행의 `status_code = NULL`이었음. `spring-webflux`를 안 가져오는 사용자에게 영향 없도록 리플렉션 duck-typing 사용.

### 의존성 노트

- `spring-webflux`와 `reactor-netty-http`는 `<optional>true</optional>` 선언 — 리액티브 클라이언트 안 쓰는 사용자는 무비용.
- test scope: `com.squareup.okhttp3:mockwebserver` 4.12.0, `io.projectreactor:reactor-test`.

### v0.5.0에서 마이그레이션

하위 호환 — v0.5.0의 모든 API 보존. 리액티브 클라이언트를 쓰려면 `spring-webflux` + `reactor-netty-http`를 의존성에 추가.

## [0.5.0] — PUT / DELETE / PATCH + 코어 API로 재시도 correlation

### Added

- **`RestApiClientUtil`에 PUT / DELETE / PATCH 편의 메서드** — 기존 GET/POST 패턴을 따르는 12개 신규 메서드: `putSync`, `putSyncTyped`, `putAsync`, `putAsyncTyped`, `deleteSync`, `deleteSyncTyped`, `deleteAsync`, `deleteAsyncTyped`, `patchSync`, `patchSyncTyped`, `patchAsync`, `patchAsyncTyped` (각각 `String` / 타입 바디 / 타입 응답 오버로드 적절히).
- **코어 `send` / `sendAsync` / `sendTyped` / `sendAsyncTyped` API** — `(HttpMethod, ApiRequest)`를 직접 받음. 호출자가 명시적 `requestId`를 전달해 재시도 시도들이 correlation 키를 공유 — v0.4.0 재시도 가이드에서 지적한 갭을 채움.

### Changed (내부 — 공개 API 변경 없음)

- `RestApiClientUtil` 리팩토링: 22개 공개 메서드가 모두 코어 4개 `send*` 메서드로 흐름. try/catch/이벤트 발행 중복 코드 약 270줄이 한 곳으로 정리. 동작은 v0.4.0과 동일.

### Tests

- 새 `RestApiClientUtilRoutingTest` — 각 동사 메서드가 올바른 `HttpMethod`로 라우팅되고 `send(HttpMethod, ApiRequest)`가 호출자 제공 `requestId`를 존중하는지 검증.

### v0.4.0에서 마이그레이션

완전히 하위 호환 — v0.4.0의 모든 메서드 시그니처와 동작 보존. 새 메서드는 추가만.

## [0.4.0] — 버그 픽스: 실제 상태 코드, 구조화된 에러, 정직해진 재시도 문서

### Fixed

- **`RestApiClientUtil` raw 메서드가 실제 HTTP 상태 코드를 보고.** `getSync`, `postSync(String, String)`, `getAsync`, `postAsync(String, String)`이 실제 응답과 무관하게 `statusCode = 200` 하드코딩 (201, 204 다 200으로 저장). 타입 메서드(`*Typed`)는 영향 없었음. 내부적으로 `.body(String.class)` → `.toEntity(String.class)`로 전환.
- **`ApiLogService.saveApiCallError`가 Spring 예외에서 HTTP 상태 추출.** ERROR / RETRY_ERROR 행의 `status_code`는 항상 NULL이었음. 이제 `HttpStatusCodeException` / `RestClientResponseException`에서 추출.
- **`error_message` JSONB 컬럼이 문서 형식과 일치.** 이전엔 `toJsonNode(message)` — 예외 메시지 문자열만 — 으로 저장되어 문서의 `{type, message}` 약속과 모순. 이제 구조화: `{"type": "<FQCN>", "message": "<메시지>" [, "responseBody": "<업스트림 본문>"]}`.

### Docs

- **`retry-handling` 가이드 재작성**: `RestApiClientUtil`은 재시도 컨텍스트를 전파하지 않음(매 재시도마다 새 `request_id`). 재시도 타임라인 추적의 지원 경로는 이벤트 직접 발행. `ApiEventListener`의 `@Retryable` 로그 쓰기 재시도 섹션 추가.
- **`error_message` 레퍼런스 업데이트**: 새 `responseBody` 필드 문서화 (본문을 가진 HTTP 예외에만 존재).
- README 스키마 컬럼 정정: `event_type VARCHAR(50)` (이전 20), `request_id VARCHAR(36)` (이전 255).
- "Production-tested" / "Spring Retry integration with RETRY_ERROR events" 잘못된 주장 제거.
- Maven Central + CI 배지 READMEs에 추가.

### v0.3.0에서 마이그레이션

대부분 호환 — 같은 API. 주의:

- **raw 메서드 SUCCESS 행의 `status_code`**: 항상 200이었음, 이제 실제 반영 (201, 204 등). `status_code = 200`을 하드코딩한 쿼리는 조정 필요.
- **`error_message` JSONB 형식**: 원시 메시지 문자열 또는 `{"raw": "..."}` fallback이었음. 이제 구조화 `{type, message, responseBody?}`. `error_message ->> 'raw'` 쿼리는 더 이상 매치 안 됨 — `error_message ->> 'message'` 사용.
- **ERROR 행의 `status_code`**: 항상 NULL이었음. 이제 Spring 예외에서 추출 (타임아웃 같은 비-HTTP 예외는 NULL).

## [0.3.0] — BUILTIN 스키마 관리가 새 기본값

### Changed

- **BUILTIN이 새 기본 스키마 관리 전략.** v0.2.0이 스키마 관리를 옵트인(`NONE` 기본)으로 만들었지만, Flyway/Liquibase 안 쓰는 사용자는 첫 부팅에서 "테이블 없음" 에러를 봐야 했습니다. v0.3.0은 기본값을 `BUILTIN`으로 뒤집어 — 스타터가 Spring Boot의 `DataSourceScriptDatabaseInitializer`로 `CREATE TABLE IF NOT EXISTS`를 자동 실행. 테이블이 그냥 존재합니다.
- `V1.0__create_api_log.sql`이 `IF NOT EXISTS` 절을 사용해 멱등적 — 매 부팅마다 안전하게 재실행 가능. Flyway도 문제 없음 (`flyway_schema_history` 행이 핵심, SQL 결과가 아님).

### 전략 정리 (v0.3.0 이후)

- `api.log.schema.management=builtin` (기본) — 스타터가 부팅 시 테이블 생성
- `api.log.schema.management=flyway` — 스타터가 `FlywayConfigurationCustomizer` 등록 (Flyway 의존성 필요)
- `api.log.schema.management=none` — 스타터가 스키마에 손 안 댐; 사용자가 직접 DDL 적용

### v0.2.0에서 마이그레이션

- **`management=flyway` 명시한 경우:** 변경 불필요.
- **`management=none` 명시한 경우:** 변경 불필요.
- **`management`를 설정 안 한 경우 (v0.2.0 기본 NONE에 의존, 다른 곳에서 DDL 적용 중):** `management=none`을 명시해서 기존 동작 유지하거나, BUILTIN이 동작하도록 그대로 두기 (멱등적이라 기존 테이블과 충돌 없음).

## [0.2.0] — 스키마 관리 옵트인

### Changed

- **BREAKING: 스키마 관리가 옵트인 방식으로 변경.** v0.1.0은 Flyway를 강제로 깔고 번들 마이그레이션을 자동 실행했습니다. v0.2.0부터는 사용자가 선택:
    - `api.log.schema.management=none` (기본) — DDL 직접 적용 (Liquibase, 수동 `psql`, 자체 Flyway 흐름)
    - `api.log.schema.management=flyway` — 스타터가 `FlywayConfigurationCustomizer`를 등록해 자기 마이그레이션 위치를 Flyway에 추가
- `flyway-core`, `flyway-database-postgresql`이 `<optional>true</optional>`로 변경 — `management=flyway` 쓰는 사용자가 직접 Flyway 의존성 추가 필요.
- 마이그레이션 위치 이동: `classpath:db/migration/V1.0__create_api_log.sql` → `classpath:db/api-log/V1.0__create_api_log.sql` (사용자 기본 Flyway 위치와 충돌 방지).

### v0.1.0에서 마이그레이션

v0.1.0의 자동 마이그레이션에 의존하고 있었다면:

1. `org.flywaydb:flyway-core` (+ runtime의 `flyway-database-postgresql`)를 본인 의존성에 추가.
2. 설정에 `api.log.schema.management=flyway` 추가.

스키마를 직접 적용하고 싶다면 (운영 환경 권장):

1. [스키마 레퍼런스](reference/schema.md)의 SQL을 본인 마이그레이션 도구에 복사.
2. `api.log.schema.management`는 기본값(`none`) 그대로.

## [0.1.0] — 첫 공개

첫 공개 릴리스. 독립 Spring Boot starter로 재패키징.

### Changed

- **독립 Spring Boot Starter 라이브러리로 재구성.**
    - `groupId`: `com.devs.lab` → `kr.devslab`
    - `artifactId`: `api-log-starter` → `api-log-spring-boot-starter`
    - Java 패키지: `com.devs.lab.test.*` → `kr.devslab.apilog.*`
- 데모 애플리케이션 제거 (`ApiLogApplication`, `compose.yaml`, `Dockerfile.postgres`) — 순수 라이브러리.
- 앱 전용 의존성 제거: `spring-boot-devtools`, `spring-boot-docker-compose`, `spring-boot-starter-actuator`.
- 빌드에서 `spring-boot-maven-plugin` 제거 (라이브러리, 실행 jar 아님).

### Fixed

- Flyway 마이그레이션 경로: `db.migration/` → `db/migration/` (점 버전은 표준 Flyway 위치가 아니라 자동 적용되지 않았음).

### Added

- `LICENSE` (Apache 2.0) + `NOTICE`.
- Maven Central 발행에 필요한 `pom.xml` 메타데이터 (licenses, SCM, developers, organization).
- 양국어 README (영문 기본 + `README.ko.md`).
- 본 문서 사이트.

### 하이라이트

- `ApplicationEventPublisher`를 통한 비동기, 이벤트 드리븐 API 호출 로깅.
- `RestApiClientUtil` 내장 HTTP 클라이언트 — `GET` / `POST` × `sync` / `async` × `raw` / `typed`.
- 요청/응답/에러 본문의 PostgreSQL JSONB 저장.
- 재시도 시도를 위한 `RETRY_ERROR` 이벤트 타입 (사용자가 직접 발행하거나 본인의 `@Retryable` 래퍼를 통해).
- `ApiLogAutoConfiguration`을 통한 자동 구성, `@ConditionalOnMissingBean` 오버라이드.
- 서비스·리포지토리·리스너·Testcontainers 기반 PostgreSQL 통합까지 포괄적 테스트.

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
