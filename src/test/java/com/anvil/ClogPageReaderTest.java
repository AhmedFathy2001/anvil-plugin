package com.anvil;

import static org.junit.Assert.*;

import org.junit.Test;

/** The collection log header's counter lines: counts as they are, times in centiseconds under "cs:". */
public class ClogPageReaderTest {
	static String parse(String line) {
		var m = ClogPageReader.COUNT_LINE.matcher(line);
		if (!m.matches()) return null;
		var n = m.group(2);
		return (n != null ? "" : "cs:") + m.group(1).trim() + "=" + (n != null ? ClogPageReader.parseInt(n.replace(",", "")) : ClogPageReader.centis(m));
	}

	@Test public void counts() {
		assertEquals("Total delves=1046", parse("Total delves: 1,046"));
		assertEquals("Chambers of Xeric: Challenge Mode kills=5", parse("Chambers of Xeric: Challenge Mode kills: 5"));
	}

	@Test public void times() {
		assertEquals("cs:Personal Best=57200", parse("Personal Best: 9:32"));
		assertEquals("cs:Personal best=372340", parse("Personal best: 1:02:03.40"));
		assertEquals("cs:Fastest run=6505", parse("Fastest run: 1:05.05"));
	}

	@Test public void notALine() {
		assertNull(parse("Obtained 5"));
	}
}
