package com.bit_rhythm.user_service.follow;

import com.bit_rhythm.user_service.avatar.storage.StorageClient;
import com.bit_rhythm.user_service.block.BlockService;
import com.bit_rhythm.user_service.common.CursorPage;
import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.event.UserEventPublisher;
import com.bit_rhythm.user_service.follow.dto.FollowUserResponse;
import com.bit_rhythm.user_service.profile.ProfileRepository;
import com.bit_rhythm.user_service.profile.ProfileStatus;
import com.bit_rhythm.user_service.profile.UserProfile;
import com.bit_rhythm.user_service.settings.SettingsRepository;
import com.bit_rhythm.user_service.settings.UserSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FollowServiceTest {

    @Mock FollowRepository followRepository;
    @Mock BlockService blockService;
    @Mock ProfileRepository profileRepository;
    @Mock SettingsRepository settingsRepository;
    @Mock UserEventPublisher eventPublisher;
    @Mock StorageClient storageClient;

    PlatformTransactionManager txManager;
    FollowService service;

    @BeforeEach
    void setUp() {
        txManager = txManager();
        service = new FollowService(followRepository, blockService, profileRepository, settingsRepository,
                eventPublisher, storageClient, properties(), txTemplate(txManager));
        when(storageClient.publicUrl(any())).thenAnswer(i -> i.getArgument(0) == null ? null : "http://cdn/" + i.getArgument(0));
    }

    private void activeProfile(UserProfile p) {
        when(profileRepository.findByUserIdAndIsDeleted(p.getUserId(), NOT_DELETED)).thenReturn(Optional.of(p));
    }

    private void localeOfFollowee(long userId, String locale) {
        UserSettings s = new UserSettings(userId);
        s.setLocale(locale);
        when(settingsRepository.findByUserIdAndIsDeleted(userId, NOT_DELETED)).thenReturn(Optional.of(s));
    }

    // ---------------------------------------------------------------- follow

    @Nested
    class Follow_ {

        @Test
        void happyPath_insertsFollow_bumpsBothCounters_andWritesTheEventToTheOutbox() {
            UserProfile follower = profile(1, "Ann");
            activeProfile(follower);
            activeProfile(profile(2, "Bob"));
            localeOfFollowee(2, "vi");

            service.follow(1L, 2L);

            ArgumentCaptor<Follow> c =
                    ArgumentCaptor.forClass(Follow.class);
            InOrder order = inOrder(followRepository, profileRepository, eventPublisher);
            order.verify(followRepository).saveAndFlush(c.capture());
            order.verify(profileRepository).addFollowing(1L, 1);
            order.verify(profileRepository).addFollowers(2L, 1);
            order.verify(eventPublisher).publishNewFollower(follower, 2L, "vi");
            assertThat(c.getValue().getFollowerId()).isEqualTo(1L);
            assertThat(c.getValue().getFolloweeId()).isEqualTo(2L);
        }

        @Test
        void followeeHasNoSettingsRow_localeFallsBackToEn() {
            activeProfile(profile(1));
            activeProfile(profile(2));
            when(settingsRepository.findByUserIdAndIsDeleted(2L, NOT_DELETED)).thenReturn(Optional.empty());

            service.follow(1L, 2L);

            verify(eventPublisher).publishNewFollower(any(UserProfile.class), eq(2L), eq("en"));
        }

        @Test
        void followingYourself_isRejected_beforeAnyDatabaseAccess() {
            assertUserError(() -> service.follow(5L, 5L), UserErrorCode.CANNOT_FOLLOW_SELF);
            verifyNoInteractions(profileRepository, followRepository, blockService, eventPublisher);
        }

        @Test
        void followeeDoesNotExist() {
            activeProfile(profile(1));
            when(profileRepository.findByUserIdAndIsDeleted(2L, NOT_DELETED)).thenReturn(Optional.empty());

            assertUserError(() -> service.follow(1L, 2L), UserErrorCode.PROFILE_NOT_FOUND);
            verify(followRepository, never()).saveAndFlush(any());
        }

        @Test
        void followeeIsHidden_looksLikeNotFound() {
            activeProfile(profile(1));
            activeProfile(profile(2, ProfileStatus.HIDDEN));

            assertUserError(() -> service.follow(1L, 2L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void followeeIsDeleted_looksLikeNotFound() {
            activeProfile(profile(1));
            activeProfile(profile(2, ProfileStatus.DELETED));

            assertUserError(() -> service.follow(1L, 2L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void followerDoesNotExist() {
            activeProfile(profile(2));
            when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED)).thenReturn(Optional.empty());

            assertUserError(() -> service.follow(1L, 2L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void followerIsHidden_cannotFollow() {
            activeProfile(profile(1, ProfileStatus.HIDDEN));
            activeProfile(profile(2));

            assertUserError(() -> service.follow(1L, 2L), UserErrorCode.PROFILE_NOT_FOUND);
            verify(followRepository, never()).saveAndFlush(any());
        }

        @Test
        void blockedEitherWay_isForbidden_andNothingIsWritten() {
            activeProfile(profile(1));
            activeProfile(profile(2));
            when(blockService.isBlockedEitherWay(1L, 2L)).thenReturn(true);

            assertUserError(() -> service.follow(1L, 2L), UserErrorCode.USER_BLOCKED);
            verify(followRepository, never()).saveAndFlush(any());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        void alreadyFollowing_isIdempotent_noInsertNoCounterNoEvent() {
            activeProfile(profile(1));
            activeProfile(profile(2));
            when(followRepository.existsByFollowerIdAndFolloweeId(1L, 2L)).thenReturn(true);

            service.follow(1L, 2L);

            verify(followRepository, never()).saveAndFlush(any());
            verify(profileRepository, never()).addFollowing(anyLong(), anyLong());
            verify(profileRepository, never()).addFollowers(anyLong(), anyLong());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        void raceOnTheUniqueKey_isSwallowed_andCountersAreNotTouched() {
            activeProfile(profile(1));
            activeProfile(profile(2));
            when(followRepository.saveAndFlush(any(Follow.class)))
                    .thenThrow(new DataIntegrityViolationException("uk_follow"));

            service.follow(1L, 2L);   // must not throw

            verify(profileRepository, never()).addFollowing(anyLong(), anyLong());
            verify(profileRepository, never()).addFollowers(anyLong(), anyLong());
            verifyNoInteractions(eventPublisher);
            verify(txManager).rollback(any());
        }

        @Test
        void outboxFailure_rollsBackTheWholeTransaction_andIsNotSwallowed() {
            activeProfile(profile(1));
            activeProfile(profile(2));
            org.mockito.Mockito.doThrow(new IllegalStateException("outbox down"))
                    .when(eventPublisher).publishNewFollower(any(), anyLong(), anyString());

            assertThatThrownBy(() -> service.follow(1L, 2L))
                    .isInstanceOf(IllegalStateException.class).hasMessage("outbox down");
            verify(txManager).rollback(any());
        }

        @Test
        void followingTwoDifferentUsers_publishesOneEventEach() {
            UserProfile follower = profile(1);
            activeProfile(follower);
            activeProfile(profile(2));
            activeProfile(profile(3));

            service.follow(1L, 2L);
            service.follow(1L, 3L);

            verify(eventPublisher).publishNewFollower(follower, 2L, "en");
            verify(eventPublisher).publishNewFollower(follower, 3L, "en");
        }
    }

    // ---------------------------------------------------------------- unfollow

    @Nested
    class Unfollow {

        @Test
        void existingFollow_removed_andBothCountersDecremented() {
            when(followRepository.deletePair(1L, 2L)).thenReturn(1);

            service.unfollow(1L, 2L);

            verify(profileRepository).addFollowing(1L, -1);
            verify(profileRepository).addFollowers(2L, -1);
            verifyNoInteractions(eventPublisher);   // no notification on unfollow
        }

        @Test
        void notFollowing_isIdempotent_countersUntouched() {
            when(followRepository.deletePair(1L, 2L)).thenReturn(0);

            service.unfollow(1L, 2L);

            verify(profileRepository, never()).addFollowing(anyLong(), anyLong());
            verify(profileRepository, never()).addFollowers(anyLong(), anyLong());
        }

        @Test
        void unfollowYourself_justDeletesNothing() {
            when(followRepository.deletePair(5L, 5L)).thenReturn(0);
            service.unfollow(5L, 5L);
            verify(profileRepository, never()).addFollowers(anyLong(), anyLong());
        }
    }

    // ---------------------------------------------------------------- isFollowing

    @Test
    void isFollowing_delegatesToTheRepository() {
        when(followRepository.existsByFollowerIdAndFolloweeId(1L, 2L)).thenReturn(true);
        assertThat(service.isFollowing(1L, 2L)).isTrue();
        assertThat(service.isFollowing(2L, 1L)).isFalse();   // direction matters
    }

    // ---------------------------------------------------------------- followers

    @Nested
    class Followers {

        @Test
        void noFollowers_emptyPage_noNextCursor() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(eq(9L), eq(Long.MAX_VALUE), any()))
                    .thenReturn(List.of());
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            CursorPage<FollowUserResponse> page = service.followers(9L, null, 20);

            assertThat(page.items()).isEmpty();
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void singlePage_mapsRows_andHasNoNextCursor() {
            UserProfile ann = profile(1, "Ann");
            ann.setAvatarKey("avatars/1/a.png");
            ann.setVerified(true);
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(eq(9L), eq(Long.MAX_VALUE), any()))
                    .thenReturn(List.of(follow(30, 1, 9), follow(20, 2, 9)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(ann, profile(2, "Bob")));

            CursorPage<FollowUserResponse> page = service.followers(9L, null, 20);

            assertThat(page.items()).hasSize(2);
            FollowUserResponse first = page.items().getFirst();
            assertThat(first.userId()).isEqualTo(1L);
            assertThat(first.displayName()).isEqualTo("Ann");
            assertThat(first.avatarUrl()).isEqualTo("http://cdn/avatars/1/a.png");
            assertThat(first.verified()).isTrue();
            assertThat(first.followedAt()).isNotNull();
            assertThat(page.items().get(1).avatarUrl()).isNull();
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void exactlyLimitRows_noNextPage() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(eq(9L), anyLong(), any()))
                    .thenReturn(List.of(follow(3, 1, 9), follow(2, 2, 9)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(1), profile(2)));

            CursorPage<FollowUserResponse> page = service.followers(9L, null, 2);

            assertThat(page.items()).hasSize(2);
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void limitPlusOneRows_hasNext_cursorIsTheLastRowOfThePage_extraRowDropped() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(eq(9L), anyLong(), any()))
                    .thenReturn(List.of(follow(30, 1, 9), follow(20, 2, 9), follow(10, 3, 9)));   // 3 rows for limit 2
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(1), profile(2), profile(3)));

            CursorPage<FollowUserResponse> page = service.followers(9L, null, 2);

            assertThat(page.items()).extracting(FollowUserResponse::userId).containsExactly(1L, 2L);
            assertThat(page.nextCursor()).isEqualTo(20L);
        }

        @Test
        void askedPageSizeIsOneMoreThanTheLimit_andCursorIsPassedThrough() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(List.of());
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            service.followers(9L, 77L, 10);

            ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
            verify(followRepository).findByFolloweeIdAndIdLessThanOrderByIdDesc(eq(9L), eq(77L), pageable.capture());
            assertThat(pageable.getValue().getPageNumber()).isZero();
            assertThat(pageable.getValue().getPageSize()).isEqualTo(11);
        }

        @Test
        void sizeAboveTheMaxIsClamped() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(List.of());
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            service.followers(9L, null, 10_000);

            ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
            verify(followRepository).findByFolloweeIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), pageable.capture());
            assertThat(pageable.getValue().getPageSize()).isEqualTo(MAX_PAGE_SIZE + 1);
        }

        @Test
        void zeroOrNegativeSizeBecomesOne() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(List.of());
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            service.followers(9L, null, 0);
            service.followers(9L, null, -3);

            ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
            verify(followRepository, org.mockito.Mockito.times(2))
                    .findByFolloweeIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), pageable.capture());
            assertThat(pageable.getAllValues()).allSatisfy(p -> assertThat(p.getPageSize()).isEqualTo(2));
        }

        @Test
        void followersWhoseProfileIsHiddenDeletedOrMissing_areLeftOut_butTheCursorStillAdvances() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(eq(9L), anyLong(), any()))
                    .thenReturn(List.of(follow(40, 1, 9), follow(30, 2, 9), follow(20, 3, 9), follow(10, 4, 9)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(
                    profile(1), profile(2, ProfileStatus.HIDDEN), profile(3, ProfileStatus.DELETED)));   // 4 is missing

            CursorPage<FollowUserResponse> page = service.followers(9L, null, 3);

            assertThat(page.items()).extracting(FollowUserResponse::userId).containsExactly(1L);
            assertThat(page.nextCursor()).isEqualTo(20L);   // rows 40,30,20 were consumed
        }

        @Test
        void profilesAreLoadedInOneQuery_forTheRowsOfThePageOnly() {
            when(followRepository.findByFolloweeIdAndIdLessThanOrderByIdDesc(eq(9L), anyLong(), any()))
                    .thenReturn(List.of(follow(30, 1, 9), follow(20, 2, 9), follow(10, 3, 9)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            service.followers(9L, null, 2);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<java.util.Collection<Long>> ids = ArgumentCaptor.forClass(java.util.Collection.class);
            verify(profileRepository).findByUserIdIn(ids.capture());
            assertThat(ids.getValue()).containsExactly(1L, 2L);   // user 3 belongs to the next page
        }
    }

    // ---------------------------------------------------------------- following

    @Nested
    class Following {

        @Test
        void usesTheFolloweeIdOfEachRow() {
            when(followRepository.findByFollowerIdAndIdLessThanOrderByIdDesc(eq(9L), eq(Long.MAX_VALUE), any()))
                    .thenReturn(List.of(follow(20, 9, 1), follow(10, 9, 2)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(1, "Ann"), profile(2, "Bob")));

            CursorPage<FollowUserResponse> page = service.following(9L, null, 20);

            assertThat(page.items()).extracting(FollowUserResponse::displayName).containsExactly("Ann", "Bob");
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void hasNext_cursorIsTheLastRowOfThePage() {
            when(followRepository.findByFollowerIdAndIdLessThanOrderByIdDesc(eq(9L), anyLong(), any()))
                    .thenReturn(List.of(follow(20, 9, 1), follow(10, 9, 2), follow(5, 9, 3)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(1), profile(2), profile(3)));

            CursorPage<FollowUserResponse> page = service.following(9L, 100L, 2);

            assertThat(page.items()).hasSize(2);
            assertThat(page.nextCursor()).isEqualTo(10L);
        }

        @Test
        void inactiveProfilesAreSkipped() {
            when(followRepository.findByFollowerIdAndIdLessThanOrderByIdDesc(eq(9L), anyLong(), any()))
                    .thenReturn(List.of(follow(20, 9, 1), follow(10, 9, 2)));
            when(profileRepository.findByUserIdIn(anyCollection()))
                    .thenReturn(List.of(profile(1, ProfileStatus.HIDDEN), profile(2)));

            assertThat(service.following(9L, null, 20).items()).extracting(FollowUserResponse::userId).containsExactly(2L);
        }

        @Test
        void sizeIsClamped() {
            when(followRepository.findByFollowerIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(List.of());
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(new ArrayList<>());

            service.following(9L, null, 999);

            ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
            verify(followRepository).findByFollowerIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), pageable.capture());
            assertThat(pageable.getValue().getPageSize()).isEqualTo(MAX_PAGE_SIZE + 1);
        }
    }
}
