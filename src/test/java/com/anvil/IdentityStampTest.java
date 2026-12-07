package com.anvil;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The first request must carry both halves of identity or roster-first linking falls back to review. */
public class IdentityStampTest
{
	@Test
	public void waitsForBothRsnAndAccountHash()
	{
		assertFalse(AnvilPlugin.identityOk(null, 42L));
		assertFalse(AnvilPlugin.identityOk("", 42L));
		assertFalse(AnvilPlugin.identityOk("Hells Taco", -1L));
		// The client's placeholder before the real name arrives.
		assertFalse(AnvilPlugin.identityOk("#Player1281", 42L));
		assertTrue(AnvilPlugin.identityOk("Hells Taco", 42L));
	}

	@Test
	public void spotsAnInGameRenameButNotAMissingName()
	{
		assertTrue(AnvilPlugin.renamedMidSession("1BM", "LEARNING TOB"));
		assertFalse(AnvilPlugin.renamedMidSession("Hells Taco", "hells_taco"));
		assertFalse(AnvilPlugin.renamedMidSession(null, "Hells Taco"));
		assertFalse(AnvilPlugin.renamedMidSession("Hells Taco", null));
	}
}
