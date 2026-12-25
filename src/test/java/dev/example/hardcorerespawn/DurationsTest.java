package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DurationsTest {

    @Test
    void parsesSingleUnits() {
        assertEquals(Duration.ofSeconds(30), Durations.parse("30s"));
        assertEquals(Duration.ofMinutes(5), Durations.parse("5m"));
        assertEquals(Duration.ofHours(2), Durations.parse("2h"));
        assertEquals(Duration.ofDays(1), Durations.parse("1d"));
    }

    @Test
    void parsesCombinedUnitsCaseInsensitively() {
        assertEquals(Duration.ofMinutes(90), Durations.parse("1h30m"));
        assertEquals(Duration.ofSeconds(3_661), Durations.parse("1H 1M 1S"));
    }

    @Test
    void bareNumberIsSeconds() {
        assertEquals(Duration.ofSeconds(90), Durations.parse("90"));
    }

    @Test
    void rejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class,
                () -> Durations.parse(""));
        assertThrows(IllegalArgumentException.class,
                () -> Durations.parse(null));
        assertThrows(IllegalArgumentException.class,
                () -> Durations.parse("abc"));
        assertThrows(IllegalArgumentException.class,
                () -> Durations.parse("5x"));
        assertThrows(IllegalArgumentException.class,
                () -> Durations.parse("5m garbage"));
        assertThrows(IllegalArgumentException.class,
                () -> Durations.parse("-5m"));
    }

    @Test
    void rejectsOverflow() {
        assertThrows(IllegalArgumentException.class,
                () -> Durations.parse("99999999999999999d"));
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> Durations.parse("99999999999999999999"));
        assertTrue(e.getMessage().contains("too large"), e.getMessage());
    }

    @Test
    void formatsDurations() {
        assertEquals("0s", Durations.format(Duration.ZERO));
        assertEquals("4m 32s", Durations.format(Duration.ofSeconds(272)));
        assertEquals("1h 5m", Durations.format(Duration.ofMinutes(65)));
        assertEquals("2d", Durations.format(Duration.ofDays(2)));
    }

    @Test
    void formatMillisRoundsUp() {
        assertEquals("1s", Durations.formatMillis(1));
        assertEquals("1s", Durations.formatMillis(1_000));
        assertEquals("2s", Durations.formatMillis(1_001));
        assertEquals("0s", Durations.formatMillis(-5));
    }
}
