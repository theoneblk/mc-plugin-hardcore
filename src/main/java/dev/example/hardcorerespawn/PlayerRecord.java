package dev.example.hardcorerespawn;

import java.util.UUID;

/**
 * Persistent state for one player.
 *
 * @param id          player UUID
 * @param deaths      how many times the player has died
 * @param aliveSince  epoch millis from which surviving is counted: the last
 *                    death, then the end of the wait once that is over. 0 if
 *                    unknown
 * @param respawnAt   epoch millis when the player may respawn. 0 means no
 *                    respawn is pending. Any non-zero value means the player
 *                    still has to be returned to normal play; once that time
 *                    has passed they are ready to be released.
 *                    {@link #NEVER} means they are out of lives.
 */
record PlayerRecord(
        UUID id,
        int deaths,
        long aliveSince,
        long respawnAt
) {

    /** A pending respawn whose timer is already over. */
    static final long READY = 1L;

    /** Out of lives: the wait only ends when an admin ends it. */
    static final long NEVER = Long.MAX_VALUE;

    /** True if the player has not yet been returned to normal play. */
    boolean hasPendingRespawn() {
        return respawnAt > 0;
    }

    /** True if the player must still wait at time {@code now}. */
    boolean isLocked(long now) {
        return respawnAt > now;
    }

    boolean isOutOfLives() {
        return respawnAt == NEVER;
    }

    long remainingMillis(long now) {
        return Math.max(0, respawnAt - now);
    }

    /** Sets the death count as it stands at time {@code now}. */
    PlayerRecord withDeaths(int newDeaths, long now) {
        return new PlayerRecord(id, newDeaths, now, respawnAt);
    }

    /** Marks any pending respawn as finished waiting (but not yet applied). */
    PlayerRecord ready(long now) {
        return hasPendingRespawn()
                ? new PlayerRecord(id, deaths, now, READY)
                : this;
    }

    /**
     * Moves a wait that began after {@code now}, which means the clock was set
     * back, so that it begins now. Without this the player would also have to
     * wait for the clock to catch up.
     */
    PlayerRecord startedBy(long now) {
        if (aliveSince <= now || respawnAt <= READY || isOutOfLives()) {
            return this;
        }
        return new PlayerRecord(
                id, deaths, now, respawnAt - (aliveSince - now));
    }

    /** Clears the pending respawn; the death count is kept. */
    PlayerRecord cleared() {
        return new PlayerRecord(id, deaths, survivingSince(), 0L);
    }

    /**
     * When the player's current life began: time spent waiting to respawn
     * does not count as surviving.
     */
    long survivingSince() {
        return Math.max(aliveSince, respawnAt);
    }
}
