package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.example.worldcore.api.ConfigException;
import dev.example.worldcore.api.ConfigFile;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.junit.jupiter.api.Test;

class SettingsTest {

    /** Loads {@code yaml} on top of the bundled config.yml, as Bukkit does. */
    static Settings load(String yaml) {
        try {
            return parse(yaml).settings();
        } catch (ConfigException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static ConfigFile.Loaded<Settings> parse(String yaml) throws ConfigException {
        try (InputStream bundled = SettingsTest.class.getResourceAsStream("/config.yml")) {
            return ConfigFile.parse(yaml, new String(bundled.readAllBytes(), StandardCharsets.UTF_8),
                    Settings::example, Settings::read);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void wrongTypesAreRefusedAndTyposAreReported() throws ConfigException {
        assertEquals(List.of("action-bar must be true or false, not text (nope)",
                        "cause-multipliers.void must be a number, not text (lots)"),
                assertThrows(ConfigException.class, () -> parse(
                        "action-bar: nope\ncause-multipliers: {void: lots}")).errors());
        assertEquals(List.of("actionbar is not a known setting and is ignored",
                        "Ignoring unknown cause-multipliers entry 'nonsense'."),
                parse("actionbar: false\ncause-multipliers: {nonsense: 3}").warnings());
        assertEquals(List.of(), parse("").warnings());
    }

    @Test
    void bundledConfigMatchesTheDocumentedDefaults() {
        Settings s = load("");
        assertEquals(Duration.ofMinutes(5), s.policy().delayFor(1));
        assertEquals(Duration.ofMinutes(60), s.policy().delayFor(4));
        assertEquals(Duration.ofHours(24), s.policy().delayFor(100));
        assertFalse(s.makeAllWorldsHardcore());
        assertFalse(s.blockSpectatorTeleport());
    }

    @Test
    void offRemovesTheLimitButATypoDoesNot() {
        Duration day = Duration.ofHours(24);
        assertTrue(load("respawn-delays: {max: off}")
                .policy().delayFor(100).compareTo(day) > 0);
        assertEquals(day, load("respawn-delays: {max: 24hh}")
                .policy().delayFor(100));
    }

    @Test
    void singleDurationNeedNotBeAList() {
        assertEquals(Duration.ofMinutes(10),
                load("respawn-delays: {durations: 10m}").policy().delayFor(1));
    }

    @Test
    void invalidDurationsAreSkipped() {
        Settings s = load("respawn-delays: {durations: [oops, 1m, -5, 90]}");
        assertEquals(Duration.ofMinutes(1), s.policy().delayFor(1));
        assertEquals(Duration.ofSeconds(90), s.policy().delayFor(2));
    }

    @Test
    void messageThatMiniMessageRejectsFallsBackToTheDefault() {
        Settings s = load("messages: {action-bar: \"\u00a7cWait\", died: \"<b>Hi\"}");
        assertEquals("<red>Respawning in <yellow><time></yellow>",
                s.messages().get("action-bar"));
        assertEquals("<b>Hi", s.messages().get("died"));
    }

    @Test
    void defaultGracePeriodUnlimitedLivesAndNeutralMultipliers() {
        Settings s = load("");
        assertEquals(0, s.policy().maxLives());
        assertEquals(Duration.ofSeconds(30), s.gracePeriod());
        for (DamageCause cause : DamageCause.values()) {
            assertEquals(1.0, s.penaltyMultiplier(cause, false));
            assertEquals(1.0, s.penaltyMultiplier(cause, true));
        }
    }

    @Test
    void readsCauseMultipliers() {
        Settings s = load("cause-multipliers: {pvp: 0.5, fire-tick: 2, "
                + "KILL: 0, lava: -1, nonsense: 3}");
        assertEquals(0.5, s.penaltyMultiplier(DamageCause.FALL, true));
        assertEquals(1.0, s.penaltyMultiplier(DamageCause.FALL, false));
        assertEquals(2.0, s.penaltyMultiplier(DamageCause.FIRE_TICK, false));
        assertEquals(0.0, s.penaltyMultiplier(DamageCause.KILL, true));
        assertEquals(1.0, s.penaltyMultiplier(DamageCause.LAVA, false));
        assertEquals(1.0, s.penaltyMultiplier(null, false));
    }

    @Test
    void readsLivesAndGrace() {
        assertEquals(3, load("max-lives: 3").policy().maxLives());
        assertEquals(0, load("max-lives: -2").policy().maxLives());
        assertEquals(0, load("max-lives: many").policy().maxLives());
        assertEquals(Duration.ofSeconds(10),
                load("grace-period: 10s").gracePeriod());
        assertNull(load("grace-period: soon").gracePeriod());
    }

    @Test
    void anUnknownRescueItemIsRefusedEvenWhileRescueIsOff() {
        for (String enabled : List.of("true", "false")) {
            assertEquals(List.of("rescue.item has an unknown material: dimond"),
                    assertThrows(ConfigException.class, () -> parse(
                            "rescue: {enabled: " + enabled + ", item: dimond}")).errors());
        }
    }

    @Test
    void readsRescue() {
        assertNull(load("").rescue());
        assertEquals(
                new Settings.Rescue(Material.TOTEM_OF_UNDYING, 1, true),
                load("rescue: {enabled: true}").rescue());
        assertEquals(new Settings.Rescue(Material.DIAMOND, 3, false),
                load("rescue: {enabled: true, item: diamond, amount: 3, "
                        + "out-of-lives: false}").rescue());
        assertEquals(
                new Settings.Rescue(Material.TOTEM_OF_UNDYING, 1, true),
                load("rescue: {enabled: true, amount: 0}")
                        .rescue());
    }
}
