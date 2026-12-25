package dev.example.hardcorerespawn;

import java.util.List;

/** The tables of this plugin's database. */
final class Schema {

    static final List<String> TABLES = List.of(
            "CREATE TABLE IF NOT EXISTS player_records (uuid UUID PRIMARY KEY, "
                    + "deaths INT NOT NULL, last_death_at BIGINT NOT NULL, "
                    + "respawn_at BIGINT NOT NULL)");

    private Schema() {
    }
}
