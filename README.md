# Boss Tracker (client-side Fabric mod, Minecraft 26.3)

A small client-side utility. It reads text your game has already received and shows timers and statistics.
The one exception is the optional hotbar restore command described below.

See FEATURES.md for a plain-language list of every feature and command.

## What it does
- **Respawn timers from the Boss Wiki.** Open a boss's wiki page and the mod reads the live line
  "Respawn 28m 2s" and starts a countdown for that boss, shown on the HUD. Go back and open the page again
  to refresh it.
- Also starts a countdown when a boss-death chat message appears (needs the death pattern in config.json).
- Tracks "rare drop" messages per boss and builds drop-rate statistics (`/bt stats`).
- Groups drops into categories (royal gemstone / gemstone / rune by default) for averages.
- Counts kills since your last plain gemstone, to compare with the wiki's pity rule.
- Adds up ruble rewards per boss for rubles-per-kill averages.
- Tracks the ruble buff from its start and expiry chat messages.

## What it does NOT do (and how to check)
- No network access of any kind. No update checker, analytics or telemetry.
- Sends nothing to the server on its own. Commands starting with `/bt` or `/bosstracker` are handled on your own
  client. The ONE exception is `/bt hotbar restore` (alias `/bt hand restore`): only when you type it, the mod sends
  ordinary "swap slot" inventory clicks to put hotbar items back where you saved them (`HotbarKeeper.java`, one
  `handleContainerInput` call). It only moves items inside your own hotbar. It runs automatically ONLY if you turn on
  `/bt hotbar auto on` (off by default), and then gently: see the hotbar section.
  Check your server's rules before using it.
- No process launching, no reflection API, no dynamic class loading, no obfuscation.
- Only reads/writes files inside `.minecraft/config/bosstracker/`.

To verify yourself, from the project folder run:

    grep -rniE "java\.net|HttpClient|Socket|ProcessBuilder|Runtime\.getRuntime|java\.lang\.reflect|ClassLoader|Class\.forName|ClientPlayNetworking|https?://" src/

It should print nothing. The whole mod is three files: `Config.java`, `Tracker.java`, `BossTrackerClient.java`.
Its only dependencies are Fabric Loader and Fabric API.

## Build (Minecraft 26.3, Java 25)
1. Install JDK 25 (for example Eclipse Temurin 25).
2. Download the official Fabric template for your version: https://github.com/FabricMC/fabric-example-mod
   (switch to branch `26.3`, then Code > Download ZIP).
3. From the template, copy ONLY `gradlew`, `gradlew.bat` and the `gradle` folder into this project's folder.
   (Do not copy its `src` or `build.gradle`: the template splits client code into a separate source set, this
   project keeps everything in `src/main`.)
4. Open a terminal in this folder and run `gradlew build` (Windows) or `./gradlew build`.
5. The jar appears in `build/libs/`. Use the one WITHOUT `-sources` in its name and put it in
   `.minecraft/mods/` together with Fabric API.
The version numbers in `gradle.properties` match a Fabric Loader 0.20.1 / Fabric API 0.165.0+26.3 install.
If Gradle reports a version problem, use the numbers shown at https://fabricmc.net/develop for 26.3.

## Commands (client-side only)
/bt status | intervals | stats (opens the statistics window; also /bt gui) | stats <boss> (chat) | textstats | start <seconds> <boss> | clear [boss] | reload | dump | dumpscreen | resetstats

## Hotbar layout (for servers that scramble your hotbar)
- `/bt hotbar save` remembers what is in each of the 9 hotbar slots (by item name, ignoring digits).
- The mod shows a warning (chat once, plus a HUD line) when the hotbar no longer matches.
- `/bt hotbar auto on` (off by default) also restores it automatically. It checks twice a second (`hotbarCheckTicks`, default 10 ticks),
  acts only when the hotbar differs from the saved layout and has not changed since the previous check, sends the
  fewest swaps needed `hotbarSwapDelayTicks` (default 4) ticks apart, and tries at most `hotbarAutoMaxAttempts` (3)
  times per scramble, `hotbarAutoCooldownSeconds` (5) apart, before giving up and telling you.
- `/bt hotbar restore` swaps items back into their saved slots, a few ticks apart. `/bt hotbar show` and
  `/bt hotbar clear` list or forget the saved layout. `/bt hand ...` works the same way.
- Only slots that had an item when you saved are enforced. Items in your main inventory are never touched.

## Farming sessions and linked timers
`/bt session start [minutes]` counts statistics separately for that period and opens a report window when it ends.
Killing the Floating Lich King also starts a Skeleton King timer (`/bt link`). See FEATURES.md.

## Timer HUD
`/bt hud` opens an editor: drag the timers, change size and colour scheme, toggle background and shadow. Details and
the full list of settings are in FEATURES.md and `config.json`.

## Which respawn time is used
In this order: 1) an override in `config.json` (`respawnSeconds`), 2) the interval learned from a wiki page opened
within 2 minutes of your kill, 3) the built-in list in `BuiltInTimes.java`, 4) the default (30 minutes).
Opening a boss's wiki page always sets that boss's timer to the live countdown shown there. `/bt intervals` shows
the number in use for every boss and where it came from.

## Message formats it understands (taken from a real latest.log)
- Your kills: `Kraken got killed by <you>, Good job!`  (also `HydraKing`, `WrathofAthens`, ...). Boss names arrive
  without spaces; the mod treats "HydraKing", "Hydra King" and "hydra king" as the same boss.
- Rare drops: `Rare drop: Soul Dust x8, Lesser Soul Dust x27, Legendary Mysterious Chest` (a list with quantities).
- Single loot lines: `Gemstone: <name>` and `Rune: <name> (in your rune bag)`.
- Rubles: `You loot 121.0 Rubles.`
- Wiki page text: `Respawn 28m 2s`.
- Ruble balance: the scoreboard sidebar line `Rubles: * 408.96k` (read client-side, shown rounded).
- Buff price: `Click again to buy +50% Rubles for 15 minutes for 2,500 Rubles.` (shown before you confirm).
- Ruble buff: `Ruble Shop » +100% Rubles from kills for 15m.` starts it, `Ruble Shop » Your Ruble buff has worn off.` ends it.
- Server-wide kill announcements, which also cover kills by other players: `[Broadcast] Looks like someone killed Loki, I think it was <player>`,
  `... has been slain by ...`, `... got killed by ...`, `... has been banished by ...`.
- Boss names can contain spaces (`Floating Lich King got killed by ...`).

## Still guesses (not in the log yet)
- There is no separate Royal Gemstone line: royal gemstones are recognised by name (`royalGemPattern` in config.json).

## How loot is credited
Loot lines that arrive up to 3 seconds before, or 5 seconds after, your kill message are credited to that boss
(they often arrive a moment before it). This includes drops from the boss's minions. Adjust
`attributionBeforeSeconds` / `attributionWindowSeconds` in config.json. Only YOUR kills are counted for statistics;
the mod detects your name automatically (or set `playerName`). Timers start for any boss-kill message you receive.

## Troubleshooting
- Run `/bt dump` and open `config/bosstracker/chat-dump.txt` to see exactly what lines the mod received.
- Open a boss wiki page, wait a second, then `/bt dumpscreen` and open `screen-dump.txt` to see the text it found.
Note: dumps contain recent chat from other players. Remove anything private before sharing them.
