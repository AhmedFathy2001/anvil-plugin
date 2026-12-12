package com.anvil;

import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the timed-clear chat parsing against REAL in-game completion messages. These are the
 * fragile, game-version-specific bits — if Jagex changes a string, a test here goes red and tells
 * you exactly which activity's auto-detect broke (the site's manual time submit is the fallback).
 */
public class TimedClearParserTest
{
	@BeforeClass
	public static void patterns()
	{
		ChatPatterns.loadDefaults(new com.google.gson.Gson());
	}

	@Test
	public void parsesDurationWithFractionalSeconds()
	{
		// Inferno
		assertEquals(Integer.valueOf(178), TimedClearParser.durationSecs("Duration: 2:58.03 (new personal best)"));
		// TzHaar-Ket-Rak's challenge
		assertEquals(Integer.valueOf(534), TimedClearParser.durationSecs("Challenge duration: 8:54.00 (new personal best)"));
		// Fortis Colosseum (final wave time)
		assertEquals(Integer.valueOf(2012), TimedClearParser.durationSecs("Wave 12 completed! Wave duration: 33:32.40"));
	}

	@Test
	public void parsesPlainDuration()
	{
		// Nightmare
		assertEquals(Integer.valueOf(1475), TimedClearParser.durationSecs("Team size: Solo Fight duration: 24:35 (new personal best)"));
		// Chambers of Xeric raid-complete message
		assertEquals(Integer.valueOf(939), TimedClearParser.durationSecs("Congratulations - your raid is complete! Duration: 15:39"));
	}

	@Test
	public void parsesHourLongDuration()
	{
		assertEquals(Integer.valueOf(3750), TimedClearParser.durationSecs("Theatre of Blood total completion time: 1:02:30"));
	}

	@Test
	public void parsesThreeDigitMinuteDurations()
	{
		// Slow Inferno/Zuk clears print raw minutes past 99 — real formats captured by RuneLite's
		// chat-commands tests: "Duration: 172:18. Personal best: 134:52".
		assertEquals(Integer.valueOf(10338), TimedClearParser.durationSecs("Duration: 172:18. Personal best: 134:52"));
		assertEquals(Integer.valueOf(6271), TimedClearParser.durationSecs("Duration: 104:31 (new personal best)"));
	}

	@Test
	public void parsesTimeColonFormats()
	{
		// Sailing Barracuda Trials
		assertEquals(Integer.valueOf(364), TimedClearParser.durationSecs("Time: 6:04.20 (new personal best)."));
		// Hallowed Sepulchre floor + overall lines
		assertEquals(Integer.valueOf(407), TimedClearParser.durationSecs("Floor 5 time: 6:47.40 (new personal best)"));
		assertEquals(Integer.valueOf(1599), TimedClearParser.durationSecs("Overall time: 26:39.20 (new personal best)"));
	}

	@Test
	public void usesRaidTotalTimeNotRoomOrChallengeSubTimes()
	{
		// The raid clear time is the "total completion time" line — accept it (ToA + ToB).
		assertEquals(Integer.valueOf(2090), TimedClearParser.durationSecs(
			"Tombs of Amascut: Expert Mode total completion time: 34:50. Personal best: 18:31"));
		assertEquals(Integer.valueOf(3750), TimedClearParser.durationSecs(
			"Theatre of Blood total completion time: 1:02:30"));
		// ToA sub-times must NOT parse — crediting the 7:05 final room let a 34:50 raid pass a
		// 25-minute tile. Reject the per-room, per-challenge, and rooms-only aggregate lines.
		assertNull(TimedClearParser.durationSecs("Challenge complete: The Wardens. Duration: 7:05"));
		assertNull(TimedClearParser.durationSecs("Challenge time: 10:23"));
		// CoX rooms and ToB waves print their own durations too: room times, never the clear.
		assertNull(TimedClearParser.durationSecs("Combat room `Shamans` complete! Duration: 2:43 Total: 9:31"));
		assertNull(TimedClearParser.durationSecs("Wave 'Xarpus' (Hard Mode) complete!Duration: 2:43 Total: 13:11"));
		assertNull(TimedClearParser.durationSecs("Puzzle `Crabs` complete! Duration: 1:06 Total: 2:14"));
		assertNull(TimedClearParser.durationSecs("Upper level complete! Duration: 9:51"));
		// ToB's last wave line carries Verzik's 5:01 and the raid's 18:11: the clear is the 18:11.
		assertEquals(Integer.valueOf(1091), TimedClearParser.durationSecs(
			"Wave 'The Final Challenge' (Hard Mode) complete!Duration: 5:01Theatre of Blood completion time: 18:11. Personal best: 17:11"));
		// The Colosseum's own wave line is a run step, not a ToB wave: it still parses.
		assertEquals(Integer.valueOf(2012), TimedClearParser.durationSecs("Wave 12 completed! Wave duration: 33:32.40"));
		assertNull(TimedClearParser.durationSecs(
			"Tombs of Amascut: Expert Mode challenge completion time: 30:16. Personal best: 16:08"));
		// But "Challenge duration:" (Gauntlet / Corrupted Gauntlet / TzHaar-Ket-Rak) is a real
		// clear time and must still parse.
		assertEquals(Integer.valueOf(534), TimedClearParser.durationSecs("Challenge duration: 8:54.00 (new personal best)"));
		assertEquals(Integer.valueOf(624), TimedClearParser.durationSecs("Corrupted challenge duration: 10:24. Personal best: 7:59."));
	}

	@Test
	public void parsesTemporossSubduedFormat()
	{
		assertEquals(Integer.valueOf(392), TimedClearParser.durationSecs("Subdued in 6:32 (new personal best)."));
	}

	@Test
	public void ignoresMessagesWithoutADurationKeyword()
	{
		// A failed Inferno/TzHaar attempt carries a time but no "duration"/"completion time" keyword.
		assertNull(TimedClearParser.durationSecs("You survived for 1:16.80 but failed to kill any JalTok-Jads before perishing."));
		assertNull(TimedClearParser.durationSecs("Your TzKal-Zuk kill count is: 1."));
		assertNull(TimedClearParser.durationSecs(null));
		// Countdowns aren't clears: "time" without a fused colon must not parse.
		assertNull(TimedClearParser.durationSecs("Time remaining: 5:00"));
		// Clan broadcast carries the time after "personal best:" — no duration keyword.
		assertNull(TimedClearParser.durationSecs("Drenvox mdps has achieved a new Maggot King personal best: 1:19"));
	}

	@Test
	public void matchesBarracudaTrialIdentityLines()
	{
		// Specific-course tiles ride the plain fallback — both flanking lines name the course.
		assertTrue(TimedClearParser.matchesActivity("Your Gwenith Glide completion count is: 49", "Gwenith Glide"));
		assertTrue(TimedClearParser.matchesActivity(
			"You have completed the Gwenith Glide and achieved the Marlin rank.", "The Gwenith Glide"));
		// A generic any-trial tile matches every course via the signature table.
		assertTrue(TimedClearParser.matchesActivity("Your Gwenith Glide completion count is: 49", "Barracuda Trials"));
		assertTrue(TimedClearParser.matchesActivity("Your Tempor Tantrum completion count is: 3", "Barracuda Trials"));
		assertFalse(TimedClearParser.matchesActivity("Your Gwenith Glide completion count is: 49", "Tempor Tantrum"));
	}

	@Test
	public void matchesSepulchreRunsAndFloors()
	{
		// Full-run tiles: the "Overall time" exit line both carries the time and identifies the run.
		assertTrue(TimedClearParser.matchesActivity("Overall time: 26:39.20 (new personal best)", "Hallowed Sepulchre"));
		assertFalse(TimedClearParser.matchesActivity("Floor 5 time: 6:47.40 (new personal best)", "Hallowed Sepulchre"));
		// Floor tiles ride the fallback against the floor line itself.
		assertTrue(TimedClearParser.matchesActivity("Floor 5 time: 6:47.40 (new personal best)", "Floor 5"));
	}

	@Test
	public void matchesActivityFromTheAdjacentIdentityLine()
	{
		assertTrue(TimedClearParser.matchesActivity("Your TzKal-Zuk kill count is: 1.", "Inferno"));
		assertTrue(TimedClearParser.matchesActivity("Your Sol Heredit kill count is: 100.", "Fortis Colosseum"));
		assertTrue(TimedClearParser.matchesActivity("Your completed Chambers of Xeric count is: 306.", "Chambers of Xeric"));
		assertTrue(TimedClearParser.matchesActivity("Your Nightmare kill count is: 11.", "Nightmare"));
		assertTrue(TimedClearParser.matchesActivity("Your completed Fractured Archive count is: 1.", "The Fractured Archive"));
		assertTrue(TimedClearParser.matchesActivity("Your completed Fractured Archive count is: 1.", "TFA"));
		assertTrue(TimedClearParser.matchesActivity("Your completion count for TzHaar-Ket-Rak's Sixth Challenge is: 1.", "TzHaar-Ket-Rak"));
	}

	@Test
	public void ketRakChallengeNeverCreditsInfernoOrFightCaves()
	{
		// Real lines from a 3:11 Jad challenge that credited a 65-minute Inferno tile.
		java.util.List<String> lines = java.util.Arrays.asList(
				"Your completion count for TzHaar-Ket-Rak's Second Challenge is: 1.",
				"Challenge duration: 3:11 (new personal best)",
				"You need to complete the Inferno to unlock TzHaar-Ket-Rak's Third Challenge.");
		assertFalse(TimedClearParser.matchesActivity(lines.get(2), "Inferno"));
		assertTrue(TimedClearParser.clearElsewhere(lines, "Inferno"));
		// The challenge kills TzTok-Jad, which names the Fight Caves tile via the boss-death path.
		assertTrue(TimedClearParser.clearElsewhere(lines, "Fight Caves"));
		assertFalse(TimedClearParser.clearElsewhere(lines, "TzHaar-Ket-Rak"));
		// A real Inferno clear is untouched.
		assertFalse(TimedClearParser.clearElsewhere(java.util.Arrays.asList(
				"Duration: 58:03 (new personal best)", "Your TzKal-Zuk kill count is: 1."), "Inferno"));
	}

	@Test
	public void doesNotCrossMatchUnrelatedActivities()
	{
		assertFalse(TimedClearParser.matchesActivity("Your Sol Heredit kill count is: 100.", "Inferno"));
		assertFalse(TimedClearParser.matchesActivity("Your TzKal-Zuk kill count is: 1.", "Chambers of Xeric"));
	}

	@Test
	public void matchesArticledBossNamesAgainstArticleFreeKillCountLines()
	{
		// DT2-style bosses: the kill-count line drops the "The".
		assertTrue(TimedClearParser.matchesActivity("Your Leviathan kill count is: 4.", "The Leviathan"));
		assertTrue(TimedClearParser.matchesActivity("Your Whisperer kill count is: 12.", "The Whisperer"));
		assertTrue(TimedClearParser.matchesActivity("Your Hueycoatl kill count is: 3.", "The Hueycoatl"));
		assertTrue(TimedClearParser.matchesActivity("Your Royal Titans kill count is: 8.", "The Royal Titans"));
		// Article-free tile names ride the plain-substring fallback.
		assertTrue(TimedClearParser.matchesActivity("Your Vardorvis kill count is: 20.", "Vardorvis"));
		assertTrue(TimedClearParser.matchesActivity("Your Duke Sucellus kill count is: 7.", "Duke Sucellus"));
	}

	@Test
	public void nexOnlyMatchesItsKillCountLine()
	{
		assertTrue(TimedClearParser.matchesActivity("Your Nex kill count is: 51.", "Nex"));
		// "next" must not credit a Nex tile from an unrelated nearby line.
		assertFalse(TimedClearParser.matchesActivity("The next wave will begin soon.", "Nex"));
	}

	@Test
	public void gauntletMatchesItsCompletionLineButNotCorrupted()
	{
		assertTrue(TimedClearParser.matchesActivity("Your Gauntlet completion count is: 45.", "The Gauntlet"));
		assertFalse(TimedClearParser.matchesActivity("Your Corrupted Gauntlet completion count is: 4.", "The Gauntlet"));
		assertTrue(TimedClearParser.matchesActivity("Your Corrupted Gauntlet completion count is: 4.", "Corrupted Gauntlet"));
	}

	@Test
	public void forgivingRaidModeSpellingsMatchTheModeCountLine()
	{
		// The game's CoX Challenge Mode count line carries NO colon. Admins type the mode a dozen
		// ways; every reasonable spelling must still match (colons/spacing folded, shorthands aliased).
		String coxCm = "Your completed Chambers of Xeric Challenge Mode count is: 1.";
		for (String activity : new String[] {
			"Chambers of Xeric Challenge Mode",
			"Chambers of Xeric: Challenge Mode",
			"chambers of xeric challenge mode",
			"CoX Challenge Mode",
			"CoX CM",
			"CoX: CM",
			"Chambers of Xeric CM",
		})
		{
			assertTrue(activity, TimedClearParser.matchesActivity(coxCm, activity));
		}

		// ToB Hard Mode + ToA Expert Mode (which DO carry a colon in-game) — same tolerance.
		assertTrue(TimedClearParser.matchesActivity("Your completed Theatre of Blood: Hard Mode count is: 3.", "ToB HM"));
		assertTrue(TimedClearParser.matchesActivity("Your completed Theatre of Blood: Hard Mode count is: 3.", "Theatre of Blood Hard Mode"));
		assertTrue(TimedClearParser.matchesActivity("Your completed Tombs of Amascut: Expert Mode count is: 2.", "ToA Expert"));
		assertTrue(TimedClearParser.matchesActivity("Your completed Tombs of Amascut: Expert Mode count is: 2.", "ToA: Expert Mode"));
	}

	@Test
	public void modeTileNeverCreditsOffABaseClearButBaseMatchesEveryMode()
	{
		String coxBase = "Your completed Chambers of Xeric count is: 306.";
		String coxCm = "Your completed Chambers of Xeric Challenge Mode count is: 1.";

		// A CM tile must NOT complete off a normal Chambers clear (its line lacks "challenge mode").
		assertFalse(TimedClearParser.matchesActivity(coxBase, "CoX CM"));
		assertFalse(TimedClearParser.matchesActivity(coxBase, "Chambers of Xeric: Challenge Mode"));

		// A base Chambers tile keeps matching every harder mode (the mode line contains the base name).
		assertTrue(TimedClearParser.matchesActivity(coxBase, "Chambers of Xeric"));
		assertTrue(TimedClearParser.matchesActivity(coxCm, "Chambers of Xeric"));
		assertTrue(TimedClearParser.matchesActivity(coxCm, "CoX"));

		// ToB Hard Mode tile likewise doesn't fire on a base Theatre clear.
		assertFalse(TimedClearParser.matchesActivity("Your completed Theatre of Blood count is: 5.", "ToB HM"));
	}

	@Test
	public void formatsClock()
	{
		assertEquals("2:58", TimedClearParser.formatClock(178));
		assertEquals("0:09", TimedClearParser.formatClock(9));
		assertEquals("33:32", TimedClearParser.formatClock(2012));
	}
}
