package com.anvil;

import java.awt.*;
import java.util.*;
import javax.inject.*;
import net.runelite.api.*;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.overlay.*;

/**
 * Outlines a tracked tile drop on the floor (gold tile, its name above) from when it lands until it is
 * picked up or a minute passes, so the proof screenshot points it out. The site's /settings switch
 * (me.markDrops) turns it off. Client thread only: events and rendering.
 */
class DropMarkOverlay extends Overlay {
	static final Color GOLD = new Color(212, 160, 23);
	/** Ticks a fresh spawn waits to be named as a drop (loot is reported a tick after it lands), and a marked one stays. */
	static final int WAIT = 5, KEEP = 100;

	static final class Mark {
		final Tile tile;
		int at;
		String name;
		Mark(Tile tile, int at) { this.tile = tile; this.at = at; }
	}

	/** Own floor items: where, when they landed (or were marked), and the name once marked. */
	final Map<TileItem, Mark> floor = new HashMap<>();
	/** Item id → the last tick a spawn of it still counts as the tracked drop just reported. */
	final Map<Integer, Integer> armed = new HashMap<>();
	final Client client;
	final ItemManager items;
	final AnvilPlugin plugin;

	@Inject
	DropMarkOverlay(Client client, ItemManager items, AnvilPlugin plugin) {
		this.client = client;
		this.items = items;
		this.plugin = plugin;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_SCENE);
	}

	void spawned(TileItem item, Tile tile, int now) {
		if (item.getOwnership() != TileItem.OWNERSHIP_SELF) return;
		var m = new Mark(tile, now);
		floor.put(item, m);
		var until = armed.get(item.getId());
		if (until != null && now <= until) mark(item, m, now);
	}

	/** The tracked drops a loot event matched (RuleEngine.loot's facts): mark them on the floor, or as they land. */
	void loot(RuleEngine.Out out, int now) {
		for (var f : out.facts) {
			if (!f.has("items")) continue;
			for (var pair : f.getAsJsonArray("items")) {
				int id = pair.getAsJsonArray().get(0).getAsInt();
				armed.put(id, now + WAIT);
				floor.forEach((item, m) -> {
					if (item.getId() == id && m.name == null && now - m.at <= WAIT) mark(item, m, now);
				});
			}
		}
	}

	void mark(TileItem item, Mark m, int now) {
		m.name = items.getItemComposition(item.getId()).getName();
		m.at = now;
	}

	void tick(int now) {
		floor.values().removeIf(m -> now - m.at > (m.name == null ? WAIT : KEEP));
		armed.values().removeIf(until -> until < now);
	}

	@Override
	public Dimension render(Graphics2D g) {
		if (!plugin.markDrops()) return null;
		for (var m : floor.values()) {
			if (m.name == null) continue;
			var lp = m.tile.getLocalLocation();
			var poly = Perspective.getCanvasTilePoly(client, lp);
			if (poly != null) OverlayUtil.renderPolygon(g, poly, GOLD);
			var at = Perspective.getCanvasTextLocation(client, g, lp, m.name, 40);
			if (at != null) OverlayUtil.renderTextLocation(g, at, m.name, GOLD);
		}
		return null;
	}
}
