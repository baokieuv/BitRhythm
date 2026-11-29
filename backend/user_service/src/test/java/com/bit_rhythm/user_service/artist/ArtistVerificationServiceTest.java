package com.bit_rhythm.user_service.artist;

import com.bit_rhythm.user_service.artist.dto.request.ReviewRequest;
import com.bit_rhythm.user_service.artist.dto.response.VerificationResponse;
import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.common.exception.UserException;
import com.bit_rhythm.user_service.config.UserProperties;
import com.bit_rhythm.user_service.event.UserEventPublisher;
import com.bit_rhythm.user_service.profile.ProfileRepository;
import com.bit_rhythm.user_service.profile.UserProfile;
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
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ArtistVerificationServiceTest {

    static final long USER = 42L;
    static final long ADMIN = 900L;

    @Mock VerificationRepository verificationRepository;
    @Mock ProfileRepository profileRepository;
    @Mock UserEventPublisher eventPublisher;
    @Mock AuthClient authClient;
    @Mock UserProperties userProperties;

    PlatformTransactionManager txManager;
    ArtistVerificationService service;

    @BeforeEach
    void setUp() {
        txManager = txManager();
        service = new ArtistVerificationService(verificationRepository, profileRepository, eventPublisher, authClient,
                txTemplate(txManager), userProperties);
        when(verificationRepository.save(any(ArtistVerificationRequest.class))).thenAnswer(i -> {
            ArtistVerificationRequest r = i.getArgument(0);
            if (r.getId() == null) {
                r.setId(1L);
            }
            return r;
        });
    }

    private UserProfile profileExists() {
        UserProfile p = profile(USER, "Ann");
        when(profileRepository.existsByUserIdAndIsDeleted(USER, NOT_DELETED)).thenReturn(true);
        when(profileRepository.findByUserIdAndIsDeleted(USER, NOT_DELETED)).thenReturn(Optional.of(p));
        return p;
    }

    private ArtistVerificationRequest request(long id, VerificationStatus status) {
        ArtistVerificationRequest r = new ArtistVerificationRequest(USER, "I am an artist");
        r.setId(id);
        r.setStatus(status);
        when(verificationRepository.findById(id)).thenReturn(Optional.of(r));
        return r;
    }

    // ---------------------------------------------------------------- submit

    @Nested
    class Submit {

        @Test
        void happyPath_createsAPendingRequest() {
            profileExists();

            VerificationResponse r = service.submit(USER, "please verify me");

            ArgumentCaptor<ArtistVerificationRequest> c = ArgumentCaptor.forClass(ArtistVerificationRequest.class);
            verify(verificationRepository).save(c.capture());
            assertThat(c.getValue().getUserId()).isEqualTo(USER);
            assertThat(c.getValue().getMessage()).isEqualTo("please verify me");
            assertThat(c.getValue().getStatus()).isEqualTo(VerificationStatus.PENDING);
            assertThat(r.status()).isEqualTo(VerificationStatus.PENDING);
            assertThat(r.userId()).isEqualTo(USER);
            assertThat(r.reviewNote()).isNull();
            assertThat(r.reviewedAt()).isNull();
        }

        @Test
        void profileMissing() {
            when(profileRepository.existsByUserIdAndIsDeleted(USER, NOT_DELETED)).thenReturn(false);
            assertUserError(() -> service.submit(USER, "x"), UserErrorCode.PROFILE_NOT_FOUND);
            verify(verificationRepository, never()).save(any());
        }

        @Test
        void alreadyPending_conflict() {
            profileExists();
            when(verificationRepository.existsByUserIdAndStatus(USER, VerificationStatus.PENDING)).thenReturn(true);

            assertUserError(() -> service.submit(USER, "x"), UserErrorCode.VERIFICATION_ALREADY_PENDING);
            verify(verificationRepository, never()).save(any());
        }

        @Test
        void alreadyApproved_conflict() {
            profileExists();
            when(verificationRepository.existsByUserIdAndStatus(USER, VerificationStatus.APPROVED)).thenReturn(true);

            assertUserError(() -> service.submit(USER, "x"), UserErrorCode.ALREADY_VERIFIED);
        }

        @Test
        void pendingIsReportedBeforeApproved_whenBothExist() {
            profileExists();
            when(verificationRepository.existsByUserIdAndStatus(USER, VerificationStatus.PENDING)).thenReturn(true);
            when(verificationRepository.existsByUserIdAndStatus(USER, VerificationStatus.APPROVED)).thenReturn(true);

            assertUserError(() -> service.submit(USER, "x"), UserErrorCode.VERIFICATION_ALREADY_PENDING);
        }

        @Test
        void afterARejection_theUserCanApplyAgain() {
            profileExists();
            when(verificationRepository.existsByUserIdAndStatus(USER, VerificationStatus.PENDING)).thenReturn(false);
            when(verificationRepository.existsByUserIdAndStatus(USER, VerificationStatus.APPROVED)).thenReturn(false);

            assertThat(service.submit(USER, "second try").status()).isEqualTo(VerificationStatus.PENDING);
        }
    }

    // ---------------------------------------------------------------- mine

    @Nested
    class Mine {

        @Test
        void returnsTheLatestRequest() {
            profileExists();
            ArtistVerificationRequest latest = new ArtistVerificationRequest(USER, "m");
            latest.setId(7L);
            latest.setStatus(VerificationStatus.REJECTED);
            latest.setReviewNote("need more links");
            when(verificationRepository.findFirstByUserIdOrderByIdDesc(USER)).thenReturn(Optional.of(latest));

            VerificationResponse r = service.mine(USER);

            assertThat(r.id()).isEqualTo(7L);
            assertThat(r.status()).isEqualTo(VerificationStatus.REJECTED);
            assertThat(r.reviewNote()).isEqualTo("need more links");
        }

        @Test
        void neverApplied_notFound() {
            profileExists();
            when(verificationRepository.findFirstByUserIdOrderByIdDesc(USER)).thenReturn(Optional.empty());
            assertUserError(() -> service.mine(USER), UserErrorCode.VERIFICATION_NOT_FOUND);
        }

        @Test
        void profileMissing() {
            when(profileRepository.existsByUserIdAndIsDeleted(USER, NOT_DELETED)).thenReturn(false);
            assertUserError(() -> service.mine(USER), UserErrorCode.PROFILE_NOT_FOUND);
            verifyNoInteractions(verificationRepository);
        }
    }

    // ---------------------------------------------------------------- pending

    @Nested
    class Pending {

        @Test
        void listsPendingRequests_oldestFirst_withTheRequestedSize() {
            ArtistVerificationRequest a = new ArtistVerificationRequest(1L, "a");
            a.setId(1L);
            ArtistVerificationRequest b = new ArtistVerificationRequest(2L, "b");
            b.setId(2L);
            when(verificationRepository.findByStatusOrderByIdAsc(eq(VerificationStatus.PENDING), any(Pageable.class)))
                    .thenReturn(List.of(a, b));

            List<VerificationResponse> r = service.pending(20);

            assertThat(r).extracting(VerificationResponse::id).containsExactly(1L, 2L);
            ArgumentCaptor<Pageable> p = ArgumentCaptor.forClass(Pageable.class);
            verify(verificationRepository).findByStatusOrderByIdAsc(eq(VerificationStatus.PENDING), p.capture());
            assertThat(p.getValue().getPageSize()).isEqualTo(20);
        }

        @Test
        void nothingPending_emptyList() {
            when(verificationRepository.findByStatusOrderByIdAsc(any(), any(Pageable.class))).thenReturn(List.of());
            assertThat(service.pending(20)).isEmpty();
        }

        /**
         * SUSPECTED ISSUE: pending(size) does not sanitise size (the other lists clamp to 1..max-page-size).
         * Pageable.ofSize(0) throws IllegalArgumentException, i.e. HTTP 500 for GET ...?size=0, and size=1000000 is passed
         * to the database as is. This test FAILS on the current code.
         */
        @Test
        void suspected_nonPositiveSizeShouldNotCrash() {
            when(verificationRepository.findByStatusOrderByIdAsc(any(), any(Pageable.class))).thenReturn(List.of());

            assertThatCode(() -> service.pending(0)).doesNotThrowAnyException();
            assertThatCode(() -> service.pending(-5)).doesNotThrowAnyException();
        }
    }

    // ---------------------------------------------------------------- approve

    @Nested
    class Approve {

        @Test
        void happyPath_marksApproved_verifiesTheProfile_grantsTheArtistRole_andPublishesTheResult() {
            UserProfile p = profileExists();
            ArtistVerificationRequest r = request(5, VerificationStatus.PENDING);

            VerificationResponse resp = service.approve(5L, ADMIN, new ReviewRequest("looks legit"));

            assertThat(r.getStatus()).isEqualTo(VerificationStatus.APPROVED);
            assertThat(r.getReviewedBy()).isEqualTo(ADMIN);
            assertThat(r.getReviewedAt()).isNotNull().isBeforeOrEqualTo(Instant.now());
            assertThat(r.getReviewNote()).isEqualTo("looks legit");
            assertThat(p.isVerified()).isTrue();
            assertThat(resp.status()).isEqualTo(VerificationStatus.APPROVED);

            InOrder order = inOrder(verificationRepository, profileRepository, authClient, eventPublisher);
            order.verify(verificationRepository).save(r);
            order.verify(profileRepository).save(p);
            order.verify(authClient).grantRoles(USER, List.of("ARTIST"));
            order.verify(eventPublisher).publishArtistVerificationResult(p, "APPROVED", "looks legit");
        }

        @Test
        void requestNotFound() {
            when(verificationRepository.findById(5L)).thenReturn(Optional.empty());
            assertUserError(() -> service.approve(5L, ADMIN, new ReviewRequest(null)), UserErrorCode.VERIFICATION_NOT_FOUND);
            verifyNoInteractions(authClient, eventPublisher);
        }

        @Test
        void alreadyApproved_isIdempotent_noSecondRoleGrantNoSecondEvent() {
            ArtistVerificationRequest r = request(5, VerificationStatus.APPROVED);
            r.setReviewNote("first time");

            VerificationResponse resp = service.approve(5L, ADMIN, new ReviewRequest("again"));

            assertThat(resp.status()).isEqualTo(VerificationStatus.APPROVED);
            assertThat(resp.reviewNote()).isEqualTo("first time");
            verifyNoInteractions(authClient, eventPublisher);
            verify(verificationRepository, never()).save(any());
        }

        @Test
        void rejectedRequest_cannotBeApproved() {
            request(5, VerificationStatus.REJECTED);
            assertUserError(() -> service.approve(5L, ADMIN, new ReviewRequest(null)), UserErrorCode.VERIFICATION_NOT_PENDING);
            verifyNoInteractions(authClient, eventPublisher);
        }

        @Test
        void profileMissing_rollsBack_noRoleGranted_noEvent() {
            request(5, VerificationStatus.PENDING);
            when(profileRepository.findByUserIdAndIsDeleted(USER, NOT_DELETED)).thenReturn(Optional.empty());

            assertUserError(() -> service.approve(5L, ADMIN, new ReviewRequest(null)), UserErrorCode.PROFILE_NOT_FOUND);
            verify(txManager).rollback(any());
            verifyNoInteractions(authClient, eventPublisher);
        }

        @Test
        void authServiceDown_rollsBack_andNoEventIsPublished() {
            profileExists();
            request(5, VerificationStatus.PENDING);
            doThrow(new UserException(UserErrorCode.AUTH_SERVICE_UNAVAILABLE)).when(authClient).grantRoles(anyLong(), any());

            assertUserError(() -> service.approve(5L, ADMIN, new ReviewRequest(null)), UserErrorCode.AUTH_SERVICE_UNAVAILABLE);
            verify(txManager).rollback(any());
            verify(eventPublisher, never()).publishArtistVerificationResult(any(), anyString(), any());
        }

        @Test
        void authServiceUnknownUser_surfacesAsProfileNotFound() {
            profileExists();
            request(5, VerificationStatus.PENDING);
            doThrow(new UserException(UserErrorCode.PROFILE_NOT_FOUND)).when(authClient).grantRoles(anyLong(), any());

            assertUserError(() -> service.approve(5L, ADMIN, new ReviewRequest(null)), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void nullNoteInsideTheRequest_isStoredAsNull() {
            UserProfile p = profileExists();
            ArtistVerificationRequest r = request(5, VerificationStatus.PENDING);

            service.approve(5L, ADMIN, new ReviewRequest(null));

            assertThat(r.getReviewNote()).isNull();
            verify(eventPublisher).publishArtistVerificationResult(p, "APPROVED", null);
        }

        /**
         * BUG: AdminVerificationController declares @RequestBody(required = false), so the service can receive request == null
         * (admin posts without a body) and request.note() throws NullPointerException -> HTTP 500.
         * Either make the body required or treat null as "no note". This test FAILS on the current code.
         */
        @Test
        void bug_approveWithoutABody_shouldNotThrowNullPointer() {
            profileExists();
            request(5, VerificationStatus.PENDING);

            assertThatCode(() -> service.approve(5L, ADMIN, null)).doesNotThrowAnyException();
        }
    }

    // ---------------------------------------------------------------- reject

    @Nested
    class Reject {

        @Test
        void happyPath_marksRejected_publishesTheResult_andDoesNotGrantAnything() {
            UserProfile p = profileExists();
            ArtistVerificationRequest r = request(5, VerificationStatus.PENDING);

            VerificationResponse resp = service.reject(5L, ADMIN, new ReviewRequest("not enough proof"));

            assertThat(r.getStatus()).isEqualTo(VerificationStatus.REJECTED);
            assertThat(r.getReviewedBy()).isEqualTo(ADMIN);
            assertThat(r.getReviewedAt()).isNotNull();
            assertThat(r.getReviewNote()).isEqualTo("not enough proof");
            assertThat(p.isVerified()).isFalse();
            assertThat(resp.status()).isEqualTo(VerificationStatus.REJECTED);
            verify(verificationRepository).save(r);
            verify(eventPublisher).publishArtistVerificationResult(p, "REJECTED", "not enough proof");
            verifyNoInteractions(authClient);
        }

        @Test
        void requestNotFound() {
            when(verificationRepository.findById(5L)).thenReturn(Optional.empty());
            assertUserError(() -> service.reject(5L, ADMIN, new ReviewRequest(null)), UserErrorCode.VERIFICATION_NOT_FOUND);
        }

        @Test
        void profileMissing() {
            request(5, VerificationStatus.PENDING);
            when(profileRepository.findByUserIdAndIsDeleted(USER, NOT_DELETED)).thenReturn(Optional.empty());

            assertUserError(() -> service.reject(5L, ADMIN, new ReviewRequest(null)), UserErrorCode.PROFILE_NOT_FOUND);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        void eventFailure_rollsBackTheTransaction() {
            profileExists();
            request(5, VerificationStatus.PENDING);
            doThrow(new IllegalStateException("outbox down")).when(eventPublisher)
                    .publishArtistVerificationResult(any(), anyString(), any());

            assertThatThrownBy(() -> service.reject(5L, ADMIN, new ReviewRequest(null))).isInstanceOf(IllegalStateException.class);
            verify(txManager).rollback(any());
        }

        /**
         * BUG: reject() has no status check (approve() has one). An already APPROVED request can be flipped to REJECTED:
         * the user gets a "rejected" notification but keeps verified=true and the ARTIST role. An already REJECTED request
         * can be rejected again and notifies again. Expected: VERIFICATION_NOT_PENDING (like approve). FAILS on current code.
         */
        @Test
        void bug_rejectingAnApprovedRequest_shouldBeRefused() {
            profileExists();
            request(5, VerificationStatus.APPROVED);

            assertUserError(() -> service.reject(5L, ADMIN, new ReviewRequest("oops")), UserErrorCode.VERIFICATION_NOT_PENDING);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        void bug_rejectingAnAlreadyRejectedRequest_shouldBeRefused() {
            profileExists();
            request(5, VerificationStatus.REJECTED);

            assertUserError(() -> service.reject(5L, ADMIN, new ReviewRequest("again")), UserErrorCode.VERIFICATION_NOT_PENDING);
        }

        /** Same null-body problem as approve (see there). FAILS on current code. */
        @Test
        void bug_rejectWithoutABody_shouldNotThrowNullPointer() {
            profileExists();
            request(5, VerificationStatus.PENDING);

            assertThatCode(() -> service.reject(5L, ADMIN, null)).doesNotThrowAnyException();
        }
    }
}
