# 스키마

스타터는 테이블 하나를 사용합니다: `api_log`. v0.3.0부터 **기본값 `api.log.schema.management=builtin`이 첫 부팅 시 이 테이블을 자동 생성**합니다 — 마이그레이션 도구 불필요. 세 가지 전략은 [`api.log.schema.management`](configuration.md#_2) 와 [설치 / 스키마 관리](../getting-started/installation.md#schema-management) 참고.

아래 SQL은 JAR 내부 `classpath:db/api-log/V1.0__create_api_log.sql`의 내용 그대로입니다 — 수동 적용(`schema.management=none`)이나 본인 마이그레이션에 복사할 때 유용합니다.

## 테이블 정의

```sql
CREATE TABLE api_log (
    id            BIGSERIAL    PRIMARY KEY,
    event_type    VARCHAR(50)  NOT NULL,
    request_id    VARCHAR(36)  NOT NULL,
    endpoint      VARCHAR(255) NOT NULL,
    payload       JSONB,
    response      JSONB,
    status_code   INT,
    error_message JSONB,
    timestamp     TIMESTAMP    NOT NULL,
    retry_count   INT          DEFAULT 0,
    is_retry      BOOLEAN      DEFAULT FALSE
);

CREATE INDEX idx_request_id ON api_log (request_id);
CREATE INDEX idx_timestamp  ON api_log (timestamp);
```

## 컬럼

| 컬럼 | 타입 | NULL 허용 | 설명 |
|---|---|---|---|
| `id` | `BIGSERIAL` | 불가 | 기본키. INSERT 사이에 단조 증가 — 한 `request_id` 내 정렬에 사용. |
| `event_type` | `VARCHAR(50)` | 불가 | `INITIATED`, `SUCCESS`, `ERROR`, `RETRY_ERROR` 중 하나. [이벤트](events.md) 참고. |
| `request_id` | `VARCHAR(36)` | 불가 | `RestApiClientUtil`이 생성하는 UUID (또는 이벤트 발행자). 한 논리적 호출의 행들을 연결. 36자를 넘는 값은 잘립니다 — [길이 제한](#length-limits) 참고. |
| `endpoint` | `VARCHAR(255)` | 불가 | URL 경로 또는 호출 대상. 예: `/api/users/1`, `https://vendor.com/charge`, `grpc:UserService/Get`. 255자를 넘는 값은 잘립니다 — [길이 제한](#length-limits) 참고. |
| `payload` | `JSONB` | 허용 | 요청 본문. 소스가 JSON이면 JSONB로 저장, 아니면 문자열로 감싸짐. 본문이 없으면 null. |
| `response` | `JSONB` | 허용 | 응답 본문. `INITIATED`, `ERROR`, `RETRY_ERROR` 시 null. |
| `status_code` | `INT` | 허용 | HTTP 상태. `INITIATED`이거나 응답 전 에러(연결 거부, 타임아웃)일 때 null. 업스트림이 무언가 응답하면 설정됨. |
| `error_message` | `JSONB` | 허용 | `ERROR` / `RETRY_ERROR`에서 구조화된 에러. 형식: `{"type": "java.net.SocketTimeoutException", "message": "Read timed out"}`. |
| `timestamp` | `TIMESTAMP` | 불가 | 리스너가 행을 쓴 시각. 이벤트 생성 시점이 아닌 서버 사이드 — 정확한 요청 지연이 필요하면 페이로드에 직접 기록. |
| `retry_count` | `INT` | 허용, 기본 `0` | 시도 번호. 첫 호출은 `0`, 재시도마다 `1+`. |
| `is_retry` | `BOOLEAN` | 허용, 기본 `false` | 재시도 행에서 `true`. 재시도 위주 쿼리에 편리한 술어. |

## 길이 제한 {#length-limits}

번들 테이블에서 `request_id`는 36자, `endpoint`는 255자까지 담습니다. PostgreSQL은 더 긴 값을 잘라 넣지 않고 거부하므로, 세 백엔드 writer 모두 INSERT 전에 이 두 값을 줄입니다(`api-log-core`의 `ApiLogColumnLimits` 빈). 행은 유지되고 값의 뒷부분만 사라집니다. 컬럼별 첫 번째 잘림은 WARN, 이후는 DEBUG로 로깅합니다.

실제로는 이런 뜻입니다:

- **긴 URL** — 쿼리 스트링이 긴 엔드포인트는 앞 255자만 저장됩니다. 요청 본문 전체는 여전히 `payload`에 있습니다.
- **직접 정한 요청 ID** — 36자를 넘는 `requestId`를 넘기면 행은 앞 36자로 저장됩니다. 조회할 때는 줄어든 값을 쓰고, ID가 앞 36자 안에서 유일하도록 하세요. 그렇지 않으면 관계없는 호출이 같은 `request_id`를 공유합니다.
- **커스텀 writer** — 직접 구현한 `ApiLogWriter`는 자동으로 잘리지 않습니다. 번들 테이블에 쓴다면 `ApiLogColumnLimits` 빈을 주입받아 `limits.requestId(...)` / `limits.endpoint(...)`를 호출하세요. (Spring 밖에서는 `ApiLogColumnLimits.defaults()`가 36 / 255 제한을 돌려줍니다.)

3.0.1까지는 원본 값을 그대로 넣었기 때문에 이런 호출은 로그 행 전체를 잃었습니다(INSERT가 실패하고 그 실패는 로그에만 남았습니다).

### 컬럼이 더 넓을 때 {#when-your-columns-are-wider}

기본값(36과 255)은 번들 DDL의 폭입니다. writer는 실제 테이블을 들여다보지 않으므로, 컬럼이 더 넓다면 직접 알려 줘야 합니다. 그렇지 않으면 컬럼에 들어갈 수 있는 값이 잘립니다:

```yaml title="application.yml"
api:
  log:
    limits:
      request-id: 255    # api_log.request_id의 실제 폭
      endpoint: 2048     # api_log.endpoint의 실제 폭
```

`0`이면 그 컬럼은 자르지 않습니다(`TEXT` 컬럼에 쓰세요). 음수면 애플리케이션이 시작 단계에서 멈춥니다.

**번들 DDL로 테이블을 만들지 않았다면** 여기에 해당합니다. 흔한 경우는 `api.log.schema.management=none`과 `spring.jpa.hibernate.ddl-auto=create` 또는 `update`를 함께 쓰는 구성입니다. 엔티티가 `endpoint`에만 길이를 선언하기 때문에 Hibernate는 `request_id`를 `VARCHAR(255)`로 만듭니다. 3.0.1까지 이런 애플리케이션은 255자까지의 요청 ID를 온전히 저장했습니다. 이제는 `api.log.limits.request-id=255`가 없으면 앞 36자만 저장하고, 전체 ID로 조회하면 아무것도 찾지 못합니다.

실제 컬럼보다 큰 제한은 설정하지 마세요. INSERT가 실패해 행을 잃습니다. 이 제한이 생기기 전과 같은 결과입니다.

## 번들 인덱스

| 인덱스 | 컬럼 | 용도 |
|---|---|---|
| `idx_request_id` | `(request_id)` | 한 호출의 타임라인 조회 |
| `idx_timestamp`  | `(timestamp)`  | 시간 범위 필터 (최근 1시간, 24시간 쿼리) |

## 프로덕션에서 추가할 만한 인덱스

마이그레이션은 의도적으로 최소만 제공. 필요해지면 추가:

```sql
-- "엔드포인트별 group by" 대시보드 쿼리 전부에 사용됨.
CREATE INDEX idx_api_log_endpoint ON api_log (endpoint);

-- 에러율 알람과 이벤트 타입 카운트에 사용.
CREATE INDEX idx_api_log_event_type ON api_log (event_type);

-- JSONB 포함 / 존재 연산자 (@>, ?, ?&, ?|) 사용 시 필수.
CREATE INDEX idx_api_log_payload_gin  ON api_log USING GIN (payload);
CREATE INDEX idx_api_log_response_gin ON api_log USING GIN (response);
CREATE INDEX idx_api_log_error_gin    ON api_log USING GIN (error_message);

-- "최근 1시간 에러" — 흔한 대시보드 패턴에 적합.
CREATE INDEX idx_api_log_event_ts ON api_log (event_type, timestamp DESC);
```

## JSONB 형식

컬럼이 JSONB라 정확한 형식은 유연하지만 `RestApiClientUtil`은 일관된 구조로 씁니다:

### `payload`

요청 본문 그대로, Jackson으로 직렬화. `{"name": "Ada", "email": "ada@example.com"}` DTO를 POST했다면 `payload`도 그대로.

평문 문자열 페이로드는 감싸짐: `{"data": "..."}` — `ApiLogService`가 변환.

### `response`

```json
{
  "data": "{\"id\":1,\"name\":\"Ada\"}",
  "statusCode": 200
}
```

`data`는 응답 본문 문자열 (`(response -> 'data')::jsonb`로 다시 파싱 가능). `statusCode`는 최상위 `status_code` 컬럼을 미러링 — JSONB 쿼리 내부에서 편리.

### `error_message`

필수 두 필드 + 선택 한 필드의 구조화된 JSON:

```json
{
  "type": "org.springframework.web.client.HttpClientErrorException$NotFound",
  "message": "404 Not Found: [no body]",
  "responseBody": "{\"error\":\"user not found\"}"
}
```

| 필드 | 언제 존재하나 |
|---|---|
| `type` | 항상 — Throwable의 FQCN |
| `message` | 항상 — `Throwable.getMessage()` (null 가능) |
| `responseBody` | Spring `HttpStatusCodeException` / `RestClientResponseException`이고 업스트림 응답에 본문이 있을 때만. 응답 본문 원본 문자열. |

`error_message ->> 'type'`, `error_message ->> 'message'`, `error_message ->> 'responseBody'`로 조회. 업스트림 본문이 캡처된 행만 필터: `error_message ? 'responseBody'`.

## 같이 보기

- [설정 레퍼런스](configuration.md) — `api.log.*` 속성
- [이벤트 레퍼런스](events.md) — 이벤트 타입과 `event_type` 매핑
- [로그 조회 가이드](../guides/querying-logs.md) — 실용적인 쿼리 패턴
