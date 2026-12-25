package com.modporter.rules.forge1122to189

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.routes.RouteStatus
import com.modporter.rules.RulePacks
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.FieldInfo
import javassist.bytecode.MethodInfo
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Forge1122ToForge189RuleContractsTest {

    private fun writeJar(jarPath: Path, specs: List<ClassSpec>): Path {
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for (spec in specs) {
                val cf = ClassFile(spec.isInterface, spec.name, spec.superName)
                cf.accessFlags = AccessFlag.PUBLIC or (if (spec.isInterface) AccessFlag.INTERFACE or AccessFlag.ABSTRACT else 0)
                if (spec.interfaces.isNotEmpty()) cf.interfaces = spec.interfaces.toTypedArray()
                for ((fname, fdesc, fflags) in spec.fields) {
                    val fi = FieldInfo(cf.constPool, fname, fdesc)
                    fi.accessFlags = fflags
                    cf.addField(fi)
                }
                for ((mname, mdesc, mflags) in spec.methods) {
                    val mi = MethodInfo(cf.constPool, mname, mdesc)
                    mi.accessFlags = mflags
                    cf.addMethod(mi)
                }
                jos.putNextEntry(ZipEntry(spec.name.replace('.', '/') + ".class"))
                cf.write(DataOutputStream(jos))
                jos.closeEntry()
            }
        }
        return jarPath
    }

    private data class ClassSpec(
        val name: String,
        val superName: String = "java.lang.Object",
        val interfaces: List<String> = emptyList(),
        val isInterface: Boolean = false,
        val fields: List<Triple<String, String, Int>> = emptyList(),
        val methods: List<Triple<String, String, Int>> = emptyList(),
    )

    private fun createSyntheticSdkPair(dir: Path): SdkPair {
        val pub = AccessFlag.PUBLIC
        val pubStat = AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL
        val srcJar = writeJar(
            dir.resolve("sdk-1.12.2.jar"),
            listOf(
                ClassSpec("net.minecraft.util.math.BlockPos"),
                ClassSpec("net.minecraft.util.math.Vec3d"),
                ClassSpec("net.minecraft.util.math.ChunkPos"),
                ClassSpec("net.minecraft.util.math.RayTraceResult"),
                ClassSpec("net.minecraft.util.text.ITextComponent", isInterface = true),
                ClassSpec("net.minecraft.util.text.TextComponentString", interfaces = listOf("net.minecraft.util.text.ITextComponent")),
                ClassSpec("net.minecraft.util.text.TextFormatting"),
                ClassSpec("net.minecraft.util.EnumHand", fields = listOf(
                    Triple("MAIN_HAND", "Lnet/minecraft/util/EnumHand;", pubStat),
                    Triple("OFF_HAND", "Lnet/minecraft/util/EnumHand;", pubStat),
                )),
                ClassSpec("net.minecraft.util.EnumFacing"),
                ClassSpec("net.minecraft.util.EnumActionResult"),
                ClassSpec("net.minecraft.util.ActionResult"),
                ClassSpec("net.minecraft.util.NonNullList"),
                ClassSpec("net.minecraft.util.SoundEvent"),
                ClassSpec("net.minecraft.util.SoundCategory"),
                ClassSpec("net.minecraft.init.SoundEvents", fields = listOf(
                    Triple("BLOCK_ANVIL_LAND", "Lnet/minecraft/util/SoundEvent;", pubStat),
                )),
                ClassSpec("net.minecraft.block.state.IBlockState", isInterface = true),
                ClassSpec("net.minecraft.block.material.Material", fields = listOf(Triple("ROCK", "Lnet/minecraft/block/material/Material;", pubStat))),
                ClassSpec("net.minecraft.block.SoundType", fields = listOf(Triple("STONE", "Lnet/minecraft/block/SoundType;", pubStat))),
                ClassSpec(
                    "net.minecraft.block.Block",
                    methods = listOf(
                        Triple("setSoundType", "(Lnet/minecraft/block/SoundType;)Lnet/minecraft/block/Block;", pub),
                        Triple("onBlockActivated", "(Lnet/minecraft/world/World;Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/state/IBlockState;Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/util/EnumHand;Lnet/minecraft/util/EnumFacing;FFF)Z", pub),
                    ),
                ),
                ClassSpec("net.minecraft.world.biome.Biome"),
                ClassSpec("net.minecraft.init.Biomes", fields = listOf(
                    Triple("PLAINS", "Lnet/minecraft/world/biome/Biome;", pubStat),
                    Triple("VOID", "Lnet/minecraft/world/biome/Biome;", pubStat),
                )),
                ClassSpec("net.minecraft.potion.Potion"),
                ClassSpec("net.minecraft.init.MobEffects", fields = listOf(
                    Triple("SPEED", "Lnet/minecraft/potion/Potion;", pubStat),
                    Triple("LEVITATION", "Lnet/minecraft/potion/Potion;", pubStat),
                )),
                ClassSpec("net.minecraft.enchantment.Enchantment"),
                ClassSpec("net.minecraft.init.Enchantments", fields = listOf(Triple("SHARPNESS", "Lnet/minecraft/enchantment/Enchantment;", pubStat))),
                ClassSpec("net.minecraft.world.IBlockAccess", isInterface = true),
                ClassSpec(
                    "net.minecraft.world.World",
                    interfaces = listOf("net.minecraft.world.IBlockAccess"),
                    methods = listOf(
                        Triple("spawnEntity", "(Lnet/minecraft/entity/Entity;)Z", pub),
                        Triple("spawnEntity", "(Ljava/lang/String;)Z", pub),
                        Triple("getBiome", "(Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/world/biome/Biome;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.command.ICommandSender", isInterface = true, methods = listOf(Triple("sendMessage", "(Lnet/minecraft/util/text/ITextComponent;)V", pub))),
                ClassSpec("net.minecraft.entity.Entity", fields = listOf(Triple("world", "Lnet/minecraft/world/World;", pub))),
                ClassSpec("net.minecraft.entity.EntityLivingBase", superName = "net.minecraft.entity.Entity", methods = listOf(Triple("getHeldItemOffhand", "()Lnet/minecraft/item/ItemStack;", pub))),
                ClassSpec("net.minecraft.entity.player.EntityPlayer", superName = "net.minecraft.entity.EntityLivingBase", interfaces = listOf("net.minecraft.command.ICommandSender")),
                ClassSpec(
                    "net.minecraft.item.ItemStack",
                    fields = listOf(Triple("EMPTY", "Lnet/minecraft/item/ItemStack;", pubStat)),
                    methods = listOf(
                        Triple("isEmpty", "()Z", pub),
                        Triple("getCount", "()I", pub),
                        Triple("setCount", "(I)V", pub),
                        Triple("grow", "(I)V", pub),
                        Triple("shrink", "(I)V", pub),
                        Triple("copy", "()Lnet/minecraft/item/ItemStack;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.world.chunk.IChunkProvider", isInterface = true),
                ClassSpec("net.minecraft.world.gen.IChunkGenerator", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.IWorldGenerator", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.Mod", isInterface = true),
                ClassSpec("net.minecraft.advancements.Advancement"),
                ClassSpec("net.minecraft.world.storage.loot.LootTable"),
                ClassSpec("net.minecraft.item.ItemElytra"),
                ClassSpec("net.minecraftforge.common.config.Config", isInterface = true),
                ClassSpec("net.minecraftforge.event.RegistryEvent"),
                ClassSpec("net.minecraftforge.energy.IEnergyStorage", isInterface = true),
                ClassSpec("net.minecraftforge.fluids.capability.CapabilityFluidHandler"),
            ),
        )
        val tgtJar = writeJar(
            dir.resolve("sdk-1.8.9.jar"),
            listOf(
                ClassSpec("net.minecraft.util.BlockPos"),
                ClassSpec("net.minecraft.util.Vec3"),
                ClassSpec("net.minecraft.world.ChunkCoordIntPair"),
                ClassSpec("net.minecraft.util.MovingObjectPosition"),
                ClassSpec("net.minecraft.util.IChatComponent", isInterface = true),
                ClassSpec("net.minecraft.util.ChatComponentText", interfaces = listOf("net.minecraft.util.IChatComponent")),
                ClassSpec("net.minecraft.util.EnumChatFormatting"),
                ClassSpec("net.minecraft.util.EnumFacing"),
                ClassSpec("net.minecraft.block.state.IBlockState", isInterface = true),
                ClassSpec("net.minecraft.block.material.Material", fields = listOf(Triple("rock", "Lnet/minecraft/block/material/Material;", pubStat))),
                ClassSpec(
                    "net.minecraft.block.Block",
                    fields = listOf(Triple("soundTypePiston", "Lnet/minecraft/block/Block\$SoundType;", pubStat)),
                    methods = listOf(
                        Triple("setStepSound", "(Lnet/minecraft/block/Block\$SoundType;)Lnet/minecraft/block/Block;", pub),
                        Triple("onBlockActivated", "(Lnet/minecraft/world/World;Lnet/minecraft/util/BlockPos;Lnet/minecraft/block/state/IBlockState;Lnet/minecraft/entity/player/EntityPlayer;Lnet/minecraft/util/EnumFacing;FFF)Z", pub),
                    ),
                ),
                ClassSpec("net.minecraft.world.biome.BiomeGenBase", fields = listOf(Triple("plains", "Lnet/minecraft/world/biome/BiomeGenBase;", pubStat))),
                ClassSpec("net.minecraft.potion.Potion", fields = listOf(Triple("moveSpeed", "Lnet/minecraft/potion/Potion;", pubStat))),
                ClassSpec("net.minecraft.enchantment.Enchantment", fields = listOf(Triple("sharpness", "Lnet/minecraft/enchantment/Enchantment;", pubStat))),
                ClassSpec("net.minecraft.world.IBlockAccess", isInterface = true),
                ClassSpec(
                    "net.minecraft.world.World",
                    interfaces = listOf("net.minecraft.world.IBlockAccess"),
                    methods = listOf(
                        Triple("spawnEntityInWorld", "(Lnet/minecraft/entity/Entity;)Z", pub),
                        Triple("getBiomeGenForCoords", "(Lnet/minecraft/util/BlockPos;)Lnet/minecraft/world/biome/BiomeGenBase;", pub),
                    ),
                ),
                ClassSpec("net.minecraft.command.ICommandSender", isInterface = true, methods = listOf(Triple("addChatMessage", "(Lnet/minecraft/util/IChatComponent;)V", pub))),
                ClassSpec("net.minecraft.entity.Entity", fields = listOf(Triple("worldObj", "Lnet/minecraft/world/World;", pub))),
                ClassSpec("net.minecraft.entity.EntityLivingBase", superName = "net.minecraft.entity.Entity"),
                ClassSpec("net.minecraft.entity.player.EntityPlayer", superName = "net.minecraft.entity.EntityLivingBase", interfaces = listOf("net.minecraft.command.ICommandSender")),
                ClassSpec("net.minecraft.item.ItemStack", fields = listOf(Triple("stackSize", "I", pub))),
                ClassSpec("net.minecraft.world.chunk.IChunkProvider", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.IWorldGenerator", isInterface = true),
                ClassSpec("net.minecraftforge.fml.common.Mod", isInterface = true),
            ),
        )
        fun sha256(p: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)).joinToString("") { "%02x".format(it) }
        val lock = dir.resolve("sdk.json")
        Files.writeString(
            lock,
            """{"schema":"modporter.sdk-pair.v1","route":"forge-1.12.2-to-forge-1.8.9","source":{"path":"${srcJar.fileName}","sha256":"${sha256(srcJar)}"},"target":{"path":"${tgtJar.fileName}","sha256":"${sha256(tgtJar)}"},"sourceClasspath":[],"targetClasspath":[]}""",
            UTF_8,
        )
        val route = assertNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.8.9"))
        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        return assertNotNull(SdkPair.resolve(lock, MigrationEngine.context(plan, allowExperimental = true)))
    }

    @Test
    fun `route registration enforces experimental flag and sdk-pair requirement`() {
        val route = assertNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.8.9"))
        assertEquals(PlatformCoordinate("forge", "1.12.2"), route.source)
        assertEquals(PlatformCoordinate("forge", "1.8.9"), route.target)
        assertEquals(RouteStatus.EXPERIMENTAL, route.status)
        assertTrue(RulePacks.descriptor("forge1122-forge189").requiresSdkPair)

        val plan = MigrationRoutes.planner.plan(route.source, route.target)
        assertEquals(1, plan.steps.size)
        assertFailsWith<IllegalArgumentException> {
            MigrationEngine.context(plan, allowExperimental = false)
        }
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        assertFailsWith<IllegalArgumentException> {
            SdkPair.resolve(null, ctx)
        }
    }

    @Test
    fun `all rename tables are injective have full JVM descriptors and zero anonymous classes`() {
        val mappings = Forge1122BackportMappings.INSTANCE
        val anonRe = Regex("""\$\d+(?:$|\$)""")
        val fullMethodDesc = Regex("""^\([^)]*\)(?:V|\[*(?:[BCDFIJSZ]|L[^;]+;))$""")
        val fieldDesc = Regex("""^\[*(?:[BCDFIJSZ]|L[^;]+;)$""")

        assertTrue(mappings.classRenames.size >= 300, "Expected verified injective class rename table")
        assertEquals(mappings.classRenames.size, mappings.classRenames.values.toSet().size, "Targets must be unique (injective)")
        assertTrue(mappings.classRenames.keys.none { anonRe.containsMatchIn(it) })
        assertTrue(mappings.classRenames.values.none { anonRe.containsMatchIn(it) })
        assertFalse("net.minecraft.client.gui.inventory.GuiEditStructure" in mappings.classRenames)

        assertTrue(mappings.fieldRenames.size >= 600, "Expected verified field rename table")
        assertTrue(mappings.fieldRenames.values.none { anonRe.containsMatchIn(it.owner1122) })
        assertTrue(mappings.fieldRenames.values.all { fieldDesc.matches(it.descriptor1122) })

        val allMethods = mappings.methodRenames.values.flatten()
        assertTrue(allMethods.size >= 500, "Expected verified method rename table")
        assertTrue(allMethods.none { anonRe.containsMatchIn(it.owner1122) }, "Anonymous inner classes forbidden in method-renames")
        assertTrue(allMethods.all { fullMethodDesc.matches(it.descriptor1122) && fullMethodDesc.matches(it.descriptor189) })
    }

    @Test
    fun `gradle build pass rewrites clean FG3 builds preserves AT and refuses kts unmapped deps and repos atomically`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val pass = Forge1122ToForge189GradleBuildPass(ctx)

        // 1. Clean standalone FG3 build with AT declaration
        val fg3Project = tmp.resolve("fg3")
        Files.createDirectories(fg3Project.resolve("gradle/wrapper"))
        Files.writeString(
            fg3Project.resolve("build.gradle"),
            """buildscript {
    repositories {
        maven { url = 'https://maven.minecraftforge.net/' }
        mavenCentral()
    }
    dependencies {
        classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197'
    }
}
apply plugin: 'net.minecraftforge.gradle'
archivesBaseName = 'demo-1.12.2'
// Keep note about original 1.12.2 source intact
minecraft {
    mappings channel: 'snapshot', version: '20171003-1.12'
    accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')
}
dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
}
""",
            UTF_8,
        )
        Files.writeString(
            fg3Project.resolve("gradle.properties"),
            "minecraft_version=1.12.2\nforge_version=14.23.5.2860\nmappings_version=snapshot_20171003\n",
            UTF_8,
        )
        Files.writeString(
            fg3Project.resolve("gradle/wrapper/gradle-wrapper.properties"),
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-4.9-bin.zip\n",
            UTF_8,
        )

        val res = pass.apply(fg3Project)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val valRes = Forge1122ToForge189ValidationPass(ctx).apply(fg3Project)
        assertEquals(0, valRes.errorCount, "Validation refusals: ${valRes.refusals}")

        val build = Files.readString(fg3Project.resolve("build.gradle"), UTF_8)
        assertTrue("ForgeGradle:2.1-20211118.174922-42" in build)
        assertTrue("apply plugin: 'net.minecraftforge.gradle.forge'" in build)
        assertTrue("version = '1.8.9-11.15.1.2318-1.8.9'" in build)
        assertTrue("mappings = 'stable_22'" in build)
        assertTrue("accessTransformer = file('src/main/resources/META-INF/accesstransformer.cfg')" in build, "AT declaration must be preserved")
        assertTrue("archivesBaseName = 'demo-1.8.9'" in build)
        assertTrue("// Keep note about original 1.12.2 source intact" in build, "Must not blindly replace 1.12.2 globally")
        assertTrue("jar.finalizedBy('reobfJar')" in build)
        assertTrue("options.encoding = 'UTF-8'" in build)
        assertFalse("net.minecraftforge:forge:1.12.2" in build)

        val props = Files.readString(fg3Project.resolve("gradle.properties"), UTF_8)
        assertTrue("minecraft_version=1.8.9" in props)
        assertTrue("mappings_version=stable_22" in props)

        val wrapper = Files.readString(fg3Project.resolve("gradle/wrapper/gradle-wrapper.properties"), UTF_8)
        assertTrue("gradle-2.14-bin.zip" in wrapper)
        assertTrue(Forge1122ToForge189GradleBuildPass.GRADLE_214_SHA256 in wrapper)

        // 2. Negative: settings.gradle.kts AND build.gradle.kts refused
        val settingsKts = tmp.resolve("settings-kts")
        Files.createDirectories(settingsKts)
        Files.writeString(settingsKts.resolve("settings.gradle.kts"), "rootProject.name = \"demo\"\n", UTF_8)
        Files.writeString(settingsKts.resolve("build.gradle"), "apply plugin: 'net.minecraftforge.gradle'\n", UTF_8)
        val settingsKtsRes = pass.apply(settingsKts)
        assertTrue(settingsKtsRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_KTS_REFUSAL })
        assertEquals("apply plugin: 'net.minecraftforge.gradle'\n", Files.readString(settingsKts.resolve("build.gradle"), UTF_8))

        // 3. Negative: fg.deobf + unmapped 3rd-party dependency + unmapped repo refused with ZERO disk mutation
        val badDepProj = tmp.resolve("bad-dep")
        Files.createDirectories(badDepProj.resolve("gradle/wrapper"))
        val origBuild = """buildscript {
    repositories { maven { url = 'https://maven.minecraftforge.net/' } }
    dependencies { classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197' }
}
apply plugin: 'net.minecraftforge.gradle'
repositories { maven { url = 'https://maven.blamejared.com' } }
minecraft { mappings channel: 'snapshot', version: '20171003-1.12' }
dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
    implementation fg.deobf('mezz.jei:jei_1.12.2:4.16.1.302')
}
"""
        val origProps = "minecraft_version=1.12.2\n"
        val origWrap = "distributionUrl=https\\://services.gradle.org/distributions/gradle-4.9-bin.zip\n"
        Files.writeString(badDepProj.resolve("build.gradle"), origBuild, UTF_8)
        Files.writeString(badDepProj.resolve("gradle.properties"), origProps, UTF_8)
        Files.writeString(badDepProj.resolve("gradle/wrapper/gradle-wrapper.properties"), origWrap, UTF_8)

        val badDepRes = pass.apply(badDepProj)
        assertTrue(badDepRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_DEP })
        assertTrue(badDepRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_UNMAPPED_REPO })
        // Zero pre-refusal disk mutation across ALL files
        assertEquals(origBuild, Files.readString(badDepProj.resolve("build.gradle"), UTF_8))
        assertEquals(origProps, Files.readString(badDepProj.resolve("gradle.properties"), UTF_8))
        assertEquals(origWrap, Files.readString(badDepProj.resolve("gradle/wrapper/gradle-wrapper.properties"), UTF_8))
    }

    @Test
    fun `resource pass updates clean resources and refuses 1122-only JSON data with zero disk mutation`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val pass = Forge1122ToForge189ResourcePass(ctx)

        val ok = tmp.resolve("res-ok")
        val resRoot = ok.resolve("src/main/resources")
        Files.createDirectories(resRoot.resolve("assets/demo/lang"))
        Files.createDirectories(resRoot.resolve("META-INF"))
        Files.writeString(resRoot.resolve("mcmod.info"), """[{"modid":"demo","mcversion":"1.12.2"}]""", UTF_8)
        Files.writeString(resRoot.resolve("pack.mcmeta"), """{"pack":{"pack_format":3}}""", UTF_8)
        Files.writeString(resRoot.resolve("assets/demo/lang/en_us.lang"), "key=val\n", UTF_8)
        Files.writeString(resRoot.resolve("META-INF/demo_at.cfg"), "public net.minecraft.util.math.BlockPos\n", UTF_8)

        val res = pass.apply(ok)
        assertEquals(0, res.errorCount)
        assertTrue("1.8.9" in Files.readString(resRoot.resolve("mcmod.info"), UTF_8))
        assertTrue("\"pack_format\":2" in Files.readString(resRoot.resolve("pack.mcmeta"), UTF_8))
        assertTrue(Files.isRegularFile(resRoot.resolve("assets/demo/lang/en_US.lang")))
        assertTrue("public net.minecraft.util.BlockPos" in Files.readString(resRoot.resolve("META-INF/demo_at.cfg"), UTF_8))

        // Negative: mixed project with valid mcmod/pack/lang + forbidden advancements/loot_tables/recipes -> ZERO disk mutation!
        val bad = tmp.resolve("res-bad")
        val badRoot = bad.resolve("src/main/resources")
        val badAssets = badRoot.resolve("assets/demo")
        Files.createDirectories(badAssets.resolve("lang"))
        Files.createDirectories(badAssets.resolve("advancements"))
        Files.createDirectories(badAssets.resolve("loot_tables"))
        Files.createDirectories(badAssets.resolve("recipes"))
        val origMcmod = """[{"modid":"demo","mcversion":"1.12.2"}]"""
        val origPack = """{"pack":{"pack_format":3}}"""
        Files.writeString(badRoot.resolve("mcmod.info"), origMcmod, UTF_8)
        Files.writeString(badRoot.resolve("pack.mcmeta"), origPack, UTF_8)
        Files.writeString(badAssets.resolve("lang/en_us.lang"), "key=val\n", UTF_8)
        Files.writeString(badAssets.resolve("advancements/root.json"), "{}", UTF_8)
        Files.writeString(badAssets.resolve("loot_tables/chest.json"), "{}", UTF_8)
        Files.writeString(badAssets.resolve("recipes/gear.json"), "{}", UTF_8)

        val badOut = pass.apply(bad)
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_ADVANCEMENTS })
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_LOOT_TABLES })
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_JSON_RECIPES })
        // Zero pre-refusal disk mutation
        assertEquals(origMcmod, Files.readString(badRoot.resolve("mcmod.info"), UTF_8))
        assertEquals(origPack, Files.readString(badRoot.resolve("pack.mcmeta"), UTF_8))
        assertTrue(Files.isRegularFile(badAssets.resolve("lang/en_us.lang")))
        assertFalse(Files.exists(badAssets.resolve("lang/en_US.lang")))
    }

    @Test
    fun `typed api pass rewrites descriptor-verified 1122 APIs and leaves non-matching overloads untouched`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val proj = tmp.resolve("mod-ok")
        val pkg = proj.resolve("src/main/java/com/example")
        Files.createDirectories(pkg)
        Files.writeString(
            pkg.resolve("DemoMod.java"),
            """package com.example;

import java.util.Random;
import net.minecraft.block.Block;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Biomes;
import net.minecraft.init.Enchantments;
import net.minecraft.init.MobEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.fml.common.IWorldGenerator;
import net.minecraftforge.fml.common.Mod;

@Mod(modid = "demo", acceptedMinecraftVersions = "[1.12.2]")
public class DemoMod extends Block implements IWorldGenerator {
    public DemoMod() {
        super(Material.ROCK);
        this.setSoundType(SoundType.STONE);
    }

    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player,
                                    EnumHand hand, EnumFacing side, float hitX, float hitY, float hitZ) {
        Biome b = world.getBiome(pos);
        Potion p = MobEffects.SPEED;
        Enchantment e = Enchantments.SHARPNESS;
        if (b == Biomes.PLAINS && p != null && e != null) {
            player.sendMessage(new TextComponentString(TextFormatting.GOLD + "ok"));
        }
        return true;
    }

    public int work(ItemStack stack, Entity entity) {
        if (!stack.isEmpty()) {
            stack.grow(2);
            stack.shrink(1);
            stack.setCount(3);
            entity.world.spawnEntity(entity);
            entity.world.spawnEntity("not-an-entity-overload");
            return stack.getCount();
        }
        ItemStack empty = ItemStack.EMPTY;
        return empty == null ? 0 : 1;
    }

    @Override
    public void generate(Random rand, int cx, int cz, World world, IChunkGenerator gen, IChunkProvider prov) {}
}
""",
            UTF_8,
        )
        Files.writeString(
            pkg.resolve("ChatComponentText.java"),
            "package com.example;\npublic class ChatComponentText {}\n",
            UTF_8,
        )
        Files.writeString(
            pkg.resolve("UserHelper.java"),
            """package com.example;

import net.minecraft.util.text.TextComponentString;

public class UserHelper {
    public static final int ROCK = 42;
    public boolean isEmpty() { return false; }
    public int getCount() { return ROCK; }
    public void sendMessage(String s) {}
    public Object makeMcText() { return new TextComponentString("hi"); }
}
""",
            UTF_8,
        )

        val out = typedPass.apply(proj)
        assertEquals(0, out.errorCount, "Unexpected errors/refusals: ${out.errors} ${out.refusals}")
        val valOut = valPass.apply(proj)
        assertEquals(0, valOut.errorCount, "Validation refusals: ${valOut.refusals}")

        val demo = Files.readString(pkg.resolve("DemoMod.java"), UTF_8)
        assertTrue("acceptedMinecraftVersions = \"[1.8.9]\"" in demo)
        assertTrue("Material.rock" in demo)
        assertTrue("this.setStepSound(Block.soundTypePiston)" in demo)
        assertTrue("import net.minecraft.util.BlockPos;" in demo)
        assertTrue("onBlockActivated(World world, BlockPos pos" in demo)
        assertTrue("BiomeGenBase b = world.getBiomeGenForCoords(pos)" in demo)
        assertTrue("BiomeGenBase.plains" in demo)
        assertTrue("Potion.moveSpeed" in demo)
        assertTrue("Enchantment.sharpness" in demo)
        assertTrue("player.addChatMessage(" in demo)
        assertTrue("net.minecraft.util.ChatComponentText" in demo)
        assertTrue("EnumChatFormatting.GOLD" in demo)
        assertTrue("(stack != null)" in demo)
        assertTrue("stack.stackSize += 2" in demo)
        assertTrue("stack.stackSize -= 1" in demo)
        assertTrue("stack.stackSize = 3" in demo)
        assertTrue("entity.worldObj.spawnEntityInWorld(entity)" in demo, "Matching (Entity) overload must rename")
        assertTrue("entity.worldObj.spawnEntity(\"not-an-entity-overload\")" in demo, "Non-matching (String) overload must stay untouched")
        assertTrue("return stack.stackSize;" in demo)
        assertTrue("ItemStack empty = null;" in demo)
        assertTrue("IChunkProvider gen, IChunkProvider prov" in demo)
        assertFalse("EnumHand" in demo)

        val helper = Files.readString(pkg.resolve("UserHelper.java"), UTF_8)
        assertTrue("public static final int ROCK = 42;" in helper)
        assertTrue("public boolean isEmpty()" in helper)
        assertTrue("public int getCount()" in helper)
        assertTrue("public void sendMessage(String s)" in helper)
        assertTrue("new net.minecraft.util.ChatComponentText(\"hi\")" in helper)
    }

    @Test
    fun `explicit fail-closed refusals catch FQN wildcards static imports and leave all disk files untouched`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)
        val valPass = Forge1122ToForge189ValidationPass(ctx)

        val proj = tmp.resolve("mod-refuse")
        val pkg = proj.resolve("src/main/java/com/example")
        Files.createDirectories(pkg)

        // Clean sibling file that MUST NOT be mutated on disk because another file has refusals
        val goodSrc = """package com.example;
import net.minecraft.util.math.BlockPos;
public class GoodFile { public BlockPos p; }
"""
        Files.writeString(pkg.resolve("GoodFile.java"), goodSrc, UTF_8)

        // FQN-only (ZERO imports!) + wildcard imports + unmapped/shadowed static imports
        val fqnBadSrc = """package com.example;

import net.minecraft.util.*;
import net.minecraft.init.*;
import static net.minecraft.init.Biomes.VOID;
import static net.minecraft.init.Biomes.PLAINS;

@net.minecraftforge.common.config.Config(modid = "demo")
public class FqnAndWildcardRefuse {
    public net.minecraft.advancements.Advancement adv;
    public net.minecraft.world.storage.loot.LootTable loot;
    public net.minecraft.item.ItemElytra elytra;
    public net.minecraftforge.energy.IEnergyStorage energy;
    public net.minecraftforge.event.RegistryEvent reg;
    public net.minecraftforge.fluids.capability.CapabilityFluidHandler fluid;
    public SoundEvent wildcardSound;
    public NonNullList wildcardList;
    public Object wildcardSoundEvent = SoundEvents.BLOCK_ANVIL_LAND;
    public Object wildcardOffhand = EnumHand.OFF_HAND;
    public Object unmappedStatic = VOID;
    public Object shadowedStatic(int net) { return PLAINS; }
}
"""
        Files.writeString(pkg.resolve("FqnAndWildcardRefuse.java"), fqnBadSrc, UTF_8)

        val out = typedPass.apply(proj)
        val byRule = out.refusals.map { it.ruleId }.toSet()
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_ADVANCEMENTS in byRule, "FQN Advancement must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_LOOT_TABLES in byRule, "FQN LootTable must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REMOVED_VANILLA in byRule, "FQN ItemElytra must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_FORGE_ENERGY in byRule, "FQN IEnergyStorage must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION in byRule, "FQN @Config must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT in byRule, "FQN RegistryEvent must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_FLUID_CAPABILITY in byRule, "FQN CapabilityFluidHandler must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_SOUND_EVENTS in byRule, "Wildcard SoundEvent/SoundEvents must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_NON_NULL_LIST in byRule, "Wildcard NonNullList must refuse")
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_OFFHAND in byRule, "Wildcard EnumHand.OFF_HAND must refuse")
        assertTrue(
            out.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_BIOME_CONSTANT && "[MISSING_TARGET_SDK]" in it.reason },
            "Unmapped static import Biomes.VOID must emit MISSING_TARGET_SDK refusal",
        )
        assertTrue(
            out.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_BIOME_CONSTANT && "[SHADOWED_OWNER]" in it.reason },
            "Shadowed static import Biomes.PLAINS must emit SHADOWED_OWNER refusal",
        )

        // Zero pre-refusal disk mutation across ALL project files
        assertEquals(goodSrc, Files.readString(pkg.resolve("GoodFile.java"), UTF_8))
        assertEquals(fqnBadSrc, Files.readString(pkg.resolve("FqnAndWildcardRefuse.java"), UTF_8))

        // ValidationPass must ALSO catch residual FQN and wildcard-imported 1.12.2 APIs directly!
        val valOut = valPass.apply(proj)
        assertTrue(valOut.refusals.size >= 8, "ValidationPass must catch residual FQN & wildcard 1.12.2 APIs, got: ${valOut.refusals}")
    }
}
