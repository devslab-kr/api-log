package kr.devslab.apilog.util;

import kr.devslab.apilog.dto.ApiRequest;
import kr.devslab.apilog.dto.ApiResponse;
import kr.devslab.apilog.event.ApiCallErrorEvent;
import kr.devslab.apilog.event.ApiCallInitiatedEvent;
import kr.devslab.apilog.event.ApiCallSuccessEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * Reactive ({@link WebClient}-backed) counterpart to {@link RestApiClientUtil}.
 *
 * <p>Mirrors the blocking client's API surface — all five HTTP verbs × raw / typed
 * responses, plus the {@code send()} / {@code sendTyped()} cores — but returns
 * {@link Mono} so callers compose with the rest of their reactive pipeline.
 *
 * <p>Same event-publishing contract as {@link RestApiClientUtil}: every call
 * fires an {@link ApiCallInitiatedEvent} before the request, then a
 * {@link ApiCallSuccessEvent} on a successful response, or an
 * {@link ApiCallErrorEvent} on failure. The listener then writes the
 * {@code api_log} rows asynchronously — no reactor-vs-Spring-AOP friction
 * because the event publish is fire-and-forget. One case differs: a 2xx body
 * that a typed method cannot map to the requested type is logged as
 * {@code SUCCESS} here and as {@code ERROR} by the blocking client, see
 * {@link #sendTyped}.
 *
 * <p>Registered automatically by
 * {@link kr.devslab.apilog.autoconfigure.ReactiveApiClientAutoConfiguration}
 * when {@code org.springframework:spring-webflux} is on the classpath (the
 * starter declares it as optional).
 *
 * <p>Logging never changes the outcome of a call: a failure to publish an
 * event is logged and the pipeline continues.
 */
@Slf4j
public class ReactiveApiClientUtil {

    private final WebClient webClient;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public ReactiveApiClientUtil(WebClient webClient,
                                  ApplicationEventPublisher eventPublisher,
                                  ObjectMapper objectMapper) {
        this.webClient = webClient;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    // ====== Core ============================================================

    /**
     * Most general entry point. Use this when the caller needs control over the
     * {@link ApiRequest} (e.g., providing a stable {@code requestId} for retry
     * correlation across attempts).
     */
    public Mono<ApiResponse> send(HttpMethod method, ApiRequest request) {
        return Mono.fromRunnable(() ->
                        publishSafely(new ApiCallInitiatedEvent(this, request), request))
                .then(exchange(method, request))
                // Only a failure of the exchange itself is an API-call error. This
                // sits before the success publication so a problem while publishing
                // the success event is never recorded as a failed call.
                .doOnError(error ->
                        publishSafely(new ApiCallErrorEvent(this, request, error, 0, false), request))
                .map(entity -> {
                    ApiResponse response = ApiResponse.builder()
                            .data(entity.getBody())
                            .statusCode(entity.getStatusCode().value())
                            .build();
                    publishSafely(new ApiCallSuccessEvent(this, request, response), request);
                    return response;
                });
    }

    /**
     * Typed variant of {@link #send}. A successful response without a body
     * (for example {@code 204 No Content}) completes the returned {@code Mono}
     * empty instead of failing.
     *
     * <p><b>Differs from the blocking client in one case.</b> This method maps
     * the body after {@link #send} has completed, and {@code send} has already
     * published the {@link ApiCallSuccessEvent} by then. A 2xx response whose
     * body cannot be mapped to {@code responseType} therefore fails the
     * returned {@code Mono} but is logged as {@code SUCCESS} (the HTTP
     * exchange did succeed); {@link RestApiClientUtil} logs the same situation
     * as {@code ERROR}. The typed variants go through {@code send} on purpose,
     * so that a subclass overriding {@code send} sees every call.
     */
    public <T> Mono<T> sendTyped(HttpMethod method, ApiRequest request, Class<T> responseType) {
        return send(method, request).mapNotNull(resp -> deserialize(resp.getData(), responseType));
    }

    // ====== GET =============================================================

    public Mono<ApiResponse> get(String endpoint) {
        return send(HttpMethod.GET, ApiRequest.builder().endpoint(endpoint).build());
    }

    public <T> Mono<T> getTyped(String endpoint, Class<T> responseType) {
        return sendTyped(HttpMethod.GET,
                ApiRequest.builder().endpoint(endpoint).build(),
                responseType);
    }

    // ====== POST ============================================================

    public Mono<ApiResponse> post(String endpoint, String payload) {
        return send(HttpMethod.POST,
                ApiRequest.builder().endpoint(endpoint).payload(payload).build());
    }

    public <T> Mono<ApiResponse> post(String endpoint, T requestBody) {
        return post(endpoint, serialize(requestBody));
    }

    public <T> Mono<T> postTyped(String endpoint, Object requestBody, Class<T> responseType) {
        return sendTyped(HttpMethod.POST,
                ApiRequest.builder().endpoint(endpoint).payload(serialize(requestBody)).build(),
                responseType);
    }

    // ====== PUT =============================================================

    public Mono<ApiResponse> put(String endpoint, String payload) {
        return send(HttpMethod.PUT,
                ApiRequest.builder().endpoint(endpoint).payload(payload).build());
    }

    public <T> Mono<ApiResponse> put(String endpoint, T requestBody) {
        return put(endpoint, serialize(requestBody));
    }

    public <T> Mono<T> putTyped(String endpoint, Object requestBody, Class<T> responseType) {
        return sendTyped(HttpMethod.PUT,
                ApiRequest.builder().endpoint(endpoint).payload(serialize(requestBody)).build(),
                responseType);
    }

    // ====== DELETE ==========================================================

    public Mono<ApiResponse> delete(String endpoint) {
        return send(HttpMethod.DELETE, ApiRequest.builder().endpoint(endpoint).build());
    }

    public <T> Mono<T> deleteTyped(String endpoint, Class<T> responseType) {
        return sendTyped(HttpMethod.DELETE,
                ApiRequest.builder().endpoint(endpoint).build(),
                responseType);
    }

    // ====== PATCH ===========================================================

    public Mono<ApiResponse> patch(String endpoint, String payload) {
        return send(HttpMethod.PATCH,
                ApiRequest.builder().endpoint(endpoint).payload(payload).build());
    }

    public <T> Mono<ApiResponse> patch(String endpoint, T requestBody) {
        return patch(endpoint, serialize(requestBody));
    }

    public <T> Mono<T> patchTyped(String endpoint, Object requestBody, Class<T> responseType) {
        return sendTyped(HttpMethod.PATCH,
                ApiRequest.builder().endpoint(endpoint).payload(serialize(requestBody)).build(),
                responseType);
    }

    // ====== Internals =======================================================

    /**
     * Build the WebClient request chain. Body-less HTTP methods (GET, DELETE
     * without payload) are sent without a body; body-carrying methods (POST,
     * PUT, PATCH) use the payload when present.
     *
     * <p>When a payload is present it is always sent as {@code application/json;
     * charset=UTF-8}. The payload arrives here already in JSON canonical form
     * (either serialized by {@link #serialize(Object)} for the typed wrappers
     * or supplied as a JSON string by the raw String-payload overloads).
     * Without the explicit {@link MediaType#APPLICATION_JSON} hint, WebClient
     * would fall back to {@code text/plain} for a String {@code bodyValue},
     * which any downstream service deserializing with {@code @RequestBody}
     * rejects as Unsupported Media Type.
     */
    private Mono<ResponseEntity<String>> exchange(HttpMethod method, ApiRequest request) {
        WebClient.RequestBodySpec spec = webClient.method(method).uri(request.getEndpoint());
        WebClient.RequestHeadersSpec<?> headersSpec = (request.getPayload() != null)
                ? spec.contentType(MediaType.APPLICATION_JSON).bodyValue(request.getPayload())
                : spec;
        return headersSpec.retrieve().toEntity(String.class);
    }

    private String serialize(Object body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize request body", e);
        }
    }

    private <T> T deserialize(String data, Class<T> type) {
        if (data == null || data.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(data, type);
        } catch (Exception e) {
            throw new RuntimeException("Failed to deserialize response body", e);
        }
    }

    /**
     * Publishes a logging event without letting a publication failure reach the
     * subscriber. Same contract as the blocking client: logging must not change
     * the outcome of the call. That includes exceptions thrown by synchronous
     * {@code @EventListener}s the application registered for these events:
     * they are caught here and logged at WARN.
     */
    private void publishSafely(Object event, ApiRequest request) {
        try {
            eventPublisher.publishEvent(event);
        } catch (RuntimeException e) {
            log.warn("Could not publish {} for RequestId={}; the API call continues without this log entry",
                    event.getClass().getSimpleName(),
                    request != null ? request.getRequestId() : null, e);
        }
    }
}
