package com.anvil;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class OptimisticProgressTest
{
	@Test
	public void aLocalKillShowsBeforeTheSiteHasIt()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.raise(7, 41, 0);
		assertEquals(41, p.apply(7, 40, 1_000));
	}

	@Test
	public void aConfigRefreshThatLandsBeforeThePushDoesNotWindItBack()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.add(7, 40, 2, 0);
		// The poll still says 40: the push hasn't landed.
		assertEquals(42, p.apply(7, 40, 5_000));
		assertEquals(42, p.apply(7, 40, 10_000));
	}

	@Test
	public void gainsStackOnTheFloorNotOnTheStaleSiteCount()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.add(7, 100, 1, 0);
		p.add(7, 100, 1, 1_000);
		assertEquals(102, p.apply(7, 100, 2_000));
	}

	@Test
	public void theSiteCatchingUpRetiresTheFloor()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.raise(7, 42, 0);
		assertEquals(45, p.apply(7, 45, 1_000)); // a teammate's kills landed too
		assertEquals(30, p.apply(7, 30, 2_000)); // gone: the site's number rules again
	}

	@Test
	public void aFloorTheSiteNeverReachesExpires()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.raise(7, 42, 0);
		assertEquals(40, p.apply(7, 40, OptimisticProgress.TTL_MS + 1));
	}

	@Test
	public void aFailedPushClearsItsFloor()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.raise(7, 42, 0);
		p.clear(7);
		assertEquals(40, p.apply(7, 40, 1_000));
	}

	@Test
	public void readingTheFloorNeverConsumesIt()
	{
		// The panel holds a count that already includes the floor. Handing that to apply() as the
		// site's would read as "caught up", drop the floor, and wind the tile back on the next poll.
		OptimisticProgress p = new OptimisticProgress();
		p.add(7, 100, 5, 0);
		assertEquals(105, p.floor(7, 1_000));
		assertEquals(105, p.floor(7, 2_000));
		assertEquals(105, p.apply(7, 100, 3_000));       // the site still says 100
		assertEquals(0, p.floor(7, OptimisticProgress.TTL_MS + 1));
		assertEquals(0, p.floor(8, 0));
	}

	@Test
	public void aTeammatesPushedCountIsWhatOurNextGainBuildsOn()
	{
		OptimisticProgress o = new OptimisticProgress();
		o.add(7, 1_000, 10, 0); // ours: 1,010 while the config still says 1,000
		assertEquals(1_500, o.apply(7, 1_500, 1)); // a teammate's push puts the tile at 1,500
		o.add(7, 1_000, 10, 2); // our next gain, the config's count still the old one
		assertEquals("moves on from what's shown, not from the old count", 1_510, o.apply(7, 1_500, 3));
	}

	@Test
	public void virtualAltGoalIdsHoldAFloorToo()
	{
		// An either/or goal's entry carries a negative virtual tileId; its local count must still show.
		OptimisticProgress p = new OptimisticProgress();
		p.add(-96, 37, 1, 0);
		assertEquals(38, p.apply(-96, 37, 1_000));
		assertEquals(38, p.floor(-96, 1_000));
		p.raise(0, 5, 0); // 0 is still "no tile"
		assertEquals(0, p.floor(0, 1_000));
	}

	@Test
	public void aLowerSiteCountWinsAndDropsTheFloor()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.seen(7, 5);
		p.add(7, 5, 3, 0);
		org.junit.Assert.assertEquals(8, p.apply(7, 5, 1));
		// A staff member deleted submissions: the site now says 2.
		org.junit.Assert.assertEquals(2, p.apply(7, 2, 2));
		// The next gain builds on 2, not on the old high mark.
		p.add(7, 2, 1, 3);
		org.junit.Assert.assertEquals(3, p.apply(7, 2, 4));
		// Cleared all the way to zero counts too.
		org.junit.Assert.assertEquals(0, p.apply(7, 0, 5));
	}

	@Test
	public void aDroppedCountAsksForARedrawOnceAndARiseDoesNot()
	{
		OptimisticProgress p = new OptimisticProgress();
		int[] redraws = {0};
		p.onDrop(() -> redraws[0]++);
		p.seen(4, 3);
		p.seen(4, 5);
		org.junit.Assert.assertEquals("rises are quiet", 0, redraws[0]);
		p.seen(4, 1);
		org.junit.Assert.assertEquals(1, redraws[0]);
		p.seen(4, 1);
		org.junit.Assert.assertEquals("the same low number again is quiet", 1, redraws[0]);
	}

	@Test
	public void teammatesLiveGainsLastUntilTheNextSavedCount()
	{
		OptimisticProgress p = new OptimisticProgress();
		p.seen(7, 15);
		p.relay(7, 15, 3, 0);
		p.relay(7, 15, 3, 100);
		assertEquals(21, p.apply(7, 15, 200));
		assertEquals(21, p.shown(7, 200));
		assertEquals("credits never build on what teammates relayed", 0, p.floor(7, 200));
		// The saved count catches up: the live part goes, nothing is counted twice.
		assertEquals(21, p.apply(7, 21, 300));
		assertEquals(0, p.shown(7, 300));
		assertEquals(24, p.apply(7, 24, 400));
	}
}
