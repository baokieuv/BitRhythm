package com.bit_rhythm.user_service.block;

import com.bit_rhythm.user_service.avatar.storage.StorageClient;
import com.bit_rhythm.user_service.common.CursorPage;
import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.event.UserEventPublisher;
import com.bit_rhythm.user_service.follow.FollowRepository;
import com.bit_rhythm.user_service.profile.ProfileRepository;
import com.bit_rhythm.user_service.profile.dto.UserSummary;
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

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BlockServiceTest {

    @Mock BlockRepository blockRepository;
    @Mock ProfileRepository profileRepository;
    @Mock FollowRepository followRepository;
    @Mock StorageClient storageClient;
    @Mock UserEventPublisher eventPublisher;

    PlatformTransactionManager txManager;
    BlockService service;

    @BeforeEach
    void setUp() {
        txManager = txManager();
        service = new BlockService(blockRepository, profileRepository, followRepository, txTemplate(txManager),
                storageClient, eventPublisher, properties());
        when(storageClient.publicUrl(any())).thenAnswer(i -> i.getArgument(0) == null ? null : "http://cdn/" + i.getArgument(0));
    }

    private void targetExists(long id) {
        when(profileRepository.findByUserIdAndIsDeleted(id, NOT_DELETED)).thenReturn(Optional.of(profile(id)));
    }

    // ---------------------------------------------------------------- block

    @Nested
    class Block_ {

        @Test
        void blockingYourself_isRejected_beforeAnyDatabaseAccess() {
            assertUserError(() -> service.block(3L, 3L), UserErrorCode.CANNOT_BLOCK_SELF);
            verifyNoInteractions(profileRepository, blockRepository, followRepository, eventPublisher);
        }

        @Test
        void targetDoesNotExist() {
            when(profileRepository.findByUserIdAndIsDeleted(2L, NOT_DELETED)).thenReturn(Optional.empty());

            assertUserError(() -> service.block(1L, 2L), UserErrorCode.PROFILE_NOT_FOUND);
            verify(blockRepository, never()).saveAndFlush(any());
            verifyNoInteractions(eventPublisher);
        }

        @Test
        void alreadyBlocked_isIdempotent_noInsertNoEvent() {
            targetExists(1);
            targetExists(2);
            when(blockRepository.existsByBlockerIdAndBlockedId(1L, 2L)).thenReturn(true);

            service.block(1L, 2L);

            verify(blockRepository, never()).saveAndFlush(any());
            verifyNoInteractions(followRepository, eventPublisher);
        }

        @Test
        void happyPath_noFollows_insertsBlock_andPublishesEvent() {
            targetExists(1);
            targetExists(2);
            when(followRepository.deletePair(anyLong(), anyLong())).thenReturn(0);

            service.block(1L, 2L);

            ArgumentCaptor<UserBlock> c = ArgumentCaptor.forClass(UserBlock.class);
            verify(blockRepository).saveAndFlush(c.capture());
            assertThat(c.getValue().getBlockerId()).isEqualTo(1L);
            assertThat(c.getValue().getBlockedId()).isEqualTo(2L);
            verify(eventPublisher).publishUserBlockedEvent(1L, 2L, true);
            verify(profileRepository, never()).addFollowing(anyLong(), anyLong());
            verify(profileRepository, never()).addFollowers(anyLong(), anyLong());
        }

        @Test
        void blockerFollowedTarget_followRemoved_andOnlyThoseCountersCorrected() {
            targetExists(1);
            targetExists(2);
            when(followRepository.deletePair(1L, 2L)).thenReturn(1);
            when(followRepository.deletePair(2L, 1L)).thenReturn(0);

            service.block(1L, 2L);

            verify(profileRepository).addFollowing(1L, -1);
            verify(profileRepository).addFollowers(2L, -1);
            verify(profileRepository, never()).addFollowing(eq(2L), anyLong());
            verify(profileRepository, never()).addFollowers(eq(1L), anyLong());
        }

        @Test
        void targetFollowedBlocker_reverseFollowRemoved_andCountersCorrected() {
            targetExists(1);
            targetExists(2);
            when(followRepository.deletePair(1L, 2L)).thenReturn(0);
            when(followRepository.deletePair(2L, 1L)).thenReturn(1);

            service.block(1L, 2L);

            verify(profileRepository).addFollowing(2L, -1);
            verify(profileRepository).addFollowers(1L, -1);
            verify(profileRepository, never()).addFollowing(eq(1L), anyLong());
            verify(profileRepository, never()).addFollowers(eq(2L), anyLong());
        }

        @Test
        void mutualFollow_bothDirectionsRemoved_fourCounterUpdates() {
            targetExists(1);
            targetExists(2);
            when(followRepository.deletePair(anyLong(), anyLong())).thenReturn(1);

            service.block(1L, 2L);

            verify(profileRepository).addFollowing(1L, -1);
            verify(profileRepository).addFollowers(2L, -1);
            verify(profileRepository).addFollowing(2L, -1);
            verify(profileRepository).addFollowers(1L, -1);
        }

        @Test
        void insertHappensBeforeFollowRemovalAndEvent() {
            targetExists(1);
            targetExists(2);
            when(followRepository.deletePair(anyLong(), anyLong())).thenReturn(1);

            service.block(1L, 2L);

            InOrder order = inOrder(blockRepository, followRepository, eventPublisher);
            order.verify(blockRepository).saveAndFlush(any(UserBlock.class));
            order.verify(followRepository).deletePair(1L, 2L);
            order.verify(followRepository).deletePair(2L, 1L);
            order.verify(eventPublisher).publishUserBlockedEvent(1L, 2L, true);
        }

        @Test
        void raceOnTheUniqueKey_isSwallowed_noFollowRemovalNoEvent() {
            targetExists(2);
            targetExists(1);
            when(blockRepository.saveAndFlush(any(UserBlock.class))).thenThrow(new DataIntegrityViolationException("uk_block"));

            service.block(1L, 2L);   // must not throw

            verifyNoInteractions(followRepository, eventPublisher);
            verify(txManager).rollback(any());
        }

        @Test
        void eventFailure_rollsBackAndPropagates() {
            targetExists(1);
            targetExists(2);
            org.mockito.Mockito.doThrow(new IllegalStateException("outbox down"))
                    .when(eventPublisher).publishUserBlockedEvent(anyLong(), anyLong(), anyBoolean());

            assertThatThrownBy(() -> service.block(1L, 2L)).isInstanceOf(IllegalStateException.class);
            verify(txManager).rollback(any());
        }

        @Test
        void blockingAHiddenUserIsAllowed() {
            when(profileRepository.findByUserIdAndIsDeleted(2L, NOT_DELETED))
                    .thenReturn(Optional.of(profile(2, com.bit_rhythm.user_service.profile.ProfileStatus.HIDDEN)));

            when(profileRepository.findByUserIdAndIsDeleted(1L, NOT_DELETED))
                    .thenReturn(Optional.of(profile(1, com.bit_rhythm.user_service.profile.ProfileStatus.HIDDEN)));

            service.block(1L, 2L);

            verify(blockRepository).saveAndFlush(any(UserBlock.class));
        }
    }

    // ---------------------------------------------------------------- unblock

    @Nested
    class Unblock {

        @Test
        void deletesThePair_andPublishesIsBlockedFalse() {
            when(blockRepository.deletePair(1L, 2L)).thenReturn(1);

            service.unblock(1L, 2L);

            verify(blockRepository).deletePair(1L, 2L);
            verify(eventPublisher).publishUserBlockedEvent(1L, 2L, false);
        }

        @Test
        void followsAreNotRestored() {
            when(blockRepository.deletePair(1L, 2L)).thenReturn(1);

            service.unblock(1L, 2L);

            verifyNoInteractions(followRepository);
            verify(profileRepository, never()).addFollowing(anyLong(), anyLong());
            verify(profileRepository, never()).addFollowers(anyLong(), anyLong());
        }

        /**
         * SUSPECTED ISSUE (my reading of the code, please confirm): unblock() publishes a USER_BLOCKED(isBlocked=false)
         * event even when there was no block, so a client can make the service emit events for any pair of ids.
         * Expected: no event when deletePair() returned 0. This test FAILS on the current code.
         */
        @Test
        void suspected_unblockWhenNotBlocked_shouldNotPublishAnEvent() {
            when(blockRepository.deletePair(1L, 2L)).thenReturn(0);

            service.unblock(1L, 2L);

            verify(eventPublisher, never()).publishUserBlockedEvent(anyLong(), anyLong(), anyBoolean());
        }
    }

    // ---------------------------------------------------------------- blocked list

    @Nested
    class BlockedList {

        @Test
        void empty() {
            when(blockRepository.findByBlockerIdAndIdLessThanOrderByIdDesc(eq(1L), eq(Long.MAX_VALUE), any())).thenReturn(List.of());
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            CursorPage<UserSummary> page = service.blocked(1L, null, 20);

            assertThat(page.items()).isEmpty();
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void mapsBlockedUsers_inRowOrder() {
            when(blockRepository.findByBlockerIdAndIdLessThanOrderByIdDesc(eq(1L), anyLong(), any()))
                    .thenReturn(List.of(block(20, 1, 5), block(10, 1, 4)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(4, "Dan"), profile(5, "Eve")));

            CursorPage<UserSummary> page = service.blocked(1L, null, 20);

            assertThat(page.items()).extracting(UserSummary::displayName).containsExactly("Eve", "Dan");
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void blockedUserWithoutProfile_isLeftOut() {
            when(blockRepository.findByBlockerIdAndIdLessThanOrderByIdDesc(eq(1L), anyLong(), any()))
                    .thenReturn(List.of(block(20, 1, 5), block(10, 1, 4)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(4)));

            assertThat(service.blocked(1L, null, 20).items()).extracting(UserSummary::userId).containsExactly(4L);
        }

        @Test
        void hasNext_cursorIsLastRowOfThePage() {
            when(blockRepository.findByBlockerIdAndIdLessThanOrderByIdDesc(eq(1L), eq(500L), any()))
                    .thenReturn(List.of(block(30, 1, 5), block(20, 1, 4), block(10, 1, 3)));
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of(profile(5), profile(4), profile(3)));

            CursorPage<UserSummary> page = service.blocked(1L, 500L, 2);

            assertThat(page.items()).hasSize(2);
            assertThat(page.nextCursor()).isEqualTo(20L);
        }

        @Test
        void sizeIsClamped_andOneExtraRowIsRequested() {
            when(blockRepository.findByBlockerIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), any())).thenReturn(List.of());
            when(profileRepository.findByUserIdIn(anyCollection())).thenReturn(List.of());

            service.blocked(1L, null, 100_000);
            service.blocked(1L, null, 0);

            ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
            verify(blockRepository, org.mockito.Mockito.times(2))
                    .findByBlockerIdAndIdLessThanOrderByIdDesc(anyLong(), anyLong(), p.capture());
            assertThat(p.getAllValues().get(0).getPageSize()).isEqualTo(MAX_PAGE_SIZE + 1);
            assertThat(p.getAllValues().get(1).getPageSize()).isEqualTo(2);
        }
    }

    // ---------------------------------------------------------------- lookups

    @Test
    void isBlockedEitherWay_delegates() {
        when(blockRepository.existsEitherWay(1L, 2L)).thenReturn(true);
        assertThat(service.isBlockedEitherWay(1L, 2L)).isTrue();
        assertThat(service.isBlockedEitherWay(1L, 3L)).isFalse();
    }

    @Test
    void blockedEitherWayAmong_nullViewer_orNullOrEmptyIds_returnsEmptyWithoutQuery() {
        assertThat(service.blockedEitherWayAmong(null, List.of(1L))).isEmpty();
        assertThat(service.blockedEitherWayAmong(1L, null)).isEmpty();
        assertThat(service.blockedEitherWayAmong(1L, List.of())).isEmpty();
        verifyNoInteractions(blockRepository);
    }

    @Test
    void blockedEitherWayAmong_unionOfBothDirections() {
        when(blockRepository.findBlockedIdsAmong(eq(1L), anyCollection())).thenReturn(List.of(2L, 3L));    // viewer blocked
        when(blockRepository.findBlockerIdsAmong(eq(1L), anyCollection())).thenReturn(List.of(3L, 4L));    // blocked the viewer

        Set<Long> hidden = service.blockedEitherWayAmong(1L, List.of(2L, 3L, 4L, 5L));

        assertThat(hidden).containsExactlyInAnyOrder(2L, 3L, 4L);
    }

    @Test
    void blockedEitherWayAmong_nobody() {
        when(blockRepository.findBlockedIdsAmong(eq(1L), anyCollection())).thenReturn(List.of());
        when(blockRepository.findBlockerIdsAmong(eq(1L), anyCollection())).thenReturn(List.of());

        assertThat(service.blockedEitherWayAmong(1L, List.of(2L, 3L))).isEmpty();
    }
}
