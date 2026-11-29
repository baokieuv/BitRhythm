package com.bit_rhythm.user_service.avatar;

import com.bit_rhythm.user_service.avatar.dto.ConfirmAvatarRequest;
import com.bit_rhythm.user_service.avatar.dto.UploadUrlRequest;
import com.bit_rhythm.user_service.avatar.dto.UploadUrlResponse;
import com.bit_rhythm.user_service.avatar.storage.StorageClient;
import com.bit_rhythm.user_service.avatar.storage.StoredObject;
import com.bit_rhythm.user_service.common.exception.UserErrorCode;
import com.bit_rhythm.user_service.profile.ProfileRepository;
import com.bit_rhythm.user_service.profile.UserProfile;
import com.bit_rhythm.user_service.profile.dto.ProfileResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static com.bit_rhythm.user_service.support.TestFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
class AvatarServiceTest {

    @Mock StorageClient storageClient;
    @Mock ProfileRepository profileRepository;
    AvatarService service;

    @BeforeEach
    void setUp() {
        service = new AvatarService(storageClient, profileRepository, properties());
        when(storageClient.publicUrl(any())).thenAnswer(i -> i.getArgument(0) == null ? null : "http://cdn/" + i.getArgument(0));
        when(profileRepository.save(any(UserProfile.class))).thenAnswer(i -> i.getArgument(0));
        when(storageClient.presignUpload(anyString(), anyString(), any(Duration.class))).thenReturn("http://minio/put-here");
    }

    private UserProfile withProfile(long userId, String avatarKey) {
        UserProfile p = profile(userId);
        p.setAvatarKey(avatarKey);
        when(profileRepository.findByUserIdAndIsDeleted(userId, NOT_DELETED)).thenReturn(Optional.of(p));
        when(profileRepository.existsByUserIdAndIsDeleted(userId, NOT_DELETED)).thenReturn(true);
        return p;
    }

    // ---------------------------------------------------------------- createUploadUrl

    @Nested
    class CreateUploadUrl {

        @ParameterizedTest(name = "{0} -> .{1}")
        @CsvSource({"image/jpeg,jpg", "image/png,png", "image/webp,webp", "image/gif,gif"})
        void allowedTypes_getAKeyWithTheRightExtension(String type, String ext) {
            withProfile(42, null);

            UploadUrlResponse r = service.createUploadUrl(42L, new UploadUrlRequest(type, 1000));

            assertThat(r.key()).matches("^avatars/42/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\." + ext + "$");
            assertThat(r.uploadUrl()).isEqualTo("http://minio/put-here");
            verify(storageClient).presignUpload(eq(r.key()), eq(type), eq(Duration.ofMinutes(5)));
        }

        @Test
        void expiresAtIsNowPlusTtl() {
            withProfile(42, null);
            Instant before = Instant.now();

            UploadUrlResponse r = service.createUploadUrl(42L, new UploadUrlRequest("image/png", 10));

            assertThat(r.expiresAt()).isBetween(before.plus(Duration.ofMinutes(5)), Instant.now().plus(Duration.ofMinutes(5)));
        }

        @Test
        void twoCallsProduceTwoDifferentKeys() {
            withProfile(42, null);
            String k1 = service.createUploadUrl(42L, new UploadUrlRequest("image/png", 10)).key();
            String k2 = service.createUploadUrl(42L, new UploadUrlRequest("image/png", 10)).key();
            assertThat(k1).isNotEqualTo(k2);
            assertThat(UUID.fromString(k1.substring(k1.lastIndexOf('/') + 1, k1.lastIndexOf('.')))).isNotNull();
        }

        @Test
        void nothingIsSavedInTheDatabase() {
            withProfile(42, null);
            service.createUploadUrl(42L, new UploadUrlRequest("image/png", 10));
            verify(profileRepository, never()).save(any());
        }

        @Test
        void profileMissing_notFound_andNothingPresigned() {
            when(profileRepository.existsByUserIdAndIsDeleted(42L, NOT_DELETED)).thenReturn(false);

            assertUserError(() -> service.createUploadUrl(42L, new UploadUrlRequest("image/png", 10)),
                    UserErrorCode.PROFILE_NOT_FOUND);
            verifyNoInteractions(storageClient);
        }

        @ParameterizedTest
        @ValueSource(strings = {"image/svg+xml", "application/pdf", "text/html", "image/bmp", "IMAGE/PNG", "image/png; charset=utf-8", "", " "})
        void notAllowedTypes_areRejected(String type) {
            withProfile(42, null);
            assertUserError(() -> service.createUploadUrl(42L, new UploadUrlRequest(type, 10)),
                    UserErrorCode.AVATAR_TYPE_NOT_ALLOWED);
            verify(storageClient, never()).presignUpload(anyString(), anyString(), any());
        }

        @Test
        void nullType_isRejected() {
            withProfile(42, null);
            assertUserError(() -> service.createUploadUrl(42L, new UploadUrlRequest(null, 10)),
                    UserErrorCode.AVATAR_TYPE_NOT_ALLOWED);
        }

        @Test
        void sizeExactlyAtTheLimit_isAccepted() {
            withProfile(42, null);
            UploadUrlResponse r = service.createUploadUrl(42L, new UploadUrlRequest("image/png", MAX_AVATAR_BYTES));
            assertThat(r.key()).startsWith("avatars/42/");
        }

        @Test
        void sizeOneByteOverTheLimit_isTooLarge() {
            withProfile(42, null);
            assertUserError(() -> service.createUploadUrl(42L, new UploadUrlRequest("image/png", MAX_AVATAR_BYTES + 1)),
                    UserErrorCode.AVATAR_TOO_LARGE);
            verify(storageClient, never()).presignUpload(anyString(), anyString(), any());
        }

        @Test
        void typeIsCheckedBeforeSize() {
            withProfile(42, null);
            assertUserError(() -> service.createUploadUrl(42L, new UploadUrlRequest("application/pdf", Long.MAX_VALUE)),
                    UserErrorCode.AVATAR_TYPE_NOT_ALLOWED);
        }

        @Test
        void presignFailure_propagates() {
            withProfile(42, null);
            when(storageClient.presignUpload(anyString(), anyString(), any())).thenThrow(new IllegalStateException("minio"));
            assertThatThrownBy(() -> service.createUploadUrl(42L, new UploadUrlRequest("image/png", 10)))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    // ---------------------------------------------------------------- confirm

    @Nested
    class Confirm {

        private static final String NEW_KEY = "avatars/42/new.png";

        private void stored(String key, long size, String type) {
            when(storageClient.stat(key)).thenReturn(Optional.of(new StoredObject(size, type)));
        }

        @Test
        void happyPath_setsKey_saves_andReturnsTheNewUrl() {
            UserProfile p = withProfile(42, null);
            stored(NEW_KEY, 1000, "image/png");

            ProfileResponse r = service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY));

            assertThat(p.getAvatarKey()).isEqualTo(NEW_KEY);
            assertThat(r.avatarUrl()).isEqualTo("http://cdn/" + NEW_KEY);
            verify(profileRepository).save(p);
            verify(storageClient, never()).delete(anyString());   // no previous avatar
        }

        @Test
        void replacingAnAvatar_deletesThePreviousObject_onlyAfterTheDatabaseUpdate() {
            UserProfile p = withProfile(42, "avatars/42/old.jpg");
            stored(NEW_KEY, 1000, "image/png");

            service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY));

            InOrder order = inOrder(profileRepository, storageClient);
            order.verify(profileRepository).save(p);
            order.verify(storageClient).delete("avatars/42/old.jpg");
            assertThat(p.getAvatarKey()).isEqualTo(NEW_KEY);
        }

        @Test
        void confirmingTheSameKeyAgain_doesNotDeleteTheCurrentObject() {
            withProfile(42, NEW_KEY);
            stored(NEW_KEY, 1000, "image/png");

            service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY));

            verify(storageClient, never()).delete(anyString());
        }

        @Test
        void failureWhileDeletingThePreviousObject_doesNotFailTheRequest() {
            UserProfile p = withProfile(42, "avatars/42/old.jpg");
            stored(NEW_KEY, 1000, "image/png");
            doThrow(new IllegalStateException("minio down")).when(storageClient).delete("avatars/42/old.jpg");

            ProfileResponse r = service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY));

            assertThat(r.avatarUrl()).isEqualTo("http://cdn/" + NEW_KEY);
            assertThat(p.getAvatarKey()).isEqualTo(NEW_KEY);
        }

        @Test
        void databaseFailure_keepsThePreviousObject() {
            withProfile(42, "avatars/42/old.jpg");
            stored(NEW_KEY, 1000, "image/png");
            when(profileRepository.save(any(UserProfile.class))).thenThrow(new IllegalStateException("db down"));

            assertThatThrownBy(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)))
                    .isInstanceOf(IllegalStateException.class);
            verify(storageClient, never()).delete("avatars/42/old.jpg");
        }

        @Test
        void profileMissing() {
            when(profileRepository.findByUserIdAndIsDeleted(42L, NOT_DELETED)).thenReturn(Optional.empty());
            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)), UserErrorCode.PROFILE_NOT_FOUND);
            verifyNoInteractions(storageClient);
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "avatars/43/other.png",               // someone else's object
                "avatars/4/x.png",                    // prefix of another id
                "avatars/420/x.png",                  // id that merely starts with 42
                "avatars/42",                         // no trailing slash / no file
                "avatars//42/x.png",
                "other/42/x.png",
                "/avatars/42/x.png",
                "avatars/42/../43/x.png",             // path traversal
                "avatars/42/..",
                "avatars/42/a..b.png",                // ".." anywhere is refused
                "AVATARS/42/x.png",
                ""
        })
        void keysThatDoNotBelongToTheUser_areInvalid_andNeverReachStorage(String key) {
            withProfile(42, null);
            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(key)), UserErrorCode.AVATAR_INVALID);
            verifyNoInteractions(storageClient);
        }

        @Test
        void nullKey_isInvalid() {
            withProfile(42, null);
            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(null)), UserErrorCode.AVATAR_INVALID);
        }

        @Test
        void objectWasNeverUploaded() {
            withProfile(42, null);
            when(storageClient.stat(NEW_KEY)).thenReturn(Optional.empty());

            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)), UserErrorCode.AVATAR_NOT_UPLOADED);
            verify(profileRepository, never()).save(any());
        }

        @Test
        void uploadedObjectIsTooLarge_isDeleted_andRejected() {
            withProfile(42, "avatars/42/old.jpg");
            stored(NEW_KEY, MAX_AVATAR_BYTES + 1, "image/png");

            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)), UserErrorCode.AVATAR_TOO_LARGE);
            verify(storageClient).delete(NEW_KEY);
            verify(storageClient, never()).delete("avatars/42/old.jpg");
            verify(profileRepository, never()).save(any());
        }

        @Test
        void uploadedObjectExactlyAtTheLimit_isAccepted() {
            withProfile(42, null);
            stored(NEW_KEY, MAX_AVATAR_BYTES, "image/png");
            assertThat(service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)).avatarUrl()).endsWith(NEW_KEY);
        }

        @ParameterizedTest
        @ValueSource(strings = {"image/svg+xml", "application/octet-stream", "text/plain", "application/pdf"})
        void uploadedObjectHasADisallowedContentType_isDeleted_andRejected(String type) {
            withProfile(42, null);
            stored(NEW_KEY, 1000, type);

            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)), UserErrorCode.AVATAR_TYPE_NOT_ALLOWED);
            verify(storageClient).delete(NEW_KEY);
            verify(profileRepository, never()).save(any());
        }

        @Test
        void uploadedObjectWithoutContentType_isDeleted_andRejected() {
            withProfile(42, null);
            stored(NEW_KEY, 1000, null);

            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)), UserErrorCode.AVATAR_TYPE_NOT_ALLOWED);
            verify(storageClient).delete(NEW_KEY);
        }

        @Test
        void sizeIsCheckedBeforeContentType() {
            withProfile(42, null);
            stored(NEW_KEY, MAX_AVATAR_BYTES + 1, "application/pdf");
            assertUserError(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)), UserErrorCode.AVATAR_TOO_LARGE);
        }

        @Test
        void storageFailureWhileStat_propagates_andNothingIsSaved() {
            withProfile(42, null);
            when(storageClient.stat(NEW_KEY)).thenThrow(new IllegalStateException("minio down"));

            assertThatThrownBy(() -> service.confirm(42L, new ConfirmAvatarRequest(NEW_KEY)))
                    .isInstanceOf(IllegalStateException.class);
            verify(profileRepository, never()).save(any());
        }
    }

    // ---------------------------------------------------------------- remove

    @Nested
    class Remove {

        @Test
        void profileMissing() {
            when(profileRepository.findByUserIdAndIsDeleted(42L, NOT_DELETED)).thenReturn(Optional.empty());
            assertUserError(() -> service.remove(42L), UserErrorCode.PROFILE_NOT_FOUND);
        }

        @Test
        void noAvatar_isIdempotent_nothingSavedNothingDeleted() {
            withProfile(42, null);

            ProfileResponse r = service.remove(42L);

            assertThat(r.avatarUrl()).isNull();
            verify(profileRepository, never()).save(any());
            verify(storageClient, never()).delete(any());
        }

        @Test
        void withAvatar_clearsTheKey_saves_andReturnsNoUrl() {
            UserProfile p = withProfile(42, "avatars/42/old.png");

            ProfileResponse r = service.remove(42L);

            assertThat(p.getAvatarKey()).isNull();
            assertThat(r.avatarUrl()).isNull();
            verify(profileRepository).save(p);
        }

        /**
         * BUG (found while reading the code): remove() sets avatarKey = null and THEN calls
         * storageClient.delete(profile.getAvatarKey()), i.e. delete(null). The real object is never removed and
         * is orphaned in MinIO. Fix: keep the old key in a local variable first.
         * This test FAILS on the current code.
         */
        @Test
        void bug_removeShouldDeleteTheOldObjectFromStorage() {
            withProfile(42, "avatars/42/old.png");

            service.remove(42L);

            verify(storageClient).delete("avatars/42/old.png");
        }
    }
}
