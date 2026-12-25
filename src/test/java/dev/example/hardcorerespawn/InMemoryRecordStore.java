package dev.example.hardcorerespawn;

import dev.example.worldcore.api.StorageException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Test double for {@link RecordStore}. */
final class InMemoryRecordStore implements RecordStore {

    /** What the last backup contained. */
    Map<UUID, PlayerRecord> backedUp;

    final Map<UUID, PlayerRecord> rows = new LinkedHashMap<>();
    boolean closed;
    volatile boolean failing;
    volatile UUID unsaveable;

    @Override
    public synchronized Collection<PlayerRecord> loadAll() {
        return new ArrayList<>(rows.values());
    }

    @Override
    public synchronized void save(PlayerRecord record) throws StorageException {
        failIfAsked();
        if (record.id().equals(unsaveable)) {
            throw new StorageException("bad row", null);
        }
        rows.put(record.id(), record);
    }

    @Override
    public synchronized void delete(UUID id) throws StorageException {
        failIfAsked();
        rows.remove(id);
    }

    @Override
    public synchronized void backUpTo(Path file) {
        backedUp = Map.copyOf(rows);
    }

    private void failIfAsked() throws StorageException {
        if (failing) {
            throw new StorageException("disk full", null);
        }
    }

    @Override
    public void close() {
        closed = true;
    }
}
