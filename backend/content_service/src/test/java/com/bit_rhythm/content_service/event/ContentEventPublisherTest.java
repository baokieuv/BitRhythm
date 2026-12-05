package com.bit_rhythm.content_service.event;

import com.bit_rhythm.content_service.event.outbox.ContentOutboxEntity;
import com.bit_rhythm.content_service.event.outbox.ContentOutboxRepository;
import com.bit_rhythm.content_service.support.TestData;
import com.bit_rhythm.content_service.track.Track;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ContentEventPublisherTest {

    @Mock ContentOutboxRepository outboxRepository;

    ContentEventPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new ContentEventPublisher(outboxRepository);
    }

    private ContentOutboxEntity publishAndCapture(Track track) {
        publisher.publishTrackPublished(track, TestData.artist(7L, 42L));
        ArgumentCaptor<ContentOutboxEntity> row = ArgumentCaptor.forClass(ContentOutboxEntity.class);
        verify(outboxRepository).save(row.capture());
        return row.getValue();
    }

    @Test
    void anUnprocessedOutboxRowIsWrittenKeyedByTheArtist() {
        ContentOutboxEntity row = publishAndCapture(TestData.publishedTrack(123L, 7L));

        assertEquals("Track", row.getAggregateType());
        assertEquals("7", row.getAggregateId());   // artist id: all events of one artist stay in order on one partition
        assertEquals("TRACK_PUBLISHED", row.getEventType());
        assertEquals(0, row.isProcessed());
        assertNotNull(row.getCreatedAt());
    }

    @Test
    void thePayloadFollowsTheDocumentedContract() {
        ContentOutboxEntity row = publishAndCapture(TestData.publishedTrack(123L, 7L));

        String json = row.getPayload();
        assertTrue(json.contains("\"eventId\":\"track-published:123\""), json);
        assertTrue(json.contains("\"eventType\":\"TRACK_PUBLISHED\""), json);
        assertTrue(json.contains("\"version\":1"), json);
        assertTrue(json.contains("\"trackId\":123"), json);
        assertTrue(json.contains("\"title\":\"Track 123\""), json);
        assertTrue(json.contains("\"artistId\":7"), json);
        assertTrue(json.contains("\"artistName\":\"Artist 7\""), json);
        assertTrue(json.contains("\"artistUserId\":42"), json);
        assertTrue(json.contains("\"source\":\"content-service\""), json);
    }

    @Test
    void theEventIdIsDeterministicPerTrack() {
        ContentOutboxEntity first = publishAndCapture(TestData.publishedTrack(123L, 7L));

        publisher.publishTrackPublished(TestData.publishedTrack(123L, 7L), TestData.artist(7L, 42L));

        ArgumentCaptor<ContentOutboxEntity> rows = ArgumentCaptor.forClass(ContentOutboxEntity.class);
        verify(outboxRepository, times(2)).save(rows.capture());
        for (ContentOutboxEntity row : rows.getAllValues()) {
            assertTrue(row.getPayload().contains("\"eventId\":\"track-published:123\""));
        }
        assertNotNull(first);
    }

    @Test
    void aFailingOutboxWriteIsNotSwallowed() {
        when(outboxRepository.save(any(ContentOutboxEntity.class))).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class,
                () -> publisher.publishTrackPublished(TestData.publishedTrack(1L, 7L), TestData.artist(7L, 42L)));
    }
}
