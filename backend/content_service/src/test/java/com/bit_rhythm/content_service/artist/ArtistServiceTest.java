package com.bit_rhythm.content_service.artist;

import com.bit_rhythm.content_service.artist.dto.ArtistResponse;
import com.bit_rhythm.content_service.artist.dto.UpdateArtistRequest;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.config.ContentProperties;
import com.bit_rhythm.content_service.storage.StorageClient;
import com.bit_rhythm.content_service.storage.StoredObject;
import com.bit_rhythm.content_service.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.junit.jupiter.api.function.Executable;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ArtistServiceTest {

    private static final long USER = 7L;
    private static final String BUCKET = TestData.COVER_BUCKET;

    @Mock ArtistRepository artistRepository;
    @Mock StorageClient storageClient;

    ContentProperties properties = TestData.properties();
    ArtistService service;

    @BeforeEach
    void setUp() {
        service = new ArtistService(artistRepository, storageClient, properties);
        when(artistRepository.save(any(Artist.class))).thenAnswer(i -> i.getArgument(0));
        when(artistRepository.saveAndFlush(any(Artist.class))).thenAnswer(i -> i.getArgument(0));
        when(storageClient.publicUrl(anyString(), any())).thenAnswer(i ->
                i.getArgument(1) == null ? null : "http://public/" + i.getArgument(0) + "/" + i.getArgument(1));
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private static UpdateArtistRequest request(String name, String bio, String imageKey) {
        return new UpdateArtistRequest(name, bio, imageKey);
    }

    // ------------------------------------------------------------------ get

    // KNOWN-BUG?: ArtistService.get() queries findByOwnerUserIdAndIsDeleted(artistId) but GET /artists/{id} (like /artists/{id}/tracks) uses artists.id
    @Test
    void getFindsThePublicArtistPageByArtistsId() {
        Artist artist = TestData.artist(5L, 42L);
        when(artistRepository.findByOwnerUserIdAndIsDeleted(42L, 0)).thenReturn(Optional.of(artist));

        ArtistResponse response = service.get(42L, 1L);

        assertEquals(5L, response.id());
        assertEquals(42L, response.ownerUserId());
        assertEquals("Artist 5", response.name());
    }

    @Test
    void getAnUnknownArtistIsNotFound() {
        when(artistRepository.findById(99L)).thenReturn(Optional.empty());
        when(artistRepository.findByOwnerUserIdAndIsDeleted(eq(99L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ARTIST_NOT_FOUND, () -> service.get(99L, 1L));
    }

    // ------------------------------------------------------------------ requireOwnedBy / mine

    @Test
    void requireOwnedByReturnsTheArtistOfTheUser() {
        Artist artist = TestData.artist(10L, USER);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(artist));

        assertSame(artist, service.requireOwnedBy(USER));
    }

    @Test
    void requireOwnedByWithoutAnArtistPageIsProfileRequired() {
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.requireOwnedBy(USER));
    }

    @Test
    void mineReturnsTheOwnPageWithThePublicImageUrl() {
        Artist artist = TestData.artist(10L, USER);
        artist.setImageKey("covers/7/a.png");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(artist));

        ArtistResponse response = service.mine(USER);

        assertEquals(10L, response.id());
        assertEquals("http://public/" + BUCKET + "/covers/7/a.png", response.imageUrl());
    }

    @Test
    void mineWithoutAnImageHasANullImageUrl() {
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(TestData.artist(10L, USER)));

        assertNull(service.mine(USER).imageUrl());
    }

    @Test
    void mineWithoutAProfileIsProfileRequired() {
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ARTIST_PROFILE_REQUIRED, () -> service.mine(USER));
    }

    // ------------------------------------------------------------------ saveMine: create / update

    @Test
    void saveMineCreatesThePageOnTheFirstCall() {
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.empty());

        ArtistResponse response = service.saveMine(USER, request("Ann", "bio", null));

        ArgumentCaptor<Artist> created = ArgumentCaptor.forClass(Artist.class);
        verify(artistRepository).saveAndFlush(created.capture());
        assertEquals(USER, created.getValue().getOwnerUserId());
        assertEquals("Ann", response.name());
        assertEquals("bio", response.bio());
        assertEquals(USER, response.ownerUserId());
    }

    @Test
    void saveMineUpdatesTheExistingPageWithoutCreatingANewOne() {
        Artist existing = TestData.artist(10L, USER);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));

        ArtistResponse response = service.saveMine(USER, request("New name", "new bio", null));

        verify(artistRepository, never()).saveAndFlush(any());
        verify(artistRepository).save(existing);
        assertEquals("New name", existing.getName());
        assertEquals("new bio", existing.getBio());
        assertEquals(10L, response.id());
    }

    @Test
    void saveMineTrimsTheNameAndTheBio() {
        Artist existing = TestData.artist(10L, USER);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));

        service.saveMine(USER, request("  Ann  ", "  hello  ", null));

        assertEquals("Ann", existing.getName());
        assertEquals("hello", existing.getBio());
    }

    @Test
    void saveMineStoresABlankOrNullBioAsNull() {
        Artist existing = TestData.artist(10L, USER);
        existing.setBio("old");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));

        service.saveMine(USER, request("Ann", "   ", null));
        assertNull(existing.getBio());

        existing.setBio("old");
        service.saveMine(USER, request("Ann", null, null));
        assertNull(existing.getBio());
    }

    @Test
    void saveMineWithoutAnImageKeyKeepsTheCurrentImageAndNeverTouchesStorage() {
        Artist existing = TestData.artist(10L, USER);
        existing.setImageKey("covers/7/keep.png");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));

        service.saveMine(USER, request("Ann", null, null));

        assertEquals("covers/7/keep.png", existing.getImageKey());
        verify(storageClient, never()).stat(anyString(), anyString());
        verify(storageClient, never()).delete(anyString(), anyString());
    }

    @Test
    void saveMineWithABlankImageKeyKeepsTheCurrentImage() {
        Artist existing = TestData.artist(10L, USER);
        existing.setImageKey("covers/7/keep.png");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));

        service.saveMine(USER, request("Ann", null, "   "));

        assertEquals("covers/7/keep.png", existing.getImageKey());
        verify(storageClient, never()).stat(anyString(), anyString());
    }

    @Test
    void saveMineLosingTheRaceOnTheUniqueOwnerReadsTheRowOfTheWinnerAndUpdatesIt() {
        Artist winner = TestData.artist(10L, USER);
        // first lookup: nothing; after the duplicate-key failure: the row created by the other request
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.empty(), Optional.of(winner));
        when(artistRepository.saveAndFlush(any(Artist.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        ArtistResponse response = service.saveMine(USER, request("Ann", "bio", null));

        assertEquals(10L, response.id());
        assertEquals("Ann", winner.getName());
        verify(artistRepository).save(winner);
    }

    @Test
    void saveMineRethrowsTheViolationWhenTheRowStillCannotBeFound() {
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.empty());
        when(artistRepository.saveAndFlush(any(Artist.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThrows(DataIntegrityViolationException.class, () -> service.saveMine(USER, request("Ann", null, null)));
    }

    // ------------------------------------------------------------------ saveMine: image key

    @Test
    void saveMineAcceptsAnImageUploadedToTheOwnFolderAndSetsTheKey() {
        Artist existing = TestData.artist(10L, USER);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));
        when(storageClient.stat(BUCKET, "covers/7/new.png")).thenReturn(Optional.of(new StoredObject(1000, "image/png")));

        ArtistResponse response = service.saveMine(USER, request("Ann", null, "covers/7/new.png"));

        assertEquals("covers/7/new.png", existing.getImageKey());
        assertEquals("http://public/" + BUCKET + "/covers/7/new.png", response.imageUrl());
        verify(storageClient, never()).delete(anyString(), anyString());   // no previous image
    }

    @Test
    void saveMineAcceptsTheContentTypeCaseInsensitively() {
        Artist existing = TestData.artist(10L, USER);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));
        when(storageClient.stat(BUCKET, "covers/7/new.png")).thenReturn(Optional.of(new StoredObject(1000, "IMAGE/PNG")));

        service.saveMine(USER, request("Ann", null, "covers/7/new.png"));

        assertEquals("covers/7/new.png", existing.getImageKey());
    }

    @Test
    void saveMineAcceptsAnImageExactlyAtTheSizeLimit() {
        Artist existing = TestData.artist(10L, USER);
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));
        when(storageClient.stat(BUCKET, "covers/7/new.webp"))
                .thenReturn(Optional.of(new StoredObject(TestData.MAX_COVER_BYTES, "image/webp")));

        service.saveMine(USER, request("Ann", null, "covers/7/new.webp"));

        assertEquals("covers/7/new.webp", existing.getImageKey());
    }

    @Test
    void saveMineRefusesAKeyOutsideTheOwnFolder() {
        assertCode(ContentErrorCode.COVER_NOT_UPLOADED,
                () -> service.saveMine(USER, request("Ann", null, "covers/8/other.png")));

        // checked BEFORE anything is read or written
        verify(storageClient, never()).stat(anyString(), anyString());
        verify(artistRepository, never()).save(any());
        verify(artistRepository, never()).saveAndFlush(any());
    }

    @Test
    void saveMineRefusesAKeyThatOnlySharesTheNumericPrefixOfTheFolder() {
        // "covers/70/..." starts with "covers/7" but is not the folder "covers/7/"
        assertCode(ContentErrorCode.COVER_NOT_UPLOADED,
                () -> service.saveMine(USER, request("Ann", null, "covers/70/x.png")));
    }

    @Test
    void saveMineRefusesAPathTraversalKey() {
        assertCode(ContentErrorCode.COVER_NOT_UPLOADED,
                () -> service.saveMine(USER, request("Ann", null, "covers/7/../8/x.png")));
        verify(storageClient, never()).stat(anyString(), anyString());
    }

    @Test
    void saveMineRefusesAKeyLongerThan255Characters() {
        String longKey = "covers/7/" + "a".repeat(250) + ".png";

        assertCode(ContentErrorCode.COVER_NOT_UPLOADED, () -> service.saveMine(USER, request("Ann", null, longKey)));
        verify(storageClient, never()).stat(anyString(), anyString());
    }

    @Test
    void saveMineRefusesAKeyWhoseObjectWasNeverUploaded() {
        when(storageClient.stat(BUCKET, "covers/7/missing.png")).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.COVER_NOT_UPLOADED,
                () -> service.saveMine(USER, request("Ann", null, "covers/7/missing.png")));
        verify(artistRepository, never()).save(any());
    }

    @Test
    void saveMineRefusesAnOversizedImageAndDeletesTheObject() {
        when(storageClient.stat(BUCKET, "covers/7/big.png"))
                .thenReturn(Optional.of(new StoredObject(TestData.MAX_COVER_BYTES + 1, "image/png")));

        assertCode(ContentErrorCode.COVER_TOO_LARGE, () -> service.saveMine(USER, request("Ann", null, "covers/7/big.png")));

        verify(storageClient).delete(BUCKET, "covers/7/big.png");
        verify(artistRepository, never()).save(any());
    }

    @Test
    void saveMineRefusesAWrongTypeAndDeletesTheObject() {
        when(storageClient.stat(BUCKET, "covers/7/x.gif")).thenReturn(Optional.of(new StoredObject(10, "image/gif")));

        assertCode(ContentErrorCode.COVER_TYPE_NOT_ALLOWED, () -> service.saveMine(USER, request("Ann", null, "covers/7/x.gif")));

        verify(storageClient).delete(BUCKET, "covers/7/x.gif");
    }

    @Test
    void saveMineRefusesAnObjectWithoutContentTypeAndDeletesIt() {
        when(storageClient.stat(BUCKET, "covers/7/x.png")).thenReturn(Optional.of(new StoredObject(10, null)));

        assertCode(ContentErrorCode.COVER_TYPE_NOT_ALLOWED, () -> service.saveMine(USER, request("Ann", null, "covers/7/x.png")));

        verify(storageClient).delete(BUCKET, "covers/7/x.png");
    }

    @Test
    void aFailedDeleteOfARejectedImageDoesNotHideTheRealError() {
        when(storageClient.stat(BUCKET, "covers/7/big.png"))
                .thenReturn(Optional.of(new StoredObject(TestData.MAX_COVER_BYTES + 1, "image/png")));
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(BUCKET, "covers/7/big.png");

        assertCode(ContentErrorCode.COVER_TOO_LARGE, () -> service.saveMine(USER, request("Ann", null, "covers/7/big.png")));
    }

    // ------------------------------------------------------------------ saveMine: previous image

    @Test
    void thePreviousImageIsDeletedOnlyAfterTheDatabaseUpdate() {
        Artist existing = TestData.artist(10L, USER);
        existing.setImageKey("covers/7/old.png");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));
        when(storageClient.stat(BUCKET, "covers/7/new.png")).thenReturn(Optional.of(new StoredObject(10, "image/png")));

        service.saveMine(USER, request("Ann", null, "covers/7/new.png"));

        InOrder order = inOrder(artistRepository, storageClient);
        order.verify(artistRepository).save(existing);
        order.verify(storageClient).delete(BUCKET, "covers/7/old.png");
        assertEquals("covers/7/new.png", existing.getImageKey());
    }

    @Test
    void sendingTheSameImageKeyAgainDeletesNothing() {
        Artist existing = TestData.artist(10L, USER);
        existing.setImageKey("covers/7/same.png");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));
        when(storageClient.stat(BUCKET, "covers/7/same.png")).thenReturn(Optional.of(new StoredObject(10, "image/png")));

        service.saveMine(USER, request("Ann", null, "covers/7/same.png"));

        verify(storageClient, never()).delete(anyString(), anyString());
        assertEquals("covers/7/same.png", existing.getImageKey());
    }

    @Test
    void aFailedDeleteOfThePreviousImageNeverFailsTheRequest() {
        Artist existing = TestData.artist(10L, USER);
        existing.setImageKey("covers/7/old.png");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));
        when(storageClient.stat(BUCKET, "covers/7/new.png")).thenReturn(Optional.of(new StoredObject(10, "image/png")));
        doThrow(new RuntimeException("minio down")).when(storageClient).delete(BUCKET, "covers/7/old.png");

        ArtistResponse response = assertDoesNotThrow(() -> service.saveMine(USER, request("Ann", null, "covers/7/new.png")));

        assertEquals(10L, response.id());
        assertEquals("covers/7/new.png", existing.getImageKey());
    }

    @Test
    void theNewImageIsCheckedBeforeAnythingIsWritten() {
        Artist existing = TestData.artist(10L, USER);
        existing.setName("Before");
        existing.setImageKey("covers/7/old.png");
        when(artistRepository.findByOwnerUserId(USER)).thenReturn(Optional.of(existing));
        when(storageClient.stat(BUCKET, "covers/7/bad.png")).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.COVER_NOT_UPLOADED, () -> service.saveMine(USER, request("After", null, "covers/7/bad.png")));

        assertEquals("Before", existing.getName());
        assertEquals("covers/7/old.png", existing.getImageKey());
        verify(storageClient, never()).delete(eq(BUCKET), eq("covers/7/old.png"));
    }
}
