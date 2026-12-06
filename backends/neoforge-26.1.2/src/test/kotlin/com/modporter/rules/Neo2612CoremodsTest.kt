package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612CoremodPass
import com.modporter.rules.neoforge1211to2612.Neo2612Coremods
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** NeoForge 21.1 ran JavaScript coremods (net.neoforged:coremods); NeoForge 26.1.2 has no coremod engine. */
class Neo2612CoremodsTest {
    @TempDir lateinit var temp: Path

    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)

    @Test fun `javascript coremods without a proof fail closed instead of silently losing their class transformations`() {
        val root = temp.resolve("mod")
        root.resolve("gradle.properties").also { it.parent.createDirectories() }.writeText("mod_id=example\n")
        val coremods = root.resolve("src/main/resources/META-INF/coremods.json").also { it.parent.createDirectories() }
        coremods.writeText("{\n  \"seed\": \"META-INF/asm/seed.js\",\n  \"music\": \"META-INF/asm/music.js\"\n}\n")
        val refused = Neo2612ResourcesPass(context).apply(root)
        assertTrue(refused.errors.any { "JavaScript coremods (seed, music)" in it && "no 26.1.2 loader" in it }, refused.errors.joinToString())
        assertTrue(coremods.exists())
        // A coremod pass decision that removes the declaration lets the resources pass through.
        val decisions = Neo2612Coremods()
        decisions.record(root, Neo2612Coremods.Plan(emptyList(), emptyList(), listOf(coremods.toAbsolutePath().normalize())))
        val planned = Neo2612ResourcesPass(context, coremods = decisions).apply(root)
        assertTrue(planned.errors.none { "coremods" in it }, planned.errors.joinToString())
        coremods.deleteExisting()
        val accepted = Neo2612ResourcesPass(context).apply(root)
        assertTrue(accepted.errors.none { "coremods" in it }, accepted.errors.joinToString())
    }

    @Test fun `the coremod proof needs the 1_21_1 coremod engine in the resolved runtime closure`() {
        val root = temp.resolve("engine")
        root.resolve("gradle.properties").also { it.parent.createDirectories() }.writeText("mod_id=example\n")
        root.resolve("src/main/resources/META-INF/coremods.json").also { it.parent.createDirectories() }.writeText("{\"seed\": \"META-INF/asm/seed.js\"}")
        val modules = listOf(ResolvedSourceModule("org.ow2.asm", "asm", "9.8", temp.resolve("asm.jar"), "runtimeClasspath"))
        val result = Neo2612CoremodPass(Neo2612Coremods(), { modules }, { emptyList() }).apply(root)
        assertTrue(result.errors.any { "no net.neoforged:coremods engine" in it }, result.errors.joinToString())
        assertTrue(root.resolve("src/main/resources/META-INF/coremods.json").exists())
    }

    /** CoremodProbe's record of TwilightForest seed.js on the 1.21.1 WorldOptions(long, boolean, boolean, Optional) constructor. */
    private fun seedTarget(after: List<String>, extraBefore: List<String> = emptyList(), tryCatch: Int = 0) = buildJsonObject {
        val before = listOf("LABEL L0", "LINE 36 L0", "ALOAD 0", "INVOKESPECIAL java/lang/Object.<init>()V", "LABEL L1", "LINE 37 L1", "ALOAD 0", "LLOAD 1",
            "PUTFIELD net/minecraft/world/level/levelgen/WorldOptions.seed:J", "LABEL L2", "LINE 38 L2", "ALOAD 0", "ILOAD 3",
            "PUTFIELD net/minecraft/world/level/levelgen/WorldOptions.generateStructures:Z") + extraBefore + listOf("RETURN")
        put("class", "net/minecraft/world/level/levelgen/WorldOptions"); put("member", "<init>"); put("desc", "(JZZLjava/util/Optional;)V")
        put("status", "delta"); put("classSha256", "7abd06dee2be763d1e6da6cb35149d671ffd24d0eb516b00b809a42e61420559")
        put("access", 2); put("tryCatchBlocks", tryCatch); put("shapeChanged", false); put("otherMembersChanged", false)
        putJsonArray("before") { before.forEach { add(it) } }
        putJsonArray("after") { (after.ifEmpty { before.subList(0, 8) + "INVOKESTATIC twilightforest/ASMHooks.seed(J)J" + before.drop(8) }).forEach { add(it) } }
    }

    @Test fun `a static value hook after the last load of an argument becomes a ModifyVariable mixin`() {
        val hook = Neo2612Coremods.recognize("seed", seedTarget(emptyList())) { it == "twilightforest/ASMHooks" }.getOrThrow()
        assertEquals(1, hook.slot); assertEquals(0, hook.ordinal); assertEquals("J", hook.valueDescriptor); assertFalse(hook.static)
        assertEquals(listOf("ALOAD 0", "INVOKESPECIAL java/lang/Object.<init>()V", "ALOAD 0", "LLOAD 1"), hook.prefix)
        val source = Neo2612Coremods.mixinSource(hook)
        assertTrue(source.contains("@Mixin(targets = \"net.minecraft.world.level.levelgen.WorldOptions\")"), source)
        assertTrue(source.contains("@ModifyVariable(method = \"<init>(JZZLjava/util/Optional;)V\", at = @At(value = \"LOAD\", ordinal = 0), index = 1, argsOnly = true)"), source)
        assertTrue(source.contains("private long modporter\$coremod(long value)"), source)
        assertTrue(source.contains("return twilightforest.ASMHooks.seed(value);"), source)
        assertEquals("LegacyCoremodSeedMixin", Neo2612Coremods.mixinName(hook))
        assertEquals(mapOf(1 to "J", 3 to "Z", 4 to "Z", 5 to "Ljava/util/Optional;"), Neo2612Coremods.argumentSlots("(JZZLjava/util/Optional;)V", false))
    }

    @Test fun `other deltas fail closed`() {
        fun reason(target: JsonObject) = Neo2612Coremods.recognize("seed", target) { it == "twilightforest/ASMHooks" }.exceptionOrNull()?.message.orEmpty()
        // The slot is read again later: the stored hook result would be observable.
        assertTrue("uses slot 1 again" in reason(seedTarget(emptyList(), extraBefore = listOf("ALOAD 0", "LLOAD 1", "PUTFIELD net/minecraft/world/level/levelgen/WorldOptions.copy:J"))))
        // A loop back to before the load would run the store again.
        assertTrue("uses slot 1 again" in reason(seedTarget(emptyList(), extraBefore = listOf("GOTO L1"))))
        assertTrue("exception handlers" in reason(seedTarget(emptyList(), tryCatch = 1)))
        // Not directly after a load.
        val before = seedTarget(emptyList()).getValue("before").jsonArray.map { it.jsonPrimitive.content }
        assertTrue("does not directly follow a local variable load" in reason(seedTarget(before.subList(0, 9) + "INVOKESTATIC twilightforest/ASMHooks.seed(J)J" + before.drop(9))))
        // A hook outside the project, or not a value mapping.
        assertTrue("not a project source class" in reason(seedTarget(before.subList(0, 8) + "INVOKESTATIC other/Hooks.seed(J)J" + before.drop(8))))
        assertTrue("same type" in reason(seedTarget(before.subList(0, 8) + "INVOKESTATIC twilightforest/ASMHooks.seed(J)I" + before.drop(8))))
        // A removal is never a recognized shape.
        assertTrue("exactly one instruction" in reason(seedTarget(before.filter { it != "ILOAD 3" })))
    }
}
