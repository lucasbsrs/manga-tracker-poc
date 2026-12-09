package br.com.mangatracker.catalog;

import java.util.Map;
import java.util.Optional;

public interface MangaMetadataSource {
    String provider();

    String canonicalId(String externalId);

    Optional<Metadata> find(String externalId);

    record Metadata(Map<String, String> title, String originalLanguage, String status) {}
}
