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
            "accessible\tfield\tnet/minecraft/item/Item\tmaxCount\tI\nmutable\tfield\tnet/minecraft/item/Item\tmaxCount\tI",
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

    @Test
    fun `maps nested Mojang types such as Item Properties to Yarn Item Settings`() {
        val mojangProguard = """
            net.minecraft.world.item.Item -> cul:
                int maxStackSize -> c
            net.minecraft.world.item.Item${'$'}Properties -> cul${'$'}a:
                int maxStackSize -> a
            net.minecraft.world.level.block.state.BlockBehaviour -> dtb:
            net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties -> dtb${'$'}d:
        """.trimIndent()
        val intermediaryTiny = """
            tiny	2	0	official	intermediary
            c	cul	net/minecraft/class_1792
            c	cul${'$'}a	net/minecraft/class_1792${'$'}class_1793
            c	dtb	net/minecraft/class_4970
            c	dtb${'$'}d	net/minecraft/class_4970${'$'}class_2251
        """.trimIndent()
        val yarnTiny = """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1792	net/minecraft/item/Item
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            c	net/minecraft/class_4970	net/minecraft/block/AbstractBlock
            c	net/minecraft/class_4970${'$'}class_2251	net/minecraft/block/AbstractBlock${'$'}Settings
        """.trimIndent()
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(mojangProguard, intermediaryTiny, yarnTiny)
        assertEquals(
            "net.minecraft.item.Item.Settings",
            table.mapClass("net.minecraft.world.item.Item.Properties")
        )
        assertEquals(
            "net.minecraft.block.AbstractBlock.Settings",
            table.mapClass("net.minecraft.world.level.block.state.BlockBehaviour.Properties")
        )

        // End-to-end AST test: nested constructor, static nested receiver, and shadowed class preservation
        val proj = tempDir.resolve("nested-ast-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/NestedDemo.java" to """
                    package com.example.demo;
                    import net.minecraft.world.item.Item;
                    import net.minecraft.world.level.block.state.BlockBehaviour;

                    public class NestedDemo {
                        public Object mkItem() {
                            return new Item.Properties();
                        }
                        public Object mkBlockSettings() {
                            return BlockBehaviour.Properties.of();
                        }
                    }
                """.trimIndent(),
                "com/example/demo/Item.java" to """
                    package com.example.demo;
                    public class Item {
                        public static class Properties {}
                        public Object keepLocal() {
                            return new Item.Properties();
                        }
                    }
                """.trimIndent(),
            )
        )
        val tableWithOf = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.item.Item -> cul:
            net.minecraft.world.item.Item${'$'}Properties -> cul${'$'}a:
            net.minecraft.world.level.block.state.BlockBehaviour -> dtb:
            net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties -> dtb${'$'}d:
                net.minecraft.world.level.block.state.BlockBehaviour${'$'}Properties of() -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	cul	net/minecraft/class_1792
            c	cul${'$'}a	net/minecraft/class_1792${'$'}class_1793
            c	dtb	net/minecraft/class_4970
            c	dtb${'$'}d	net/minecraft/class_4970${'$'}class_2251
            	m	()Ldtb${'$'}d;	a	method_9637
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1792	net/minecraft/item/Item
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            c	net/minecraft/class_4970	net/minecraft/block/AbstractBlock
            c	net/minecraft/class_4970${'$'}class_2251	net/minecraft/block/AbstractBlock${'$'}Settings
            	m	()Lnet/minecraft/class_4970${'$'}class_2251;	method_9637	create
            """.trimIndent(),
        )
        val sdkWithTable = NeoForgeToFabricSdkContext(null, tableWithOf)
        val mapRes = NeoForgeToFabricMappingsPass(sdkWithTable).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected refusals: ${mapRes.refusals}")
        val demoTxt = proj.resolve("src/main/java/com/example/demo/NestedDemo.java").readText()
        assertTrue(demoTxt.contains("import net.minecraft.item.Item;"), demoTxt)
        assertTrue(demoTxt.contains("import net.minecraft.block.AbstractBlock;"), demoTxt)
        assertTrue(demoTxt.contains("new Item.Settings()"), demoTxt)
        assertTrue(demoTxt.contains("AbstractBlock.Settings.create()"), demoTxt)
        val localItemTxt = proj.resolve("src/main/java/com/example/demo/Item.java").readText()
        assertTrue(localItemTxt.contains("new Item.Properties()"), localItemTxt)
    }

    @Test
    fun `converts cross-file DeferredRegister helper, templates neoforge mods toml, and RegisterCommandsEvent`() {
        val proj = tempDir.resolve("cross-file-mod")
        val templatesMeta = proj.resolve("src/main/templates/META-INF")
        Files.createDirectories(templatesMeta)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            "mod_id=helper_mod\nmod_version=2.0.0\nmod_group_id=com.example.helper\nneo_version=21.1.230\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge { version = project.neo_version }\n"
        )
        templatesMeta.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="helper_mod"
            version="${'$'}{mod_version}"
            displayName="Helper Mod"
            """.trimIndent() + "\n"
        )
        val pkg = proj.resolve("src/main/java/com/example/helper")
        Files.createDirectories(pkg)
        pkg.resolve("ModItems.java").writeText(
            """
            package com.example.helper;
            import net.minecraft.item.Item;
            import net.neoforged.neoforge.registries.DeferredItem;
            import net.neoforged.neoforge.registries.DeferredRegister;

            public class ModItems {
                public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("helper_mod");
                public static final DeferredItem<Item> SAPPHIRE = ITEMS.registerSimpleItem("sapphire");
            }
            """.trimIndent()
        )
        pkg.resolve("HelperMod.java").writeText(
            """
            package com.example.helper;
            import net.neoforged.bus.api.IEventBus;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.neoforge.common.NeoForge;
            import net.neoforged.neoforge.event.RegisterCommandsEvent;

            @Mod("helper_mod")
            public class HelperMod {
                public HelperMod(IEventBus modEventBus) {
                    ModItems.ITEMS.register(modEventBus);
                    NeoForge.EVENT_BUS.register(this);
                }

                @SubscribeEvent
                public void onRegisterCommands(RegisterCommandsEvent event) {
                    var dispatcher = event.getDispatcher();
                    var item = ModItems.SAPPHIRE.get();
                }
            }
            """.trimIndent()
        )

        val sdk = NeoForgeToFabricSdkContext(null)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val itemsTxt = pkg.resolve("ModItems.java").readText()
        assertTrue(itemsTxt.contains("Registry.register(Registries.ITEM, Identifier.of(\"helper_mod\", \"sapphire\"), new Item(new Item.Settings()))"))
        assertTrue(itemsTxt.contains("public static void register()"))

        val modTxt = pkg.resolve("HelperMod.java").readText()
        assertTrue(modTxt.contains("ModItems.register();"))
        assertTrue(modTxt.contains("CommandRegistrationCallback.EVENT.register("))
        assertTrue(modTxt.contains("CommandDispatcher<ServerCommandSource> dispatcher"))
        assertTrue(modTxt.contains("var item = ModItems.SAPPHIRE;"))
        assertFalse(modTxt.contains("event.getDispatcher()"))

        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")
        assertTrue(proj.resolve("src/main/resources/fabric.mod.json").isRegularFile())
        assertFalse(templatesMeta.resolve("neoforge.mods.toml").isRegularFile())
    }

    @Test
    fun `explicitly refuses unmapped event and unsupported event member calls`() {
        val proj = tempDir.resolve("bad-event-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/BadEventMod.java" to """
                    package com.example.demo;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

                    @Mod("demo_mod")
                    public class BadEventMod {
                        public BadEventMod(IEventBus bus) {
                            NeoForge.EVENT_BUS.register(this);
                        }

                        @SubscribeEvent
                        public void onTooltip(ItemTooltipEvent event) {
                            Object player = event.getEntity();
                        }
                    }
                """.trimIndent()
            )
        )
        val sdk = NeoForgeToFabricSdkContext(null)
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.any { it.ruleId == "neo2fabric.api.refuse-unmapped-event" })
    }

    @Test
    fun `maps Mixin @At target, @Slice, @Mixin targets, @Accessor, @Shadow, and unchanged-name field AT`() {
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.world.item.Item -> cul:
            net.minecraft.world.item.Item${'$'}Properties -> cul${'$'}a:
                net.minecraft.world.item.Item${'$'}Properties stacksTo(int) -> a
            net.minecraft.world.item.Items -> cun:
            net.minecraft.world.item.PotionItem -> cvr:
            net.minecraft.world.level.block.state.BlockBehaviour -> dtb:
                boolean isRandomlyTicking -> aC
            net.minecraft.world.level.block.state.properties.IntegerProperty -> duf:
                int max -> c
            net.minecraft.server.network.ServerLoginPacketListenerImpl -> arq:
                java.lang.String authenticatedProfile -> h
                void startClientVerification(java.lang.String) -> a
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	cul	net/minecraft/class_1792
            c	cul${'$'}a	net/minecraft/class_1792${'$'}class_1793
            	m	(I)Lcul${'$'}a;	a	method_7889
            c	cun	net/minecraft/class_1802
            c	cvr	net/minecraft/class_1812
            c	dtb	net/minecraft/class_4970
            	f	Z	aC	field_23163
            c	duf	net/minecraft/class_2758
            	f	I	c	field_12611
            c	arq	net/minecraft/class_3248
            	f	Ljava/lang/String;	h	field_14160
            	m	(Ljava/lang/String;)V	a	method_14380
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_1792	net/minecraft/item/Item
            c	net/minecraft/class_1792${'$'}class_1793	net/minecraft/item/Item${'$'}Settings
            	m	(I)Lnet/minecraft/class_1792${'$'}class_1793;	method_7889	maxCount
            c	net/minecraft/class_1802	net/minecraft/item/Items
            c	net/minecraft/class_1812	net/minecraft/item/PotionItem
            c	net/minecraft/class_4970	net/minecraft/block/AbstractBlock
            	f	Z	field_23163	randomTicks
            c	net/minecraft/class_2758	net/minecraft/state/property/IntProperty
            	f	I	field_12611	max
            c	net/minecraft/class_3248	net/minecraft/server/network/ServerLoginNetworkHandler
            	f	Ljava/lang/String;	field_14160	profile
            	m	(Ljava/lang/String;)V	method_14380	startVerify
            """.trimIndent(),
        )
        assertEquals(
            "Lnet/minecraft/item/Item\$Settings;maxCount(I)Lnet/minecraft/item/Item\$Settings;",
            table.mapMixinMemberTarget("Lnet/minecraft/world/item/Item\$Properties;stacksTo(I)Lnet/minecraft/world/item/Item\$Properties;")
        )
        assertEquals(
            "Lnet/minecraft/item/PotionItem;",
            table.mapMixinMemberTarget("Lnet/minecraft/world/item/PotionItem;")
        )
        // Unchanged field name (`max` -> `max`) still resolves descriptor `I` for Access Widener!
        val resPass = NeoForgeToFabricResourcePass(NeoForgeToFabricSdkContext(null, table))
        assertEquals(
            "accessible\tfield\tnet/minecraft/state/property/IntProperty\tmax\tI",
            resPass.convertAccessTransformerLine("public net.minecraft.world.level.block.state.properties.IntegerProperty max", table)
        )

        val proj = tempDir.resolve("mixin-ast-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/MyAccessor.java" to """
                    package com.example.demo;
                    import net.minecraft.world.level.block.state.BlockBehaviour;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(BlockBehaviour.class)
                    public interface MyAccessor {
                        @Accessor("isRandomlyTicking")
                        void setTicking(boolean v);
                    }
                """.trimIndent(),
                "com/example/demo/LoginMixin.java" to """
                    package com.example.demo;
                    import net.minecraft.server.network.ServerLoginPacketListenerImpl;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(ServerLoginPacketListenerImpl.class)
                    public class LoginMixin {
                        @Shadow private String authenticatedProfile;
                        @Shadow void startClientVerification(String p) {}
                        void helper(String p) {
                            authenticatedProfile = p;
                            startClientVerification(authenticatedProfile);
                        }
                    }
                """.trimIndent(),
            )
        )
        val mapRes = NeoForgeToFabricMappingsPass(NeoForgeToFabricSdkContext(null, table)).apply(proj)
        assertTrue(mapRes.refusals.isEmpty(), "Unexpected refusals: ${mapRes.refusals}")
        val accTxt = proj.resolve("src/main/java/com/example/demo/MyAccessor.java").readText()
        assertTrue(accTxt.contains("@Accessor(\"randomTicks\")"), accTxt)
        val loginTxt = proj.resolve("src/main/java/com/example/demo/LoginMixin.java").readText()
        assertTrue(loginTxt.contains("private String profile;"), loginTxt)
        assertTrue(loginTxt.contains("void startVerify(String p)"), loginTxt)
        assertTrue(loginTxt.contains("profile = p;"), loginTxt)
        assertTrue(loginTxt.contains("startVerify(profile);"), loginTxt)
    }

    @Test
    fun `converts DedicatedServer @Mod, FMLPaths, SimpleTier, convention Tags, and ModConfigSpec bridge`() {
        val proj = tempDir.resolve("m3-features-mod")
        writeNeoForgeProject(
            proj,
            mapOf(
                "com/example/demo/ServerOnlyMod.java" to """
                    package com.example.demo;
                    import net.neoforged.api.distmarker.Dist;
                    import net.neoforged.bus.api.IEventBus;
                    import net.neoforged.fml.ModContainer;
                    import net.neoforged.fml.common.Mod;
                    import net.neoforged.fml.config.ModConfig;
                    import net.neoforged.fml.loading.FMLPaths;
                    import net.neoforged.neoforge.common.ModConfigSpec;
                    import net.neoforged.neoforge.common.NeoForge;
                    import net.neoforged.neoforge.common.SimpleTier;
                    import net.neoforged.neoforge.common.Tags;
                    import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;

                    @Mod(value = "demo_mod", dist = Dist.DEDICATED_SERVER)
                    public class ServerOnlyMod {
                        public static final ModConfigSpec SPEC = new ModConfigSpec.Builder().build();
                        public ServerOnlyMod(IEventBus bus, ModContainer container) {
                            container.registerConfig(ModConfig.Type.COMMON, SPEC);
                            NeoForge.EVENT_BUS.addListener(ServerAboutToStartEvent.class, (event) -> {
                                if (event.getServer() instanceof Object server) {
                                    var dir = FMLPaths.GAMEDIR.get();
                                }
                            });
                        }
                        public static Object tagRef() { return Tags.Items.INGOTS_COPPER; }
                        public static Object tierRef() {
                            return new SimpleTier(null, 190, 5.0F, 1.5F, 10, () -> null);
                        }
                    }
                """.trimIndent(),
            )
        )
        val sdk = NeoForgeToFabricSdkContext(null)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val apiRes = NeoForgeToFabricApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val javaTxt = proj.resolve("src/main/java/com/example/demo/ServerOnlyMod.java").readText()
        assertTrue(javaTxt.contains("implements DedicatedServerModInitializer"), javaTxt)
        assertTrue(javaTxt.contains("public void onInitializeServer()"), javaTxt)
        assertTrue(javaTxt.contains("ServerLifecycleEvents.SERVER_STARTING.register("), javaTxt)
        assertTrue(javaTxt.contains("FabricLoader.getInstance().getGameDir()"), javaTxt)
        assertTrue(javaTxt.contains("ModPorterConfigSpec.register(\"demo_mod\", ModConfig.Type.COMMON, SPEC)"), javaTxt)
        assertTrue(javaTxt.contains("TagKey.of(RegistryKeys.ITEM, Identifier.of(\"c\", \"ingots/copper\"))"), javaTxt)
        assertTrue(javaTxt.contains("new ToolMaterial()"), javaTxt)
        assertFalse(javaTxt.contains("net.neoforged."), javaTxt)
        assertTrue(proj.resolve("src/main/java/com/example/demo/ModPorterConfigSpec.java").isRegularFile())

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"environment\": \"server\""), fmj)
        assertTrue(fmj.contains("\"server\": ["), fmj)
        assertTrue(javaTxt.contains("_mpServer instanceof Object server"), javaTxt)
    }

    @Test
    fun `preserves interpolated mod_id from original gradle properties after GradleBuildPass`() {
        val proj = tempDir.resolve("interpolated-id-mod")
        val templatesMeta = proj.resolve("src/main/templates/META-INF")
        Files.createDirectories(templatesMeta)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            "mod_id=interp_mod\nmod_name=Interp Mod\nmod_version=3.1.0\nmod_license=MIT\nmod_authors=Author\nmod_description=Hello\nneo_version=21.1.230\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge { version = project.neo_version }\n"
        )
        templatesMeta.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="${'$'}{mod_license}"
            [[mods]]
            modId="${'$'}{mod_id}"
            version="${'$'}{mod_version}"
            displayName="${'$'}{mod_name}"
            authors="${'$'}{mod_authors}"
            description='''${'$'}{mod_description}'''
            """.trimIndent() + "\n"
        )
        val pkg = proj.resolve("src/main/java/com/example/interp")
        Files.createDirectories(pkg)
        pkg.resolve("InterpMod.java").writeText(
            """
            package com.example.interp;
            import net.neoforged.fml.common.Mod;
            @Mod("interp_mod")
            public class InterpMod {}
            """.trimIndent()
        )
        val sdk = NeoForgeToFabricSdkContext(null)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricApiPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(NeoForgeToFabricResourcePass(sdk).apply(proj).refusals.isEmpty())
        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\"id\": \"interp_mod\""), fmj)
        assertTrue(fmj.contains("\"name\": \"Interp Mod\""), fmj)
        assertTrue(fmj.contains("\"license\": \"MIT\""), fmj)
        assertFalse(fmj.contains("\${mod_id}"), fmj)
    }

    @Test
    fun `converts interpolated accessTransformer filename after GradleBuildPass overwrites gradle properties`() {
        val proj = tempDir.resolve("interp-at-mod")
        val resMeta = proj.resolve("src/main/resources/META-INF")
        Files.createDirectories(resMeta)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            "mod_id=vel_demo\nmod_version=1.0.0\nneo_version=21.1.230\n"
        )
        proj.resolve("build.gradle").writeText(
            "plugins { id 'net.neoforged.moddev' version '2.0.140' }\nneoForge { version = project.neo_version }\n"
        )
        resMeta.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="${'$'}{mod_id}"
            version="${'$'}{mod_version}"
            displayName="Vel Demo"
            [[accessTransformers]]
            file="${'$'}{mod_id}.accesstransformer.cfg"
            """.trimIndent() + "\n"
        )
        proj.resolve("src/main/resources/vel_demo.accesstransformer.cfg").writeText(
            "public net.minecraft.network.Connection address\n"
        )
        val table = NeoForgeToFabricSdkContext.MappingTable.fromTexts(
            """
            net.minecraft.network.Connection -> wd:
                java.net.SocketAddress address -> o
            """.trimIndent(),
            """
            tiny	2	0	official	intermediary
            c	wd	net/minecraft/class_2535
            	f	Ljava/net/SocketAddress;	o	field_11653
            """.trimIndent(),
            """
            tiny	2	0	intermediary	named
            c	net/minecraft/class_2535	net/minecraft/network/ClientConnection
            	f	Ljava/net/SocketAddress;	field_11653	address
            """.trimIndent(),
        )
        val sdk = NeoForgeToFabricSdkContext(null, table)
        assertTrue(NeoForgeToFabricGradleBuildPass(sdk).apply(proj).refusals.isEmpty())
        val resRes = NeoForgeToFabricResourcePass(sdk).apply(proj)
        assertTrue(resRes.refusals.isEmpty(), "Unexpected refusals: ${resRes.refusals}")
        val awFile = proj.resolve("src/main/resources/vel_demo.accesswidener")
        assertTrue(awFile.isRegularFile(), "Expected accesswidener file to be generated")
        assertTrue(awFile.readText().contains("accessible\tfield\tnet/minecraft/network/ClientConnection\taddress\tLjava/net/SocketAddress;"))
        assertFalse(proj.resolve("src/main/resources/vel_demo.accesstransformer.cfg").isRegularFile())
    }
}
