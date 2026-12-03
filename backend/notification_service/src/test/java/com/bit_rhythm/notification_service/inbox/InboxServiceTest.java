package com.bit_rhythm.notification_service.inbox;

import com.bit_rhythm.notification_service.config.NotificationProperties;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.inbox.realtime.RealtimeBroadcaster;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InboxServiceTest {

    @Mock InboxRepository repository;
    @Mock RealtimeBroadcaster broadcaster;

    InboxService service;

    private static NotificationProperties properties(int maxPageSize) {
        return new NotificationProperties(null, null,
                new NotificationProperties.Inbox(Duration.ofSeconds(10), maxPageSize), null, null, null);
    }

    @BeforeEach
    void setUp() {
        service = new InboxService(repository, broadcaster, properties(50));
        when(repository.save(any(InboxNotification.class))).thenAnswer(inv -> {
            InboxNotification n = inv.getArgument(0);
            n.setId(10L);
            return n;
        });
    }

    private static InboxNotification item(long id, boolean read) {
        InboxNotification n = new InboxNotification();
        n.setId(id);
        n.setUserId(1L);
        n.setType(NotificationType.NEW_FOLLOWER);
        n.setTitle("title " + id);
        n.setBody("body " + id);
        n.setReadAt(read ? Instant.parse("2026-11-08T10:00:00Z") : null);
        n.onCreate();
        return n;
    }

    // ------------------------------------------------------------------ create

    @Test
    void createStoresTheItemAndReturnsIt() {
        InboxNotification created = service.create(42L, NotificationType.NEW_FOLLOWER, "New follower", "Alice followed you");

        ArgumentCaptor<InboxNotification> saved = ArgumentCaptor.forClass(InboxNotification.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(42L);
        assertThat(saved.getValue().getType()).isEqualTo(NotificationType.NEW_FOLLOWER);
        assertThat(saved.getValue().getTitle()).isEqualTo("New follower");
        assertThat(saved.getValue().getBody()).isEqualTo("Alice followed you");
        assertThat(saved.getValue().getReadAt()).isNull();
        assertThat(created.getId()).isEqualTo(10L);
    }

    @Test
    void createPublishesARealtimeHintAfterTheItemIsSaved() {
        service.create(42L, NotificationType.NEW_FOLLOWER, "t", "b");

        InOrder order = inOrder(repository, broadcaster);
        order.verify(repository).save(any(InboxNotification.class));
        order.verify(broadcaster).publish(42L, 10L, NotificationType.NEW_FOLLOWER);
    }

    @Test
    void failedSaveDoesNotPublishAnything() {
        when(repository.save(any(InboxNotification.class))).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.create(42L, NotificationType.NEW_FOLLOWER, "t", "b"))
                .isInstanceOf(IllegalStateException.class);
        verify(broadcaster, never()).publish(any(), any(), any());
    }

    @Test
    void realtimeFailurePropagatesSoTheTransactionRollsBackAndKafkaRetries() {
        doThrow(new IllegalStateException("redis down")).when(broadcaster).publish(any(), any(), any());

        assertThatThrownBy(() -> service.create(42L, NotificationType.NEW_FOLLOWER, "t", "b"))
                .isInstanceOf(IllegalStateException.class).hasMessage("redis down");
    }

    // ------------------------------------------------------------------ list

    @Test
    void firstPageStartsFromTheNewestItem() {
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        service.list(1L, null, 20, false);

        verify(repository).findByUserIdAndIdLessThanOrderByIdDesc(1L, Long.MAX_VALUE, PageRequest.of(0, 20));
    }

    @Test
    void nextPageContinuesBelowTheCursor() {
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        service.list(1L, 123L, 20, false);

        verify(repository).findByUserIdAndIdLessThanOrderByIdDesc(1L, 123L, PageRequest.of(0, 20));
    }

    @Test
    void unreadOnlyUsesTheUnreadQuery() {
        when(repository.findByUserIdAndReadAtIsNullAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        service.list(1L, 55L, 10, true);

        verify(repository).findByUserIdAndReadAtIsNullAndIdLessThanOrderByIdDesc(1L, 55L, PageRequest.of(0, 10));
        verify(repository, never()).findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any());
    }

    @Test
    void allItemsQueryIsUsedWhenUnreadOnlyIsFalse() {
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        service.list(1L, null, 10, false);

        verify(repository, never()).findByUserIdAndReadAtIsNullAndIdLessThanOrderByIdDesc(any(), any(), any());
    }

    @Test
    void itemsAreMappedInTheRepositoryOrder() {
        InboxNotification newer = item(9, false);
        InboxNotification older = item(3, true);
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of(newer, older));

        List<InboxResponse> result = service.list(1L, null, 20, false);

        assertThat(result).extracting(InboxResponse::id).containsExactly(9L, 3L);
        assertThat(result.get(0).title()).isEqualTo("title 9");
        assertThat(result.get(0).body()).isEqualTo("body 9");
        assertThat(result.get(0).type()).isEqualTo(NotificationType.NEW_FOLLOWER);
        assertThat(result.get(0).readAt()).isNull();
        assertThat(result.get(0).createdAt()).isNotNull();
        assertThat(result.get(1).readAt()).isEqualTo(Instant.parse("2026-11-08T10:00:00Z"));
    }

    @Test
    void emptyInboxGivesAnEmptyList() {
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        assertThat(service.list(1L, null, 20, false)).isEmpty();
    }

    @ParameterizedTest(name = "requested size {0} -> page size {1} (max 50)")
    @CsvSource({
            "20, 20", "1, 1", "50, 50",
            "51, 50", "1000, 50", "2147483647, 50",
            "0, 1", "-1, 1", "-2147483648, 1"
    })
    void pageSizeIsClampedBetweenOneAndTheConfiguredMaximum(int requested, int expected) {
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        service.list(1L, null, requested, false);

        verify(repository).findByUserIdAndIdLessThanOrderByIdDesc(eq(1L), eq(Long.MAX_VALUE), eq(PageRequest.of(0, expected)));
    }

    @Test
    void theMaximumComesFromTheConfiguration() {
        InboxService small = new InboxService(repository, broadcaster, properties(5));
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        small.list(1L, null, 10, false);

        verify(repository).findByUserIdAndIdLessThanOrderByIdDesc(1L, Long.MAX_VALUE, PageRequest.of(0, 5));
    }

    @Test
    void aMisconfiguredMaximumOfZeroStillReturnsOneItem() {
        InboxService broken = new InboxService(repository, broadcaster, properties(0));
        when(repository.findByUserIdAndIdLessThanOrderByIdDesc(any(), any(), any())).thenReturn(List.of());

        broken.list(1L, null, 10, false);

        verify(repository).findByUserIdAndIdLessThanOrderByIdDesc(1L, Long.MAX_VALUE, PageRequest.of(0, 1));
    }

    // ------------------------------------------------------------------ counters and state changes

    @Test
    void unreadCountComesFromTheRepository() {
        when(repository.countByUserIdAndReadAtIsNull(1L)).thenReturn(7L);

        assertThat(service.unreadCount(1L)).isEqualTo(7L);
    }

    @Test
    void unreadCountOfAnEmptyInboxIsZero() {
        when(repository.countByUserIdAndReadAtIsNull(1L)).thenReturn(0L);

        assertThat(service.unreadCount(1L)).isZero();
    }

    @Test
    void markReadIsScopedToTheOwnerAndStampedWithNow() {
        Instant before = Instant.now();

        service.markRead(1L, 7L);

        ArgumentCaptor<Instant> now = ArgumentCaptor.forClass(Instant.class);
        verify(repository).markRead(eq(7L), eq(1L), now.capture());
        assertThat(now.getValue()).isBetween(before, Instant.now());
    }

    @Test
    void markReadOfSomeoneElsesOrUnknownItemIsASilentNoOp() {
        when(repository.markRead(any(), any(), any())).thenReturn(0);

        service.markRead(1L, 999L);   // no exception: 0 rows updated is not an error
    }

    @Test
    void markAllReadAffectsOnlyThatUser() {
        Instant before = Instant.now();

        service.markAllRead(1L);

        ArgumentCaptor<Instant> now = ArgumentCaptor.forClass(Instant.class);
        verify(repository).markAllRead(eq(1L), now.capture());
        assertThat(now.getValue()).isBetween(before, Instant.now());
    }

    @Test
    void deleteIsScopedToTheOwner() {
        service.delete(1L, 7L);

        verify(repository).deleteOwned(7L, 1L);
    }

    @Test
    void deleteOfSomeoneElsesItemIsASilentNoOp() {
        when(repository.deleteOwned(any(), any())).thenReturn(0);

        service.delete(1L, 999L);
    }
}
