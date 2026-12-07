package com.anvil;

import java.awt.*;
import java.awt.image.*;
import java.io.*;
import java.util.*;
import javax.imageio.*;
import javax.imageio.metadata.*;

import javax.swing.*;
import javax.swing.Timer;
import org.w3c.dom.*;

/**
 * A panel GIF decoded by us and played on our own clock, instead of handing raw bytes to AWT's
 * Toolkit decoder. That decoder stopped when its observers detached (an idle or hidden panel never
 * resumed), restarted blank when labels swapped, and sized its canvas from whatever the file
 * declared. Here every frame is composited once under a fixed pixel budget, it always loops, and it
 * advances only while a label showing it is on screen and the client window is in front — so after
 * idling it carries on from the frame it stopped at.
 */
class GifIcon implements Icon {
	static final int FALLBACK_DELAY_MS = 100;

	static final Set<GifIcon> LIVE = Collections.newSetFromMap(new WeakHashMap<>());
	static long lastTick;
	static final Timer TICK = new Timer(20, e -> tick());

	BufferedImage[] frames;
	int[] ends;
	int total;
	Map<Component, Boolean> hosts = new WeakHashMap<>();
	long playedMs;
	int shown;

	GifIcon(BufferedImage[] f, int[] e) {
		frames = f;
		ends = e;
		total = e[e.length - 1];
	}

	/** The copy handed out last: the next one carries on from its frame, so a redraw doesn't restart the GIF. */
	GifIcon last;

	/** Its own clock for another label; the decoded frames are shared. */
	GifIcon copy() {
		var c = new GifIcon(frames, ends);
		if (last != null) {
			c.playedMs = last.playedMs;
			c.shown = last.shown;
		}
		return last = c;
	}

	public int getIconWidth() { return frames[0].getWidth(); }

	public int getIconHeight() { return frames[0].getHeight(); }

	public void paintIcon(Component c, Graphics g, int x, int y) {
		if (c != null && frames.length > 1) {
			hosts.put(c, Boolean.TRUE);
			if (LIVE.add(this) && !TICK.isRunning()) {
				lastTick = AnvilPlugin.now();
				TICK.start();
			}
		}
		g.drawImage(frames[shown], x, y, null);
	}

	/** EDT, plugin stopping: no frames tick for pictures nothing will show (a repaint starts it again). */
	static void stopAll() {
		LIVE.clear();
		TICK.stop();
	}

	/** EDT: advance every icon some showing label holds, while the client window is in front. */
	static void tick() {
		var now = AnvilPlugin.now();
		// Clamped, so a stalled EDT or a long idle never fast-forwards: playback resumes where it was.
		var dt = Math.max(0, Math.min(100, now - lastTick));
		lastTick = now;
		if (LIVE.isEmpty()) {
			TICK.stop();
			return;
		}
		var active = GradientLabel.active;
		for (var it = LIVE.iterator(); it.hasNext(); ) {
			var icon = it.next();
			if (icon.hosts.isEmpty()) {
				it.remove();
				continue;
			}
			if (active && icon.hosts.keySet().stream().anyMatch(Component::isShowing)) icon.advance(dt);
		}
	}



	void advance(long dt) {
		playedMs = (playedMs + dt) % total;
		int next = frameAt(playedMs);
		if (next != shown) {
			shown = next;
			for (var c : hosts.keySet()) if (c.isShowing()) c.repaint();
		}
	}

	int frameAt(long t) {
		for (int i = 0; i < ends.length; i++) if (t < ends[i]) return i;
		return ends.length - 1;
	}

	/**
	 * A GIF the site already sized to fit {@code w}x{@code h}: a {@link GifIcon} when animated, a still
	 * ImageIcon when it has one frame, null when it isn't a GIF or breaks a bound (canvas, any frame's
	 * size or position, frame count, total pixels).
	 */
	static Icon decode(byte[] bytes, int w, int h) {
		if (bytes == null || bytes.length < 10 || bytes[0] != 'G' || bytes[1] != 'I' || bytes[2] != 'F') return null;
		int lw = bytes[6] & 0xff | (bytes[7] & 0xff) << 8, lh = bytes[8] & 0xff | (bytes[9] & 0xff) << 8;
		if (lw <= 0 || lh <= 0 || lw > w || lh > h) return null;
		return read(bytes, false, reader -> {
			int n = reader.getNumImages(true);
			if (n <= 0 || n > 300 /* MAX_FRAMES */ || (long) lw * lh * n > 6_000_000L /* MAX_PIXELS */) return null;
			var frames = new BufferedImage[n];
			var ends = new int[n];
			var canvas = Ui.argb(lw, lh);
			int at = 0;
			for (int i = 0; i < n; i++) {
				int fw = reader.getWidth(i), fh = reader.getHeight(i);
				var f = frameInfo(reader.getImageMetadata(i));
				if (f == null || fw <= 0 || fh <= 0 || f.x < 0 || f.y < 0 || f.x + fw > lw || f.y + fh > lh) return null;
				var before = "restoreToPrevious".equals(f.disposal) ? copyOf(canvas) : null;
				var raw = reader.read(i);
				var g = canvas.createGraphics();
				g.drawImage(raw, f.x, f.y, null);
				g.dispose();
				frames[i] = copyOf(canvas);
				at += f.delayMs;
				ends[i] = at;
				if ("restoreToBackgroundColor".equals(f.disposal)) {
					var clear = canvas.createGraphics();
					clear.setComposite(AlphaComposite.Clear);
					clear.fillRect(f.x, f.y, fw, fh);
					clear.dispose();
				} else if (before != null) canvas = before;
			}
			return n == 1 ? new ImageIcon(frames[0]) : new GifIcon(frames, ends);
		});
	}

	interface ReadFn<T> {
		T apply(ImageReader r) throws IOException;
	}

	/**
	 * Opens the first ImageIO reader for {@code bytes} and hands it to {@code fn}; null when there is
	 * no reader or anything (including running out of memory) goes wrong. The reader is disposed.
	 */
	static <T> T read(byte[] bytes, boolean seekForward, ReadFn<T> fn) {
		try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
			var readers = in == null ? null : ImageIO.getImageReaders(in);
			if (readers == null || !readers.hasNext()) return null;
			var reader = readers.next();
			try {
				reader.setInput(in, seekForward, seekForward);
				return fn.apply(reader);
			} finally {
				reader.dispose();
			}
		} catch (IOException | RuntimeException | OutOfMemoryError e) {
			return null;
		}
	}

	static class Frame {
		int x, y, delayMs = FALLBACK_DELAY_MS;
		String disposal = "none";
	}

	static Frame frameInfo(IIOMetadata meta) {
		var root = meta == null ? null : meta.getAsTree("javax_imageio_gif_image_1.0");
		if (root == null) return null;
		var f = new Frame();
		var placed = false;
		for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
			var a = n.getAttributes();
			if ("ImageDescriptor".equals(n.getNodeName())) {
				f.x = Integer.parseInt(attr(a, "imageLeftPosition"));
				f.y = Integer.parseInt(attr(a, "imageTopPosition"));
				placed = true;
			} else if ("GraphicControlExtension".equals(n.getNodeName())) {
				int cs = Integer.parseInt(attr(a, "delayTime"));
				f.delayMs = cs <= 1 ? FALLBACK_DELAY_MS : Math.max(20 /* MIN_DELAY_MS */, cs * 10);
				f.disposal = attr(a, "disposalMethod");
			}
		}
		return placed ? f : null;
	}

	static String attr(NamedNodeMap a, String k) { return a.getNamedItem(k).getNodeValue(); }

	static BufferedImage copyOf(BufferedImage src) {
		var out = Ui.argb(src.getWidth(), src.getHeight());
		var g = out.createGraphics();
		g.setComposite(AlphaComposite.Src);
		g.drawImage(src, 0, 0, null);
		g.dispose();
		return out;
	}
}
