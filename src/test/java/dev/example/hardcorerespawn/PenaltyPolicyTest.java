package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PenaltyPolicyTest {

    private static final List<Duration> STEPS = List.of(
            Duration.ofMinutes(5),
            Duration.ofMinutes(15),
            Duration.ofMinutes(30));

    private static PenaltyPolicy policy(
            PenaltyPolicy.Extrapolation mode, Duration max, Duration reset) {
        return new PenaltyPolicy(
                STEPS, mode, 2.0, Duration.ofMinutes(30), max, reset,
                null, 0);
    }

    @Test
    void usesExplicitStepsFirst() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.MULTIPLY,
                null, null);
        assertEquals(Duration.ofMinutes(5), p.delayFor(1));
        assertEquals(Duration.ofMinutes(15), p.delayFor(2));
        assertEquals(Duration.ofMinutes(30), p.delayFor(3));
    }

    @Test
    void multiplyScalesFromLastStep() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.MULTIPLY,
                null, null);
        assertEquals(Duration.ofMinutes(60), p.delayFor(4));
        assertEquals(Duration.ofMinutes(120), p.delayFor(5));
    }

    @Test
    void addIncreasesLinearly() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.ADD,
                null, null);
        assertEquals(Duration.ofMinutes(60), p.delayFor(4));
        assertEquals(Duration.ofMinutes(90), p.delayFor(5));
    }

    @Test
    void repeatKeepsLastStep() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.REPEAT,
                null, null);
        assertEquals(Duration.ofMinutes(30), p.delayFor(4));
        assertEquals(Duration.ofMinutes(30), p.delayFor(50));
    }

    @Test
    void singleStepWithMultiplierIsAPureScalingFactor() {
        PenaltyPolicy p = new PenaltyPolicy(
                List.of(Duration.ofMinutes(5)),
                PenaltyPolicy.Extrapolation.MULTIPLY, 3.0, null, null, null,
                null, 0);
        assertEquals(Duration.ofMinutes(5), p.delayFor(1));
        assertEquals(Duration.ofMinutes(15), p.delayFor(2));
        assertEquals(Duration.ofMinutes(45), p.delayFor(3));
    }

    @Test
    void maxCapsEveryDelay() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.MULTIPLY,
                Duration.ofMinutes(45), null);
        assertEquals(Duration.ofMinutes(30), p.delayFor(3));
        assertEquals(Duration.ofMinutes(45), p.delayFor(4));
        assertEquals(Duration.ofMinutes(45), p.delayFor(10));
    }

    @Test
    void hugeDeathCountsDoNotOverflow() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.MULTIPLY,
                null, null);
        Duration d = p.delayFor(Integer.MAX_VALUE);
        assertTrue(d.compareTo(Duration.ofDays(3650)) <= 0);
        assertTrue(d.compareTo(Duration.ZERO) > 0);

        PenaltyPolicy add = policy(PenaltyPolicy.Extrapolation.ADD,
                null, null);
        assertTrue(add.delayFor(Integer.MAX_VALUE)
                .compareTo(Duration.ofDays(3650)) <= 0);
    }

    @Test
    void hugeConfiguredDurationsDoNotOverflow() {
        Duration huge = Duration.ofSeconds(Long.MAX_VALUE);
        PenaltyPolicy p = new PenaltyPolicy(List.of(huge),
                PenaltyPolicy.Extrapolation.ADD, 2.0, huge, huge, huge,
                huge, 0);
        assertEquals(Duration.ofDays(3650), p.delayFor(1));
        assertEquals(Duration.ofDays(3650), p.delayFor(2));
        assertEquals(2, p.nextDeathNumber(
                new PlayerRecord(UUID.randomUUID(), 1, 1L, 0L), 2L));
    }

    @Test
    void rejectsBadArguments() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.REPEAT,
                null, null);
        assertThrows(IllegalArgumentException.class, () -> p.delayFor(0));
        assertThrows(IllegalArgumentException.class, () -> new PenaltyPolicy(
                List.of(), PenaltyPolicy.Extrapolation.REPEAT, 2.0, null,
                null, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new PenaltyPolicy(
                STEPS, PenaltyPolicy.Extrapolation.MULTIPLY, 0.0, null,
                null, null, null, 0));
    }

    @Test
    void recordDeathStartsAtOneAndSetsRespawnTime() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.MULTIPLY,
                null, null);
        UUID id = UUID.randomUUID();

        PlayerRecord first = p.recordDeath(id, null, 1_000_000L, 1);
        assertEquals(1, first.deaths());
        assertEquals(1_000_000L, first.aliveSince());
        assertEquals(1_000_000L + Duration.ofMinutes(5).toMillis(),
                first.respawnAt());

        PlayerRecord second = p.recordDeath(id, first, 9_000_000L, 1);
        assertEquals(2, second.deaths());
        assertEquals(9_000_000L + Duration.ofMinutes(15).toMillis(),
                second.respawnAt());
    }

    @Test
    void deathCountResetsAfterSurvivingLongEnough() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.MULTIPLY,
                null, Duration.ofDays(7));
        UUID id = UUID.randomUUID();
        PlayerRecord old = new PlayerRecord(id, 3, 1_000L, 0L);

        long justBefore = 1_000L + Duration.ofDays(7).toMillis() - 1;
        assertEquals(4, p.recordDeath(id, old, justBefore, 1).deaths());
        assertEquals(4, p.nextDeathNumber(old, justBefore));

        long atThreshold = 1_000L + Duration.ofDays(7).toMillis();
        assertEquals(1, p.recordDeath(id, old, atThreshold, 1).deaths());
        assertEquals(1, p.nextDeathNumber(old, atThreshold));
    }

    @Test
    void neverResetsWhenResetAfterIsOff() {
        PenaltyPolicy p = policy(PenaltyPolicy.Extrapolation.MULTIPLY,
                null, null);
        PlayerRecord old = new PlayerRecord(
                UUID.randomUUID(), 3, 1_000L, 0L);
        assertEquals(4, p.nextDeathNumber(old, Long.MAX_VALUE / 2));
    }

    private static PenaltyPolicy forgiving(Duration reset, int maxLives) {
        return new PenaltyPolicy(STEPS, PenaltyPolicy.Extrapolation.REPEAT,
                2.0, null, Duration.ofMinutes(45), reset,
                Duration.ofDays(1), maxLives);
    }

    @Test
    void forgivesOneDeathPerPeriodSurvived() {
        PenaltyPolicy p = forgiving(Duration.ofDays(3), 0);
        PlayerRecord r = new PlayerRecord(
                UUID.randomUUID(), 5, 1_000L, 0L);
        long day = Duration.ofDays(1).toMillis();
        assertEquals(5, p.currentDeaths(r, 1_000L + day - 1));
        assertEquals(4, p.currentDeaths(r, 1_000L + day));
        assertEquals(3, p.currentDeaths(r, 1_000L + 2 * day));
        assertEquals(0, p.currentDeaths(r, 1_000L + 3 * day)); // full reset
        assertEquals(0, forgiving(null, 0).currentDeaths(r, 1_000L + 99 * day));
    }

    @Test
    void timeSpentWaitingIsNotSurviving() {
        PenaltyPolicy p = forgiving(null, 0);
        long day = Duration.ofDays(1).toMillis();
        PlayerRecord waiting = new PlayerRecord(
                UUID.randomUUID(), 5, 1_000L, 1_000L + 2 * day);
        assertEquals(5, p.currentDeaths(waiting, 1_000L + 2 * day));
        assertEquals(5, p.currentDeaths(
                waiting.cleared(), 1_000L + 3 * day - 1));
        assertEquals(4, p.currentDeaths(waiting.cleared(), 1_000L + 3 * day));
    }

    @Test
    void multiplierScalesTheWaitWithinTheLimit() {
        PenaltyPolicy p = forgiving(null, 0);
        UUID id = UUID.randomUUID();
        assertEquals(Duration.ofSeconds(150).toMillis(),
                p.recordDeath(id, null, 0L, 0.5).respawnAt());
        assertEquals(Duration.ofMinutes(45).toMillis(),
                p.recordDeath(id, null, 0L, 1e300).respawnAt());
    }

    @Test
    void lastLifeNeverEndsByItself() {
        PenaltyPolicy p = forgiving(null, 2);
        PlayerRecord first = p.recordDeath(
                UUID.randomUUID(), null, 1_000L, 1);
        assertFalse(first.isOutOfLives());
        PlayerRecord last = p.recordDeath(
                first.id(), first, 2_000L, 0.1);
        assertTrue(last.isOutOfLives());
        long later = 2_000L + Duration.ofDays(5_000).toMillis();
        assertTrue(last.isLocked(later));
        assertEquals(2, p.currentDeaths(last, later));
    }

    @Test
    void predictsWhenTheCountDrops() {
        long day = Duration.ofDays(1).toMillis();
        PlayerRecord r = new PlayerRecord(
                UUID.randomUUID(), 5, 1_000L, 0L);
        // Forgives one a day, and all of them after 3 days.
        PenaltyPolicy both = forgiving(Duration.ofDays(3), 0);
        assertEquals(day, both.millisUntilForgiven(r, 1_000L));
        assertEquals(1, both.millisUntilForgiven(r, 1_000L + day - 1));
        assertEquals(day, both.millisUntilForgiven(r, 1_000L + day));
        assertEquals(-1, both.millisUntilForgiven(r, 1_000L + 3 * day));
        assertEquals(-1, both.millisUntilForgiven(null, 1_000L));

        assertEquals(-1, policy(PenaltyPolicy.Extrapolation.REPEAT, null, null)
                .millisUntilForgiven(r, 1_000L));
    }
}
