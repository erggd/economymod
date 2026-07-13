package io.github.economymod.mixin;

import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Sign-edit capture — currently unused (chat-based shop creation replaced sign-based).
 * Kept as a stub in case future features need sign interaction.
 */
@Mixin(ServerPlayNetworkHandler.class)
public abstract class ServerPlayNetworkHandlerMixin {
    @Shadow
    public ServerPlayerEntity player;

    @Inject(method = "onSignUpdate", at = @At("RETURN"))
    private void onSignUpdate(UpdateSignC2SPacket packet, List<?> lines, CallbackInfo ci) {
        // No-op: shop creation is now fully chat-based (no signs).
    }
}
