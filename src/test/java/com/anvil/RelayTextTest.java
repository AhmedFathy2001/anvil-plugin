package com.anvil;

import static org.junit.Assert.assertEquals;
import static net.runelite.client.util.Text.*;
import org.junit.Test;

/** What Anvil chat sends of a line, and how it tells its own copy from the game's. */
public class RelayTextTest {
	@Test public void atSignsAndAnglesSurvive() {
		// The game holds "@", "<" and ">" as tags of their own; stripping tags lost them.
		for (var typed : new String[]{"gzzZZ@@@@22", "i <3 this", "5 > 4"}) assertEquals(typed, unescapeJagex(escapeJagex(typed)));
		assertEquals("red text", unescapeJagex("<col=ff0000>red</col> <img=5>text"));
	}

	@Test public void oneLineIsOneKeyWhicheverPluginSentIt() {
		var game = AnvilPlugin.relayKey("Drenvox", unescapeJagex("gzZZ<at><at>22"));
		assertEquals(game, AnvilPlugin.relayKey("Drenvox", "GzZZ@@22"));
		assertEquals("sent by 1.18", game, AnvilPlugin.relayKey("Drenvox", "GzZZ22"));
		assertEquals(AnvilPlugin.relayKey("A b", unescapeJagex("5 <gt> 4")), AnvilPlugin.relayKey("a_b", "5  4"));
	}
}
