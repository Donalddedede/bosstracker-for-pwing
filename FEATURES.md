# Boss Tracker: what this mod does

Client-side Fabric mod for Minecraft 26.3. Everything below runs on your own computer. The whole source is three
small areas of code: reading chat and wiki text (`Tracker.java`, `BossTrackerClient.java`), the statistics window
(`StatsScreen.java`) and the hotbar helper (`HotbarKeeper.java`).

## Features

**1. Boss respawn timers**
- Starts a countdown when your chat shows a boss kill (`<Boss> got killed by <you>`), and also when the server announces a kill by
  ANOTHER player (the `[Broadcast] Looks like someone killed ...` messages). Other players' kills only start timers; statistics
  still count just your own. If a boss still does not track, `/bt unmatched` lists kill-like messages the mod did not recognise.
- Opening a boss's wiki page reads the live "Respawn 28m 2s" line and sets that boss's timer to match.
- Timers are drawn on the HUD, and a chat note appears when a boss should have respawned.
- Timers survive restarting the game.
- Respawn time used, in order: your `config.json` override, the time learned from the wiki right after a kill,
  the built-in list (`BuiltInTimes.java`), then 30 minutes. `/bt intervals` shows each boss and its source.
- Boss names are matched ignoring spaces, case and (parentheses), so HydraKing = Hydra King.

**2. Statistics** (only your own kills, since the mod was installed)
- Kills, rare drops with quantities, gemstones, runes, royal gemstones, rubles (total and per kill), and
  kills since your last gemstone (the wiki's pity rule).
- `/bt stats` opens a chest-style window with a boss list and item icons. Chat versions are available too.
- Loot lines within 3 seconds before or 5 seconds after your kill message are credited to that boss.
  This includes drops from the boss's minions, so ruble averages are approximate.

**1c. Editing respawn times in the game**
- `/bt timers` lists the respawn time used for every boss and where it came from.
- `/bt timers add Hydra King 3m` sets a boss's time (or adds a new boss); `/bt timers edit ...` changes one that already
  exists; `/bt timers remove Hydra King` goes back to the built-in/wiki time. The time can come first or last and can be
  `20m`, `5m 30s`, `1h30m`, `5:30`, `90s` or just `20` (minutes).
- Press Tab while typing a name to complete it from the known bosses. Partial names and small typos are matched too
  ("hydr" or "Hidra King" find Hydra King); if several bosses fit, it lists them instead of guessing.
- Your times win over the wiki and the built-in list, and are saved in `config.json`. They apply from the next kill.

**2a. Linked timers**
- Killing the Floating Lich King also starts a Skeleton King timer of the same length. The pairs are in `linkedTimers`
  in config.json. `/bt link` lists them, `/bt link add <boss killed> > <boss that also gets a timer>` and
  `/bt link remove <boss killed> > <boss>` change them.

**2b. Farming sessions**
- `/bt session start [minutes]` (default 60) starts a stopwatch with its own statistics: kills, drops, gems, runes and
  rubles are counted separately from your all-time numbers, only while it runs. The HUD shows the time left.
- When it ends you get a chat message with green clickable text; clicking it (or typing `/bt session report`) opens a
  window with the session's statistics and rubles per hour. `/bt session status`, `/bt session stop` also exist.

**2c. Timer HUD customisation**
- `/bt hud` opens an editor. Move the timer block three ways: click it and click again to drop it, hold and drag it, or use the
  < > ^ v buttons and the arrow keys. A grey debug line at the bottom shows what input the editor is receiving.
  make it smaller or larger (50% to 300%), switch the colour scheme, and turn the background and text shadow on or off.
- Timers are colour-coded by time left: far away, under 5 minutes, under 1 minute, and respawned. Four schemes:
  default, colorblind-friendly, high contrast, plain white. Exact colours (#RRGGBB), the time thresholds, background
  darkness and the maximum number of lines are in `config.json`.
- `/bt hud toggle` hides or shows it, and `/bt hud reset` restores the defaults. Changes save as you make them.

**3. Ruble buff timer**
- Starts a countdown from the buff-start message and clears it on the expiry message.
- When a buff ends, the mod adds up every "You loot N Rubles" line from the buff's length counted back from the end and reports
  in chat: rubles looted, how much of that the bonus gave you (loot lines already include the bonus, so it is total x
  bonus / (100 + bonus)), the price you paid (read from the shop's "Click again to buy" prompt) and the net result.
  `/bt buff` shows the current buff, the last report and the running total. Turn the report off with `buffSummary`.
- It also reads your ruble balance from the "Rubles:" line on the scoreboard sidebar, just after the buff starts and just after it
  ends. Rubles that arrive without a chat message are then counted as income, and if your balance rose by less than the chat
  lines add up to, the report says you spent some. `/bt buff` shows the balance it is reading. Turn this off with `buffUseBalance`.
- Wording confirmed from a real log ("Ruble Shop » +100% Rubles from kills for 15m" and "Your Ruble buff has worn off"). The HUD shows the bonus, for example "Ruble buff +100%: 14:32".

**4. Wiki screen reader**
- Reads the visible text of server "dialog" screens you open yourself (the Boss Wiki) to find respawn times.
- It never clicks anything on those screens.

**5. Hotbar layout helper**
- `/bt hotbar save` remembers which item sits in each hotbar slot (by item name, digits ignored).
- A read-only check warns you (one chat message, plus a HUD line) when your hotbar no longer matches.
- `/bt hotbar restore` swaps items back into their saved slots when you type it, inside your own hotbar only. The
  swaps are sent a few ticks apart, not all at once. `/bt hand ...` is an alias.
- Optional automatic mode, OFF by default (`/bt hotbar auto on`, turn off with `/bt hotbar auto off`). It exists
  because moving items by hand over and over can lag servers, so it is built to send very little:
  - It looks at the hotbar twice a second (`hotbarCheckTicks`, default 10 ticks; 20 ticks = 1 second). Looking sends
    nothing. Change it with `/bt hotbar check <ticks>`.
  - It acts only if the hotbar differs from the saved layout AND has not changed since the previous check, so a
    scramble that is still happening is left alone.
  - It sends the fewest swaps possible, `hotbarSwapDelayTicks` (default 4) ticks apart.
  - Never while a screen is open, and never touches your main inventory.
  - At most `hotbarAutoMaxAttempts` (3) tries per scramble, `hotbarAutoCooldownSeconds` (5) seconds apart, then it
    stops and tells you.

**6. Diagnostics**
- `/bt dump` saves the last chat lines the mod received. `/bt dumpscreen` saves the text it found on the last wiki
  screen. Both are written to local files so patterns can be corrected.

## Commands
| Command | What it does |
|---|---|
| `/bt status` | Active timers |
| `/bt intervals` | Respawn time in use per boss and where it came from |
| `/bt stats` or `/bt gui` | Open the statistics window |
| `/bt stats <boss>` | One boss, in chat |
| `/bt textstats` | All-boss summary, in chat |
| `/bt start <boss> [time]` | Start a timer by hand: `5m 30s`, `90s`, `5:30`, `1h`; no time = the boss's respawn time |
| `/bt unmatched` | Kill-like messages the mod did not recognise |
| `/bt clear [boss]` | Clear one or all timers |
| `/bt hotbar save / restore / show / clear` | Hotbar layout (alias: `/bt hand ...`) |
| `/bt hotbar auto on / off` | Automatic hotbar restore (default off) |
| `/bt hotbar check [ticks]` | Show or set how often the hotbar is checked (default 10 ticks) |
| `/bt hud` | Edit the timer HUD: drop, drag, size, colours |
| `/bt timers [add / edit / remove]` | List, add, change or remove respawn times; names are auto-completed and typo-tolerant |
| `/bt session [start [minutes] / stop / status / report]` | Farming session with its own stats |
| `/bt link [add / remove <a> > <b>]` | Linked timers (default: Floating Lich King > Skeleton King) |
| `/bt buff` | Current ruble buff, last profit report, running total |
| `/bt notimer [add / remove <boss>]` | Bosses counted in statistics but never timed |
| `/bt hud toggle` / `/bt hud reset` | Hide or show the HUD / restore its defaults |
| `/bt reload` | Re-read `config.json` |
| `/bt dump`, `/bt dumpscreen` | Diagnostic files |
| `/bt resetstats` | Erase drop statistics |

## What it never does
- No internet access: no update checks, analytics or telemetry. Nothing is uploaded anywhere.
- Writes only inside `.minecraft/config/bosstracker/` (config, saved data, hotbar layout, diagnostic dumps).
- Sends nothing to the server by default. The only thing it can ever send is hotbar swap clicks: when you type
  `/bt hotbar restore`, or, only if you turned `/bt hotbar auto on`, when it finds a scrambled hotbar (limits above).
  Check your server's rules before using either.
- No hidden code: no process launching, reflection or dynamic loading. Anyone can check with the `grep` command in
  the README.

## Known limits
- Mass-spawn mobs (default: EvilElf) are counted in the statistics but never get a respawn timer. Manage the list with
  `/bt notimer add|remove|list`. They are left out of the all-boss totals; a button in the stats window includes them.
  `ignoreBosses` in config.json drops a mob from tracking entirely.
- Built for Minecraft 26.3 with Fabric Loader 0.20.x and Fabric API.
- Royal gemstones are recognised by name: Chipped, Flawed, Normal, Flawless or Perfect Amethyst, Skull, Topaz, Diamond,
  Emerald, Ruby or Sapphire. Every other `Gemstone:` drop counts as a plain gemstone. Change `royalGemPattern` in
  config.json if that is wrong.
- Kills by other players are not counted. Boss names missing from the built-in list use the wiki or 30 minutes.
