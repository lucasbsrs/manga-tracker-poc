package br.com.mangatracker.sync.web;

import br.com.mangatracker.chapter.ChapterFeed;
import br.com.mangatracker.chapter.ChapterHistory.PageWrite;
import br.com.mangatracker.chapter.ChapterImportLock;
import br.com.mangatracker.sync.ChapterSynchronization;
import br.com.mangatracker.sync.SyncStore;
import br.com.mangatracker.sync.SyncStore.Target;
import br.com.mangatracker.sync.SyncStore.Trigger;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class ChapterSynchronizationControllerTest {
    @Test
    void acceptsOneManualRunAndSharesTheLockWithTheSchedulerAndHistory() throws Exception {
        var now = Instant.parse("2025-04-02T12:00:00Z");
        var target = new Target(1, "mangadex", "manga", now, now);
        var store = mock(SyncStore.class);
        var feed = mock(ChapterFeed.class);
        when(store.dueTargets(now)).thenReturn(List.of(target));
        when(store.target(1)).thenReturn(Optional.of(target));
        when(store.enqueue(1, now)).thenReturn(Optional.of(2L));
        when(store.startRun(1, Trigger.MANUAL, now, now)).thenReturn(2L);
        var since = now.minus(Duration.ofHours(1));
        when(store.startScan(eq(target), any(), eq(now), eq(Duration.ofHours(1)))).thenReturn(since);
        when(store.commitPage(eq(target), eq(2L), any(), eq(List.of()), eq(0), eq(now), eq(now)))
                .thenReturn(new PageWrite(0, 0, 0, List.of()));
        when(feed.provider()).thenReturn("mangadex");
        when(feed.fetchChanges(eq("manga"), any(), eq(since), eq(100), eq(0)))
                .thenReturn(new ChapterFeed.Page(List.of(), 0));
        var lock = new ChapterImportLock();
        var queue = new ArrayDeque<Runnable>();
        var metrics = new SimpleMeterRegistry();
        try {
            var sync = new ChapterSynchronization(store, lock, List.of(feed), metrics,
                    Clock.fixed(now, ZoneOffset.UTC), queue::add);
            var mvc = MockMvcBuilders.standaloneSetup(new ChapterSynchronizationController(sync)).build();

            mvc.perform(post("/api/mangas/0/sync")).andExpect(status().isBadRequest());
            mvc.perform(post("/api/mangas/99/sync")).andExpect(status().isNotFound());
            assertThat(lock.acquire(1)).isTrue();
            mvc.perform(post("/api/mangas/1/sync")).andExpect(status().isConflict());
            lock.release(1);
            mvc.perform(post("/api/mangas/1/sync")).andExpect(status().isAccepted())
                    .andExpect(header().string("Location", "/api/mangas/1/sync-runs/2"))
                    .andExpect(jsonPath("$.runId").value(2));
            mvc.perform(post("/api/mangas/1/sync")).andExpect(status().isConflict());
            sync.tick();
            assertThat(queue).hasSize(1);
            assertThat(lock.acquire(1)).isFalse();
            verify(store, never()).startRun(anyLong(), any(), any(), any());

            queue.remove().run();

            verify(store).startRun(1, Trigger.MANUAL, now, now);
            verify(store).finish(2, SyncStore.Outcome.COMPLETED, null, now);
            assertThat(lock.acquire(1)).isTrue();
            lock.release(1);
        } finally {
            metrics.close();
        }
    }
}
