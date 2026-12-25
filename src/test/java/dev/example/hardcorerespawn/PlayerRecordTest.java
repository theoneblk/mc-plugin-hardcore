package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class PlayerRecordTest {

    private static final UUID ID = UUID.randomUUID();

    @Test
    void lockedUntilRespawnTime() {
        PlayerRecord r = new PlayerRecord(ID, 1, 100L, 5_000L);
        assertTrue(r.hasPendingRespawn());
        assertTrue(r.isLocked(4_999L));
        assertFalse(r.isLocked(5_000L));
        assertEquals(1_000L, r.remainingMillis(4_000L));
        assertEquals(0L, r.remainingMillis(6_000L));
    }

    @Test
    void readyKeepsPendingButEndsTheWait() {
        PlayerRecord r = new PlayerRecord(ID, 2, 100L, 5_000L)
                .ready(200L);
        assertTrue(r.hasPendingRespawn());
        assertFalse(r.isLocked(System.currentTimeMillis()));
        assertEquals(2, r.deaths());
    }

    @Test
    void readyDoesNothingWhenNothingIsPending() {
        PlayerRecord r = new PlayerRecord(ID, 2, 100L, 0L);
        assertSame(r, r.ready(200L));
        assertFalse(r.hasPendingRespawn());
    }

    @Test
    void clearedKeepsDeathCount() {
        PlayerRecord r = new PlayerRecord(ID, 2, 100L, 5_000L)
                .cleared();
        assertFalse(r.hasPendingRespawn());
        assertEquals(2, r.deaths());
        assertEquals(5_000L, r.aliveSince()); // the wait is not surviving
    }

    @Test
    void waitThatStartedInTheFutureIsMovedToNow() {
        PlayerRecord r = new PlayerRecord(ID, 2, 9_000L, 12_000L);
        assertEquals(new PlayerRecord(ID, 2, 1_000L, 4_000L),
                r.startedBy(1_000L));
        assertSame(r, r.startedBy(9_000L));
    }

    @Test
    void movingTheWaitLeavesOtherStatesAlone() {
        for (long respawnAt : new long[] {
                0L, PlayerRecord.READY, PlayerRecord.NEVER}) {
            PlayerRecord r =
                    new PlayerRecord(ID, 2, 9_000L, respawnAt);
            assertSame(r, r.startedBy(1_000L));
        }
    }
}
