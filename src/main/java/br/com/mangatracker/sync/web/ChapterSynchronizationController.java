package br.com.mangatracker.sync.web;

import br.com.mangatracker.catalog.ImportManga.NotFound;
import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.sync.ChapterSynchronization;
import br.com.mangatracker.sync.SyncStore.Cadence;
import br.com.mangatracker.sync.SyncStore.Run;
import br.com.mangatracker.sync.SyncStore.Tracking;
import java.util.List;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class ChapterSynchronizationController {
    private final ChapterSynchronization synchronization;

    ChapterSynchronizationController(ChapterSynchronization synchronization) {
        this.synchronization = synchronization;
    }

    @PostMapping("/api/mangas/{mangaId}/sync")
    ResponseEntity<AcceptedRun> request(@PathVariable long mangaId) {
        requirePositive(mangaId);
        try {
            long runId = synchronization.request(mangaId);
            var statusUrl = URI.create("/api/mangas/" + mangaId + "/sync-runs/" + runId);
            return ResponseEntity.accepted().location(statusUrl).body(new AcceptedRun(runId, statusUrl));
        } catch (ChapterSynchronization.AlreadyRunning ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chapter operation already queued or running", ex);
        } catch (Unavailable ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), ex);
        }
    }

    @GetMapping("/api/mangas/{mangaId}/sync-runs/{runId}")
    Run run(@PathVariable long mangaId, @PathVariable long runId) {
        requirePositive(mangaId);
        if (runId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Run ID must be positive");
        }
        return synchronization.run(mangaId, runId);
    }

    @GetMapping("/api/mangas/{mangaId}/sync-runs")
    RunPage history(@PathVariable long mangaId, @RequestParam(defaultValue = "20") int limit,
                    @RequestParam(defaultValue = "0") int offset) {
        requirePositive(mangaId);
        if (limit < 1 || limit > 100 || offset < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid pagination");
        }
        return new RunPage(synchronization.history(mangaId, limit, offset), limit, offset);
    }

    @GetMapping("/api/mangas/{mangaId}/tracking")
    Tracking tracking(@PathVariable long mangaId) {
        requirePositive(mangaId);
        return synchronization.tracking(mangaId);
    }

    @PutMapping("/api/mangas/{mangaId}/tracking")
    Tracking configureTracking(@PathVariable long mangaId, @RequestBody TrackingRequest request) {
        requirePositive(mangaId);
        if (request.enabled() == null || request.cadence() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enabled and cadence are required");
        }
        return synchronization.configureTracking(mangaId, request.enabled(), request.cadence());
    }

    @ExceptionHandler(NotFound.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void notFound() {}

    private static void requirePositive(long mangaId) {
        if (mangaId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Manga ID must be positive");
        }
    }

    record RunPage(List<Run> data, int limit, int offset) {}
    record AcceptedRun(long runId, URI statusUrl) {}
    record TrackingRequest(Boolean enabled, Cadence cadence) {}
}
