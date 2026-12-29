package com.example.scanned.app;

import com.example.scanned.domain.Invoice;
import com.example.scanned.domain.InvoiceRepository;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * A consumer application whose entities and repositories live outside the
 * application class's package, so it declares its own {@code @EntityScan} and
 * {@code @EnableJpaRepositories}. Neither of them mentions api-log.
 */
@SpringBootApplication
@EntityScan(basePackageClasses = Invoice.class)
@EnableJpaRepositories(basePackageClasses = InvoiceRepository.class)
public class ScannedApp {
}
