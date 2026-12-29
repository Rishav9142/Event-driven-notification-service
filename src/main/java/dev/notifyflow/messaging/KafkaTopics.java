package dev.notifyflow.messaging;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import org.apache.kafka.clients.admin.NewTopic;

@Configuration
class KafkaTopics {
    static final String MAIN = "notification.requested.v1";
    static final String INBOX_DLT = "notification.inbox.dlt.v1";
    static final String EMAIL_DLT = "notification.email.dlt.v1";

    private NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(3).replicas(1).build();
    }

    @Bean
    KafkaAdmin.NewTopics topics() {
        return new KafkaAdmin.NewTopics(topic(MAIN), topic(INBOX_DLT), topic(EMAIL_DLT));
    }

    @Bean
    DefaultErrorHandler retryInfrastructureFailures() {
        // Invalid payloads are handled explicitly in ChannelListeners. A storage outage
        // or failed quarantine publish must never silently advance the consumer offset.
        var handler = new DefaultErrorHandler(new FixedBackOff(2000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.setClassifications(java.util.Map.of(Exception.class, true), true);
        return handler;
    }
}
