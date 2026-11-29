package com.anvil;

import static org.junit.Assert.*;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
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
	public void clipIsOnlyReadFromLoopbackAndOnlyVideo() throws Exception
	{
		File dir = Files.createTempDirectory("obs").toFile();
		File mp4 = new File(dir, "Replay 2026-11-29.MP4");
		Files.write(mp4.toPath(), new byte[]{1, 2, 3});
		File empty = new File(dir, "empty.mkv");
		empty.createNewFile();
		File txt = new File(dir, "notes.txt");
		Files.write(txt.toPath(), new byte[]{1});

		assertEquals(mp4, ObsClips.clip("localhost", mp4.getPath()));
		assertEquals(mp4, ObsClips.clip("127.0.0.1", mp4.getPath()));
		assertEquals(mp4, ObsClips.clip("[::1]", mp4.getPath()));
		assertNull(ObsClips.clip("192.168.1.20", mp4.getPath()));
		assertNull(ObsClips.clip("localhost", empty.getPath()));
		assertNull(ObsClips.clip("localhost", txt.getPath()));
		assertNull(ObsClips.clip("localhost", dir.getPath()));
		assertNull(ObsClips.clip("localhost", new File(dir, "gone.mp4").getPath()));
		mp4.setLastModified(System.currentTimeMillis() - 600_000);
		assertNull(ObsClips.clip("localhost", mp4.getPath()));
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

		obs.onMessage(ws, "{\"op\":7,\"d\":{\"requestType\":\"GetReplayBufferStatus\",\"responseData\":{\"outputActive\":false}}}");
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
}
