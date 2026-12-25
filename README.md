# mc-plugin-hardcore

> [!WARNING]
> **AI-generated content.** This repository is comprised of AI-generated content, including its code,
> tests, documentation and configuration. Review it yourself before relying on it.

A Paper plugin that turns hardcore into "hardcore with a cooldown": when a
player dies they are held in spectator mode for a configurable time that grows
with their death count, then returned to normal play at their spawn point.

| Death | Default wait |
|-------|--------------|
| 1st   | 5 minutes    |
| 2nd   | 15 minutes   |
| 3rd   | 30 minutes   |
| 4th+  | previous x 2 (60m, 120m, ...), capped at 24h |

Supports the same Paper versions as the skeleton this was built from
(26.1 - 26.4, Java 25); see the `PAPER_TARGETS` matrix in the `Makefile`.

While waiting in spectator mode, the WorldCore sidebar shows the respawn countdown
or "Out of lives", followed by the death count. It clears on release and works
even with the action bar disabled.

## Install

1. Make the world hardcore; by default deaths are only tracked in hardcore
   worlds. For a **new** world, set `hardcore=true` in `server.properties`
   before it is generated. For **existing** worlds, either set
   `make-all-worlds-hardcore: true` in the plugin's config (step 3), which
   converts every world and is never undone by the plugin, or enable hardcore
   in a single world's `level.dat` with an NBT editor while the server is
   stopped.
2. Drop `HardcoreRespawn-<version>-<paper>.jar` into `plugins/` and start the
   server. WorldCore must be in `plugins/` too.
3. Edit `plugins/HardcoreRespawn/config.yml` and `/hcr reload`.

## Configuration

See [`config.yml`](src/main/resources/config.yml). The main knobs:

```yaml
respawn-delays:
  durations: [5m, 15m, 30m]   # 1st, 2nd, 3rd death
  after-list:
    mode: multiply            # multiply | add | repeat
    factor: 2.0
    increment: 30m
  max: 24h                    # or "off"
  reset-count-after: 7d       # surviving this long resets the count, or "off"
  forgive-one-every: 1d       # Forget one death per day survived
cause-multipliers:
  pvp: 1.0                    # 0.5 = half the wait, 0 = does not count
max-lives: off                # e.g. 3: the third death is final
grace-period: 30s             # No damage after release unless you attack
rescue:
  enabled: false              # true lets players revive each other
  item: totem_of_undying
  amount: 1
block-spectator-teleport: false  # true stops waiting players scouting others
```

For a pure scaling factor, give a single duration and a factor, e.g.
`durations: [5m]` with `factor: 3` gives 5m, 15m, 45m, 135m, ...

Invalid YAML, values of the wrong type and an unknown `rescue.item` are errors: the plugin does not start,
or `/hcr reload` keeps the current settings. Other values that make no sense, such
as a negative factor, are reported and replaced by their default. Unknown settings
are reported and ignored.

### Causes of death

`cause-multipliers` scales the wait by what killed the player. Besides `pvp`,
use any Bukkit damage cause, e.g. `fall: 0.5`, `void: 2` or `kill: 0`. A
multiplier of 0 means the death is not counted at all.

### Safe places

Deaths don't count in a place with the WorldCore region tag
`hardcorerespawn:safe`, such as an arena: no wait, and no life lost. Where the
player dies decides. Add it with
`/wc region tag <region> add hardcorerespawn:safe`. A base region is about 512
blocks across; for a smaller place, make an overlay with `/wc pos1`, `/wc pos2`
and `/wc overlay create`. A player who is already waiting still has to wait.

### Limited lives

With `max-lives: 3`, the third death is final and the player stays in spectator.
`/hcr revive` gives them one more life; `/hcr reset` gives them all back.

`reset-count-after` (7d by default) and `forgive-one-every` also give lives
back, because lives are counted from deaths. Turn both off for strict lives.
Turning `max-lives` off does not free players who are already out.

### Rescuing teammates

With `rescue.enabled: true`, a living player can end someone's wait with
`/hcr rescue <player>` while holding the configured item, which is used up. The
rescued player keeps their death count. Set `rescue.out-of-lives: false` to
make the final death final for everyone but admins.

### Spectator enforcement

Waiting players are always kept in spectator mode:

- A player who reconnects while still waiting is put back in spectator mode,
  even if the server uses `force-gamemode=true`.
- Gamemode changes away from spectator (other plugins, `/gamemode`) are
  cancelled while the player is waiting. Use `/hcr revive <player>` to let
  someone out early.

The `enforce-spectator` setting of older versions is gone. If your config still
sets it to `false`, it is ignored and a warning is logged.

### Where players come back

With `teleport-on-release: true` (default), a released player goes to their bed
or respawn anchor. Without one they go to the world spawn. If that is blocked or
dangerous, they go to the closest safe spot on the surface of the spawn
protection area: `spawn-protection` blocks around it (`server.properties`), up to
32. The exact world spawn is still used if there is no safe spot, if
`spawn-protection` is 0, or if the respawn world has a ceiling like the Nether.

### Messages

Every message the plugin sends is set under `messages:` in `config.yml` and
uses [MiniMessage](https://docs.advntr.dev/minimessage/format.html) formatting.
Leave a value empty (`""`) to send nothing.

| Key | Sent when |
|-----|-----------|
| `died` | the player dies and starts waiting |
| `still-dead` | the player reconnects while still waiting |
| `action-bar` | each second while waiting, if `action-bar` is on |
| `respawned` | the wait ends and the player is released |
| `grace` | the post-respawn protection starts (`grace-period`) |
| `rescued` | another player brings them back (`rescue.enabled`) |
| `out-of-lives` | the player is out of lives |
| `action-bar-out-of-lives` | each second while out of lives, if `action-bar` is on |

Placeholders: `<time>` (time left), `<count>` (death number), `<lives>` (lives
left, or `unlimited` when `max-lives` is off), and `<rescuer>` in `rescued`. A
message that is not valid MiniMessage (for example one using legacy `§` colour
codes) is reported in the console and the default is used instead.

## Commands and permissions

| Command | Permission | |
|---------|------------|---|
| `/hcr status [player]` | none (others: `hardcorerespawn.admin`) | Death count, time left, next penalty, when deaths are next forgotten |
| `/hcr rescue <player>` | `hardcorerespawn.rescue` (default: everyone) | Pay to end a player's wait, if enabled |
| `/hcr list` | `hardcorerespawn.admin` | Everyone waiting, soonest first |
| `/hcr revive <player>` | `hardcorerespawn.admin` | End the wait now |
| `/hcr setdeaths <player> <n>` | `hardcorerespawn.admin` | Set the death count; does not end a wait |
| `/hcr reset <player>` | `hardcorerespawn.admin` | Forget deaths and end any wait |
| `/hcr reload` | `hardcorerespawn.admin` | Reload `config.yml` |

`hardcorerespawn.bypass` (default: nobody, not even ops) exempts a player: their
deaths are not tracked and they respawn normally.

## Behaviour notes

- Timers use real (wall-clock) time and keep counting while the player is
  offline. If the system clock is set back to before a death, that player's
  wait starts again from the corrected time.
- Time spent waiting does not count as surviving for `reset-count-after` and
  `forgive-one-every`. Time offline after the wait has ended does.
- Data lives in `plugins/HardcoreRespawn/data/hardcorerespawn.mv.db` (H2). All records are
  cached in memory; writes happen on a background thread straight after each
  change, so a crash does not lose recent deaths. If a write fails (e.g.
  a full disk) it is retried every 30 seconds. `/worldcore backup` includes the
  database. One made by a version
  with other tables is refused: use that version, or move the file away to
  start without data.
- A player stays in spectator until the teleport to their respawn point has
  finished, so they cannot be hurt on the way. Their player file is saved at
  that point, so a crash cannot leave them stuck in spectator.
- Not Folia-compatible.

## WorldCore

WorldCore is required. The plugin declares `depend: [WorldCore]`, so the server
does not load HardcoreRespawn unless WorldCore is installed and enabled first.

- Each counted death is added to the history of the base region the player
  died in, as `hardcorerespawn:death` with the player's name as the detail.
  Deaths outside every region are not recorded.
- The countdown is shown on WorldCore's shared action bar, as the line
  `hardcorerespawn:countdown`. It is removed when the wait ends.

It is built against WorldCore API 1.0.0. If WorldCore fails to start, is
incompatible, or refuses this plugin the `hardcorerespawn` namespace, the reason
is logged and the plugin disables itself.

## Building

```
make test        # run the test suite
make build       # test and build a jar for the default Paper target
make build-all   # test and build a jar for every supported Paper target into dist/<target>/
make clean       # remove all build output
```

`make build-all` builds the targets in parallel; limit how many run at once with
`make build-all JOBS=2`. The supported Paper targets and their Java releases are
listed in the `PAPER_TARGETS` variable in the `Makefile`.

The build downloads `worldcore-api` and `worldcore-testing` 1.0.0-SNAPSHOT for each Paper
version from the Forgejo package registry set in `gradle.properties`. Reading it
needs no token.

`.forgejo/workflows/ci.yml` builds and tests every Paper version on each push to
`master`, pull request and `v*` tag. Pushes to `master` and pull requests that
change no source or Gradle files are skipped; the `paths` lists in the workflow
say which files count. As each one passes, a push to `master` publishes
snapshots of the installable jar as `dev.example:hardcorerespawn`, with versions
ending in `-26.1-SNAPSHOT` and so on. A tag such as `v1.0.0` publishes
`1.0.0-26.1` and so on, then creates a release without attached files.
Publishing needs the Actions secret `PACKAGES_TOKEN`: an access token with the
`write:package` scope.
