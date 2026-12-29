package kr.devslab.apilog.listener;

import lombok.extern.slf4j.Slf4j;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Where {@link ApiEventListener} runs its log writes.
 *
 * <p>This type deliberately does <em>not</em> implement
 * {@link java.util.concurrent.Executor} or Spring's {@code TaskExecutor}. A
 * bean of one of those types takes part in the application's own executor
 * resolution: Spring Boot stops registering its {@code applicationTaskExecutor}
 * once any {@code Executor} bean exists, and an unqualified {@code @Async}
 * method runs on the only {@code TaskExecutor} bean it finds, whatever that
 * bean was meant for. Wrapping the executor in a type of its own keeps the
 * logging threads out of all of that — only the listener ever submits work
 * here.
 *
 * <p>{@link #execute(Runnable)} never throws. A log write the underlying
 * executor cannot accept (a full queue, an executor that is shutting down) is
 * dropped and the drop is logged: the thread that publishes an api-log event
 * is the application's request thread, and a saturated logging pool must not
 * fail the request.
 *
 * <p>To replace the executor the starter registers, declare a bean of this
 * type:
 * <pre>{@code
 * @Bean
 * ApiLogEventExecutor apiLogEventExecutor() {
 *     ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
 *     pool.setCorePoolSize(4);
 *     pool.setMaxPoolSize(4);
 *     pool.setQueueCapacity(1000);
 *     pool.setThreadNamePrefix("api-log-");
 *     pool.initialize();
 *     return new ApiLogEventExecutor(pool, pool::shutdown);
 * }
 * }</pre>
 */
@Slf4j
public final class ApiLogEventExecutor implements AutoCloseable {

    private final Executor delegate;
    private final Runnable onClose;
    private final AtomicLong dropped = new AtomicLong();

    /**
     * Wraps an executor whose lifecycle is managed elsewhere;
     * {@link #close()} does nothing.
     */
    public ApiLogEventExecutor(Executor delegate) {
        this(delegate, () -> { });
    }

    /**
     * Wraps an executor this object owns.
     *
     * @param onClose run once by {@link #close()}, which Spring calls when the
     *                application context shuts down — typically the pool's
     *                {@code shutdown} method
     */
    public ApiLogEventExecutor(Executor delegate, Runnable onClose) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.onClose = Objects.requireNonNull(onClose, "onClose");
    }

    /**
     * Hands a log write to the underlying executor.
     *
     * @return {@code true} if the executor accepted the task, {@code false} if
     *         it was dropped
     */
    public boolean execute(Runnable logWrite) {
        try {
            delegate.execute(logWrite);
            return true;
        } catch (RuntimeException e) {
            long count = dropped.incrementAndGet();
            // The first drop and every hundredth one after it, so a long
            // saturation does not flood the log.
            if (count == 1 || count % 100 == 0) {
                log.warn("api-log executor cannot accept more work ({}); {} log write(s) dropped so far. "
                        + "The API calls themselves are not affected.", e.toString(), count);
            }
            return false;
        }
    }

    /** Number of log writes dropped so far because the executor did not accept them. */
    public long droppedCount() {
        return dropped.get();
    }

    @Override
    public void close() {
        onClose.run();
    }
}
