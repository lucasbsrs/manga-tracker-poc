package br.com.mangatracker.chapter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public interface ChapterHistory {
    enum Status { NOT_STARTED, RUNNING, COMPLETED, PARTIAL, FAILED }

    Status status(long mangaId);

    Coverage coverage(long mangaId);

    void start(long mangaId, Instant cutoff);

    void savePage(long mangaId, String provider, List<ChapterFeed.Publication> publications,
                  int nextOffset, Status status, Instant seenAt);

    void fail(long mangaId);

    PageWrite savePublications(long mangaId, String provider, List<ChapterFeed.Publication> publications,
                               Instant seenAt, Instant trackingStartedAt);

    List<Chapter> find(long mangaId, Long chapterId, String language, int limit, int offset);

    record Chapter(long id, String volume, String number, List<Publication> publications) {}
    record LanguageCoverage(String language, long knownChapters, long publications) {}
    record Coverage(long knownChapters, long publications, Long officialTotal, List<LanguageCoverage> languages) {}

    record Publication(long id, String provider, String externalId, String title, String language,
                       Instant publishAt, Instant updatedAt, Instant firstSeenAt, BigDecimal detectionDelaySeconds) {}

    record PageWrite(int inserted, int updated, int invalidDelays, List<Double> detectionDelays) {}
}
