package dev.example.hardcorerespawn;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Decides how long a player stays dead, based on how many times they have
 * died.
 *
 * <p>The first {@code steps.size()} deaths use the explicit list. Deaths
 * beyond the list are extrapolated from the last entry.
 */
final class PenaltyPolicy {

    enum Extrapolation { MULTIPLY, ADD, REPEAT }

    /** Hard ceiling so absurd settings can never overflow. */
    private static final Duration CAP = Duration.ofDays(3650);
    private static final double CAP_MILLIS = CAP.toMillis();

    private final List<Duration> steps;
    private final Extrapolation extrapolation;
    private final double factor;
    private final Duration increment;
    private final Duration max;
    private final Duration resetAfter;
    private final Duration forgiveEvery;
    private final int maxLives;

    /**
     * @param steps         delay for the 1st, 2nd, ... death (non-empty)
     * @param extrapolation how to continue past the end of {@code steps}
     * @param factor        used by {@link Extrapolation#MULTIPLY}
     * @param increment     used by {@link Extrapolation#ADD}
     * @param max           upper limit for a single wait, or null for none
     * @param resetAfter    survive this long to reset the count, or null
     * @param forgiveEvery  forget one death each time the player survives
     *                      this long, or null
     * @param maxLives      the death that is final, or 0 for no limit
     */
    PenaltyPolicy(
            List<Duration> steps,
            Extrapolation extrapolation,
            double factor,
            Duration increment,
            Duration max,
            Duration resetAfter,
            Duration forgiveEvery,
            int maxLives
    ) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("steps must not be empty");
        }
        if (!(factor > 0)) {
            throw new IllegalArgumentException("factor must be > 0");
        }
        this.steps = steps.stream().map(PenaltyPolicy::capped).toList();
        this.extrapolation = extrapolation;
        this.factor = factor;
        this.increment = increment == null ? Duration.ZERO : capped(increment);
        this.max = capped(max);
        this.resetAfter = capped(resetAfter);
        this.forgiveEvery = capped(forgiveEvery);
        this.maxLives = maxLives;
    }

    /** Keeps {@link Duration#toMillis()} from overflowing later on. */
    static Duration capped(Duration duration) {
        return duration != null && duration.compareTo(CAP) > 0
                ? CAP : duration;
    }

    /** The death that is final, or 0 if lives are unlimited. */
    int maxLives() {
        return maxLives;
    }

    /** True if a player does not come back from this death by themselves. */
    boolean isFinal(int deathNumber) {
        return maxLives > 0 && deathNumber >= maxLives;
    }

    /** Delay for the given death number (1 = first death). */
    Duration delayFor(int deathNumber) {
        if (deathNumber < 1) {
            throw new IllegalArgumentException("deathNumber must be >= 1");
        }

        double millis;
        if (deathNumber <= steps.size()) {
            millis = steps.get(deathNumber - 1).toMillis();
        } else {
            double last = steps.get(steps.size() - 1).toMillis();
            int extra = deathNumber - steps.size();
            millis = switch (extrapolation) {
                case REPEAT -> last;
                case ADD -> last + (double) increment.toMillis() * extra;
                case MULTIPLY -> last * Math.pow(factor, extra);
            };
        }

        return Duration.ofMillis(limited(millis));
    }

    private long limited(double millis) {
        if (Double.isNaN(millis) || millis > CAP_MILLIS) {
            millis = CAP_MILLIS;
        }
        if (max != null && millis > max.toMillis()) {
            millis = max.toMillis();
        }
        return (long) Math.max(0, millis);
    }

    /**
     * The player's death count at time {@code now}, after forgetting deaths
     * for the time they have survived.
     *
     * @param record the player's record, or null
     */
    int currentDeaths(PlayerRecord record, long now) {
        if (record == null) {
            return 0;
        }
        long survived = now - record.survivingSince();
        if (record.survivingSince() <= 0 || survived <= 0) {
            return record.deaths();
        }
        if (resetAfter != null && survived >= resetAfter.toMillis()) {
            return 0;
        }
        long forgiven = forgiveEvery == null
                ? 0 : survived / forgiveEvery.toMillis();
        return (int) Math.max(0, record.deaths() - forgiven);
    }

    /**
     * Millis from {@code now} until surviving next lowers the death count, or
     * -1 if it will not.
     */
    long millisUntilForgiven(PlayerRecord record, long now) {
        if (currentDeaths(record, now) == 0 || record.survivingSince() <= 0) {
            return -1;
        }
        long survived = now - record.survivingSince();
        long next = Long.MAX_VALUE;
        if (resetAfter != null) {
            next = resetAfter.toMillis();
        }
        if (forgiveEvery != null) {
            long period = forgiveEvery.toMillis();
            long periods = Math.max(0, survived) / period;
            next = Math.min(next, (periods + 1) * period);
        }
        return next == Long.MAX_VALUE ? -1 : next - survived;
    }

    /** The number the player's next death will have (1 = first death). */
    int nextDeathNumber(PlayerRecord previous, long now) {
        int deaths = currentDeaths(previous, now);
        return deaths == Integer.MAX_VALUE ? deaths : deaths + 1;
    }

    /**
     * Builds the record for a new death.
     *
     * @param previous   the player's existing record, or null
     * @param now        current time in epoch millis
     * @param multiplier scales the wait, which still obeys the upper limit
     */
    PlayerRecord recordDeath(
            UUID id,
            PlayerRecord previous,
            long now,
            double multiplier
    ) {
        int deathNumber = nextDeathNumber(previous, now);
        long respawnAt = isFinal(deathNumber)
                ? PlayerRecord.NEVER
                : now + limited(delayFor(deathNumber).toMillis() * multiplier);
        return new PlayerRecord(id, deathNumber, now, respawnAt);
    }
}
