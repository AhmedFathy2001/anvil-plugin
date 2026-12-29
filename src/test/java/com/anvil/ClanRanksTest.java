package com.anvil;

import static org.junit.Assert.assertEquals;

import java.util.Map;
import java.util.stream.Collectors;
import net.runelite.api.clan.ClanTitle;
import org.junit.Test;

public class ClanRanksTest
{
	@Test
	public void everySetRankOnceWithItsOwnNumber()
	{
		var recruit = new ClanTitle(1, "Recruit");
		var set = Map.of(0, recruit, 10, new ClanTitle(2, "Beast"), 100, new ClanTitle(-2, "Administrator"), 126, new ClanTitle(-4, "Owner"));
		// As the client answers: null for an empty slot, the lowest title for a number that isn't a slot.
		var ranks = BingoApiClient.clanRanks(n -> n == 20 ? null : set.getOrDefault(n, recruit));
		assertEquals("Recruit=0,Beast=10,Administrator=100,Owner=126", ranks.stream().map(r -> r.rank + "=" + r.rankNum).collect(Collectors.joining(",")));
	}
}
