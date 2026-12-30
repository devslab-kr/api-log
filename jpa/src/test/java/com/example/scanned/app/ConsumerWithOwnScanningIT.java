package com.example.scanned.app;

import com.example.scanned.domain.Invoice;
import com.example.scanned.domain.InvoiceRepository;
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
 * A consumer application that declares its own {@code @EntityScan} and
 * {@code @EnableJpaRepositories} (pointing only at its own packages) starts
 * with the api-log JPA backend: its scanning is honoured as written, and
 * api-log's entity and repository are added on top of it.
 */
@SpringBootTest
@Testcontainers
class ConsumerWithOwnScanningIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15")
            .withDatabaseName("scanned_it")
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
    InvoiceRepository invoices;

    @Autowired
    ApiLogRepository apiLogs;

    @Autowired
    ApiLogWriter writer;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void prepareTables() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS consumer_invoice (id BIGSERIAL PRIMARY KEY, sku VARCHAR(64))");
        jdbc.update("DELETE FROM consumer_invoice");
        jdbc.update("DELETE FROM api_log");
    }

    @Test
    void consumersOwnScanningStillWorks() {
        invoices.save(new Invoice("INV-1"));

        assertThat(invoices.findBySku("INV-1")).hasSize(1);
    }

    @Test
    void apiLogIsAddedOnTopOfTheConsumersEntityScan() {
        String requestId = UUID.randomUUID().toString();
        writer.writeInitiated(new ApiCallInitiatedEvent(this,
                ApiRequest.builder().endpoint("/charges").requestId(requestId).build()));

        List<ApiLogEntity> rows = apiLogs.findByRequestId(requestId);
        assertThat(rows).hasSize(1);
    }
}
