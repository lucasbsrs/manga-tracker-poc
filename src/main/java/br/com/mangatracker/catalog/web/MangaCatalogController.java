package br.com.mangatracker.catalog.web;

import br.com.mangatracker.catalog.ImportManga;
import br.com.mangatracker.catalog.MangaCatalog.Manga;
import br.com.mangatracker.catalog.MangaSearch;
import br.com.mangatracker.chapter.ChapterHistory;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/mangas")
class MangaCatalogController {
    private final ImportManga importer;
    private final ChapterHistory chapterHistory;

    MangaCatalogController(ImportManga importer, ChapterHistory chapterHistory) {
        this.importer = importer;
        this.chapterHistory = chapterHistory;
    }

    @PostMapping
    ResponseEntity<MangaView> importManga(@RequestBody ImportRequest request) {
        if (request.provider() == null || request.provider().isBlank()
                || request.externalId() == null || request.externalId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "provider and externalId are required");
        }
        try {
            var result = importer.execute(request.provider(), request.externalId());
            var body = view(result.manga());
            return result.created() ? ResponseEntity.created(URI.create("/api/mangas/" + body.id())).body(body)
                    : ResponseEntity.ok(body);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        } catch (ImportManga.NotFound ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider or external manga not found", ex);
        } catch (MangaSearch.Unavailable ex) {
            throw ProviderHttpFailure.response(ex, "Provider unavailable");
        }
    }

    @GetMapping("/{id}")
    MangaView find(@PathVariable long id) {
        if (id < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id must be positive");
        }
        return importer.find(id).map(this::view)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Manga not found"));
    }

    record ImportRequest(String provider, String externalId) {}

    private MangaView view(Manga manga) {
        return new MangaView(manga.id(), manga.reference().provider(), manga.reference().externalId(),
                manga.title(), manga.originalLanguage(), manga.status(), manga.trackingStartedAt(),
                chapterHistory.status(manga.id()), chapterHistory.coverage(manga.id()), new Cover("placeholder", null));
    }

    record MangaView(long id, String provider, String externalId, Map<String, String> title,
                     String originalLanguage, String status, Instant trackingStartedAt,
                     ChapterHistory.Status chapterHistoryStatus, ChapterHistory.Coverage coverage, Cover cover) {}
    record Cover(String kind, String url) {}
}
