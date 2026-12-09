package br.com.mangatracker.reading;

import br.com.mangatracker.identity.AccountPrincipal;
import br.com.mangatracker.identity.Accounts;
import br.com.mangatracker.library.Library;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/me/library/{mangaId}")
class ReadingController {
    private final ReadingProgress progress;
    private final Accounts accounts;

    ReadingController(ReadingProgress progress, Accounts accounts) {
        this.progress = progress;
        this.accounts = accounts;
    }

    @PutMapping("/chapters/{chapterId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void mark(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId, @PathVariable long chapterId) {
        progress.mark(principal.id(), mangaId, List.of(chapterId), true);
    }

    @DeleteMapping("/chapters/{chapterId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unmark(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId, @PathVariable long chapterId) {
        progress.mark(principal.id(), mangaId, List.of(chapterId), false);
    }

    @PutMapping("/chapters/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void batch(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId, @RequestBody Batch batch) {
        if (batch.read() == null) {
            throw new ReadingProgress.InvalidBatch();
        }
        progress.mark(principal.id(), mangaId, batch.chapterIds(), batch.read());
    }

    @GetMapping("/pending")
    ReadingProgress.Pending pending(@AuthenticationPrincipal AccountPrincipal principal, @PathVariable long mangaId,
                                    @RequestParam(required = false) String language,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > 10_000) {
            throw new ReadingProgress.InvalidBatch();
        }
        String selected = language == null ? accounts.preferredLanguages(principal.id()).getFirst()
                : language.strip().toLowerCase(Locale.ROOT);
        if (!selected.matches("[a-z]{2,3}(-[a-z0-9]{2,8})?")) {
            throw new ReadingProgress.InvalidBatch();
        }
        return progress.pending(principal.id(), mangaId, selected, page, size);
    }

    @ExceptionHandler(Library.Missing.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void missing() {}

    @ExceptionHandler(ReadingProgress.InvalidBatch.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalidBatch() {}

    record Batch(List<Long> chapterIds, Boolean read) {}
}
