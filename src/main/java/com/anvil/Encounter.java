package com.anvil;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.*;

/**
 * One fight, for the site's gear rules and "cheapest gear" tiles: every item worn or held while it
 * lasted (gear, or a supply: food, potions, anything stackable) and what was eaten or drunk. A boss
 * fight runs from our first hit to its kill; a raid or minigame from entry to its completion. The
 * site judges it; nothing is decided here. Client thread only.
 */
final class Encounter {
	static final long KEEP_MS = 300_000;
	Set<Integer> gear = new LinkedHashSet<>(), supplies = new LinkedHashSet<>();
	/** Every bite and every sip, repeats kept: a score weighs how many. */
	List<Integer> ate = new ArrayList<>(), drank = new ArrayList<>();
	/** NPCs we hit (which bosses a raid had), and the other players seen fighting what we fought. */
	Set<String> npcs = new LinkedHashSet<>(), fighters = new LinkedHashSet<>();
	/** Spells cast (a click's spell name, or "autocast N" for the autocast setting on an attack), and special attacks used. */
	List<String> casts = new ArrayList<>();
	int specs;
	boolean on, any;
	long lastHit, endedAt, startedAt, castAt;
	/** The last spell clicked, kept when no fight is on: the cast that starts one lands a moment later. */
	String lastCast;

	void start(long now) {
		gear.clear();
		supplies.clear();
		ate.clear();
		drank.clear();
		npcs.clear();
		fighters.clear();
		casts.clear();
		specs = 0;
		on = any = true;
		lastHit = startedAt = now;
		if (lastCast != null && now - castAt < 10_000) casts.add(lastCast);
	}

	void end(long now) {
		if (on) endedAt = now;
		on = false;
	}

	void see(int id, boolean supply) {
		if (on && id > 0) (supply ? supplies : gear).add(id);
	}

	void used(String option, int id) {
		if (!on || id <= 0 || option == null) return;
		if (option.equalsIgnoreCase("Eat") && ate.size() < 500) ate.add(id);
		else if (option.equalsIgnoreCase("Drink") && drank.size() < 500) drank.add(id);
	}

	void cast(String spell) {
		lastCast = spell;
		castAt = System.currentTimeMillis();
		if (on && spell != null && casts.size() < 300) casts.add(spell);
	}

	/** The fight a kill or clear fact carries: the one on now, or one that just ended. */
	JsonObject json(long now) {
		if (!any || !on && now - endedAt > KEEP_MS) return null;
		var n = new JsonArray();
		npcs.forEach(n::add);
		var c = new JsonArray();
		casts.forEach(c::add);
		// t: how long the fight lasted (first hit to the kill, or to our death), seconds.
		return BingoApiClient.obj("g", arr(gear), "s", arr(supplies), "e", arr(ate), "d", arr(drank), "n", n, "p", fighters.size() + 1,
				"c", c, "sa", specs, "t", ((on ? now : endedAt) - startedAt) / 1000);
	}

	static JsonArray arr(Collection<Integer> s) {
		var a = new JsonArray();
		s.forEach(a::add);
		return a;
	}
}
