package com.example.consumer;

import kr.devslab.apilog.dto.ApiRequest;
import kr.devslab.apilog.event.ApiCallInitiatedEvent;
import kr.devslab.apilog.jpa.model.ApiLogEntity;
import kr.devslab.apilog.jpa.repository.ApiLogRepository;
import kr.devslab.apilog.spi.ApiLogWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A consumer application with its own entity and repository, and no scanning
 * annotations, starts with the api-log JPA backend on the classpath.
 *
 * <p>Proves both directions against real PostgreSQL:
 * <ul>
 *   <li>the application's entity and repository are still discovered by
 *       Spring Boot (api-log must not switch off that default);</li>
 *   <li>api-log's own entity and repository work without the application
 *       pointing any scan at them.</li>
 * </ul>
 *
 * <p>Also covers the column-width handling of the JPA writer: {@code ddl-auto}
 * is {@code none}, so {@code api_log} is the table from the bundled DDL with
 * its real {@code VARCHAR(36)} / {@code VARCHAR(255)} columns.
 */
@SpringBootTest
@Testcontainers
class ConsumerJpaSetupSurvivesApiLogIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15")
            .withDatabaseName("consumer_it")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    }

    @Autowired
    ConsumerOrderRepository orders;

    @Autowired
    ApiLogRepository apiLogs;

    @Autowired
    ApiLogWriter writer;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void prepareTables() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS consumer_order (id BIGSERIAL PRIMARY KEY, sku VARCHAR(64))");
        jdbc.update("DELETE FROM consumer_order");
        jdbc.update("DELETE FROM api_log");
    }

    @Test
    void consumerEntityAndRepositoryAreDiscoveredWithoutAnyScanAnnotation() {
        ConsumerOrder saved = orders.save(new ConsumerOrder("SKU-1"));

        assertThat(saved.getId()).isNotNull();
        assertThat(orders.findBySku("SKU-1")).hasSize(1);
    }

    @Test
    void apiLogEntityAndRepositoryWorkNextToTheConsumersOwn() {
        String requestId = UUID.randomUUID().toString();
        writer.writeInitiated(new ApiCallInitiatedEvent(this,
                ApiRequest.builder().endpoint("/charges").requestId(requestId).build()));

        List<ApiLogEntity> rows = apiLogs.findByRequestId(requestId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getEndpoint()).isEqualTo("/charges");
        // Derived queries and CRUD both go through the same repository bean.
        assertThat(apiLogs.findByEndpoint("/charges")).hasSize(1);
        assertThat(apiLogs.count()).isEqualTo(1);
    }

    @Test
    void endpointLongerThanTheColumn_isStoredTruncatedInsteadOfLosingTheRow() {
        String requestId = UUID.randomUUID().toString();
        String endpoint = "https://api.example.com/search?q=" + "x".repeat(400);

        writer.writeInitiated(new ApiCallInitiatedEvent(this,
                ApiRequest.builder().endpoint(endpoint).requestId(requestId).build()));

        List<ApiLogEntity> rows = apiLogs.findByRequestId(requestId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getEndpoint()).hasSize(255).isEqualTo(endpoint.substring(0, 255));
    }

    @Test
    void requestIdLongerThanTheColumn_isStoredTruncatedInsteadOfLosingTheRow() {
        String requestId = "order-" + "9".repeat(54);

        writer.writeInitiated(new ApiCallInitiatedEvent(this,
                ApiRequest.builder().endpoint("/charges").requestId(requestId).build()));

        List<ApiLogEntity> rows = apiLogs.findByRequestId(requestId.substring(0, 36));
        assertThat(rows).hasSize(1);
    }
}
