package dev.example.hardcorerespawn;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses and formats human-friendly durations such as {@code 30s},
 * {@code 5m} or {@code 1h30m}.
 */
final class Durations {

    private static final Pattern WHOLE = Pattern.compile(
            "^(?:\\d+\\s*[dhms]\\s*)+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PART = Pattern.compile(
            "(\\d+)\\s*([dhms])", Pattern.CASE_INSENSITIVE);

    private Durations() {
    }

    /**
     * Parses text like {@code 1h30m}. A bare number is seconds.
     *
     * @throws IllegalArgumentException if the text is not a valid duration
     */
    static Duration parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Duration is empty");
        }
        String t = text.trim();
        try {
            if (t.chars().allMatch(Character::isDigit)) {
                return Duration.ofSeconds(Long.parseLong(t));
            }
            if (!WHOLE.matcher(t).matches()) {
                throw new IllegalArgumentException(
                        "Invalid duration '" + text
                                + "' (use e.g. 30s, 5m, 1h30m, 2d)");
            }
            long seconds = 0;
            Matcher m = PART.matcher(t);
            while (m.find()) {
                long amount = Long.parseLong(m.group(1));
                long unit = switch (Character.toLowerCase(
                        m.group(2).charAt(0))) {
                    case 'd' -> 86_400L;
                    case 'h' -> 3_600L;
                    case 'm' -> 60L;
                    default -> 1L;
                };
                seconds = Math.addExact(seconds,
                        Math.multiplyExact(amount, unit));
            }
            return Duration.ofSeconds(seconds);
        } catch (ArithmeticException | NumberFormatException e) {
            // Digit runs too long for a long, or products that overflow.
            throw new IllegalArgumentException(
                    "Duration '" + text + "' is too large");
        }
    }

    /** Formats as e.g. {@code 1h 5m 3s}. Never returns an empty string. */
    static String format(Duration duration) {
        long s = Math.max(0, duration.getSeconds());
        long days = s / 86_400;
        long hours = (s % 86_400) / 3_600;
        long minutes = (s % 3_600) / 60;
        long seconds = s % 60;

        StringBuilder sb = new StringBuilder();
        append(sb, days, 'd');
        append(sb, hours, 'h');
        append(sb, minutes, 'm');
        append(sb, seconds, 's');
        return sb.length() == 0 ? "0s" : sb.toString();
    }

    /** Formats milliseconds, rounding up to the next whole second. */
    static String formatMillis(long millis) {
        long clamped = Math.max(0, millis);
        return format(Duration.ofSeconds((clamped + 999) / 1000));
    }

    private static void append(StringBuilder sb, long value, char unit) {
        if (value == 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(value).append(unit);
    }
}
