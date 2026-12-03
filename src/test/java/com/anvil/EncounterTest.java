package com.anvil;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class EncounterTest
{
	@Test
	public void aFightCollectsGearSuppliesAndWhatWasEatenOrDrunk()
	{
		var e = new Encounter();
		assertNull("nothing before the first fight", e.json(0));
		e.see(1, false);
		e.used("Eat", 2);
		assertNull("nothing is seen while no fight is on", e.json(0));
		e.start(1_000);
		e.see(20997, false);
		e.see(385, true);
		e.used("Eat", 385);
		e.used("Drink", 6685);
		e.used("Wield", 4151);
		var j = e.json(2_000);
		assertEquals("[20997]", j.get("g").toString());
		assertEquals("[385]", j.get("s").toString());
		assertEquals("[385]", j.get("e").toString());
		assertEquals("[6685]", j.get("d").toString());
	}

	@Test
	public void anEndedFightIsKeptForItsLateFactsThenForgotten()
	{
		var e = new Encounter();
		e.start(0);
		e.see(4151, false);
		e.end(10_000);
		e.see(20997, false);
		assertEquals("[4151]", e.json(10_000 + Encounter.KEEP_MS).get("g").toString());
		assertNull(e.json(10_001 + Encounter.KEEP_MS));
		e.start(20_000);
		assertTrue("a new fight starts empty", e.json(20_000).getAsJsonArray("g").size() == 0);
	}
}
