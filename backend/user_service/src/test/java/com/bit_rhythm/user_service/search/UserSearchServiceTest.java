package com.bit_rhythm.user_service.search;

import com.bit_rhythm.user_service.avatar.storage.StorageClient;
import com.bit_rhythm.user_service.block.BlockService;
import com.bit_rhythm.user_service.common.CursorPage;
import com.bit_rhythm.user_service.profile.ProfileRepository;
import com.bit_rhythm.user_service.profile.ProfileStatus;
import com.bit_rhythm.user_service.profile.UserProfile;
import com.bit_rhythm.user_service.profile.dto.UserSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Set;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserSearchServiceTest {

    static final long VIEWER = 1L;

    @Mock ProfileRepository profileRepository;
    @Mock BlockService blockService;
    @Mock StorageClient storageClient;
    UserSearchService service;

    @BeforeEach
    void setUp() {
        service = new UserSearchService(profileRepository, blockService, storageClient, properties());
        when(storageClient.publicUrl(any())).thenAnswer(i -> i.getArgument(0) == null ? null : "http://cdn/" + i.getArgument(0));
        when(blockService.blockedEitherWayAmong(anyLong(), anyCollection())).thenReturn(Set.of());
    }

    /** Stubs one round of the repository: the batch that is returned for a given starting cursor. */
    private void batch(String pattern, long afterId, int limit, UserProfile... profiles) {
        when(profileRepository.searchByNamePrefix(eq(pattern), eq(ProfileStatus.ACTIVE), eq(NOT_DELETED), eq(afterId),
                org.mockito.ArgumentMatchers.argThat((Pageable p) -> p != null && p.getPageSize() == limit)))
                .thenReturn(List.of(profiles));
    }

    // ---------------------------------------------------------------- query handling

    @Nested
    class QueryHandling {

        @ParameterizedTest
        @NullSource
        @ValueSource(strings = {"", " ", "a", " a ", "\t\n", "  x  "})
        void queryShorterThanTwoCharsAfterTrim_returnsEmpty_withoutReadingTheDatabase(String q) {
            CursorPage<UserSummary> page = service.search(VIEWER, q, null, 20);

            assertThat(page.items()).isEmpty();
            assertThat(page.nextCursor()).isNull();
            verifyNoInteractions(profileRepository, blockService);
        }

        @Test
        void twoCharacterQuery_isSearched() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());
            service.search(VIEWER, "ab", null, 20);
            verify(profileRepository).searchByNamePrefix(eq("ab"), any(), any(), anyLong(), any());
        }

        @Test
        void queryIsTrimmed() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());
            service.search(VIEWER, "   ann  ", null, 20);
            verify(profileRepository).searchByNamePrefix(eq("ann"), any(), any(), anyLong(), any());
        }

        @Test
        void queryLongerThan100_isCutTo100() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());
            service.search(VIEWER, "x".repeat(250), null, 20);
            verify(profileRepository).searchByNamePrefix(eq("x".repeat(100)), any(), any(), anyLong(), any());
        }

        @Test
        void likeWildcardsTypedByTheUser_areEscaped() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());
            service.search(VIEWER, "100%_sure!", null, 20);
            verify(profileRepository).searchByNamePrefix(eq("100!%!_sure!!"), any(), any(), anyLong(), any());
        }

        @Test
        void escapeLike_directly() {
            assertThat(UserSearchService.escapeLike("plain")).isEqualTo("plain");
            assertThat(UserSearchService.escapeLike("%")).isEqualTo("!%");
            assertThat(UserSearchService.escapeLike("_")).isEqualTo("!_");
            assertThat(UserSearchService.escapeLike("!")).isEqualTo("!!");
            assertThat(UserSearchService.escapeLike("a%b_c!d")).isEqualTo("a!%b!_c!!d");
            assertThat(UserSearchService.escapeLike("")).isEmpty();
        }

        @Test
        void onlyActiveAndNotDeletedProfilesAreSearched() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());
            service.search(VIEWER, "ann", null, 20);
            verify(profileRepository).searchByNamePrefix(eq("ann"), eq(ProfileStatus.ACTIVE), eq(NOT_DELETED), anyLong(), any());
        }

        @Test
        void sizeIsClamped_toBetweenOneAndTheMax() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());

            service.search(VIEWER, "ann", null, 10_000);
            service.search(VIEWER, "ann", null, 0);

            ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
            verify(profileRepository, times(2)).searchByNamePrefix(anyString(), any(), any(), anyLong(), p.capture());
            assertThat(p.getAllValues().get(0).getPageSize()).isEqualTo(MAX_PAGE_SIZE);
            assertThat(p.getAllValues().get(1).getPageSize()).isEqualTo(1);
        }

        @Test
        void firstPageStartsAtCursorZero_otherPagesAtTheGivenCursor() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());

            service.search(VIEWER, "ann", null, 20);
            service.search(VIEWER, "ann", 99L, 20);

            verify(profileRepository).searchByNamePrefix(anyString(), any(), any(), eq(0L), any());
            verify(profileRepository).searchByNamePrefix(anyString(), any(), any(), eq(99L), any());
        }
    }

    // ---------------------------------------------------------------- results

    @Nested
    class Results {

        @Test
        void noMatches_emptyPage_noNextCursor() {
            batch("zz", 0, 20);
            CursorPage<UserSummary> page = service.search(VIEWER, "zz", null, 20);
            assertThat(page.items()).isEmpty();
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void partialBatch_isTheLastPage_noNextCursor() {
            UserProfile ann = profile(10, "Ann");
            ann.setAvatarKey("avatars/10/a.png");
            ann.setVerified(true);
            batch("an", 0, 20, ann, profile(11, "Anna"), profile(12, "Anton"));

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 20);

            assertThat(page.items()).extracting(UserSummary::userId).containsExactly(10L, 11L, 12L);
            assertThat(page.items().getFirst().avatarUrl()).isEqualTo("http://cdn/avatars/10/a.png");
            assertThat(page.items().getFirst().verified()).isTrue();
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void theViewerIsNeverInTheirOwnResults() {
            batch("an", 0, 20, profile(VIEWER, "Ann"), profile(11, "Anna"));

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 20);

            assertThat(page.items()).extracting(UserSummary::userId).containsExactly(11L);
        }

        @Test
        void usersInABlockWithTheViewer_areFilteredOut_inEitherDirection() {
            batch("an", 0, 20, profile(10, "Ann"), profile(11, "Anna"), profile(12, "Anton"));
            when(blockService.blockedEitherWayAmong(eq(VIEWER), anyCollection())).thenReturn(Set.of(10L, 12L));

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 20);

            assertThat(page.items()).extracting(UserSummary::userId).containsExactly(11L);
        }

        @Test
        void blockLookupIsOneCallPerBatch_notPerUser() {
            batch("an", 0, 20, profile(10, "Ann"), profile(11, "Anna"), profile(12, "Anton"));

            service.search(VIEWER, "an", null, 20);

            verify(blockService, times(1)).blockedEitherWayAmong(eq(VIEWER), anyCollection());
        }

        @Test
        void fullPage_hasNextCursor_equalToTheLastExaminedId() {
            batch("an", 0, 2, profile(10, "Ann"), profile(11, "Anna"));   // a full batch: more may follow

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 2);

            assertThat(page.items()).hasSize(2);
            assertThat(page.nextCursor()).isEqualTo(11L);
        }

        @Test
        void followingTheCursor_returnsTheNextRows() {
            batch("an", 11, 2, profile(12, "Anton"));

            CursorPage<UserSummary> page = service.search(VIEWER, "an", 11L, 2);

            assertThat(page.items()).extracting(UserSummary::userId).containsExactly(12L);
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void filteredRowsAreRefilled_byReadingAgainFromTheLastExaminedRow() {
            // limit 2: round 1 -> [10 (viewer), 11 (blocked)] = nothing usable, round 2 -> [12, 13]
            batch("an", 0, 2, profile(VIEWER, "Ann"), profile(11, "Anna"));
            when(blockService.blockedEitherWayAmong(eq(VIEWER), eq(List.of(VIEWER, 11L)))).thenReturn(Set.of(11L));
            batch("an", 11, 2, profile(12, "Anton"), profile(13, "Andy"));

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 2);

            assertThat(page.items()).extracting(UserSummary::userId).containsExactly(12L, 13L);
            assertThat(page.nextCursor()).isEqualTo(13L);
        }

        @Test
        void pageFullInTheMiddleOfABatch_cursorStaysOnTheLastRowReallyExamined_soNoRowIsLost() {
            // limit 2. Round 1: [1 = viewer (skipped), 2 (kept)]. Round 2: [3 (kept -> page full), 4 (must NOT be consumed)]
            batch("an", 0, 2, profile(VIEWER, "Ann"), profile(2, "Anna"));
            batch("an", 2, 2, profile(3, "Anton"), profile(4, "Andy"));

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 2);

            assertThat(page.items()).extracting(UserSummary::userId).containsExactly(2L, 3L);
            assertThat(page.nextCursor()).isEqualTo(3L);   // 4 will be returned by the next request
        }

        @Test
        void stopsAfterThreeRounds_andHandsBackACursorSoTheClientCanContinue() {
            // limit 1, every row is filtered (all blocked): 3 rounds read, nothing found, more rows may exist
            batch("an", 0, 1, profile(10, "Ann"));
            batch("an", 10, 1, profile(11, "Anna"));
            batch("an", 11, 1, profile(12, "Anton"));
            when(blockService.blockedEitherWayAmong(eq(VIEWER), anyCollection())).thenReturn(Set.of(10L, 11L, 12L));

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 1);

            assertThat(page.items()).isEmpty();
            assertThat(page.nextCursor()).isEqualTo(12L);
            verify(profileRepository, times(3)).searchByNamePrefix(anyString(), any(), any(), anyLong(), any());
        }

        @Test
        void aRoundThatReturnsNothing_endsTheSearch_noCursor() {
            batch("an", 0, 2, profile(VIEWER, "Ann"), profile(11, "Anna"));
            when(blockService.blockedEitherWayAmong(eq(VIEWER), anyCollection())).thenReturn(Set.of(11L));
            batch("an", 11, 2);   // nothing left

            CursorPage<UserSummary> page = service.search(VIEWER, "an", null, 2);

            assertThat(page.items()).isEmpty();
            assertThat(page.nextCursor()).isNull();
            verify(profileRepository, times(2)).searchByNamePrefix(anyString(), any(), any(), anyLong(), any());
        }

        @Test
        void emptyFirstBatchWithAGivenCursor_noNextCursor() {
            batch("an", 500, 20);
            CursorPage<UserSummary> page = service.search(VIEWER, "an", 500L, 20);
            assertThat(page.items()).isEmpty();
            assertThat(page.nextCursor()).isNull();
        }

        @Test
        void accentedAndMixedCaseQueries_arePassedAsTyped_theDatabaseCollationDoesTheMatching() {
            when(profileRepository.searchByNamePrefix(anyString(), any(), any(), anyLong(), any())).thenReturn(List.of());
            service.search(VIEWER, "Nguyễn", null, 20);
            verify(profileRepository).searchByNamePrefix(eq("Nguyễn"), any(), any(), anyLong(), any());
        }
    }
}
