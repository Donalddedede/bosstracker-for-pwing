package dev.bosstracker;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Default respawn times (in seconds) supplied by the player. Used only when neither config.json nor a
 * wiki-learned time is known. Names are matched ignoring spaces, case and anything in (parentheses).
 */
final class BuiltInTimes {
    private BuiltInTimes() {}

    /** Shown by /bt intervals. */
    static final Map<String, Integer> SECONDS = new LinkedHashMap<>();
    /** Alternative spellings of the same bosses (not listed separately). */
    static final Map<String, Integer> ALIASES = new LinkedHashMap<>();

    private static void m(String name, int minutes) {
        SECONDS.put(name, minutes * 60);
    }

    private static void h(String name, int hours) {
        SECONDS.put(name, hours * 3600);
    }

    static {
        m("Hydra King", 3);
        m("Wrath of Athens", 6);
        m("Medusa", 5);
        m("Minotaur King", 5);
        m("Cyclops King", 6);
        m("Brewmaster", 5);
        m("Anubis", 20);
        m("Beta Snail", 5);
        m("Budder Brain", 10);
        m("King Athran", 20);
        m("Justicar", 20);
        m("Skeleton Queen", 15);
        m("Skeleton King", 30);
        m("Frankie Jr", 2);
        m("Spider King", 2);
        m("Garaclone", 30);
        m("Winged Beast", 30);
        m("Glacia", 10);
        m("Enigmus", 10);
        m("Fenrir", 8);
        m("Lycidas", 5);
        m("Jormungandr", 15);
        m("Treasure Thief", 5);
        m("Lunatic", 10);
        m("Crystaler", 20);
        m("Jotnar Leader", 5);
        m("Captain Balthier", 5);
        m("Ark", 10);
        m("Gladys", 15);
        m("Hooded Figure", 30);
        m("Fire Starter Clone", 10);
        m("Gatekeeper", 5);
        m("Legionnaire King", 10);
        m("Satyr King", 10);
        m("Hex Lord Halazzi", 3);
        m("Bandit Leader", 5);
        h("Goro", 8);
        h("Mauro", 12);
        h("Solaris", 2);

        ALIASES.put("Leggionaire King", 600);
        ALIASES.put("Legionaire King", 600);
    }
}
