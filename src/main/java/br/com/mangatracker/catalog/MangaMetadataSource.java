package br.com.mangatracker.catalog;

import java.util.Map;
import java.util.List;
import java.util.Optional;

public interface MangaMetadataSource {
    String provider();

    String canonicalId(String externalId);

    Optional<Metadata> find(String externalId);

    record Metadata(Map<String, String> title, String originalLanguage, String status, List<String> alternateTitles) {
        public Metadata(Map<String, String> title, String originalLanguage, String status) {
            this(title, originalLanguage, status, List.of());
        }
    }
}
