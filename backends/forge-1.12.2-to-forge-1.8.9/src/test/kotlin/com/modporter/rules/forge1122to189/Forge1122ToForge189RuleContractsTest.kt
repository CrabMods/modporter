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
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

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
                ClassSpec("net.minecraft.util.EnumHand"),
                ClassSpec("net.minecraft.util.EnumFacing"),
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
                ClassSpec("net.minecraft.init.Biomes", fields = listOf(Triple("PLAINS", "Lnet/minecraft/world/biome/Biome;", pubStat))),
                ClassSpec("net.minecraft.potion.Potion"),
                ClassSpec("net.minecraft.init.MobEffects", fields = listOf(Triple("SPEED", "Lnet/minecraft/potion/Potion;", pubStat))),
                ClassSpec("net.minecraft.enchantment.Enchantment"),
                ClassSpec("net.minecraft.init.Enchantments", fields = listOf(Triple("SHARPNESS", "Lnet/minecraft/enchantment/Enchantment;", pubStat))),
                ClassSpec("net.minecraft.world.IBlockAccess", isInterface = true),
                ClassSpec(
                    "net.minecraft.world.World",
                    interfaces = listOf("net.minecraft.world.IBlockAccess"),
                    methods = listOf(
                        Triple("spawnEntity", "(Lnet/minecraft/entity/Entity;)Z", pub),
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
                ClassSpec("net.minecraft.util.SoundEvent"),
                ClassSpec("net.minecraftforge.common.config.Config", isInterface = true),
                ClassSpec("net.minecraftforge.event.RegistryEvent"),
                ClassSpec("net.minecraftforge.energy.IEnergyStorage", isInterface = true),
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
    fun `class-renames table is strictly injective and free of anonymous or placeholder entries`() {
        val mappings = Forge1122BackportMappings.INSTANCE
        assertTrue(mappings.classRenames.size >= 200, "Expected verified injective class rename table")
        assertEquals(mappings.classRenames.size, mappings.classRenames.values.toSet().size, "Targets must be unique (injective)")
        val anonRe = Regex("""\$\d+(?:$|\$)""")
        assertTrue(mappings.classRenames.keys.none { anonRe.containsMatchIn(it) }, "No anonymous source classes")
        assertTrue(mappings.classRenames.values.none { anonRe.containsMatchIn(it) }, "No anonymous target classes")
        assertFalse("net.minecraft.client.gui.inventory.GuiEditStructure" in mappings.classRenames)
        assertEquals("net.minecraft.util.BlockPos", mappings.classRenames["net.minecraft.util.math.BlockPos"])
        assertEquals("net.minecraft.util.ChatComponentText", mappings.classRenames["net.minecraft.util.text.TextComponentString"])
    }

    @Test
    fun `gradle build pass rewrites FG3 and FG23 builds with reobfJar and UTF-8 and refuses kts`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val pass = Forge1122ToForge189GradleBuildPass(ctx)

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
minecraft {
    mappings channel: 'snapshot', version: '20171003-1.12'
}
dependencies {
    minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'
    implementation fg.deobf('com.example:lib:1.0')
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
        assertEquals(0, res.errorCount)
        val valRes = Forge1122ToForge189ValidationPass(ctx).apply(fg3Project)
        assertEquals(0, valRes.errorCount, "Validation refusals on rewritten build.gradle: ${valRes.refusals}")
        val build = Files.readString(fg3Project.resolve("build.gradle"), UTF_8)
        assertTrue("ForgeGradle:2.1-20211118.174922-42" in build)
        assertTrue("apply plugin: 'net.minecraftforge.gradle.forge'" in build)
        assertTrue("version = '1.8.9-11.15.1.2318-1.8.9'" in build)
        assertTrue("mappings = 'stable_22'" in build)
        assertTrue("jar.finalizedBy('reobfJar')" in build)
        assertTrue("options.encoding = 'UTF-8'" in build)
        assertFalse("net.minecraftforge:forge:1.12.2" in build)
        assertTrue("compile 'com.example:lib:1.0'" in build)

        val props = Files.readString(fg3Project.resolve("gradle.properties"), UTF_8)
        assertTrue("minecraft_version=1.8.9" in props)
        assertTrue("mappings_version=stable_22" in props)

        val wrapper = Files.readString(fg3Project.resolve("gradle/wrapper/gradle-wrapper.properties"), UTF_8)
        assertTrue("gradle-2.14-bin.zip" in wrapper)
        assertTrue(Forge1122ToForge189GradleBuildPass.GRADLE_214_SHA256 in wrapper)

        // Negative: build.gradle.kts must be explicitly refused
        val ktsProject = tmp.resolve("kts")
        Files.createDirectories(ktsProject)
        Files.writeString(ktsProject.resolve("build.gradle.kts"), "plugins { java }\n", UTF_8)
        val ktsRes = pass.apply(ktsProject)
        assertTrue(ktsRes.refusals.any { it.ruleId == Forge1122ToForge189GradleBuildPass.RULE_GRADLE_KTS_REFUSAL && "[UNSUPPORTED_LOADER_API]" in it.reason })
    }

    @Test
    fun `resource pass updates mcmod pack_format lang and AT and refuses 1122-only JSON data`(@TempDir tmp: Path) {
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

        // Negative: 1.12.2 JSON advancements, loot_tables, recipes explicitly refused
        val bad = tmp.resolve("res-bad")
        val badRes = bad.resolve("src/main/resources/assets/demo")
        Files.createDirectories(badRes.resolve("advancements"))
        Files.createDirectories(badRes.resolve("loot_tables"))
        Files.createDirectories(badRes.resolve("recipes"))
        Files.writeString(badRes.resolve("advancements/root.json"), "{}", UTF_8)
        Files.writeString(badRes.resolve("loot_tables/chest.json"), "{}", UTF_8)
        Files.writeString(badRes.resolve("recipes/gear.json"), "{}", UTF_8)

        val badOut = pass.apply(bad)
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_ADVANCEMENTS })
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_LOOT_TABLES })
        assertTrue(badOut.refusals.any { it.ruleId == Forge1122ToForge189ResourcePass.RULE_REFUSE_JSON_RECIPES })
    }

    @Test
    fun `typed api pass rewrites verified 1122 APIs and protects unrelated or colliding user symbols`(@TempDir tmp: Path) {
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
        // Unrelated user class with colliding method/field names + target simple-name collision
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
        assertTrue("net.minecraft.util.ChatComponentText" in demo, "Should qualify ChatComponentText due to same-package collision")
        assertTrue("EnumChatFormatting.GOLD" in demo)
        assertTrue("(stack != null)" in demo)
        assertTrue("stack.stackSize += 2" in demo)
        assertTrue("stack.stackSize -= 1" in demo)
        assertTrue("stack.stackSize = 3" in demo)
        assertTrue("entity.worldObj.spawnEntityInWorld(entity)" in demo)
        assertTrue("return stack.stackSize;" in demo)
        assertTrue("ItemStack empty = null;" in demo)
        assertTrue("IChunkProvider gen, IChunkProvider prov" in demo)
        assertFalse("EnumHand" in demo)

        val helper = Files.readString(pkg.resolve("UserHelper.java"), UTF_8)
        assertTrue("public static final int ROCK = 42;" in helper, "Unrelated user constant must stay untouched")
        assertTrue("public boolean isEmpty()" in helper, "Unrelated user method must stay untouched")
        assertTrue("public int getCount()" in helper, "Unrelated user method must stay untouched")
        assertTrue("public void sendMessage(String s)" in helper, "Unrelated user method must stay untouched")
        assertTrue("new net.minecraft.util.ChatComponentText(\"hi\")" in helper)
    }

    @Test
    fun `explicit fail-closed refusals block 19-112 only features and shadowed roots`(@TempDir tmp: Path) {
        val ctx = Forge1122BackportSdkContext(createSyntheticSdkPair(tmp))
        val typedPass = Forge1122ToForge189TypedApiPass(ctx)

        val proj = tmp.resolve("mod-refuse")
        val pkg = proj.resolve("src/main/java/com/example")
        Files.createDirectories(pkg)
        Files.writeString(
            pkg.resolve("UnsupportedMod.java"),
            """package com.example;

import net.minecraft.advancements.Advancement;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Biomes;
import net.minecraft.item.ItemElytra;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.storage.loot.LootTable;
import net.minecraftforge.common.config.Config;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.event.RegistryEvent;

public class UnsupportedMod extends Block {
    public UnsupportedMod() { super(null); }

    public boolean checkOffhand(EntityPlayer p) {
        return p.getHeldItemOffhand() != null || EnumHand.OFF_HAND != null;
    }

    public ItemStack badEmptyDeref() {
        return ItemStack.EMPTY.copy();
    }

    @Override
    public boolean onBlockActivated(World w, BlockPos p, IBlockState s, EntityPlayer pl,
                                    EnumHand hand, EnumFacing side, float hx, float hy, float hz) {
        return hand == EnumHand.MAIN_HAND;
    }

    public Object shadowedRoot(int net) {
        return Biomes.PLAINS;
    }
}
""",
            UTF_8,
        )

        val out = typedPass.apply(proj)
        val byRule = out.refusals.map { it.ruleId }.toSet()
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_ADVANCEMENTS in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_LOOT_TABLES in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_FORGE_ENERGY in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REMOVED_VANILLA in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_SOUND_EVENTS in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_REFUSE_OFFHAND in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_ITEMSTACK_EMPTY in byRule)
        assertTrue(Forge1122GameplayAndFmlRewriters.RULE_BLOCK_ACTIVATED in byRule)
        assertTrue(out.refusals.any { it.ruleId == Forge1122TypeAndMemberRewriters.RULE_BIOME_CONSTANT && "[SHADOWED_OWNER]" in it.reason })
    }
}
