package br.com.mangatracker.chapter;

import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import java.time.Instant;
import java.util.List;

public interface ChapterFeed {
    String provider();

    Page fetchChapters(String mangaExternalId, int limit, int offset);

    Page fetchChanges(String mangaExternalId, Change change, Instant since, int limit, int offset);

    enum Change {
        PUBLISHED, UPDATED;

        public Instant timestamp(Publication publication) {
            return this == PUBLISHED ? publication.publishAt() : publication.updatedAt();
        }
    }

    class TransientFailure extends Unavailable {
        public TransientFailure(String message, Throwable cause) {
            super(message, cause);
        }
    }

    class RateLimited extends Unavailable {
        public RateLimited() {
            super("Provider responded with HTTP 429");
        }
    }

    class RateLimitPaused extends Unavailable {
        public RateLimitPaused() {
            super("Provider requests are suspended by the rate limit");
        }
    }

    class ProviderBlocked extends Unavailable {
        public ProviderBlocked(String message) {
            super(message);
        }
    }

    record Page(List<Publication> publications, int total) {}

    record Publication(String externalId, String volume, String number, String title,
                       String language, Instant publishAt, Instant updatedAt) {}
}
