package com.bit_rhythm.content_service.genre;

import com.bit_rhythm.content_service.common.exception.ContentErrorCode;
import com.bit_rhythm.content_service.common.exception.ContentException;
import com.bit_rhythm.content_service.genre.dto.GenreRequest;
import com.bit_rhythm.content_service.genre.dto.GenreResponse;
import com.bit_rhythm.content_service.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GenreServiceTest {

    @Mock GenreRepository genreRepository;

    GenreService service;

    @BeforeEach
    void setUp() {
        service = new GenreService(genreRepository);
        when(genreRepository.save(any(Genre.class))).thenAnswer(i -> {
            Genre g = i.getArgument(0);
            if (g.getId() == null) {
                g.setId(100L);
            }
            return g;
        });
    }

    private static void assertCode(ContentErrorCode code, Executable executable) {
        ContentException ex = assertThrows(ContentException.class, executable);
        assertEquals(code, ex.getErrorCode());
    }

    private Genre createdWith(String name) {
        service.create(new GenreRequest(name));
        ArgumentCaptor<Genre> captor = ArgumentCaptor.forClass(Genre.class);
        verify(genreRepository).save(captor.capture());
        return captor.getValue();
    }

    // ------------------------------------------------------------------ list

    @Test
    void listReturnsTheGenresInTheOrderOfTheRepository() {
        when(genreRepository.findAllOrderByNameAsc())
                .thenReturn(List.of(TestData.genre(1, "Jazz"), TestData.genre(2, "Pop")));

        List<GenreResponse> result = service.list();

        assertEquals(2, result.size());
        assertEquals("Jazz", result.get(0).name());
        assertEquals(2L, result.get(1).id());
    }

    @Test
    void listWithoutGenresIsEmpty() {
        when(genreRepository.findAllOrderByNameAsc()).thenReturn(List.of());

        assertTrue(service.list().isEmpty());
    }

    // ------------------------------------------------------------------ create

    @Test
    void createSavesTheGenreWithItsSlugAndReturnsIt() {
        GenreResponse response = service.create(new GenreRequest("Electronic"));

        assertEquals(100L, response.id());
        assertEquals("Electronic", response.name());
        assertEquals("electronic", response.slug());
    }

    @Test
    void createRefusesAnExistingName() {
        when(genreRepository.existsByName("Pop")).thenReturn(true);

        assertCode(ContentErrorCode.GENRE_ALREADY_EXISTS, () -> service.create(new GenreRequest("Pop")));
        verify(genreRepository, never()).save(any());
    }

    @Test
    void slugOfAHyphenatedNameKeepsTheHyphen() {
        assertEquals("hip-hop", createdWith("Hip-Hop").getSlug());
    }

    @Test
    void slugReplacesSpecialCharactersWithAHyphen() {
        assertEquals("r-b", createdWith("R&B").getSlug());
    }

    @Test
    void slugReplacesSpacesAndCollapsesRuns() {
        assertEquals("drum-n-bass", createdWith("Drum  'n'  Bass").getSlug());
    }

    @Test
    void slugOfANameEndingWithPunctuationKeepsATrailingHyphen() {
        // current behavior: nothing trims the slug
        assertEquals("pop-", createdWith("Pop!").getSlug());
    }

    @Test
    void slugIsLowerCase() {
        assertEquals("v-pop", createdWith("V-POP").getSlug());
    }

    // ------------------------------------------------------------------ rename

    @Test
    void renameChangesTheNameAndKeepsTheSlug() {
        Genre genre = TestData.genre(1, "Pop");
        when(genreRepository.existsById(1L)).thenReturn(true);
        when(genreRepository.findById(1L)).thenReturn(Optional.of(genre));

        GenreResponse response = service.rename(1L, new GenreRequest("Pop Music"));

        assertEquals("Pop Music", response.name());
        assertEquals("pop", response.slug());
        verify(genreRepository).save(genre);
    }

    @Test
    void renameAnUnknownGenreIsNotFound() {
        when(genreRepository.existsById(9L)).thenReturn(false);

        assertCode(ContentErrorCode.GENRE_NOT_FOUND, () -> service.rename(9L, new GenreRequest("X")));
        verify(genreRepository, never()).save(any());
    }

    @Test
    void renameToAnExistingNameIsRefused() {
        when(genreRepository.existsById(1L)).thenReturn(true);
        when(genreRepository.existsByName("Rock")).thenReturn(true);

        assertCode(ContentErrorCode.GENRE_ALREADY_EXISTS, () -> service.rename(1L, new GenreRequest("Rock")));
        verify(genreRepository, never()).save(any());
    }

    @Test
    void renameToItsOwnCurrentNameIsRefusedAsDuplicate() {
        // current behavior: the duplicate check does not exclude the genre being renamed
        when(genreRepository.existsById(1L)).thenReturn(true);
        when(genreRepository.existsByName("Pop")).thenReturn(true);

        assertCode(ContentErrorCode.GENRE_ALREADY_EXISTS, () -> service.rename(1L, new GenreRequest("Pop")));
    }

    @Test
    void renameChecksExistenceBeforeTheDuplicateName() {
        when(genreRepository.existsById(9L)).thenReturn(false);
        when(genreRepository.existsByName("Rock")).thenReturn(true);

        assertCode(ContentErrorCode.GENRE_NOT_FOUND, () -> service.rename(9L, new GenreRequest("Rock")));
    }

    @Test
    void renameWhenTheGenreDisappearsBetweenTheChecksIsNotFound() {
        when(genreRepository.existsById(1L)).thenReturn(true);
        when(genreRepository.findById(1L)).thenReturn(Optional.empty());

        assertCode(ContentErrorCode.GENRE_NOT_FOUND, () -> service.rename(1L, new GenreRequest("Pop 2")));
    }
}
