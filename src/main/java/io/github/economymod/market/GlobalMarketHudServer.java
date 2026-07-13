package io.github.economymod.market;

import com.google.gson.Gson;
import io.github.economymod.EconomyMod;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.*;

/**
 * Server side of the global-market UI HUD. Pushes a small status snapshot to
 * every client that has the mod installed (i.e. registered the channel). The
 * client renders it as a real on-screen UI overlay (see GlobalMarketHudClient).
 * Disable via config `hudEnabled: false`.
 */
public class GlobalMarketHudServer {
    public static final GlobalMarketHudServer INSTANCE = new GlobalMarketHudServer();
    private static final Gson GSON = new Gson();
    private int tickCounter = 0;
    private boolean tickRegistered = false;

    public void init(MinecraftServer server) {
        MarketHudPayload.register(); // so the server can encode the S2C payload (idempotent)
        // Register the per-tick push listener ONLY ONCE for the whole JVM lifetime.
        // SERVER_STARTING re-fires on every world (re)load in singleplayer, so without
        // this guard the push callback would stack and fire multiple times per tick.
        if (!tickRegistered) {
            tickRegistered = true;
            ServerTickEvents.END_SERVER_TICK.register(this::tick);
        }
    }

    private void tick(MinecraftServer server) {
        if (!EconomyMod.config.hudEnabled) return;
        tickCounter++;
        if (tickCounter < EconomyMod.config.hudRefreshTicks) return;
        tickCounter = 0;
        push(server);
    }

    private void push(MinecraftServer server) {
        String json = GSON.toJson(build());
        MarketHudPayload payload = new MarketHudPayload(json);
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            if (!ServerPlayNetworking.canSend(p, MarketHudPayload.ID)) continue; // client without the mod
            ServerPlayNetworking.send(p, payload);
        }
    }

    private MarketHudData build() {
        Collection<MarketEntry> all = MarketManager.INSTANCE.all();
        int count = all.size();
        double total = 0.0;
        for (MarketEntry e : all) total += e.price;

        List<MarketEntry> sorted = new ArrayList<>(all);
        sorted.sort((a, b) -> Double.compare(b.price, a.price));

        List<MarketHudData.TopEntry> top = new ArrayList<>();
        for (int i = 0; i < Math.min(3, sorted.size()); i++) {
            MarketEntry e = sorted.get(i);
            top.add(new MarketHudData.TopEntry(e.itemName, e.amount, e.price));
        }
        return new MarketHudData(count, total, top);
    }
}
