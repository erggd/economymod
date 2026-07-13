package io.github.economymod.teleport;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.concurrent.CompletableFuture;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

/**
 * Registers the server-side teleport command set:
 *   /rtp
 *   /home                  list homes
 *   /home <name>           teleport to a home
 *   /home set <name>       save current location as a home
 *   /home del <name>       delete a home
 *   /tpa <player>          ask to teleport to that player
 *   /tpahere <player>      ask that player to teleport to you
 *   /tpa accept <id>       accept a pending request (chat button)
 *   /tpa deny <id>         deny a pending request (chat button)
 *   /dback                 return to your last death point
 *
 * All commands operate purely on the server, so vanilla clients (no mod) work.
 */
public final class TeleportCommands {
    private TeleportCommands() {
    }

    public static void register(CommandDispatcher<ServerCommandSource> d) {
        registerRtp(d);
        registerHome(d);
        registerTpa(d);
        registerDback(d);
        registerBack(d);
    }

    private static ServerPlayerEntity requirePlayer(CommandContext<ServerCommandSource> ctx) {
        ServerPlayerEntity p = ctx.getSource().getPlayer();
        if (p == null) {
            ctx.getSource().sendMessage(net.minecraft.text.Text.literal("§c请在游戏内执行该指令。"));
        }
        return p;
    }

    // ── /rtp ────────────────────────────────────────────────────────────

    private static void registerRtp(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("rtp")
                .executes(ctx -> {
                    ServerPlayerEntity p = requirePlayer(ctx);
                    if (p == null) return 0;
                    return TeleportManager.INSTANCE.rtp(p);
                }));
    }

    // ── /home ───────────────────────────────────────────────────────────

    private static void registerHome(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("home")
                .executes(ctx -> {
                    ServerPlayerEntity p = requirePlayer(ctx);
                    if (p == null) return 0;
                    return TeleportManager.INSTANCE.homeList(p);
                })
                .then(literal("set")
                        .then(argument("name", StringArgumentType.word())
                                .executes(ctx -> {
                                    ServerPlayerEntity p = requirePlayer(ctx);
                                    if (p == null) return 0;
                                    return TeleportManager.INSTANCE.homeSet(p, StringArgumentType.getString(ctx, "name"));
                                })))
                .then(literal("del")
                        .then(argument("name", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    ServerPlayerEntity p = ctx.getSource().getPlayer();
                                    if (p != null) {
                                        for (String n : TeleportManager.INSTANCE.getHomeNames(p.getUuid())) {
                                            builder.suggest(n);
                                        }
                                    }
                                    return CompletableFuture.completedFuture(builder.build());
                                })
                                .executes(ctx -> {
                                    ServerPlayerEntity p = requirePlayer(ctx);
                                    if (p == null) return 0;
                                    return TeleportManager.INSTANCE.homeDel(p, StringArgumentType.getString(ctx, "name"));
                                })))
                .then(argument("name", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            ServerPlayerEntity p = ctx.getSource().getPlayer();
                            if (p != null) {
                                for (String n : TeleportManager.INSTANCE.getHomeNames(p.getUuid())) {
                                    builder.suggest(n);
                                }
                            }
                            return CompletableFuture.completedFuture(builder.build());
                        })
                        .executes(ctx -> {
                            ServerPlayerEntity p = requirePlayer(ctx);
                            if (p == null) return 0;
                            return TeleportManager.INSTANCE.homeTeleport(p, StringArgumentType.getString(ctx, "name"));
                        })));
    }

    // ── /tpa & /tpahere ─────────────────────────────────────────────────

    private static void registerTpa(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("tpa")
                .then(literal("accept")
                        .then(argument("id", IntegerArgumentType.integer(1))
                                .executes(ctx -> {
                                    ServerPlayerEntity p = requirePlayer(ctx);
                                    if (p == null) return 0;
                                    return TeleportManager.INSTANCE.tpaAccept(p, IntegerArgumentType.getInteger(ctx, "id"));
                                })))
                .then(literal("deny")
                        .then(argument("id", IntegerArgumentType.integer(1))
                                .executes(ctx -> {
                                    ServerPlayerEntity p = requirePlayer(ctx);
                                    if (p == null) return 0;
                                    return TeleportManager.INSTANCE.tpaDeny(p, IntegerArgumentType.getInteger(ctx, "id"));
                                })))
                .then(argument("target", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            for (String name : ctx.getSource().getPlayerNames()) {
                                builder.suggest(name);
                            }
                            return CompletableFuture.completedFuture(builder.build());
                        })
                        .executes(ctx -> {
                            ServerPlayerEntity p = requirePlayer(ctx);
                            if (p == null) return 0;
                            return TeleportManager.INSTANCE.tpa(p, StringArgumentType.getString(ctx, "target"), false);
                        })));

        d.register(literal("tpahere")
                .then(argument("target", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            for (String name : ctx.getSource().getPlayerNames()) {
                                builder.suggest(name);
                            }
                            return CompletableFuture.completedFuture(builder.build());
                        })
                        .executes(ctx -> {
                            ServerPlayerEntity p = requirePlayer(ctx);
                            if (p == null) return 0;
                            return TeleportManager.INSTANCE.tpa(p, StringArgumentType.getString(ctx, "target"), true);
                        })));
    }

    // ── /dback ───────────────────────────────────────────────────────────

    private static void registerDback(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("dback")
                .executes(ctx -> {
                    ServerPlayerEntity p = requirePlayer(ctx);
                    if (p == null) return 0;
                    return TeleportManager.INSTANCE.dback(p);
                }));
    }

    // ── /back ────────────────────────────────────────────────────────────

    private static void registerBack(CommandDispatcher<ServerCommandSource> d) {
        d.register(literal("back")
                .executes(ctx -> {
                    ServerPlayerEntity p = requirePlayer(ctx);
                    if (p == null) return 0;
                    return TeleportManager.INSTANCE.back(p);
                }));
    }
}
