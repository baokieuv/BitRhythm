package com.bit_rhythm.user_service.lifecycle;

import com.bit_rhythm.core.common.CommonEnums;
import com.bit_rhythm.user_service.avatar.storage.StorageClient;
import com.bit_rhythm.user_service.block.BlockRepository;
import com.bit_rhythm.user_service.follow.FollowRepository;
import com.bit_rhythm.user_service.profile.ProfileRepository;
import com.bit_rhythm.user_service.profile.ProfileStatus;
import com.bit_rhythm.user_service.profile.UserProfile;
import com.bit_rhythm.user_service.settings.SettingsRepository;
import com.bit_rhythm.user_service.settings.UserSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountLifecycleServiceTest {

    @Mock ProcessedEventRepository processedEventRepository;
    @Mock ProfileRepository profileRepository;
    @Mock SettingsRepository settingsRepository;
    @Mock FollowRepository followRepository;
    @Mock BlockRepository blockRepository;
    @Mock StorageClient storageClient;
    AccountLifecycleService service;

    @BeforeEach
    void setUp() {
        service = new AccountLifecycleService(processedEventRepository, profileRepository, settingsRepository,
                followRepository, blockRepository, storageClient);
        when(profileRepository.saveAndFlush(any(UserProfile.class))).thenAnswer(i -> i.getArgument(0));
        when(profileRepository.save(any(UserProfile.class))).thenAnswer(i -> i.getArgument(0));
    }

    private static AuthEvent event(String type, long userId, String email, String username) {
        return new AuthEvent("evt-" + type + "-" + userId, type, userId, email, username, Instant.parse("2026-11-08T10:15:30Z"));
    }

    // ---------------------------------------------------------------- idempotency & routing

    @Nested
    class Routing {

        @ParameterizedTest
        @ValueSource(strings = {"USER_UPDATED", "PASSWORD_CHANGED", "user_registered", "", "SOMETHING_ELSE"})
        void unknownEventTypes_areIgnored_withoutAMarkerAndWithoutWork(String type) {
            service.handle(event(type, 1, "a@b.com", "ann"));

            verifyNoInteractions(processedEventRepository, profileRepository, settingsRepository, followRepository, blockRepository);
        }

        @Test
        void alreadyProcessedEvent_isSkipped() {
            AuthEvent e = event("USER_DELETED", 1, null, null);
            when(processedEventRepository.existsById(e.eventId())).thenReturn(true);

            service.handle(e);

            verify(processedEventRepository, never()).saveAndFlush(any());
            verifyNoInteractions(profileRepository, settingsRepository, followRepository, blockRepository, storageClient);
        }

        @Test
        void markerIsWrittenBeforeTheWork() {
            AuthEvent e = event("USER_DISABLED", 1, null, null);
            when(processedEventRepository.existsById(e.eventId())).thenReturn(false);
            when(profileRepository.findByUserIdAndIsDeleted(1L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(Optional.of(profile(1)));

            service.handle(e);

            InOrder order = inOrder(processedEventRepository, profileRepository);
            ArgumentCaptor<ProcessedEvent> c = ArgumentCaptor.forClass(ProcessedEvent.class);
            order.verify(processedEventRepository).saveAndFlush(c.capture());
            order.verify(profileRepository).findByUserIdAndIsDeleted(1L, CommonEnums.DeletedStatus.NOT_DELETED.getCode());
            assertThat(c.getValue().getEventId()).isEqualTo(e.eventId());
            assertThat(c.getValue().getProcessedAt()).isNotNull();
        }

        @Test
        void markerInsertFailure_stopsTheWork_soTheRetryStartsClean() {
            AuthEvent e = event("USER_DELETED", 1, null, null);
            when(processedEventRepository.saveAndFlush(any(ProcessedEvent.class)))
                    .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate event id"));

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.handle(e))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            verifyNoInteractions(followRepository, blockRepository, profileRepository);
        }

        @Test
        void routesEachHandledTypeToItsHandler() {
            when(profileRepository.existsByUserIdAndIsDeleted(anyLong(), anyInt())).thenReturn(true);
            when(settingsRepository.existsByUserId(anyLong())).thenReturn(true);
            when(profileRepository.findByUserIdAndIsDeleted(anyLong(), anyInt())).thenReturn(Optional.of(profile(1)));
            when(followRepository.findByFollowerId(anyLong())).thenReturn(List.of());
            when(followRepository.findByFolloweeId(anyLong())).thenReturn(List.of());

            service.handle(event("USER_REGISTERED", 1, "a@b.com", "ann"));
            verify(profileRepository).existsByUserIdAndIsDeleted(1L, CommonEnums.DeletedStatus.NOT_DELETED.getCode());

            service.handle(event("USER_DISABLED", 2, null, null));
            verify(profileRepository).findByUserIdAndIsDeleted(2L, CommonEnums.DeletedStatus.NOT_DELETED.getCode());

            service.handle(event("USER_DELETED", 3, null, null));
            verify(followRepository).deleteAllOf(3L);
        }
    }

    // ---------------------------------------------------------------- USER_REGISTERED

    @Nested
    class Registered {

        @Test
        void createsProfileAndDefaultSettings_displayNameIsTheUsername() {
            service.onUserRegistered(event("USER_REGISTERED", 42, "ann@example.com", "ann_lee"));

            ArgumentCaptor<UserProfile> pc = ArgumentCaptor.forClass(UserProfile.class);
            verify(profileRepository).saveAndFlush(pc.capture());
            assertThat(pc.getValue().getUserId()).isEqualTo(42L);
            assertThat(pc.getValue().getDisplayName()).isEqualTo("ann_lee");
            assertThat(pc.getValue().getEmail()).isEqualTo("ann@example.com");
            assertThat(pc.getValue().getStatus()).isEqualTo(ProfileStatus.ACTIVE);

            ArgumentCaptor<UserSettings> sc = ArgumentCaptor.forClass(UserSettings.class);
            verify(settingsRepository).save(sc.capture());
            assertThat(sc.getValue().getUserId()).isEqualTo(42L);
            assertThat(sc.getValue().getLocale()).isEqualTo("en");
        }

        @Test
        void usernameIsTrimmed() {
            service.onUserRegistered(event("USER_REGISTERED", 42, "ann@example.com", "  ann  "));
            assertThat(savedProfile().getDisplayName()).isEqualTo("ann");
        }

        @Test
        void blankUsername_fallsBackToTheEmailLocalPart() {
            service.onUserRegistered(event("USER_REGISTERED", 42, "ann.lee@example.com", "   "));
            assertThat(savedProfile().getDisplayName()).isEqualTo("ann.lee");
        }

        @Test
        void nullUsername_fallsBackToTheEmailLocalPart() {
            service.onUserRegistered(event("USER_REGISTERED", 42, "ann.lee@example.com", null));
            assertThat(savedProfile().getDisplayName()).isEqualTo("ann.lee");
        }

        @Test
        void noUsernameAndNoEmail_fallsBackToUserId() {
            service.onUserRegistered(event("USER_REGISTERED", 42, null, null));
            assertThat(savedProfile().getDisplayName()).isEqualTo("user42");
        }

        @Test
        void noUsernameAndBlankEmailLocalPart_fallsBackToUserId() {
            service.onUserRegistered(event("USER_REGISTERED", 42, "  @example.com", ""));
            assertThat(savedProfile().getDisplayName()).isEqualTo("user42");
        }

        @Test
        void emailWithoutAt_usedAsIs() {
            service.onUserRegistered(event("USER_REGISTERED", 42, "plain", null));
            assertThat(savedProfile().getDisplayName()).isEqualTo("plain");
        }

        @Test
        void longUsername_isTruncatedTo100() {
            service.onUserRegistered(event("USER_REGISTERED", 42, null, "n".repeat(300)));
            assertThat(savedProfile().getDisplayName()).hasSize(100);
        }

        @Test
        void profileAlreadyCreatedByTheFirstApiCall_isNotCreatedAgain_butMissingSettingsAre() {
            when(profileRepository.existsByUserIdAndIsDeleted(42L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(true);
            when(settingsRepository.existsByUserId(42L)).thenReturn(false);

            service.onUserRegistered(event("USER_REGISTERED", 42, "a@b.com", "ann"));

            verify(profileRepository, never()).saveAndFlush(any());
            verify(settingsRepository).save(any(UserSettings.class));
        }

        @Test
        void settingsAlreadyThere_notCreatedAgain() {
            when(profileRepository.existsByUserIdAndIsDeleted(42L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(false);
            when(settingsRepository.existsByUserId(42L)).thenReturn(true);

            service.onUserRegistered(event("USER_REGISTERED", 42, "a@b.com", "ann"));

            verify(profileRepository).saveAndFlush(any(UserProfile.class));
            verify(settingsRepository, never()).save(any());
        }

        @Test
        void everythingAlreadyThere_doesNothing() {
            when(profileRepository.existsByUserIdAndIsDeleted(42L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(true);
            when(settingsRepository.existsByUserId(42L)).thenReturn(true);

            service.onUserRegistered(event("USER_REGISTERED", 42, "a@b.com", "ann"));

            verify(profileRepository, never()).saveAndFlush(any());
            verify(settingsRepository, never()).save(any());
        }

        private UserProfile savedProfile() {
            ArgumentCaptor<UserProfile> pc = ArgumentCaptor.forClass(UserProfile.class);
            verify(profileRepository).saveAndFlush(pc.capture());
            return pc.getValue();
        }
    }

    // ---------------------------------------------------------------- USER_DISABLED

    @Nested
    class Disabled {

        @Test
        void activeProfile_becomesHidden_notErased() {
            UserProfile p = profile(1);
            p.setBio("keep me");
            when(profileRepository.findByUserIdAndIsDeleted(1L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(Optional.of(p));

            service.onUserDisabled(1L);

            assertThat(p.getStatus()).isEqualTo(ProfileStatus.HIDDEN);
            assertThat(p.getBio()).isEqualTo("keep me");
            verify(profileRepository).save(p);
            verifyNoInteractions(followRepository, blockRepository);
        }

        @Test
        void alreadyHidden_isLeftAlone() {
            UserProfile p = profile(1, ProfileStatus.HIDDEN);
            when(profileRepository.findByUserIdAndIsDeleted(1L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(Optional.of(p));

            service.onUserDisabled(1L);

            verify(profileRepository, never()).save(any());
        }

        @Test
        void deletedProfile_isNotBroughtBackToHidden() {
            UserProfile p = profile(1, ProfileStatus.DELETED);
            when(profileRepository.findByUserIdAndIsDeleted(1L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(Optional.of(p));

            service.onUserDisabled(1L);

            assertThat(p.getStatus()).isEqualTo(ProfileStatus.DELETED);
            verify(profileRepository, never()).save(any());
        }

        @Test
        void neverCreatedProfile_isIgnored() {
            when(profileRepository.findByUserIdAndIsDeleted(1L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(Optional.empty());
            assertThatCode(() -> service.onUserDisabled(1L)).doesNotThrowAnyException();
            verify(profileRepository, never()).save(any());
        }
    }

    // ---------------------------------------------------------------- USER_DELETED

    @Nested
    class Deleted {

        private UserProfile fullProfile(long id) {
            UserProfile p = profile(id, "Ann");
            p.setBio("bio");
            p.setCountry("VN");
            p.setAvatarKey("avatars/" + id + "/a.png");
            p.setVerified(true);
            p.setFollowerCount(7);
            p.setFollowingCount(8);
            when(profileRepository.findByUserIdAndIsDeleted(id, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(Optional.of(p));
            return p;
        }

        @Test
        void anonymizesTheProfile() {
            UserProfile p = fullProfile(10);

            service.onUserDeleted(10L);

            assertThat(p.getStatus()).isEqualTo(ProfileStatus.DELETED);
            assertThat(p.getDisplayName()).isEqualTo("Deleted user");
            assertThat(p.getBio()).isNull();
            assertThat(p.getCountry()).isNull();
            assertThat(p.getAvatarKey()).isNull();
            assertThat(p.isVerified()).isFalse();
            assertThat(p.getFollowerCount()).isZero();
            assertThat(p.getFollowingCount()).isZero();
            verify(profileRepository).save(p);
        }

        @Test
        void correctsTheCountersOfTheOtherUsers_beforeTheRowsAreDeleted() {
            fullProfile(10);
            when(followRepository.findByFollowerId(10L)).thenReturn(List.of(follow(1, 10, 20), follow(2, 10, 30)));   // 10 follows 20, 30
            when(followRepository.findByFolloweeId(10L)).thenReturn(List.of(follow(3, 40, 10), follow(4, 50, 10)));   // 40, 50 follow 10

            service.onUserDeleted(10L);

            InOrder order = inOrder(profileRepository, followRepository, blockRepository);
            order.verify(profileRepository).addFollowers(20L, -1);
            order.verify(profileRepository).addFollowers(30L, -1);
            order.verify(profileRepository).addFollowing(40L, -1);
            order.verify(profileRepository).addFollowing(50L, -1);
            order.verify(followRepository).deleteAllOf(10L);
            order.verify(blockRepository).deleteAllOf(10L);
        }

        @Test
        void mutualFollow_bothCountersOfTheOtherUserAreCorrected() {
            fullProfile(10);
            when(followRepository.findByFollowerId(10L)).thenReturn(List.of(follow(1, 10, 20)));
            when(followRepository.findByFolloweeId(10L)).thenReturn(List.of(follow(2, 20, 10)));

            service.onUserDeleted(10L);

            verify(profileRepository).addFollowers(20L, -1);
            verify(profileRepository).addFollowing(20L, -1);
        }

        @Test
        void userWithoutFollows_noCounterIsTouched() {
            fullProfile(10);
            when(followRepository.findByFollowerId(10L)).thenReturn(List.of());
            when(followRepository.findByFolloweeId(10L)).thenReturn(List.of());

            service.onUserDeleted(10L);

            verify(profileRepository, never()).addFollowers(anyLong(), anyLong());
            verify(profileRepository, never()).addFollowing(anyLong(), anyLong());
            verify(followRepository).deleteAllOf(10L);
        }

        @Test
        void deletesTheSettingsRow() {
            fullProfile(10);
            service.onUserDeleted(10L);
            verify(settingsRepository).deleteByUserId(10L);
        }

        @Test
        void profileNeverExisted_stillCleansFollowsBlocksAndSettings_noAvatarCall() {
            when(profileRepository.findByUserIdAndIsDeleted(10L, CommonEnums.DeletedStatus.NOT_DELETED.getCode())).thenReturn(Optional.empty());

            service.onUserDeleted(10L);

            verify(followRepository).deleteAllOf(10L);
            verify(blockRepository).deleteAllOf(10L);
            verify(settingsRepository).deleteByUserId(10L);
            verify(profileRepository, never()).save(any());
            verifyNoInteractions(storageClient);
        }

        @Test
        void avatarObjectIsDeleted_whenThereIsNoActiveTransaction() {
            fullProfile(10);
            service.onUserDeleted(10L);
            verify(storageClient).delete("avatars/10/a.png");
        }

        @Test
        void noAvatar_noStorageCall() {
            UserProfile p = fullProfile(10);
            p.setAvatarKey(null);
            service.onUserDeleted(10L);
            verifyNoInteractions(storageClient);
        }

        @Test
        void avatarDeletionFailure_doesNotFailTheEvent() {
            fullProfile(10);
            doThrow(new IllegalStateException("minio down")).when(storageClient).delete(anyString());

            assertThatCode(() -> service.onUserDeleted(10L)).doesNotThrowAnyException();
        }

        @Test
        void insideATransaction_theAvatarIsDeletedOnlyAfterCommit() {
            fullProfile(10);
            TransactionSynchronizationManager.initSynchronization();
            try {
                service.onUserDeleted(10L);

                verify(storageClient, never()).delete(anyString());          // not yet: the DB may still roll back
                List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
                assertThat(syncs).hasSize(1);

                syncs.forEach(TransactionSynchronization::afterCommit);

                verify(storageClient).delete("avatars/10/a.png");
            } finally {
                TransactionSynchronizationManager.clear();
            }
        }

        @Test
        void insideATransaction_rollbackMeansTheAvatarIsKept() {
            fullProfile(10);
            TransactionSynchronizationManager.initSynchronization();
            try {
                service.onUserDeleted(10L);
                // the transaction rolls back: afterCommit is never called
            } finally {
                TransactionSynchronizationManager.clear();
            }
            verify(storageClient, never()).delete(anyString());
        }
    }
}
