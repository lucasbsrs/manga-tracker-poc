package br.com.mangatracker.catalog.mangadex;

import br.com.mangatracker.catalog.MangaSearch.Unavailable;
import br.com.mangatracker.catalog.mangadex.MangaDexProviderState.State;
import br.com.mangatracker.chapter.ChapterFeed.ProviderBlocked;
import br.com.mangatracker.chapter.ChapterFeed.RateLimitPaused;
import br.com.mangatracker.chapter.ChapterFeed.ServiceCooldown;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

@Component
class MangaDexRequestGate {
    private static final long REQUEST_INTERVAL_NANOS = 500_000_000;
    private static final long INTERACTIVE_WAIT_NANOS = TimeUnit.SECONDS.toNanos(1);

    private final Clock clock;
    private final MangaDexProviderState store;
    private final ArrayDeque<Object> waiters = new ArrayDeque<>();
    private long nextRequest = System.nanoTime();
    private State pending;

    MangaDexRequestGate(Clock clock, MangaDexProviderState store) {
        this.clock = clock;
        this.store = store;
    }

    void acquire() {
        awaitPermit(INTERACTIVE_WAIT_NANOS);
    }

    void awaitPermit() {
        awaitPermit(Long.MAX_VALUE);
    }

    private synchronized void awaitPermit(long budget) {
        checkAvailability();
        var ticket = new Object();
        long started = System.nanoTime();
        waiters.addLast(ticket);
        try {
            while (true) {
                long now = System.nanoTime();
                long remainingBudget = budget - (now - started);
                if (remainingBudget <= 0) {
                    throw new Unavailable("MangaDex request budget exhausted");
                }
                if (waiters.peekFirst() == ticket) {
                    long untilPermit = nextRequest - now;
                    if (untilPermit <= 0) {
                        checkAvailability();
                        nextRequest = System.nanoTime() + REQUEST_INTERVAL_NANOS;
                        return;
                    }
                    TimeUnit.NANOSECONDS.timedWait(this, Math.min(untilPermit, remainingBudget));
                } else {
                    TimeUnit.NANOSECONDS.timedWait(this, remainingBudget);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Interrupted while waiting for the MangaDex request budget", ex);
        } finally {
            waiters.remove(ticket);
            notifyAll();
        }
    }

    private void checkAvailability() {
        State state;
        try {
            flushPending();
            state = store.read();
        } catch (DataAccessException ex) {
            throw new Unavailable("MangaDex request state unavailable", ex);
        }
        if (state.blocked()) {
            throw new ProviderBlocked("MangaDex requests are suspended");
        }
        Instant now = clock.instant();
        if (state.rateLimitedUntil() != null && now.isBefore(state.rateLimitedUntil())) {
            throw new RateLimitPaused(state.rateLimitedUntil());
        }
        if (state.unavailableUntil() != null && now.isBefore(state.unavailableUntil())) {
            throw new ServiceCooldown(state.unavailableUntil());
        }
    }

    synchronized Instant pause(HttpHeaders headers) {
        Instant now = clock.instant();
        Instant retryAfter = retryAfter(headers.getFirst(HttpHeaders.RETRY_AFTER), now);
        Instant providerRetry = providerRetryAfter(headers.getFirst("X-RateLimit-Retry-After"));
        Instant deadline = retryAfter.isAfter(providerRetry) ? retryAfter : providerRetry;
        if (deadline.isBefore(now)) {
            deadline = now.plusSeconds(900);
        }
        persist(new State(deadline, null, false));
        return deadline;
    }

    synchronized Instant pauseService(HttpHeaders headers) {
        Instant now = clock.instant();
        Instant deadline = retryAfter(headers.getFirst(HttpHeaders.RETRY_AFTER), now);
        if (!deadline.isAfter(now)) {
            return null;
        }
        persist(new State(null, deadline, false));
        return deadline;
    }

    synchronized void block() {
        persist(new State(null, null, true));
    }

    private void persist(State state) {
        pending = pending == null ? state : pending.merge(state);
        try {
            flushPending();
        } catch (DataAccessException ex) {
            throw new Unavailable("MangaDex request state unavailable", ex);
        } finally {
            notifyAll();
        }
    }

    private void flushPending() {
        if (pending != null) {
            store.save(pending);
            pending = null;
        }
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
