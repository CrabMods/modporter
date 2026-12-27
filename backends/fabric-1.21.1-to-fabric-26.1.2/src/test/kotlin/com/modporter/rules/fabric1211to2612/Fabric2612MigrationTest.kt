package com.modporter.rules.fabric1211to2612

import com.modporter.core.pipeline.Pipeline
import com.modporter.core.pipeline.PublicationStatus
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric2612MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `same named GUI local 3D parameter and field bind to separate declarations and overloads`() {
        val root = tempDir.resolve("pose-bindings")
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Hud.java" to """
            package demo;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.gui.GuiGraphics;
            class Hud {
                PoseStack m;
                void draw(GuiGraphics gui) {
                    PoseStack m = gui.pose();
                    PoseStack alias = m;
                    m.pushPose();
                    drawPart(alias, 1);
                    this.m.pushPose();
                }
                void render3D(PoseStack m) {
                    m.pushPose();
                    m.translate(1.0, 2.0, 3.0);
                    drawPart(m, "world");
                    m.popPose();
                }
                private void drawPart(PoseStack p, int mode) { p.translate(5, 6, 0); }
                private void drawPart(PoseStack p, String mode) { p.translate(7, 8, 9); }
            }
        """.trimIndent()))
        val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val out = root.resolve("src/main/java/demo/Hud.java").readText()
        assertTrue("Matrix3x2fStack alias = m;" in out && "m.pushMatrix();" in out, out)
        assertTrue("this.m.pushPose();" in out && "void render3D(PoseStack m)" in out, out)
        assertTrue("m.pushPose();" in out.substringAfter("void render3D") && "m.popPose();" in out, out)
        assertTrue("m.translate(1.0, 2.0, 3.0);" in out, out)
        assertTrue("drawPart(Matrix3x2fStack p, int mode)" in out && "p.translate(5, 6);" in out, out)
        assertTrue("drawPart(PoseStack p, String mode)" in out && "p.translate(7, 8, 9);" in out, out)
    }

    @Test
    fun `GUI helper rejects external mixed qualified and method reference callers atomically`() {
        val callers = listOf("", "other.paint(m);", "java.util.function.Consumer<PoseStack> f = this::paint;", "paint(m);")
        for ((i, caller) in callers.withIndex()) {
            val root = tempDir.resolve("open-helper-$i")
            val visibility = if (i == 0) "" else "private"
            val sources = mutableMapOf("demo/Hud.java" to """
                package demo;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.gui.GuiGraphics;
                class Hud {
                    void draw(GuiGraphics gui) { paint(gui.pose()); }
                    $visibility void paint(PoseStack m) { m.pushPose(); }
                    void world(Hud other, PoseStack m) { $caller }
                }
            """.trimIndent())
            if (i == 0) sources["demo/World.java"] = """
                package demo;
                import com.mojang.blaze3d.vertex.PoseStack;
                class World { void render(Hud hud, PoseStack m) { hud.paint(m); } }
            """.trimIndent()
            writeProject(root, "mappings loom.officialMojangMappings()", sources)
            val before = projectContents(root)
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
            assertTrue(result.refusals.any { "all callers" in it.reason }, caller)
            assertEquals(before, projectContents(root), caller)
        }
    }

    @Test
    fun `timer expression lambda requires a proven void Runnable target`() {
        for ((i, target) in listOf("Runnable", "IntSupplier", "Runnable", "java.lang.Runnable").withIndex()) {
            val root = tempDir.resolve("timer-lambda-$i")
            val shadow = if (i == 2) "interface Runnable { int run(); }" else ""
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/TimerTest.java" to """
                package demo;
                import java.util.function.IntSupplier;
                import net.minecraft.client.DeltaTracker;
                class TimerTest {
                    $shadow
                    void run(DeltaTracker.Timer timer, long now) {
                        $target f = () -> timer.advanceTime(now, false);
                        IntSupplier game = () -> timer.advanceTime(now, true);
                    }
                }
            """.trimIndent()))
            val before = projectContents(root)
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
            if (i == 0 || i == 3) {
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                val out = root.resolve("src/main/java/demo/TimerTest.java").readText()
                assertTrue("() -> timer.advanceRealTime(now)" in out && "() -> timer.advanceGameTime(now)" in out, out)
            } else {
                assertTrue(result.refusals.any { it.ruleId == "fabric.h2.delta-tracker-timer" }, target)
                assertEquals(before, projectContents(root))
            }
        }
    }

    @Test
    fun `parenthesized input assignments and compound writes reject all edits while reads migrate`() {
        val statements = listOf("(p.input.jumping) = true;", "((p.input.jumping)) ^= true;", "(p.input.left) &= false;", "")
        for ((i, statement) in statements.withIndex()) {
            val root = tempDir.resolve("input-write-$i")
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Keys.java" to """
                package demo;
                import net.minecraft.client.player.LocalPlayer;
                class Keys {
                    void read(LocalPlayer p) {
                        boolean before = (p.input.jumping);
                        $statement
                    }
                }
            """.trimIndent()))
            val before = projectContents(root)
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
            if (statement.isEmpty()) {
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                assertTrue("(p.input.keyPresses.jump())" in root.resolve("src/main/java/demo/Keys.java").readText())
            } else {
                assertTrue(result.refusals.any { it.ruleId == "fabric.h2.client-chat-and-camera-api" && "immutable" in it.reason }, statement)
                assertEquals(before, projectContents(root), statement)
            }
        }
    }

    private fun projectContents(root: Path): Map<String, String> =
        Files.walk(root).use { paths ->
            paths.filter { Files.isRegularFile(it) }.toList().associate {
                root.relativize(it).toString() to java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(it))
            }
        }

    @Test
    fun `shaded input supplies every publication and retains task dependencies`() {
        val root = tempDir.resolve("shaded")
        writeProject(root, "mappings loom.officialMojangMappings()", emptyMap())
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + """
            unifiedPublishing { mainPublication(remapJar) }
            remapJar {
                dependsOn(shadowJar)
                dependsOn(prepareMetadata)
                mustRunAfter(verifyMetadata)
                inputFile.set(shadowJar.archiveFile)
            }
            publishing { artifact(remapJar) }
            publish.dependsOn("remapJar")
            def output = remapJar.archiveFile
        """.trimIndent())
        val result = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val out = build.readText()
        assertTrue("shadowJar {\n    dependsOn(prepareMetadata)\n    mustRunAfter(verifyMetadata)" in out, out)
        assertTrue("artifact(shadowJar)" in out && "publish.dependsOn(\"shadowJar\")" in out, out)
        assertTrue("def output = shadowJar.archiveFile" in out && "remapJar" !in out, out)
        // Only the shaded archive contains the dependency's class file.
        val entry = "kotlin/Unit.class"
        for (task in listOf("jar", "shadowJar")) {
            java.util.jar.JarOutputStream(Files.newOutputStream(root.resolve("$task.jar"))).use { jar ->
                if (task == "shadowJar") {
                    jar.putNextEntry(java.util.jar.JarEntry(entry))
                    checkNotNull(Unit::class.java.getResourceAsStream("/$entry")).use { it.copyTo(jar) }
                    jar.closeEntry()
                }
            }
        }
        val task = Regex("""mainPublication\((\w+)\)""").findAll(out).single().groupValues[1]
        java.util.jar.JarFile(root.resolve("$task.jar").toFile()).use { jar ->
            assertTrue(jar.getJarEntry(entry) != null, out)
        }
    }

    @Test
    fun `unknown conditional and conflicting remap producers refuse before any edits`() {
        val selections = listOf(
            "remapJar {\n    inputFile = chooseArtifact()\n}",
            "remapJar {\n    inputFile = file(shadowJar.archivePath)\n    inputFile.set(jar.archiveFile)\n}",
            "remapJar {\n    dependsOn(shadowJar)\n    inputFile = file(other.archivePath)\n}",
            "if (shade) {\n    remapJar {\n        inputFile.set(shadowJar.archiveFile)\n    }\n}",
            "tasks.named('remapJar') { inputFile.set(custom.archiveFile) }",
            "remapJar.inputFile.set(dynamicInput)",
        )
        for ((idx, selection) in selections.withIndex()) {
            val root = tempDir.resolve("unproven-$idx")
            writeProject(root, "mappings loom.officialMojangMappings()", emptyMap())
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + selection + "\nunifiedPublishing { mainPublication remapJar }\n")
            val before = projectContents(root)
            val result = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(root)
            assertTrue(result.refusals.any { it.ruleId == "fabric.h2.unobf-configs" && "input artifact" in it.reason }, selection)
            assertTrue(result.changes.isEmpty(), selection)
            assertEquals(before, projectContents(root), selection)
        }
    }

    @Test
    fun `jukebox evaluates same name helper once before stack or refuses conditional evaluation`() {
        for (conditional in listOf(false, true)) {
            val root = tempDir.resolve("jukebox-$conditional")
            val call = "JukeboxSong.fromStack(registryAccess(), nextStack())"
            val body = if (conditional) "flag ? $call : null" else call
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Music.java" to """
                package demo;
                import net.minecraft.core.RegistryAccess;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.JukeboxSong;
                class Music {
                    int calls;
                    RegistryAccess registryAccess() { calls++; return null; }
                    ItemStack nextStack() { calls *= 2; return null; }
                    Object play(boolean flag) { return $body; }
                    Object stable(RegistryAccess access, ItemStack stack) { return JukeboxSong.fromStack(access, stack); }
                }
            """.trimIndent()))
            val before = projectContents(root)
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
            if (conditional) {
                assertTrue(result.refusals.any { "EVALUATION_ORDER_UNSAFE" in it.reason })
                assertEquals(before, projectContents(root))
            } else {
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                val out = root.resolve("src/main/java/demo/Music.java").readText()
                assertEquals(1, Regex("""registryAccess\(\);""").findAll(out).count(), out)
                assertTrue(Regex("""registryAccess\(\);\s+return JukeboxSong\.fromStack\(nextStack\(\)\);""").containsMatchIn(out), out)
                assertTrue("return JukeboxSong.fromStack(stack);" in out, out)
            }
        }
    }

    @Test
    fun `villager trade invokers require server level without touching unrelated invokers`() {
        val cases = listOf(
            """@Invoker("updateTrades") void refresh();""",
            """@Invoker(value = "updateTrades") void refresh();""",
            """@Invoker void invokeUpdateTrades();""",
            """@Invoker void callUpdateTrades();""",
            """@Invoker("updateTrades") void refresh(ServerLevel level);""",
            """@Invoker("restock") void invokeUpdateTrades();""",
        )
        for ((i, method) in cases.withIndex()) {
            val root = tempDir.resolve("trade-invoker-$i")
            val rel = "demo/Trades.java"
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf(rel to """
                package demo;
                import net.minecraft.world.entity.npc.Villager;
                import net.minecraft.server.level.ServerLevel;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.Invoker;
                @Mixin(Villager.class)
                interface Trades { $method }
                @Mixin(Other.class)
                interface Foreign { @Invoker("updateTrades") void refresh(); }
                class Other {}
            """.trimIndent()))
            val file = root.resolve("src/main/java/$rel")
            val before = file.readText()
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
            if (i < 4) {
                assertTrue("updateTrades" in result.refusals.single().reason)
                assertEquals(before, file.readText())
            } else {
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            }
        }
    }

    @Test
    fun `villager constructor consumes holders while foreign constructors and nested values stay unwrapped`() {
        val root = tempDir.resolve("villager-copy")
        val rel = "demo/Copy.java"
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf(rel to """
            package demo;
            import net.minecraft.world.entity.npc.VillagerData;
            class Copy {
                Object copy(VillagerData left, VillagerData right, Custom other) {
                    new Custom(left.getType(), right.getProfession(), 1);
                    other.getType();
                    other.getProfession();
                    return new VillagerData((left.getType()), right.getProfession(), right.getLevel());
                }
            }
            class Custom {}
        """.trimIndent()))
        val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val out = root.resolve("src/main/java/$rel").readText()
        assertTrue("VillagerData((left.type()), right.profession(), right.level())" in out, out)
        assertTrue("Custom(left.type().value(), right.profession().value(), 1)" in out, out)
        assertTrue("other.getType()" in out && "other.getProfession()" in out, out)
    }

    @Test
    fun `removed inventory scroll and game rule factory selectors reject atomically only on their owners`() {
        val factory = "Lnet/minecraft/world/level/GameRules\$BooleanValue;create(Z)Lnet/minecraft/world/level/GameRules\$Type;"
        val sources = listOf(
            Triple("Inventory", "swapPaint", """@Inject(method = "swapPaint(D)V", at = @At("HEAD"))"""),
            Triple("GameRules", "BooleanValue.create",
                """@ModifyArg(method = "<clinit>", at = @At(value = "INVOKE", target = "$factory"))"""),
        )
        for ((target, reason, injector) in sources) {
            for (owner in listOf(target, "Local")) {
                val root = tempDir.resolve("selector-$target-$owner")
                val rel = "demo/Hook.java"
                writeProject(root, "mappings loom.officialMojangMappings()", mapOf(rel to """
                    package demo;
                    import net.minecraft.world.entity.player.Inventory;
                    import net.minecraft.world.level.GameRules;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.ModifyArg;
                    @Mixin($owner.class)
                    class Hook {
                        $injector
                        private void hook() {}
                    }
                    class Local {}
                """.trimIndent()))
                val file = root.resolve("src/main/java/$rel")
                val before = file.readText()
                val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
                if (owner == target) {
                    assertTrue(result.refusals.any { it.ruleId == "fabric.h2.removed-mc-mixin-targets" && reason in it.reason },
                        result.refusals.toString())
                    assertEquals(before, file.readText())
                } else {
                    assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                }
            }
        }
    }

    @Test
    fun `item test redirect widens only an unused argument at a verified invocation`() {
        val old = "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z"
        val new = "Lnet/minecraft/world/item/ItemStack;is(Ljava/lang/Object;)Z"
        val original = """
            package demo;
            import net.minecraft.world.entity.animal.armadillo.Armadillo;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Item;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            @Mixin(Armadillo.class)
            class Interaction {
                @Redirect(method = "mobInteract", at = @At(value = "INVOKE", target = "$old"))
                private boolean test(ItemStack stack, Item expected) { return stack.isEmpty(); }
            }
        """.trimIndent()
        val cases = listOf(
            original,
            original.replace("Armadillo.class", "Item.class"),
            original.replace("stack.isEmpty()", "stack.is(expected)"),
            original.replace("Armadillo.class", "{Armadillo.class, Item.class}"),
            original.replace("mobInteract", "otherMethod"),
            original.replace("target =", "ordinal = 1, target ="),
            original.replace("Item expected", "String expected"),
        )
        for ((i, text) in cases.withIndex()) {
            val root = tempDir.resolve("redirect-$i")
            val rel = "demo/Interaction.java"
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf(rel to text))
            val path = root.resolve("src/main/java/$rel")
            val before = path.readText()
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
            val out = path.readText()
            when (i) {
                0 -> {
                    assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                    assertTrue(new in out && "java.lang.Object expected" in out && old !in out, out)
                }
                1 -> {
                    assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                    assertTrue(old in out && "Item expected" in out && new !in out, out)
                }
                else -> {
                    assertTrue(result.refusals.any { it.ruleId == "fabric.h2.item-stack-is-redirect" }, out)
                    assertEquals(before, out)
                }
            }
        }
    }

    @Test
    fun `direct position iteration retains the element type without leaking across a map or shadow`() {
        for ((owner, factory) in listOf(
            "net.minecraft.util.math.BlockPos" to "iterateOutwards",
            "net.minecraft.core.BlockPos" to "withinManhattan",
        )) {
            val cu = com.github.javaparser.JavaParser().parse("""
                import $owner;
                class Walk {
                    void run(BlockPos center) {
                        BlockPos.$factory(center, 2, 3, 4).forEach((pos -> use(pos)));
                        BlockPos.$factory(center, 2, 3, 4).map(fn).forEach(mapped -> use(mapped));
                        BlockPos.$factory(center, 2).forEach(shortCall -> use(shortCall));
                        Other.$factory(center, 2, 3, 4).forEach(other -> use(other));
                    }
                    void shadow(Other BlockPos) {
                        BlockPos.$factory(center, 2, 3, 4).forEach(shadowed -> use(shadowed));
                    }
                }
                class Other {}
            """.trimIndent()).result.get()
            val resolver = Fabric2612AstResolver(
                cu, mapOf("Other" to cu.getType(1)), emptyMap(), emptyMap(), emptyMap(), false, setOf(owner),
            )
            val types = cu.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)
                .filter { it.nameAsString == "use" }.map { resolver.resolveExprType(it.getArgument(0)) }
            assertEquals(listOf(owner, null, null, null, null), types)
        }
    }

    @Test
    fun `biome modifications bind the last callback argument only on the Fabric factory`() {
        val root = tempDir.resolve("spawn-settings")
        val rel = "demo/Spawn.java"
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf(rel to """
            package demo;
            import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
            import net.fabricmc.fabric.api.biome.v1.BiomeModificationContext;
            class Spawn {
                void run(BiomeModificationContext direct, Custom custom) {
                    direct.getSpawnSettings();
                    BiomeModifications.create(id).add(phase, filter,
                        (ctx -> ctx.getSpawnSettings().removeSpawnsOfEntityType(type)));
                    BiomeModifications.create(id).add(phase, filter, (selection, edit) -> {
                        selection.getSpawnSettings();
                        edit.getSpawnSettings();
                    });
                    Custom.create(id).add(phase, filter, other -> other.getSpawnSettings());
                    custom.getSpawnSettings();
                    direct.getSpawnSettings(42);
                }
            }
            class Custom {}
        """.trimIndent()))
        val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val out = root.resolve("src/main/java/$rel").readText()
        for (name in listOf("direct", "ctx", "edit")) assertTrue(out.contains("$name.getMobSpawnSettings()"), out)
        for (name in listOf("selection", "other", "custom")) assertTrue(out.contains("$name.getSpawnSettings()"), out)
        assertTrue(out.contains("direct.getSpawnSettings(42)"), out)
    }

    @Test
    fun `moves wildcard key binding dependency and atomically rejects bounds and collisions`() {
        val old = "fabric-key-binding-api-v1"
        val target = "fabric-key-mapping-api-v1"
        val dependencies = listOf(""""$old":"*"""", """"$old":">=1"""", """"$old":"*","$target":"*"""")
        for ((i, dep) in dependencies.withIndex()) {
            val root = tempDir.resolve("key-module-$i")
            writeProject(root, "mappings loom.officialMojangMappings()", emptyMap())
            val meta = root.resolve("src/main/resources/fabric.mod.json")
            val original = """{"schemaVersion":1,"id":"demo","version":"1","depends":{$dep},"description":"$old"}"""
            meta.writeText(original)
            val props = root.resolve("gradle.properties")
            val before = props.readText()
            val result = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(root)
            if (i == 0) {
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                val out = meta.readText().replace(": ", ":")
                assertTrue(out.contains(""""$target":"*""""), out)
                assertFalse(out.contains(""""$old":"""), out)
                assertTrue(out.contains(""""description":"$old""""), out)
            } else {
                assertTrue(result.refusals.any { it.ruleId == "fabric.h2.fabric-mod-json" && old in it.reason })
                assertEquals(original, meta.readText())
                assertEquals(before, props.readText())
            }
        }
    }

    @Test
    fun `connection event player retains both server message arguments without rewriting custom handlers`() {
        val root = tempDir.resolve("server-join")
        val rel = "demo/Events.java"
        writeProject(root, "mappings \"net.fabricmc:yarn:1.21.1+build.3:v2\"", mapOf(rel to """
            package demo;
            import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
            import net.minecraft.text.Text;
            class Events {
                void register(Custom other, Text message, boolean overlay) {
                    ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
                        handler.player.sendMessage(message, overlay);
                        other.player.sendMessage(message, overlay);
                        other.player.displayClientMessage(message, false);
                    });
                }
            }
            class Custom {
                Custom player;
                void sendMessage(Text message, boolean overlay) {}
                void displayClientMessage(Text message, boolean overlay) {}
            }
        """.trimIndent()))
        val ctx = Fabric2612SdkContext(null)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(root).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(root).errorCount)
        val out = root.resolve("src/main/java/$rel").readText()
        assertTrue(out.contains("handler.player.sendSystemMessage(message, overlay)"), out)
        assertTrue(out.contains("other.player.sendMessage(message, overlay)"), out)
        assertTrue(out.contains("other.player.displayClientMessage(message, false)"), out)
    }

    @Test
    fun `pins literal Minecraft minor ranges containing the source patch and preserves unrelated ranges`() {
        for ((i, range) in listOf(
            ">=1.21 <1.22", ">=1.21.1 <1.22.0", ">=1.21 <1.21.2", ">=1.21.1 <1.21.2",
            ">=1.21 <=1.21.1", ">=1.21.0 <1.21.10", ">=1.21.1 <=1.21.11",
            ">=1.21 <=1.21.0", ">=1.21.2 <1.22", ">=1.21 <1.23", ">=1.21 <1.21.1", ">=1.21.2 <1.21.2",
        ).withIndex()) {
            val root = tempDir.resolve("minor-$i")
            writeProject(root, "mappings loom.officialMojangMappings()", emptyMap())
            val meta = root.resolve("src/main/resources/fabric.mod.json")
            meta.writeText("""{"schemaVersion":1,"id":"demo","version":"1","depends":{"minecraft":"$range","custom":"$range"}}""")
            val result = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(root)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            val out = meta.readText().replace(": ", ":")
            val expected = if (i < 7) "26.1.2" else range
            assertTrue(out.contains(""""minecraft":"$expected""""), out)
            assertTrue(out.contains(""""custom":"$range""""), out)
        }
    }

    @Test
    fun `maps only zero argument biome temperature on proven Yarn registry values`() {
        val root = tempDir.resolve("biome")
        writeProject(root, "mappings \"net.fabricmc:yarn:1.21.1+build.3:v2\"", mapOf("demo/Climate.java" to """
            package demo;
            import net.minecraft.client.MinecraftClient;
            import net.minecraft.util.math.BlockPos;
            class Climate {
                void sample(MinecraftClient client, BlockPos pos, Custom custom) {
                    var world = client.world;
                    float base = world.getBiome(pos).value().getTemperature();
                    float unrelated = custom.getBiome(pos).value().getTemperature();
                    float overload = world.getBiome(pos).value().getTemperature(pos);
                }
            }
            interface Custom {
                Custom getBiome(BlockPos pos);
                Custom value();
                float getTemperature();
            }
        """.trimIndent()))
        val result = Fabric2612YarnToOfficialPass(Fabric2612SdkContext(null)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val out = root.resolve("src/main/java/demo/Climate.java").readText()
        assertTrue(out.contains("world.getBiome(pos).value().getBaseTemperature()"), out)
        assertTrue(out.contains("custom.getBiome(pos).value().getTemperature()"), out)
        assertTrue(out.contains("world.getBiome(pos).value().getTemperature(pos)"), out)
    }

    @Test
    fun `refuses removed loading screen selection and indexed sprite hooks atomically`() {
        val root = tempDir.resolve("obsolete-hooks")
        val rel = "demo/Hooks.java"
        val source = """
            package demo;
            import net.minecraft.client.gui.screens.ReceivingLevelScreen;
            import net.minecraft.client.gui.components.AbstractSelectionList;
            import net.minecraft.client.gui.Gui;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.ModifyArgs;
            @Mixin(ReceivingLevelScreen.class) class Loading {}
            @Mixin(AbstractSelectionList.class) class Selection {
                @Inject(method = "renderSelection", at = @At("HEAD")) void oldSelection() {}
            }
            @Mixin(Gui.class) class Sprites {
                @ModifyArgs(method = "renderArmor", at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V"))
                void change() {}
            }
        """.trimIndent()
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf(rel to source))
        val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
        val errors = result.refusals.filter { it.ruleId == "fabric.h2.removed-mc-mixin-targets" }
        assertEquals(3, errors.size, errors.toString())
        for (term in listOf("ReceivingLevelScreen", "renderSelection", "RenderPipeline")) {
            assertTrue(errors.any { term in it.reason }, errors.toString())
        }
        assertEquals(source, root.resolve("src/main/java/$rel").readText())
    }

    @Test
    fun `leaves other selection owners and current sprite descriptors alone`() {
        val root = tempDir.resolve("valid-hooks")
        val source = """
            package demo;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.ModifyArgs;
            class ReceivingLevelScreen {}
            @Mixin(ReceivingLevelScreen.class) class Hooks {
                @Inject(method = "renderSelection", at = @At("HEAD")) void custom() {}
                @ModifyArgs(method = "draw", at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIII)V"))
                void current() {}
            }
        """.trimIndent()
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Hooks.java" to source))
        val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(source, root.resolve("src/main/java/demo/Hooks.java").readText())
    }

    @Test
    fun `implicit callback parameters shadow inherited and mixin fields even inside nested callbacks`() {
        for (shadow in listOf(false, true)) {
            val root = tempDir.resolve("callback-$shadow")
            val rel = "demo/Hook.java"
            writeProject(root, "mappings \"net.fabricmc:yarn:1.21.1+build.3:v2\"", mapOf(rel to """
                package demo;
                import net.minecraft.client.MinecraftClient;
                import net.minecraft.client.gui.screen.Screen;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.Shadow;
                import java.util.function.Consumer;
                import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
                @Mixin(Screen.class)
                abstract class Hook {
                    ${if (shadow) "@Shadow protected MinecraftClient client;" else ""}
                    void accept(Object value) {}
                    void test() {
                        Consumer<Object> outer = client -> {
                            Runnable inner = () -> accept(client);
                            accept(this.client);
                        };
                        ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
                            Runnable nested = () -> accept(client.inGameHud);
                        });
                        accept(client);
                    }
                }
            """.trimIndent()))
            val result = Fabric2612YarnToOfficialPass(Fabric2612SdkContext(null)).apply(root)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            val out = root.resolve("src/main/java/$rel").readText()
            assertTrue(out.contains("() -> accept(client)"), out)
            assertTrue(out.contains("() -> accept(client.gui)"), out)
            assertTrue(out.contains("accept(this.minecraft)"), out)
            assertTrue(out.contains("accept(minecraft)"), out)
        }
    }

    @Test
    fun `blank pose local binds only to one direct GUI assignment and preserves 3D locals`() {
        for (mixed in listOf(false, true)) {
            val root = tempDir.resolve("blank-matrix-$mixed")
            val extra = if (mixed) "matrix = world;" else ""
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Draw.java" to """
                package demo;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.gui.GuiGraphics;
                class Draw {
                    void draw(GuiGraphics gui, PoseStack world) {
                        PoseStack matrix;
                        matrix = gui.pose();
                        $extra
                        matrix.pushPose();
                        matrix.translate(1, 2, 3);
                        world.pushPose();
                    }
                    void other(PoseStack world) { PoseStack matrix; matrix = world; matrix.pushPose(); }
                }
            """.trimIndent()))
            val before = projectContents(root)
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext()).apply(root)
            if (mixed) {
                assertTrue(result.refusals.any { "single GUI matrix assignment" in it.reason })
                assertEquals(before, projectContents(root))
            } else {
                assertEquals(0, result.errorCount)
                val out = root.resolve("src/main/java/demo/Draw.java").readText()
                assertTrue("Matrix3x2fStack matrix;" in out && "matrix.translate(1, 2);" in out, out)
                assertTrue("matrix.pushMatrix();" in out && "world.pushPose();" in out && "matrix.pushPose();" in out, out)
            }
        }
    }

    @Test
    fun `normalized sprite codec and pixel names migrate only on verified owners`() {
        for (unknown in listOf(false, true)) {
            val root = tempDir.resolve("sprite-accessor-$unknown")
            val returned = if (unknown) "choose()" else "TYPE"
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Atlas.java" to """
                package demo;
                import net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry;
                import net.minecraft.client.renderer.texture.atlas.SpriteSource;
                import net.minecraft.client.renderer.texture.atlas.SpriteSourceType;
                import com.mojang.blaze3d.platform.NativeImage;
                import com.mojang.serialization.MapCodec;
                class Atlas {
                    static class Source implements SpriteSource {
                        static final SpriteSourceType TYPE = new SpriteSourceType(MapCodec.unit(new Source()));
                        public SpriteSourceType type() { return $returned; }
                        void recolor(NativeImage image) { image.applyToAllPixels(color -> color ^ 255); }
                    }
                    static class Other {
                        int type() { return 9; }
                        void applyToAllPixels(int value) {}
                        void local() { this.applyToAllPixels(7); }
                    }
                }
            """.trimIndent()))
            val before = projectContents(root)
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext()).apply(root)
            if (unknown) {
                assertTrue(result.refusals.any { "sprite type accessor" in it.reason }, result.toString())
                assertEquals(before, projectContents(root))
            } else {
                assertEquals(0, result.errorCount, result.toString())
                val out = root.resolve("src/main/java/demo/Atlas.java").readText()
                assertTrue("MapCodec<? extends SpriteSource> codec()" in out && "return CODEC;" in out, out)
                assertTrue("img.setPixelABGR(px, py, color ^ 255);" in out, out)
                assertTrue("this.applyToAllPixels(7);" in out && "int type()" in out, out)
            }
        }
    }

    @Test
    fun `official texture binding is removed only for proven GUI rendering`() {
        for (custom in listOf(false, true)) {
            val root = tempDir.resolve("binding-$custom")
            val buffer = if (custom) "com.mojang.blaze3d.vertex.BufferBuilder buffer;" else ""
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Painter.java" to """
                package demo;
                import net.minecraft.client.gui.GuiGraphics;
                import net.minecraft.client.Minecraft;
                import net.minecraft.resources.ResourceLocation;
                class Painter {
                    $buffer
                    void draw(GuiGraphics gui, Minecraft mc, ResourceLocation id) {
                        mc.getTextureManager().bindForSetup(id);
                        this.bindForSetup(id);
                    }
                    void bindForSetup(ResourceLocation id) {}
                }
            """.trimIndent()))
            val before = projectContents(root)
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext()).apply(root)
            if (custom) {
                assertTrue(result.refusals.any { "texture binding" in it.reason }, result.toString())
                assertEquals(before, projectContents(root))
            } else {
                assertEquals(0, result.errorCount, result.toString())
                val out = root.resolve("src/main/java/demo/Painter.java").readText()
                assertTrue("getTextureManager().bindForSetup" !in out && "this.bindForSetup(id);" in out, out)
            }
        }
    }

    private fun context(): MigrationContext {
        val route = requireNotNull(com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-fabric-26.1.2"))
        return MigrationContext(route, com.modporter.platforms.PlatformProfiles.get(route.source),
            com.modporter.platforms.PlatformProfiles.get(route.target), allowExperimental = true)
    }

    private fun emptySdkPair(): com.modporter.registry.SdkPair {
        val lockDir = tempDir.resolve("commented-dep-lock").also { Files.createDirectories(it) }
        fun writeNonEmptyJar(path: Path, entryName: String, content: String): Path {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry(entryName))
                jos.write(content.toByteArray())
                jos.closeEntry()
            }
            return path
        }
        val srcJar = writeNonEmptyJar(lockDir.resolve("source.jar"), "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nRole: source\n")
        val tgtJar = writeNonEmptyJar(lockDir.resolve("target.jar"), "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nRole: target\n")
        fun sha256Hex(p: Path): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(Files.readAllBytes(p)))
        }
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.21.1-to-fabric-26.1.2",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent()
        )
        return requireNotNull(com.modporter.registry.SdkPair.resolve(lockFile, context()))
    }

    private fun stagedFixture(): Path {
        val root = tempDir.resolve("staged")
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf("demo/Hud.java" to """
            package demo;
            import net.minecraft.client.gui.GuiGraphics;
            class Hud {
                void draw(GuiGraphics gui) { gui.setShaderColor(1.0F, 1.0F, 1.0F, 0.25F); }
            }
        """.trimIndent()))
        root.resolve("gradlew").writeText("#!/bin/sh\n")
        if ("posix" in root.fileSystem.supportedFileAttributeViews()) {
            Files.setPosixFilePermissions(root.resolve("gradlew"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
        }
        return root
    }

    @Test
    fun `ambiguous first pass vetoes launcher and generated Java then same-root retry commits once`() {
        val root = stagedFixture()
        val build = root.resolve("build.gradle")
        val original = build.readText()
        build.writeText(original + "\nmappings 'net.fabricmc:yarn:1.21.1+build.3:v2'\n")
        val before = projectContents(root)
        val launcher = root.resolve("gradlew")
        val executable = Files.isExecutable(launcher)
        val pipeline = Pipeline(Fabric2612RulePackProvider().create(context(), PipelineOptions()))
        val rejected = pipeline.run(root)
        assertTrue(rejected.passResults.first().refusals.any { "Ambiguous mapping mode" in it.reason })
        assertTrue(rejected.passResults.all { it.publication == PublicationStatus.DISCARDED })
        assertEquals(0, rejected.committedChanges)
        assertEquals(before, projectContents(root))
        assertEquals(executable, Files.isExecutable(launcher))
        build.writeText(original)
        val ok = pipeline.run(root)
        assertEquals(0, ok.totalErrors, ok.passResults.flatMap { it.refusals }.toString())
        assertEquals(PublicationStatus.COMMITTED, ok.publication)
        assertEquals(ok.plannedChanges, ok.committedChanges)
        assertTrue(ok.passResults.flatMap { it.changes }.any { it.file.endsWith("GuiTintState.java") && Files.exists(it.file) })
        if ("posix" in root.fileSystem.supportedFileAttributeViews()) assertTrue(Files.isExecutable(launcher))
        assertEquals(PublicationStatus.DISCARDED, rejected.publication)
    }

    @Test
    fun `missing SDK property keeps planned imports and generated Java visible through validation`() {
        val root = stagedFixture()
        val build = root.resolve("build.gradle")
        build.writeText(build.readText().replace("dependencies {", "dependencies {\n    modImplementation project.modmenu_version"))
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText() + "modmenu_version=11.0.3\n")
        val before = projectContents(root)
        val options = PipelineOptions(sdkPair = emptySdkPair())
        val pipeline = Pipeline(Fabric2612RulePackProvider().create(context(), options))
        val result = pipeline.run(root)
        val refusals = result.passResults.flatMap { it.refusals }
        assertTrue(refusals.any { it.file == props && it.line == 5 && "modmenu_version" in it.reason }, refusals.toString())
        assertTrue(refusals.all { it.ruleId == "fabric.h2.gradle-properties" }, refusals.toString())
        assertTrue(result.passResults.last().notes.any { "across 2 Java files" in it.text })
        assertTrue(result.passResults[2].changes.any { it.file.endsWith("GuiTintState.java") })
        assertTrue(result.plannedChanges > 0)
        assertEquals(0, result.committedChanges)
        assertEquals(before, projectContents(root))
        val preview = com.modporter.routes.MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(refusals, preview.passResults.flatMap { it.refusals })
        assertEquals(result.plannedChanges, preview.plannedChanges)
        assertEquals(PublicationStatus.PREVIEW, preview.publication)
        assertEquals(0, preview.committedChanges)
        assertEquals(before, projectContents(root))
    }

    @Test
    fun `blocked generated parent vetoes the whole plan before flushing and permits retry`() {
        val root = stagedFixture()
        val blocker = root.resolve("src/main/java/com/synth/demo/modporter_compat")
        Files.createDirectories(blocker.parent)
        blocker.writeText("owned input")
        val before = projectContents(root)
        val pipeline = Pipeline(Fabric2612RulePackProvider().create(context(), PipelineOptions()))
        val result = pipeline.run(root)
        assertEquals(PublicationStatus.DISCARDED, result.publication)
        assertTrue(result.passResults.last().errors.any { "blocked or linked parent" in it }, result.toString())
        assertEquals(before, projectContents(root))
        Files.delete(blocker)
        val retry = pipeline.run(root)
        assertEquals(PublicationStatus.COMMITTED, retry.publication)
        assertTrue(Files.isRegularFile(blocker.resolve("GuiTintState.java")))
    }

    @Test
    fun `generated Java is validated on veto and discarded with mixin state and launcher mode`() {
        val root = stagedFixture()
        val sdk = Fabric2612SdkContext(deferFlush = true)
        val before = projectContents(root)
        val launcher = root.resolve("gradlew")
        val executable = Files.isExecutable(launcher)
        sdk.recordGeneratedJava(root, Fabric2612SdkContext.GeneratedJava("demo/Extra.java",
            "package demo; import net.minecraft.client.gui.DrawContext; class Extra {}", "test", "test.generate"))
        sdk.addCommonMixin(root, "Injected")
        sdk.markRefusal(root)
        Fabric2612GradleAndResourcePass(sdk).apply(root)
        val result = Fabric2612ValidationPass(sdk).apply(root)
        assertTrue(result.refusals.any { it.file.endsWith("Extra.java") && "DrawContext" in it.reason })
        assertEquals(before, projectContents(root))
        assertEquals(executable, Files.isExecutable(launcher))
        assertTrue(sdk.generatedJava(root).isEmpty() && sdk.commonMixins(root).isEmpty())
        assertFalse(sdk.hasPriorRefusal(root))
        assertFalse(sdk.fileExists(root, root.resolve("src/main/java/demo/Extra.java")))
    }

    @Test
    fun `incomplete or switched provider invocations discard earlier results and cannot publish`() {
        val root = stagedFixture()
        val before = projectContents(root)
        val passes = Fabric2612RulePackProvider().create(context(), PipelineOptions())
        val incomplete = Pipeline(passes.take(3)).run(root)
        assertEquals(PublicationStatus.DISCARDED, incomplete.publication)
        assertEquals(1, incomplete.totalErrors)
        val first = passes.first().apply(root)
        kotlin.test.assertFailsWith<IllegalStateException> { passes[1].analyze(root) }
        assertEquals(PublicationStatus.DISCARDED, first.publication)
        passes.first().apply(root)
        kotlin.test.assertFailsWith<IllegalStateException> { passes[1].apply(tempDir) }
        passes.first().apply(root)
        kotlin.test.assertFailsWith<IllegalStateException> { passes.last().apply(root) }
        assertEquals(before, projectContents(root))
        assertEquals(PublicationStatus.COMMITTED, Pipeline(passes).run(root).publication)
    }

    @Test
    fun `read-only gradle properties aborts publication cleanly and same-dir retry succeeds`() {
        val root = stagedFixture()
        val props = root.resolve("gradle.properties")
        val before = projectContents(root)
        val posix = "posix" in root.fileSystem.supportedFileAttributeViews()
        if (posix) {
            Files.setPosixFilePermissions(props, java.nio.file.attribute.PosixFilePermissions.fromString("r--r--r--"))
        } else {
            assertTrue(props.toFile().setReadOnly())
        }
        val pipeline = Pipeline(Fabric2612RulePackProvider().create(context(), PipelineOptions()))
        try {
            val failed = pipeline.run(root)
            assertEquals(PublicationStatus.DISCARDED, failed.publication)
            assertEquals(0, failed.committedChanges)
            assertTrue(failed.passResults.last().errors.any { "gradle.properties" in it }, failed.passResults.last().errors.toString())
            assertEquals(before, projectContents(root))
            assertFalse(Files.exists(root.resolve("src/main/java/com/synth/demo/modporter_compat/GuiTintState.java")))
        } finally {
            if (posix) {
                Files.setPosixFilePermissions(props, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
            } else {
                props.toFile().setWritable(true)
            }
        }
        val retry = pipeline.run(root)
        assertEquals(0, retry.totalErrors, retry.passResults.flatMap { it.errors + it.refusals.map { r -> r.toString() } }.toString())
        assertEquals(PublicationStatus.COMMITTED, retry.publication)
        assertEquals(retry.plannedChanges, retry.committedChanges)
        assertTrue(Files.isRegularFile(root.resolve("src/main/java/com/synth/demo/modporter_compat/GuiTintState.java")))
    }

    @Test
    fun `concurrent external edit between planning and validation flush is never clobbered`() {
        val root = stagedFixture()
        val hud = root.resolve("src/main/java/demo/Hud.java")
        val sdk = Fabric2612SdkContext(deferFlush = true)
        val batch = com.modporter.core.pipeline.EditBatch()
        sdk.begin(root, batch)
        val p1 = Fabric2612YarnToOfficialPass(sdk).apply(root)
        val p2 = Fabric2612VanillaAndFabricApiPass(sdk).apply(root)
        val p3 = Fabric2612GradleAndResourcePass(sdk).apply(root)
        assertEquals(0, p1.errorCount + p2.errorCount + p3.errorCount)
        val externalContent = hud.readText() + "\n// concurrent external edit\n"
        hud.writeText(externalContent)
        val p4 = Fabric2612ValidationPass(sdk).apply(root)
        assertEquals(PublicationStatus.DISCARDED, batch.status)
        assertEquals(0, batch.status.committedChanges(p2.plannedChanges + p3.plannedChanges))
        assertTrue(p4.errors.any { "concurrent modification" in it.lowercase() }, p4.errors.toString())
        assertEquals(externalContent, hud.readText())
        assertFalse(Files.exists(root.resolve("src/main/java/com/synth/demo/modporter_compat/GuiTintState.java")))
        sdk.finish()
    }

    private fun writeProject(root: Path, mappings: String, javaFiles: Map<String, String>) {
        Files.createDirectories(root.resolve("src/main/resources"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.7.0-bin.zip\n" +
                "distributionSha256Sum=84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae\n"
        )
        root.resolve("gradle.properties").writeText(
            "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\nfabric_version=0.116.7+1.21.1\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom-remap' version '1.18.2'
            }
            java.sourceCompatibility = JavaVersion.VERSION_21
            java.targetCompatibility = JavaVersion.VERSION_21
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappings
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            loom {
                mixin {
                    useLegacyMixinAp.set(true)
                    defaultRefmapName.set("demo-refmap.json")
                }
            }
            tasks.withType(JavaCompile).configureEach {
                it.options.release = 21
            }
            """.trimIndent() + "\n"
        )
        root.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":["demo.mixins.json"],"depends":{"fabricloader":">=0.18.4"}}"""
        )
        root.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":true,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","mixins":["DemoMixin"],"client":[]}"""
        )
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    private fun rangeTemplateProject(name: String, key: String, value: String, expansion: String): Path {
        val root = tempDir.resolve(name)
        writeProject(root, "mappings loom.officialMojangMappings()", emptyMap())
        val build = root.resolve("build.gradle")
        build.writeText(build.readText() + """
            processResources {
                inputs.property "$key", project.$key
                filesMatching("fabric.mod.json") {
                    expand "version": project.version,
                           "$key": $expansion
                }
            }
        """.trimIndent() + "\n")
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText() + "$key=$value\n")
        val token = "\${$key}"
        root.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1","description":"$token","depends":{"minecraft":"$token"}}"""
        )
        return root
    }

    @Test
    fun `updates only the Minecraft dependency when a custom range is expanded from a Gradle property`() {
        for ((key, value) in listOf("supported_versions" to ">=1.21 <=1.21.1", "mc_release" to "1.21.*")) {
            val root = rangeTemplateProject(key, key, value, "project.$key")
            val manifest = root.resolve("src/main/resources/fabric.mod.json")
            val original = manifest.readText()
            val pass = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null))
            assertTrue(pass.analyze(root).refusals.isEmpty())
            assertEquals(original, manifest.readText())
            val result = pass.apply(root)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            val migrated = manifest.readText()
            assertTrue(migrated.contains("\"minecraft\": \"26.1.2\""), migrated)
            assertTrue(migrated.contains("\"description\": \"\${$key}\""), migrated)
            assertTrue(root.resolve("gradle.properties").readText().contains("$key=$value\n"))
        }
    }

    @Test
    fun `refuses ambiguous Minecraft range expansions without writing and preserves unrelated values`() {
        for ((name, value, expansion) in listOf(
            Triple("different-property", ">=1.21 <1.21.2", "project.other"),
            Triple("duplicate-property", "1.21.*\ncompat=1.21.1", "project.compat"),
            Triple("duplicate-whitespace", "1.21.*\ncompat 1.20", "project.compat"),
            Triple("duplicate-expansion", "1.21.x", "project.compat, \"compat\": project.other"),
        )) {
            val root = rangeTemplateProject(name, "compat", value, expansion)
            val files = listOf("build.gradle", "gradle.properties", "src/main/resources/fabric.mod.json").map(root::resolve)
            val original = files.map { it.readText() }
            val result = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(root)
            assertTrue(result.refusals.any { it.ruleId == "fabric.h2.fabric-mod-json" }, result.refusals.toString())
            assertEquals(original, files.map { it.readText() })
        }
        val root = rangeTemplateProject("unrelated-range", "versions", "1.20.*", "project.versions")
        val manifest = root.resolve("src/main/resources/fabric.mod.json")
        val before = manifest.readText()
        val result = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(before, manifest.readText())
    }

    @Test
    fun `migrates native Yarn 1_21_1 project to unobfuscated 26_1_2`() {
        val proj = tempDir.resolve("yarn-1211")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
            mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import me.shedaniel.autoconfig.AutoConfig;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.entity.player.HungerManager;
                    import net.minecraft.network.codec.PacketCodec;
                    import net.minecraft.network.codec.PacketCodecs;
                    import net.minecraft.network.packet.CustomPayload;
                    import net.minecraft.text.*;
                    import net.minecraft.util.Identifier;
                    public class DemoMod {
                        public static final Identifier ID = Identifier.of("demo", "ping");
                        public static final Identifier PARSED = Identifier.of("demo:pong");
                        public static final Identifier NESTED = Identifier.of(nestedName());
                        public static final CustomPayload.Id<DemoMod> PAYLOAD_ID = new CustomPayload.Id<>(ID);
                        public static final boolean MAC = MinecraftClient.IS_SYSTEM_MAC;
                        public static String nestedName() { return "demo:nested"; }
                        public String modId(EntrypointContainer<?> ep) { return ep.getProvider().getMetadata().getId(); }
                        public Object cfg() { return AutoConfig.getConfigScreen(Object.class, null); }
                        public void init() { PayloadTypeRegistry.playS2C(); }
                        public float exh(HungerManager hm) { return hm.getExhaustion(); }
                        public Text emptyText() { return null; }
                        public OrderedText order(CharacterVisitor v) { return null; }
                        public void draw(DrawContext ctx) { ctx.drawTexture(ID, 0, 0, 0, 0, 9, 9); }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoDebugMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.client.gui.hud.DebugHud;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    import java.util.List;
                    @Mixin(DebugHud.class)
                    public class DemoDebugMixin {
                        @Inject(at = @At("RETURN"), method = "getLeftText")
                        protected void onLeft(CallbackInfoReturnable<List<String>> info) {
                            info.getReturnValue();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoSpriteAccessor.java" to """
                    package com.synth.demo.mixin;
                    import com.mojang.blaze3d.platform.NativeImage;
                    import net.minecraft.client.texture.SpriteContents;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(SpriteContents.class)
                    public interface DemoSpriteAccessor {
                        @Accessor("image")
                        NativeImage getImage();
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/DemoTooltipMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.tooltip.TooltipType;
                    import net.minecraft.entity.player.PlayerEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    import java.util.List;
                    @Mixin(ItemStack.class)
                    public class DemoTooltipMixin {
                        @Inject(at = @At("TAIL"), method = "getTooltip(Lnet/minecraft/item/Item${'$'}TooltipContext;Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/item/tooltip/TooltipType;)Ljava/util/List;")
                        private void onTip(Item.TooltipContext c, PlayerEntity p, TooltipType t, CallbackInfoReturnable<List> info) {}
                    }
                """.trimIndent(),
            )
        )
        val ctx = Fabric2612SdkContext(null)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(proj).errorCount)

        val mod = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        assertTrue(mod.contains("Identifier.fromNamespaceAndPath(\"demo\", \"ping\")"))
        assertTrue(mod.contains("Identifier.parse(\"demo:pong\")"))
        assertTrue(mod.contains("Identifier.parse(nestedName())"))
        assertTrue(mod.contains("CustomPacketPayload.Type<DemoMod>"))
        assertTrue(mod.contains("ep.getProvider().getMetadata().getId()"))
        assertTrue(mod.contains("AutoConfigClient.getConfigScreen("))
        assertTrue(mod.contains("import net.minecraft.network.chat.*;"))
        assertTrue(mod.contains("public Component emptyText()"))
        assertTrue(mod.contains("public FormattedCharSequence order(FormattedCharSink v)"))
        assertTrue(mod.contains("Util.getPlatform() == Util.OS.OSX"))
        assertTrue(mod.contains("GuiGraphicsExtractor"))
        assertTrue(mod.contains("RenderPipelines.GUI_TEXTURED"))
        assertTrue(mod.contains("PayloadTypeRegistry.clientboundPlay()"))
        assertTrue(mod.contains("FoodDataExhaustionAccessor"))
        assertTrue(proj.resolve("src/main/java/com/synth/demo/mixin/FoodDataExhaustionAccessor.java").readText().contains("@Accessor(\"exhaustionLevel\")"))

        val dbg = proj.resolve("src/main/java/com/synth/demo/mixin/DemoDebugMixin.java").readText()
        assertTrue(dbg.contains("extractLines"))
        assertTrue(dbg.contains("GuiGraphicsExtractor"))

        val spriteAcc = proj.resolve("src/main/java/com/synth/demo/mixin/DemoSpriteAccessor.java").readText()
        assertTrue(spriteAcc.contains("@Accessor(\"originalImage\")"))

        val tipMixin = proj.resolve("src/main/java/com/synth/demo/mixin/DemoTooltipMixin.java").readText()
        assertTrue(tipMixin.contains("method = \"getTooltipLines(Lnet/minecraft/world/item/Item${'$'}TooltipContext;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/TooltipFlag;)Ljava/util/List;\""))

        val build = proj.resolve("build.gradle").readText()
        assertTrue(build.contains("net.fabricmc.fabric-loom' version '1.17.21'"))
        assertTrue(build.contains("java.sourceCompatibility = JavaVersion.VERSION_25"))
        assertTrue(build.contains("java.targetCompatibility = JavaVersion.VERSION_25"))
        assertFalse(build.contains("mappings "))
        assertFalse(build.contains("useLegacyMixinAp"))
        assertTrue(build.contains("implementation \"net.fabricmc:fabric-loader:"))
        assertTrue(proj.resolve("src/main/resources/demo.mixins.json").readText().contains("\"JAVA_25\""))
    }

    @Test
    fun `migrates native Official 1_21_1 project with Yarn pass as clean no-op`() {
        val proj = tempDir.resolve("official-1211")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/OffMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.level.GameRules;
                    public class OffMod {
                        public static final ResourceLocation ID = ResourceLocation.parse("demo:ok");
                        public void f(GuiGraphics g) {
                            var r = GameRules.RULE_NATURAL_REGENERATION;
                            AtlasSourceTypeRegistry.register(getFabricId(), Source.TYPE);
                        }
                    }
                """.trimIndent()
            )
        )
        val ctx = Fabric2612SdkContext(null)
        val yRes = Fabric2612YarnToOfficialPass(ctx).apply(proj)
        assertEquals(0, yRes.changeCount, "Yarn->Official pass must be a no-op for Official input")
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(proj).errorCount)

        val mod = proj.resolve("src/main/java/com/synth/demo/OffMod.java").readText()
        assertTrue(mod.contains("net.minecraft.resources.Identifier"))
        assertTrue(mod.contains("GuiGraphicsExtractor"))
        assertTrue(mod.contains("NATURAL_HEALTH_REGENERATION"))
        assertTrue(mod.contains("SpriteSourceRegistry.register(getFabricId(), Source.CODEC)"))
    }

    @Test
    fun `rejects ambiguous dual mappings declaration`() {
        val proj = tempDir.resolve("ambiguous")
        writeProject(
            proj,
            """
                mappings "net.fabricmc:yarn:1.21.1+build.3:v2"
                mappings loom.officialMojangMappings()
            """.trimIndent(),
            emptyMap(),
        )
        val ctx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(ctx).apply(proj).refusals.isNotEmpty())
    }

    @Test
    fun `preserves unrelated user methods maps strings and comments while migrating real MC calls`() {
        val proj = tempDir.resolve("unrelated-symbols-guard")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
            mapOf(
                "com/synth/demo/UnrelatedSymbolsGuard.java" to """
                    package com.synth.demo;
                    import java.util.Map;
                    import java.util.Stack;
                    import net.minecraft.util.Identifier;
                    public class UnrelatedSymbolsGuard {
                        public static final Identifier ID = Identifier.of("example", "guard");
                        // getText()
                        /* getWorld( getOrDefault( drawTexture( ResourceLocation GuiGraphics */
                        public String getWorld() {
                            return "getWorld(";
                        }
                        public String resolveLabel(Map<String, String> labels) {
                            return labels.getOrDefault("key", "getText()");
                        }
                        public void unrelatedStack(Stack<String> s) {
                            s.push("x");
                            s.pop();
                        }
                        public String unrelatedText() {
                            return "getText()";
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/RealMcCalls.java" to """
                    package com.synth.demo;
                    import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.component.DataComponentTypes;
                    import net.minecraft.entity.player.HungerManager;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.packet.CustomPayload;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.world.World;
                    public class RealMcCalls implements CustomPayload {
                        public static final CustomPayload.Id<RealMcCalls> ID = new CustomPayload.Id<>(Identifier.of("demo", "real"));
                        @Override
                        public CustomPayload.Id<? extends CustomPayload> getId() {
                            return ID;
                        }
                        public String modId(EntrypointContainer<?> ep) {
                            return ep.getProvider().getMetadata().getId();
                        }
                        public World worldOf(PlayerEntity player) {
                            return player.getWorld();
                        }
                        public String asString(Text text) {
                            return text.getText();
                        }
                        public Object tex(MinecraftClient mc, Identifier id) {
                            return mc.getTextureManager().getOrDefault(id, null);
                        }
                        public void draw(DrawContext ctx, Identifier id) {
                            MatrixStack matrices = ctx.getMatrices();
                            matrices.push();
                            matrices.translate(1, 2, 3);
                            matrices.scale(1, 1, 1);
                            ctx.drawTextWithShadow(null, "hi", 0, 0, 0);
                            ctx.drawTexture(id, 0, 0, 0, 0, 9, 9);
                            matrices.pop();
                        }
                        public boolean isFood(ItemStack stack) {
                            return stack.contains(DataComponentTypes.FOOD);
                        }
                        public float exh(HungerManager food) {
                            return food.getExhaustion();
                        }
                    }
                """.trimIndent(),
            )
        )
        val ctx = Fabric2612SdkContext(null)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(proj).errorCount)

        val guard = proj.resolve("src/main/java/com/synth/demo/UnrelatedSymbolsGuard.java").readText()
        assertTrue(guard.contains("import net.minecraft.resources.Identifier;"), "Expected Identifier import rewrite")
        assertTrue(guard.contains("Identifier.fromNamespaceAndPath(\"example\", \"guard\")"), "Expected Identifier.of rewrite")
        assertTrue(guard.contains("// getText()"), "Comment must be preserved verbatim: $guard")
        assertTrue(guard.contains("/* getWorld( getOrDefault( drawTexture( ResourceLocation GuiGraphics */"), "Block comment must be preserved verbatim: $guard")
        assertTrue(guard.contains("public String getWorld()"), "User method getWorld() must be preserved verbatim: $guard")
        assertTrue(guard.contains("return \"getWorld(\";"), "String literal getWorld( must be preserved verbatim: $guard")
        assertTrue(guard.contains("labels.getOrDefault(\"key\", \"getText()\")"), "Map.getOrDefault and string literal must be preserved verbatim: $guard")
        assertTrue(guard.contains("s.push(\"x\");"), "java.util.Stack.push must be preserved verbatim: $guard")
        assertTrue(guard.contains("s.pop();"), "java.util.Stack.pop must be preserved verbatim: $guard")
        assertTrue(guard.contains("return \"getText()\";"), "String literal getText() must be preserved verbatim: $guard")
        assertFalse(guard.contains("level"), "Unrelated file must not be corrupted with level: $guard")
        assertFalse(guard.contains("getTexture"), "Unrelated file must not be corrupted with getTexture: $guard")
        assertFalse(guard.contains("getString"), "Unrelated file must not be corrupted with getString: $guard")
        assertFalse(guard.contains("pushMatrix"), "java.util.Stack must not be corrupted with pushMatrix: $guard")
        assertFalse(guard.contains("popMatrix"), "java.util.Stack must not be corrupted with popMatrix: $guard")

        val real = proj.resolve("src/main/java/com/synth/demo/RealMcCalls.java").readText()
        assertTrue(real.contains("CustomPacketPayload.Type<? extends CustomPacketPayload> type()"), "CustomPayload.getId() override must become type(): $real")
        assertTrue(real.contains("ep.getProvider().getMetadata().getId()"), "ModMetadata.getId() must stay getId(): $real")
        assertTrue(real.contains("player.level()"), "Player.getWorld() must become level(): $real")
        assertTrue(real.contains("text.getString()"), "Component.getText() must become getString(): $real")
        assertTrue(real.contains("mc.getTextureManager().getTexture(id, null)"), "TextureManager.getOrDefault() must become getTexture(): $real")
        assertTrue(real.contains("matrices.pushMatrix()"), "PoseStack.push() must become pushMatrix(): $real")
        assertTrue(real.contains("matrices.popMatrix()"), "PoseStack.pop() must become popMatrix(): $real")
        assertTrue(real.contains("matrices.translate(1, 2)"), "PoseStack.translate 3-arg must become 2-arg: $real")
        assertTrue(real.contains("matrices.scale(1, 1)"), "PoseStack.scale 3-arg must become 2-arg: $real")
        assertTrue(real.contains("ctx.text("), "GuiGraphics.drawTextWithShadow must become text(): $real")
        assertTrue(real.contains("RenderPipelines.GUI_TEXTURED"), "GuiGraphics.drawTexture must become blit(RenderPipelines.GUI_TEXTURED, ...): $real")
        assertTrue(real.contains("stack.has(DataComponents.FOOD)"), "ItemStack.contains(FOOD) must become has(FOOD): $real")
        assertTrue(real.contains("FoodDataExhaustionAccessor"), "FoodData.getExhaustion() must use generated accessor: $real")
    }

    @Test
    fun `migrates Java 21 pattern-matching consumable effects and game rules`() {
        val proj = tempDir.resolve("consumable-gamerules")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/FoodAndRules.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.component.DataComponents;
                    import net.minecraft.world.effect.MobEffectInstance;
                    import net.minecraft.world.food.FoodProperties;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.GameRules;
                    import net.minecraft.world.level.Level;
                    public class FoodAndRules {
                        public boolean hasEffect(ItemStack stack, Level world) {
                            boolean regen = world.getGameRules().getBoolean(GameRules.RULE_NATURAL_REGENERATION);
                            for (FoodProperties.StatusEffectEntry entry : stack.get(DataComponents.FOOD).effects()) {
                                MobEffectInstance inst = entry.effect();
                                if (inst != null && regen) return true;
                            }
                            return false;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric2612SdkContext(null)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(proj).errorCount)
        val out = proj.resolve("src/main/java/com/synth/demo/FoodAndRules.java").readText()
        assertTrue(out.contains("ApplyStatusEffectsConsumeEffect _modporterApply"), out)
        assertTrue(out.contains("instanceof net.minecraft.server.level.ServerLevel _sl"), out)
        assertTrue(out.contains("NATURAL_HEALTH_REGENERATION"), out)
    }

    @Test
    fun `built-in client packs keep independent formats and reject unsupported overlays atomically`() {
        val root = tempDir.resolve("embedded-pack")
        writeProject(root, "mappings loom.officialMojangMappings()", emptyMap())
        val resources = root.resolve("src/main/resources")
        Files.createDirectories(resources.resolve("data/demo"))
        val pack = resources.resolve("resourcepacks/icons")
        Files.createDirectories(pack.resolve("assets/demo"))
        val metadata = pack.resolve("pack.mcmeta")
        val original = """{"pack":{"pack_format":34,"supported_formats":[1,64],"description":"Icons"}}"""
        val unrelated = resources.resolve("resourcepacks/notes/pack.mcmeta")
        Files.createDirectories(unrelated.parent)
        unrelated.writeText(original)
        val pass = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null))
        val overlay = original.dropLast(1) + ""","overlays":{"entries":[]}}"""
        metadata.writeText(overlay)
        assertTrue(pass.apply(root).refusals.any { it.ruleId == "fabric.h2.pack-mcmeta" })
        assertEquals(overlay, metadata.readText())
        metadata.writeText(original)
        assertTrue(pass.apply(root).refusals.isEmpty())
        val updated = metadata.readText().replace(Regex("\\s+"), "")
        assertTrue(updated.contains(""""min_format":[84,0]""") && updated.contains(""""max_format":[84,0]"""), updated)
        assertTrue("Icons" in updated && "supported_formats" !in updated)
        assertEquals(original, unrelated.readText())
    }

    @Test
    fun `migrates pack_mcmeta to 26_1_2 min_format max_format and refuses overlays`() {
        val ctx = Fabric2612SdkContext(null)

        val assetsOnly = tempDir.resolve("pack2612-assets")
        writeProject(assetsOnly, "mappings loom.officialMojangMappings()", emptyMap())
        assetsOnly.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":34,"description":"Assets"}}""")
        Files.createDirectories(assetsOnly.resolve("src/main/resources/assets/demo"))
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(assetsOnly).errorCount)
        val aText = assetsOnly.resolve("src/main/resources/pack.mcmeta").readText()
        assertFalse(aText.contains("pack_format"), aText)
        assertFalse(aText.contains("supported_formats"), aText)
        assertTrue(aText.contains("\"min_format\": [\n      84,\n      0\n    ]") || aText.contains("[84,0]") || aText.replace(Regex("\\s+"), "").contains("\"min_format\":[84,0]"), aText)
        assertTrue(aText.replace(Regex("\\s+"), "").contains("\"max_format\":[84,0]"), aText)

        val dataOnly = tempDir.resolve("pack2612-data")
        writeProject(dataOnly, "mappings loom.officialMojangMappings()", emptyMap())
        dataOnly.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":48,"description":"Data"}}""")
        Files.createDirectories(dataOnly.resolve("src/main/resources/data/demo"))
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(dataOnly).errorCount)
        val dText = dataOnly.resolve("src/main/resources/pack.mcmeta").readText().replace(Regex("\\s+"), "")
        assertTrue(dText.contains("\"min_format\":[101,1]"), dText)
        assertTrue(dText.contains("\"max_format\":[101,1]"), dText)

        val both = tempDir.resolve("pack2612-both")
        writeProject(both, "mappings loom.officialMojangMappings()", emptyMap())
        both.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":48,"supported_formats":{"min_inclusive":34,"max_inclusive":48},"description":"Both"}}""")
        Files.createDirectories(both.resolve("src/main/resources/assets/demo"))
        Files.createDirectories(both.resolve("src/main/resources/data/demo"))
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(both).errorCount)
        val bText = both.resolve("src/main/resources/pack.mcmeta").readText().replace(Regex("\\s+"), "")
        assertFalse(bText.contains("pack_format"), bText)
        assertFalse(bText.contains("supported_formats"), bText)
        assertTrue(bText.contains("\"min_format\":[84,0]"), bText)
        assertTrue(bText.contains("\"max_format\":[101,1]"), bText)

        val overlay = tempDir.resolve("pack2612-overlay")
        writeProject(overlay, "mappings loom.officialMojangMappings()", emptyMap())
        overlay.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":34,"description":"Overlay"},"overlays":{"entries":[]}}""")
        assertTrue(Fabric2612GradleAndResourcePass(ctx).apply(overlay).refusals.any { it.ruleId == "fabric.h2.pack-mcmeta" })

        val badJson = tempDir.resolve("pack2612-bad")
        writeProject(badJson, "mappings loom.officialMojangMappings()", emptyMap())
        badJson.resolve("src/main/resources/pack.mcmeta").writeText("{bad")
        assertTrue(Fabric2612GradleAndResourcePass(ctx).apply(badJson).refusals.any { it.ruleId == "fabric.h2.pack-mcmeta" })
    }

    @Test
    fun `handles unimported qualified Yarn and Official refs and protects nested local type-param shadowed types`() {
        val yarnProj = tempDir.resolve("fqn-and-shadowing-yarn")
        writeProject(
            yarnProj,
            """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
            mapOf(
                "controls/QualifiedYarnControl.java" to """
                    package controls;
                    public class QualifiedYarnControl {
                        // net.minecraft.util.Identifier.of("comment", "ignored")
                        public net.minecraft.util.Identifier makeQualifiedId() {
                            return net.minecraft.util.Identifier.of("abc", "xyz");
                        }
                        public net.minecraft.util.Identifier makeQualifiedVanillaId() {
                            return net.minecraft.util.Identifier.ofVanilla("stone");
                        }
                        public Object readQualifiedTextContent(net.minecraft.text.Text text) {
                            return text.getContent();
                        }
                        public Object readQualifiedOrderedText(net.minecraft.text.Text text) {
                            return text.asOrderedText();
                        }
                        public boolean checkQualifiedMac() {
                            return net.minecraft.client.MinecraftClient.IS_SYSTEM_MAC;
                        }
                        public Object readQualifiedGameRule() {
                            return net.minecraft.world.GameRules.NATURAL_REGENERATION;
                        }
                        public String literalGuard() {
                            return "net.minecraft.util.Identifier.of(\"abc\",\"xyz\")";
                        }
                    }
                """.trimIndent(),
                "controls/ShadowedTextControl.java" to """
                    package controls;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.world.World;
                    public class ShadowedTextControl {
                        // new Text()
                        static class Text {}
                        static class Component {}
                        static class Identifier {
                            static Identifier of(String a, String b) { return new Identifier(); }
                        }
                        static class World {
                            String label() { return "user-world"; }
                        }
                        public Text newUserValue() {
                            return new Text();
                        }
                        public Identifier newUserIdentifier() {
                            return Identifier.of("user", "id");
                        }
                        public String readUserWorld(World w) {
                            return w.label();
                        }
                        public net.minecraft.util.Identifier newRealMcIdentifier() {
                            return net.minecraft.util.Identifier.of("abc", "xyz");
                        }
                        public net.minecraft.text.Text targetCollision(net.minecraft.text.Text t) {
                            return t;
                        }
                        public Object localClassShadow() {
                            class Text {}
                            return new Text();
                        }
                        public <Text> Text typeParamShadow(Text v) {
                            return v;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric2612SdkContext(null)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(yarnProj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(yarnProj).errorCount)
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(yarnProj).errorCount)
        val vRes = Fabric2612ValidationPass(ctx).apply(yarnProj)
        assertEquals(0, vRes.errorCount, "Unexpected validation refusals: ${vRes.refusals}")

        val qText = yarnProj.resolve("src/main/java/controls/QualifiedYarnControl.java").readText()
        assertTrue(qText.contains("// net.minecraft.util.Identifier.of(\"comment\", \"ignored\")"), qText)
        assertTrue(qText.contains("return net.minecraft.resources.Identifier.fromNamespaceAndPath(\"abc\", \"xyz\");"), qText)
        assertTrue(qText.contains("return net.minecraft.resources.Identifier.withDefaultNamespace(\"stone\");"), qText)
        assertTrue(qText.contains("net.minecraft.network.chat.Component text"), qText)
        assertTrue(qText.contains("return text.getContents();"), qText)
        assertTrue(qText.contains("return text.getVisualOrderText();"), qText)
        assertTrue(qText.contains("net.minecraft.world.level.gamerules.GameRules.NATURAL_HEALTH_REGENERATION"), qText)
        assertTrue(qText.contains("Util.OS.OSX"), qText)
        assertTrue(qText.contains("return \"net.minecraft.util.Identifier.of(\\\"abc\\\",\\\"xyz\\\")\";"), qText)

        val sText = yarnProj.resolve("src/main/java/controls/ShadowedTextControl.java").readText()
        assertTrue(sText.contains("// new Text()"), sText)
        assertTrue(sText.contains("static class Text {"), sText)
        assertTrue(sText.contains("public Text newUserValue()"), sText)
        assertTrue(sText.contains("return new Text();"), sText)
        assertTrue(sText.contains("return Identifier.of(\"user\", \"id\");"), sText)
        assertTrue(sText.contains("public String readUserWorld(World w)"), sText)
        assertTrue(sText.contains("return net.minecraft.resources.Identifier.fromNamespaceAndPath(\"abc\", \"xyz\");"), sText)
        assertTrue(sText.contains("net.minecraft.network.chat.Component targetCollision(net.minecraft.network.chat.Component t)"), sText)
        assertTrue(sText.contains("public <Text> Text typeParamShadow(Text v)"), sText)
        assertFalse(sText.contains("new Component()"), sText)

        // Official-mapped no-import FQN control
        val offProj = tempDir.resolve("fqn-official")
        writeProject(
            offProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "controls/QualifiedOfficialControl.java" to """
                    package controls;
                    public class QualifiedOfficialControl {
                        public net.minecraft.resources.ResourceLocation parse() {
                            return net.minecraft.resources.ResourceLocation.parse("abc:xyz");
                        }
                        public void draw(net.minecraft.client.gui.GuiGraphics g) {
                            g.drawString(null, "hi", 0, 0, 0);
                        }
                    }
                """.trimIndent(),
            ),
        )
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(offProj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(offProj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(offProj).errorCount)
        val oText = offProj.resolve("src/main/java/controls/QualifiedOfficialControl.java").readText()
        assertTrue(oText.contains("net.minecraft.resources.Identifier.parse(\"abc:xyz\")"), oText)
        assertTrue(oText.contains("net.minecraft.client.gui.GuiGraphicsExtractor g"), oText)
        assertTrue(oText.contains("g.text("), oText)
    }

    @Test
    fun `rewrites generic type args and CustomPayload_Id without double renaming or orphaning`() {
        val proj = tempDir.resolve("payload-generics")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
            mapOf(
                "com/synth/demo/PingPayload.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.RegistryByteBuf;
                    import net.minecraft.network.codec.PacketCodec;
                    import net.minecraft.network.codec.PacketCodecs;
                    import net.minecraft.network.packet.CustomPayload;
                    import net.minecraft.util.Identifier;
                    public record PingPayload(float value) implements CustomPayload {
                        public static final CustomPayload.Id<PingPayload> ID = new CustomPayload.Id<>(Identifier.of("demo", "ping"));
                        public static final PacketCodec<RegistryByteBuf, PingPayload> CODEC =
                            PacketCodec.tuple(PacketCodecs.FLOAT, PingPayload::value, PingPayload::new);
                        @Override
                        public CustomPayload.Id<? extends CustomPayload> getId() {
                            return ID;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val ctx = Fabric2612SdkContext(null)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(proj).errorCount)
        val out = proj.resolve("src/main/java/com/synth/demo/PingPayload.java").readText()
        assertTrue(out.contains("CustomPacketPayload.Type<PingPayload>"), out)
        assertTrue(out.contains("new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath(\"demo\", \"ping\"))"), out)
        assertTrue(out.contains("StreamCodec<RegistryFriendlyByteBuf, PingPayload>"), out)
        assertTrue(out.contains("CustomPacketPayload.Type<? extends CustomPacketPayload> type()"), out)
        assertFalse(out.contains("TypeAndCodec"), out)
        assertFalse(out.contains("RegistryByteBuf"), out)
    }

    @Test
    fun `handles inherited CustomPayload_Id, shadowed Id, codecOf, PacketByteBuf, HIDE_TOOLTIP, GuiGraphics setShaderColor, mixins, and non-inline FoodProperties effects`() {
        val proj = tempDir.resolve("native-121-patterns")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
            mapOf(
                "com/synth/demo/InheritedPayload.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.PacketByteBuf;
                    import net.minecraft.network.codec.PacketCodec;
                    import net.minecraft.network.packet.CustomPayload;
                    import net.minecraft.util.Identifier;
                    public record InheritedPayload(float v) implements CustomPayload {
                        public static final PacketCodec<PacketByteBuf, InheritedPayload> CODEC =
                            CustomPayload.codecOf(InheritedPayload::write, InheritedPayload::new);
                        public static final CustomPayload.Id<InheritedPayload> ID = new Id<>(Identifier.of("demo", "inh"));
                        public InheritedPayload(PacketByteBuf buf) { this(buf.readFloat()); }
                        public void write(PacketByteBuf buf) { buf.writeFloat(v); }
                        @Override public Id<? extends CustomPayload> getId() { return ID; }
                    }
                """.trimIndent(),
                "com/synth/demo/ShadowedIdControl.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.packet.CustomPayload;
                    public class ShadowedIdControl implements CustomPayload {
                        public static class Id { Id(String s) {} }
                        public Id userId() { return new Id("local"); }
                        @Override public CustomPayload.Id<? extends CustomPayload> getId() { return null; }
                    }
                """.trimIndent(),
                "com/synth/demo/TintAndTooltipHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.component.DataComponentTypes;
                    import net.minecraft.component.type.FoodComponent;
                    import net.minecraft.entity.effect.StatusEffectCategory;
                    import net.minecraft.item.ItemStack;
                    public class TintAndTooltipHelper {
                        static class Outline { void setShaderColor(DrawContext ctx) {} }
                        public boolean hidden(ItemStack stack) { return stack.contains(DataComponentTypes.HIDE_TOOLTIP); }
                        public void draw(DrawContext context, Outline outline) {
                            outline.setShaderColor(context);
                            context.setShaderColor(1.0F, 1.0F, 1.0F, 0.25F);
                            context.drawGuiTexture(null, 0, 0, 9, 9);
                        }
                        public FoodComponent getFood(ItemStack stack, FoodComponent fallback) {
                            return stack.getOrDefault(DataComponentTypes.FOOD, fallback);
                        }
                        public boolean isRotten(FoodComponent fc) {
                            for (FoodComponent.StatusEffectEntry e : fc.effects()) {
                                if (e.effect().getEffectType().value().getCategory() == StatusEffectCategory.HARMFUL) return true;
                            }
                            return false;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/GuiHooksMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(InGameHud.class)
                    public class GuiHooksMixin {
                        @Inject(at = @At("HEAD"), method = "renderFood") void f(CallbackInfo ci) {}
                        @Inject(at = @At("RETURN"), method = "renderHealthBar") void h(CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/TooltipHookMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.item.ItemStack;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(ItemStack.class)
                    public class TooltipHookMixin {
                        @Inject(at = @At("RETURN"), method = "getTooltip") void t(CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/PlayerListHookMixin.java" to """
                    package com.synth.demo.mixin;
                    import net.minecraft.server.PlayerManager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(PlayerManager.class)
                    public class PlayerListHookMixin {
                        @Inject(at = @At("TAIL"), method = "onPlayerConnect") void c(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("build.gradle").writeText(
            proj.resolve("build.gradle").readText() + "\narchivesBaseName = 'demo'\n"
        )
        val ctx = Fabric2612SdkContext(null)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(proj).errorCount)

        val inh = proj.resolve("src/main/java/com/synth/demo/InheritedPayload.java").readText()
        assertTrue(inh.contains("FriendlyByteBuf"), inh)
        assertTrue(inh.contains("CustomPacketPayload.codec("), inh)
        assertTrue(inh.contains("new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath(\"demo\", \"inh\"))"), inh)
        assertTrue(inh.contains("CustomPacketPayload.Type<? extends CustomPacketPayload> type()"), inh)

        val sh = proj.resolve("src/main/java/com/synth/demo/ShadowedIdControl.java").readText()
        assertTrue(sh.contains("public static class Id {"), sh)
        assertTrue(sh.contains("return new Id(\"local\");"), sh)
        assertTrue(sh.contains("CustomPacketPayload.Type<? extends CustomPacketPayload> type()"), sh)

        val helper = proj.resolve("src/main/java/com/synth/demo/TintAndTooltipHelper.java").readText()
        assertTrue(helper.contains("outline.setShaderColor(context);"), helper)
        assertTrue(helper.contains("GuiTintState.setColor(1.0F, 1.0F, 1.0F, 0.25F);"), helper)
        assertTrue(helper.contains("stack.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT).hideTooltip()"), helper)
        assertTrue(helper.contains("FoodConsumableEffectsBridge.getOrDefault(stack, fallback)"), helper)
        assertTrue(helper.contains("for (MobEffectInstance e : FoodConsumableEffectsBridge.effects(fc))"), helper)
        assertTrue(helper.contains("e.getEffect().value().getCategory()"), helper)
        assertTrue(java.nio.file.Files.exists(proj.resolve("src/main/java/com/synth/demo/modporter_compat/FoodConsumableEffectsBridge.java")))

        val guiMixin = proj.resolve("src/main/java/com/synth/demo/mixin/GuiHooksMixin.java").readText()
        assertTrue(guiMixin.contains("method = \"extractFood\""), guiMixin)
        assertTrue(guiMixin.contains("method = \"extractHearts\""), guiMixin)
        assertTrue(proj.resolve("src/main/java/com/synth/demo/mixin/TooltipHookMixin.java").readText().contains("method = \"getTooltipLines\""))
        assertTrue(proj.resolve("src/main/java/com/synth/demo/mixin/PlayerListHookMixin.java").readText().contains("method = \"placeNewPlayer\""))
        assertTrue(proj.resolve("build.gradle").readText().contains("base { archivesName = 'demo' }"))
    }

    @Test
    fun `migrates Util TracingExecutor IntegratedServer init Screen client and Gradle resources`() {
        val proj = tempDir.resolve("threadtweak-like-controls")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
            mapOf(
                "com/synth/demo/mixin/UtilExecMixin.java" to """
                    package com.synth.demo.mixin;
                    import java.util.concurrent.Executor;
                    import java.util.concurrent.ExecutorService;
                    import java.util.concurrent.Executors;
                    import net.minecraft.util.Util;
                    import org.spongepowered.asm.mixin.Final;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Mutable;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Util.class)
                    public abstract class UtilExecMixin {
                        @Shadow @Final @Mutable
                        private static ExecutorService MAIN_WORKER_EXECUTOR;
                        @Shadow @Final @Mutable
                        private static ExecutorService IO_WORKER_EXECUTOR;
                        @Shadow
                        private static void uncaughtExceptionHandler(Thread t, Throwable e) {}
                        @Inject(method = "getMainWorkerExecutor", at = @At("HEAD"))
                        private static void onMain(CallbackInfoReturnable<Executor> ci) {
                            MAIN_WORKER_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
                                Thread th = new Thread(r);
                                th.setUncaughtExceptionHandler(UtilExecMixin::uncaughtExceptionHandler);
                                return th;
                            });
                        }
                        @Inject(method = "getIoWorkerExecutor", at = @At("HEAD"))
                        private static void onIo(CallbackInfoReturnable<Executor> ci) {
                            IO_WORKER_EXECUTOR = Executors.newCachedThreadPool();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/mixin/client/IntServerMixin.java" to """
                    package com.synth.demo.mixin.client;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.resource.ResourcePackManager;
                    import net.minecraft.server.SaveLoader;
                    import net.minecraft.server.WorldGenerationProgressListenerFactory;
                    import net.minecraft.server.integrated.IntegratedServer;
                    import net.minecraft.util.ApiServices;
                    import net.minecraft.world.level.storage.LevelStorage;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(IntegratedServer.class)
                    public class IntServerMixin {
                        @Inject(method = "<init>", at = @At("RETURN"))
                        public void onInit(Thread t, MinecraftClient c, LevelStorage.Session s, ResourcePackManager d, SaveLoader sl, ApiServices a, WorldGenerationProgressListenerFactory f, CallbackInfo ci) {
                            t.setPriority(5);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UiAndConfig.java" to """
                    package com.synth.demo;
                    import java.io.File;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Util;
                    import net.minecraft.util.math.MathHelper;
                    public class UiAndConfig {
                        static class FakeHolder {
                            final String client = "keep";
                            void open(File f) {}
                            String of(String s) { return s; }
                        }
                        public Screen make(Screen parent, FakeHolder holder) {
                            Util.getOperatingSystem().open(new File("a.json"));
                            int x = MathHelper.clamp(3, 1, 10);
                            holder.open(new File(holder.client + holder.of("") + x));
                            return new Screen(Text.of("")) {
                                @Override protected void init() {
                                    this.client.setScreen(parent);
                                }
                            };
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.6-SNAPSHOT'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "com.terraformersmc:modmenu:${'$'}{project.mod_menu_version}"
            }
            java {
                sourceCompatibility = JavaVersion.VERSION_21
                targetCompatibility = JavaVersion.VERSION_21
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("gradle.properties").writeText(
            "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nmod_menu_version=11.0.1\n"
        )
        val fmj = proj.resolve("src/main/resources/fabric.mod.json")
        fmj.writeText(
            """{"schemaVersion":1,"id":"synthdemo","version":"1.0.0","depends":{"fabricloader":">=0.15","minecraft":"~1.21.1","java":">=21"}}"""
        )

        val lockDir = tempDir.resolve("sdk-lock-h2").also { java.nio.file.Files.createDirectories(it) }
        val modmenuJar = lockDir.resolve("modmenu-18.0.2.jar")
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(modmenuJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("fabric.mod.json"))
            jos.write("""{"schemaVersion":1,"id":"modmenu","version":"18.0.2"}""".toByteArray())
            jos.closeEntry()
        }
        val srcJar = lockDir.resolve("source.jar")
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/MANIFEST.MF"))
            jos.write("Manifest-Version: 1.0\nX-Role: source\n".toByteArray())
            jos.closeEntry()
        }
        val tgtJar = lockDir.resolve("target.jar")
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(tgtJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/MANIFEST.MF"))
            jos.write("Manifest-Version: 1.0\nX-Role: target\n".toByteArray())
            jos.closeEntry()
        }
        fun sha256Hex(p: java.nio.file.Path): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(java.nio.file.Files.readAllBytes(p)))
        }
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.21.1-to-fabric-26.1.2",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": [{"path": "modmenu-18.0.2.jar", "sha256": "${sha256Hex(modmenuJar)}"}]
            }
            """.trimIndent()
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-fabric-26.1.2")!!
        val migCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val ctx = Fabric2612SdkContext(com.modporter.registry.SdkPair.resolve(lockFile, migCtx)!!)
        assertEquals(0, Fabric2612YarnToOfficialPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612VanillaAndFabricApiPass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612GradleAndResourcePass(ctx).apply(proj).errorCount)
        assertEquals(0, Fabric2612ValidationPass(ctx).apply(proj).errorCount)

        val utilText = proj.resolve("src/main/java/com/synth/demo/mixin/UtilExecMixin.java").readText()
        assertTrue(utilText.contains("import net.minecraft.TracingExecutor;"), utilText)
        assertTrue(utilText.contains("private static TracingExecutor BACKGROUND_EXECUTOR;"), utilText)
        assertTrue(utilText.contains("private static TracingExecutor IO_POOL;"), utilText)
        assertTrue(utilText.contains("private static void onThreadException("), utilText)
        assertTrue(utilText.contains("UtilExecMixin::onThreadException"), utilText)
        assertTrue(utilText.contains("method = \"backgroundExecutor\""), utilText)
        assertTrue(utilText.contains("method = \"ioPool\""), utilText)
        assertTrue(utilText.contains("CallbackInfoReturnable<TracingExecutor>"), utilText)
        assertTrue(utilText.contains("new TracingExecutor("), utilText)

        val intText = proj.resolve("src/main/java/com/synth/demo/mixin/client/IntServerMixin.java").readText()
        assertTrue(intText.contains("Optional<GameRules> modporter\$gameRules"), intText)
        assertTrue(intText.contains("LevelLoadListener"), intText)
        assertFalse(intText.contains("ChunkProgressListenerFactory"), intText)

        val uiText = proj.resolve("src/main/java/com/synth/demo/UiAndConfig.java").readText()
        assertTrue(uiText.contains("Util.getPlatform().openFile("), uiText)
        assertTrue(uiText.contains("Mth.clamp(3, 1, 10)"), uiText)
        assertTrue(uiText.contains("Component.nullToEmpty(\"\")"), uiText)
        assertTrue(uiText.contains("this.minecraft.setScreen(parent);"), uiText)
        // Negative preservation: user object untouched
        assertTrue(uiText.contains("holder.open(new File(holder.client + holder.of(\"\") + x));"), uiText)

        val bgText = proj.resolve("build.gradle").readText()
        assertTrue(bgText.contains("    sourceCompatibility = JavaVersion.VERSION_25"), bgText)
        assertTrue(bgText.contains("    targetCompatibility = JavaVersion.VERSION_25"), bgText)
        assertTrue(proj.resolve("gradle.properties").readText().contains("mod_menu_version=18.0.2"))
        val fmjOut = fmj.readText()
        assertTrue(fmjOut.contains("\"minecraft\": \"~26.1.2\""), fmjOut)
        assertTrue(fmjOut.contains("\"java\": \">=25\""), fmjOut)
    }

    @Test
    fun `optional mixin guard supports 11 entries compiling with javac and fails closed on mixed unknown multi-owner and collisions`() {
        val proj = tempDir.resolve("opt-mixin-safety-h2")
        val lockDir = tempDir.resolve("sdk-lock-opt-h2").also { Files.createDirectories(it) }
        fun writeJar(path: Path, entries: Map<String, ByteArray>): Path {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                for ((name, bytes) in entries) {
                    jos.putNextEntry(java.util.jar.JarEntry(name))
                    jos.write(bytes)
                    jos.closeEntry()
                }
            }
            return path
        }
        val dummyClass = byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte())
        val srcJar = writeJar(lockDir.resolve("source.jar"), mapOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray()))
        val tgtJar = writeJar(lockDir.resolve("target.jar"), mapOf("net/minecraft/core/CoreType.class" to dummyClass))
        val optAJar = writeJar(
            lockDir.resolve("opt-a.jar"),
            buildMap {
                put("fabric.mod.json", """{"schemaVersion":1,"id":"opta","version":"1.0.0"}""".toByteArray())
                for (i in 0..10) put("com/example/opta/Api$i.class", dummyClass)
                put("com/example/shared/DualOwnedApi.class", dummyClass)
            },
        )
        val optBJar = writeJar(
            lockDir.resolve("opt-b.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"optb","version":"1.0.0"}""".toByteArray(),
                "com/example/optb/ApiB.class" to dummyClass,
                "com/example/shared/DualOwnedApi.class" to dummyClass,
            ),
        )
        fun nestedJarBytes(entries: Map<String, ByteArray>): ByteArray {
            val baos = java.io.ByteArrayOutputStream()
            java.util.jar.JarOutputStream(baos).use { jos ->
                for ((name, bytes) in entries) {
                    jos.putNextEntry(java.util.jar.JarEntry(name))
                    jos.write(bytes)
                    jos.closeEntry()
                }
            }
            return baos.toByteArray()
        }
        val coreJijJar = writeJar(
            lockDir.resolve("fabric-api-0.155.5+26.1.2.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"fabric-api","version":"0.155.5+26.1.2"}""".toByteArray(),
                "META-INF/jars/core-sub.jar" to nestedJarBytes(mapOf("com/example/corejij/CoreSubApi.class" to dummyClass)),
            ),
        )
        val optJijJar = writeJar(
            lockDir.resolve("opt-jij.jar"),
            mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"optjij","version":"1.0.0"}""".toByteArray(),
                "META-INF/jars/opt-sub.jar" to nestedJarBytes(mapOf("com/example/optjij/OptSubApi.class" to dummyClass)),
            ),
        )
        fun sha256Hex(p: Path): String =
            java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
        val lockFile = lockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.21.1-to-fabric-26.1.2",
              "source": {"path": "source.jar", "sha256": "${sha256Hex(srcJar)}"},
              "target": {"path": "target.jar", "sha256": "${sha256Hex(tgtJar)}"},
              "sourceClasspath": [],
              "targetClasspath": [
                {"path": "fabric-api-0.155.5+26.1.2.jar", "sha256": "${sha256Hex(coreJijJar)}"},
                {"path": "opt-a.jar", "sha256": "${sha256Hex(optAJar)}"},
                {"path": "opt-b.jar", "sha256": "${sha256Hex(optBJar)}"},
                {"path": "opt-jij.jar", "sha256": "${sha256Hex(optJijJar)}"}
              ]
            }
            """.trimIndent()
        )
        val javaFiles = buildMap<String, String> {
            for (i in 0..10) {
                put(
                    "com/synth/demo/mixin/ElevenMixin$i.java",
                    """
                    package com.synth.demo.mixin;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(targets = "com.example.opta.Api$i")
                    public class ElevenMixin$i {}
                    """.trimIndent(),
                )
            }
            put("com/synth/demo/mixin/MixedUnknownMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = {\"com.example.opta.Api0\", \"com.example.missing.Unknown\"}) public class MixedUnknownMixin {}")
            put("com/synth/demo/mixin/MixedCoreMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = {\"com.example.opta.Api0\", \"net.minecraft.core.CoreType\"}) public class MixedCoreMixin {}")
            put("com/synth/demo/mixin/MixedUnresolvedClassMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin({com.example.opta.Api0.class, UnresolvedUser.class}) public class MixedUnresolvedClassMixin {}")
            put("com/synth/demo/mixin/UnknownOnlyMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.missing.NoSuchType\") public class UnknownOnlyMixin {}")
            put("com/synth/demo/mixin/DualJarMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.shared.DualOwnedApi\") public class DualJarMixin {}")
            put("com/synth/demo/mixin/TwoOwnersMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = {\"com.example.opta.Api0\", \"com.example.optb.ApiB\"}) public class TwoOwnersMixin {}")
            put("com/synth/demo/mixin/CollideMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.opta.Api0\") public class CollideMixin {}")
            put("com/synth/demo/mixin/DemoCollideOptionalMixinPlugin.java", "package com.synth.demo.mixin; /* USER_SENTINEL_DO_NOT_OVERWRITE */ public class DemoCollideOptionalMixinPlugin {}")
            put("com/synth/demo/mixin/DupAMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.opta.Api0\") public class DupAMixin {}")
            put("com/synth/demo/mixin/DupBMixin.java", "package com.synth.demo.mixin; import org.spongepowered.asm.mixin.Mixin; @Mixin(targets = \"com.example.optb.ApiB\") public class DupBMixin {}")
        }
        writeProject(proj, """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""", javaFiles)
        proj.resolve("gradle.properties").writeText("minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\n")
        val resDir = proj.resolve("src/main/resources")
        val elevenList = (0..10).joinToString(",") { "\"ElevenMixin$it\"" }
        resDir.resolve("demo.eleven.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":[$elevenList]}""")
        resDir.resolve("demo.mixunk.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["MixedUnknownMixin"]}""")
        resDir.resolve("demo.mixcore.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["MixedCoreMixin"]}""")
        resDir.resolve("demo.mixclass.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["MixedUnresolvedClassMixin"]}""")
        resDir.resolve("demo.unknown.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["UnknownOnlyMixin"]}""")
        resDir.resolve("demo.dualjar.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["DualJarMixin"]}""")
        resDir.resolve("demo.twoown.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["TwoOwnersMixin"]}""")
        resDir.resolve("demo.collide.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["CollideMixin"]}""")
        resDir.resolve("dup-mod.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["DupAMixin"]}""")
        resDir.resolve("dup_mod.mixins.json").writeText("""{"required":false,"package":"com.synth.demo.mixin","compatibilityLevel":"JAVA_21","client":["DupBMixin"]}""")
        val nonCollidingConfigs = listOf(
            "demo.mixins.json", "demo.eleven.mixins.json", "demo.mixunk.mixins.json", "demo.mixcore.mixins.json",
            "demo.mixclass.mixins.json", "demo.unknown.mixins.json", "demo.dualjar.mixins.json",
            "demo.twoown.mixins.json",
        )
        resDir.resolve("fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":[${nonCollidingConfigs.joinToString(",") { "\"$it\"" }}],"depends":{"fabricloader":">=0.18.4"}}"""
        )

        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-fabric-26.1.2")!!
        val migCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val sdkCtx = Fabric2612SdkContext(com.modporter.registry.SdkPair.resolve(lockFile, migCtx)!!)
        assertTrue(sdkCtx.resolveOptionalModOwnership("com/example/corejij/CoreSubApi") is Fabric2612SdkContext.OptionalTargetOwnership.CoreOrNonOptional)
        assertEquals(Fabric2612SdkContext.OptionalTargetOwnership.Unique("optjij"), sdkCtx.resolveOptionalModOwnership("com/example/optjij/OptSubApi"))
        val posRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())

        // Positive: 11-entry plugin generated with Map.ofEntries and compiles with real javac
        val elevenCfg = resDir.resolve("demo.eleven.mixins.json").readText()
        assertTrue(elevenCfg.contains("\"plugin\": \"com.synth.demo.mixin.DemoElevenOptionalMixinPlugin\""), elevenCfg)
        val elevenPlugin = proj.resolve("src/main/java/com/synth/demo/mixin/DemoElevenOptionalMixinPlugin.java")
        assertTrue(Files.exists(elevenPlugin))
        val elevenSrc = elevenPlugin.readText()
        assertTrue(elevenSrc.contains("Map.ofEntries("), elevenSrc)
        for (i in 0..10) assertTrue(elevenSrc.contains("Map.entry(\"com.synth.demo.mixin.ElevenMixin$i\", \"opta\")"), elevenSrc)

        val stubRoot = tempDir.resolve("javac-stubs-h2")
        val stubOut = tempDir.resolve("javac-out-h2").also { Files.createDirectories(it) }
        val stubs = mapOf(
            "net/fabricmc/loader/api/FabricLoader.java" to "package net.fabricmc.loader.api; public interface FabricLoader { static FabricLoader getInstance() { return null; } boolean isModLoaded(String id); }",
            "org/objectweb/asm/tree/ClassNode.java" to "package org.objectweb.asm.tree; public class ClassNode {}",
            "org/spongepowered/asm/mixin/extensibility/IMixinInfo.java" to "package org.spongepowered.asm.mixin.extensibility; public interface IMixinInfo {}",
            "org/spongepowered/asm/mixin/extensibility/IMixinConfigPlugin.java" to "package org.spongepowered.asm.mixin.extensibility; import java.util.List; import java.util.Set; import org.objectweb.asm.tree.ClassNode; public interface IMixinConfigPlugin { void onLoad(String p); String getRefMapperConfig(); boolean shouldApplyMixin(String t, String m); void acceptTargets(Set<String> a, Set<String> b); List<String> getMixins(); void preApply(String a, ClassNode b, String c, IMixinInfo d); void postApply(String a, ClassNode b, String c, IMixinInfo d); }",
        )
        val compileInputs = mutableListOf(elevenPlugin.toFile())
        for ((rel, body) in stubs) {
            val f = stubRoot.resolve(rel)
            Files.createDirectories(f.parent)
            f.writeText(body)
            compileInputs.add(f.toFile())
        }
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()!!
        val diagnostics = javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, java.util.Locale.ENGLISH, java.nio.charset.StandardCharsets.UTF_8).use { fm ->
            val ok = compiler.getTask(null, fm, diagnostics, listOf("-d", stubOut.toString()), null, fm.getJavaFileObjectsFromFiles(compileInputs)).call()
            assertTrue(ok, "Generated 11-entry plugin failed javac: ${diagnostics.diagnostics.joinToString("\n")}")
        }

        // Negative: mixed, unknown, dual-owner, and cross-config/existing collisions leave configs untouched
        val allConfigs = nonCollidingConfigs + listOf("demo.collide.mixins.json", "dup-mod.mixins.json", "dup_mod.mixins.json")
        resDir.resolve("fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":[${allConfigs.joinToString(",") { "\"$it\"" }}],"depends":{"fabricloader":">=0.18.4"}}"""
        )
        val res = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        for (neg in listOf("demo.mixunk.mixins.json", "demo.mixcore.mixins.json", "demo.mixclass.mixins.json", "demo.unknown.mixins.json", "demo.dualjar.mixins.json", "demo.twoown.mixins.json", "demo.collide.mixins.json", "dup-mod.mixins.json", "dup_mod.mixins.json")) {
            assertFalse(resDir.resolve(neg).readText().contains("\"plugin\""), "$neg must not receive a generated plugin")
        }
        assertTrue(proj.resolve("src/main/java/com/synth/demo/mixin/DemoCollideOptionalMixinPlugin.java").readText().contains("USER_SENTINEL_DO_NOT_OVERWRITE"))
        assertFalse(Files.exists(proj.resolve("src/main/java/com/synth/demo/mixin/DupModOptionalMixinPlugin.java")))
        val collisionRefusals = res.refusals.filter { it.ruleId == "fabric.h2.optional-mixin-guard" }
        assertEquals(3, collisionRefusals.size, "Expected 3 collision refusals (demo.collide, dup-mod, dup_mod), got: $collisionRefusals")
    }

    @Test
    fun `migrates itemgroup v1 to creativetab v1 and Screen extract methods without touching unrelated code`() {
        val proj = tempDir.resolve("creative-and-screen")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/TabAndScreen.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
                    import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.item.CreativeModeTabs;
                    import java.util.List;
                    public class TabAndScreen extends Screen {
                        protected TabAndScreen(Component title) { super(title); }
                        public void initTabs(List<String> unrelated) {
                            ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(entries -> {
                                entries.add(null);
                            });
                            unrelated.add("stay");
                        }
                        @Override
                        public void render(GuiGraphics g, int mx, int my, float pt) {
                            super.render(g, mx, my, pt);
                        }
                        @Override
                        public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
                            super.renderBackground(g, mx, my, pt);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedRender.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    public class UnrelatedRender {
                        static class ItemGroupEvents {
                            static void modifyEntriesEvent(Object k) {}
                        }
                        public void render(Object g, int mx, int my, float pt) {}
                        public void addAll(List<String> list) { list.add("ok"); ItemGroupEvents.modifyEntriesEvent("x"); }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val res = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())

        val tabSrc = proj.resolve("src/main/java/com/synth/demo/TabAndScreen.java").readText()
        assertTrue(tabSrc.contains("import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;"), tabSrc)
        assertTrue(tabSrc.contains("import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTabOutput;"), tabSrc)
        assertTrue(tabSrc.contains("CreativeModeTabEvents.modifyOutputEvent("), tabSrc)
        assertTrue(tabSrc.contains("entries.accept(null)"), tabSrc)
        assertTrue(tabSrc.contains("unrelated.add(\"stay\")"), tabSrc)
        assertTrue(tabSrc.contains("public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float pt)"), tabSrc)
        assertTrue(tabSrc.contains("super.extractRenderState(g, mx, my, pt)"), tabSrc)
        assertTrue(tabSrc.contains("public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float pt)"), tabSrc)
        assertTrue(tabSrc.contains("super.extractBackground(g, mx, my, pt)"), tabSrc)

        val unrelSrc = proj.resolve("src/main/java/com/synth/demo/UnrelatedRender.java").readText()
        assertTrue(unrelSrc.contains("public void render(Object g, int mx, int my, float pt)"), unrelSrc)
        assertTrue(unrelSrc.contains("ItemGroupEvents.modifyEntriesEvent(\"x\")"), unrelSrc)
        assertTrue(unrelSrc.contains("list.add(\"ok\")"), unrelSrc)
    }

    @Test
    fun `migrates access widener namespace named to official and refuses malformed or unsupported entries`() {
        val proj = tempDir.resolve("aw-pos")
        writeProject(proj, "mappings loom.officialMojangMappings()", emptyMap())
        val awPath = proj.resolve("src/main/resources/demo.accesswidener")
        awPath.writeText(
            "accessWidener\tv2\tnamed\n" +
                "accessible\tclass\tnet/minecraft/resources/ResourceLocation\n" +
                "accessible\tfield\tnet/minecraft/client/gui/GuiGraphics\tpose\tLcom/mojang/blaze3d/vertex/PoseStack;\n"
        )
        val res = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val out = awPath.readText()
        assertTrue(out.startsWith("accessWidener\tv2\tofficial\n"), out)
        assertTrue(out.contains("accessible\tclass\tnet/minecraft/resources/Identifier"), out)
        assertTrue(out.contains("Lcom/mojang/blaze3d/vertex/PoseStack;".replace("com/mojang/blaze3d/vertex/PoseStack", "org/joml/Matrix3x2fStack")), out)

        val negProj = tempDir.resolve("aw-neg")
        writeProject(negProj, "mappings loom.officialMojangMappings()", emptyMap())
        val badAw = negProj.resolve("src/main/resources/bad.accesswidener")
        badAw.writeText("accessWidener\tv2\tintermediary\naccessible\tclass\tnet/minecraft/class_123\n")
        val negRes = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.access-widener" }, negRes.refusals.toString())
        assertTrue(badAw.readText().contains("intermediary"), "Unsupported access widener must remain untouched on refusal")
    }

    @Test
    fun `ignores commented-out gradle property refs while still refusing active missing target deps`() {
        val proj = tempDir.resolve("commented-dep")
        writeProject(proj, "mappings loom.officialMojangMappings()", emptyMap())
        val bg = proj.resolve("build.gradle")
        bg.writeText(
            bg.readText().replace(
                "dependencies {",
                "dependencies {\n    //modApi \"me.shedaniel.cloth:cloth-config-fabric:\${project.cloth_version}\"\n    modImplementation \"com.terraformersmc:modmenu:\${project.modmenu_version}\""
            )
        )
        val gp = proj.resolve("gradle.properties")
        gp.writeText(gp.readText() + "cloth_version=15.0.140\nmodmenu_version=11.0.3\n")
        val res = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(emptySdkPair())).apply(proj)
        assertFalse(res.refusals.any { it.reason.contains("cloth_version") }, res.refusals.toString())
        assertTrue(res.refusals.any { it.reason.contains("modmenu_version") }, res.refusals.toString())
    }

    @Test
    fun `tiny v2 and proguard join resolves unambiguous members and fails closed on same-arity ambiguity`() {
        val dir = tempDir.resolve("tiny-join").also { Files.createDirectories(it) }
        fun writeTinyJar(path: Path, tinyContent: String): Path {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry("mappings/mappings.tiny"))
                jos.write(tinyContent.toByteArray())
                jos.closeEntry()
            }
            return path
        }
        val interJar = writeTinyJar(
            dir.resolve("intermediary-1.21.1.jar"),
            """
            tiny	2	0	official	intermediary
            c	aaa	net/minecraft/class_1
            	f	I	f1	field_1
            	m	(I)V	m1	method_1
            	m	(I)V	m2	method_2
            	m	(Ljava/lang/String;)V	m3	method_3
            """.trimIndent() + "\n"
        )
        val yarnJar = writeTinyJar(
            dir.resolve("yarn-1.21.1.jar"),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1	net/minecraft/foo/YarnWidget
            	f	I	field_1	YARN_CONST
            	m	(I)V	method_1	codec
            	m	(I)V	method_2	ambig
            	m	(Ljava/lang/String;)V	method_3	ambig
            """.trimIndent() + "\n"
        )
        val mojTxt = dir.resolve("mojang-client-mappings-1.21.1.txt")
        mojTxt.writeText(
            """
            net.minecraft.bar.OfficialWidget -> aaa:
                int OFFICIAL_CONST -> f1
                1:1:void persistent(int) -> m1
                2:2:void ambig(int) -> m2
                3:3:void renamedAmbig(java.lang.String) -> m3
            """.trimIndent() + "\n"
        )
        val m = Fabric2612Mappings.loadFromFiles(interJar, yarnJar, mojTxt)
        assertTrue(m.isLoaded)
        assertEquals("net.minecraft.bar.OfficialWidget", m.yarnToOfficialClass["net.minecraft.foo.YarnWidget"])
        assertEquals("OFFICIAL_CONST", m.lookupField("net.minecraft.foo.YarnWidget", "YARN_CONST") { emptyList() })
        assertEquals("persistent", m.lookupMethod("net.minecraft.foo.YarnWidget", "codec", 1) { emptyList() })
        // Same-arity overload conflict (one keeps "ambig", one renames to "renamedAmbig") MUST fail closed!
        assertEquals(null, m.lookupMethod("net.minecraft.foo.YarnWidget", "ambig", 1) { emptyList() })
        // Type-directed overload disambiguation resolves unambiguously when arg types are known
        assertEquals("ambig", m.lookupMethod("net.minecraft.foo.YarnWidget", "ambig", 1, { emptyList() }, listOf("int")))
        assertEquals("renamedAmbig", m.lookupMethod("net.minecraft.foo.YarnWidget", "ambig", 1, { emptyList() }, listOf("java.lang.String")))
        // Exact descriptor lookup still resolves unambiguously
        assertEquals("renamedAmbig", m.lookupMethodExact("net/minecraft/foo/YarnWidget", "ambig", "(Ljava/lang/String;)V"))
        // Field type lookup works from Tiny v2 descriptors
        assertEquals("int", m.lookupFieldType("net.minecraft.foo.YarnWidget", "YARN_CONST") { emptyList() })
    }

    @Test
    fun `migrates world chunk height item use registry setId and refuses non-lossless pass stack swap`() {
        val proj = tempDir.resolve("world-item-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/DemoMod.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.world.level.ChunkPos;
                    public class DemoMod {
                        public static final String MODID = "demo";
                        public static final DemoItem DEMO_ITEM = new DemoItem();
                        public void init(ServerLevel level, BlockPos pos) {
                            Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MODID, "demo"), DEMO_ITEM);
                            boolean gen = level.getServer().getWorldData().worldGenOptions().generateStructures();
                            int minY = level.getMinBuildHeight();
                            int maxY = level.getMaxBuildHeight();
                            ChunkPos cp = new ChunkPos(pos);
                            ChunkPos cp2 = new ChunkPos(0L);
                            int sum = cp.x + cp.z + cp2.x + minY + maxY + (gen ? 1 : 0);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoItem.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.InteractionResultHolder;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Level;
                    public class DemoItem extends Item {
                        public DemoItem() {
                            super(new Properties().stacksTo(1));
                        }
                        @Override
                        public InteractionResultHolder<ItemStack> use(Level world, Player player, InteractionHand hand) {
                            if (world.isClientSide) {
                                return InteractionResultHolder.pass(player.getItemInHand(hand));
                            }
                            return InteractionResultHolder.success(player.getItemInHand(hand));
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedPos.java" to """
                    package com.synth.demo;
                    public class UnrelatedPos {
                        public int x;
                        public int z;
                        public boolean isClientSide;
                        public int getMinBuildHeight() { return 0; }
                        public int read(UnrelatedPos p) { return p.x + p.z + (p.isClientSide ? 1 : 0) + p.getMinBuildHeight(); }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val res = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())

        val modSrc = proj.resolve("src/main/java/com/synth/demo/DemoMod.java").readText()
        assertTrue(modSrc.contains("level.getServer().getWorldGenSettings().options().generateStructures()"), modSrc)
        assertTrue(modSrc.contains("level.getMinY()"), modSrc)
        assertTrue(modSrc.contains("(level.getMaxY() + 1)"), modSrc)
        assertTrue(modSrc.contains("ChunkPos.containing(pos)"), modSrc)
        assertTrue(modSrc.contains("ChunkPos.unpack(0L)"), modSrc)
        assertTrue(modSrc.contains("cp.x() + cp.z() + cp2.x()"), modSrc)

        val itemSrc = proj.resolve("src/main/java/com/synth/demo/DemoItem.java").readText()
        assertTrue(itemSrc.contains(".setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, net.minecraft.resources.Identifier.fromNamespaceAndPath(com.synth.demo.DemoMod.MODID, \"demo\")))"), itemSrc)
        assertTrue(itemSrc.contains("public InteractionResult use(Level world, Player player, InteractionHand hand)"), itemSrc)
        assertTrue(itemSrc.contains("if (world.isClientSide())"), itemSrc)
        assertTrue(itemSrc.contains("return InteractionResult.PASS;"), itemSrc)
        assertTrue(itemSrc.contains("world.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER"), itemSrc)
        assertFalse(itemSrc.contains("InteractionResultHolder"), itemSrc)

        val unrelSrc = proj.resolve("src/main/java/com/synth/demo/UnrelatedPos.java").readText()
        assertTrue(unrelSrc.contains("p.x + p.z + (p.isClientSide ? 1 : 0) + p.getMinBuildHeight()"), unrelSrc)

        // Negative: pass(transformedStack) MUST fail closed with NON_LOSSLESS_FEATURE refusal
        val negProj = tempDir.resolve("world-item-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadPassItem.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.InteractionResultHolder;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Level;
                    public class BadPassItem extends Item {
                        public BadPassItem(Properties p) { super(p); }
                        @Override
                        public InteractionResultHolder<ItemStack> use(Level world, Player player, InteractionHand hand) {
                            return InteractionResultHolder.pass(ItemStack.EMPTY);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.item-use-interaction-result" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates screen input events selection list gui draw compat item properties and client item json with fail-closed guards`() {
        val proj = tempDir.resolve("client-ui-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/DemoScreen.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.client.renderer.RenderType;
                    import net.minecraft.network.chat.Component;
                    public class DemoScreen extends Screen {
                        protected DemoScreen(Component title) { super(title); }
                        @Override
                        public boolean keyPressed(int key, int scan, int mods) {
                            return super.keyPressed(key, scan, mods);
                        }
                        @Override
                        public boolean charTyped(char ch, int mods) {
                            boolean ret = super.charTyped(ch, mods);
                            return ret && ch != 'x';
                        }
                        public int paint(GuiGraphics g, Font f) {
                            g.drawCenteredString(f, "hi", 10, 10, 0xFFFFFF);
                            g.fill(RenderType.guiTextHighlight(), 0, 0, 5, 5, -1);
                            return g.drawString(f, "adv", 1, 2, 0xFFFFFF);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoList.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.components.ObjectSelectionList;
                    import net.minecraft.network.chat.Component;
                    public class DemoList extends ObjectSelectionList<DemoList.Row> {
                        public DemoList(Minecraft mc) { super(mc, 100, 100, 10, 20); }
                        @Override
                        protected int getDefaultScrollbarPosition() { return getX() + getWidth(); }
                        @Override
                        protected boolean isSelectedItem(int i) { return false; }
                        public int metrics() {
                            Row r = getEntry(0);
                            return itemHeight + getMaxScroll() + (int) getScrollAmount() + getScrollbarPosition() + getMaxPosition() + (r == null ? 0 : 1);
                        }
                        public static class Row extends ObjectSelectionList.Entry<Row> {
                            @Override
                            public void render(GuiGraphics g, int idx, int top, int left, int w, int h, int mx, int my, boolean hov, float pt) {
                                g.fill(left, top, left + w, top + h, -1);
                            }
                            @Override
                            public Component getNarration() { return Component.empty(); }
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoClient.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.multiplayer.ClientLevel;
                    import net.minecraft.client.renderer.item.ClampedItemPropertyFunction;
                    import net.minecraft.client.renderer.item.ItemProperties;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.entity.LivingEntity;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.item.ItemStack;
                    public class DemoClient {
                        public void reg(Item item) {
                            ItemProperties.register(item, ResourceLocation.fromNamespaceAndPath("demo", "angle"), new ClampedItemPropertyFunction() {
                                @Override
                                public float unclampedCall(ItemStack stack, ClientLevel world, LivingEntity entity, int seed) {
                                    if (entity == null && !stack.isFramed()) return 0.0F;
                                    return stack.getFrame() != null ? 0.5F : 1.0F;
                                }
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val modelDir = proj.resolve("src/main/resources/assets/demo/models/item").also { Files.createDirectories(it) }
        modelDir.resolve("compass.json").writeText(
            """{"parent":"item/generated","overrides":[{"predicate":{"demo:angle":0.0},"model":"demo:item/compass_0"},{"predicate":{"demo:angle":0.5},"model":"demo:item/compass_1"}]}"""
        )
        modelDir.resolve("compass_0.json").writeText("""{"parent":"item/generated"}""")
        modelDir.resolve("compass_1.json").writeText("""{"parent":"item/generated"}""")

        val sdkCtx = Fabric2612SdkContext(null)
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val scr = proj.resolve("src/main/java/com/synth/demo/DemoScreen.java").readText()
        assertTrue(scr.contains("public boolean keyPressed(net.minecraft.client.input.KeyEvent"), scr)
        assertTrue(scr.contains("public boolean charTyped(net.minecraft.client.input.CharacterEvent"), scr)
        assertTrue(scr.contains("g.centeredText(f, \"hi\""), scr)
        assertTrue(scr.contains("g.fill(RenderPipelines.GUI_TEXT_HIGHLIGHT,"), scr)
        assertTrue(scr.contains("GuiDrawCompat.drawString(g, f, \"adv\""), scr)
        assertFalse(scr.contains("import net.minecraft.client.renderer.RenderType"), scr)

        val lst = proj.resolve("src/main/java/com/synth/demo/DemoList.java").readText()
        assertTrue(lst.contains("protected int scrollBarX()"), lst)
        assertTrue(lst.contains("children().get(0)"), lst)
        assertTrue(lst.contains("defaultEntryHeight + maxScrollAmount() + (int) scrollAmount() + scrollBarX() + (contentHeight() - 4)"), lst)
        assertTrue(lst.contains("public void extractContent(net.minecraft.client.gui.GuiGraphicsExtractor"), lst)

        val cli = proj.resolve("src/main/java/com/synth/demo/DemoClient.java").readText()
        assertTrue(cli.contains("LegacyItemVisuals.registerProperty("), cli)
        assertTrue(cli.contains("LegacyItemVisuals.legacyFrame(stack)"), cli)
        assertTrue(cli.contains("Mth.clamp("), cli)
        assertFalse(cli.contains("ItemProperties"), cli)

        val itemsDef = proj.resolve("src/main/resources/assets/demo/items/compass.json")
        assertTrue(Files.exists(itemsDef))
        val defTxt = itemsDef.readText()
        assertTrue(defTxt.contains("minecraft:range_dispatch"), defTxt)
        assertTrue(defTxt.contains("demo:modporter_legacy_property"), defTxt)
        assertFalse(Files.exists(proj.resolve("src/main/resources/assets/demo/items/compass_0.json")))
        assertFalse(modelDir.resolve("compass.json").readText().contains("\"overrides\""))

        // Negative: charTyped reading modifier parameter outside super.charTyped MUST fail closed
        val negProj = tempDir.resolve("client-ui-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadCharScreen.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.network.chat.Component;
                    public class BadCharScreen extends Screen {
                        protected BadCharScreen(Component t) { super(t); }
                        @Override
                        public boolean charTyped(char ch, int mods) {
                            return mods != 0;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.screen-input-events" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates negated isClientSide registry server player abstractButton and sectionPos rules with fail-closed guards`() {
        val proj = tempDir.resolve("m3-world-reg-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/M3Rules.java" to """
                    package com.synth.demo;
                    import java.util.Map;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.SectionPos;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.ChunkPos;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.storage.LevelData;
                    public class M3Rules {
                        public int run(Level world, ServerPlayer sp, Entity ent, MinecraftServer srv, LevelData ld, ChunkPos cp, ResourceKey<Object> rk, ResourceLocation id, Map.Entry<ResourceKey<Object>, Object> entry) {
                            if (!world.isClientSide) {
                                int negX = -cp.x;
                                Registry<Object> reg = world.registryAccess().registryOrThrow(Registries.BIOME);
                                Object v1 = reg.get(id);
                                Object v2 = BuiltInRegistries.ITEM.get(ResourceLocation.parse("minecraft:stone"));
                                Object h1 = reg.getHolder(rk);
                                Object v3 = reg.getOrThrow(rk);
                                Object h2 = reg.getHolderOrThrow(rk);
                                Object tags = reg.getTagNames();
                                Object els = reg.holders();
                                Object opt = world.registryAccess().registry(Registries.BIOME);
                                Object d1 = world.dimension().location();
                                Object d2 = entry.getKey().location();
                                MinecraftServer s1 = ent.getServer();
                                ServerLevel sl = sp.serverLevel();
                                boolean op = srv.getPlayerList().isOp(sp.getGameProfile());
                                BlockPos p1 = world.getSharedSpawnPos();
                                BlockPos p2 = ld.getSpawnPos();
                                float ang = ld.getSpawnAngle();
                                ent.moveTo(1.0, 2.0, 3.0);
                                int sc = SectionPos.getSectionCoord(16);
                                ServerPlayNetworking.registerGlobalReceiver(null, (payload, ctx) -> {
                                    ctx.player().getServer();
                                });
                                return negX + sc + (op && v1 != null && v2 != null && h1 != null && v3 != null && h2 != null && tags != null && els != null && opt != null && d1 != null && d2 != null && s1 != null && sl != null && p1 != null && p2 != null && ang >= 0 ? 1 : 0);
                            }
                            return 0;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/CustomButton.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.components.Button;
                    import net.minecraft.network.chat.Component;
                    public class CustomButton extends Button {
                        public CustomButton(int x, int y, int w, int h, Component msg, OnPress p) {
                            super(x, y, w, h, msg, p, DEFAULT_NARRATION);
                        }
                        @Override
                        protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            g.fill(0, 0, 10, 10, -1);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/CustomEditBox.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.components.EditBox;
                    import net.minecraft.network.chat.Component;
                    public class CustomEditBox extends EditBox {
                        public CustomEditBox(Font f, int x, int y, int w, int h, Component msg) {
                            super(f, x, y, w, h, msg);
                        }
                        @Override
                        public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
                            g.fill(0, 0, 10, 10, -1);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedApi.java" to """
                    package com.synth.demo;
                    public class UnrelatedApi {
                        public Object get(Object k) { return k; }
                        public String location() { return "local"; }
                        public void use(UnrelatedApi u, Object k) {
                            Object a = u.get(k);
                            String b = u.location();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())

        val m3Src = proj.resolve("src/main/java/com/synth/demo/M3Rules.java").readText()
        assertTrue(m3Src.contains("if (!world.isClientSide())"), m3Src)
        assertTrue(m3Src.contains("int negX = -cp.x();"), m3Src)
        assertTrue(m3Src.contains("world.registryAccess().lookupOrThrow(Registries.BIOME)"), m3Src)
        assertTrue(m3Src.contains("world.registryAccess().lookup(Registries.BIOME)"), m3Src)
        assertTrue(m3Src.contains("Object v1 = reg.getValue(id);"), m3Src)
        assertTrue(m3Src.contains("BuiltInRegistries.ITEM.getValue(Identifier.parse(\"minecraft:stone\"))"), m3Src)
        assertTrue(m3Src.contains("Object h1 = reg.get(rk);"), m3Src)
        assertTrue(m3Src.contains("Object v3 = reg.getValueOrThrow(rk);"), m3Src)
        assertTrue(m3Src.contains("Object h2 = reg.getOrThrow(rk);"), m3Src)
        assertTrue(m3Src.contains("reg.listTagIds()"), m3Src)
        assertTrue(m3Src.contains("reg.listElements()"), m3Src)
        assertTrue(m3Src.contains("world.dimension().identifier()"), m3Src)
        assertTrue(m3Src.contains("entry.getKey().identifier()"), m3Src)
        assertTrue(m3Src.contains("ent.level().getServer()"), m3Src)
        assertTrue(m3Src.contains("sp.level()"), m3Src)
        assertTrue(m3Src.contains("srv.getPlayerList().isOp(new net.minecraft.server.players.NameAndId(sp.getGameProfile()))"), m3Src)
        assertTrue(m3Src.contains("world.getRespawnData().pos()"), m3Src)
        assertTrue(m3Src.contains("ld.getRespawnData().pos()"), m3Src)
        assertTrue(m3Src.contains("ld.getRespawnData().yaw()"), m3Src)
        assertTrue(m3Src.contains("ent.snapTo(1.0, 2.0, 3.0)"), m3Src)
        assertTrue(m3Src.contains("SectionPos.blockToSectionCoord(16)"), m3Src)
        assertTrue(m3Src.contains("ctx.player().level().getServer()"), m3Src)

        val btnSrc = proj.resolve("src/main/java/com/synth/demo/CustomButton.java").readText()
        assertTrue(btnSrc.contains("protected void extractContents(GuiGraphicsExtractor g"), btnSrc)
        assertFalse(btnSrc.contains("extractWidgetRenderState"), btnSrc)

        val boxSrc = proj.resolve("src/main/java/com/synth/demo/CustomEditBox.java").readText()
        assertTrue(boxSrc.contains("public void extractWidgetRenderState(GuiGraphicsExtractor g"), boxSrc)

        val unrelSrc = proj.resolve("src/main/java/com/synth/demo/UnrelatedApi.java").readText()
        assertTrue(unrelSrc.contains("Object a = u.get(k);"), unrelSrc)
        assertTrue(unrelSrc.contains("String b = u.location();"), unrelSrc)

        // Negative: mutating isClientSide or ChunkPos.x++ MUST still fail closed!
        val negProj = tempDir.resolve("m3-world-reg-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadMut.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.ChunkPos;
                    import net.minecraft.world.level.Level;
                    public class BadMut {
                        public void bad(Level world, ChunkPos cp) {
                            world.isClientSide = true;
                            cp.x++;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.level-is-client-side" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.chunk-pos-record" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates Yarn TagKey stream lambda and Kotlin DSL build gradle kts`() {
        val proj = tempDir.resolve("m3-kts-yarn")
        Files.createDirectories(proj.resolve("src/main/java/com/synth/demo"))
        Files.createDirectories(proj.resolve("src/main/resources"))
        proj.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.21.1
            yarn_mappings=1.21.1+build.3
            loader_version=0.16.5
            fabric_version=0.105.0+1.21.1
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("fabric-loom") version "1.7-SNAPSHOT"
            }
            java {
                toolchain.languageVersion.set(JavaLanguageVersion.of(21))
            }
            tasks.withType<JavaCompile>().configureEach {
                options.release.set(21)
            }
            dependencies {
                minecraft("com.mojang:minecraft:1.21.1")
                mappings("net.fabricmc:yarn:1.21.1+build.3:v2")
                modImplementation("net.fabricmc:fabric-loader:0.16.5")
                modImplementation("net.fabricmc.fabric-api:fabric-api:0.105.0+1.21.1")
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"synthdemo","version":"1.0.0","depends":{"fabricloader":">=0.16.5","minecraft":"~1.21.1","java":">=21"}}"""
        )
        proj.resolve("src/main/java/com/synth/demo/TagCheck.java").writeText(
            """
            package com.synth.demo;
            import net.minecraft.registry.entry.RegistryEntry;
            import net.minecraft.util.Identifier;
            import net.minecraft.util.math.ChunkSectionPos;
            public class TagCheck {
                public boolean check(RegistryEntry<?> entry, Identifier target) {
                    int s = ChunkSectionPos.getSectionCoord(32);
                    return s > 0 && entry.streamTags().anyMatch(tag -> tag.id().equals(target));
                }
            }
            """.trimIndent()
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val yarnRes = Fabric2612YarnToOfficialPass(sdkCtx).apply(proj)
        assertTrue(yarnRes.refusals.isEmpty(), yarnRes.refusals.toString())
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val javaSrc = proj.resolve("src/main/java/com/synth/demo/TagCheck.java").readText()
        assertTrue(javaSrc.contains("SectionPos.blockToSectionCoord(32)"), javaSrc)
        assertTrue(javaSrc.contains("tag.location().equals(target)"), javaSrc)

        val kts = proj.resolve("build.gradle.kts").readText()
        assertTrue(kts.contains("""id("net.fabricmc.fabric-loom") version "1.17.21""""), kts)
        assertTrue(kts.contains("JavaLanguageVersion.of(25)"), kts)
        assertTrue(kts.contains("options.release.set(25)"), kts)
        assertFalse(kts.contains("mappings("), kts)
        assertFalse(kts.contains("modImplementation"), kts)
        assertTrue(kts.contains("""implementation("net.fabricmc:fabric-loader:0.16.5")"""), kts)
    }

    @Test
    fun `migrates ServerGamePacketListenerImpl teleport multi-line mappings settings loom java_version and fabric depends alias with fail-closed guards`() {
        val proj = tempDir.resolve("m3b-gradle-tp-pos")
        Files.createDirectories(proj.resolve("src/main/java/com/synth/demo"))
        Files.createDirectories(proj.resolve("src/main/resources"))
        proj.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.21.1
            loom_version=1.7-SNAPSHOT
            java_version=21
            game_version_range=>=1.21 <=1.21.1
            """.trimIndent() + "\n"
        )
        proj.resolve("settings.gradle.kts").writeText(
            """
            pluginManagement {
                plugins {
                    id ("fabric-loom") version settings["loom_version"]
                }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings loom.layered() {
                    it.officialMojangMappings {
                        setNameSyntheticMembers(false)
                    }
                    it.parchment("org.parchmentmc.data:parchment-1.21.1")
                }
                modLocalRuntime "com.terraformersmc:modmenu:11.0.2"
            }
            java {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            jar {
                sourceCompatibility = JavaVersion.VERSION_21
                targetCompatibility = JavaVersion.VERSION_21
            }
            publishMods {
                file = remapJar.archiveFile
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"synthdemo","version":"1.0.0","depends":{"fabricloader":">=0.16.5","fabric":"*","minecraft":"1.21.x","java":">=17"}}"""
        )
        proj.resolve("src/main/java/com/synth/demo/TpHelper.java").writeText(
            """
            package com.synth.demo;
            import java.util.Collections;
            import net.minecraft.server.level.ServerPlayer;
            public class TpHelper {
                public void tp(ServerPlayer player, double x, double y, double z) {
                    player.connection.teleport(x, y, z, player.getYRot(), player.getXRot(), Collections.emptySet());
                }
            }
            """.trimIndent()
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val tpSrc = proj.resolve("src/main/java/com/synth/demo/TpHelper.java").readText()
        assertTrue(tpSrc.contains("player.connection.teleport(x, y, z, player.getYRot(), player.getXRot());"), tpSrc)

        val props = proj.resolve("gradle.properties").readText()
        assertTrue(props.contains("loom_version=1.17.21"), props)
        assertTrue(props.contains("java_version=25"), props)
        assertTrue(props.contains("game_version_range=>=26.1.2"), props)

        val settings = proj.resolve("settings.gradle.kts").readText()
        assertTrue(settings.contains("""id ("net.fabricmc.fabric-loom")"""), settings)

        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("id 'net.fabricmc.fabric-loom'"), bg)
        assertFalse(bg.contains("parchment"), bg)
        assertFalse(bg.contains("officialMojangMappings"), bg)
        assertTrue(bg.contains("runtimeOnly \"com.terraformersmc:modmenu:11.0.2\""), bg)
        assertTrue(bg.contains("    sourceCompatibility = JavaVersion.VERSION_25"), bg)
        assertTrue(bg.contains("    project.java.sourceCompatibility = JavaVersion.VERSION_25"), bg)
        assertTrue(bg.contains("file = jar.archiveFile"), bg)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"fabric-api\": \"*\""), fmj)
        assertFalse(fmj.contains("\"fabric\":"), fmj)
        assertTrue(fmj.contains("\"minecraft\": \"~26.1.2\""), fmj)
        assertTrue(fmj.contains("\"java\": \">=25\""), fmj)

        // Negative: non-empty relative teleport set MUST fail closed
        val negProj = tempDir.resolve("m3b-tp-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadTp.java" to """
                    package com.synth.demo;
                    import java.util.Set;
                    import net.minecraft.server.level.ServerPlayer;
                    public class BadTp {
                        public void tp(ServerPlayer player, Set rel) {
                            player.connection.teleport(1, 2, 3, 0f, 0f, rel);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.server-and-player-api" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `type-checked hierarchy overload lookup skips incompatible subclass overload and resolves superclass method`() {
        val mappings = Fabric2612Mappings(
            yarnToOfficialClass = emptyMap(),
            yarnToOfficialClassInternal = emptyMap(),
            yarnToOfficialFieldByOwner = emptyMap(),
            yarnToOfficialFieldByOwnerDesc = emptyMap(),
            yarnToOfficialMethodByOwnerArity = mapOf(
                Triple("net.minecraft.server.network.ServerPlayerEntity", "setOnGround", 1) to "setKnownMovement",
                Triple("net.minecraft.entity.Entity", "setOnGround", 1) to "setOnGround",
            ),
            yarnToOfficialMethodByOwnerDesc = emptyMap(),
            yarnMethodOverloadsByOwnerArity = mapOf(
                Triple("net.minecraft.server.network.ServerPlayerEntity", "setOnGround", 1) to listOf(listOf("net.minecraft.util.math.Vec3d") to "setKnownMovement"),
                Triple("net.minecraft.entity.Entity", "setOnGround", 1) to listOf(listOf("boolean") to "setOnGround"),
            ),
        )
        val parents: (String) -> Iterable<String> = {
            if (it == "net.minecraft.server.network.ServerPlayerEntity") listOf("net.minecraft.entity.Entity") else emptyList()
        }
        assertEquals("setOnGround", mappings.lookupMethod("net.minecraft.server.network.ServerPlayerEntity", "setOnGround", 1, parents, listOf("boolean")))
        assertEquals("setKnownMovement", mappings.lookupMethod("net.minecraft.server.network.ServerPlayerEntity", "setOnGround", 1, parents, listOf("net.minecraft.util.math.Vec3d")))
        // Type variable & null args match unique reference-typed overload without false rejection
        assertEquals("setKnownMovement", mappings.lookupMethod("net.minecraft.server.network.ServerPlayerEntity", "setOnGround", 1, parents, listOf("<typevar>:T")))
        assertEquals("setKnownMovement", mappings.lookupMethod("net.minecraft.server.network.ServerPlayerEntity", "setOnGround", 1, parents, listOf("<null>")))
    }

    @Test
    fun `remaps Yarn Mixin targets descriptors and polymorphic selection list entry subclasses cleanly`() {
        val mappings = Fabric2612Mappings(
            yarnToOfficialClass = mapOf(
                "net.minecraft.server.MinecraftServer" to "net.minecraft.server.MinecraftServer",
                "net.minecraft.client.gui.DrawContext" to "net.minecraft.client.gui.GuiGraphics",
                "net.minecraft.client.font.TextRenderer" to "net.minecraft.client.gui.Font",
                "net.minecraft.client.MinecraftClient" to "net.minecraft.client.Minecraft",
                "net.minecraft.client.gui.hud.InGameHud" to "net.minecraft.client.gui.Gui",
            ),
            yarnToOfficialClassInternal = mapOf(
                "net/minecraft/server/MinecraftServer" to "net/minecraft/server/MinecraftServer",
                "net/minecraft/client/gui/DrawContext" to "net/minecraft/client/gui/GuiGraphics",
                "net/minecraft/client/font/TextRenderer" to "net/minecraft/client/gui/Font",
                "net/minecraft/client/MinecraftClient" to "net/minecraft/client/Minecraft",
                "net/minecraft/client/gui/hud/InGameHud" to "net/minecraft/client/gui/Gui",
            ),
            yarnToOfficialFieldByOwner = mapOf(
                ("net.minecraft.client.MinecraftClient" to "inGameHud") to "gui",
            ),
            yarnToOfficialFieldByOwnerDesc = mapOf(
                Triple("net/minecraft/client/MinecraftClient", "inGameHud", "Lnet/minecraft/client/gui/hud/InGameHud;") to "gui",
            ),
            yarnToOfficialMethodByOwnerArity = mapOf(
                Triple("net.minecraft.server.MinecraftServer", "tick", 1) to "tickServer",
                Triple("net.minecraft.server.MinecraftServer", "ambig", 1) to "fooA",
                Triple("net.minecraft.server.MinecraftServer", "ambig", 2) to "fooB",
            ),
            yarnToOfficialMethodByOwnerDesc = mapOf(
                Triple("net/minecraft/server/MinecraftServer", "tick", "(Ljava/util/function/BooleanSupplier;)V") to "tickServer",
                Triple("net/minecraft/client/gui/DrawContext", "drawTextWithShadow", "(Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;II)I") to "drawString",
            ),
        )
        val noParents: (String) -> Iterable<String> = { emptyList() }
        assertEquals(
            "tickServer(Ljava/util/function/BooleanSupplier;)V",
            mappings.remapMixinTargetString("tick(Ljava/util/function/BooleanSupplier;)V", setOf("net.minecraft.server.MinecraftServer"), false, true, noParents),
        )
        assertEquals(
            "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Ljava/lang/String;II)I",
            mappings.remapMixinTargetString("Lnet/minecraft/client/gui/DrawContext;drawTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;II)I", setOf("net.minecraft.server.MinecraftServer"), false, false, noParents),
        )
        assertEquals(
            "Lnet/minecraft/client/Minecraft;gui:Lnet/minecraft/client/gui/Gui;",
            mappings.remapMixinTargetString("Lnet/minecraft/client/MinecraftClient;inGameHud:Lnet/minecraft/client/gui/hud/InGameHud;", setOf("net.minecraft.client.MinecraftClient"), false, false, noParents),
        )
        assertEquals("gui", mappings.remapMixinTargetString("inGameHud", setOf("net.minecraft.client.MinecraftClient"), true, false, noParents))
        assertEquals("tickServer", mappings.remapMixinTargetString("tick", setOf("net.minecraft.server.MinecraftServer"), false, true, noParents))
        assertEquals("HEAD", mappings.remapMixinTargetString("HEAD", setOf("net.minecraft.server.MinecraftServer"), false, true, noParents))
        // Ambiguous bare method across arities fails closed (unchanged)
        assertEquals("ambig", mappings.remapMixinTargetString("ambig", setOf("net.minecraft.server.MinecraftServer"), false, true, noParents))

        // Polymorphic selection list entry subclass forwarding index to super.render must NOT be refused
        val proj = tempDir.resolve("poly-entry-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BaseEntry.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.components.ObjectSelectionList;
                    import net.minecraft.network.chat.Component;
                    public class BaseEntry extends ObjectSelectionList.Entry<BaseEntry> {
                        @Override
                        public void render(GuiGraphics g, int index, int top, int left, int w, int h, int mx, int my, boolean hov, float pt) {
                            g.fill(left, top, left + w, top + h, -1);
                        }
                        @Override
                        public Component getNarration() { return Component.empty(); }
                    }
                """.trimIndent(),
                "com/synth/demo/SubEntry.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.GuiGraphics;
                    public class SubEntry extends BaseEntry {
                        @Override
                        public void render(GuiGraphics g, int index, int top, int left, int w, int h, int mx, int my, boolean hov, float pt) {
                            super.render(g, index, top, left, w, h, mx, my, hov, pt);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val baseSrc = proj.resolve("src/main/java/com/synth/demo/BaseEntry.java").readText()
        val subSrc = proj.resolve("src/main/java/com/synth/demo/SubEntry.java").readText()
        assertTrue(baseSrc.contains("public void extractContent("), baseSrc)
        assertFalse(subSrc.contains("extractContent"), subSrc)
        assertTrue(subSrc.contains("@Override"), subSrc)
    }

    @Test
    fun `migrates 1_21_1 vanilla recipe JSON ingredients to 26_1_2 HolderSet strings and fails closed on mixed tag arrays`() {
        val proj = tempDir.resolve("recipe-json-pos")
        writeProject(proj, "mappings loom.officialMojangMappings()", emptyMap())
        val recDir = proj.resolve("src/main/resources/data/demo/recipe").also { Files.createDirectories(it) }
        recDir.resolve("shaped.json").writeText(
            """{"type":"crafting_shaped","pattern":["SLS","LCL","SLS"],"key":{"S":{"tag":"saplings"},"L":{"tag":"minecraft:logs"},"C":{"item":"minecraft:compass"}},"result":{"id":"demo:compass"}}"""
        )
        recDir.resolve("shapeless.json").writeText(
            """{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"demo:compass"},{"item":"minecraft:chain"},[{"item":"minecraft:stick"},{"item":"minecraft:blaze_rod"}]],"result":{"id":"demo:compass"}}"""
        )
        recDir.resolve("smelt.json").writeText(
            """{"type":"minecraft:smelting","ingredient":{"item":"minecraft:cobblestone"},"result":{"id":"minecraft:stone"}}"""
        )

        val res = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())

        val shaped = recDir.resolve("shaped.json").readText()
        assertTrue(shaped.contains("\"#minecraft:saplings\""), shaped)
        assertTrue(shaped.contains("\"#minecraft:logs\""), shaped)
        assertTrue(shaped.contains("\"minecraft:compass\""), shaped)
        assertFalse(shaped.contains("\"tag\""), shaped)
        assertFalse(shaped.contains("\"item\""), shaped)

        val shapeless = recDir.resolve("shapeless.json").readText()
        assertTrue(shapeless.contains("\"demo:compass\""), shapeless)
        assertTrue(shapeless.contains("\"minecraft:iron_chain\""), shapeless)
        assertTrue(shapeless.contains("\"minecraft:stick\""), shapeless)
        assertTrue(shapeless.contains("\"minecraft:blaze_rod\""), shapeless)

        val smelt = recDir.resolve("smelt.json").readText()
        assertTrue(smelt.contains("\"ingredient\": \"minecraft:cobblestone\""), smelt)

        // Negative: multi-entry array containing a tag MUST fail closed with NON_LOSSLESS_FEATURE refusal
        val negProj = tempDir.resolve("recipe-json-neg")
        writeProject(negProj, "mappings loom.officialMojangMappings()", emptyMap())
        val negRecDir = negProj.resolve("src/main/resources/data/demo/recipe").also { Files.createDirectories(it) }
        negRecDir.resolve("mixed.json").writeText(
            """{"type":"minecraft:crafting_shapeless","ingredients":[[{"tag":"minecraft:logs"},{"item":"minecraft:stick"}]],"result":{"id":"demo:out"}}"""
        )
        val negRes = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.recipe-json" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates Yarn MethodReferenceExpr wildcard imports MC 26_1_2 class moves and interpolated defaultRefmapName blocks`() {
        val proj = tempDir.resolve("m4-core-pos")
        writeProject(
            proj,
            """
            mappings "net.fabricmc:yarn:1.21.1+build.3:v2"
            """.trimIndent(),
            mapOf(
                "com/synth/demo/M4Yarn.java" to """
                    package com.synth.demo;
                    import java.util.function.ToIntFunction;
                    import net.minecraft.item.*;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.world.entity.EntityType;
                    import net.minecraft.world.level.block.BushBlock;
                    import net.minecraft.world.entity.npc.VillagerType;
                    import net.minecraft.world.entity.animal.AbstractGolem;
                    import net.minecraft.world.entity.vehicle.AbstractMinecart;
                    import net.minecraft.world.entity.MobSpawnType;
                    import net.minecraft.advancements.critereon.ItemPredicate;
                    public class M4Yarn {
                        public int rawId(EntityType<?> t) {
                            ToIntFunction<EntityType<?>> fn = Registries.ENTITY_TYPE::getRawId;
                            return fn.applyAsInt(t) + Registries.ENTITY_TYPE.getRawId(t);
                        }
                        public Object refs(Item it, ItemStack st, BushBlock b, VillagerType vt, AbstractGolem g, AbstractMinecart m, MobSpawnType mt, ItemPredicate ip) {
                            return it != null && st != null && b != null && vt != null && g != null && m != null && mt != null ? ip : null;
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.10-SNAPSHOT'
            }
            dependencies {
                minecraft "com.mojang:minecraft:1.21.1"
                mappings "net.fabricmc:yarn:1.21.1+build.3:v2"
                modCompileOnlyApi "mezz.jei:jei-1.21.1-common-api:19.0.0"
            }
            loom {
                mixin {
                    defaultRefmapName = "${'$'}{project.mod_id}.refmap.json"
                }
                accessWidenerPath = file("src/main/resources/${'$'}{project.mod_id}.accesswidener")
            }
            """.trimIndent() + "\n"
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val yarnRes = Fabric2612YarnToOfficialPass(sdkCtx).apply(proj)
        assertTrue(yarnRes.refusals.isEmpty(), yarnRes.refusals.toString())
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val src = proj.resolve("src/main/java/com/synth/demo/M4Yarn.java").readText()
        assertTrue(src.contains("::getId"), src)
        assertTrue(src.contains(".getId(t)"), src)
        assertFalse(src.contains("import net.minecraft.item.*;"), src)
        assertTrue(src.contains("import net.minecraft.world.item.Item;"), src)
        assertTrue(src.contains("import net.minecraft.world.item.ItemStack;"), src)
        assertTrue(src.contains("import net.minecraft.world.level.block.VegetationBlock;"), src)
        assertTrue(src.contains("import net.minecraft.world.entity.npc.villager.VillagerType;"), src)
        assertTrue(src.contains("import net.minecraft.world.entity.animal.golem.AbstractGolem;"), src)
        assertTrue(src.contains("import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;"), src)
        assertTrue(src.contains("import net.minecraft.world.entity.EntitySpawnReason;"), src)
        assertTrue(src.contains("import net.minecraft.advancements.criterion.ItemPredicate;"), src)

        val bg = proj.resolve("build.gradle").readText()
        assertFalse(bg.contains("defaultRefmapName"), bg)
        assertTrue(bg.contains("loom {"), bg)
        assertTrue(bg.contains("accessWidenerPath = file("), bg)
        assertTrue(bg.contains("compileOnlyApi"), bg)

        // Also verify wildcard nested type + buildSrc Gradle 9 + uploadFile = remapJar
        val proj2 = tempDir.resolve("m4-nested-wildcard")
        writeProject(
            proj2,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/WildNested.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.*;
                    public class WildNested {
                        public Util.OperatingSystem os() { return Util.getOperatingSystem(); }
                    }
                """.trimIndent(),
            ),
        )
        Files.createDirectories(proj2.resolve("buildSrc"))
        proj2.resolve("buildSrc/build.gradle").writeText("sourceCompatibility = JavaVersion.VERSION_17\ntargetCompatibility = JavaVersion.VERSION_17\n")
        proj2.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.7-SNAPSHOT' }
            dependencies { minecraft "com.mojang:minecraft:1.21.1" }
            modrinth { uploadFile = remapJar }
            """.trimIndent() + "\n"
        )
        val y2 = Fabric2612YarnToOfficialPass(Fabric2612SdkContext(null)).apply(proj2)
        assertTrue(y2.refusals.isEmpty(), y2.refusals.toString())
        val g2 = Fabric2612GradleAndResourcePass(Fabric2612SdkContext(null)).apply(proj2)
        assertTrue(g2.refusals.isEmpty(), g2.refusals.toString())
        val wnSrc = proj2.resolve("src/main/java/com/synth/demo/WildNested.java").readText()
        assertTrue(wnSrc.contains("Util.OS"), wnSrc)
        assertTrue(proj2.resolve("build.gradle").readText().contains("uploadFile = jar"))
        assertTrue(proj2.resolve("buildSrc/build.gradle").readText().contains("java.sourceCompatibility = JavaVersion.VERSION_17"))
    }

    @Test
    fun `migrates Player displayClientMessage ItemInteractionResult Block Settings targetJavaVersion and shadow plugin with fail-closed refusals`() {
        val proj = tempDir.resolve("m4-player-block-gradle")
        writeProject(
            proj,
            """mappings loom.officialMojangMappings()""",
            mapOf(
                "com/synth/demo/M4PlayerAndBlock.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    import net.minecraft.client.player.LocalPlayer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.ItemInteractionResult;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.phys.BlockHitResult;
                    public class M4PlayerAndBlock extends Block {
                        public M4PlayerAndBlock(Properties p) { super(p); }
                        public void notifyPlayers(ServerPlayNetworking.Context ctx, ServerPlayer sp, Player p, LocalPlayer lp, boolean dynamicFlag) {
                            ctx.player().displayClientMessage(Component.literal("srv"), false);
                            sp.displayClientMessage(Component.literal("dyn"), dynamicFlag);
                            p.displayClientMessage(Component.literal("bar"), true);
                            lp.displayClientMessage(Component.literal("chat"), false);
                        }
                        @Override
                        protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
                            if (stack.isEmpty()) return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
                            if (player.isCrouching()) return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
                            if (pos.getY() < 0) return ItemInteractionResult.CONSUME_PARTIAL;
                            if (pos.getX() < 0) return ItemInteractionResult.FAIL;
                            if (pos.getZ() < 0) return ItemInteractionResult.sidedSuccess(level.isClientSide);
                            return ItemInteractionResult.SUCCESS;
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.7-SNAPSHOT'
                id 'com.github.johnrengelman.shadow' version '7.1.0'
            }
            def targetJavaVersion = 21
            java {
                def jv = JavaVersion.toVersion(21)
            }
            """.trimIndent() + "\n"
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val src = proj.resolve("src/main/java/com/synth/demo/M4PlayerAndBlock.java").readText()
        assertTrue(src.contains("ctx.player().sendSystemMessage(Component.literal(\"srv\"), false)"), src)
        assertTrue(src.contains("sp.sendSystemMessage(Component.literal(\"dyn\"), dynamicFlag)"), src)
        assertTrue(src.contains("p.sendOverlayMessage(Component.literal(\"bar\"))"), src)
        assertTrue(src.contains("lp.sendSystemMessage(Component.literal(\"chat\"))"), src)
        assertFalse(src.contains("displayClientMessage"), src)
        assertTrue(src.contains("protected InteractionResult useItemOn("), src)
        assertTrue(src.contains("InteractionResult.TRY_WITH_EMPTY_HAND"), src)
        assertTrue(src.contains("InteractionResult.PASS"), src)
        assertTrue(src.contains("InteractionResult.CONSUME.withoutItem()"), src)
        assertTrue(src.contains("InteractionResult.FAIL"), src)
        assertTrue(src.contains("((level.isClientSide()) ? InteractionResult.SUCCESS : InteractionResult.CONSUME)"), src)
        assertTrue(src.contains("(level.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER)"), src)
        assertFalse(src.contains("ItemInteractionResult"), src)

        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("def targetJavaVersion = 25"), bg)
        assertTrue(bg.contains("JavaVersion.toVersion(25)"), bg)
        assertTrue(bg.contains("id 'com.gradleup.shadow' version '9.6.1'"), bg)

        // Inherited nested Yarn type: Block.Settings -> BlockBehaviour.Properties
        val yarnProj = tempDir.resolve("m4-block-settings")
        writeProject(
            yarnProj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/YarnBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.block.*;
                    public class YarnBlock {
                        public Block.Settings mk() { return Block.Settings.create(); }
                    }
                """.trimIndent(),
            ),
        )
        val yRes = Fabric2612YarnToOfficialPass(Fabric2612SdkContext(null)).apply(yarnProj)
        assertTrue(yRes.refusals.isEmpty(), yRes.refusals.toString())
        val ySrc = yarnProj.resolve("src/main/java/com/synth/demo/YarnBlock.java").readText()
        assertTrue(ySrc.contains("BlockBehaviour.Properties"), ySrc)

        // Negative fail-closed tests: dynamic overlay boolean on Player + unsupported ItemInteractionResult.result()
        val badProj = tempDir.resolve("m4-player-block-refusal")
        writeProject(
            badProj,
            """mappings loom.officialMojangMappings()""",
            mapOf(
                "com/synth/demo/BadCalls.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.ItemInteractionResult;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.phys.BlockHitResult;
                    public class BadCalls extends Block {
                        public BadCalls(Properties p) { super(p); }
                        public void badMsg(Player p, boolean dyn) {
                            p.displayClientMessage(Component.literal("x"), dyn);
                        }
                        @Override
                        protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
                            ItemInteractionResult r = ItemInteractionResult.CONSUME;
                            r.result();
                            return r;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val badRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(badProj)
        assertTrue(badRes.refusals.any { it.ruleId == "fabric.h2.item-interaction-result" && it.reason.contains("NON_LOSSLESS_FEATURE") }, badRes.refusals.toString())
    }

    @Test
    fun `migrates split client source set Fabric lifecycle events Level random addParticle DustParticleOptions Gradle 9 exec and archivesBaseName interpolation`() {
        val proj = tempDir.resolve("m4-split-lifecycle-particles")
        writeProject(
            proj,
            """mappings loom.officialMojangMappings()""",
            mapOf(
                "com/synth/demo/CommonParticles.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.particles.DustParticleOptions;
                    import net.minecraft.core.particles.ParticleTypes;
                    import net.minecraft.world.item.UseAnim;
                    import net.minecraft.world.level.Level;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
                    import org.apache.commons.logging.impl.WeakHashtable;
                    import org.joml.Vector3f;
                    public class CommonParticles {
                        public UseAnim anim() { return UseAnim.BOW; }
                        public void spawn(Level level) {
                            double y = level.random.nextDouble();
                            level.addParticle(new DustParticleOptions(new Vector3f(1f, 0.5f, 0f), 1.0f), true, 0, y, 0, 0, 0, 0);
                            level.addParticle(ParticleTypes.PORTAL, true, 0, y, 0, 0, -0.3, 0);
                            ServerTickEvents.END_WORLD_TICK.register(srvLevel -> {
                                srvLevel.random.nextInt();
                            });
                            ServerWorldEvents.LOAD.register((s, w) -> { w.random.nextInt(); });
                        }
                    }
                """.trimIndent(),
            ),
        )
        // Add split-environment src/client/java file!
        val clientFile = proj.resolve("src/client/java/com/synth/demo/SplitClient.java")
        Files.createDirectories(clientFile.parent)
        clientFile.writeText(
            """
            package com.synth.demo;
            import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
            import net.fabricmc.fabric.api.client.rendering.v1.EntityModelLayerRegistry;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.resources.ResourceLocation;
            public class SplitClient {
                public static final ResourceLocation TEX = ResourceLocation.fromNamespaceAndPath("demo", "tex");
                public int drawAndCount(GuiGraphics g) {
                    return g.drawString(null, "hi", 0, 0, 0xFFFFFF);
                }
                public void init() {
                    ClientTickEvents.END_WORLD_TICK.register(world -> {
                        world.random.nextDouble();
                    });
                    Object r = EntityModelLayerRegistry.class;
                }
            }
            """.trimIndent()
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.7-SNAPSHOT' }
            archivesBaseName = "demo"
            dependencies {
                minecraft "com.mojang:minecraft:1.21.1"
                modClientImplementation "com.terraformersmc:modmenu:11.0.0"
            }
            task publishCF {
                def f = file("${'$'}{project.buildDir}/libs/${'$'}{archivesBaseName}-${'$'}{version}.jar")
            }
            String gitTag() {
                exec {
                    commandLine 'git', 'describe'
                }
                return "0"
            }
            """.trimIndent() + "\n"
        )

        val sdkCtx = Fabric2612SdkContext(null)
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val common = proj.resolve("src/main/java/com/synth/demo/CommonParticles.java").readText()
        assertTrue(common.contains("ItemUseAnimation"), common)
        assertTrue(common.contains("ServerLevelEvents"), common)
        assertTrue(common.contains("ServerTickEvents.END_LEVEL_TICK"), common)
        assertTrue(common.contains("level.getRandom().nextDouble()"), common)
        assertTrue(common.contains("srvLevel.getRandom().nextInt()"), common)
        assertTrue(common.contains("w.getRandom().nextInt()"), common)
        assertTrue(common.contains("LegacyRenderColors.dust(new Vector3f(1f, 0.5f, 0f), 1.0f)"), common)
        assertTrue(common.contains("true, false, 0, y, 0"), common)
        assertFalse(common.contains("org.apache.commons.logging"), common)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacyRenderColors.java")))

        val client = clientFile.readText()
        assertTrue(client.contains("Identifier.fromNamespaceAndPath"), client)
        assertTrue(client.contains("ClientTickEvents.END_LEVEL_TICK"), client)
        assertTrue(client.contains("world.getRandom().nextDouble()"), client)
        assertTrue(client.contains("ModelLayerRegistry"), client)
        // Client-only generated helper MUST go to src/client/java in split-environment projects!
        assertTrue(Files.isRegularFile(proj.resolve("src/client/java/com/synth/demo/modporter_compat/GuiDrawCompat.java")))
        assertFalse(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/GuiDrawCompat.java")))

        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("clientImplementation"), bg)
        assertTrue(bg.contains("\${base.archivesName.get()}"), bg)
        assertTrue(bg.contains("project.services.get(org.gradle.process.ExecOperations).exec {"), bg)

        // Negative fail-closed test: assigning to Level.random must refuse
        val bad = tempDir.resolve("m4-level-random-write")
        writeProject(
            bad,
            """mappings loom.officialMojangMappings()""",
            mapOf(
                "com/synth/demo/BadRandom.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.Level;
                    public class BadRandom {
                        public void mut(Level l) { l.random = null; }
                    }
                """.trimIndent(),
            ),
        )
        val badRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(bad)
        assertTrue(badRes.refusals.any { it.ruleId == "fabric.h2.level-random-and-particles" && it.reason.contains("NON_LOSSLESS_FEATURE") }, badRes.refusals.toString())
    }

    @Test
    fun `migrates marker Accessor fields CompoundTag and ListTag 26_1_2 APIs and helper gradle exec scripts`() {
        val proj = tempDir.resolve("m4-accessor-nbt-gradle")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/ItemAgeAccessor.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.ItemEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(ItemEntity.class)
                    public interface ItemAgeAccessor {
                        @Accessor
                        int getItemAge();
                    }
                """.trimIndent(),
                "com/synth/demo/NbtHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.nbt.ListTag;
                    import net.minecraft.nbt.Tag;
                    public class NbtHelper {
                        public CompoundTag read(CompoundTag tag) {
                            if (tag.contains("sub", Tag.TAG_COMPOUND) && tag.contains("num", Tag.TAG_ANY_NUMERIC)) {
                                int n = tag.getInt("num");
                                String s = tag.getString("name");
                                boolean b = tag.getBoolean("flag");
                                ListTag list = tag.getList("items", Tag.TAG_COMPOUND);
                                CompoundTag first = list.getCompound(0);
                                int k = tag.getAllKeys().size();
                                return tag.getCompound("sub");
                            }
                            return new CompoundTag();
                        }
                    }
                """.trimIndent(),
            ),
        )
        Files.createDirectories(proj.resolve("gradle"))
        proj.resolve("gradle/helper.gradle").writeText("def runGit() {\n    exec {\n        commandLine 'git', 'log'\n    }\n}\n")

        val sdkCtx = Fabric2612SdkContext(null)
        val yRes = Fabric2612YarnToOfficialPass(sdkCtx).apply(proj)
        assertTrue(yRes.refusals.isEmpty(), yRes.refusals.toString())
        val aRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(aRes.refusals.isEmpty(), aRes.refusals.toString())
        val gRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(gRes.refusals.isEmpty(), gRes.refusals.toString())

        val acc = proj.resolve("src/main/java/com/synth/demo/ItemAgeAccessor.java").readText()
        assertTrue(acc.contains("@Accessor(\"age\")"), acc)

        val nbt = proj.resolve("src/main/java/com/synth/demo/NbtHelper.java").readText()
        assertTrue(nbt.contains("LegacyNbt.contains(tag, \"sub\", Tag.TAG_COMPOUND)"), nbt)
        assertTrue(nbt.contains("LegacyNbt.contains(tag, \"num\", 99)"), nbt)
        assertTrue(nbt.contains("tag.getIntOr(\"num\", 0)"), nbt)
        assertTrue(nbt.contains("tag.getStringOr(\"name\", \"\")"), nbt)
        assertTrue(nbt.contains("tag.getBooleanOr(\"flag\", false)"), nbt)
        assertTrue(nbt.contains("LegacyNbt.getList(tag, \"items\", Tag.TAG_COMPOUND)"), nbt)
        assertTrue(nbt.contains("list.getCompoundOrEmpty(0)"), nbt)
        assertTrue(nbt.contains("tag.keySet().size()"), nbt)
        assertTrue(nbt.contains("tag.getCompoundOrEmpty(\"sub\")"), nbt)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacyNbt.java")))

        val hf = proj.resolve("gradle/helper.gradle").readText()
        assertTrue(hf.contains("project.services.get(org.gradle.process.ExecOperations).exec {"), hf)

        // Fail-closed negative test: missing/invalid fabric.mod.json mod id MUST refuse instead of inventing "modporter" namespace
        val badNsProj = tempDir.resolve("m4-invalid-modid-visuals")
        writeProject(
            badNsProj,
            """mappings loom.officialMojangMappings()""",
            mapOf(
                "com/synth/demo/BadIdVisuals.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.renderer.item.ItemProperties;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.item.Item;
                    public class BadIdVisuals {
                        public void reg(Item item) {
                            ItemProperties.register(item, ResourceLocation.fromNamespaceAndPath("demo", "angle"), (s, l, e, seed) -> 0.5F);
                        }
                    }
                """.trimIndent(),
            ),
        )
        badNsProj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"INVALID_MOD_ID!","version":"1.0.0","depends":{"fabricloader":">=0.16.0","minecraft":"~1.21.1","java":">=21"}}"""
        )
        val ovModel = badNsProj.resolve("src/main/resources/assets/demo/models/item/my_compass.json")
        Files.createDirectories(ovModel.parent)
        ovModel.writeText("""{"parent":"item/generated","overrides":[{"predicate":{"angle":0.5},"model":"demo:item/my_compass_1"}]}""")

        val badSdk = Fabric2612SdkContext(null)
        val badApi = Fabric2612VanillaAndFabricApiPass(badSdk).apply(badNsProj)
        assertTrue(badApi.refusals.any { it.ruleId == "fabric.h2.item-model-properties" && it.reason.contains("NON_LOSSLESS_FEATURE") }, badApi.refusals.toString())
        assertTrue(badSdk.generatedJava(badNsProj).none { it.relPath.endsWith("LegacyItemVisuals.java") })

        val badGr = Fabric2612GradleAndResourcePass(badSdk).apply(badNsProj)
        assertTrue(badGr.refusals.any { it.ruleId == "fabric.h2.client-item-models" && it.reason.contains("NON_LOSSLESS_FEATURE") }, badGr.refusals.toString())
        assertFalse(Files.exists(badNsProj.resolve("src/main/resources/assets/demo/items/my_compass.json")))
    }

    @Test
    fun `prevents Accessor double remap migrates KeyBindingHelper KeyMapping Category and CurseGradle mainArtifact remapJar`() {
        val proj = tempDir.resolve("m4-accessor-keymap-curse")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/KeysClient.java" to """
                    package com.synth.demo;
                    import com.mojang.blaze3d.platform.InputConstants;
                    import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
                    import net.minecraft.client.KeyMapping;
                    public class KeysClient {
                        public static final KeyMapping UP = KeyBindingHelper.registerKeyBinding(
                            new KeyMapping("key.demo.up", InputConstants.Type.KEYSYM, 266, "category.demo.keys")
                        );
                        public Object cat() { return KeyMapping.CATEGORY_MOVEMENT; }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.7-SNAPSHOT' }
            dependencies { minecraft "com.mojang:minecraft:1.21.1" }
            curseforge { project { mainArtifact(remapJar) {} ; addArtifact(remapSourcesJar) } }
            """.trimIndent() + "\n"
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val keys = proj.resolve("src/main/java/com/synth/demo/KeysClient.java").readText()
        assertTrue(keys.contains("net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper"), keys)
        assertTrue(keys.contains("KeyMappingHelper.registerKeyMapping"), keys)
        assertTrue(keys.contains("LegacyKeyCategories.of(\"demo\", \"category.demo.keys\")"), keys)
        assertTrue(keys.contains("KeyMapping.Category.MOVEMENT"), keys)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacyKeyCategories.java")))

        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("mainArtifact(jar)"), bg)
        assertTrue(bg.contains("addArtifact(sourcesJar)"), bg)

        // Fail-closed negative test: invalid modId with new KeyMapping(..., String) refuses without fallback
        val badKeys = tempDir.resolve("m4-keymap-invalid-modid")
        writeProject(
            badKeys,
            """mappings loom.officialMojangMappings()""",
            mapOf(
                "com/synth/demo/BadKeys.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.KeyMapping;
                    public class BadKeys {
                        public KeyMapping k() { return new KeyMapping("key.x", 1, "cat.x"); }
                    }
                """.trimIndent(),
            ),
        )
        badKeys.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"BAD_ID!","version":"1.0.0"}"""
        )
        val badRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(badKeys)
        assertTrue(badRes.refusals.any { it.ruleId == "fabric.h2.key-mapping-api" && it.reason.contains("NON_LOSSLESS_FEATURE") }, badRes.refusals.toString())
    }

    @Test
    fun `migrates general Mixin Shadow fields tag JSON chain rename and Gradle 9 jcenter removal`() {
        val proj = tempDir.resolve("m5-shadow-tags-jcenter")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/DrawShadowMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.client.util.math.MatrixStack;
                    import org.spongepowered.asm.mixin.Final;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(DrawContext.class)
                    public class DrawShadowMixin {
                        @Shadow @Final private MatrixStack matrices;
                        private void shift(int dx, int dy) {
                            this.matrices.push();
                            this.matrices.translate(dx, dy, 0);
                            this.matrices.pop();
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("settings.gradle").writeText(
            "pluginManagement {\n    repositories {\n        jcenter()\n        mavenCentral()\n    }\n}\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'fabric-loom' version '1.7-SNAPSHOT' }\nrepositories { jcenter() }\ndependencies { minecraft \"com.mojang:minecraft:1.21.1\" }\n"
        )
        val tagFile = proj.resolve("src/main/resources/data/demo/tags/item/uncommon.json")
        Files.createDirectories(tagFile.parent)
        tagFile.writeText("""{"replace":false,"values":["minecraft:chain",{"id":"minecraft:chain","required":false},"minecraft:diamond"]}""")

        val sdkCtx = Fabric2612SdkContext(null)
        val yRes = Fabric2612YarnToOfficialPass(sdkCtx).apply(proj)
        assertTrue(yRes.refusals.isEmpty(), yRes.refusals.toString())
        val aRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(aRes.refusals.isEmpty(), aRes.refusals.toString())
        val gRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(gRes.refusals.isEmpty(), gRes.refusals.toString())

        val mixinSrc = proj.resolve("src/main/java/com/synth/demo/DrawShadowMixin.java").readText()
        assertTrue(mixinSrc.contains("Matrix3x2fStack pose;"), mixinSrc)
        assertTrue(mixinSrc.contains("this.pose.pushMatrix()"), mixinSrc)
        assertTrue(mixinSrc.contains("this.pose.translate(dx, dy)"), mixinSrc)
        assertTrue(mixinSrc.contains("this.pose.popMatrix()"), mixinSrc)

        val tagText = tagFile.readText()
        assertFalse(tagText.contains("\"minecraft:chain\""), tagText)
        assertTrue(tagText.contains("\"minecraft:iron_chain\""), tagText)
        assertTrue(tagText.contains("\"minecraft:diamond\""), tagText)

        val sg = proj.resolve("settings.gradle").readText()
        assertFalse(sg.contains("jcenter()"), sg)
        val bg = proj.resolve("build.gradle").readText()
        assertFalse(bg.contains("jcenter()"), bg)
        assertTrue(bg.contains("mavenCentral()"), bg)
    }

    @Test
    fun `migrates ResourcePackProfile create RelativeMovement and raw Ticket`() {
        val proj = tempDir.resolve("m6-pack-relative-ticket")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/PackHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.resource.*;
                    public class PackHelper {
                        public ResourcePackProfile make(Object info, Object sup, ResourceType type, Object pos) {
                            return ResourcePackProfile.create(info, sup, type, pos);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(sdkCtx).apply(proj).refusals.isEmpty())
        val packSrc = proj.resolve("src/main/java/com/synth/demo/PackHelper.java").readText()
        assertTrue(packSrc.contains("Pack.readMetaAndCreate(info, sup, type, pos)"), packSrc)
        assertTrue(packSrc.contains("import net.minecraft.server.packs.repository.Pack;"), packSrc)

        val offProj = tempDir.resolve("m6-relative-ticket-off")
        writeProject(
            offProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ServerGuard.java" to """
                    package com.synth.demo;
                    import java.util.Set;
                    import net.minecraft.network.RegistryFriendlyByteBuf;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.server.level.Ticket;
                    import net.minecraft.world.entity.RelativeMovement;
                    public class ServerGuard {
                        public ResourceLocation handle(Ticket<?> ticket, Set<RelativeMovement> rel, RegistryFriendlyByteBuf buf) {
                            ResourceLocation id = buf.readResourceLocation();
                            buf.writeResourceLocation(id);
                            return id;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val offRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(offProj)
        assertTrue(offRes.refusals.isEmpty(), offRes.refusals.toString())
        val guardSrc = offProj.resolve("src/main/java/com/synth/demo/ServerGuard.java").readText()
        assertTrue(guardSrc.contains("import net.minecraft.world.entity.Relative;"), guardSrc)
        assertTrue(guardSrc.contains("handle(Ticket ticket, Set<Relative> rel, RegistryFriendlyByteBuf buf)"), guardSrc)
        assertTrue(guardSrc.contains("buf.readIdentifier()"), guardSrc)
        assertTrue(guardSrc.contains("buf.writeIdentifier(id)"), guardSrc)
    }

    @Test
    fun `migrates SavedData Factory DimensionDataStorage with dedicated mixin config and fails closed on vanilla subclass or invalid modId`() {
        val proj = tempDir.resolve("m6-saved-data-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/WearSavedData.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.util.datafix.DataFixTypes;
                    import net.minecraft.world.level.saveddata.SavedData;
                    public final class WearSavedData extends SavedData {
                        public static WearSavedData get(ServerLevel level) {
                            return level.getDataStorage().computeIfAbsent(
                                new SavedData.Factory<>(WearSavedData::new, WearSavedData::load, DataFixTypes.LEVEL),
                                "demo_wear"
                            );
                        }
                        @Override
                        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
                            return tag;
                        }
                        private static WearSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
                            return new WearSavedData();
                        }
                    }
                """.trimIndent(),
            ),
        )
        Files.deleteIfExists(proj.resolve("src/main/resources/demo.mixins.json"))
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","depends":{"fabricloader":">=0.18.4"}}"""
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val aRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(aRes.refusals.isEmpty(), aRes.refusals.toString())
        val gRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(gRes.refusals.isEmpty(), gRes.refusals.toString())

        val src = proj.resolve("src/main/java/com/synth/demo/WearSavedData.java").readText()
        assertTrue(src.contains("extends LegacySavedData"), src)
        assertTrue(src.contains("LegacySavedDataStorage.computeIfAbsent(level.getDataStorage(), new LegacySavedData.Factory<>(WearSavedData::new, WearSavedData::load, DataFixTypes.LEVEL), \"demo_wear\")"), src)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacySavedData.java")))
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacySavedDataStorage.java")))
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/mixin/SavedDataStorageRegistriesAccessor.java")))
        val genCfg = proj.resolve("src/main/resources/demo.modporter-compat.mixins.json")
        assertTrue(Files.isRegularFile(genCfg), "Expected generated mixin config $genCfg")
        assertTrue(genCfg.readText().contains("SavedDataStorageRegistriesAccessor"), genCfg.readText())
        val fmjTxt = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmjTxt.contains("demo.modporter-compat.mixins.json"), fmjTxt)

        // Negative 1: extending vanilla MapItemSavedData must fail closed
        val negSub = tempDir.resolve("m6-saved-data-vanilla-sub")
        writeProject(
            negSub,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/CustomMapData.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
                    public class CustomMapData extends MapItemSavedData {}
                """.trimIndent(),
            ),
        )
        val negSubRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negSub)
        assertTrue(negSubRes.refusals.any { it.ruleId == "fabric.h2.saved-data-type" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negSubRes.refusals.toString())

        // Negative 2: invalid mod id must fail closed without inventing fallback namespace
        val negMod = tempDir.resolve("m6-saved-data-bad-modid")
        writeProject(
            negMod,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadIdData.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.HolderLookup;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.level.saveddata.SavedData;
                    public class BadIdData extends SavedData {
                        @Override public CompoundTag save(CompoundTag t, HolderLookup.Provider r) { return t; }
                    }
                """.trimIndent(),
            ),
        )
        negMod.resolve("src/main/resources/fabric.mod.json").writeText("""{"schemaVersion":1,"id":"INVALID!","version":"1.0.0"}""")
        val negModRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negMod)
        assertTrue(negModRes.refusals.any { it.ruleId == "fabric.h2.saved-data-type" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negModRes.refusals.toString())
    }

    @Test
    fun `migrates CamelModel createBodyLayer mixin and unused interaction CIR with fail-closed negative guards`() {
        val proj = tempDir.resolve("m6-camel-and-cir-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/CamelBumpMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.model.CamelModel;
                    import net.minecraft.client.model.geom.builders.CubeListBuilder;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(CamelModel.class)
                    public class CamelBumpMixin {
                        @Redirect(method = "createBodyLayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/model/geom/builders/CubeListBuilder;addBox(FFFFFF)Lnet/minecraft/client/model/geom/builders/CubeListBuilder;", ordinal = 1))
                        private static CubeListBuilder addHump(CubeListBuilder instance, float x, float y, float z, float dx, float dy, float dz) {
                            return instance.addBox(x, y, z, dx, dy, dz);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/SoundMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.InteractionResultHolder;
                    import net.minecraft.world.ItemInteractionResult;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.level.block.FlowerPotBlock;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(FlowerPotBlock.class)
                    public class SoundMixin {
                        @Inject(method = "useItemOn", at = @At("HEAD"))
                        private void onPot(CallbackInfoReturnable<ItemInteractionResult> cir) {
                            System.out.println("pot");
                        }
                        @Inject(method = "use", at = @At("HEAD"))
                        private void onUse(CallbackInfoReturnable<InteractionResultHolder<ItemStack>> cir) {
                            System.out.println("use");
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())

        val camelSrc = proj.resolve("src/main/java/com/synth/demo/CamelBumpMixin.java").readText()
        assertTrue(camelSrc.contains("import net.minecraft.client.model.animal.camel.AdultCamelModel;"), camelSrc)
        assertTrue(camelSrc.contains("@Mixin(AdultCamelModel.class)"), camelSrc)
        assertTrue(camelSrc.contains("method = \"createBodyMesh\""), camelSrc)

        val soundSrc = proj.resolve("src/main/java/com/synth/demo/SoundMixin.java").readText()
        assertTrue(soundSrc.contains("CallbackInfoReturnable<InteractionResult> cir"), soundSrc)
        assertFalse(soundSrc.contains("ItemInteractionResult"), soundSrc)
        assertFalse(soundSrc.contains("InteractionResultHolder"), soundSrc)

        // Negative 1: used CIR parameter MUST fail closed
        val negCir = tempDir.resolve("m6-cir-used-neg")
        writeProject(
            negCir,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadCirMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.ItemInteractionResult;
                    import net.minecraft.world.level.block.FlowerPotBlock;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(FlowerPotBlock.class)
                    public class BadCirMixin {
                        @Inject(method = "useItemOn", at = @At("HEAD"))
                        private void onPot(CallbackInfoReturnable<ItemInteractionResult> cir) {
                            cir.setReturnValue(ItemInteractionResult.CONSUME);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negCirRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negCir)
        assertTrue(negCirRes.refusals.any { it.ruleId == "fabric.h2.mixin-interaction-cir" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negCirRes.refusals.toString())

        // Negative 2: mixed CamelModel createBodyLayer + instance method MUST fail closed
        val negCamel = tempDir.resolve("m6-camel-mixed-neg")
        writeProject(
            negCamel,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/MixedCamelMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.model.CamelModel;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(CamelModel.class)
                    public class MixedCamelMixin {
                        @Inject(method = "createBodyLayer", at = @At("HEAD"))
                        private static void onBody(CallbackInfo ci) {}
                        @Inject(method = "setupAnim", at = @At("HEAD"))
                        private void onAnim(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val negCamelRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negCamel)
        assertTrue(negCamelRes.refusals.any { it.ruleId == "fabric.h2.model-mixin-moves" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negCamelRes.refusals.toString())
    }

    @Test
    fun `disambiguates overridden bare Mixin target using subclass declared method descriptors and fails closed on subclass conflict`() {
        val mappings = Fabric2612Mappings(
            yarnToOfficialClass = mapOf(
                "net.minecraft.entity.Entity" to "net.minecraft.world.entity.Entity",
                "net.minecraft.entity.passive.CamelEntity" to "net.minecraft.world.entity.animal.camel.Camel",
            ),
            yarnToOfficialClassInternal = mapOf(
                "net/minecraft/entity/Entity" to "net/minecraft/world/entity/Entity",
                "net/minecraft/entity/passive/CamelEntity" to "net/minecraft/world/entity/animal/camel/Camel",
            ),
            yarnToOfficialFieldByOwner = emptyMap(),
            yarnToOfficialFieldByOwnerDesc = emptyMap(),
            yarnToOfficialMethodByOwnerArity = mapOf(
                // Base class Entity has two 3-arg Yarn overloads named getPassengerAttachmentPos with different Official names -> AMBIGUOUS
                Triple("net.minecraft.entity.Entity", "getPassengerAttachmentPos", 3) to "\u0000AMBIGUOUS",
            ),
            yarnToOfficialMethodByOwnerDesc = mapOf(
                Triple("net/minecraft/entity/Entity", "getPassengerAttachmentPos", "(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/EntityDimensions;F)Lnet/minecraft/util/math/Vec3d;") to "getPassengerAttachmentPoint",
                Triple("net/minecraft/entity/Entity", "getPassengerAttachmentPos", "(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/EntityAttachments;)Lnet/minecraft/util/math/Vec3d;") to "getDefaultPassengerAttachmentPoint",
            ),
        )
        val parents = mapOf("net.minecraft.entity.passive.CamelEntity" to listOf("net.minecraft.entity.Entity"))
        // Positive: CamelEntity overrides ONLY the (Entity, EntityDimensions, float) overload -> resolves unambiguously
        val resolved = mappings.remapMixinTargetString(
            raw = "getPassengerAttachmentPos",
            mixinTargetsDot = setOf("net.minecraft.entity.passive.CamelEntity"),
            isAccessor = false,
            isMethodAttr = true,
            parentsOf = { parents[it].orEmpty() },
            declaredMethodDescsOf = { tgt, name ->
                if (tgt == "net.minecraft.entity.passive.CamelEntity" && name == "getPassengerAttachmentPos") {
                    listOf("(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/EntityDimensions;F)Lnet/minecraft/util/math/Vec3d;")
                } else emptyList()
            },
        )
        assertEquals("getPassengerAttachmentPoint", resolved)

        // Negative: when target itself declares BOTH conflicting overloads, fail closed (do not guess!)
        val ambiguous = mappings.remapMixinTargetString(
            raw = "getPassengerAttachmentPos",
            mixinTargetsDot = setOf("net.minecraft.entity.Entity"),
            isAccessor = false,
            isMethodAttr = true,
            parentsOf = { emptyList() },
            declaredMethodDescsOf = { _, _ ->
                listOf(
                    "(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/EntityDimensions;F)Lnet/minecraft/util/math/Vec3d;",
                    "(Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/Entity;Lnet/minecraft/entity/EntityAttachments;)Lnet/minecraft/util/math/Vec3d;",
                )
            },
        )
        assertEquals("getPassengerAttachmentPos", ambiguous)
    }

    @Test
    fun `migrates BlockProperties noCollission CreativeModeTab builder LootTableEvents ItemPredicate of helper id setId and binary-alpha BlockRenderLayerMap with fail-closed guards`() {
        val proj = tempDir.resolve("m6-content-block-pos")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/CropMod.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
                    import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Blocks;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.Items;
                    import net.minecraft.predicate.item.ItemPredicate;
                    import net.minecraft.registry.Registries;
                    import net.minecraft.registry.Registry;
                    import net.minecraft.registry.RegistryKeys;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    public class CropMod {
                        public static final Block CROP = new Block(AbstractBlock.Settings.create().noCollision());
                        public static final Item SEED = new Item(new Item.Settings());
                        public static Identifier id(String path) { return Identifier.of("demo", path); }
                        public void init() {
                            Registry.register(Registries.BLOCK, CropMod.id("crop"), CROP);
                            Registry.register(Registries.ITEM, CropMod.id("seed"), SEED);
                            ItemGroup g = FabricItemGroup.builder()
                                .icon(() -> new ItemStack(SEED))
                                .displayName(Text.translatable("group.demo"))
                                .entries((ctx, entries) -> {
                                    entries.add(SEED);
                                })
                                .build();
                            LootTableEvents.MODIFY.register((key, tableBuilder, source, registries) -> {
                                if (Blocks.SHORT_GRASS.getLootTableKey().equals(key)) {
                                    var ench = registries.getWrapperOrThrow(RegistryKeys.ENCHANTMENT);
                                    var pred = ItemPredicate.Builder.create().items(Items.SHEARS);
                                }
                            });
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/CropClient.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap;
                    import net.minecraft.client.render.RenderLayer;
                    public class CropClient {
                        public void initClient() {
                            BlockRenderLayerMap.INSTANCE.putBlock(CropMod.CROP, RenderLayer.getCutout());
                        }
                    }
                """.trimIndent(),
            ),
        )
        // Write a strictly binary-alpha (0 and 255 only) 2x2 PNG under assets/demo/textures/block/
        val texDir = proj.resolve("src/main/resources/assets/demo/textures/block").also { Files.createDirectories(it) }
        val bi = java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        bi.setRGB(0, 0, 0x00000000)
        bi.setRGB(1, 0, 0xFF00FF00.toInt())
        bi.setRGB(0, 1, 0x00000000)
        bi.setRGB(1, 1, 0xFF008800.toInt())
        javax.imageio.ImageIO.write(bi, "png", texDir.resolve("crop.png").toFile())

        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(sdkCtx).apply(proj).refusals.isEmpty())
        val aRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(aRes.refusals.isEmpty(), aRes.refusals.toString())

        val modSrc = proj.resolve("src/main/java/com/synth/demo/CropMod.java").readText()
        assertTrue(modSrc.contains(".setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BLOCK, com.synth.demo.CropMod.id(\"crop\")))"), modSrc)
        assertTrue(modSrc.contains(".setId(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, com.synth.demo.CropMod.id(\"seed\")))"), modSrc)
        assertTrue(modSrc.contains(".title("), modSrc)
        assertTrue(modSrc.contains(".displayItems("), modSrc)
        assertTrue(modSrc.contains("entries.accept(SEED)"), modSrc)
        assertTrue(modSrc.contains("registries.lookupOrThrow("), modSrc)
        assertFalse(modSrc.contains("noCollission"), modSrc)

        val cliSrc = proj.resolve("src/main/java/com/synth/demo/CropClient.java").readText()
        assertFalse(cliSrc.contains("BlockRenderLayerMap"), cliSrc)
        assertFalse(cliSrc.contains("RenderType"), cliSrc)

        // Official-input check for noCollission, getLootTable, ItemPredicate.Builder.of, and negative semi-transparent PNG refusal
        val offProj = tempDir.resolve("m6-content-block-off-neg")
        writeProject(
            offProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/OffBlock.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap;
                    import net.minecraft.advancements.critereon.ItemPredicate;
                    import net.minecraft.client.renderer.RenderType;
                    import net.minecraft.world.item.Items;
                    import net.minecraft.world.level.block.Blocks;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    public class OffBlock {
                        public Object props() { return BlockBehaviour.Properties.of().noCollission(); }
                        public boolean isGrass(Object key) { return Blocks.SHORT_GRASS.getLootTable().equals(key); }
                        public Object pred() { return ItemPredicate.Builder.item().of(Items.SHEARS); }
                        public void layer() { BlockRenderLayerMap.INSTANCE.putBlock(Blocks.SHORT_GRASS, RenderType.cutout()); }
                    }
                """.trimIndent(),
            ),
        )
        val badTexDir = offProj.resolve("src/main/resources/assets/demo/textures/block").also { Files.createDirectories(it) }
        val semi = java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        semi.setRGB(0, 0, 0x6400FF00) // alpha=100 (semi-transparent -> MUST FAIL CLOSED!)
        javax.imageio.ImageIO.write(semi, "png", badTexDir.resolve("glass.png").toFile())

        val offRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(offProj)
        assertTrue(offRes.refusals.any { it.ruleId == "fabric.h2.block-render-layer-map" && it.reason.contains("NON_LOSSLESS_FEATURE") && it.reason.contains("alpha=100") }, offRes.refusals.toString())
        // Intra-pass atomicity: refused pass must leave OffBlock.java untouched on disk!
        assertTrue(offProj.resolve("src/main/java/com/synth/demo/OffBlock.java").readText().contains(".noCollission()"))
        // Once the semi-transparent texture is replaced with binary-alpha, all rules apply cleanly!
        Files.delete(badTexDir.resolve("glass.png"))
        val binImg = java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        binImg.setRGB(0, 0, 0xFF00FF00.toInt())
        javax.imageio.ImageIO.write(binImg, "png", badTexDir.resolve("grass.png").toFile())
        val cleanOffRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(offProj)
        assertTrue(cleanOffRes.refusals.isEmpty(), cleanOffRes.refusals.toString())
        val offSrc = offProj.resolve("src/main/java/com/synth/demo/OffBlock.java").readText()
        assertTrue(offSrc.contains(".noCollision()"), offSrc)
        assertTrue(offSrc.contains("BuiltInLootTables.EMPTY"), offSrc)
        assertTrue(offSrc.contains("of(net.minecraft.core.registries.BuiltInRegistries.ITEM, Items.SHEARS)"), offSrc)
    }

    @Test
    fun `migrates Gui and Screen Mixin render descriptors to extractRenderState while leaving unrelated mixins untouched`() {
        val proj = tempDir.resolve("m7-gui-screen-mixin-extract")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/HudMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.DeltaTracker;
                    import net.minecraft.client.gui.Gui;
                    import net.minecraft.client.gui.GuiGraphics;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Gui.class)
                    public class HudMixin {
                        @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V", at = @At("TAIL"))
                        private void onHud(GuiGraphics g, DeltaTracker dt, CallbackInfo ci) {}
                        @Inject(method = "renderHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;renderFood(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/entity/player/Player;II)V"))
                        private void onHotbar(GuiGraphics g, DeltaTracker dt, CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/ScreenOverlayMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.screens.Screen;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Screen.class)
                    public class ScreenOverlayMixin {
                        @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At("HEAD"))
                        private void onScreen(GuiGraphics g, int mx, int my, float pt, CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedRenderMixin.java" to """
                    package com.synth.demo;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(UnrelatedRenderMixin.CustomWidget.class)
                    public class UnrelatedRenderMixin {
                        public static class CustomWidget { public void render() {} }
                        @Inject(method = "render", at = @At("HEAD"))
                        private void onCustom(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())

        val hud = proj.resolve("src/main/java/com/synth/demo/HudMixin.java").readText()
        assertTrue(hud.contains("method = \"extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V\""), hud)
        assertTrue(hud.contains("method = \"extractHotbarAndDecorations\""), hud)
        assertTrue(hud.contains("target = \"Lnet/minecraft/client/gui/Gui;extractFood(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V\""), hud)

        val scr = proj.resolve("src/main/java/com/synth/demo/ScreenOverlayMixin.java").readText()
        assertTrue(scr.contains("method = \"extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V\""), scr)

        val unrel = proj.resolve("src/main/java/com/synth/demo/UnrelatedRenderMixin.java").readText()
        assertTrue(unrel.contains("method = \"render\""), unrel)
    }

    @Test
    fun `migrates ItemStack tooltip LocalCapture LVT TypePatternExpr Fabric combat callbacks CommandSourceStack permissions water queries and gradle java home`() {
        val proj = tempDir.resolve("m7-lvt-pattern-callbacks-perms")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/TooltipLvtMixin.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.tooltip.TooltipType;
                    import net.minecraft.text.Text;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    import org.spongepowered.asm.mixin.injection.callback.LocalCapture;
                    @Mixin(ItemStack.class)
                    public class TooltipLvtMixin {
                        @Inject(method = "getTooltip", at = @At("TAIL"), locals = LocalCapture.CAPTURE_FAILHARD)
                        private void onTooltip(Item.TooltipContext ctx, PlayerEntity p, TooltipType t, CallbackInfoReturnable<List<Text>> cir, List<Text> list) {}
                    }
                """.trimIndent(),
                "com/synth/demo/EventsAndCommands.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.util.ActionResult;
                    public class EventsAndCommands {
                        public void init() {
                            AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
                                if (!world.isClient()) return ActionResult.PASS;
                                if (player.getAttackCooldownProgress(0) < 0.9f) return ActionResult.PASS;
                                if (entity instanceof ServerPlayerEntity sp) {
                                    sp.getWorld();
                                }
                                return ActionResult.PASS;
                            });
                        }
                        public boolean check(ServerCommandSource src, int dynLevel, ServerPlayerEntity sp) {
                            return src.hasPermissionLevel(2) && src.hasPermissionLevel(dynLevel) && src.getWorld() != null && sp.isTouchingWaterOrRain();
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("gradle.properties").writeText(
            "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\nfabric_version=0.116.7+1.21.1\norg.gradle.java.home=C:/Program Files/Eclipse Adoptium/jdk-21\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'fabric-loom' version '1.7-SNAPSHOT' }\nmodrinth { versionName = archivesBaseName + '-1.0' }\ndependencies { minecraft \"com.mojang:minecraft:1.21.1\" }\n"
        )

        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612GradleAndResourcePass(sdkCtx).apply(proj).refusals.isEmpty())

        val tip = proj.resolve("src/main/java/com/synth/demo/TooltipLvtMixin.java").readText()
        assertTrue(tip.contains("method = \"getTooltipLines\""), tip)
        assertTrue(tip.contains("net.minecraft.world.item.component.TooltipDisplay modporter\$tooltipDisplay, List<Component> list"), tip)

        val ev = proj.resolve("src/main/java/com/synth/demo/EventsAndCommands.java").readText()
        assertTrue(ev.contains("if (!world.isClientSide())"), ev)
        assertTrue(ev.contains("player.getAttackStrengthScale(0)"), ev)
        assertTrue(ev.contains("entity instanceof ServerPlayer sp"), ev)
        assertTrue(ev.contains("(src).permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)"), ev)
        assertTrue(ev.contains("LegacyEntityAndServerQueries.hasPermission(src, dynLevel)"), ev)
        assertTrue(ev.contains("src.getLevel()"), ev)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacyEntityAndServerQueries.java")))

        val gp = proj.resolve("gradle.properties").readText()
        assertFalse(gp.contains("org.gradle.java.home"), gp)
        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("versionName = base.archivesName.get() + '-1.0'"), bg)

        // Official water/bubble query and Level.getDayTime -> getOverworldClockTime test
        val offProj = tempDir.resolve("m7-water-query")
        writeProject(
            offProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/WaterCheck.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.server.level.ServerPlayer;
                    public class WaterCheck {
                        public boolean wet(ServerPlayer p) { return p.isInWaterRainOrBubble() || p.isInWaterOrBubble(); }
                        public long day(ServerLevel l) { return l.getDayTime(); }
                    }
                """.trimIndent(),
            ),
        )
        val offSdk = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(offSdk).apply(offProj).refusals.isEmpty())
        val ws = offProj.resolve("src/main/java/com/synth/demo/WaterCheck.java").readText()
        assertTrue(ws.contains("LegacyEntityAndServerQueries.isInWaterRainOrBubble(p)"), ws)
        assertTrue(ws.contains("LegacyEntityAndServerQueries.isInWaterOrBubble(p)"), ws)
        assertTrue(ws.contains("l.getOverworldClockTime()"), ws)
    }

    @Test
    fun `migrates Entity saveWithoutId and load mixins to ValueOutput and ValueInput with strict fail-closed refusals`() {
        val proj = tempDir.resolve("m7-entity-value-io-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/EntityDataMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.entity.Entity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Entity.class)
                    public abstract class EntityDataMixin {
                        private CompoundTag customData;
                        @Inject(method = "saveWithoutId", at = @At("TAIL"))
                        protected void onSave(CompoundTag nbt, CallbackInfoReturnable<CompoundTag> cir) {
                            if (customData != null) {
                                nbt.put("demo_data", customData);
                            }
                        }
                        @Inject(method = "load", at = @At("TAIL"))
                        protected void onLoad(CompoundTag nbt, CallbackInfo ci) {
                            if (nbt.contains("demo_data", 10)) {
                                customData = nbt.getCompound("demo_data");
                            }
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/CustomHolder.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    public class CustomHolder {
                        public CompoundTag saveWithoutId(CompoundTag nbt) { return nbt; }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(CustomHolder.class)
                    public class UnrelatedMixin {
                        @Inject(method = "saveWithoutId", at = @At("TAIL"))
                        protected void onSave(CompoundTag nbt, CallbackInfoReturnable<CompoundTag> cir) {
                            nbt.putInt("x", 1);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val apiRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), apiRes.refusals.toString())
        val grRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(grRes.refusals.isEmpty(), grRes.refusals.toString())

        val mixinSrc = proj.resolve("src/main/java/com/synth/demo/EntityDataMixin.java").readText()
        assertTrue(mixinSrc.contains("protected void onSave(ValueOutput modporter\$output, CallbackInfo cir)"), mixinSrc)
        assertTrue(mixinSrc.contains("LegacyEntityValueIo.storeAll(modporter\$output, nbt);"), mixinSrc)
        assertTrue(mixinSrc.contains("protected void onLoad(ValueInput modporter\$input, CallbackInfo ci)"), mixinSrc)
        assertTrue(mixinSrc.contains("CompoundTag nbt = LegacyEntityValueIo.readAll(modporter\$input);"), mixinSrc)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacyEntityValueIo.java")))

        val unrelSrc = proj.resolve("src/main/java/com/synth/demo/UnrelatedMixin.java").readText()
        assertTrue(unrelSrc.contains("protected void onSave(CompoundTag nbt, CallbackInfoReturnable<CompoundTag> cir)"), unrelSrc)

        // Negative: reading CompoundTag in saveWithoutId, accessing cir in saveWithoutId, or mutating CompoundTag in load MUST refuse!
        val negProj = tempDir.resolve("m7-entity-value-io-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadEntityMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.entity.Entity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Entity.class)
                    public abstract class BadEntityMixin {
                        @Inject(method = "saveWithoutId", at = @At("TAIL"))
                        protected void badSaveCir(CompoundTag nbt, CallbackInfoReturnable<CompoundTag> cir) {
                            cir.setReturnValue(nbt);
                        }
                        @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
                        protected void badSaveRead(CompoundTag nbt, CallbackInfo ci) {
                            int v = nbt.getInt("x");
                            nbt.putInt("y", v);
                        }
                        @Inject(method = "load", at = @At("TAIL"))
                        protected void badLoadMut(CompoundTag nbt, CallbackInfo ci) {
                            nbt.putInt("mutated", 1);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        val ioRefusals = negRes.refusals.filter { it.ruleId == "fabric.h2.entity-value-io-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }
        assertTrue(ioRefusals.size == 3, negRes.refusals.toString())
    }

    @Test
    fun `migrates GuiGraphicsExtractor item and tooltip draws Screen this renderBackground and ItemTooltipCallback qualified contains`() {
        val proj = tempDir.resolve("m7-gui-item-tooltip-callback")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/MyScreen.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.item.ItemStack;
                    public class MyScreen extends Screen {
                        protected MyScreen() { super(Component.literal("x")); }
                        @Override
                        public void render(GuiGraphics ctx, int mx, int my, float dt) {
                            this.renderBackground(ctx, mx, my, dt);
                            ctx.renderItem(ItemStack.EMPTY, 10, 20);
                            ctx.renderItemDecorations(this.font, ItemStack.EMPTY, 10, 20);
                            ctx.renderComponentTooltip(this.font, List.of(Component.literal("hi")), mx, my);
                            ctx.renderTooltip(this.font, Component.literal("one"), mx, my);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedCanvas.java" to """
                    package com.synth.demo;
                    public class UnrelatedCanvas {
                        public void renderBackground(Object a, int b, int c, float d) {}
                        public void renderItem(Object s, int x, int y) {}
                        public void call() {
                            this.renderBackground(null, 0, 0, 0f);
                            this.renderItem(null, 0, 0);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())

        val scr = proj.resolve("src/main/java/com/synth/demo/MyScreen.java").readText()
        assertTrue(scr.contains("public void extractRenderState(GuiGraphicsExtractor ctx, int mx, int my, float dt)"), scr)
        assertTrue(scr.contains("this.extractBackground(ctx, mx, my, dt);"), scr)
        assertTrue(scr.contains("ctx.item(ItemStack.EMPTY, 10, 20);"), scr)
        assertTrue(scr.contains("ctx.itemDecorations(this.font, ItemStack.EMPTY, 10, 20);"), scr)
        assertTrue(scr.contains("ctx.setComponentTooltipForNextFrame(this.font, List.of(Component.literal(\"hi\")), mx, my);"), scr)
        assertTrue(scr.contains("ctx.setTooltipForNextFrame(this.font, Component.literal(\"one\"), mx, my);"), scr)

        val unrel = proj.resolve("src/main/java/com/synth/demo/UnrelatedCanvas.java").readText()
        assertTrue(unrel.contains("this.renderBackground(null, 0, 0, 0f);"), unrel)
        assertTrue(unrel.contains("this.renderItem(null, 0, 0);"), unrel)

        // Yarn ItemTooltipCallback lambda inference + qualified DataComponentTypes.FOOD
        val yarnProj = tempDir.resolve("m7-item-tooltip-callback-yarn")
        writeProject(
            yarnProj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/TipHook.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
                    import net.minecraft.text.Text;
                    public class TipHook {
                        public static void registerTip() {
                            ItemTooltipCallback.EVENT.register((stack, ctx, type, lines) -> {
                                if (stack.contains(net.minecraft.component.DataComponentTypes.FOOD)) {
                                    lines.add(Text.literal("food"));
                                }
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val yarnSdk = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(yarnSdk).apply(yarnProj).refusals.isEmpty())
        assertTrue(Fabric2612VanillaAndFabricApiPass(yarnSdk).apply(yarnProj).refusals.isEmpty())
        val tip = yarnProj.resolve("src/main/java/com/synth/demo/TipHook.java").readText()
        assertTrue(tip.contains("stack.has(net.minecraft.core.component.DataComponents.FOOD)"), tip)
    }

    @Test
    fun `infers Brigadier executes CommandContext getSource preserves Java 25 org gradle java home and refuses removed ServerPlayer respawn and PlayerList loadPlayerData mixins`() {
        val proj = tempDir.resolve("m8-brigadier-java25-home")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/CmdReg.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.minecraft.server.command.CommandManager;
                    public class CmdReg {
                        public static void reg() {
                            CommandRegistrationCallback.EVENT.register((dispatcher, acc, env) ->
                                dispatcher.register(CommandManager.literal("ping")
                                    .requires(src -> src.hasPermissionLevel(2))
                                    .executes(ctx -> {
                                        Object w = ctx.getSource().getWorld();
                                        return w != null ? 1 : 0;
                                    }))
                            );
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("gradle.properties").writeText(
            "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\nfabric_version=0.116.7+1.21.1\norg.gradle.java.home=/opt/jdks/jdk-25\n"
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612GradleAndResourcePass(sdkCtx).apply(proj).refusals.isEmpty())

        val cmd = proj.resolve("src/main/java/com/synth/demo/CmdReg.java").readText()
        assertTrue(cmd.contains("ctx.getSource().getLevel()"), cmd)
        assertTrue(cmd.contains("permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)"), cmd)
        val gp = proj.resolve("gradle.properties").readText()
        assertTrue(gp.contains("org.gradle.java.home=/opt/jdks/jdk-25"), gp)

        // Negative: ServerPlayer removed respawn fields/methods + PlayerList.loadPlayerData(ServerPlayer) MUST fail closed!
        val negProj = tempDir.resolve("m8-respawn-mixin-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadRespawnMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.server.level.ServerPlayer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(ServerPlayer.class)
                    public abstract class BadRespawnMixin {
                        @Shadow private BlockPos respawnPosition;
                        @Inject(method = "getRespawnPosition()Lnet/minecraft/core/BlockPos;", at = @At("HEAD"), cancellable = true)
                        public void onPos(CallbackInfoReturnable<BlockPos> cir) {}
                    }
                """.trimIndent(),
                "com/synth/demo/BadPlayerListMixin.java" to """
                    package com.synth.demo;
                    import com.llamalad7.mixinextras.injector.ModifyReturnValue;
                    import java.util.Optional;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.server.players.PlayerList;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    @Mixin(PlayerList.class)
                    public abstract class BadPlayerListMixin {
                        @ModifyReturnValue(method = "loadPlayerData", at = @At("RETURN"))
                        public Optional<CompoundTag> onLoad(Optional<CompoundTag> orig, ServerPlayer player) { return orig; }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        val spRef = negRes.refusals.filter { it.ruleId == "fabric.h2.server-player-respawn-mixin" }
        assertTrue(spRef.size == 3, negRes.refusals.toString())
        assertTrue(spRef.any { it.reason.contains("MISSING_TARGET_SDK") && it.reason.contains("respawnPosition") }, spRef.toString())
        assertTrue(spRef.any { it.reason.contains("MISSING_TARGET_SDK") && it.reason.contains("getRespawnPosition") }, spRef.toString())
        assertTrue(spRef.any { it.reason.contains("NON_LOSSLESS_FEATURE") && it.reason.contains("loadPlayerData") }, spRef.toString())
    }

    @Test
    fun `migrates ClickEvent HoverEvent MultiPlayerGameMode handleContainerInput Window handle Player sendMessage RegistryAccess getOps and VillagerData with fail-closed HoverEvent refusal`() {
        val proj = tempDir.resolve("m8-chat-window-villager-pos")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/UiHelper.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.nbt.NbtOps;
                    import net.minecraft.text.Text;
                    public class UiHelper {
                        public Object buildEvents(MinecraftClient client, Entity e) {
                            client.player.sendMessage(Text.literal("hi"), false);
                            ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> {
                                mc.player.sendMessage(Text.literal("joined"), false);
                            });
                            return e.getRegistryManager().getOps(NbtOps.INSTANCE);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612GradleAndResourcePass(sdkCtx).apply(proj).refusals.isEmpty())

        val ui = proj.resolve("src/main/java/com/synth/demo/UiHelper.java").readText()
        assertTrue(ui.contains("client.player.sendSystemMessage(Component.literal(\"hi\"))"), ui)
        assertTrue(ui.contains("mc.player.sendSystemMessage(Component.literal(\"joined\"))"), ui)
        assertTrue(ui.contains("e.registryAccess().createSerializationContext(NbtOps.INSTANCE)"), ui)

        // Official ClickEvent, HoverEvent, Window.getWindow -> handle, MultiPlayerGameMode.handleInventoryMouseClick -> handleContainerInput, VillagerData
        val offProj = tempDir.resolve("m8-off-win-gamemode-villager")
        writeProject(
            offProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/OffHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.network.chat.ClickEvent;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.network.chat.HoverEvent;
                    import net.minecraft.world.entity.npc.VillagerData;
                    import net.minecraft.world.entity.npc.VillagerProfession;
                    public class OffHelper {
                        public boolean check(Minecraft mc, VillagerData data, ClickEvent.Action dynAct, String cmd) {
                            ClickEvent c1 = new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd);
                            ClickEvent c2 = new ClickEvent(dynAct, cmd);
                            HoverEvent h1 = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("tip"));
                            long h = mc.getWindow().getWindow();
                            mc.gameMode.handleInventoryMouseClick(0, 1, 0, null, mc.player);
                            VillagerProfession p = data.getProfession();
                            return h > 0 && p != VillagerProfession.NONE && data.getLevel() > 0 && c1 != null && c2 != null && h1 != null;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val offSdk = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(offSdk).apply(offProj).refusals.isEmpty())
        assertTrue(Fabric2612GradleAndResourcePass(offSdk).apply(offProj).refusals.isEmpty())
        val oh = offProj.resolve("src/main/java/com/synth/demo/OffHelper.java").readText()
        assertTrue(oh.contains("new ClickEvent.RunCommand(cmd)"), oh)
        assertTrue(oh.contains("LegacyChatEvents.clickEvent(dynAct, cmd)"), oh)
        assertTrue(oh.contains("new HoverEvent.ShowText(Component.literal(\"tip\"))"), oh)
        assertTrue(Files.isRegularFile(offProj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacyChatEvents.java")))
        assertTrue(oh.contains("mc.getWindow().handle()"), oh)
        assertTrue(oh.contains("mc.gameMode.handleContainerInput(0, 1, 0, null, mc.player)"), oh)
        assertTrue(oh.contains("data.profession().value()"), oh)
        assertTrue(oh.contains("BuiltInRegistries.VILLAGER_PROFESSION.getValue(") && oh.contains("VillagerProfession.NONE)"), oh)
        assertTrue(oh.contains("data.level()"), oh)

        // Negative: non-SHOW_TEXT HoverEvent MUST fail closed!
        val negProj = tempDir.resolve("m8-hover-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadHover.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.chat.HoverEvent;
                    public class BadHover {
                        public Object bad(HoverEvent.Action act, Object val) {
                            return new HoverEvent(act, val);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.chat-events-api" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates Entity ValueIO At target descriptors LootItemConditionType to MapCodec and ClientCommandManager to ClientCommands`() {
        val proj = tempDir.resolve("m8-entity-at-loot-cond-client-cmd")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/EntityAtMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.world.entity.Entity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Entity.class)
                    public abstract class EntityAtMixin {
                        @Inject(method = "saveWithoutId", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;addAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V"))
                        public void onSave(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
                            tag.putInt("k", 1);
                        }
                        @Inject(method = "load", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;readAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V"))
                        public void onLoad(CompoundTag tag, CallbackInfo ci) {
                            int v = tag.getInt("k");
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DemoLootCond.java" to """
                    package com.synth.demo;
                    import com.mojang.serialization.MapCodec;
                    import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
                    import net.minecraft.world.level.storage.loot.LootContext;
                    import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
                    import net.minecraft.world.level.storage.loot.predicates.LootItemConditionType;
                    public class DemoLootCond implements LootItemCondition {
                        public static final DemoLootCond INSTANCE = new DemoLootCond();
                        public static final LootItemConditionType TYPE = new LootItemConditionType(MapCodec.unit(INSTANCE));
                        @Override
                        public LootItemConditionType getType() { return TYPE; }
                        @Override
                        public boolean test(LootContext ctx) { return ClientCommandManager.literal("x") != null; }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedType.java" to """
                    package com.synth.demo;
                    public class UnrelatedType {
                        public String getType() { return "ok"; }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())

        val mx = proj.resolve("src/main/java/com/synth/demo/EntityAtMixin.java").readText()
        assertTrue(mx.contains("Lnet/minecraft/world/entity/Entity;addAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueOutput;)V"), mx)
        assertTrue(mx.contains("Lnet/minecraft/world/entity/Entity;readAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueInput;)V"), mx)

        val lc = proj.resolve("src/main/java/com/synth/demo/DemoLootCond.java").readText()
        assertTrue(lc.contains("public static final MapCodec<? extends LootItemCondition> TYPE = MapCodec.unit(INSTANCE);"), lc)
        assertTrue(lc.contains("public MapCodec<? extends LootItemCondition> codec()"), lc)
        assertTrue(lc.contains("ClientCommands.literal(\"x\")"), lc)
        assertFalse(lc.contains("LootItemConditionType"), lc)

        val ut = proj.resolve("src/main/java/com/synth/demo/UnrelatedType.java").readText()
        assertTrue(ut.contains("public String getType()"), ut)
    }

    @Test
    fun `migrates Objects requireNonNull ServerPlayer getUuid changeDimension playNotifySound SavedDataStorage save CompoundTag chained getString and BaseCommandBlock CloseableCommandBlockSource mixin`() {
        val proj = tempDir.resolve("m8-tpa-async-pos")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/TpCmd.java" to """
                    package com.synth.demo;
                    import java.util.Objects;
                    import java.util.UUID;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.minecraft.server.command.CommandManager;
                    public class TpCmd {
                        public static void reg() {
                            CommandRegistrationCallback.EVENT.register((dispatcher, acc, env) ->
                                dispatcher.register(CommandManager.literal("tp").executes(ctx -> {
                                    UUID id = Objects.requireNonNull(ctx.getSource().getPlayer()).getUuid();
                                    return id != null ? 1 : 0;
                                }))
                            );
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())
        val tpSrc = proj.resolve("src/main/java/com/synth/demo/TpCmd.java").readText()
        assertTrue(tpSrc.contains("Objects.requireNonNull(ctx.getSource().getPlayer()).getUUID()"), tpSrc)

        // Official changeDimension, playNotifySound, SavedDataStorage.save, CompoundTag chained getString, and BaseCommandBlock mixin
        val offProj = tempDir.resolve("m8-tpa-async-off")
        writeProject(
            offProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/OffTp.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.sounds.SoundEvent;
                    import net.minecraft.sounds.SoundSource;
                    import net.minecraft.world.level.portal.DimensionTransition;
                    import net.minecraft.world.level.storage.DimensionDataStorage;
                    public class OffTp {
                        public String run(ServerPlayer p, DimensionTransition tr, SoundEvent snd, DimensionDataStorage storage, CompoundTag root, String key) {
                            p.changeDimension(tr);
                            p.playNotifySound(snd, SoundSource.MASTER, 1.0f, 1.0f);
                            storage.save();
                            return root.getCompound(key).getString("lang");
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/CmdBlockMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.level.BaseCommandBlock;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(BaseCommandBlock.class)
                    public class CmdBlockMixin {
                        @Inject(method = "sendSystemMessage", at = @At("HEAD"))
                        private void onMsg(Component c, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val offSdk = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(offSdk).apply(offProj).refusals.isEmpty())
        assertTrue(Fabric2612GradleAndResourcePass(offSdk).apply(offProj).refusals.isEmpty())
        val ot = offProj.resolve("src/main/java/com/synth/demo/OffTp.java").readText()
        assertTrue(ot.contains("p.teleport(tr);"), ot)
        assertTrue(ot.contains("LegacyEntityAndServerQueries.playNotifySound(p, snd, SoundSource.MASTER, 1.0f, 1.0f);"), ot)
        assertTrue(ot.contains("storage.saveAndJoin();"), ot)
        assertTrue(ot.contains("root.getCompoundOrEmpty(key).getStringOr(\"lang\", \"\")"), ot)
        assertTrue(Files.isRegularFile(offProj.resolve("src/main/java/com/synth/demo/modporter_compat/LegacyEntityAndServerQueries.java")))
        val cb = offProj.resolve("src/main/java/com/synth/demo/CmdBlockMixin.java").readText()
        assertTrue(cb.contains("""@Mixin(targets = "net.minecraft.world.level.BaseCommandBlock${'$'}CloseableCommandBlockSource")"""), cb)

        // Negative: mixed BaseCommandBlock mixin & PlayerList.load(ServerPlayer) MUST refuse!
        val negProj = tempDir.resolve("m8-cmdblock-playerlist-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadCmdBlockMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.level.BaseCommandBlock;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(BaseCommandBlock.class)
                    public abstract class BadCmdBlockMixin {
                        @Shadow private String command;
                        @Inject(method = "sendSystemMessage", at = @At("HEAD"))
                        private void onMsg(Component c, CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/BadLoadMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.nbt.CompoundTag;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.server.players.PlayerList;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(PlayerList.class)
                    public class BadLoadMixin {
                        @Inject(method = "load", at = @At("RETURN"))
                        private void onLoad(ServerPlayer p, CallbackInfoReturnable<CompoundTag> cir) {}
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.base-command-block-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.server-player-respawn-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates MinecraftServer getProfileCache to services nameToIdCache with NameAndId accessors and henkelmax gradle properties with fail-closed guard`() {
        val proj = tempDir.resolve("m8-profile-cache-henkelmax")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ProfileLookup.java" to """
                    package com.synth.demo;
                    import java.util.UUID;
                    import net.minecraft.server.MinecraftServer;
                    public class ProfileLookup {
                        public String lookup(MinecraftServer server, String name, UUID uid) {
                            final StringBuilder sb = new StringBuilder();
                            if (server.getProfileCache() != null) {
                                server.getProfileCache().get(name).ifPresent(p -> sb.append(p.getId()));
                                server.getProfileCache().get(uid).ifPresent(p -> sb.append(p.getName()));
                            }
                            return sb.toString();
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("gradle.properties").writeText(
            """
            java_version=21
            java_toolchain_version=21
            minecraft_version=1.21.1
            minecraft_dependency=1.21.1
            fabric_loom_version=1.17-SNAPSHOT
            included_fabric_api_modules=\
                fabric-api-base, \
                fabric-resource-loader-v0, \
                fabric-key-binding-api-v1
            """.trimIndent() + "\n"
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612GradleAndResourcePass(sdkCtx).apply(proj).refusals.isEmpty())

        val src = proj.resolve("src/main/java/com/synth/demo/ProfileLookup.java").readText()
        assertTrue(src.contains("server.services().nameToIdCache() != null"), src)
        assertTrue(src.contains("server.services().nameToIdCache().get(name).ifPresent(p -> sb.append(p.id()))"), src)
        assertTrue(src.contains("server.services().nameToIdCache().get(uid).ifPresent(p -> sb.append(p.name()))"), src)

        val gp = proj.resolve("gradle.properties").readText()
        assertTrue(gp.contains("java_toolchain_version=25"), gp)
        assertTrue(gp.contains("fabric_loom_version=1.17.21"), gp)
        assertTrue(gp.contains("minecraft_dependency=>=26.1.2"), gp)
        assertTrue(gp.contains("fabric-key-mapping-api-v1"), gp)
        assertTrue(gp.contains("fabric-resource-loader-v1"), gp)

        // Negative: accessing GameProfile.getProperties() on NameAndId cache result MUST fail closed!
        val negProj = tempDir.resolve("m8-profile-cache-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadProfileLookup.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.MinecraftServer;
                    public class BadProfileLookup {
                        public void bad(MinecraftServer server, String name) {
                            server.getProfileCache().get(name).ifPresent(p -> p.getProperties());
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.server-and-player-api" && it.reason.contains("NON_LOSSLESS_FEATURE") && it.reason.contains("getProperties") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates GameProfile record PacketSendListener ChannelFutureListener Player super ctor ServerPlayer server PlayerList canPlayerLogin NameAndId and DistanceManager TicketStorage mixins with fail-closed refusals`() {
        val proj = tempDir.resolve("m8-gp-psl-pl-dm-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ConnMixin.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.network.Connection;
                    import net.minecraft.network.PacketSendListener;
                    import net.minecraft.network.protocol.Packet;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.server.network.ServerCommonPacketListenerImpl;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(ServerCommonPacketListenerImpl.class)
                    public abstract class ConnMixin {
                        @Shadow public abstract GameProfile getOwner();
                        @Redirect(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;Z)V"))
                        private void onSend(Connection conn, Packet<?> p, PacketSendListener l, boolean b) {
                            Object id = getOwner().getId();
                            conn.send(p, l, b);
                        }
                        public Object srv(ServerPlayer sp) { return sp.server; }
                    }
                """.trimIndent(),
                "com/synth/demo/PlCtorMixin.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ServerPlayer.class)
                    public abstract class PlCtorMixin extends Player {
                        public PlCtorMixin(Level level, BlockPos pos, float f, GameProfile gp) {
                            super(level, pos, f, gp);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/JoinMixin.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import java.net.SocketAddress;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.server.players.PlayerList;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(PlayerList.class)
                    public abstract class JoinMixin {
                        @Shadow public abstract boolean isOp(GameProfile gp);
                        @Inject(method = "canPlayerLogin", at = @At("HEAD"), cancellable = true)
                        private void onJoin(SocketAddress addr, GameProfile gp, CallbackInfoReturnable<Component> cir) {
                            if (!this.isOp(gp) && gp.getId() != null) {
                                cir.setReturnValue(Component.literal(gp.getName()));
                            }
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/DmMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.level.DistanceManager;
                    import net.minecraft.server.level.Ticket;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(DistanceManager.class)
                    public class DmMixin {
                        @Inject(method = "addTicket(JLnet/minecraft/server/level/Ticket;)V", at = @At("HEAD"))
                        private void onAdd(long pos, Ticket<?> t, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())

        val conn = proj.resolve("src/main/java/com/synth/demo/ConnMixin.java").readText()
        assertTrue(conn.contains("ChannelFutureListener"), conn)
        assertTrue(conn.contains("Lio/netty/channel/ChannelFutureListener;"), conn)
        assertTrue(conn.contains("getOwner().id()"), conn)
        assertTrue(conn.contains("sp.level().getServer()"), conn)

        val plCtor = proj.resolve("src/main/java/com/synth/demo/PlCtorMixin.java").readText()
        assertTrue(plCtor.contains("super(level, gp);"), plCtor)

        val join = proj.resolve("src/main/java/com/synth/demo/JoinMixin.java").readText()
        assertTrue(join.contains("public abstract boolean isOp(NameAndId gp);"), join)
        assertTrue(join.contains("private void onJoin(SocketAddress addr, NameAndId gp, CallbackInfoReturnable<Component> cir)"), join)
        assertTrue(join.contains("if (!this.isOp(gp) && gp.id() != null)"), join)
        assertTrue(join.contains("Component.literal(gp.name())"), join)

        val dm = proj.resolve("src/main/java/com/synth/demo/DmMixin.java").readText()
        assertTrue(dm.contains("@Mixin(TicketStorage.class)"), dm)
        assertTrue(dm.contains("addTicket(JLnet/minecraft/server/level/Ticket;)Z"), dm)
        assertTrue(dm.contains("private void onAdd(long pos, Ticket t, CallbackInfoReturnable<Boolean> ci)"), dm)

        // Negative: canPlayerLogin accessing GameProfile.getProperties() + DistanceManager using ci MUST refuse!
        val negProj = tempDir.resolve("m8-pl-dm-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadJoinMixin.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import java.net.SocketAddress;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.server.players.PlayerList;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(PlayerList.class)
                    public class BadJoinMixin {
                        @Inject(method = "canPlayerLogin", at = @At("HEAD"))
                        private void badJoin(SocketAddress addr, GameProfile gp, CallbackInfoReturnable<Component> cir) {
                            gp.getProperties();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/BadDmMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.level.DistanceManager;
                    import net.minecraft.server.level.Ticket;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(DistanceManager.class)
                    public class BadDmMixin {
                        @Inject(method = "addTicket(JLnet/minecraft/server/level/Ticket;)V", at = @At("HEAD"))
                        private void badAdd(long pos, Ticket<?> t, CallbackInfo ci) { ci.cancel(); }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.player-list-name-and-id-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.distance-manager-ticket-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates BlockBehaviour entityInside mixins and subclass overrides to 26 1 2 InsideBlockEffectApplier with fail-closed LocalCapture refusal`() {
        val proj = tempDir.resolve("m8-entity-inside-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/PortalMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.NetherPortalBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(NetherPortalBlock.class)
                    public class PortalMixin {
                        @Inject(method = "entityInside", at = @At("HEAD"), cancellable = true)
                        private void onInside(BlockState state, Level level, BlockPos pos, Entity entity, CallbackInfo ci) {
                            ci.cancel();
                        }
                        @Inject(method = "entityInside(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)V", at = @At("TAIL"))
                        private void onInsideDesc(BlockState state, Level level, BlockPos pos, Entity entity, CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/CustomBlock.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class CustomBlock extends Block {
                        public CustomBlock(Properties props) { super(props); }
                        @Override
                        protected void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {
                            super.entityInside(state, level, pos, entity);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/UnrelatedHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.state.BlockState;
                    public class UnrelatedHelper {
                        public void entityInside(BlockState state, Level level, BlockPos pos, Entity entity) {}
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())

        val portal = proj.resolve("src/main/java/com/synth/demo/PortalMixin.java").readText()
        assertTrue(portal.contains("import net.minecraft.world.entity.InsideBlockEffectApplier;"), portal)
        assertTrue(portal.contains("InsideBlockEffectApplier modporter\$effectApplier, boolean modporter\$isPrecise, CallbackInfo ci"), portal)
        assertTrue(portal.contains("entityInside(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/InsideBlockEffectApplier;Z)V"), portal)

        val custom = proj.resolve("src/main/java/com/synth/demo/CustomBlock.java").readText()
        assertTrue(custom.contains("InsideBlockEffectApplier modporter\$effectApplier, boolean modporter\$isPrecise)"), custom)
        assertTrue(custom.contains("super.entityInside(state, level, pos, entity, modporter\$effectApplier, modporter\$isPrecise);"), custom)

        val unrelated = proj.resolve("src/main/java/com/synth/demo/UnrelatedHelper.java").readText()
        assertFalse(unrelated.contains("InsideBlockEffectApplier"), unrelated)

        // Negative: LocalCapture on entityInside MUST fail closed!
        val negProj = tempDir.resolve("m8-entity-inside-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadPortalMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.NetherPortalBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    import org.spongepowered.asm.mixin.injection.callback.LocalCapture;
                    @Mixin(NetherPortalBlock.class)
                    public class BadPortalMixin {
                        @Inject(method = "entityInside", at = @At("TAIL"), locals = LocalCapture.CAPTURE_FAILHARD)
                        private void badInside(BlockState state, Level level, BlockPos pos, Entity entity, CallbackInfo ci, int extra) {}
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.block-entity-inside" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `remaps Yarn MixinExtras ModifyReturnValue targets and refuses removed MinecraftServer isPvpAllowed`() {
        val mdir = tempDir.resolve("m8-mrv-mappings").also { Files.createDirectories(it) }
        fun writeTinyJar(path: Path, tinyContent: String): Path {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry("mappings/mappings.tiny"))
                jos.write(tinyContent.toByteArray())
                jos.closeEntry()
            }
            return path
        }
        val interJar = writeTinyJar(
            mdir.resolve("intermediary-1.21.1.jar"),
            """
            tiny	2	0	official	intermediary
            c	srv	net/minecraft/class_3176
            	m	(Ljava/util/function/Function;)Lsrv;	m1	method_29740
            c	egw	net/minecraft/class_2643
            	m	()Z	m2	method_11417
            """.trimIndent() + "\n",
        )
        val yarnJar = writeTinyJar(
            mdir.resolve("yarn-1.21.1.jar"),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_3176	net/minecraft/server/MinecraftServer
            	m	(Ljava/util/function/Function;)Lnet/minecraft/class_3176;	method_29740	startServer
            c	net/minecraft/class_2643	net/minecraft/block/entity/EndGatewayBlockEntity
            	m	()Z	method_11417	needsCooldownBeforeTeleporting
            """.trimIndent() + "\n",
        )
        val mojTxt = mdir.resolve("mojang-client-mappings-1.21.1.txt")
        mojTxt.writeText(
            """
            net.minecraft.server.MinecraftServer -> srv:
                1:1:net.minecraft.server.MinecraftServer spin(java.util.function.Function) -> m1
            net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity -> egw:
                1:1:boolean isCoolingDown() -> m2
            """.trimIndent() + "\n",
        )
        val mappings = Fabric2612Mappings.loadFromFiles(interJar, yarnJar, mojTxt)
        val yarnProj = tempDir.resolve("m8-yarn-mrv-pos")
        writeProject(
            yarnProj,
            "mappings \"net.fabricmc:yarn:1.21.1+build.3:v2\"",
            mapOf(
                "com/synth/demo/GatewayMixin.java" to """
                    package com.synth.demo;
                    import com.llamalad7.mixinextras.injector.ModifyReturnValue;
                    import net.minecraft.block.entity.EndGatewayBlockEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    @Mixin(EndGatewayBlockEntity.class)
                    public class GatewayMixin {
                        @ModifyReturnValue(method = "needsCooldownBeforeTeleporting", at = @At("RETURN"))
                        private boolean mod(boolean original) { return original; }
                    }
                """.trimIndent(),
                "com/synth/demo/ServerSpinMixin.java" to """
                    package com.synth.demo;
                    import com.llamalad7.mixinextras.injector.ModifyReturnValue;
                    import net.minecraft.server.MinecraftServer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    @Mixin(MinecraftServer.class)
                    public class ServerSpinMixin {
                        @ModifyReturnValue(method = "startServer", at = @At("RETURN"))
                        private static MinecraftServer onStart(MinecraftServer s) { return s; }
                    }
                """.trimIndent(),
            ),
        )
        val yarnRes = Fabric2612YarnToOfficialPass(Fabric2612SdkContext(null, mappings)).apply(yarnProj)
        assertTrue(yarnRes.refusals.isEmpty(), yarnRes.refusals.toString())
        val gw = yarnProj.resolve("src/main/java/com/synth/demo/GatewayMixin.java").readText()
        assertTrue(gw.contains("@ModifyReturnValue(method = \"isCoolingDown\""), gw)
        val srv = yarnProj.resolve("src/main/java/com/synth/demo/ServerSpinMixin.java").readText()
        assertTrue(srv.contains("@ModifyReturnValue(method = \"spin\""), srv)

        // Negative: MinecraftServer.isPvpAllowed() mixin AND call MUST fail closed with MISSING_TARGET_SDK!
        val negProj = tempDir.resolve("m8-pvp-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/PvpMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.MinecraftServer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(MinecraftServer.class)
                    public class PvpMixin {
                        @Inject(method = "isPvpAllowed", at = @At("HEAD"), cancellable = true)
                        private void noPvp(CallbackInfoReturnable<Boolean> cir) { cir.setReturnValue(false); }
                        public boolean check(MinecraftServer s) { return s.isPvpAllowed(); }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        val pvpRefusals = negRes.refusals.filter { it.ruleId == "fabric.h2.removed-minecraft-server-pvp-mixin" && it.reason.contains("MISSING_TARGET_SDK") }
        assertEquals(2, pvpRefusals.size, negRes.refusals.toString())
    }

    @Test
    fun `atomic staged writes preserve zero disk diff on analyze and on pass 2 3 or 4 refusals while flushing cleanly when zero refusals`() {
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-fabric-26.1.2")!!
        val migCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        fun snapshotFiles(root: Path): Map<String, String> =
            Files.walk(root).use { s ->
                s.filter { Files.isRegularFile(it) }.sorted().toList().associate { p ->
                    root.relativize(p).toString().replace('\\', '/') to p.readText()
                }
            }

        // 1. Clean 4-pass analyze() reads post-migration staged state (0 ValidationPass false positives!) AND writes 0 bytes to disk
        val cleanProj = tempDir.resolve("m9-atomic-clean")
        writeProject(
            cleanProj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/CleanMod.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.world.level.Level;
                    public class CleanMod {
                        public boolean client(Level w) { return w.isClientSide; }
                        public Identifier id() { return Identifier.of("demo", "test"); }
                    }
                """.trimIndent(),
            ),
        )
        val beforeClean = snapshotFiles(cleanProj)
        val provider = Fabric2612RulePackProvider()
        val analyzePasses = provider.create(migCtx, com.modporter.registry.PipelineOptions())
        val analyzeResults = analyzePasses.map { it.analyze(cleanProj) }
        assertTrue(analyzeResults.all { it.refusals.isEmpty() }, analyzeResults.flatMap { it.refusals }.toString())
        assertEquals(beforeClean, snapshotFiles(cleanProj), "analyze() must never mutate disk")

        // 2. Full 4-pass apply() with 0 refusals flushes all staged changes atomically once at ValidationPass
        val applyPasses = provider.create(migCtx, com.modporter.registry.PipelineOptions())
        val r1 = applyPasses[0].apply(cleanProj)
        val r2 = applyPasses[1].apply(cleanProj)
        val r3 = applyPasses[2].apply(cleanProj)
        assertTrue(listOf(r1, r2, r3).all { it.refusals.isEmpty() })
        assertEquals(beforeClean, snapshotFiles(cleanProj), "Passes 1-3 must buffer writes without mutating disk before ValidationPass")
        val r4 = applyPasses[3].apply(cleanProj)
        assertTrue(r4.refusals.isEmpty(), r4.refusals.toString())
        val migratedSrc = cleanProj.resolve("src/main/java/com/synth/demo/CleanMod.java").readText()
        assertTrue(migratedSrc.contains("import net.minecraft.resources.Identifier;"), migratedSrc)
        assertTrue(migratedSrc.contains("w.isClientSide()"), migratedSrc)

        // 3. Pass 2 refusal -> ZERO disk mutations across all files (including Pass 1 Yarn changes & Pass 3 Gradle/resources)
        val p2Fail = tempDir.resolve("m9-atomic-p2-fail")
        writeProject(
            p2Fail,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/GoodFile.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.Identifier;
                    public class GoodFile { public Identifier id() { return Identifier.of("demo", "ok"); } }
                """.trimIndent(),
                "com/synth/demo/RefusedPvp.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.MinecraftServer;
                    public class RefusedPvp { public boolean bad(MinecraftServer s) { return s.isPvpAllowed(); } }
                """.trimIndent(),
            ),
        )
        val beforeP2 = snapshotFiles(p2Fail)
        val p2Passes = provider.create(migCtx, com.modporter.registry.PipelineOptions())
        val p2Results = p2Passes.map { it.apply(p2Fail) }
        assertTrue(p2Results.any { it.refusals.isNotEmpty() })
        assertEquals(beforeP2, snapshotFiles(p2Fail), "Pass 2 refusal must leave zero disk diff across entire project")

        // 4. Pass 3 refusal (pack.mcmeta overlays) -> ZERO disk mutations (Pass 1 & 2 staged writes discarded!)
        val p3Fail = tempDir.resolve("m9-atomic-p3-fail")
        writeProject(
            p3Fail,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/GoodFile.java" to """
                    package com.synth.demo;
                    import net.minecraft.util.Identifier;
                    public class GoodFile { public Identifier id() { return Identifier.of("demo", "ok"); } }
                """.trimIndent(),
            ),
        )
        p3Fail.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":34,"description":"x"},"overlays":{"entries":[]}}""")
        val beforeP3 = snapshotFiles(p3Fail)
        val p3Passes = provider.create(migCtx, com.modporter.registry.PipelineOptions())
        val p3Results = p3Passes.map { it.apply(p3Fail) }
        assertTrue(p3Results[2].refusals.isNotEmpty(), p3Results.toString())
        assertEquals(beforeP3, snapshotFiles(p3Fail), "Pass 3 refusal must leave zero disk diff across entire project")

        // 5. Pass 4 refusal (ValidationPass catches remaining forbidden import) -> ZERO disk mutations (Passes 1-3 staged writes discarded!)
        val p4Fail = tempDir.resolve("m9-atomic-p4-fail")
        writeProject(
            p4Fail,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/GoodFile.java" to """
                    package com.synth.demo;
                    import net.minecraft.resources.ResourceLocation;
                    public class GoodFile { public ResourceLocation id() { return ResourceLocation.fromNamespaceAndPath("demo", "ok"); } }
                """.trimIndent(),
                "com/synth/demo/ObsoleteDrawContext.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.DrawContext;
                    public class ObsoleteDrawContext { public Class<?> c() { return DrawContext.class; } }
                """.trimIndent(),
            ),
        )
        val beforeP4 = snapshotFiles(p4Fail)
        val p4Passes = provider.create(migCtx, com.modporter.registry.PipelineOptions())
        val p4Results = p4Passes.map { it.apply(p4Fail) }
        assertTrue(p4Results[0].refusals.isEmpty() && p4Results[1].refusals.isEmpty() && p4Results[2].refusals.isEmpty(), p4Results.toString())
        assertTrue(p4Results[3].refusals.isNotEmpty(), p4Results.toString())
        assertEquals(beforeP4, snapshotFiles(p4Fail), "Pass 4 refusal must leave zero disk diff across entire project")
    }

    @Test
    fun `refuses fail-open profile cache shapes GameProfile isComplete isLegacy and mutating unary Player super args`() {
        val proj = tempDir.resolve("m9-fail-closed-gaps")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadCacheAndProfile.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    public class BadCacheAndProfile {
                        public void bareCache(MinecraftServer s) { Object c = s.getProfileCache(); }
                        public void orElseNull(MinecraftServer s, String n) { s.getProfileCache().get(n).orElse(null); }
                        public void methodRef(MinecraftServer s, String n) { s.getProfileCache().get(n).map(GameProfile::getId); }
                        public void escapeLambda(MinecraftServer s, String n) { s.getProfileCache().get(n).ifPresent(p -> consume(p)); }
                        public void identityLambda(MinecraftServer s, String n) { s.getProfileCache().get(n).map(p -> p); }
                        public void consume(Object o) {}
                        public boolean removedGp(GameProfile gp) { return gp.isComplete() || gp.isLegacy(); }
                        public static abstract class MutatingSuperPlayer extends Player {
                            public MutatingSuperPlayer(Level lvl, BlockPos pos, float yRot, GameProfile gp) {
                                super(lvl, pos, ++yRot, gp);
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        val cacheRefs = res.refusals.filter { it.ruleId == "fabric.h2.server-and-player-api" && it.reason.contains("NON_LOSSLESS_FEATURE") }
        assertTrue(cacheRefs.size >= 5, "Expected >=5 getProfileCache refusals, got: ${res.refusals}")
        val gpRefs = res.refusals.filter { it.ruleId == "fabric.h2.game-profile-record" && it.reason.contains("MISSING_TARGET_SDK") }
        assertEquals(2, gpRefs.size, "Expected 2 GameProfile isComplete/isLegacy refusals, got: ${res.refusals}")
        val superRefs = res.refusals.filter { it.ruleId == "fabric.h2.server-and-player-api" && it.reason.contains("EVALUATION_ORDER_UNSAFE") }
        assertEquals(1, superRefs.size, "Expected 1 mutating unary super() refusal, got: ${res.refusals}")
    }

    @Test
    fun `migrates AbstractButton onPress and extractContents 9-arg blit double translate RenderSystem GUI shader cleanup PlayerInfo profile and build gradle Fabric API module renames`() {
        val proj = tempDir.resolve("m9-client-gui-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/MyBtn.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.components.AbstractButton;
                    import net.minecraft.client.gui.narration.NarrationElementOutput;
                    import net.minecraft.network.chat.Component;
                    public class MyBtn extends AbstractButton {
                        public MyBtn(int x, int y, int w, int h, Component c) { super(x, y, w, h, c); }
                        @Override public void onPress() {}
                        @Override protected void renderWidget(GuiGraphics g, int mx, int my, float dt) {
                            super.renderWidget(g, mx, my, dt);
                        }
                        @Override protected void updateWidgetNarration(NarrationElementOutput out) {}
                    }
                """.trimIndent(),
                "com/synth/demo/MyHud.java" to """
                    package com.synth.demo;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.multiplayer.PlayerInfo;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.resources.ResourceLocation;
                    public class MyHud {
                        public Object draw(GuiGraphics g, ResourceLocation tex, PlayerInfo info) {
                            RenderSystem.setShader(GameRenderer::getPositionTexShader);
                            int prev = RenderSystem.getShaderTexture(0);
                            g.pose().pushPose();
                            g.pose().translate(9D, 0D, 0D);
                            g.blit(tex, 0, 0, 0, 0, 8, 8, 8, 8);
                            g.pose().popPose();
                            RenderSystem.setShaderTexture(0, prev);
                            return info.getProfile().getId();
                        }
                    }
                """.trimIndent(),
            ),
        )
        proj.resolve("build.gradle").writeText(
            """
            plugins { id 'fabric-loom' version '1.8-SNAPSHOT' }
            dependencies {
                mappings loom.officialMojangMappings()
                modImplementation fabricApi.module("fabric-resource-loader-v0", project.fabric_version)
                modRuntimeOnly fabricApi.module("fabric-key-binding-api-v1", project.fabric_version)
            }
            """.trimIndent()
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612GradleAndResourcePass(sdkCtx).apply(proj).refusals.isEmpty())

        val btn = proj.resolve("src/main/java/com/synth/demo/MyBtn.java").readText()
        assertTrue(btn.contains("import net.minecraft.client.input.InputWithModifiers;"), btn)
        assertTrue(btn.contains("public void onPress(InputWithModifiers modporter\$input)"), btn)
        assertTrue(btn.contains("protected void extractContents(GuiGraphicsExtractor g, int mx, int my, float dt)"), btn)
        assertTrue(btn.contains("this.extractDefaultSprite(g);"), btn)
        assertTrue(btn.contains("this.extractDefaultLabel(g.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE));"), btn)

        val hud = proj.resolve("src/main/java/com/synth/demo/MyHud.java").readText()
        assertFalse(hud.contains("getPositionTexShader"), hud)
        assertFalse(hud.contains("getShaderTexture"), hud)
        assertTrue(hud.contains("g.pose().translate((float) (9D), (float) (0D));"), hud)
        assertTrue(hud.contains("g.blit(RenderPipelines.GUI_TEXTURED, tex, 0, 0, (float) (0), (float) (0), 8, 8, 8, 8);"), hud)
        assertTrue(hud.contains("info.getProfile().id()"), hud)

        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("\"fabric-resource-loader-v1\""), bg)
        assertTrue(bg.contains("\"fabric-key-mapping-api-v1\""), bg)

        // Negative: unpaired getShaderTexture AND setShader(getPositionTexShader) with BufferBuilder MUST fail closed!
        val negProj = tempDir.resolve("m9-client-gui-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadRender.java" to """
                    package com.synth.demo;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import com.mojang.blaze3d.vertex.BufferBuilder;
                    import net.minecraft.client.renderer.GameRenderer;
                    public class BadRender {
                        public int bad(BufferBuilder bb) {
                            RenderSystem.setShader(GameRenderer::getPositionTexShader);
                            return RenderSystem.getShaderTexture(0);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        val rsRefs = negRes.refusals.filter { it.ruleId == "fabric.h2.render-system-cleanup" && it.reason.contains("MISSING_TARGET_SDK") }
        assertEquals(2, rsRefs.size, negRes.refusals.toString())
    }

    @Test
    fun `migrates PlayerTabOverlay mixin AbstractWidget render Villager updateTrades dynamic displayClientMessage and GuiMessage with fail-closed refusals`() {
        val proj = tempDir.resolve("m9-tab-widget-villager-pos")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/TabMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.GuiMessage;
                    import net.minecraft.client.GuiMessageTag;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.components.Button;
                    import net.minecraft.client.gui.components.PlayerFaceRenderer;
                    import net.minecraft.client.gui.components.PlayerTabOverlay;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.world.entity.npc.Villager;
                    import net.minecraft.world.entity.player.Player;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(PlayerTabOverlay.class)
                    public class TabMixin {
                        @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)I"))
                        private int onDraw(GuiGraphics g, Font f, Component c, int x, int y, int col) {
                            int r = g.drawString(f, c, x, y, col);
                            return r;
                        }
                        @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/PlayerFaceRenderer;draw(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/resources/ResourceLocation;IIIZZ)V"))
                        private void onFace(GuiGraphics g, ResourceLocation loc, int x, int y, int sz, boolean up, boolean hat) {
                            PlayerFaceRenderer.draw(g, loc, x, y, sz, up, hat);
                        }
                        public Object misc(Button b, GuiGraphics g, Villager v, Player p, boolean dyn, GuiMessage m, GuiMessageTag t) {
                            b.render(g, 1, 2, 0f);
                            v.updateTrades();
                            p.displayClientMessage(Component.literal("hi"), dyn);
                            return v.getVillagerData().getProfession();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val res = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val out = proj.resolve("src/main/java/com/synth/demo/TabMixin.java").readText()
        assertTrue(out.contains("import net.minecraft.client.multiplayer.chat.GuiMessage;"), out)
        assertTrue(out.contains("import net.minecraft.client.multiplayer.chat.GuiMessageTag;"), out)
        assertTrue(out.contains("method = \"extractRenderState\""), out)
        assertTrue(out.contains("Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"), out)
        assertTrue(out.contains("private void onDraw("), out)
        assertTrue(out.contains("g.text(f, c, x, y, col);"), out)
        assertTrue(out.contains("Lnet/minecraft/client/gui/components/PlayerFaceExtractor;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/resources/Identifier;IIIZZI)V"), out)
        assertTrue(out.contains("PlayerFaceExtractor.extractRenderState(g, loc, x, y, sz, up, hat, modporter\$color);"), out)
        assertTrue(out.contains("b.extractRenderState(g, 1, 2, 0f);"), out)
        assertTrue(out.contains("if (v.level() instanceof ServerLevel modporter\$sl)"), out)
        assertTrue(out.contains("LegacyEntityAndServerQueries.displayClientMessage(p, Component.literal(\"hi\"), dyn);"), out)
        assertTrue(out.contains("v.getVillagerData().profession().value()"), out)

        // Negative: non-trivial drawString redirect return AND side-effectful updateTrades() receiver MUST fail closed!
        val negProj = tempDir.resolve("m9-tab-villager-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadTab.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.components.PlayerTabOverlay;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.world.entity.npc.Villager;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(PlayerTabOverlay.class)
                    public class BadTab {
                        @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)I"))
                        private int badDraw(GuiGraphics g, Font f, Component c, int x, int y, int col) {
                            return g.drawString(f, c, x, y, col) + 5;
                        }
                        Villager make() { return null; }
                        void badTrades() { make().updateTrades(); }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.player-tab-overlay-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.villager-data-api" && it.reason.contains("EVALUATION_ORDER_UNSAFE") }, negRes.refusals.toString())
    }

    @Test
    fun `resolves Minecraft getGameProfile record accessors and refuses removed ChatScreen renderTooltip mixin target`() {
        val posProj = tempDir.resolve("m9-mc-profile-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ProfileName.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.Minecraft;
                    public class ProfileName {
                        public String who() { return Minecraft.getInstance().getGameProfile().getName(); }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/ProfileName.java").readText()
        assertTrue(out.contains("Minecraft.getInstance().getGameProfile().name()"), out)

        val negProj = tempDir.resolve("m9-chat-screen-tooltip-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ChatTipMixin.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.minecraft.client.gui.Font;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.screens.ChatScreen;
                    import net.minecraft.util.FormattedCharSequence;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(ChatScreen.class)
                    public class ChatTipMixin {
                        @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphics;renderTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V"))
                        private void hideTip(GuiGraphics g, Font f, List<? extends FormattedCharSequence> l, int x, int y) {}
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.gui-and-debug-mixins" && it.reason.contains("MISSING_TARGET_SDK") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates Gradle version catalog TOML fabric mod id placeholder and aw access widener`() {
        val proj = tempDir.resolve("m10-catalog-aw")
        Files.createDirectories(proj.resolve("src/main/java/com/synth/demo"))
        Files.createDirectories(proj.resolve("src/main/resources"))
        proj.resolve("settings.gradle").writeText(
            """
            dependencyResolutionManagement {
                versionCatalogs {
                    create("libs") {
                        from(files("libs.versions.toml"))
                    }
                }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("libs.versions.toml").writeText(
            """
            [versions]
            loom = "1.7.+"
            mc = "1.21.1"
            fl = "0.15.11"
            yarn = "1.21.1+build.3"

            [plugins]
            loom = { id = "fabric-loom", version.ref = "loom" }

            [libraries]
            mc = { group = "mojang", name = "minecraft", version.ref = "mc" }
            fl = { group = "net.fabricmc", name = "fabric-loader", version.ref = "fl" }
            yarn = { group = "net.fabricmc", name = "yarn", version.ref = "yarn" }
            """.trimIndent() + "\n"
        )
        proj.resolve("gradle.properties").writeText("modId=catalogdemo\n")
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                alias libs.plugins.loom
            }
            dependencies {
                minecraft libs.mc
                mappings variantOf(libs.yarn) { classifier "v2" }
                modImplementation libs.fl
            }
            githubRelease {
                token = System.getenv("GITHUB_TOKEN")
                releaseAssets = remapJar
            }
            curseforge {
                def mainFile = upload(projectId, remapJar)
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"${'$'}{modId}","version":"1.0.0","depends":{"fabricloader":">=0.15.11","minecraft":">=1.21"}}"""
        )
        proj.resolve("src/main/resources/demo.aw").writeText("accessWidener\tv2\tnamed\naccessible\tclass\tnet/minecraft/world/level/Level\n")
        proj.resolve("src/main/java/com/synth/demo/CatMod.java").writeText(
            """
            package com.synth.demo;
            import net.minecraft.util.Identifier;
            public class CatMod {
                public Identifier id() { return Identifier.of("catalogdemo", "a"); }
            }
            """.trimIndent()
        )
        val info = Fabric2612ProjectLayout.inspect(proj)
        assertEquals("catalogdemo", info.modId)
        assertEquals(Fabric2612ProjectLayout.MappingMode.YARN, info.mappingMode)

        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612GradleAndResourcePass(sdkCtx).apply(proj).refusals.isEmpty())
        val toml = proj.resolve("libs.versions.toml").readText()
        assertTrue(toml.contains("""id = "net.fabricmc.fabric-loom""""), toml)
        assertTrue(toml.contains("""loom = "1.17.21""""), toml)
        assertTrue(toml.contains("""mc = "26.1.2""""), toml)
        assertTrue(toml.contains("""group = "com.mojang""""), toml)
        assertTrue(toml.contains("""fl = "0.19.5""""), toml)
        val bg = proj.resolve("build.gradle").readText()
        assertFalse(bg.contains("mappings variantOf"), bg)
        assertTrue(bg.contains("implementation libs.fl"), bg)
        assertTrue(bg.contains("""token = System.getenv("GITHUB_TOKEN") ?: """""), bg)
        assertTrue(bg.contains("releaseAssets = jar"), bg)
        assertTrue(bg.contains("upload(projectId, jar)"), bg)
        val aw = proj.resolve("src/main/resources/demo.aw").readText()
        assertTrue(aw.startsWith("accessWidener\tv2\tofficial"), aw)
    }

    @Test
    fun `migrates ServerPlayer shadow serverLevel and Level getLevelData isRaining with fail-closed standalone LevelData refusal`() {
        val posProj = tempDir.resolve("m10-server-level-rain-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/SpMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.server.level.ServerLevel;
                    import net.minecraft.server.level.ServerPlayer;
                    import net.minecraft.world.level.Level;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(ServerPlayer.class)
                    public abstract class SpMixin {
                        @Shadow public abstract ServerLevel serverLevel();
                        public boolean check(Level lvl) {
                            return this.serverLevel().getLevelData().isRaining() || lvl.getLevelData().isThundering();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/SpMixin.java").readText()
        assertTrue(out.contains("public abstract ServerLevel level();"), out)
        assertTrue(out.contains("this.level().isRaining()"), out)
        assertTrue(out.contains("lvl.isThundering()"), out)

        val negProj = tempDir.resolve("m10-leveldata-rain-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadRain.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.storage.LevelData;
                    public class BadRain {
                        public boolean wet(LevelData data) { return data.isRaining(); }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.server-and-player-api" && it.reason.contains("MISSING_TARGET_SDK") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates Inventory items and selected private fields with fail-closed refusals on unsafe mutations`() {
        val posProj = tempDir.resolve("m10-inventory-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/InvHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.player.Inventory;
                    import net.minecraft.world.item.ItemStack;
                    public class InvHelper {
                        public ItemStack pick(Inventory inv, int idx) {
                            inv.selected = idx;
                            int cur = inv.selected;
                            return inv.items.get(cur);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/InvHelper.java").readText()
        assertTrue(out.contains("inv.setSelectedSlot(idx);"), out)
        assertTrue(out.contains("inv.getSelectedSlot()"), out)
        assertTrue(out.contains("inv.getNonEquipmentItems().get(cur)"), out)

        val negProj = tempDir.resolve("m10-inventory-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadInv.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.player.Inventory;
                    public class BadInv {
                        public int bad(Inventory inv) {
                            inv.selected++;
                            inv.selected += 2;
                            inv.items = null;
                            return (inv.selected = 0);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        val invRefs = negRes.refusals.filter { it.ruleId == "fabric.h2.player-inventory-api" }
        assertEquals(4, invRefs.size, negRes.refusals.toString())
    }

    @Test
    fun `migrates SoundInstance SoundEvent BlockableEventLoop InteractionResult shouldSwing motion packet and inherited mixin field`() {
        val proj = tempDir.resolve("m10-sound-packet-mixin")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/SoundAndMotion.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.resources.sounds.SoundInstance;
                    import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
                    import net.minecraft.sounds.SoundEvent;
                    import net.minecraft.world.InteractionResult;
                    public class SoundAndMotion {
                        public void init() {
                            ClientLifecycleEvents.CLIENT_STARTED.register(c -> c.getSoundManager().registerListener((s, e, r) -> {}));
                        }
                        public double check(Minecraft mc, SoundInstance si, SoundEvent se, InteractionResult res, ClientboundSetEntityMotionPacket pkt) {
                            mc.tell(() -> {});
                            boolean sw = res.shouldSwing();
                            return (sw ? 1 : 0) + si.getLocation().hashCode() + se.getLocation().hashCode() + pkt.getId() + pkt.getXa() + pkt.getYa() + pkt.getZa();
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/NetMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.network.ClientCommonNetworkHandler;
                    import net.minecraft.client.network.ClientPlayNetworkHandler;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ClientPlayNetworkHandler.class)
                    public abstract class NetMixin extends ClientCommonNetworkHandler {
                        public boolean onThread() { return client.isOnThread(); }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        assertTrue(Fabric2612YarnToOfficialPass(sdkCtx).apply(proj).refusals.isEmpty())
        assertTrue(Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj).refusals.isEmpty())

        val sm = proj.resolve("src/main/java/com/synth/demo/SoundAndMotion.java").readText()
        assertTrue(sm.contains(".addListener("), sm)
        assertTrue(sm.contains("mc.execute("), sm)
        assertTrue(sm.contains("LegacyEntityAndServerQueries.shouldSwing(res)"), sm)
        assertTrue(sm.contains("si.getIdentifier()"), sm)
        assertTrue(sm.contains("se.location()"), sm)
        assertTrue(sm.contains("pkt.id()"), sm)
        assertTrue(sm.contains("pkt.movement().x()"), sm)
        assertTrue(sm.contains("pkt.movement().y()"), sm)
        assertTrue(sm.contains("pkt.movement().z()"), sm)

        val nm = proj.resolve("src/main/java/com/synth/demo/NetMixin.java").readText()
        assertTrue(nm.contains("return minecraft.isOnThread();"), nm)
    }

    @Test
    fun `migrates Panorama BoatMixin Style FontDescription Resource DynamicTexture Screen modifiers cameraEntity and entity moves with fail-closed non-1024 panorama refusal`() {
        val posProj = tempDir.resolve("m10-client-boat-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ClientMisc.java" to """
                    package com.synth.demo;
                    import com.mojang.blaze3d.platform.InputConstants;
                    import com.mojang.blaze3d.platform.NativeImage;
                    import java.io.File;
                    import java.io.InputStream;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.gui.screens.Screen;
                    import net.minecraft.client.renderer.texture.DynamicTexture;
                    import net.minecraft.network.chat.Style;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.server.packs.resources.Resource;
                    import net.minecraft.world.entity.animal.PolarBear;
                    import net.minecraft.world.entity.animal.Cow;
                    import net.minecraft.world.entity.animal.Panda;
                    import net.minecraft.world.entity.npc.WanderingTrader;
                    public class ClientMisc {
                        public Object run(Minecraft mc, File dir, Style st, ResourceLocation fontId, Resource res, NativeImage img, PolarBear b, Cow c, Panda p, WanderingTrader wt) throws Exception {
                            mc.grabPanoramixScreenshot(dir, 1024, 1024);
                            boolean sh = Screen.hasShiftDown();
                            boolean kd = InputConstants.isKeyDown(mc.getWindow().getWindow(), 340);
                            Object cam = mc.cameraEntity;
                            Style st2 = st.withUnderline(true).withFont(fontId);
                            InputStream is = res.getInputStream();
                            DynamicTexture dt = new DynamicTexture(img);
                            return sh && kd ? cam : (st2 != null && is != null ? dt : b != null && c != null && p != null ? wt : null);
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/BoatFallMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.vehicle.Boat;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(Boat.class)
                    public class BoatFallMixin {
                        @Redirect(method = "getStatus", at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/vehicle/Boat;status:Lnet/minecraft/world/entity/vehicle/Boat${'$'}Status;"))
                        private Boat.Status onStatus(Boat boat) {
                            return Boat.Status.ON_LAND;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/CowGoalsMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.animal.Cow;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Cow.class)
                    public class CowGoalsMixin {
                        @Inject(method = "registerGoals", at = @At("TAIL"))
                        private void addGoal(CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/FluidStream.java" to """
                    package com.synth.demo;
                    import java.util.List;
                    import net.fabricmc.fabric.api.tag.convention.v1.ConventionalBiomeTags;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    public class FluidStream {
                        public List<Object> all() {
                            Object b = ConventionalBiomeTags.OCEAN;
                            Object m = ConventionalBiomeTags.MOUNTAIN;
                            return BuiltInRegistries.FLUID.keySet().stream().map(id -> b != null && m != null ? BuiltInRegistries.FLUID.get(id) : null).toList();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())

        val cm = posProj.resolve("src/main/java/com/synth/demo/ClientMisc.java").readText()
        assertTrue(cm.contains("mc.grabPanoramixScreenshot(dir);"), cm)
        assertTrue(cm.contains("Minecraft.getInstance().hasShiftDown()"), cm)
        assertTrue(cm.contains("InputConstants.isKeyDown(mc.getWindow(), 340)"), cm)
        assertTrue(cm.contains("mc.getCameraEntity()"), cm)
        assertTrue(cm.contains("st.withUnderlined(true).withFont(new FontDescription.Resource(fontId))"), cm)
        assertTrue(cm.contains("res.open()"), cm)
        assertTrue(cm.contains("""new DynamicTexture(() -> "modporter_dynamic", img)"""), cm)
        assertTrue(cm.contains("import net.minecraft.world.entity.animal.polarbear.PolarBear;"), cm)
        assertTrue(cm.contains("import net.minecraft.world.entity.animal.cow.Cow;"), cm)
        assertTrue(cm.contains("import net.minecraft.world.entity.animal.panda.Panda;"), cm)
        assertTrue(cm.contains("import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;"), cm)

        val bm = posProj.resolve("src/main/java/com/synth/demo/BoatFallMixin.java").readText()
        assertTrue(bm.contains("import net.minecraft.world.entity.vehicle.boat.AbstractBoat;"), bm)
        assertTrue(bm.contains("@Mixin(AbstractBoat.class)"), bm)
        assertTrue(bm.contains("Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;status:Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat\$Status;"), bm)
        assertTrue(bm.contains("private AbstractBoat.Status onStatus(AbstractBoat boat)"), bm)
        assertTrue(bm.contains("return AbstractBoat.Status.ON_LAND;"), bm)

        val cgm = posProj.resolve("src/main/java/com/synth/demo/CowGoalsMixin.java").readText()
        assertTrue(cgm.contains("import net.minecraft.world.entity.animal.cow.AbstractCow;"), cgm)
        assertTrue(cgm.contains("@Mixin(AbstractCow.class)"), cgm)
        assertFalse(cgm.contains("import net.minecraft.world.entity.animal.cow.Cow;"), cgm)

        val fs = posProj.resolve("src/main/java/com/synth/demo/FluidStream.java").readText()
        assertTrue(fs.contains("import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBiomeTags;"), fs)
        assertTrue(fs.contains("ConventionalBiomeTags.IS_OCEAN"), fs)
        assertTrue(fs.contains("ConventionalBiomeTags.IS_MOUNTAIN"), fs)
        assertTrue(fs.contains("BuiltInRegistries.FLUID.getValue(id)"), fs)

        val negProj = tempDir.resolve("m10-panorama-boat-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadPano.java" to """
                    package com.synth.demo;
                    import java.io.File;
                    import net.minecraft.client.Minecraft;
                    import net.fabricmc.fabric.api.tag.convention.v1.ConventionalBiomeTags;
                    public class BadPano {
                        public Object take(Minecraft mc, File dir) {
                            mc.grabPanoramixScreenshot(dir, 2048, 2048);
                            return ConventionalBiomeTags.UNKNOWN_LEGACY_BIOME;
                        }
                    }
                """.trimIndent(),
                "com/synth/demo/BadBoatFall.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.vehicle.Boat;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(Boat.class)
                    public class BadBoatFall {
                        @Redirect(method = "checkFallDamage", at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/vehicle/Boat;" + "status:Lnet/minecraft/world/entity/vehicle/Boat${'$'}Status;"))
                        private Boat.Status onStatus(Boat boat) { return Boat.Status.ON_LAND; }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.panorama-screenshot" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.boat-mixin" && it.reason.contains("MISSING_TARGET_SDK") }, negRes.refusals.toString())
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.conventional-tags-v2" && it.reason.contains("MISSING_TARGET_SDK") }, negRes.refusals.toString())
    }

    @Test
    fun `resolves inherited superclass and anonymous subclass ClientLevel fields for level random height and dimension rules`() {
        val proj = tempDir.resolve("m10-anon-super-field")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BaseSound.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.multiplayer.ClientLevel;
                    public abstract class BaseSound {
                        protected ClientLevel level;
                        public abstract int compute();
                    }
                """.trimIndent(),
                "com/synth/demo/SubSound.java" to """
                    package com.synth.demo;
                    public abstract class SubSound extends BaseSound {}
                """.trimIndent(),
                "com/synth/demo/UseSound.java" to """
                    package com.synth.demo;
                    public class UseSound {
                        public BaseSound make() {
                            return new SubSound() {
                                @Override
                                public int compute() {
                                    int r = level.random.nextInt(10);
                                    int hi = level.getMaxBuildHeight() - level.getMinBuildHeight();
                                    return r + hi + level.dimension().location().hashCode();
                                }
                            };
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val out = proj.resolve("src/main/java/com/synth/demo/UseSound.java").readText()
        assertTrue(out.contains("level.getRandom().nextInt(10)"), out)
        assertTrue(out.contains("level.getMaxY()"), out)
        assertTrue(out.contains("level.getMinY()"), out)
        assertTrue(out.contains("level.dimension().identifier()"), out)
    }

    @Test
    fun `folds concatenated Yarn mixin target strings and refuses Boat checkFallDamage status with zero disk diff`() {
        val proj = tempDir.resolve("m10-concat-boat-refusal")
        writeProject(
            proj,
            """mappings "net.fabricmc:yarn:1.21.1+build.3:v2"""",
            mapOf(
                "com/synth/demo/BoatConcatMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.entity.vehicle.BoatEntity;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(BoatEntity.class)
                    public class BoatConcatMixin {
                        @Redirect(method = "checkFallDamage", at = @At(value = "FIELD", target = "Lnet/minecraft/entity/vehicle/BoatEntity;" + "status:Lnet/minecraft/entity/vehicle/BoatEntity${'$'}Location;"))
                        private BoatEntity.Location onStatus(BoatEntity boat) { return BoatEntity.Location.ON_LAND; }
                    }
                """.trimIndent(),
            ),
        )
        val origJava = proj.resolve("src/main/java/com/synth/demo/BoatConcatMixin.java").readText()
        val origGradle = proj.resolve("build.gradle").readText()
        val fullSdk = Fabric2612SdkContext(null, deferFlush = true)
        val passes = listOf(
            Fabric2612YarnToOfficialPass(fullSdk),
            Fabric2612VanillaAndFabricApiPass(fullSdk),
            Fabric2612GradleAndResourcePass(fullSdk),
            Fabric2612ValidationPass(fullSdk),
        )
        val allRefusals = passes.flatMap { it.apply(proj).refusals }
        assertTrue(allRefusals.any { it.ruleId == "fabric.h2.boat-mixin" && it.reason.contains("MISSING_TARGET_SDK") }, allRefusals.toString())
        assertEquals(origJava, proj.resolve("src/main/java/com/synth/demo/BoatConcatMixin.java").readText())
        assertEquals(origGradle, proj.resolve("build.gradle").readText())
    }

    @Test
    fun `migrates GameRenderer pick 4-arg mixin to static LocalPlayer pick and fails closed on mixed or shadowed GameRenderer mixins`() {
        val posProj = tempDir.resolve("m10-gamerenderer-pick-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/PickMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.phys.HitResult;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    @Mixin(GameRenderer.class)
                    public class PickMixin {
                        private boolean flag = false;
                        @ModifyVariable(method = "pick", at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/world/phys/HitResult;getLocation()Lnet/minecraft/world/phys/Vec3;"), ordinal = 0)
                        private HitResult capture(HitResult hit, Entity camera, double blockRange, double entityRange, float dt) {
                            flag = hit != null;
                            return hit;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/PickMixin.java").readText()
        assertTrue(out.contains("import net.minecraft.client.player.LocalPlayer;"), out)
        assertFalse(out.contains("import net.minecraft.client.renderer.GameRenderer;"), out)
        assertTrue(out.contains("@Mixin(LocalPlayer.class)"), out)
        assertTrue(out.contains("private static boolean flag = false;"), out)
        assertTrue(out.contains("private static HitResult capture("), out)
        assertTrue(out.contains("""method = "pick(Lnet/minecraft/world/entity/Entity;DDF)Lnet/minecraft/world/phys/HitResult;""""), out)

        val negProj = tempDir.resolve("m10-gamerenderer-pick-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadPickMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.world.phys.HitResult;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(GameRenderer.class)
                    public class BadPickMixin {
                        @Shadow private float fov;
                        @ModifyVariable(method = "pick", at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/world/phys/HitResult;getLocation()Lnet/minecraft/world/phys/Vec3;"), ordinal = 0)
                        private HitResult capture(HitResult hit) { return hit; }
                        @Inject(method = "tick", at = @At("HEAD"))
                        private void onTick(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.game-renderer-pick-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates GlUtil GpuDevice GameRenderer renderDistance withStyle lambda Optional Resource get and fails closed on unknown GlUtil methods`() {
        val posProj = tempDir.resolve("m11-glutil-tiers-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ClientProbe.java" to """
                    package com.synth.demo;
                    import com.mojang.blaze3d.platform.GlUtil;
                    import java.io.IOException;
                    import java.io.InputStream;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.resources.ResourceLocation;
                    import net.minecraft.server.packs.resources.ResourceManager;
                    public class ClientProbe {
                        public String info() {
                            float d = Minecraft.getInstance().gameRenderer.getRenderDistance();
                            Component c = Component.literal("hi").withStyle(s -> s.withUnderline(true));
                            return d + ":" + c.getString() + ":" + GlUtil.getRenderer() + ":" + GlUtil.getOpenGLVersion() + ":" + GlUtil.getVendor();
                        }
                        public InputStream load(ResourceManager rm, ResourceLocation id) throws IOException {
                            return rm.getResource(id).get().getInputStream();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/ClientProbe.java").readText()
        assertFalse(out.contains("import com.mojang.blaze3d.platform.GlUtil;"), out)
        assertTrue(out.contains("RenderSystem.getDevice().getRenderer()"), out)
        assertTrue(out.contains("RenderSystem.getDevice().getVersion()"), out)
        assertTrue(out.contains("RenderSystem.getDevice().getVendor()"), out)
        assertTrue(out.contains("Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0F"), out)
        assertTrue(out.contains("s.withUnderlined(true)"), out)
        assertTrue(out.contains("rm.getResource(id).get().open()"), out)

        val negProj = tempDir.resolve("m11-glutil-tiers-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadGlUtil.java" to """
                    package com.synth.demo;
                    import com.mojang.blaze3d.platform.GlUtil;
                    public class BadGlUtil {
                        public String cpu() { return GlUtil.getCpuInfo(); }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.gl-util-to-gpu-device" && it.reason.contains("MISSING_TARGET_SDK") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates ClientLevel effects getCloudHeight via LegacyClientLevelCompat and fails closed on other DimensionSpecialEffects calls`() {
        val posProj = tempDir.resolve("m11-cloud-height-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/CloudCheck.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.multiplayer.ClientLevel;
                    import net.minecraft.world.level.Level;
                    public class CloudCheck {
                        public static float cloudY(Level level) {
                            if (level instanceof ClientLevel clientLevel) {
                                return clientLevel.effects().getCloudHeight();
                            }
                            return 0.0F;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val posRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/CloudCheck.java").readText()
        assertTrue(out.contains("LegacyClientLevelCompat.getCloudHeight(clientLevel)"), out)
        assertTrue(sdkCtx.generatedJava(posProj.toAbsolutePath().normalize()).any { it.relPath.endsWith("LegacyClientLevelCompat.java") })

        val negProj = tempDir.resolve("m11-cloud-height-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadEffects.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.multiplayer.ClientLevel;
                    public class BadEffects {
                        public Object sky(ClientLevel level) { return level.effects().skyType(); }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.client-level-cloud-height" && it.reason.contains("MISSING_TARGET_SDK") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates WorldRenderEvents START unused-ctx lambda to LevelRenderEvents START_MAIN and fails closed when ctx is used or event unsupported`() {
        val posProj = tempDir.resolve("m11-wre-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/RenderHook.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
                    public class RenderHook {
                        public void init() {
                            WorldRenderEvents.START.register((ctx) -> {
                                System.out.println("tick");
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/RenderHook.java").readText()
        assertTrue(out.contains("import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;"), out)
        assertFalse(out.contains("WorldRenderEvents"), out)
        assertTrue(out.contains("LevelRenderEvents.START_MAIN.register("), out)

        val negProj = tempDir.resolve("m11-wre-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadRenderHook.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
                    public class BadRenderHook {
                        public void init() {
                            WorldRenderEvents.START.register((ctx) -> {
                                System.out.println(ctx.camera());
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.world-render-events" && it.reason.contains("MISSING_TARGET_SDK") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates EntityType is TagKey CauldronInteraction map put via CauldronDispatcherInvoker ItemInteractionResult lambda and fails closed on unsupported map access`() {
        val posProj = tempDir.resolve("m11-entity-cauldron-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/MyTags.java" to """
                    package com.synth.demo;
                    import net.minecraft.tags.TagKey;
                    import net.minecraft.world.entity.EntityType;
                    public class MyTags {
                        public static final TagKey<EntityType<?>> SKIP = null;
                    }
                """.trimIndent(),
                "com/synth/demo/CauldronAndEntity.java" to """
                    package com.synth.demo;
                    import static net.minecraft.core.cauldron.CauldronInteraction.WATER;
                    import net.minecraft.core.cauldron.CauldronInteraction;
                    import net.minecraft.world.ItemInteractionResult;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.item.Items;
                    public class CauldronAndEntity {
                        public static final CauldronInteraction ACTION = (state, level, pos, player, hand, stack) -> {
                            return ItemInteractionResult.sidedSuccess(level.isClientSide);
                        };
                        public void register(Entity e) {
                            if (e.getType().is(MyTags.SKIP)) {
                                WATER.map().put(Items.SAND, ACTION);
                            }
                        }
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val posRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/CauldronAndEntity.java").readText()
        assertTrue(out.contains("e.getType().builtInRegistryHolder().is(MyTags.SKIP)"), out)
        assertTrue(out.contains("CauldronDispatcherInvoker"), out)
        assertTrue(out.contains("CauldronInteractions.WATER).modporter\$put(Items.SAND, ACTION)"), out)
        assertTrue(out.contains("InteractionResult.SUCCESS : InteractionResult.CONSUME"), out)
        assertFalse(out.contains("ItemInteractionResult"), out)
        assertTrue(sdkCtx.commonMixins(posProj.toAbsolutePath().normalize()).contains("CauldronDispatcherInvoker"))

        val negProj = tempDir.resolve("m11-cauldron-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadCauldron.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.cauldron.CauldronInteraction;
                    public class BadCauldron {
                        public int size() { return CauldronInteraction.WATER.map().size(); }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.cauldron-interaction" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `separates 2D GuiGraphics Matrix3x2fStack from 3D PoseStack migrates Official GuiGraphics setColor 9-arg blitSprite and preserves 3D PoseStack`() {
        val proj = tempDir.resolve("m11-pose-2d-3d")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/HudAndHand.java" to """
                    package com.synth.demo;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import com.mojang.math.Axis;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.resources.ResourceLocation;
                    public class HudAndHand {
                        public void drawHud(GuiGraphics gg, ResourceLocation sprite) {
                            PoseStack m = gg.pose();
                            m.pushPose();
                            m.translate(10, 20, 0);
                            m.mulPose(Axis.ZP.rotationDegrees(45.0F));
                            gg.setColor(1f, 0.5f, 0.5f, 1f);
                            gg.blitSprite(sprite, 9, 9, 1, 0, 10, 20, 8, 9);
                            m.popPose();
                        }
                        public void render3D(PoseStack poseStack) {
                            poseStack.pushPose();
                            poseStack.translate(1.0, 2.0, 3.0);
                            poseStack.mulPose(Axis.YP.rotationDegrees(90.0F));
                            poseStack.popPose();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val out = proj.resolve("src/main/java/com/synth/demo/HudAndHand.java").readText()
        // 2D GUI pose converted to Matrix3x2fStack
        assertTrue(out.contains("Matrix3x2fStack m = gg.pose();"), out)
        assertTrue(out.contains("m.pushMatrix();"), out)
        assertTrue(out.contains("m.translate(10, 20);"), out)
        assertTrue(out.contains("m.rotate(((float) Math.toRadians(45.0F)));"), out)
        assertTrue(out.contains("GuiTintState.setColor(1f, 0.5f, 0.5f, 1f);"), out)
        assertTrue(out.contains("gg.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, 9, 9, 1, 0, 10, 20, 8, 9, GuiTintState.color());"), out)
        // 3D PoseStack strictly preserved!
        assertTrue(out.contains("public void render3D(PoseStack poseStack)"), out)
        assertTrue(out.contains("poseStack.pushPose();"), out)
        assertTrue(out.contains("poseStack.translate(1.0, 2.0, 3.0);"), out)
        assertTrue(out.contains("poseStack.mulPose(Axis.YP.rotationDegrees(90.0F));"), out)
        assertTrue(out.contains("poseStack.popPose();"), out)
    }

    @Test
    fun `migrates gradle-daemon-jvm toolchainVersion remapJar blocks Parchment removal common 2612 API renames and prevents same-CU import collisions`() {
        val proj = tempDir.resolve("m11-gradle-and-common-api")
        writeProject(
            proj,
            """
                def (parchmentMcVersion, parchmentDate) = getLatestParchmentVersions(minecraftRelease)
                ext.parchmentMcVersion = parchmentMcVersion
                ext.parchmentDate = parchmentDate
                repositories {
                    parchment()
                }
                dependencies {
                    minecraft "com.mojang:minecraft:1.21.1"
                    mappings loom.layered() {
                        officialMojangMappings()
                        parchment("org.parchmentmc.data:parchment-1.21.1:2024.08.04@zip")
                    }
                }
            """.trimIndent(),
            mapOf(
                "com/synth/demo/TrimMaterial.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.Camera;
                    import net.minecraft.client.gui.components.ChatComponent;
                    import net.minecraft.client.player.LocalPlayer;
                    import net.minecraft.core.RegistryAccess;
                    import net.minecraft.network.chat.Component;
                    import net.minecraft.sounds.SoundEvents;
                    import net.minecraft.sounds.SoundSource;
                    import net.minecraft.world.effect.MobEffects;
                    import net.minecraft.world.item.ItemStack;
                    import net.minecraft.world.item.JukeboxSong;
                    import net.minecraft.world.item.armortrim.TrimMaterial;
                    import net.minecraft.world.item.enchantment.EnchantmentInstance;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Blocks;
                    public class TrimMaterial {
                        public Object check(Level lvl, LocalPlayer p, Camera cam, ChatComponent chat, EnchantmentInstance ei, ItemStack st) {
                            chat.addMessage(Component.literal("ok"));
                            lvl.playSound(p, p.blockPosition(), SoundEvents.GENERIC_EAT, SoundSource.PLAYERS, 1f, 1f);
                            lvl.playSound(p, p.blockPosition(), SoundEvents.LEASH_KNOT_PLACE, SoundSource.NEUTRAL, 1f, 1f);
                            boolean j = p.input.jumping;
                            var song = JukeboxSong.fromStack(lvl.registryAccess(), st);
                            return "" + Blocks.CHAIN + MobEffects.MOVEMENT_SLOWDOWN + cam.getPosition() + ei.enchantment + ei.level + j + song;
                        }
                    }
                """.trimIndent(),
            ),
        )
        Files.createDirectories(proj.resolve("gradle"))
        proj.resolve("gradle/gradle-daemon-jvm.properties").writeText("toolchainVersion=21\n")
        Files.writeString(proj.resolve("build.gradle"), """
            remapJar {
                dependsOn(shadowJar)
                mustRunAfter(shadowJar)
                inputFile = file(shadowJar.archivePath)
            }
            unifiedPublishing {
                mainPublication remapJar
            }
        """.trimIndent(), java.nio.file.StandardOpenOption.APPEND)

        val sdkCtx = Fabric2612SdkContext(null)
        val aRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(aRes.refusals.isEmpty(), aRes.refusals.toString())
        val gRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(gRes.refusals.isEmpty(), gRes.refusals.toString())

        val javaOut = proj.resolve("src/main/java/com/synth/demo/TrimMaterial.java").readText()
        assertFalse(javaOut.contains("import net.minecraft.world.item.equipment.trim.TrimMaterial;"), "Must not collide with own class TrimMaterial: $javaOut")
        assertTrue(javaOut.contains("chat.addClientSystemMessage("), javaOut)
        assertTrue(javaOut.contains("SoundEvents.GENERIC_EAT.value()"), javaOut)
        assertTrue(javaOut.contains("SoundEvents.LEAD_TIED"), javaOut)
        assertTrue(javaOut.contains("p.input.keyPresses.jump()"), javaOut)
        assertTrue(javaOut.contains("lvl.registryAccess();"), javaOut)
        assertTrue(javaOut.contains("JukeboxSong.fromStack(st)"), javaOut)
        assertTrue(javaOut.contains("Blocks.IRON_CHAIN"), javaOut)
        assertTrue(javaOut.contains("MobEffects.SLOWNESS"), javaOut)
        assertTrue(javaOut.contains("cam.position()"), javaOut)
        assertTrue(javaOut.contains("ei.enchantment()"), javaOut)
        assertTrue(javaOut.contains("ei.level()"), javaOut)

        val djOut = proj.resolve("gradle/gradle-daemon-jvm.properties").readText()
        assertTrue(djOut.contains("toolchainVersion=25"), djOut)
        val bgOut = proj.resolve("build.gradle").readText()
        assertFalse(bgOut.contains("getLatestParchmentVersions"), bgOut)
        assertFalse(bgOut.contains("parchment()"), bgOut)
        assertFalse(bgOut.contains("remapJar {"), bgOut)
        assertTrue(bgOut.contains("mainPublication shadowJar"), bgOut)
        assertTrue(bgOut.contains("assemble.dependsOn(shadowJar)"), bgOut)
        assertFalse(bgOut.contains("mainPublication jar"), bgOut)

        // Negative: assigning ClientInput.jumping (immutable record in 26.1.2) MUST fail closed!
        val negProj = tempDir.resolve("m11-input-assign-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadInput.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.player.LocalPlayer;
                    public class BadInput {
                        public void force(LocalPlayer p) { p.input.jumping = true; }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.client-chat-and-camera-api" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates Player init mixin dropping unused BlockPos and float params and fails closed if referenced`() {
        val posProj = tempDir.resolve("m11-player-ctor-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/PlayerInitMixin.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Player.class)
                    public abstract class PlayerInitMixin {
                        @Inject(at = @At("TAIL"), method = "<init>")
                        private void onConstruct(Level level, BlockPos pos, float yaw, GameProfile profile, CallbackInfo ci) {
                            System.out.println(profile.getName());
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/PlayerInitMixin.java").readText()
        assertTrue(out.contains("onConstruct(Level level, GameProfile profile, CallbackInfo ci)"), out)
        assertFalse(out.contains("BlockPos"), out)
        assertTrue(out.contains("profile.name()"), out)

        val negProj = tempDir.resolve("m11-player-ctor-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadPlayerInitMixin.java" to """
                    package com.synth.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.entity.player.Player;
                    import net.minecraft.world.level.Level;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Player.class)
                    public abstract class BadPlayerInitMixin {
                        @Inject(at = @At("TAIL"), method = "<init>")
                        private void onConstruct(Level level, BlockPos pos, float yaw, GameProfile profile, CallbackInfo ci) {
                            System.out.println(pos);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.player-ctor-mixin" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates DeltaTracker Timer advanceTime true and unused false and fails closed on dynamic or value-used false`() {
        val posProj = tempDir.resolve("m11-delta-tracker-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/TickDriver.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.DeltaTracker;
                    public class TickDriver {
                        public static DeltaTracker.Timer timer = null;
                        public int run(long now) {
                            timer.advanceTime(now, false);
                            return timer.advanceTime(now, true);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/TickDriver.java").readText()
        assertTrue(out.contains("timer.advanceRealTime(now);"), out)
        assertTrue(out.contains("return timer.advanceGameTime(now);"), out)

        val negProj = tempDir.resolve("m11-delta-tracker-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadTickDriver.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.DeltaTracker;
                    public class BadTickDriver {
                        public int run(DeltaTracker.Timer timer, long now, boolean flag) {
                            int a = timer.advanceTime(now, flag);
                            int b = timer.advanceTime(now, false);
                            return a + b;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertEquals(2, negRes.refusals.count { it.ruleId == "fabric.h2.delta-tracker-timer" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `updates unused Entity interact Shadow to 3-arg Vec3 signature and fails closed if called`() {
        val posProj = tempDir.resolve("m11-entity-interact-pos")
        writeProject(
            posProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/EntityMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.InteractionResult;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.player.Player;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Entity.class)
                    public abstract class EntityMixin {
                        @Shadow public abstract InteractionResult interact(Player player, InteractionHand hand);
                    }
                """.trimIndent(),
            ),
        )
        val posRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), posRes.refusals.toString())
        val out = posProj.resolve("src/main/java/com/synth/demo/EntityMixin.java").readText()
        assertTrue(out.contains("import net.minecraft.world.phys.Vec3;"), out)
        assertTrue(out.contains("interact(Player player, InteractionHand hand, Vec3 modporter\$location)"), out)

        val negProj = tempDir.resolve("m11-entity-interact-neg")
        writeProject(
            negProj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadEntityMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.InteractionHand;
                    import net.minecraft.world.InteractionResult;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.player.Player;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Entity.class)
                    public abstract class BadEntityMixin {
                        @Shadow public abstract InteractionResult interact(Player player, InteractionHand hand);
                        public InteractionResult proxy(Player p, InteractionHand h) {
                            return interact(p, h);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val negRes = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(negProj)
        assertTrue(negRes.refusals.any { it.ruleId == "fabric.h2.entity-interact-shadow" && it.reason.contains("NON_LOSSLESS_FEATURE") }, negRes.refusals.toString())
    }

    @Test
    fun `migrates Fabric ScreenEvents beforeRender and afterRender to beforeExtract and afterExtract`() {
        val proj = tempDir.resolve("m11-screen-events")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/OverlayHook.java" to """
                    package com.synth.demo;
                    import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
                    import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AfterRender;
                    import net.minecraft.client.gui.GuiGraphics;
                    import net.minecraft.client.gui.screens.Screen;
                    public class OverlayHook implements AfterRender {
                        public void bind(Screen screen) {
                            ScreenEvents.beforeRender(screen).register((s, g, mx, my, dt) -> {});
                            ScreenEvents.afterRender(screen).register(this);
                        }
                        @Override
                        public void afterRender(Screen screen, GuiGraphics gg, int mx, int my, float dt) {}
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val out = proj.resolve("src/main/java/com/synth/demo/OverlayHook.java").readText()
        assertTrue(out.contains("import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AfterExtract;"), out)
        assertTrue(out.contains("implements AfterExtract"), out)
        assertTrue(out.contains("ScreenEvents.beforeExtract(screen).register("), out)
        assertTrue(out.contains("ScreenEvents.afterExtract(screen).register(this);"), out)
        assertTrue(out.contains("public void afterExtract(Screen screen, GuiGraphicsExtractor gg"), out)
    }

    @Test
    fun `migrates custom source-set Loom mod configurations like modGametestImplementation and LootContextParam`() {
        val proj = tempDir.resolve("m11-custom-mod-configs")
        writeProject(
            proj,
            """
                dependencies {
                    minecraft "com.mojang:minecraft:1.21.1"
                    mappings loom.officialMojangMappings()
                    modImplementation "net.fabricmc:fabric-loader:0.16.0"
                    modGametestImplementation "net.fabricmc.fabric-api:fabric-client-gametest-api-v1:2.0.0"
                    modDatagenLocalRuntime "com.example:extra:1.0"
                }
            """.trimIndent(),
            mapOf(
                "com/synth/demo/LootHelper.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
                    public class LootHelper {
                        public LootContextParam<?> key;
                    }
                """.trimIndent(),
            ),
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val aRes = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(aRes.refusals.isEmpty(), aRes.refusals.toString())
        val gRes = Fabric2612GradleAndResourcePass(sdkCtx).apply(proj)
        assertTrue(gRes.refusals.isEmpty(), gRes.refusals.toString())
        val bgOut = proj.resolve("build.gradle").readText()
        assertTrue(bgOut.contains("gametestImplementation \"net.fabricmc.fabric-api:fabric-client-gametest-api-v1:2.0.0\""), bgOut)
        assertTrue(bgOut.contains("datagenRuntimeOnly \"com.example:extra:1.0\""), bgOut)
        val javaOut = proj.resolve("src/main/java/com/synth/demo/LootHelper.java").readText()
        assertTrue(javaOut.contains("import net.minecraft.util.context.ContextKey;"), javaOut)
        assertTrue(javaOut.contains("public ContextKey<?> key;"), javaOut)
    }

    @Test
    fun `refuses removed GameRenderer item activation hooks and preserves other owners and live methods`() {
        val root = tempDir.resolve("activation-owners")
        val source = """
            package com.synth.demo;
            import net.minecraft.client.renderer.GameRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(GameRenderer.class)
            class RemovedHooks {
                @Shadow private int itemActivationTicks;
                @Inject(method = "renderItemActivationAnimation(Lnet/minecraft/client/gui/GuiGraphics;F)V", at = @At("TAIL"))
                private void onDraw() {}
            }
            @Mixin(GameRenderer.class)
            class LiveHook {
                private int itemActivationTicks;
                @Inject(method = "displayItemActivation", at = @At("TAIL"))
                private void onDisplay() {}
            }
            @Mixin(OtherRenderer.class)
            class OtherHook {
                @Shadow private int itemActivationTicks;
                @Inject(method = "renderItemActivationAnimation", at = @At("HEAD"))
                private void onDraw() {}
            }
            class OtherRenderer {}
        """.trimIndent()
        val path = "com/synth/demo/Activation.java"
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf(path to source))
        val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
        val reasons = result.refusals.filter { it.ruleId == "fabric.h2.removed-mc-mixin-targets" }.map { it.reason }
        assertEquals(2, reasons.size, reasons.toString())
        assertTrue(reasons.any { "itemActivationTicks" in it })
        assertTrue(reasons.any { "renderItemActivationAnimation" in it })
        assertEquals(source, root.resolve("src/main/java/$path").readText())
    }

    @Test
    fun `retargets unused relative teleport arguments and refuses handlers that read them`() {
        val path = "com/synth/demo/Guard.java"
        for (usesX in listOf(false, true)) {
            val root = tempDir.resolve("teleport-$usesX")
            val source = """
                package com.synth.demo;
                import java.util.Set;
                import net.minecraft.server.network.ServerGamePacketListenerImpl;
                import net.minecraft.world.entity.RelativeMovement;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.Inject;
                import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                @Mixin(ServerGamePacketListenerImpl.class)
                class Guard {
                    @Inject(method = "teleport(DDDFFLjava/util/Set;)V", at = @At("HEAD"))
                    private void check(double x, double y, double z, float yaw, float pitch, Set<RelativeMovement> flags, CallbackInfo ci) {
                        log(${if (usesX) "x" else "42"});
                    }
                    void log(double value) {}
                }
            """.trimIndent()
            writeProject(root, "mappings loom.officialMojangMappings()", mapOf(path to source))
            val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
            val output = root.resolve("src/main/java/$path").readText()
            if (usesX) {
                assertTrue(result.refusals.any { it.ruleId == "fabric.h2.server-and-player-api" })
                assertEquals(source, output)
            } else {
                assertTrue(result.refusals.isEmpty(), result.refusals.toString())
                assertTrue("teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V" in output, output)
                assertTrue("check(CallbackInfo ci)" in output && "log(42)" in output, output)
            }
        }
    }

    @Test
    fun `rejects moved level events and changed overlay checks only for their original owners`() {
        val root = tempDir.resolve("moved-renderer-hooks")
        val source = """
            package com.synth.demo;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.Minecraft;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;
            import com.llamalad7.mixinextras.expression.Definition;
            import com.llamalad7.mixinextras.expression.Expression;
            import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
            @Mixin(LevelRenderer.class)
            interface Access {
                @Accessor Object getPlayingJukeboxSongs();
                @Accessor("other") Object getOther();
            }
            @Mixin(LevelRenderer.class)
            class Handler {
                @Redirect(method = "levelEvent", at = @At("INVOKE")) void moved() {}
            }
            @Mixin(Minecraft.class)
            class Ticks {
                @Definition(id = "layer", field = "Lnet/minecraft/client/Minecraft;overlay:Lnet/minecraft/client/gui/screens/Overlay;")
                @Expression("this.layer == null")
                @ModifyExpressionValue(method = "tick", at = @At("MIXINEXTRAS:EXPRESSION"))
                boolean check(boolean original) { return false; }
            }
            @Mixin(Other.class)
            class Unrelated {
                @Redirect(method = "levelEvent", at = @At("INVOKE")) void sameName() {}
            }
            class Other {}
        """.trimIndent()
        val path = "com/synth/demo/Owners.java"
        writeProject(root, "mappings loom.officialMojangMappings()", mapOf(path to source))
        val result = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(root)
        val reasons = result.refusals.filter { it.ruleId == "fabric.h2.removed-mc-mixin-targets" }.map { it.reason }
        assertEquals(3, reasons.size, reasons.toString())
        for (symbol in listOf("playingJukeboxSongs", "LevelRenderer.levelEvent", "Overlay.tick")) {
            assertTrue(reasons.any { symbol in it }, reasons.toString())
        }
        assertEquals(source, root.resolve("src/main/java/$path").readText())
    }

    @Test
    fun `refuses removed MC 2612 Player eat and PauseScreen onDisconnect mixin targets fail-closed`() {
        val proj = tempDir.resolve("m11-removed-mixin-targets")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BadPlayerEatMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.world.entity.player.Player;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Redirect;
                    @Mixin(Player.class)
                    public abstract class BadPlayerEatMixin {
                        @Redirect(method = "eat", at = @At("HEAD"))
                        private void onEat() {}
                    }
                """.trimIndent(),
                "com/synth/demo/BadPauseMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.gui.screens.PauseScreen;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(PauseScreen.class)
                    public abstract class BadPauseMixin {
                        @Inject(method = "onDisconnect", at = @At("TAIL"))
                        private void onDisc(CallbackInfo ci) {}
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertEquals(2, res.refusals.count { it.ruleId == "fabric.h2.removed-mc-mixin-targets" && it.reason.contains("MISSING_TARGET_SDK") }, res.refusals.toString())
    }

    @Test
    fun `places generated compat helpers outside nested client mixin packages to prevent SpongeMixin IllegalClassLoadError`() {
        val proj = tempDir.resolve("m11-compat-outside-mixin-pkg")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/ClientInit.java" to """
                    package com.synth.demo;
                    import net.minecraft.client.KeyMapping;
                    public class ClientInit {
                        public KeyMapping mk() {
                            return new KeyMapping("key.demo.open", 65, "category.demo.main");
                        }
                    }
                """.trimIndent(),
            ),
        )
        // Configure nested mixin package com.synth.demo.mixin.client (like split client-only mixin configs)
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"1.0.0","mixins":[{"config":"demo.client.mixins.json","environment":"client"}]}""",
        )
        proj.resolve("src/main/resources/demo.client.mixins.json").writeText(
            """{"required":true,"package":"com.synth.demo.mixin.client","client":[]}""",
        )
        val sdkCtx = Fabric2612SdkContext(null)
        val res = Fabric2612VanillaAndFabricApiPass(sdkCtx).apply(proj)
        assertTrue(res.refusals.isEmpty(), res.refusals.toString())
        val out = proj.resolve("src/main/java/com/synth/demo/ClientInit.java").readText()
        assertTrue(out.contains("import com.synth.demo.modporter_compat.LegacyKeyCategories;"), out)
        assertFalse(out.contains("com.synth.demo.mixin.client.modporter_compat"), out)
        val generated = sdkCtx.generatedJava(proj.toAbsolutePath().normalize())
        assertTrue(generated.any { it.relPath == "com/synth/demo/modporter_compat/LegacyKeyCategories.java" }, generated.map { it.relPath }.toString())
    }

    @Test
    fun `refuses legacy BlockStateBase handleNeighborChanged and LeavesBlock updateShape mixin signatures fail-closed`() {
        val proj = tempDir.resolve("m11-block-state-mixin-refusal")
        writeProject(
            proj,
            "mappings loom.officialMojangMappings()",
            mapOf(
                "com/synth/demo/BlockStateBaseMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.level.Level;
                    import net.minecraft.world.level.block.Block;
                    import net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(BlockStateBase.class)
                    public class BlockStateBaseMixin {
                        @Inject(method = "handleNeighborChanged", at = @At("TAIL"))
                        private void onNeighbor(Level level, BlockPos pos, Block block, BlockPos fromPos, boolean moved, CallbackInfo ci) {}
                    }
                """.trimIndent(),
                "com/synth/demo/LeavesMixin.java" to """
                    package com.synth.demo;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.core.Direction;
                    import net.minecraft.world.level.LevelAccessor;
                    import net.minecraft.world.level.block.LeavesBlock;
                    import net.minecraft.world.level.block.state.BlockState;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(LeavesBlock.class)
                    public class LeavesMixin {
                        @Inject(method = "updateShape", at = @At("HEAD"), cancellable = true)
                        private void onUpdate(BlockState s, Direction d, BlockState n, LevelAccessor la, BlockPos p, BlockPos np, CallbackInfoReturnable<BlockState> cir) {}
                    }
                """.trimIndent(),
            ),
        )
        val res = Fabric2612VanillaAndFabricApiPass(Fabric2612SdkContext(null)).apply(proj)
        assertEquals(2, res.refusals.count { it.ruleId == "fabric.h2.removed-mc-mixin-targets" && it.reason.contains("NON_LOSSLESS_FEATURE") }, res.refusals.toString())
    }
}
