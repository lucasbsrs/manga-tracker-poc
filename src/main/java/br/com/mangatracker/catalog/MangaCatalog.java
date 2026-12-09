package br.com.mangatracker.catalog;

import java.time.Instant;
import java.util.Map;
import java.util.List;
import java.util.Optional;

public interface MangaCatalog {
    Optional<Manga> find(long id);

    Optional<Manga> find(ExternalReference reference);

    List<Manga> search(String query, int limit, long offset);

    ImportResult insert(ExternalReference reference, MangaMetadataSource.Metadata metadata, Instant trackingStartedAt);

    record ExternalReference(String provider, String externalId) {}

    record Manga(long id, ExternalReference reference, Map<String, String> title,
                 String originalLanguage, String status, Instant trackingStartedAt) {}

    record ImportResult(Manga manga, boolean created) {}
}
