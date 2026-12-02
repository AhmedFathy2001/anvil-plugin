package com.anvil;

import static org.junit.Assert.assertEquals;

import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import javax.swing.ImageIcon;
import okhttp3.OkHttpClient;
import org.junit.Test;

public class ThumbCacheTest
{
	@Test
	public void animatedPicturesStayAtEightEvenBehindStills()
	{
		var thumbs = new BingoApiClient(new Gson(), new OkHttpClient()).thumbs;
		var img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
		// Stills first, the order that let GIFs evict them instead of each other.
		for (int i = 0; i < 40; i++) thumbs.put("s" + i, new ImageIcon(img));
		for (int i = 0; i < 30; i++) thumbs.put("g" + i, new GifIcon(new BufferedImage[]{img, img}, new int[]{100, 200}));
		long gifs = thumbs.values().stream().filter(v -> v instanceof GifIcon).count();
		assertEquals(8, gifs);
		assertEquals("the newest eight", true, thumbs.containsKey("g29") && !thumbs.containsKey("g21"));
	}
}
