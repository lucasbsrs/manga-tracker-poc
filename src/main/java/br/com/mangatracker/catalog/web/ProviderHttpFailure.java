package br.com.mangatracker.catalog.web;

import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.chapter.ChapterFeed.ProviderCooldown;
import br.com.mangatracker.chapter.ChapterFeed.ServiceCooldown;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class ProviderHttpFailure {
    private ProviderHttpFailure() {}

    public static ResponseStatusException response(Unavailable failure, String reason) {
        if (!(failure instanceof ProviderCooldown cooldown)) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, reason, failure);
        }
        var status = cooldown instanceof ServiceCooldown ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.TOO_MANY_REQUESTS;
        return new ResponseStatusException(status, cooldown.getMessage(), cooldown) {
            @Override
            public HttpHeaders getHeaders() {
                Duration remaining = Duration.between(Instant.now(), cooldown.retryAt());
                long seconds = Math.max(0, remaining.getSeconds() + (remaining.getNano() == 0 ? 0 : 1));
                var headers = new HttpHeaders();
                headers.set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
                return headers;
            }
        };
    }
}
