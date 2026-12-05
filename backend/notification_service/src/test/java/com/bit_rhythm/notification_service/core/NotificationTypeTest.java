package com.bit_rhythm.notification_service.core;

import com.bit_rhythm.notification_service.channel.Channel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationTypeTest {

    @Test
    void routingTableMatchesTheBusinessRules() {
        assertRoute(NotificationType.EMAIL_VERIFICATION_REQUESTED, "email_verification", NotificationCategory.TRANSACTIONAL, Channel.EMAIL);
        assertRoute(NotificationType.PASSWORD_RESET_REQUESTED, "password_reset", NotificationCategory.TRANSACTIONAL, Channel.EMAIL);
        assertRoute(NotificationType.PASSWORD_CHANGED, "password_changed", NotificationCategory.SECURITY, Channel.EMAIL, Channel.IN_APP);
        assertRoute(NotificationType.NEW_FOLLOWER, "new_follower", NotificationCategory.SOCIAL, Channel.IN_APP);
        assertRoute(NotificationType.ARTIST_VERIFICATION_RESULT, "artist_verification_result", NotificationCategory.TRANSACTIONAL, Channel.EMAIL, Channel.IN_APP);
        assertRoute(NotificationType.TRACK_PUBLISHED, "track_published", NotificationCategory.SOCIAL, Channel.IN_APP);
        assertRoute(NotificationType.SYSTEM_ANNOUNCEMENT, "system_announcement", NotificationCategory.MARKETING, Channel.IN_APP);
    }

    private static void assertRoute(NotificationType type, String key, NotificationCategory category, Channel... channels) {
        assertThat(type.templateKey()).isEqualTo(key);
        assertThat(type.category()).isEqualTo(category);
        assertThat(type.defaultChannels()).containsExactly(channels);
    }

    @Test
    void allTypesAreCoveredByTheRoutingTable() {
        // fails when someone adds a type without extending routingTableMatchesTheBusinessRules()
        assertThat(NotificationType.values()).hasSize(7);
    }

    @ParameterizedTest
    @EnumSource(NotificationType.class)
    void everyTypeHasAtLeastOneChannelAndAKey(NotificationType type) {
        assertThat(type.defaultChannels()).isNotEmpty().doesNotHaveDuplicates();
        assertThat(type.templateKey()).isNotBlank().matches("[a-z_]+");
        assertThat(type.category()).isNotNull();
    }

    @Test
    void templateKeysAreUnique() {
        Set<String> keys = Arrays.stream(NotificationType.values())
                .map(NotificationType::templateKey).collect(Collectors.toSet());
        assertThat(keys).hasSize(NotificationType.values().length);
    }

    @Test
    void defaultChannelsCannotBeModifiedByCallers() {
        List<Channel> channels = NotificationType.PASSWORD_CHANGED.defaultChannels();
        assertThatThrownBy(() -> channels.add(Channel.IN_APP)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> channels.remove(Channel.EMAIL)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void securityAndTransactionalNotificationsAreMandatory() {
        assertThat(NotificationCategory.TRANSACTIONAL.isMandatory()).isTrue();
        assertThat(NotificationCategory.SECURITY.isMandatory()).isTrue();
        assertThat(NotificationCategory.SOCIAL.isMandatory()).isFalse();
        assertThat(NotificationCategory.MARKETING.isMandatory()).isFalse();
    }

    @Test
    void typesAreResolvedByConstantName() {
        // the constant name is the wire value of "eventType"
        assertThat(NotificationType.valueOf("PASSWORD_CHANGED")).isEqualTo(NotificationType.PASSWORD_CHANGED);
        assertThatThrownBy(() -> NotificationType.valueOf("password_changed")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NotificationType.valueOf("UNKNOWN")).isInstanceOf(IllegalArgumentException.class);
    }
}
