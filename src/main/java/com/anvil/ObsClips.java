package com.anvil;

import static com.anvil.AnvilPlugin.msg;
import static com.anvil.AnvilPlugin.now;
import com.google.gson.*;
import java.net.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.*;
import lombok.*;
import lombok.extern.slf4j.*;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.OSType;
import okhttp3.*;

import static com.anvil.BingoApiClient.obj;
import static com.anvil.UiView.str;
import static com.anvil.UiView.obj;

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
	static final String F = "Anvil clips", SR = msg("obsSR");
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
	/** The same folder through RuneLite's file API: a clip is only ever read through it. */
	volatile Filepath root;
	/**
	 * Main buffer: OBS saves where its profile says, and a clip is only read from our folder. The player
	 * let Anvil handle it ({@code handle}): while RuneLite runs OBS records into our folder, and their own
	 * ({@code theirs}, kept by {@code keep}) comes back on close. Not yet asked: {@code offer} runs.
	 * OBS reads the folder when the buffer starts, so a repoint cycles it.
	 */
	volatile boolean handle;
	volatile String theirs;
	volatile Consumer<String> keep = s -> {};
	volatile Runnable offer = () -> {};
	String[] key;
	/** A folder change is restarting the buffer: {@code waiting} for the answer to our start, {@code tries} so far. */
	boolean cycling, waiting;
	int tries;
	/** Buffers we started (OBS's main one, our Source Record filter's): stopped again when RuneLite closes. */
	boolean started, srStarted;
	/** Main buffer: was this client in OBS's live scene at the last look (null: not looked yet)? Said once when it isn't. */
	Boolean seen;
	/** Makes the character's folder inside it (the plugin's file API). */
	volatile Consumer<String> mk;
	/** A chat line for the player (why a clip didn't happen). */
	volatile Consumer<String> say = s -> {};
	int left;

	/** Executor, every 5s: connect while {@code on} (a failure waits 5s: OBS opened later is found quickly), close when not. */
	synchronized void tick(boolean on, boolean perWin, String name, String host, int port, String password) {
		// A new character, or per-window just turned on: find our input (and its filter) again.
		var again = !Objects.equals(name, this.name) || perWin && !this.perWin;
		// Per-window just turned off: the main buffer takes over, so check its folder and stop our filter's buffer.
		var off = !perWin && this.perWin;
		this.perWin = perWin;
		this.name = name;
		// Per-window switched off: its "install Source Record" warning goes with it.
		if (!perWin && SR.equals(warn)) warn = null;
		if (!on) close();
		else if (host == null || host.isBlank()) warn = msg("obsHost");
		else if (ws == null && now() >= nextTry) try {
			pw = password;
			up = noSR = false;
			src = null;
			ws = http.newWebSocket(new Request.Builder().url("ws://" + host + ":" + port).build(), this);
		} catch (IllegalArgumentException e) {
			failed(null);
		}
		if (again && up && ws != null) find(ws);
		if (cycling && up && ws != null) ask(ws, "GetReplayBufferStatus", "c");
		if (off && up && ws != null) {
			if (srStarted && src != null) ask(ws, "CallVendorRequest", "a", "vendorName", "source-record", "requestType", "replay_buffer_stop", "requestData", obj("source", src, "filter", F));
			srStarted = false;
			folder(ws);
			shown(ws);
		}
	}

	/** Asks for every input's settings, to find the one capturing our window. */
	void find(WebSocket w) {
		src = null;
		other = false;
		if (name != null) ask(w, "GetInputList", "a");
	}

	/**
	 * Where OBS's main buffer records for us: clips/obs, apart from the per-character folders, so the
	 * week-old clean-up never touches the player's own recordings that land there while RuneLite runs.
	 */
	String obsDir() {
		return dir + (dir.contains("\\") ? "\\" : "/") + "obs";
	}

	static String norm(String p) {
		return p.replace('\\', '/').replaceAll("/+$", "");
	}

	/** Which folder OBS records into (its output mode first: the key differs); a main-buffer clip needs ours. */
	synchronized void folder(WebSocket w) {
		if (w != null && dir != null && (!perWin || noSR)) ask(w, "GetProfileParameter", "m", "parameterCategory", "Output", "parameterName", "Mode");
	}

	/** OBS records into {@code to} from the next buffer start: the running one is cycled. */
	void point(WebSocket w, String to) {
		if (key == null || to == null) return;
		ask(w, "SetProfileParameter", "s", "parameterCategory", key[0], "parameterName", key[1], "parameterValue", to);
		cycling = true;
		tries = 0;
		ask(w, "StopReplayBuffer", "a");
	}

	/** A restart's start: one at a time, at most 6 (OBS ignores a start that comes just after "stopped"; the 5s look tries again). */
	void restart(WebSocket w) {
		if (waiting || tries >= 6) return;
		waiting = true;
		tries++;
		ask(w, "StartReplayBuffer", "z");
		started = true;
	}

	/**
	 * Closing: the player's own folder back in OBS, and the buffers we started stopped (one they had
	 * running before stays on). Their folder applies from the buffer's next start.
	 */
	synchronized void restore() {
		if (ws == null || !up) return;
		giveBack();
		if (started) ask(ws, "StopReplayBuffer", "a");
		if (srStarted && src != null) ask(ws, "CallVendorRequest", "a", "vendorName", "source-record", "requestType", "replay_buffer_stop", "requestData", obj("source", src, "filter", F));
	}

	/** The player's own folder back in OBS (from the buffer's next start). */
	synchronized void giveBack() {
		if (ws != null && up && handle && theirs != null && key != null) ask(ws, "SetProfileParameter", "s", "parameterCategory", key[0], "parameterName", key[1], "parameterValue", theirs);
	}

	/** Main buffer only: is this client in OBS's live scene? (Source Record records our window whatever is live.) */
	void shown(WebSocket w) {
		if (perWin && !noSR || name == null) return;
		if (src != null) ask(w, "GetSourceActive", "w", "sourceName", src);
		else if (other) look(false);
	}

	/** Said once each time it stops being shown, so the player can fix it before a clip, not after. */
	void look(boolean on) {
		if (!on && !Boolean.FALSE.equals(seen)) say.accept(msg("obsNotShown"));
		seen = on;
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
		warn = why != null ? why : msg("obsDown");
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
		if (!perWin || noSR) {
			shown(w);
			return;
		}
		var set = obj("replay_buffer", true, "replay_duration", 20, "record_mode", 0, "stream_mode", 0);
		// One folder per character: clips/<name>.
		var who = name == null ? null : name.replace('\u00a0', ' ');
		if (dir != null && who != null && mk != null) {
			mk.accept(who);
			set.addProperty("path", dir + (dir.contains("\\") ? "\\" : "/") + who);
		}
		ask(w, "CreateSourceFilter", "a", "sourceName", s, "filterName", F, "filterKind", "source_record_filter", "filterSettings", set);
		ask(w, "SetSourceFilterSettings", "a", "sourceName", s, "filterName", F, "filterSettings", set);
		// A running buffer keeps its old folder until restarted.
		ask(w, "CallVendorRequest", "r", "vendorName", "source-record", "requestType", "replay_buffer_start", "requestData", obj("source", s, "filter", F, "stop_existing", true));
		srStarted = true;
	}

	/** No capture of this client in OBS. On Windows, per-window: a scene of its own (never shown) with a window capture by title. */
	void none(WebSocket w) {
		if (!perWin || noSR || name == null || OSType.getOSType() != OSType.Windows) return;
		ask(w, "CreateScene", "a", "sceneName", "Anvil captures");
		ask(w, "CreateInput", "a", "sceneName", "Anvil captures", "inputName", "Anvil " + name, "inputKind", "window_capture",
			"inputSettings", obj("window", "RuneLite - " + name + ":SunAwtFrame:", "priority", 1));
	}

	/** A file in our clips folder. */
	boolean ours(String p) {
		return under(p) != null;
	}

	/** OBS's path for a file in our clips folder, as RuneLite's file API sees it; null for anywhere else (no way out through ..). */
	Filepath under(String p) {
		var d = dir == null ? null : norm(dir);
		var r = root;
		if (d == null || r == null || p == null) return null;
		p = norm(p);
		// OBS may write C:/… where RuneLite says C:\…, and Windows paths ignore case.
		if (p.length() <= d.length() + 1 || !p.regionMatches(true, 0, d, 0, d.length()) || p.charAt(d.length()) != '/') return null;
		var segs = p.substring(d.length() + 1).split("/+");
		for (var g : segs) if (g.isEmpty() || g.equals(".") || g.equals("..")) return null;
		try {
			return r.join(segs[0], Arrays.copyOfRange(segs, 1, segs.length));
		} catch (Exception e) {
			return null;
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
		return "true".equals(str(obj(d, "requestStatus"), "result"));
	}

	public synchronized void onMessage(WebSocket w, String text) {
		try {
			var m = new JsonParser().parse(text).getAsJsonObject();
			var d = m.getAsJsonObject("d");
			var op = m.get("op").getAsInt();
			var type = str(d, op == 5 ? "eventType" : "requestType");
			var data = obj(d, op == 5 ? "eventData" : "responseData");
			// TEMP (drop before release): what OBS answers, to find why the buffer restart stalls.
			if (type != null && (type.contains("ReplayBuffer") || type.contains("ProfileParameter"))) log.info("anvil-obs op={} type={} id={} status={} data={} cycling={} started={}", op, type, str(d, "requestId"), obj(d, "requestStatus"), data, cycling, started);
			if (op == 0) {
				// Scenes (4), Outputs (64), SceneItems (128: shown or hidden), Vendors (512).
				var id = obj("rpcVersion", 1, "eventSubscriptions", 4 | 64 | 128 | 512);
				var a = obj(d, "authentication");
				if (a != null && (pw == null || pw.isEmpty())) {
					// OBS wants a password and none is set: say which, not "refused".
					failed(msg("obsPw"));
					w.close(1000, null);
					return;
				}
				if (a != null) id.addProperty("authentication", auth(pw, str(a, "salt"), str(a, "challenge")));
				send(w, 1, id);
			} else if (op == 2) {
				up = true;
				find(w);
				ask(w, "GetReplayBufferStatus", "a");
				folder(w);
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
				var set = "" + obj(data, "inputSettings");
				if (src == null && set.contains("RuneLite - ")) other = true;
				if (src == null && name != null && Pattern.compile("RuneLite - " + Pattern.quote(name.replace('\u00a0', ' ')) + "(?![\\w -])").matcher(set.replace('\u00a0', ' ')).find()) filter(w, str(d, "requestId"));
				else if (--left == 0 && src == null) {
					none(w);
					shown(w);
				}
			} else if ("CreateInput".equals(type) && ok(d)) filter(w, "Anvil " + name); else if ("CreateSourceFilter".equals(type) && !ok(d) && !"601".equals(str(obj(d, "requestStatus"), "code"))) {
				// 601: it's there from before. Anything else: no Source Record, so the main buffer it is.
				noSR = true;
				folder(w);
				shown(w);
				if (w == ws && warn == null) warn = SR;
			} else if ("CallVendorRequest".equals(type) && !ok(d) && !"r".equals(str(d, "requestId"))) main(w);
			else if ("GetSourceActive".equals(type) && "w".equals(str(d, "requestId"))) look(ok(d) && "true".equals(str(data, "videoActive")));
			else if ("CurrentProgramSceneChanged".equals(type) || "SceneItemEnableStateChanged".equals(type)) shown(w);
			else if ("GetSourceActive".equals(type)) {
				if (!ok(d)) src = null;
				if (src == null || "true".equals(str(data, "videoActive"))) ask(w, "SaveReplayBuffer", "a");
				else {
					say.accept(msg("clipNotShown"));
					batch = null;
				}
			} else if ("VendorEvent".equals(type)) {
				// Source Record tells every client of every save; ours names our input.
				var e = obj(data, "eventData");
				if (vend && src != null && "source-record".equals(str(data, "vendorName")) && "replay_buffer_saved".equals(str(data, "eventType")) && src.equals(str(e, "source"))) {
					if (ours(str(e, "path"))) got(str(e, "path"));
					else say.accept(msg("clipOutside"));
				}
			} else if (type.equals("GetReplayBufferStatus") || type.equals("ReplayBufferStateChanged")) {
				// Is it recording? On connect only, start it when it isn't: one the player stops later stays stopped.
				var on = "true".equals(str(data, "outputActive"));
				if (w == ws) warn = !on ? msg("obsBufOff") : perWin && noSR ? SR : null;
				// Stopped to take a new folder: started again once OBS says STOPPED (a start while it's stopping is refused).
				// On connect ("a"), or while cycling: its "stopped" event, or our 5s look ("c") when the event doesn't come.
				var stopped = op == 7 ? !on : "OBS_WEBSOCKET_OUTPUT_STOPPED".equals(str(data, "outputState"));
				// Restarting: only our 5s look decides. A start right on OBS's "stopped" is answered "ok" and silently
				// ignored (OBS is still tearing the buffer down), so it's done only once a look finds it running.
				if (cycling && op == 7 && on) cycling = false;
				else if (cycling && op == 7 && tries >= 6) {
					cycling = false;
					if (w == ws) warn = msg("obsBufOn");
				} else if (cycling && op == 7) restart(w);
				else if (stopped && op == 7 && "a".equals(str(d, "requestId"))) {
					ask(w, "StartReplayBuffer", "a");
					started = true;
				}
			} else if ("StartReplayBuffer".equals(type) && "z".equals(str(d, "requestId"))) {
				// Our restart's answer: the next look checks it's really running, and tries again if not.
				waiting = false;
			} else if ("StartReplayBuffer".equals(type) && !ok(d)) {
				if (w == ws) warn = msg("obsBufOn");
			} else if ("GetProfileParameter".equals(type) && ok(d)) {
				var v = str(data, "parameterValue");
				if ("m".equals(str(d, "requestId"))) {
					key = "Advanced".equals(v) ? new String[]{"AdvOut", "RecFilePath"} : new String[]{"SimpleOutput", "FilePath"};
					ask(w, "GetProfileParameter", "p", "parameterCategory", key[0], "parameterName", key[1]);
				} else if (dir != null && v != null && !norm(v).equalsIgnoreCase(norm(obsDir()))) {
					// Theirs, never ours: after a crash OBS may still point at our folder, and that's not kept.
					if (!handle) {
						// Said now, not at the first clip: until Anvil may move it, a main-buffer clip can't be posted.
						say.accept(msg("obsOutside"));
						offer.run();
					}
					else {
						keep.accept(v);
						point(w, obsDir());
					}
				}
			} else if ("StopReplayBuffer".equals(type) && cycling && !ok(d)) {
				// It wasn't running: start it, on the new folder.
				restart(w);
			} else if ("ReplayBufferSaved".equals(type)) {
				// OBS tells every client it has; only a save we asked for is ours, and only from our folder.
				var p = str(data, "savedReplayPath");
				if (!vend && ours(p)) got(p);
				else if (!vend && batch != null) {
					batch = null;
					say.accept(msg("clipOutsideMain"));
				}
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
			if (w == ws) failed(code == 4009 ? msg("obsPwBad") : null);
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
		log.info("anvil-obs ask type={} id={}", type, id); // TEMP (drop before release)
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
	 * The saved clip, only when RuneLite may read it: OBS on this computer (loopback), a video file of a sane size
	 * in our own clips folder, written in the last two minutes -- so a peer posing as OBS can't name some other file.
	 */
	Filepath clip(String host, String path) {
		try {
			// OBS on this computer: localhost, or one of its own network addresses.
			var a = InetAddress.getByName(host.replaceAll("[\\[\\]]", ""));
			if (!a.isLoopbackAddress() && NetworkInterface.getByInetAddress(a) == null) return null;
			var f = under(path);
			if (f == null || !f.isFile() || now() - f.getLastModifiedTime().toMillis() > 120_000) return null;
			return TYPES.containsKey(ext(path)) && f.size() > 0 && f.size() < 4L << 30 ? f : null;
		} catch (Exception e) {
			return null;
		}
	}


	static String ext(String path) {
		return path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
	}
}
