package br.com.mangatracker.library;

import br.com.mangatracker.catalog.ImportManga;
import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.catalog.web.ProviderHttpFailure;
import br.com.mangatracker.identity.AccountPrincipal;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/me/library")
class LibraryController {
    private final Library library;
    private final ImportManga importer;

    LibraryController(Library library, ImportManga importer) {
        this.library = library;
        this.importer = importer;
    }

    @PostMapping
    ResponseEntity<Library.Followed> follow(@AuthenticationPrincipal AccountPrincipal principal,
                                            @RequestBody Reference request) {
        long mangaId = resolve(request);
        var result = library.follow(principal.id(), mangaId);
        return ResponseEntity.status(pending(result.historyJob()) ? HttpStatus.ACCEPTED : HttpStatus.OK).body(result);
    }

    @GetMapping("/{mangaId}/history-job")
    HistoryJobs.Job job(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId) {
        return library.job(principal.id(), mangaId);
    }

    @PostMapping("/{mangaId}/history-job/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    HistoryJobs.Job retry(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId) {
        return library.retry(principal.id(), mangaId);
    }

    @GetMapping
    Library.Page list(@AuthenticationPrincipal AccountPrincipal principal,
                      @RequestParam(required = false) Library.Status status,
                      @RequestParam(defaultValue = "0") int page,
                      @RequestParam(defaultValue = "20") int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid pagination");
        }
        return library.list(principal.id(), status, page, size);
    }

    @GetMapping("/{mangaId}")
    Library.Entry find(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId) {
        return library.find(principal.id(), mangaId);
    }

    @PatchMapping("/{mangaId}")
    Library.Entry update(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId,
                         @RequestBody StatusUpdate request) {
        if (request.status() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status is required");
        }
        return library.update(principal.id(), mangaId, request.status());
    }

    @DeleteMapping("/{mangaId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unfollow(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId) {
        library.unfollow(principal.id(), mangaId);
    }

    @ExceptionHandler({Library.Missing.class, ImportManga.NotFound.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void missing() {}

    @ExceptionHandler(Library.RetryUnavailable.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void retryUnavailable() {}

    private long resolve(Reference reference) {
        if (reference.mangaId() != null && reference.mangaId() > 0
                && reference.provider() == null && reference.externalId() == null) {
            return reference.mangaId();
        }
        if (reference.mangaId() == null && "mangadex".equals(reference.provider()) && reference.externalId() != null) {
            try {
                return importer.execute(reference.provider(), reference.externalId()).manga().id();
            } catch (Unavailable ex) {
                throw ProviderHttpFailure.response(ex, "Provider unavailable");
            } catch (IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid external reference", ex);
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected mangaId or external reference");
    }

    private static boolean pending(HistoryJobs.Job job) {
        return "PENDING".equals(job.status()) || "RUNNING".equals(job.status());
    }

    record Reference(Long mangaId, String provider, String externalId) {}
    record StatusUpdate(Library.Status status) {}
}
