package com.anvil;

import java.util.*;

class PluginConfigResponse {
	/** When this config was asked for (client clock): what it says about completions is as of then. Not on the wire. */
	transient long asOf;
	/**
	 * The site's capability list. The plugin never gates on site versions (the site deploys first);
	 * the only one read is {@code push-ws}, a runtime switch. Contract: docs/PLUGIN_WIRE.md in the site repo.
	 */
	ServerInfo server;

	static class ServerInfo {
		List<String> capabilities;
		/** The push socket's host when not the site's own (BingoApiClient#pushHost). */
		String push;
	}

	boolean siteHasFeat(String capability) { return server != null && server.capabilities != null && server.capabilities.contains(capability); }

	// ── WHICH CLAN, AND WHICH OTHERS ──────────────────────────────────────────────────────────
	//
	// One Anvil serves every clan, so the site address names none of them and the server picks
	// one from the token: a live event first, then the latest-started of several, then the newest
	// seat. That guess is nearly always right and completely invisible, which is the problem — a
	// member on two boards had no way to see which one their drops were filing into.
	//
	// So the server says which clan it answered for, and lists the rest. The plugin addresses the one
	// it means with a /c/<slug> prefix from then on, and offers the list as a dropdown.
	//
	// Null on a site that predates this (see the `clan-switch` capability): then there is one clan,
	// the address names it, and there was never a choice to make.

	/** The clan THIS response is about — whatever named it: a path, a host, or the token. */
	ClanRef activeClan;

	/** Every clan the token's owner holds a seat in. Empty/null on an older site. */
	List<ClanRef> clans;

	static class ClanRef {
		/**
		 * gameName: the verified in-game clan-channel name; may differ from the site's display name.
		 * kind: 'member' or 'guest' — a dropdown says which of these is your home. Null on activeClan.
		 */
		String slug, name, gameName, kind;
		/**
		 * boostNameStops: the clan-admin chosen boosted-name palette; null on older sites or the default
		 * look. boostNameDarkStops: the clan's own look for dark / light surfaces (null: adapt
		 * boostNameStops). Drawn as-is.
		 */
		List<String> boostNameStops, boostNameDarkStops;
		/** The most relevant thing running here, or null. */
		ClanBoard live;
		/**
		 * boostLevel: the clan boost level in force; zero on older sites.
		 *
		 * liveCount: how many things are running here in total — boards plus the competition.
		 *
		 * {@link #live} is one line in a dropdown, so it names ONE. Without this a clan running five
		 * boards reads exactly like a clan running one, and the named board is an arbitrary pick
		 * presented as the whole answer. Zero on a site too old to send it, which is indistinguishable
		 * from "nothing running" — and on such a site there is no count to show anyway.
		 */
		int boostLevel, liveCount;
		/**
		 * A creator space, not a clan. One person can be in several of each, so every dropdown row
		 * says which it is. False on an older site.
		 */
		boolean space;
	}

	/**
	 * A live board in one of the person's clans.
	 *
	 * A {@link HomeBoard} plus its kind. The event id is load-bearing: a co-hosted event belongs to
	 * every host, so the same board arrives listed under each of them and the id is the only thing
	 * that says so.
	 */
	static class ClanBoard extends HomeBoard {
		/**
		 * "bingo" or "weekly" — and half of this thing's identity.
		 *
		 * A board id and a competition id come out of different tables and collide freely, so anything
		 * deduping across clans has to key on the PAIR. Null on a site that predates the field, where
		 * only boards were ever reported.
		 */
		String kind;
		// tilesComplete is zero on a weekly: a competition has a leaderboard, not a board to fill.

		/** True for a SOTW/BOTW — no board to fill, so no progress bar and no tile tally. */
		boolean isWeekly() { return "weekly".equals(kind); }
	}

	/**
	 * The clans worth offering in a switcher, home first.
	 *
	 * A single clan is not a choice, so it is not a dropdown — the panel hides the control entirely
	 * rather than showing one option that does nothing.
	 */
	List<ClanRef> switchClans() { return clans == null ? Collections.emptyList() : clans; }

	/** The slug this response was resolved for, or null on a site that does not say. */
	String activeClanSlug() { return activeClan == null || activeClan.slug == null || activeClan.slug.isEmpty() ? null : activeClan.slug; }

	EventInfo event;
	TeamInfo team;
	PlayerInfo player;
	/** The clan's display name (sidebar clan-filter label + logged-out home card). Null on older sites. */
	String clanName;
	/**
	 * Server-resolved board summary keyed to the token's USER (linked member → live enrollment) —
	 * lets the sidebar show the home board at the login screen, before an in-game account resolves.
	 * Null when the user isn't enrolled in a live event (or on older sites).
	 */
	HomeBoard homeBoard;

	static class HomeBoard extends BoardTally {
		/**
		 * WHICH board this is. Zero on a site that predates the field.
		 *
		 * <p>Load-bearing for the same reason {@link ClanBoard#eventId} is: a co-hosted board is
		 * reported by every host, so the panel has to be able to say that the summary it is
		 * rendering and a row under "Also live" are one event rather than two.</p>
		 */
		int eventId;
		String eventName;
	}

	/** Every live board this character is on, the addressed one first: the plugin tracks them all. */
	List<HomeBoard> boards;

	/** Is any board live? Its tiles ride the tracked lists and the rule table, tagged by board. */
	boolean live() { return boards != null && !boards.isEmpty(); }

	/** Set while this character is in a running Boss Rush: its kills are reported with no board live. */
	Boolean rush,
	/** A tracked tile judges ToA invocations: read the party's Invocations tab, and nudge in the lobby when it hasn't been. */
	toaInvos;

	boolean rushLive() { return Boolean.TRUE.equals(rush); }

	/** Is this board one of them? */
	boolean live(int eventId) { return boards != null && boards.stream().anyMatch(b -> b.eventId == eventId); }

	/**
	 * THE WHOLE BOARD'S FRACTION, from the server — not from what this plugin can see.
	 *
	 * <p>The tracked lists carry only tiles the plugin can DETECT: a drop, a KC, an XP goal. A manual
	 * tile never arrives, so counting the rows in hand denominated a 25-tile board at 10 and reported
	 * "5 / 10 tiles · 50%" beside a website, a Discord post and this same plugin's clan-switcher row
	 * all saying 5 / 25. Null on a site that predates the field, where the local count is all there is.</p>
	 */
	BoardTally board;

	/** Earned/total for the board as a whole — points on a points board, tiles otherwise. */
	/** A board's own banner words (a goals board: "Anvil Goals", "Goal reached!") for the tiles listed. Null on older sites. */
	List<TileWords> tileWords;

	static class TileWords {
		List<String> w; // top, done, progress
		List<Integer> t;
	}

	static class BoardTally {
		int tilesComplete, tilesTotal;
	}

	// Activity names for the personal-best import. RuneLite files its stored bests in a config scope
	// a plugin can READ by key but cannot LIST, so the import has to ask by name — and the names come
	// from the site so a new boss doesn't need a plugin release. Null on older sites.
	List<String> pbActivities;
	/**
	 * The player varps combat-achievement completion is bit-packed into, in bit order. Read them,
	 * send the numbers, and let the site decode: which task each bit is belongs with the catalogue,
	 * not here, so a game update that adds a varp is a data change there rather than a release here.
	 * Null on sites that predate it — then nothing is read.
	 *
	 * tripRegions: regions where a trip starts (a content's bank or lobby): closing the bank there runs
	 * the pre-trip check. Null/empty = off.
	 */
	List<Integer> caVarps, tripRegions;
	/** Each trip region's content, short ("ToA"): the overlay's "Checking ToA…". */
	Map<Integer, String> tripNames;
	/**
	 * Counters read off a varbit/varp (site lib/gameCounters): each
	 * positive change credits kill tiles targeting the entry's name (GameValueCounters). Null on
	 * sites that predate it — then nothing is read.
	 */
	List<GameValueCounters.Entry> gameCounters;
	/** Vars read with the account-progress sample (site lib/gameValues). Null on older sites: none. */
	List<AccountProgress.Value> gameValues;

	// STARTING SHOT — the anti-stack proof (site: lib/startProof). Non-null only on an event that
	// requires one; null everywhere else, so the button simply never appears there.
	StartProof startProof;

	static class StartProof {
		/**
		 * {@code required}: does this event ask for a starting shot at all? {@code drawn}: has the
		 * location been drawn (i.e. has the event gone live)? Nothing exists before this.
		 */
		boolean required, drawn;
		/**
		 * location: where the player must be standing. Null until the draw. keyword: this player's own
		 * keyword, derived server-side from the draw stamp. Null until the draw. windowEndsAt: ISO
		 * instant when the ask lapses; null before the draw, and on sites too old to send it. status:
		 * "pending" | "accepted" | "rejected", or null when nothing is on file.
		 */
		String location, keyword, windowEndsAt, status;
		/**
		 * The same place as game coordinates, when the host pinned it on the site's map. Null when
		 * they only named it (and on sites that predate the pin), in which case position isn't
		 * checked at all — see {@link StartProofRules}.
		 */
		Spot spot;
		/**
		 * How long this game session may have been running when the shot is taken, in minutes.
		 * 0 = the host isn't asking. The point is the LOGOUT before it: hiscores only flush then,
		 * so a session older than the event start means a stale baseline for every stat tile.
		 */
		int maxSessionMinutes;
		/** True while this player still owes a shot (never filed one, or theirs was rejected). */
		boolean needsUpload;
		/**
		 * The host's switches: take the shot by itself once every check is green, and show the guide
		 * (on-screen card, hint arrow, map pin). Null on sites that predate them: both on.
		 */
		Boolean autoShot, guide;

		boolean auto() { return autoShot == null || autoShot; }

		boolean guide() { return guide == null || guide; }

		/** The drawn spot on the world map: where, and how many squares from it still counts. */
		static class Spot {
			int x, y, radius;
		}
	}
	/**
	 * unlinkedActiveEvent: set on a no-active-event response when the logged-in RSN IS a player in a
	 * live bingo but this account isn't linked to it — the plugin warns so tracking isn't silently off.
	 * Null otherwise.
	 *
	 * accountStanding: whose the logged-in character is: {@code yours} | {@code other} (claimed by another Anvil
	 * account — nothing tracks for this token) | {@code ignored} (marked Not my account) |
	 * {@code unclaimed}. {@code null} at the login screen and on older sites.
	 */
	String unlinkedActiveEvent, accountStanding;
	/** Every tracked tile's count, for the panel's live counts and a combo's part lines. */
	List<TileCount> tiles;
	// Site stat keys ("cluesElite", "collectionsLogged") for the hiscores counters that are neither a
	// boss nor a skill. Pushed by KEY rather than in-game name — the plugin reads each from a named
	// varbit, so there's nothing to map — and only for the ones the client can actually answer
	// (see ActivityStats).
	List<String> trackedActivityKeys;
	List<RosterEntry> pvpRoster;           // event roster (RSN -> teamId) for 'team:other' matching; empty unless a pvp tile exists
	List<CompletedTile> completedTiles;   // team-level tile completions (all tile types)
	List<TrackedCombo> trackedCombos;     // combo tiles: their parts ride the lists above (partOf)
	List<RollTable> rollTables;           // bosses whose vestige is on a fixed roll rotation

	// Merged read-bootstrap (GET /api/plugin/config now returns these so login is one call):
	Me me;
	List<String> alwaysNotifyItems;             // server-managed always-post item names (prestige drops)
	List<Integer> alwaysNotifyItemIds;          // ^ resolved to item ids server-side, for reliable id-match
	boolean showKillCount = true;               // server toggle: include boss/raid KC on rare-drop posts
	// Clan-wide rare-drop rarity floor (1-in-N). A member may post only drops at least this rare;
	// their own setting can be stricter but not looser. 0 / absent = no clan floor. Lets an admin
	// quiet a noisy channel for everyone from the site instead of asking each member to edit config.
	// What the SERVER knows about a drop and the client cannot:
	// which monster a pet actually comes from, and which items a source hands over every kill.
	// Null against an older site, and every read of it degrades to the old guess-from-context
	// behaviour rather than to nothing.
	DropFacts dropFacts;

	/**
	 * Items that count toward luck on this site: reported as moments
	 * whatever they sell for, so an untradeable unique reaches the event's luck boards and not only
	 * its first collection-log unlock. Null on older sites.
	 */
	List<Integer> luckItemIds;
	/** Which level-ups the clan and the player's own webhooks want; null on older sites. */
	LevelRules.Sets levelRules;
	/**
	 * On a game-mode world, that mode's own thresholds: the loosest of the player's clans', each clan
	 * re-checking its own on the site. 0 / null = the main-game gate. Null on the main game.
	 */
	ModeThresholds modeThresholds;
	/** A game-mode world none of the live boards count: no tile tracking, no tile popups. */
	boolean quiet;

	static class ModeThresholds {
		LevelRules levelRules;
	}
	/**
	 * Server-supplied drop knowledge. Both maps are keyed by LOWERCASED name — the item's for
	 * {@code guaranteed}, the pet's for {@code pets} — because that is what the client has in hand
	 * when a post is being written, and it survives an item-id variant swap.
	 */
	static class DropFacts {
		/** Pet name -> where it really comes from. */
		Map<String, Pet> pets;

		static class Pet {
			/** Every source that drops this pet. Empty for a skilling pet — there is no monster. */
			List<String> sources;
			/**
			 * kind: "npc" (killable, so a rate and a KC exist), "event" (raid/minigame), or "skill".
			 * skill: for a skilling pet, the skill it comes from. Null otherwise.
			 */
			String kind, skill;
		}
	}

	/** What this person's posts do, resolved by the site (lib/notifyPrefs): their /settings choices AND the clan's channels. */
	static class Me {
		boolean drops, pets, deaths, pvp, clog, levels, levelsClan, diaries;
		/** Screenshot gates: the site judges the post itself. */
		long dropMin, keyMin;
		/**
		 * CombatAchievementTier names that post; quest difficulties that post ("*" = all). noShot: post
		 * kinds (or channels) whose announcement goes without a screenshot. Never tile proofs.
		 */
		List<String> ca = new ArrayList<>(), quests = new ArrayList<>(), noShot = new ArrayList<>();
		/** Screenshot privacy: {pm, public, clanOthers, clanSelf, channel, group} (ChatFlair.hideMask). */
		Map<String, Boolean> hide;
		/** Game lines that post, as the site resolved them (NotifyFacts.glob). */
		List<Watch> watch = new ArrayList<>();
		/** Hook kinds that are on, with their floor: "ge" (gp), "ext". */
		Map<String, Long> on;
		/** Mark tracked drops on the floor (DropMarkOverlay); null on older sites = on. */
		Boolean markDrops;
	}

	static class Watch {
		String k, g;
		long every, min;
		boolean shot;
	}


	static class EventInfo {
		int id;
		// format drives which in-game Anvil view opens for the player's own active event:
		//   format="tilerace" -> race track; format="bingo" + scoringMode="points" -> accordion;
		//   format="bingo" + scoringMode="tiles" -> square grid. May be null on older servers.
		//   "tilerace" | "bingo" | "ladder" | null
		// revealPolicy: reveal-policy events (showdown / lucky draw / bounty / ladder rotation) only —
		// null/0 on classic events and older servers. The tracked* lists already contain ONLY revealed,
		// still-open tiles. "scheduled" | "interval" | "bounty" | "rotating" | null
		String name, startDate, endDate, forceEndedAt, format, revealPolicy;
		// Open missions on a reveal-mode board (revealed + still-open), for the in-game "New mission!"
		// banner. Absent on classic boards.
		List<Mission> missions;
		// Lock-out (bounty / lockout) events: the most recent EVENT-WIDE claims, so the plugin can
		// announce "X claimed <mission>" to other players. Absent on non-lockout events.
		List<Claim> recentClaims;
	}

	/** A tile by id and label: what every tile on the wire shares. */
	static class TileRef {
		int tileId;
		String label;
	}

	static class Mission extends TileRef {
		// points: face value before the decay ramp
		int points;
	}

	static class Claim extends Mission {
		// rsn: finisher's RSN, null when unattributed
		String rsn;
	}

	static class TeamInfo {
		int id;
		String name, color;
	}

	static class PlayerInfo {
		int id;
	}


	/**
	 * A boss whose vestige is on a fixed rotation (the DT2 four): its unique table rolls
	 * non-vestige, non-vestige, VESTIGE, so the count since the last vestige tells a player how
	 * close they are. Server-side data (the site's lib/rollTables) so a cadence change or a
	 * corrected item list needs no plugin release. Empty/absent on older servers — the tracker
	 * then simply says nothing.
	 */
	static class RollTable {
		// boss: NPC name as the loot event reports it; rollItemIds: every item that counts as one roll;
		// rollsPerVestige: counting the vestige itself: 1, 2, vestige
		String boss, vestigeName;
		List<Integer> rollItemIds;
		int vestigeItemId, rollsPerVestige;
	}

	/** points: tile difficulty/reward value — used to pick the "hardest" to banner. */
	static class CompletedTile extends Mission {
		String completedBy; // crediting player of the finishing submission; null for stat/manual tiles
		Integer partOf; // a combo's part finishing: progress on the combo, not a tile complete
		HomeBoard board; // as TrackedCombo.board
	}

	/**
	 * A COMBO tile: done when its parts satisfy the rule ("any" one, "all", or at least {@code needed}
	 * of them — "nOf"). The parts ride the ordinary tracked lists tagged {@code partOf}; this says how
	 * they fold together. The site counts {@code done} and decides completion.
	 */
	static class TrackedCombo extends TileRef {
		/**
		 * Another board's tile (its eventId); null on the addressed board. Kept through PushMerge, which
		 * leaves another board's tagged rows as they were.
		 */
		HomeBoard board;
		String rule;
		// percent: rule "mix" only, weighted progress 0–100, done at 100
		int needed, done, percent;
		List<ComboPart> parts;
		boolean completed;
	}

	static class ComboPart extends TileRef {
		boolean completed;
	}

	// One event participant, for 'team:other' matching. Only players with a team are included.
	static class RosterEntry {
		String name;    // RSN as enrolled on the site
		int teamId;
	}

	static class TileCount {
		int t;
		long have, of;
		boolean set; // a set / collection tile: counts pieces, not what the panel shows
	}
}
