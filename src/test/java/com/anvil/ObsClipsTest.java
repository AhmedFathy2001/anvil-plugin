package com.anvil;

import static org.junit.Assert.*;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import net.runelite.client.util.Filepath;
import okhttp3.WebSocket;
import org.junit.Test;

public class ObsClipsTest
{
	@Test
	public void authMatchesTheObsWebsocketDocsExample()
	{
		assertEquals("1Ct943GAT+6YQUUX47Ia/ncufilbe6+oD6lY+5kaCu4=", ObsClips.auth("supersecretpassword",
			"lM1GncleQOaCu9lT1yeUZhFYnqhsLLP1G5lAGo3ixaI=", "+IxH4CnCiqpX1rM9scsNynZzbOe4KhDeYcTNS3PDaeY="));
	}

	@Test
	public void clipIsOnlyReadFromLoopbackAndOnlyVideoInOurFolder() throws Exception
	{
		File dir = Files.createTempDirectory("obs").toFile();
		File mp4 = new File(dir, "Replay 2026-11-29.MP4");
		Files.write(mp4.toPath(), new byte[]{1, 2, 3});
		File empty = new File(dir, "empty.mkv");
		empty.createNewFile();
		File txt = new File(dir, "notes.txt");
		Files.write(txt.toPath(), new byte[]{1});
		File outside = Files.createTempFile("elsewhere", ".mp4").toFile();
		Files.write(outside.toPath(), new byte[]{1, 2, 3});

		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.dir = dir.getPath();
		obs.root = Filepath.Unchecked.getRooted(dir.toPath());
		assertEquals("Replay 2026-11-29.MP4", obs.clip("localhost", mp4.getPath()).getFileName());
		assertNotNull(obs.clip("127.0.0.1", mp4.getPath()));
		assertNotNull(obs.clip("[::1]", mp4.getPath()));
		assertNull(obs.clip("192.168.1.20", mp4.getPath()));
		assertNull(obs.clip("localhost", empty.getPath()));
		assertNull(obs.clip("localhost", txt.getPath()));
		assertNull(obs.clip("localhost", dir.getPath()));
		assertNull(obs.clip("localhost", new File(dir, "gone.mp4").getPath()));
		assertNull("only our clips folder", obs.clip("localhost", outside.getPath()));
		assertNull("no way out through ..", obs.clip("localhost", dir.getPath() + File.separator + ".." + File.separator + outside.getName()));
		assertNull("a sibling folder sharing the prefix", obs.clip("localhost", dir.getPath() + "x" + File.separator + "a.mp4"));
		mp4.setLastModified(System.currentTimeMillis() - 600_000);
		assertNull(obs.clip("localhost", mp4.getPath()));
	}


	@Test
	public void savesDueTogetherShareOneFile()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		WebSocket ws = (WebSocket) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{WebSocket.class},
			(p, m, a) -> {
				if (m.getName().equals("send")) sent.add((String) a[0]);
				return m.getReturnType() == boolean.class ? true : null;
			});
		ObsClips obs = new ObsClips(null, (path, token) -> got.add(path + "|" + token));
		obs.dir = "/c"; obs.root = Filepath.Unchecked.getRooted(java.nio.file.Paths.get("/c"));
		obs.ws = ws;
		obs.save("a");
		obs.save(null);
		assertEquals(1, sent.size());
		assertTrue(sent.get(0).contains("SaveReplayBuffer"));
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/c/r.mp4\"}}}");
		assertEquals(List.of("/c/r.mp4|a", "/c/r.mp4|null"), got);
		// A late one in the window gets the same file; a second broadcast is not ours.
		obs.save("b");
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/c/x.mp4\"}}}");
		assertEquals(List.of("/c/r.mp4|a", "/c/r.mp4|null", "/c/r.mp4|b"), got);
		assertEquals(1, sent.size());

		obs.onMessage(ws, "{\"op\":7,\"d\":{\"requestType\":\"GetReplayBufferStatus\",\"requestId\":\"a\",\"responseData\":{\"outputActive\":false}}}");
		assertEquals("Anvil clips: OBS replay buffer is off", ObsClips.warn);
		assertTrue("starts the buffer on connect", sent.get(1).contains("StartReplayBuffer"));
		obs.onMessage(ws, "{\"op\":7,\"d\":{\"requestType\":\"StartReplayBuffer\",\"requestStatus\":{\"result\":false,\"code\":604}}}");
		assertEquals("Anvil clips: turn on Replay Buffer in OBS (Settings, Output)", ObsClips.warn);
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":false}}}");
		assertEquals("a stop the player made is not undone", 2, sent.size());
		obs.onMessage(ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":true}}}");
		assertNull(ObsClips.warn);
		obs.close();
	}

	static WebSocket fake(List<String> sent)
	{
		return (WebSocket) Proxy.newProxyInstance(ObsClipsTest.class.getClassLoader(), new Class<?>[]{WebSocket.class},
			(p, m, a) -> {
				if (m.getName().equals("send")) sent.add((String) a[0]);
				return m.getReturnType() == boolean.class ? true : null;
			});
	}

	static String res(String type, String id, boolean ok, String data)
	{
		return "{\"op\":7,\"d\":{\"requestType\":\"" + type + "\",\"requestId\":\"" + id + "\",\"requestStatus\":{\"result\":" + ok + ",\"code\":" + (ok ? 100 : 605) + "},\"responseData\":" + data + "}}";
	}

	/** Connected and identified, the inputs listed: "Game" captures Bob2's client, "RL" ours (Bob). */
	@Test
	public void mainBufferAsksOnceThenRecordsIntoOurFolderAndKeepsTheirs()
	{
		List<String> sent = new ArrayList<>(), kept = new ArrayList<>();
		int[] asked = {0};
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.ws = fake(sent);
		obs.dir = "C:\\rl\\anvil\\clips";
		obs.offer = () -> asked[0]++;
		List<String> said = new ArrayList<>();
		obs.say = said::add;
		obs.keep = kept::add;
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, "{\"op\":2,\"d\":{}}");
		assertTrue(sent.get(sent.size() - 1).contains("\"parameterName\":\"Mode\""));
		obs.onMessage(obs.ws, res("GetProfileParameter", "m", true, "{\"parameterValue\":\"Advanced\"}"));
		assertTrue(sent.get(sent.size() - 1).contains("\"parameterName\":\"RecFilePath\""));
		// Already ours (OBS's slashes): nothing asked, nothing kept.
		obs.onMessage(obs.ws, res("GetProfileParameter", "p", true, "{\"parameterValue\":\"C:/rl/anvil/clips/obs/\"}"));
		assertEquals(0, asked[0]);
		// Elsewhere, not yet allowed: asked, OBS left alone.
		int n = sent.size();
		obs.onMessage(obs.ws, res("GetProfileParameter", "p", true, "{\"parameterValue\":\"D:/Videos\"}"));
		assertEquals(1, asked[0]);
		assertEquals(n, sent.size());
		assertEquals("said at once, not at the first clip", 1, said.size());
		// Allowed: theirs kept, ours set, the buffer cycled so OBS takes it.
		obs.handle = true;
		obs.onMessage(obs.ws, res("GetProfileParameter", "p", true, "{\"parameterValue\":\"D:/Videos\"}"));
		assertEquals(List.of("D:/Videos"), kept);
		assertTrue(sent.get(n).contains("SetProfileParameter") && sent.get(n).contains("clips\\\\obs"));
		assertTrue(sent.get(n + 1).contains("StopReplayBuffer"));
		int m = sent.size();
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":false,\"outputState\":\"OBS_WEBSOCKET_OUTPUT_STOPPING\"}}}");
		assertEquals("not while it's still stopping", m, sent.size());
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, res("GetReplayBufferStatus", "c", true, "{\"outputActive\":false}"));
		assertTrue(sent.get(sent.size() - 1).contains("StartReplayBuffer"));
		obs.onMessage(obs.ws, res("StartReplayBuffer", "z", true, "{}"));
		// Closing: theirs back.
		obs.theirs = "D:/Videos";
		obs.restore();
		assertTrue(sent.get(sent.size() - 2).contains("\"parameterValue\":\"D:/Videos\""));
		assertTrue("the buffer we started is stopped", sent.get(sent.size() - 1).contains("StopReplayBuffer"));
		obs.close();
	}

	@Test
	public void mainBufferSaysOnceWhenOurClientIsNotInTheLiveScene()
	{
		List<String> sent = new ArrayList<>(), said = new ArrayList<>();
		ObsClips obs = identified(sent, new ArrayList<>(), false);
		obs.say = said::add;
		assertTrue(sent.get(sent.size() - 1).contains("GetSourceActive") && sent.get(sent.size() - 1).contains("\"requestId\":\"w\""));
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":false}"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"CurrentProgramSceneChanged\",\"eventData\":{}}}");
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":false}"));
		assertEquals("said once, not on every look", 1, said.size());
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":true}"));
		obs.onMessage(obs.ws, res("GetSourceActive", "w", true, "{\"videoActive\":false}"));
		assertEquals("and again after it was shown", 2, said.size());
		int n = sent.size();
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"SceneItemEnableStateChanged\",\"eventData\":{}}}");
		assertTrue("hiding or showing a source looks again", sent.size() == n + 1 && sent.get(n).contains("GetSourceActive"));
		assertNull("a look never saves", obs.batch);
		obs.close();
	}

	@Test
	public void perWindowTurnedOffChecksTheMainBuffersFolderAndStopsOurFilter()
	{
		List<String> sent = new ArrayList<>();
		ObsClips obs = identified(sent, new ArrayList<>(), true);
		obs.dir = "/rl/clips";
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		String all = String.join("\n", sent.subList(sent.size() - 3, sent.size()));
		assertTrue(all, all.contains("replay_buffer_stop") && all.contains("\"parameterName\":\"Mode\"") && all.contains("GetSourceActive"));
		obs.close();
	}

	@Test
	public void aFolderChangeRestartsTheBufferOnlyOnALookAndUntilItIsReallyRunning()
	{
		List<String> sent = new ArrayList<>();
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.ws = fake(sent);
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		obs.up = true;
		obs.key = new String[]{"SimpleOutput", "FilePath"};
		obs.point(obs.ws, "/rl/clips/obs");
		assertTrue(sent.get(sent.size() - 1).contains("StopReplayBuffer"));
		// OBS's stopped event: no start then (OBS would answer ok and ignore it).
		int n = sent.size();
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":false,\"outputState\":\"OBS_WEBSOCKET_OUTPUT_STOPPED\"}}}");
		assertEquals(n, sent.size());
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		assertTrue("looks while restarting", sent.get(sent.size() - 1).contains("\"requestId\":\"c\""));
		obs.onMessage(obs.ws, res("GetReplayBufferStatus", "c", true, "{\"outputActive\":false}"));
		assertTrue(sent.get(sent.size() - 1).contains("StartReplayBuffer"));
		// Answered ok but ignored: the next look finds it off and starts it again.
		obs.onMessage(obs.ws, res("StartReplayBuffer", "z", true, "{}"));
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, res("GetReplayBufferStatus", "c", true, "{\"outputActive\":false}"));
		assertTrue("tried again", sent.get(sent.size() - 1).contains("StartReplayBuffer"));
		obs.onMessage(obs.ws, res("StartReplayBuffer", "z", true, "{}"));
		// Running: done, no more looks.
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, res("GetReplayBufferStatus", "c", true, "{\"outputActive\":true}"));
		n = sent.size();
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		assertEquals(n, sent.size());
		obs.close();
	}



	static ObsClips identified(List<String> sent, List<String> got, boolean perWin)
	{
		ObsClips obs = new ObsClips(null, (path, token) -> got.add(path + "|" + token));
		obs.ws = fake(sent);
		obs.tick(true, perWin, "Bob", "localhost", 4455, "");
		obs.onMessage(obs.ws, "{\"op\":2,\"d\":{}}");
		assertTrue(sent.get(0).contains("GetInputList"));
		obs.onMessage(obs.ws, res("GetInputList", "a", true, "{\"inputs\":[{\"inputName\":\"Game\"},{\"inputName\":\"RL\"},{\"inputName\":\"Mic\"}]}"));
		assertTrue(sent.get(2).contains("\"requestType\":\"GetInputSettings\"") && sent.get(2).contains("\"inputName\":\"Game\""));
		obs.onMessage(obs.ws, res("GetInputSettings", "Game", true, "{\"inputSettings\":{\"window\":\"RuneLite - Bob2:SunAwtFrame:java.exe\"}}"));
		obs.onMessage(obs.ws, res("GetInputSettings", "Mic", true, "{\"inputSettings\":{\"device_id\":\"default\"}}"));
		assertNull(obs.src);
		obs.onMessage(obs.ws, res("GetInputSettings", "RL", true, "{\"inputSettings\":{\"capture_window\":\"123\\r\\nRuneLite - Bob\\r\\nRuneLite\"}}"));
		assertEquals("RL", obs.src);
		return obs;
	}

	@Test
	public void perWindowSavesOurSourceRecordBufferAndTakesOnlyOurFile()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		ObsClips obs = identified(sent, got, true);
		String f = sent.get(sent.size() - 3);
		assertTrue(sent.get(sent.size() - 2).contains("SetSourceFilterSettings"));
		String r = sent.get(sent.size() - 1);
		assertTrue(r, r.contains("\"replay_buffer_start\"") && r.contains("\"stop_existing\":true") && r.contains("\"requestId\":\"r\""));
		assertTrue(f, f.contains("CreateSourceFilter") && f.contains("\"sourceName\":\"RL\"") && f.contains("source_record_filter") && f.contains("\"replay_buffer\":true"));
		obs.onMessage(obs.ws, res("CreateSourceFilter", "a", false, "{}").replace("605", "601"));
		assertFalse("already there is fine", obs.noSR);
		obs.dir = "/clips"; obs.root = Filepath.Unchecked.getRooted(java.nio.file.Paths.get("/clips"));
		obs.save("t");
		String v = sent.get(sent.size() - 1);
		assertTrue(v, v.contains("CallVendorRequest") && v.contains("\"vendorName\":\"source-record\"") && v.contains("\"requestType\":\"replay_buffer_save\"") && v.contains("{\"source\":\"RL\",\"filter\":\"Anvil clips\"}"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/main.mp4\"}}}");
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"VendorEvent\",\"eventData\":{\"vendorName\":\"source-record\",\"eventType\":\"replay_buffer_saved\",\"eventData\":{\"path\":\"/other.mp4\",\"filter\":\"Anvil clips\",\"source\":\"Game\"}}}}");
		assertEquals(List.of(), got);
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"VendorEvent\",\"eventData\":{\"vendorName\":\"source-record\",\"eventType\":\"replay_buffer_saved\",\"eventData\":{\"path\":\"/elsewhere/rl.mp4\",\"filter\":\"Anvil clips\",\"source\":\"RL\"}}}}");
		assertEquals("outside our folder: not taken", List.of(), got);
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"VendorEvent\",\"eventData\":{\"vendorName\":\"source-record\",\"eventType\":\"replay_buffer_saved\",\"eventData\":{\"path\":\"/clips/Bob/rl.mp4\",\"filter\":\"Anvil clips\",\"source\":\"RL\"}}}}");
		assertEquals(List.of("/clips/Bob/rl.mp4|t"), got);

		// A failed vendor request falls back to the main buffer, checked live first.
		obs.batch = null;
		obs.save("u");
		obs.onMessage(obs.ws, res("CallVendorRequest", "a", false, "{}"));
		assertTrue(sent.get(sent.size() - 1).contains("GetSourceActive"));
		obs.close();
	}

	@Test
	public void fallbackSkipsTheSaveWhenOurClientIsNotLive()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		ObsClips obs = identified(sent, got, false);
		obs.dir = "/c"; obs.root = Filepath.Unchecked.getRooted(java.nio.file.Paths.get("/c"));
		int n = sent.size();
		obs.save("t");
		String q = sent.get(n);
		assertTrue(q, q.contains("GetSourceActive") && q.contains("\"sourceName\":\"RL\""));
		obs.onMessage(obs.ws, res("GetSourceActive", "a", true, "{\"videoActive\":false,\"videoShowing\":true}"));
		assertEquals("nothing saved", n + 1, sent.size());
		assertNull(obs.batch);
		obs.save("u");
		obs.onMessage(obs.ws, res("GetSourceActive", "a", true, "{\"videoActive\":true,\"videoShowing\":true}"));
		assertTrue(sent.get(sent.size() - 1).contains("SaveReplayBuffer"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferSaved\",\"eventData\":{\"savedReplayPath\":\"/c/main.mp4\"}}}");
		assertEquals(List.of("/c/main.mp4|u"), got);
		// Another character logs in: find our input again.
		obs.tick(true, false, "Carl", "localhost", 4455, "");
		assertNull(obs.src);
		assertTrue(sent.get(sent.size() - 1).contains("GetInputList"));
		obs.close();
	}

	@Test
	public void noSourceRecordWarnsAndClipsTheMainBuffer()
	{
		List<String> sent = new ArrayList<>(), got = new ArrayList<>();
		ObsClips obs = identified(sent, got, true);
		ObsClips.warn = null;
		obs.onMessage(obs.ws, res("CreateSourceFilter", "a", false, "{}").replace("605", "607"));
		assertTrue(obs.noSR);
		assertEquals(ObsClips.SR, ObsClips.warn);
		obs.save("t");
		assertTrue(sent.get(sent.size() - 1).contains("GetSourceActive"));
		obs.onMessage(obs.ws, "{\"op\":5,\"d\":{\"eventType\":\"ReplayBufferStateChanged\",\"eventData\":{\"outputActive\":true}}}");
		assertEquals("the buffer turning on keeps it", ObsClips.SR, ObsClips.warn);
		obs.close();
	}

	@Test
	public void turningPerWindowOffClearsTheSourceRecordWarning()
	{
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.nextTry = Long.MAX_VALUE; // no connection attempt
		ObsClips.warn = ObsClips.SR;
		obs.tick(true, true, "Bob", "localhost", 4455, "");
		assertEquals(ObsClips.SR, ObsClips.warn);
		obs.tick(true, false, "Bob", "localhost", 4455, "");
		assertNull(ObsClips.warn);
		obs.close();
	}

	@Test
	public void theFilterSavesIntoThisMachinesClipsFolderPerCharacter()
	{
		List<String> sent = new ArrayList<>(), made = new ArrayList<>();
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.ws = (WebSocket) java.lang.reflect.Proxy.newProxyInstance(WebSocket.class.getClassLoader(), new Class<?>[]{WebSocket.class},
			(p, m, a) -> {
				if (m.getName().equals("send")) sent.add((String) a[0]);
				return m.getReturnType() == boolean.class ? true : null;
			});
		obs.perWin = true;
		obs.name = "Bob Two";
		obs.dir = "/home/x/.runelite/anvil/clips"; obs.root = Filepath.Unchecked.getRooted(java.nio.file.Paths.get("/home/x/.runelite/anvil/clips"));
		obs.mk = made::add;
		obs.filter(obs.ws, "RL");
		assertEquals(List.of("Bob Two"), made);
		assertEquals(3, sent.size());
		for (var s : sent.subList(0, 2)) assertTrue(s, s.contains("\"path\":\"/home/x/.runelite/anvil/clips" + java.io.File.separator + "Bob Two\"") && s.contains("\"record_mode\":0"));
		assertTrue(obs.ours("/home/x/.runelite/anvil/clips/Bob Two/a.mp4"));
		assertFalse(obs.ours("/home/x/.runelite/anvil/clips/../../x.mp4"));
		assertFalse(obs.ours("/home/x/.runelite/anvil/clipsX/a.mp4"));
		assertFalse(obs.ours(null));
		obs.dir = "C:\\Users\\x\\.runelite\\anvil\\clips";
		assertTrue("OBS's forward slashes, another case", obs.ours("c:/users/x/.runelite/anvil/clips/Bob/a.mp4"));
		assertFalse(obs.ours("C:/Users/x/.runelite/anvil/clips/../x.mp4"));
	}

	@Test
	public void aMissingHostOrPasswordSaysWhichNotJustUnreachable()
	{
		ObsClips obs = new ObsClips(null, (p, t) -> {});
		obs.tick(true, false, "Bob", " ", 4455, "");
		assertEquals("Anvil clips: set the OBS host in RuneLite (Anvil, Clips (OBS))", ObsClips.warn);
		List<String> sent = new ArrayList<>();
		WebSocket ws = (WebSocket) Proxy.newProxyInstance(WebSocket.class.getClassLoader(), new Class<?>[]{WebSocket.class},
			(p, m, a) -> {
				if (m.getName().equals("send")) sent.add((String) a[0]);
				return m.getReturnType() == boolean.class ? true : null;
			});
		obs.ws = ws;
		obs.pw = "";
		obs.onMessage(ws, "{\"op\":0,\"d\":{\"rpcVersion\":1,\"authentication\":{\"salt\":\"s\",\"challenge\":\"c\"}}}");
		assertEquals("Anvil clips: OBS has a password, put it in RuneLite (Anvil, Clips (OBS))", ObsClips.warn);
		assertTrue("no Identify sent", sent.isEmpty());
		assertNull(obs.ws);
		obs.close();
	}
}
