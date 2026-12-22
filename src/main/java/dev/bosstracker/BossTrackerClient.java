package dev.bosstracker;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Passive client-side utility. It only READS text the game already received (chat/system messages and
 * the text of server "dialog" screens such as the Boss Wiki that you open yourself).
 * It never sends packets, clicks buttons, or types anything.
 */
public final class BossTrackerClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("bosstracker");

    private static Config config;
    private static Tracker tracker;
    private static final HotbarKeeper HOTBAR = new HotbarKeeper();

    private static volatile boolean openGui;
    private static volatile boolean openHud;
    private static volatile boolean openSessionReport;

    private static volatile boolean hotbarOut;
    private int mismatchSamples;
    private boolean hotbarAlerted;
    private int tick;
    private boolean nameSet;
    private Screen watched;
    private int openTicks;

    @Override
    public void onInitializeClient() {
        config = Config.load();
        tracker = new Tracker(config);

        // 1) Read incoming messages (server "system" messages and normal chat).
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) tracker.onMessage(message.getString());
        });
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, time) ->
                tracker.onMessage(message.getString()));

        // 2) Once per tick: watch for opened wiki screens, update timers, autosave.
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            tick++;
            HOTBAR.tick(mc, config.hotbarSwapDelayTicks);
            if (!nameSet && mc.player != null) {
                tracker.setPlayerName(mc.player.getName().getString());
                nameSet = true;
            }
            if (openGui) {
                openGui = false;
                mc.setScreenAndShow(new StatsScreen(tracker.bossRows()));
            }
            if (openHud) {
                openHud = false;
                mc.setScreenAndShow(new HudEditScreen(config, tracker));
            }
            if (openSessionReport) {
                openSessionReport = false;
                mc.setScreenAndShow(new StatsScreen(tracker.sessionRows(), "Farming session", tracker.sessionSubtitle(), false));
            }
            Screen s = mc.gui.screen();
            if (s != null && s.getClass().getName().contains(".dialog.")) {
                if (s != watched) {
                    watched = s;
                    openTicks = 0;
                } else {
                    openTicks++;
                }
                // Look shortly after it opens, and once more in case the layout was rebuilt.
                if (openTicks == 3 || openTicks == 20) scanDialog(s);
            } else {
                watched = null;
            }
            if (tick % 5 == 0) {
                tracker.refreshHud();
                tracker.sampleBalance(readRublesLine(mc), System.currentTimeMillis());
            }
            if (tick % Math.max(5, config.hotbarCheckTicks) == 0) {
                checkHotbar(mc);
                if (config.autoRestoreHotbar) HOTBAR.autoCheck(mc, tick, config);
            }
            if (tick % 20 == 0 && mc.player != null) {
                for (String note : tracker.tickSecond()) {
                    mc.player.sendSystemMessage(Component.literal("[BossTracker] " + note));
                }
                if (tracker.consumeSessionFinished()) {
                    // clicking the green text runs /bt session report, which opens the stats window
                    mc.player.sendSystemMessage(Component.literal("[BossTracker] Farming session finished. ")
                            .append(Component.literal("[Click here to see your stats]").withStyle(style -> style
                                    .withColor(ChatFormatting.GREEN)
                                    .withUnderlined(true)
                                    .withClickEvent(new ClickEvent.RunCommand("/bt session report"))))
                            .append(Component.literal(" (or type /bt session report)")));
                }
            }
            if (tick % 600 == 0) tracker.save();
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> tracker.save());

        // 3) Draw the timers on screen (only reads cached text, so it is cheap every frame).
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.HOTBAR,
                Identifier.fromNamespaceAndPath("bosstracker", "timers"),
                BossTrackerClient::drawHud);

        // 4) Commands, all handled locally on your client. Never sent to the server.
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(root("bosstracker"));
            dispatcher.register(root("bt"));
        });
    }

    /**
     * Compares the hotbar with the saved layout once per check interval (default 20 ticks = 1 second). This only
     * reads, so it costs the server nothing. It warns you with one chat message plus a HUD line. Putting items back
     * automatically is a separate opt-in step (HotbarKeeper.autoCheck).
     */
    private void checkHotbar(Minecraft mc) {
        if (!config.hotbarAlert || mc.player == null || !HOTBAR.hasLayout()) {
            clearHotbarWarning();
            return;
        }
        int bad = HOTBAR.mismatches(mc);
        if (bad == 0) {
            clearHotbarWarning();
            return;
        }
        // With the default once-a-second cadence one sample is enough; a faster cadence needs two to skip a sync blip.
        if (++mismatchSamples < (config.hotbarCheckTicks >= 10 ? 1 : 2)) return;
        hotbarOut = true;
        if (!hotbarAlerted && !HOTBAR.isRestoring() && !config.autoRestoreHotbar) {
            hotbarAlerted = true;
            mc.player.sendSystemMessage(Component.literal("[BossTracker] Your hotbar is out of order (" + bad
                    + " slot(s)). Type /bt hotbar restore to fix it, or /bt hotbar save to keep the new layout."));
        }
    }

    private void clearHotbarWarning() {
        hotbarOut = false;
        mismatchSamples = 0;
        hotbarAlerted = false;
    }

    /** The sidebar line that holds your ruble balance (e.g. "Rubles: * 408.96k"), or null if the sidebar has none. */
    private static String readRublesLine(Minecraft mc) {
        if (mc.level == null) return null;
        Scoreboard board = mc.level.getScoreboard();
        Objective sidebar = board.getDisplayObjective(DisplaySlot.SIDEBAR);
        if (sidebar == null) return null;
        for (PlayerScoreEntry entry : board.listPlayerScores(sidebar)) {
            if (entry.isHidden()) continue;
            // build the line the way the game draws it: team prefix + name + team suffix
            String text = PlayerTeam.formatNameForTeam(board.getPlayersTeam(entry.owner()), entry.ownerName()).getString();
            if (text.toLowerCase(Locale.ROOT).contains("rubles")) return text;
        }
        return null;
    }

    private static void drawHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (!config.showHud || mc.player == null || mc.gui.hud.isHidden() || mc.gui.screen() instanceof HudEditScreen) return;
        HudRenderer.draw(graphics, mc, config, tracker.hudLines(),
                hotbarOut ? "Hotbar out of order: /bt hotbar restore" : null, config.hudX, config.hudY);
    }

    // ------------------------------------------------------------------ wiki screen reading

    private void scanDialog(Screen screen) {
        List<String> texts = new ArrayList<>();
        List<String> debug = new ArrayList<>();
        String title = Tracker.strip(screen.getTitle().getString());
        debug.add("SCREEN CLASS: " + screen.getClass().getName());
        debug.add("TITLE: " + title);
        walk(screen.children(), texts, debug, 0);
        tracker.onWikiScreen(title, texts, debug);
    }

    /** Collect the text of every widget on the screen, descending into containers (e.g. the scroll area). */
    private static void walk(List<? extends GuiEventListener> children, List<String> texts, List<String> debug, int depth) {
        if (depth > 8) return;
        String pad = "  ".repeat(depth + 1);
        for (GuiEventListener child : children) {
            String name = child.getClass().getSimpleName();
            if (child instanceof AbstractWidget widget) {
                String text = Tracker.strip(widget.getMessage().getString());
                debug.add(pad + name + (text.isEmpty() ? "" : ": " + text));
                if (!text.isEmpty()) texts.add(text);
            } else {
                debug.add(pad + name);
            }
            if (child instanceof ContainerEventHandler container) {
                walk(container.children(), texts, debug, depth + 1);
            }
        }
    }

    // ------------------------------------------------------------------ commands

    private static LiteralArgumentBuilder<FabricClientCommandSource> root(String name) {
        return ClientCommands.literal(name)
                .then(ClientCommands.literal("status").executes(c -> {
                    tracker.statusLines().forEach(l -> reply(c.getSource(), l));
                    return 1;
                }))
                .then(ClientCommands.literal("intervals").executes(c -> {
                    tracker.intervalLines().forEach(l -> reply(c.getSource(), l));
                    return 1;
                }))
                .then(hotbarNode("hotbar"))
                .then(hotbarNode("hand"))
                .then(ClientCommands.literal("timers")
                        .executes(c -> {
                            tracker.intervalLines().forEach(l -> reply(c.getSource(), l));
                            return 1;
                        })
                        .then(ClientCommands.literal("list").executes(c -> {
                            tracker.intervalLines().forEach(l -> reply(c.getSource(), l));
                            return 1;
                        }))
                        .then(ClientCommands.literal("add")
                                .then(ClientCommands.argument("boss and time", StringArgumentType.greedyString())
                                        .suggests(BossTrackerClient::bossSuggestions)
                                        .executes(c -> {
                                            reply(c.getSource(), tracker.setRespawnFromText(StringArgumentType.getString(c, "boss and time"), false));
                                            config.save();
                                            return 1;
                                        })))
                        .then(ClientCommands.literal("edit")
                                .then(ClientCommands.argument("boss and time", StringArgumentType.greedyString())
                                        .suggests(BossTrackerClient::bossSuggestions)
                                        .executes(c -> {
                                            reply(c.getSource(), tracker.setRespawnFromText(StringArgumentType.getString(c, "boss and time"), true));
                                            config.save();
                                            return 1;
                                        })))
                        .then(ClientCommands.literal("remove")
                                .then(ClientCommands.argument("boss", StringArgumentType.greedyString())
                                        .suggests(BossTrackerClient::bossSuggestions)
                                        .executes(c -> {
                                            reply(c.getSource(), tracker.removeRespawn(StringArgumentType.getString(c, "boss")));
                                            config.save();
                                            return 1;
                                        }))))
                .then(ClientCommands.literal("session")
                        .executes(c -> {
                            tracker.sessionStatusLines().forEach(l -> reply(c.getSource(), l));
                            return 1;
                        })
                        .then(ClientCommands.literal("start")
                                .executes(c -> {
                                    reply(c.getSource(), tracker.startSession(Math.max(1, config.sessionDefaultMinutes)));
                                    return 1;
                                })
                                .then(ClientCommands.argument("minutes", IntegerArgumentType.integer(1, 720)).executes(c -> {
                                    reply(c.getSource(), tracker.startSession(IntegerArgumentType.getInteger(c, "minutes")));
                                    return 1;
                                })))
                        .then(ClientCommands.literal("stop").executes(c -> {
                            reply(c.getSource(), tracker.stopSession());
                            return 1;
                        }))
                        .then(ClientCommands.literal("status").executes(c -> {
                            tracker.sessionStatusLines().forEach(l -> reply(c.getSource(), l));
                            return 1;
                        }))
                        .then(ClientCommands.literal("report").executes(c -> {
                            openSessionReport = true;
                            return 1;
                        })))
                .then(ClientCommands.literal("link")
                        .executes(c -> {
                            tracker.linkLines().forEach(l -> reply(c.getSource(), l));
                            return 1;
                        })
                        .then(ClientCommands.literal("add")
                                .then(ClientCommands.argument("spec", StringArgumentType.greedyString()).executes(c -> {
                                    reply(c.getSource(), tracker.addLink(StringArgumentType.getString(c, "spec")));
                                    config.save();
                                    return 1;
                                })))
                        .then(ClientCommands.literal("remove")
                                .then(ClientCommands.argument("spec", StringArgumentType.greedyString()).executes(c -> {
                                    reply(c.getSource(), tracker.removeLink(StringArgumentType.getString(c, "spec")));
                                    config.save();
                                    return 1;
                                }))))
                .then(ClientCommands.literal("buff").executes(c -> {
                    tracker.buffLines().forEach(l -> reply(c.getSource(), l));
                    return 1;
                }))
                .then(ClientCommands.literal("notimer")
                        .executes(c -> {
                            reply(c.getSource(), noTimerSummary());
                            return 1;
                        })
                        .then(ClientCommands.literal("list").executes(c -> {
                            reply(c.getSource(), noTimerSummary());
                            return 1;
                        }))
                        .then(ClientCommands.literal("add")
                                .then(ClientCommands.argument("boss", StringArgumentType.greedyString()).executes(c -> {
                                    String boss = StringArgumentType.getString(c, "boss");
                                    boolean added = tracker.addNoTimer(boss);
                                    config.save();
                                    reply(c.getSource(), added ? boss + " is now counted in the statistics but never timed."
                                            : boss + " was already on the no-timer list.");
                                    return 1;
                                })))
                        .then(ClientCommands.literal("remove")
                                .then(ClientCommands.argument("boss", StringArgumentType.greedyString()).executes(c -> {
                                    String boss = StringArgumentType.getString(c, "boss");
                                    boolean removed = tracker.removeNoTimer(boss);
                                    config.save();
                                    reply(c.getSource(), removed ? boss + " gets respawn timers again."
                                            : boss + " was not on the no-timer list.");
                                    return 1;
                                }))))
                .then(ClientCommands.literal("hud")
                        .executes(c -> {
                            openHud = true;
                            return 1;
                        })
                        .then(ClientCommands.literal("toggle").executes(c -> {
                            config.showHud = !config.showHud;
                            config.save();
                            reply(c.getSource(), "Timer HUD " + (config.showHud ? "shown." : "hidden."));
                            return 1;
                        }))
                        .then(ClientCommands.literal("reset").executes(c -> {
                            config.resetHud();
                            config.save();
                            reply(c.getSource(), "HUD position and look reset.");
                            return 1;
                        })))
                .then(ClientCommands.literal("gui").executes(c -> {
                    openGui = true;
                    return 1;
                }))
                .then(ClientCommands.literal("textstats").executes(c -> {
                    tracker.statsLines(null).forEach(l -> reply(c.getSource(), l));
                    return 1;
                }))
                .then(ClientCommands.literal("stats")
                        .executes(c -> {
                            openGui = true;
                            return 1;
                        })
                        .then(ClientCommands.argument("boss", StringArgumentType.greedyString()).executes(c -> {
                            tracker.statsLines(StringArgumentType.getString(c, "boss"))
                                    .forEach(l -> reply(c.getSource(), l));
                            return 1;
                        })))
                .then(ClientCommands.literal("start")
                        .then(ClientCommands.argument("seconds", IntegerArgumentType.integer(1))
                                .then(ClientCommands.argument("boss", StringArgumentType.greedyString()).executes(c -> {
                                    String boss = StringArgumentType.getString(c, "boss");
                                    int secs = IntegerArgumentType.getInteger(c, "seconds");
                                    tracker.startTimer(boss, secs * 1000L);
                                    reply(c.getSource(), "Timer started for " + boss + " (" + Tracker.fmt(secs * 1000L) + ").");
                                    return 1;
                                }))))
                .then(ClientCommands.literal("clear")
                        .executes(c -> {
                            tracker.clearTimers();
                            reply(c.getSource(), "All timers cleared.");
                            return 1;
                        })
                        .then(ClientCommands.argument("boss", StringArgumentType.greedyString()).executes(c -> {
                            String boss = StringArgumentType.getString(c, "boss");
                            reply(c.getSource(), tracker.clearTimer(boss) ? "Cleared " + boss + "." : "No timer named " + boss + ".");
                            return 1;
                        })))
                .then(ClientCommands.literal("reload").executes(c -> {
                    config = Config.load();
                    tracker.reload(config);
                                reply(c.getSource(), "Config reloaded.");
                    return 1;
                }))
                .then(ClientCommands.literal("dump").executes(c -> {
                    try {
                        reply(c.getSource(), "Last chat lines saved to " + tracker.dumpChat());
                    } catch (Exception e) {
                        reply(c.getSource(), "Could not write file: " + e.getMessage());
                    }
                    return 1;
                }))
                .then(ClientCommands.literal("dumpscreen").executes(c -> {
                    try {
                        reply(c.getSource(), "Last wiki screen saved to " + tracker.dumpScreen());
                    } catch (Exception e) {
                        reply(c.getSource(), "Could not write file: " + e.getMessage());
                    }
                    return 1;
                }))
                .then(ClientCommands.literal("resetstats").executes(c -> {
                    tracker.resetStats();
                    reply(c.getSource(), "Drop statistics reset.");
                    return 1;
                }));
    }

    /** /bt hotbar save | restore | show | clear | auto [on|off]   (also available as /bt hand ...) */
    private static LiteralArgumentBuilder<FabricClientCommandSource> hotbarNode(String name) {
        return ClientCommands.literal(name)
                .then(ClientCommands.literal("save").executes(c -> {
                    reply(c.getSource(), HOTBAR.save(Minecraft.getInstance()));
                    return 1;
                }))
                .then(ClientCommands.literal("restore").executes(c -> {
                    reply(c.getSource(), HOTBAR.restore(Minecraft.getInstance()));
                    return 1;
                }))
                .then(ClientCommands.literal("show").executes(c -> {
                    reply(c.getSource(), HOTBAR.show());
                    return 1;
                }))
                .then(ClientCommands.literal("clear").executes(c -> {
                    reply(c.getSource(), HOTBAR.clear());
                    return 1;
                }))
                .then(ClientCommands.literal("check")
                        .executes(c -> {
                            reply(c.getSource(), "Hotbar is checked every " + Math.max(5, config.hotbarCheckTicks)
                                    + " ticks (20 ticks = 1 second). Change it with /bt hotbar check <ticks>, 5 to 200.");
                            return 1;
                        })
                        .then(ClientCommands.argument("ticks", IntegerArgumentType.integer(5, 200)).executes(c -> {
                            config.hotbarCheckTicks = IntegerArgumentType.getInteger(c, "ticks");
                            config.save();
                            reply(c.getSource(), "Hotbar check interval set to " + config.hotbarCheckTicks + " ticks.");
                            return 1;
                        })))
                .then(ClientCommands.literal("auto")
                        .executes(c -> {
                            reply(c.getSource(), "Hotbar auto-restore is " + (config.autoRestoreHotbar ? "ON" : "OFF")
                                    + ". Use /bt hotbar auto on or off.");
                            return 1;
                        })
                        .then(ClientCommands.literal("on").executes(c -> {
                            config.autoRestoreHotbar = true;
                            config.save();
                            reply(c.getSource(), "Hotbar auto-restore ON. Checks every " + config.hotbarCheckTicks
                                    + " ticks; after a scramble settles it sends the fewest swaps needed, "
                                    + config.hotbarSwapDelayTicks + " ticks apart (max " + config.hotbarAutoMaxAttempts
                                    + " tries, " + config.hotbarAutoCooldownSeconds + " s apart).");
                            return 1;
                        }))
                        .then(ClientCommands.literal("off").executes(c -> {
                            config.autoRestoreHotbar = false;
                            config.save();
                            reply(c.getSource(), "Hotbar auto-restore OFF. The mod only warns you now.");
                            return 1;
                        })));
    }

    /** Tab completion for boss names: type a few letters, press Tab. */
    private static CompletableFuture<Suggestions> bossSuggestions(CommandContext<FabricClientCommandSource> ctx, SuggestionsBuilder builder) {
        String typedKey = Tracker.key(builder.getRemaining().toLowerCase(Locale.ROOT));
        for (String name : tracker.knownBossNames()) {
            if (typedKey.isEmpty() || Tracker.key(name).contains(typedKey)) builder.suggest(name);
        }
        return builder.buildFuture();
    }

    private static String noTimerSummary() {
        List<String> list = tracker.noTimerList();
        return "No-timer list (counted in statistics, never timed): " + (list.isEmpty() ? "(none)" : String.join(", ", list))
                + ". Use /bt notimer add <boss> or /bt notimer remove <boss>.";
    }

    private static void reply(FabricClientCommandSource src, String msg) {
        src.sendFeedback(Component.literal(msg));
    }
}
