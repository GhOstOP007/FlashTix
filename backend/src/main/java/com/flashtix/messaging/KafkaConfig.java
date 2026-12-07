package com.flashtix.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@ConditionalOnProperty(name = "flashtix.kafka.enabled", havingValue = "true")
public class KafkaConfig {

    @Bean
    public NewTopic reservationsTopic(
            @Value("${flashtix.kafka.topics.reservations:flashtix.reservations}") String name) {
        return TopicBuilder.name(name).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic paymentsTopic(
            @Value("${flashtix.kafka.topics.payments:flashtix.payments}") String name) {
        return TopicBuilder.name(name).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic ticketsTopic(
            @Value("${flashtix.kafka.topics.tickets:flashtix.tickets}") String name) {
        return TopicBuilder.name(name).partitions(3).replicas(1).build();
    }
}
