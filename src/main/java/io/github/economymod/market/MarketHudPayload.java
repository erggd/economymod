package io.github.economymod.market;

import io.github.economymod.EconomyMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * Custom S2C payload carrying the global-market snapshot (JSON of MarketHudData)
 * from the server to clients that have the mod installed.
 */
public record MarketHudPayload(String json) implements CustomPayload {
    public static final CustomPayload.Id<MarketHudPayload> ID =
            new CustomPayload.Id<>(Identifier.of(EconomyMod.MOD_ID, "market_hud"));

    public static final PacketCodec<RegistryByteBuf, MarketHudPayload> CODEC = PacketCodec.of(
            (MarketHudPayload value, RegistryByteBuf buf) -> buf.writeString(value.json()),
            (RegistryByteBuf buf) -> new MarketHudPayload(buf.readString())
    );

    /** Register the S2C payload type. Call on BOTH sides (server sends, client receives). */
    public static void register() {
        // Idempotent: in singleplayer the integrated server fires SERVER_STARTING
        // (and thus this registration) every time the world is (re)loaded, so a
        // second call must be tolerated instead of crashing with "already registered".
        try {
            PayloadTypeRegistry.playS2C().register(ID, CODEC);
        } catch (IllegalArgumentException ignored) {
            // Already registered (same logical side) — safe to ignore.
        }
    }

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return ID;
    }
}
