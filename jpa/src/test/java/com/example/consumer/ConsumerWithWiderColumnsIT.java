package com.example.consumer;

import kr.devslab.apilog.dto.ApiRequest;
import kr.devslab.apilog.event.ApiCallInitiatedEvent;
import kr.devslab.apilog.jpa.model.ApiLogEntity;
import kr.devslab.apilog.jpa.repository.ApiLogRepository;
import kr.devslab.apilog.spi.ApiLogWriter;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A consumer that does not use the bundled DDL: {@code api.log.schema.management=none}
 * and Hibernate creates the table, which makes {@code request_id} a
 * {@code VARCHAR(255)}. Such an application stored long request ids whole up
 * to 3.0.1, so it must be able to keep doing that: the truncation follows the
 * configured limits, not a fixed 36 / 255.
 *
 * <p>Runs against real PostgreSQL because the point is what ends up in the
 * column.
 */
@SpringBootTest(properties = {
        "api.log.schema.management=none",
        "spring.jpa.hibernate.ddl-auto=update",
        // The column Hibernate creates is 255 wide.
        "api.log.limits.request-id=255"
})
@Testcontainers
class ConsumerWithWiderColumnsIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15")
            .withDatabaseName("consumer_wide_it")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    ApiLogRepository apiLogs;

    @Autowired
    ApiLogWriter writer;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void requestIdLongerThan36_isStoredWhole_andFoundByItsFullValue() {
        // The premise of this test: the table was not created by the bundled DDL.
        Integer width = jdbc.queryForObject(
                "SELECT character_maximum_length FROM information_schema.columns "
                        + "WHERE table_name = 'api_log' AND column_name = 'request_id'", Integer.class);
        assertThat(width).isEqualTo(255);

        String requestId = "order-" + "9".repeat(54);

        writer.writeInitiated(new ApiCallInitiatedEvent(this,
                ApiRequest.builder().endpoint("/charges").requestId(requestId).build()));

        List<ApiLogEntity> rows = apiLogs.findByRequestId(requestId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getRequestId()).isEqualTo(requestId);
    }

    @Test
    void requestIdLongerThanTheConfiguredLimit_isCutToThatLimit() {
        String requestId = "r".repeat(300);

        writer.writeInitiated(new ApiCallInitiatedEvent(this,
                ApiRequest.builder().endpoint("/charges").requestId(requestId).build()));

        assertThat(apiLogs.findByRequestId(requestId.substring(0, 255))).hasSize(1);
    }
}
