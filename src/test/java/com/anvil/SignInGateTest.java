package com.anvil;

import com.google.gson.Gson;
import okhttp3.OkHttpClient;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * When the plugin is allowed to reach the network, and when it offers to sign in.
 *
 * The site is fixed (BingoApiClient.CANONICAL_SITE). What this pins is the explicit sign-in gate: an
 * install nobody signs into contacts nothing. The client only takes the address once it holds a
 * token, every poll bails on an empty address, and sign-in itself (run before a token exists) goes to
 * the constant directly on an explicit click.
 */
public class SignInGateTest
{
	private BingoApiClient client()
	{
		return new BingoApiClient(new Gson(), new OkHttpClient());
	}

	@Test
	public void aFreshInstallKnowsNoSite()
	{
		// Nothing configured: no address, so nothing to call.
		assertEquals("", client().getApiUrl());
	}

	@Test
	public void signInIsOfferedBeforeASiteIsKnown()
	{
		// It used to require a URL, which hid the button that would have configured them behind the
		// configuration it was meant to perform.
		BingoApiClient c = client();
		assertTrue("a fresh install is offered the way in", c.signInDue());
	}

	@Test
	public void signInStopsBeingOfferedOnceThereIsAToken()
	{
		BingoApiClient c = client();
		c.configure("tok");
		assertFalse(c.signInDue());
		assertEquals("signed in: talking to the one site", BingoApiClient.CANONICAL_SITE, c.getApiUrl());
	}

	@Test
	public void signingOutTakesTheAddressAway()
	{
		BingoApiClient c = client();
		c.configure("tok");
		c.configure("");
		assertTrue(c.signInDue());
		assertEquals("no token, no address — nothing polls", "", c.getApiUrl());
		c.configure("   ");
		assertEquals("blank is no token", "", c.getApiUrl());
	}

	@Test
	public void signInGoesToTheFixedSiteBeforeThereIsAToken()
	{
		assertEquals("https://anvilosrs.com/api/plugin/auth/start", BingoApiClient.authUrl("/api/plugin/auth/start"));
	}

	@Test
	public void theCanonicalSiteIsAnAbsoluteHttpsAddress()
	{
		// Every request URL is built by appending a path to it, so a trailing slash would double up.
		assertEquals("https://anvilosrs.com", BingoApiClient.CANONICAL_SITE);
		assertTrue(BingoApiClient.CANONICAL_SITE.startsWith("https://"));
		assertFalse(BingoApiClient.CANONICAL_SITE.endsWith("/"));
	}

	@Test
	public void thePushSocketDialsTheSitesPushSubdomainAndNothingElse()
	{
		// No DNS: the socket fails at once and nothing leaves the test; only the address it chose matters.
		BingoApiClient c = new BingoApiClient(new Gson(), new OkHttpClient.Builder().dns(h -> { throw new java.net.UnknownHostException(h); }).build());
		c.configure("tok");
		okhttp3.WebSocketListener quiet = new okhttp3.WebSocketListener() { };
		assertEquals("anvilosrs.com", c.openPushDirect(false, 0, "", quiet).request().url().host());
		c.pushHost = "push.anvilosrs.com";
		assertEquals("push.anvilosrs.com", c.openPushDirect(false, 0, "", quiet).request().url().host());
		c.pushHost = "evil.example";
		assertEquals("not a subdomain: the site's own", "anvilosrs.com", c.openPushDirect(false, 0, "", quiet).request().url().host());
		c.pushHost = "other.anvilosrs.com";
		assertEquals("only the one pinned host, not any subdomain", "anvilosrs.com", c.openPushDirect(false, 0, "", quiet).request().url().host());
		// The reachability check never dials a host the site named unless it is the pinned one.
		c.pushHost = "evil.example";
		assertFalse(c.pushReachable());
	}
}
