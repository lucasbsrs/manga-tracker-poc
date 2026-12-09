package br.com.mangatracker.sync;

import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterHistory.PageWrite;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface SyncStore {
    enum Scan { PUBLISHED, UPDATED, RECONCILE }
    enum Outcome { COMPLETED, PARTIAL, FAILED, DEFERRED }
    enum Trigger { SCHEDULED, MANUAL }

    List<Target> targets();

    Optional<Target> target(long mangaId);

    List<Run> runs(long mangaId, int limit, int offset);

    long startRun(long mangaId, Trigger trigger, Instant requestedAt, Instant startedAt);

    Instant startScan(Target target, Scan scan, Instant cutoff, Duration overlap);

    PageWrite commitPage(Target target, long runId, Scan scan, List<ChapterFeed.Publication> publications,
                         int nextOffset, Instant seenAt, Instant completedThrough);

    void finish(long runId, Outcome outcome, String code, Instant finishedAt);

    record Target(long id, String provider, String externalId, Instant trackingStartedAt, Instant lastFullScanAttemptAt) {}

    record Run(long id, String trigger, String type, String status, Instant requestedAt, Instant startedAt,
               Instant finishedAt, Long durationMillis, int pagesProcessed, int publicationsInserted,
               int publicationsUpdated, String resultCode) {}
}
