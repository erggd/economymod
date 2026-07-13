package io.github.economymod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Simple JSON config stored at <gameDir>/economymod/config.json.
 * Each field has a corresponding {@code _xxx_desc} field that provides the
 * Chinese description — these desc fields are also serialized so you can
 * read the meaning right in the JSON file.
 *
 * <p>When a field is missing from the file (e.g. after an update that added
 * new fields), Gson leaves the Java default value in place so the mod never
 * crashes on an incomplete config.
 */
public class Config {
    // ── Currency & balance ──
    public String currencyName = "Coin";
    public String _currencyName_desc = "货币名称，例如 Coin / 金币 / ¥";
    public String currencySymbol = "";
    public String _currencySymbol_desc = "货币符号，显示在金额前面（留空则不显示）";
    public double startingBalance = 1000.0;
    public String _startingBalance_desc = "新玩家的初始余额";
    public int decimalPlaces = 2;
    public String _decimalPlaces_desc = "余额小数位数（0 ~ 4）";

    // ── Global market HUD ──
    public boolean hudEnabled = true;
    public String _hudEnabled_desc = "是否启用全球市场 HUD 悬浮窗（客户端可见）";
    public int hudRefreshTicks = 40;
    public String _hudRefreshTicks_desc = "HUD 刷新间隔（单位：tick，20 tick = 1 秒）";

    // ── Limits ──
    public int maxShopsPerPlayer = 20;
    public String _maxShopsPerPlayer_desc = "每位玩家最多可拥有的箱子商店数量";
    public int maxListingsPerPlayer = 10;
    public String _maxListingsPerPlayer_desc = "每位玩家最多可上架的全球市场订单数";

    // ── Daily login reward ──
    public boolean dailyRewardEnabled = true;
    public String _dailyRewardEnabled_desc = "是否启用每日登录奖励";
    public double dailyRewardAmount = 100.0;
    public String _dailyRewardAmount_desc = "每日登录奖励金额";

    // ── Global market tuning ──
    public double marketListingFee = 10.0;
    public String _marketListingFee_desc = "上架全球市场时收取的手续费";
    public int marketListingDurationDays = 7;
    public String _marketListingDurationDays_desc = "全球市场订单过期天数（0 = 永不过期）";

    // ── Trade feedback ──
    public boolean tradeSoundEnabled = true;
    public String _tradeSoundEnabled_desc = "交易成功时是否播放音效";

    // ── Teleport / Home / TPA / Death-back ──
    public int rtpCooldownSeconds = 60;
    public String _rtpCooldownSeconds_desc = "随机传送（/rtp）冷却时间（秒）";
    public int rtpRadius = 3000;
    public String _rtpRadius_desc = "随机传送范围半径（方块）";
    public boolean rtpOnlyOverworld = true;
    public String _rtpOnlyOverworld_desc = "是否限制随机传送仅能在主世界使用";
    public int maxHomesPerPlayer = 5;
    public String _maxHomesPerPlayer_desc = "每位玩家最多可设置的家数量";
    public int tpaCooldownSeconds = 60;
    public String _tpaCooldownSeconds_desc = "传送请求（/tpa /tpahere）冷却时间（秒）";
    public int tpaRequestTimeoutSeconds = 120;
    public String _tpaRequestTimeoutSeconds_desc = "传送请求超时时间（秒，过期自动作废）";
    public int dbackCooldownSeconds = 0;
    public String _dbackCooldownSeconds_desc = "返回死亡点（/dback）冷却时间（秒，0 = 无冷却）";
    public int backCooldownSeconds = 0;
    public String _backCooldownSeconds_desc = "返回上一个传送点（/back）冷却时间（秒，0 = 无冷却）";

    private static final Path FILE = FabricLoader.getInstance().getGameDir().resolve("economymod/config.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static Config load() {
        Config c = new Config();
        try {
            if (Files.exists(FILE)) {
                Config loaded = GSON.fromJson(Files.readString(FILE), Config.class);
                if (loaded != null) c = loaded;
            }
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(c));
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to load config: {}", e.getMessage());
        }
        return c;
    }

    /** Clamp decimal places to a sane range to avoid formatting crashes. */
    public int decimals() {
        return Math.max(0, Math.min(4, decimalPlaces));
    }
}
