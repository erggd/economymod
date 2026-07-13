package io.github.economymod;

import io.github.economymod.command.Commands;
import io.github.economymod.economy.EconomyManager;
import io.github.economymod.market.GlobalMarketHudClient;
import io.github.economymod.market.GlobalMarketHudServer;
import io.github.economymod.market.MarketManager;
import io.github.economymod.placeholder.Placeholders;
import io.github.economymod.shop.ChestShopManager;
import io.github.economymod.teleport.TeleportManager;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class EconomyMod implements ModInitializer {
    public static final String MOD_ID = "economymod";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    public static Config config;

    @Override
    public void onInitialize() {
        // Config is read early and is safe on both sides.
        config = Config.load();

        // The market UI HUD is drawn on the client. As long as the mod is installed
        // on the client (environment "*"), register the overlay + packet receiver.
        // On a dedicated server this block is skipped and the client-only class is
        // never loaded, so the server stays headless.
        if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) {
            GlobalMarketHudClient.init();
        }

        // Register commands and placeholders HERE, at mod-init time. The server
        // builds its command tree (and fires CommandRegistrationCallback) during
        // boot — BEFORE SERVER_STARTING — so deferring registration into
        // SERVER_STARTING would be too late and no command would ever appear.
        // These only register tree/handler stubs; the actual economy managers are
        // initialized in SERVER_STARTING below before any player can run a command.
        Placeholders.register();
        Commands.register();

        // All economy state runs on the server (dedicated OR singleplayer
        // integrated server). Wrapping this init in SERVER_STARTING also makes the
        // mod safe to drop into a *client's* mods folder: there it simply does
        // nothing, so clients are strictly optional — the server is what must
        // have it.
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            EconomyManager.INSTANCE.init();
            ChestShopManager.INSTANCE.init();
            MarketManager.INSTANCE.init();
            TeleportManager.INSTANCE.init();
            if (config.hudEnabled) GlobalMarketHudServer.INSTANCE.init(server);
        });

        // Give new players their starting balance on join, and grant the daily
        // login reward. Registered ONCE here (not inside SERVER_STARTING), so it
        // is never stacked across world reloads.
        ServerPlayConnectionEvents.JOIN.register((handler, sender, srv) -> {
            ServerPlayerEntity player = handler.getPlayer();
            EconomyManager.INSTANCE.ensure(player.getUuid(), player.getName().getString());
            grantDailyReward(player);
        });

        // Persist everything on shutdown.
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            EconomyManager.INSTANCE.save();
            ChestShopManager.INSTANCE.save();
            MarketManager.INSTANCE.save();
            TeleportManager.INSTANCE.save();
        });

        LOGGER.info("[EconomyMod] Loaded. Currency: {} ({})", config.currencyName, config.currencySymbol);
    }

    /** Daily login reward (fused from 网站AI economy mod). */
    private static void grantDailyReward(ServerPlayerEntity player) {
        if (!config.dailyRewardEnabled) return;
        io.github.economymod.economy.Account acc =
                EconomyManager.INSTANCE.getAccount(player.getUuid());
        long now = System.currentTimeMillis();
        if (now - acc.lastDailyReward >= 86_400_000L) { // 24h
            EconomyManager.INSTANCE.deposit(player.getUuid(), config.dailyRewardAmount);
            acc.lastDailyReward = now;
            EconomyManager.INSTANCE.save();
            player.sendMessage(Text.literal("§a每日登录奖励: +" + config.currencySymbol +
                    EconomyManager.INSTANCE.format(config.dailyRewardAmount) + " " + config.currencyName));
        }
    }
}
