package br.com.mangatracker.catalog;

import java.util.List;
import java.util.Map;

public interface MangaSearch {
    Page search(String title, int limit, int offset);

    record Page(String provider, List<Manga> data, int limit, int offset, int total) {}

    record Manga(String externalId, Map<String, String> title) {}

    class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }

        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
