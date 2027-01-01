package com.anvil;

import static com.anvil.AnvilPlugin.*;
import java.util.*;
import java.util.function.*;

/**
 * The raid-run gates a timed or deathless tile can add on top of "the raid was completed": the ToA
 * raid level the run ended at, and who was in it. Each returns null when the run passes, else the
 * reason it doesn't, worded for the player's chat box.
 */
class RaidGates {
	/** Only ToA has a raid level; a floor on any other raid's tile is ignored rather than failing it. */
	static boolean isToa(String activity) { return activity != null && activity.toLowerCase(Locale.ROOT).contains("tombs of amascut"); }

	/**
	 * {@code level} is the raid level the raid ENDED at — read at the chest, because a failed
	 * time-limit invocation only takes its cut once the party reaches the chest room (the caller
	 * holds the run until then). 0 = it couldn't be read.
	 */
	static String raidLevel(String activity, int minLevel, int level) {
		if (minLevel <= 0 || !isToa(activity)) return null;
		return level <= 0 ? msg("raidLvlUnread") : level >= minLevel ? null : msg("raidLvlLow", level, minLevel);
	}

	/**
	 * Every player seen in the raid is on the team. {@code seen} is everyone rendered in the instance
	 * (you included) and {@code partySize} the party the game reports: seeing fewer names than that
	 * means someone was never on screen, so the run can't be vouched for.
	 */
	static String partyFromTeam(Collection<String> seen, Set<String> team, int partySize) {
		if (empty(team)) return msg("raidNoRoster");
		int named = 0;
		for (var name : seen) {
			var n = Rsn.normalize(name);
			if (n.isEmpty()) continue;
			if (!team.contains(n)) return msg("raidNotTeam", name);
			named++;
		}
		return partySize > named ? msg("raidSawFew", named, partySize) : null;
	}

	/**
	 * The raid party from the game's own list: how many slots are taken (a dead raider's still is), and
	 * their names into {@code mates}, whichever room they are in. An empty slot can keep the last
	 * party's name, so only a taken one's is read.
	 */
	static int party(int slots, IntUnaryOperator slot, IntFunction<String> name, Set<String> mates) {
		int n = 0;
		for (int i = 0; i < slots; i++) if (slot.applyAsInt(i) > 0) {
			n++;
			var who = Rsn.normalize(name.apply(i));
			if (!who.isEmpty()) mates.add(who);
		}
		return n;
	}
}
