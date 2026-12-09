package br.com.mangatracker.catalog.web;

import br.com.mangatracker.catalog.MangaSearch;
import br.com.mangatracker.catalog.CatalogSearch;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class MangaSearchController {
    private final CatalogSearch search;

    MangaSearchController(CatalogSearch search) {
        this.search = search;
    }

    @GetMapping("/api/providers/{provider}/manga")
    MangaSearch.Page search(
            @PathVariable String provider,
            @RequestParam String title,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        if (!"mangadex".equals(provider)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (title.isBlank() || title.length() > 120 || limit < 1 || limit > 100 || offset < 0 || offset > 10_000 - limit) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid search parameters");
        }
        try {
            return search.external(title.strip(), limit, offset);
        } catch (MangaSearch.Unavailable ex) {
            throw ProviderHttpFailure.response(ex, "MangaDex unavailable");
        }
    }

    @GetMapping("/api/catalog/search")
    CatalogSearch.Page catalog(@RequestParam String q, @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "20") int size,
                               @RequestParam(defaultValue = "local") String source) {
        if (q.isBlank() || q.length() > 120 || page < 0 || size < 1 || size > 100
                || (long) page * size > 10_000 - size) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid search parameters");
        }
        try {
            return switch (source) {
                case "local" -> search.local(q.strip(), page, size);
                case "external" -> search.externalPage(q.strip(), page, size);
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid search source");
            };
        } catch (MangaSearch.Unavailable ex) {
            throw ProviderHttpFailure.response(ex, "MangaDex unavailable");
        }
    }
}
