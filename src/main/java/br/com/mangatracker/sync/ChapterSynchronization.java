package br.com.mangatracker.sync;

import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.catalog.ImportManga.NotFound;
import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterFeed.Change;
import br.com.mangatracker.chapter.ChapterFeed.ProviderBlocked;
import br.com.mangatracker.chapter.ChapterFeed.ProviderCooldown;
import br.com.mangatracker.chapter.ChapterFeed.RateLimitPaused;
import br.com.mangatracker.chapter.ChapterFeed.RateLimited;
import br.com.mangatracker.chapter.ChapterFeed.ServiceCooldown;
import br.com.mangatracker.chapter.ChapterFeed.TransientFailure;
import br.com.mangatracker.chapter.ChapterImportLock;
import br.com.mangatracker.chapter.ChapterHistory.PageWrite;
import br.com.mangatracker.chapter.FeedCoverage;
import br.com.mangatracker.sync.SyncStore.Outcome;
import br.com.mangatracker.sync.SyncStore.QueueSnapshot;
import br.com.mangatracker.sync.SyncStore.Cadence;
import br.com.mangatracker.sync.SyncStore.Run;
import br.com.mangatracker.sync.SyncStore.Scan;
import br.com.mangatracker.sync.SyncStore.Target;
import br.com.mangatracker.sync.SyncStore.Trigger;
import br.com.mangatracker.sync.SyncStore.Tracking;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.ToDoubleFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

@Component
public class ChapterSynchronization {
    private static final Logger log = LoggerFactory.getLogger(ChapterSynchronization.class);
    private static final Duration OVERLAP = Duration.ofHours(1);
    private static final Duration RECONCILIATION_INTERVAL = Duration.ofDays(1);
    private static final int PAGE_SIZE = 100;
    private static final int RESULT_LIMIT = 10_000;
    private static final int MAX_ATTEMPTS = 3;
    private static final long SCHEDULER_LOCK = ChapterImportLock.SCHEDULER_KEY;

    private final SyncStore store;
    private final ChapterImportLock lock;
    private final Map<String, ChapterFeed> feeds;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final TaskExecutor worker;
    private volatile QueueSnapshot queue = new QueueSnapshot(0, 0, 0, 0, 0);

    public ChapterSynchronization(SyncStore store, ChapterImportLock lock, List<ChapterFeed> feeds,
                                  MeterRegistry metrics, Clock clock,
                                  @Qualifier("chapterSyncScheduler") TaskExecutor worker) {
        this.store = store;
        this.lock = lock;
        this.feeds = feeds.stream().collect(Collectors.toUnmodifiableMap(ChapterFeed::provider, Function.identity()));
        this.metrics = metrics;
        this.clock = clock;
        this.worker = worker;
        Gauge.builder("tracker.sync.queue.due", this, sync -> sync.queue.dueWorks()).register(metrics);
        Gauge.builder("tracker.sync.queue.oldest.seconds", this, sync -> sync.queue.oldestDueSeconds())
                .baseUnit("seconds").register(metrics);
        ageGauge("PUBLISHED", QueueSnapshot::publishedAgeSeconds);
        ageGauge("UPDATED", QueueSnapshot::updatedAgeSeconds);
        ageGauge("RECONCILE", QueueSnapshot::reconciliationAgeSeconds);
    }

    @Scheduled(fixedRateString = "${tracker.sync.poll-interval:PT1M}",
            initialDelayString = "${tracker.sync.initial-delay:PT15M}", scheduler = "chapterSyncScheduler")
    public void tick() {
        if (!lock.acquire(SCHEDULER_LOCK)) {
            return;
        }
        var sample = Timer.start(metrics);
        try {
            runScheduled();
        } finally {
            try {
                var snapshot = store.queueSnapshot(clock.instant());
                if (snapshot != null) {
                    queue = snapshot;
                }
            } finally {
                sample.stop(metrics.timer("tracker.sync.cycle.duration"));
                lock.release(SCHEDULER_LOCK);
            }
        }
    }

    private void ageGauge(String query, ToDoubleFunction<QueueSnapshot> age) {
        Gauge.builder("tracker.sync.checkpoint.age.seconds", this, sync -> age.applyAsDouble(sync.queue))
                .tag("query", query).baseUnit("seconds").register(metrics);
    }

    private void runScheduled() {
        for (var target : store.dueTargets(clock.instant())) {
            var feed = feeds.get(target.provider());
            if (feed == null || !lock.acquire(target.id())) {
                continue;
            }
            runLocked(target, feed, Trigger.SCHEDULED, null);
        }
    }

    public long request(long mangaId) {
        var target = store.target(mangaId).orElseThrow(NotFound::new);
        var feed = feeds.get(target.provider());
        if (feed == null) {
            throw new Unavailable("Chapter provider unavailable");
        }
        Instant requestedAt = clock.instant();
        if (!lock.acquire(mangaId)) {
            throw new AlreadyRunning();
        }
        boolean submitted = false;
        try {
            long runId = store.enqueue(mangaId, requestedAt).orElseThrow(AlreadyRunning::new);
            try {
                worker.execute(() -> runManual(target, feed, requestedAt));
                submitted = true;
            } catch (RejectedExecutionException ex) {
                log.warn("Manual synchronization for manga {} remains queued for the next cycle", mangaId);
            }
            return runId;
        } finally {
            if (!submitted) {
                lock.release(mangaId);
            }
        }
    }

    private void runManual(Target target, ChapterFeed feed, Instant requestedAt) {
        try {
            if (lock.acquire(SCHEDULER_LOCK)) {
                try {
                    synchronize(target, feed, Trigger.MANUAL, requestedAt);
                } finally {
                    lock.release(SCHEDULER_LOCK);
                }
            }
        } catch (RuntimeException ex) {
            log.error("Unable to run manual chapter synchronization for manga {}", target.id(), ex);
        } finally {
            lock.release(target.id());
        }
    }

    public List<Run> history(long mangaId, int limit, int offset) {
        store.target(mangaId).orElseThrow(NotFound::new);
        return store.runs(mangaId, limit, offset);
    }

    public Run run(long mangaId, long runId) {
        return store.run(mangaId, runId).orElseThrow(NotFound::new);
    }

    public Tracking tracking(long mangaId) {
        return store.tracking(mangaId).orElseThrow(NotFound::new);
    }

    public Tracking configureTracking(long mangaId, boolean enabled, Cadence cadence) {
        return store.configureTracking(mangaId, enabled, cadence, clock.instant()).orElseThrow(NotFound::new);
    }

    private void runLocked(Target target, ChapterFeed feed, Trigger trigger, Instant requestedAt) {
        try {
            synchronize(target, feed, trigger, requestedAt);
        } catch (RuntimeException ex) {
            log.error("Unable to record chapter synchronization for manga {}", target.id(), ex);
        } finally {
            lock.release(target.id());
        }
    }

    private void synchronize(Target target, ChapterFeed feed, Trigger trigger, Instant requestedAt) {
        Instant cutoff = clock.instant();
        long runId = store.startRun(target.id(), trigger, requestedAt == null ? cutoff : requestedAt, cutoff);
        var timer = Timer.start(metrics);
        Outcome outcome = Outcome.COMPLETED;
        String code = null;
        try {
            for (Scan query : Scan.values()) {
                if (query == Scan.RECONCILE
                        && target.lastFullScanAttemptAt().plus(RECONCILIATION_INTERVAL).isAfter(cutoff)) {
                    continue;
                }
                try {
                    String partial = scan(target, runId, feed, query, cutoff);
                    if (partial != null && (outcome == Outcome.COMPLETED
                            || (outcome == Outcome.PARTIAL && "PROVIDER_FEED_CHANGED".equals(partial)))) {
                        outcome = Outcome.PARTIAL;
                        code = partial;
                    }
                } catch (ProviderCooldown | ProviderBlocked ex) {
                    throw ex;
                } catch (RuntimeException ex) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    if (outcome != Outcome.FAILED) {
                        outcome = Outcome.FAILED;
                        code = ex instanceof Unavailable ? "PROVIDER_UNAVAILABLE" : "SYNC_ERROR";
                    }
                    log.warn("Chapter synchronization query {} failed for manga {}, run {}",
                            query, target.id(), runId, ex);
                }
            }
        } catch (RateLimited ex) {
            outcome = Outcome.DEFERRED;
            code = "RATE_LIMITED";
            counter("tracker.sync.rate.limited", target.provider()).increment();
        } catch (RateLimitPaused ex) {
            outcome = Outcome.DEFERRED;
            code = "RATE_LIMIT_PAUSE_ACTIVE";
        } catch (ServiceCooldown ex) {
            outcome = Outcome.DEFERRED;
            code = "PROVIDER_RETRY_AFTER";
        } catch (RuntimeException ex) {
            outcome = Outcome.FAILED;
            code = ex instanceof Unavailable ? "PROVIDER_UNAVAILABLE" : "SYNC_ERROR";
            log.warn("Chapter synchronization failed for manga {}, run {}", target.id(), runId, ex);
        }
        store.finish(runId, outcome, code, clock.instant());
        timer.stop(Timer.builder("tracker.sync.duration").tags("provider", target.provider(),
                "outcome", outcome.name()).register(metrics));
        metrics.counter("tracker.sync.runs", "provider", target.provider(), "outcome", outcome.name()).increment();
        log.info("Chapter synchronization {} for manga {}, run {}", outcome, target.id(), runId);
    }

    public static class AlreadyRunning extends RuntimeException {}

    private String scan(Target target, long runId, ChapterFeed feed, Scan scan, Instant cutoff) {
        Instant start = store.startScan(target, scan, cutoff, OVERLAP);
        Change change = scan == Scan.UPDATED ? Change.UPDATED : Change.PUBLISHED;
        var coverage = new FeedCoverage(change::timestamp);
        int offset = 0;
        while (offset < RESULT_LIMIT) {
            int limit = Math.min(PAGE_SIZE, RESULT_LIMIT - offset);
            var page = fetch(target, feed, scan, change, start, limit, offset);
            coverage.observe(page, offset);
            int nextOffset = offset + page.publications().size();
            boolean pastCutoff = page.publications().stream().anyMatch(item -> after(change.timestamp(item), cutoff));
            boolean end = page.publications().isEmpty() || nextOffset >= page.total()
                    || (pastCutoff && coverage.stable());
            var eligible = page.publications().stream()
                    .filter(item -> !after(change.timestamp(item), cutoff) && !after(item.publishAt(), cutoff))
                    .toList();
            var written = store.commitPage(target, runId, scan, eligible, nextOffset, clock.instant(),
                    end && coverage.stable() ? cutoff : null);
            recordPage(target, written);
            if (end) {
                return coverage.stable() ? null : "PROVIDER_FEED_CHANGED";
            }
            offset = nextOffset;
        }
        return coverage.stable() ? "PROVIDER_RESULT_LIMIT" : "PROVIDER_FEED_CHANGED";
    }

    private ChapterFeed.Page fetch(Target target, ChapterFeed feed, Scan scan, Change change,
                                   Instant start, int limit, int offset) {
        for (int attempt = 1; ; attempt++) {
            try {
                return scan == Scan.RECONCILE ? feed.fetchChapters(target.externalId(), limit, offset)
                        : feed.fetchChanges(target.externalId(), change, start, limit, offset);
            } catch (TransientFailure ex) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw ex;
                }
                counter("tracker.sync.retries", target.provider()).increment();
                try {
                    long jitter = ThreadLocalRandom.current().nextLong(251);
                    Thread.sleep(Duration.ofMillis(500L * attempt + jitter));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new Unavailable("Synchronization interrupted during retry", interrupted);
                }
            }
        }
    }

    private void recordPage(Target target, PageWrite written) {
        String provider = target.provider();
        counter("tracker.sync.pages", provider).increment();
        counter("tracker.sync.publications.inserted", provider).increment(written.inserted());
        counter("tracker.sync.publications.updated", provider).increment(written.updated());
        counter("tracker.sync.detection.invalid", provider).increment(written.invalidDelays());
        if (!written.detectionDelays().isEmpty()) {
            var timer = Timer.builder("tracker.sync.detection.delay").tag("provider", provider)
                    .publishPercentileHistogram().register(metrics);
            written.detectionDelays().forEach(delay -> timer.record(Math.round(delay * 1_000), TimeUnit.MILLISECONDS));
        }
    }

    private Counter counter(String name, String provider) {
        return metrics.counter(name, "provider", provider);
    }

    private static boolean after(Instant instant, Instant cutoff) {
        return instant != null && instant.isAfter(cutoff);
    }
}
