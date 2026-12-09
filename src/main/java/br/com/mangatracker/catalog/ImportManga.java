package br.com.mangatracker.catalog;

import br.com.mangatracker.catalog.MangaCatalog.ExternalReference;
import br.com.mangatracker.catalog.MangaCatalog.ImportResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.springframework.stereotype.Service;

@Service
public class ImportManga {
    private final MangaCatalog catalog;
    private final List<MangaMetadataSource> sources;
    private final List<Object> importLocks = IntStream.range(0, 64).mapToObj(ignored -> new Object()).toList();

    public ImportManga(MangaCatalog catalog, List<MangaMetadataSource> sources) {
        this.catalog = catalog;
        this.sources = List.copyOf(sources);
    }

    public ImportResult execute(String provider, String externalId) {
        var source = sources.stream()
                .filter(candidate -> candidate.provider().equals(provider))
                .findFirst()
                .orElseThrow(NotFound::new);
        var reference = new ExternalReference(provider, source.canonicalId(externalId));

        // Coalesce overlapping requests for the same reference before consuming the provider's request budget.
        synchronized (importLocks.get(Math.floorMod(reference.hashCode(), importLocks.size()))) {
            return catalog.find(reference)
                    .map(manga -> new ImportResult(manga, false))
                    .orElseGet(() -> {
                        var metadata = source.find(reference.externalId()).orElseThrow(NotFound::new);
                        return catalog.insert(reference, metadata, Instant.now());
                    });
        }
    }

    public Optional<MangaCatalog.Manga> find(long id) {
        return catalog.find(id);
    }

    public static class NotFound extends RuntimeException {}
}
