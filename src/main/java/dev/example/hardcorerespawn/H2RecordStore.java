package dev.example.hardcorerespawn;

import dev.example.worldcore.api.Database;
import dev.example.worldcore.api.StorageException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.UUID;

/**
 * Stores records in an embedded H2 database file.
 *
 * <p>A save that fails can be tried again: {@link Database} opens the file anew if it has to.
 */
final class H2RecordStore implements RecordStore {

    private static final String UPSERT = """
            MERGE INTO player_records
                (uuid, deaths, last_death_at, respawn_at)
            KEY (uuid)
            VALUES (?, ?, ?, ?)
            """;

    private final Database database;

    /**
     * @param databaseFile path of the database, without the .mv.db suffix
     */
    H2RecordStore(Path databaseFile) throws StorageException {
        database = Database.open(databaseFile, Schema.TABLES);
    }

    @Override
    public synchronized Collection<PlayerRecord> loadAll() throws StorageException {
        String sql = "SELECT uuid, deaths, last_death_at, respawn_at"
                + " FROM player_records";
        Collection<PlayerRecord> records = new ArrayList<>();
        try {
            database.query(sql, rs -> records.add(new PlayerRecord(
                    rs.getObject("uuid", UUID.class),
                    rs.getInt("deaths"),
                    rs.getLong("last_death_at"),
                    rs.getLong("respawn_at"))));
            return records;
        } catch (SQLException e) {
            throw new StorageException("Could not load records", e);
        }
    }

    @Override
    public synchronized void save(PlayerRecord record) throws StorageException {
        try {
            database.inTransaction(connection -> database.update(UPSERT,
                    record.id(), record.deaths(), record.aliveSince(), record.respawnAt()));
        } catch (SQLException e) {
            throw new StorageException("Could not save record for " + record.id(), e);
        }
    }

    @Override
    public synchronized void delete(UUID id) throws StorageException {
        try {
            database.inTransaction(connection -> database.update(
                    "DELETE FROM player_records WHERE uuid = ?", id));
        } catch (SQLException e) {
            throw new StorageException("Could not delete record for " + id, e);
        }
    }

    @Override
    public void backUpTo(Path file) throws StorageException {
        database.backUpTo(file);
    }

    @Override
    public synchronized void close() {
        database.close();
    }
}
