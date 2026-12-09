package br.com.mangatracker.chapter;

import br.com.mangatracker.catalog.ImportManga.NotFound;
import br.com.mangatracker.catalog.MangaCatalog;
import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.chapter.ChapterHistory.Status;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ImportChapterHistory {
    private static final int PAGE_SIZE = 100;
    private static final int MAX_RESULTS = 10_000;

    private final MangaCatalog catalog;
    private final ChapterHistory history;
    private final List<ChapterFeed> feeds;
    private final ChapterImportLock lock;

    public ImportChapterHistory(MangaCatalog catalog, ChapterHistory history, List<ChapterFeed> feeds,
                                ChapterImportLock lock) {
        this.catalog = catalog;
        this.history = history;
        this.feeds = List.copyOf(feeds);
        this.lock = lock;
    }

    public Result execute(long mangaId) {
        var reference = catalog.find(mangaId).orElseThrow(NotFound::new).reference();
        var feed = feeds.stream().filter(source -> source.provider().equals(reference.provider()))
                .findFirst().orElseThrow(NotFound::new);
        if (!lock.acquire(mangaId)) {
            throw new AlreadyRunning();
        }
        try {
            var cutoff = Instant.now();
            history.start(mangaId, cutoff);
            try {
                return importPages(mangaId, feed, reference.externalId(), cutoff);
            } catch (RuntimeException ex) {
                try {
                    history.fail(mangaId);
                } catch (RuntimeException failure) {
                    ex.addSuppressed(failure);
                }
                throw ex;
            }
        } finally {
            lock.release(mangaId);
        }
    }

    private Result importPages(long mangaId, ChapterFeed feed, String externalId, Instant cutoff) {
        int offset = 0;
        Status status = Status.RUNNING;
        while (status == Status.RUNNING) {
            int limit = Math.min(PAGE_SIZE, MAX_RESULTS - offset);
            var page = feed.fetchChapters(externalId, limit, offset);
            int nextOffset = offset + page.publications().size();
            if (page.publications().isEmpty() && offset < page.total()) {
                throw new Unavailable("Chapter feed ended before its reported total");
            }
            if (nextOffset >= page.total()) {
                status = Status.COMPLETED;
            } else if (nextOffset >= MAX_RESULTS) {
                status = Status.PARTIAL;
            }
            var available = page.publications().stream()
                    .filter(publication -> publication.publishAt() == null || !publication.publishAt().isAfter(cutoff))
                    .toList();
            history.savePage(mangaId, feed.provider(), available, nextOffset, status, Instant.now());
            offset = nextOffset;
        }
        return new Result(status, offset);
    }

    public List<ChapterHistory.Chapter> find(long mangaId, Long chapterId, String language, int limit, int offset) {
        catalog.find(mangaId).orElseThrow(NotFound::new);
        return history.find(mangaId, chapterId, language, limit, offset);
    }

    public record Result(Status status, int processedEntries) {}

    public static class AlreadyRunning extends RuntimeException {}
}
