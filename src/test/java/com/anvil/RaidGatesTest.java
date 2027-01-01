package com.anvil;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class RaidGatesTest
{
	@Test
	public void raidLevelIsJudgedOnTheLevelTheRaidEndedAt()
	{
		assertNull(RaidGates.raidLevel("Tombs of Amascut: Expert Mode", 500, 500));
		assertNull(RaidGates.raidLevel("Tombs of Amascut", 500, 530));
		// A 500 that failed Sprint for It ends at 450: not good enough.
		assertNotNull(RaidGates.raidLevel("Tombs of Amascut: Expert Mode", 500, 450));
		// Unreadable is not a pass.
		assertNotNull(RaidGates.raidLevel("Tombs of Amascut", 500, 0));
		// No floor, or a raid with no raid level: nothing to judge.
		assertNull(RaidGates.raidLevel("Tombs of Amascut", 0, 0));
		assertNull(RaidGates.raidLevel("Theatre of Blood", 500, 0));
	}

	@Test
	public void wholePartyMustBeOnTheTeamAndAllBeSeen()
	{
		Set<String> team = new HashSet<>(Arrays.asList("drenvox", "fried silver", "minjoll"));
		assertNull(RaidGates.partyFromTeam(Arrays.asList("Drenvox", "Fried Silver", "Minjoll"), team, 3));
		assertNotNull(RaidGates.partyFromTeam(Arrays.asList("Drenvox", "Fried Silver", "Zezima"), team, 3));
		// Party of 3 but only two ever rendered: can't vouch for the third.
		assertNotNull(RaidGates.partyFromTeam(Arrays.asList("Drenvox", "Fried Silver"), team, 3));
		assertNotNull(RaidGates.partyFromTeam(Arrays.asList("Drenvox"), Collections.emptySet(), 1));
	}

	@Test
	public void theGamesPartyListGivesTheSizeAndEverybodysName()
	{
		// Slots: 0 empty, 1-27 health, 30 dead. The last two are empty, one with the last party's name still in it.
		int[] slots = {27, 30, 4, 0, 0};
		String[] names = {"Drenvox", "Fried\u00a0Silver", "Minjoll", "Zezima", null};
		Set<String> mates = new HashSet<>(Arrays.asList("drenvox", "fried silver"));
		assertEquals(3, RaidGates.party(5, i -> slots[i], i -> names[i], mates));
		assertEquals(new HashSet<>(Arrays.asList("drenvox", "fried silver", "minjoll")), mates);
		assertNull(RaidGates.partyFromTeam(mates, new HashSet<>(mates), 3));
		// A name not loaded yet still counts toward the size.
		mates.clear();
		assertEquals(3, RaidGates.party(5, i -> slots[i], i -> null, mates));
		assertTrue(mates.isEmpty());
	}
}
