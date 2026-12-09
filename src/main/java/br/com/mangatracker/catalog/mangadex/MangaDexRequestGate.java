package br.com.mangatracker.catalog.mangadex;

import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.chapter.ChapterFeed.ProviderBlocked;
import br.com.mangatracker.chapter.ChapterFeed.RateLimitPaused;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

@Component
class MangaDexRequestGate {
    private static final long REQUEST_INTERVAL_NANOS = 500_000_000;

    private final Clock clock = Clock.systemUTC();
    private long nextRequest = System.nanoTime();
    private Instant pausedUntil = Instant.MIN;
    private boolean blocked;

    synchronized void acquire() {
        checkAvailability();
        long now = System.nanoTime();
        if (now - nextRequest < 0) {
            throw new Unavailable("MangaDex request budget exhausted");
        }
        nextRequest = now + REQUEST_INTERVAL_NANOS;
    }

    synchronized void awaitPermit() {
        checkAvailability();
        long remaining;
        while ((remaining = nextRequest - System.nanoTime()) > 0) {
            try {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new Unavailable("Interrupted while waiting for the MangaDex request budget", ex);
            }
            checkAvailability();
        }
        acquire();
    }

    private void checkAvailability() {
        if (blocked) {
            throw new ProviderBlocked("MangaDex requests are suspended");
        }
        if (clock.instant().isBefore(pausedUntil)) {
            throw new RateLimitPaused();
        }
    }

    synchronized void pause(HttpHeaders headers) {
        Instant now = clock.instant();
        Instant retryAfter = retryAfter(headers.getFirst(HttpHeaders.RETRY_AFTER), now);
        Instant providerRetry = providerRetryAfter(headers.getFirst("X-RateLimit-Retry-After"));
        Instant deadline = retryAfter.isAfter(providerRetry) ? retryAfter : providerRetry;
        if (deadline.equals(Instant.MIN)) {
            deadline = now.plusSeconds(900);
        }
        if (deadline.isAfter(pausedUntil)) {
            pausedUntil = deadline;
        }
    }

    synchronized void block() {
        blocked = true;
    }

    private Instant retryAfter(String value, Instant now) {
        if (value == null) {
            return Instant.MIN;
        }
        try {
            long seconds = Long.parseLong(value.strip());
            return seconds >= 0 ? now.plusSeconds(seconds) : Instant.MIN;
        } catch (NumberFormatException ex) {
            try {
                return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            } catch (DateTimeException invalidDate) {
                return Instant.MIN;
            }
        } catch (DateTimeException | ArithmeticException ex) {
            return Instant.MIN;
        }
    }

    private Instant providerRetryAfter(String value) {
        if (value == null) {
            return Instant.MIN;
        }
        try {
            long epochSeconds = Long.parseLong(value.strip());
            return epochSeconds >= 0 ? Instant.ofEpochSecond(epochSeconds) : Instant.MIN;
        } catch (NumberFormatException | DateTimeException ex) {
            return Instant.MIN;
        }
    }
}
