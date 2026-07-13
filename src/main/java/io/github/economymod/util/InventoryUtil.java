package io.github.economymod.util;

import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;

/**
 * Minimal inventory helpers used by chest shops and the market.
 * Matching is by item type + components (NBT-aware) via ItemStack.areItemsAndComponentsEqual.
 */
public final class InventoryUtil {
    private InventoryUtil() {
    }

    public static int count(Inventory inv, ItemStack sample) {
        int total = 0;
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty() && ItemStack.areItemsAndComponentsEqual(s, sample)) {
                total += s.getCount();
            }
        }
        return total;
    }

    /** Remove up to {@code amount} matching items and return them as a single stack. */
    public static ItemStack extract(Inventory inv, ItemStack sample, int amount) {
        ItemStack out = sample.copy();
        out.setCount(0);
        int remaining = amount;
        for (int i = 0; i < inv.size() && remaining > 0; i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty() && ItemStack.areItemsAndComponentsEqual(s, sample)) {
                int take = Math.min(s.getCount(), remaining);
                s.decrement(take);
                out.increment(take);
                remaining -= take;
            }
        }
        if (out.getCount() <= 0) return ItemStack.EMPTY;
        return out;
    }

    /** Insert a stack, returning whatever did not fit (EMPTY if fully inserted). */
    public static ItemStack insert(Inventory inv, ItemStack stack) {
        ItemStack remaining = stack.copy();
        // Top up existing matching slots first.
        for (int i = 0; i < inv.size() && !remaining.isEmpty(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty() && ItemStack.areItemsAndComponentsEqual(s, remaining) && s.getCount() < s.getMaxCount()) {
                int space = s.getMaxCount() - s.getCount();
                int move = Math.min(space, remaining.getCount());
                s.increment(move);
                remaining.decrement(move);
            }
        }
        // Then empty slots.
        for (int i = 0; i < inv.size() && !remaining.isEmpty(); i++) {
            if (inv.getStack(i).isEmpty()) {
                int move = Math.min(remaining.getCount(), remaining.getMaxCount());
                inv.setStack(i, remaining.split(move));
            }
        }
        return remaining;
    }

    /** First non-empty stack in the inventory, or EMPTY. */
    public static ItemStack firstStack(Inventory inv) {
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty()) return s;
        }
        return ItemStack.EMPTY;
    }
}
