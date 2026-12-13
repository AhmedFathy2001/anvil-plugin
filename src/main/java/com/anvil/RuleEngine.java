package com.anvil;

import static java.lang.Math.*;
import static com.anvil.AnvilPlugin.empty;
import static java.util.Locale.ROOT;
import com.google.gson.*;
import java.util.*;
import java.util.function.*;

/**
 * The site's rule table (GET /api/plugin/rules), run locally. It decides only
 * what can't wait for the site: whether a moment deserves a screenshot, and the chat line to print
 * right away. The site matches the reported facts to tiles (POST /api/plugin/facts) and its answer
 * corrects each rule's count. Pure and RuneLite-free (RuleEngineTest).
 *
 * Counts are touched from two threads: the client thread raises them per event, the executor overwrites
 * them with the site's answer. Every method that reads or writes a count holds the engine's lock; each
 * runs in microseconds, so the client thread never waits on anything slow.
 */
class RuleEngine {
	static class Table {
		Map<String, List<DropRule>> drops = new HashMap<>();
		Map<String, List<KillRule>> kills = new HashMap<>();
		List<ValueRule> values = new ArrayList<>();
		List<StatRule> stats = new ArrayList<>();
		List<EventRule> events = new ArrayList<>();
		Proof proof = new Proof();
		Map<String, String> say = new HashMap<>();
		/** Source key ("pp:" for pickpocketing) -> item ids rare enough to maybe post: screenshot and let the site judge. */
		Map<String, Set<Integer>> rare = new HashMap<>();
		/** Every drop tile is done: item gains stop counting (the site's rule). */
		boolean blackout,
		/** A tile judges the fight: kill and clear facts carry the encounter (Encounter). */
			enc;
		/** Food, potion and spec limits, checked as they happen to say a run broke one (the site still judges). */
		List<Limit> lim = new ArrayList<>();
		/** The drinks that heal, by the start of their name. */
		List<String> heal = new ArrayList<>();
	}

	/** One tile's limits: {@code src} the fight (an NPC name, a run's name, "raid:toa"); {@code dl} a run's depth, past which nothing fails it. */
	static class Limit {
		int t, mf, md, dl, mh, pn;
		String label, po;
		List<String> src, sp, rn, ra;
		/** {@code bi}: banned gear, as the fight's gear ids arrive (RuneLite's base variants). */
		List<Integer> sx, bi;
		boolean f, p, s, hl, nd;
	}

	static class Rule {
		int t;
		String label;
		long have, of;
		List<String> src;
	}

	static class DropRule extends Rule {
		List<String> npcs;
		boolean simple;
		/** An item hunt's target (`label` the item, `hunt` the hunt): a popup and a line, never a fact (the drop report carries it). */
		String hunt;
	}

	static class KillRule extends Rule {
		String unit;
		/** {@code st}: kills in a row, broken by leaving the boss. */
		boolean quiet, coop, st;
	}

	static class ValueRule extends Rule {
		long min;
	}

	static class StatRule extends Rule {
		String on;
		List<String> names;
		long step;
		int[] active;
	}

	/**
	 * A tile judged on the spot (timed, deathless, lms, pvp, pvpLoot, diary, ca, clog, page, gain): the
	 * event must name one of {@code keys} ("*" or none = any), as the site expanded them; for timed and
	 * deathless the key is the activity the clear parser matches. {@code of} 0 = never counted.
	 */
	static class EventRule extends Rule {
		String on;
		Set<String> keys,
		/** Keys that never hit, even through a wildcard (a combat task the tile already counts). */
			no;
		/** The event's value must be at most this (null = no cap) and at least {@code min}. */
		Long max;
		long min;
		int party, lvl;
		boolean team, coop;
		Set<Integer> need;
		String say;
		/** Judged on the site only: never counted or said here (raid tiles: {@link #raid}). */
		boolean site;

		String key() { return empty(keys) ? "" : keys.iterator().next(); }
	}

	static class Proof {
		int min = 25;
		double frac = 0.25;
	}

	/** What one event comes to: lines to print now, the fact for the site, and whether to screenshot it. */
	static class Out {
		List<String> say = new ArrayList<>();
		List<JsonObject> facts = new ArrayList<>();
		boolean shot, coop,
		/** A gain was held for its tile's batch: flushGains sends it. */
			held,
		/** A stat tile reached its goal: the stat push goes now. */
			done;
		/** Tile id → its local count after this event, for the panel's optimistic rows. */
		Map<Integer, Long> raised = new HashMap<>(),
		/** Gain tile id → units credited now, relayed live to teammates. */
			gains = new HashMap<>();
		/** Drop tiles this event moved, as they stood, for the in-game "tile progress" popup. */
		List<Rule> toasts = new ArrayList<>();
		/** A kill in a row: the boss, watched until the player leaves it, and the tile's name. */
		String streak, streakLabel;
		/** Item hunt popups: the banner's three lines. */
		List<String[]> banners = new ArrayList<>();
		/** The hunt targets behind them, by item id: each gets its screenshot (the hunt shot in AnvilPlugin.emit). */
		Set<Integer> hunted = new LinkedHashSet<>();
	}


	volatile Table table;
	/** heldItems: an award credited off its kill line: the loot event that brings the same item later is that one (a fire cape).
	 *  held: gains held per tile until the batch goes or the tile completes. huntSeen: see {@link #huntFresh}. */
	Map<Integer, Long> seenItems = new HashMap<>(), heldItems = new HashMap<>(), held = new HashMap<>(), huntSeen = new HashMap<>();

	synchronized void hold(int itemId, long until) { heldItems.put(itemId, until); }
	Map<String, TreeSet<Long>> xpMinutes = new HashMap<>();
	/** This client's unconfirmed count for a tile: event rules build on it when the table is older. */
	volatile IntToLongFunction floor = t -> 0;
	/** A name's absolute count off the game's count line just read for it, else null. */
	volatile Function<String, Integer> counts = n -> null;

	synchronized void set(Table t) { table = t; }

	/** Could this item be rare enough to post? An npc or pickpocket drop on the site's rare table. */
	boolean rare(String kind, String source, int itemId) {
		var t = table;
		var p = "npc".equals(kind) ? "" : "pickpocket".equals(kind) ? "pp:" : null;
		var ids = t == null || p == null || source == null ? null : t.rare.get(p + source.toLowerCase());
		return ids != null && ids.contains(itemId);
	}

	boolean active() { return table != null; }

	boolean blackout() {
		var t = table;
		return t != null && t.blackout;
	}

	/** Drop or value tiles to credit: those also credit off the game's drop line. */
	boolean dropLines() {
		var t = table;
		return t != null && !(t.drops.isEmpty() && t.values.isEmpty());
	}

	boolean tracksKill(String name) {
		var t = table;
		return t != null && name != null && t.kills.containsKey(name.toLowerCase(ROOT));
	}

	/** Item ids some drop tile tracks (clog lines and inferred drops look items up by name). */
	Set<Integer> dropIds() {
		var t = table;
		var ids = new HashSet<Integer>();
		if (t != null) t.drops.keySet().forEach(k -> ids.add(Integer.valueOf(k)));
		return ids;
	}

	/** One kill/open/counter event: each moved name and its amount; a tile reached by several takes the largest, once. */
	synchronized Out kill(Map<String, Integer> moved, Collection<String> unverified, String inferred) {
		var out = new Out();
		var t = table;
		if (t == null) return out;
		var byRule = new IdentityHashMap<KillRule, Integer>();
		for (var e : moved.entrySet()) for (var r : t.kills.getOrDefault(e.getKey().toLowerCase(ROOT), List.of())) {
			byRule.merge(r, e.getValue(), Math::max);
			if (r.st && r.have < r.of) {
				out.streak = e.getKey();
				out.streakLabel = r.label;
			}
		}
		var any = false;
		for (var e : byRule.entrySet()) {
			var r = e.getKey();
			if (r.have >= r.of) continue;
			any = true;
			var n = min(e.getValue(), r.of - r.have);
			r.have += n;
			out.raised.put(r.t, r.have);
			out.coop |= r.coop;
			out.shot |= r.have >= r.of || milestone(n, r.have, r.of, t.proof);
			if (!r.quiet) out.say.add(fill(t, "kill", r, "{unit}", r.unit == null ? "kill" : r.unit));
		}
		if (!any) return out;
		var f = fact("kill");
		var n = new JsonObject();
		moved.forEach(n::addProperty);
		f.add("n", n);
		var c = new JsonObject();
		moved.keySet().forEach(k -> {
			var v = counts.apply(k);
			if (v != null) c.addProperty(k, v);
		});
		if (c.size() > 0) f.add("c", c);
		if (!empty(unverified)) {
			var u = new JsonArray();
			unverified.forEach(u::add);
			f.add("unv", u);
		}
		out.facts.add(put(f, "inf", inferred));
		return out;
	}

	/** One loot event ({@code items} as [id, qty]); a repeat of an item within the dedup window is the same loot fired twice. */
	synchronized Out loot(String source, String kind, List<int[]> items, Integer party, String inferred, long now, Object... kv) {
		var out = new Out();
		var t = table;
		if (t == null || items == null) return out;
		var sent = new JsonArray();
		Set<DropRule> said = Collections.newSetFromMap(new IdentityHashMap<>());
		for (int[] it : items) {
			var rules = t.drops.get("" + it[0]);
			if (rules == null) continue;
			// Marked seen only once a rule takes it (below), and never by a new log slot's "clog" line: that
			// line counts one of the item ahead of the kill's own loot, which must still land (the fang a
			// source-limited tile refused under the line; the other 449 of a 450 stack).
			var clog = "clog".equals(kind);
			var last = seenItems.get(it[0]);
			if (!clog && last != null && now - last < 3_000 /* DEDUP_MS */) continue;
			var held = heldItems.get(it[0]);
			if (!clog && held != null && now < held) continue;
			var any = false;
			Boolean huntOk = null;
			for (var r : rules) {
				// The rule's sources (or not PvP, when it names none) and its npcs, when it names any.
				if ((!empty(r.src) ? !r.src.contains(kind) : "pvp".equals(kind)) || !empty(r.npcs) && !DropSource.sourceMatches(r.npcs, source) || r.simple && r.have >= r.of) continue;
				if (r.hunt != null) {
					// A pet or a new log slot reports the same item again a moment later: one popup for it.
					if (huntOk == null) huntOk = huntFresh(it[0], now);
					if (huntOk && said.add(r)) hunt(out, t, r, it[0]);
					continue;
				}
				any = true;
				if (r.simple) {
					r.have = min(r.of, r.have + max(1, it[1]));
					out.raised.put(r.t, r.have);
				} else if (!said.add(r)) continue;
				out.say.add(fill(t, r.simple ? "drop" : "dropPlain", r));
				out.toasts.add(snap(r));
			}
			if (any) {
				if (!clog) seenItems.put(it[0], now);
				var pair = new JsonArray();
				pair.add(it[0]);
				pair.add(it[1]);
				sent.add(pair);
			}
		}
		if (sent.size() == 0) return out;
		out.shot = true;
		var f = fact("loot", source, kind);
		f.add("items", sent);
		out.facts.add(put(put(f, "party", party, "inf", inferred), kv));
		return out;
	}

	/** A priced haul, for loot-value tiles. */
	synchronized Out value(String source, String kind, long gp) {
		var out = new Out();
		var t = table;
		if (t == null || gp <= 0) return out;
		var bank = "bank".equals(kind);
		for (var r : t.values) {
			var total = r.min <= 0;
			// A bank is a reading, not a haul: never summed, and judged until its tile is met.
			if ((total ? bank || r.have >= r.of : gp < r.min || bank && r.have >= r.of) || !valueSourceOk(r.src, source, kind)) continue;
			r.have = total ? min(r.of, r.have + gp) : r.of;
			out.raised.put(r.t, r.have);
			out.say.add(fill(t, "value", r, "{gp}", gp(gp)));
		}
		if (out.say.isEmpty()) return out;
		out.shot = true;
		var f = fact("value", source, kind);
		f.addProperty("gp", gp);
		out.facts.add(f);
		return out;
	}



	boolean huntFresh(int itemId, long now) {
		var last = huntSeen.put(itemId, now);
		return last == null || now - last > 10_000;
	}

	/** A pet the game announced (no loot event): the popup and line of every hunt it is a target of. */
	synchronized Out hunted(int itemId, long now) {
		var out = new Out();
		var t = table;
		var rules = t == null ? null : t.drops.get("" + itemId);
		if (rules == null || !huntFresh(itemId, now)) return out;
		for (var r : rules) if (r.hunt != null) hunt(out, t, r, itemId);
		return out;
	}

	/** An item hunt target's line, popup and screenshot. */
	static void hunt(Out out, Table t, DropRule r, int itemId) {
		out.say.add(fill(t, "hunt", r, "{hunt}", r.hunt));
		out.banners.add(new String[]{"Item hunt", r.hunt, r.label});
		out.hunted.add(itemId);
	}

	/** Does the table carry an item hunt's targets? */
	boolean hasHunts() {
		var t = table;
		return t != null && t.drops.values().stream().anyMatch(rs -> rs.stream().anyMatch(r -> r.hunt != null));
	}

	/** Is any event rule of this kind open? */
	boolean has(String on) {
		var t = table;
		return t != null && t.events.stream().anyMatch(r -> on.equals(r.on));
	}

	/** The keys open {@code on} rules list beside {@code key}: on a gain tile, the item's other ids. */
	Set<String> keysWith(String on, String key) {
		var t = table;
		var out = new HashSet<String>();
		if (t != null) for (var r : t.events) if (on.equals(r.on) && r.keys != null && r.keys.contains(key)) out.addAll(r.keys);
		out.remove(key);
		return out;
	}

	/** Hits a rule taking any of these keys, or any key ("*", or none listed), unless it lists one as {@code no}. */
	static Predicate<EventRule> named(String... ks) {
		return r -> (r.no == null || Arrays.stream(ks).noneMatch(r.no::contains))
				&& (r.keys == null || r.keys.contains("*") || Arrays.stream(ks).anyMatch(r.keys::contains));
	}

	/**
	 * Open rules of kind {@code on} that {@code hit} names, {@code claim}ed, whose gates pass: the value
	 * against max/min, the exact party, the whole party from the team ({@code teamWhy} says why not).
	 * A refusal with a template ({@code on.max}, {@code on.party}, ...) is said into {@code no}. Counts nothing.
	 */
	synchronized List<EventRule> match(String on, Predicate<EventRule> hit, long value, String x, int party, String teamWhy, IntPredicate claim, List<String> no) {
		var out = new ArrayList<EventRule>();
		var t = table;
		if (t == null) return out;
		for (var r : t.events) {
			if (r.site || !on.equals(r.on) || r.of > 0 && max(r.have, floor.applyAsLong(r.t)) >= r.of || !hit.test(r) || claim != null && !claim.test(r.t)) continue;
			var why = r.max != null && value > r.max ? "max" : value < r.min ? "min" : r.party > 0 && party != r.party ? "party" : r.team && teamWhy != null ? "team" : null;
			if (why == null) out.add(r);
			else if (t.say.containsKey(on + "." + why)) no.add(fill(t, on + "." + why, r, "{x}", x, "{seen}", "" + party, "{party}", "" + r.party, "{why}", teamWhy));
		}
		return out;
	}

	/**
	 * Count a matched rule by {@code n} (no more than it still needs), say its line ({x} filled) and add
	 * its tile fact with the extras {@code kv}. A gain is held for its tile's batch until it completes the tile.
	 */
	synchronized Out credit(Out o, EventRule r, long n, String x, Object... kv) {
		var t = table;
		if (t == null) return o;
		if (r.of > 0) {
			r.have = max(r.have, floor.applyAsLong(r.t));
			if (r.have >= r.of) return o;
			n = min(n, r.of - r.have);
			r.have += n;
			o.raised.put(r.t, r.have);
		}
		var gain = "gain".equals(r.on);
		var key = r.say != null ? r.say : r.on;
		if (t.say.containsKey(key) && !(gain && held.containsKey(r.t))) o.say.add(fill(t, key, r, "{x}", x));
		if (gain) {
			o.gains.merge(r.t, n, Long::sum);
			n = held.merge(r.t, n, Long::sum);
			if (r.have < r.of) {
				o.held = true;
				return o;
			}
			held.remove(r.t);
		}
		o.shot = true;
		o.coop |= r.coop;
		// A popup like a drop's (a log slot, a diary, a task): never a gain's, which ticks too often.
		if (!gain) o.toasts.add(snap(r));
		o.facts.add(tile(r.t, n, kv));
		return o;
	}

	/** One event against the rules of kind {@code on}: each one it names and passes, credited (a gain by {@code value}, else 1). */
	synchronized Out event(String on, Predicate<EventRule> hit, long value, String x, IntPredicate claim, Object... kv) {
		var o = new Out();
		for (var r : match(on, hit, value, x, 0, null, claim, o.say)) credit(o, r, "gain".equals(on) ? value : 1, x, kv);
		return o;
	}

	/** TEMP debug: the rules of kind {@code on}, as the matcher sees them. */
	synchronized String debugRules(String on) {
		var t = table;
		if (t == null) return "no table";
		var sb = new StringBuilder();
		for (var r : t.events) if (on.equals(r.on)) sb.append(" [t=").append(r.t).append(" '").append(r.label).append("' have=").append(r.have).append(" of=").append(r.of)
				.append(" floor=").append(floor.applyAsLong(r.t)).append(" site=").append(r.site).append(" keys=").append(r.keys == null ? "null" : r.keys.size() > 8 ? r.keys.size() + " incl " + String.join(",", new ArrayList<>(r.keys).subList(0, 8)) : String.join(",", r.keys)).append("]");
		return sb.length() == 0 ? "none of kind " + on : sb.toString();
	}

	/** Every held gain, as count-only facts (the batch timer, logout, hop). */
	synchronized Out flushGains() {
		var o = peekGains();
		held.clear();
		return o;
	}

	/** The held gains as flushGains would send them, still held. */
	synchronized Out peekGains() {
		var o = new Out();
		held.forEach((t, n) -> o.facts.add(tile(t, n)));
		return o;
	}

	/** A multi-run timed tile's {have, of}; null for anything else. */
	synchronized long[] runs(int id) {
		var t = table;
		if (t != null) for (var r : t.events) if (r.t == id && "timed".equals(r.on) && r.of > 1) return new long[]{r.have, r.of};
		return null;
	}

	/** The longest key of a raid rule this clear {@code names} (the most exact mode), or null. */
	String raidKey(Predicate<String> names) {
		var t = table;
		String key = null;
		if (t != null) for (var r : t.events) if ("raid".equals(r.on) && r.keys != null) for (var k : r.keys) if ((key == null || k.length() > key.length()) && names.test(k)) key = k;
		return key;

	}

	/** A raid clear for the site to judge: one fact ({@code kv} in pairs) and a screenshot, nothing said or counted. */
	static Out raid(Object... kv) {
		var o = new Out();
		o.shot = true;
		o.facts.add(put(fact("raid"), kv));
		return o;
	}

	/** A `tile` fact: the tile, the amount, and extras in pairs (a null value is left out). */
	static JsonObject tile(int id, long n, Object... kv) { return put(put(fact("tile"), "t", id, "n", n), kv); }

	static JsonObject put(JsonObject f, Object... kv) {
		for (int i = 0; i + 1 < kv.length; i += 2) {
			var v = kv[i + 1];
			if (v instanceof Number) f.addProperty((String) kv[i], (Number) v);
			else if (v instanceof Boolean) f.addProperty((String) kv[i], (Boolean) v);
			else if (v != null) f.addProperty((String) kv[i], v.toString());
		}
		return f;
	}

	/** Skill XP gained: a line per clean step crossed, only while the skill is actually being trained. */
	synchronized Out xp(String skill, long gained, long now) {
		var minutes = xpMinutes.computeIfAbsent(key(skill), k -> new TreeSet<>());
		var minute = now / 60_000;
		minutes.add(minute);
		minutes.headSet(minute - 60).clear();
		return stat("xp", skill, gained, minutes, minute);
	}

	/** A boss / activity count moved (a KC line). */
	synchronized Out kc(String name, long gained) { return stat("kc", name, gained, null, 0); }

	/** A stat name as the site spells rule names: letters and digits, so "Kree'Arra" and "kree arra" meet. */
	static String key(String s) { return s == null ? "" : s.toLowerCase(ROOT).replaceAll("[^a-z0-9]", ""); }

	Out stat(String on, String name, long gained, TreeSet<Long> minutes, long minute) {
		var out = new Out();
		var t = table;
		if (t == null || gained <= 0 || name == null) return out;
		var key = key(name);
		for (var r : t.stats) {
			if (!on.equals(r.on) || r.names == null || !r.names.contains(key) || r.have >= r.of) continue;
			var before = r.have;
			r.have = min(r.of, r.have + gained);
			out.raised.put(r.t, r.have);
			if (r.have >= r.of) {
				out.done = true;
				out.say.add(fill(t, "done", r));
			} else if (r.step > 0 && r.have / r.step > before / r.step && busy(r.active, minutes, minute)) out.say.add(fill(t, on, r));
		}
		return out;
	}

	/** Gains in at least active[0] distinct minutes of the last active[1]; no gate when none is set. */
	static boolean busy(int[] active, TreeSet<Long> minutes, long minute) {
		return active == null || active.length < 2 || minutes == null || minutes.subSet(minute - active[1] + 1, true, minute, true).size() >= active[0];
	}

	/** The site's answer: every touched tile's real count replaces the local guess. Returns lines to print. */
	synchronized List<String> adopt(JsonObject reply) {
		var lines = new ArrayList<String>();
		var t = table;
		if (t == null || reply == null) return lines;
		if (reply.has("credits")) for (var el : reply.getAsJsonArray("credits")) {
			var c = el.getAsJsonObject();
			// A refused credit's count isn't the tile's: the next config's table says what is.
			if (c.has("ok") && !c.get("ok").getAsBoolean()) continue;
			int id = c.get("t").getAsInt();
			var have = c.get("have").getAsLong();
			var of = c.get("of").getAsLong();
			for (var r : all(t)) if (r.t == id && r.of > 0) {
				r.have = have;
				r.of = of;
			}
		}
		if (reply.has("notes")) reply.getAsJsonArray("notes").forEach(n -> lines.add(n.getAsString()));
		return lines;
	}

	/** A live push's counts (tile id → the team's count): every rule on that tile, stats too, rises to it. */
	synchronized void raise(Map<Integer, Long> have) {
		var t = table;
		if (t == null) return;
		var rules = all(t);
		rules.addAll(t.stats);
		for (var r : rules) {
			var n = have.get(r.t);
			if (n != null && r.of > 0) r.have = max(r.have, n);
		}
	}

	/** The rule as it stands now, for the popup: read outside the lock, it must not see the next answer land. */
	static Rule snap(Rule r) {
		var s = new Rule();
		s.t = r.t;
		s.label = r.label;
		s.have = r.have;
		s.of = r.of;
		return s;
	}

	static List<Rule> all(Table t) {
		var out = new ArrayList<Rule>(t.values);
		t.drops.values().forEach(out::addAll);
		t.kills.values().forEach(out::addAll);
		out.addAll(t.events);
		return out;
	}

	/** A grindy kill tile screenshots only on proof steps (and completion); a small one on every credit. */
	static boolean milestone(long added, long current, long required, Proof p) {
		if (required < p.min) return true;
		var step = max(1.0, required * p.frac);
		return floor(current / step) > floor((current - added) / step);
	}

	/** "PvP" = a player kill, "Bank" = the bank's worth (only ever when named), else a source name; none = any loot. */
	static boolean valueSourceOk(List<String> sources, String source, String kind) {
		var bank = "bank".equals(kind);
		if (empty(sources)) return !bank;
		for (var s : sources) if (s != null && (s.equalsIgnoreCase("PvP") ? "pvp".equals(kind) : s.equalsIgnoreCase("Bank") ? bank : !bank && s.equalsIgnoreCase(source))) return true;
		return false;
	}

	/** Some open value tile is judged on the bank's worth. */
	synchronized boolean banks() {
		var t = table;
		return t != null && t.values.stream().anyMatch(r -> r.src != null && r.src.stream().anyMatch("Bank"::equalsIgnoreCase));
	}

	static JsonObject fact(String k) { return put(new JsonObject(), "k", k); }

	static JsonObject fact(String k, String source, String kind) {
		var f = fact(k);
		f.addProperty("src", source);
		f.addProperty("kind", kind);
		return f;
	}

	static String fill(Table t, String key, Rule r, String... extra) {
		var s = t.say.getOrDefault(key, "{label} ({have}/{of})");
		var f = r.of >= 10_000 ? "%,d" : "%d";
		s = s.replace("{label}", r.label == null ? "" : r.label)
			.replace("{have}", String.format(ROOT, f, r.have))
			.replace("{of}", String.format(ROOT, f, r.of))
			.replace("{pct}", "" + (r.of > 0 ? r.have * 100 / r.of : 0));
		for (int i = 0; i + 1 < extra.length; i += 2) s = s.replace(extra[i], extra[i + 1] == null ? "" : extra[i + 1]);
		return s;
	}

	/** One line per kind per board (label's " · board"), "+N more"; past 3 boards, "Tracked kill on 5 boards: …". */
	static List<String> fold(List<String> lines) { return fold(lines, 3); }

	/** {@code maxBoards}: past this many boards one kind becomes a single "… on N boards" line. */
	static List<String> fold(List<String> lines, int maxBoards) {
		var by = new LinkedHashMap<String, Map<String, List<String>>>();
		for (var s : lines) {
			int c = s.indexOf(": "), b = s.lastIndexOf(" \u00b7 ");
			by.computeIfAbsent(c < 0 ? s : s.substring(0, c), k -> new LinkedHashMap<>())
				.computeIfAbsent(b < 0 ? "" : s.substring(b).replaceAll(" \\([^(]*\\)!?$|!$", ""), k -> new ArrayList<>()).add(s);
		}
		var out = new ArrayList<String>();
		by.forEach((head, boards) -> {
			if (boards.size() > maxBoards) {
				var first = boards.values().iterator().next().get(0);
				out.add(more(head + " on " + boards.size() + " boards" + first.substring(head.length()), boards.values().stream().mapToInt(List::size).sum()));
			} else boards.values().forEach(l -> out.add(more(l.get(0), l.size())));
		});
		return out;
	}

	static String more(String s, int n) { return n > 1 ? s + " +" + (n - 1) + " more" : s; }

	static String gp(long gp) {
		return gp >= 1_000_000 ? String.format(ROOT, "%.1fM gp", gp / 1_000_000.0)
			: gp >= 1_000 ? String.format(ROOT, "%.0fk gp", gp / 1_000.0) : gp + " gp";
	}
}
