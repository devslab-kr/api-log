package com.example.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.module.blackbird.BlackbirdModule;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import kr.devslab.apilog.autoconfigure.ApiLogCoreAutoConfiguration;
import kr.devslab.apilog.dto.ApiRequest;
import kr.devslab.apilog.event.ApiCallErrorEvent;
import kr.devslab.apilog.event.ApiCallInitiatedEvent;
import kr.devslab.apilog.event.ApiCallSuccessEvent;
import kr.devslab.apilog.listener.ApiEventListener;
import kr.devslab.apilog.listener.ApiLogEventExecutor;
import kr.devslab.apilog.spi.ApiLogColumnLimits;
import kr.devslab.apilog.spi.ApiLogWriter;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.jackson.JsonComponent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Starts an application that already has its own setup — Spring Boot's task
 * executor, its own {@code @Async} methods, its own Jackson modules — next to
 * the api-log core auto-configuration, and checks that setup is still there.
 *
 * <p>The auto-configurations are handed to the runner the way Spring Boot
 * orders them in a real application (class name first, then
 * {@code before}/{@code after}). api-log's core sorts before Spring Boot's
 * task execution auto-configuration, so anything {@code Executor}-typed it
 * registered would make Spring Boot back off.
 *
 * <p>Lives outside {@code kr.devslab.apilog} on purpose: it is the consumer's
 * point of view, and the fixtures here must not be component-scanned by the
 * {@code @SpringBootTest} classes of this module.
 */
class ConsumerSetupSurvivesApiLogTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    TaskExecutionAutoConfiguration.class,
                    ApiLogCoreAutoConfiguration.class))
            .withBean(RecordingWriter.class)
            .withBean(ConsumerService.class);

    // ------------------------------------------------------------------ //
    // Executors                                                            //
    // ------------------------------------------------------------------ //

    @Test
    void springBootsOwnTaskExecutorIsStillRegistered() {
        runner.withBean(ExecutorUser.class).run(context -> {
            assertThat(context).hasBean("applicationTaskExecutor");
            // An unqualified injection point gets the application's executor,
            // not the logging one, and is not ambiguous.
            assertThat(context.getBean(ExecutorUser.class).executor)
                    .isSameAs(context.getBean("applicationTaskExecutor"));
        });
    }

    @Test
    void applicationAsyncMethodsDoNotRunOnTheLoggingPool() {
        runner.run(context -> {
            String thread = context.getBean(ConsumerService.class).currentThreadName().get(5, TimeUnit.SECONDS);
            assertThat(thread).doesNotStartWith("ApiLogEvent-");
        });
    }

    @Test
    void listenerRunsOnItsOwnPool() {
        runner.run(context -> {
            context.publishEvent(new ApiCallInitiatedEvent(this, request("r-1")));

            RecordingWriter writer = context.getBean(RecordingWriter.class);
            Awaitility.await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(writer.threads).hasSize(1));
            assertThat(writer.threads.get(0)).startsWith("ApiLogEvent-");
        });
    }

    @Test
    void listenerRunsOnItsOwnVirtualThreads_andSpringBootsExecutorSurvives() {
        runner.withPropertyValues("spring.threads.virtual.enabled=true").run(context -> {
            assertThat(context).hasBean("applicationTaskExecutor");
            assertThat(context).hasSingleBean(ApiLogEventExecutor.class);

            context.publishEvent(new ApiCallInitiatedEvent(this, request("r-2")));

            RecordingWriter writer = context.getBean(RecordingWriter.class);
            Awaitility.await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(writer.threads).hasSize(1));
            assertThat(writer.threads.get(0)).startsWith("ApiLogEvent-");
            assertThat(writer.virtual).containsExactly(true);
        });
    }

    @Test
    void apiLogContributesNoExecutorTypedBean() {
        // The logging executor is an ApiLogEventExecutor, which is not an
        // Executor: the only Executor bean is Spring Boot's.
        runner.run(context -> {
            assertThat(context.getBeansOfType(Executor.class)).containsOnlyKeys("applicationTaskExecutor");
            assertThat(context).hasBean("apiLogEventExecutor");
        });
    }

    @Test
    void applicationCanReplaceTheLoggingExecutor_andSpringBootsExecutorSurvives() {
        ThreadPoolTaskExecutor consumerPool = new ThreadPoolTaskExecutor();
        consumerPool.setThreadNamePrefix("consumer-log-");
        consumerPool.initialize();

        runner.withBean("consumerLogExecutor", ApiLogEventExecutor.class,
                () -> new ApiLogEventExecutor(consumerPool, consumerPool::shutdown)).run(context -> {
            // The starter's executor backs off; the application's is the only one.
            assertThat(context).hasSingleBean(ApiLogEventExecutor.class);
            assertThat(context).doesNotHaveBean("apiLogEventExecutor");
            // Replacing it does not cost the application Spring Boot's executor.
            assertThat(context).hasBean("applicationTaskExecutor");

            context.publishEvent(new ApiCallInitiatedEvent(this, request("r-3")));

            RecordingWriter writer = context.getBean(RecordingWriter.class);
            Awaitility.await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(writer.threads).hasSize(1));
            assertThat(writer.threads.get(0)).startsWith("consumer-log-");
        });
        // close() ran with the context, so the replacement pool is shut down.
        assertThat(consumerPool.getThreadPoolExecutor().isShutdown()).isTrue();
    }

    @Test
    void listenerBeanTheApplicationDeclaresItself_stillWritesOnTheLoggingThreads() {
        // Before the listener stopped using @Async, a consumer-declared
        // `new ApiEventListener(writer)` bean was asynchronous. It still is.
        RecordingWriter ownWriter = new RecordingWriter();
        runner.withBean("consumerListener", ApiEventListener.class, () -> new ApiEventListener(ownWriter))
                .run(context -> {
                    assertThat(context).hasSingleBean(ApiEventListener.class);

                    context.publishEvent(new ApiCallInitiatedEvent(this, request("r-4")));

                    Awaitility.await().atMost(Duration.ofSeconds(5))
                            .untilAsserted(() -> assertThat(ownWriter.threads).hasSize(1));
                    assertThat(ownWriter.threads.get(0)).startsWith("ApiLogEvent-");
                });
    }

    @Test
    void loggingPoolIsShutDownWithTheApplicationContext() {
        Thread[] loggingThread = new Thread[1];
        runner.run(context -> {
            context.publishEvent(new ApiCallInitiatedEvent(this, request("r-5")));
            RecordingWriter writer = context.getBean(RecordingWriter.class);
            Awaitility.await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(writer.threadRefs).hasSize(1));
            loggingThread[0] = writer.threadRefs.get(0);
            assertThat(loggingThread[0].isAlive()).isTrue();
        });
        // The pool is no longer a bean, so nothing but ApiLogEventExecutor.close()
        // stops its (non-daemon) threads.
        Awaitility.await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(loggingThread[0].isAlive()).isFalse());
    }

    @Test
    void fullLoggingPoolDropsLogWritesInsteadOfThrowingIntoThePublisher() {
        runner.run(context -> {
            RecordingWriter writer = context.getBean(RecordingWriter.class);
            writer.block();
            try {
                // 20 threads + a queue of 100 hold 120 writes; everything past
                // that is rejected. The publisher is the application's request
                // thread, so a rejection must not reach it.
                assertThatCode(() -> {
                    for (int i = 0; i < 200; i++) {
                        context.publishEvent(new ApiCallInitiatedEvent(this, request("flood-" + i)));
                    }
                }).doesNotThrowAnyException();
            } finally {
                writer.release();
            }
            // The writes that did fit are still performed.
            Awaitility.await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(writer.threads).hasSize(120));
        });
    }

    // ------------------------------------------------------------------ //
    // Applications where Spring Boot registers no task executor            //
    // ------------------------------------------------------------------ //
    //
    // Spring Boot backs off from applicationTaskExecutor as soon as the
    // application has any Executor bean (an ExecutorService, a scheduler
    // pool, ...), and some applications exclude the auto-configuration.
    // In both cases the logging executor must still not be what an
    // unqualified @Async method of the application finds.

    @Test
    void applicationWithOnlyAnExecutorServiceBean_keepsItsAsyncWorkOffTheLoggingThreads() {
        runner.withBean("appExecutorService", ExecutorService.class, Executors::newSingleThreadExecutor)
                .run(context -> {
                    // The premise: Spring Boot's own executor is not there.
                    assertThat(context).doesNotHaveBean("applicationTaskExecutor");

                    String thread = context.getBean(ConsumerService.class).currentThreadName().get(5, TimeUnit.SECONDS);
                    assertThat(thread).doesNotStartWith("ApiLogEvent-");
                    // api-log contributes no Executor-typed bean at all.
                    assertThat(context.getBeansOfType(Executor.class)).containsOnlyKeys("appExecutorService");
                });
    }

    @Test
    void applicationWithOnlyAnExecutorServiceBean_andVirtualThreads_keepsItsAsyncWorkOffTheLoggingThreads() {
        runner.withPropertyValues("spring.threads.virtual.enabled=true")
                .withBean("appExecutorService", ExecutorService.class, Executors::newSingleThreadExecutor)
                .run(context -> {
                    String thread = context.getBean(ConsumerService.class).currentThreadName().get(5, TimeUnit.SECONDS);
                    assertThat(thread).doesNotStartWith("ApiLogEvent-");
                    assertThat(context.getBeansOfType(Executor.class)).containsOnlyKeys("appExecutorService");
                });
    }

    @Test
    void applicationWithoutTaskExecutionAutoConfiguration_keepsItsAsyncWorkOffTheLoggingThreads() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        JacksonAutoConfiguration.class,
                        ApiLogCoreAutoConfiguration.class))
                .withBean(RecordingWriter.class)
                .withBean(ConsumerService.class)
                .run(context -> {
                    String thread = context.getBean(ConsumerService.class).currentThreadName().get(5, TimeUnit.SECONDS);
                    assertThat(thread).doesNotStartWith("ApiLogEvent-");
                    assertThat(context.getBeansOfType(Executor.class)).isEmpty();
                });
    }

    @Test
    void fullLoggingPool_doesNotSwallowTheApplicationsOwnAsyncWork() {
        runner.withBean("appExecutorService", ExecutorService.class, Executors::newSingleThreadExecutor)
                .run(context -> {
                    RecordingWriter writer = context.getBean(RecordingWriter.class);
                    writer.block();
                    try {
                        // More than the 120 writes the logging pool can hold.
                        for (int i = 0; i < 130; i++) {
                            context.publishEvent(new ApiCallInitiatedEvent(this, request("flood-" + i)));
                        }
                        // The application's own @Async call must still run and
                        // complete while the logging pool is saturated.
                        CompletableFuture<String> own = context.getBean(ConsumerService.class).currentThreadName();
                        assertThat(own.get(5, TimeUnit.SECONDS)).doesNotStartWith("ApiLogEvent-");
                    } finally {
                        writer.release();
                    }
                });
    }

    // ------------------------------------------------------------------ //
    // Log-write retry, through the real listener bean                      //
    // ------------------------------------------------------------------ //

    @Test
    void transientWriteFailureIsRetriedByTheListenerBean() {
        runner.run(context -> {
            RecordingWriter writer = context.getBean(RecordingWriter.class);
            writer.failuresLeft.set(1);

            context.publishEvent(new ApiCallInitiatedEvent(this, request("retry-1")));

            // First attempt fails, the second one (1s later) writes the row.
            Awaitility.await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(writer.threads).hasSize(1));
            assertThat(writer.attempts.get()).isEqualTo(2);
        });
    }

    // ------------------------------------------------------------------ //
    // Jackson                                                              //
    // ------------------------------------------------------------------ //

    @Test
    void applicationJacksonModulesSurviveNextToBlackbird() {
        runner.withBean(Module.class, ConsumerSetupSurvivesApiLogTest::moneyModule)
                .withBean(TemperatureSerializer.class)
                .run(context -> {
                    ObjectMapper mapper = context.getBean(ObjectMapper.class);

                    assertThat(mapper.getRegisteredModuleIds()).contains(BlackbirdModule.class.getName());
                    // The application's own Module bean.
                    assertThat(mapper.writeValueAsString(new Money(1250))).isEqualTo("\"12.50 KRW\"");
                    // Spring Boot's @JsonComponent module.
                    assertThat(mapper.writeValueAsString(new Temperature(21))).isEqualTo("\"21 C\"");
                });
    }

    // ------------------------------------------------------------------ //
    // Column limits                                                        //
    // ------------------------------------------------------------------ //

    @Test
    void columnLimitsDefaultToTheBundledDdl() {
        runner.run(context -> {
            ApiLogColumnLimits limits = context.getBean(ApiLogColumnLimits.class);
            assertThat(limits.requestIdMaxLength()).isEqualTo(36);
            assertThat(limits.endpointMaxLength()).isEqualTo(255);
        });
    }

    @Test
    void columnLimitsFollowTheApplicationsProperties() {
        runner.withPropertyValues("api.log.limits.request-id=64", "api.log.limits.endpoint=0").run(context -> {
            ApiLogColumnLimits limits = context.getBean(ApiLogColumnLimits.class);
            assertThat(limits.requestId("r".repeat(100))).hasSize(64);
            // 0 = this column is not truncated at all.
            assertThat(limits.endpoint("e".repeat(5000))).hasSize(5000);
        });
    }

    @Test
    void negativeColumnLimitStopsTheApplicationFromStarting() {
        runner.withPropertyValues("api.log.limits.request-id=-1").run(context ->
                assertThat(context).hasFailed().getFailure()
                        .rootCause().hasMessageContaining("api.log.limits.request-id"));
    }

    // ------------------------------------------------------------------ //
    // Fixtures                                                             //
    // ------------------------------------------------------------------ //

    private static ApiRequest request(String requestId) {
        return ApiRequest.builder().endpoint("/x").requestId(requestId).build();
    }

    private static Module moneyModule() {
        SimpleModule module = new SimpleModule("consumer-money");
        module.addSerializer(Money.class, new JsonSerializer<Money>() {
            @Override
            public void serialize(Money value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
                gen.writeString(String.format("%d.%02d KRW", value.minorUnits() / 100, value.minorUnits() % 100));
            }
        });
        return module;
    }

    public record Money(long minorUnits) {}

    public record Temperature(int celsius) {}

    @JsonComponent
    public static class TemperatureSerializer extends JsonSerializer<Temperature> {
        @Override
        public void serialize(Temperature value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
            gen.writeString(value.celsius() + " C");
        }
    }

    /** An application bean with an unqualified executor injection point. */
    public static class ExecutorUser {
        final TaskExecutor executor;

        public ExecutorUser(TaskExecutor executor) {
            this.executor = executor;
        }
    }

    /** An application bean with its own unqualified {@code @Async} method. */
    public static class ConsumerService {
        @Async
        public CompletableFuture<String> currentThreadName() {
            return CompletableFuture.completedFuture(Thread.currentThread().getName());
        }
    }

    /** Records the thread each write ran on; can be made to block or to fail. */
    public static class RecordingWriter implements ApiLogWriter {
        final List<String> threads = new CopyOnWriteArrayList<>();
        final List<Thread> threadRefs = new CopyOnWriteArrayList<>();
        final List<Boolean> virtual = new CopyOnWriteArrayList<>();
        final AtomicInteger attempts = new AtomicInteger();
        final AtomicInteger failuresLeft = new AtomicInteger();
        private volatile CountDownLatch gate = new CountDownLatch(0);

        void block() {
            gate = new CountDownLatch(1);
        }

        void release() {
            gate.countDown();
        }

        @Override
        public void writeInitiated(ApiCallInitiatedEvent event) {
            try {
                gate.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            attempts.incrementAndGet();
            if (failuresLeft.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                throw new IllegalStateException("db down");
            }
            threadRefs.add(Thread.currentThread());
            virtual.add(Thread.currentThread().isVirtual());
            threads.add(Thread.currentThread().getName());
        }

        @Override
        public void writeSuccess(ApiCallSuccessEvent event) {
            threads.add(Thread.currentThread().getName());
        }

        @Override
        public void writeError(ApiCallErrorEvent event) {
            threads.add(Thread.currentThread().getName());
        }
    }
}
