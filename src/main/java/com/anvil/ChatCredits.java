package com.anvil;

import java.util.*;
import net.runelite.client.game.*;

/**
 * Items a chat line already credited, held until the loot event for the same acquisition turns up.
 *
 * <p>A raid announces its unique the moment the raid ends ("You received a drop: Dexterous prayer
 * scroll (Chambers of Xeric)") and the drop path credits it then; the chest's loot event only fires
 * when the player opens it, minutes later — far outside the 3s per-tile window — and used to credit
 * the same item a second time. Each chat credit now cancels exactly one later loot copy of the item.
 */
class ChatCredits {
	/** Long enough to sit in the raid lobby before opening the chest. */
	static final long WINDOW_MS = 30 * 60_000;

	/** itemId → {quantity still owed, when it was credited}. */
	Map<Integer, long[]> owed = new HashMap<>();
	/** itemId → {quantity a claim just absorbed, when}: one drop reaches here several times (ServerNpcLoot,
	 *  NpcLootReceived, LootReceived, the clan's "received a drop" line), and every repeat must be absorbed,
	 *  not only the first (a new clog-slot Obsidian cape counted twice). */
	Map<Integer, long[]> spent = new HashMap<>();

	synchronized void note(Collection<ItemStack> credited, long now) {
		for (var s : credited) {
			var o = owed.get(s.getId());
			var qty = o == null || now - o[1] > WINDOW_MS ? s.getQuantity()
				: now - o[1] <= 10_000 /* SAME_DROP_MS */ ? Math.max(o[0], s.getQuantity())
				: o[0] + s.getQuantity();
			owed.put(s.getId(), new long[]{qty, now});
		}
	}

	/** {@code items} less whatever a chat line already credited; consumes those claims. */
	synchronized List<ItemStack> unclaimed(Collection<ItemStack> items, long now) {
		owed.values().removeIf(o -> now - o[1] > WINDOW_MS);
		spent.values().removeIf(sp -> now - sp[1] > 10_000 /* SAME_DROP_MS */);
		var out = new ArrayList<ItemStack>(items.size());
		for (var s : items) {
			var o = owed.get(s.getId());
			int left = s.getQuantity();
			var sp = spent.get(s.getId());
			if (o != null) {
				int take = (int) Math.min(o[0], left);
				left -= take;
				o[0] -= take;
				if (o[0] <= 0) owed.remove(s.getId());
				spent.put(s.getId(), new long[]{take, now});
			} else if (sp != null) left -= (int) Math.min(sp[0], left);
			if (left > 0) out.add(left == s.getQuantity() ? s : new ItemStack(s.getId(), left));
		}
		return out;
	}
}
