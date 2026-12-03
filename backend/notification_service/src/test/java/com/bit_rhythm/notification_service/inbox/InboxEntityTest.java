package com.bit_rhythm.notification_service.inbox;

import com.bit_rhythm.notification_service.core.NotificationType;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class InboxEntityTest {

    @Test
    void onCreateStampsCreatedAt() {
        InboxNotification n = new InboxNotification();
        Instant before = Instant.now();

        n.onCreate();

        assertThat(n.getCreatedAt()).isBetween(before, Instant.now());
    }

    @Test
    void newItemIsUnread() {
        assertThat(new InboxNotification().getReadAt()).isNull();
    }

    @Test
    void responseCopiesTheClientVisibleFieldsOnly() {
        InboxNotification n = new InboxNotification();
        n.setId(5L);
        n.setUserId(1L);
        n.setType(NotificationType.PASSWORD_CHANGED);
        n.setTitle("Password changed");
        n.setBody("body");
        n.setDataJson("{\"deepLink\":\"/x\"}");
        n.setReadAt(Instant.parse("2026-11-08T10:00:00Z"));
        n.onCreate();

        InboxResponse response = InboxResponse.from(n);

        assertThat(response.id()).isEqualTo(5L);
        assertThat(response.type()).isEqualTo(NotificationType.PASSWORD_CHANGED);
        assertThat(response.title()).isEqualTo("Password changed");
        assertThat(response.body()).isEqualTo("body");
        assertThat(response.readAt()).isEqualTo(Instant.parse("2026-11-08T10:00:00Z"));
        assertThat(response.createdAt()).isEqualTo(n.getCreatedAt());
        assertThat(InboxResponse.class.getRecordComponents()).extracting(c -> c.getName())
                .doesNotContain("userId", "dataJson");
    }
}
