package br.com.mangatracker.chapter;

import java.time.Instant;

public interface ReleaseNotificationSink {
    void recordRelease(long mangaId, long chapterId, String language, Instant publishedAt, Instant observedAt);
}
