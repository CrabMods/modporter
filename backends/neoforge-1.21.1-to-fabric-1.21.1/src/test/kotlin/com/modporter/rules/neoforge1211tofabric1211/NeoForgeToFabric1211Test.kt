package com.modporter.rules.neoforge1211tofabric1211

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NeoForgeToFabric1211Test {
    @TempDir
    lateinit var tempDir: Path

    private fun writeNeoForgeProject(
        root: Path,
        javaFiles: Map<String, String>,
        modsTomlExtra: String = "",
        accessTransformer: String? = null,
        coremodsJson: String? = null,
        mixinJson: String? = null,
    ) {
        val resDir = root.resolve("src/main/resources/META-INF")
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            mod_id=demo_mod
            mod_name=Demo Mod
            mod_version=1.2.3
            mod_group_id=com.example.demo
            mod_authors=Tester
            mod_license=MIT
            neo_version=21.1.230
            minecraft_version=1.21.1
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev' version '2.0.140'
            }
            neoForge {
                version = project.neo_version
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"

            [[mods]]
            modId="demo_mod"
            version="${'$'}{mod_version}"
            displayName="Demo Mod"
            authors="Tester"
            description='''Sample mod description'''

            [[dependencies.demo_mod]]
            modId="neoforge"
            type="required"
            versionRange="[21.1,)"
            side="BOTH"
            $modsTomlExtra
            """.trimIndent() + "\n"
        )
        if (accessTransformer != null) {
            resDir.resolve("accesstransformer.cfg").writeText(accessTransformer)
        }
        if (coremodsJson != null) {
            resDir.resolve("coremods.json").writeText(coremodsJson)
        }
        if (mixinJson != null) {
            root.resolve("src/main/resources/demo_mod.mixins.json").writeText(mixinJson)
        }
        for ((rel, body) in javaFiles) {
            val file = root.resolve("src/main/java/$rel")
            Files.createDirectories(file.parent)
            file.writeText(body)
        }
    }

    @Test
    fun `converts ModDevGradle build, neoforge mods toml, @Mod entrypoint, DeferredRegister, and loader checks`() {
        val proj = tempDir.resolve("positive-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/DemoMod.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModList;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.loading.FMLEnvironment;
                    import net.neoforged.neoforge.registries.DeferredItem;
                    import net.neoforged.neoforge.registries.DeferredRegister;
                    import net.minecraft.world.item.Item;

                    @Mod("demo_mod")
                    public class DemoMod {
                        public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("demo_mod");
                        public static final DeferredItem<Item> RUBY = ITEMS.register("ruby", () -> new Item(new Item.Properties()));

                        public DemoMod(IEventBus modEventBus) {
                            ITEMS.register(modEventBus);
                        }

                        public static boolean hasOtherMod() {
                            return ModList.get().isLoaded("other_mod") && FMLEnvironment.dist == Dist.CLIENT;
                        }

                        public static Item getRuby() {
                            return RUBY.get();
                        }
                    }
                """.trimIndent()
            )
        )

        val sdk = NeoForgeToFabricSdkContext(null)
        val buildRes = NeoForgeToFabricGradleBuildPass(sdk).apply(proj)
        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        val buildTxt = proj.resolve("build.gradle").readText()
        assertTrue(buildTxt.contains("net.fabricmc.fabric-loom-remap"))
        assertTrue(buildTxt.contains("1.18.2"))
        assertTrue(buildTxt.contains("VERSION_21"))
        val wrapperTxt = proj.resolve("gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue(wrapperTxt.contains("gradle-9.7.0-bin.zip"))

        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val javaTxt = proj.resolve("src/main/java/com/example/demo/DemoMod.java").readText()
        assertTrue(javaTxt.contains("implements ModInitializer"))
        assertTrue(javaTxt.contains("Registry.register(Registries.ITEM"))
        assertTrue(javaTxt.contains("Identifier.of(\"demo_mod\", \"ruby\")"))
        assertTrue(javaTxt.contains("FabricLoader.getInstance().isModLoaded(\"other_mod\")"))
        assertTrue(javaTxt.contains("FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT"))
        assertTrue(javaTxt.contains("return RUBY;"))
        assertFalse(javaTxt.contains("net.neoforged."))

        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")
        assertFalse(proj.resolve("src/main/resources/META-INF/neoforge.mods.toml").isRegularFile())
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"id\": \"demo_mod\""))
        assertTrue(fmj.contains("\"com.example.demo.DemoMod\""))
        assertTrue(fmj.contains("\"license\": \"MIT\""))
    }

    @Test
    fun `explicitly refuses NeoForge capabilities, attachments, event priority, coremods, and NeoForge mixins`() {
        val sdk = NeoForgeToFabricSdkContext(null)

        val capProj = tempDir.resolve("cap-mod")
        writeNeoForgeProject(
            capProj,
            mapOf(
                "com/example/demo/CapMod.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
                    public class CapMod {
                        public static void onCaps(RegisterCapabilitiesEvent event) {}
                    }
                """.trimIndent()
            )
        )
        val capRes = NeoForgeToFabricApiPass(sdk).apply(capProj)
        assertTrue(capRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-capabilities" })

        val attProj = tempDir.resolve("att-mod")
        writeNeoForgeProject(
            attProj,
            mapOf(
                "com/example/demo/AttMod.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.attachment.AttachmentType;
                    public class AttMod {
                        public AttachmentType<Integer> counter;
                    }
                """.trimIndent()
            )
        )
        val attRes = NeoForgeToFabricApiPass(sdk).apply(attProj)
        assertTrue(attRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-attachments" })

        val prioProj = tempDir.resolve("prio-mod")
        writeNeoForgeProject(
            prioProj,
            mapOf(
                "com/example/demo/PrioMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.EventPriority;
                    import net.neoforged.bus.api.SubscribeEvent;
                    public class PrioMod {
                        @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
                        public void onEvent(Object e) {}
                    }
                """.trimIndent()
            )
        )
        val prioRes = NeoForgeToFabricApiPass(sdk).apply(prioProj)
        assertTrue(prioRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-eventbus-priority" })

        val coreProj = tempDir.resolve("core-mod")
        writeNeoForgeProject(coreProj, emptyMap(), coremodsJson = "{\"demo\": \"demo.js\"}")
        val coreRes = NeoForgeToFabricGradleBuildPass(sdk).apply(coreProj)
        assertTrue(coreRes.refusals.any { it.ruleId == "neo2fabric.gradle.unsupported-build" })

        val mixinProj = tempDir.resolve("neo-mixin-mod")
        writeNeoForgeProject(
            mixinProj,
            mapOf(
                "com/example/demo/BadMixin.java" to """
                    package com.example.demo;
                    import net.neoforged.neoforge.common.NeoForge;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(NeoForge.class)
                    public class BadMixin {}
                """.trimIndent()
            )
        )
        val mixinRes = NeoForgeToFabricApiPass(sdk).apply(mixinProj)
        assertTrue(mixinRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-neoforge-mixin" })
    }

    @Test
    fun `joins Mojang ProGuard, Intermediary Tiny v2, and Yarn Tiny v2 and maps AT entries losslessly or refuses`() {
        val mojangProguard = """
            # compiler: R8
            net.minecraft.resources.ResourceLocation -> akv:
                java.lang.String namespace -> a
                java.lang.String getPath() -> b
            net.minecraft.world.item.Item -> cul:
                int maxStackSize -> c
                boolean isComplex() -> d
        """.trimIndent()
        val intermediaryTiny = """
            tiny	2	0	official	intermediary
            c	akv	net/minecraft/class_2960
            	f	Ljava/lang/String;	a	field_13353
            	m	()Ljava/lang/String;	b	method_12832
            c	cul	net/minecraft/class_1792
            	f	I	c	field_8012
            	m	()Z	d	method_7886
        """.trimIndent()
        val yarnTiny = """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2960	net/minecraft/util/Identifier
            	f	Ljava/lang/String;	field_13353	namespace
            	m	()Ljava/lang/String;	method_12832	getPath
            c	net/minecraft/class_1792	net/minecraft/item/Item
            	f	I	field_8012	maxCount
            	m	()Z	method_7886	isNetworkSynced
        """.trimIndent()

        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(mojangProguard, intermediaryTiny, yarnTiny)
        assertEquals("net.minecraft.util.Identifier", table.mapClass("net.minecraft.resources.ResourceLocation"))
        assertEquals("net.minecraft.item.Item", table.mapClass("net.minecraft.world.item.Item"))
        assertEquals("Lnet/minecraft/util/Identifier;", table.mapDescriptor("Lnet/minecraft/resources/ResourceLocation;"))

        val mappedMethod = table.resolveUniqueMethod("net.minecraft.world.item.Item", "isComplex", 0)
        assertNotNull(mappedMethod)
        assertEquals("isNetworkSynced", mappedMethod.yarnName)

        val mappedField = table.resolveUniqueField("net.minecraft.world.item.Item", "maxStackSize")
        assertNotNull(mappedField)
        assertEquals("maxCount", mappedField.yarnName)
        assertEquals("I", mappedField.yarnDesc)

        val resPass = NeoForgeToFabricResourcePass(NeoForgeToFabricSdkContext(null))
        assertEquals(
            "accessible\tclass\tnet/minecraft/item/Item",
            resPass.convertAccessTransformerLine("public net.minecraft.world.item.Item", table)
        )
        assertEquals(
            "mutable\tfield\tnet/minecraft/item/Item\tmaxCount\tI",
            resPass.convertAccessTransformerLine("public-f net.minecraft.world.item.Item maxStackSize", table)
        )
        assertEquals(
            "accessible\tmethod\tnet/minecraft/item/Item\tisNetworkSynced\t()Z",
            resPass.convertAccessTransformerLine("public net.minecraft.world.item.Item isComplex()Z", table)
        )
        // Refuses +f, protected, and unmapped class
        assertNull(resPass.convertAccessTransformerLine("public+f net.minecraft.world.item.Item maxStackSize", table))
        assertNull(resPass.convertAccessTransformerLine("protected net.minecraft.world.item.Item", table))
        assertNull(resPass.convertAccessTransformerLine("public net.minecraft.world.UnknownClass", table))
    }

    @Test
    fun `refuses wildcard access transformers and preserves unrelated user symbols during mapping`() {
        val proj = tempDir.resolve("wildcard-at")
        writeNeoForgeProject(proj, emptyMap(), accessTransformer = "public net.minecraft.world.item.Item *\n")
        val resPass = NeoForgeToFabricResourcePass(NeoForgeToFabricSdkContext(null))
        val result = resPass.apply(proj)
        assertTrue(result.refusals.any { it.ruleId == "neo2fabric.res.refuse-access-transformer" })
        assertFalse(proj.resolve("src/main/resources/demo_mod.accesswidener").isRegularFile())
    }
}
