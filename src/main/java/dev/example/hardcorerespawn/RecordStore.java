package dev.example.hardcorerespawn;

import dev.example.worldcore.api.StorageException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.UUID;

/** Durable storage for {@link PlayerRecord}s. */
interface RecordStore extends AutoCloseable {

    Collection<PlayerRecord> loadAll() throws StorageException;

    /** Inserts or replaces the record for {@code record.id()}. */
    void save(PlayerRecord record) throws StorageException;

    void delete(UUID id) throws StorageException;

    /** Writes a copy of everything stored to a new zip file. */
    void backUpTo(Path file) throws StorageException;

    @Override
    void close();
}
