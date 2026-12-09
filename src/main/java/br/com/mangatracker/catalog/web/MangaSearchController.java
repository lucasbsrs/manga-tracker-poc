package br.com.mangatracker.catalog.web;

import br.com.mangatracker.catalog.MangaSearch;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class MangaSearchController {
    private final MangaSearch search;

    MangaSearchController(MangaSearch search) {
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
        if (title.isBlank() || limit < 1 || limit > 100 || offset < 0 || offset > 10_000 - limit) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid search parameters");
        }
        try {
            return search.search(title.strip(), limit, offset);
        } catch (MangaSearch.Unavailable ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "MangaDex unavailable", ex);
        }
    }
}
