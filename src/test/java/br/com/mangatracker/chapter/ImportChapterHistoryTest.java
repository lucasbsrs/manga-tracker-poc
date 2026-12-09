package br.com.mangatracker.chapter;

import br.com.mangatracker.catalog.MangaCatalog;
import br.com.mangatracker.chapter.ChapterHistory.Status;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImportChapterHistoryTest {
    @Test
    void stopsAtProviderLimitAndPersistsPartialCoverage() {
        var catalog = mock(MangaCatalog.class);
        var history = mock(ChapterHistory.class);
        var feed = mock(ChapterFeed.class);
        var reference = new MangaCatalog.ExternalReference("mangadex", "manga");
        when(catalog.find(1)).thenReturn(Optional.of(new MangaCatalog.Manga(1, reference, Map.of(),
                null, null, Instant.EPOCH)));
        when(feed.provider()).thenReturn("mangadex");
        when(feed.fetchChapters(eq("manga"), eq(100), anyInt()))
                .thenAnswer(invocation -> {
                    int offset = invocation.getArgument(2);
                    var publications = IntStream.range(offset, offset + 100)
                            .mapToObj(index -> new ChapterFeed.Publication("chapter-" + index, null, "1",
                                    null, "en", null, null)).toList();
                    return new ChapterFeed.Page(publications, 10_001);
                });

        var result = new ImportChapterHistory(catalog, history, List.of(feed), new ChapterImportLock()).execute(1);

        assertThat(result).isEqualTo(new ImportChapterHistory.Result(Status.PARTIAL, 10_000));
        verify(feed, times(100)).fetchChapters(eq("manga"), eq(100), anyInt());
        verify(feed).fetchChapters("manga", 100, 9_900);
        verify(history).savePage(eq(1L), eq("mangadex"), any(), eq(10_000), eq(Status.PARTIAL), any());
    }
}
