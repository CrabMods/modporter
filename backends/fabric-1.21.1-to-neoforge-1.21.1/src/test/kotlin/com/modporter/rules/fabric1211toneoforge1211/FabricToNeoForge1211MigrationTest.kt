package com.modporter.rules.fabric1211toneoforge1211

import com.modporter.registry.SdkPair
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FabricToNeoForge1211MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun writeJar(path: Path, entries: Map<String, String>) {
        writeBinaryJar(path, entries.mapValues { it.value.toByteArray(UTF_8) })
    }

    private fun writeBinaryJar(path: Path, entries: Map<String, ByteArray>) {
        Files.createDirectories(path.parent)
        JarOutputStream(Files.newOutputStream(path)).use { jos ->
            for ((name, bytes) in entries) {
                jos.putNextEntry(JarEntry(name))
                jos.write(bytes)
                jos.closeEntry()
            }
        }
    }

    /**
     * Synthesizes a valid minimal JVM classfile for net/minecraft/client/Camera mirroring
     * NeoForge 1.21.1's delegating overload patch:
     *   setRotation(FF)V   -> invokevirtual net/minecraft/client/Camera.setRotation(FFF)V
     *   setRotation(FFF)V  -> invokevirtual org/joml/Quaternionf.rotationYXZ(FFF)Lorg/joml/Quaternionf;
     */
    private fun buildSyntheticNeoForgeCameraClassBytes(): ByteArray {
        val baos = java.io.ByteArrayOutputStream()
        val dos = java.io.DataOutputStream(baos)
        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0)
        dos.writeShort(65)
        dos.writeShort(17) // cp indices 1..16
        dos.writeByte(1); dos.writeUTF("net/minecraft/client/Camera") // 1
        dos.writeByte(7); dos.writeShort(1) // 2
        dos.writeByte(1); dos.writeUTF("java/lang/Object") // 3
        dos.writeByte(7); dos.writeShort(3) // 4
        dos.writeByte(1); dos.writeUTF("org/joml/Quaternionf") // 5
        dos.writeByte(7); dos.writeShort(5) // 6
        dos.writeByte(1); dos.writeUTF("Code") // 7
        dos.writeByte(1); dos.writeUTF("setRotation") // 8
        dos.writeByte(1); dos.writeUTF("(FF)V") // 9
        dos.writeByte(1); dos.writeUTF("(FFF)V") // 10
        dos.writeByte(12); dos.writeShort(8); dos.writeShort(10) // 11
        dos.writeByte(10); dos.writeShort(2); dos.writeShort(11) // 12: Camera.setRotation(FFF)V
        dos.writeByte(1); dos.writeUTF("rotationYXZ") // 13
        dos.writeByte(1); dos.writeUTF("(FFF)Lorg/joml/Quaternionf;") // 14
        dos.writeByte(12); dos.writeShort(13); dos.writeShort(14) // 15
        dos.writeByte(10); dos.writeShort(6); dos.writeShort(15) // 16: Quaternionf.rotationYXZ(FFF)Lorg/joml/Quaternionf;

        dos.writeShort(0x0021) // public super
        dos.writeShort(2) // this = Camera
        dos.writeShort(4) // super = Object
        dos.writeShort(0) // interfaces
        dos.writeShort(0) // fields
        dos.writeShort(2) // 2 methods

        // Method 1: setRotation(FF)V -> aload_0; fload_1; fload_2; fconst_0; invokevirtual #12; return
        val code1 = byteArrayOf(0x2A, 0x23, 0x24, 0x0B, 0xB6.toByte(), 0x00, 0x0C, 0xB1.toByte())
        dos.writeShort(0x0004) // protected
        dos.writeShort(8) // setRotation
        dos.writeShort(9) // (FF)V
        dos.writeShort(1) // 1 attribute (Code)
        dos.writeShort(7) // "Code"
        dos.writeInt(12 + code1.size) // max_stack(2)+max_locals(2)+code_len(4)+code+ex_len(2)+attr_count(2)
        dos.writeShort(4); dos.writeShort(3)
        dos.writeInt(code1.size); dos.write(code1)
        dos.writeShort(0); dos.writeShort(0)

        // Method 2: setRotation(FFF)V -> aconst_null; fload_1; fload_2; fload_3; invokevirtual #16; pop; return
        val code2 = byteArrayOf(0x01, 0x23, 0x24, 0x25, 0xB6.toByte(), 0x00, 0x10, 0x57, 0xB1.toByte())
        dos.writeShort(0x0004) // protected
        dos.writeShort(8) // setRotation
        dos.writeShort(10) // (FFF)V
        dos.writeShort(1) // 1 attribute (Code)
        dos.writeShort(7) // "Code"
        dos.writeInt(12 + code2.size)
        dos.writeShort(4); dos.writeShort(4)
        dos.writeInt(code2.size); dos.write(code2)
        dos.writeShort(0); dos.writeShort(0)

        dos.writeShort(0) // class attributes
        dos.flush()
        return baos.toByteArray()
    }

    /**
     * Synthesizes a valid minimal JVM classfile for net/minecraft/world/item/BundleItem mirroring
     * NeoForge 1.21.1's IItemStackExtension patch:
     *   overrideStackedOnOther()Z -> invokevirtual net/minecraft/world/item/ItemStack.canFitInsideContainerItems()Z
     */
    private fun buildSyntheticNeoForgeBundleItemClassBytes(): ByteArray {
        val baos = java.io.ByteArrayOutputStream()
        val dos = java.io.DataOutputStream(baos)
        dos.writeInt(0xCAFEBABE.toInt())
        dos.writeShort(0)
        dos.writeShort(65)
        dos.writeShort(14) // cp indices 1..13
        dos.writeByte(1); dos.writeUTF("net/minecraft/world/item/BundleItem") // 1
        dos.writeByte(7); dos.writeShort(1) // 2
        dos.writeByte(1); dos.writeUTF("java/lang/Object") // 3
        dos.writeByte(7); dos.writeShort(3) // 4
        dos.writeByte(1); dos.writeUTF("net/minecraft/world/item/ItemStack") // 5
        dos.writeByte(7); dos.writeShort(5) // 6
        dos.writeByte(1); dos.writeUTF("Code") // 7
        dos.writeByte(1); dos.writeUTF("overrideStackedOnOther") // 8
        dos.writeByte(1); dos.writeUTF("()Z") // 9
        dos.writeByte(1); dos.writeUTF("canFitInsideContainerItems") // 10
        dos.writeByte(1); dos.writeUTF("()Z") // 11
        dos.writeByte(12); dos.writeShort(10); dos.writeShort(11) // 12
        dos.writeByte(10); dos.writeShort(6); dos.writeShort(12) // 13: ItemStack.canFitInsideContainerItems()Z

        dos.writeShort(0x0021)
        dos.writeShort(2)
        dos.writeShort(4)
        dos.writeShort(0)
        dos.writeShort(0)
        dos.writeShort(1)

        // overrideStackedOnOther()Z -> aconst_null; invokevirtual #13; ireturn
        val code = byteArrayOf(0x01, 0xB6.toByte(), 0x00, 0x0D, 0xAC.toByte())
        dos.writeShort(0x0001)
        dos.writeShort(8)
        dos.writeShort(9)
        dos.writeShort(1)
        dos.writeShort(7)
        dos.writeInt(12 + code.size)
        dos.writeShort(1); dos.writeShort(1)
        dos.writeInt(code.size); dos.write(code)
        dos.writeShort(0); dos.writeShort(0)

        dos.writeShort(0)
        dos.flush()
        return baos.toByteArray()
    }

    private fun createSyntheticSdkLock(
        root: Path,
        hudFixture: Boolean = false,
        overloaded: Boolean = false,
        omitTarget: Boolean = false,
        inheritedDraw: Boolean = false,
        wrongTargetField: Boolean = false,
        targetOverload: Boolean = false,
    ): SdkPair {
        val jars = root.resolve("sdk/jars")
        Files.createDirectories(jars)

        val interTiny = """
            tiny	2	0	official	intermediary
            c	akr	net/minecraft/class_2960
            	m	(Ljava/lang/String;Ljava/lang/String;)Lakr;	a	method_60655
            	m	(Ljava/lang/String;)Lakr;	b	method_60654
            	m	()Ljava/lang/String;	c	method_12836
            	f	Ljava/lang/String;	d	field_13353
            c	aym	net/minecraft/class_3532
            	m	(D)I	a	method_15357
            c	bcu	net/minecraft/class_1792
            	m	(Lbcu${'$'}a;)V	<init>	<init>
            	m	()Lbcu;	x	method_7854
            c	bcu${'$'}a	net/minecraft/class_1792${'$'}class_1793
            c	txt	net/minecraft/class_2561
            	m	(Ljava/lang/String;)Lmtx;	t	method_43471
            	m	(Ljava/lang/String;[Ljava/lang/Object;)Lmtx;	t	method_43469
            c	mtx	net/minecraft/class_5250
            	m	([Lfmt;)Lmtx;	f	method_27695
            c	fmt	net/minecraft/class_124
            c	ent	net/minecraft/class_1297
            	m	(DDD)V	p	method_5814
            c	ent${'$'}u	net/minecraft/class_1297${'$'}class_4738
            c	entb	net/minecraft/class_1299${'$'}class_1300
            	m	()Lent;	b	method_5905
            c	trm	net/minecraft/class_8056
            c	scs	net/minecraft/class_2168
            	m	(I)Z	h	method_9259
            c	fgo	net/minecraft/class_310
            	f	Lfhy;	m	field_1705
            	m	()V	f	method_1514
            c	fhy	net/minecraft/class_329
            	m	(Lfhz;)V	a	method_1760
            c	fhz	net/minecraft/class_332
            c	cam	net/minecraft/class_4184
            	m	(FF)V	a	method_19325
            c	sog	net/minecraft/class_8679
            	m	()Z	b	method_52836
            c	ad	net/minecraft/class_156
            	f	Ljava/util/concurrent/ExecutorService;	c	field_18035
            	m	()Ljava/util/concurrent/ExecutorService;	g	method_18349
            c	hir	net/minecraft/class_759
            	m	(I)V	a	method_shadow_1
            	m	(II)V	b	method_shadow_2
            	m	(Ltxt;)V	c	method_shadow_component
            	m	(Ljava/lang/String;[Ljava/lang/Object;)V	d	method_shadow_translated
            c	amb	net/minecraft/class_9999
            	m	(I)V	a	method_ambig_1
            	m	(Ljava/lang/String;)V	b	method_ambig_2
            c	hov	net/minecraft/class_9998
            	m	(II)Z	a	method_hov_1
            	m	(Lbcu;)Z	b	method_hov_2
        """.trimIndent() + "\n"

        val yarnTiny = """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2960	net/minecraft/util/Identifier
            	m	(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/class_2960;	method_60655	of
            	m	(Ljava/lang/String;)Lnet/minecraft/class_2960;	method_60654	of
            	m	()Ljava/lang/String;	method_12836	getNamespace
            	f	Ljava/lang/String;	field_13353	namespace
            c	net/minecraft/class_3532	net/minecraft/util/math/MathHelper
            	m	(D)I	method_15357	floor
            c	net/minecraft/class_1792	net/minecraft/item/Item
            	m	()Lnet/minecraft/class_1792;	method_7854	getDefaultStack
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            c	net/minecraft/class_2561	net/minecraft/text/Text
            	m	(Ljava/lang/String;)Lnet/minecraft/class_5250;	method_43471	translatable
            	m	(Ljava/lang/String;[Ljava/lang/Object;)Lnet/minecraft/class_5250;	method_43469	translatable
            c	net/minecraft/class_5250	net/minecraft/text/MutableText
            	m	([Lnet/minecraft/class_124;)Lnet/minecraft/class_5250;	method_27695	formatted
            c	net/minecraft/class_124	net/minecraft/util/Formatting
            c	net/minecraft/class_1297	net/minecraft/entity/Entity
            	m	(DDD)V	method_5814	setPosition
            c	net/minecraft/class_1297${'$'}class_4738	net/minecraft/entity/Entity${'$'}PositionUpdater
            c	net/minecraft/class_1299${'$'}class_1300	net/minecraft/entity/EntityType${'$'}Builder
            	m	()Lnet/minecraft/class_1297;	method_5905	build
            c	net/minecraft/class_8056	net/minecraft/item/trim/ArmorTrimMaterial
            c	net/minecraft/class_2168	net/minecraft/server/command/ServerCommandSource
            	m	(I)Z	method_9259	hasPermissionLevel
            c	net/minecraft/class_310	net/minecraft/client/MinecraftClient
            	f	Lnet/minecraft/class_329;	field_1705	inGameHud
            	m	()V	method_1514	run
            c	net/minecraft/class_329	net/minecraft/client/gui/hud/InGameHud
            	m	(Lnet/minecraft/class_332;)V	method_1760	renderStatusBars
            c	net/minecraft/class_332	net/minecraft/client/gui/DrawContext
            c	net/minecraft/class_4184	net/minecraft/client/render/Camera
            	m	(FF)V	method_19325	setRotation
            c	net/minecraft/class_8679	net/minecraft/client/render/ChunkRenderingDataPreparer
            c	net/minecraft/class_156	net/minecraft/util/Util
            	f	Ljava/util/concurrent/ExecutorService;	field_18035	MAIN_WORKER_EXECUTOR
            	m	()Ljava/util/concurrent/ExecutorService;	method_18349	getMainWorkerExecutor
            c	net/minecraft/class_759	net/minecraft/client/render/item/HeldItemRenderer
            	m	(I)V	method_shadow_1	renderItem
            	m	(II)V	method_shadow_2	renderItem
            	m	(Lnet/minecraft/class_2561;)V	method_shadow_component	show
            	m	(Ljava/lang/String;[Ljava/lang/Object;)V	method_shadow_translated	show
            c	net/minecraft/class_9999	net/minecraft/util/AmbigDemo
            	m	(I)V	method_ambig_1	clash
            	m	(Ljava/lang/String;)V	method_ambig_2	clash
            c	net/minecraft/class_9998	net/minecraft/client/gui/HoverDemo
            	m	(II)Z	method_hov_1	pointInBox
            	m	(Lnet/minecraft/class_1792;)Z	method_hov_2	pointOverItem
        """.trimIndent() + "\n"

        val mojangTxt = """
            # synthetic Mojang ProGuard mappings
            net.minecraft.resources.ResourceLocation -> akr:
                java.lang.String namespace -> d
                1:2:net.minecraft.resources.ResourceLocation fromNamespaceAndPath(java.lang.String,java.lang.String) -> a
                3:4:net.minecraft.resources.ResourceLocation parse(java.lang.String) -> b
                5:6:java.lang.String getNamespace() -> c
            net.minecraft.util.Mth -> aym:
                1:2:int floor(double) -> a
            net.minecraft.world.item.Item -> bcu:
                1:2:net.minecraft.world.item.Item getDefaultInstance() -> x
            net.minecraft.world.item.Item${'$'}Properties -> bcu${'$'}a:
            net.minecraft.network.chat.Component -> txt:
                1:2:net.minecraft.network.chat.MutableComponent translatable(java.lang.String) -> t
                3:4:net.minecraft.network.chat.MutableComponent translatable(java.lang.String,java.lang.Object[]) -> t
            net.minecraft.network.chat.MutableComponent -> mtx:
                1:2:net.minecraft.network.chat.MutableComponent withStyle(net.minecraft.ChatFormatting[]) -> f
            net.minecraft.ChatFormatting -> fmt:
            net.minecraft.world.entity.Entity -> ent:
                1:2:void setPos(double,double,double) -> p
            net.minecraft.world.entity.Entity${'$'}MoveFunction -> ent${'$'}u:
            net.minecraft.world.entity.EntityType${'$'}Builder -> entb:
                1:2:net.minecraft.world.entity.Entity build() -> b
            net.minecraft.world.item.armortrim.TrimMaterial -> trm:
            net.minecraft.commands.CommandSourceStack -> scs:
                1:2:boolean hasPermission(int) -> h
            net.minecraft.client.Minecraft -> fgo:
                net.minecraft.client.gui.Gui gui -> m
                1:2:void run() -> f
            net.minecraft.client.gui.Gui -> fhy:
                1:2:void renderPlayerHealth(net.minecraft.client.gui.GuiGraphics) -> a
            net.minecraft.client.gui.GuiGraphics -> fhz:
            net.minecraft.client.Camera -> cam:
                1:2:void setRotation(float,float) -> a
            net.minecraft.client.renderer.SectionOcclusionGraph -> sog:
                1:2:boolean consumeFrustumUpdate() -> b
            net.minecraft.Util -> ad:
                java.util.concurrent.ExecutorService BACKGROUND_EXECUTOR -> c
                1:2:java.util.concurrent.ExecutorService backgroundExecutor() -> g
            net.minecraft.client.renderer.ItemInHandRenderer -> hir:
                1:2:void renderHandsWithItems(int) -> a
                3:4:void renderItem(int,int) -> b
                5:6:void showComponent(net.minecraft.network.chat.Component) -> c
                7:8:void showTranslated(java.lang.String,java.lang.Object[]) -> d
            net.minecraft.util.AmbigDemo -> amb:
                1:2:void clashInt(int) -> a
                3:4:void clashStr(java.lang.String) -> b
            net.minecraft.client.gui.HoverDemo -> hov:
                1:2:boolean isHovering(int,int) -> a
                3:4:boolean isHovering(net.minecraft.world.item.Item) -> b
        """.trimIndent() + "\n"

        val interJar = jars.resolve("intermediary-1.21.1-v2.jar")
        val yarnJar = jars.resolve("yarn-1.21.1+build.3-v2.jar")
        val mojangFile = jars.resolve("mojang-client-mappings-1.21.1.txt")
        val srcMcJar = jars.resolve("minecraft-1.21.1-yarn.jar")
        val dstMcJar = jars.resolve("minecraft-1.21.1-neoforge.jar")

        fun draw(text: String): String = if (!inheritedDraw) text else text
            .replace("(Lfhz;)V", "(Ljava/lang/Object;)V")
            .replace("(Lnet/minecraft/class_332;)V", "(Ljava/lang/Object;)V")
            .replace("renderStatusBars", "draw")
            .replace("renderPlayerHealth(net.minecraft.client.gui.GuiGraphics)", "paint(java.lang.Object)")

        writeJar(interJar, mapOf("mappings/mappings.tiny" to draw(interTiny)))
        writeJar(yarnJar, mapOf("mappings/mappings.tiny" to draw(yarnTiny)))
        mojangFile.writeText(draw(mojangTxt), UTF_8)
        if (hudFixture) writeBinaryJar(srcMcJar, hudClasses(false, overloaded, inheritedDraw, false))
        else writeJar(srcMcJar, mapOf("META-INF/fabric-source.marker" to "fabric@1.21.1"))
        writeBinaryJar(
            dstMcJar,
            mapOf(
                "META-INF/neoforge-target.marker" to "neoforge@1.21.1".toByteArray(UTF_8),
                "net/minecraft/client/Camera.class" to buildSyntheticNeoForgeCameraClassBytes(),
                "net/minecraft/world/item/BundleItem.class" to buildSyntheticNeoForgeBundleItemClassBytes(),
            ) + if (hudFixture && !omitTarget) hudClasses(true, targetOverload, inheritedDraw, wrongTargetField) else emptyMap()
        )

        fun sha256Hex(p: Path): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(Files.readAllBytes(p)))
        }
        val lockFile = jars.parent.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.21.1-to-neoforge-1.21.1",
              "source": {"path": "jars/minecraft-1.21.1-yarn.jar", "sha256": "${sha256Hex(srcMcJar)}"},
              "target": {"path": "jars/minecraft-1.21.1-neoforge.jar", "sha256": "${sha256Hex(dstMcJar)}"},
              "sourceClasspath": [
                {"path": "jars/intermediary-1.21.1-v2.jar", "sha256": "${sha256Hex(interJar)}"},
                {"path": "jars/yarn-1.21.1+build.3-v2.jar", "sha256": "${sha256Hex(yarnJar)}"}
              ],
              "targetClasspath": []
            }
            """.trimIndent(),
            UTF_8
        )
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-neoforge-1.21.1")!!
        val migCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val fixturePin = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest(draw(mojangTxt).toByteArray(UTF_8))
        )
        return SdkPair.resolveWithMappingPin(lockFile, migCtx, fixturePin)!!
    }

    private fun hudClasses(mojang: Boolean, overloaded: Boolean, inheritedDraw: Boolean, wrongField: Boolean): Map<String, ByteArray> {
        val root = tempDir.resolve(if (mojang) "official" else "named")
        val pkg = if (mojang) "net.minecraft.client.gui" else "net.minecraft.client.gui.hud"
        val hud = if (mojang) "Gui" else "InGameHud"
        val draw = if (mojang) "GuiGraphics" else "DrawContext"
        val method = if (mojang) "renderPlayerHealth" else "renderStatusBars"
        val files = linkedMapOf(
            draw to "package net.minecraft.client.gui; public class $draw {}",
            hud to """
                package $pkg;
                public class $hud {
                    public void $method(net.minecraft.client.gui.$draw ctx) {}
                    ${if (overloaded) "public void $method(int value) {}" else ""}
                }
            """.trimIndent(),
        )
        if (inheritedDraw) {
            files[hud] = if (mojang) "package $pkg; public class Gui { public void paint(Object x) {} }"
            else "package $pkg; public class InGameHud extends Base { public void draw(Object x) {} }"
            if (!mojang) files["Base"] = "package $pkg; public class Base { public void draw(String x) {} }"
        }
        val targetField = if (wrongField) "Object" else "$pkg.$hud"
        if (mojang) files["Minecraft"] =
            "package net.minecraft.client; public class Minecraft { public $targetField gui; }"
        else files["MinecraftClient"] =
            "package net.minecraft.client; public class MinecraftClient { public $pkg.$hud inGameHud; }"
        Files.createDirectories(root)
        val sources = files.map { (name, text) -> root.resolve("$name.java").also { it.writeText(text) }.toString() }
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(
            null, null, null, "-proc:none", "-d", root.toString(), *sources.toTypedArray()
        ))
        return Files.walk(root).use { paths ->
            paths.filter { it.toString().endsWith(".class") }.toList().associate {
                root.relativize(it).toString().replace('\\', '/') to Files.readAllBytes(it)
            }
        }
    }

    private val boundSource = """
        package example;
        import net.minecraft.client.MinecraftClient;
        import net.minecraft.client.gui.DrawContext;
        class Renderer<T extends MinecraftClient> {
            void render(T client, DrawContext context) {
                client.inGameHud.renderStatusBars(context);
            }
            <T extends Local> void other(T client, DrawContext context) {
                client.inGameHud.renderStatusBars(context);
            }
            static class Local { Local inGameHud; void renderStatusBars(DrawContext ctx) {} }
        }
    """.trimIndent()

    @Test
    fun `maps the declared field receiver on a bounded parameter and respects method shadowing`() {
        val root = tempDir.resolve("bounded")
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir, hudFixture = true))
        writeFabricProject(root, javaFiles = mapOf("example/Renderer.java" to boundSource))
        val file = root.resolve("src/main/java/example/Renderer.java")
        val pass = FabricToNeoForge1211MappingPass(sdk)
        assertTrue(pass.analyze(root).refusals.isEmpty())
        assertEquals(boundSource, file.readText())
        val result = pass.apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(1, result.changes.count { it.ruleId == Fabric1211BoundFieldCall.RULE })
        val text = file.readText()
        assertTrue("client.gui.renderPlayerHealth(context)" in text, text)
        assertTrue("client.inGameHud.renderStatusBars(context)" in text, text)
    }

    @Test
    fun `rejects conflicting bounds missing target methods and ambiguous source descriptors atomically`() {
        for (case in listOf("bounds", "target", "overload")) {
            val root = tempDir.resolve(case)
            val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(
                root, hudFixture = true, overloaded = case == "overload", omitTarget = case == "target",
            ))
            val src = if (case == "bounds") boundSource.replace("extends MinecraftClient>", "extends MinecraftClient & Runnable>") else boundSource
            writeFabricProject(root, javaFiles = mapOf("example/Renderer.java" to src))
            val result = FabricToNeoForge1211MappingPass(sdk).apply(root)
            assertTrue(result.refusals.any { it.reason.contains("inGameHud.renderStatusBars") }, "$case: ${result.refusals}")
            assertEquals(src, root.resolve("src/main/java/example/Renderer.java").readText())
        }
    }

    @Test
    fun nestedInitializersCannotCaptureBoundParameter() {
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir, hudFixture = true))
        for ((index, declaration) in listOf("class Inner", "Object inner = new Object()").withIndex()) {
            val root = tempDir.resolve("nested-$index")
            val src = boundSource.replaceFirst("client.inGameHud.renderStatusBars(context);", """
                class Foreign { Local inGameHud = new Local(); }
                $declaration {
                    Foreign client = new Foreign();
                    { client.inGameHud.renderStatusBars(context); }
                };
            """.trimIndent())
            writeFabricProject(root, javaFiles = mapOf("example/Renderer.java" to src))
            val result = FabricToNeoForge1211MappingPass(sdk).apply(root)
            assertTrue(result.refusals.any { "bounded parameter binding" in it.reason }, result.toString())
            assertEquals(0, result.changeCount)
            assertEquals(src, root.resolve("src/main/java/example/Renderer.java").readText())
        }
    }

    @Test
    fun inheritedDrawStringBeatsMappedDrawObject() {
        val root = tempDir.resolve("inherited")
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(root, hudFixture = true, inheritedDraw = true))
        val src = boundSource.substringBefore("<T extends Local>") + "}"
        val call = src.replace("renderStatusBars(context)", "draw(\"x\")")
        writeFabricProject(root, javaFiles = mapOf("example/Renderer.java" to call))
        val result = FabricToNeoForge1211MappingPass(sdk).apply(root)
        assertTrue(result.refusals.any { "Base(Ljava/lang/String;)V" in it.reason }, result.toString())
        assertEquals(call, root.resolve("src/main/java/example/Renderer.java").readText())
    }

    @Test
    fun rejectsWrongTargetFieldOrCompetingTargetOverload() {
        for (wrongField in listOf(true, false)) {
            val root = tempDir.resolve("target-$wrongField")
            val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(root, hudFixture = true,
                wrongTargetField = wrongField, targetOverload = !wrongField))
            writeFabricProject(root, javaFiles = mapOf("example/Renderer.java" to boundSource))
            val result = FabricToNeoForge1211MappingPass(sdk).apply(root)
            assertTrue(result.refusals.any { "target invocation" in it.reason }, result.toString())
            assertEquals(boundSource, root.resolve("src/main/java/example/Renderer.java").readText())
        }
    }

    private fun writeFabricProject(
        root: Path,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraBuildBlock: String = "",
        fabricModJson: String = """
            {
              "schemaVersion": 1,
              "id": "demo",
              "version": "${'$'}{version}",
              "name": "Demo Mod",
              "description": "Test Fabric mod",
              "authors": ["Tester"],
              "license": "MIT",
              "entrypoints": {
                "main": ["com.example.demo.DemoMod"],
                "client": ["com.example.demo.DemoClient"]
              },
              "mixins": [
                "demo.mixins.json",
                {"config": "demo.client.mixins.json", "environment": "client"}
              ],
              "depends": { "fabricloader": ">=0.18.4", "minecraft": "1.21.1" }
            }
        """.trimIndent(),
        javaFiles: Map<String, String>,
        clientJavaFiles: Map<String, String> = emptyMap(),
        extraProps: String = "",
    ) {
        Files.createDirectories(root.resolve("src/main/resources"))
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-9.7.0-bin.zip\n" +
                "distributionSha256Sum=84fbba45c7f4c64abc77460e1c00f541e9f960e3c7ed2538f1ede19eacd873ae\n",
            UTF_8
        )
        root.resolve("settings.gradle").writeText("rootProject.name = 'demo'\n", UTF_8)
        root.resolve("gradle.properties").writeText(
            "minecraft_version=1.21.1\nyarn_mappings=1.21.1+build.3\nloader_version=0.18.4\nmod_version=1.2.3\nmaven_group=com.example.demo\narchives_base_name=demo\n" +
                (if (extraProps.isNotBlank()) "$extraProps\n" else ""),
            UTF_8
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.fabricmc.fabric-loom-remap' version '1.18.2'
            }
            $extraBuildBlock
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappingsLine
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
            }
            """.trimIndent() + "\n",
            UTF_8
        )
        root.resolve("src/main/resources/fabric.mod.json").writeText(fabricModJson, UTF_8)
        root.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":true,"package":"com.example.demo.mixin","compatibilityLevel":"JAVA_17","refmap":"demo-refmap.json","mixins":["UtilMixin"]}""",
            UTF_8
        )
        if (clientJavaFiles.isNotEmpty() || fabricModJson.contains("demo.client.mixins.json")) {
            val clientRes = if (extraBuildBlock.contains("splitEnvironmentSourceSets")) root.resolve("src/client/resources") else root.resolve("src/main/resources")
            Files.createDirectories(clientRes)
            clientRes.resolve("demo.client.mixins.json").writeText(
                """{"required":true,"package":"com.example.demo.mixin.client","compatibilityLevel":"JAVA_21","mixins":["HudMixin"]}""",
                UTF_8
            )
        }
        for ((rel, body) in javaFiles) {
            val target = root.resolve("src/main/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body, UTF_8)
        }
        for ((rel, body) in clientJavaFiles) {
            val target = root.resolve("src/client/java/$rel")
            Files.createDirectories(target.parent)
            target.writeText(body, UTF_8)
        }
    }

    private val arrayCallback = """
        package example;
        import net.fabricmc.fabric.api.event.Event;
        import net.fabricmc.fabric.api.event.EventFactory;
        public interface Query {
            Event<Query> HANDLERS = EventFactory.createArrayBacked(Query.class,
                listeners -> value -> {
                    for (Query query : listeners) {
                        int answer = query.ask(value);
                        if (answer != 0) return answer;
                    }
                    return 0;
                });
            int ask(int value);
        }
    """.trimIndent()

    @Test
    fun `array callback preserves empty old and recursive snapshots and early returns`() {
        val root = tempDir.resolve("array-event")
        val probe = """
            package example;
            public class Probe {
                public static boolean check() {
                    Query empty = Query.HANDLERS.invoker();
                    Query.HANDLERS.register(n -> {
                        Query.HANDLERS.register(x -> x + 1);
                        return 0;
                    });
                    Query one = Query.HANDLERS.invoker();
                    if (one.ask(4) != 0 || empty.ask(4) != 0) return false;
                    Query.HANDLERS.register(n -> { throw new AssertionError(); });
                    if (Query.HANDLERS.invoker().ask(4) != 5 || one.ask(4) != 0) return false;
                    try {
                        Query.HANDLERS.register(null);
                        return false;
                    } catch (NullPointerException expected) {
                        return true;
                    }
                }
            }
        """.trimIndent()
        writeFabricProject(root, javaFiles = mapOf("example/Query.java" to arrayCallback, "example/Probe.java" to probe))
        val api = FabricToNeoForge1211ApiPass(FabricToNeoForge1211SdkContext())
        val src = root.resolve("src/main/java/example")
        val query = src.resolve("Query.java")
        assertTrue(api.analyze(root).refusals.isEmpty())
        assertEquals(arrayCallback, query.readText())
        val result = api.apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(1, result.changes.count { it.ruleId == Fabric1211ArrayEvent.RULE })
        assertFalse(query.readText().contains("net.fabricmc"))
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "-proc:none", "-d", root.toString(), query.toString(), src.resolve("Probe.java").toString()))
        java.net.URLClassLoader(arrayOf(root.toUri().toURL()), null).use { loader ->
            assertEquals(true, loader.loadClass("example.Probe").getMethod("check").invoke(null))
        }
    }

    @Test
    fun `maps implicit listener parameters only for the declared local event`() {
        val root = tempDir.resolve("local-callback")
        val callback = arrayCallback.replace("package example;", "package example; import net.minecraft.entity.Entity;")
            .replace("int ask(int value)", "int ask(Entity value)")
        val caller = """
            package other;
            import example.Query;
            class Listener {
                void init() {
                    Query.HANDLERS.register(entity -> { entity.setPosition(1.0, 2.0, 3.0); return 0; });
                    Query.OTHER.register(other -> other.setPosition(1.0, 2.0, 3.0));
                }
            }
        """.trimIndent()
        writeFabricProject(root, javaFiles = mapOf("example/Query.java" to callback, "other/Listener.java" to caller))
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir))
        val result = FabricToNeoForge1211MappingPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/other/Listener.java").readText()
        assertTrue("entity.setPos(" in text, text)
        assertTrue("other.setPosition(" in text, text)
    }

    @Test
    fun `array events reject phases escapes mismatched owners overloads and helper collisions atomically`() {
        val invalid = listOf(
            arrayCallback to "Query.HANDLERS.register(phase, listener);",
            arrayCallback to "Query.HANDLERS.register((a, b) -> 0);",
            arrayCallback to "Query.HANDLERS.addPhaseOrdering(a, b);",
            arrayCallback to "var alias = Query.HANDLERS;",
            arrayCallback to "consume(Query.HANDLERS);",
            arrayCallback to "Query q = null; q.HANDLERS.register(phase, listener);",
            arrayCallback to "java.util.function.Consumer<Query> escaped = Query.HANDLERS::register;",
            arrayCallback.replace("Query.class", "Other.class") to "",
            arrayCallback.replace("Query.class,", "Query.class, empty,") to "",
            arrayCallback.replace("int ask", "class ModPorterArrayEvent {} int ask") to "",
            arrayCallback.replace("Event<Query>", "Event<Other>") to "",
            arrayCallback.replace("createArrayBacked", "createWithPhases") to "",
            arrayCallback.replace("listeners -> value", "listeners -> { audit(); return value")
                .replace("});", "}; });") to "",
        )
        for ((index, pair) in invalid.withIndex()) {
            val root = tempDir.resolve("bad-array-$index")
            val consumer = "package example; class Caller { void run() { ${pair.second} } }"
            val sources = mapOf("example/Query.java" to pair.first, "example/Caller.java" to consumer,
                "example/Other.java" to arrayCallback.replace("Query", "Other").replace("HANDLERS", "OTHER"))
            writeFabricProject(root, javaFiles = sources)
            val result = FabricToNeoForge1211ApiPass(FabricToNeoForge1211SdkContext()).apply(root)
            assertTrue(result.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" },
                "Expected refusal for $index, got ${result.refusals}")
            for ((path, body) in sources) assertEquals(body, root.resolve("src/main/java/$path").readText())
        }
    }

    @Test
    fun `joins tiny and proguard mappings with overload arity and mixin selectors`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val ctx = FabricToNeoForge1211SdkContext(sdkPair)
        assertTrue(ctx.mappings.loaded)
        assertEquals("net.minecraft.resources.ResourceLocation", ctx.mappings.resolveClass("net.minecraft.util.Identifier"))
        assertEquals("net.minecraft.world.item.Item.Properties", ctx.mappings.resolveClass("net.minecraft.item.Item.Settings"))
        assertEquals("net.minecraft.world.item.Item.Properties", ctx.mappings.resolveClass("net.minecraft.item.Item\$Settings"))
        assertEquals(
            FabricToNeoForge1211SdkContext.MemberResolution.Unique("fromNamespaceAndPath"),
            ctx.mappings.resolveMethodDetailed("net.minecraft.util.Identifier", "of", arity = 2)
        )
        assertEquals(
            FabricToNeoForge1211SdkContext.MemberResolution.Unique("parse"),
            ctx.mappings.resolveMethodDetailed("net.minecraft.util.Identifier", "of", arity = 1)
        )
        assertEquals("net.minecraft.client.gui.Gui", ctx.mappings.resolveClass("net.minecraft.client.gui.hud.InGameHud"))
        assertEquals("gui", ctx.mappings.resolveField("net.minecraft.client.MinecraftClient", "inGameHud"))
        assertEquals(
            "renderPlayerHealth(Lnet/minecraft/client/gui/GuiGraphics;)V",
            ctx.mappings.remapMixinSelector(
                "renderStatusBars(Lnet/minecraft/client/gui/DrawContext;)V",
                setOf("net.minecraft.client.gui.hud.InGameHud")
            )
        )
        assertEquals(
            "Lnet/minecraft/client/Minecraft;gui:Lnet/minecraft/client/gui/Gui;",
            ctx.mappings.remapMixinSelector("Lnet/minecraft/client/MinecraftClient;inGameHud:Lnet/minecraft/client/gui/hud/InGameHud;")
        )
        assertEquals(
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.Join",
            FabricToNeoForge1211SdkContext.extractFirstGenericClassArg(
                "Lnet/fabricmc/fabric/api/event/Event<Lnet/fabricmc/fabric/api/client/networking/v1/ClientPlayConnectionEvents\$Join;>;"
            )
        )
    }

    @Test
    fun `migrates yarn fabric project including overloads nested types mixins split sources and events`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("proj")
        writeFabricProject(
            proj,
            extraBuildBlock = "loom { splitEnvironmentSourceSets() }",
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.loader.api.FabricLoader;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
                    import net.minecraft.item.Item;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.MathHelper;
                    // Keep Identifier and MathHelper comment intact
                    public class DemoMod implements ModInitializer {
                        public static final Identifier ID = Identifier.of("demo", "test");
                        public static final Identifier PARSED = Identifier.of("demo:parsed");
                        public Item.Settings makeSettings() { return new Item.Settings(); }
                        public int userHelper(double x) {
                            String literal = "Identifier MathHelper FabricLoader";
                            return literal.length() + MathHelper.floor(x);
                        }
                        @Override
                        public void onInitialize() {
                            boolean loaded = FabricLoader.getInstance().isModLoaded("jei");
                            java.nio.file.Path cfg = FabricLoader.getInstance().getConfigDir();
                            CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, env) -> {
                                System.out.println(dispatcher);
                            });
                            ServerLifecycleEvents.SERVER_STARTED.register(server -> {
                                System.out.println(server);
                            });
                            ServerTickEvents.END_SERVER_TICK.register(server -> {});
                        }
                    }
                """.trimIndent(),
                "com/example/demo/mixin/UtilMixin.java" to """
                    package com.example.demo.mixin;
                    import java.util.concurrent.ExecutorService;
                    import net.minecraft.util.Util;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(Util.class)
                    public class UtilMixin {
                        @Shadow private static ExecutorService MAIN_WORKER_EXECUTOR;
                        @Inject(method = "getMainWorkerExecutor", at = @At("HEAD"))
                        private static void onExec(CallbackInfoReturnable<ExecutorService> cir) {
                            Object x = MAIN_WORKER_EXECUTOR;
                        }
                    }
                """.trimIndent(),
            ),
            clientJavaFiles = mapOf(
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.api.EnvType;
                    import net.fabricmc.api.Environment;
                    import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
                    @Environment(EnvType.CLIENT)
                    public class DemoClient implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            ClientTickEvents.END_CLIENT_TICK.register(client -> {});
                        }
                    }
                """.trimIndent(),
                "com/example/demo/mixin/client/HudMixin.java" to """
                    package com.example.demo.mixin.client;
                    import net.minecraft.client.gui.DrawContext;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(InGameHud.class)
                    public class HudMixin {
                        @Inject(method = "renderStatusBars(Lnet/minecraft/client/gui/DrawContext;)V", at = @At("TAIL"))
                        private void onHud(DrawContext ctx, CallbackInfo ci) {}
                    }
                """.trimIndent(),
            )
        )

        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val gradleRes = FabricToNeoForge1211GradlePass(sdk).apply(proj)
        assertTrue(gradleRes.refusals.isEmpty(), "Unexpected Gradle refusals: ${gradleRes.refusals}")

        val demoJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(demoJava.contains("import net.minecraft.resources.ResourceLocation;"))
        assertTrue(demoJava.contains("import net.minecraft.util.Mth;"))
        assertTrue(demoJava.contains("ResourceLocation.fromNamespaceAndPath(\"demo\", \"test\")"), demoJava)
        assertTrue(demoJava.contains("ResourceLocation.parse(\"demo:parsed\")"), demoJava)
        assertTrue(demoJava.contains("Item.Properties"), demoJava)
        assertTrue(demoJava.contains("Mth.floor(x)"))
        assertTrue(demoJava.contains("@Mod(\"demo\")"))
        assertTrue(demoJava.contains("ModList.get().isLoaded(\"jei\")"))
        assertTrue(demoJava.contains("FMLPaths.CONFIGDIR.get()"))
        assertTrue(demoJava.contains("RegisterCommandsEvent"))
        assertTrue(demoJava.contains("ServerStartedEvent"))
        assertTrue(demoJava.contains("ServerTickEvent.Post"))
        assertFalse(demoJava.contains("import net.fabricmc."), "No Fabric imports may remain:\n$demoJava")
        // Comments and string literals must remain untouched
        assertTrue(demoJava.contains("// Keep Identifier and MathHelper comment intact"))
        assertTrue(demoJava.contains("\"Identifier MathHelper FabricLoader\""))

        val utilMixin = proj.resolve("src/main/java/com/example/demo/mixin/UtilMixin.java").readText(UTF_8)
        assertTrue(utilMixin.contains("BACKGROUND_EXECUTOR"), utilMixin)
        assertTrue(utilMixin.contains("\"backgroundExecutor\""), utilMixin)

        val clientJava = proj.resolve("src/client/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("@OnlyIn(Dist.CLIENT)"), clientJava)
        assertTrue(clientJava.contains("@Mod(value = \"demo\", dist = Dist.CLIENT)"), clientJava)
        assertTrue(clientJava.contains("ClientTickEvent.Post"), clientJava)
        assertFalse(clientJava.contains("net.fabricmc."))

        val hudMixin = proj.resolve("src/client/java/com/example/demo/mixin/client/HudMixin.java").readText(UTF_8)
        assertTrue(hudMixin.contains("import net.minecraft.client.gui.GuiGraphics;"), hudMixin)
        assertTrue(hudMixin.contains("import net.minecraft.client.gui.Gui;"), hudMixin)
        assertTrue(hudMixin.contains("\"renderPlayerHealth(Lnet/minecraft/client/gui/GuiGraphics;)V\""), hudMixin)

        val toml = proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText(UTF_8)
        assertTrue(toml.contains("modId=\"demo\""))
        assertTrue(toml.contains("version=\"1.2.3\""), toml)
        assertTrue(toml.contains("config=\"demo.mixins.json\""))
        assertTrue(toml.contains("config=\"demo.client.mixins.json\""))
        assertFalse(proj.resolve("src/main/resources/fabric.mod.json").exists())

        val mainMixins = proj.resolve("src/main/resources/demo.mixins.json").readText(UTF_8)
        assertFalse(mainMixins.contains("refmap"), mainMixins)
        assertTrue(mainMixins.contains("JAVA_21"), mainMixins)

        val clientMixins = proj.resolve("src/client/resources/demo.client.mixins.json").readText(UTF_8)
        assertTrue(clientMixins.contains("\"client\""), clientMixins)
        assertFalse(clientMixins.contains("\"mixins\""), clientMixins)

        val buildGradle = proj.resolve("build.gradle").readText(UTF_8)
        assertTrue(buildGradle.contains("src/client/java"), buildGradle)
        assertTrue(buildGradle.contains("src/client/resources"), buildGradle)
    }

    @Test
    fun `refuses ambiguous mapping mode and official mode is noop`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        val ambig = tempDir.resolve("ambig")
        writeFabricProject(
            ambig,
            mappingsLine = "mappings \"net.fabricmc:yarn:1.21.1+build.3:v2\"\n    mappings loom.officialMojangMappings()",
            javaFiles = emptyMap()
        )
        val ambigRes = FabricToNeoForge1211MappingPass(sdk).apply(ambig)
        assertTrue(ambigRes.refusals.any { it.ruleId == "f2n.1211.mapping.refusal-ambiguous-mode" && it.reason.startsWith("AMBIGUOUS_TARGET:") })

        val official = tempDir.resolve("official")
        writeFabricProject(
            official,
            mappingsLine = "mappings loom.officialMojangMappings()",
            javaFiles = mapOf(
                "com/example/demo/Official.java" to "package com.example.demo;\nimport net.minecraft.resources.ResourceLocation;\npublic class Official { ResourceLocation id; }\n"
            )
        )
        val offRes = FabricToNeoForge1211MappingPass(sdk).apply(official)
        assertTrue(offRes.refusals.isEmpty())
        assertTrue(offRes.changes.isEmpty())
    }

    @Test
    fun `explicitly refuses ambiguous overloaded method when argument type is unresolved`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("ambig-member")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/UseAmbig.java" to """
                    package com.example.demo;
                    import net.minecraft.util.AmbigDemo;
                    public class UseAmbig {
                        public void run(AmbigDemo d, UnknownExternalType u) {
                            d.clash(u);
                        }
                    }
                """.trimIndent()
            )
        )
        val res = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(
            res.refusals.any { it.ruleId == "f2n.1211.mapping.refusal-ambiguous-member" && it.reason.startsWith("AMBIGUOUS_TARGET:") },
            "Expected AMBIGUOUS_TARGET refusal, got: ${res.refusals}"
        )
    }

    @Test
    fun `explicitly refuses access widener unsupported fabric apis and residual fabric imports`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("refuse-proj")
        writeFabricProject(
            proj,
            fabricModJson = """{"schemaVersion":1,"id":"demo","version":"1.0.0","accessWidener":"demo.accesswidener"}""",
            javaFiles = mapOf(
                "com/example/demo/Unsupported.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.renderer.v1.Renderer;
                    import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
                    import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
                    public class Unsupported {
                        Renderer r;
                        ItemVariant v;
                        Object b = BiomeModifications.class;
                    }
                """.trimIndent()
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "f2n.1211.api.refusal-access-widener" && it.reason.startsWith("NON_LOSSLESS_FEATURE:") })
        assertTrue(res.refusals.count { it.ruleId == "f2n.1211.api.refusal-unsupported-api" } >= 2)
        assertTrue(res.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" && it.reason.contains("BiomeModifications") })
    }

    @Test
    fun `explicitly refuses missing mapping tables for yarn project`() {
        val sdk = FabricToNeoForge1211SdkContext(null)
        val proj = tempDir.resolve("no-sdk")
        writeFabricProject(proj, javaFiles = emptyMap())
        val res = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "f2n.1211.mapping.refusal-missing-tables" && it.reason.startsWith("MISSING_TARGET_SDK:") })
    }

    @Test
    fun `converts ModMenuApi config screen to NeoForge IConfigScreenFactory`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("modmenu-proj")
        writeFabricProject(
            proj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "demo",
                  "version": "1.0.0",
                  "entrypoints": {
                    "main": ["com.example.demo.DemoMod"],
                    "modmenu": ["com.example.demo.DemoModMenu"]
                  }
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    public class DemoMod implements ModInitializer {
                        @Override public void onInitialize() {}
                    }
                """.trimIndent(),
                "com/example/demo/DemoModMenu.java" to """
                    package com.example.demo;
                    import com.terraformersmc.modmenu.api.ConfigScreenFactory;
                    import com.terraformersmc.modmenu.api.ModMenuApi;
                    public class DemoModMenu implements ModMenuApi {
                        @Override
                        public ConfigScreenFactory<?> getModConfigScreenFactory() {
                            return parent -> parent;
                        }
                    }
                """.trimIndent(),
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val menuJava = proj.resolve("src/main/java/com/example/demo/DemoModMenu.java").readText(UTF_8)
        assertTrue(menuJava.contains("@Mod(value = \"demo\", dist = Dist.CLIENT)"), menuJava)
        assertTrue(menuJava.contains("IConfigScreenFactory.class"), menuJava)
        assertTrue(menuJava.contains("registerExtensionPoint"), menuJava)
        assertFalse(menuJava.contains("com.terraformersmc.modmenu"), menuJava)
    }

    @Test
    fun `migrates server entity chunk world events gamerules itemgroups hud and client commands`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("rich-api-proj")
        writeFabricProject(
            proj,
            extraBuildBlock = "loom { splitEnvironmentSourceSets() }",
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.Load;
                    import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
                    import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
                    import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
                    import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
                    public class DemoMod implements ModInitializer {
                        public static final Object RULE = GameRuleRegistry.register("demoRule", null, GameRuleFactory.createBooleanRule(true));
                        public static final Object TAB = FabricItemGroup.builder();
                        public static final Object BE = FabricBlockEntityTypeBuilder.create(null, null).build();
                        public static CommandRegistrationCallback getListener() {
                            return (dispatcher, access, env) -> System.out.println(dispatcher);
                        }
                        @Override
                        public void onInitialize() {
                            Load wl = new MyWorldLoad();
                            ServerWorldEvents.LOAD.register(wl);
                            ServerEntityEvents.ENTITY_LOAD.register(new MyEntityLoad());
                            ServerChunkEvents.CHUNK_LOAD.register(new MyChunkLoad());
                            CommandRegistrationCallback.EVENT.register(getListener());
                        }
                    }
                """.trimIndent(),
                "com/example/demo/MyWorldLoad.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.Load;
                    public class MyWorldLoad implements Load {
                        @Override public void onWorldLoad(Object s, Object w) {}
                    }
                """.trimIndent(),
                "com/example/demo/MyEntityLoad.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.Load;
                    public class MyEntityLoad implements Load {
                        @Override public void onLoad(Object e, Object w) {}
                    }
                """.trimIndent(),
                "com/example/demo/MyChunkLoad.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.Load;
                    public class MyChunkLoad implements Load {
                        @Override public void onChunkLoad(Object w, Object c) {}
                    }
                """.trimIndent(),
            ),
            clientJavaFiles = mapOf(
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap;
                    import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
                    import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
                    import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
                    import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
                    public class DemoClient implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            BlockRenderLayerMap.INSTANCE.putBlock(null, null);
                            EntityRendererRegistry.register(null, null);
                            ClientCommandRegistrationCallback.EVENT.register((d, a) -> {
                                java.util.function.BiConsumer<FabricClientCommandSource, Object> fn = FabricClientCommandSource::sendFeedback;
                            });
                            HudRenderCallback.EVENT.register((g, t) -> {});
                        }
                    }
                """.trimIndent()
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val modJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("GameRules.register"), modJava)
        assertTrue(modJava.contains("GameRules.BooleanValue.create(true)"), modJava)
        assertTrue(modJava.contains("CreativeModeTab.builder()"), modJava)
        assertTrue(modJava.contains("BlockEntityType.Builder.of(null, null).build(null)"), modJava)
        assertTrue(modJava.contains("LevelEvent.Load"), modJava)
        assertTrue(modJava.contains("EntityJoinLevelEvent"), modJava)
        assertTrue(modJava.contains("ChunkEvent.Load"), modJava)
        assertTrue(modJava.contains("Consumer<RegisterCommandsEvent>"), modJava)
        assertTrue(modJava.contains("final var _f2nCb = new MyEntityLoad();"), modJava)
        assertFalse(modJava.contains("net.fabricmc."), modJava)

        val clientJava = proj.resolve("src/client/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("ItemBlockRenderTypes.setRenderLayer"), clientJava)
        assertTrue(clientJava.contains("f2nRegisterEntityRenderer"), clientJava)
        assertTrue(clientJava.contains("RegisterClientCommandsEvent"), clientJava)
        assertTrue(clientJava.contains("CommandSourceStack::sendSystemMessage"), clientJava)
        assertTrue(clientJava.contains("RenderGuiEvent.Post"), clientJava)
        assertFalse(clientJava.contains("net.fabricmc."), clientJava)
    }

    @Test
    fun `resolves fluent chains varargs this calls inherited nested types mod hierarchy and outer callback imports`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m4-typing")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/MyItem.java" to """
                    package com.example.demo;
                    import net.minecraft.item.Item;
                    public class MyItem extends Item {
                        public MyItem(Settings settings) {
                            super(settings);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/MyEntity.java" to """
                    package com.example.demo;
                    import net.minecraft.entity.Entity;
                    public class MyEntity extends Entity {
                        public void move(PositionUpdater updater) {
                            this.setPosition(1.0, 2.0, 3.0);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/UseFluent.java" to """
                    package com.example.demo;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Formatting;
                    import java.util.function.Supplier;
                    public class UseFluent {
                        public static final MyItem CUSTOM = new MyItem(null);
                        public static final Object T1 = Text.translatable("k").formatted(Formatting.GOLD, Formatting.ITALIC);
                        public static final Object T2 = Text.translatable("k", "a", "b").formatted(Formatting.GOLD);
                        public static final Supplier<Object> SUP = CUSTOM::getDefaultStack;
                    }
                """.trimIndent(),
                "com/example/demo/WorldListener.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
                    public class WorldListener implements ServerWorldEvents.Load {
                        @Override
                        public void onWorldLoad(Object s, Object w) {}
                    }
                """.trimIndent(),
            )
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val myItem = proj.resolve("src/main/java/com/example/demo/MyItem.java").readText(UTF_8)
        assertTrue(myItem.contains("MyItem(Properties settings)"), myItem)

        val myEntity = proj.resolve("src/main/java/com/example/demo/MyEntity.java").readText(UTF_8)
        assertTrue(myEntity.contains("MoveFunction updater"), myEntity)
        assertTrue(myEntity.contains("this.setPos(1.0, 2.0, 3.0)"), myEntity)

        val fluent = proj.resolve("src/main/java/com/example/demo/UseFluent.java").readText(UTF_8)
        assertTrue(fluent.contains("Component.translatable(\"k\").withStyle(ChatFormatting.GOLD, ChatFormatting.ITALIC)"), fluent)
        assertTrue(fluent.contains("Component.translatable(\"k\", \"a\", \"b\").withStyle(ChatFormatting.GOLD)"), fluent)
        assertTrue(fluent.contains("CUSTOM::getDefaultInstance"), fluent)

        val listener = proj.resolve("src/main/java/com/example/demo/WorldListener.java").readText(UTF_8)
        assertFalse(listener.contains("ServerWorldEvents"), listener)
        assertFalse(listener.contains("@Override"), listener)
    }

    @Test
    fun `qualifies colliding yarn renames bridges entity builder build null brigadier requires screen events and model layers`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m7-collision-and-events")
        writeFabricProject(
            proj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "demo",
                  "version": "1.0.0",
                  "entrypoints": {
                    "client": ["com.example.demo.ClientHooks"]
                  }
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/TrimMaterial.java" to """
                    package com.example.demo;
                    import net.minecraft.item.trim.ArmorTrimMaterial;
                    public enum TrimMaterial {
                        GOLD;
                        public ArmorTrimMaterial resolve() { return null; }
                    }
                """.trimIndent(),
                "com/example/demo/TrimHelper.java" to """
                    package com.example.demo;
                    import net.minecraft.item.trim.ArmorTrimMaterial;
                    public class TrimHelper {
                        public ArmorTrimMaterial fromLocal(TrimMaterial local) { return local.resolve(); }
                    }
                """.trimIndent(),
                "com/example/demo/CmdAndBuilder.java" to """
                    package com.example.demo;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.server.command.ServerCommandSource;
                    public class CmdAndBuilder {
                        public Object buildEnt(EntityType.Builder b) { return b.build(); }
                        public com.mojang.brigadier.builder.LiteralArgumentBuilder<ServerCommandSource> cmd() {
                            return CommandManager.literal("demo").requires(src -> src.hasPermissionLevel(2));
                        }
                    }
                """.trimIndent(),
                "com/example/demo/ClientHooks.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.rendering.v1.EntityModelLayerRegistry;
                    import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
                    public class ClientHooks implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            EntityModelLayerRegistry.registerModelLayer(null, null);
                            ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
                                System.out.println(screen);
                            });
                        }
                    }
                """.trimIndent(),
            )
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val trimEnum = proj.resolve("src/main/java/com/example/demo/TrimMaterial.java").readText(UTF_8)
        assertFalse(trimEnum.contains("import net.minecraft.world.item.armortrim.TrimMaterial;"), trimEnum)
        assertTrue(trimEnum.contains("public net.minecraft.world.item.armortrim.TrimMaterial resolve()"), trimEnum)

        val trimHelper = proj.resolve("src/main/java/com/example/demo/TrimHelper.java").readText(UTF_8)
        assertFalse(trimHelper.contains("import net.minecraft.world.item.armortrim.TrimMaterial;"), trimHelper)
        assertTrue(trimHelper.contains("public net.minecraft.world.item.armortrim.TrimMaterial fromLocal(TrimMaterial local)"), trimHelper)

        val cmdBuilder = proj.resolve("src/main/java/com/example/demo/CmdAndBuilder.java").readText(UTF_8)
        assertTrue(cmdBuilder.contains("b.build(\"\")"), cmdBuilder)
        assertTrue(cmdBuilder.contains("src.hasPermission(2)"), cmdBuilder)

        val clientHooks = proj.resolve("src/main/java/com/example/demo/ClientHooks.java").readText(UTF_8)
        assertTrue(clientHooks.contains("f2nRegisterModelLayer(null, null)"), clientHooks)
        assertTrue(clientHooks.contains("EntityRenderersEvent.RegisterLayerDefinitions"), clientHooks)
        assertTrue(clientHooks.contains("ScreenEvent.Init.Post"), clientHooks)
        assertFalse(clientHooks.contains("net.fabricmc."), clientHooks)
    }

    @Test
    fun `defers static and local Registry register and EntityDataSerializers lazily and refuses eager local intrusive use`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m8-lazy-registry")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.network.syncher.EntityDataSerializers;
                    import java.util.function.Supplier;
                    public class DemoMod implements ModInitializer {
                        public static final Object MY_BLOCK = Registry.register(BuiltInRegistries.BLOCK, null, new Object());
                        public static final Object MY_ITEM = Registry.register(BuiltInRegistries.ITEM, null, new Object());
                        public static final Supplier<Object> ICON = MY_ITEM::toString;
                        @Override
                        public void onInitialize() {
                            var localItem = Registry.register(BuiltInRegistries.ITEM, null, new Object());
                            ItemGroupEvents.modifyEntriesEvent(null).register(entries -> {
                                entries.add(localItem.toString());
                            });
                            EntityDataSerializers.registerSerializer(null);
                            Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, null, new Object());
                        }
                    }
                """.trimIndent(),
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val modJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("public static Object MY_BLOCK;"), modJava)
        assertFalse(modJava.contains("public static final Object MY_BLOCK"), modJava)
        assertTrue(modJava.contains("f2nRegisterDeferredLazy(BuiltInRegistries.BLOCK"), modJava)
        assertTrue(modJava.contains("() -> MY_ITEM.toString()"), modJava)
        assertTrue(modJava.contains("f2nRegisterDeferredSupplier(BuiltInRegistries.ITEM"), modJava)
        assertTrue(modJava.contains("localItem.get().toString()"), modJava)
        assertTrue(modJava.contains("f2nRegisterEntityDataSerializer(() -> null)"), modJava)
        assertTrue(modJava.contains("NeoForgeRegistries.Keys.ENTITY_DATA_SERIALIZERS"), modJava)

        // Negative test: eager use of local intrusive registered variable MUST be refused with EVALUATION_ORDER_UNSAFE
        val unsafeProj = tempDir.resolve("m8-eager-refusal")
        writeFabricProject(
            unsafeProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            var eagerBlk = Registry.register(BuiltInRegistries.BLOCK, null, new Object());
                            System.out.println(eagerBlk.toString());
                        }
                    }
                """.trimIndent(),
            )
        )
        val unsafeRes = FabricToNeoForge1211ApiPass(sdk).apply(unsafeProj)
        assertTrue(
            unsafeRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-eager-registry-use" && it.reason.startsWith("EVALUATION_ORDER_UNSAFE:") },
            "Expected EVALUATION_ORDER_UNSAFE refusal, got: ${unsafeRes.refusals}"
        )
    }

    @Test
    fun `explicitly refuses kotlin dsl build script`() {
        val sdk = FabricToNeoForge1211SdkContext(null)
        val proj = tempDir.resolve("kts")
        Files.createDirectories(proj.resolve("src/main/resources"))
        proj.resolve("build.gradle.kts").writeText("plugins { id(\"fabric-loom\") }\n", UTF_8)
        proj.resolve("src/main/resources/fabric.mod.json").writeText("""{"schemaVersion":1,"id":"demo","version":"1.0.0"}""", UTF_8)
        val res = FabricToNeoForge1211GradlePass(sdk).apply(proj)
        assertTrue(res.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-kotlin-dsl" && it.reason.startsWith("NON_LOSSLESS_FEATURE:") })
    }

    @Test
    fun `explicitly refuses missing mod id missing version and missing maven group without guessing defaults`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // 1. Missing mod id -> refused by BOTH ApiPass and GradlePass
        val noId = tempDir.resolve("no-id")
        Files.createDirectories(noId.resolve("src/main/resources"))
        Files.createDirectories(noId.resolve("src/main/java/com/example/noid"))
        noId.resolve("build.gradle").writeText("plugins { id 'net.fabricmc.fabric-loom-remap' version '1.18.2' }\n", UTF_8)
        noId.resolve("gradle.properties").writeText("mod_version=1.2.3\nmaven_group=com.example.noid\n", UTF_8)
        noId.resolve("src/main/resources/fabric.mod.json").writeText("""{"schemaVersion":1,"version":"1.2.3"}""", UTF_8)
        noId.resolve("src/main/java/com/example/noid/Main.java").writeText(
            """
            package com.example.noid;
            import net.fabricmc.api.ModInitializer;
            public class Main implements ModInitializer { @Override public void onInitialize() {} }
            """.trimIndent(),
            UTF_8
        )
        val noIdApi = FabricToNeoForge1211ApiPass(sdk).apply(noId)
        assertTrue(
            noIdApi.refusals.any { it.ruleId == "f2n.1211.api.refusal-missing-mod-id" && it.reason.startsWith("NON_LOSSLESS_FEATURE:") },
            "Expected missing-mod-id refusal in ApiPass, got: ${noIdApi.refusals}"
        )
        val noIdGradle = FabricToNeoForge1211GradlePass(sdk).apply(noId)
        assertTrue(
            noIdGradle.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-missing-metadata" && it.reason.contains("mod id") },
            "Expected missing mod id refusal in GradlePass, got: ${noIdGradle.refusals}"
        )

        // 2. Unresolved version + missing maven group + missing license -> refused by GradlePass without guessing defaults
        val noVerGroup = tempDir.resolve("no-ver-group")
        Files.createDirectories(noVerGroup.resolve("src/main/resources"))
        noVerGroup.resolve("build.gradle").writeText("plugins { id 'net.fabricmc.fabric-loom-remap' version '1.18.2' }\n", UTF_8)
        noVerGroup.resolve("gradle.properties").writeText("minecraft_version=1.21.1\n", UTF_8)
        noVerGroup.resolve("src/main/resources/fabric.mod.json").writeText(
            """{"schemaVersion":1,"id":"demo","version":"${'$'}{version}"}""",
            UTF_8
        )
        val noVerGroupGradle = FabricToNeoForge1211GradlePass(sdk).apply(noVerGroup)
        assertTrue(
            noVerGroupGradle.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-missing-metadata" && it.reason.contains("mod version") },
            "Expected missing mod version refusal, got: ${noVerGroupGradle.refusals}"
        )
        assertTrue(
            noVerGroupGradle.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-missing-metadata" && it.reason.contains("Maven group") },
            "Expected missing Maven group refusal, got: ${noVerGroupGradle.refusals}"
        )
        assertTrue(
            noVerGroupGradle.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-missing-metadata" && it.reason.contains("mod license") },
            "Expected missing mod license refusal, got: ${noVerGroupGradle.refusals}"
        )
        assertFalse(noVerGroup.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
    }

    @Test
    fun `migrates AttackEntityCallback UseBlockCallback UseEntityCallback FabricDefaultAttributeRegistry and ItemGroupEvents method ref`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m6-combat-and-attrs")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
                    import net.fabricmc.fabric.api.event.player.UseBlockCallback;
                    import net.fabricmc.fabric.api.event.player.UseEntityCallback;
                    import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries;
                    import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
                    import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
                    import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
                    public class DemoMod implements ModInitializer {
                        private static Object onAttackRef(Object p, Object w, Object h, Object e, Object hit) { return null; }
                        private static void addItems(FabricItemGroupEntries entries) { entries.add(null); }
                        @Override
                        public void onInitialize() {
                            AttackEntityCallback.EVENT.register(DemoMod::onAttackRef);
                            AttackEntityCallback.EVENT.register(new MyAttackCb());
                            UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
                                return null;
                            });
                            UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> null);
                            FabricDefaultAttributeRegistry.register(null, null);
                            ItemGroupEvents.modifyEntriesEvent(null).register(DemoMod::addItems);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/MyAttackCb.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
                    public class MyAttackCb implements AttackEntityCallback {
                        @Override public Object interact(Object p, Object w, Object h, Object e, Object hit) { return null; }
                    }
                """.trimIndent(),
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val modJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("AttackEntityEvent"), modJava)
        assertTrue(modJava.contains("PlayerInteractEvent.RightClickBlock"), modJava)
        assertTrue(modJava.contains("PlayerInteractEvent.EntityInteract"), modJava)
        assertTrue(modJava.contains("setCancellationResult"), modJava)
        assertTrue(modJava.contains("f2nRegisterEntityAttributes(() -> null, () -> null)"), modJava)
        assertTrue(modJava.contains("EntityAttributeCreationEvent"), modJava)
        assertTrue(modJava.contains("addItems(BuildCreativeModeTabContentsEvent entries)"), modJava)
        assertTrue(modJava.contains("entries.accept(null)"), modJava)
        assertTrue(modJava.contains("f2nRegisterCreativeTab(null, DemoMod::addItems)"), modJava)
        // Unused FabricEntityTypeBuilder dead import was stripped cleanly
        assertFalse(modJava.contains("net.fabricmc."), modJava)

        val cbJava = proj.resolve("src/main/java/com/example/demo/MyAttackCb.java").readText(UTF_8)
        assertFalse(cbJava.contains("AttackEntityCallback"), cbJava)
        assertFalse(cbJava.contains("@Override"), cbJava)

        // Negative test: referenced FabricEntityTypeBuilder MUST still be refused!
        val usedUnsupported = tempDir.resolve("m6-used-entity-builder")
        writeFabricProject(
            usedUnsupported,
            javaFiles = mapOf(
                "com/example/demo/Bad.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
                    public class Bad { Object x = FabricEntityTypeBuilder.class; }
                """.trimIndent(),
            )
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(usedUnsupported)
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-unsupported-api" && it.reason.contains("FabricEntityTypeBuilder") },
            "Expected FabricEntityTypeBuilder refusal when referenced, got: ${badRes.refusals}"
        )
    }

    @Test
    fun `migrates ClientPlayConnectionEvents and ClientCommandSource feedback while refusing PacketSender`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m6-client-net")
        writeFabricProject(
            proj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "my-client-mod",
                  "version": "1.0.0",
                  "license": "MIT",
                  "entrypoints": { "client": ["com.example.demo.ClientNet"] }
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/ClientNet.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
                    import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
                    import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
                    public class ClientNet implements ClientModInitializer {
                        private static void send(FabricClientCommandSource src) {
                            src.sendFeedback(null);
                            src.sendError(null);
                        }
                        @Override
                        public void onInitializeClient() {
                            ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
                                System.out.println(client);
                            });
                            ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
                                System.out.println(handler);
                            });
                            ClientCommandRegistrationCallback.EVENT.register((d, a) -> {
                                ClientCommandManager.literal("hi").executes(ctx -> {
                                    ctx.getSource().sendFeedback(null);
                                    return 1;
                                });
                            });
                        }
                    }
                """.trimIndent(),
            )
        )
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")
        val gradleRes = FabricToNeoForge1211GradlePass(sdk).apply(proj)
        assertTrue(gradleRes.refusals.isEmpty(), "Unexpected gradle refusals: ${gradleRes.refusals}")

        val clientJava = proj.resolve("src/main/java/com/example/demo/ClientNet.java").readText(UTF_8)
        assertTrue(clientJava.contains("@Mod(value = \"my_client_mod\", dist = Dist.CLIENT)"), clientJava)
        assertTrue(clientJava.contains("ClientPlayerNetworkEvent.LoggingIn"), clientJava)
        assertTrue(clientJava.contains("ClientPlayerNetworkEvent.LoggingOut"), clientJava)
        assertTrue(clientJava.contains("src.sendSystemMessage(null)"), clientJava)
        assertTrue(clientJava.contains("src.sendFailure(null)"), clientJava)
        assertTrue(clientJava.contains("ctx.getSource().sendSystemMessage(null)"), clientJava)
        assertFalse(clientJava.contains("net.fabricmc."), clientJava)

        val toml = proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText(UTF_8)
        assertTrue(toml.contains("modId=\"my_client_mod\""), toml)
        assertTrue(toml.contains("[[dependencies.my_client_mod]]"), toml)

        // Negative test: referencing PacketSender in ClientPlayConnectionEvents.JOIN MUST be refused!
        val senderProj = tempDir.resolve("m6-packet-sender-refusal")
        writeFabricProject(
            senderProj,
            javaFiles = mapOf(
                "com/example/demo/SenderUse.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
                    public class SenderUse {
                        public void init() {
                            ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
                                sender.sendPacket(null);
                            });
                        }
                    }
                """.trimIndent(),
            )
        )
        val senderRes = FabricToNeoForge1211ApiPass(sdk).apply(senderProj)
        assertTrue(
            senderRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-client-play-packet-sender" && it.reason.startsWith("UNSUPPORTED_LOADER_API:") },
            "Expected PacketSender refusal, got: ${senderRes.refusals}"
        )
    }

    @Test
    fun `bridges Mixin Inject targeting NeoForge delegating overload via target SDK bytecode and remaps unnamed intermediary selectors`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m6-mixin-overload-bridge")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/mixin/CameraMixin.java" to """
                    package com.example.demo.mixin;
                    import net.minecraft.client.render.Camera;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(Camera.class)
                    public class CameraMixin {
                        @Inject(method = "setRotation(FF)V",
                                at = @At(value = "INVOKE", shift = At.Shift.AFTER, ordinal = 0, target = "Lorg/joml/Quaternionf;rotationYXZ(FFF)Lorg/joml/Quaternionf;", remap = false))
                        private void onRotate(float yaw, float pitch, CallbackInfo info) {}

                        @Inject(method = "setRotation(FF)V",
                                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/ChunkRenderingDataPreparer;method_52836()Z"))
                        private void checkIntermediary(CallbackInfo info) {}
                    }
                """.trimIndent(),
            )
        )
        // Also write a CRLF gradlew to verify GradlePass normalizes it to LF
        proj.resolve("gradlew").writeText("#!/bin/sh\r\necho hi\r\n", UTF_8)

        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val camJava = proj.resolve("src/main/java/com/example/demo/mixin/CameraMixin.java").readText(UTF_8)
        assertTrue(camJava.contains("import net.minecraft.client.Camera;"), camJava)
        assertTrue(camJava.contains("method = \"setRotation(FFF)V\""), "Expected NeoForge overload bridge to setRotation(FFF)V:\n$camJava")
        assertTrue(camJava.contains("private void onRotate(float yaw, float pitch, float _f2nExtra2, CallbackInfo info)"), "Expected extra float param inserted before CallbackInfo:\n$camJava")
        assertTrue(camJava.contains("Lnet/minecraft/client/renderer/SectionOcclusionGraph;consumeFrustumUpdate()Z"), "Expected unnamed intermediary method_52836 remapped:\n$camJava")

        val gradleRes = FabricToNeoForge1211GradlePass(sdk).apply(proj)
        assertTrue(gradleRes.refusals.isEmpty(), "Unexpected gradle refusals: ${gradleRes.refusals}")
        assertFalse(proj.resolve("gradlew").readText(UTF_8).contains('\r'), "gradlew must be LF-normalized")
    }

    @Test
    fun `migrates ColorProviderRegistry LootTableEvents MODIFY empty DataGeneratorEntrypoint client-env ModInitializer and static register helpers while failing closed`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m7-rich-rules")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    public class DemoMod implements ModInitializer {
                        public static final Object EAGER_BLK = new Object();
                        public static final Object HELPER_ITEM = regHelper(new Object(), "helper_item");
                        public static Object regHelper(Object item, String id) {
                            return Registry.register(BuiltInRegistries.ITEM, id, item);
                        }
                        @Override
                        public void onInitialize() {
                            Registry.register(BuiltInRegistries.BLOCK, "eager_blk", EAGER_BLK);
                            LootTableEvents.MODIFY.register((key, tableBuilder, source, registries) -> {
                                if (source.isBuiltin() && key != null) {
                                    tableBuilder.withPool(new Object());
                                }
                            });
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoDataGen.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    public class DemoDataGen implements DataGeneratorEntrypoint {
                        @Override
                        public void onInitializeDataGenerator(FabricDataGenerator g) {
                        }
                    }
                """.trimIndent(),
            ),
            clientJavaFiles = mapOf(
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry;
                    public class DemoClient implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            ColorProviderRegistry.ITEM.register((stack, tint) -> -1, null);
                            ColorProviderRegistry.BLOCK.register((st, lvl, pos, tint) -> -1, null);
                        }
                    }
                """.trimIndent(),
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")

        val modJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("public static Object EAGER_BLK;"), modJava)
        assertTrue(modJava.contains("public static Object HELPER_ITEM;"), modJava)
        assertTrue(modJava.contains("Supplier<Object> _f2nValSup"), modJava)
        assertTrue(modJava.contains("Consumer<Object> _f2nSetter"), modJava)
        assertTrue(modJava.contains("regHelper(() -> new Object(), \"helper_item\", _f2nV -> DemoMod.HELPER_ITEM = _f2nV)"), modJava)
        assertTrue(modJava.contains("LootTableLoadEvent"), modJava)
        assertTrue(modJava.contains("_f2nEv.getTable().addPool((new Object()).build())"), modJava)
        assertFalse(modJava.contains("net.fabricmc."), modJava)

        val dgJava = proj.resolve("src/main/java/com/example/demo/DemoDataGen.java").readText(UTF_8)
        assertFalse(dgJava.contains("DataGeneratorEntrypoint"), dgJava)
        assertFalse(dgJava.contains("net.fabricmc."), dgJava)

        val clientJava = proj.resolve("src/client/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("f2nRegisterItemColor"), clientJava)
        assertTrue(clientJava.contains("f2nRegisterBlockColor"), clientJava)
        assertTrue(clientJava.contains("RegisterColorHandlersEvent.Item"), clientJava)
        assertTrue(clientJava.contains("RegisterColorHandlersEvent.Block"), clientJava)
        assertFalse(clientJava.contains("net.fabricmc."), clientJava)

        // Client-only fabric.mod.json ("environment": "client") with main ModInitializer -> @Mod(dist = Dist.CLIENT)
        val clientOnlyProj = tempDir.resolve("m7-client-env-main")
        writeFabricProject(
            clientOnlyProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "clientonly",
                  "version": "1.0.0",
                  "license": "MIT",
                  "environment": "client",
                  "entrypoints": { "main": ["com.example.demo.ClientMain"] }
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/ClientMain.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    public class ClientMain implements ModInitializer {
                        @Override public void onInitialize() {}
                    }
                """.trimIndent()
            )
        )
        val coRes = FabricToNeoForge1211ApiPass(sdk).apply(clientOnlyProj)
        assertTrue(coRes.refusals.isEmpty(), "Unexpected refusals: ${coRes.refusals}")
        val coJava = clientOnlyProj.resolve("src/main/java/com/example/demo/ClientMain.java").readText(UTF_8)
        assertTrue(coJava.contains("@Mod(value = \"clientonly\", dist = Dist.CLIENT)"), coJava)

        // Negative tests: non-empty DataGeneratorEntrypoint and unsupported LootTableEvents.MODIFY ops MUST be refused!
        val badProj = tempDir.resolve("m7-refusals")
        writeFabricProject(
            badProj,
            javaFiles = mapOf(
                "com/example/demo/BadMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
                    public class BadMod implements DataGeneratorEntrypoint {
                        @Override
                        public void onInitializeDataGenerator(FabricDataGenerator g) {
                            g.createPack();
                        }
                        public void hook() {
                            LootTableEvents.MODIFY.register((key, tb, src, reg) -> {
                                tb.modifyPools(p -> {});
                            });
                        }
                    }
                """.trimIndent(),
            )
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-loot-table-events" && it.reason.startsWith("UNSUPPORTED_LOADER_API:") },
            "Expected LootTableEvents refusal, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" && it.reason.contains("DataGeneratorEntrypoint") },
            "Expected non-empty DataGeneratorEntrypoint refusal, got: ${badRes.refusals}"
        )
    }

    @Test
    fun `forwards NeoForge ClientLanguage components and rejects missing invocation proof`() {
        val bridge = Fabric1211ClientLanguageBridge
        val owner = bridge.OWNER
        val load = "(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/util/List;Z)L$owner;"
        val ctor = "(Ljava/util/Map;Z)V"
        val richCtor = "(Ljava/util/Map;ZLjava/util/Map;)V"
        val append = "(Ljava/lang/String;Ljava/util/List;Ljava/util/Map;)V"
        val richAppend = "(Ljava/lang/String;Ljava/util/List;Ljava/util/Map;Ljava/util/Map;)V"
        val json = "Lnet/minecraft/locale/Language;loadFromJson(Ljava/io/InputStream;Ljava/util/function/BiConsumer;"
        val richJson = "${json}Ljava/util/function/BiConsumer;)V"
        val calls = mapOf(
            ("loadFrom" to load) to setOf("L$owner;<init>$richCtor", "L$owner;appendFrom$richAppend"),
            ("<init>" to ctor) to setOf("L$owner;<init>$richCtor"),
            ("<init>" to richCtor) to emptySet(),
            ("appendFrom" to append) to setOf("L$owner;appendFrom$richAppend"),
            ("appendFrom" to richAppend) to setOf(richJson),
        )
        val imports = mapOf("InputStream" to "java.io.InputStream", "Language" to "net.minecraft.locale.Language",
            "BiConsumer" to "java.util.function.BiConsumer", "Map" to "java.util.Map",
            "CallbackInfo" to "org.spongepowered.asm.mixin.injection.callback.CallbackInfo")
        fun rewrite(code: String, verified: Boolean, targets: Map<Pair<String, String>, Set<String>> = calls): String {
            val md = com.github.javaparser.JavaParser().parseMethodDeclaration(code).result.orElseThrow()
            val ann = md.annotations.single().asNormalAnnotationExpr()
            val selector = ann.pairs.first().value.asStringLiteralExpr()
            val original = md.toString()
            assertTrue(bridge.matches(ann.nameAsString, selector.value))
            assertEquals(verified, bridge.rewrite(md, ann, selector, imports, targets))
            if (!verified) assertEquals(original, md.toString())
            return md.toString()
        }
        val ctorCode = """@Inject(method = "<init>", at = @At("RETURN"))
            void made(Map<String,String> text, boolean rtl, CallbackInfo ci) {}"""
        val code = """@Redirect(method = "appendFrom$append", at = @At(value = "INVOKE", target = "$json)V"))
            static void read(InputStream in, BiConsumer<String,String> sink, String lang) {
                if (enabled) Language.loadFromJson(in, sink.andThen(extra)); else Language.loadFromJson(in, sink);
            }"""
        val good = rewrite(code, true)
        assertTrue(good.contains(richJson) && good.contains("appendFrom$richAppend"), good)
        assertTrue(good.contains("sink.andThen(extra), _f2nLanguageComponents)"), good)
        assertTrue(good.contains("in, sink, _f2nLanguageComponents)"), good)
        assertTrue(rewrite(ctorCode, true).contains("<init>$richCtor"))
        rewrite(code, false, calls - ("appendFrom" to richAppend))
        rewrite(ctorCode, false, calls - ("<init>" to ctor))
        rewrite(code.replace("sink.andThen(extra)", "different"), false)
    }

    @Test
    fun `keeps local Unique helpers distinct from same arity Mixin targets`() {
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir))
        val root = tempDir.resolve("unique")
        val source = """
            package example;
            import net.minecraft.client.render.item.HeldItemRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Unique;
            @Mixin(HeldItemRenderer.class)
            abstract class Renderer {
                @Unique void renderItem(String name) {}
                void run(HeldItemRenderer other) {
                    this.renderItem("local");
                    renderItem("also local");
                    other.renderItem(1);
                }
            }
        """.trimIndent()
        writeFabricProject(root, javaFiles = mapOf("example/Renderer.java" to source))
        val result = FabricToNeoForge1211MappingPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val text = root.resolve("src/main/java/example/Renderer.java").readText()
        assertTrue("this.renderItem(\"local\")" in text && "renderItem(\"also local\")" in text, text)
        assertTrue("other.renderHandsWithItems(1)" in text, text)
    }

    @Test
    fun `refuses competing Unique and Shadow bindings without writing the mixin`() {
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir))
        val root = tempDir.resolve("conflict")
        val source = """
            package example;
            import net.minecraft.client.render.item.HeldItemRenderer;
            import org.spongepowered.asm.mixin.*;
            @Mixin(HeldItemRenderer.class)
            abstract class Renderer {
                @Unique void renderItem(String name) {}
                @Shadow abstract void renderItem(int id);
                void run() { this.renderItem("local"); }
            }
        """.trimIndent()
        writeFabricProject(root, javaFiles = mapOf("example/Renderer.java" to source))
        val result = FabricToNeoForge1211MappingPass(sdk).apply(root)
        assertTrue(result.refusals.any { it.reason.contains("local @Unique binding") })
        assertEquals(source, root.resolve("src/main/java/example/Renderer.java").readText())
    }

    @Test
    fun `keeps a unique varargs shadow binding and nested pattern type`() {
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir))
        val proj = tempDir.resolve("shadow-varargs-pattern")
        val path = "com/example/demo/mixin/ItemMixin.java"
        writeFabricProject(proj, javaFiles = mapOf(path to """
            package com.example.demo.mixin;
            import net.minecraft.client.render.item.HeldItemRenderer;
            import net.minecraft.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            @Mixin(HeldItemRenderer.class)
            public abstract class ItemMixin {
                @Shadow protected abstract void show(String key, Object... values);
                void check(Object candidate, Helper helper) {
                    show("empty");
                    this.show("one", candidate);
                    show("more", 1, 2);
                    helper.show("other");
                    if (candidate instanceof Entity.PositionUpdater updater) {
                        helper.accept(updater);
                    }
                }
                static class Helper {
                    void show(String label) {}
                    void accept(Object o) {}
                }
            }
        """.trimIndent()))
        val result = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val java = proj.resolve("src/main/java/$path").readText(UTF_8)
        for (expected in listOf("abstract void showTranslated(String key, Object... values)",
            "showTranslated(\"empty\")", "this.showTranslated(\"one\", candidate)",
            "showTranslated(\"more\", 1, 2)", "helper.show(\"other\")",
            "instanceof Entity.MoveFunction updater")) {
            assertTrue(java.contains(expected), "$expected in $java")
        }
        assertFalse(java.contains("showComponent("), java)
    }

    @Test
    fun `respects shadow overload arity nested mixin scope local shadowing and getOrDefault return inference`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m7-shadow-and-generics")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/mixin/OverloadShadowMixin.java" to """
                    package com.example.demo.mixin;
                    import net.minecraft.client.render.item.HeldItemRenderer;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.Util;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(HeldItemRenderer.class)
                    public abstract class OverloadShadowMixin {
                        @Shadow public abstract void renderItem(int a);
                        @Shadow public abstract void renderItem(int a, int b);
                        public void invokeBoth() {
                            this.renderItem(1);
                            this.renderItem(1, 2);
                        }
                        public String inferGetOrDefault(java.util.Map<String, Identifier> map) {
                            return java.util.Objects.requireNonNull(map.getOrDefault("k", Identifier.of("a", "b"))).getNamespace();
                        }
                    }
                """.trimIndent(),
                "com/example/demo/mixin/NestedScopeMixin.java" to """
                    package com.example.demo.mixin;
                    import java.util.concurrent.ExecutorService;
                    import net.minecraft.util.Util;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Util.class)
                    public class NestedScopeMixin {
                        @Shadow private static ExecutorService MAIN_WORKER_EXECUTOR;
                        public Object localShadowed() {
                            Object MAIN_WORKER_EXECUTOR = "local";
                            return MAIN_WORKER_EXECUTOR;
                        }
                        public static class InnerHelper {
                            public static Object useLocal(Object MAIN_WORKER_EXECUTOR) {
                                return MAIN_WORKER_EXECUTOR;
                            }
                        }
                    }
                """.trimIndent(),
            )
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")

        val ovJava = proj.resolve("src/main/java/com/example/demo/mixin/OverloadShadowMixin.java").readText(UTF_8)
        assertTrue(ovJava.contains("public abstract void renderHandsWithItems(int a);"), ovJava)
        assertTrue(ovJava.contains("public abstract void renderItem(int a, int b);"), ovJava)
        assertTrue(ovJava.contains("this.renderHandsWithItems(1);"), ovJava)
        assertTrue(ovJava.contains("this.renderItem(1, 2);"), ovJava)

        val nsJava = proj.resolve("src/main/java/com/example/demo/mixin/NestedScopeMixin.java").readText(UTF_8)
        assertTrue(nsJava.contains("private static ExecutorService BACKGROUND_EXECUTOR;"), nsJava)
        assertTrue(nsJava.contains("Object MAIN_WORKER_EXECUTOR = \"local\";"), nsJava)
        assertTrue(nsJava.contains("return MAIN_WORKER_EXECUTOR;"), nsJava)
        assertFalse(nsJava.contains("return BACKGROUND_EXECUTOR;"), nsJava)
    }

    @Test
    fun `preserves binary dollar in mixin targets and bridges bare ModifyVariable on NeoForge delegating overload`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m7-mixin-binary-and-bare-bridge")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/mixin/InnerTargetMixin.java" to """
                    package com.example.demo.mixin;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(targets = {
                        "net/minecraft/item/Item${'$'}Settings",
                        "net.minecraft.item.Item${'$'}Settings",
                        "Lnet/minecraft/item/Item${'$'}Settings;"
                    })
                    public class InnerTargetMixin {}
                """.trimIndent(),
                "com/example/demo/mixin/BareModifyVarCameraMixin.java" to """
                    package com.example.demo.mixin;
                    import net.minecraft.client.render.Camera;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    @Mixin(Camera.class)
                    public class BareModifyVarCameraMixin {
                        @ModifyVariable(method = "setRotation", at = @At(value = "FIELD", target = "Lnet/minecraft/util/Util;" + "MAIN_WORKER_EXECUTOR:Ljava/util/concurrent/ExecutorService;"), ordinal = 0)
                        private float tweakYaw(float yaw) {
                            return yaw;
                        }
                    }
                """.trimIndent(),
            )
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")

        val innerJava = proj.resolve("src/main/java/com/example/demo/mixin/InnerTargetMixin.java").readText(UTF_8)
        assertTrue(innerJava.contains("\"net/minecraft/world/item/Item${'$'}Properties\""), innerJava)
        assertTrue(innerJava.contains("\"net.minecraft.world.item.Item${'$'}Properties\""), innerJava)
        assertTrue(innerJava.contains("\"Lnet/minecraft/world/item/Item${'$'}Properties;\""), innerJava)
        assertFalse(innerJava.contains("Item/Properties"), innerJava)

        val bareJava = proj.resolve("src/main/java/com/example/demo/mixin/BareModifyVarCameraMixin.java").readText(UTF_8)
        assertTrue(bareJava.contains("@ModifyVariable(method = \"setRotation(FFF)V\""), bareJava)
        assertTrue(bareJava.contains("\"Lnet/minecraft/Util;BACKGROUND_EXECUTOR:Ljava/util/concurrent/ExecutorService;\""), bareJava)
        assertTrue(bareJava.contains("private float tweakYaw(float yaw)"), bareJava)
        assertTrue(
            mapRes.changes.any { it.ruleId == "f2n.1211.mapping.mixin-neoforge-overload-bridge" },
            "Expected overload bridge change, got: ${mapRes.changes}"
        )
    }

    @Test
    fun `migrates PayloadTypeRegistry ServerPlayNetworking ClientPlayNetworking MenuScreens and refuses unsupported networking`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m8-payload-and-menuscreens")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            PayloadTypeRegistry.playS2C().register(DemoPayload.ID, DemoPayload.CODEC);
                            PayloadTypeRegistry.playC2S().register(DemoPayload.ID, DemoPayload.CODEC);
                            ServerPlayNetworking.registerGlobalReceiver(DemoPayload.ID, (payload, ctx) -> {
                                var p = ctx.player();
                                var srv = ctx.server();
                            });
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoPayload.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    public record DemoPayload() {
                        public static final Object ID = null;
                        public static final Object CODEC = null;
                        public static void receive(DemoPayload payload, ClientPlayNetworking.Context context) {
                            context.client().execute(() -> {});
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.minecraft.client.gui.screens.MenuScreens;
                    @net.fabricmc.api.Environment(net.fabricmc.api.EnvType.CLIENT)
                    public class DemoClient implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            MenuScreens.register(null, null);
                            ClientPlayNetworking.registerGlobalReceiver(DemoPayload.ID, DemoPayload::receive);
                            ClientPlayNetworking.registerGlobalReceiver(DemoPayload.ID, (p, ctx) -> {
                                var mc = ctx.client();
                            });
                        }
                    }
                """.trimIndent(),
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")

        val mainJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(mainJava.contains("f2nRegisterPayloadS2C"), mainJava)
        assertTrue(mainJava.contains("f2nRegisterPayloadC2S"), mainJava)
        assertTrue(mainJava.contains("f2nRegisterServerPayloadHandler"), mainJava)
        assertTrue(mainJava.contains("RegisterPayloadHandlersEvent"), mainJava)
        assertTrue(mainJava.contains("playBidirectional"), mainJava)
        assertTrue(mainJava.contains("((net.minecraft.server.level.ServerPlayer) ctx.player())"), mainJava)
        assertTrue(mainJava.contains("ctx.player().getServer()"), mainJava)
        assertFalse(mainJava.contains("net.fabricmc."), mainJava)

        val payloadJava = proj.resolve("src/main/java/com/example/demo/DemoPayload.java").readText(UTF_8)
        assertTrue(payloadJava.contains("IPayloadContext context"), payloadJava)
        assertTrue(payloadJava.contains("net.minecraft.client.Minecraft.getInstance().execute"), payloadJava)
        assertFalse(payloadJava.contains("net.fabricmc."), payloadJava)

        val clientJava = proj.resolve("src/main/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("@OnlyIn(Dist.CLIENT)"), clientJava)
        assertTrue(clientJava.contains("f2nRegisterMenuScreen"), clientJava)
        assertTrue(clientJava.contains("RegisterMenuScreensEvent"), clientJava)
        assertTrue(clientJava.contains("f2nRegisterClientPayloadHandler"), clientJava)
        assertTrue(clientJava.contains("net.minecraft.client.Minecraft.getInstance()"), clientJava)
        assertFalse(clientJava.contains("net.fabricmc."), clientJava)

        // Negative: configurationS2C and context.responseSender() MUST fail closed
        val badProj = tempDir.resolve("m8-bad-networking")
        writeFabricProject(
            badProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            PayloadTypeRegistry.configurationS2C().register(null, null);
                            ServerPlayNetworking.registerGlobalReceiver(null, (p, ctx) -> {
                                ctx.responseSender();
                            });
                        }
                    }
                """.trimIndent(),
            )
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badRes.refusals.count { it.ruleId == "f2n.1211.api.refusal-payload-networking" && it.reason.startsWith("UNSUPPORTED_LOADER_API:") } >= 2,
            "Expected >= 2 payload-networking refusals, got: ${badRes.refusals}"
        )
    }

    @Test
    fun `migrates ServerLivingEntityEvents ServerPlayConnectionEvents FuelRegistry paired BlockItem helper lowcodefml and enforces hardened refusals`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m8-gameplay-and-blocks")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
                    import net.fabricmc.fabric.api.registry.FuelRegistry;
                    import net.minecraft.world.entity.EntityType;
                    public class DemoMod implements ModInitializer {
                        public static final Object E = EntityType.Builder.of(null, null).sized(1f, 1f).build();
                        @Override
                        public void onInitialize() {
                            ServerLivingEntityEvents.AFTER_DEATH.register((entity, src) -> {});
                            ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, src, amt) -> true);
                            ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, src, base, taken, blk) -> {});
                            ServerPlayConnectionEvents.JOIN.register(new JoinListener());
                            ItemTooltipCallback.EVENT.register(new TooltipListener());
                            FuelRegistry.INSTANCE.add(ModBlocks.DEMO_BLOCK, 250);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/JoinListener.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.networking.v1.PacketSender;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
                    public class JoinListener implements ServerPlayConnectionEvents.Join {
                        @Override
                        public void onPlayReady(Object handler, PacketSender sender, Object server) {
                            handler.toString();
                        }
                    }
                """.trimIndent(),
                "com/example/demo/TooltipListener.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
                    public class TooltipListener implements ItemTooltipCallback {
                        @Override
                        public void getTooltip(Object stack, Object ctx, Object flag, Object lines) {}
                    }
                """.trimIndent(),
                "com/example/demo/ModBlocks.java" to """
                    package com.example.demo;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.world.level.block.Block;
                    public class ModBlocks {
                        public static final Block DEMO_BLOCK = registerBlock("demo_block", new Block(null));
                        private static Block registerBlock(String name, Block block) {
                            Block registeredBlock = Registry.register(BuiltInRegistries.BLOCK, name, block);
                            registerBlockItem(name, registeredBlock);
                            return registeredBlock;
                        }
                        private static void registerBlockItem(String name, Block block) {
                            Object item = new Object();
                            Registry.register(BuiltInRegistries.ITEM, name, item);
                        }
                    }
                """.trimIndent(),
            )
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")

        val mainJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(mainJava.contains(".build(\"\")"), mainJava)
        assertTrue(mainJava.contains("LivingDeathEvent"), mainJava)
        assertTrue(mainJava.contains("LivingIncomingDamageEvent"), mainJava)
        assertTrue(mainJava.contains("LivingDamageEvent.Post"), mainJava)
        assertTrue(mainJava.contains("PlayerEvent.PlayerLoggedInEvent"), mainJava)
        assertTrue(mainJava.contains("ItemTooltipEvent"), mainJava)
        assertTrue(mainJava.contains("FurnaceFuelBurnTimeEvent"), mainJava)
        assertFalse(mainJava.contains("net.fabricmc."), mainJava)

        val joinJava = proj.resolve("src/main/java/com/example/demo/JoinListener.java").readText(UTF_8)
        assertFalse(joinJava.contains("PacketSender"), joinJava)
        assertFalse(joinJava.contains("net.fabricmc."), joinJava)

        val blocksJava = proj.resolve("src/main/java/com/example/demo/ModBlocks.java").readText(UTF_8)
        assertTrue(blocksJava.contains("AtomicReference"), blocksJava)
        assertTrue(blocksJava.contains("f2nRegisterDeferredLazy(BuiltInRegistries.BLOCK"), blocksJava)
        assertTrue(blocksJava.contains("f2nRegisterDeferredLazy(BuiltInRegistries.ITEM"), blocksJava)
        assertTrue(blocksJava.contains("Supplier<Block> _f2nBlkSup"), blocksJava)

        // Mixin-only entrypoint-less mod -> lowcodefml in neoforge.mods.toml
        val mixinOnlyProj = tempDir.resolve("m8-mixin-only")
        writeFabricProject(
            mixinOnlyProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "mixinonly",
                  "version": "1.0.0",
                  "license": "MIT",
                  "mixins": ["mixinonly.mixins.json"]
                }
            """.trimIndent(),
            javaFiles = mapOf("com/example/mixinonly/Dummy.java" to "package com.example.mixinonly; public class Dummy {}")
        )
        val gradleRes = FabricToNeoForge1211GradlePass(sdk).apply(mixinOnlyProj)
        assertTrue(gradleRes.refusals.isEmpty(), "Unexpected gradle refusals: ${gradleRes.refusals}")
        val toml = mixinOnlyProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText(UTF_8)
        assertTrue(toml.contains("modLoader=\"lowcodefml\""), toml)

        // Negative tests: ALLOW_DEATH using damageAmount, PacketSender used in Join, FuelRegistry.remove, and DataGenerator with static block or generated files MUST refuse
        val badProj = tempDir.resolve("m8-hardened-refusals")
        writeFabricProject(
            badProj,
            javaFiles = mapOf(
                "com/example/demo/BadEvents.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
                    import net.fabricmc.fabric.api.networking.v1.PacketSender;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
                    import net.fabricmc.fabric.api.registry.FuelRegistry;
                    public class BadEvents implements ServerPlayConnectionEvents.Join {
                        @Override
                        public void onPlayReady(Object handler, PacketSender sender, Object server) {
                            sender.toString();
                        }
                        public void badHooks() {
                            ServerLivingEntityEvents.ALLOW_DEATH.register((e, s, dmg) -> dmg > 0f);
                            FuelRegistry.INSTANCE.remove(null);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/SneakyDataGen.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    public class SneakyDataGen implements DataGeneratorEntrypoint {
                        static { System.out.println("side effect"); }
                        @Override
                        public void onInitializeDataGenerator(FabricDataGenerator g) {}
                    }
                """.trimIndent(),
            )
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-server-play-packet-sender" },
            "Expected PacketSender refusal, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-server-living-entity-events" },
            "Expected ALLOW_DEATH damageAmount refusal, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-fuel-registry" },
            "Expected FuelRegistry.remove refusal, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" && it.reason.contains("DataGeneratorEntrypoint") },
            "Expected SneakyDataGen with static initializer block to be refused, got: ${badRes.refusals}"
        )
    }

    @Test
    fun `atomic staged pipeline rolls back all writes and preserves fabric mod json on refusal or analyze`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val route = com.modporter.routes.MigrationRoutes.get("fabric-1.21.1-to-neoforge-1.21.1")!!
        val migCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfiles.get(route.source),
            target = com.modporter.platforms.PlatformProfiles.get(route.target),
        )
        val provider = FabricToNeoForge1211RulePackProvider()

        // Case A: analyze() never writes to disk or deletes fabric.mod.json
        val dryProj = tempDir.resolve("atomic-dry")
        val origGood = """
            package com.example.demo;
            import net.fabricmc.api.ModInitializer;
            import net.minecraft.util.Identifier;
            public class DemoMod implements ModInitializer {
                public static final Identifier ID = Identifier.of("demo", "a");
                @Override public void onInitialize() {}
            }
        """.trimIndent()
        writeFabricProject(
            dryProj,
            fabricModJson = """{"schemaVersion":1,"id":"demo","version":"1.0.0","license":"MIT","entrypoints":{"main":["com.example.demo.DemoMod"]}}""",
            javaFiles = mapOf("com/example/demo/DemoMod.java" to origGood),
        )
        val dryPasses = provider.create(migCtx, com.modporter.registry.PipelineOptions(sdkPair = sdkPair))
        val dryResults = dryPasses.map { it.analyze(dryProj) }
        assertTrue(dryResults.all { it.refusals.isEmpty() }, "Unexpected dry-run refusals: $dryResults")
        assertEquals(origGood, dryProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8))
        assertTrue(dryProj.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(dryProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())

        // Case B: refusal in Pass 2 (ApiPass) rolls back Pass 1 (MappingPass) edits and keeps fabric.mod.json
        val apiFailProj = tempDir.resolve("atomic-api-refusal")
        writeFabricProject(
            apiFailProj,
            fabricModJson = """{"schemaVersion":1,"id":"demo","version":"1.0.0","license":"MIT","entrypoints":{"main":["com.example.demo.DemoMod"]}}""",
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to origGood,
                "com/example/demo/Bad.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.renderer.v1.Renderer;
                    public class Bad { Renderer r; }
                """.trimIndent(),
            ),
        )
        val apiFailPasses = provider.create(migCtx, com.modporter.registry.PipelineOptions(sdkPair = sdkPair))
        val apiFailResults = apiFailPasses.map { it.apply(apiFailProj) }
        assertTrue(apiFailResults[1].refusals.isNotEmpty(), "Expected ApiPass refusal")
        assertEquals(origGood, apiFailProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8))
        assertTrue(apiFailProj.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(apiFailProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())

        // Case C: refusal in Pass 3 (GradlePass) rolls back Pass 1 + Pass 2 edits and keeps fabric.mod.json
        val gradleFailProj = tempDir.resolve("atomic-gradle-refusal")
        writeFabricProject(
            gradleFailProj,
            fabricModJson = """{"schemaVersion":1,"id":"demo","version":"1.0.0","license":"MIT","entrypoints":{"main":["com.example.demo.DemoMod"]},"depends":{"cloth-config":"*"}}""",
            javaFiles = mapOf("com/example/demo/DemoMod.java" to origGood),
        )
        val gradleFailPasses = provider.create(migCtx, com.modporter.registry.PipelineOptions(sdkPair = sdkPair))
        val gradleFailResults = gradleFailPasses.map { it.apply(gradleFailProj) }
        assertTrue(gradleFailResults[2].refusals.isNotEmpty(), "Expected GradlePass refusal")
        assertEquals(origGood, gradleFailProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8))
        assertTrue(gradleFailProj.resolve("src/main/resources/fabric.mod.json").exists())
        assertFalse(gradleFailProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())

        // Case D: clean 3-pass apply commits all staged writes and deletes fabric.mod.json
        val okPasses = provider.create(migCtx, com.modporter.registry.PipelineOptions(sdkPair = sdkPair))
        val okResults = okPasses.map { it.apply(dryProj) }
        assertTrue(okResults.all { it.refusals.isEmpty() }, "Unexpected refusals: $okResults")
        val migrated = dryProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(migrated.contains("ResourceLocation.fromNamespaceAndPath"), migrated)
        assertTrue(migrated.contains("@Mod(\"demo\")"), migrated)
        assertFalse(dryProj.resolve("src/main/resources/fabric.mod.json").exists())
        assertTrue(dryProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
    }

    @Test
    fun `hardens payload networking for client-only mods context escapes unsupported calls and codec checks`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: client-only mod (no main entrypoint) registering S2C payload & client receiver
        val clientOnlyProj = tempDir.resolve("carbon-client-only-net")
        writeFabricProject(
            clientOnlyProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "clientnet",
                  "version": "1.0.0",
                  "license": "MIT",
                  "entrypoints": { "client": ["com.example.demo.ClientOnlyNet"] }
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/ClientOnlyNet.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
                    public class ClientOnlyNet implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            PayloadTypeRegistry.playS2C().register(null, null);
                            ClientPlayNetworking.registerGlobalReceiver(null, (payload, ctx) -> {
                                var mc = ctx.client();
                                var pl = ctx.player();
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val coRes = FabricToNeoForge1211ApiPass(sdk).apply(clientOnlyProj)
        assertTrue(coRes.refusals.isEmpty(), "Unexpected client-only networking refusals: ${coRes.refusals}")
        val coJava = clientOnlyProj.resolve("src/main/java/com/example/demo/ClientOnlyNet.java").readText(UTF_8)
        assertTrue(coJava.contains("f2nRegisterPayloadS2C"), coJava)
        assertTrue(coJava.contains("f2nRegisterClientPayloadHandler"), coJava)
        assertTrue(coJava.contains("RegisterPayloadHandlersEvent"), coJava)
        assertTrue(coJava.contains("Orphan Fabric C2S payload handler"), coJava)
        assertTrue(coJava.contains("Orphan Fabric S2C payload handler"), coJava)
        assertTrue(coJava.contains("Mismatched C2S/S2C StreamCodecs"), coJava)
        assertFalse(coJava.contains("net.fabricmc."), coJava)

        // Negative: context escapes (helper call, var alias, method ref, ctx.channel()) and unsupported ServerPlayNetworking/ClientPlayNetworking calls
        val badNetProj = tempDir.resolve("carbon-bad-net-escapes")
        writeFabricProject(
            badNetProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
                    public class DemoMod implements ModInitializer {
                        private static void helper(Object p, Object ctx) {}
                        @Override
                        public void onInitialize() {
                            ServerPlayNetworking.registerGlobalReceiver(null, (p, ctx) -> { helper(p, ctx); });
                            ServerPlayNetworking.registerGlobalReceiver(null, (p, ctx) -> { var c = ctx; });
                            ServerPlayNetworking.registerGlobalReceiver(null, (p, ctx) -> { java.util.function.Supplier<?> s = ctx::responseSender; });
                            ServerPlayNetworking.registerGlobalReceiver(null, (p, ctx) -> { ctx.channel(); });
                            ServerPlayNetworking.canSend(null, null);
                            ClientPlayNetworking.unregisterGlobalReceiver(null);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badNetProj)
        val netRefusals = badRes.refusals.filter { it.ruleId == "f2n.1211.api.refusal-payload-networking" }
        assertTrue(netRefusals.size >= 6, "Expected >= 6 payload-networking refusals, got (${netRefusals.size}): $netRefusals")
    }

    @Test
    fun `prevents lowcodefml when Mod synthesized refuses custom entrypoints adapters jij unmapped deps and pins gradle sha256`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: fabric.mod.json omits entrypoints, but Java class implements ModInitializer -> ApiPass adds @Mod, GradlePass MUST emit javafml + pinned SHA-256!
        val synthModProj = tempDir.resolve("carbon-no-ep-mod")
        writeFabricProject(
            synthModProj,
            fabricModJson = """{"schemaVersion":1,"id":"synthmod","version":"1.0.0","license":"MIT"}""",
            javaFiles = mapOf(
                "com/example/demo/ImplicitMain.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    public class ImplicitMain implements ModInitializer {
                        @Override public void onInitialize() {}
                    }
                """.trimIndent(),
            ),
        )
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(synthModProj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val gradRes = FabricToNeoForge1211GradlePass(sdk).apply(synthModProj)
        assertTrue(gradRes.refusals.isEmpty(), "Unexpected Gradle refusals: ${gradRes.refusals}")
        val toml = synthModProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText(UTF_8)
        assertTrue(toml.contains("modLoader=\"javafml\""), toml)
        assertFalse(toml.contains("lowcodefml"), toml)
        val wrapperProps = synthModProj.resolve("gradle/wrapper/gradle-wrapper.properties").readText(UTF_8)
        assertTrue(wrapperProps.contains("distributionSha256Sum=${FabricToNeoForge1211GradlePass.TARGET_GRADLE_SHA256}"), wrapperProps)

        // Negative: languageAdapters, jars, method-ref entrypoints, custom otherEntrypoints, unmapped meta.depends, and unmapped build.gradle deps/include
        val badMetaProj = tempDir.resolve("carbon-bad-meta-deps")
        writeFabricProject(
            badMetaProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "badmeta",
                  "version": "1.0.0",
                  "license": "MIT",
                  "languageAdapters": { "kotlin": "net.fabricmc.language.kotlin.KotlinAdapter" },
                  "jars": [{ "file": "META-INF/jars/bundled.jar" }],
                  "entrypoints": {
                    "main": ["com.example.demo.DemoMod::init"],
                    "emi": ["com.example.demo.EmiPlugin"]
                  },
                  "depends": {
                    "fabricloader": ">=0.18.4",
                    "minecraft": "1.21.1",
                    "cloth-config": ">=15.0.0"
                  }
                }
            """.trimIndent(),
            javaFiles = mapOf("com/example/demo/DemoMod.java" to "package com.example.demo; public class DemoMod {}"),
        )
        badMetaProj.resolve("build.gradle").writeText(
            """
            plugins { id 'net.fabricmc.fabric-loom-remap' version '1.18.2' }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                implementation "com.example.thirdparty:custom-lib:1.0.0"
                modApi "me.shedaniel.cloth:cloth-config-fabric:15.0.127"
                include "com.example.jij:nested-dep:2.0.0"
            }
            """.trimIndent() + "\n",
            UTF_8,
        )
        val badGradle = FabricToNeoForge1211GradlePass(sdk).apply(badMetaProj)
        val metaRefusals = badGradle.refusals.filter { it.ruleId == "f2n.1211.gradle.refusal-unsupported-metadata" }
        val depRefusals = badGradle.refusals.filter { it.ruleId == "f2n.1211.gradle.refusal-unsupported-dependency" }
        assertTrue(metaRefusals.size >= 4, "Expected >= 4 unsupported metadata refusals, got: $metaRefusals")
        assertTrue(depRefusals.size >= 4, "Expected >= 4 unsupported dependency refusals (1 depends + 3 gradle), got: $depRefusals")
        assertTrue(badMetaProj.resolve("src/main/resources/fabric.mod.json").exists(), "Refusal must not delete fabric.mod.json")
    }

    @Test
    fun `enforces fqn residual checks menu screens forms explicit constructors datagen guards fuel single eval and exact callback rule ids`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: explicit 0-arg constructor, FQN/static MenuScreens.register, side-effecting FuelRegistry single-eval, and exact callback rule-IDs
        val okProj = tempDir.resolve("carbon-m8-soundness-ok")
        writeFabricProject(
            okProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.registry.FuelRegistry;
                    public class DemoMod implements ModInitializer {
                        private boolean ready;
                        public DemoMod() { this.ready = true; }
                        private static Object pickFuel() { return null; }
                        private static int pickTime() { return 300; }
                        @Override
                        public void onInitialize() {
                            FuelRegistry.INSTANCE.add(pickFuel(), pickTime());
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import static net.minecraft.client.gui.screens.MenuScreens.register;
                    public class DemoClient implements ClientModInitializer {
                        public DemoClient() {}
                        @Override
                        public void onInitializeClient() {
                            net.minecraft.client.gui.screens.MenuScreens.register(null, null);
                            register(null, null);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/TipCb.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
                    public class TipCb implements ItemTooltipCallback {
                        @Override public void getTooltip(Object a, Object b, Object c, Object d) {}
                    }
                """.trimIndent(),
                "com/example/demo/DeathCb.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
                    public class DeathCb implements ServerLivingEntityEvents.AfterDeath {
                        @Override public void afterDeath(Object a, Object b) {}
                    }
                """.trimIndent(),
            ),
        )
        val okRes = FabricToNeoForge1211ApiPass(sdk).apply(okProj)
        assertTrue(okRes.refusals.isEmpty(), "Unexpected refusals: ${okRes.refusals}")
        val modJava = okProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("this.onInitialize();"), "Explicit 0-arg constructor must invoke onInitialize():\n$modJava")
        assertTrue(modJava.contains("final Object _f2nFuel = pickFuel();"), modJava)
        assertTrue(modJava.contains("final int _f2nBurnTime = pickTime();"), modJava)
        assertTrue(modJava.contains("if (_f2nBurnTime < 0)") && modJava.contains("IllegalArgumentException"), modJava)
        val clientJava = okProj.resolve("src/main/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("this.onInitializeClient();"), clientJava)
        assertEquals(2, Regex("DemoClient\\.f2nRegisterMenuScreen\\(").findAll(clientJava).count(), clientJava)
        assertTrue(okRes.changes.any { it.file.fileName.toString() == "TipCb.java" && it.ruleId == "f2n.1211.api.item-tooltip-callback" })
        assertTrue(okRes.changes.any { it.file.fileName.toString() == "DeathCb.java" && it.ruleId == "f2n.1211.api.server-living-entity-events" })
        assertFalse(okRes.changes.any { it.file.fileName.toString() in setOf("TipCb.java", "DeathCb.java") && it.ruleId == "f2n.1211.api.server-world-events" })

        // Negative: FQN net.fabricmc.* without imports, MenuScreens.register without owner, parameterized-only entrypoint ctor, negative FuelRegistry burn time, custom configureDataGeneration / same-file datagen ref
        val badProj = tempDir.resolve("carbon-m8-soundness-bad")
        writeFabricProject(
            badProj,
            extraBuildBlock = "fabricApi { configureDataGeneration { outputDirectory = file(\"src/generated/resources\") } }",
            fabricModJson = """{"schemaVersion":1,"id":"demo","version":"1.0.0","license":"MIT"}""",
            javaFiles = mapOf(
                "com/example/demo/FqnBad.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.registry.FuelRegistry;
                    @net.fabricmc.api.CustomUnsupported
                    public class FqnBad {
                        net.fabricmc.fabric.api.renderer.v1.Renderer f;
                        public void run() {
                            net.fabricmc.fabric.api.biome.v1.BiomeModifications.addFeature(null);
                            net.minecraft.client.gui.screens.MenuScreens.register(null, null);
                            FuelRegistry.INSTANCE.add(null, -10);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/CustomDg.java" to """
                    package com.example.demo;
                    import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
                    import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;
                    public class CustomDg implements DataGeneratorEntrypoint {
                        @Override public void onInitializeDataGenerator(FabricDataGenerator g) {}
                    }
                    class SameFileConsumer { Class<?> c = CustomDg.class; }
                """.trimIndent(),
            ),
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" && it.reason.contains("Renderer") }, "Expected FQN Renderer refusal: ${badRes.refusals}")
        assertTrue(badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" && it.reason.contains("BiomeModifications") }, "Expected FQN BiomeModifications refusal: ${badRes.refusals}")
        assertTrue(badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" && it.reason.contains("CustomUnsupported") }, "Expected FQN annotation refusal: ${badRes.refusals}")
        assertTrue(badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-menu-screens-no-owner" }, "Expected MenuScreens no-owner refusal: ${badRes.refusals}")
        assertTrue(badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-fuel-registry" && it.reason.contains("negative") }, "Expected negative fuel refusal: ${badRes.refusals}")
        assertTrue(badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" && it.reason.contains("DataGeneratorEntrypoint") }, "Expected CustomDg refusal: ${badRes.refusals}")

        // Negative: parameterized-only entrypoint constructor MUST refuse
        val badCtorProj = tempDir.resolve("carbon-bad-ctor")
        writeFabricProject(
            badCtorProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    public class DemoMod implements ModInitializer {
                        public DemoMod(int x) {}
                        @Override public void onInitialize() {}
                    }
                """.trimIndent(),
            ),
        )
        val badCtorRes = FabricToNeoForge1211ApiPass(sdk).apply(badCtorProj)
        assertTrue(badCtorRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-entrypoint-constructor" }, "Expected bad constructor refusal: ${badCtorRes.refusals}")
    }

    @Test
    fun `migrates PlayerBlockBreakEvents AttackBlockCallback UseItemCallback FabricParticleTypes ParticleFactoryRegistry and refuses unsupported forms and loom injected interfaces`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: PlayerBlockBreakEvents (BEFORE/AFTER/CANCELED), AttackBlockCallback, UseItemCallback, FabricParticleTypes, ParticleFactoryRegistry
        val okProj = tempDir.resolve("m9-events-and-particles")
        writeFabricProject(
            okProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
                    import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
                    import net.fabricmc.fabric.api.event.player.UseItemCallback;
                    import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
                    public class DemoMod implements ModInitializer {
                        public static final Object P1 = FabricParticleTypes.simple();
                        public static final Object P2 = FabricParticleTypes.simple(true);
                        @Override
                        public void onInitialize() {
                            PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, be) -> true);
                            PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, be) -> {});
                            PlayerBlockBreakEvents.CANCELED.register((world, player, pos, state, be) -> {});
                            AttackBlockCallback.EVENT.register((player, world, hand, pos, dir) -> null);
                            UseItemCallback.EVENT.register((player, world, hand) -> null);
                        }
                    }
                """.trimIndent(),
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.particle.v1.ParticleFactoryRegistry;
                    public class DemoClient implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            ParticleFactoryRegistry.getInstance().register(null, null);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = FabricToNeoForge1211ApiPass(sdk).apply(okProj)
        assertTrue(res.refusals.isEmpty(), "Unexpected M9 API refusals: ${res.refusals}")

        val modJava = okProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("new SimpleParticleType(false)"), modJava)
        assertTrue(modJava.contains("new SimpleParticleType(true)"), modJava)
        assertTrue(modJava.contains("BlockEvent.BreakEvent"), modJava)
        assertTrue(modJava.contains("EventPriority.LOWEST, false, BlockEvent.BreakEvent.class"), modJava)
        assertTrue(modJava.contains("EventPriority.LOWEST, true, BlockEvent.BreakEvent.class"), modJava)
        assertTrue(modJava.contains("PlayerInteractEvent.LeftClickBlock"), modJava)
        assertTrue(modJava.contains("PlayerInteractEvent.LeftClickBlock.Action.START"), modJava)
        assertTrue(modJava.contains("PlayerInteractEvent.LeftClickBlock.Action.CLIENT_HOLD"), modJava)
        assertTrue(modJava.contains("PlayerInteractEvent.RightClickItem"), modJava)
        assertTrue(modJava.contains("_f2nRes.getResult().consumesAction()"), modJava)
        assertTrue(modJava.contains("setItemInHand(_f2nEv.getHand(), _f2nRes.getObject())"), modJava)
        assertFalse(modJava.contains("net.fabricmc."), modJava)

        val clientJava = okProj.resolve("src/main/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("f2nRegisterParticleProvider"), clientJava)
        assertTrue(clientJava.contains("RegisterParticleProvidersEvent"), clientJava)
        assertTrue(clientJava.contains("registerSpriteSet"), clientJava)
        assertTrue(clientJava.contains("registerSpecial"), clientJava)
        assertFalse(clientJava.contains("net.fabricmc."), clientJava)

        // Negative: FabricParticleTypes.complex, ParticleFactoryRegistry without client entrypoint (even when main entrypoint exists!),
        // non-inline PlayerBlockBreakEvents.AFTER, post-break world query inside AFTER, and loom:injected_interfaces MUST fail closed
        val badProj = tempDir.resolve("m9-refusals")
        writeFabricProject(
            badProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "badm9",
                  "version": "1.0.0",
                  "license": "MIT",
                  "entrypoints": {
                    "main": ["com.example.demo.BadM9"]
                  },
                  "custom": {
                    "loom:injected_interfaces": {
                      "net/minecraft/class_1676": ["com/example/demo/InjectedIface"]
                    }
                  }
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/BadM9.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.client.particle.v1.ParticleFactoryRegistry;
                    import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
                    import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
                    public class BadM9 implements ModInitializer {
                        private static void onAfter(Object w, Object p, Object pos, Object s, Object be) {}
                        @Override
                        public void onInitialize() {
                            FabricParticleTypes.complex(null, null);
                            ParticleFactoryRegistry.getInstance().register(null, null);
                            PlayerBlockBreakEvents.AFTER.register(BadM9::onAfter);
                            PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, be) -> {
                                world.getBlockState(pos);
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val badApi = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badApi.refusals.count { it.ruleId == "f2n.1211.api.refusal-particle-registry" } >= 2,
            "Expected >= 2 particle registry refusals (complex + main-only ParticleFactoryRegistry), got: ${badApi.refusals}"
        )
        assertTrue(
            badApi.refusals.count { it.ruleId == "f2n.1211.api.refusal-player-block-break-events" } >= 2,
            "Expected >= 2 PlayerBlockBreakEvents.AFTER refusals (method-ref + getBlockState query), got: ${badApi.refusals}"
        )
        val badGradle = FabricToNeoForge1211GradlePass(sdk).apply(badProj)
        assertTrue(
            badGradle.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-unsupported-metadata" && it.reason.contains("loom:injected_interfaces") },
            "Expected loom:injected_interfaces refusal, got: ${badGradle.refusals}"
        )
    }

    @Test
    fun `disambiguates subclass mixin bare method via bytecode declared descriptors and infers Registry get generic return type`() {
        val interTiny = """
            tiny	2	0	official	intermediary
            c	ent	net/minecraft/class_1297
            	m	(Lent;F)V	a	method_attach
            	m	(Lent;Lent;)V	b	method_default_attach
            c	cam	net/minecraft/class_7689
            c	itm	net/minecraft/class_1792
            	m	()Ljava/lang/String;	n	method_item_name
            c	reg	net/minecraft/class_2378
            	m	(Ljava/lang/String;)Ljava/lang/Object;	g	method_reg_get
            c	regs	net/minecraft/class_7923
            	f	Lreg;	i	field_item_reg
        """.trimIndent() + "\n"
        val yarnTiny = """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1297	net/minecraft/entity/Entity
            	m	(Lnet/minecraft/class_1297;F)V	method_attach	getPassengerAttachmentPos
            	m	(Lnet/minecraft/class_1297;Lnet/minecraft/class_1297;)V	method_default_attach	getPassengerAttachmentPos
            c	net/minecraft/class_7689	net/minecraft/entity/passive/CamelEntity
            c	net/minecraft/class_1792	net/minecraft/item/Item
            	m	()Ljava/lang/String;	method_item_name	getName
            c	net/minecraft/class_2378	net/minecraft/registry/Registry
            	m	(Ljava/lang/String;)Ljava/lang/Object;	method_reg_get	get
            c	net/minecraft/class_7923	net/minecraft/registry/Registries
            	f	Lnet/minecraft/class_2378;	field_item_reg	ITEM
        """.trimIndent() + "\n"
        val mojangTxt = """
            net.minecraft.world.entity.Entity -> ent:
                1:2:void getPassengerAttachmentPoint(net.minecraft.world.entity.Entity,float) -> a
                3:4:void getDefaultPassengerAttachmentPoint(net.minecraft.world.entity.Entity,net.minecraft.world.entity.Entity) -> b
            net.minecraft.world.entity.animal.camel.Camel -> cam:
            net.minecraft.world.item.Item -> itm:
                1:2:java.lang.String getDescription() -> n
            net.minecraft.core.Registry -> reg:
                1:2:java.lang.Object get(java.lang.String) -> g
            net.minecraft.core.registries.BuiltInRegistries -> regs:
                net.minecraft.core.Registry ITEM -> i
        """.trimIndent() + "\n"
        val meta = FabricToNeoForge1211SdkContext.ClassMetadata(
            parents = mapOf("net.minecraft.entity.passive.CamelEntity" to setOf("net.minecraft.entity.Entity")),
            fieldTypes = mapOf(("net.minecraft.registry.Registries" to "ITEM") to "net.minecraft.registry.Registry"),
            fieldGenericFirstArg = mapOf(("net.minecraft.registry.Registries" to "ITEM") to "net.minecraft.item.Item"),
            declaredMethodDescs = mapOf(
                ("net.minecraft.entity.passive.CamelEntity" to "getPassengerAttachmentPos") to
                    setOf("(Lnet/minecraft/entity/Entity;F)V")
            ),
        )
        val tables = FabricToNeoForge1211SdkContext.parseMappingJoinFromText(interTiny, yarnTiny, mojangTxt, meta.parents, meta)
        // Superclass Entity has 2 Mojang names for getPassengerAttachmentPos -> bare lookup on Entity stays null (fail-closed)
        assertEquals(null, tables.remapMixinSelector("getPassengerAttachmentPos", setOf("net.minecraft.entity.Entity")))
        // Subclass CamelEntity declares ONLY (Entity, float)V in bytecode -> resolves uniquely to getPassengerAttachmentPoint!
        assertEquals(
            "getPassengerAttachmentPoint",
            tables.remapMixinSelector("getPassengerAttachmentPos", setOf("net.minecraft.entity.passive.CamelEntity"))
        )
        assertEquals("net.minecraft.item.Item", tables.yarnFieldGenericFirstArg["net.minecraft.registry.Registries" to "ITEM"])

        // End-to-end MappingPass test for project-declared helper method & record accessor return type inference
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m9-project-method-return")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/HelperReturn.java" to """
                    package com.example.demo;
                    import com.mojang.brigadier.context.CommandContext;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.item.Item;
                    import net.minecraft.server.command.ServerCommandSource;
                    public class HelperReturn {
                        private static Entity getTarget() { return null; }
                        public record Holder(Item item) {}
                        public boolean checkCmd(CommandContext<ServerCommandSource> ctx) {
                            return ctx.getSource().hasPermissionLevel(2);
                        }
                        public void run(Holder h) {
                            getTarget().setPosition(1.0, 2.0, 3.0);
                            h.item().getDefaultStack();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val outJava = proj.resolve("src/main/java/com/example/demo/HelperReturn.java").readText(UTF_8)
        assertTrue(outJava.contains("getTarget().setPos(1.0, 2.0, 3.0);"), outJava)
        assertTrue(outJava.contains("h.item().getDefaultInstance();"), outJava)
        assertTrue(outJava.contains("ctx.getSource().hasPermission(2);"), outJava)
    }

    @Test
    fun `migrates TradeOfferHelper ServerPlayerEvents ServerEntityWorldChangeEvents and builtin ResourceManagerHelper with strict refusals`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: TradeOfferHelper, ServerPlayerEvents (COPY_FROM/AFTER_RESPAWN unused old/JOIN/LEAVE), ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD, ResourceManagerHelper.registerBuiltinResourcePack (data-only DEFAULT_ENABLED + NORMAL + ALWAYS_ENABLED)
        val okProj = tempDir.resolve("m10-positive")
        writeFabricProject(
            okProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
                    import net.fabricmc.fabric.api.object.builder.v1.trade.TradeOfferHelper;
                    import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
                    import net.fabricmc.fabric.api.resource.ResourcePackActivationType;
                    import net.fabricmc.loader.api.FabricLoader;
                    import net.minecraft.resources.ResourceLocation;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            TradeOfferHelper.registerVillagerOffers(null, 2, factories -> factories.add(null));
                            TradeOfferHelper.registerWanderingTraderOffers(1, factories -> factories.add(null));
                            ServerPlayerEvents.COPY_FROM.register((oldP, newP, alive) -> { oldP.toString(); newP.toString(); });
                            ServerPlayerEvents.AFTER_RESPAWN.register((oldP, newP, alive) -> { newP.toString(); });
                            ServerPlayerEvents.JOIN.register(player -> player.toString());
                            ServerPlayerEvents.LEAVE.register(player -> player.toString());
                            ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((p, from, to) -> { p.toString(); from.toString(); to.toString(); });
                            FabricLoader.getInstance().getModContainer("demo").ifPresent(c ->
                                ResourceManagerHelper.registerBuiltinResourcePack(ResourceLocation.fromNamespaceAndPath("demo", "bonus_data"), c, ResourcePackActivationType.DEFAULT_ENABLED)
                            );
                            FabricLoader.getInstance().getModContainer("demo").ifPresent(c ->
                                ResourceManagerHelper.registerBuiltinResourcePack(ResourceLocation.fromNamespaceAndPath("demo", "opt_pack"), c, "Optional", ResourcePackActivationType.NORMAL)
                            );
                        }
                    }
                """.trimIndent(),
            ),
        )
        Files.createDirectories(okProj.resolve("src/main/resources/resourcepacks/bonus_data/data/minecraft"))
        Files.createDirectories(okProj.resolve("src/main/resources/resourcepacks/opt_pack/assets/demo"))

        val res = FabricToNeoForge1211ApiPass(sdk).apply(okProj)
        assertTrue(res.refusals.isEmpty(), "Unexpected M10 refusals: ${res.refusals}")
        val modJava = okProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("VillagerTradesEvent"), modJava)
        assertTrue(modJava.contains("WandererTradesEvent"), modJava)
        assertTrue(modJava.contains("PlayerEvent.Clone"), modJava)
        assertTrue(modJava.contains("!_f2nEv.isWasDeath()"), modJava)
        assertTrue(modJava.contains("PlayerEvent.PlayerRespawnEvent"), modJava)
        assertTrue(modJava.contains("_f2nEv.isEndConquered()"), modJava)
        assertTrue(modJava.contains("PlayerEvent.PlayerLoggedInEvent"), modJava)
        assertTrue(modJava.contains("PlayerEvent.PlayerLoggedOutEvent"), modJava)
        assertTrue(modJava.contains("PlayerEvent.PlayerChangedDimensionEvent"), modJava)
        assertTrue(modJava.contains("f2nRegisterBuiltinResourcePack"), modJava)
        assertTrue(modJava.contains("AddPackFindersEvent"), modJava)
        assertTrue(modJava.contains("PackSource.BUILT_IN::decorate"), modJava)
        assertFalse(modJava.contains("net.fabricmc."), modJava)

        // Negative: 2-arg VillagerOffersAdder, out-of-range level/pool, AFTER_RESPAWN using oldPlayer, AFTER_ENTITY_CHANGE_WORLD, ALLOW_DEATH, ResourceManagerHelper.get(), and DEFAULT_ENABLED with client assets/ MUST fail closed
        val badProj = tempDir.resolve("m10-refusals")
        writeFabricProject(
            badProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
                    import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
                    import net.fabricmc.fabric.api.object.builder.v1.trade.TradeOfferHelper;
                    import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
                    import net.fabricmc.fabric.api.resource.ResourcePackActivationType;
                    import net.fabricmc.loader.api.FabricLoader;
                    import net.minecraft.resources.ResourceLocation;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            TradeOfferHelper.registerVillagerOffers(null, 1, (factories, rebalanced) -> {});
                            TradeOfferHelper.registerVillagerOffers(null, 6, factories -> {});
                            TradeOfferHelper.registerWanderingTraderOffers(3, factories -> {});
                            ServerPlayerEvents.AFTER_RESPAWN.register((oldP, newP, alive) -> { oldP.toString(); });
                            ServerPlayerEvents.ALLOW_DEATH.register((p, s, a) -> true);
                            ServerEntityWorldChangeEvents.AFTER_ENTITY_CHANGE_WORLD.register((o, n, f, t) -> {});
                            ResourceManagerHelper.get(null);
                            FabricLoader.getInstance().getModContainer("demo").ifPresent(c ->
                                ResourceManagerHelper.registerBuiltinResourcePack(ResourceLocation.fromNamespaceAndPath("demo", "client_pack"), c, ResourcePackActivationType.DEFAULT_ENABLED)
                            );
                        }
                    }
                """.trimIndent(),
            ),
        )
        Files.createDirectories(badProj.resolve("src/main/resources/resourcepacks/client_pack/assets/demo"))
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badRes.refusals.count { it.ruleId == "f2n.1211.api.refusal-trade-offer-helper" } >= 3,
            "Expected >= 3 TradeOfferHelper refusals, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.count { it.ruleId == "f2n.1211.api.refusal-server-player-events" } >= 2,
            "Expected >= 2 ServerPlayerEvents refusals, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-server-entity-world-change-events" },
            "Expected ServerEntityWorldChangeEvents.AFTER_ENTITY_CHANGE_WORLD refusal, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.count { it.ruleId == "f2n.1211.api.refusal-resource-manager-helper" } >= 2,
            "Expected >= 2 ResourceManagerHelper refusals (get + DEFAULT_ENABLED client assets), got: ${badRes.refusals}"
        )
    }

    @Test
    fun `migrates ItemGroupEvents addAfter addBefore prepend and remaps Mixin superclass Override methods`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: addAfter / addBefore / prepend in ItemGroupEvents + @Override method on @Mixin extending Minecraft superclass
        val proj = tempDir.resolve("m10-itemgroup-and-mixin-override")
        writeFabricProject(
            proj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            ItemGroupEvents.modifyEntriesEvent(null).register(entries -> {
                                entries.addAfter(null, (Object) null);
                                entries.addBefore(null, (Object) null);
                                entries.prepend((Object) null);
                            });
                        }
                    }
                """.trimIndent(),
                "com/example/demo/mixin/DemoEntityMixin.java" to """
                    package com.example.demo.mixin;
                    import net.minecraft.entity.Entity;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(Entity.class)
                    public abstract class DemoEntityMixin extends Entity {
                        @Override
                        public void setPosition(double x, double y, double z) {
                            super.setPosition(x, y, z);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected api refusals: ${apiRes.refusals}")

        val modJava = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("entries.insertAfter("), modJava)
        assertTrue(modJava.contains("entries.insertBefore("), modJava)
        assertTrue(modJava.contains("entries.insertFirst("), modJava)
        assertFalse(modJava.contains("addAfter("), modJava)

        val mixinJava = proj.resolve("src/main/java/com/example/demo/mixin/DemoEntityMixin.java").readText(UTF_8)
        assertTrue(mixinJava.contains("public void setPos(double x, double y, double z)"), mixinJava)
        assertTrue(mixinJava.contains("super.setPos(x, y, z);"), mixinJava)

        // Negative: Predicate addAfter(...) MUST fail closed
        val badProj = tempDir.resolve("m10-itemgroup-predicate-refusal")
        writeFabricProject(
            badProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            ItemGroupEvents.modifyEntriesEvent(null).register(entries -> {
                                entries.addAfter(stack -> true, (Object) null);
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-item-group-events" },
            "Expected predicate addAfter refusal, got: ${badRes.refusals}"
        )
    }

    @Test
    fun `defers Registry registerForHolder via DeferredHolder and bridges NeoForge ItemStack WrapOperation hooks via target SDK bytecode`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: Registry.registerForHolder on non-intrusive BuiltInRegistries.MOB_EFFECT + intrusive direct ctor
        val okProj = tempDir.resolve("m10-register-for-holder")
        writeFabricProject(
            okProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.core.Holder;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    import net.minecraft.resources.ResourceLocation;
                    public class DemoMod implements ModInitializer {
                        public static final Holder<Object> EFF = registerEffect("demo", new Object());
                        private static Holder<Object> registerEffect(String name, Object effect) {
                            return Registry.registerForHolder(BuiltInRegistries.MOB_EFFECT, ResourceLocation.fromNamespaceAndPath("demo", name), effect);
                        }
                        @Override public void onInitialize() {}
                    }
                """.trimIndent(),
            ),
        )
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(okProj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected registerForHolder refusals: ${apiRes.refusals}")
        val modJava = okProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("f2nRegisterDeferredHolder(BuiltInRegistries.MOB_EFFECT"), modJava)
        assertTrue(modJava.contains("DeferredHolder.create("), modJava)

        // Negative: Holder.Reference return type & eager intrusive registerForHolder MUST fail closed
        val badProj = tempDir.resolve("m10-register-for-holder-refusal")
        writeFabricProject(
            badProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.core.Holder;
                    import net.minecraft.core.Registry;
                    import net.minecraft.core.registries.BuiltInRegistries;
                    public class DemoMod implements ModInitializer {
                        private static Holder.Reference<Object> badRef(Object effect) {
                            return Registry.registerForHolder(BuiltInRegistries.MOB_EFFECT, null, effect);
                        }
                        private static Holder<Object> badIntrusive(Object blk) {
                            return Registry.registerForHolder(BuiltInRegistries.BLOCK, null, blk);
                        }
                        @Override public void onInitialize() {}
                    }
                """.trimIndent(),
            ),
        )
        val badApi = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badApi.refusals.count { it.ruleId == "f2n.1211.api.refusal-eager-registry-use" } >= 2,
            "Expected >= 2 registerForHolder refusals (Holder.Reference + eager intrusive), got: ${badApi.refusals}"
        )

        // Bytecode-proven Item -> ItemStack @WrapOperation hook bridge using synthetic BundleItem target classfile
        val mixinProj = tempDir.resolve("m10-itemstack-hook-bridge")
        writeFabricProject(
            mixinProj,
            mappingsLine = "mappings loom.officialMojangMappings()",
            javaFiles = mapOf(
                "com/example/demo/mixin/BundleMixin.java" to """
                    package com.example.demo.mixin;
                    import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
                    import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
                    import net.minecraft.world.item.BundleItem;
                    import net.minecraft.world.item.Item;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    @Mixin(BundleItem.class)
                    public class BundleMixin {
                        @WrapOperation(method = "overrideStackedOnOther", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/Item;canFitInsideContainerItems()Z"))
                        private boolean wrapCanFit(Item instance, Operation<Boolean> original) {
                            return original.call(instance);
                        }
                        @WrapOperation(method = "overrideStackedOnOther", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/Item;canFitInsideContainerItems()Z"))
                        private boolean wrapCanFitUsingItem(Item instance, Operation<Boolean> original) {
                            instance.toString();
                            return original.call(instance);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(mixinProj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected hook bridge refusals: ${mapRes.refusals}")
        val outMixin = mixinProj.resolve("src/main/java/com/example/demo/mixin/BundleMixin.java").readText(UTF_8)
        assertTrue(outMixin.contains("Lnet/minecraft/world/item/ItemStack;canFitInsideContainerItems()Z"), outMixin)
        assertTrue(outMixin.contains("private boolean wrapCanFit(ItemStack instance, Operation<Boolean> original)"), outMixin)
        assertTrue(outMixin.contains("private boolean wrapCanFitUsingItem(ItemStack _f2nStack, Operation<Boolean> original)"), outMixin)
        assertTrue(outMixin.contains("net.minecraft.world.item.Item instance = _f2nStack.getItem();"), outMixin)
        assertTrue(outMixin.contains("return original.call(_f2nStack);"), outMixin)
    }

    @Test
    fun `bridges Fabric-widened SimpleContainer items field read to NeoForge getItems without touching unrelated classes`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)
        val proj = tempDir.resolve("m11-simplecontainer-items")
        writeFabricProject(
            proj,
            mappingsLine = "mappings loom.officialMojangMappings()",
            javaFiles = mapOf(
                "com/example/demo/DemoSavedData.java" to """
                    package com.example.demo;
                    import net.minecraft.world.SimpleContainer;
                    public class DemoSavedData {
                        public SimpleContainer globalContainer = new SimpleContainer(54);
                        public static class OtherBox { public Object items; }
                        public Object loadBoth(OtherBox other) {
                            var data = new DemoSavedData();
                            Object a = data.globalContainer.items;
                            Object b = globalContainer.items;
                            Object c = other.items;
                            return a != null ? b : c;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val res = FabricToNeoForge1211MappingPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val outJava = proj.resolve("src/main/java/com/example/demo/DemoSavedData.java").readText(UTF_8)
        assertTrue(outJava.contains("data.globalContainer.getItems()"), outJava)
        assertTrue(outJava.contains("globalContainer.getItems()"), outJava)
        assertTrue(outJava.contains("other.items;"), outJava)
        assertFalse(outJava.contains("other.getItems()"), outJava)

        // Also verify ClientCommandRegistrationCallback sendFeedback/sendError rewrites without explicit FabricClientCommandSource import
        val cmdProj = tempDir.resolve("m11-implicit-client-cmd-feedback")
        writeFabricProject(
            cmdProj,
            javaFiles = mapOf(
                "com/example/demo/DemoClientCmd.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
                    import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
                    public class DemoClientCmd implements ClientModInitializer {
                        @Override
                        public void onInitializeClient() {
                            ClientCommandRegistrationCallback.EVENT.register((d, r) -> {
                                d.register(ClientCommandManager.literal("demo").executes(ctx -> {
                                    ctx.getSource().sendFeedback(null);
                                    ctx.getSource().sendError(null);
                                    return 1;
                                }));
                            });
                        }
                    }
                """.trimIndent(),
            ),
        )
        val cmdRes = FabricToNeoForge1211ApiPass(sdk).apply(cmdProj)
        assertTrue(cmdRes.refusals.isEmpty(), "Unexpected client cmd refusals: ${cmdRes.refusals}")
        val cmdJava = cmdProj.resolve("src/main/java/com/example/demo/DemoClientCmd.java").readText(UTF_8)
        assertTrue(cmdJava.contains("ctx.getSource().sendSystemMessage(null)"), cmdJava)
        assertTrue(cmdJava.contains("ctx.getSource().sendFailure(null)"), cmdJava)
    }

    private val blockStub = "net/minecraft/world/level/block/Block.java" to """
        package net.minecraft.world.level.block;
        import net.minecraft.world.level.block.state.BlockState;
        public class Block {
            public BlockState defaultBlockState() { return new BlockState(this); }
        }
    """.trimIndent()

    // Execute the actual rewritten source. Each probe gets independent listeners and static state.
    private fun runProbe(root: Path, className: String, stubs: Map<String, String>) {
        val src = root.resolve("src/main/java")
        for ((name, code) in stubs) {
            val file = src.resolve(name.replace('.', '/') + ".java")
            Files.createDirectories(file.parent)
            file.writeText("package ${name.substringBeforeLast('.')};\n$code")
        }
        val files = Files.walk(src).use { paths -> paths.filter { it.toString().endsWith(".java") }.toList() }
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "-proc:none", "-d", root.toString(), *files.map { it.toString() }.toTypedArray()))
        java.net.URLClassLoader(arrayOf(root.toUri().toURL()), null).use { loader ->
            assertEquals(true, loader.loadClass(className).getMethod("check").invoke(null))
        }
    }

    private val eventBusStubs = mapOf(
        "net.neoforged.fml.common.Mod" to "public @interface Mod { String value(); }",
        "net.neoforged.neoforge.common.NeoForge" to """
            public class NeoForge {
                public static final net.neoforged.bus.api.IEventBus EVENT_BUS = new net.neoforged.bus.api.IEventBus();
            }
        """,
        "net.neoforged.bus.api.IEventBus" to """
            public class IEventBus {
                private java.util.function.Consumer<Object> listener;
                public <T> void addListener(java.util.function.Consumer<T> callback) {
                    if (listener != null) throw new AssertionError("duplicate registration");
                    listener = event -> callback.accept((T) event);
                }
                public void post(Object event) { listener.accept(event); }
            }
        """,
    )

    @Test
    fun blockArgumentsAreCapturedInSourceOrder() {
        val root = tempDir.resolve("block-arguments")
        writeFabricProject(root, javaFiles = mapOf(blockStub,
            "com/example/demo/DemoMod.java" to """
                package com.example.demo;
                import net.fabricmc.api.ModInitializer;
                import net.fabricmc.fabric.api.registry.StrippableBlockRegistry;
                import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
                import net.minecraft.world.level.block.*;
                import net.neoforged.neoforge.event.level.BlockEvent.BlockToolModificationEvent;
                public class DemoMod implements ModInitializer {
                    static Block log = new Block(), stripped = new Block(), fuel = new Block();
                    static String trace = "";
                    Block nextLog() { trace += "L"; return log; }
                    Block nextStripped() { trace += "S"; return stripped; }
                    Block nextBlock() { trace += "F"; return fuel; }
                    int burn() { trace += "B"; return 5; }
                    int spread() { trace += "P"; return 20; }
                    public void onInitialize() {
                        int _f2nIn = 0;
                        StrippableBlockRegistry.register(nextLog(), nextStripped());
                        FlammableBlockRegistry.getDefaultInstance().add(nextBlock(), burn(), spread());
                    }
                    public static boolean check() {
                        var bus = new net.neoforged.bus.api.IEventBus();
                        new DemoMod(bus);
                        if (!trace.equals("LSFBP") || Blocks.FIRE.block != null) return false;
                        Block before = log, after = stripped, flammable = fuel;
                        log = stripped = fuel = new Block();
                        var miss = new BlockToolModificationEvent(log);
                        var hit = new BlockToolModificationEvent(before);
                        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(miss);
                        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(hit);
                        bus.post(new net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent());
                        return trace.equals("LSFBP") && miss.result == null && hit.result.is(after)
                            && Blocks.FIRE.block == flammable && Blocks.FIRE.burn == 5 && Blocks.FIRE.spread == 20;
                    }
                }
            """.trimIndent(),
        ))
        val result = FabricToNeoForge1211ApiPass(FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir))).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        runProbe(root, "com.example.demo.DemoMod", eventBusStubs + mapOf(
            "net.neoforged.neoforge.common.ItemAbilities" to "public class ItemAbilities { public static final Object AXE_STRIP = new Object(); }",
            "net.minecraft.world.level.block.RotatedPillarBlock" to "public class RotatedPillarBlock { public static final Object AXIS = new Object(); }",
            "net.minecraft.world.level.block.Blocks" to "public class Blocks { public static final FireBlock FIRE = new FireBlock(); }",
            "net.minecraft.world.level.block.FireBlock" to """
                public class FireBlock extends Block {
                    public Block block;
                    public int burn, spread;
                    public void setFlammable(Block b, int x, int y) {
                        if (block != null) throw new AssertionError();
                        block = b; burn = x; spread = y;
                    }
                }
            """,
            "net.minecraft.world.level.block.state.BlockState" to """
                import net.minecraft.world.level.block.Block;
                public class BlockState {
                    final Block block;
                    public BlockState(Block b) { block = b; }
                    public boolean is(Block b) { return block == b; }
                    public boolean hasProperty(Object key) { return false; }
                    public Object getValue(Object key) { throw new AssertionError(); }
                    public BlockState setValue(Object key, Object value) { throw new AssertionError(); }
                }
            """,
            "net.neoforged.neoforge.event.level.BlockEvent" to """
                import net.minecraft.world.level.block.state.BlockState;
                public class BlockEvent {
                    public static class BlockToolModificationEvent {
                        public BlockState state, result;
                        public BlockToolModificationEvent(net.minecraft.world.level.block.Block b) { state = b.defaultBlockState(); }
                        public Object getItemAbility() { return net.neoforged.neoforge.common.ItemAbilities.AXE_STRIP; }
                        public BlockState getState() { return state; }
                        public void setFinalState(BlockState value) { result = value; }
                    }
                }
            """,
            "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent" to "public class FMLCommonSetupEvent { public void enqueueWork(Runnable work) { work.run(); } }",
        ))
    }

    @Test
    fun sleepReferenceBindsReceiverAndOverloadAtRegistration() {
        val root = tempDir.resolve("sleep-receiver")
        writeFabricProject(root, javaFiles = mapOf("example/Sleep.java" to """
            package example;
            import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.entity.player.Player.BedSleepingProblem;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerPlayer;
            public class Sleep {
                static int factories, calls;
                static Sleep first = new Sleep();
                static Sleep currentHandler() { return ++factories == 1 ? first : new Sleep(); }
                BedSleepingProblem check(Player player, BlockPos pos) {
                    if (this != first) throw new AssertionError();
                    calls++;
                    return BedSleepingProblem.DENIED;
                }
                BedSleepingProblem check(ServerPlayer player, BlockPos pos) { throw new AssertionError(); }
                public static boolean check() {
                    Sleep missing = null;
                    try {
                        EntitySleepEvents.ALLOW_SLEEPING.register(missing::check);
                        return false;
                    } catch (NullPointerException expected) {}
                    EntitySleepEvents.ALLOW_SLEEPING.register(currentHandler()::check);
                    if (factories != 1 || calls != 0) return false;
                    for (int i = 0; i < 2; i++) {
                        var event = new net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent();
                        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(event);
                        if (event.getProblem() != BedSleepingProblem.DENIED) return false;
                    }
                    return calls == 2 && factories == 1;
                }
            }
        """.trimIndent()))
        val result = FabricToNeoForge1211ApiPass(FabricToNeoForge1211SdkContext()).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        runProbe(root, "example.Sleep", eventBusStubs + mapOf(
            "net.minecraft.world.entity.player.Player" to "public class Player { public enum BedSleepingProblem { DENIED } }",
            "net.minecraft.core.BlockPos" to "public class BlockPos {}",
            "net.minecraft.server.level.ServerPlayer" to "public class ServerPlayer extends net.minecraft.world.entity.player.Player {}",
            "net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent" to """
                import net.minecraft.world.entity.player.Player.BedSleepingProblem;
                import net.minecraft.server.level.ServerPlayer;
                public class CanPlayerSleepEvent {
                    private BedSleepingProblem problem;
                    public BedSleepingProblem getProblem() { return problem; }
                    public void setProblem(BedSleepingProblem value) { problem = value; }
                    public ServerPlayer getEntity() { return new ServerPlayer(); }
                    public net.minecraft.core.BlockPos getPos() { return new net.minecraft.core.BlockPos(); }
                }
            """,
        ))
    }

    @Test
    fun lambdaAndLoopBindingsHideContainerField() {
        val root = tempDir.resolve("hidden-container")
        writeFabricProject(root, mappingsLine = "mappings loom.officialMojangMappings()", javaFiles = mapOf(
            "example/Boxes.java" to """
                package example;
                import net.minecraft.world.SimpleContainer;
                public class Boxes {
                    static SimpleContainer box = new SimpleContainer();
                    static class OtherBox {
                        int items = 3;
                        int getItems() { return 50; }
                    }
                    static int total;
                    static void use(int n) { total += n; }
                    public static boolean check() {
                        var others = java.util.List.of(new OtherBox());
                        others.forEach(box -> use(box.items));
                        for (OtherBox box : others) use(box.items);
                        for (var box : others) use(box.items);
                        java.util.List.of(box).forEach((SimpleContainer box) -> use(box.items));
                        use(box.items);
                        return total == 23;
                    }
                }
            """.trimIndent(),
        ))
        val result = FabricToNeoForge1211MappingPass(FabricToNeoForge1211SdkContext()).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(2, result.changes.count { it.ruleId == "f2n.1211.mapping.neoforge-private-field-getter" })
        runProbe(root, "example.Boxes", mapOf(
            "net.minecraft.world.SimpleContainer" to "public class SimpleContainer { private int items = 7; public int getItems() { return items; } }",
        ))
    }

    @Test
    fun loaderAliasExcludesNestedParameterReadsAndNullChecks() {
        val root = tempDir.resolve("hidden-loader")
        writeFabricProject(root, javaFiles = mapOf("example/Paths.java" to """
            package example;
            import net.fabricmc.loader.api.FabricLoader;
            public class Paths {
                static class Other { String getGameDir() { return "inner"; } }
                public static boolean check() {
                    var loader = FabricLoader.getInstance();
                    String outer = loader.getGameDir().toString();
                    class Local {
                        String read(Other loader) {
                            if (loader == null) return "missing";
                            return loader.getGameDir();
                        }
                        String captured() { return loader.getGameDir().toString(); }
                    }
                    var local = new Local();
                    return "outer".equals(outer) && "outer".equals(local.captured())
                        && "inner".equals(local.read(new Other())) && "missing".equals(local.read(null));
                }
            }
        """.trimIndent()))
        val result = FabricToNeoForge1211ApiPass(FabricToNeoForge1211SdkContext()).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(2, result.changes.count { it.ruleId == "f2n.1211.api.fabric-loader-game-dir" })
        runProbe(root, "example.Paths", mapOf(
            "net.neoforged.fml.loading.FMLPaths" to "public enum FMLPaths { GAMEDIR; public String get() { return \"outer\"; } }",
        ))
    }

    @Test
    fun flammabilityRejectsTagFactoriesInferredTagsAndUnknownValues() {
        val sdk = FabricToNeoForge1211SdkContext(createSyntheticSdkLock(tempDir))
        for ((index, arg) in listOf("customTag()", "inferred", "missing()", "null", "choose(1)").withIndex()) {
            val root = tempDir.resolve("tag-$index")
            val code = """
                package com.example.demo;
                import net.fabricmc.api.ModInitializer;
                import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.level.block.Block;
                public class DemoMod implements ModInitializer {
                    TagKey<Block> customTag() { return new TagKey<>(); }
                    Block choose(String s) { return new Block(); }
                    TagKey<Block> choose(int n) { return customTag(); }
                    public void onInitialize() {
                        var inferred = customTag();
                        FlammableBlockRegistry.getDefaultInstance().add($arg, 5, 20);
                    }
                }
            """.trimIndent()
            val file = "com/example/demo/DemoMod.java"
            writeFabricProject(root, javaFiles = mapOf(blockStub, file to code,
                "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}"))
            val result = FabricToNeoForge1211ApiPass(sdk).apply(root)
            assertTrue(result.refusals.any { it.ruleId == "f2n.1211.api.refusal-flammable-block-registry" }, arg)
            assertEquals(code, root.resolve("src/main/java/$file").readText(), arg)
        }
    }

    @Test
    fun unsupportedRegistrationContextsRefuseAtomically() {
        val root = tempDir.resolve("registration-expressions")
        val code = """
            package example;
            import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
            import net.fabricmc.fabric.api.registry.StrippableBlockRegistry;
            class Example {
                void register() {
                    for (;; StrippableBlockRegistry.register(nextLog(), nextStripped())) break;
                    for (;; EntitySleepEvents.ALLOW_SLEEPING.register(currentHandler()::check)) break;
                }
            }
        """.trimIndent()
        writeFabricProject(root, javaFiles = mapOf("example/Example.java" to code))
        val result = FabricToNeoForge1211ApiPass(FabricToNeoForge1211SdkContext()).apply(root)
        for (id in listOf("strippable-block-registry", "entity-sleep-events")) {
            assertTrue(result.refusals.any { it.ruleId == "f2n.1211.api.refusal-$id" }, result.refusals.toString())
        }
        assertEquals(code, root.resolve("src/main/java/example/Example.java").readText())
    }

    @Test
    fun `migrates ServerMessageEvents EntitySleepEvents StrippableBlockRegistry FlammableBlockRegistry and strictly refuses CompostingChanceRegistry and non-lossless forms`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: ALLOW_CHAT_MESSAGE/CHAT_MESSAGE (safe decoratedContent/signedContent, unused params), ALLOW_SLEEPING, StrippableBlockRegistry, FlammableBlockRegistry
        val okProj = tempDir.resolve("m12-positive")
        writeFabricProject(
            okProj,
            javaFiles = mapOf(
                blockStub,
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
                    import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
                    import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
                    import net.fabricmc.fabric.api.registry.StrippableBlockRegistry;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((msg, sender, params) -> !msg.signedContent().isEmpty() && sender != null);
                            ServerMessageEvents.CHAT_MESSAGE.register((msg, sender, params) -> { msg.decoratedContent().toString(); sender.toString(); });
                            EntitySleepEvents.ALLOW_SLEEPING.register((player, pos) -> null);
                            var log = new net.minecraft.world.level.block.Block();
                            StrippableBlockRegistry.register(log, new net.minecraft.world.level.block.Block());
                            FlammableBlockRegistry.getDefaultInstance().add(log, 5, 20);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val okRes = FabricToNeoForge1211ApiPass(sdk).apply(okProj)
        assertTrue(okRes.refusals.isEmpty(), "Unexpected M12 refusals: ${okRes.refusals}")
        val modJava = okProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(modJava.contains("ServerChatEvent"), modJava)
        assertTrue(modJava.contains("_f2nEv.getRawText()"), modJava)
        assertTrue(modJava.contains("_f2nEv.getMessage()"), modJava)
        assertTrue(modJava.contains("EventPriority.LOWEST, false, ServerChatEvent.class"), modJava)
        assertTrue(modJava.contains("CanPlayerSleepEvent"), modJava)
        assertTrue(modJava.contains("BlockEvent.BlockToolModificationEvent"), modJava)
        assertTrue(modJava.contains("ItemAbilities.AXE_STRIP"), modJava)
        assertTrue(modJava.contains("f2nRegisterFlammable"), modJava)
        assertTrue(modJava.contains("FMLCommonSetupEvent"), modJava)
        assertTrue(modJava.contains("setFlammable("), modJava)
        assertFalse(modJava.contains("net.fabricmc."), modJava)

        // Negative: CompostingChanceRegistry, ServerMessageEvents using params/signature/GAME_MESSAGE, EntitySleepEvents.STOP_SLEEPING, TagKey/negative FlammableBlockRegistry MUST fail closed
        val badProj = tempDir.resolve("m12-refusals")
        writeFabricProject(
            badProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
                    import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
                    import net.fabricmc.fabric.api.registry.CompostingChanceRegistry;
                    import net.fabricmc.fabric.api.registry.FlammableBlockRegistry;
                    import net.minecraft.tags.BlockTags;
                    public class DemoMod implements ModInitializer {
                        @Override
                        public void onInitialize() {
                            ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((msg, sender, params) -> params != null);
                            ServerMessageEvents.CHAT_MESSAGE.register((msg, sender, params) -> { msg.signature(); });
                            ServerMessageEvents.GAME_MESSAGE.register((server, msg, overlay) -> {});
                            EntitySleepEvents.STOP_SLEEPING.register((entity, pos) -> {});
                            FlammableBlockRegistry.getDefaultInstance().add(BlockTags.LOGS, 5, 5);
                            FlammableBlockRegistry.getDefaultInstance().add(null, -1, 5);
                            CompostingChanceRegistry.INSTANCE.add(null, 0.5f);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val badRes = FabricToNeoForge1211ApiPass(sdk).apply(badProj)
        assertTrue(
            badRes.refusals.count { it.ruleId == "f2n.1211.api.refusal-server-message-events" } >= 3,
            "Expected >= 3 ServerMessageEvents refusals, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-entity-sleep-events" },
            "Expected EntitySleepEvents.STOP_SLEEPING refusal, got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.count { it.ruleId == "f2n.1211.api.refusal-flammable-block-registry" } >= 2,
            "Expected >= 2 FlammableBlockRegistry refusals (TagKey + negative burn), got: ${badRes.refusals}"
        )
        assertTrue(
            badRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-composting-chance-registry" },
            "Expected CompostingChanceRegistry refusal, got: ${badRes.refusals}"
        )
    }

    @Test
    fun `unwraps parenthesized callback lambdas and infers untyped lambda param types from SAM casts without guessing unknown interfaces`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: parenthesized lambdas in HudRenderCallback, CommandRegistrationCallback, ServerMessageEvents + SAM cast (JsonSerializer<T>) inference
        val okProj = tempDir.resolve("m12-enclosed-and-sam")
        writeFabricProject(
            okProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import com.google.gson.*;
                    import net.fabricmc.api.ClientModInitializer;
                    import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
                    import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
                    import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
                    import net.minecraft.item.Item;
                    public class DemoMod implements ClientModInitializer {
                        public Object serializer = (JsonSerializer<Item>) (item, typeOfSrc, ctx) -> item.getDefaultStack();
                        public Object boxSerializer = (JsonSerializer<ItemBox>) (box, typeOfSrc, ctx) -> box.getItem().getDefaultStack();
                        public Object unknownSerializer = (UnknownBoxIface<Item>) (item, typeOfSrc, ctx) -> item.getDefaultStack();
                        @Override
                        public void onInitializeClient() {
                            HudRenderCallback.EVENT.register(((drawContext, tickCounter) -> { drawContext.toString(); }));
                            CommandRegistrationCallback.EVENT.register(((dispatcher, registryAccess, env) -> { dispatcher.toString(); }));
                            ServerMessageEvents.CHAT_MESSAGE.register(((msg, sender, params) -> { msg.decoratedContent().toString(); }));
                        }
                    }
                """.trimIndent(),
                "com/example/demo/ItemBox.java" to """
                    package com.example.demo;
                    import net.minecraft.item.Item;
                    public class ItemBox {
                        public Item getItem() { return null; }
                    }
                """.trimIndent(),
            ),
        )
        val mapRes = FabricToNeoForge1211MappingPass(sdk).apply(okProj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected mapping refusals: ${mapRes.refusals}")
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(okProj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val outJava = okProj.resolve("src/main/java/com/example/demo/DemoMod.java").readText(UTF_8)
        assertTrue(outJava.contains("item.getDefaultInstance()"), "Expected JsonSerializer<Item> param to remap getDefaultStack -> getDefaultInstance:\n$outJava")
        assertTrue(outJava.contains("box.getItem().getDefaultInstance()"), "Expected JsonSerializer<ItemBox> + project return type to remap getDefaultStack -> getDefaultInstance:\n$outJava")
        assertTrue(outJava.contains("(UnknownBoxIface<Item>) (item, typeOfSrc, ctx) -> item.getDefaultStack()"), "Unknown SAM interface must NOT blindly remap:\n$outJava")
        assertFalse(outJava.contains("final var _f2nCb"), "Parenthesized HudRenderCallback lambda must unwrap instead of falling into var _f2nCb:\n$outJava")
        assertFalse(outJava.contains("addListener(RegisterCommandsEvent.class, (("), "Parenthesized CommandRegistrationCallback lambda must unwrap:\n$outJava")
        assertTrue(outJava.contains("RenderGuiEvent.Post"), outJava)
        assertTrue(outJava.contains("RegisterCommandsEvent _f2nEv"), outJava)
        assertTrue(outJava.contains("ServerChatEvent"), outJava)
        assertFalse(outJava.contains("net.fabricmc."), outJava)
    }

    @Test
    fun `expands fabric mod json templates shifts top-level client mixins to client array and refuses direct ComposterBlock COMPOSTABLES mutations`() {
        val sdkPair = createSyntheticSdkLock(tempDir)
        val sdk = FabricToNeoForge1211SdkContext(sdkPair)

        // Positive: top-level environment="client" shifts mixins -> client, and ${...} placeholders in contact/entrypoints/mixins expand from gradle.properties
        val okProj = tempDir.resolve("m12-template-and-client-env")
        writeFabricProject(
            okProj,
            extraProps = """
                mod_homepage=https://example.org/demo
                mod_issues=https://example.org/demo/issues
                main_ep=com.example.demo.DemoClient
                mixin_cfg=demo.mixins.json
            """.trimIndent(),
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "demo",
                  "version": "1.0.0",
                  "name": "Demo",
                  "license": "MIT",
                  "environment": "client",
                  "contact": {
                    "homepage": "${'$'}{mod_homepage}",
                    "issues": "${'$'}{mod_issues}"
                  },
                  "entrypoints": {
                    "client": ["${'$'}{main_ep}"]
                  },
                  "mixins": ["${'$'}{mixin_cfg}"]
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/DemoClient.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ClientModInitializer;
                    public class DemoClient implements ClientModInitializer {
                        @Override public void onInitializeClient() {}
                    }
                """.trimIndent()
            ),
        )
        okProj.resolve("src/main/resources/demo.mixins.json").writeText(
            """{"required":true,"package":"com.example.demo.mixin","compatibilityLevel":"JAVA_21","mixins":["ClientOnlyMixin"],"client":[]}""",
            UTF_8
        )
        val apiRes = FabricToNeoForge1211ApiPass(sdk).apply(okProj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val gradleRes = FabricToNeoForge1211GradlePass(sdk).apply(okProj)
        assertTrue(gradleRes.refusals.isEmpty(), "Unexpected Gradle refusals: ${gradleRes.refusals}")

        val toml = okProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText(UTF_8)
        assertTrue(toml.contains("issueTrackerURL=\"https://example.org/demo/issues\""), toml)
        assertTrue(toml.contains("displayURL=\"https://example.org/demo\""), toml)
        assertTrue(toml.contains("config=\"demo.mixins.json\""), toml)

        val mixinJson = okProj.resolve("src/main/resources/demo.mixins.json").readText(UTF_8)
        assertTrue(mixinJson.contains("\"client\""), mixinJson)
        assertTrue(mixinJson.contains("ClientOnlyMixin"), mixinJson)
        assertFalse(mixinJson.contains("\"mixins\""), "Top-level environment=client should move common mixins -> client:\n$mixinJson")

        val clientJava = okProj.resolve("src/main/java/com/example/demo/DemoClient.java").readText(UTF_8)
        assertTrue(clientJava.contains("@Mod("), "Resolved \${main_ep} should receive @Mod:\n$clientJava")

        // Positive 2: server-only mod omits unreachable client-only mixin config from neoforge.mods.toml
        val srvProj = tempDir.resolve("m12-server-only-omits-client-mixin")
        writeFabricProject(
            srvProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "srvdemo",
                  "version": "1.0.0",
                  "license": "MIT",
                  "environment": "server",
                  "entrypoints": { "main": ["com.example.demo.SrvMod"] },
                  "mixins": [
                    "srvdemo.mixins.json",
                    { "config": "srvdemo.client.mixins.json", "environment": "client" }
                  ]
                }
            """.trimIndent(),
            javaFiles = mapOf(
                "com/example/demo/SrvMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    public class SrvMod implements ModInitializer {
                        @Override public void onInitialize() {}
                    }
                """.trimIndent()
            ),
        )
        srvProj.resolve("src/main/resources/srvdemo.mixins.json").writeText(
            """{"required":true,"package":"com.example.demo.mixin","compatibilityLevel":"JAVA_21","mixins":["SrvMixin"]}""",
            UTF_8
        )
        val srvGradRes = FabricToNeoForge1211GradlePass(sdk).apply(srvProj)
        assertTrue(srvGradRes.refusals.isEmpty(), "Unexpected server-only gradle refusals: ${srvGradRes.refusals}")
        val srvToml = srvProj.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText(UTF_8)
        assertTrue(srvToml.contains("config=\"srvdemo.mixins.json\""), srvToml)
        assertFalse(srvToml.contains("srvdemo.client.mixins.json"), "Server-only mod must omit unreachable client mixin config:\n$srvToml")

        // Negative 1: direct ComposterBlock.COMPOSTABLES.put(...) MUST fail closed
        val composterProj = tempDir.resolve("m12-composter-map-refusal")
        writeFabricProject(
            composterProj,
            javaFiles = mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.fabricmc.api.ModInitializer;
                    import net.minecraft.world.level.block.ComposterBlock;
                    public class DemoMod implements ModInitializer {
                        @Override public void onInitialize() {
                            ComposterBlock.COMPOSTABLES.put(null, 0.5f);
                        }
                    }
                """.trimIndent()
            ),
        )
        val composterRes = FabricToNeoForge1211ApiPass(sdk).apply(composterProj)
        assertTrue(
            composterRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-composting-chance-registry" },
            "Expected direct ComposterBlock.COMPOSTABLES.put refusal, got: ${composterRes.refusals}"
        )

        // Negative 2: unresolved ${missing_ep} in entrypoints MUST fail closed in GradlePass
        val badPlaceholderProj = tempDir.resolve("m12-unresolved-ep-refusal")
        writeFabricProject(
            badPlaceholderProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "demo",
                  "version": "1.0.0",
                  "license": "MIT",
                  "entrypoints": { "main": ["${'$'}{missing_ep}"] }
                }
            """.trimIndent(),
            javaFiles = mapOf("com/example/demo/Dummy.java" to "package com.example.demo; public class Dummy {}"),
        )
        val badGradRes = FabricToNeoForge1211GradlePass(sdk).apply(badPlaceholderProj)
        assertTrue(
            badGradRes.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-missing-metadata" },
            "Expected unresolved entrypoint placeholder refusal, got: ${badGradRes.refusals}"
        )

        // Negative 3: mixinextras.minVersion > 0.5.3 MUST fail closed (NeoForge 21.1.230 bundles 0.5.3)
        val meBadProj = tempDir.resolve("m12-mixinextras-too-new")
        writeFabricProject(
            meBadProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "mebad",
                  "version": "1.0.0",
                  "license": "MIT",
                  "mixins": ["mebad.mixins.json"]
                }
            """.trimIndent(),
            javaFiles = mapOf("com/example/demo/Dummy.java" to "package com.example.demo; public class Dummy {}"),
        )
        meBadProj.resolve("src/main/resources/mebad.mixins.json").writeText(
            """{"required":true,"package":"com.example.demo.mixin","compatibilityLevel":"JAVA_21","mixins":[],"mixinextras":{"minVersion":"0.5.5"}}""",
            UTF_8
        )
        val meBadRes = FabricToNeoForge1211GradlePass(sdk).apply(meBadProj)
        assertTrue(
            meBadRes.refusals.any { it.ruleId == "f2n.1211.gradle.refusal-unsupported-metadata" && it.reason.contains("MISSING_TARGET_SDK") },
            "Expected MixinExtras >= 0.5.5 refusal, got: ${meBadRes.refusals}"
        )

        // Positive 3: mixinextras.minVersion == 0.5.3 is supported by NeoForge 21.1.230
        val meOkProj = tempDir.resolve("m12-mixinextras-supported")
        writeFabricProject(
            meOkProj,
            fabricModJson = """
                {
                  "schemaVersion": 1,
                  "id": "meok",
                  "version": "1.0.0",
                  "license": "MIT",
                  "mixins": ["meok.mixins.json"]
                }
            """.trimIndent(),
            javaFiles = mapOf("com/example/demo/Dummy.java" to "package com.example.demo; public class Dummy {}"),
        )
        meOkProj.resolve("src/main/resources/meok.mixins.json").writeText(
            """{"required":true,"package":"com.example.demo.mixin","compatibilityLevel":"JAVA_21","mixins":[],"mixinextras":{"minVersion":"0.5.3"}}""",
            UTF_8
        )
        val meOkRes = FabricToNeoForge1211GradlePass(sdk).apply(meOkProj)
        assertTrue(meOkRes.refusals.isEmpty(), "Expected MixinExtras 0.5.3 to pass, got: ${meOkRes.refusals}")

        // Positive 4: @Overwrite Mixin method declaration remaps Yarn -> Mojang (and updates internal self-calls)
        val owProj = tempDir.resolve("m12-mixin-overwrite")
        writeFabricProject(
            owProj,
            javaFiles = mapOf(
                "com/example/demo/ItemOverwriteMixin.java" to """
                    package com.example.demo;
                    import net.minecraft.item.Item;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Overwrite;
                    @Mixin(Item.class)
                    public class ItemOverwriteMixin {
                        @Overwrite
                        public Item getDefaultStack() {
                            return null;
                        }
                    }
                """.trimIndent(),
            ),
        )
        val owRes = FabricToNeoForge1211MappingPass(sdk).apply(owProj)
        assertTrue(owRes.refusals.isEmpty(), "Unexpected @Overwrite mapping refusals: ${owRes.refusals}")
        val owJava = owProj.resolve("src/main/java/com/example/demo/ItemOverwriteMixin.java").readText(UTF_8)
        assertTrue(owJava.contains("public Item getDefaultInstance()"), "Expected @Overwrite getDefaultStack -> getDefaultInstance:\n$owJava")

        // Positive 5: Bare @Inject target whose Yarn name collapses onto an overloaded Mojang method appends exact Mojang JVM descriptor
        val hovProj = tempDir.resolve("m12-mixin-overload-collapse")
        writeFabricProject(
            hovProj,
            javaFiles = mapOf(
                "com/example/demo/HoverMixin.java" to """
                    package com.example.demo;
                    import net.minecraft.client.gui.HoverDemo;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    @Mixin(HoverDemo.class)
                    public class HoverMixin {
                        @Inject(method = "pointInBox", at = @At("HEAD"))
                        private void onBox() {}
                        @Inject(method = "pointOverItem", at = @At("HEAD"))
                        private void onItem() {}
                    }
                """.trimIndent(),
            ),
        )
        val hovRes = FabricToNeoForge1211MappingPass(sdk).apply(hovProj)
        assertTrue(hovRes.refusals.isEmpty(), "Unexpected overload-collapse refusals: ${hovRes.refusals}")
        val hovJava = hovProj.resolve("src/main/java/com/example/demo/HoverMixin.java").readText(UTF_8)
        assertTrue(hovJava.contains("method = \"isHovering(II)Z\""), "Expected pointInBox -> isHovering(II)Z:\n$hovJava")
        assertTrue(hovJava.contains("method = \"isHovering(Lnet/minecraft/world/item/Item;)Z\""), "Expected pointOverItem -> isHovering(Lnet/minecraft/world/item/Item;)Z:\n$hovJava")

        // Positive 6 + Negative 4: Local FabricLoader variable rewrites cleanly when all uses are supported, and fails closed when escaped/unsupported
        val flOkProj = tempDir.resolve("m12-local-fabric-loader-ok")
        writeFabricProject(
            flOkProj,
            javaFiles = mapOf(
                "com/example/demo/ConfigHelper.java" to """
                    package com.example.demo;
                    import java.nio.file.Path;
                    import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
                    import net.fabricmc.loader.api.FabricLoader;
                    public class ConfigHelper {
                        public static Path resolve() {
                            FabricLoader loader = FabricLoader.getInstance();
                            if (loader != null && loader.getConfigDir() != null) {
                                return loader.getConfigDir().resolve("demo.json");
                            }
                            return Path.of("demo.json");
                        }
                        public static void reply(Object rawSrc, Object msg) {
                            ((FabricClientCommandSource) rawSrc).sendFeedback(msg);
                        }
                    }
                """.trimIndent(),
            ),
        )
        val flOkRes = FabricToNeoForge1211ApiPass(sdk).apply(flOkProj)
        assertTrue(flOkRes.refusals.isEmpty(), "Unexpected local FabricLoader refusals: ${flOkRes.refusals}")
        val flOkJava = flOkProj.resolve("src/main/java/com/example/demo/ConfigHelper.java").readText(UTF_8)
        assertTrue(flOkJava.contains("FMLPaths.CONFIGDIR.get().resolve(\"demo.json\")"), flOkJava)
        assertTrue(flOkJava.contains("((CommandSourceStack) rawSrc).sendSystemMessage(msg)"), flOkJava)
        assertFalse(flOkJava.contains("FabricLoader"), flOkJava)

        val flBadProj = tempDir.resolve("m12-local-fabric-loader-bad")
        writeFabricProject(
            flBadProj,
            javaFiles = mapOf(
                "com/example/demo/BadConfigHelper.java" to """
                    package com.example.demo;
                    import net.fabricmc.loader.api.FabricLoader;
                    public class BadConfigHelper {
                        public static Object leak() {
                            FabricLoader loader = FabricLoader.getInstance();
                            return loader.getAllMods();
                        }
                    }
                """.trimIndent(),
            ),
        )
        val flBadRes = FabricToNeoForge1211ApiPass(sdk).apply(flBadProj)
        assertTrue(
            flBadRes.refusals.any { it.ruleId == "f2n.1211.api.refusal-residual-fabric-import" },
            "Expected unsupported local FabricLoader.getAllMods() to refuse fail-closed, got: ${flBadRes.refusals}"
        )
    }
}
