package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** NeoForge 1.21.1 ViewportEvent listeners: exact 26.1.2 transports and their fail-closed shapes. */
class Neo2612ViewportEventsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/client/Camera.java" to """
                package net.minecraft.client;
                public class Camera { public boolean isDetached() { return false; } public void move(float a, float b, float c) {}
                    public float getMaxZoom(float d) { return d; } public boolean isInitialized() { return true; } }
            """,
            "net/minecraft/world/level/material/FogType.java" to "package net.minecraft.world.level.material; public enum FogType { LAVA, WATER, POWDER_SNOW, NONE }",
            "net/minecraft/client/renderer/FogRenderer.java" to "package net.minecraft.client.renderer; public class FogRenderer { public enum FogMode { FOG_SKY, FOG_TERRAIN } }",
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/bus/api/IEventBus.java" to "package net.neoforged.bus.api; public interface IEventBus { void register(Object listener); void unregister(Object listener); }",
            "net/neoforged/neoforge/common/NeoForge.java" to "package net.neoforged.neoforge.common; public class NeoForge { public static final net.neoforged.bus.api.IEventBus EVENT_BUS = null; }",
            "net/neoforged/fml/common/EventBusSubscriber.java" to "package net.neoforged.fml.common; public @interface EventBusSubscriber {}",
            "net/minecraft/client/renderer/DimensionSpecialEffects.java" to "package net.minecraft.client.renderer; public abstract class DimensionSpecialEffects {}",
            "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to "package net.neoforged.neoforge.client.event; public class RenderLevelStageEvent {}",
            "net/minecraft/world/entity/LivingEntity.java" to ENTITY_SOURCES.getValue("net/minecraft/world/entity/LivingEntity.java"),
            "net/minecraft/world/entity/Entity.java" to ENTITY_SOURCES.getValue("net/minecraft/world/entity/Entity.java"),
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                public class RenderSystem { public static void enableBlend() {} public static void disableBlend() {} public static void enableCull() {}
                    public static void disableCull() {} public static void blendFunc(int s, int d) {} public static Object getModelViewMatrix() { return null; }
                    public static void setShaderColor(float r, float g, float b, float a) {} }
            """,
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public final class ItemStack { public boolean isEmpty() { return false; } }",
            "net/minecraft/client/color/item/ItemColor.java" to """
                package net.minecraft.client.color.item;
                @FunctionalInterface public interface ItemColor { int getColor(net.minecraft.world.item.ItemStack stack, int tintIndex); }
            """,
            "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java" to """
                package net.neoforged.neoforge.client.event;
                public class RegisterColorHandlersEvent { public static class Item extends RegisterColorHandlersEvent {
                    public void register(net.minecraft.client.color.item.ItemColor color, net.minecraft.world.level.ItemLike... items) {} } }
            """,
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public final class ResourceLocation { public static ResourceLocation withDefaultNamespace(String p) { return null; } public static ResourceLocation parse(String p) { return null; }
                    public static ResourceLocation fromNamespaceAndPath(String n, String p) { return null; } }
            """,
            "com/mojang/blaze3d/vertex/PoseStack.java" to """
                package com.mojang.blaze3d.vertex;
                public class PoseStack { public void pushPose() {} public void popPose() {} public void translate(double x, double y, double z) {} public void mulPose(Object m) {} }
            """,
            "net/neoforged/neoforge/client/event/ViewportEvent.java" to """
                package net.neoforged.neoforge.client.event;
                import net.minecraft.client.Camera;
                public abstract class ViewportEvent {
                    public Camera getCamera() { return null; } public double getPartialTick() { return 0; }
                    public static class RenderFog extends ViewportEvent {
                        public net.minecraft.client.renderer.FogRenderer.FogMode getMode() { return null; }
                        public net.minecraft.world.level.material.FogType getType() { return null; }
                        public float getFarPlaneDistance() { return 0; } public float getNearPlaneDistance() { return 0; }
                        public void setFarPlaneDistance(float d) {} public void setNearPlaneDistance(float d) {}
                        public void scaleFarPlaneDistance(float f) {} public void scaleNearPlaneDistance(float f) {}
                        public void setCanceled(boolean c) {} public boolean isCanceled() { return false; }
                    }
                    public static class ComputeFogColor extends ViewportEvent {
                        public float getRed() { return 0; } public void setRed(float r) {} public float getGreen() { return 0; } public void setGreen(float g) {}
                    }
                    public static class ComputeCameraAngles extends ViewportEvent {
                        public float getYaw() { return 0; } public void setYaw(float y) {} public void setRoll(float r) {}
                    }
                    public static class ComputeFov extends ViewportEvent { public void setFOV(double f) {} }
                }
            """
        ).forEach { (path, code) -> put(api, path, code) }
    }

    @Test fun `guarded absolute camera projection narrows degrees only at the target event`() {
        val root = project("absolute", mapOf("Lens.java" to """
            package example;
            import net.neoforged.neoforge.client.event.ViewportEvent;
            class Lens {
                static boolean active() { return true; }
                static float radians(float partial) { return partial; }
                public static void fov(ViewportEvent.ComputeFov event) {
                    if (active()) { event.setFOV(Math.toDegrees(radians((float) event.getPartialTick()))); }
                }
            }
        """))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = root.resolve("src/main/java/example/Lens.java").readText()
        assertTrue(result.notes.any { it.section == "Viewport events" && "absolute FOV" in it.text }, result.notes.toString())
        assertTrue("event.setFOV((float) Math.toDegrees(radians((float) event.getPartialTick())))" in text, text)
        assertTrue(text.split("event.getPartialTick()").size == 2)
    }

    private fun project(name: String, sources: Map<String, String>): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        sources.forEach { (path, code) -> put(root, "src/main/java/example/$path", code) }
    }

    private companion object {
        val ENTITY_SOURCES = mapOf(
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity { public boolean canFreeze() { return true; } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public final float getEyeHeight() { return 0; } }")
    }

    /** Library classes as the port meets them: compiled, without source, so their members resolve to no AST. */
    private fun libraries(): Path = temp.resolve("libraries").also { out ->
        if (out.exists()) return@also
        val sources = temp.resolve("library-sources")
        (ENTITY_SOURCES + mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                public class Level { public Object getFluidState(net.minecraft.core.BlockPos pos) { return null; } }
            """,
            "net/minecraft/client/multiplayer/ClientLevel.java" to """
                package net.minecraft.client.multiplayer;
                public class ClientLevel extends net.minecraft.world.level.Level {}
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    public net.minecraft.client.multiplayer.ClientLevel level;
                    public static Minecraft getInstance() { return null; }
                }
            """,
            "net/neoforged/neoforge/common/ModConfigSpec.java" to """
                package net.neoforged.neoforge.common;
                public class ModConfigSpec { public static class ConfigValue<T> { public T get() { return null; } } public static class BooleanValue extends ConfigValue<Boolean> {} }
            """,
            "net/neoforged/neoforge/registries/DeferredHolder.java" to "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> { public T get() { return null; } }",
            "top/theillusivec4/curios/api/type/capability/ICuriosItemHandler.java" to """
                package top.theillusivec4.curios.api.type.capability;
                public interface ICuriosItemHandler { java.util.Optional<Object> findFirstCurio(java.util.function.Predicate<net.minecraft.world.item.ItemStack> filter);
                    java.util.Optional<Object> findFirstCurio(net.minecraft.world.item.Item item); }
            """,
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public final class ItemStack { public boolean isEmpty() { return false; } }",
            "top/theillusivec4/curios/api/CuriosApi.java" to """
                package top.theillusivec4.curios.api;
                public class CuriosApi { public static java.util.Optional<top.theillusivec4.curios.api.type.capability.ICuriosItemHandler> getCuriosInventory(net.minecraft.world.entity.LivingEntity entity) { return null; } }
            """
        )).forEach { (path, code) -> put(sources, path, code) }
        val files = java.nio.file.Files.walk(sources).use { walk -> walk.filter { it.toString().endsWith(".java") }.map { it.toString() }.toList() }
        val compiler = requireNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()) { "the library stubs need a JDK compiler" }
        out.createDirectories()
        assertEquals(0, compiler.run(null, null, null, *(listOf("-d", out.toString()) + files).toTypedArray()))
    }

    private fun run(root: Path, modules: List<com.modporter.platforms.neoforge.ResolvedSourceModule> = emptyList(), libraries: Boolean = false): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        if (libraries) solver.add(ClassLoaderTypeSolver(java.net.URLClassLoader(arrayOf(libraries().toUri().toURL()), null)))
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }, sourceModules = { modules }).apply(root)
    }

    private fun fails(root: Path, text: String, modules: List<com.modporter.platforms.neoforge.ResolvedSourceModule> = emptyList(), libraries: Boolean = false) {
        val errors = run(root, modules, libraries).errors.joinToString(); assertTrue(errors.contains(text), errors)
    }

    private val helper = "com.modporter.generated.example.v2612.client.render.LegacyViewportEvents"

    private val events = """
        package example;
        import net.minecraft.client.Camera;
        import net.minecraft.world.level.material.FogType;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.neoforge.client.event.ViewportEvent;
        @net.neoforged.fml.common.EventBusSubscriber
        public class Events {
            static boolean blinded;
            static boolean blinded() { return blinded; }
            @SubscribeEvent
            public static void fog(ViewportEvent.RenderFog event) {
                if (blinded()) {
                    event.setFarPlaneDistance(0);
                    event.setNearPlaneDistance(0);
                    event.setCanceled(true);
                } else if (event.getType() == FogType.WATER) {
                    // deeper sight
                    event.scaleFarPlaneDistance(6.25f);
                    event.setCanceled(true);
                    return;
                }
            }
            @SubscribeEvent
            public static void color(ViewportEvent.ComputeFogColor event) {
                event.setRed(event.getRed() * 0.5f);
            }
            @SubscribeEvent
            public static void camera(ViewportEvent.ComputeCameraAngles event) {
                Camera camera = event.getCamera();
                if (camera.isDetached()) camera.move(-camera.getMaxZoom(4), 0, 0);
                event.setYaw(event.getYaw() + 1);
            }
        }
    """

    private val adapter = "com.modporter.generated.example.v2612.client.render.LegacyRenderFog"

    @Test fun `fog listeners are posted as 1_21_1 posted them, fog colours and camera angles keep their 1_21_1 effect`() {
        val root = project("accepted", mapOf("Events.java" to events))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Events.java").readText()
        assertTrue(output.contains("public static void fog($adapter event) {"), output)
        assertFalse(Regex("""@SubscribeEvent\s+public static void fog""").containsMatchIn(output), output)
        assertTrue(output.contains("event.setFarPlaneDistance(0);") && output.contains("event.setCanceled(true);") && output.contains("event.scaleFarPlaneDistance(6.25f);"), output)
        assertTrue(output.contains("event.getType() == FogType.WATER") && output.contains("// deeper sight"), output)
        assertTrue(output.contains("if ($helper.detached()) camera.move(-camera.getMaxZoom(4), 0, 0);"), output)
        assertTrue(output.contains("event.setRed(event.getRed() * 0.5f);") && output.contains("event.setYaw(event.getYaw() + 1);"), output)
        val generated = root.resolve("src/main/java/${adapter.replace('.', '/')}.java").readText()
        assertTrue(generated.contains("example.Events.fog(event);") && generated.contains("private static final boolean ALL_PASSES = false;") &&
            !generated.contains("renderSkyRuns") && !generated.contains("@ALL_PASSES") && generated.contains("public static SkyFog skyFog(int call)"), generated)
        assertTrue(generated.contains("com.modporter.generated.example.v2612.client.LegacyDimensionEffects.isFoggyAt(level, Mth.floor(position.x), Mth.floor(position.y))") &&
            generated.contains("|| minecraft.gui.getBossOverlay().shouldCreateWorldFog()") &&
            generated.contains("Set.of(\"minecraft:swamp\", \"minecraft:mangrove_swamp\")"), generated)
        assertTrue(generated.contains("fog.renderDistanceEnd = terrain.farPlaneDistance;") && generated.contains("if (sky.canceled()) fog.skyEnd = sky.end();"), generated)
        assertFalse(root.resolve("src/main/java/${helper.replace('.', '/')}.java").readText().contains("FogData"))
        val notes = result.notes.joinToString { it.text }
        assertTrue(notes.contains("ViewportEvent.RenderFog posted by the generated LegacyRenderFog as 1.21.1 posted it") && notes.contains("ComputeFogColor keeps its members") &&
            notes.contains("Camera#isDetached reads the value 1.21.1 had stored before the event"), notes)
        // The pass and the 1.21.1 inputs are the adapter's: FogMode names its enum in every unit; a project closer-water-fog tag joins 1.21.1's.
        val mode = project("mode", mapOf("Events.java" to events.replace("if (blinded()) {",
            "if (event.getMode() == FogRenderer.FogMode.FOG_SKY && Hooks.terrain(event.getMode())) {\n event.setFarPlaneDistance(event.getFarPlaneDistance() * 0.5f);")
            .replace("import net.minecraft.client.Camera;", "import net.minecraft.client.Camera;\nimport net.minecraft.client.renderer.FogRenderer;"),
            "Hooks.java" to "package example; import net.minecraft.client.renderer.FogRenderer; class Hooks { static boolean terrain(FogRenderer.FogMode mode) { return mode == FogRenderer.FogMode.FOG_TERRAIN; } }"))
        put(mode, "src/main/resources/data/minecraft/tags/worldgen/biome/has_closer_water_fog.json", """{"values":["example:bog"]}""")
        val modeResult = run(mode)
        assertTrue(modeResult.errors.isEmpty(), modeResult.errors.joinToString())
        val modeOutput = mode.resolve("src/main/java/example/Events.java").readText()
        assertTrue(modeOutput.contains("event.getMode() == $adapter.FogMode.FOG_SKY") && !modeOutput.contains("import net.minecraft.client.renderer.FogRenderer;"), modeOutput)
        val hooks = mode.resolve("src/main/java/example/Hooks.java").readText()
        assertTrue(hooks.contains("static boolean terrain($adapter.FogMode mode)") && hooks.contains("mode == $adapter.FogMode.FOG_TERRAIN") &&
            !hooks.contains("import net.minecraft.client.renderer.FogRenderer;"), hooks)
        assertTrue(mode.resolve("src/main/java/${adapter.replace('.', '/')}.java").readText().contains("Set.of(\"minecraft:swamp\", \"minecraft:mangrove_swamp\", \"example:bog\")"))
    }

    @Test fun `fog listeners with unproven registration, state, calls or dimension effects fail closed`() {
        fun variant(name: String, from: String, to: String) = project(name, mapOf("Events.java" to events.replace(from, to).also { assertNotEquals(events, it, name) }))
        val stateful = "static boolean blinded() { blinded = !blinded; return blinded; }"
        // A build whose dimension family template lacks the renderSky contract fails closed (the dimension family's template now has it).
        val template = com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate
        com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = { "public static boolean isFoggyAt(ClientLevel level, int x, int y)" }
        try {
            fails(variant("state", "static boolean blinded() { return blinded; }", stateful), "renderSky contract on LegacyDimensionEffects (skyFogRuns, skyType, timeOfDay missing")
        } finally {
            com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = template
        }
        fails(variant("library", "if (blinded()) {", "if (blinded() && Math.abs(-1) > 0) {"), "java.lang.Math#abs(int) has no 1.21.1 query evidence")
        fails(variant("stateful-library", "static boolean blinded() { return blinded; }", "static boolean blinded() { blinded = Math.abs(-1) > 0; return blinded; }"),
            "makes an unproven call (`Math.abs(-1)")
        fails(variant("instance", "public static void fog(", "public void fog("), "other than a static @SubscribeEvent method of an @EventBusSubscriber class")
        fails(variant("escape", "if (blinded()) {", "if (blinded() && java.util.Objects.nonNull(event)) {"), "escapes the listener")
        fails(variant("two", "public static void color(ViewportEvent.ComputeFogColor event) {",
            "public static void other(ViewportEvent.RenderFog second) {}\n public static void color(ViewportEvent.ComputeFogColor event) {"),
            "the project has 2 1.21.1 RenderFog listeners")
        fails(variant("fov", "public static void color(ViewportEvent.ComputeFogColor event) {",
            "public static void fov(ViewportEvent.ComputeFov other) { other.setFOV(70); }\n static void color(ViewportEvent.ComputeFogColor event) {"),
            "ComputeFov listener has no proven 26.1.2 transport")
        fails(variant("initialized", "if (camera.isDetached())", "if (camera.isInitialized())"), "reads 1.21.1 Camera#isInitialized during ComputeCameraAngles")
    }

    @Test fun `a fluid query can use the client initializer of an unchanged Level local`() {
        fun listener(rebind: String) = """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.world.level.Level;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.ViewportEvent;
            @net.neoforged.fml.common.EventBusSubscriber
            public class Events {
                private static Level otherLevel;
                @SubscribeEvent public static void fog(ViewportEvent.RenderFog event) {
                    Level level = Minecraft.getInstance().level;
                    $rebind
                    if (level.getFluidState(null) != null) {
                        event.scaleFarPlaneDistance(6.25f);
                        event.setCanceled(true);
                    }
                }
            }
        """
        val client = project("stable-client-level", mapOf("Events.java" to listener("")))
        val migrated = run(client, libraries = true)
        assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString())
        val output = client.resolve("src/main/java/example/Events.java").readText()
        assertTrue(output.contains("fog($adapter event)") && output.contains("level.getFluidState(null)"), output)

        val mixed = project("reassigned-client-level", mapOf("Events.java" to listener("level = otherLevel;")))
        val refused = run(mixed, libraries = true)
        assertTrue(refused.errors.any { it.contains("Level#getFluidState") && it.contains("unproven call") }, refused.errors.joinToString())
    }

    @Test fun `a fog listener that writes state sees every 1_21_1 pass in count and order, unless window code also writes that state`() {
        val previous = com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate
        com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = {
            "public static int skyFogRuns(ClientLevel level, Camera camera, float partialTick, boolean foggy) public static String skyType(ClientLevel level) " +
                "public static float timeOfDay(ClientLevel level, float partialTick)"
        }
        try {
            val stateful = events.replace("static boolean blinded() { return blinded; }", "static boolean blinded() { blinded = !blinded; return blinded; }\n" +
                "    @SubscribeEvent public static void unload(example.Unload event) { blinded = false; }")
            val root = project("stateful", mapOf("Events.java" to stateful, "Unload.java" to "package example; public class Unload {}"))
            val result = run(root)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val generated = root.resolve("src/main/java/${adapter.replace('.', '/')}.java").readText()
            assertTrue(generated.contains("private static final boolean ALL_PASSES = true;") &&
                generated.contains("runs = renderSkyRuns(level, camera, (float) partialTick, foggy, type);") &&
                generated.contains("int custom = com.modporter.generated.example.v2612.client.LegacyDimensionEffects.skyFogRuns(level, camera, partialTick, foggy);") &&
                generated.contains("darkDisc(level, (float) partialTick, calls);") && !generated.contains("@ALL_PASSES") && !generated.contains("/*}@*/"), generated)
            assertTrue(result.notes.joinToString { it.text }.contains("per frame every 1.21.1 pass in count and order"))
            // A RenderLevelStageEvent listener (AFTER_SKY runs between the sky passes and the terrain pass) writing the same state.
            val window = project("window", mapOf("Events.java" to stateful.replace("public static void unload(example.Unload event) { blinded = false; }",
                "public static void unload(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) { blinded = false; }")))
            fails(window, "blinded = false` also writes, and that code runs between 1.21.1's first sky and its terrain fog setup")
        } finally {
            com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = previous
        }
    }

    @Test fun `library calls proven idempotent memoization replay every pass, other library writes and unpinned evidence fail closed`() {
        val previous = com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate
        com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = {
            "public static int skyFogRuns(ClientLevel level, Camera camera, float partialTick, boolean foggy) public static String skyType(ClientLevel level) " +
                "public static float timeOfDay(ClientLevel level, float partialTick)"
        }
        fun variant(name: String, body: String) = project(name, mapOf("Events.java" to events.replace("static boolean blinded() { return blinded; }",
            "static net.neoforged.neoforge.common.ModConfigSpec.BooleanValue GLOVES; static net.neoforged.neoforge.registries.DeferredHolder<Object, String> HELMET;\n" +
                "    static net.minecraft.world.entity.LivingEntity wearer;\n    static boolean blinded() { $body }").also { assertNotEquals(events, it, name) }))
        try {
            // ModConfigSpec.ConfigValue#get and DeferredHolder#get only memoize (26.1.2 NeoForge bytecode): every 1.21.1 pass is replayed.
            val config = variant("memoized", "return GLOVES.get() && HELMET.get() != null;")
            val result = run(config, libraries = true)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            assertTrue(config.resolve("src/main/java/${adapter.replace('.', '/')}.java").readText().contains("private static final boolean ALL_PASSES = true;"))
            val note = result.notes.joinToString { it.text }
            assertTrue(note.contains("per frame every 1.21.1 pass in count and order") && note.contains("proves idempotent memoization") &&
                note.contains("net.neoforged.neoforge.common.ModConfigSpec.ConfigValue#get(), net.neoforged.neoforge.registries.DeferredHolder#get()"), note)
            // Curios evidence holds only for the Curios version the 1.21.1 build resolves.
            val curios = variant("curios", "return top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(wearer).isPresent();")
            fails(curios, "memoizes library state with evidence from top.theillusivec4.curios:curios-neoforge:9.2.3+1.21.1, and the 1.21.1 build resolves no top.theillusivec4.curios:curios-neoforge", libraries = true)
            fun curiosModule(version: String) = com.modporter.platforms.neoforge.ResolvedSourceModule("top.theillusivec4.curios", "curios-neoforge", version,
                temp.resolve("curios-neoforge-$version.jar"), "compileClasspath")
            fails(curios, "the 1.21.1 build resolves top.theillusivec4.curios:curios-neoforge:9.0.5+1.21.1", listOf(curiosModule("9.0.5+1.21.1")), libraries = true)
            val pinned = run(curios, listOf(curiosModule("9.2.3+1.21.1")), libraries = true)
            assertTrue(pinned.errors.isEmpty(), pinned.errors.joinToString())
            // findFirstCurio(Item) reads and writes the first-curio cache under a non-empty key: no idempotent memoization.
            fails(variant("cache", "return top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(wearer).get().findFirstCurio((net.minecraft.world.item.Item) null).isPresent();"),
                "does not prove idempotent memoization: the overloads that take an Item or a cache key", listOf(curiosModule("9.2.3+1.21.1")), libraries = true)
        } finally {
            com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = previous
        }
        // Without the dimension family's sky contract a memoizing listener stays closed (it writes library state).
        com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = { "public static boolean isFoggyAt(ClientLevel level, int x, int y)" }
        try {
            fails(variant("memoized-gate", "return GLOVES.get();"), "renderSky contract on LegacyDimensionEffects (skyFogRuns, skyType, timeOfDay missing", libraries = true)
        } finally {
            com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = previous
        }
    }

    @Test fun `a cache write no window reader sees replays while no window code runs its library`() {
        val previous = com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate
        com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = {
            "public static int skyFogRuns(ClientLevel level, Camera camera, float partialTick, boolean foggy) public static String skyType(ClientLevel level) " +
                "public static float timeOfDay(ClientLevel level, float partialTick)"
        }
        val listener = events.replace("static boolean blinded() { return blinded; }",
            "static net.minecraft.world.entity.LivingEntity wearer;\n    static boolean blinded() { return top.theillusivec4.curios.api.CuriosApi" +
                ".getCuriosInventory(wearer).get().findFirstCurio(s -> !s.isEmpty()).isPresent(); }")
        fun curios() = listOf(com.modporter.platforms.neoforge.ResolvedSourceModule("top.theillusivec4.curios", "curios-neoforge", "9.2.3+1.21.1",
            temp.resolve("curios-neoforge-9.2.3+1.21.1.jar"), "compileClasspath"))
        val stage = "@net.neoforged.fml.common.EventBusSubscriber public class Stage { @net.neoforged.bus.api.SubscribeEvent " +
            "public static void stage(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) { BODY } }"
        try {
            // findFirstCurio(Predicate) writes the cache under "", which no version reads: every pass replays while the window stays out of Curios.
            val root = project("curios-window", mapOf("Events.java" to listener, "Stage.java" to "package example; " + stage.replace("BODY", "System.nanoTime();")))
            val result = run(root, curios(), libraries = true)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val note = result.notes.joinToString { it.text }
            assertTrue(note.contains("ICuriosItemHandler#findFirstCurio(java.util.function.Predicate<net.minecraft.world.item.ItemStack>) only while no " +
                "window code runs top.theillusivec4.curios."), note)
            // A stage listener (it runs at AFTER_SKY, between the passes) that calls Curios, directly or through project code.
            fails(project("curios-stage", mapOf("Events.java" to listener, "Stage.java" to "package example; " + stage.replace("BODY", "Hooks.worn();"),
                "Hooks.java" to "package example; class Hooks { static boolean worn() { return top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(null).isPresent(); } }")),
                "window code `src/main/java/example/Hooks.java:1` `top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(null)` (calls " +
                    "top.theillusivec4.curios.api.CuriosApi#getCuriosInventory)", curios(), libraries = true)
            // A vanilla member Curios' mixins inject into, called from a renderSky override.
            fails(project("curios-hook", mapOf("Events.java" to listener, "Sky.java" to """
                package example;
                public class Sky extends net.minecraft.client.renderer.DimensionSpecialEffects {
                    public boolean renderSky(net.minecraft.world.entity.LivingEntity entity) { return entity.canFreeze(); }
                }
            """)), "calls a member the library's mixins inject into", curios(), libraries = true)
            // A project mixin that runs Curios and injects into a member the 1.21.1 window code calls (FogRenderer#setupFog: LivingEntity#hasEffect).
            fails(project("curios-mixin", mapOf("Events.java" to listener, "EntityMixin.java" to """
                package example;
                @org.spongepowered.asm.mixin.Mixin(net.minecraft.world.entity.LivingEntity.class)
                public class EntityMixin {
                    @org.spongepowered.asm.mixin.injection.Inject(method = "hasEffect", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
                    private void worn(Object info) { top.theillusivec4.curios.api.CuriosApi.getCuriosInventory(null); }
                }
            """)), "injects into net.minecraft.world.entity.LivingEntity#hasEffect and runs the library", curios(), libraries = true)
        } finally {
            com.modporter.rules.neoforge1211to2612.Neo2612ViewportEvents.dimensionEffectsTemplate = previous
        }
    }

    private val effects = """
        package example;
        import com.mojang.blaze3d.systems.RenderSystem;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.world.entity.LivingEntity;
        public enum Effects {
            SHIELDS {
                @Override
                public void render(LivingEntity entity, double x, double y, double z) {
                    PoseStack ms = new PoseStack();
                    ms.mulPose(RenderSystem.getModelViewMatrix());
                    ms.pushPose();
                    ms.translate(x, y, z);
                    ms.translate(0, 0.5F - entity.getEyeHeight(), 0);
                    RenderSystem.enableBlend();
                    RenderSystem.disableCull();
                    RenderSystem.blendFunc(770, 771);
                    RenderSystem.enableCull();
                    RenderSystem.disableBlend();
                    ms.popPose();
                }
            };
            public void render(LivingEntity entity, double x, double y, double z) {
            }
        }
    """

    private val stage = """
        package example;
        @net.neoforged.fml.common.EventBusSubscriber
        public class Stage {
            @net.neoforged.bus.api.SubscribeEvent
            public static void stage(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) {
                for (Effects effect : Effects.values()) effect.render(null, 0.0, 0.0, 0.0);
            }
        }
    """

    @Test fun `vanilla texture path literals take their proven 26_1_2 rename or fail closed`() {
        val textures = """
            package example;
            import net.minecraft.resources.ResourceLocation;
            public class Textures {
                static final ResourceLocation CHAIN = ResourceLocation.withDefaultNamespace("textures/block/chain.png");
                static final ResourceLocation QUALIFIED = ResourceLocation.parse("minecraft:textures/block/chain.png");
                static final String MOON = "textures/environment/moon_phases.png";
                static final ResourceLocation MOON_ID = ResourceLocation.parse(MOON);
                static final ResourceLocation OWN = ResourceLocation.fromNamespaceAndPath("example", "textures/environment/moon_phases.png");
                static final ResourceLocation KEPT = ResourceLocation.withDefaultNamespace("textures/block/stone.png");
                static final ResourceLocation BEAM = ResourceLocation.parse("textures/entity/guardian_beam.png");
            }
        """
        // The moon sheet has no single 26.1.2 file (eight celestial sprites): no proven counterpart.
        fails(project("moon", mapOf("Textures.java" to textures)),
            "\"textures/environment/moon_phases.png\" names the 1.21.1 vanilla texture assets/minecraft/textures/environment/moon_phases.png")
        fails(project("moon-reason", mapOf("Textures.java" to textures)), "26.1.2 has no single moon texture: SkyRenderer#buildMoonPhases")
        val root = project("chain", mapOf("Textures.java" to textures.replace("static final ResourceLocation MOON_ID = ResourceLocation.parse(MOON);", "")))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Textures.java").readText()
        assertTrue(output.contains("withDefaultNamespace(\"textures/block/iron_chain.png\")") && output.contains("parse(\"minecraft:textures/block/iron_chain.png\")") &&
            output.contains("fromNamespaceAndPath(\"example\", \"textures/environment/moon_phases.png\")") && output.contains("\"textures/environment/moon_phases.png\";") &&
            output.contains("\"textures/block/stone.png\""), output)
        // A bound texture 26.1.2 moved takes the file vanilla binds for the same role (lead decision 2, round 16).
        assertTrue(output.contains("parse(\"textures/entity/guardian/guardian_beam.png\")"), output)
        val notes = result.notes.joinToString { it.text }
        assertTrue(notes.contains("the 1.21.1 vanilla texture assets/minecraft/textures/block/chain.png is the 26.1.2 client jar's textures/block/iron_chain.png") &&
            notes.contains("textures/entity/guardian/guardian_beam.png (vanilla-texture-path-renames.json: 1.21.1 GuardianRenderer:25"), notes)
        // The project's own file under the vanilla path is what both versions load.
        val shipped = project("shipped", mapOf("Textures.java" to textures))
        put(shipped, "src/main/resources/assets/minecraft/textures/environment/moon_phases.png", "png")
        assertTrue(run(shipped).errors.none { "moon_phases" in it })
        // A literal handed to a project constructor whose parameter reaches parse on the branch a guard proves for both paths.
        val renderer = """
            package example;
            import net.minecraft.resources.ResourceLocation;
            public class Renderer {
                final ResourceLocation texture;
                public Renderer(Object context, String textureName) {
                    if (textureName.startsWith("textures")) {
                        texture = ResourceLocation.parse(textureName);
                    } else {
                        texture = ResourceLocation.fromNamespaceAndPath("example", "textures/entity/" + textureName);
                    }
                }
            }
        """
        val setup = "package example; public class Setup { static Object book() { return new Renderer(null, \"textures/entity/enchanting_table_book.png\"); } }"
        val flow = project("flow", mapOf("Renderer.java" to renderer, "Setup.java" to setup))
        val flowResult = run(flow)
        assertTrue(flowResult.errors.isEmpty(), flowResult.errors.joinToString())
        assertTrue(flow.resolve("src/main/java/example/Setup.java").readText().contains("new Renderer(null, \"textures/entity/enchantment/enchanting_table_book.png\")"))
        // Another use on the literal's path is unproven: fail closed.
        fails(project("flow-other", mapOf("Renderer.java" to renderer.replace("texture = ResourceLocation.parse(textureName);",
            "texture = ResourceLocation.parse(textureName); System.out.println(textureName);"), "Setup.java" to setup)),
            "reads it as a minecraft path and also as `System.out.println(textureName)`")
    }

    @Test fun `a mod's own ItemColor implementations keep their bodies on the generated interface and register through getColor`() {
        val colors = """
            package example;
            import net.minecraft.client.color.item.ItemColor;
            import net.minecraft.world.item.ItemStack;
            public class Colors {
                public static class Phial implements ItemColor {
                    @Override
                    public int getColor(ItemStack stack, int tintIndex) { return tintIndex == 0 ? 0xFF0000 : -1; }
                }
                static final ItemColor SHARED = new Phial();
            }
        """
        val setup = """
            package example;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            @net.neoforged.fml.common.EventBusSubscriber
            public class ClientSetup {
                static net.minecraft.world.item.Item PHIAL;
                @net.neoforged.bus.api.SubscribeEvent
                public static void colors(RegisterColorHandlersEvent.Item event) {
                    event.register(new Colors.Phial(), PHIAL);
                    event.register(Colors.SHARED, PHIAL);
                    event.register((stack, tint) -> -1, PHIAL);
                }
            }
        """
        val root = project("colors", mapOf("Colors.java" to colors, "ClientSetup.java" to setup))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val generated = "com.modporter.generated.example.v2612.client.LegacyItemColors"
        val ported = root.resolve("src/main/java/example/Colors.java").readText()
        assertTrue(ported.contains("implements $generated.ItemColor") && ported.contains("static final $generated.ItemColor SHARED = new Phial();") &&
            ported.contains("return tintIndex == 0 ? 0xFF0000 : -1;") && !ported.contains("import net.minecraft.client.color.item.ItemColor;"), ported)
        val registrations = root.resolve("src/main/java/example/ClientSetup.java").readText()
        assertTrue(registrations.contains("new Colors.Phial()::getColor, PHIAL") && registrations.contains("Colors.SHARED::getColor, PHIAL") &&
            registrations.contains("(stack, tint) -> -1, PHIAL"), registrations)
        assertTrue(root.resolve("src/main/java/${generated.replace('.', '/')}.java").readText().contains("int getColor(ItemStack stack, int tintIndex);"))
        // An anonymous ItemColor class has no proven printer transport.
        fails(project("anonymous", mapOf("Colors.java" to colors.replace("new Phial();", "new ItemColor() { public int getColor(ItemStack s, int t) { return -1; } };"),
            "ClientSetup.java" to setup)), "names 1.21.1 ItemColor in a creation")
    }

    @Test fun `a body that only toggles blend and cull state around a local pose stack becomes empty with a platform note`() {
        val root = project("toggles", mapOf("Effects.java" to effects, "Stage.java" to stage))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Effects.java").readText()
        assertFalse(output.contains("RenderSystem.enableBlend()") || output.contains("ms.pushPose()"), output)
        assertTrue(output.contains("SHIELDS {") && output.contains("@Override"), output)
        val note = result.notes.joinToString { it.text }
        assertTrue(note.contains("only toggled 1.21.1 global render state (RenderSystem.enableBlend(); RenderSystem.disableCull(); RenderSystem.blendFunc(770, 771)") &&
            note.contains("Platform: the blend function the 1.21.1 body left set lingered only for later draws that set none"), note)
        // A cull toggle that is not set back, or a draw-free body with another call, is not this shape: it is left to its other contracts.
        for ((name, from, to) in listOf(Triple("unbalanced", "RenderSystem.enableCull();", ""),
            Triple("color", "RenderSystem.disableBlend();", "RenderSystem.disableBlend();\n RenderSystem.setShaderColor(1, 1, 1, 1);"))) {
            val variant = project(name, mapOf("Effects.java" to effects.replace(from, to).also { assertNotEquals(effects, it) }, "Stage.java" to stage))
            run(variant)
            assertTrue(variant.resolve("src/main/java/example/Effects.java").readText().contains("RenderSystem.enableBlend();"), name)
        }
        // A caller outside a client render event listener: 1.21.1's render thread assertion is unproven.
        fails(project("thread", mapOf("Effects.java" to effects, "Stage.java" to stage, "Tick.java" to "package example; class Tick { static void tick() { Effects.SHIELDS.render(null, 0.0, 0.0, 0.0); } }")),
            "calls it outside a client render event listener")
    }

    @Test fun `instance RenderFog listener registered via NeoForge EVENT_BUS routes through LegacyRenderFog while unregistered or unregistered-later fails closed`() {
        val listener = """
            package example;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.ViewportEvent;
            public class ClientFog {
                @SubscribeEvent
                public void onFog(ViewportEvent.RenderFog event) {
                    event.setNearPlaneDistance(-8.0F);
                    event.setFarPlaneDistance(50.0F);
                    event.setCanceled(true);
                }
            }
        """
        val proxy = """
            package example;
            import net.neoforged.neoforge.common.NeoForge;
            public class ClientInit {
                public static void init() {
                    NeoForge.EVENT_BUS.register(new ClientFog());
                }
            }
        """
        val root = project("instance-fog", mapOf("ClientFog.java" to listener, "ClientInit.java" to proxy))
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val fogOut = root.resolve("src/main/java/example/ClientFog.java").readText()
        assertTrue(fogOut.contains("LegacyRenderFog event") && !fogOut.contains("@SubscribeEvent"), fogOut)
        val proxyOut = root.resolve("src/main/java/example/ClientInit.java").readText()
        assertTrue(proxyOut.contains("LegacyRenderFog.registerListener(new ClientFog())"), proxyOut)
        val genFog = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/render/LegacyRenderFog.java").readText()
        assertTrue(genFog.contains("registerListener(") && genFog.contains("modporterFogListener.onFog(event)"), genFog)

        // Negative: unregistered instance RenderFog listener fails closed.
        fails(project("instance-fog-unreg", mapOf("ClientFog.java" to listener)), "statically provable")
        // Negative: instance RenderFog listener that is later unregistered fails closed.
        val unregProxy = proxy.replace("NeoForge.EVENT_BUS.register(new ClientFog());",
            "ClientFog f = new ClientFog(); NeoForge.EVENT_BUS.register(f); NeoForge.EVENT_BUS.unregister(f);")
        fails(project("instance-fog-unregister", mapOf("ClientFog.java" to listener, "ClientInit.java" to unregProxy)), "statically provable")
    }
}
