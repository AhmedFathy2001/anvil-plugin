package com.anvil;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import java.lang.reflect.Proxy;
import java.util.*;
import net.runelite.api.Client;
import org.junit.Test;

/** The site's `gameValues` list (lib/gameValues): parsed off /config, read into the progress sample. */
public class GameValuesTest {
	/** A client whose varps read as 1000 + id and varbits as 2000 + id. */
	static Client client() {
		return (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[]{Client.class}, (p, m, a) -> {
			if (m.getName().equals("getVarpValue")) return 1000 + (int) a[0];
			if (m.getName().equals("getVarbitValue")) return 2000 + (int) a[0];
			return null;
		});
	}

	@Test
	public void readsEachAskedVarUnderItsKey() {
		var cfg = new Gson().fromJson("{\"gameValues\":[{\"key\":\"doomDelves\",\"source\":{\"type\":\"varp\",\"id\":4807}},"
			+ "{\"key\":\"colosseumBestKill\",\"source\":{\"type\":\"varbit\",\"id\":9811}},"
			+ "{\"key\":\"questPoints\",\"source\":{\"type\":\"varp\",\"id\":1}},"
			+ "{\"key\":\"bad\",\"source\":{\"type\":\"widget\",\"id\":5}},{\"key\":\"none\"}]}", PluginConfigResponse.class);
		var out = new LinkedHashMap<String, Integer>();
		out.put("questPoints", 300);
		AccountProgress.values(client(), cfg.gameValues, out);
		assertEquals(Integer.valueOf(1000 + 4807), out.get("doomDelves"));
		assertEquals(Integer.valueOf(2000 + 9811), out.get("colosseumBestKill"));
		// Never over a value the sample set; an unreadable source is skipped.
		assertEquals(Integer.valueOf(300), out.get("questPoints"));
		assertFalse(out.containsKey("bad"));
		assertFalse(out.containsKey("none"));
	}

	@Test
	public void anOlderSiteAsksForNothing() {
		var out = new LinkedHashMap<String, Integer>();
		AccountProgress.values(client(), new Gson().fromJson("{}", PluginConfigResponse.class).gameValues, out);
		assertTrue(out.isEmpty());
	}
}
