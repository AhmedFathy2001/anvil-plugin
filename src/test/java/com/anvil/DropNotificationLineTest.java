package com.anvil;

import java.util.regex.Matcher;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the drop-attribution chat-line parsing against the REAL in-game message. This line is
 * the ONLY loot signal for drops that bypass both loot events (Maggot King's spill-out uniques),
 * so if Jagex changes the string a test here goes red and tells you drop auto-detect broke for
 * those bosses (manual site submission is the fallback).
 */
public class DropNotificationLineTest
{
	@Test
	public void parsesMaggotKingSpillLine()
	{
		// Exact line observed in game, following "Some loot spills out alongside the Maggot
		// King's guts. Yuck."
		Matcher m = TestPatterns.get("drop.personal").matcher(
			"Nisbro received a drop: Elder venator fang (Maggot King)");
		assertTrue(m.matches());
		assertEquals("Nisbro", m.group(1));
		assertNull(m.group(2));
		assertEquals("Elder venator fang", m.group(3));
		assertEquals("Maggot King", m.group(4));
	}

	@Test
	public void parsesQuantityPrefixAndTrailingPeriod()
	{
		Matcher m = TestPatterns.get("drop.personal").matcher(
			"Nisbro received a drop: 1,500 x Cannonball (Maggot King).");
		assertTrue(m.matches());
		assertEquals("1,500", m.group(2));
		assertEquals("Cannonball", m.group(3));
		assertEquals("Maggot King", m.group(4));
	}

	@Test
	public void keepsParenthesesInsideItemNames()
	{
		// Greedy item group: only the LAST parenthetical is the source.
		Matcher m = TestPatterns.get("drop.personal").matcher(
			"Nisbro received a drop: Rune platebody (g) (Maggot King)");
		assertTrue(m.matches());
		assertEquals("Rune platebody (g)", m.group(3));
		assertEquals("Maggot King", m.group(4));
	}

	@Test
	public void ignoresClanBroadcastVariant()
	{
		// The CLAN_MESSAGE broadcast carries a value and a "from <source>" suffix. The personal
		// pattern must not match it — the broadcast has its own pattern (below) whose handler is
		// recipient-checked, and a personal-pattern match would mis-parse the source group.
		assertFalse(TestPatterns.get("drop.personal").matcher(
			"Nisbro received a drop: Elder venator fang (50,000,000 coins) from Maggot King.").matches());
	}

	@Test
	public void parsesClanBroadcastVariant()
	{
		// Exact clan broadcast observed in game alongside (and independently of) the personal
		// line — the fallback signal when a member's in-game loot notifications are off.
		Matcher m = TestPatterns.get("drop.clan_broadcast").matcher(
			"Nisbro received a drop: Elder venator fang (50,000,000 coins) from Maggot King.");
		assertTrue(m.matches());
		assertEquals("Nisbro", m.group(1));
		assertNull(m.group(2));
		assertEquals("Elder venator fang", m.group(3));
		assertEquals("Maggot King", m.group(4));
	}

	@Test
	public void clanBroadcastKeepsParenthesesInsideItemNames()
	{
		Matcher m = TestPatterns.get("drop.clan_broadcast").matcher(
			"Nisbro received a drop: Rune platebody (g) (39,000 coins) from Maggot King.");
		assertTrue(m.matches());
		assertEquals("Rune platebody (g)", m.group(3));
		assertEquals("Maggot King", m.group(4));
	}

	@Test
	public void clanBroadcastDoesNotMatchPersonalLine()
	{
		// The personal line has no "(N coins) from" tail — each pattern matches only its own
		// variant so one chat line can never be parsed twice by both handlers.
		assertFalse(TestPatterns.get("drop.clan_broadcast").matcher(
			"Nisbro received a drop: Elder venator fang (Maggot King)").matches());
	}

	@Test
	public void aChestsItemLinesAreReadWithoutASource()
	{
		Matcher plain = TestPatterns.get("drop.plain").matcher("Drenvox received a drop: Dagon'hai robe bottom");
		assertTrue(plain.matches());
		assertEquals("Drenvox", plain.group(1));
		assertEquals("Dagon'hai robe bottom", plain.group(3));

		Matcher stack = TestPatterns.get("drop.plain").matcher("Drenvox received a drop: 581 x Iron ore");
		assertTrue(stack.matches());
		assertEquals("581", stack.group(2));
		assertEquals("Iron ore", stack.group(3));

		Matcher valuable = TestPatterns.get("drop.valuable").matcher("Valuable drop: Dagon'hai robe bottom (573,719 coins)");
		assertTrue(valuable.matches());
		assertEquals("Dagon'hai robe bottom", valuable.group(2));

		Matcher untradeable = TestPatterns.get("drop.valuable").matcher("Untradeable drop: Dagon'hai hat");
		assertTrue(untradeable.matches());
		assertEquals("Dagon'hai hat", untradeable.group(2));
	}

	@Test
	public void theClansPetBroadcastNamesThePet()
	{
		Matcher m = AnvilPlugin.PET_BROADCAST.matcher(
			"Biggie OG has a funny feeling like he's being followed: Dom at 519 levels from Doom of Mokhaiotl.");
		assertTrue(m.matches());
		assertEquals("Biggie OG", m.group(1));
		assertEquals("Dom", m.group(2));

		Matcher dupe = AnvilPlugin.PET_BROADCAST.matcher(
			"Kayle has a funny feeling like she would have been followed: Baby mole at 412 killcount.");
		assertTrue(dupe.matches());
		assertEquals("Baby mole", dupe.group(2));
		assertEquals("412", dupe.group(3));
		assertNull(m.group(3)); // "519 levels" is not a count of kills

		Matcher activity = AnvilPlugin.PET_BROADCAST.matcher(
			"BazookaBret has a funny feeling like he's being followed: Orion at 80 completions.");
		assertTrue(activity.matches());
		assertEquals("Orion", activity.group(2));
		assertEquals("80", activity.group(3));

		Matcher pack = AnvilPlugin.PET_BROADCAST.matcher(
			"Zezima feels something weird sneaking into their backpack: Heron at 13,034,431 XP.");
		assertTrue(pack.matches());
		assertEquals("Heron", pack.group(2));

		// The Unsired's orphan has its own wording.
		Matcher orphan = AnvilPlugin.PET_BROADCAST.matcher(
			"Kayle feels like she's acquired something special: Abyssal orphan");
		assertTrue(orphan.matches());
		assertEquals("Kayle", orphan.group(1));
		assertEquals("Abyssal orphan", orphan.group(2));

		// As the event carries it: the count (and maybe the pet) a token the client fills in when drawing.
		for (var raw : new String[]{
			"<int_0=2604>Taurak has a funny feeling like they would have been followed: Dom at <int_0:spacer> levels from Doom of Mokhaiotl.",
			"<str_pet_0=Dom><int_0=2604>Taurak has a funny feeling like they would have been followed: <str_pet_0> at <int_0:spacer> levels from Doom of Mokhaiotl."})
		{
			Matcher dom = AnvilPlugin.PET_BROADCAST.matcher(AnvilPlugin.untag(AnvilPlugin.fillTokens(raw)));
			assertTrue(raw, dom.matches());
			assertEquals("Taurak", dom.group(1));
			assertEquals("Dom", dom.group(2));
		}
		assertEquals("<col=ff0000>Hi</col>", AnvilPlugin.fillTokens("<col=ff0000>Hi</col>"));

		// A drop line is not a pet line.
		assertFalse(AnvilPlugin.PET_BROADCAST.matcher("Zezima received a drop: Dragon claws").matches());
	}
}
