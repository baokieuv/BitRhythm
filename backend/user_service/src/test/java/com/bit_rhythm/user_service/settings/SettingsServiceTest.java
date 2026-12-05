package com.bit_rhythm.user_service.settings;

import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.settings.dto.SettingsRequest;
import com.bit_rhythm.user_service.settings.dto.SettingsResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;

import static com.bit_rhythm.user_service.support.TestFixtures.NOT_DELETED;
import static com.bit_rhythm.user_service.support.TestFixtures.assertUserError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SettingsServiceTest {

    @Mock SettingsRepository settingsRepository;
    SettingsService service;

    @BeforeEach
    void setUp() {
        service = new SettingsService(settingsRepository);
        when(settingsRepository.save(any(UserSettings.class))).thenAnswer(i -> i.getArgument(0));
    }

    private UserSettings settings(long userId, String locale, ProfileVisibility v, boolean listening) {
        UserSettings s = new UserSettings(userId);
        s.setLocale(locale);
        s.setVisibility(v);
        s.setShowListeningActivity(listening);
        return s;
    }

    @Test
    void get_existing_returnsStoredValues_andDoesNotWrite() {
        when(settingsRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED))
                .thenReturn(Optional.of(settings(1, "vi", ProfileVisibility.PRIVATE, false)));

        SettingsResponse r = service.get(1L);

        assertThat(r).isEqualTo(new SettingsResponse("vi", ProfileVisibility.PRIVATE, false));
        verify(settingsRepository, never()).save(any());
    }

    @Test
    void get_missing_createsDefaults_enPublicListeningOn() {
        when(settingsRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.empty());

        SettingsResponse r = service.get(1L);

        assertThat(r).isEqualTo(new SettingsResponse("en", ProfileVisibility.PUBLIC, true));
        ArgumentCaptor<UserSettings> c = ArgumentCaptor.forClass(UserSettings.class);
        verify(settingsRepository).save(c.capture());
        assertThat(c.getValue().getUserId()).isEqualTo(1L);
    }

    @Test
    void update_existing_overwritesAllThreeFields() {
        UserSettings s = settings(1, "en", ProfileVisibility.PUBLIC, true);
        when(settingsRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.of(s));

        SettingsResponse r = service.update(1L, new SettingsRequest("vi", ProfileVisibility.PRIVATE, false));

        assertThat(r).isEqualTo(new SettingsResponse("vi", ProfileVisibility.PRIVATE, false));
        verify(settingsRepository).save(s);
    }

    @Test
    void update_missing_isNotFound_andNothingIsCreated() {
        when(settingsRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.empty());

        assertUserError(() -> service.update(1L, new SettingsRequest("en", ProfileVisibility.PUBLIC, true)),
                UserErrorCode.PROFILE_NOT_FOUND);
        verify(settingsRepository, never()).save(any());
    }

    @Test
    void localeOf_existing() {
        when(settingsRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED))
                .thenReturn(Optional.of(settings(1, "vi", ProfileVisibility.PUBLIC, true)));
        assertThat(service.localeOf(1L)).isEqualTo("vi");
    }

    @Test
    void localeOf_missing_defaultsToEn_withoutCreatingARow() {
        when(settingsRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.empty());
        assertThat(service.localeOf(1L)).isEqualTo("en");
        verify(settingsRepository, never()).save(any());
    }

    @Test
    void newEntity_hasDefaults() {
        UserSettings s = new UserSettings(9L);
        assertThat(s.getLocale()).isEqualTo("en");
        assertThat(s.getVisibility()).isEqualTo(ProfileVisibility.PUBLIC);
        assertThat(s.isShowListeningActivity()).isTrue();
    }

    @Test
    void touch_setsUpdatedAt() {
        UserSettings s = new UserSettings(9L);
        s.touch();
        assertThat(s.getUpdatedAt()).isNotNull();
    }
}
