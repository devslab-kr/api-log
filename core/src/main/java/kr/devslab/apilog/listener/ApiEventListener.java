package kr.devslab.apilog.listener;

import kr.devslab.apilog.event.ApiCallErrorEvent;
import kr.devslab.apilog.event.ApiCallInitiatedEvent;
import kr.devslab.apilog.event.ApiCallSuccessEvent;
import kr.devslab.apilog.spi.ApiLogWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.context.event.EventListener;
import org.springframework.retry.support.RetryTemplate;

/**
 * Drives the {@link ApiLogWriter} off the application event bus.
 *
 * <p>v0.6.0 change — this used to call {@code ApiLogService} directly (JPA-only).
 * It now talks to whichever {@link ApiLogWriter} the consumer's chosen backend
 * registered ({@code api-log-jpa} → JpaApiLogWriter,
 * {@code api-log-r2dbc} → R2dbcApiLogWriter,
 * {@code api-log-mybatis} → MybatisApiLogWriter). The listener stays
 * backend-agnostic; routing happens by which jar is on the classpath.
 *
 * <p><b>Threading.</b> Each handler hands the write to an
 * {@link ApiLogEventExecutor} and returns, so the HTTP caller never waits for
 * an {@code api_log} write. The handlers do not use {@code @Async}: the
 * logging executor is not an {@code Executor} / {@code TaskExecutor} bean, so
 * it can never become the executor of the application's own {@code @Async}
 * methods. The executor comes from, in this order:
 * <ol>
 *   <li>the constructor argument, when one is given;</li>
 *   <li>the {@link ApiLogEventExecutor} bean of the application context this
 *       listener is a bean of (the starter registers one named
 *       {@value #EXECUTOR_BEAN_NAME});</li>
 *   <li>neither — the write then runs on the calling thread. That is the case
 *       for a listener created with {@code new} outside a Spring context, for
 *       example in a unit test.</li>
 * </ol>
 * A write the executor cannot accept is dropped and logged, see
 * {@link ApiLogEventExecutor#execute(Runnable)}.
 *
 * <p><b>Retry.</b> Each write is attempted up to {@value #MAX_ATTEMPTS} times
 * with a {@value #BACKOFF_MILLIS} ms pause between attempts, so transient
 * persistence failures (connection blips, a dead pooled connection on first
 * use) don't drop a log row. The retry is done here with a
 * {@link RetryTemplate} rather than with {@code @Retryable}: the handlers also
 * have to swallow the final failure, and an annotation-driven retry never sees
 * an exception that the method body catches. Once the attempts are used up the
 * failure is logged and discarded — losing one {@code api_log} row must never
 * break the actual outbound API call.
 *
 * <p>Every exception the writer throws is retried; the listener cannot tell a
 * transient failure from a permanent one across three different backends. A
 * write that keeps failing therefore occupies a logging thread for all
 * attempts: the two pauses plus, on each attempt, however long the writer
 * itself takes to fail (with a database that is down, the connection pool's
 * acquisition timeout). Pass your own {@link RetryTemplate} to change that.
 *
 * <p>The retry only covers failures the writer throws. The R2DBC writer
 * subscribes fire-and-forget and reports insert failures in its own log, so
 * its writes are not retried here.
 *
 * <p>Transaction semantics are intentionally <i>not</i> declared here. The JPA
 * + MyBatis writers wrap their own writes in {@code REQUIRES_NEW} (so the log
 * write doesn't pollute the consumer's surrounding tx). The R2DBC writer
 * relies on the driver's auto-commit. Keeping the tx boundary inside the
 * writer lets each backend pick the semantics that make sense.
 */
@Slf4j
public class ApiEventListener implements BeanFactoryAware {

    /**
     * Bean name of the {@link ApiLogEventExecutor} the starter registers.
     * Declare your own {@link ApiLogEventExecutor} bean (under any name) to
     * replace it.
     */
    public static final String EXECUTOR_BEAN_NAME = "apiLogEventExecutor";

    /** Total number of attempts per log write, the first one included. */
    public static final int MAX_ATTEMPTS = 3;

    /** Pause between two attempts of the same log write, in milliseconds. */
    public static final long BACKOFF_MILLIS = 1000;

    private final ApiLogWriter writer;
    private final RetryTemplate retryTemplate;
    private volatile ApiLogEventExecutor executor;

    public ApiEventListener(ApiLogWriter writer) {
        this(writer, defaultRetryTemplate());
    }

    /**
     * Creates a listener with a caller-supplied retry policy for log writes.
     * Register it as a bean to replace the auto-configured listener; it picks
     * up the context's {@link ApiLogEventExecutor} bean.
     */
    public ApiEventListener(ApiLogWriter writer, RetryTemplate retryTemplate) {
        this(writer, retryTemplate, null);
    }

    /**
     * Creates a listener with a caller-supplied retry policy and executor.
     *
     * @param executor where the log writes run; {@code null} means "use the
     *                 {@link ApiLogEventExecutor} bean of the context, or the
     *                 calling thread if there is none"
     */
    public ApiEventListener(ApiLogWriter writer, RetryTemplate retryTemplate, ApiLogEventExecutor executor) {
        this.writer = writer;
        this.retryTemplate = retryTemplate;
        this.executor = executor;
    }

    private static RetryTemplate defaultRetryTemplate() {
        return RetryTemplate.builder()
                .maxAttempts(MAX_ATTEMPTS)
                .fixedBackoff(BACKOFF_MILLIS)
                .build();
    }

    /**
     * Picks up the context's {@link ApiLogEventExecutor} bean when no executor
     * was passed to the constructor.
     */
    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        if (executor == null) {
            executor = beanFactory.getBeanProvider(ApiLogEventExecutor.class).getIfAvailable();
        }
    }

    @EventListener
    public void handleApiCallInitiated(ApiCallInitiatedEvent event) {
        dispatch(() -> writeInitiated(event));
    }

    @EventListener
    public void handleApiCallSuccess(ApiCallSuccessEvent event) {
        dispatch(() -> writeSuccess(event));
    }

    @EventListener
    public void handleApiCallError(ApiCallErrorEvent event) {
        dispatch(() -> writeError(event));
    }

    private void dispatch(Runnable logWrite) {
        ApiLogEventExecutor target = executor;
        if (target == null) {
            logWrite.run();
        } else {
            target.execute(logWrite);
        }
    }

    private void writeInitiated(ApiCallInitiatedEvent event) {
        try {
            retryTemplate.execute(context -> {
                writer.writeInitiated(event);
                return null;
            });
            log.debug("Saved API Call Initiated: RequestId={}, Endpoint={}",
                    event.getRequest().getRequestId(), event.getRequest().getEndpoint());
        } catch (Exception e) {
            log.error("Failed to save API Call Initiated: RequestId={}, Error={}",
                    event.getRequest().getRequestId(), e.getMessage(), e);
        }
    }

    private void writeSuccess(ApiCallSuccessEvent event) {
        try {
            retryTemplate.execute(context -> {
                writer.writeSuccess(event);
                return null;
            });
            log.debug("Saved API Call Success: RequestId={}, Endpoint={}, Status={}",
                    event.getRequest().getRequestId(), event.getRequest().getEndpoint(),
                    event.getResponse().getStatusCode());
        } catch (Exception e) {
            log.error("Failed to save API Call Success: RequestId={}, Error={}",
                    event.getRequest().getRequestId(), e.getMessage(), e);
        }
    }

    private void writeError(ApiCallErrorEvent event) {
        try {
            retryTemplate.execute(context -> {
                writer.writeError(event);
                return null;
            });
            log.info("Saved API Call {}: RequestId={}, Endpoint={}, RetryCount={}",
                    event.isRetry() ? "Retry Error" : "Error",
                    event.getRequest().getRequestId(), event.getRequest().getEndpoint(),
                    event.getRetryCount());
        } catch (Exception e) {
            log.error("Failed to save API Call {}: RequestId={}, Error={}",
                    event.isRetry() ? "Retry Error" : "Error",
                    event.getRequest().getRequestId(), e.getMessage(), e);
        }
    }
}
