package com.example.consumer;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** A repository that belongs to the consumer application, not to api-log. */
public interface ConsumerOrderRepository extends JpaRepository<ConsumerOrder, Long> {

    List<ConsumerOrder> findBySku(String sku);
}
