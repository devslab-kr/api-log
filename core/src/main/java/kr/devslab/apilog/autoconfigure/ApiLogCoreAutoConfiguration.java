package kr.devslab.apilog.autoconfigure;

import kr.devslab.apilog.config.RetryConfig;
import kr.devslab.apilog.listener.ApiEventListener;
import kr.devslab.apilog.listener.ApiLogEventExecutor;
import kr.devslab.apilog.spi.ApiLogColumnLimits;
import kr.devslab.apilog.spi.ApiLogWriter;
import kr.devslab.apilog.spi.PayloadJsonMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.module.blackbird.BlackbirdModule;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.task.VirtualThreadTaskExecutor;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Backend-agnostic core auto-configuration. Loads whenever the starter is on
 * the classpath; registers everything that doesn't depend on a persistence
 * backend.
 *
 * <p>Wires the event listener, the {@link PayloadJsonMapper} helper, the
 * Blackbird-enabled Jackson customizer, the retry config, the column limits,
 * and a dedicated platform-thread / virtual-thread executor for the listener
 * (an {@link ApiLogEventExecutor}, see {@link #apiLogEventExecutor}).
 *
 * <p>The actual {@link ApiLogWriter} bean comes from whichever backend module
 * the consumer added — {@code api-log-jpa}, {@code api-log-r2dbc}, or
 * {@code api-log-mybatis}. {@link ApiEventListener} just declares
 * {@code ApiLogWriter} as a constructor parameter so Spring DI resolves the
 * backend writer lazily; if no backend is on the classpath, the context fails
 * fast at startup with a clear {@code NoSuchBeanDefinitionException}.
 *
 * <p>{@code after = JacksonAutoConfiguration.class} guarantees Spring Boot's
 * {@code ObjectMapper} is registered before this class is evaluated, so the
 * {@code PayloadJsonMapper} bean can take it as a parameter without timing
 * games. Backend auto-configs declare {@code after = ApiLogCoreAutoConfiguration.class}
 * to chain the ordering further.
 *
 * <p>No ordering against Spring Boot's {@code TaskExecutionAutoConfiguration}
 * is needed: this class registers no {@code Executor} bean, so it cannot make
 * Spring Boot back off from its {@code applicationTaskExecutor}.
 *
 * <p>{@code @EnableAsync} is kept only for compatibility. The listener no
 * longer uses {@code @Async}, but earlier versions switched it on for the
 * whole application, and an application may have {@code @Async} methods that
 * work only because of that.
 */
@AutoConfiguration(after = JacksonAutoConfiguration.class)
@ConditionalOnClass({ApiEventListener.class, ApiLogWriter.class})
@EnableConfigurationProperties(ApiLogProperties.class)
@ConditionalOnProperty(name = "api.log.enabled", havingValue = "true", matchIfMissing = true)
@Import(RetryConfig.class)
@EnableAsync
public class ApiLogCoreAutoConfiguration {

    private static final String THREAD_NAME_PREFIX = "ApiLogEvent-";

    /**
     * Shared JSON helper used by every backend writer. Lifted out of the old
     * {@code ApiLogService} so backend modules don't each re-implement it.
     *
     * <p>{@code ObjectMapper} comes from Spring Boot's
     * {@code JacksonAutoConfiguration} (we run after it via the
     * {@code @AutoConfiguration(after = ...)} hint on the class).
     */
    @Bean
    @ConditionalOnMissingBean
    public PayloadJsonMapper apiLogPayloadJsonMapper(ObjectMapper objectMapper) {
        return new PayloadJsonMapper(objectMapper);
    }

    /**
     * Event-bus listener that routes events to the consumer's chosen
     * {@link ApiLogWriter}. Spring DI resolves the writer lazily — if no
     * backend artifact is present the application context fails fast at
     * startup with {@code NoSuchBeanDefinitionException}, which is more
     * actionable than silently dropping events.
     *
     * <p>The listener finds the {@link ApiLogEventExecutor} bean itself (it
     * is {@code BeanFactoryAware}), so a listener bean the application
     * declares with {@code new ApiEventListener(writer)} runs its writes on
     * the logging executor as well.
     */
    @Bean
    @ConditionalOnMissingBean
    public ApiEventListener apiEventListener(ApiLogWriter writer) {
        return new ApiEventListener(writer);
    }

    /**
     * Adds the Blackbird module to Spring Boot's auto-configured
     * {@code ObjectMapper} — ~30-50% Jackson serialization speedup, which
     * matters because every API call writes JSON payloads to {@code api_log}.
     *
     * <p>Using {@link Jackson2ObjectMapperBuilderCustomizer} (rather than
     * defining our own {@code @Primary ObjectMapper} bean) keeps Spring Boot's
     * default ObjectMapper as the canonical one.
     *
     * <p>The module is <em>added</em> to the builder's list through the
     * {@code Consumer} overload of {@code modulesToInstall}. The varargs
     * overload replaces the whole list, which would discard the modules Spring
     * Boot collected before this customizer runs: the application's own
     * {@code Module} beans and Spring Boot's {@code @JsonComponent} /
     * {@code @JsonMixin} modules.
     */
    @Bean
    @ConditionalOnMissingBean(name = "apiLogJacksonCustomizer")
    public Jackson2ObjectMapperBuilderCustomizer apiLogJacksonCustomizer() {
        return builder -> builder.modulesToInstall(modules -> {
            if (modules.stream().noneMatch(BlackbirdModule.class::isInstance)) {
                modules.add(new BlackbirdModule());
            }
        });
    }

    /**
     * The executor the listener runs its log writes on: one virtual thread per
     * write when {@code spring.threads.virtual.enabled=true}, otherwise a
     * platform-thread pool (10 core threads, 20 max, a queue of 100). Threads
     * are named {@code ApiLogEvent-*} either way.
     *
     * <p>The bean's type is {@link ApiLogEventExecutor}, which is neither an
     * {@code Executor} nor a {@code TaskExecutor}. The pool behind it is not a
     * bean at all. That is what keeps it the listener's and nobody else's:
     * <ul>
     *   <li>Spring Boot's {@code @ConditionalOnMissingBean(Executor.class)}
     *       does not see it, so {@code applicationTaskExecutor} is registered
     *       exactly as it would be without this starter;</li>
     *   <li>an unqualified {@code @Async} method cannot end up on it, not even
     *       in an application where Spring Boot registers no task executor
     *       (one that has its own {@code ExecutorService} bean, or excludes
     *       {@code TaskExecutionAutoConfiguration}). Earlier versions exposed
     *       the pool as a {@code TaskExecutor} bean, and {@code @Async} falls
     *       back to the only {@code TaskExecutor} bean there is;</li>
     *   <li>an unqualified {@code Executor} / {@code TaskExecutor} injection
     *       point is not affected by it.</li>
     * </ul>
     *
     * <p>When the pool cannot accept a write it is dropped and logged instead
     * of throwing into the thread that published the event (see
     * {@link ApiLogEventExecutor#execute(Runnable)}). Because only the listener
     * submits here, nothing but log writes can be dropped.
     *
     * <p>An application replaces it by declaring its own
     * {@link ApiLogEventExecutor} bean. The pool is shut down with the
     * application context ({@link ApiLogEventExecutor#close()}).
     */
    @Bean(name = ApiEventListener.EXECUTOR_BEAN_NAME)
    @ConditionalOnMissingBean
    public ApiLogEventExecutor apiLogEventExecutor(Environment environment) {
        if (environment.getProperty("spring.threads.virtual.enabled", Boolean.class, false)) {
            return new ApiLogEventExecutor(new VirtualThreadTaskExecutor(THREAD_NAME_PREFIX));
        }
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(10);
        pool.setMaxPoolSize(20);
        pool.setQueueCapacity(100);
        pool.setThreadNamePrefix(THREAD_NAME_PREFIX);
        pool.initialize();
        return new ApiLogEventExecutor(pool, pool::shutdown);
    }

    /**
     * How long {@code request_id} and {@code endpoint} may be before the
     * bundled writers cut them, from {@code api.log.limits.*}. The defaults
     * are the widths of the bundled DDL (36 / 255); an application whose
     * {@code api_log} columns are wider sets its own widths, or {@code 0} to
     * switch the truncation off.
     */
    @Bean
    @ConditionalOnMissingBean
    public ApiLogColumnLimits apiLogColumnLimits(ApiLogProperties properties) {
        return new ApiLogColumnLimits(
                properties.getLimits().getRequestId(),
                properties.getLimits().getEndpoint());
    }
}
