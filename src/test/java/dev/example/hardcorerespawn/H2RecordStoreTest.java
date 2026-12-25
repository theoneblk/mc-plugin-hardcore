package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.example.worldcore.api.StorageException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class H2RecordStoreTest {

    @Test
    void startsEmpty(@TempDir Path dir) throws Exception {
        H2RecordStore store = new H2RecordStore(dir.resolve("data"));
        try {
            assertTrue(store.loadAll().isEmpty());
        } finally {
            store.close();
        }
    }

    @Test
    void savedRecordsSurviveReopening(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        PlayerRecord record = new PlayerRecord(id, 3, 123L,
                PlayerRecord.NEVER);

        H2RecordStore first = new H2RecordStore(dir.resolve("data"));
        first.save(record);
        first.close();

        H2RecordStore second = new H2RecordStore(dir.resolve("data"));
        try {
            Collection<PlayerRecord> loaded = second.loadAll();
            assertEquals(1, loaded.size());
            assertEquals(record, loaded.iterator().next());
        } finally {
            second.close();
        }
    }

    @Test
    void savingAgainReplacesTheRow(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        H2RecordStore store = new H2RecordStore(dir.resolve("data"));
        try {
            store.save(new PlayerRecord(id, 1, 1L, 2L));
            PlayerRecord updated = new PlayerRecord(id, 2, 3L, 0L);
            store.save(updated);

            Collection<PlayerRecord> loaded = store.loadAll();
            assertEquals(1, loaded.size());
            assertEquals(updated, loaded.iterator().next());
        } finally {
            store.close();
        }
    }

    @Test
    void deleteRemovesTheRow(@TempDir Path dir) throws Exception {
        UUID keep = UUID.randomUUID();
        UUID drop = UUID.randomUUID();
        H2RecordStore store = new H2RecordStore(dir.resolve("data"));
        try {
            store.save(new PlayerRecord(keep, 1, 1L, 2L));
            store.save(new PlayerRecord(drop, 1, 1L, 2L));
            store.delete(drop);

            Collection<PlayerRecord> loaded = store.loadAll();
            assertEquals(1, loaded.size());
            assertEquals(keep, loaded.iterator().next().id());
        } finally {
            store.close();
        }
    }

    /** Closes the database without writing anything more, like a crash. */
    private static void crash(Path file) throws SQLException {
        try (Connection other = DriverManager.getConnection(
                "jdbc:h2:file:" + file.toAbsolutePath())) {
            other.createStatement().execute("SHUTDOWN IMMEDIATELY");
        }
    }

    @Test
    void savesSurviveACrashAndWorkAgainAfterIt(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("data");
        PlayerRecord a = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        PlayerRecord b = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        H2RecordStore store = new H2RecordStore(file);
        try {
            store.save(a);
            crash(file);
            store.save(b);
            assertEquals(Set.of(a, b), Set.copyOf(store.loadAll()));
        } finally {
            store.close();
        }
    }

    @Test
    void doesNotReopenOnceClosed(@TempDir Path dir) throws Exception {
        H2RecordStore store = new H2RecordStore(dir.resolve("data"));
        store.close();
        assertThrows(StorageException.class,
                () -> store.delete(UUID.randomUUID()));
    }
}
