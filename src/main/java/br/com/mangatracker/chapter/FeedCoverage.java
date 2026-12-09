package br.com.mangatracker.chapter;

import br.com.mangatracker.chapter.ChapterFeed.Page;
import br.com.mangatracker.chapter.ChapterFeed.Publication;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;

/** Tracks evidence of a moving offset window during one scan. */
public final class FeedCoverage {
    private final Set<String> seen = new HashSet<>();
    private final Function<Publication, Instant> timestamp;
    private Integer initialTotal;
    private Instant lastTimestamp;
    private boolean stable = true;

    public FeedCoverage(Function<Publication, Instant> timestamp) {
        this.timestamp = timestamp;
    }

    public void observe(Page page, int offset) {
        if (initialTotal == null) {
            initialTotal = page.total();
        }
        if (initialTotal != page.total() || (page.publications().isEmpty() && offset < page.total())) {
            stable = false;
        }
        for (var publication : page.publications()) {
            if (!seen.add(publication.externalId())) {
                stable = false;
            }
            Instant time = timestamp.apply(publication);
            if (time != null) {
                if (lastTimestamp != null && time.isBefore(lastTimestamp)) {
                    stable = false;
                }
                lastTimestamp = time;
            }
        }
    }

    public boolean stable() {
        return stable;
    }
}
