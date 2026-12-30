package kr.devslab.apilog.jpa.autoconfigure;

import kr.devslab.apilog.listener.ApiLogEventExecutor;
import kr.devslab.apilog.spi.ApiLogWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.module.blackbird.BlackbirdModule;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots a full Spring context with the JPA backend installed and verifies the
 * v0.6.0 module split wires everything up correctly:
 * <ul>
 *   <li>The three auto-configurations from :core load (core / rest / reactive).</li>
 *   <li>The JPA auto-config from :jpa loads, registering a {@link ApiLogWriter}.</li>
 *   <li>Blackbird-enabled ObjectMapper + RestClient + virtual-thread executor
 *       are all in the context.</li>
 * </ul>
 */
@SpringBootTest
@Testcontainers
class ConfigurationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15")
            .withDatabaseName("configtest")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        registry.add("spring.threads.virtual.enabled", () -> "true");
    }

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void jacksonCustomizer_installsBlackbird() {
        ObjectMapper objectMapper = applicationContext.getBean(ObjectMapper.class);
        assertThat(objectMapper).isNotNull();
        assertThat(objectMapper.getRegisteredModuleIds())
                .contains(BlackbirdModule.class.getName());
    }

    @Test
    void mappingJackson2HttpMessageConverter_isRegistered_withBlackbird() {
        MappingJackson2HttpMessageConverter converter =
                applicationContext.getBean(MappingJackson2HttpMessageConverter.class);
        assertThat(converter).isNotNull();
        assertThat(converter.getObjectMapper().getRegisteredModuleIds())
                .contains(BlackbirdModule.class.getName());
    }

    @Test
    void restClient_isAutoConfigured() {
        RestClient restClient = applicationContext.getBean(RestClient.class);
        assertThat(restClient).isNotNull();
    }

    @Test
    void virtualThreadExecutor_isWhatWeUseWhenSpringVirtualThreadsAreOn() throws Exception {
        // The logging executor is an ApiLogEventExecutor bean, not a
        // TaskExecutor bean, so what it runs on is checked by running a task.
        ApiLogEventExecutor executor = applicationContext.getBean("apiLogEventExecutor", ApiLogEventExecutor.class);
        CompletableFuture<Thread> ranOn = new CompletableFuture<>();

        assertThat(executor.execute(() -> ranOn.complete(Thread.currentThread()))).isTrue();

        Thread thread = ranOn.get(5, TimeUnit.SECONDS);
        assertThat(thread.isVirtual()).isTrue();
        assertThat(thread.getName()).startsWith("ApiLogEvent-");
    }

    @Test
    void loggingExecutorIsNotExposedAsATaskExecutorBean() {
        // Up to 3.0.1 these two names were TaskExecutor beans, which made the
        // logging executor a candidate for the application's own @Async work.
        assertThat(applicationContext.containsBean("apiLogVirtualThreadExecutor")).isFalse();
        assertThat(applicationContext.containsBean("apiLogPlatformThreadExecutor")).isFalse();
        assertThat(applicationContext.getBeansOfType(Executor.class).values())
                .noneMatch(executor -> executor.getClass().getName().startsWith("kr.devslab"));
        assertThat(applicationContext.getBeansOfType(Executor.class))
                .doesNotContainKey("apiLogEventExecutor");
    }

    @Test
    void retryConfig_isImported() {
        assertThat(applicationContext.containsBean("retryConfig")).isTrue();
    }

    @Test
    void apiLogWriter_isProvidedByJpaBackend() {
        ApiLogWriter writer = applicationContext.getBean(ApiLogWriter.class);
        // Spring AOP wraps the writer in a CGLIB proxy because of @Transactional,
        // so the runtime class name is `JpaApiLogWriter$$SpringCGLIB$$0`.
        // Substring check on the FQN survives the proxy wrapping.
        assertThat(writer.getClass().getName()).contains("JpaApiLogWriter");
    }

    @Test
    void allAutoConfigurationsAreLoaded() {
        // From :core
        assertThat(applicationContext.containsBean(
                "kr.devslab.apilog.autoconfigure.ApiLogCoreAutoConfiguration")).isTrue();
        assertThat(applicationContext.containsBean(
                "kr.devslab.apilog.autoconfigure.RestApiClientAutoConfiguration")).isTrue();
        assertThat(applicationContext.containsBean(
                "kr.devslab.apilog.autoconfigure.ReactiveApiClientAutoConfiguration")).isTrue();
        // From :jpa
        assertThat(applicationContext.containsBean(
                "kr.devslab.apilog.jpa.autoconfigure.ApiLogJpaAutoConfiguration")).isTrue();
        // RetryConfig is @Imported by ApiLogCoreAutoConfiguration.
        assertThat(applicationContext.containsBean("retryConfig")).isTrue();
    }
}
