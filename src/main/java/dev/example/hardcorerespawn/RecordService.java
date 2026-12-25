package dev.example.hardcorerespawn;

import dev.example.worldcore.api.StorageException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * In-memory view of all records with asynchronous write-behind to a
 * {@link RecordStore}.
 *
 * <p>The data set is tiny (one small row per player who has ever died), so it
 * is loaded fully at startup. Reads never touch the database, which keeps
 * join and death handling off the disk. Writes are queued to {@code writer},
 * which must be a single-threaded executor so that they apply in order.
 */
final class RecordService implements AutoCloseable {

    private final RecordStore store;
    private final ExecutorService writer;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, PlayerRecord> cache =
            new ConcurrentHashMap<>();

    /** Players whose latest change is not stored. Writer thread only. */
    private final Set<UUID> unsaved = new LinkedHashSet<>();

    /** The failure last logged; null if saving works. Writer thread only. */
    private String loggedFailure;

    RecordService(RecordStore store, ExecutorService writer, Logger logger) throws StorageException {
        this.store = store;
        this.writer = writer;
        this.logger = logger;
        for (PlayerRecord record : store.loadAll()) {
            cache.put(record.id(), record);
        }
    }

    /** The record for a player, or null if none exists. */
    PlayerRecord get(UUID id) {
        return cache.get(id);
    }

    /** A snapshot of every known record, in no particular order. */
    Collection<PlayerRecord> all() {
        return List.copyOf(cache.values());
    }

    void put(PlayerRecord record) {
        cache.put(record.id(), record);
        enqueue(record.id());
    }

    void remove(UUID id) {
        cache.remove(id);
        enqueue(id);
    }

    private void enqueue(UUID id) {
        try {
            writer.execute(() -> {
                unsaved.add(id);
                writeUnsaved();
            });
        } catch (RejectedExecutionException e) {
            logger.log(Level.SEVERE,
                    "Database writer is closed; change was not saved", e);
        }
    }

    /**
     * Tries again to save changes whose write failed. Call this regularly, so
     * that they are not lost if the server crashes. Safe from any thread, and
     * does nothing once closed.
     */
    void retryUnsaved() {
        try {
            writer.execute(this::writeUnsaved);
        } catch (RejectedExecutionException e) {
            // Closed, and close() has already made the last attempt.
        }
    }

    /**
     * Brings the store in line with the cache for every unsaved player. A
     * player whose write fails is tried again on the next write, by
     * {@link #retryUnsaved()} and on close. A failure that keeps repeating is
     * logged only once.
     */
    private void writeUnsaved() {
        Exception failure = null;
        for (Iterator<UUID> ids = unsaved.iterator(); ids.hasNext();) {
            UUID id = ids.next();
            PlayerRecord record = cache.get(id);
            try {
                if (record == null) {
                    store.delete(id);
                } else {
                    store.save(record);
                }
                ids.remove();
            } catch (StorageException | RuntimeException e) {
                failure = e; // carry on: the others may still work
            }
        }
        if (failure != null) {
            String description = failure + ": " + failure.getCause();
            if (!description.equals(loggedFailure)) {
                loggedFailure = description;
                logger.log(Level.SEVERE, "Failed to write to the database; "
                        + unsaved.size() + " change(s) not saved yet", failure);
            }
        } else if (loggedFailure != null) {
            loggedFailure = null;
            logger.info("Writing to the database works again; "
                    + "all changes are saved.");
        }
    }

    /**
     * Saves every change made before this call, then copies the store.
     *
     * @return a future that fails if a change could not be saved
     */
    CompletableFuture<Void> backUpTo(Path file) {
        return CompletableFuture.runAsync(() -> {
            writeUnsaved();
            if (!unsaved.isEmpty()) {
                throw new IllegalStateException(unsaved.size() + " change(s) could not be saved");
            }
            try {
                store.backUpTo(file);
            } catch (StorageException e) {
                throw new CompletionException(e);
            }
        }, writer);
    }

    /** Flushes queued writes, then closes the store. */
    @Override
    public void close() {
        try {
            writer.execute(() -> {
                writeUnsaved();
                if (!unsaved.isEmpty()) {
                    logger.severe("Giving up on saving " + unsaved.size()
                            + " player record(s): " + unsaved);
                }
            });
        } catch (RejectedExecutionException e) {
            // Already closed.
        }
        writer.shutdown();
        try {
            if (!writer.awaitTermination(15, TimeUnit.SECONDS)) {
                logger.warning("Timed out flushing pending database writes.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        store.close();
    }
}
