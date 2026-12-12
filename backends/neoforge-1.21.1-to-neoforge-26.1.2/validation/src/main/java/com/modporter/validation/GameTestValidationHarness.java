package com.modporter.validation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.FunctionGameTestInstance;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.gametest.framework.TestData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.capabilities.ItemCapability;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Native GameTest boundary. In smoke mode (inputs without upstream GameTests) the harness owns the single
 * test. In upstream mode the candidate's own ported tests are selected natively; the harness only binds the
 * exact target JAR before any test runs and seals the receipt after the server stops. The JUnit report, not
 * this receipt, is the result of the upstream tests and is audited outside the process.
 */
@EventBusSubscriber(modid = ExactJarValidationMod.MOD_ID)
public final class GameTestValidationHarness {
    private static final Identifier SMOKE = Identifier.fromNamespaceAndPath(
        ExactJarValidationMod.MOD_ID, "modporter_smoke");
    private static final List<String> REQUESTED = List.of(
        "target-jar-origin", "native-gametest-smoke");
    private static final List<String> REQUESTED_UPSTREAM = List.of(
        "target-jar-origin", "native-gametest-upstream");
    private static ValidationConfig config;
    private static ScenarioLedger ledger;
    private static ExactJarVerifier.Evidence target;
    private static int worldLoadCount;
    private static int invocationCount;
    private static boolean successCalled;
    private static boolean upstreamStarted;
    private static long finishedAtTick;
    private static Map<String, Object> botaniaProviderEvidence;

    private GameTestValidationHarness() {}

    static void register(IEventBus modBus) {
        if (upstreamMode()) {
            return;
        }
        DeferredRegister<Consumer<GameTestHelper>> functions =
            DeferredRegister.create(BuiltInRegistries.TEST_FUNCTION,
                ExactJarValidationMod.MOD_ID);
        functions.register(SMOKE.getPath(), () -> GameTestValidationHarness::smoke);
        functions.register(modBus);
        modBus.addListener(GameTestValidationHarness::registerTests);
    }

    private static void registerTests(RegisterGameTestsEvent event) {
        var environment = event.registerEnvironment(Identifier.fromNamespaceAndPath(
            ExactJarValidationMod.MOD_ID, "smoke_environment"));
        event.registerTest(SMOKE, new FunctionGameTestInstance(
            ResourceKey.create(Registries.TEST_FUNCTION, SMOKE),
            new TestData<>(environment, Identifier.withDefaultNamespace("empty"),
                20, 1, true)));
    }

    private static void smoke(GameTestHelper helper) {
        try {
            if (!(helper.getLevel().getServer() instanceof GameTestServer)) {
                throw new IllegalStateException("Native GameTestServer is required");
            }
            if (++invocationCount != 1 || worldLoadCount != 1) {
                throw new IllegalStateException("Expected one test invocation and one overworld");
            }
            config = ValidationConfig.load("gametest");
            ledger = new ScenarioLedger(REQUESTED);
            ledger.start("target-jar-origin", helper.getTick());
            target = ExactJarVerifier.verify(config);
            ledger.pass(helper.getTick(), true,
                List.of(ReceiptSupport.artifact(config.expectedJarPath())),
                Map.of("modListOwningFileMatched", true));
            ExactJarValidationMod.LOGGER.info(
                "[ExactJarValidation] PASS target-jar-origin");
            ledger.start("native-gametest-smoke", helper.getTick());
            if (config.expectedModId().equals("constructionwand") &&
                    List.of(System.getProperty("exactJarValidation.runtimeIntegrations", "").split(";")).contains("botania")) {
                botaniaProviderEvidence = verifyBotaniaBlockProvider(helper);
            }
            helper.succeed();
            finishedAtTick = helper.getTick();
            successCalled = true;
        } catch (Exception exception) {
            // The GameTest XML contains only the wrapper message. Preserve the underlying error too.
            ExactJarValidationMod.LOGGER.error("[ExactJarValidation] Native GameTest failure", exception);
            throw new IllegalStateException("Exact-JAR native smoke failed: " + exception, exception);
        }
    }

    /** Exercise the registered inventory handler with real Botania items on the isolated GameTest server. */
    private static Map<String, Object> verifyBotaniaBlockProvider(GameTestHelper helper)
            throws ReflectiveOperationException {
        Class<?> wandType = Class.forName("thetadev.constructionwand.ConstructionWand");
        Object wand = wandType.getField("instance").get(null);
        Object containers = wandType.getField("containerManager").get(wand);
        var count = containers.getClass().getMethod("countItems", Player.class, ItemStack.class, ItemStack.class);
        var use = containers.getClass().getMethod("useItems", Player.class, ItemStack.class, ItemStack.class, int.class);

        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        ItemStack rod = botaniaStack("dirt_rod");
        ItemStack tablet = botaniaStack("mana_tablet");
        ItemStack dirt = new ItemStack(Items.DIRT);
        ItemStack stone = new ItemStack(Items.STONE);
        var capType = Class.forName("velrondevs.botania.api.BotaniaCapabilities");
        var manaType = Class.forName("velrondevs.botania.api.mana.ManaItem");
        @SuppressWarnings("unchecked")
        var manaCapability = (ItemCapability<?, Void>) capType.getField("MANA_ITEM").get(null);
        Object mana = tablet.getCapability(manaCapability);
        if (!manaType.isInstance(mana)) {
            throw new IllegalStateException("The Botania mana tablet lacks its mana capability");
        }
        var getMana = manaType.getMethod("getMana");
        var inventory = player.getInventory();
        var previous = inventory.getItem(0);
        try {
            inventory.setItem(0, tablet);
            manaType.getMethod("addMana", int.class).invoke(mana, 150);
            int before = (int) getMana.invoke(mana);
            int available = (int) count.invoke(containers, player, dirt, rod);
            int rejected = (int) use.invoke(containers, player, stone, rod, 1);
            int afterRejected = (int) getMana.invoke(mana);
            int remaining = (int) use.invoke(containers, player, dirt, rod, 1);
            int after = (int) getMana.invoke(mana);
            int availableAfter = (int) count.invoke(containers, player, dirt, rod);
            // Botania Revived only counts sources whose balance strictly exceeds one use.
            // Compare the actual adapter with its native provider at 75 and 76 mana.
            @SuppressWarnings("unchecked")
            var blockCap = (ItemCapability<?, Void>) capType.getField("BLOCK_PROVIDER").get(null);
            Object provider = rod.getCapability(blockCap);
            var nativeCount = Class.forName("velrondevs.botania.api.item.BlockProvider").getMethod(
                "getBlockCount", Player.class, ItemStack.class, net.minecraft.world.level.block.Block.class);
            int nativeAfter = (int) nativeCount.invoke(provider, player, rod, net.minecraft.world.level.block.Blocks.DIRT);
            manaType.getMethod("addMana", int.class).invoke(mana, 1);
            int at76 = (int) count.invoke(containers, player, dirt, rod);
            int nativeAt76 = (int) nativeCount.invoke(provider, player, rod, net.minecraft.world.level.block.Blocks.DIRT);
            if (before != 150 || available != 2 || rejected != 1 || afterRejected != before ||
                    remaining != 0 || after != 75 || nativeAfter != 0 || availableAfter != nativeAfter ||
                    (int) getMana.invoke(mana) != 76 || nativeAt76 != 1 || at76 != nativeAt76) {
                throw new IllegalStateException("The registered Botania provider did not supply exactly one dirt block: "
                    + List.of(before, available, rejected, afterRejected, remaining, after, availableAfter, nativeAfter, at76, nativeAt76));
            }
            return Map.of("passed", true, "provider", "botania:dirt_rod", "manaBefore", before,
                "availableBefore", available, "stoneRemaining", rejected, "manaAfterStone", afterRejected,
                "dirtRemaining", remaining, "manaAfterDirt", after, "availableAfter", availableAfter,
                "boundary", Map.of("nativeAt75", nativeAfter, "wandAt76", at76, "nativeAt76", nativeAt76));
        } finally {
            inventory.setItem(0, previous);
        }
    }

    private static ItemStack botaniaStack(String path) {
        var id = Identifier.fromNamespaceAndPath("botania", path);
        var item = BuiltInRegistries.ITEM.getValue(id);
        if (item == null || !id.equals(BuiltInRegistries.ITEM.getKey(item))) {
            throw new IllegalStateException("Missing integration item " + id);
        }
        return new ItemStack(item);
    }

    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        if (gameTestLane() && event.getLevel() instanceof ServerLevel level
                && Level.OVERWORLD.equals(level.dimension())) {
            worldLoadCount++;
        }
    }

    /** Upstream mode binds the exact JAR before the native runner starts the candidate's tests. */
    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        if (!gameTestLane()) return;
        var ids = new java.util.TreeSet<String>();
        for (ServerLevel level : event.getServer().getAllLevels()) ids.add(level.dimension().identifier().toString());
        var path = java.nio.file.Path.of(System.getProperty("exactJarValidation.runtimeDirectory"), "gametest-dimensions.json");
        try {
            var declarations = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(path)).getAsJsonObject();
            for (var entry : declarations.entrySet()) {
                // Dependencies may have disabled modules. Their conditions must be evaluated by the loader.
                var conditions = entry.getValue().getAsJsonObject().getAsJsonArray("neoforge:conditions");
                if ((conditions == null || conditions.isEmpty()) && !ids.contains(entry.getKey())) {
                    throw new IllegalStateException("GameTest lost a declared dimension: " + entry.getKey());
                }
            }
            System.out.println("[ModPorterGameTest] Loaded native dimensions " + ids);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
        if (!upstreamMode()) return;
        try {
            if (!(event.getServer() instanceof GameTestServer) || worldLoadCount != 1 || upstreamStarted) {
                throw new IllegalStateException("Expected one native GameTestServer with one overworld");
            }
            config = ValidationConfig.load("gametest");
            ledger = new ScenarioLedger(REQUESTED_UPSTREAM);
            ledger.start("target-jar-origin", 0);
            target = ExactJarVerifier.verify(config);
            ledger.pass(0, true,
                List.of(ReceiptSupport.artifact(config.expectedJarPath())),
                Map.of("modListOwningFileMatched", true));
            ExactJarValidationMod.LOGGER.info(
                "[ExactJarValidation] PASS target-jar-origin");
            ledger.start("native-gametest-upstream", 0);
            upstreamStarted = true;
        } catch (Exception exception) {
            ExactJarValidationMod.LOGGER.error(
                "[ExactJarValidation] FAIL native GameTest validation", exception);
        }
    }

    @SubscribeEvent
    public static void onStopped(ServerStoppedEvent event) {
        if (!gameTestLane()) return;
        try {
            if (upstreamMode()) {
                if (!(event.getServer() instanceof GameTestServer) || !upstreamStarted || worldLoadCount != 1) {
                    throw new IllegalStateException("Upstream GameTests did not reach a bound native shutdown");
                }
                target = ExactJarVerifier.verify(config);
                ledger.pass(event.getServer().getTickCount(), true, List.of(), Map.of(
                    "testSelector", selector(), "candidateTestsSelectedNatively", true,
                    "harnessTestRegistered", false));
                ReceiptSupport.writeImmutableJson(config.receiptPath(),
                    ledger.receipt(config, worldLoadCount, target, Map.of(
                        "nativeGameTestServer", true,
                        "gameTestMode", "upstream",
                        "serverStoppedEventObserved", true,
                        "nativeResultRequiresOuterReportAndExitAudit", true)));
                ExactJarValidationMod.LOGGER.info(
                    "[ExactJarValidation] PASS native-gametest-upstream");
                ExactJarValidationMod.LOGGER.info(
                    "[ExactJarValidation] gametest receipt sealed");
                return;
            }
            if (!(event.getServer() instanceof GameTestServer)
                    || !successCalled || invocationCount != 1 || worldLoadCount != 1) {
                throw new IllegalStateException("Native smoke did not reach successful shutdown");
            }
            target = ExactJarVerifier.verify(config);
            ledger.pass(finishedAtTick, true, List.of(), Map.of(
                "testId", SMOKE.toString(), "nativeSucceedCalled", true,
                "invocationCount", invocationCount, "maxTicks", 20));
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("nativeGameTestServer", true);
            details.put("serverStoppedEventObserved", true);
            details.put("nativeResultRequiresOuterLogAndExitAudit", true);
            if (botaniaProviderEvidence != null) {
                details.put("botaniaBlockProvider", botaniaProviderEvidence);
            }
            ReceiptSupport.writeImmutableJson(config.receiptPath(),
                ledger.receipt(config, worldLoadCount, target, details));
            ExactJarValidationMod.LOGGER.info(
                "[ExactJarValidation] PASS native-gametest-smoke");
            ExactJarValidationMod.LOGGER.info(
                "[ExactJarValidation] gametest receipt sealed");
        } catch (Exception exception) {
            ExactJarValidationMod.LOGGER.error(
                "[ExactJarValidation] FAIL native GameTest validation", exception);
        }
    }

    private static boolean gameTestLane() {
        return "gametest".equals(System.getProperty("exactJarValidation.lane"));
    }

    private static boolean upstreamMode() {
        String mode = System.getProperty("exactJarValidation.gameTestMode", "smoke");
        if (!mode.equals("smoke") && !mode.equals("upstream")) {
            throw new IllegalStateException("Unknown exactJarValidation.gameTestMode: " + mode);
        }
        return gameTestLane() && mode.equals("upstream");
    }

    private static String selector() {
        String selector = System.getProperty("exactJarValidation.gameTestSelector", "");
        if (selector.isBlank() || selector.startsWith(ExactJarValidationMod.MOD_ID + ":")) {
            throw new IllegalStateException("Upstream mode needs a candidate test selector: " + selector);
        }
        return selector;
    }
}
