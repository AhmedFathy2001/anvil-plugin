package com.anvil;

import java.util.*;
import java.util.regex.*;
import net.runelite.api.*;
import net.runelite.api.widgets.*;
import lombok.extern.slf4j.Slf4j;

/**
 * Reads the collection-log page the game is currently showing.
 *
 * <p>The client only ever holds ONE page — the log is drawn on demand, so an unopened page has no
 * items anywhere in memory. That's why a full sync means the player paging through their log once,
 * and why this is a read-what's-on-screen routine rather than a dump.
 *
 * <p><b>Self-verifying.</b> The header prints "Obtained: 5/9"; we count the items we believe are
 * obtained and only return a page when the two agree. A game update that changes how unobtained
 * items are drawn therefore makes this return null — the sync stalls and says so — instead of
 * quietly reporting that everybody lost half their collection log.
 *
 * <p>Runs on the client thread (its only caller is the COLLECTION_DRAW_LIST script hook), so it
 * allocates nothing beyond the page it returns and never blocks.
 */
@Slf4j
class ClogPageReader {
	/** "Obtained: 5/9" — the log's own progress line, and our correctness check. */
	static final Pattern OBTAINED = Pattern.compile("obtained:\\s*(\\d+)\\s*/\\s*(\\d+)");
	/**
	 * "Abyssal Sire kills: 1,204" — label and value, commas stripped. Or a time, "Personal best: 9:32"
	 * (h:mm:ss, .cc): sent in centiseconds under "cs:" + label, which the site keeps apart from counts.
	 */
	static final Pattern COUNT_LINE = Pattern.compile("^(.+?):\\s*(?:([\\d,]+)|(?:(\\d\\d?):)?(\\d+):(\\d\\d)(?:\\.(\\d\\d))?)$");
	/** Widget tags: the log wraps names in colour tags we don't want in the payload. */
	static final Pattern TAGS = Pattern.compile("<[^>]*>");

	/**
	 * The page on screen, or null when it isn't readable yet (mid-draw, empty, or the obtained
	 * count disagrees with what we read — see the class note).
	 */
	static ClogPage miss(String why) {
		log.debug("clog page skipped: {}", why);
		return null;
	}

	static ClogPage read(Client client) {
		var header = client.getWidget(ComponentID.COLLECTION_LOG_ENTRY_HEADER);
		var items = client.getWidget(ComponentID.COLLECTION_LOG_ENTRY_ITEMS);
		if (header == null || items == null) return miss("no header/items widget");

		String name = null;
		int obtained = -1, total = -1;
		// Allocated only if the page actually prints counters — most don't, and this runs on every
		// redraw of every page the player scrolls past.
		Map<String, Integer> counts = null;

		// The title, "Obtained" and counter lines are created by the game's script: DYNAMIC children (as
		// RuneLite's own chat commands read them). Static ones are empty, which left every page unread.
		var lines = header.getDynamicChildren();
		if (lines == null) return miss("no header lines");
		for (var line : lines) {
			if (line == null) continue;
			var text = strip(line.getText());
			if (text.isEmpty()) continue;
			// First non-empty line is the entry title; the rest are progress and counters.
			if (name == null) {
				name = text;
				continue;
			}
			var progress = OBTAINED.matcher(text.toLowerCase());
			if (progress.find()) {
				obtained = parseInt(progress.group(1));
				total = parseInt(progress.group(2));
				continue;
			}
			var count = COUNT_LINE.matcher(text);
			if (count.matches()) {
				var n = count.group(2);
				int value = n != null ? parseInt(n.replace(",", "")) : centis(count);
				if (value >= 0) {
					if (counts == null) counts = new LinkedHashMap<>(4);
					counts.put((n != null ? "" : "cs:") + count.group(1).trim(), value);
				}
			}
		}

		if (name == null || name.isEmpty() || obtained < 0 || total <= 0) return miss("title/obtained unread: " + name + " " + obtained + "/" + total);

		var cells = items.getDynamicChildren();
		if (cells == null) return miss("no item cells");

		// Two passes so the arrays are exactly sized — a page is at most a few dozen items, and this
		// avoids both an ArrayList's boxing and a grow-and-copy on every redraw.
		int found = 0;
		for (var cell : cells) if (isObtained(cell)) found++;
		// The log's own count is the authority. Disagreeing means we misread the page (or Jagex
		// changed the drawing); either way, committing it would corrupt a synced log.
		if (found != obtained) return miss(name + ": found " + found + " of " + obtained);

		int[] ids = new int[found],
			quantities = new int[found];
		int i = 0;
		for (var cell : cells) {
			if (!isObtained(cell)) continue;
			ids[i] = cell.getItemId();
			// A quantity of 0 on an obtained item means "one, uncounted" for the handful of log
			// entries that predate stack tracking; storing 0 would read as "you don't have it".
			quantities[i] = Math.max(1, cell.getItemQuantity());
			i++;
		}

		log.debug("clog page read: {} {}/{} counts={}", name, obtained, total, counts);
		return new ClogPage(name, ids, quantities, obtained, total, counts);
	}

	/**
	 * Whether a cell is an item the account has.
	 *
	 * <p>The log draws unobtained items dimmed (non-zero opacity); obtained ones fully opaque. The
	 * quantity is no signal: missing items carry one too, which counted every item on a page as owned
	 * and failed the header's "Obtained: N" check on every page. Opacity alone, as RuneLite's own
	 * chat commands read it.
	 */
	static boolean isObtained(Widget cell) {
		return cell != null && cell.getItemId() > 0 && cell.getOpacity() == 0;
	}

	/** A {@link #COUNT_LINE} time ([h:]m:ss[.cc]) in centiseconds. */
	static int centis(Matcher m) {
		int t = 0;
		for (int g = 3; g < 7; g++) t = t * (g < 6 ? 60 : 100) + (m.group(g) == null ? 0 : parseInt(m.group(g)));
		return t;
	}

	static String strip(String raw) {
		if (raw == null) return "";
		return TAGS.matcher(raw).replaceAll("").trim();
	}

	static int parseInt(String raw) {
		try {
			return Integer.parseInt(raw);
		} catch (NumberFormatException e) {
			return -1;
		}
	}
}
