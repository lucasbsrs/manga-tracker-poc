package br.com.mangatracker.chapter;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.stereotype.Component;

@Component
public class ChapterImportLock {
    public static final long SCHEDULER_KEY = 0;
    private static final String KEY = "hashtextextended(current_schema() || ':manga-tracker:' || CAST(? AS text), 0)";
    private final Map<Long, Reservation> active = new ConcurrentHashMap<>();
    private final DataSourceProperties database;

    // Standalone unit tests use the same reservation semantics without a database.
    public ChapterImportLock() {
        this(null);
    }

    @Autowired
    public ChapterImportLock(DataSourceProperties database) {
        this.database = database;
    }

    public boolean acquire(long mangaId) {
        var reservation = new Reservation();
        if (active.putIfAbsent(mangaId, reservation) != null) {
            return false;
        }
        if (database == null) {
            return true;
        }
        try {
            // A dedicated session releases the advisory lock even if the process dies.
            reservation.connection = DriverManager.getConnection(database.determineUrl(),
                    database.determineUsername(), database.determinePassword());
            try (var statement = reservation.connection.prepareStatement("SELECT pg_try_advisory_lock(" + KEY + ")")) {
                statement.setLong(1, mangaId);
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    if (rows.getBoolean(1)) {
                        return true;
                    }
                }
            }
        } catch (SQLException ex) {
            release(mangaId);
            throw new IllegalStateException("Could not acquire chapter operation lock", ex);
        }
        release(mangaId);
        return false;
    }

    public void release(long mangaId) {
        var reservation = active.get(mangaId);
        if (reservation == null) {
            return;
        }
        try {
            if (reservation.connection != null) {
                reservation.connection.close();
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Could not release chapter operation lock", ex);
        } finally {
            active.remove(mangaId, reservation);
        }
    }

    private static class Reservation {
        private Connection connection;
    }
}
