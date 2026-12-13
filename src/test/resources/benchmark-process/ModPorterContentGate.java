package com.modporter.validation;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PlaceOnWaterBlockItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One owned integrated world, one live registry entry at a time. No synthetic item or entity implementations. */
abstract class ModPorterContentGate {
    private static final Logger LOG = LoggerFactory.getLogger("ModPorterContent");
    private static final Gson JSON = new Gson();
    private enum Kind { MOB, BLOCK, ITEM }
    private record Subject(Kind kind, String id, Item item, EntityType<?> type) {}
    private record Live(Subject subject, int networkId, UUID uuid, BlockPos pos, String placed, int startTick) {}
    private final String namespace;
    private record Companion(String id, int networkId, UUID uuid) {}
    private Companion companion;
    private boolean holdingTicks;
    private boolean activated;
    private CompletableFuture<List<Companion>> outcome;
    private List<Companion> spawnedByPlacement = List.of();
    private Set<UUID> beforeActivation = Set.of();
    private final com.google.gson.JsonObject policy = com.google.gson.JsonParser.parseString(new String(
        java.util.Base64.getDecoder().decode(System.getProperty("modporter.dimensionPolicy")),
        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
    private final com.google.gson.JsonObject placements = policy.getAsJsonObject("consumedPlacements");
    private final com.google.gson.JsonObject summonItems = policy.getAsJsonObject("summonItems");
    private final com.google.gson.JsonObject companionMobs = policy.getAsJsonObject("companionMobs");
    private final List<Subject> subjects = new ArrayList<>();
    private final Map<String, List<String>> inventory = new LinkedHashMap<>();
    private final Map<String, Object> completed = new LinkedHashMap<>();
    private final List<ItemStack> savedSlots = new ArrayList<>();
    private final Set<UUID> originalEntities = new HashSet<>();
    private MinecraftServer server;
    private UUID playerId;
    private BlockPos center;
    private double x, y, z;
    private float yaw, pitch;
    private boolean flying;
    private int index;
    private CompletableFuture<Live> pending;
    private Live current;
    private int waiting;
    private int waitServerTick;
    private long waitStarted;

    private void resetWait() {
        waiting = 0;
        waitServerTick = server.getTickCount();
        waitStarted = System.nanoTime();
    }

    // A synchronous integrated-server save can occupy many client ticks.
    // Never credit an input before the server actually handled it, and bound
    // the wait even when the server has stopped ticking entirely.
    static boolean timedOut(int clientTicks, int serverTicks, long nanos) {
        return (clientTicks > 240 && serverTicks > 240) || nanos >= 60_000_000_000L;
    }
    private int confirmed;
    private enum Input {
        ATTACK_AIR, ATTACK_BLOCK, ATTACK_ENTITY, USE_AIR, USE_ENTITY, USE_BLOCK;
        boolean attack() { return name().startsWith("ATTACK_"); }
    }
    private final List<String> dispatched = new ArrayList<>();
    private Input issued;
    private boolean observed;
    private CompletableFuture<UUID> target;
    private UUID targetId;
    private int targetNetworkId = -1;
    private record GroundProof(UUID uuid, Item item, int ticks, boolean probedFloor) {}
    private GroundProof groundProof;
    private Set<UUID> beforeDrop = Set.of();
    private ItemStack primedStack;
    private int aimTicks;
    private boolean restoring;
    private CompletableFuture<Boolean> serverRestored;
    private CompletableFuture<Boolean> inventoryRestored;
    private int lastNetworkId = -1;
    private int settle;
    private boolean done;

    ModPorterContentGate(String namespace) {
        this.namespace = namespace;
    }

    abstract Entity spawn(EntityType<?> type, ServerLevel level, BlockPos pos);

    abstract void resetCooldown(ServerPlayer player, ItemStack stack);

    final int size() {
        return subjects.size();
    }

    final Map<String, Object> evidence() {
        if (!done) throw new IllegalStateException("Incomplete in-world coverage");
        return Map.of("schema", "modporter.world-content.v1", "namespace", namespace,
            "inventory", inventory, "observations", completed, "player", playerId.toString(), "restored", true);
    }

    /** Called by the native interaction event, after Minecraft has dispatched the matching key binding. */
    final void interaction(InteractionHand hand, boolean attack, boolean use) {
        if (current == null || hand != InteractionHand.MAIN_HAND || issued == null || observed) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.player.getMainHandItem().getItem() != current.subject().item()) return;
        if ((issued.attack() ? attack : use) && matchesTarget(mc, issued)) {
            dispatched.add(issued.name());
            observed = true;
        }
    }

    final boolean tick(Minecraft mc) {
        try {
            return tickContent(mc);
        } catch (RuntimeException | Error failure) {
            if (server != null) server.execute(this::releaseTicks);
            throw failure;
        }
    }

    private boolean tickContent(Minecraft mc) {
        if (done) return true;
        if (server == null) {
            server = mc.getSingleplayerServer();
            if (server == null || mc.player == null || mc.level == null || !mc.level.dimension().equals(Level.OVERWORLD)) {
                throw new IllegalStateException("Content gate requires an isolated singleplayer overworld");
            }
            playerId = mc.player.getUUID();
            resetWait();
            pending = server.submit(this::start);
            return false;
        }
        if (mc.getSingleplayerServer() != server || mc.player == null || !playerId.equals(mc.player.getUUID())
                || mc.level == null || !mc.level.dimension().equals(Level.OVERWORLD) || !mc.player.isAlive()) {
            throw new IllegalStateException("Lost client player during content check " + current);
        }
        if (pending != null && pending.isDone()) {
            current = pending.join();
            pending = null;
            resetWait();
            confirmed = settle = aimTicks = 0;
            dispatched.clear();
            issued = null;
            observed = false;
            restoring = current == null;
            if (restoring) {
                inventoryRestored = null;
                serverRestored = null;
            }
        }
        if (timedOut(++waiting, server.getTickCount() - waitServerTick, System.nanoTime() - waitStarted)) {
            throw new IllegalStateException("Timed out verifying " + current + " inputs=" + dispatched
                + " expected=" + (issued == null && dispatched.size() < Input.values().length
                    ? Input.values()[dispatched.size()] : issued)
                + " hit=" + (mc.hitResult instanceof EntityHitResult hit ? hit.getEntity() : mc.hitResult)
                + " held=" + mc.player.getMainHandItem() + " screen=" + mc.screen + " restoring=" + restoring
                + " key=" + issued + " observed=" + observed + " aiming=" + aimTicks
                + " player=" + mc.player.position() + " target=" + targetId + " networkId=" + targetNetworkId
                + " clientTarget=" + (targetNetworkId < 0 ? null : mc.level.getEntity(targetNetworkId))
                + " usingItem=" + mc.player.isUsingItem() + " prepared=" + (target != null && target.isDone())
                + " serverTick=" + server.getTickCount() + " serverThread=" +
                    java.util.Arrays.toString(server.getRunningThread().getStackTrace()));
        }
        if (pending != null) return false;
        if (restoring) {
            // The return trip can pick up drops at the spawn point after the server
            // teleports the player. Restore the original inventory exactly once, after
            // the client acknowledges the position and the return area has settled.
            if (center != null) {
                if (mc.player.distanceToSqr(x, y, z) > 1.0) return false;
                if (inventoryRestored == null) {
                    if (++settle < 12) return false;
                    settle = 0;
                    inventoryRestored = server.submit(this::restoreInventory);
                    return false;
                }
                if (!inventoryRestored.isDone() || !inventoryRestored.join()) return false;
            }
            // Both sides must stay clean after restoration. Never retry an inventory write.
            if (!restored(mc.player) || (center != null && (!clear(mc.level) ||
                    (lastNetworkId != -1 && mc.level.getEntity(lastNetworkId) != null)))) {
                settle = 0;
                return false;
            }
            if (serverRestored == null) {
                serverRestored = server.submit(this::verifyRestoration);
                return false;
            }
            if (!serverRestored.isDone() || !serverRestored.join()) return false;
            if (++settle < 2) {
                serverRestored = server.submit(this::verifyRestoration);
                return false;
            }
            done = true;
            LOG.info("[ModPorterContent] RESTORED {} {}", namespace, playerId);
            LOG.info("[ModPorterContent] PASS {} {}", namespace, completed.size());
            return true;
        }
        if (current.subject().kind() == Kind.ITEM && current.networkId() == -7) {
            Live live = current;
            if (server.getTickCount() - live.startTick() < 2) return false;
            pending = server.submit(() -> resolveDrop(live));
            return false;
        }
        if (current.subject().kind() == Kind.BLOCK && current.networkId() == -6) {
            Live live = current;
            if (server.getTickCount() - live.startTick() < 4
                    || !blockId(mc.level.getBlockState(live.pos().west()).getBlock()).equals(live.placed())
                    || mc.player.getMainHandItem().getItem() != live.subject().item()) return false;
            pending = server.submit(() -> primePlacement(live));
            return false;
        }
        if (current.subject().kind() == Kind.BLOCK && current.networkId() == -5) {
            Live live = current;
            if (!ItemStack.matches(mc.player.getMainHandItem(), primedStack)
                    || !blockId(mc.level.getBlockState(live.pos().west()).getBlock()).equals(live.placed())) return false;
            pending = server.submit(() -> placePrimed(live));
            return false;
        }
        if (current.subject().kind() == Kind.BLOCK && current.networkId() == -4) {
            Live live = current;
            if (!blockId(mc.level.getBlockState(live.pos()).getBlock()).equals(live.placed())
                    || mc.player.getMainHandItem().getItem() != live.subject().item()) return false;
            pending = server.submit(() -> convertInPlace(live));
            return false;
        }
        if (current.subject().kind() == Kind.BLOCK && current.networkId() == -3) {
            Live live = current;
            var link = linkPlacement(live.subject());
            if (server.getTickCount() - live.startTick() < link.get("waitTicks").getAsInt()) return false;
            if (!anchorsPresent(mc.level, live.pos(), link.get("anchor").getAsString())) return false;
            pending = server.submit(() -> finishLink(live));
            return false;
        }
        if (current.subject().kind() == Kind.BLOCK && current.networkId() == -2) {
            if (!mc.level.tickRateManager().isFrozen() || ++settle < 2) return false;
            Live live = current;
            pending = server.submit(() -> {
                if (!holdingTicks || server.tickRateManager().runsNormally()) {
                    throw new IllegalStateException("Could not hold the first tick for " + live.subject().id());
                }
                return placeBlock(player(), server.overworld(), live.subject(), live.pos());
            });
            return false;
        }
        if (current.subject().kind() == Kind.MOB && current.networkId() == -1) {
            // Some creatures check their substrate on the first tick on both sides.
            // Do not spawn until the client sees the same ground and fluid as the server.
            BlockPos pos = current.pos();
            if (!mc.level.isLoaded(pos) || !current.placed().equals(habitat(mc.level, pos))) return false;
            if (companion != null && !companionPresent(mc.level)) return false;
            Live prepared = current;
            pending = server.submit(() -> spawnPrepared(prepared));
            return false;
        }
        if (activated) {
            if (!observeActivation(mc)) return false;
            activated = false;
            outcome = null;
        } else if (current.subject().kind() == Kind.ITEM && (target != null || issued != null)) {
            if (!exerciseInput(mc)) return false;
        } else {
            if (!visible(mc)) return false;
            // Sign-like blocks can open an editor as part of placement. Close it while its
            // block entity still exists so the native update reaches the original target.
            if (current.subject().kind() == Kind.BLOCK && mc.screen != null) {
                mc.screen.onClose();
                confirmed = 0;
                return false;
            }
            if (++confirmed < (current.subject().kind() == Kind.MOB ? 8 : 2)) return false;
            if (current.subject().kind() == Kind.BLOCK && placements.has(current.subject().id())) {
                // Placement was observed on both sides. Now run the normal world ticks and
                // demand the declared replacement entities, never a surviving placeholder.
                activated = true;
                Live live = current;
                outcome = server.submit(() -> {
                    if (!holdingTicks || !blockId(server.overworld().getBlockState(live.pos()).getBlock()).equals(live.placed())) {
                        throw new IllegalStateException("Placement vanished before activation: " + live.subject().id());
                    }
                    releaseTicks();
                    return List.of();
                });
                return false;
            }
            if (current.subject().kind() == Kind.ITEM) {
                nextInput();
                return false;
            }
        }
        Live subject = current;
        current = null;
        pending = server.submit(() -> finish(subject));
        return false;
    }

    private void nextInput() {
        Input input = Input.values()[dispatched.size()];
        Live live = current;
        // A new attempt begins only after the preceding input was witnessed.
        // Apply the same deadline to each action regardless of time spent by the previous one.
        resetWait();
        targetNetworkId = -1;
        target = server.submit(() -> prepareTarget(live, input));
        issued = null;
        observed = false;
        aimTicks = settle = 0;
    }

    private UUID prepareTarget(Live live, Input input) {
        ServerPlayer player = player();
        ServerLevel level = server.overworld();
        if (input == Input.ATTACK_AIR) {
            // visible() has already witnessed both the held item and this grounded entity
            // on the client. Seal the same live drop on the server, then remove it before
            // testing actions that can move or destroy nearby item entities.
            Entity drop = level.getEntity(live.networkId());
            // A stationary item without gravity periodically moves by zero.
            // Vanilla then clears onGround even when its box is exactly on the
            // floor. Recheck that collision without setting the flag ourselves.
            boolean probed = false;
            if (drop instanceof ItemEntity && live.uuid().equals(drop.getUUID()) && drop.isAlive()
                    && matchesDrop(drop, live.subject()) && !drop.onGround() && drop.isNoGravity()
                    && drop.getDeltaMovement().y == 0 && drop.getBoundingBox().minY == live.pos().getY()
                    && level.getBlockState(drop.blockPosition().below()).is(Blocks.STONE)) {
                Vec3 point = drop.position();
                drop.move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0, -1.0 / 64, 0));
                if (!drop.position().equals(point)) throw new IllegalStateException("Drop was above the floor " + live.subject().id());
                probed = true;
            }
            if (drop == null || !live.uuid().equals(drop.getUUID()) || !drop.isAlive()
                    || !drop.onGround() || !matchesDrop(drop, live.subject())
                    || player.getMainHandItem().getItem() != live.subject().item() || drop.tickCount <= live.startTick()) {
                throw new IllegalStateException("Missing ground or held stack for " + live.subject().id()
                    + " held=" + player.getMainHandItem() + " entity=" + drop
                    + (drop == null ? "" : " grounded=" + drop.onGround() + " gravityDisabled=" + drop.isNoGravity()
                        + " position=" + drop.position() + " velocity=" + drop.getDeltaMovement()));
            }
            groundProof = new GroundProof(drop.getUUID(), live.subject().item(), drop.tickCount - live.startTick(), probed);
            drop.discard();
        }
        if (player.containerMenu != player.inventoryMenu) player.closeContainer();
        player.stopUsingItem();
        resetArea(level, true);
        clearProducts(level);
        resetPosition(player);
        ItemStack stack = live.subject().item().getDefaultInstance();
        resetCooldown(player, stack);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        player.inventoryMenu.broadcastChanges();
        if (input == Input.ATTACK_ENTITY || input == Input.USE_ENTITY) {
            Entity entity = spawn(EntityType.COW, level, interactionEntityPos(live));
            if (!(entity instanceof Mob mob)) throw new IllegalStateException("Cannot spawn interaction target");
            mob.setNoAi(true);
            // A multi-block mining action can still remove the floor after the reset.
            // Keep the next living target in reach without interfering with the attack.
            mob.setNoGravity(true);
            mob.setDeltaMovement(Vec3.ZERO);
            targetNetworkId = mob.getId();
            return mob.getUUID();
        }
        return null;
    }

    // Keep the cow out of the next block ray even if a removal packet is still in flight.
    // Both points stay within vanilla interaction reach of the same observation position.
    private static BlockPos interactionEntityPos(Live live) {
        return live.pos().offset(2, 0, -1);
    }

    private boolean matchesTarget(Minecraft mc, Input input) {
        if (mc.hitResult == null) return false;
        return switch (input) {
            case ATTACK_AIR, USE_AIR -> mc.hitResult.getType() == HitResult.Type.MISS;
            case ATTACK_BLOCK, USE_BLOCK -> mc.hitResult instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(current.pos().below())
                && hit.getDirection() == Direction.UP;
            case ATTACK_ENTITY, USE_ENTITY -> mc.hitResult instanceof EntityHitResult hit
                && hit.getEntity().isAlive() && hit.getEntity().getUUID().equals(targetId);
        };
    }

    private boolean exerciseInput(Minecraft mc) {
        if (!target.isDone()) return false;
        targetId = target.join();
        if (issued == null) {
            if (mc.screen != null || mc.player.isUsingItem()
                    || mc.player.getMainHandItem().getItem() != current.subject().item()) return false;
            Input input = Input.values()[dispatched.size()];
            Entity liveTarget = targetNetworkId < 0 ? null : mc.level.getEntity(targetNetworkId);
            if (targetId != null && (liveTarget == null || !liveTarget.isAlive()
                    || !targetId.equals(liveTarget.getUUID()))) return false;
            Vec3 aim = switch (input) {
                case ATTACK_AIR, USE_AIR -> mc.player.getEyePosition().add(0, 5, 1);
                case ATTACK_BLOCK, USE_BLOCK -> Vec3.atBottomCenterOf(current.pos());
                case ATTACK_ENTITY, USE_ENTITY -> liveTarget.getBoundingBox().getCenter();
            };
            // Let Minecraft ray trace the actual view; never inject a hit result or invoke the handler directly.
            mc.player.lookAt(EntityAnchorArgument.Anchor.EYES, aim);
            if (++aimTicks < 2 || !matchesTarget(mc, input)) return false;
            issued = input;
            KeyMapping.click((input.attack() ? mc.options.keyAttack : mc.options.keyUse).getKey());
            return false;
        }
        if (!observed || ++settle < (issued.attack() ? 2 : 4)) return false;
        if (mc.gameMode.isDestroying()) mc.gameMode.stopDestroyBlock();
        if (mc.player.isUsingItem()) mc.gameMode.releaseUsingItem(mc.player);
        if (mc.player.containerMenu != mc.player.inventoryMenu) mc.player.closeContainer();
        if (mc.screen != null) mc.screen.onClose();
        if (dispatched.size() < Input.values().length) {
            nextInput();
            return false;
        }
        target = null;
        return true;
    }

    private boolean visible(Minecraft mc) {
        if (!mc.level.isLoaded(current.pos())) return false;
        Subject subject = current.subject();
        if (subject.kind() == Kind.BLOCK) {
            if (attachmentFor(subject) != null) return attachmentPresent(mc.level, current);
            return blockId(mc.level.getBlockState(current.pos()).getBlock()).equals(current.placed())
                && (linkPlacement(subject) == null || anchorsPresent(mc.level, current.pos(), current.placed()))
                && supportsPresent(mc.level, current.pos(), subject.id());
        }
        Entity entity = mc.level.getEntity(current.networkId());
        if (entity == null || !entity.isAlive() || !entity.getUUID().equals(current.uuid())) return false;
        if (subject.kind() == Kind.MOB) return entity.getType() == subject.type() && entity.tickCount >= 2 &&
            (!usesBlockSummon(subject) || hasSummonedItem(subject, entity));
        return matchesDrop(entity, subject) && entity.onGround() && mc.player.getMainHandItem().getItem() == subject.item();
    }

    private ServerPlayer player() {
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null || !player.isAlive() || player.level() != server.overworld() || !player.isCreative()) {
            throw new IllegalStateException("Lost server player while exercising the mod registry");
        }
        return player;
    }

    private Live start() {
        ServerPlayer player = player();
        for (Kind kind : Kind.values()) inventory.put(kind.name(), new ArrayList<>());
        for (Item item : BuiltInRegistries.ITEM) {
            var id = BuiltInRegistries.ITEM.getKey(item);
            if (id == null || !id.getNamespace().equals(namespace)) continue;
            subjects.add(new Subject(item instanceof BlockItem ? Kind.BLOCK : Kind.ITEM, id.toString(), item, null));
        }
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            var id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            if (id == null || !id.getNamespace().equals(namespace)) continue;
            if (type.getCategory() != MobCategory.MISC || DefaultAttributes.hasSupplier(type)) {
                subjects.add(new Subject(Kind.MOB, id.toString(), null, type));
            }
        }
        subjects.sort(java.util.Comparator.comparing(Subject::kind).thenComparing(Subject::id));
        for (Subject subject : subjects) inventory.get(subject.kind().name()).add(subject.id());
        LOG.info("[ModPorterContent] BEGIN {} {}", namespace, JSON.toJson(inventory));
        if (subjects.isEmpty()) return null;
        x = player.getX();
        y = player.getY();
        z = player.getZ();
        yaw = player.getYRot();
        pitch = player.getXRot();
        flying = player.getAbilities().flying;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            savedSlots.add(player.getInventory().getItem(i).copy());
        }
        ServerLevel level = server.overworld();
        for (Entity entity : level.getAllEntities()) originalEntities.add(entity.getUUID());
        center = findAir(level, player.blockPosition());
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        resetArea(level, true);
        return prepare(player);
    }

    private static BlockPos findAir(ServerLevel level, BlockPos origin) {
        // The placement cell is two blocks ahead of the player. Keep the entire
        // four-block grid cell above the floor and in front of the player, including
        // at negative coordinates. Multi-block items must still place themselves.
        int baseY = origin.getY() + Math.floorMod(-origin.getY(), 4);
        int playerZ = origin.getZ() - Math.floorMod(origin.getZ() + 2, 4);
        for (int dy = 8; dy < 160; dy += 8) {
            BlockPos candidate = new BlockPos(origin.getX(), baseY + dy, playerZ);
            if (level.isOutsideBuildHeight(candidate.above(5))) break;
            boolean clear = true;
            for (BlockPos pos : BlockPos.betweenClosed(candidate.offset(-3, -1, -3), candidate.offset(3, 5, 5))) {
                if (!level.getBlockState(pos).isAir()) { clear = false; break; }
            }
            if (clear) return candidate;
        }
        throw new IllegalStateException("Cannot locate an empty region of the benchmark fixture");
    }

    private void resetArea(ServerLevel level, boolean floor) {
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-3, -1, -3), center.offset(3, 5, 5))) {
            Block block = floor && pos.getY() < center.getY() ? Blocks.STONE : Blocks.AIR;
            if (level.getBlockEntity(pos) != null) level.removeBlockEntity(pos);
            if (!level.getBlockState(pos).is(block)) level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    // A boss can push a flying player and an item can move them. Restore the
    // observation point before the next independent ray trace or interaction.
    private void resetPosition(ServerPlayer player) {
        Vec3 origin = Vec3.atBottomCenterOf(center);
        player.setDeltaMovement(Vec3.ZERO);
        if (player.position().distanceToSqr(origin) > 0.0001) {
            player.teleportTo(origin.x, origin.y, origin.z);
        }
    }

    private Live prepare(ServerPlayer player) {
        resetPosition(player);
        Subject subject = subjects.get(index);
        ServerLevel level = server.overworld();
        BlockPos pos = center.offset(0, 0, 2);
        LOG.info("[ModPorterContent] CHECK {} {}", subject.kind(), subject.id());
        if (subject.kind() == Kind.MOB) {
            var ground = spawnGround(subject);
            level.setBlock(pos.below(), ground.defaultBlockState(), Block.UPDATE_CLIENTS);
            MobCategory category = subject.type().getCategory();
            if (category == MobCategory.WATER_CREATURE || category == MobCategory.UNDERGROUND_WATER_CREATURE ||
                    category == MobCategory.WATER_AMBIENT || category == MobCategory.AXOLOTLS) {
                // Keep the pool inside the owned area and the player outside the water.
                for (var cell : BlockPos.betweenClosed(pos.offset(-2, 0, -1), pos.offset(2, 2, 2))) {
                    level.setBlock(cell, Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
            if (companionMobs.has(subject.id())) {
                String id = companionMobs.get(subject.id()).getAsString();
                EntityType<?> type = subjects.stream().filter(entry -> entry.kind() == Kind.MOB && entry.id().equals(id))
                    .map(Subject::type).findFirst().orElseThrow(() -> new IllegalStateException("Missing companion " + id));
                Entity owner = spawn(type, level, pos.offset(2, 0, 1));
                if (!(owner instanceof LivingEntity) || owner.getType() != type || !owner.isAlive()) {
                    throw new IllegalStateException("Failed to spawn companion " + id);
                }
                companion = new Companion(id, owner.getId(), owner.getUUID());
            }
            return new Live(subject, -1, null, pos, habitat(level, pos), server.getTickCount());
        }
        ItemStack stack = subject.item().getDefaultInstance();
        if (stack.isEmpty() || stack.getItem() != subject.item()) {
            throw new IllegalStateException("Missing default item stack: " + subject.id());
        }
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        player.inventoryMenu.broadcastChanges();
        if (player.getMainHandItem().getItem() != subject.item()) {
            throw new IllegalStateException("Server did not equip " + subject.id());
        }
        if (subject.kind() == Kind.BLOCK) {
            if (placements.has(subject.id())) {
                if (server.tickRateManager().isFrozen()) throw new IllegalStateException("Unexpected frozen test world");
                holdingTicks = true;
                server.tickRateManager().setFrozen(true);
                return new Live(subject, -2, null, pos, "", server.getTickCount());
            }
            return placeBlock(player, level, subject, pos);
        }
        // Keep the drop away from the block being mined and the native entity hit box.
        ItemEntity drop = new ItemEntity(level, pos.getX() - 1.5, pos.getY() + 0.05, pos.getZ() + 0.5, stack.copy());
        // A mod may disable gravity on the first entity tick. Release the stack
        // towards the floor so that the normal collision code establishes contact.
        // Only observed server and client onGround states count as evidence.
        drop.setDeltaMovement(0, -0.1, 0);
        String replacement = livingDrop(subject);
        if (replacement != null) {
            // NeoForge cancels the vanilla spawn and schedules its replacement.
            // An infinite pickup delay denotes a fake item to some custom drops.
            drop.setPickUpDelay(100);
            beforeDrop = new HashSet<>();
            for (Entity entity : level.getAllEntities()) beforeDrop.add(entity.getUUID());
            if (!subject.item().hasCustomEntity(stack) || level.addFreshEntity(drop))
                throw new IllegalStateException("Expected native drop replacement for " + subject.id());
            return new Live(subject, -7, null, pos, replacement, server.getTickCount());
        }
        drop.setNeverPickUp();
        if (!level.addFreshEntity(drop)) throw new IllegalStateException("Could not drop " + subject.id());
        return new Live(subject, drop.getId(), drop.getUUID(), pos, "", drop.tickCount);
    }

    private String livingDrop(Subject subject) {
        var mapping = policy.getAsJsonObject("livingDrops");
        return mapping != null && mapping.has(subject.id()) ? mapping.get(subject.id()).getAsString() : null;
    }

    private boolean matchesDrop(Entity entity, Subject subject) {
        String expected = livingDrop(subject);
        if (expected == null) return entity instanceof ItemEntity drop && drop.getItem().getItem() == subject.item();
        return entity instanceof LivingEntity living
            && BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString().equals(expected)
            && ItemStack.matches(living.getMainHandItem(), subject.item().getDefaultInstance());
    }

    private Live resolveDrop(Live live) {
        Entity found = null;
        for (Entity entity : server.overworld().getAllEntities()) {
            if (beforeDrop.contains(entity.getUUID()) || !entity.isAlive() || !matchesDrop(entity, live.subject())
                    || entity.distanceToSqr(live.pos().getX() - 1.5, live.pos().getY() + 0.05, live.pos().getZ() + 0.5) > 1)
                continue;
            if (found != null) throw new IllegalStateException("Duplicate replacement drop " + live.subject().id());
            found = entity;
        }
        if (found == null) throw new IllegalStateException("No matching replacement drop " + live.subject().id());
        beforeDrop = Set.of();
        return new Live(live.subject(), found.getId(), found.getUUID(), live.pos(), live.placed(), found.tickCount);
    }

    private Live placeBlock(ServerPlayer player, ServerLevel level, Subject subject, BlockPos pos) {
        var attachment = attachmentFor(subject);
        if (attachment != null) {
            var state = configuredBlock(attachment.get("host").getAsString(), attachment.getAsJsonObject("properties"));
            var result = ((BlockItem) subject.item()).getBlock();
            if (result == state.getBlock() || state.isAir() || !level.getBlockState(pos).isAir()
                    || !blockId(result).equals(subject.id()) || !level.setBlock(pos, state, Block.UPDATE_ALL))
                throw new IllegalStateException("Invalid attachment host for " + subject.id());
            var live = new Live(subject, -1, null, pos, blockId(result), server.getTickCount());
            if (attachmentPresent(level, live)) throw new IllegalStateException("Attachment already present");
            useAnchor(level, player, subject, pos);
            if (!attachmentPresent(level, live)) throw new IllegalStateException("No attachment " + subject.id());
            return live;
        }
        String primer = primerFor(subject);
        if (primer != null) {
            BlockPos source = pos.west();
            var state = configuredBlock(primer, new com.google.gson.JsonObject());
            if (holdingTicks || primedStack != null || state.isAir() || !level.getBlockState(pos).isAir()
                    || state.getBlock() == ((BlockItem) subject.item()).getBlock()
                    || state.getBlock().asItem() == subject.item())
                throw new IllegalStateException("Invalid placement source for " + subject.id());
            level.setBlock(source.below(), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(source, state, Block.UPDATE_ALL);
            if (!level.getBlockState(source).is(state.getBlock())) throw new IllegalStateException("Missing " + primer);
            return new Live(subject, -6, null, pos, primer, server.getTickCount());
        }
        var conversion = inPlacePlacement(subject);
        if (conversion != null) {
            String input = conversion.get("input").getAsString();
            var state = configuredBlock(input, new com.google.gson.JsonObject());
            if (holdingTicks || state.isAir() || !level.getBlockState(pos).isAir()
                    || input.equals(conversion.get("result").getAsString())
                    || state.getBlock() == ((BlockItem) subject.item()).getBlock()
                    || state.getBlock().asItem() == subject.item())
                throw new IllegalStateException("Invalid starting block for " + subject.id());
            level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            if (!level.setBlock(pos, state, Block.UPDATE_ALL) || !level.getBlockState(pos).is(state.getBlock()))
                throw new IllegalStateException("Cannot establish starting block for " + subject.id());
            return new Live(subject, -4, null, pos, input, server.getTickCount());
        }
        var link = linkPlacement(subject);
        if (link != null) {
            String anchorId = link.get("anchor").getAsString();
            var anchor = configuredBlock(anchorId, link.getAsJsonObject("properties"));
            if (holdingTicks || anchorId.equals(link.get("result").getAsString()) ||
                    !level.getBlockState(pos).isAir() || link.get("waitTicks").getAsInt() < 1)
                throw new IllegalStateException("Invalid link placement for " + subject.id());
            level.setBlock(pos.west(), anchor, Block.UPDATE_CLIENTS);
            level.setBlock(pos.east(), anchor, Block.UPDATE_CLIENTS);
            if (!anchorsPresent(level, pos, anchorId)) throw new IllegalStateException("Link anchor setup failed");
            useAnchor(level, player, subject, pos.west());
            if (!level.getBlockState(pos).isAir()) throw new IllegalStateException("Premature link placement");
            return new Live(subject, -3, null, pos, anchorId, server.getTickCount());
        }
        if (holdingTicks) {
            beforeActivation = new HashSet<>();
            for (Entity entity : level.getAllEntities()) beforeActivation.add(entity.getUUID());
        }
        String placed;
        if (usesSneakPlacement(subject)) {
            boolean previous = player.isShiftKeyDown();
            try {
                player.setShiftKeyDown(true);
                if (!player.isShiftKeyDown()) throw new IllegalStateException("Could not enable secondary use");
                placed = place(player, level, pos, (BlockItem) subject.item());
            } finally {
                player.setShiftKeyDown(previous);
            }
            if (player.isShiftKeyDown() != previous) throw new IllegalStateException("Secondary use not restored");
        } else if (supportLayout(subject.id()) != null) {
            prepareSupports(level, pos, subject);
            if (!useOn(player, level, pos.below(), Direction.UP, pos, (BlockItem) subject.item()))
                throw new IllegalStateException("Item did not place a block on its support: " + subject.id());
            placed = blockId(level.getBlockState(pos).getBlock());
        } else {
            placed = place(player, level, pos, (BlockItem) subject.item());
        }
        return new Live(subject, -1, null, pos, placed, server.getTickCount());
    }

    private com.google.gson.JsonObject attachmentFor(Subject subject) {
        var bindings = policy.getAsJsonObject("attachedPlacements");
        return bindings == null ? null : bindings.getAsJsonObject(subject.id());
    }

    // An attachment is a block state persisted by a host block entity. A successful
    // item use alone is insufficient: inspect both sides' independently stored state.
    private boolean attachmentPresent(Level level, Live live) {
        var config = attachmentFor(live.subject());
        if (!blockId(level.getBlockState(live.pos()).getBlock()).equals(config.get("host").getAsString())) return false;
        var host = level.getBlockEntity(live.pos());
        if (host == null || host.isRemoved()) return false;
        var tag = host.saveWithoutMetadata(level.registryAccess()).get(config.get("stateKey").getAsString());
        return tag instanceof net.minecraft.nbt.CompoundTag state
            && net.minecraft.nbt.StringTag.valueOf(live.placed()).equals(state.get("Name"));
    }

    private String primerFor(Subject subject) {
        var mapping = policy.getAsJsonObject("primedPlacements");
        return mapping != null && mapping.has(subject.id()) ? mapping.get(subject.id()).getAsString() : null;
    }

    private Live primePlacement(Live live) {
        var level = server.overworld();
        var player = player();
        var source = live.pos().west();
        if (!blockId(level.getBlockState(source).getBlock()).equals(live.placed()))
            throw new IllegalStateException("Lost placement source for " + live.subject().id());
        var before = player.getMainHandItem().copy();
        useAnchor(level, player, live.subject(), source);
        primedStack = player.getMainHandItem().copy();
        if (primedStack.getItem() != live.subject().item() || primedStack.getCount() != before.getCount()
                || ItemStack.matches(primedStack, before) || !level.getBlockState(live.pos()).isAir())
            throw new IllegalStateException("Native first use did not configure " + live.subject().id());
        player.inventoryMenu.broadcastChanges();
        return new Live(live.subject(), -5, null, live.pos(), live.placed(), server.getTickCount());
    }

    private Live placePrimed(Live live) {
        var level = server.overworld();
        var player = player();
        var pos = live.pos();
        if (!ItemStack.matches(player.getMainHandItem(), primedStack) || !level.getBlockState(pos).isAir()
                || !blockId(level.getBlockState(pos.west()).getBlock()).equals(live.placed()))
            throw new IllegalStateException("Configured item or source changed before placement");
        level.setBlock(pos.below(), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        if (!useOn(player, level, pos.below(), Direction.UP, pos, (BlockItem) live.subject().item()))
            throw new IllegalStateException("Configured item did not place " + live.subject().id());
        primedStack = null;
        return new Live(live.subject(), -1, null, pos, blockId(level.getBlockState(pos).getBlock()), server.getTickCount());
    }

    private boolean usesSneakPlacement(Subject subject) {
        return policy.has("sneakPlacements") && policy.getAsJsonArray("sneakPlacements")
            .contains(new com.google.gson.JsonPrimitive(subject.id()));
    }

    private com.google.gson.JsonObject inPlacePlacement(Subject subject) {
        var conversions = policy.getAsJsonObject("inPlacePlacements");
        return conversions == null ? null : conversions.getAsJsonObject(subject.id());
    }

    private Live convertInPlace(Live live) {
        var level = server.overworld();
        var player = player();
        var pos = live.pos();
        var subject = live.subject();
        if (!blockId(level.getBlockState(pos).getBlock()).equals(live.placed())
                || player.getMainHandItem().getItem() != subject.item())
            throw new IllegalStateException("Starting block or held item changed for " + subject.id());
        var point = Vec3.atCenterOf(pos).add(0, 0.5, 0);
        player.lookAt(EntityAnchorArgument.Anchor.EYES, point);
        var hit = new BlockHitResult(point, Direction.UP, pos, false);
        var use = player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        var result = level.getBlockState(pos).getBlock();
        if (!use.consumesAction() || !blockId(result).equals(inPlacePlacement(subject).get("result").getAsString())
                || (result != ((BlockItem) subject.item()).getBlock() && result.asItem() != subject.item()))
            throw new IllegalStateException("Native in-place conversion failed for " + subject.id());
        return new Live(subject, -1, null, pos, blockId(result), server.getTickCount());
    }

    private com.google.gson.JsonObject linkPlacement(Subject subject) {
        var links = policy.getAsJsonObject("linkPlacements");
        return links == null ? null : links.getAsJsonObject(subject.id());
    }

    private static boolean anchorsPresent(net.minecraft.world.level.BlockGetter level, BlockPos center, String expected) {
        return blockId(level.getBlockState(center.west()).getBlock()).equals(expected)
            && blockId(level.getBlockState(center.east()).getBlock()).equals(expected);
    }

    private void useAnchor(ServerLevel level, ServerPlayer player, Subject subject, BlockPos pos) {
        if (player.getMainHandItem().getItem() != subject.item()) throw new IllegalStateException("Link item lost");
        var point = Vec3.atCenterOf(pos).add(0, 0.5, 0);
        var hit = new BlockHitResult(point, Direction.UP, pos, false);
        player.lookAt(EntityAnchorArgument.Anchor.EYES, point);
        if (!player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit).consumesAction())
            throw new IllegalStateException("Link interaction rejected at " + pos);
    }

    private Live finishLink(Live live) {
        var level = server.overworld();
        var link = linkPlacement(live.subject());
        var pos = live.pos();
        if (!level.getBlockState(pos).isAir() || !anchorsPresent(level, pos, live.placed()))
            throw new IllegalStateException("Link setup changed before the second interaction");
        useAnchor(level, player(), live.subject(), pos.east());
        var result = link.get("result").getAsString();
        Block block = level.getBlockState(pos).getBlock();
        if (block != ((BlockItem) live.subject().item()).getBlock() || !blockId(block).equals(result) ||
            !anchorsPresent(level, pos, result)) throw new IllegalStateException("Link item did not connect both anchors");
        return new Live(live.subject(), -1, null, pos, result, server.getTickCount());
    }

    private String supportLayout(String id) {
        var bindings = policy.getAsJsonObject("blockSupports");
        return bindings != null && bindings.has(id) ? bindings.get(id).getAsString() : null;
    }

    private static BlockPos supportPos(BlockPos target, com.google.gson.JsonObject cell) {
        int dx = cell.get("x").getAsInt(), dz = cell.get("z").getAsInt();
        if (dx < -2 || dx > 2 || dz < -1 || dz > 2)
            throw new IllegalStateException("Support exceeds owned test floor");
        return target.offset(dx, -1, dz);
    }

    private static <T extends Comparable<T>> net.minecraft.world.level.block.state.BlockState withSupportProperty(
            net.minecraft.world.level.block.state.BlockState state,
            net.minecraft.world.level.block.state.properties.Property<T> key, String value) {
        return state.setValue(key, key.getValue(value).orElseThrow());
    }

    private static net.minecraft.world.level.block.state.BlockState configuredBlock(String id, com.google.gson.JsonObject properties) {
        Block block = null;
        for (Block candidate : BuiltInRegistries.BLOCK) if (blockId(candidate).equals(id)) { block = candidate; break; }
        if (block == null) throw new IllegalStateException("Missing support block " + id);
        var state = block.defaultBlockState();
        for (var prop : properties.entrySet()) {
            var key = block.getStateDefinition().getProperty(prop.getKey());
            if (key == null) throw new IllegalStateException("Unknown support property " + prop.getKey());
            state = withSupportProperty(state, key, prop.getValue().getAsString());
        }
        return state;
    }

    // Only the supporting floor may be built by the fixture. The target cell
    // stays empty until the real item is used by the test player.
    private void prepareSupports(ServerLevel level, BlockPos target, Subject subject) {
        String layout = supportLayout(subject.id());
        Set<BlockPos> installed = new HashSet<>();
        for (var entry : policy.getAsJsonObject("supportLayouts").getAsJsonArray(layout)) {
            var cell = entry.getAsJsonObject();
            BlockPos pos = supportPos(target, cell);
            String id = cell.get("block").getAsString();
            if (!installed.add(pos) || id.equals(subject.id())) throw new IllegalStateException("Invalid support " + cell);
            var state = configuredBlock(id, cell.getAsJsonObject("properties"));
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            if (level.getBlockState(pos) != state) throw new IllegalStateException("Failed to install " + id);
        }
        if (!installed.contains(target.below()) || !level.getBlockState(target).isAir())
            throw new IllegalStateException("Bad support layout for " + subject.id());
    }

    private boolean supportsPresent(net.minecraft.world.level.BlockGetter level, BlockPos target, String id) {
        String layout = supportLayout(id);
        if (layout == null) return true;
        for (var entry : policy.getAsJsonObject("supportLayouts").getAsJsonArray(layout)) {
            var cell = entry.getAsJsonObject();
            var state = level.getBlockState(supportPos(target, cell));
            if (!blockId(state.getBlock()).equals(cell.get("block").getAsString())) return false;
            for (var prop : cell.getAsJsonObject("properties").entrySet()) {
                var key = state.getBlock().getStateDefinition().getProperty(prop.getKey());
                if (key == null || withSupportProperty(state, key, prop.getValue().getAsString()) != state) return false;
            }
        }
        return true;
    }

    private void releaseTicks() {
        if (holdingTicks) {
            server.tickRateManager().setFrozen(false);
            holdingTicks = false;
        }
    }

    private List<Companion> placementEntities(Live live) {
        ServerLevel level = server.overworld();
        if (!level.getBlockState(live.pos()).isAir() || server.tickRateManager().isFrozen()) return List.of();
        var expected = placements.getAsJsonObject(live.subject().id());
        String id = expected.get("entity").getAsString();
        var found = new ArrayList<Companion>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof LivingEntity && entity.isAlive() && entity.tickCount > 1 &&
                    !beforeActivation.contains(entity.getUUID()) && entity.blockPosition().closerThan(live.pos(), 8) &&
                    BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString().equals(id)) {
                found.add(new Companion(id, entity.getId(), entity.getUUID()));
            }
        }
        return found.size() == expected.get("count").getAsInt() ? List.copyOf(found) : List.of();
    }

    private boolean observeActivation(Minecraft mc) {
        if (!outcome.isDone()) return false;
        var result = outcome.join();
        if (result.isEmpty()) {
            Live live = current;
            outcome = server.submit(() -> placementEntities(live));
            return false;
        }
        if (mc.level.tickRateManager().isFrozen() || !mc.level.getBlockState(current.pos()).isAir()) return false;
        for (var mob : result) {
            Entity entity = mc.level.getEntity(mob.networkId());
            if (!(entity instanceof LivingEntity) || !entity.isAlive() || entity.tickCount < 2 ||
                    !entity.getUUID().equals(mob.uuid()) ||
                    !BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString().equals(mob.id())) return false;
        }
        spawnedByPlacement = result;
        return true;
    }

    private static Block spawnGround(Subject subject) {
        String tagId = subject.id() + "_spawnable_on";
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block.builtInRegistryHolder().tags().anyMatch(tag -> tag.location().toString().equals(tagId))) {
                return block;
            }
        }
        return Blocks.GRASS_BLOCK;
    }

    private static String habitat(Level level, BlockPos pos) {
        return blockId(level.getBlockState(pos.below()).getBlock()) + "/" + blockId(level.getBlockState(pos).getBlock());
    }

    private boolean companionPresent(Level level) {
        Entity owner = level.getEntity(companion.networkId());
        return owner != null && owner.isAlive() && owner.getUUID().equals(companion.uuid())
            && BuiltInRegistries.ENTITY_TYPE.getKey(owner.getType()).toString().equals(companion.id());
    }

    private Live spawnPrepared(Live live) {
        ServerLevel level = server.overworld();
        Subject subject = live.subject();
        if (!habitat(level, live.pos()).equals(live.placed())) {
            throw new IllegalStateException("Spawn environment changed before spawning " + subject.id());
        }
        Entity mob = summonItems.has(subject.id())
            ? summon(level, subject, summonItems.get(subject.id()).getAsString(), live.pos())
            : spawn(subject.type(), level, live.pos());
        if (!(mob instanceof LivingEntity) || mob.getType() != subject.type() || level.getEntity(mob.getId()) != mob) {
            throw new IllegalStateException("Registered creature did not spawn: " + subject.id());
        }
        return new Live(subject, mob.getId(), mob.getUUID(), live.pos(), live.placed(), mob.tickCount);
    }

    // A summon-only creature needs its real owner, lifetime and attachment data. Let the
    // registered item initialize them and require a newly admitted entity of the exact type.
    private boolean usesBlockSummon(Subject subject) {
        return policy.has("blockUseSummons") && policy.getAsJsonArray("blockUseSummons")
            .contains(new com.google.gson.JsonPrimitive(subject.id()));
    }

    // Item-backed living entities may be invalid until initialized by their
    // block interaction. Require the actual item to reach both entity copies.
    private boolean hasSummonedItem(Subject subject, Entity entity) {
        if (!(entity instanceof LivingEntity living)) return false;
        var held = living.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        return !held.isEmpty() && BuiltInRegistries.ITEM.getKey(held.getItem()).toString()
            .equals(summonItems.get(subject.id()).getAsString());
    }

    private Entity summon(ServerLevel level, Subject subject, String itemId, BlockPos pos) {
        Item item = subjects.stream().filter(entry -> entry.item() != null && entry.id().equals(itemId))
            .map(Subject::item).findFirst().orElseThrow(() -> new IllegalStateException("Missing summon item " + itemId));
        ServerPlayer player = player();
        var stack = item.getDefaultInstance();
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        player.inventoryMenu.broadcastChanges();
        Set<UUID> before = new HashSet<>();
        for (Entity entity : level.getAllEntities()) if (entity.getType() == subject.type()) before.add(entity.getUUID());
        if (usesBlockSummon(subject)) {
            BlockPos support = pos.below();
            Vec3 point = Vec3.atCenterOf(support).add(0.0, 0.5, 0.0);
            BlockHitResult hit = new BlockHitResult(point, Direction.UP, support, false);
            var result = player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND, hit);
            if (!result.consumesAction()) throw new IllegalStateException("Summon interaction was rejected for " + subject.id());
        } else {
            player.gameMode.useItem(player, level, stack, InteractionHand.MAIN_HAND);
        }
        for (Entity entity : level.getAllEntities()) {
            if (entity.getType() == subject.type() && !before.contains(entity.getUUID()) && entity.isAlive()) return entity;
        }
        throw new IllegalStateException(itemId + " did not summon " + subject.id());
    }

    private static String blockId(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).toString();
    }

    private String place(ServerPlayer player, ServerLevel level, BlockPos pos, BlockItem item) {
        // Try real support and substrate combinations. Only the item use may install the target block.
        BlockPos below = pos.below();
        if (item instanceof PlaceOnWaterBlockItem) {
            // These items deliberately return PASS from useOn. Their use method traces a water source
            // from the player's eyes. Allow space for multi-block lily pads as well as single tiles.
            for (var cell : BlockPos.betweenClosed(below.offset(-1, 0, -1), below.offset(2, 0, 2))) {
                level.setBlock(cell, Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atBottomCenterOf(pos));
            player.gameMode.useItem(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND);
            Block placed = level.getBlockState(pos).getBlock();
            if (!level.getBlockState(pos).isAir() && (placed == item.getBlock() || placed.asItem() == item)) {
                return blockId(placed);
            }
            throw new IllegalStateException("Water placement failed for " + BuiltInRegistries.ITEM.getKey(item));
        }
        // Bound both gravity directions for the first attempt. A floating block can leave
        // the placement cell before the first client update. Retry with headroom for tall blocks.
        if (!holdingTicks) {
            level.setBlock(pos.above(), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            if (useOn(player, level, below, Direction.UP, pos, item)) return blockId(level.getBlockState(pos).getBlock());
            level.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        for (Block support : List.of(Blocks.STONE, Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.FARMLAND,
                Blocks.SAND, Blocks.SOUL_SAND, Blocks.END_STONE, Blocks.WATER)) {
            level.setBlock(below, support.defaultBlockState(), Block.UPDATE_CLIENTS);
            if (useOn(player, level, below, Direction.UP, pos, item)) return blockId(level.getBlockState(pos).getBlock());
        }
        // Submerged plants check the fluid at both halves before placement.
        level.setBlock(below, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
        for (int dy = 0; dy < 2; dy++) level.setBlock(pos.above(dy), Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
        if (useOn(player, level, below, Direction.UP, pos, item)) return blockId(level.getBlockState(pos).getBlock());
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlock(pos.above(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        for (Direction face : List.of(Direction.NORTH, Direction.DOWN)) {
            BlockPos support = pos.relative(face.getOpposite());
            // Hanging roots and wall plants may require soil instead of a solid rock face.
            for (Block substrate : List.of(Blocks.STONE, Blocks.DIRT, Blocks.MOSS_BLOCK)) {
                level.setBlock(support, substrate.defaultBlockState(), Block.UPDATE_CLIENTS);
                if (useOn(player, level, support, face, pos, item)) return blockId(level.getBlockState(pos).getBlock());
            }
            level.setBlock(support, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        // Multi-block wall decorations and hanging fixtures can require support behind
        // every part at once. Keep both planes inside the snapshotted work area. Only
        // the native item interaction may place the target or any of its other parts.
        for (Direction face : List.of(Direction.NORTH, Direction.DOWN)) {
            resetArea(level, true);
            BlockPos support = pos.relative(face.getOpposite());
            int height = face == Direction.NORTH ? 2 : 0;
            int depth = face == Direction.DOWN ? 1 : 0;
            for (BlockPos cell : BlockPos.betweenClosed(
                    support.offset(-2, 0, -depth), support.offset(2, height, depth))) {
                level.setBlock(cell, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            if (useOn(player, level, support, face, pos, item)) return blockId(level.getBlockState(pos).getBlock());
            if (face == Direction.NORTH) {
                // A wall fixture may place its upper half first. Leave space for
                // its lower half while retaining the wall behind both positions.
                level.setBlock(below, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                if (useOn(player, level, support, face, pos, item)) return blockId(level.getBlockState(pos).getBlock());
            }
        }
        throw new IllegalStateException("No verified placement of " + BuiltInRegistries.ITEM.getKey(item)
            + " at " + pos + " player=" + player.position() + " expectedOrigin=" + center);
    }

    private static boolean useOn(ServerPlayer player, ServerLevel level, BlockPos support, Direction face,
                                 BlockPos target, BlockItem item) {
        Vec3 point = Vec3.atCenterOf(support).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        BlockHitResult hit = new BlockHitResult(point, face, support, false);
        var used = player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        // Vanilla right click continues to Item.use after PASS. Some BlockItems place
        // only by ray tracing from the player's eyes, even on a solid surface.
        if (used == InteractionResult.PASS && player.getMainHandItem().getItem() == item &&
                level.getBlockState(target).getBlock() != item.getBlock()) {
            player.lookAt(EntityAnchorArgument.Anchor.EYES, point);
            player.gameMode.useItem(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND);
        }
        Block block = level.getBlockState(target).getBlock();
        return !level.getBlockState(target).isAir() && (block == item.getBlock() || block.asItem() == item);
    }

    private void clearProducts(ServerLevel level) {
        List<Entity> spawned = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (!originalEntities.contains(entity.getUUID())
                    && entity.blockPosition().closerThan(center, 8)) spawned.add(entity);
        }
        spawned.forEach(Entity::discard);
    }

    private boolean clear(Level level) {
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-3, -1, -3), center.offset(3, 5, 5))) {
            if (!level.getBlockState(pos).isAir() || level.getBlockEntity(pos) != null) return false;
        }
        return true;
    }

    private boolean restoreInventory() {
        ServerPlayer player = player();
        if (player.distanceToSqr(x, y, z) > 1.0 || player.containerMenu != player.inventoryMenu ||
                player.getInventory().getContainerSize() != savedSlots.size()) {
            throw new IllegalStateException("Player did not return to the original inventory and position");
        }
        // A landing can displace a player slightly. Return to the recorded point
        // once, then require the original strict position tolerance on both sides.
        if (player.distanceToSqr(x, y, z) > 0.01) {
            LOG.info("[ModPorterContent] Reposition after landing at {}", player.position());
            player.setDeltaMovement(Vec3.ZERO);
            player.teleportTo(x, y, z);
        }
        for (int slot = 0; slot < savedSlots.size(); slot++) {
            ItemStack present = player.getInventory().getItem(slot);
            if (!present.isEmpty() && !ItemStack.matches(present, savedSlots.get(slot))) {
                LOG.info("[ModPorterContent] Restoring slot {} after return with {}", slot, present);
            }
            player.getInventory().setItem(slot, savedSlots.get(slot).copy());
        }
        player.inventoryMenu.broadcastChanges();
        return true;
    }

    private boolean restored(net.minecraft.world.entity.player.Player player) {
        if (center == null) return true;
        if (player.distanceToSqr(x, y, z) > 0.01 || player.getAbilities().flying != flying ||
                player.containerMenu != player.inventoryMenu || player.isUsingItem()) return false;
        for (int slot = 0; slot < savedSlots.size(); slot++) {
            if (!ItemStack.matches(player.getInventory().getItem(slot), savedSlots.get(slot))) return false;
        }
        return true;
    }

    private boolean verifyRestoration() {
        if (center == null) return true;
        ServerPlayer player = player();
        if (!restored(player) || !clear(server.overworld())) {
            var changedSlots = new ArrayList<Integer>();
            for (int slot = 0; slot < savedSlots.size(); slot++) {
                if (!ItemStack.matches(player.getInventory().getItem(slot), savedSlots.get(slot))) changedSlots.add(slot);
            }
            throw new IllegalStateException("Server state not restored: player=" + player.position()
                + " expected=" + new Vec3(x, y, z) + " flying=" + player.getAbilities().flying
                + " expectedFlying=" + flying + " using=" + player.isUsingItem()
                + " menu=" + player.containerMenu + " changedSlots=" + changedSlots
                + " areaClear=" + clear(server.overworld()));
        }
        for (Entity entity : server.overworld().getAllEntities()) {
            if (!entity.isRemoved() && !originalEntities.contains(entity.getUUID())
                    && entity.blockPosition().closerThan(center, 8)) {
                throw new IllegalStateException("Residual entity after content probe: " + entity);
            }
        }
        return true;
    }

    private Live finish(Live live) {
        ServerPlayer player = player();
        ServerLevel level = server.overworld();
        Subject subject = live.subject();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("clientLoaded", true);
        if (subject.kind() == Kind.BLOCK) {
            if (primerFor(subject) != null) {
                result.put("primedBy", primerFor(subject));
                result.put("primedStackSynced", true);
            }
            if (usesSneakPlacement(subject)) result.put("sneakPlacement", true);
            if (inPlacePlacement(subject) != null) {
                result.put("convertedFrom", inPlacePlacement(subject).get("input").getAsString());
                result.put("conversionInput", "USE_BLOCK");
            }
            if (linkPlacement(subject) != null) {
                if (!anchorsPresent(level, live.pos(), live.placed())) throw new IllegalStateException("Lost link segments");
                result.put("linkedAnchors", 2);
            }
            if (supportLayout(subject.id()) != null) {
                if (!supportsPresent(level, live.pos(), subject.id())) throw new IllegalStateException("Lost block supports: " + subject.id());
                result.put("supportLayout", supportLayout(subject.id()));
            }
            if (placements.has(subject.id())) {
                if (spawnedByPlacement.isEmpty() || !placementEntities(live).equals(spawnedByPlacement)) {
                    throw new IllegalStateException("Unconfirmed activation " + subject.id());
                }
                result.put("spawnedType", spawnedByPlacement.get(0).id());
                result.put("spawnedUuids", spawnedByPlacement.stream().map(e -> e.uuid().toString()).toList());
                result.put("ticksResumed", true);
                for (var entity : spawnedByPlacement) level.getEntity(entity.networkId()).discard();
                beforeActivation = Set.of();
                spawnedByPlacement = List.of();
            } else if (attachmentFor(subject) != null) {
                if (!attachmentPresent(level, live) || server.getTickCount() <= live.startTick())
                    throw new IllegalStateException("Attachment did not persist " + subject.id());
                result.put("attachedTo", attachmentFor(subject).get("host").getAsString());
                result.put("attachmentStateKey", attachmentFor(subject).get("stateKey").getAsString());
            } else if (!blockId(level.getBlockState(live.pos()).getBlock()).equals(live.placed())
                    || server.getTickCount() <= live.startTick()) {
                throw new IllegalStateException("Placed block did not persist " + subject.id());
            }
            result.put("placed", live.placed());
        } else if (subject.kind() == Kind.ITEM) {
            if (groundProof == null || !groundProof.uuid().equals(live.uuid()) || groundProof.item() != subject.item()
                    || dispatched.size() != Input.values().length) {
                throw new IllegalStateException("Incomplete drop or input evidence for " + subject.id());
            }
            result.put("uuid", live.uuid().toString());
            result.put("serverTicks", groundProof.ticks());
            if (groundProof.probedFloor()) result.put("floorContact", "NATIVE_MOVE_NO_DISPLACEMENT");
            if (livingDrop(subject) != null) {
                result.put("dropType", live.placed());
                result.put("dropStackSynced", true);
            }
            result.put("onGround", true);
            result.put("held", true);
            result.put("inputs", List.copyOf(dispatched));
            groundProof = null;
        } else {
            Entity entity = level.getEntity(live.networkId());
            if (entity == null || !live.uuid().equals(entity.getUUID()) || entity.tickCount <= live.startTick()
                    || entity.getType() != subject.type() || !entity.isAlive()) {
                throw new IllegalStateException("Creature did not stay alive across server ticks: " + subject.id());
            }
            result.put("uuid", live.uuid().toString());
            result.put("serverTicks", entity.tickCount - live.startTick());
            result.put("spawnHabitat", live.placed());
            if (companion != null) {
                if (!companionPresent(level)) throw new IllegalStateException("Missing live companion " + companion);
                result.put("companion", companion.id());
                result.put("companionUuid", companion.uuid().toString());
                companion = null;
            }
            if (summonItems.has(subject.id())) result.put("spawnItem", summonItems.get(subject.id()).getAsString());
            if (usesBlockSummon(subject)) {
                if (!hasSummonedItem(subject, entity)) throw new IllegalStateException("Lost summon stack for " + subject.id());
                result.put("spawnInput", "USE_BLOCK");
                result.put("spawnStackSynced", true);
            }
            entity.discard();
        }
        if (player.containerMenu != player.inventoryMenu) player.closeContainer();
        player.stopUsingItem();
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        boolean last = ++index == subjects.size();
        resetArea(level, !last);
        // Removing one part of a multi-block fixture can drop the remaining parts.
        // Sweep the owned entities after dismantling, including for the last item.
        clearProducts(level);
        String key = subject.kind() + "/" + subject.id();
        completed.put(key, result);
        LOG.info("[ModPorterContent] OK {} {}", key, JSON.toJson(result));
        if (!last) return prepare(player);
        lastNetworkId = live.networkId();
        player.inventoryMenu.broadcastChanges();
        player.getAbilities().flying = flying;
        player.onUpdateAbilities();
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.setDeltaMovement(Vec3.ZERO);
        player.teleportTo(x, y, z);
        return null;
    }
}
