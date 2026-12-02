package com.anvil;

import static com.anvil.AnvilPlugin.msg;
import static com.anvil.AnvilPlugin.now;
import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.*;
import lombok.*;
import lombok.extern.slf4j.*;
import net.runelite.client.util.OSType;
import okhttp3.*;

import static com.anvil.BingoApiClient.obj;
import static com.anvil.UiView.str;

/**
 * Our own minimal obs-websocket v5 client: Hello, Identify (SHA-256 auth when OBS asks), then
 * GetReplayBufferStatus, subscribed to Outputs (and Vendors) for ReplayBufferStateChanged and ReplayBufferSaved.
 * The site decides everything else: whether clips are on ({@code me.clips}) and when to save (the
 * moments reply's {@code clips}). This only saves the buffer and hands back the file OBS names.
 * Two clients on one PC: we find the input capturing our window ("RuneLite - name") and either save
 * its own Source Record buffer ({@code me.clipsPerWindow}) or save the main one only while it's live.
 */
@Slf4j
@RequiredArgsConstructor
class ObsClips extends WebSocketListener {
	/** What TripWarnOverlay shows while clips are on and OBS can't take one; null when fine. */
	static volatile String warn;
	static final String F = "Anvil clips", SR = "Anvil clips: install Source Record in OBS for per-client clips";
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
	String path,
	/** Our RSN, the OBS input capturing this client (null = unidentified); per-window wanted, no Source Record, Identified, last save via Source Record. */
		name, src;
	/** other: OBS captures another RuneLite client by its title, and nothing captures ours. */
	boolean perWin, noSR, up, vend, other;
	/** Our clips folder on this machine (the filter saves there; only files in it are taken). Inputs left to check. */
	volatile String dir;
	/** Makes the character's folder inside it (the plugin's file API). */
	volatile Consumer<String> mk;
	/** A chat line for the player (why a clip didn't happen). */
	volatile Consumer<String> say = s -> {};
	int left;

	/** Executor, every 5s: connect while {@code on} (a failure waits 5s: OBS opened later is found quickly), close when not. */
	synchronized void tick(boolean on, boolean perWin, String name, String host, int port, String password) {
		// A new character, or per-window just turned on: find our input (and its filter) again.
		var again = !Objects.equals(name, this.name) || perWin && !this.perWin;
		this.perWin = perWin;
		this.name = name;
		// Per-window switched off: its "install Source Record" warning goes with it.
		if (!perWin && SR.equals(warn)) warn = null;
		if (!on) close();
		else if (host == null || host.isBlank()) warn = "Anvil clips: set the OBS host in RuneLite (Anvil, Clips (OBS))";
		else if (ws == null && now() >= nextTry) try {
			pw = password;
			up = noSR = false;
			src = null;
			ws = http.newWebSocket(new Request.Builder().url("ws://" + host + ":" + port).build(), this);
		} catch (IllegalArgumentException e) {
			failed(null);
		}
		if (again && up && ws != null) find(ws);
	}

	/** Asks for every input's settings, to find the one capturing our window. */
	void find(WebSocket w) {
		src = null;
		other = false;
		if (name != null) ask(w, "GetInputList", "a");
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
		nextTry = now() + 5_000;
	}

	/** Executor, at the clip's saveAt. */
	synchronized void save(String token) {
		if (ws == null) {
			say.accept(msg("clipNoObs"));
			return;
		}
		var now = now();
		if (batch != null && now - batchAt < 5_000) {
			if (path == null) batch.add(token);
			else saved.accept(path, token);
			return;
		}
		batch = new ArrayList<>();
		batch.add(token);
		batchAt = now;
		path = null;
		vend = perWin && src != null && !noSR;
		if (vend) ask(ws, "CallVendorRequest", "a", "vendorName", "source-record", "requestType", "replay_buffer_save", "requestData", obj("source", src, "filter", F));
		else main(ws);
	}

	/** Our input found: per-window, its Source Record filter, saving into our folder (re-set on every connect: another machine's path is replaced). */
	void filter(WebSocket w, String s) {
		src = s;
		if (!perWin || noSR) return;
		var set = obj("replay_buffer", true, "replay_duration", 20, "record_mode", 0, "stream_mode", 0);
		// One folder per character: clips/<name>.
		var who = name == null ? null : name.replace('\u00a0', ' ');
		if (dir != null && who != null && mk != null) {
			mk.accept(who);
			set.addProperty("path", dir + File.separator + who);
		}
		ask(w, "CreateSourceFilter", "a", "sourceName", s, "filterName", F, "filterKind", "source_record_filter", "filterSettings", set);
		ask(w, "SetSourceFilterSettings", "a", "sourceName", s, "filterName", F, "filterSettings", set);
		// A running buffer keeps its old folder until restarted.
		ask(w, "CallVendorRequest", "r", "vendorName", "source-record", "requestType", "replay_buffer_start", "requestData", obj("source", s, "filter", F, "stop_existing", true));
	}

	/** No capture of this client in OBS. On Windows, per-window: a scene of its own (never shown) with a window capture by title. */
	void none(WebSocket w) {
		if (!perWin || noSR || name == null || OSType.getOSType() != OSType.Windows) return;
		ask(w, "CreateScene", "a", "sceneName", "Anvil captures");
		ask(w, "CreateInput", "a", "sceneName", "Anvil captures", "inputName", "Anvil " + name, "inputKind", "window_capture",
			"inputSettings", obj("window", "RuneLite - " + name + ":SunAwtFrame:", "priority", 1));
	}

	/** A file in our clips folder (no way out of it through .. or a link). */
	boolean ours(String p) {
		try {
			return dir != null && p != null && new File(p).getCanonicalPath().startsWith(new File(dir).getCanonicalPath() + File.separator);
		} catch (IOException e) {
			return false;
		}
	}

	/** The main buffer; with our input known, only once OBS says it's live (else the clip shows another client). */
	void main(WebSocket w) {
		vend = false;
		// OBS records another client and not this one: its buffer would be the wrong game.
		if (src == null && other) {
			say.accept(msg("clipNotShown"));
			batch = null;
		} else if (src == null) ask(w, "SaveReplayBuffer", "a");
		else ask(w, "GetSourceActive", "a", "sourceName", src);
	}

	void got(String p) {
		if (batch == null || path != null) return;
		path = p;
		for (var t : batch) saved.accept(p, t);
	}

	static boolean ok(JsonObject d) {
		return "true".equals(str(UiView.obj(d, "requestStatus"), "result"));
	}

	public synchronized void onMessage(WebSocket w, String text) {
		try {
			var m = new JsonParser().parse(text).getAsJsonObject();
			var d = m.getAsJsonObject("d");
			var op = m.get("op").getAsInt();
			var type = str(d, op == 5 ? "eventType" : "requestType");
			var data = UiView.obj(d, op == 5 ? "eventData" : "responseData");
			if (op == 0) {
				var id = obj("rpcVersion", 1, "eventSubscriptions", 64 | 512);
				var a = UiView.obj(d, "authentication");
				if (a != null && (pw == null || pw.isEmpty())) {
					// OBS wants a password and none is set: say which, not "refused".
					failed("Anvil clips: OBS has a password, put it in RuneLite (Anvil, Clips (OBS))");
					w.close(1000, null);
					return;
				}
				if (a != null) id.addProperty("authentication", auth(pw, str(a, "salt"), str(a, "challenge")));
				send(w, 1, id);
			} else if (op == 2) {
				up = true;
				find(w);
				ask(w, "GetReplayBufferStatus", "a");
			} else if ("GetInputList".equals(type)) {
				var all = data.getAsJsonArray("inputs");
				left = all.size();
				if (left == 0) none(w);
				for (var i : all) {
					var n = str(i.getAsJsonObject(), "inputName");
					ask(w, "GetInputSettings", n, "inputName", n);
				}
			} else if ("GetInputSettings".equals(type)) {
				// Window/game capture keep the title in "window" (Windows) or "capture_window" (Linux); Bob mustn't match Bob2.
				if (src == null && String.valueOf(UiView.obj(data, "inputSettings")).contains("RuneLite - ")) other = true;
				if (src == null && name != null && Pattern.compile("RuneLite - " + Pattern.quote(name.replace('\u00a0', ' ')) + "(?![\\w -])").matcher(String.valueOf(UiView.obj(data, "inputSettings")).replace('\u00a0', ' ')).find()) filter(w, str(d, "requestId"));
				else if (--left == 0 && src == null) none(w);
			} else if ("CreateInput".equals(type) && ok(d)) filter(w, "Anvil " + name); else if ("CreateSourceFilter".equals(type) && !ok(d) && !"601".equals(str(UiView.obj(d, "requestStatus"), "code"))) {
				// 601: it's there from before. Anything else: no Source Record, so the main buffer it is.
				noSR = true;
				if (w == ws && warn == null) warn = SR;
			} else if ("CallVendorRequest".equals(type) && !ok(d) && !"r".equals(str(d, "requestId"))) main(w);
			else if ("GetSourceActive".equals(type)) {
				if (!ok(d)) src = null;
				if (src == null || "true".equals(str(data, "videoActive"))) ask(w, "SaveReplayBuffer", "a");
				else {
					say.accept(msg("clipNotShown"));
					batch = null;
				}
			} else if ("VendorEvent".equals(type)) {
				// Source Record tells every client of every save; ours names our input.
				var e = UiView.obj(data, "eventData");
				if (vend && src != null && "source-record".equals(str(data, "vendorName")) && "replay_buffer_saved".equals(str(data, "eventType")) && src.equals(str(e, "source"))) {
					if (ours(str(e, "path"))) got(str(e, "path"));
					else say.accept(msg("clipOutside"));
				}
			} else if (type.equals("GetReplayBufferStatus") || type.equals("ReplayBufferStateChanged")) {
				// Is it recording? On connect only, start it when it isn't: one the player stops later stays stopped.
				var on = "true".equals(str(data, "outputActive"));
				if (w == ws) warn = !on ? "Anvil clips: OBS replay buffer is off" : perWin && noSR ? SR : null;
				if (!on && op == 7) ask(w, "StartReplayBuffer", "a");
			} else if ("StartReplayBuffer".equals(type) && !ok(d)) {
				if (w == ws) warn = "Anvil clips: turn on Replay Buffer in OBS (Settings, Output)";
			} else if ("ReplayBufferSaved".equals(type)) {
				// OBS tells every client it has; only a save we asked for is ours.
				if (!vend) got(str(data, "savedReplayPath"));
			} else if ("SaveReplayBuffer".equals(type) && !ok(d)) {
				batch = null;
				say.accept(msg("clipObsFailed"));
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
		w.send(obj("op", op, "d", d).toString());
	}

	/** An op-6 request: its type, its id, and its requestData as key/value pairs (none: no requestData). */
	static void ask(WebSocket w, String type, String id, Object... data) {
		var d = obj("requestType", type, "requestId", id);
		if (data.length > 0) d.add("requestData", obj(data));
		send(w, 6, d);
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
			// OBS on this computer: localhost, or one of its own network addresses.
			var a = InetAddress.getByName(host.replaceAll("[\\[\\]]", ""));
			if (!a.isLoopbackAddress() && NetworkInterface.getByInetAddress(a) == null) return null;
		} catch (Exception e) {
			return null;
		}
		var f = new File(path);
		try {
			if (!f.isFile() || java.nio.file.Files.isSymbolicLink(f.toPath()) || now() - f.lastModified() > 120_000) return null;
		} catch (Exception e) {
			return null;
		}
		return TYPES.containsKey(ext(path)) && f.length() > 0 && f.length() < 4L << 30 ? f : null;
	}

	static String ext(String path) {
		return path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
	}
}
