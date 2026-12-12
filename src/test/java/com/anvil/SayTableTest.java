package com.anvil;

import static org.junit.Assert.*;

import java.util.HashSet;
import org.junit.Test;

/** The chat and dialog text: a broken say.json loads as nothing, silently, so every line would go missing. */
public class SayTableTest
{
	@Test
	public void sayJsonLoadsWithUniqueKeys()
	{
		var rows = DiskFiles.table("say.json");
		assertTrue("say.json didn't parse", rows.size() > 100);
		var keys = new HashSet<String>();
		for (var r : rows) assertTrue("duplicate key " + r.get(0), keys.add(r.get(0)));
		assertTrue(keys.contains("copied") && keys.contains("bannerSoundsAdded") && keys.contains("addClipTip"));
	}
}
