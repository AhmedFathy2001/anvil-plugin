package com.anvil;

import static net.runelite.api.gameval.VarPlayerID.*;
import lombok.*;
import java.util.*;
import java.util.function.*;

/**
 * The hiscores counters that are neither a boss nor a skill — clue completions per tier, Colosseum
 * glory, collection-log slots — read from the client instead of waited for.
 *
 * <p>The site can score a tile on any of these, but its only source was the 15-minute hiscores
 * sweep, so "20 elite clues" sat still while every other tile on the board moved within seconds of
 * the kill. The game already knows these numbers; this is just reporting them.
 *
 * <p><b>Only counters the client can actually read are here.</b> The site also offers LMS, PvP
 * Arena and Bounty Hunter — those are hiscores RANKS with no in-game equivalent — and GOTR, which
 * has per-game varbits but no absolute rifts-closed total. Soul Wars is left out for a subtler
 * reason: the varp is a spendable zeal BALANCE while the hiscores counter is zeal EARNED, and a
 * balance is not a smaller-but-honest version of a total, it's a different number. All of those
 * keep their sweep-only behaviour, which is what they had before this existed.
 *
 * <p>Values are absolute and the server keeps {@code max(hiscores, pushed)}, so a counter the
 * client hasn't populated yet (an unsynced collection log reads 0) can never walk a tile backwards.
 * Zero and negative reads are dropped here anyway rather than sent as a no-op request.
 *
 * <p>RuneLite-free apart from the id constants, so the mapping is unit-testable without a client.
 */
class ActivityStats {
	/** Where a counter lives — the two id spaces are separate, so {@code varp} picks the reader. */
	@RequiredArgsConstructor
	static class Source {
		final boolean varp;
		final int id;
	}

	/** Site tracked-stat key -> where to read it. Keys mirror lib/hiscoresActivities.ts exactly; the table is activity-stats.json. */
	static final Map<String, Source> SOURCES = new LinkedHashMap<>();

	/** The site's key for the summed clue total, which has no single counter of its own. */
	static final String CLUES_ALL = "cluesAll";

	static {
		for (var r : DiskFiles.table("activity-stats.json")) SOURCES.put(r.get(0), new Source(r.get(1).equals("varp"), Integer.parseInt(r.get(2))));
	}

	/** Every key this can report, for callers that want to filter the site's list down to the real ones. */
	static Set<String> readableKeys() {
		var keys = new HashSet<>(SOURCES.keySet());
		keys.add(CLUES_ALL);
		return keys;
	}

	static boolean isReadable(String key) { return key != null && (SOURCES.containsKey(key) || CLUES_ALL.equals(key)); }

	/**
	 * True when a varbit/varp change could have moved one of these counters, so the caller can
	 * re-read on the event rather than polling every tick.
	 *
	 * <p>Only the varbit ids are matched, not the varps that back them — a caller that misses an
	 * edge here loses nothing but latency, because the periodic re-read is the actual guarantee.
	 * Passing -1 (RuneLite's "not a varbit"/"not a varp") never matches.
	 */
	static boolean isTrigger(int varbitId, int varpId) {
		for (var s : SOURCES.values()) if (s.varp ? s.id == varpId : s.id == varbitId) return true;
		return false;
	}

	/**
	 * Read every wanted key the client can answer for. Unknown or unreadable keys are skipped, as
	 * are non-positive values — a counter reading 0 is almost always one the client hasn't synced
	 * (an unopened collection log), and pushing it would be a request that changes nothing.
	 *
	 * @param wanted the site's tracked activity keys; null/empty reads nothing
	 * @param varbit reads a varbit by id (normally {@code client::getVarbitValue})
	 * @param varp   reads a varplayer by id (normally {@code client::getVarpValue})
	 */
	static Map<String, Integer> read(Collection<String> wanted, IntUnaryOperator varbit, IntUnaryOperator varp) {
		var out = new LinkedHashMap<String, Integer>();
		if (wanted == null) return out;
		for (var key : wanted) {
			if (key == null) continue;
			var k = key.trim();
			int value;
			if (CLUES_ALL.equals(k)) {
				// The clue tiers (the "clues…" sources, in hiscores order) summed.
				value = 0;
				for (var e : SOURCES.entrySet()) if (e.getKey().startsWith("clues")) value += Math.max(0, varbit.applyAsInt(e.getValue().id));
			} else {
				var s = SOURCES.get(k);
				if (s == null) continue; // a rank-based or unreadable key — the hiscores sweep still covers it
				value = (s.varp ? varp : varbit).applyAsInt(s.id);
			}
			if (value > 0) out.put(k, value);
		}
		return out;
	}

	/**
	 * Unique collection-log slots obtained, or 0 when the client can't answer (the log hasn't synced
	 * this session, or the count exceeds its own maximum and is therefore not what we think it is).
	 * 0 when the log is unread or the count exceeds its own maximum.
	 */
	static int clogSlots(IntUnaryOperator varp) {
		int obtained = varp.applyAsInt(COLLECTION_COUNT), total = varp.applyAsInt(COLLECTION_COUNT_MAX);
		return obtained > 0 && total > 0 && obtained <= total ? obtained : 0;
	}

	/**
	 * Total collection-log slots in the game, or 0 when unreadable. Needed to place the Gilded rank,
	 * which is a proportion of the total rather than a fixed number (see {@link ClogRank}).
	 */
	static int clogSlotsMax(IntUnaryOperator varp) { return Math.max(0, varp.applyAsInt(COLLECTION_COUNT_MAX)); }
}
