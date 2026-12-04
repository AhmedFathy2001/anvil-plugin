package com.anvil;

import com.google.gson.*;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.*;
import okio.ByteString;
import org.junit.*;

import static org.junit.Assert.*;

public class PushSocketTest
{
	/** A socket that only remembers whether it was closed. */
	private static final class FakeSocket implements WebSocket
	{
		boolean closed;

		@Override public Request request() { return null; }
		@Override public long queueSize() { return 0; }
		@Override public boolean send(String text) { return true; }
		@Override public boolean send(ByteString bytes) { return true; }
		@Override public boolean close(int code, String reason) { closed = true; return true; }
		@Override public void cancel() { closed = true; }
	}

	/** Hands out a ticket (or none) and records every socket it opened. */
	private static final class FakeApi extends BingoApiClient
	{
		final List<FakeSocket> opened = new CopyOnWriteArrayList<>();
		volatile boolean ticketsAvailable = true;
		volatile int ticketsAsked;
		volatile boolean lastFeed;
		volatile int lastRelay;

		FakeApi()
		{
			super(new Gson(), new OkHttpClient());
		}

		@Override
		PushTicket fetchPushTicket(boolean feed, boolean rows, int relay, String fc)
		{
			ticketsAsked++;
			lastFeed = feed;
			lastRelay = relay;
			if (!ticketsAvailable)
			{
				return null;
			}
			PushTicket t = new PushTicket();
			t.url = "wss://anvilosrs.com/api/plugin/push/ws";
			t.ticket = "t" + ticketsAsked;
			return t;
		}

		/** The ticket fetch runs inline, so a test sees its socket as soon as the executor settles. */
		@Override
		public ExecutorService interactiveExecutor()
		{
			return new AbstractExecutorService()
			{
				@Override public void execute(Runnable r) { r.run(); }
				@Override public void shutdown() { }
				@Override public List<Runnable> shutdownNow() { return Collections.emptyList(); }
				@Override public boolean isShutdown() { return false; }
				@Override public boolean isTerminated() { return false; }
				@Override public boolean awaitTermination(long t, TimeUnit u) { return true; }
			};
		}

		@Override
		WebSocket openPushDirect(boolean feed, int relay, String fc, WebSocketListener listener)
		{
			directOpened++;
			lastFeed = feed;
			lastRelay = relay;
			FakeSocket s = new FakeSocket();
			opened.add(s);
			return s;
		}

		volatile int directOpened;

		@Override
		WebSocket openPush(PushTicket ticket, WebSocketListener listener)
		{
			FakeSocket s = new FakeSocket();
			opened.add(s);
			return s;
		}
	}

	private ScheduledExecutorService executor;
	private FakeApi api;
	private PushSocket push;
	private final List<JsonObject> heard = new CopyOnWriteArrayList<>();

	@Before
	public void setUp()
	{
		executor = Executors.newSingleThreadScheduledExecutor();
		api = new FakeApi();
		push = new PushSocket(api, executor, new Gson(), heard::add);
	}

	@After
	public void tearDown()
	{
		executor.shutdownNow();
	}

	private void settle() throws Exception
	{
		executor.submit(() -> { }).get(2, TimeUnit.SECONDS);
	}

	@Test
	public void connectsForAScopeAndGoesLiveOnHello() throws Exception
	{
		push.scope("5:2");
		settle();
		assertEquals(1, api.opened.size());
		assertFalse(push.live());

		push.onMessage(api.opened.get(0), "{\"t\":\"hello\"}");
		assertTrue(push.live());
		// Passed on too: on (re)connecting the plugin checks its Supporter list version (ChatFlairSync).
		assertEquals(1, heard.size());
		assertEquals("hello", heard.get(0).get("t").getAsString());
		push.onMessage(api.opened.get(0), "{\"t\":\"tile\",\"eventId\":5,\"tileId\":9}");
		push.onMessage(api.opened.get(0), "not json");
		assertEquals(2, heard.size());
		assertEquals(9, heard.get(1).get("tileId").getAsInt());
	}

	@Test
	public void aTicketForAnOldScopeIsDropped() throws Exception
	{
		api.ticketsAvailable = false;
		push.scope("5:2:c302#1@");
		settle();
		assertEquals(0, api.opened.size());
		BingoApiClient.PushTicket t = new BingoApiClient.PushTicket();
		t.url = "wss://anvilosrs.com/api/plugin/push/ws";
		t.ticket = "old";
		// Asked before a hop: the scope has moved on, so this ticket opens nothing.
		push.withTicket("5:2:c301#1@", t);
		assertEquals(0, api.opened.size());
		push.withTicket("5:2:c302#1@", t);
		assertEquals(1, api.opened.size());
	}

	@Test
	public void aDirectScopeOpensWithNoTicketFetched() throws Exception
	{
		push.scope("5:2:f:r:d!Redman:c302#77/Redman@");
		settle();
		assertEquals(1, api.directOpened);
		assertEquals("the push server fetches it, not the plugin", 0, api.ticketsAsked);
		assertTrue(api.lastFeed);
		assertEquals(302, api.lastRelay);
		push.onMessage(api.opened.get(0), "{\"t\":\"hello\"}");
		assertTrue(push.live());

		// Another character on the same board: a new scope, so a new socket.
		push.scope("5:2:f:r:d!Bluefin:c302#77/Bluefin@");
		settle();
		assertTrue(api.opened.get(0).closed);
		assertEquals(2, api.directOpened);
	}

	@Test
	public void scopeFlagsAskForFeedAndRelayWorld() throws Exception
	{
		push.scope("0:0:f:r:c302#77");
		settle();
		assertTrue(api.lastFeed);
		assertEquals(302, api.lastRelay);
		push.scope("5:2:r");
		settle();
		assertFalse(api.lastFeed);
		assertEquals(0, api.lastRelay);
	}

	@Test
	public void sameScopeIsANoOpAndANewOneReTickets() throws Exception
	{
		push.scope("5:2");
		push.scope("5:2");
		settle();
		assertEquals(1, api.opened.size());

		push.scope("6:3");
		settle();
		assertTrue("the old board's socket is closed", api.opened.get(0).closed);
		assertEquals(2, api.opened.size());
	}

	@Test
	public void anExpiredTicketReconnectsAtOnce() throws Exception
	{
		push.scope("5:2");
		settle();
		FakeSocket first = api.opened.get(0);
		push.onMessage(first, "{\"t\":\"hello\"}");
		push.helloAt -= 120_000; // up for a while, as a ticket that ran out has been

		push.onClosing(first, 4001, "ticket expired");
		assertFalse(push.live());
		settle();
		assertEquals(2, api.opened.size());
		assertEquals(2, api.ticketsAsked);
	}

	@Test
	public void anExpiryRightAfterHelloBacksOff() throws Exception
	{
		push.scope("5:2");
		settle();
		FakeSocket first = api.opened.get(0);
		push.onMessage(first, "{\"t\":\"hello\"}");

		push.onClosing(first, 4001, "ticket expired");
		settle();
		assertEquals("a site closing every socket at once doesn't get a hot loop", 1, api.opened.size());
	}

	@Test
	public void stoppingClosesAndNeverReconnects() throws Exception
	{
		push.scope("5:2");
		settle();
		push.onMessage(api.opened.get(0), "{\"t\":\"hello\"}");

		push.scope(null);
		assertTrue(api.opened.get(0).closed);
		assertFalse(push.live());
		push.onFailure(api.opened.get(0), new java.io.IOException("gone"), null);
		settle();
		assertEquals(1, api.opened.size());
	}

	@Test
	public void noTicketBacksOffInsteadOfSpinning() throws Exception
	{
		api.ticketsAvailable = false;
		push.scope("5:2");
		settle();
		settle();
		assertEquals("one ask, then a wait of seconds", 1, api.ticketsAsked);
		assertTrue(api.opened.isEmpty());
	}

	@Test
	public void aReplacedSocketIsIgnored() throws Exception
	{
		push.scope("5:2");
		settle();
		FakeSocket old = api.opened.get(0);
		push.scope("6:3");
		settle();

		push.onMessage(old, "{\"t\":\"hello\"}");
		assertFalse(push.live());
		assertTrue(heard.isEmpty());
		push.onFailure(old, new java.io.IOException("late"), null);
		settle();
		assertEquals("a late failure of the old socket doesn't reconnect", 2, api.opened.size());
	}

	/** A direct socket that answers each request it is sent with {@code reply}, or says nothing. */
	private static final class TunnelSocket implements WebSocket
	{
		final List<JsonObject> sent = new CopyOnWriteArrayList<>();
		PushSocket owner;
		java.util.function.Function<JsonObject, String> reply;

		@Override public Request request()
		{
			return new Request.Builder().url("https://anvilosrs.com/api/plugin/push/ws").header("Authorization", "Bearer tok").build();
		}
		@Override public long queueSize() { return 0; }
		@Override public boolean send(String text)
		{
			JsonObject q = new Gson().fromJson(text, JsonObject.class);
			sent.add(q);
			if (reply != null)
			{
				String r = reply.apply(q);
				if (r != null) new Thread(() -> owner.onMessage(this, r)).start();
			}
			return true;
		}
		@Override public boolean send(ByteString bytes) { return true; }
		@Override public boolean close(int code, String reason) { return true; }
		@Override public void cancel() { }
	}

	private static PushSocket tunnelled(TunnelSocket ws, String scope)
	{
		PushSocket p = new PushSocket(null, null, new Gson(), m -> { });
		ws.owner = p;
		p.scope = scope;
		p.socket = ws;
		p.live = true;
		return p;
	}

	@Test
	public void askSendsTheRequestOverTheSocketAndBuildsTheAnswer() throws Exception
	{
		TunnelSocket ws = new TunnelSocket();
		ws.reply = q -> "{\"t\":\"r\",\"i\":" + q.get("i").getAsInt() + ",\"s\":201,\"h\":{\"etag\":\"\\\"e\\\"\",\"content-type\":\"application/json\"},\"b\":\"{\\\"ok\\\":1}\"}";
		PushSocket p = tunnelled(ws, "5:1:r:d:t!Zezima");
		Request r = new Request.Builder().url("https://anvilosrs.com/c/x/api/plugin/facts?y=1")
			.header("Authorization", "Bearer tok").header("X-RSN", "Zezima")
			.post(RequestBody.create(MediaType.parse("application/json"), "{\"kills\":3}")).build();
		Response res = p.ask(r, 2_000);
		assertNotNull(res);
		assertEquals(201, res.code());
		assertEquals("\"e\"", res.header("ETag"));
		assertEquals("{\"ok\":1}", res.body().string());
		JsonObject q = ws.sent.get(0);
		assertEquals("POST", q.get("m").getAsString());
		assertEquals("/c/x/api/plugin/facts?y=1", q.get("p").getAsString());
		assertEquals("{\"kills\":3}", q.get("b").getAsString());
		assertEquals(1, q.get("a").getAsInt());
		assertEquals("Zezima", q.getAsJsonObject("h").get("X-RSN").getAsString());
		assertFalse("the token never rides the message", q.getAsJsonObject("h").has("Authorization"));
	}

	@Test
	public void askLeavesToHttpWhatItCannotOrMustNotCarry() throws Exception
	{
		TunnelSocket ws = new TunnelSocket();
		ws.reply = q -> "{\"t\":\"r\",\"i\":" + q.get("i").getAsInt() + ",\"s\":0}";
		Request get = new Request.Builder().url("https://anvilosrs.com/api/plugin/config").header("Authorization", "Bearer tok").build();
		assertNull("no :t in the scope", tunnelled(ws, "5:1:r:d!Zezima").ask(get, 1_000));
		PushSocket p = tunnelled(ws, "5:1:r:d:t!Zezima");
		assertNull("the server said not made", p.ask(get, 1_000));
		assertNull("another token", p.ask(get.newBuilder().header("Authorization", "Bearer other").build(), 1_000));
		assertNull("another host", p.ask(get.newBuilder().url("https://example.com/api/plugin/config").build(), 1_000));
		Request file = get.newBuilder().post(RequestBody.create(MediaType.parse("image/png"), new byte[] {1})).build();
		assertNull("a file", p.ask(file, 1_000));
		assertEquals("only the two the server answered s:0 were sent", 1, ws.sent.size());
	}

	@Test
	public void aRequestSentOnASocketThatDropsFailsInsteadOfGoingAgain() throws Exception
	{
		TunnelSocket ws = new TunnelSocket();
		PushSocket p = tunnelled(ws, "5:1:r:d:t!Zezima");
		Request post = new Request.Builder().url("https://anvilosrs.com/api/plugin/facts").header("Authorization", "Bearer tok")
			.post(RequestBody.create(MediaType.parse("application/json"), "{}")).build();
		new Thread(() -> {
			while (p.asks.isEmpty()) Thread.yield();
			p.lost();
		}).start();
		try
		{
			p.ask(post, 5_000);
			fail("a sent request must not fall back");
		}
		catch (java.io.IOException expected)
		{
		}
	}

	@Test
	public void aReadOnASocketThatDropsGoesOverHttpInstead() throws Exception
	{
		TunnelSocket ws = new TunnelSocket();
		PushSocket p = tunnelled(ws, "5:1:r:d:t!Zezima");
		Request get = new Request.Builder().url("https://anvilosrs.com/api/plugin/config").header("Authorization", "Bearer tok").build();
		new Thread(() -> {
			while (p.asks.isEmpty()) Thread.yield();
			p.lost();
		}).start();
		assertNull("a read is asked again over HTTP", p.ask(get, 5_000));
	}
}
