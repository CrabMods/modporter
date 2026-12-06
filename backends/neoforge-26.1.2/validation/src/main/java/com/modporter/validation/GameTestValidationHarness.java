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

    /** Upstream mode binds the exact JAR before the native runner starts the candidate's tests. */
    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        if (!gameTestLane() || !upstreamMode()) return;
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
