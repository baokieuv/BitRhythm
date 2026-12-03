package com.bit_rhythm.notification_service.delivery;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationLogTest {

    @Test
    void onCreateStampsCreatedAtWhenItIsMissing() {
        NotificationLog log = new NotificationLog();
        Instant before = Instant.now();

        log.onCreate();

        assertThat(log.getCreatedAt()).isBetween(before, Instant.now());
    }

    @Test
    void onCreateKeepsAnExistingCreatedAt() {
        NotificationLog log = new NotificationLog();
        Instant fixed = Instant.parse("2020-01-01T00:00:00Z");
        ReflectionTestUtils.setField(log, "createdAt", fixed);

        log.onCreate();

        assertThat(log.getCreatedAt()).isEqualTo(fixed);
    }
}
