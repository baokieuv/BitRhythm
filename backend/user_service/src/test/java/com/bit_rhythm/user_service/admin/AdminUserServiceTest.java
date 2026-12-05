package com.bit_rhythm.user_service.admin;

import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.profile.ProfileRepository;
import com.bit_rhythm.user_service.profile.ProfileStatus;
import com.bit_rhythm.user_service.profile.UserProfile;
import com.bit_rhythm.user_service.profile.dto.ProfileResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdminUserServiceTest {

    @Mock ProfileRepository profileRepository;
    AdminUserService service;

    @BeforeEach
    void setUp() {
        service = new AdminUserService(properties(), profileRepository);
        when(profileRepository.save(any(UserProfile.class))).thenAnswer(i -> i.getArgument(0));
    }

    // ---------------------------------------------------------------- search

    @Test
    void search_mapsProfiles_withoutAvatarUrl() {
        UserProfile p = profile(1, "Ann");
        p.setAvatarKey("avatars/1/a.png");
        when(profileRepository.findByStatus(eq(ProfileStatus.HIDDEN), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(p)));

        Page<ProfileResponse> r = service.search(ProfileStatus.HIDDEN, 0, 20);

        assertThat(r.getContent()).hasSize(1);
        assertThat(r.getContent().getFirst().displayName()).isEqualTo("Ann");
        assertThat(r.getContent().getFirst().avatarUrl()).isNull();
    }

    @Test
    void search_nullStatus_isPassedThrough() {
        when(profileRepository.findByStatus(any(), any(Pageable.class))).thenReturn(Page.empty());
        service.search(null, 0, 20);
        verify(profileRepository).findByStatus(eq(null), any(Pageable.class));
    }

    @ParameterizedTest(name = "page={0}, size={1} -> page={2}, size={3}")
    @CsvSource({
            "0, 20, 0, 20",
            "3, 10, 3, 10",
            "-1, 20, 0, 20",        // negative page -> 0
            "-100, 20, 0, 20",
            "0, 0, 0, 1",           // size at least 1
            "0, -7, 0, 1",
            "0, 50, 0, 50",         // exactly the max
            "0, 51, 0, 50",         // over the max
            "0, 100000, 0, 50"
    })
    void search_pageAndSizeAreSanitized(int page, int size, int expectedPage, int expectedSize) {
        when(profileRepository.findByStatus(any(), any(Pageable.class))).thenReturn(Page.empty());

        service.search(ProfileStatus.ACTIVE, page, size);

        ArgumentCaptor<Pageable> c = ArgumentCaptor.forClass(Pageable.class);
        verify(profileRepository).findByStatus(eq(ProfileStatus.ACTIVE), c.capture());
        assertThat(c.getValue().getPageNumber()).isEqualTo(expectedPage);
        assertThat(c.getValue().getPageSize()).isEqualTo(expectedSize);
    }

    // ---------------------------------------------------------------- hide / unhide

    @Test
    void hide_setsStatusHidden_andSaves() {
        UserProfile p = profile(1);
        when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.of(p));

        service.hide(1L);

        assertThat(p.getStatus()).isEqualTo(ProfileStatus.HIDDEN);
        verify(profileRepository).save(p);
    }

    @Test
    void hide_unknownUser_notFound() {
        when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.empty());
        assertUserError(() -> service.hide(1L), UserErrorCode.PROFILE_NOT_FOUND);
        verify(profileRepository, never()).save(any());
    }

    @Test
    void hide_isIdempotent() {
        UserProfile p = profile(1, ProfileStatus.HIDDEN);
        when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.of(p));

        service.hide(1L);

        assertThat(p.getStatus()).isEqualTo(ProfileStatus.HIDDEN);
    }

    @Test
    void unhide_setsStatusActive_andSaves() {
        UserProfile p = profile(1, ProfileStatus.HIDDEN);
        when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.of(p));

        service.unhide(1L);

        assertThat(p.getStatus()).isEqualTo(ProfileStatus.ACTIVE);
        verify(profileRepository).save(p);
    }

    @Test
    void unhide_unknownUser_notFound() {
        when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.empty());
        assertUserError(() -> service.unhide(1L), UserErrorCode.PROFILE_NOT_FOUND);
    }

    /**
     * SUSPECTED ISSUE (my reading of the code): unhide() sets ACTIVE for ANY status, including DELETED. An admin who
     * "unhides" an anonymized account (account deleted in auth-service) brings the "Deleted user" profile back to ACTIVE
     * and visible. Expected: DELETED stays DELETED. This test FAILS on the current code.
     */
    @Test
    void suspected_unhideShouldNotResurrectADeletedAccount() {
        UserProfile p = profile(1, ProfileStatus.DELETED);
        when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.of(p));

        service.unhide(1L);

        assertThat(p.getStatus()).isEqualTo(ProfileStatus.DELETED);
    }

    /** Same idea for hide(): hiding a DELETED profile turns it into HIDDEN and, via unhide, into ACTIVE. */
    @Test
    void suspected_hideShouldNotChangeADeletedAccount() {
        UserProfile p = profile(1, ProfileStatus.DELETED);
        when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.of(p));

        service.hide(1L);

        assertThat(p.getStatus()).isEqualTo(ProfileStatus.DELETED);
    }
}
