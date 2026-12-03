package com.bit_rhythm.notification_service.support;

import com.bit_rhythm.notification_service.core.NotificationRequest;
import com.bit_rhythm.notification_service.core.NotificationType;
import com.bit_rhythm.notification_service.core.Recipient;

import java.util.HashMap;
import java.util.Map;

/** Small builders shared by the tests. */
public final class TestData {

    private TestData() {
    }

    public static Recipient recipient(Long userId, String email, String locale) {
        return new Recipient(userId, email, locale);
    }

    public static Recipient fullRecipient() {
        return recipient(42L, "john@example.com", "en");
    }

    public static NotificationRequest request(NotificationType type, Recipient recipient, Map<String, Object> data) {
        return new NotificationRequest("evt-1", type, recipient, data, "test");
    }

    public static NotificationRequest request(NotificationType type, Map<String, Object> data) {
        return request(type, fullRecipient(), data);
    }

    public static NotificationRequest request(NotificationType type) {
        return request(type, fullRecipient(), Map.of());
    }

    /** Mutable map so tests can put null values (Map.of rejects them). */
    public static Map<String, Object> data(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
