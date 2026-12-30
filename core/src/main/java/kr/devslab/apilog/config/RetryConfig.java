package kr.devslab.apilog.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.retry.annotation.EnableRetry;

/**
 * Enables Spring Retry ({@code @EnableRetry}) for applications that use the
 * api-log starter, so their own {@code @Retryable} methods work without an
 * extra annotation on the {@code @SpringBootApplication} class.
 *
 * <p>The starter's own log-write retry does not depend on this class: the
 * listener ({@code ApiEventListener}) retries with a {@code RetryTemplate}.
 *
 * <p>Earlier versions also registered a {@code RetryListener} bean named
 * {@code retryListener} here. It read a retry-context attribute that nothing
 * ever set, so it never did anything, while still being attached as a global
 * listener to every {@code @Retryable} method of the application. It has been
 * removed.
 *
 * <p>Imported by {@code ApiLogCoreAutoConfiguration}.
 */
@Configuration
@EnableRetry
public class RetryConfig {
}
