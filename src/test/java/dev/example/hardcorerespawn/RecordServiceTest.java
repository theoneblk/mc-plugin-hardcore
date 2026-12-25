package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import dev.example.worldcore.api.SaveQueue;

class RecordServiceTest {

    private static final Logger LOG = Logger.getLogger("test");

    @Test
    void loadsExistingRecordsAtStartup() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        UUID id = UUID.randomUUID();
        PlayerRecord existing = new PlayerRecord(id, 2, 10L, 20L);
        store.save(existing);

        RecordService service = new RecordService(
                store, new SaveQueue(ForkJoinPool.commonPool(), LOG), LOG);
        try {
            assertEquals(existing, service.get(id));
            assertNull(service.get(UUID.randomUUID()));
        } finally {
            service.close();
        }
    }

    @Test
    void writesAreVisibleImmediatelyAndFlushedOnClose() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        RecordService service = new RecordService(
                store, new SaveQueue(ForkJoinPool.commonPool(), LOG), LOG);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        PlayerRecord first = new PlayerRecord(a, 1, 1L, 2L);
        PlayerRecord updated = new PlayerRecord(a, 2, 3L, 4L);
        service.put(first);
        service.put(updated);
        service.put(new PlayerRecord(b, 1, 1L, 2L));
        assertEquals(updated, service.get(a));

        service.remove(b);
        assertNull(service.get(b));

        service.close();

        assertEquals(updated, store.rows.get(a));
        assertNull(store.rows.get(b));
        assertTrue(store.closed);
    }

    @Test
    void writesAfterCloseDoNotThrow() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        RecordService service = new RecordService(
                store, new SaveQueue(ForkJoinPool.commonPool(), LOG), LOG);
        service.close();
        service.put(new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L));
    }

    @Test
    void failedWritesAreRetried() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        UUID removed = UUID.randomUUID();
        store.save(new PlayerRecord(removed, 1, 1L, 2L));
        SaveQueue writer = new SaveQueue(ForkJoinPool.commonPool(), LOG);
        RecordService service = new RecordService(store, writer, LOG);

        store.failing = true;
        PlayerRecord a = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        PlayerRecord b = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        service.put(a);
        service.remove(removed);
        CompletableFuture.runAsync(() -> { }, writer).get(); // wait for both to have failed
        store.failing = false;
        service.put(b);
        CompletableFuture.runAsync(() -> { }, writer).get();
        assertEquals(Map.of(a.id(), a, b.id(), b), store.rows);

        store.failing = true;
        service.remove(a.id());
        CompletableFuture.runAsync(() -> { }, writer).get();
        store.failing = false;
        service.close();
        assertEquals(Map.of(b.id(), b), store.rows);
    }

    @Test
    void aBackupHasEveryChangeOrFails() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        RecordService service = new RecordService(
                store, new SaveQueue(ForkJoinPool.commonPool(), LOG), LOG);
        PlayerRecord a = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        store.failing = true;
        service.put(a);
        ExecutionException failed = assertThrows(ExecutionException.class,
                () -> service.backUpTo(Path.of("unused.zip")).get());
        assertEquals("1 change(s) could not be saved", failed.getCause().getMessage());
        assertNull(store.backedUp);

        store.failing = false;
        service.backUpTo(Path.of("unused.zip")).get();
        assertEquals(Map.of(a.id(), a), store.backedUp);
        service.close();
    }

    @Test
    void oneBadRecordDoesNotBlockTheOthers() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        RecordService service = new RecordService(
                store, new SaveQueue(ForkJoinPool.commonPool(), LOG), LOG);
        PlayerRecord bad = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        PlayerRecord good = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        store.unsaveable = bad.id();
        service.put(bad);
        service.put(good);
        service.close();
        assertEquals(Map.of(good.id(), good), store.rows);
    }

    @Test
    void retrySavesFailedWritesWithoutAnotherPut() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        SaveQueue writer = new SaveQueue(ForkJoinPool.commonPool(), LOG);
        CapturingHandler log = new CapturingHandler();
        RecordService service = new RecordService(store, writer, log.logger());
        try {
            PlayerRecord a =
                    new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
            store.failing = true;
            service.put(a);
            service.retryUnsaved();
            service.retryUnsaved();
            CompletableFuture.runAsync(() -> { }, writer).get();
            assertEquals(Map.of(), store.rows);
            // The same failure is reported once, not on every retry.
            assertEquals(List.of(Level.SEVERE), log.levels());

            store.failing = false;
            service.retryUnsaved();
            service.retryUnsaved();
            CompletableFuture.runAsync(() -> { }, writer).get();
            assertEquals(Map.of(a.id(), a), store.rows);
            // So is the recovery.
            assertEquals(List.of(Level.SEVERE, Level.INFO), log.levels());

            // A failure after a recovery is a new one.
            store.failing = true;
            service.put(a);
            CompletableFuture.runAsync(() -> { }, writer).get();
            assertEquals(List.of(Level.SEVERE, Level.INFO, Level.SEVERE),
                    log.levels());
        } finally {
            store.failing = false;
            service.close();
        }
    }

    @Test
    void retryIsSilentWhenNothingIsUnsaved() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        SaveQueue writer = new SaveQueue(ForkJoinPool.commonPool(), LOG);
        CapturingHandler log = new CapturingHandler();
        RecordService service = new RecordService(store, writer, log.logger());

        service.retryUnsaved();
        PlayerRecord a = new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L);
        service.put(a);
        CompletableFuture.runAsync(() -> { }, writer).get();
        store.failing = true; // any further write would be logged
        service.retryUnsaved();
        service.close();

        assertEquals(Map.of(a.id(), a), store.rows);
        assertEquals(List.of(), log.levels());
    }

    @Test
    void retryAfterCloseDoesNothing() throws Exception {
        InMemoryRecordStore store = new InMemoryRecordStore();
        CapturingHandler log = new CapturingHandler();
        RecordService service = new RecordService(
                store, new SaveQueue(ForkJoinPool.commonPool(), LOG), log.logger());
        store.failing = true;
        service.put(new PlayerRecord(UUID.randomUUID(), 1, 1L, 2L));
        service.close();
        List<Level> before = log.levels();

        store.failing = false;
        service.retryUnsaved();

        assertEquals(Map.of(), store.rows);
        assertEquals(before, log.levels());
    }

    /** Collects what is logged. */
    private static final class CapturingHandler extends Handler {

        private final List<LogRecord> records = new CopyOnWriteArrayList<>();

        Logger logger() {
            Logger logger = Logger.getAnonymousLogger();
            logger.setUseParentHandlers(false);
            logger.addHandler(this);
            return logger;
        }

        List<Level> levels() {
            return records.stream().map(LogRecord::getLevel).toList();
        }

        @Override
        public void publish(LogRecord record) {
            records.add(record);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }
}
