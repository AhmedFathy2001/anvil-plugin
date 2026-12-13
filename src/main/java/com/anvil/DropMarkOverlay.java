package com.anvil;

import java.awt.*;
import java.util.*;
import javax.inject.*;
import net.runelite.api.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.outline.ModelOutlineRenderer;

/**
 * Marks a tracked tile drop on the floor: a gold light beam (the client's own beam model, as Ground
 * Items uses) and its model outlined, from when it lands until it is
 * picked up or a minute passes, so the proof screenshot points it out. The site's /settings switch
 * (me.markDrops) turns it off. Client thread only: events and rendering.
 */
class DropMarkOverlay extends Overlay {
	static final Color BRIGHT = new Color(255, 215, 0);
	/** Ticks a fresh spawn waits to be marked as a drop (loot is reported a tick after it lands), and a marked one stays. */
	static final int WAIT = 5, KEEP = 100;

	static final class Mark {
		final Tile tile;
		int at;
		boolean marked;
		RuneLiteObject beam;
		Mark(Tile tile, int at) { this.tile = tile; this.at = at; }
	}

	/** Own floor items: where, when they landed (or were marked), and whether marked. */
	final Map<TileItem, Mark> floor = new HashMap<>();
	/** Item id → the last tick a spawn of it still counts as the tracked drop just reported. */
	final Map<Integer, Integer> armed = new HashMap<>();
	final Client client;
	final AnvilPlugin plugin;
	final ModelOutlineRenderer outline;

	@Inject
	DropMarkOverlay(Client client, AnvilPlugin plugin, ModelOutlineRenderer outline) {
		this.client = client;
		this.plugin = plugin;
		this.outline = outline;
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
					if (item.getId() == id && !m.marked && now - m.at <= WAIT) mark(item, m, now);
				});
			}
		}
	}

	void mark(TileItem item, Mark m, int now) {
		m.marked = true;
		m.at = now;
		if (!plugin.markDrops()) return;
		var b = m.beam = client.createRuneLiteObject();
		b.setModel(client.loadModel(5809, new short[]{6371}, new short[]{JagexColor.rgbToHSL(BRIGHT.getRGB(), 1.0d)}));
		b.setAnimation(client.loadAnimation(3101));
		b.setShouldLoop(true);
		b.setLocation(m.tile.getLocalLocation(), m.tile.getPlane());
		b.setActive(true);
	}

	/** Picked up, expired or shut down: its beam goes too. */
	static boolean gone(Mark m) {
		if (m != null && m.beam != null) m.beam.setActive(false);
		return true;
	}

	void despawned(TileItem item) { gone(floor.remove(item)); }

	void clear() { floor.values().removeIf(DropMarkOverlay::gone); }

	void tick(int now) {
		floor.values().removeIf(m -> now - m.at > (m.marked ? KEEP : WAIT) && gone(m));
		armed.values().removeIf(until -> until < now);
	}

	@Override
	public Dimension render(Graphics2D g) {
		if (!plugin.markDrops()) return null;
		floor.forEach((item, m) -> {
			if (!m.marked) return;
			var layer = m.tile.getItemLayer();
			if (layer != null) outline.drawOutline(layer, item, 4, BRIGHT, 2);
		});
		return null;
	}
}
