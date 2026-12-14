package com.rajat.kill30;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.*;

public class Kill30Mod implements ModInitializer {

    private static final Random RANDOM = new Random();

    private static boolean enabled = true;
    private static int intervalSeconds = 60;
    private static int prepSeconds = 300;
    private static int ticksRemaining = 60 * 20;

    // Tracks remaining prep ticks per player UUID while they are in prep phase
    private static final Map<UUID, Integer> playerPrepTicks = new HashMap<>();
    // Players whose prep phase has already finished until their inventory becomes empty again
    private static final Set<UUID> prepCompleted = new HashSet<>();

    @Override
    public void onInitialize() {
        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("kill30")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("start")
                    .executes(ctx -> {
                        enabled = true;
                        ticksRemaining = intervalSeconds * 20;
                        ctx.getSource().sendSuccess(() -> Component.literal("§a[Kill30] Started (" + intervalSeconds + "s interval, " + prepSeconds + "s empty-inv prep, Survival only)."), true);
                        return 1;
                    }))
                .then(Commands.literal("stop")
                    .executes(ctx -> {
                        enabled = false;
                        ctx.getSource().sendSuccess(() -> Component.literal("§c[Kill30] Stopped."), true);
                        return 1;
                    }))
                .then(Commands.literal("now")
                    .executes(ctx -> {
                        List<ServerPlayer> activeTargets = getActiveSurvivalTargets(ctx.getSource().getServer());
                        triggerRandomHazard(activeTargets);
                        ticksRemaining = intervalSeconds * 20;
                        ctx.getSource().sendSuccess(() -> Component.literal("§e[Kill30] Triggered random hazard on active Survival players!"), true);
                        return 1;
                    }))
                .then(Commands.literal("interval")
                    .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 600))
                        .executes(ctx -> {
                            intervalSeconds = IntegerArgumentType.getInteger(ctx, "seconds");
                            ticksRemaining = intervalSeconds * 20;
                            ctx.getSource().sendSuccess(() -> Component.literal("§b[Kill30] Hazard interval set to " + intervalSeconds + "s."), true);
                            return 1;
                        })))
                .then(Commands.literal("preptime")
                    .then(Commands.argument("seconds", IntegerArgumentType.integer(0, 1800))
                        .executes(ctx -> {
                            prepSeconds = IntegerArgumentType.getInteger(ctx, "seconds");
                            playerPrepTicks.clear();
                            prepCompleted.clear();
                            ctx.getSource().sendSuccess(() -> Component.literal("§b[Kill30] Empty-inventory prep time set to " + prepSeconds + "s."), true);
                            return 1;
                        })))
            );
        });
    }

    private Optional<EntityType<?>> entityType(String path) {
        return BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.fromNamespaceAndPath("minecraft", path));
    }

    private List<ServerPlayer> getSurvivalPlayers(MinecraftServer server) {
        List<ServerPlayer> result = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL) {
                result.add(player);
            }
        }
        return result;
    }

    private boolean isInventoryCompletelyEmpty(ServerPlayer player) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (!inv.getItem(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private List<ServerPlayer> getActiveSurvivalTargets(MinecraftServer server) {
        List<ServerPlayer> active = new ArrayList<>();
        for (ServerPlayer player : getSurvivalPlayers(server)) {
            if (!playerPrepTicks.containsKey(player.getUUID())) {
                active.add(player);
            }
        }
        return active;
    }

    private void onServerTick(MinecraftServer server) {
        if (!enabled) return;

        List<ServerPlayer> survivalPlayers = getSurvivalPlayers(server);
        if (survivalPlayers.isEmpty()) return;

        // Manage 300s preparation phase for players with empty inventories
        for (ServerPlayer player : survivalPlayers) {
            UUID uuid = player.getUUID();
            boolean emptyInv = isInventoryCompletelyEmpty(player);

            if (emptyInv && !prepCompleted.contains(uuid) && prepSeconds > 0) {
                int remaining = playerPrepTicks.getOrDefault(uuid, prepSeconds * 20) - 1;
                if (remaining > 0) {
                    playerPrepTicks.put(uuid, remaining);
                    if (remaining % 20 == 0) {
                        int sec = remaining / 20;
                        sendActionBar(List.of(player), "§aPrep Time (Empty Inv): §e§l" + sec + "s §7(pick up an item to start early)");
                    }
                } else {
                    playerPrepTicks.remove(uuid);
                    prepCompleted.add(uuid);
                    sendTitle(List.of(player), "§c§lPREP OVER!", "§eHazards every " + intervalSeconds + "s have started!", 0, 30, 10);
                }
            } else if (!emptyInv) {
                if (playerPrepTicks.remove(uuid) != null) {
                    sendTitle(List.of(player), "§e§lGAME ON!", "§7Item collected — hazards every " + intervalSeconds + "s!", 0, 25, 10);
                }
                prepCompleted.add(uuid);
            } else if (emptyInv && prepCompleted.contains(uuid)) {
                // Player died/cleared inventory later -> allow fresh prep phase again
                prepCompleted.remove(uuid);
                if (prepSeconds > 0) {
                    playerPrepTicks.put(uuid, prepSeconds * 20);
                }
            }
        }

        List<ServerPlayer> activeTargets = getActiveSurvivalTargets(server);
        if (activeTargets.isEmpty()) {
            ticksRemaining = intervalSeconds * 20;
            return;
        }

        ticksRemaining--;

        if (ticksRemaining % 20 == 0 && ticksRemaining > 0) {
            int secLeft = ticksRemaining / 20;
            if (secLeft <= 5 || secLeft == 10 || secLeft == 30 || secLeft == 60) {
                sendActionBar(activeTargets, "§cNext survival hazard in §e§l" + secLeft + "s");
            }
            if (secLeft <= 3) {
                sendTitle(activeTargets, "§c§l" + secLeft, "§7Something is coming...", 0, 22, 0);
                playSound(activeTargets, SoundEvents.NOTE_BLOCK_PLING.value(), 0.8f, 1.4f);
            }
        }

        if (ticksRemaining <= 0) {
            triggerRandomHazard(activeTargets);
            ticksRemaining = intervalSeconds * 20;
        }
    }

    private void triggerRandomHazard(List<ServerPlayer> targets) {
        if (targets.isEmpty()) return;

        for (ServerPlayer player : targets) {
            ServerLevel level = player.level();
            int roll = RANDOM.nextInt(7);

            switch (roll) {
                case 0 -> spawnAnvilBurst(level, player.blockPosition());
                case 1 -> spawnPrimedTntNearby(level, player.blockPosition());
                case 2 -> strikeLightningNearby(level, player.blockPosition());
                case 3 -> launchFireballAtPlayer(level, player);
                case 4 -> spawnSandOrGravelDrop(level, player.blockPosition());
                case 5 -> createFireRing(level, player.blockPosition());
                case 6 -> spawnHostileMobsNearby(level, player.blockPosition());
            }

            playSound(List.of(player), SoundEvents.WITHER_SPAWN, 0.5f, 1.2f);
        }

        sendTitle(targets, "§4§lWATCH OUT!", "§cThe game just tried to get you!", 0, 30, 10);
    }

    private void spawnAnvilBurst(ServerLevel level, BlockPos center) {
        for (int i = 0; i < 4; i++) {
            int ox = randomOffset(2, 4);
            int oz = randomOffset(2, 4);
            BlockPos dropPos = new BlockPos(center.getX() + ox, Math.min(level.getMaxY() - 2, center.getY() + 10 + i), center.getZ() + oz);
            if (level.getBlockState(dropPos).isAir()) {
                level.setBlock(dropPos, Blocks.ANVIL.defaultBlockState(), 3);
            }
        }
    }

    private void spawnPrimedTntNearby(ServerLevel level, BlockPos center) {
        entityType("tnt").ifPresent(type -> {
            Entity created = type.create(level, EntitySpawnReason.EVENT);
            if (created instanceof PrimedTnt tnt) {
                int ox = randomOffset(2, 4);
                int oz = randomOffset(2, 4);
                tnt.setPos(center.getX() + ox + 0.5, center.getY() + 1.0, center.getZ() + oz + 0.5);
                tnt.setFuse(60);
                level.addFreshEntity(tnt);
            }
        });
    }

    private void strikeLightningNearby(ServerLevel level, BlockPos center) {
        entityType("lightning_bolt").ifPresent(type -> {
            int ox = randomOffset(1, 3);
            int oz = randomOffset(1, 3);
            BlockPos strikePos = new BlockPos(center.getX() + ox, center.getY(), center.getZ() + oz);
            type.spawn(level, strikePos, EntitySpawnReason.EVENT);
        });
    }

    private void launchFireballAtPlayer(ServerLevel level, ServerPlayer player) {
        entityType("fireball").ifPresent(type -> {
            Entity created = type.create(level, EntitySpawnReason.EVENT);
            if (created instanceof LargeFireball fireball) {
                Vec3 eyePos = player.getEyePosition();
                int ox = randomOffset(6, 9);
                int oz = randomOffset(6, 9);
                double startX = player.getX() + ox;
                double startY = player.getY() + 5.0;
                double startZ = player.getZ() + oz;

                Vec3 dir = new Vec3(eyePos.x - startX, eyePos.y - startY, eyePos.z - startZ).normalize().scale(0.65);
                fireball.setPos(startX, startY, startZ);
                fireball.setDeltaMovement(dir);
                level.addFreshEntity(fireball);
            }
        });
    }

    private void spawnSandOrGravelDrop(ServerLevel level, BlockPos center) {
        var blockState = RANDOM.nextBoolean() ? Blocks.SAND.defaultBlockState() : Blocks.GRAVEL.defaultBlockState();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos pos = new BlockPos(center.getX() + dx, Math.min(level.getMaxY() - 2, center.getY() + 8), center.getZ() + dz);
                if (level.getBlockState(pos).isAir()) {
                    level.setBlock(pos, blockState, 3);
                }
            }
        }
    }

    private void createFireRing(ServerLevel level, BlockPos center) {
        int[][] offsets = {
            {2, 0}, {-2, 0}, {0, 2}, {0, -2},
            {2, 1}, {2, -1}, {-2, 1}, {-2, -1},
            {1, 2}, {-1, 2}, {1, -2}, {-1, -2}
        };
        for (int[] off : offsets) {
            BlockPos foot = new BlockPos(center.getX() + off[0], center.getY(), center.getZ() + off[1]);
            BlockPos below = foot.below();
            if (level.getBlockState(foot).isAir() && !level.getBlockState(below).isAir()) {
                level.setBlock(foot, Blocks.FIRE.defaultBlockState(), 3);
            }
        }
    }

    private void spawnHostileMobsNearby(ServerLevel level, BlockPos center) {
        String mobId = RANDOM.nextBoolean() ? "zombie" : "spider";
        entityType(mobId).ifPresent(type -> {
            for (int i = 0; i < 2; i++) {
                int ox = randomOffset(3, 5);
                int oz = randomOffset(3, 5);
                BlockPos spawnPos = new BlockPos(center.getX() + ox, center.getY(), center.getZ() + oz);
                type.spawn(level, spawnPos, EntitySpawnReason.EVENT);
            }
        });
    }

    private int randomOffset(int minAbs, int maxAbs) {
        int mag = minAbs + RANDOM.nextInt(Math.max(1, maxAbs - minAbs + 1));
        return RANDOM.nextBoolean() ? mag : -mag;
    }

    private void sendTitle(List<ServerPlayer> players, String title, String subtitle, int fadeIn, int stay, int fadeOut) {
        ClientboundSetTitlesAnimationPacket anim = new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut);
        ClientboundSetTitleTextPacket titlePkt = new ClientboundSetTitleTextPacket(Component.literal(title));
        ClientboundSetSubtitleTextPacket subPkt = new ClientboundSetSubtitleTextPacket(Component.literal(subtitle));

        for (ServerPlayer player : players) {
            player.connection.send(anim);
            player.connection.send(titlePkt);
            player.connection.send(subPkt);
        }
    }

    private void sendActionBar(List<ServerPlayer> players, String text) {
        Component msg = Component.literal(text);
        for (ServerPlayer player : players) {
            player.sendSystemMessage(msg, true);
        }
    }

    private void playSound(List<ServerPlayer> players, net.minecraft.sounds.SoundEvent sound, float volume, float pitch) {
        for (ServerPlayer player : players) {
            player.level().playSound(null, player.getX(), player.getY(), player.getZ(), sound, SoundSource.MASTER, volume, pitch);
        }
    }
}
