package br.com.mangatracker.sync;

import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterFeed.Change;
import br.com.mangatracker.chapter.ChapterHistory.PageWrite;
import br.com.mangatracker.chapter.ChapterImportLock;
import br.com.mangatracker.sync.SyncStore.Scan;
import br.com.mangatracker.sync.SyncStore.Target;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ChapterSynchronizationPolicyTest {
    @ParameterizedTest
    @NullSource
    @EnumSource(value = Scan.class, names = {"PUBLISHED", "UPDATED"})
    void reconcilesWhenDueEvenAfterAnIncrementalFailure(Scan failingQuery) {
        Instant now = Instant.parse("2025-04-02T12:00:00Z");
        Instant trackingStarted = now.minus(Duration.ofDays(2));
        Instant lowerBound = now.minus(Duration.ofHours(1));
        var target = new Target(1, "mangadex", "manga", trackingStarted, trackingStarted);
        var feed = mock(ChapterFeed.class);
        when(feed.provider()).thenReturn(target.provider());
        var store = mock(SyncStore.class);
        when(store.targets()).thenReturn(List.of(target));
        when(store.startRun(1, SyncStore.Trigger.SCHEDULED, now, now)).thenReturn(2L);
        when(store.startScan(eq(target), any(), eq(now), eq(Duration.ofHours(1)))).thenReturn(lowerBound);
        when(store.commitPage(eq(target), eq(2L), any(), anyList(), anyInt(), eq(now), eq(now)))
                .thenReturn(new PageWrite(0, 0, 0, List.of()));
        when(feed.fetchChanges(eq("manga"), any(), eq(lowerBound), eq(100), eq(0))).thenAnswer(invocation -> {
            Change change = invocation.getArgument(1);
            if (failingQuery != null && failingQuery.name().equals(change.name())) {
                throw new Unavailable("Invalid response");
            }
            return new ChapterFeed.Page(List.of(), 0);
        });
        var olderPublication = new ChapterFeed.Publication("earlier", null, "1", null,
                "en", now.minus(Duration.ofHours(6)), null);
        when(feed.fetchChapters("manga", 100, 0)).thenReturn(new ChapterFeed.Page(List.of(olderPublication), 1));

        var lock = new ChapterImportLock();
        var metrics = new SimpleMeterRegistry();
        try {
            var sync = new ChapterSynchronization(store, lock, List.of(feed), metrics,
                    Clock.fixed(now, ZoneOffset.UTC), Runnable::run);
            // The constructor reads the provider code to register the feed.
            clearInvocations(feed);
            lock.acquire(1);
            sync.tick();
            verifyNoInteractions(feed);

            lock.release(1);
            sync.tick();
        } finally {
            metrics.close();
        }

        verify(store).commitPage(target, 2L, Scan.RECONCILE, List.of(olderPublication), 1, now, now);
        if (failingQuery == null) {
            verify(store).finish(2L, SyncStore.Outcome.COMPLETED, null, now);
        } else {
            var successfulQuery = failingQuery == Scan.PUBLISHED ? Scan.UPDATED : Scan.PUBLISHED;
            verify(store, never()).commitPage(eq(target), eq(2L), eq(failingQuery), anyList(), anyInt(), any(), any());
            verify(store).commitPage(target, 2L, successfulQuery, List.of(), 0, now, now);
            verify(store).finish(2L, SyncStore.Outcome.FAILED, "PROVIDER_UNAVAILABLE", now);
        }
    }

    @ParameterizedTest
    @EnumSource(value = Scan.class, names = {"PUBLISHED", "UPDATED"})
    void doesNotStartOtherQueriesAfterProviderBlock(Scan blockedQuery) {
        Instant now = Instant.parse("2025-04-02T12:00:00Z");
        Instant trackingStarted = now.minus(Duration.ofDays(2));
        var target = new Target(1, "mangadex", "manga", trackingStarted, trackingStarted);
        var feed = mock(ChapterFeed.class);
        when(feed.provider()).thenReturn(target.provider());
        var store = mock(SyncStore.class);
        when(store.targets()).thenReturn(List.of(target));
        when(store.startRun(1, SyncStore.Trigger.SCHEDULED, now, now)).thenReturn(2L);
        when(store.startScan(eq(target), any(), eq(now), eq(Duration.ofHours(1)))).thenReturn(trackingStarted);
        when(store.commitPage(target, 2L, Scan.PUBLISHED, List.of(), 0, now, now))
                .thenReturn(new PageWrite(0, 0, 0, List.of()));
        when(feed.fetchChanges(eq("manga"), any(), eq(trackingStarted), eq(100), eq(0))).thenAnswer(invocation -> {
            Change change = invocation.getArgument(1);
            if (blockedQuery.name().equals(change.name())) {
                throw new ChapterFeed.ProviderBlocked("Provider access blocked");
            }
            return new ChapterFeed.Page(List.of(), 0);
        });
        var metrics = new SimpleMeterRegistry();
        try {
            new ChapterSynchronization(store, new ChapterImportLock(), List.of(feed), metrics,
                    Clock.fixed(now, ZoneOffset.UTC), Runnable::run).tick();
        } finally {
            metrics.close();
        }

        if (blockedQuery == Scan.PUBLISHED) {
            verify(store, never()).startScan(target, Scan.UPDATED, now, Duration.ofHours(1));
        }
        verify(store, never()).startScan(target, Scan.RECONCILE, now, Duration.ofHours(1));
        verify(store).finish(2L, SyncStore.Outcome.FAILED, "PROVIDER_UNAVAILABLE", now);
    }
}
