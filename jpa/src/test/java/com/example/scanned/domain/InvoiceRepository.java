package com.example.scanned.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** A repository that belongs to the consumer application, not to api-log. */
public interface InvoiceRepository extends JpaRepository<Invoice, Long> {

    List<Invoice> findBySku(String sku);
}
