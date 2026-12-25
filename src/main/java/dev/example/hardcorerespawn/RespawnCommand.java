package dev.example.hardcorerespawn;

import dev.example.hardcorerespawn.worldcore.WorldLink;
import dev.example.worldcore.api.Commands;
import dev.example.worldcore.api.ConfigException;
import dev.example.worldcore.api.ConfigFile;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** {@code /hardcorerespawn} (alias {@code /hcr}). */
final class RespawnCommand implements TabExecutor {

    private static final String ADMIN = "hardcorerespawn.admin";
    private static final String RESCUE = "hardcorerespawn.rescue";
    private static final List<String> SUBCOMMANDS =
            List.of("status", "rescue", "list", "revive", "setdeaths", "reset",
                    "reload");
    private static final int MAX_LISTED = 20;
    private static final List<String> TAKES_PLAYER =
            List.of("status", "revive", "setdeaths", "reset");

    private record Target(UUID id, String name) {
    }

    private final Plugin plugin;
    private final RespawnManager manager;
    private final WorldLink links;

    RespawnCommand(Plugin plugin, RespawnManager manager, WorldLink links) {
        this.plugin = plugin;
        this.links = links;
        this.manager = manager;
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (args.length == 0) {
            usage(sender, label);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);

        if (!SUBCOMMANDS.contains(sub)) {
            usage(sender, label);
            return true;
        }
        if (!mayUse(sender, sub)) {
            Commands.allowed(sender, sub.equals("rescue") ? RESCUE : ADMIN);
            return true;
        }

        switch (sub) {
            case "status" -> status(sender, args);
            case "rescue" -> rescue(sender, args);
            case "list" -> list(sender);
            case "revive" -> revive(sender, args);
            case "setdeaths" -> setDeaths(sender, args);
            case "reset" -> reset(sender, args);
            case "reload" -> Commands.reload(sender, this::reloadSettings);
            default -> usage(sender, label);
        }
        return true;
    }

    private static boolean mayUse(CommandSender sender, String sub) {
        return switch (sub) {
            case "status" -> true;
            case "rescue" -> sender.hasPermission(RESCUE);
            default -> sender.hasPermission(ADMIN);
        };
    }

    private void status(CommandSender sender, String[] args) {
        Target target;
        if (args.length >= 2) {
            if (!sender.hasPermission(ADMIN)) {
                Commands.error(sender, "You can only view your own status.");
                return;
            }
            target = resolve(sender, args[1]);
            if (target == null) {
                return;
            }
        } else if (sender instanceof Player player) {
            target = new Target(player.getUniqueId(), player.getName());
        } else {
            Commands.error(sender, "Console usage: /hcr status <player>");
            return;
        }

        PlayerRecord record = manager.record(target.id());
        long now = manager.now();

        String state;
        if (record != null && record.isOutOfLives()) {
            state = "out of lives";
        } else if (record != null && record.isLocked(now)) {
            state = "waiting to respawn ("
                    + Durations.formatMillis(record.remainingMillis(now))
                    + " left)";
        } else if (record != null && record.hasPendingRespawn()) {
            state = "ready to respawn";
        } else {
            state = "alive";
        }

        PenaltyPolicy policy = manager.settings().policy();
        int deaths = policy.currentDeaths(record, now);
        int nextNumber = policy.nextDeathNumber(record, now);

        StringBuilder text = new StringBuilder(target.name())
                .append(": ").append(deaths).append(" death(s), ")
                .append(state).append('.');
        if (policy.maxLives() > 0) {
            text.append(' ').append(Math.max(0, policy.maxLives() - deaths))
                    .append(" of ").append(policy.maxLives())
                    .append(" lives left.");
        }
        if (record == null || !record.isOutOfLives()) {
            text.append(" Next death: ").append(policy.isFinal(nextNumber)
                    ? "out of lives."
                    : "wait " + Durations.format(policy.delayFor(nextNumber))
                            + ".");
        }
        long forgiven = policy.millisUntilForgiven(record, now);
        // While they wait the count is frozen, so there is nothing to say yet.
        if (forgiven >= 0 && !record.hasPendingRespawn()) {
            text.append(" Count drops to ")
                    .append(policy.currentDeaths(record, now + forgiven))
                    .append(" in ").append(Durations.formatMillis(forgiven))
                    .append(" without dying.");
        }
        Commands.info(sender, text.toString());
    }

    private void rescue(CommandSender sender, String[] args) {
        if (!(sender instanceof Player rescuer)) {
            Commands.error(sender, "Only players can rescue; use /hcr revive.");
            return;
        }
        if (args.length < 2) {
            Commands.error(sender, "Usage: /hcr rescue <player>");
            return;
        }

        UUID id = links.playerId(args[1]).orElse(null);
        PlayerRecord target = manager.waiting().stream()
                .filter(record -> record.id().equals(id))
                .findFirst()
                .orElse(null);
        String name = target == null ? args[1] : links.nameOf(id);
        // An unknown name is reported like any player who is not waiting.
        RespawnManager.RescueResult result = manager.rescue(
                rescuer, target == null ? new UUID(0, 0) : target.id());

        if (result == RespawnManager.RescueResult.DONE) {
            Commands.success(sender, "You brought " + name + " back!");
            return;
        }
        Settings.Rescue rules = manager.settings().rescue();
        Commands.error(sender, switch (result) {
            case DISABLED -> "Rescuing is turned off on this server.";
            case RESCUER_IS_DEAD -> "You must be alive to rescue someone.";
            case OUT_OF_LIVES -> name
                    + " is out of lives and cannot be rescued.";
            case CANNOT_PAY -> "Hold " + rules.amount() + " x "
                    + rules.item().name().toLowerCase(Locale.ROOT)
                            .replace('_', ' ')
                    + " in your main hand to rescue " + name + ".";
            default -> name + " is not waiting to respawn.";
        });
    }

    private void list(CommandSender sender) {
        List<PlayerRecord> waiting = manager.waiting();
        if (waiting.isEmpty()) {
            Commands.info(sender, "Nobody is waiting to respawn.");
            return;
        }

        long now = manager.now();
        Commands.info(sender, waiting.size() + " player(s) waiting to respawn:");
        for (PlayerRecord record : waiting.subList(
                0, Math.min(MAX_LISTED, waiting.size()))) {
            Commands.info(sender, "- " + links.nameOf(record.id()) + ": "
                    + (record.isOutOfLives()
                            ? "out of lives"
                            : Durations.formatMillis(
                                    record.remainingMillis(now)) + " left")
                    + ", " + record.deaths() + " death(s)");
        }
        if (waiting.size() > MAX_LISTED) {
            Commands.info(sender, "... and " + (waiting.size() - MAX_LISTED) + " more");
        }
    }

    private void revive(CommandSender sender, String[] args) {
        Target target = requireTarget(sender, args, "revive <player>");
        if (target == null) {
            return;
        }
        if (manager.revive(target.id())) {
            Commands.success(sender, target.name() + " has been revived.");
        } else {
            Commands.warn(sender, target.name() + " is not waiting to respawn.");
        }
    }

    private void setDeaths(CommandSender sender, String[] args) {
        if (args.length < 3) {
            Commands.error(sender, "Usage: /hcr setdeaths <player> <count>");
            return;
        }
        Target target = resolve(sender, args[1]);
        if (target == null) {
            return;
        }

        int deaths;
        try {
            deaths = Integer.parseInt(args[2]);
        } catch (NumberFormatException e) {
            deaths = -1;
        }
        if (deaths < 0) {
            Commands.error(sender, "Count must be a whole number, 0 or more.");
            return;
        }

        manager.setDeaths(target.id(), deaths);
        PlayerRecord record = manager.record(target.id());
        boolean waiting = record != null
                && record.isLocked(manager.now());
        Commands.success(sender, target.name() + " now has " + deaths + " death(s)."
                + (waiting ? " They are still waiting to respawn; use "
                        + "/hcr revive to end the wait." : ""));
    }

    private void reset(CommandSender sender, String[] args) {
        Target target = requireTarget(sender, args, "reset <player>");
        if (target == null) {
            return;
        }
        manager.reset(target.id());
        Commands.success(sender, target.name() + " has been reset.");
    }

    private List<String> reloadSettings() throws ConfigException {
        ConfigFile.Loaded<Settings> loaded = Settings.load(plugin);
        manager.applySettings(loaded.settings());
        return loaded.warnings();
    }

    private Target requireTarget(
            CommandSender sender, String[] args, String usage) {
        if (args.length < 2) {
            Commands.error(sender, "Usage: /hcr " + usage);
            return null;
        }
        return resolve(sender, args[1]);
    }

    private Target resolve(CommandSender sender, String name) {
        UUID id = links.playerId(name).orElse(null);
        if (id == null) {
            Commands.error(sender, "Unknown player '" + name + "' (they must have joined this server before).");
            return null;
        }
        return new Target(id, links.nameOf(id));
    }

    private void usage(CommandSender sender, String label) {
        String options;
        if (sender.hasPermission(ADMIN)) {
            options = "status [player]|rescue <player>|list|revive <player>"
                    + "|setdeaths <player> <n>|reset <player>|reload";
        } else if (sender.hasPermission(RESCUE)) {
            options = "status|rescue <player>";
        } else {
            options = "status";
        }
        Commands.error(sender, "Usage: /" + label + " <" + options + ">");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        boolean admin = sender.hasPermission(ADMIN);

        if (args.length == 1) {
            return Commands.complete(SUBCOMMANDS.stream()
                    .filter(s -> mayUse(sender, s))
                    .toList(), args[0]);
        }

        if (args.length == 2
                && args[0].equalsIgnoreCase("rescue")
                && mayUse(sender, "rescue")
                && manager.settings().rescue() != null) {
            return Commands.complete(manager.waiting().stream()
                    .map(record -> links.nameOf(record.id()))
                    .toList(), args[1]);
        }

        if (args.length == 2
                && admin
                && TAKES_PLAYER.contains(args[0].toLowerCase(Locale.ROOT))) {
            // Waiting players are often offline, so suggest them too.
            return Commands.complete(Stream.concat(
                            Bukkit.getOnlinePlayers().stream()
                                    .map(Player::getName),
                            manager.waiting().stream()
                                    .map(record -> links.nameOf(record.id())))
                    .distinct()
                    .toList(), args[1]);
        }

        return List.of();
    }
}
