package com.modporter.validation;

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
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Native smoke boundary for input mods which have no upstream GameTests. */
@EventBusSubscriber(modid = ExactJarValidationMod.MOD_ID)
public final class GameTestValidationHarness {
    private static final Identifier SMOKE = Identifier.fromNamespaceAndPath(
        ExactJarValidationMod.MOD_ID, "modporter_smoke");
    private static final List<String> REQUESTED = List.of(
        "target-jar-origin", "native-gametest-smoke");
    private static ValidationConfig config;
    private static ScenarioLedger ledger;
    private static ExactJarVerifier.Evidence target;
    private static int worldLoadCount;
    private static int invocationCount;
    private static boolean successCalled;
    private static long finishedAtTick;

    private GameTestValidationHarness() {}

    static void register(IEventBus modBus) {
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
            helper.succeed();
            finishedAtTick = helper.getTick();
            successCalled = true;
        } catch (Exception exception) {
            throw new IllegalStateException("Exact-JAR native smoke failed", exception);
        }
    }

    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        if (gameTestLane() && event.getLevel() instanceof ServerLevel level
                && Level.OVERWORLD.equals(level.dimension())) {
            worldLoadCount++;
        }
    }

    @SubscribeEvent
    public static void onStopped(ServerStoppedEvent event) {
        if (!gameTestLane()) return;
        try {
            if (!(event.getServer() instanceof GameTestServer)
                    || !successCalled || invocationCount != 1 || worldLoadCount != 1) {
                throw new IllegalStateException("Native smoke did not reach successful shutdown");
            }
            target = ExactJarVerifier.verify(config);
            ledger.pass(finishedAtTick, true, List.of(), Map.of(
                "testId", SMOKE.toString(), "nativeSucceedCalled", true,
                "invocationCount", invocationCount, "maxTicks", 20));
            ReceiptSupport.writeImmutableJson(config.receiptPath(),
                ledger.receipt(config, worldLoadCount, target, Map.of(
                    "nativeGameTestServer", true,
                    "serverStoppedEventObserved", true,
                    "nativeResultRequiresOuterLogAndExitAudit", true)));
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
}
