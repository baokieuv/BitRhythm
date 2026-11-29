package com.bit_rhythm.user_service.profile;

import com.bit_rhythm.user_service.avatar.storage.StorageClient;
import com.bit_rhythm.user_service.block.BlockService;
import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.follow.FollowService;
import com.bit_rhythm.user_service.profile.dto.ProfileResponse;
import com.bit_rhythm.user_service.profile.dto.PublicProfileResponse;
import com.bit_rhythm.user_service.profile.dto.UpdateProfileRequest;
import com.bit_rhythm.user_service.profile.dto.UserSummary;
import com.bit_rhythm.user_service.settings.ProfileVisibility;
import com.bit_rhythm.user_service.settings.SettingsRepository;
import com.bit_rhythm.user_service.settings.SettingsService;
import com.bit_rhythm.user_service.settings.UserSettings;
import com.bit_rhythm.user_service.settings.dto.SettingsResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProfileServiceTest {

    @Mock ProfileRepository profileRepository;
    @Mock StorageClient storageClient;
    @Mock FollowService followService;
    @Mock SettingsService settingsService;
    @Mock SettingsRepository settingsRepository;
    @Mock BlockService blockService;

    PlatformTransactionManager txManager;
    ProfileService service;

    @BeforeEach
    void setUp() {
        txManager = txManager();
        service = new ProfileService(profileRepository, storageClient, followService, settingsService,
                settingsRepository, txTemplate(txManager), blockService);

        when(storageClient.publicUrl(any())).thenAnswer(i -> i.getArgument(0) == null ? null : "http://cdn/" + i.getArgument(0));
        when(profileRepository.saveAndFlush(any(UserProfile.class))).thenAnswer(i -> i.getArgument(0));
        when(profileRepository.save(any(UserProfile.class))).thenAnswer(i -> i.getArgument(0));
        when(settingsRepository.saveAndFlush(any(UserSettings.class))).thenAnswer(i -> i.getArgument(0));
        when(settingsService.get(anyLong())).thenReturn(new SettingsResponse("en", ProfileVisibility.PUBLIC, true));
    }

    private void existing(UserProfile profile) {
        when(profileRepository.findByUserIdAndIsDeleted(profile.getUserId(), NOT_DELETED)).thenReturn(Optional.of(profile));
    }

    private void none(long userId) {
        when(profileRepository.findByUserIdAndIsDeleted(userId, NOT_DELETED)).thenReturn(Optional.empty());
    }

    // ---------------------------------------------------------------- getMine / getOrCreate

    @Nested
    class GetMine {

        @Test
        void existingProfile_returnedWithAvatarUrl_andNothingCreated() {
            UserProfile p = profile(42, "Ann");
            p.setAvatarKey("avatars/42/a.png");
            p.setBio("hello");
            p.setCountry("VN");
            p.setVerified(true);
            p.setFollowerCount(3);
            p.setFollowingCount(4);
            existing(p);

            ProfileResponse r = service.getMine(jwt(42, "ann@example.com"));

            assertThat(r.userId()).isEqualTo(42L);
            assertThat(r.displayName()).isEqualTo("Ann");
            assertThat(r.bio()).isEqualTo("hello");
            assertThat(r.country()).isEqualTo("VN");
            assertThat(r.avatarUrl()).isEqualTo("http://cdn/avatars/42/a.png");
            assertThat(r.verified()).isTrue();
            assertThat(r.followerCount()).isEqualTo(3);
            assertThat(r.followingCount()).isEqualTo(4);
            verify(profileRepository, never()).saveAndFlush(any());
            verify(settingsRepository, never()).saveAndFlush(any());
        }

        @Test
        void existingProfileWithoutAvatar_avatarUrlIsNull() {
            existing(profile(42));
            assertThat(service.getMine(jwt(42, "a@b.com")).avatarUrl()).isNull();
        }

        @Test
        void firstCall_createsProfileAndDefaultSettings_displayNameIsEmailLocalPart() {
            none(7);

            ProfileResponse r = service.getMine(jwt(7, "ann.lee@example.com"));

            ArgumentCaptor<UserProfile> pc = ArgumentCaptor.forClass(UserProfile.class);
            verify(profileRepository).saveAndFlush(pc.capture());
            assertThat(pc.getValue().getUserId()).isEqualTo(7L);
            assertThat(pc.getValue().getDisplayName()).isEqualTo("ann.lee");
            assertThat(pc.getValue().getEmail()).isEqualTo("ann.lee@example.com");

            ArgumentCaptor<UserSettings> sc = ArgumentCaptor.forClass(UserSettings.class);
            verify(settingsRepository).saveAndFlush(sc.capture());
            assertThat(sc.getValue().getUserId()).isEqualTo(7L);
            assertThat(sc.getValue().getLocale()).isEqualTo("en");
            assertThat(sc.getValue().getVisibility()).isEqualTo(ProfileVisibility.PUBLIC);
            assertThat(sc.getValue().isShowListeningActivity()).isTrue();

            assertThat(r.displayName()).isEqualTo("ann.lee");
            assertThat(r.followerCount()).isZero();
            assertThat(r.followingCount()).isZero();
        }

        @Test
        void firstCall_noEmailClaim_displayNameIsUserId() {
            none(7);
            assertThat(service.getMine(jwt(7, null)).displayName()).isEqualTo("user7");
        }

        @Test
        void firstCall_blankLocalPart_displayNameIsUserId() {
            none(7);
            assertThat(service.getMine(jwt(7, "   @example.com")).displayName()).isEqualTo("user7");
        }

        @Test
        void firstCall_emailWithoutAt_usesWholeValue() {
            none(7);
            assertThat(service.getMine(jwt(7, "plainname")).displayName()).isEqualTo("plainname");
        }

        @Test
        void firstCall_localPartLongerThan100_isTruncatedTo100() {
            none(7);
            String local = "a".repeat(150);
            assertThat(service.getMine(jwt(7, local + "@example.com")).displayName()).hasSize(100);
        }

        @Test
        void firstCall_localPartExactly100_isKept() {
            none(7);
            String local = "b".repeat(100);
            assertThat(service.getMine(jwt(7, local + "@example.com")).displayName()).isEqualTo(local);
        }

        @Test
        void twoFirstRequestsAtOnce_secondOneReadsTheRowCreatedByTheFirst() {
            UserProfile winner = profile(7, "winner");
            when(profileRepository.findByUserIdAndIsDeleted(7L, NOT_DELETED))
                    .thenReturn(Optional.empty(), Optional.of(winner));
            when(profileRepository.saveAndFlush(any(UserProfile.class)))
                    .thenThrow(new DataIntegrityViolationException("duplicate key"));

            ProfileResponse r = service.getMine(jwt(7, "x@y.com"));

            assertThat(r.displayName()).isEqualTo("winner");
            verify(txManager).rollback(any());          // no half-created profile
            verify(settingsRepository, never()).saveAndFlush(any());
        }

        @Test
        void integrityViolationButProfileStillMissing_originalExceptionIsRethrown() {
            none(7);
            DataIntegrityViolationException boom = new DataIntegrityViolationException("not a duplicate");
            when(profileRepository.saveAndFlush(any(UserProfile.class))).thenThrow(boom);

            assertThatThrownBy(() -> service.getMine(jwt(7, "x@y.com"))).isSameAs(boom);
        }

        @Test
        void settingsInsertFails_wholeTransactionIsRolledBack_andErrorPropagates() {
            none(7);
            when(settingsRepository.saveAndFlush(any(UserSettings.class))).thenThrow(new IllegalStateException("db down"));

            assertThatThrownBy(() -> service.getMine(jwt(7, "x@y.com")))
                    .isInstanceOf(IllegalStateException.class).hasMessage("db down");
            verify(txManager).rollback(any());
        }

        @Test
        void getOrCreate_returnsExistingEntity() {
            UserProfile p = profile(42);
            existing(p);
            assertThat(service.getOrCreate(jwt(42, "a@b.com"))).isSameAs(p);
        }
    }

    // ---------------------------------------------------------------- updateMine

    @Nested
    class UpdateMine {

        @Test
        void updatesAllThreeFields_andSaves() {
            UserProfile p = profile(42, "Old");
            existing(p);

            ProfileResponse r = service.updateMine(jwt(42, "a@b.com"), new UpdateProfileRequest("New", "my bio", "VN"));

            assertThat(r.displayName()).isEqualTo("New");
            assertThat(r.bio()).isEqualTo("my bio");
            assertThat(r.country()).isEqualTo("VN");
            verify(profileRepository).save(p);
        }

        @Test
        void nullBioAndCountry_clearThePreviousValues() {
            UserProfile p = profile(42, "Old");
            p.setBio("old bio");
            p.setCountry("US");
            existing(p);

            ProfileResponse r = service.updateMine(jwt(42, "a@b.com"), new UpdateProfileRequest("Old", null, null));

            assertThat(r.bio()).isNull();
            assertThat(r.country()).isNull();
        }

        @Test
        void doesNotTouchCountersStatusVerifiedOrAvatar() {
            UserProfile p = profile(42, "Old");
            p.setFollowerCount(10);
            p.setFollowingCount(20);
            p.setVerified(true);
            p.setAvatarKey("avatars/42/x.png");
            existing(p);

            ProfileResponse r = service.updateMine(jwt(42, "a@b.com"), new UpdateProfileRequest("New", null, null));

            assertThat(r.followerCount()).isEqualTo(10);
            assertThat(r.followingCount()).isEqualTo(20);
            assertThat(r.verified()).isTrue();
            assertThat(r.avatarUrl()).isEqualTo("http://cdn/avatars/42/x.png");
            assertThat(p.getStatus()).isEqualTo(ProfileStatus.ACTIVE);
        }

        @Test
        void profileMissing_isCreatedFirst_thenUpdated() {
            none(7);

            ProfileResponse r = service.updateMine(jwt(7, "a@b.com"), new UpdateProfileRequest("Fresh", "b", "VN"));

            assertThat(r.displayName()).isEqualTo("Fresh");
            verify(profileRepository).saveAndFlush(any(UserProfile.class));   // created
            verify(profileRepository).save(any(UserProfile.class));           // then updated
        }
    }

    // ---------------------------------------------------------------- getPublic

    @Nested
    class GetPublic {

        @Test
        void unknownProfile_notFound() {
            none(2);
            assertUserError(() -> service.getPublic(2L, 1L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void publicProfile_showsEverything_andFollowFlag() {
            UserProfile p = profile(2, "Bob");
            p.setBio("bio");
            p.setCountry("VN");
            p.setFollowerCount(5);
            p.setFollowingCount(6);
            p.setVerified(true);
            p.setAvatarKey("avatars/2/a.png");
            existing(p);
            when(followService.isFollowing(1L, 2L)).thenReturn(true);

            PublicProfileResponse r = service.getPublic(2L, 1L);

            assertThat(r.userId()).isEqualTo(2L);
            assertThat(r.displayName()).isEqualTo("Bob");
            assertThat(r.bio()).isEqualTo("bio");
            assertThat(r.country()).isEqualTo("VN");
            assertThat(r.avatarUrl()).isEqualTo("http://cdn/avatars/2/a.png");
            assertThat(r.verified()).isTrue();
            assertThat(r.followerCount()).isEqualTo(5L);
            assertThat(r.followingCount()).isEqualTo(6L);
            assertThat(r.following()).isTrue();
            assertThat(r.restricted()).isFalse();
        }

        @Test
        void viewerDoesNotFollow_followingIsFalse() {
            existing(profile(2));
            when(followService.isFollowing(1L, 2L)).thenReturn(false);
            assertThat(service.getPublic(2L, 1L).following()).isFalse();
        }

        @Test
        void privateProfile_viewedByOther_isRestricted() {
            UserProfile p = profile(2, "Bob");
            p.setBio("secret bio");
            p.setCountry("VN");
            p.setFollowerCount(5);
            p.setFollowingCount(6);
            p.setVerified(true);
            p.setAvatarKey("avatars/2/a.png");
            existing(p);
            when(settingsService.get(2L)).thenReturn(new SettingsResponse("en", ProfileVisibility.PRIVATE, true));
            when(followService.isFollowing(1L, 2L)).thenReturn(true);

            PublicProfileResponse r = service.getPublic(2L, 1L);

            assertThat(r.restricted()).isTrue();
            assertThat(r.displayName()).isEqualTo("Bob");
            assertThat(r.avatarUrl()).isEqualTo("http://cdn/avatars/2/a.png");
            assertThat(r.verified()).isTrue();
            assertThat(r.bio()).isNull();
            assertThat(r.country()).isNull();
            assertThat(r.followerCount()).isNull();
            assertThat(r.followingCount()).isNull();
            assertThat(r.following()).isTrue();          // the viewer still sees whether they follow
        }

        @Test
        void privateProfile_viewedByOwner_isFullyVisible_andSkipsBlockAndFollowChecks() {
            UserProfile p = profile(2, "Bob");
            p.setBio("my bio");
            existing(p);
            when(settingsService.get(2L)).thenReturn(new SettingsResponse("en", ProfileVisibility.PRIVATE, true));

            PublicProfileResponse r = service.getPublic(2L, 2L);

            assertThat(r.restricted()).isFalse();
            assertThat(r.bio()).isEqualTo("my bio");
            assertThat(r.following()).isFalse();
            verifyNoInteractions(blockService, followService);
        }

        @Test
        void hiddenProfile_looksLikeNotFound_forOthers() {
            existing(profile(2, ProfileStatus.HIDDEN));
            assertUserError(() -> service.getPublic(2L, 1L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void deletedProfile_looksLikeNotFound_forOthers() {
            existing(profile(2, ProfileStatus.DELETED));
            assertUserError(() -> service.getPublic(2L, 1L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void hiddenProfile_stillVisibleToItsOwner() {
            existing(profile(2, ProfileStatus.HIDDEN));
            assertThat(service.getPublic(2L, 2L).userId()).isEqualTo(2L);
        }

        @Test
        void blockedEitherWay_looksLikeNotFound() {
            existing(profile(2));
            when(blockService.isBlockedEitherWay(1L, 2L)).thenReturn(true);
            assertUserError(() -> service.getPublic(2L, 1L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void blockCheckHappensBeforeAnySettingsLookup() {
            existing(profile(2));
            when(blockService.isBlockedEitherWay(1L, 2L)).thenReturn(true);
            assertUserError(() -> service.getPublic(2L, 1L), UserErrorCode.PROFILE_NOT_FOUND);
            verifyNoInteractions(settingsService);
        }
    }

    // ---------------------------------------------------------------- summaries

    @Nested
    class Summaries {

        @Test
        void nullOrEmpty_returnsEmpty_withoutQuery() {
            assertThat(service.summaries(null)).isEmpty();
            assertThat(service.summaries(List.of())).isEmpty();
            verifyNoInteractions(profileRepository);
        }

        @Test
        void keepsTheOrderOfTheRequestedIds() {
            when(profileRepository.findByUserIdIn(anyCollection()))
                    .thenReturn(List.of(profile(1), profile(2), profile(3)));   // DB order differs

            List<UserSummary> r = service.summaries(List.of(3L, 1L, 2L));

            assertThat(r).extracting(UserSummary::userId).containsExactly(3L, 1L, 2L);
        }

        @Test
        void skipsUnknownHiddenAndDeletedUsers() {
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(
                    profile(1), profile(2, ProfileStatus.HIDDEN), profile(3, ProfileStatus.DELETED)));

            List<UserSummary> r = service.summaries(List.of(1L, 2L, 3L, 4L));

            assertThat(r).extracting(UserSummary::userId).containsExactly(1L);
        }

        @Test
        void ignoresNullIds_andDuplicates() {
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(1), profile(2)));

            List<Long> ids = new ArrayList<>(List.of(1L, 1L, 2L));
            ids.add(null);
            List<UserSummary> r = service.summaries(ids);

            assertThat(r).extracting(UserSummary::userId).containsExactly(1L, 2L);
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Collection<Long>> captor = ArgumentCaptor.forClass(Collection.class);
            verify(profileRepository).findByUserIdIn(captor.capture());
            assertThat(captor.getValue()).containsExactly(1L, 2L);
        }

        @Test
        void readsAtMost100Ids() {
            List<Long> ids = LongStream.rangeClosed(1, 150).boxed().toList();
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            service.summaries(ids);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<Collection<Long>> captor = ArgumentCaptor.forClass(Collection.class);
            verify(profileRepository).findByUserIdIn(captor.capture());
            assertThat(captor.getValue()).hasSize(100).contains(1L, 100L).doesNotContain(101L);
        }

        @Test
        void includesEmailAndAvatarUrl_andVerifiedFlag() {
            UserProfile p = profile(1, "Ann");
            p.setAvatarKey("avatars/1/a.png");
            p.setVerified(true);
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(p));

            UserSummary s = service.summaries(List.of(1L)).getFirst();

            assertThat(s.displayName()).isEqualTo("Ann");
            assertThat(s.email()).isEqualTo("Ann@example.com");
            assertThat(s.avatarUrl()).isEqualTo("http://cdn/avatars/1/a.png");
            assertThat(s.verified()).isTrue();
        }

        @Test
        void allIdsNull_returnsEmpty() {
            List<Long> ids = new ArrayList<>();
            ids.add(null);
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());
            assertThat(service.summaries(ids)).isEmpty();
        }
    }
}
