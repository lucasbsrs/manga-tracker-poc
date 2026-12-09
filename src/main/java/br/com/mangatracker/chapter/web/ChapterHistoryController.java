package br.com.mangatracker.chapter.web;

import br.com.mangatracker.catalog.ImportManga.NotFound;
import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.catalog.web.ProviderHttpFailure;
import br.com.mangatracker.chapter.ChapterHistory.Chapter;
import br.com.mangatracker.chapter.ImportChapterHistory;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/mangas/{mangaId}/chapters")
class ChapterHistoryController {
    private final ImportChapterHistory history;

    ChapterHistoryController(ImportChapterHistory history) {
        this.history = history;
    }

    @PostMapping("/import")
    ImportChapterHistory.Result importHistory(@PathVariable long mangaId) {
        requirePositive(mangaId);
        try {
            return history.execute(mangaId);
        } catch (ImportChapterHistory.AlreadyRunning ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chapter import already running", ex);
        } catch (Unavailable ex) {
            throw ProviderHttpFailure.response(ex, "Chapter provider unavailable");
        }
    }

    @GetMapping
    ChapterPage list(@PathVariable long mangaId, @RequestParam(required = false) String language,
                     @RequestParam(defaultValue = "20") int limit, @RequestParam(defaultValue = "0") int offset) {
        requirePositive(mangaId);
        if (limit < 1 || limit > 100 || offset < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid pagination");
        }
        return new ChapterPage(history.find(mangaId, null, normalizeLanguage(language), limit, offset), limit, offset);
    }

    @GetMapping("/{chapterId}")
    Chapter find(@PathVariable long mangaId, @PathVariable long chapterId,
                 @RequestParam(required = false) String language) {
        requirePositive(mangaId);
        requirePositive(chapterId);
        return history.find(mangaId, chapterId, normalizeLanguage(language), 1, 0).stream()
                .findFirst().orElseThrow(NotFound::new);
    }

    @ExceptionHandler(NotFound.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void notFound() {}

    private static void requirePositive(long id) {
        if (id < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id must be positive");
        }
    }

    private static String normalizeLanguage(String language) {
        if (language == null) {
            return null;
        }
        if (language.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "language must not be blank");
        }
        return language.strip().toLowerCase(Locale.ROOT);
    }

    record ChapterPage(List<Chapter> data, int limit, int offset) {}
}
