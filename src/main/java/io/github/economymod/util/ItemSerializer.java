package io.github.economymod.util;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.nbt.visitor.StringNbtWriter;
import net.minecraft.registry.RegistryWrapper;

/**
 * Convert an ItemStack to/from an SNBT string so it can live inside a JSON file.
 */
public final class ItemSerializer {
    private ItemSerializer() {
    }

    public static String serialize(ItemStack stack, RegistryWrapper.WrapperLookup lookup) {
        return new StringNbtWriter().apply(stack.encode(lookup));
    }

    public static ItemStack deserialize(String snbt, RegistryWrapper.WrapperLookup lookup) {
        if (snbt == null || snbt.isEmpty()) return ItemStack.EMPTY;
        try {
            NbtCompound tag = StringNbtReader.parse(snbt);
            return ItemStack.fromNbtOrEmpty(lookup, tag);
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }
}
