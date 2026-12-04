package com.anvil;

import lombok.*;
import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import lombok.extern.slf4j.*;
import okhttp3.*;

/**
 * The site's live channel: a socket that sends the team's progress, the
 * board and pinned-tile numbers as they change (docs/PLUGIN_WIRE.md), so the polls can slow right
 * down while it's up. Down or refused, nothing breaks: the plugin polls as it always did.
 *
 * <p>{@link #scope} is the whole interface. A new scope (another board or team) re-tickets, since the
 * ticket is what decides what this client hears; null closes it.</p>
 */
@Slf4j
@RequiredArgsConstructor
class PushSocket extends WebSocketListener {
	/** MAX_RETRY_MS: chat rides this socket, so a drop is retried within half a minute, never left for five. */
	static final long FIRST_RETRY_MS = 2_000, MAX_RETRY_MS = 30_000;

	final BingoApiClient api;
	final ScheduledExecutorService executor;
	final Gson gson;
	final Consumer<JsonObject> onMessage;

	String scope;
	volatile WebSocket socket;
	ScheduledFuture<?> pending;
	int failures;
	/** relayOk: the site said this socket may relay chat ({"t":"hello","relay":1}); any other closes on a message. */
	volatile boolean live, relayOk;

	/** Up and hearing changes, so polls may slow down. */
	boolean live() {
		return live;
	}

	/** Listen for this board-and-team, or stop listening (null). Same scope again is a no-op. */
	synchronized void scope(String next) {
		if (Objects.equals(next, scope)) return;
		scope = next;
		failures = 0;
		close();
		if (next != null) retryIn(0);
	}

	/** The same scope on a new ticket (the site may grant now what it refused then). */
	synchronized void renew() {
		if (scope == null) return;
		close();
		retryIn(0);
	}

	void close() {
		live = false;
		if (pending != null) {
			pending.cancel(false);
			pending = null;
		}
		if (socket != null) {
			socket.close(1000, null);
			socket = null;
		}
	}

	synchronized void retryIn(long ms) {
		if (scope == null || pending != null) return;
		try {
			pending = executor.schedule(this::connect, ms, TimeUnit.MILLISECONDS);
		} catch (RejectedExecutionException e) {
			// shutting down
		}
	}

	void connect() {
		// Flags after the board and team (AnvilPlugin.syncPush): ":f" chat-feed lines, ":r" panel rows,
		// ":c<world>" the chat relay on that world.
		String s;
		synchronized (this) {
			pending = null;
			s = scope;
		}
		var feed = s != null && s.contains(":f");
		var c = s == null ? null : java.util.regex.Pattern.compile(":c(\\d+)").matcher(s);
		var relay = c != null && c.find() ? Integer.parseInt(c.group(1)) : 0;
		var fc = s == null || s.indexOf('@') < 0 ? "" : s.substring(s.indexOf('@') + 1);
		// ":d": the push server fetches (and renews) the ticket itself, so there is nothing to ask first.
		if (s != null && s.contains(":d")) {
			synchronized (this) {
				if (!s.equals(scope) || socket != null) return;
				try {
					socket = api.openPushDirect(feed, relay, fc, this);
				} catch (RuntimeException e) {
					socket = null;
				}
				if (socket == null) retryIn(backoff());
			}
			return;
		}
		// rows always true: this plugin reads panel rows, and the site only sends them to one that says so
		// (an older plugin would log each).
		// A blocking HTTP call: on OkHttp's pool, not the one executor thread every push and flush shares
		// (a hung site would stall all of it for the read timeout, on every retry).
		try {
			api.interactiveExecutor().execute(() -> {
				BingoApiClient.PushTicket t = null;
				try {
					t = api.fetchPushTicket(feed, true, relay, fc);
				} catch (RuntimeException e) {
					// treated as no ticket: the retry below, not a channel down until the next scope change
				}
				withTicket(s, t);
			});
		} catch (RejectedExecutionException e) {
			// shutting down
		}
	}

	/** A ticket asked for scope {@code s}: dropped if the scope moved meanwhile (its own fetch is on the way). */
	void withTicket(String s, BingoApiClient.PushTicket ticket) {
		synchronized (this) {
			if (scope == null || socket != null || !scope.equals(s)) return;
			if (ticket == null || ticket.url == null || ticket.ticket == null) {
				retryIn(backoff());
				return;
			}
			try {
				socket = api.openPush(ticket, this);
			} catch (RuntimeException e) {
				retryIn(backoff());
			}
		}
	}

	/** A chat relay line out (only a relay ticket's socket may send; any other is closed by the site). */
	boolean say(String json) {
		var s = socket;
		return live && relayOk && s != null && s.send(json);
	}

	public void onMessage(WebSocket ws, String text) {
		JsonObject m;
		try {
			m = gson.fromJson(text, JsonObject.class);
		} catch (RuntimeException e) {
			return;
		}
		if (m == null || ws != socket || !m.has("t")) return;
		if ("hello".equals(m.get("t").getAsString())) {
			// Connected; the site sends our team's view straight after.
			synchronized (this) {
				failures = 0;
				helloAt = System.currentTimeMillis();
			}
			live = true;
			relayOk = m.has("relay");
		}
		onMessage.accept(m);
	}

	public void onClosing(WebSocket ws, int code, String reason) {
		ws.close(1000, null);
		dropped(ws, code == 4001 /* TICKET_EXPIRED */);
	}

	public void onFailure(WebSocket ws, Throwable t, Response response) {
		// Why it failed, in the client log, at most every five minutes: "stuck reconnecting" needs a cause.
		var now = AnvilPlugin.now();
		if (ws == socket && now - warnedAt > 5 * 60_000) {
			warnedAt = now;
			log.warn("Push socket failed: {}", response != null ? "HTTP " + response.code() : "" + t);
		}
		dropped(ws, false);
	}

	volatile long warnedAt;
	long helloAt;

	/** Call with the monitor held. */
	long backoff() {
		return RetryPolicy.backoffMs(++failures, FIRST_RETRY_MS, MAX_RETRY_MS, Math.random());
	}

	synchronized void dropped(WebSocket ws, boolean ticketExpired) {
		if (ws != socket) return; // an old socket we already replaced or closed
		socket = null;
		live = false;
		// An expired ticket reconnects at once, the first time; a site that keeps saying so gets the backoff.
		// Only a socket that stayed up a while: a site closing each one at once would otherwise loop hot.
		retryIn(ticketExpired && failures++ == 0 && System.currentTimeMillis() - helloAt > 60_000 ? 0 : backoff());
	}
}
