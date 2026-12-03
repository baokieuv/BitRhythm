package com.bit_rhythm.notification_service.common.cleanup;

import com.bit_rhythm.notification_service.config.NotificationProperties;
import com.bit_rhythm.notification_service.delivery.NotificationLogRepository;
import com.bit_rhythm.notification_service.inbox.InboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RetentionJobTest {

    private final NotificationLogRepository logRepository = mock(NotificationLogRepository.class);
    private final InboxRepository inboxRepository = mock(InboxRepository.class);
    private RetentionJob job;

    @BeforeEach
    void setUp() {
        NotificationProperties properties = new NotificationProperties(null, null, null, null,
                new NotificationProperties.Retention(Duration.ofDays(90), Duration.ofDays(180)), null);
        job = new RetentionJob(logRepository, inboxRepository, properties);
    }

    @Test
    void deletesLogRowsOlderThanTheLogRetentionAndInboxItemsOlderThanTheInboxRetention() {
        when(logRepository.deleteOlderThan(any())).thenReturn(3);
        when(inboxRepository.deleteOlderThan(any())).thenReturn(5);
        Instant before = Instant.now();

        job.purge();

        Instant after = Instant.now();
        ArgumentCaptor<Instant> logThreshold = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> inboxThreshold = ArgumentCaptor.forClass(Instant.class);
        verify(logRepository).deleteOlderThan(logThreshold.capture());
        verify(inboxRepository).deleteOlderThan(inboxThreshold.capture());
        assertThat(logThreshold.getValue()).isBetween(before.minus(Duration.ofDays(90)), after.minus(Duration.ofDays(90)));
        assertThat(inboxThreshold.getValue()).isBetween(before.minus(Duration.ofDays(180)), after.minus(Duration.ofDays(180)));
    }

    @Test
    void nothingToDeleteIsNotAnError() {
        when(logRepository.deleteOlderThan(any())).thenReturn(0);
        when(inboxRepository.deleteOlderThan(any())).thenReturn(0);

        job.purge();

        verify(logRepository).deleteOlderThan(any());
        verify(inboxRepository).deleteOlderThan(any());
    }

    @Test
    void failureWhilePurgingLogsStopsTheJobBeforeTheInbox() {
        when(logRepository.deleteOlderThan(any())).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(job::purge).isInstanceOf(IllegalStateException.class);
        verify(inboxRepository, never()).deleteOlderThan(any());
    }

    @Test
    void jobRunsDailyAt0330ByDefaultAndInsideATransaction() throws NoSuchMethodException {
        var purge = RetentionJob.class.getMethod("purge");

        assertThat(purge.getAnnotation(Scheduled.class).cron()).isEqualTo("${notification.retention.cron:0 30 3 * * *}");
        assertThat(purge.getAnnotation(Transactional.class)).isNotNull();   // the @Modifying deletes need one
    }
}
