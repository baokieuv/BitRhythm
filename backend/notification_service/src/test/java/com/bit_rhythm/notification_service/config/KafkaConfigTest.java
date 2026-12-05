package com.bit_rhythm.notification_service.config;

import com.bit_rhythm.notification_service.common.exception.NotificationException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.serializer.DeserializationException;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class KafkaConfigTest {

    private final DefaultErrorHandler handler = new KafkaConfig().kafkaErrorHandler(new NotificationProperties(
            new NotificationProperties.Kafka("notification.events", null, 5, Duration.ofSeconds(1), Duration.ofSeconds(30)),
            null, null, null, null, null));

    /** true = the record is retried (seeks back and rethrows), false = given up at once. */
    @SuppressWarnings("unchecked")
    private boolean isRetried(Throwable failure) {
        Consumer<Object, Object> consumer = mock(Consumer.class);
        MessageListenerContainer container = mock(MessageListenerContainer.class);
        ConsumerRecord<Object, Object> record = new ConsumerRecord<>("notification.events", 0, 0L, "key", "value");
        Exception wrapped = new ListenerExecutionFailedException("Listener failed", failure);

        try {
            handler.handleRemaining(wrapped, List.of(record), consumer, container);
            verify(consumer, never()).seek(any(TopicPartition.class), eq(0L));
            return false;
        } catch (Exception ex) {
            verify(consumer).seek(new TopicPartition("notification.events", 0), 0L);
            return true;
        }
    }

    @Test
    void businessErrorsAreNotRetried() {
        assertThat(isRetried(new NotificationException(HttpStatus.UNPROCESSABLE_ENTITY, "TEMPLATE_VARIABLE_MISSING", "x"))).isFalse();
        assertThat(isRetried(new NotificationException(HttpStatus.BAD_GATEWAY, "GMAIL_AUTH_FAILED", "x"))).isFalse();
    }

    @Test
    void transientErrorsAreRetried() {
        assertThat(isRetried(new IllegalStateException("SMTP send failed"))).isTrue();
        assertThat(isRetried(new RuntimeException("db timeout"))).isTrue();
    }

    @Test
    void malformedMessagesAreNotRetried() {
        assertThat(isRetried(new DeserializationException("bad json", new byte[0], false, new RuntimeException()))).isFalse();
    }
}