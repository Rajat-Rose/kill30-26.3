package com.rajat.kill30;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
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
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.*;

public class Kill30Mod implements ModInitializer {

    private static final Random RANDOM = new Random();
    private static final int TOTAL_HAZARDS = 30;

    private static boolean enabled = true;
    private static int intervalSeconds = 60;
    private static int prepSeconds = 300;
    private static int ticksRemaining = 60 * 20;

    // Remaining prep ticks per player UUID (granted only on join/spawn or after death/respawn)
    private static final Map<UUID, Integer> playerPrepTicks = new HashMap<>();

    @Override
    public void onInitialize() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (prepSeconds > 0) {
                playerPrepTicks.put(handler.player.getUUID(), prepSeconds * 20);
            }
        });

        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (!alive && prepSeconds > 0) {
                playerPrepTicks.put(newPlayer.getUUID(), prepSeconds * 20);
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("kill30")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("start")
                    .executes(ctx -> {
                        enabled = true;
                        ticksRemaining = intervalSeconds * 20;
                        ctx.getSource().sendSuccess(() -> Component.literal("§a[Kill30] Started (" + intervalSeconds + "s interval, " + prepSeconds + "s prep, " + TOTAL_HAZARDS + " hazards, Survival only)."), true);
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
                        ctx.getSource().sendSuccess(() -> Component.literal("§e[Kill30] Triggered 1 of " + TOTAL_HAZARDS + " hazards on active Survival players!"), true);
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
                            ctx.getSource().sendSuccess(() -> Component.literal("§b[Kill30] Spawn/respawn prep time set to " + prepSeconds + "s."), true);
                            return 1;
                        })))
            );
        });
    }

    private Optional<EntityType<?>> entityType(String path) {
        return BuiltInRegistries.ENTITY_TYPE.getOptional(Identifier.fromNamespaceAndPath("minecraft", path));
    }

    private Optional<MobEffect> mobEffect(String path) {
        return BuiltInRegistries.MOB_EFFECT.getOptional(Identifier.fromNamespaceAndPath("minecraft", path));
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

        for (ServerPlayer player : survivalPlayers) {
            UUID uuid = player.getUUID();
            Integer prepLeft = playerPrepTicks.get(uuid);
            if (prepLeft != null) {
                int nextPrep = prepLeft - 1;
                if (nextPrep > 0) {
                    playerPrepTicks.put(uuid, nextPrep);
                    if (nextPrep % 20 == 0) {
                        int sec = nextPrep / 20;
                        sendActionBar(List.of(player), "§aPrep Time Remaining: §e§l" + sec + "s");
                    }
                } else {
                    playerPrepTicks.remove(uuid);
                    sendTitle(List.of(player), "§c§lPREP OVER!", "§e30 Hazards active every " + intervalSeconds + "s!", 0, 30, 10);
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
                sendTitle(activeTargets, "§c§l" + secLeft, "§71 of 30 hazards incoming...", 0, 22, 0);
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
            BlockPos pos = player.blockPosition();
            int roll = RANDOM.nextInt(TOTAL_HAZARDS);

            String hazardName = switch (roll) {
                case 0 -> { spawnAnvilBurst(level, pos); yield "Anvil Rain"; }
                case 1 -> { spawnPrimedTntNearby(level, pos, 1, 60); yield "Primed TNT"; }
                case 2 -> { strikeLightningNearby(level, pos); yield "Lightning Strike"; }
                case 3 -> { launchFireballAtPlayer(level, player); yield "Ghast Fireball"; }
                case 4 -> { spawnSandOrGravelDrop(level, pos); yield "Falling Sand/Gravel"; }
                case 5 -> { createFireRing(level, pos); yield "Ring of Fire"; }
                case 6 -> { spawnMobPair(level, pos, RANDOM.nextBoolean() ? "zombie" : "spider", 2); yield "Monster Ambush"; }
                case 7 -> { spawnChargedCreeperNearby(level, pos); yield "Charged Creeper"; }
                case 8 -> { shootProjectileVolley(level, player, "arrow", 5, 1.6); yield "Arrow Volley"; }
                case 9 -> { placeBlockTrap(level, pos, Blocks.COBWEB.defaultBlockState()); yield "Cobweb Trap"; }
                case 10 -> { applyRandomDebuff(player); yield "Hex Debuff"; }
                case 11 -> { spawnMobPair(level, pos, "silverfish", 4); yield "Silverfish Swarm"; }
                case 12 -> { placeLavaPocket(level, pos); yield "Lava Spill"; }
                case 13 -> { spawnMobPair(level, pos, "skeleton", 2); yield "Skeleton Firing Squad"; }
                case 14 -> { spawnMobPair(level, pos, "pillager", 2); yield "Pillager Raid"; }
                case 15 -> { launchPlayerUpward(player); yield "Sky Launch"; }
                case 16 -> { applySpecificEffect(player, "levitation", 4 * 20, 1); yield "Sudden Levitation"; }
                case 17 -> { corruptFloorToMagma(level, pos); yield "Magma Floor"; }
                case 18 -> { spawnMobPair(level, pos, "wither_skeleton", 1); yield "Wither Skeleton"; }
                case 19 -> { spawnMobPair(level, pos, "cave_spider", 2); yield "Cave Spider Nest"; }
                case 20 -> { spawnTntMinecartNearby(level, pos); yield "TNT Minecart"; }
                case 21 -> { applyFatigueAndWeakness(player); yield "Sudden Exhaustion"; }
                case 22 -> { spawnMobPair(level, pos, "witch", 1); yield "Witch Brew"; }
                case 23 -> { spawnPhantomsAbove(level, pos); yield "Phantom Dive"; }
                case 24 -> { spawnMobPair(level, pos, "vex", 2); yield "Vex Haunting"; }
                case 25 -> { spawnMobPair(level, pos, RANDOM.nextBoolean() ? "slime" : "magma_cube", 2); yield "Bouncing Blobs"; }
                case 26 -> { shootProjectileVolley(level, player, "snowball", 8, 1.8); yield "Knockback Barrage"; }
                case 27 -> { randomShortTeleport(level, player); yield "Spatial Glitch"; }
                case 28 -> { placeBlockTrap(level, pos, Blocks.SWEET_BERRY_BUSH.defaultBlockState()); yield "Thorny Snare"; }
                default -> { spawnPrimedTntNearby(level, pos, 3, 70); yield "Triple TNT Panic"; }
            };

            playSound(List.of(player), SoundEvents.WITHER_SPAWN, 0.5f, 1.2f);
            sendTitle(List.of(player), "§4§lWATCH OUT!", "§cHazard #" + (roll + 1) + "/30: §e" + hazardName, 0, 35, 10);
        }
    }

    // 1. Anvil Rain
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

    // 2 & 30. Primed TNT (Single or Triple)
    private void spawnPrimedTntNearby(ServerLevel level, BlockPos center, int count, int fuseTicks) {
        entityType("tnt").ifPresent(type -> {
            for (int i = 0; i < count; i++) {
                Entity created = type.create(level, EntitySpawnReason.EVENT);
                if (created instanceof PrimedTnt tnt) {
                    int ox = randomOffset(2, 5);
                    int oz = randomOffset(2, 5);
                    tnt.setPos(center.getX() + ox + 0.5, center.getY() + 1.0, center.getZ() + oz + 0.5);
                    tnt.setFuse(fuseTicks);
                    level.addFreshEntity(tnt);
                }
            }
        });
    }

    // 3. Lightning Strike
    private void strikeLightningNearby(ServerLevel level, BlockPos center) {
        entityType("lightning_bolt").ifPresent(type -> {
            int ox = randomOffset(1, 3);
            int oz = randomOffset(1, 3);
            BlockPos strikePos = new BlockPos(center.getX() + ox, center.getY(), center.getZ() + oz);
            type.spawn(level, strikePos, EntitySpawnReason.EVENT);
        });
    }

    // 4. Ghast Fireball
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

    // 5. Sand or Gravel Drop
    private void spawnSandOrGravelDrop(ServerLevel level, BlockPos center) {
        BlockState blockState = RANDOM.nextBoolean() ? Blocks.SAND.defaultBlockState() : Blocks.GRAVEL.defaultBlockState();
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

    // 6. Fire Ring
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

    // 7, 12, 14, 15, 19, 20, 23, 25, 26. Generic Mob Spawner
    private void spawnMobPair(ServerLevel level, BlockPos center, String mobId, int count) {
        entityType(mobId).ifPresent(type -> {
            for (int i = 0; i < count; i++) {
                int ox = randomOffset(3, 5);
                int oz = randomOffset(3, 5);
                BlockPos spawnPos = new BlockPos(center.getX() + ox, center.getY(), center.getZ() + oz);
                type.spawn(level, spawnPos, EntitySpawnReason.EVENT);
            }
        });
    }

    // 8. Charged Creeper
    private void spawnChargedCreeperNearby(ServerLevel level, BlockPos center) {
        entityType("creeper").ifPresent(type -> {
            int ox = randomOffset(3, 5);
            int oz = randomOffset(3, 5);
            BlockPos spawnPos = new BlockPos(center.getX() + ox, center.getY(), center.getZ() + oz);
            Entity created = type.spawn(level, spawnPos, EntitySpawnReason.EVENT);
            if (created instanceof Creeper creeper) {
                Entity bolt = EntityType.LIGHTNING_BOLT.create(level, EntitySpawnReason.EVENT);
                if (bolt != null) {
                    creeper.thunderHit(level, (net.minecraft.world.entity.LightningBolt) bolt);
                    creeper.clearFire();
                }
            }
        });
    }

    // 9 & 27. Projectile Volley (Arrows or Knockback Snowballs)
    private void shootProjectileVolley(ServerLevel level, ServerPlayer player, String projectileId, int count, double speed) {
        entityType(projectileId).ifPresent(type -> {
            Vec3 target = player.getEyePosition();
            for (int i = 0; i < count; i++) {
                Entity created = type.create(level, EntitySpawnReason.EVENT);
                if (created != null) {
                    int ox = randomOffset(5, 7);
                    int oz = randomOffset(5, 7);
                    double sx = player.getX() + ox;
                    double sy = player.getY() + 2.8 + i * 0.35;
                    double sz = player.getZ() + oz;

                    Vec3 vel = new Vec3(target.x - sx, target.y - sy, target.z - sz).normalize().scale(speed);
                    created.setPos(sx, sy, sz);
                    created.setDeltaMovement(vel);
                    level.addFreshEntity(created);
                }
            }
        });
    }

    // 10 & 29. Cobweb or Berry Bush Trap
    private void placeBlockTrap(ServerLevel level, BlockPos center, BlockState state) {
        int[][] offsets = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {-1, -1}
        };
        for (int[] off : offsets) {
            BlockPos pos = new BlockPos(center.getX() + off[0], center.getY(), center.getZ() + off[1]);
            if (level.getBlockState(pos).isAir() && !level.getBlockState(pos.below()).isAir()) {
                level.setBlock(pos, state, 3);
            }
        }
    }

    // 11. Random Hex Debuff
    private void applyRandomDebuff(ServerPlayer player) {
        String[] effects = {"poison", "slowness", "blindness", "hunger"};
        String chosen = effects[RANDOM.nextInt(effects.length)];
        int duration = chosen.equals("poison") ? 5 * 20 : 8 * 20;
        applySpecificEffect(player, chosen, duration, 0);
    }

    // 13. Lava Pocket (3-4 blocks away so player has time to dodge)
    private void placeLavaPocket(ServerLevel level, BlockPos center) {
        int ox = randomOffset(3, 4);
        int oz = randomOffset(3, 4);
        BlockPos pos = new BlockPos(center.getX() + ox, center.getY(), center.getZ() + oz);
        if (level.getBlockState(pos).isAir() && !level.getBlockState(pos.below()).isAir()) {
            level.setBlock(pos, Blocks.LAVA.defaultBlockState(), 3);
        }
    }

    // 16. Sky Launch
    private void launchPlayerUpward(ServerPlayer player) {
        Vec3 cur = player.getDeltaMovement();
        player.setDeltaMovement(cur.x, 1.35, cur.z);
        player.hurtMarked = true;
    }

    // 17. Specific Mob Effect Helper
    private void applySpecificEffect(ServerPlayer player, String effectId, int durationTicks, int amplifier) {
        mobEffect(effectId).ifPresent(effect ->
            player.addEffect(new MobEffectInstance(effect, durationTicks, amplifier, false, true))
        );
    }

    // 18. Magma Floor Patch
    private void corruptFloorToMagma(ServerLevel level, BlockPos center) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos floor = new BlockPos(center.getX() + dx, center.getY() - 1, center.getZ() + dz);
                BlockState state = level.getBlockState(floor);
                if (!state.isAir() && state.getDestroySpeed(level, floor) >= 0 && state.getBlock() != Blocks.CHEST) {
                    level.setBlock(floor, Blocks.MAGMA_BLOCK.defaultBlockState(), 3);
                }
            }
        }
    }

    // 21. TNT Minecart Drop
    private void spawnTntMinecartNearby(ServerLevel level, BlockPos center) {
        entityType("tnt_minecart").ifPresent(type -> {
            int ox = randomOffset(3, 5);
            int oz = randomOffset(3, 5);
            BlockPos spawnPos = new BlockPos(center.getX() + ox, center.getY() + 2, center.getZ() + oz);
            type.spawn(level, spawnPos, EntitySpawnReason.EVENT);
        });
    }

    // 22. Sudden Exhaustion (Mining Fatigue + Weakness)
    private void applyFatigueAndWeakness(ServerPlayer player) {
        applySpecificEffect(player, "mining_fatigue", 10 * 20, 1);
        applySpecificEffect(player, "weakness", 10 * 20, 0);
    }

    // 24. Phantoms Above
    private void spawnPhantomsAbove(ServerLevel level, BlockPos center) {
        entityType("phantom").ifPresent(type -> {
            for (int i = 0; i < 2; i++) {
                int ox = randomOffset(3, 6);
                int oz = randomOffset(3, 6);
                BlockPos spawnPos = new BlockPos(center.getX() + ox, Math.min(level.getMaxY() - 2, center.getY() + 7), center.getZ() + oz);
                type.spawn(level, spawnPos, EntitySpawnReason.EVENT);
            }
        });
    }

    // 28. Random Short Teleport
    private void randomShortTeleport(ServerLevel level, ServerPlayer player) {
        BlockPos origin = player.blockPosition();
        for (int attempt = 0; attempt < 10; attempt++) {
            int ox = randomOffset(6, 12);
            int oz = randomOffset(6, 12);
            BlockPos candidate = new BlockPos(origin.getX() + ox, origin.getY(), origin.getZ() + oz);
            if (level.getBlockState(candidate).isAir() && level.getBlockState(candidate.above()).isAir() && !level.getBlockState(candidate.below()).isAir()) {
                player.teleportTo(candidate.getX() + 0.5, candidate.getY(), candidate.getZ() + 0.5);
                return;
            }
        }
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
