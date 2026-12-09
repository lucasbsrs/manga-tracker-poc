package br.com.mangatracker.sync;

import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterHistory.PageWrite;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

public interface SyncStore {
    enum Scan { PUBLISHED, UPDATED, RECONCILE }
    enum Outcome { COMPLETED, PARTIAL, FAILED, DEFERRED }

    List<Target> targets();

    long startRun(long mangaId, Instant startedAt);

    Instant startScan(Target target, Scan scan, Instant cutoff, Duration overlap);

    PageWrite commitPage(Target target, long runId, Scan scan, List<ChapterFeed.Publication> publications,
                         int nextOffset, Instant seenAt, Instant completedThrough);

    void finish(long runId, Outcome outcome, String code, Instant finishedAt);

    record Target(long id, String provider, String externalId, Instant trackingStartedAt, Instant lastFullScanAttemptAt) {}
}
