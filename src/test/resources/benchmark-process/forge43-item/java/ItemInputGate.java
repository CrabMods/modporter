package com.modporter.validation.item43;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityAnchorArgument.Anchor;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.modporter.validation.item43.SupportTrial.require;

/** Physical client only. No server stub, fake player, packet injection or synthetic hit results. */
@Mod.EventBusSubscriber(modid = SupportTrial.ID, value = Dist.CLIENT)
public final class ItemInputGate {
    private static final Logger LOG = LoggerFactory.getLogger("ModPorterContent");
    private static volatile ItemInputGate instance;
    private static boolean invoked;
    private enum Action {
        DROP, ATTACK_AIR, ATTACK_BLOCK, ATTACK_ENTITY, USE_AIR, USE_ENTITY, USE_BLOCK;
        boolean attack() { return name().startsWith("ATTACK_"); }
        boolean entity() { return this == ATTACK_ENTITY || this == USE_ENTITY; }
        boolean block() { return this == ATTACK_BLOCK || this == USE_BLOCK; }
    }
    private record Ground(UUID id, int network, int ticks) {}
    private record Stage(Action action, UUID target, int tick, SupportTrial.View before) {}
    private record Result(int tick, String callback, SupportTrial.View after) {}
    private record Home(Vec3 pos, float yaw, float pitch, boolean spawning) {}

    @SubscribeEvent
    public static void commands(RegisterClientCommandsEvent event) {
        if (!"client".equals(SupportTrial.MODE)) return;
        event.getDispatcher().register(Commands.literal("mpitem43").then(Commands.literal("start").executes(ctx -> {
            require(!invoked, "one disposable attempt per launch");
            invoked = true;
            instance = new ItemInputGate(Minecraft.getInstance());
            return Command.SINGLE_SUCCESS;
        })));
    }

    @SubscribeEvent
    public static void endTick(TickEvent.ClientTickEvent event) {
        if (instance == null || event.phase != TickEvent.Phase.END) return;
        try {
            if (instance.step()) instance = null;
        } catch (RuntimeException | Error t) {
            LOG.error("[Item43] FAIL {}", t.toString(), t);
            instance = null;
        }
    }

    @SubscribeEvent
    public static void mouse(InputEvent.MouseButton.Post event) {
        ItemInputGate gate = instance;
        if (gate != null && gate.manual && gate.issued != null && event.getAction() == 1
                && gate.binding(gate.issued).matchesMouse(event.getButton())) gate.input("mouse");
    }

    @SubscribeEvent
    public static void keyboard(InputEvent.Key event) {
        ItemInputGate gate = instance;
        if (gate != null && gate.manual && gate.issued != null && event.getAction() == 1
                && gate.binding(gate.issued).matches(event.getKey(), event.getScanCode())) gate.input("keyboard");
    }

    // Only record that the requested gameplay binding matched; never log keys or other input.
    private void input(String from) {
        require(!inputSeen && mc.screen == null && mc.isWindowActive() && hit(issued)
                && before().equals(readClient()), "unexpected input or wrong crosshair");
        inputSeen = true;
        LOG.info("[Item43] INPUT {} {} {} {}", trial.nonce, role().id(), issued, from);
    }

    private KeyMapping binding(Action action) {
        return action == Action.DROP ? mc.options.keyDrop :
                (action.attack() ? mc.options.keyAttack : mc.options.keyUse);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void key(InputEvent.InteractionKeyMappingTriggered event) {
        ItemInputGate gate = instance;
        if (gate == null || event.getHand() != InteractionHand.MAIN_HAND || gate.issued == null || event.isCanceled()) return;
        Action action = gate.issued;
        if (action == Action.DROP || !(action.attack() ? event.isAttack() : event.isUseItem())) return;
        require(gate.inputSeen && !gate.actual && gate.hit(action) && gate.before().equals(gate.readClient()), "unbound dispatch");
        gate.actual = true;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void miss(PlayerInteractEvent.LeftClickEmpty event) {
        ItemInputGate gate = instance;
        if (gate != null && gate.issued == Action.ATTACK_AIR && gate.mc.player == event.getEntity()
                && event.getHand() == InteractionHand.MAIN_HAND && gate.actual && gate.hit(gate.issued))
            gate.swingMiss = true;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void serverClick(PlayerInteractEvent event) {
        ItemInputGate gate = instance;
        if (gate == null || !(event.getEntity() instanceof ServerPlayer) || event.isCanceled()
                || event.getHand() != InteractionHand.MAIN_HAND || gate.actor() != event.getEntity()) return;
        if (event instanceof PlayerInteractEvent.LeftClickBlock && event.getPos().equals(gate.trial.base))
            gate.callback(Action.ATTACK_BLOCK, "LeftClickBlock");
        if (event instanceof PlayerInteractEvent.RightClickBlock right && gate.trial.validHit(right.getHitVec()))
            gate.callback(Action.USE_BLOCK, "RightClickBlock");
        if (event instanceof PlayerInteractEvent.RightClickItem)
            gate.callback(Action.USE_AIR, "RightClickItem");
        if (event instanceof PlayerInteractEvent.EntityInteract click && click.getTarget() == gate.cow)
            gate.callback(Action.USE_ENTITY, "EntityInteract");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void attack(AttackEntityEvent event) {
        ItemInputGate gate = instance;
        if (gate != null && !event.isCanceled() && event.getEntity() instanceof ServerPlayer
                && event.getEntity() == gate.actor() && event.getTarget() == gate.cow)
            gate.callback(Action.ATTACK_ENTITY, "AttackEntity");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void toss(ItemTossEvent event) {
        ItemInputGate gate = instance;
        if (gate == null || event.isCanceled() || !(event.getPlayer() instanceof ServerPlayer)
                || event.getPlayer() != gate.actor() || gate.issued != Action.DROP) return;
        ItemEntity item = event.getEntity();
        require(gate.drop == null && item.getItem().getItem() == gate.role().item()
                && item.getItem().getCount() == 1, "unexpected server drop");
        gate.drop = item;
        // Observe the native drop untouched, including its own pickup delay and physics.
    }

    @SubscribeEvent
    public static void swing(TickEvent.ServerTickEvent event) {
        ItemInputGate gate = instance;
        if (gate != null && gate.issued == Action.ATTACK_AIR && gate.actor() != null
                && gate.server == event.getServer() && event.phase == TickEvent.Phase.END
                && gate.actor().swinging && gate.actor().swingingArm == InteractionHand.MAIN_HAND
                && gate.actor().swingTime <= 1 && gate.callback == null)
            gate.callback(Action.ATTACK_AIR, "ServerSwing");
    }

    private static final List<Action> ORDER = List.of(Action.values());
    private final Minecraft mc;
    private final IntegratedServer server;
    private final UUID player;
    private final boolean manual;
    private volatile SupportTrial trial;
    private Home origin;
    private int slot;
    private volatile Action issued;
    private boolean actual;
    private boolean inputSeen;
    private boolean swingMiss;
    private CompletableFuture<Stage> stage;
    private CompletableFuture<Result> result;
    private CompletableFuture<Ground> ground;
    private CompletableFuture<Boolean> restored;
    private volatile ItemEntity drop;
    private volatile Cow cow;
    private volatile String callback;
    private int callbackTick;
    private int elapsed;
    private int camera;
    private int settled;
    private int waits;
    private JsonArray inputs = new JsonArray();
    private final JsonObject observations = new JsonObject();
    private int actionIndex;
    private boolean announced;
    private JsonObject sealedInventory;

    private ItemInputGate(Minecraft mc) {
        this.mc = mc;
        server = mc.getSingleplayerServer();
        require(server != null && mc.isLocalServer() && !server.isPublished() && mc.level != null
                && mc.player != null && mc.player.isLocalPlayer() && mc.getConnection() != null
                && mc.getConnection().getConnection().isMemoryConnection(), "private integrated world required");
        player = mc.player.getUUID();
        manual = Boolean.getBoolean(SupportTrial.PREFIX + "manual");
        stage = server.submit(this::start);
    }

    private ServerPlayer actor() { return trial == null ? null : trial.actor; }
    private SupportTrial.Role role() { return trial.roles.get(slot); }
    private SupportTrial.View before() { return stage.join().before(); }
    private SupportTrial.View readClient() { return trial.read(mc.level, mc.player, role()); }
    private int now() { return server.getTickCount(); }

    private void callback(Action action, String name) {
        if (issued != action || callback != null) return;
        require(server.isSameThread() && actor().getMainHandItem().getItem() == role().item(), "wrong server hand");
        trial.checkPlayer();
        callbackTick = now();
        callback = name;
    }

    private Stage start() {
        try {
            require(server.isSameThread() && !server.isPublished(), "wrong thread or public world");
            ServerPlayer p = server.getPlayerList().getPlayer(player);
            require(p != null && p.isOnGround() && p.getLevel().getBlockState(p.blockPosition().below()).isSolidRender(
                    p.getLevel(), p.blockPosition().below()), "start on solid ground");
            origin = new Home(p.position(), p.getYRot(), p.getXRot(),
                    server.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING));
            trial = new SupportTrial(server, p, mc.gameDirectory.toPath());
            trial.setup();
            return setup(Action.DROP);
        } catch (Exception e) {
            throw new IllegalStateException("survival support trial", e);
        }
    }

    private Stage setup(Action next) {
        require(server.isSameThread(), "logical server only");
        trial.checkPlayer();
        if (next == Action.DROP) require(drop == null, "leftover item entity");
        // Remove only the witnessed fixture drop, not any newly created game output.
        if (next == Action.ATTACK_AIR) {
            require(drop != null && drop.isAlive() && drop.isOnGround()
                    && drop.getItem().getItem() == role().item()
                    && actor().getMainHandItem().getItem() == role().item(), "ground identity changed");
            drop.discard();
        }
        if (cow != null) {
            require(cow.isAlive(), "target died");
            cow.discard();
            cow = null;
        }
        callback = null;
        callbackTick = 0;
        int count = next == Action.USE_BLOCK ? 3 : 0;
        trial.arm(role(), count);
        UUID victim = null;
        if (next.entity()) {
            cow = EntityType.COW.create(server.overworld());
            require(cow != null, "cannot create cow");
            cow.setNoAi(true);
            cow.setSilent(true);
            cow.moveTo(Vec3.atBottomCenterOf(trial.home.south(2)));
            require(server.overworld().addFreshEntity(cow), "cannot spawn target");
            victim = cow.getUUID();
        }
        return new Stage(next, victim, now(), trial.read(actor().getLevel(), actor(), role()));
    }

    private Ground confirmDrop() {
        if (drop == null || !drop.isOnGround() || drop.tickCount < 10) return null;
        require(drop.getY() >= trial.home.getY() && drop.distanceToSqr(actor()) <= 64.0, "left the drop area");
        require(drop.isAlive() && drop.getItem().getItem() == role().item()
                && actor().getMainHandItem().isEmpty() && server.overworld().getEntity(drop.getId()) == drop,
                "wrong ground or empty hand");
        trial.arm(role(), 0);
        return new Ground(drop.getUUID(), drop.getId(), drop.tickCount);
    }

    private Result confirm(Stage step) {
        if (callback == null || callbackTick < step.tick() || now() - callbackTick < 5) return null;
        trial.checkPlayer();
        if (step.action().entity()) {
            require(cow != null && cow.isAlive() && cow.getUUID().equals(step.target()), "wrong interaction entity");
            if (step.action() == Action.ATTACK_ENTITY) require(cow.getHealth() < cow.getMaxHealth(), "attack not applied");
        }
        SupportTrial.View expected = step.action() == Action.USE_BLOCK ? trial.expected(role(), 3) : step.before();
        SupportTrial.View after = trial.read(actor().getLevel(), actor(), role());
        require(expected.equals(after), "server result " + step.action() + " / " + after);
        LOG.info("[Item43] SERVER {} {} {} {} {} {} {} {} {} {}", trial.nonce, role().id(), step.action(),
                callback, step.before().witness(), after.witness(), callbackTick, now(), player,
                step.action().entity() ? step.target() : "-");
        return new Result(now(), callback, after);
    }

    private void logInventory() {
        require(mc.level.dimension() == Level.OVERWORLD && mc.level.getChunkSource().getChunkNow(trial.home.getX() >> 4, trial.home.getZ() >> 4) != null
                && mc.getConnection().levels().equals(Set.of(Level.OVERWORLD, Level.NETHER, Level.END)), "client dimensions");
        JsonObject inventory = new JsonObject();
        inventory.add("BLOCK", new JsonArray());
        inventory.add("MOB", new JsonArray());
        JsonArray items = new JsonArray();
        trial.roles.stream().map(SupportTrial.Role::id).sorted().forEach(items::add);
        inventory.add("ITEM", items);
        LOG.info("[Item43] START {} {} {} {} {} {} {} {} {} {} {}", trial.nonce, trial.hash, player, manual ? "manual" : "queued",
                trial.base.getX(), trial.base.getY(), trial.base.getZ(), SupportTrial.parameter("planSha256"),
                SupportTrial.parameter("observer"), trial.modules, trial.installed);
        sealedInventory = inventory;
        LOG.info("[ModPorterContent] BEGIN {} {}", trial.namespace, inventory);
        announced = true;
    }

    private boolean hit(Action action) {
        if (mc.hitResult == null) return false;
        if (action == Action.DROP || action == Action.ATTACK_AIR || action == Action.USE_AIR)
            return mc.hitResult.getType() == HitResult.Type.MISS;
        if (action.block()) return mc.hitResult instanceof BlockHitResult block && trial.validHit(block)
                && mc.player.pick(4.5, 1.0F, false) instanceof BlockHitResult actualHit && trial.validHit(actualHit);
        return mc.hitResult instanceof EntityHitResult entity && entity.getEntity().isAlive()
                && entity.getEntity().getUUID().equals(stage.join().target());
    }

    private boolean aim(Action action) {
        if (!mc.player.isOnGround() || mc.player.isCrouching() || mc.player.isUsingItem()
                || mc.player.swinging || !mc.player.blockPosition().equals(trial.home)
                || mc.player.getAttackStrengthScale(0.0F) < 1.0F || !before().equals(readClient())) return false;
        Vec3 where;
        if (action == Action.DROP) where = mc.player.getEyePosition().add(0.0, 0.4, 5.0);
        else if (action.block()) where = Vec3.atBottomCenterOf(trial.base.above());
        else if (action.entity()) where = Vec3.atBottomCenterOf(trial.home.south(2)).add(0.0, 0.8, 0.0);
        else where = mc.player.getEyePosition().add(0.0, 5.0, 1.0);
        mc.player.lookAt(Anchor.EYES, where);
        if (++camera < 12 || !hit(action)) return false;
        KeyMapping mapping = binding(action);
        require(!mapping.isUnbound() && !mapping.isDown(), "bind the normal item keys and release them first");
        if (action == Action.DROP) LOG.info("[ModPorterContent] CHECK ITEM {}", role().id());
        LOG.info("[Item43] ISSUE {} {} {} {} {} {}", trial.nonce, role().id(), action,
                mc.hitResult.getType(), action.entity() ? stage.join().target() : "-", before().witness());
        issued = action;
        if (manual) mc.player.displayClientMessage(Component.literal("ModPorter: " + action.name() + " now"), true);
        else {
            KeyMapping.click(mapping.getKey());
            input("queued");
        }
        return true;
    }

    private void preparing() {
        issued = null;
        actual = swingMiss = inputSeen = false;
        result = null;
        camera = settled = waits = 0;
    }

    private boolean finishDrop() {
        if (!inputSeen) return false;
        if (ground == null) {
            ground = server.submit(this::confirmDrop);
            return false;
        }
        if (!ground.isDone()) return false;
        Ground proof = ground.join();
        if (proof == null) { ground = null; return false; }
        Entity entity = mc.level.getEntity(proof.network());
        if (!(entity instanceof ItemEntity item) || !item.isAlive() || !proof.id().equals(item.getUUID())
                || !item.isOnGround() || item.getItem().getItem() != role().item()
                || item.getItem().getCount() != 1 || !before().equals(readClient())) return false;
        LOG.info("[Item43] GROUND {} {} {} {} {} {}", trial.nonce, role().id(), proof.id(), proof.network(),
                proof.ticks(), item.tickCount);
        return true;
    }

    private boolean finishAction(Stage step) {
        if (!actual || (issued == Action.ATTACK_AIR && !swingMiss)) return false;
        if (mc.gameMode.isDestroying()) mc.gameMode.stopDestroyBlock();
        if (++settled < 5) return false;
        if (result == null) {
            result = server.submit(() -> confirm(step));
            return false;
        }
        if (!result.isDone()) return false;
        Result proof = result.join();
        if (proof == null) { result = null; return false; }
        SupportTrial.View live = readClient();
        if (!proof.after().equals(live)) return false;
        LOG.info("[Item43] CLIENT {} {} {} {} {} {} {}", trial.nonce, role().id(),
                issued, proof.callback(), live.witness(), proof.tick(), player);
        inputs.add(issued.name());
        return true;
    }

    private void completed() {
        Ground live = ground.join();
        JsonObject sample = new JsonObject();
        sample.addProperty("clientLoaded", true);
        sample.addProperty("held", true);
        sample.addProperty("onGround", true);
        sample.addProperty("serverTicks", live.ticks());
        sample.addProperty("uuid", live.id().toString());
        sample.add("inputs", inputs);
        String key = "ITEM/" + role().id();
        require(!observations.has(key) && inputs.size() == 6 && result.join().after().equals(readClient()), "incomplete");
        observations.add(key, sample);
        LOG.info("[ModPorterContent] OK {} {}", key, sample);
        inputs = new JsonArray();
    }

    private Boolean restore() {
        require(server.isSameThread() && (cow == null || cow.isRemoved()) && !drop.isAlive(), "entity cleanup");
        ServerPlayer p = actor();
        p.teleportTo(p.getLevel(), origin.pos().x, origin.pos().y, origin.pos().z, origin.yaw(), origin.pitch());
        trial.removeFloor();
        require(p.getInventory().isEmpty() && p.getInventory().selected == 0 && p.position().distanceToSqr(origin.pos()) < 1E-6
                && p.getLevel() == server.overworld() && player.equals(p.getUUID())
                && server.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING) == origin.spawning()
                && server.levelKeys().equals(Set.of(Level.OVERWORLD, Level.NETHER, Level.END)), "server restoration");
        return true;
    }

    private boolean finish() {
        if (!restored.isDone() || !restored.join() || mc.player.position().distanceToSqr(origin.pos()) > 1E-6
                || !mc.player.getInventory().isEmpty() || mc.player.getInventory().selected != 0
                || mc.level.getChunkSource().getChunkNow(trial.home.getX() >> 4, trial.home.getZ() >> 4) == null) return false;
        for (BlockPos p : BlockPos.betweenClosed(trial.home.offset(-5, -1, -4), trial.home.offset(5, 5, 8)))
            if (!mc.level.getBlockState(p).isAir()) return false;
        require(observations.size() == trial.roles.size() && mc.level.dimension() == Level.OVERWORLD
                && player.equals(mc.player.getUUID()), "client restoration");
        LOG.info("[ModPorterContent] RESTORED {} {}", trial.namespace, player);
        LOG.info("[ModPorterContent] PASS {} {}", trial.namespace, trial.roles.size());
        LOG.info("[ModPorterDimensions] BEGIN []");
        JsonObject dimensions = new JsonObject();
        dimensions.addProperty("schema", "modporter.dimension-visits.v1");
        dimensions.addProperty("origin", "minecraft:overworld");
        dimensions.addProperty("player", player.toString());
        dimensions.addProperty("returned", true);
        dimensions.addProperty("spawningRestored", true);
        dimensions.add("dimensions", new JsonArray());
        dimensions.add("visits", new JsonObject());
        LOG.info("[ModPorterDimensions] PASS {}", dimensions);
        JsonObject content = new JsonObject();
        content.addProperty("schema", "modporter.world-content.v1");
        content.addProperty("namespace", trial.namespace);
        content.add("inventory", sealedInventory);
        content.add("observations", observations);
        content.addProperty("player", player.toString());
        content.addProperty("restored", true);
        JsonObject independent = new JsonObject();
        independent.addProperty("nonce", trial.nonce);
        independent.addProperty("targetSha256", trial.hash);
        independent.addProperty("manual", manual);
        independent.addProperty("modules", trial.modules);
        independent.addProperty("installed", trial.installed);
        independent.addProperty("observer", SupportTrial.parameter("observer"));
        independent.addProperty("planSha256", SupportTrial.parameter("planSha256"));
        independent.add("worldContent", content);
        independent.add("dimensionVisits", dimensions);
        try {
            java.nio.file.Files.writeString(mc.gameDirectory.toPath().resolve("probe-native.json"),
                    independent.toString(), java.nio.file.StandardOpenOption.CREATE_NEW);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("no independent client receipt", e);
        }
        LOG.info("[Item43] END {} {} {}", trial.nonce, player, trial.roles.size());
        mc.player.sendSystemMessage(Component.literal("Item probe complete; save and quit. Verify both native logs."));
        return true;
    }

    private boolean step() {
        require(++elapsed < (manual ? 36000 : 9000) && ++waits < (manual ? 1700 : 350), "input timeout: " + issued);
        require(server == mc.getSingleplayerServer() && !server.isPublished() && mc.player != null
                && player.equals(mc.player.getUUID()) && mc.player.isAlive() && mc.player.isLocalPlayer()
                && mc.gameMode != null && mc.level != null && mc.level.dimension() == Level.OVERWORLD
                && mc.gameMode.getPlayerMode() == GameType.SURVIVAL, "lost client ownership");
        if (mc.isPaused() || !mc.isWindowActive() || mc.screen != null) return false;
        if (restored != null) return finish();
        if (!stage.isDone()) return false;
        Stage step = stage.join();
        if (mc.level.getChunkSource().getChunkNow(trial.home.getX() >> 4, trial.home.getZ() >> 4) == null) return false;
        if (!announced) logInventory();
        if (issued == null) {
            if (step.action() == Action.ATTACK_AIR && mc.level.getEntity(ground.join().network()) != null) return false;
            aim(step.action());
            return false;
        }
        if (issued == Action.DROP ? !finishDrop() : !finishAction(step)) return false;
        if (issued == Action.USE_BLOCK) {
            completed();
            SupportTrial.Role done = role();
            SupportTrial.View proof = result.join().after();
            preparing();
            if (slot + 1 == trial.roles.size()) {
                restored = server.submit(() -> { trial.reset(done, proof); return restore(); });
                return false;
            }
            slot++;
            actionIndex = 0;
            ground = null;
            stage = server.submit(() -> {
                trial.reset(done, proof);
                drop = null;
                return setup(Action.DROP);
            });
        } else {
            preparing();
            Action next = ORDER.get(++actionIndex);
            stage = server.submit(() -> setup(next));
        }
        return false;
    }
}
