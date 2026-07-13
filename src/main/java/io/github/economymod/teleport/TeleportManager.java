package io.github.economymod.teleport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import io.github.economymod.Config;
import io.github.economymod.EconomyMod;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import net.minecraft.world.border.WorldBorder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Server-side teleport / home / TPA / death-back system.
 *
 * Everything runs on the server (dedicated OR singleplayer integrated server),
 * so vanilla clients — with no mod installed — can use every command. No packets,
 * no client code, no mixins. State persists to <gameDir>/economymod/{homes,deaths}.json.
 *
 * Cooldowns and pending TPA requests are in-memory only; homes and the last death
 * point are persisted so they survive restarts.
 */
public final class TeleportManager {
    public static final TeleportManager INSTANCE = new TeleportManager();

    /** A saved home: name + exact feet position + dimension id ("minecraft:overworld"). */
    public static final class Home {
        public String name = "";
        public double x, y, z;
        public String dim = "minecraft:overworld";
    }

    /** The last death location of a player. */
    public static final class DeathPoint {
        public double x, y, z;
        public String dim = "minecraft:overworld";
    }

    /** A teleport location snapshot (for /back). */
    public static final class TeleportPoint {
        public double x, y, z;
        public String dim = "minecraft:overworld";
        public float yaw, pitch;
    }

    /** A pending /tpa or /tpahere request. */
    public static final class TpaRequest {
        final long id;
        final UUID sender;   // the player who issued /tpa or /tpahere
        final UUID target;   // the player who must accept/deny
        final boolean toSender; // false: sender goes to target (/tpa); true: target comes to sender (/tpahere)
        final long createdAt;

        TpaRequest(long id, UUID sender, UUID target, boolean toSender, long createdAt) {
            this.id = id;
            this.sender = sender;
            this.target = target;
            this.toSender = toSender;
            this.createdAt = createdAt;
        }
    }

    private final Map<UUID, Map<String, Home>> homes = new ConcurrentHashMap<>();
    private final Map<UUID, DeathPoint> deaths = new ConcurrentHashMap<>();
    // Pre-teleport snapshots for /back.
    private final Map<UUID, TeleportPoint> lastTeleport = new ConcurrentHashMap<>();

    // Cooldown timestamps (epoch millis) keyed by player UUID.
    private final Map<UUID, Long> rtpCooldown = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tpaCooldown = new ConcurrentHashMap<>();
    private final Map<UUID, Long> dbackCooldown = new ConcurrentHashMap<>();
    private final Map<UUID, Long> backCooldown = new ConcurrentHashMap<>();

    // Pending TPA requests keyed by request id.
    private final Map<Long, TpaRequest> pendingTpa = new ConcurrentHashMap<>();
    private final AtomicLong nextRequestId = new AtomicLong(1);

    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private Path homesFile, deathsFile;
    private boolean listenersRegistered = false;

    public void init() {
        Path dir = FabricLoader.getInstance().getGameDir().resolve("economymod");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
        }
        homesFile = dir.resolve("homes.json");
        deathsFile = dir.resolve("deaths.json");
        load();

        // Register the death listener ONCE for the whole JVM lifetime.
        if (!listenersRegistered) {
            listenersRegistered = true;
            // ALLOW_DEATH fires while the player is still at their death position,
            // so we capture it before the respawn resets everything.
            ServerPlayerEvents.ALLOW_DEATH.register((player, source, damage) -> {
                recordDeath(player);
                return true; // allow the death to proceed
            });
        }
    }

    // ── Persistence ─────────────────────────────────────────────────────

    public synchronized void load() {
        homes.clear();
        deaths.clear();
        if (Files.exists(homesFile)) {
            try {
                Map<String, Map<String, Home>> map = gson.fromJson(
                        Files.readString(homesFile),
                        new TypeToken<Map<String, Map<String, Home>>>() {}.getType());
                if (map != null) {
                    for (Map.Entry<String, Map<String, Home>> e : map.entrySet()) {
                        try {
                            homes.put(UUID.fromString(e.getKey()), e.getValue());
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception e) {
                EconomyMod.LOGGER.error("[EconomyMod] failed to load homes: {}", e.getMessage());
            }
        }
        if (Files.exists(deathsFile)) {
            try {
                Map<String, DeathPoint> map = gson.fromJson(
                        Files.readString(deathsFile),
                        new TypeToken<Map<String, DeathPoint>>() {}.getType());
                if (map != null) {
                    for (Map.Entry<String, DeathPoint> e : map.entrySet()) {
                        try {
                            deaths.put(UUID.fromString(e.getKey()), e.getValue());
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception e) {
                EconomyMod.LOGGER.error("[EconomyMod] failed to load deaths: {}", e.getMessage());
            }
        }
    }

    public synchronized void save() {
        try {
            Map<String, Map<String, Home>> hm = new LinkedHashMap<>();
            for (Map.Entry<UUID, Map<String, Home>> e : homes.entrySet()) {
                hm.put(e.getKey().toString(), e.getValue());
            }
            Files.writeString(homesFile, gson.toJson(hm));

            Map<String, DeathPoint> dm = new LinkedHashMap<>();
            for (Map.Entry<UUID, DeathPoint> e : deaths.entrySet()) {
                dm.put(e.getKey().toString(), e.getValue());
            }
            Files.writeString(deathsFile, gson.toJson(dm));
        } catch (Exception e) {
            EconomyMod.LOGGER.error("[EconomyMod] failed to save teleport data: {}", e.getMessage());
        }
    }

    // ── Cooldown helpers ────────────────────────────────────────────────

    private long cooldownRemaining(Map<UUID, Long> map, UUID id, int seconds) {
        if (seconds <= 0) return 0;
        Long until = map.get(id);
        if (until == null) return 0;
        long rem = until - System.currentTimeMillis();
        if (rem <= 0) {
            map.remove(id);
            return 0;
        }
        return (rem + 999) / 1000;
    }

    private void startCooldown(Map<UUID, Long> map, UUID id, int seconds) {
        if (seconds <= 0) return;
        map.put(id, System.currentTimeMillis() + (long) seconds * 1000L);
    }

    // ── Teleport primitive ──────────────────────────────────────────────

    /** Teleport a player to an exact position in the given dimension id.
     *  Records the player's current position for /back before teleporting. */
    public static void teleport(ServerPlayerEntity player, String dimensionId,
                                double x, double y, double z, float yaw, float pitch) {
        MinecraftServer server = player.getServer();
        if (server == null) return;
        // Record the pre-teleport position for /back.
        TeleportManager.INSTANCE.recordBack(player);
        ServerWorld world = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, Identifier.of(dimensionId)));
        if (world == null) world = player.getServerWorld(); // fallback: current dimension
        player.teleport(world, x, y, z, yaw, pitch);
    }

    // ── /rtp ────────────────────────────────────────────────────────────

    private static final java.util.Set<Block> RTP_UNSAFE_BLOCKS = java.util.Set.of(
            Blocks.CACTUS, Blocks.MAGMA_BLOCK, Blocks.CAMPFIRE, Blocks.SOUL_CAMPFIRE,
            Blocks.FIRE, Blocks.SOUL_FIRE, Blocks.SWEET_BERRY_BUSH,
            Blocks.WITHER_ROSE, Blocks.POWDER_SNOW
    );

    /**
     * Random teleport.
     *
     * Strategy: force-load the chunk first via {@code world.getChunk(chunkX, chunkZ)}     (which generates it), then read the MOTION_BLOCKING heightmap via     {@code world.getTopY(...)} — this time the chunk is guaranteed to have its     heightmap populated and won't return the void floor.     *
     * Safety checks: solid below, air at & above, no fluids, no harmful blocks
     * (cactus / magma / campfire / fire / berry bush / …), no entity collision.
     */
    public int rtp(ServerPlayerEntity player) {
        Config cfg = EconomyMod.config;
        long rem = cooldownRemaining(rtpCooldown, player.getUuid(), cfg.rtpCooldownSeconds);
        if (rem > 0) {
            player.sendMessage(Text.literal("§c随机传送冷却中，还需 §f" + rem + " §c秒。"));
            return 0;
        }

        ServerWorld world = player.getServerWorld();
        if (cfg.rtpOnlyOverworld && !world.getRegistryKey().equals(World.OVERWORLD)) {
            player.sendMessage(Text.literal("§c随机传送只能在主世界使用。"));
            return 0;
        }

        String dim = world.getRegistryKey().getValue().toString();
        WorldBorder border = world.getWorldBorder();
        double centerX = border.getCenterX();
        double centerZ = border.getCenterZ();

        int maxRadius = Math.max(16, cfg.rtpRadius);
        double borderRadius = border.getSize() / 2.0 - 16.0;
        if (borderRadius > 0) maxRadius = (int) Math.min(maxRadius, borderRadius);

        int minRadius = Math.min(32, maxRadius / 4);
        int minY = world.getBottomY() + 1;

        player.sendMessage(Text.literal("§7正在寻找安全位置..."));

        for (int i = 0; i < 50; i++) {
            double xOff = (RND() * 2 - 1) * maxRadius;
            double zOff = (RND() * 2 - 1) * maxRadius;
            if (Math.sqrt(xOff * xOff + zOff * zOff) < minRadius) continue;

            int bx = (int) Math.floor(centerX + xOff);
            int bz = (int) Math.floor(centerZ + zOff);

            // ── Force-load the chunk FIRST (generates terrain) ──
            // World.getTopY internally calls getChunk(..., false) so it
            // does NOT load missing chunks.  By loading the chunk here
            // first, the heightmap will be populated when we call getTopY.
            try {
                world.getChunk(bx >> 4, bz >> 4);
            } catch (Exception e) {
                continue;
            }

            int topY = world.getTopY(Heightmap.Type.MOTION_BLOCKING, bx, bz);
            if (topY <= minY) continue;

            BlockPos surface = new BlockPos(bx, topY, bz);
            BlockState below = world.getBlockState(surface.down());
            BlockState at    = world.getBlockState(surface);
            BlockState above = world.getBlockState(surface.up());

            // ── Below (where the player would stand) ──
            if (below.isAir()) continue;
            if (!world.getFluidState(surface.down()).isEmpty()) continue;
            if (RTP_UNSAFE_BLOCKS.contains(below.getBlock())) continue;

            // ── At & above ──
            if (!at.isAir()) continue;
            if (!above.isAir()) continue;

            // ── Entity collision ──
            Box box = new Box(bx + 0.2, topY + 1.0, bz + 0.2, bx + 0.8, topY + 2.0, bz + 0.8);
            if (!world.getOtherEntities(null, box).isEmpty()) continue;

            double fy = topY + 1.0;
            teleport(player, dim, bx + 0.5, fy, bz + 0.5, player.getYaw(), player.getPitch());
            startCooldown(rtpCooldown, player.getUuid(), cfg.rtpCooldownSeconds);
            player.sendMessage(Text.literal("§a已随机传送到 §f(" + bx + ", " + (int) fy + ", " + bz + ")"));
            return 1;
        }

        player.sendMessage(Text.literal("§c§l未能找到安全的随机传送点§r§c，重试 50 次后放弃。"));
        return 0;
    }

    private static double RND() {
        return Math.random();
    }

    // ── /home ───────────────────────────────────────────────────────────

    public int homeList(ServerPlayerEntity player) {
        Map<String, Home> hs = homes.get(player.getUuid());
        if (hs == null || hs.isEmpty()) {
            player.sendMessage(Text.literal("§7你还没有设置任何家。用 §f/home set <名字> §7设置。"));
            return 1;
        }
        player.sendMessage(Text.literal("§6=== 你的家 (" + hs.size() + "/" + EconomyMod.config.maxHomesPerPlayer + ") ==="));
        for (Home h : hs.values()) {
            Text btn = Text.literal("§a[ " + h.name + " ] §7(" + dimShort(h.dim) + " " + (int) h.x + ", " + (int) h.y + ", " + (int) h.z + ")")
                    .styled(s -> s
                            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/home " + h.name))
                            .withColor(Formatting.GREEN)
                            .withUnderline(true));
            player.sendMessage(btn);
        }
        return 1;
    }

    public int homeSet(ServerPlayerEntity player, String name) {
        Map<String, Home> hs = homes.computeIfAbsent(player.getUuid(), k -> new LinkedHashMap<>());
        if (hs.containsKey(name)) {
            player.sendMessage(Text.literal("§c你已经有名为 §f" + name + " §c的家了。先 §f/home del " + name + " §c再设置。"));
            return 0;
        }
        if (hs.size() >= EconomyMod.config.maxHomesPerPlayer) {
            player.sendMessage(Text.literal("§c你已达到家数量上限 (" + EconomyMod.config.maxHomesPerPlayer + ")。先 §f/home del <名字> §c再设置。"));
            return 0;
        }
        Home h = new Home();
        h.name = name;
        h.dim = player.getServerWorld().getRegistryKey().getValue().toString();
        Vec3d pos = player.getPos();
        h.x = pos.x;
        h.y = pos.y;
        h.z = pos.z;
        hs.put(name, h);
        save();
        player.sendMessage(Text.literal("§a已将家 §f" + name + " §a设为当前位置 §7(" + (int) h.x + ", " + (int) h.y + ", " + (int) h.z + ", " + dimShort(h.dim) + ")"));
        return 1;
    }

    public int homeTeleport(ServerPlayerEntity player, String name) {
        Map<String, Home> hs = homes.get(player.getUuid());
        Home h = hs == null ? null : hs.get(name);
        if (h == null) {
            player.sendMessage(Text.literal("§c没有名为 §f" + name + " §c的家。"));
            return 0;
        }
        teleport(player, h.dim, h.x, h.y, h.z, player.getYaw(), player.getPitch());
        player.sendMessage(Text.literal("§a已传送回家 §f" + name));
        return 1;
    }

    public int homeDel(ServerPlayerEntity player, String name) {
        Map<String, Home> hs = homes.get(player.getUuid());
        if (hs == null || hs.remove(name) == null) {
            player.sendMessage(Text.literal("§c没有名为 §f" + name + " §c的家。"));
            return 0;
        }
        save();
        player.sendMessage(Text.literal("§a已删除家 §f" + name));
        return 1;
    }

    // ── /tpa & /tpahere ─────────────────────────────────────────────────

    public int tpa(ServerPlayerEntity sender, String targetName, boolean here) {
        Config cfg = EconomyMod.config;
        long rem = cooldownRemaining(tpaCooldown, sender.getUuid(), cfg.tpaCooldownSeconds);
        if (rem > 0) {
            sender.sendMessage(Text.literal("§c传送请求冷却中，还需 §f" + rem + " §c秒。"));
            return 0;
        }
        ServerPlayerEntity target = sender.getServer().getPlayerManager().getPlayer(targetName);
        if (target == null) {
            sender.sendMessage(Text.literal("§c找不到在线玩家 §f" + targetName));
            return 0;
        }
        if (target.getUuid().equals(sender.getUuid())) {
            sender.sendMessage(Text.literal("§c不能对自己发起传送请求。"));
            return 0;
        }

        long id = nextRequestId.getAndIncrement();
        pendingTpa.put(id, new TpaRequest(id, sender.getUuid(), target.getUuid(), here, System.currentTimeMillis()));
        startCooldown(tpaCooldown, sender.getUuid(), cfg.tpaCooldownSeconds);

        String verb = here ? "想让你传送到 ta 身边" : "想传送到你身边";
        sender.sendMessage(Text.literal("§a已向 §f" + target.getName().getString() + " §a发送传送请求 (" + verb + ")。"));

        MutableText prefix = Text.literal("§f" + sender.getName().getString() + " " + (here ? "§a想让你传送到 ta 身边。" : "§a想传送到你身边。"));
        Text accept = Text.literal(" §a[同意]").styled(s -> s
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tpa accept " + id))
                .withColor(Formatting.GREEN).withUnderline(true));
        Text deny = Text.literal(" §c[拒绝]").styled(s -> s
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/tpa deny " + id))
                .withColor(Formatting.RED).withUnderline(true));
        target.sendMessage(prefix.append(accept).append(deny));
        return 1;
    }

    public int tpaAccept(ServerPlayerEntity player, long id) {
        TpaRequest req = pendingTpa.get(id);
        if (req == null) {
            player.sendMessage(Text.literal("§c该传送请求不存在或已处理。"));
            return 0;
        }
        if (!req.target.equals(player.getUuid())) {
            player.sendMessage(Text.literal("§c这不是发给你的传送请求。"));
            return 0;
        }
        if (System.currentTimeMillis() - req.createdAt > (long) EconomyMod.config.tpaRequestTimeoutSeconds * 1000L) {
            pendingTpa.remove(id);
            player.sendMessage(Text.literal("§c该传送请求已过期。"));
            return 0;
        }
        pendingTpa.remove(id);

        MinecraftServer server = player.getServer();
        ServerPlayerEntity sender = server.getPlayerManager().getPlayer(req.sender);
        ServerPlayerEntity target = server.getPlayerManager().getPlayer(req.target);
        if (sender == null || target == null) {
            player.sendMessage(Text.literal("§c对方已离线，传送取消。"));
            return 0;
        }

        if (req.toSender) {
            // /tpahere: target teleports to sender.
            teleport(target, dimOf(sender), sender.getX(), sender.getY(), sender.getZ(), sender.getYaw(), sender.getPitch());
            target.sendMessage(Text.literal("§a已传送到 §f" + sender.getName().getString() + " §a身边。"));
            sender.sendMessage(Text.literal("§f" + target.getName().getString() + " §a接受了你的请求并传送到你身边。"));
        } else {
            // /tpa: sender teleports to target.
            teleport(sender, dimOf(target), target.getX(), target.getY(), target.getZ(), target.getYaw(), target.getPitch());
            sender.sendMessage(Text.literal("§a已传送到 §f" + target.getName().getString() + " §a身边。"));
            target.sendMessage(Text.literal("§f" + sender.getName().getString() + " §a接受了你的请求并传送到你身边。"));
        }
        return 1;
    }

    public int tpaDeny(ServerPlayerEntity player, long id) {
        TpaRequest req = pendingTpa.get(id);
        if (req == null) {
            player.sendMessage(Text.literal("§c该传送请求不存在或已处理。"));
            return 0;
        }
        if (!req.target.equals(player.getUuid())) {
            player.sendMessage(Text.literal("§c这不是发给你的传送请求。"));
            return 0;
        }
        pendingTpa.remove(id);
        ServerPlayerEntity sender = player.getServer().getPlayerManager().getPlayer(req.sender);
        if (sender != null) {
            sender.sendMessage(Text.literal("§c" + player.getName().getString() + " §c拒绝了你的传送请求。"));
        }
        player.sendMessage(Text.literal("§a已拒绝该传送请求。"));
        return 1;
    }

    private static String dimOf(ServerPlayerEntity p) {
        return p.getServerWorld().getRegistryKey().getValue().toString();
    }

    // ── /dback ──────────────────────────────────────────────────────────

    public int dback(ServerPlayerEntity player) {
        Config cfg = EconomyMod.config;
        long rem = cooldownRemaining(dbackCooldown, player.getUuid(), cfg.dbackCooldownSeconds);
        if (rem > 0) {
            player.sendMessage(Text.literal("§c回死亡点冷却中，还需 §f" + rem + " §c秒。"));
            return 0;
        }
        DeathPoint d = deaths.get(player.getUuid());
        if (d == null) {
            player.sendMessage(Text.literal("§c你还没有死亡记录。"));
            return 0;
        }
        teleport(player, d.dim, d.x, d.y, d.z, player.getYaw(), player.getPitch());
        startCooldown(dbackCooldown, player.getUuid(), cfg.dbackCooldownSeconds); // no-op if 0
        player.sendMessage(Text.literal("§a已传送回死亡点。"));
        return 1;
    }

    // ── Death capture ───────────────────────────────────────────────────

    void recordDeath(ServerPlayerEntity player) {
        DeathPoint d = new DeathPoint();
        d.dim = player.getServerWorld().getRegistryKey().getValue().toString();
        Vec3d pos = player.getPos();
        d.x = pos.x;
        d.y = pos.y;
        d.z = pos.z;
        deaths.put(player.getUuid(), d);
        save();
    }

    // ── /back ───────────────────────────────────────────────────────────

    /** Records the player's current location so /back can return here. */
    void recordBack(ServerPlayerEntity player) {
        TeleportPoint p = new TeleportPoint();
        p.dim = player.getServerWorld().getRegistryKey().getValue().toString();
        p.x = player.getX();
        p.y = player.getY();
        p.z = player.getZ();
        p.yaw = player.getYaw();
        p.pitch = player.getPitch();
        lastTeleport.put(player.getUuid(), p);
    }

    public int back(ServerPlayerEntity player) {
        Config cfg = EconomyMod.config;
        long rem = cooldownRemaining(backCooldown, player.getUuid(), cfg.backCooldownSeconds);
        if (rem > 0) {
            player.sendMessage(Text.literal("§c回传送点冷却中，还需 §f" + rem + " §c秒。"));
            return 0;
        }
        TeleportPoint p = lastTeleport.get(player.getUuid());
        if (p == null) {
            player.sendMessage(Text.literal("§c你还没有传送记录。使用 §f/rtp§7 / §f/home§7 / §f/tpa§7 / §f/tpahere§7 后可用 /back 返回之前的位置。"));
            return 0;
        }
        // teleport back to the recorded point (teleport() will record this position too,
        // creating a chain: /rtp → /back → /back → ... back and forth).
        teleport(player, p.dim, p.x, p.y, p.z, p.yaw, p.pitch);
        startCooldown(backCooldown, player.getUuid(), cfg.backCooldownSeconds);
        player.sendMessage(Text.literal("§a已返回上一个传送点。"));
        return 1;
    }

    // ── Misc ────────────────────────────────────────────────────────────

    /** Returns the home names of a player (for command suggestion). */
    public java.util.Set<String> getHomeNames(java.util.UUID playerUuid) {
        Map<String, Home> hs = homes.get(playerUuid);
        return hs == null ? java.util.Set.of() : hs.keySet();
    }

    private static String dimShort(String dim) {
        if (dim == null) return "?";
        int slash = dim.indexOf(':');
        String path = slash >= 0 ? dim.substring(slash + 1) : dim;
        return switch (path) {
            case "overworld" -> "主世界";
            case "the_nether" -> "下界";
            case "the_end" -> "末地";
            default -> path;
        };
    }
}
