package io.github.economymod.mixin;

import io.github.economymod.EconomyMod;
import io.github.economymod.shop.ChestShopManager;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import net.minecraft.world.explosion.Explosion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Makes chest-shop blocks immune to every explosion source (TNT, TNT minecart,
 * creeper, end crystal, respawn anchor, bed/skull in the nether/end, wither, …).
 *
 * Why we hook {@link Explosion#affectedBlocks} instead of
 * {@code ExplosionBehavior#canDestroyBlock}: vanilla routes entity-caused
 * explosions (end crystal, creeper, TNT entity, TNT minecart, …) through a
 * *subclass* of {@code ExplosionBehavior} (e.g. {@code EntityExplosionBehavior})
 * whose {@code canDestroyBlock} is overridden. A mixin on the base class
 * therefore does NOT intercept those. {@code affectedBlocks} is the single list
 * that {@code Explosion#affectWorld} consumes to actually remove blocks, so
 * filtering it here is independent of which behavior class was chosen and is
 * guaranteed to cover all explosion sources — including TNT minecarts, which
 * call {@code World.createExplosion(...)} just like every other source.
 *
 * We hook BOTH {@code collectBlocksAndDamageEntities} (RETURN) and
 * {@code affectWorld} (HEAD) as defence-in-depth, and we protect BOTH halves of
 * a double-chest shop (only the half the player clicked is registered, but the
 * partner half must be protected too or the double chest collapses).
 */
@Mixin(Explosion.class)
public abstract class ExplosionMixin {

    @Accessor("world")
    abstract World economymod_getWorld();

    @Accessor("affectedBlocks")
    abstract ObjectArrayList<BlockPos> economymod_getAffectedBlocks();

    @Inject(method = "collectBlocksAndDamageEntities", at = @At("RETURN"))
    private void economymod_protectOnCollect(CallbackInfo ci) {
        protect();
    }

    @Inject(method = "affectWorld", at = @At("HEAD"))
    private void economymod_protectOnAffect(boolean doItemDrops, CallbackInfo ci) {
        protect();
    }

    private void protect() {
        World world = economymod_getWorld();
        if (world == null) return;
        ObjectArrayList<BlockPos> blocks = economymod_getAffectedBlocks();
        if (blocks == null || blocks.isEmpty()) return;

        int before = blocks.size();
        blocks.removeIf(pos -> {
            BlockState state = world.getBlockState(pos);
            if (!(state.getBlock() instanceof ChestBlock)) return false;
            // This half is itself a registered shop chest → protect it.
            if (ChestShopManager.INSTANCE.get(world, pos) != null) return true;
            // This half is NOT a shop, but it is the partner half of a double
            // chest whose OTHER half is a shop → protect it so the double chest
            // does not collapse when its shop half survives.
            BlockPos partner = findDoubleChestPartner(world, pos, state);
            return partner != null && ChestShopManager.INSTANCE.get(world, partner) != null;
        });

        int removed = before - blocks.size();
        if (removed > 0 && EconomyMod.LOGGER != null) {
            EconomyMod.LOGGER.info("[EconomyMod] 防爆: 在本次爆炸中保护了 {} 个箱子商店方块", removed);
        }
    }

    /** Returns the adjacent chest that forms a double chest with the chest at {@code pos}, or null. */
    private static BlockPos findDoubleChestPartner(World world, BlockPos pos, BlockState state) {
        Direction facing = ChestBlock.getFacing(state);
        for (Direction side : Direction.Type.HORIZONTAL) {
            // The partner of a double chest lies perpendicular to the chest's facing.
            if (side == facing || side == facing.getOpposite()) continue;
            BlockPos n = pos.offset(side);
            BlockState ns = world.getBlockState(n);
            if (ns.getBlock() instanceof ChestBlock && ChestBlock.getFacing(ns) == facing) {
                return n;
            }
        }
        return null;
    }
}
