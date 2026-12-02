package com.anvil;

import static com.anvil.DiskFiles.*;
import static com.anvil.AnvilPlugin.now;
import static java.lang.Math.*;
import lombok.*;
import com.google.gson.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.stream.*;
import lombok.extern.slf4j.*;
import net.runelite.client.util.*;

/**
 * Clan notifications (POST /api/plugin/notify) the site didn't take, kept and resent.
 *
 * <p>The happy path never comes here: a notification is sent straight away, exactly as before, and
 * only lands in the outbox when that attempt failed for a reason that may clear (no network, a 5xx,
 * 401/408/429). A permanent refusal is dropped where it happened. Each entry keeps the URL and the
 * identity headers (X-RSN, X-Account-Hash) it was first sent with, so a retry after a character switch
 * still speaks for the character the 99 or the pet belonged to.
 *
 * <p>On disk under {@code <plugin dir>/outbox/notify/} as {@code <id>.json} plus {@code <id>.png} when
 * there's a screenshot, so a client restart mid-outage loses nothing. Bounded: at most
 * {@link #MAX_ITEMS} entries, {@link #MAX_BYTES} of screenshots and {@link #MAX_AGE_MS} old — the
 * oldest go first; a notification a day late is news nobody wants.
 *
 * <p>Retries back off from {@link #FIRST_RETRY_MS} to {@link #MAX_RETRY_MS} with jitter, and one
 * failed send ends a pass: with the site down there is no point dialling it once per queued entry.
 * Sends run on the OkHttp pool, never the client thread; disk writes on the thread that enqueued
 * (an OkHttp callback) or that pool.
 */
@RequiredArgsConstructor
@Slf4j
class NotifyOutbox {
	static final int MAX_ITEMS = 100;
	static final long MAX_AGE_MS = 24L * 60 * 60 * 1000, FIRST_RETRY_MS = 15_000L, MAX_RETRY_MS = 300_000L;

	enum Result {
		SENT, PERMANENT, RETRY
	}

	interface Sender {
		Result send(Item item, byte[] png);
	}

	/** One queued notification. Serialized as-is; the PNG lives beside it. */
	static class Item {
		/**
		 * {@code payload}: the payload_json exactly as first sent. {@code account}: fingerprint of the
		 * token it was sent with: another account's sign-in doesn't send it.
		 */
		String id, url, channel, payload, filename, rsn, accountHash, account;
		int pngBytes, attempts;
		long createdAt, nextAttemptAt;
		/** The screenshot, held in memory only when there is no directory to write it to. */
		transient byte[] png;
	}

	final Gson gson;
	final Supplier<ScheduledExecutorService> scheduler;
	final Supplier<ExecutorService> sendPool;
	@Setter volatile Filepath dir;
	@Setter volatile Sender sender;
	List<Item> items = new ArrayList<>();
	ScheduledFuture<?> task;
	boolean pumping;

	/** A fresh entry: first retry after {@link #FIRST_RETRY_MS} (jittered). */
	static Item newItem(long now) {
		var it = new Item();
		it.id = now + "-" + UUID.randomUUID().toString().substring(0, 8);
		it.createdAt = now;
		it.attempts = 1;
		it.nextAttemptAt = now + RetryPolicy.backoffMs(1, FIRST_RETRY_MS, MAX_RETRY_MS, random());
		return it;
	}

	/**
	 * The entries to evict, given the queue (oldest first): everything past {@code maxAge}, then the
	 * oldest until at most {@code maxItems} remain and their screenshots fit in {@code maxBytes}.
	 */
	static List<Item> overflow(List<Item> queue, long now, int maxItems, long maxAge, long maxBytes) {
		var evict = new ArrayList<Item>();
		var kept = new ArrayList<Item>();
		long bytes = 0;
		for (var it : queue) {
			if (now - it.createdAt > maxAge) evict.add(it);
			else {
				kept.add(it);
				bytes += max(0, it.pngBytes);
			}
		}
		int i = 0;
		while (i < kept.size() && (kept.size() - i > maxItems || bytes > maxBytes)) {
			var oldest = kept.get(i++);
			bytes -= max(0, oldest.pngBytes);
			evict.add(oldest);
		}
		return evict;
	}

	/** Read what a previous session left. Blocking (disk); call off the client thread. */
	void load() {
		var found = new ArrayList<Item>();
		var pngs = new ArrayList<Filepath>();
		for (var f : listFiles(ensureDir(dir), n -> n.endsWith(".json") || n.endsWith(".png"))) {
			if (f.getFileName().endsWith(".png")) {
				pngs.add(f);
				continue;
			}
			var it = readJson(gson, f, Item.class);
			if (it != null && it.id != null && it.url != null && it.payload != null && f.getFileName().equals(it.id + ".json")) found.add(it);
			else deleteQuietly(f);
		}
		// A screenshot whose entry never made it to disk is an orphan nothing will read.
		for (var png : pngs) {
			var n = png.getFileName();
			var id = n.substring(0, n.length() - 4);
			if (found.stream().noneMatch(it -> it.id.equals(id))) deleteQuietly(png);
		}
		if (found.isEmpty()) return;
		synchronized (this) {
			for (var it : found) if (items.stream().noneMatch(x -> x.id.equals(it.id))) items.add(it);
			items.sort(Comparator.comparingLong(x -> x.createdAt));
			prune(now());
			log.info("{} notification(s) waiting", items.size());
			schedule(FIRST_RETRY_MS);
		}
	}

	/** Keep a notification that just failed to send. Blocking (disk); never on the client thread. */
	void enqueue(Item item, byte[] png) {
		var d = ensureDir(dir);
		item.pngBytes = png == null ? 0 : png.length;
		if (d == null) item.png = png;
		else {
			try {
				if (png != null && png.length > 0) writeAtomic(d.joinSegment(item.id + ".png"), png);
				writeAtomic(d.joinSegment(item.id + ".json"), gson.toJson(item));
			} catch (Exception e) {
				item.png = png; // keep it for this session at least
			}
		}
		synchronized (this) {
			items.add(item);
			prune(now());
			if (task == null || task.isDone()) schedule(max(0, item.nextAttemptAt - now()));
		}
	}

	/** The site is back: try everything now. */
	synchronized void kick() {
		if (items.isEmpty()) return;
		for (var it : items) it.nextAttemptAt = 0;
		schedule(0);
	}

	/** Signed out: nothing queued may go out under whoever signs in next. */
	void clear() {
		List<Item> all;
		synchronized (this) {
			all = new ArrayList<>(items);
			items.clear();
			cancel();
		}
		all.forEach(this::deleteFiles);
	}

	/** Plugin stopping: cancel the timer; the files stay for next time. */
	synchronized void stop() {
		cancel();
	}

	void cancel() {
		if (task != null) {
			task.cancel(false);
			task = null;
		}
	}

	/** Call with the monitor held. */
	void prune(long now) {
		var evict = overflow(items, now, MAX_ITEMS, MAX_AGE_MS, (20L * 1024 * 1024) /* MAX_BYTES */);
		if (evict.isEmpty()) return;
		items.removeAll(evict);
		log.info("Dropped {} stale notification(s)", evict.size());
		onPool(() -> evict.forEach(this::deleteFiles));
	}

	/** Call with the monitor held. */
	void schedule(long waitMs) {
		var ex = scheduler.get();
		if (ex == null || ex.isShutdown()) return;
		cancel();
		// On the timer: run the pass on the HTTP pool, never the plugin's one thread.
		task = ex.schedule(() -> onPool(this::pump), max(0, waitMs), TimeUnit.MILLISECONDS);
	}

	void onPool(Runnable r) {
		var pool = sendPool.get();
		if (pool != null && !pool.isShutdown()) pool.submit(r);
	}

	/** One pass over what's due. Blocking HTTP; runs on the OkHttp pool. */
	void pump() {
		var s = sender;
		List<Item> due;
		synchronized (this) {
			if (pumping || s == null) return;
			pumping = true;
			var now = now();
			prune(now);
			// Anything due means one dial; when it goes, everything goes, oldest first. Each entry keeps its own
			// backoff, so sending only the due ones posted a later drop before an earlier one still waiting.
			due = items.stream().anyMatch(it -> it.nextAttemptAt <= now) ? items.stream().sorted(Comparator.comparingLong(x -> x.createdAt)).collect(Collectors.toList()) : Collections.<Item>emptyList();
		}
		try {
			for (int i = 0; i < due.size(); i++) {
				var it = due.get(i);
				var png = it.pngBytes > 0 ? screenshot(it) : null;
				if (it.pngBytes > 0 && png == null) {
					remove(it); // its screenshot is gone; nothing sensible left to send
					continue;
				}
				var r = s.send(it, png);
				if (r != Result.RETRY) {
					if (r == Result.PERMANENT) log.warn("Queued {} notification refused", it.channel);
					remove(it);
					continue;
				}
				// Still down. Push this one back, and don't dial again for the rest — same wait for all.
				var now = now();
				synchronized (this) {
					var next = now + RetryPolicy.backoffMs(++it.attempts, FIRST_RETRY_MS, MAX_RETRY_MS, random());
					for (var x : due.subList(i, due.size())) x.nextAttemptAt = max(x.nextAttemptAt, next);
					// Only while still queued: a sign-out's clear() meanwhile must not get its file back.
					var d = dir;
					if (d != null && items.contains(it)) try {
						writeAtomic(d.joinSegment(it.id + ".json"), gson.toJson(it));
					} catch (Exception e) {
					}
				}
				break;
			}
		} finally {
			synchronized (this) {
				pumping = false;
				var soonest = items.stream().mapToLong(it -> it.nextAttemptAt).min().orElse(-1);
				if (soonest >= 0) schedule(soonest - now());
			}
		}
	}

	byte[] screenshot(Item it) {
		if (it.png != null) return it.png;
		var d = dir;
		return d == null ? null : read(d.joinSegment(it.id + ".png"));
	}

	void remove(Item it) {
		synchronized (this) {
			items.remove(it);
		}
		deleteFiles(it);
	}

	void deleteFiles(Item it) {
		var d = dir;
		if (d == null || it.id == null) return;
		try {
			deleteQuietly(d.joinSegment(it.id + ".json"));
			deleteQuietly(d.joinSegment(it.id + ".png"));
		} catch (RuntimeException ignored) {
			// joinSegment refusing a name read back from disk: nothing of ours to delete.
		}
	}
}
