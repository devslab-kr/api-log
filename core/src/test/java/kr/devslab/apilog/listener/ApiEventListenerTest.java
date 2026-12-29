package kr.devslab.apilog.listener;

import kr.devslab.apilog.dto.ApiRequest;
import kr.devslab.apilog.dto.ApiResponse;
import kr.devslab.apilog.event.ApiCallErrorEvent;
import kr.devslab.apilog.event.ApiCallInitiatedEvent;
import kr.devslab.apilog.event.ApiCallSuccessEvent;
import kr.devslab.apilog.spi.ApiLogWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.retry.support.RetryTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * Verifies the listener routes events through whatever {@link ApiLogWriter}
 * bean is injected — the v0.6.0 SPI seam. The writer is a {@link RecordingWriter}
 * that captures calls; tests assert ordering / arguments / fault-tolerance.
 *
 * <p>The log-write retry lives in the listener itself (a {@code RetryTemplate},
 * not an annotation), so it is exercised here without a Spring context.
 */
class ApiEventListenerTest {

    private RecordingWriter writer;
    private ApiEventListener listener;

    @BeforeEach
    void setUp() {
        writer = new RecordingWriter();
        listener = new ApiEventListener(writer);
    }

    @Test
    void initiatedEvent_routesToWriter() {
        ApiRequest request = ApiRequest.builder()
                .endpoint("/x")
                .payload("{}")
                .requestId("r-1")
                .build();

        listener.handleApiCallInitiated(new ApiCallInitiatedEvent(this, request));

        assertThat(writer.initiated).hasSize(1);
        assertThat(writer.initiated.get(0).getRequest().getRequestId()).isEqualTo("r-1");
    }

    @Test
    void successEvent_routesToWriter() {
        ApiRequest request = ApiRequest.builder().endpoint("/x").requestId("r-2").build();
        ApiResponse response = ApiResponse.builder().statusCode(201).data("{}").build();

        listener.handleApiCallSuccess(new ApiCallSuccessEvent(this, request, response));

        assertThat(writer.success).hasSize(1);
        assertThat(writer.success.get(0).getResponse().getStatusCode()).isEqualTo(201);
    }

    @Test
    void errorEvent_routesToWriter_andCarriesRetryFlag() {
        ApiRequest request = ApiRequest.builder().endpoint("/x").requestId("r-3").build();
        RuntimeException boom = new RuntimeException("boom");

        listener.handleApiCallError(new ApiCallErrorEvent(this, request, boom, 2, true));

        assertThat(writer.errors).hasSize(1);
        assertThat(writer.errors.get(0).isRetry()).isTrue();
        assertThat(writer.errors.get(0).getRetryCount()).isEqualTo(2);
    }

    @Test
    void writerThrows_listenerSwallows_soOutboundCallIsNotBroken() {
        // The whole point of catching inside the listener: losing one audit row
        // must never propagate up and break the consumer's outbound API call.
        ApiLogWriter exploding = mock(ApiLogWriter.class);
        doThrow(new RuntimeException("db down"))
                .when(exploding).writeSuccess(org.mockito.ArgumentMatchers.any());

        ApiEventListener fragileListener = new ApiEventListener(exploding);
        ApiRequest request = ApiRequest.builder().endpoint("/x").requestId("r-4").build();
        ApiResponse response = ApiResponse.builder().statusCode(200).build();

        // Must not throw.
        fragileListener.handleApiCallSuccess(new ApiCallSuccessEvent(this, request, response));
    }

    // ------------------------------------------------------------------ //
    // Log-write retry                                                      //
    // ------------------------------------------------------------------ //

    @Test
    void transientWriteFailure_isRetried_andTheRowIsWritten() {
        // Default policy: 3 attempts, 1s apart — this test takes about 2s.
        FlakyWriter flaky = new FlakyWriter(2);
        ApiEventListener retrying = new ApiEventListener(flaky);
        ApiRequest request = ApiRequest.builder().endpoint("/x").requestId("r-5").build();

        retrying.handleApiCallInitiated(new ApiCallInitiatedEvent(this, request));

        assertThat(flaky.attempts.get()).isEqualTo(3);
        assertThat(flaky.initiated).hasSize(1);
    }

    @Test
    void everyEventTypeIsRetried() {
        FlakyWriter flaky = new FlakyWriter(1);
        ApiEventListener retrying = new ApiEventListener(flaky, noBackoff(3));
        ApiRequest request = ApiRequest.builder().endpoint("/x").requestId("r-6").build();
        ApiResponse response = ApiResponse.builder().statusCode(200).build();

        retrying.handleApiCallSuccess(new ApiCallSuccessEvent(this, request, response));
        assertThat(flaky.success).hasSize(1);

        flaky.failuresLeft.set(1);
        retrying.handleApiCallError(new ApiCallErrorEvent(this, request, new RuntimeException("boom"), 0, false));
        assertThat(flaky.errors).hasSize(1);
    }

    @Test
    void permanentWriteFailure_stopsAfterMaxAttempts_andIsSwallowed() {
        FlakyWriter broken = new FlakyWriter(Integer.MAX_VALUE);
        ApiEventListener retrying = new ApiEventListener(broken, noBackoff(ApiEventListener.MAX_ATTEMPTS));
        ApiRequest request = ApiRequest.builder().endpoint("/x").requestId("r-7").build();

        // Must not throw.
        retrying.handleApiCallInitiated(new ApiCallInitiatedEvent(this, request));

        assertThat(broken.attempts.get()).isEqualTo(3);
        assertThat(broken.initiated).isEmpty();
    }

    private static RetryTemplate noBackoff(int maxAttempts) {
        return RetryTemplate.builder().maxAttempts(maxAttempts).noBackoff().build();
    }

    // ------------------------------------------------------------------ //
    // Test doubles                                                         //
    // ------------------------------------------------------------------ //

    static class RecordingWriter implements ApiLogWriter {
        final List<ApiCallInitiatedEvent> initiated = new ArrayList<>();
        final List<ApiCallSuccessEvent> success = new ArrayList<>();
        final List<ApiCallErrorEvent> errors = new ArrayList<>();

        @Override
        public void writeInitiated(ApiCallInitiatedEvent event) {
            initiated.add(event);
        }

        @Override
        public void writeSuccess(ApiCallSuccessEvent event) {
            success.add(event);
        }

        @Override
        public void writeError(ApiCallErrorEvent event) {
            errors.add(event);
        }
    }

    /** Throws for the first {@code failures} calls, then records like {@link RecordingWriter}. */
    static class FlakyWriter extends RecordingWriter {
        final AtomicInteger failuresLeft;
        final AtomicInteger attempts = new AtomicInteger();

        FlakyWriter(int failures) {
            this.failuresLeft = new AtomicInteger(failures);
        }

        private void maybeFail() {
            attempts.incrementAndGet();
            if (failuresLeft.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                throw new IllegalStateException("db down");
            }
        }

        @Override
        public void writeInitiated(ApiCallInitiatedEvent event) {
            maybeFail();
            super.writeInitiated(event);
        }

        @Override
        public void writeSuccess(ApiCallSuccessEvent event) {
            maybeFail();
            super.writeSuccess(event);
        }

        @Override
        public void writeError(ApiCallErrorEvent event) {
            maybeFail();
            super.writeError(event);
        }
    }
}
