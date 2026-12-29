package com.example.consumer;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A consumer application the way most are written: one
 * {@code @SpringBootApplication}, entities and repositories somewhere below
 * it, and no {@code @EntityScan} / {@code @EnableJpaRepositories} at all —
 * Spring Boot finds both from the application's package.
 *
 * <p>Deliberately outside {@code kr.devslab.apilog}: when the test application
 * shares the library's package, the library's own scanning happens to cover
 * the application too and hides any interference.
 */
@SpringBootApplication
public class ConsumerApp {
}
