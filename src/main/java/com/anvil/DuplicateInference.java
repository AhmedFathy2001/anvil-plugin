package com.anvil;

import java.util.*;
import java.util.function.*;
import com.anvil.PluginConfigResponse.DropFacts;

/**
 * Which item a "funny feeling" line was about.
 *
 * <p>A duplicate pet ("…would have been followed") and a duplicate champion's scroll ("…would have
 * received a Champion's scroll") name nothing: there is no item, no loot event and no collection-log
 * line. What the player was doing names it. A pet comes from what was just killed or looted, or from
 * the skill just trained; a champion's scroll comes from exactly one kind of monster.
 *
 * <p>Every answer here is a guess the site flags for staff, so ambiguity returns null rather than a
 * pick: a wrong credit costs a reviewer more than a manual proof does.
 */
class DuplicateInference {
	/** The one pet {@code source} drops, or null when it drops none or several. A boss hit in one of its forms ("Doom of Mokhaiotl (Burrowed)") is that boss. */
	static String petForSource(DropFacts facts, String source) {
		var want = source == null ? "" : source.trim().toLowerCase(Locale.ROOT);
		var found = onlyPet(facts, want, pet -> pet.sources != null
			&& pet.sources.stream().anyMatch(s -> s != null && s.trim().toLowerCase(Locale.ROOT).equals(want)));
		var plain = DropSource.inGameNpcName(want);
		return found != null || plain.equals(want) ? found : petForSource(facts, plain);
	}

	/** The one skilling pet {@code skill} gives, or null. */
	static String petForSkill(DropFacts facts, String skill) {
		var want = skill == null ? "" : skill.trim();
		return onlyPet(facts, want, pet -> "skill".equals(pet.kind) && want.equalsIgnoreCase(pet.skill));
	}

	/** The single pet matching {@code test}, or null when none or several do (or {@code want} is blank). */
	static String onlyPet(DropFacts facts, String want, Predicate<DropFacts.Pet> test) {
		if (facts == null || facts.pets == null || want.isEmpty()) return null;
		String found = null;
		for (var e : facts.pets.entrySet()) if (e.getValue() != null && test.test(e.getValue())) {
			if (found != null) return null;
			found = e.getKey();
		}
		return found;
	}

	// Champion's scrolls by NPC name, checked in order: "x*" is a prefix (hobgoblin before goblin),
	// "*x" a suffix, anything else the whole name. The table is champion-scrolls.json.
	static final List<List<String>> CHAMPION_SCROLLS = DiskFiles.table("champion-scrolls.json");

	/** The champion's scroll item id {@code npc} drops, or null. */
	static Integer championScrollFor(String npc) {
		if (npc == null) return null;
		var n = npc.trim().toLowerCase(Locale.ROOT);
		for (var r : CHAMPION_SCROLLS) {
			var k = r.get(0);
			if (k.endsWith("*") ? n.startsWith(k.substring(0, k.length() - 1))
				: k.startsWith("*") ? n.endsWith(k.substring(1)) : n.equals(k)) return Integer.valueOf(r.get(1));
		}
		return null;
	}
}
