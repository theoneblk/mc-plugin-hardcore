package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.example.hardcorerespawn.worldcore.WorldLink;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class RespawnCommandTest {

    private static final long NOW = 1_000_000_000L;

    private final Plugin plugin = mock(Plugin.class);
    private final RespawnManager manager = mock(RespawnManager.class);
    private final WorldLink links = mock(WorldLink.class);
    private final CommandSender admin = mock(CommandSender.class);

    private void reload(Path dir, String yaml) throws IOException {
        Files.writeString(dir.resolve("config.yml"), yaml);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.getResource("config.yml")).thenAnswer(call ->
                Settings.class.getResourceAsStream("/config.yml"));
        when(admin.hasPermission(anyString())).thenReturn(true);
        new RespawnCommand(plugin, manager, links).onCommand(
                admin, mock(Command.class), "hcr", new String[] {"reload"});
    }

    @Test
    void reloadAppliesAValidFile(@TempDir Path dir) throws IOException {
        reload(dir, "action-bar: false\n");
        verify(manager).applySettings(any());
    }

    @Test
    void reloadKeepsCurrentSettingsOnASyntaxError(@TempDir Path dir)
            throws IOException {
        reload(dir, "messages: [unclosed\n");
        verify(manager, never()).applySettings(any());
    }

    private String run(PlayerRecord record, String yaml, String... args) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(record.id());
        when(player.getName()).thenReturn("Steve");
        when(links.nameOf(record.id())).thenReturn("Steve");
        when(links.playerId("Steve")).thenReturn(Optional.of(record.id()));
        when(player.hasPermission(anyString())).thenReturn(true);
        when(manager.now()).thenReturn(NOW);
        when(manager.record(record.id())).thenReturn(record);
        when(manager.waiting()).thenReturn(List.of(record));
        when(manager.settings()).thenReturn(SettingsTest.load(yaml));
        new RespawnCommand(plugin, manager, links).onCommand(
                player, mock(Command.class), "hcr", args);
        ArgumentCaptor<Component> sent = ArgumentCaptor.captor();
        verify(player, atLeastOnce()).sendMessage(sent.capture());
        return sent.getAllValues().stream()
                .map(c -> ((TextComponent) c).content())
                .collect(Collectors.joining("|"));
    }

    @Test
    void statusShowsLives() {
        PlayerRecord alive = new PlayerRecord(
                UUID.randomUUID(), 2, NOW, 0L);
        assertEquals("Steve: 2 death(s), alive. Next death: wait 30m. "
                + "Count drops to 1 in 1d without dying.",
                run(alive, "", "status"));
        assertEquals("Steve: 2 death(s), alive. 1 of 3 lives left. "
                + "Next death: out of lives. "
                + "Count drops to 1 in 1d without dying.",
                run(alive, "max-lives: 3", "status"));
    }

    @Test
    void statusAndListShowPlayersOutOfLives() {
        PlayerRecord out = new PlayerRecord(UUID.randomUUID(), 3,
                NOW, PlayerRecord.NEVER);
        assertEquals("Steve: 3 death(s), out of lives. 0 of 3 lives left.",
                run(out, "max-lives: 3", "status"));
        assertEquals("1 player(s) waiting to respawn:"
                + "|- Steve: out of lives, 3 death(s)",
                run(out, "max-lives: 3", "list"));
    }

    @Test
    void playersWithoutAdminOnlySeeWhatTheyMayUse() {
        Player steve = mock(Player.class);
        when(steve.hasPermission("hardcorerespawn.rescue")).thenReturn(true);
        when(manager.settings()).thenReturn(
                SettingsTest.load("rescue: {enabled: true}"));
        UUID alex = UUID.randomUUID();
        when(links.nameOf(alex)).thenReturn("Alex");
        when(links.playerId("Alex")).thenReturn(Optional.of(alex));
        when(manager.waiting()).thenReturn(List.of(
                new PlayerRecord(alex, 1, 1L, PlayerRecord.NEVER)));
        RespawnCommand command = new RespawnCommand(plugin, manager, links);
        Command hcr = mock(Command.class);

        assertEquals(List.of("status", "rescue"), command.onTabComplete(
                steve, hcr, "hcr", new String[] {""}));
        assertEquals(List.of("Alex"), command.onTabComplete(
                steve, hcr, "hcr", new String[] {"rescue", "a"}));
        assertEquals(List.of(), command.onTabComplete(
                steve, hcr, "hcr", new String[] {"revive", "a"}));

        command.onCommand(steve, hcr, "hcr", new String[] {"revive", "Alex"});
        verify(manager, never()).revive(any());
    }

    @Test
    void unknownSubcommandShowsUsageNotAPermissionError() {
        Player steve = mock(Player.class);
        when(steve.hasPermission(anyString())).thenReturn(false);
        new RespawnCommand(plugin, manager, links).onCommand(steve,
                mock(Command.class), "hcr", new String[] {"lsit"});
        verify(steve).sendMessage(Component.text(
                "Usage: /hcr <status>", NamedTextColor.RED));
        verify(steve, never()).sendMessage(Component.text(
                "You don't have permission to do that.",
                NamedTextColor.RED));
    }

    @Test
    void rescueExplainsThePrice() {
        Player steve = mock(Player.class);
        when(steve.hasPermission("hardcorerespawn.rescue")).thenReturn(true);
        when(manager.settings()).thenReturn(
                SettingsTest.load("rescue: {enabled: true}"));
        PlayerRecord alex = new PlayerRecord(
                UUID.randomUUID(), 1, 1L, PlayerRecord.NEVER);
        when(manager.waiting()).thenReturn(List.of(alex));
        when(links.playerId("alex")).thenReturn(Optional.of(alex.id()));
        when(links.nameOf(alex.id())).thenReturn("Alex");
        when(manager.rescue(steve, alex.id())).thenReturn(
                RespawnManager.RescueResult.CANNOT_PAY);
        new RespawnCommand(plugin, manager, links).onCommand(steve,
                mock(Command.class), "hcr", new String[] {"rescue", "alex"});
        verify(steve).sendMessage(Component.text("Hold 1 x totem of undying "
                + "in your main hand to rescue Alex.", NamedTextColor.RED));
    }

    @Test
    void setDeathsSaysWhenThePlayerIsStillWaiting() {
        PlayerRecord out = new PlayerRecord(
                UUID.randomUUID(), 0, 1L, PlayerRecord.NEVER);
        assertEquals("Steve now has 0 death(s). They are still waiting to "
                + "respawn; use /hcr revive to end the wait.",
                setDeaths(out));
        PlayerRecord alive = new PlayerRecord(
                UUID.randomUUID(), 0, 1L, 0L);
        assertEquals("Steve now has 0 death(s).", setDeaths(alive));
    }

    private String setDeaths(PlayerRecord record) {
        return run(record, "", "setdeaths", "Steve", "0");
    }
}
