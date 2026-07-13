package io.github.economymod.market;

import com.google.gson.Gson;
import io.github.economymod.EconomyMod;
import io.github.economymod.economy.EconomyManager;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.List;

/**
 * Client side of the global-market UI HUD. Receives the server snapshot over a
 * custom networking channel and draws a real on-screen overlay (top-right panel)
 * via HudRenderCallback. Never loaded on a dedicated server.
 */
@Environment(EnvType.CLIENT)
public class GlobalMarketHudClient {
    private static final Gson GSON = new Gson();
    private static MarketHudData latest;

    public static void init() {
        MarketHudPayload.register(); // so the client can decode the S2C payload
        ClientPlayNetworking.registerGlobalReceiver(MarketHudPayload.ID, (payload, context) -> {
            MarketHudData data = GSON.fromJson(payload.json(), MarketHudData.class);
            MinecraftClient.getInstance().execute(() -> latest = data);
        });
        HudRenderCallback.EVENT.register(GlobalMarketHudClient::render);
    }

    private static void render(DrawContext ctx, RenderTickCounter tickCounter) {
        if (!EconomyMod.config.hudEnabled || latest == null) return;

        MinecraftClient client = MinecraftClient.getInstance();
        var tr = client.textRenderer;
        int sw = client.getWindow().getScaledWidth();

        List<Text> lines = new ArrayList<>();
        lines.add(Text.literal("全球市场").formatted(Formatting.GREEN, Formatting.BOLD));
        lines.add(Text.literal("挂单: ").formatted(Formatting.GRAY)
                .append(Text.literal(String.valueOf(latest.listingCount)).formatted(Formatting.WHITE)));
        lines.add(Text.literal("总值: ").formatted(Formatting.GRAY)
                .append(Text.literal(EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(latest.totalValue)).formatted(Formatting.GOLD)));
        if (latest.top != null) {
            for (MarketHudData.TopEntry t : latest.top) {
                lines.add(Text.literal(t.itemName + " x" + t.amount + " ").formatted(Formatting.YELLOW)
                        .append(Text.literal("@ " + EconomyMod.config.currencySymbol + EconomyManager.INSTANCE.format(t.price)).formatted(Formatting.WHITE)));
            }
        }

        int pad = 4;
        int lineH = tr.fontHeight + 2;
        int textW = 0;
        for (Text t : lines) textW = Math.max(textW, tr.getWidth(t));
        int boxW = textW + pad * 2;
        int boxH = lines.size() * lineH + pad * 2;
        int x = sw - boxW - 6;
        int y = 6;

        // Semi-transparent background + green accent bar on the left edge.
        ctx.fill(x, y, x + boxW, y + boxH, 0x80000000);
        ctx.fill(x, y, x + 2, y + boxH, 0x8000AA00);

        int tx = x + pad;
        int ty = y + pad;
        for (Text t : lines) {
            ctx.drawTextWithShadow(tr, t, tx, ty, 0xFFFFFF);
            ty += lineH;
        }
    }
}
