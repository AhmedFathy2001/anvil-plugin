package com.anvil;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import java.util.function.*;
import okhttp3.*;

/**
 * Our own minimal obs-websocket v5 client: Hello, Identify (SHA-256 auth when OBS asks), then
 * GetReplayBufferStatus, subscribed to Outputs for ReplayBufferStateChanged and ReplayBufferSaved.
 * The site decides everything else: whether clips are on ({@code me.clips}) and when to save (the
 * moments reply's {@code clips}). This only saves the buffer and hands back the file OBS names.
 */
class ObsClips extends WebSocketListener {
	/** What TripWarnOverlay shows while clips are on and OBS can't take one; null when fine. */
	static volatile String warn;
	static final Map<String, String> TYPES = Map.of("mp4", "video/mp4", "mkv", "video/x-matroska", "mov", "video/quicktime", "webm", "video/webm");
	final OkHttpClient http;
	/** (savedReplayPath, the site's token for it, or null). Called on the socket's thread. */
	final BiConsumer<String, String> saved;
	WebSocket ws;
	String pw;
	long nextTry;
	/** The last save's tokens, when it was asked, and its file once OBS names it: saves due within 5s share one. */
	List<String> batch;
	long batchAt;
	String path;

	ObsClips(OkHttpClient http, BiConsumer<String, String> saved) {
		this.http = http;
		this.saved = saved;
	}

	/** Executor, every 5s: connect while {@code on} (a failure waits 5s: OBS opened later is found quickly), close when not. */
	synchronized void tick(boolean on, String host, int port, String password) {
		if (!on) close();
		else if (ws == null && System.currentTimeMillis() >= nextTry) try {
			pw = password;
			ws = http.newWebSocket(new Request.Builder().url("ws://" + host + ":" + port).build(), this);
		} catch (IllegalArgumentException e) {
			failed(null);
		}
	}

	synchronized void close() {
		if (ws != null) ws.close(1000, null);
		ws = null;
		warn = null;
		batch = null;
		nextTry = 0;
	}

	synchronized void failed(String why) {
		ws = null;
		warn = why != null ? why : "Anvil clips: OBS isn't reachable";
		nextTry = System.currentTimeMillis() + 5_000;
	}

	/** Executor, at the clip's saveAt. */
	synchronized void save(String token) {
		if (ws == null) return;
		var now = System.currentTimeMillis();
		if (batch != null && now - batchAt < 5_000) {
			if (path == null) batch.add(token);
			else saved.accept(path, token);
			return;
		}
		batch = new ArrayList<>();
		batch.add(token);
		batchAt = now;
		path = null;
		send(ws, 6, BingoApiClient.obj("requestType", "SaveReplayBuffer", "requestId", "a"));
	}

	public void onMessage(WebSocket w, String text) {
		try {
			var m = new JsonParser().parse(text).getAsJsonObject();
			var d = m.getAsJsonObject("d");
			var op = m.get("op").getAsInt();
			var type = UiView.str(d, op == 5 ? "eventType" : "requestType");
			var data = UiView.obj(d, op == 5 ? "eventData" : "responseData");
			if (op == 0) {
				var id = BingoApiClient.obj("rpcVersion", 1, "eventSubscriptions", 64);
				var a = UiView.obj(d, "authentication");
				if (a != null) id.addProperty("authentication", auth(pw, UiView.str(a, "salt"), UiView.str(a, "challenge")));
				send(w, 1, id);
			} else if (op == 2) send(w, 6, BingoApiClient.obj("requestType", "GetReplayBufferStatus", "requestId", "a"));
			else if (type.equals("GetReplayBufferStatus") || type.equals("ReplayBufferStateChanged")) {
				// Is it recording? On connect only, start it when it isn't: one the player stops later stays stopped.
				var on = "true".equals(UiView.str(data, "outputActive"));
				if (w == ws) warn = on ? null : "Anvil clips: OBS replay buffer is off";
				if (!on && op == 7) send(w, 6, BingoApiClient.obj("requestType", "StartReplayBuffer", "requestId", "a"));
			} else if ("StartReplayBuffer".equals(type) && !"true".equals(UiView.str(UiView.obj(d, "requestStatus"), "result"))) {
				if (w == ws) warn = "Anvil clips: turn on Replay Buffer in OBS (Settings, Output)";
			} else if ("ReplayBufferSaved".equals(type)) {
				// OBS tells every client it has; only a save we asked for is ours.
				List<String> got;
				synchronized (this) {
					if (batch == null || path != null) return;
					got = new ArrayList<>(batch);
					path = UiView.str(data, "savedReplayPath");
				}
				for (var t : got) saved.accept(path, t);
			} else if ("SaveReplayBuffer".equals(type) && !"true".equals(UiView.str(UiView.obj(d, "requestStatus"), "result"))) synchronized (this) {
				batch = null;
			}
		} catch (RuntimeException ignored) {
		}
	}

	public void onClosing(WebSocket w, int code, String reason) {
		w.close(1000, null);
		synchronized (this) {
			if (w == ws) failed(code == 4009 ? "Anvil clips: OBS refused the password" : null);
		}
	}

	public synchronized void onFailure(WebSocket w, Throwable t, Response r) {
		if (w == ws) failed(null);
	}

	static void send(WebSocket w, int op, JsonObject d) {
		w.send(BingoApiClient.obj("op", op, "d", d).toString());
	}

	/** obs-websocket v5: base64(sha256(base64(sha256(password + salt)) + challenge)). */
	static String auth(String pw, String salt, String challenge) {
		try {
			var sha = MessageDigest.getInstance("SHA-256");
			var b64 = Base64.getEncoder();
			var secret = b64.encodeToString(sha.digest((pw + salt).getBytes(StandardCharsets.UTF_8)));
			return b64.encodeToString(sha.digest((secret + challenge).getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * The saved clip, only when RuneLite may read it: OBS on this computer (loopback), a video file of a sane size,
	 * written in the last two minutes and not a symlink -- so a peer posing as OBS can't name some older file.
	 */
	static File clip(String host, String path) {
		try {
			if (!InetAddress.getByName(host.replaceAll("[\\[\\]]", "")).isLoopbackAddress()) return null;
		} catch (Exception e) {
			return null;
		}
		var f = new File(path);
		try {
			if (!f.isFile() || java.nio.file.Files.isSymbolicLink(f.toPath()) || System.currentTimeMillis() - f.lastModified() > 120_000) return null;
		} catch (Exception e) {
			return null;
		}
		return TYPES.containsKey(ext(path)) && f.length() > 0 && f.length() < 4L << 30 ? f : null;
	}

	static String ext(String path) {
		return path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
	}
}
