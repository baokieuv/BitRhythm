package com.bit_rhythm.content_service.report;

import com.bit_rhythm.content_service.admin.AdminCatalogService;
import com.bit_rhythm.content_service.album.AlbumRepository;
import com.bit_rhythm.content_service.artist.ArtistRepository;
import com.bit_rhythm.content_service.common.ContentStatus;
import com.bit_rhythm.content_service.common.CursorPage;
import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.playlist.PlaylistRepository;
import com.bit_rhythm.content_service.playlist.PlaylistVisibility;
import com.bit_rhythm.content_service.report.dto.CreateReportRequest;
import com.bit_rhythm.content_service.report.dto.ReportResponse;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.TrackRepository;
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
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReportServiceTest {

    private static final long REPORTER = 1L;
    private static final long ARTIST_OWNER = 50L;
    private static final long ADMIN = 900L;

    @Mock ReportRepository reportRepository;
    @Mock TrackRepository trackRepository;
    @Mock AlbumRepository albumRepository;
    @Mock PlaylistRepository playlistRepository;
    @Mock ArtistRepository artistRepository;
    @Mock AdminCatalogService adminCatalogService;

    ReportService service;

    @BeforeEach
    void setUp() {
        service = new ReportService(reportRepository, trackRepository, albumRepository, playlistRepository,
                artistRepository, adminCatalogService);
        when(reportRepository.save(any(ContentReport.class))).thenAnswer(inv -> inv.getArgument(0));
        when(artistRepository.findById(3L)).thenReturn(Optional.of(TestData.artist(3L, ARTIST_OWNER)));
    }

    private static void assertCode(ContentErrorCode code, org.junit.jupiter.api.function.Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private static CreateReportRequest request(ReportTargetType type, long targetId) {
        return new CreateReportRequest(type, targetId, ReportReason.ABUSE, "bad stuff");
    }

    private static ContentReport report(long id, ReportTargetType type, long targetId, ReportStatus status) {
        ContentReport report = new ContentReport(new CreateReportRequest(type, targetId, ReportReason.COPYRIGHT, "d"), 5L);
        report.setId(id);
        report.setStatus(status);
        return report;
    }

    // ------------------------------------------------------------------------------------------ create: happy paths

    @Test
    void createReportsAPublishedTrack() {
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));

        ReportResponse response = service.create(REPORTER, request(ReportTargetType.TRACK, 10L));

        assertEquals(REPORTER, response.reporterUserId());
        assertEquals(ReportTargetType.TRACK, response.targetType());
        assertEquals(10L, response.targetId());
        assertEquals(ReportReason.ABUSE, response.reason());
        assertEquals("bad stuff", response.details());
        assertEquals(ReportStatus.OPEN, response.status());
        assertNull(response.resolvedBy());
    }

    @Test
    void createReportsAPublishedAlbum() {
        when(albumRepository.findByIdAndIsDeleted(eq(20L), anyInt()))
                .thenReturn(Optional.of(TestData.album(20L, 3L, ContentStatus.PUBLISHED)));

        ReportResponse response = service.create(REPORTER, request(ReportTargetType.ALBUM, 20L));

        assertEquals(ReportTargetType.ALBUM, response.targetType());
        assertEquals(ReportStatus.OPEN, response.status());
    }

    @Test
    void createReportsAPublicPlaylist() {
        when(playlistRepository.findByIdAndIsDeleted(eq(30L), anyInt()))
                .thenReturn(Optional.of(TestData.playlist(30L, 77L, PlaylistVisibility.PUBLIC, 0)));

        ReportResponse response = service.create(REPORTER, request(ReportTargetType.PLAYLIST, 30L));

        assertEquals(ReportTargetType.PLAYLIST, response.targetType());
    }

    @Test
    void createStoresTheReportWithoutChangingTheReportedContent() {
        // a report is only RECORDED: nothing is hidden automatically
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));

        service.create(REPORTER, request(ReportTargetType.TRACK, 10L));

        verify(reportRepository).save(any(ContentReport.class));
        verify(trackRepository, never()).save(any());
        verifyNoInteractions(adminCatalogService);
    }

    @Test
    void aReporterWhoIsBlockedByTheOwnerCanStillReport() {
        // ReportService has no block lookup at all: blocked users keep the right to report
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));

        ReportResponse response = service.create(REPORTER, request(ReportTargetType.TRACK, 10L));

        assertNotNull(response);
        for (java.lang.reflect.Field field : ReportService.class.getDeclaredFields()) {
            assertTrue(!field.getType().getSimpleName().contains("Block"), "unexpected block dependency " + field.getName());
        }
    }

    // ------------------------------------------------------------------------------------------ create: errors

    @Test
    void createForAMissingTrackIsTrackNotFound() {
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.create(REPORTER, request(ReportTargetType.TRACK, 10L)));
        verify(reportRepository, never()).save(any());
    }

    @Test
    void createForAMissingAlbumIsAlbumNotFound() {
        when(albumRepository.findByIdAndIsDeleted(eq(20L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.create(REPORTER, request(ReportTargetType.ALBUM, 20L)));
    }

    @Test
    void createForAMissingPlaylistIsPlaylistNotFound() {
        when(playlistRepository.findByIdAndIsDeleted(eq(30L), anyInt())).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.create(REPORTER, request(ReportTargetType.PLAYLIST, 30L)));
    }

    @Test
    void createForAnInvisibleTrackIsNotFoundForEveryStatusExceptPublished() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                    .thenReturn(Optional.of(TestData.track(10L, 3L, status)));
            assertCode(ContentErrorCode.TRACK_NOT_FOUND, () -> service.create(REPORTER, request(ReportTargetType.TRACK, 10L)));
        }
        verify(reportRepository, never()).save(any());
    }

    @Test
    void createForAnInvisibleAlbumIsNotFound() {
        for (ContentStatus status : List.of(ContentStatus.DRAFT, ContentStatus.HIDDEN, ContentStatus.TAKEN_DOWN)) {
            when(albumRepository.findByIdAndIsDeleted(eq(20L), anyInt()))
                    .thenReturn(Optional.of(TestData.album(20L, 3L, status)));
            assertCode(ContentErrorCode.ALBUM_NOT_FOUND, () -> service.create(REPORTER, request(ReportTargetType.ALBUM, 20L)));
        }
    }

    @Test
    void createForAPrivatePlaylistOfSomebodyElseIsNotFound() {
        when(playlistRepository.findByIdAndIsDeleted(eq(30L), anyInt()))
                .thenReturn(Optional.of(TestData.playlist(30L, 77L, PlaylistVisibility.PRIVATE, 0)));

        assertCode(ContentErrorCode.PLAYLIST_NOT_FOUND, () -> service.create(REPORTER, request(ReportTargetType.PLAYLIST, 30L)));
    }

    @Test
    void createForOwnTrackIsRefused() {
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));

        assertCode(ContentErrorCode.CANNOT_REPORT_OWN_CONTENT,
                () -> service.create(ARTIST_OWNER, request(ReportTargetType.TRACK, 10L)));
    }

    @Test
    void createForOwnAlbumIsRefused() {
        when(albumRepository.findByIdAndIsDeleted(eq(20L), anyInt()))
                .thenReturn(Optional.of(TestData.album(20L, 3L, ContentStatus.PUBLISHED)));

        assertCode(ContentErrorCode.CANNOT_REPORT_OWN_CONTENT,
                () -> service.create(ARTIST_OWNER, request(ReportTargetType.ALBUM, 20L)));
    }

    @Test
    void createForOwnPlaylistIsRefused() {
        when(playlistRepository.findByIdAndIsDeleted(eq(30L), anyInt()))
                .thenReturn(Optional.of(TestData.playlist(30L, REPORTER, PlaylistVisibility.PUBLIC, 0)));

        assertCode(ContentErrorCode.CANNOT_REPORT_OWN_CONTENT,
                () -> service.create(REPORTER, request(ReportTargetType.PLAYLIST, 30L)));
    }

    @Test
    void ownContentIsCheckedBeforeVisibility() {
        // the owner reporting their own DRAFT gets the own-content error, not "not found"
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.track(10L, 3L, ContentStatus.DRAFT)));

        assertCode(ContentErrorCode.CANNOT_REPORT_OWN_CONTENT,
                () -> service.create(ARTIST_OWNER, request(ReportTargetType.TRACK, 10L)));
    }

    @Test
    void createForATrackWhoseArtistIsMissingStillWorks() {
        when(artistRepository.findById(3L)).thenReturn(Optional.empty());
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));

        assertEquals(ReportStatus.OPEN, service.create(REPORTER, request(ReportTargetType.TRACK, 10L)).status());
    }

    @Test
    void createWhenTheReporterAlreadyHasAnOpenReportIsRefused() {
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));
        when(reportRepository.existsByReporterUserIdAndTargetTypeAndTargetIdAndStatus(
                REPORTER, ReportTargetType.TRACK, 10L, ReportStatus.OPEN)).thenReturn(true);

        assertCode(ContentErrorCode.REPORT_ALREADY_OPEN, () -> service.create(REPORTER, request(ReportTargetType.TRACK, 10L)));
        verify(reportRepository, never()).save(any());
    }

    @Test
    void createLosingTheRaceOnTheUniqueKeyIsAlsoReportAlreadyOpen() {
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));
        when(reportRepository.save(any(ContentReport.class))).thenThrow(new DataIntegrityViolationException("dup"));

        assertCode(ContentErrorCode.REPORT_ALREADY_OPEN, () -> service.create(REPORTER, request(ReportTargetType.TRACK, 10L)));
    }

    @Test
    void aNewReportIsAllowedWhenThePreviousOneIsClosed() {
        // the pre-check only looks at OPEN reports
        when(trackRepository.findByIdAndIsDeleted(eq(10L), anyInt()))
                .thenReturn(Optional.of(TestData.publishedTrack(10L, 3L)));
        when(reportRepository.existsByReporterUserIdAndTargetTypeAndTargetIdAndStatus(
                REPORTER, ReportTargetType.TRACK, 10L, ReportStatus.RESOLVED)).thenReturn(true);

        service.create(REPORTER, request(ReportTargetType.TRACK, 10L));

        verify(reportRepository).existsByReporterUserIdAndTargetTypeAndTargetIdAndStatus(
                REPORTER, ReportTargetType.TRACK, 10L, ReportStatus.OPEN);
        verify(reportRepository).save(any(ContentReport.class));
    }

    // ------------------------------------------------------------------------------------------ queue

    @Test
    void queueWithoutStatusListsOpenReportsFromTheStart() {
        when(reportRepository.findByStatusAndIdGreaterThanOrderByIdAsc(any(), anyLong(), any(Pageable.class))).thenReturn(List.of());

        CursorPage<ReportResponse> page = service.queue(null, null, 20);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(reportRepository).findByStatusAndIdGreaterThanOrderByIdAsc(eq(ReportStatus.OPEN), eq(0L), pageable.capture());
        assertEquals(21, pageable.getValue().getPageSize());
        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
    }

    @Test
    void queueUsesTheGivenStatusAndCursor() {
        when(reportRepository.findByStatusAndIdGreaterThanOrderByIdAsc(any(), anyLong(), any(Pageable.class))).thenReturn(List.of());

        service.queue(ReportStatus.DISMISSED, 15L, 20);

        verify(reportRepository).findByStatusAndIdGreaterThanOrderByIdAsc(eq(ReportStatus.DISMISSED), eq(15L), any(Pageable.class));
    }

    @Test
    void queueClampsTheSize() {
        when(reportRepository.findByStatusAndIdGreaterThanOrderByIdAsc(any(), anyLong(), any(Pageable.class))).thenReturn(List.of());

        service.queue(null, null, 0);
        service.queue(null, null, -1);
        service.queue(null, null, 1000);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(reportRepository, org.mockito.Mockito.times(3))
                .findByStatusAndIdGreaterThanOrderByIdAsc(any(), anyLong(), pageable.capture());
        assertEquals(List.of(2, 2, 51), pageable.getAllValues().stream().map(Pageable::getPageSize).toList());
    }

    @Test
    void queueReturnsACursorAndDropsTheProbeRowWhenThereIsAnotherPage() {
        when(reportRepository.findByStatusAndIdGreaterThanOrderByIdAsc(any(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(
                        report(1, ReportTargetType.TRACK, 10, ReportStatus.OPEN),
                        report(2, ReportTargetType.TRACK, 11, ReportStatus.OPEN),
                        report(3, ReportTargetType.TRACK, 12, ReportStatus.OPEN)));

        CursorPage<ReportResponse> page = service.queue(null, null, 2);

        assertEquals(List.of(1L, 2L), page.items().stream().map(ReportResponse::id).toList());
        assertEquals(2L, page.nextCursor());
    }

    @Test
    void queueLastPageHasNoCursor() {
        when(reportRepository.findByStatusAndIdGreaterThanOrderByIdAsc(any(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(report(1, ReportTargetType.TRACK, 10, ReportStatus.OPEN)));

        CursorPage<ReportResponse> page = service.queue(null, null, 2);

        assertEquals(1, page.items().size());
        assertNull(page.nextCursor());
    }

    // ------------------------------------------------------------------------------------------ resolve

    @Test
    void resolveOfAMissingReportIsNotFound() {
        when(reportRepository.findById(1L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.REPORT_NOT_FOUND, () -> service.resolve(1L, ADMIN, "n", false));
    }

    @Test
    void resolveOfAnAlreadyClosedReportIsRefused() {
        for (ReportStatus closed : List.of(ReportStatus.RESOLVED, ReportStatus.DISMISSED)) {
            when(reportRepository.findById(1L)).thenReturn(Optional.of(report(1, ReportTargetType.TRACK, 10, closed)));
            assertCode(ContentErrorCode.REPORT_ALREADY_CLOSED, () -> service.resolve(1L, ADMIN, "n", false));
        }
        verifyNoInteractions(adminCatalogService);
    }

    @Test
    void resolveClosesTheReportWithAdminAndNote() {
        ContentReport report = report(1, ReportTargetType.TRACK, 10, ReportStatus.OPEN);
        when(reportRepository.findById(1L)).thenReturn(Optional.of(report));

        ReportResponse response = service.resolve(1L, ADMIN, "checked", false);

        assertEquals(ReportStatus.RESOLVED, response.status());
        assertEquals(ADMIN, response.resolvedBy());
        assertEquals("checked", response.resolutionNote());
        assertNotNull(response.resolvedAt());
        verifyNoInteractions(adminCatalogService);   // no takeDown requested
    }

    @Test
    void resolveWithTakeDownOnATrackTakesTheTrackDown() {
        when(reportRepository.findById(1L)).thenReturn(Optional.of(report(1, ReportTargetType.TRACK, 10, ReportStatus.OPEN)));

        service.resolve(1L, ADMIN, "n", true);

        verify(adminCatalogService).takeDownTrack(10L, ADMIN);
        verify(adminCatalogService, never()).takeDownAlbum(anyLong(), anyLong());
    }

    @Test
    void resolveWithTakeDownOnAnAlbumTakesTheAlbumDown() {
        when(reportRepository.findById(1L)).thenReturn(Optional.of(report(1, ReportTargetType.ALBUM, 20, ReportStatus.OPEN)));

        service.resolve(1L, ADMIN, "n", true);

        verify(adminCatalogService).takeDownAlbum(20L, ADMIN);
        verify(adminCatalogService, never()).takeDownTrack(anyLong(), anyLong());
    }

    @Test
    void resolveWithTakeDownOnAPlaylistIsIgnoredButTheReportIsStillResolved() {
        when(reportRepository.findById(1L)).thenReturn(Optional.of(report(1, ReportTargetType.PLAYLIST, 30, ReportStatus.OPEN)));

        ReportResponse response = service.resolve(1L, ADMIN, "n", true);

        assertEquals(ReportStatus.RESOLVED, response.status());
        verifyNoInteractions(adminCatalogService);
    }

    @Test
    void resolveClosesTheOtherOpenReportsOfTheSameTargetButNotTheReportItself() {
        ContentReport main = report(1, ReportTargetType.TRACK, 10, ReportStatus.OPEN);
        ContentReport other1 = report(2, ReportTargetType.TRACK, 10, ReportStatus.OPEN);
        ContentReport other2 = report(3, ReportTargetType.TRACK, 10, ReportStatus.OPEN);
        when(reportRepository.findById(1L)).thenReturn(Optional.of(main));
        // the main report is in the list too: it must be skipped (resolving it twice would throw IllegalStateException)
        when(reportRepository.findByTargetTypeAndTargetIdAndStatus(ReportTargetType.TRACK, 10L, ReportStatus.OPEN))
                .thenReturn(List.of(main, other1, other2));

        service.resolve(1L, ADMIN, "dup", false);

        assertEquals(ReportStatus.RESOLVED, other1.getStatus());
        assertEquals(ReportStatus.RESOLVED, other2.getStatus());
        assertEquals(ADMIN, other1.getResolvedBy());
        assertEquals("dup", other2.getResolutionNote());
    }

    @Test
    void resolveTakesTheContentDownBeforeClosingTheOthers() {
        ContentReport main = report(1, ReportTargetType.TRACK, 10, ReportStatus.OPEN);
        when(reportRepository.findById(1L)).thenReturn(Optional.of(main));

        service.resolve(1L, ADMIN, "n", true);

        InOrder order = inOrder(adminCatalogService, reportRepository);
        order.verify(adminCatalogService).takeDownTrack(10L, ADMIN);
        order.verify(reportRepository).findByTargetTypeAndTargetIdAndStatus(ReportTargetType.TRACK, 10L, ReportStatus.OPEN);
    }

    // ------------------------------------------------------------------------------------------ dismiss

    @Test
    void dismissClosesTheReportWithoutTouchingTheContent() {
        when(reportRepository.findById(1L)).thenReturn(Optional.of(report(1, ReportTargetType.TRACK, 10, ReportStatus.OPEN)));

        ReportResponse response = service.dismiss(1L, ADMIN, "not a violation");

        assertEquals(ReportStatus.DISMISSED, response.status());
        assertEquals(ADMIN, response.resolvedBy());
        assertEquals("not a violation", response.resolutionNote());
        verifyNoInteractions(adminCatalogService);
    }

    @Test
    void dismissOfAMissingReportIsNotFound() {
        when(reportRepository.findById(1L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.REPORT_NOT_FOUND, () -> service.dismiss(1L, ADMIN, "n"));
    }

    @Test
    void dismissOfAClosedReportIsRefused() {
        when(reportRepository.findById(1L)).thenReturn(Optional.of(report(1, ReportTargetType.TRACK, 10, ReportStatus.RESOLVED)));

        assertCode(ContentErrorCode.REPORT_ALREADY_CLOSED, () -> service.dismiss(1L, ADMIN, "n"));
    }
}
