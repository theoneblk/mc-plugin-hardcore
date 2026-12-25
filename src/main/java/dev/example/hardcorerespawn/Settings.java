package dev.example.hardcorerespawn;

import dev.example.worldcore.api.ConfigException;
import dev.example.worldcore.api.ConfigFile;
import dev.example.worldcore.api.ConfigReader;
import dev.example.worldcore.api.Durations;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.plugin.Plugin;

/** Immutable snapshot of config.yml. */
record Settings(
        PenaltyPolicy policy,
        boolean makeAllWorldsHardcore,
        boolean onlyWhenHardcore,
        boolean teleportOnRelease,
        boolean actionBar,
        boolean blockNoclip,
        boolean blockSpectatorTeleport,
        Duration gracePeriod,
        Rescue rescue,
        double pvpMultiplier,
        Map<DamageCause, Double> causeMultipliers,
        Map<String, String> messages
) {

    /**
     * How players may revive each other.
     *
     * @param item       what the rescuer must hold, and pays with
     * @param amount     how many of it
     * @param outOfLives whether players who are out of lives can be rescued
     */
    record Rescue(Material item, int amount, boolean outOfLives) {
    }

    private static final List<Duration> DEFAULT_STEPS = List.of(
            Duration.ofMinutes(5),
            Duration.ofMinutes(15),
            Duration.ofMinutes(30)
    );

    private static final Duration DEFAULT_INCREMENT = Duration.ofMinutes(30);
    private static final Duration DEFAULT_MAX = Duration.ofHours(24);
    private static final Duration DEFAULT_RESET_AFTER = Duration.ofDays(7);

    private static final Map<String, String> DEFAULT_MESSAGES = Map.of(
            "died",
            "<red>You died. <gray>Death #<count>. "
                    + "You can respawn in <yellow><time></yellow>.",
            "still-dead",
            "<red>You are still dead. <gray>You can respawn in "
                    + "<yellow><time></yellow>.",
            "action-bar",
            "<red>Respawning in <yellow><time></yellow>",
            "respawned",
            "<green>You have respawned. Be careful out there!",
            "grace",
            "<gray>You cannot be hurt for <yellow><time></yellow>, "
                    + "unless you attack.",
            "rescued",
            "<green><rescuer> has brought you back!",
            "out-of-lives",
            "<red>You are out of lives. <gray>You died <count> time(s).",
            "action-bar-out-of-lives",
            "<red>Out of lives"
    );

    /**
     * Reads config.yml.
     *
     * @throws ConfigException if it is broken or has values of the wrong type
     */
    static ConfigFile.Loaded<Settings> load(Plugin plugin) throws ConfigException {
        return ConfigFile.load(plugin, Settings::example, Settings::read);
    }

    /** Settings that take more than one type, and causes, which admins add. */
    static Object example(String path, Configuration bundled) {
        return switch (path) {
            case "respawn-delays.durations", "respawn-delays.after-list.increment",
                    "respawn-delays.max", "respawn-delays.reset-count-after",
                    "respawn-delays.forgive-one-every", "max-lives", "grace-period",
                    "enforce-spectator" -> ConfigFile.ANYTHING;
            default -> path.startsWith("cause-multipliers.") ? 1.0 : null;
        };
    }

    static Settings read(ConfigurationSection config, List<String> warnings) throws ConfigException {
        List<Duration> steps = parseSteps(
                config.get("respawn-delays.durations"), warnings);

        PenaltyPolicy.Extrapolation mode = parseMode(
                config.getString("respawn-delays.after-list.mode",
                        "multiply"), warnings);

        double factor = config.getDouble(
                "respawn-delays.after-list.factor", 2.0);
        if (!(factor > 0)) {
            warnings.add("respawn-delays.after-list.factor must be > 0; "
                    + "using 2.0.");
            factor = 2.0;
        }

        Duration increment = optionalDuration(config,
                "respawn-delays.after-list.increment", DEFAULT_INCREMENT, warnings);
        if (increment == null) {
            increment = DEFAULT_INCREMENT;
        }

        Duration max = optionalDuration(
                config, "respawn-delays.max", DEFAULT_MAX, warnings);
        Duration resetAfter = optionalDuration(config,
                "respawn-delays.reset-count-after", DEFAULT_RESET_AFTER, warnings);
        Duration forgiveEvery = optionalDuration(
                config, "respawn-delays.forgive-one-every", null, warnings);

        ConfigurationSection causes =
                config.getConfigurationSection("cause-multipliers");

        Map<String, String> messages = new HashMap<>(DEFAULT_MESSAGES);
        for (String key : DEFAULT_MESSAGES.keySet()) {
            String configured = config.getString("messages." + key);
            if (configured != null && isValidMessage(key, configured, warnings)) {
                messages.put(key, configured);
            }
        }

        if (!config.getBoolean("enforce-spectator", true)) {
            warnings.add("enforce-spectator is no longer an option: waiting "
                    + "players are always kept in spectator mode.");
        }

        return new Settings(
                new PenaltyPolicy(steps, mode, factor, increment, max,
                        resetAfter, forgiveEvery, parseMaxLives(config, warnings)),
                config.getBoolean("make-all-worlds-hardcore", false),
                config.getBoolean("only-when-hardcore", true),
                config.getBoolean("teleport-on-release", true),
                config.getBoolean("action-bar", true),
                config.getBoolean("block-noclip", true),
                config.getBoolean("block-spectator-teleport", false),
                PenaltyPolicy.capped(optionalDuration(
                        config, "grace-period", null, warnings)),
                parseRescue(config, warnings),
                parseMultiplier(config.get("cause-multipliers.pvp"),
                        "pvp", warnings),
                parseCauses(causes, warnings),
                Map.copyOf(messages)
        );
    }

    /**
     * How much a death counts: 1 is a normal wait, 0 does not count at all.
     *
     * @param cause what dealt the final damage, or null if unknown
     * @param pvp   true if another player is credited with the kill
     */
    double penaltyMultiplier(DamageCause cause, boolean pvp) {
        // /kill is an admin's doing even if the victim was in a fight.
        if (pvp && cause != DamageCause.KILL) {
            return pvpMultiplier;
        }
        return cause == null ? 1.0 : causeMultipliers.getOrDefault(cause, 1.0);
    }

    private static Map<DamageCause, Double> parseCauses(
            ConfigurationSection section, List<String> warnings) {
        Map<DamageCause, Double> causes = new EnumMap<>(DamageCause.class);
        if (section == null) {
            return causes;
        }
        for (String key : section.getKeys(false)) {
            if (key.equals("pvp")) {
                continue;
            }
            try {
                DamageCause cause = DamageCause.valueOf(
                        key.toUpperCase(Locale.ROOT).replace('-', '_'));
                causes.put(cause,
                        parseMultiplier(section.get(key), key, warnings));
            } catch (IllegalArgumentException e) {
                warnings.add("Ignoring unknown cause-multipliers entry '"
                        + key + "'.");
            }
        }
        return causes;
    }

    private static double parseMultiplier(
            Object value, String key, List<String> warnings) {
        if (value == null) {
            return 1.0;
        }
        if (value instanceof Number number
                && number.doubleValue() >= 0
                && Double.isFinite(number.doubleValue())) {
            return number.doubleValue();
        }
        warnings.add("Invalid cause-multipliers." + key + " '" + value
                + "' (use a number, 0 or more); using 1.0.");
        return 1.0;
    }

    /** Returns null if players may not rescue each other. */
    private static Rescue parseRescue(
            ConfigurationSection config, List<String> warnings) throws ConfigException {
        ConfigReader in = new ConfigReader();
        Material item = in.material("rescue.item",
                config.getString("rescue.item", "totem_of_undying"));
        if (item == null) {
            throw new ConfigException(in.errors());
        }
        if (!config.getBoolean("rescue.enabled", false)) {
            return null;
        }
        int amount = config.getInt("rescue.amount", 1);
        if (amount < 1) {
            warnings.add("rescue.amount must be 1 or more; using 1.");
            amount = 1;
        }
        return new Rescue(item, amount,
                config.getBoolean("rescue.out-of-lives", true));
    }

    private static int parseMaxLives(ConfigurationSection config, List<String> warnings) {
        Object value = config.get("max-lives");
        if (value == null
                || Boolean.FALSE.equals(value)
                || String.valueOf(value).trim().equalsIgnoreCase("off")
                || Integer.valueOf(0).equals(value)) {
            return 0;
        }
        if (value instanceof Integer lives && lives > 0) {
            return lives;
        }
        warnings.add("Invalid max-lives '" + value
                + "' (use a whole number or off); using off.");
        return 0;
    }

    /**
     * MiniMessage throws on legacy section-sign colour codes. Catch that here
     * rather than each time the message is sent.
     */
    private static boolean isValidMessage(
            String key, String text, List<String> warnings) {
        try {
            MiniMessage.miniMessage().deserialize(text);
            return true;
        } catch (RuntimeException e) {
            warnings.add("messages." + key + " is not valid MiniMessage; "
                    + "using the default. " + e.getMessage());
            return false;
        }
    }

    /** @param value a list of durations, or a single one */
    private static List<Duration> parseSteps(Object value, List<String> warnings) {
        List<?> raw;
        if (value instanceof List<?> list) {
            raw = list;
        } else if (value == null) {
            raw = List.of();
        } else {
            raw = List.of(value);
        }
        if (raw.isEmpty()) {
            warnings.add("respawn-delays.durations is empty; "
                    + "using 5m, 15m, 30m.");
            return DEFAULT_STEPS;
        }

        List<Duration> steps = new ArrayList<>();
        for (Object entry : raw) {
            try {
                if (entry instanceof Number number) {
                    if (number.longValue() < 0) {
                        throw new IllegalArgumentException(
                                "negative duration " + number);
                    }
                    steps.add(Duration.ofSeconds(number.longValue()));
                } else {
                    steps.add(Durations.parse(String.valueOf(entry)));
                }
            } catch (IllegalArgumentException e) {
                warnings.add("Ignoring respawn-delays.durations entry '"
                        + entry + "': " + e.getMessage());
            }
        }

        if (steps.isEmpty()) {
            warnings.add("No valid respawn-delays.durations entries; "
                    + "using 5m, 15m, 30m.");
            return DEFAULT_STEPS;
        }
        return steps;
    }

    private static PenaltyPolicy.Extrapolation parseMode(
            String text, List<String> warnings) {
        try {
            return PenaltyPolicy.Extrapolation.valueOf(
                    text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            warnings.add("Unknown respawn-delays.after-list.mode '" + text
                    + "' (use multiply, add or repeat); using multiply.");
            return PenaltyPolicy.Extrapolation.MULTIPLY;
        }
    }

    /**
     * Reads a duration that may be turned off. Missing, 0, false (YAML turns
     * an unquoted {@code off} into false), "off" and "none" all mean null.
     * Unreadable values give {@code fallback}, so that a typo cannot
     * silently remove a limit.
     */
    private static Duration optionalDuration(
            ConfigurationSection config,
            String path,
            Duration fallback,
            List<String> warnings
    ) {
        Object value = config.get(path);
        if (value == null || Boolean.FALSE.equals(value)) {
            return null;
        }
        try {
            if (value instanceof Number number) {
                return number.longValue() <= 0
                        ? null
                        : Duration.ofSeconds(number.longValue());
            }
            String text = String.valueOf(value).trim();
            if (text.isEmpty()
                    || text.equalsIgnoreCase("off")
                    || text.equalsIgnoreCase("none")) {
                return null;
            }
            Duration parsed = Durations.parse(text);
            return parsed.isZero() ? null : parsed;
        } catch (IllegalArgumentException e) {
            warnings.add("Invalid " + path + ": " + e.getMessage()
                    + "; using " + (fallback == null
                            ? "off" : Durations.format(fallback)) + ".");
            return fallback;
        }
    }
}
