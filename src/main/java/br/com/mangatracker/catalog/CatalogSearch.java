package br.com.mangatracker.catalog;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class CatalogSearch {
    private final MangaCatalog catalog;
    private final MangaSearch provider;
    private final Cache<Request, MangaSearch.Page> cache = Caffeine.newBuilder()
            .maximumSize(512).expireAfterWrite(Duration.ofMinutes(5)).build();

    public CatalogSearch(MangaCatalog catalog, MangaSearch provider) {
        this.catalog = catalog;
        this.provider = provider;
    }

    public Page local(String query, int page, int size) {
        var manga = catalog.search(query, size + 1, (long) page * size);
        return new Page("local", manga.stream().limit(size)
                .map(work -> new Result(work.id(), work.reference().provider(), work.reference().externalId(), work.title()))
                .toList(), page, size, manga.size() > size);
    }

    public MangaSearch.Page external(String query, int limit, int offset) {
        return cache.get(new Request(query, limit, offset), key -> provider.search(key.query(), key.limit(), key.offset()));
    }

    public Page externalPage(String query, int page, int size) {
        int offset = Math.toIntExact((long) page * size);
        var found = external(query, size, offset);
        return new Page("external", found.data().stream()
                .map(work -> new Result(null, found.provider(), work.externalId(), work.title())).toList(),
                page, size, offset + found.data().size() < Math.min(found.total(), 10_000));
    }

    private record Request(String query, int limit, int offset) {}
    public record Result(Long id, String provider, String externalId, Map<String, String> title) {}
    public record Page(String source, List<Result> data, int page, int size, boolean hasMore) {}
}
