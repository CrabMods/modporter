package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1165ConfigPackageTest {
    @TempDir lateinit var root: Path
    private val profile = Forge1165ConfigPackage.profile
    private val project get() = root.resolve("project")
    private val folder get() = project.resolve("src/main/java/example")
    private val src get() = folder.resolve("Settings.java")
    private val entry get() = folder.resolve("Entry.java")
    private val resources get() = project.resolve("src/main/resources")
    private val descriptor get() = resources.resolve("META-INF/mods.toml")
    private val pack get() = resources.resolve("pack.mcmeta")
    private val language get() = resources.resolve("assets/config_owner/lang/en_us.json")
    private val rawPack = "{\r\n \"pack\" : {\"description\":\"6 before 8\", \"pack_format\" : 6 , \"_comment\":\"6\"} }\r\n"
    private val labels = """{"a":"A","b":"墨水"}"""
    private val metadata = """
        modLoader="javafml"
        loaderVersion="[35,)"
        license="MIT"
        [[mods]]
        modId="config_owner"
        version="1.0.0"
        displayName="Example"
        description='''
        Text, not a table: [[mods]]
        '''
    """.trimIndent()
    private val config = """
        package example;
        import org.apache.commons.lang3.tuple.Pair;
        import net.minecraftforge.common.ForgeConfigSpec;
        public class Settings {
            public static final ForgeConfigSpec LOCAL, SHARED;
            static {
                final Pair<Section, ForgeConfigSpec> a = new ForgeConfigSpec.Builder().configure(Section::new);
                final Pair<Section, ForgeConfigSpec> b = new ForgeConfigSpec.Builder().configure(Section::new);
                LOCAL = a.getRight();
                SHARED = b.getRight();
            }
            public static class Section {
                public final ForgeConfigSpec.BooleanValue enabled;
                public Section(ForgeConfigSpec.Builder b) {
                    this.enabled = b.comment("").define("enabled", true);
                }
            }
        }
    """.trimIndent()
    private val local = "ModLoadingContext.get().registerConfig(Type.CLIENT, Settings.LOCAL);"
    private val shared = "ModLoadingContext.get().registerConfig(Type.SERVER, Settings.SHARED);"
    private val hook = """
        package example;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.ModLoadingContext;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.fml.config.ModConfig;
        import net.minecraftforge.fml.config.ModConfig.Type;
        @Mod(Entry.ID)
        public class Entry {
            public static final String ID = "config_owner";
            public static int calls;
            public Entry() {
                $local
                $shared
                FMLJavaModLoadingContext.get().getModEventBus().addListener(this::update);
            }
            private void update(ModConfig.ModConfigEvent evt) {
                if (evt.getConfig().getModId().equals(ID)) { calls++; }
            }
        }
    """.trimIndent()

    private fun inputs(): List<String> {
        val names = listOf("old", "target", "oldBus", "targetBus", "targetForge", "targetLanguage",
            "oldCore", "newCore", "oldLang", "newLang", "oldGuava", "newGuava")
        val supplied = names.map { System.getProperty("modporter.modBus.$it") }
        assumeTrue(supplied.all { it != null }, "Ordered original Forge, EventBus, language and config components required")
        return supplied.map { requireNotNull(it) }
    }
    private fun run(preview: Boolean = false, markers: List<String> = inputs(), mode: String = profile) =
        MigrationEngine.run(project, MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
        ), allowExperimental = true), PipelineOptions(
            offline = true, routeRuleInputs = Files.writeString(root.resolve("routes"),
                (listOf(mode) + markers + "").joinToString("\n"))
        ), dryRun = preview)

    private fun install() {
        for (dir in listOf(folder, descriptor.parent, language.parent)) Files.createDirectories(dir)
        Files.writeString(entry, hook)
        Files.writeString(src, config)
        Files.writeString(pack, rawPack)
        Files.writeString(language, labels)
        Files.writeString(descriptor, metadata)
    }

    private fun snapshot() = Files.walk(project).use { paths ->
        paths.filter { Files.isRegularFile(it) }.toList().associateWith { Files.readString(it) }
    }

    private fun refuse(mode: String = profile, markers: List<String> = inputs()) {
        val expected = snapshot()
        val result = run(markers = markers, mode = mode)
        assertEquals(0, result.totalChanges, expected.toString())
        assertTrue(result.totalErrors + result.totalSkipped > 0)
        assertEquals(expected, snapshot())
        assertTrue(result.passResults.flatMap { it.acceptedMatches }.isEmpty())
    }

    @Test fun bothRegistrationsBindToTheActualStockOutputsAndPhysicalDescriptor() {
        install()
        val original = snapshot()
        val preview = run(true)
        assertEquals(original, snapshot())
        val result = run()
        assertEquals(preview.passResults.flatMap { it.changes }, result.passResults.flatMap { it.changes })
        assertEquals(3, result.totalChanges)
        assertEquals(0, result.totalErrors + result.totalSkipped)
        val outcomes = result.passResults.flatMap { it.ruleOutcomes() }.filter { it.changes != 0 }
        assertEquals(setOf(profile, Forge1165ConfigPackage.rule), outcomes.map { it.ruleId }.toSet())
        assertTrue(outcomes.all { it.registered && it.changes == it.accepted && it.refused + it.fallbacks == 0 })
        assertEquals(rawPack.replace(": 6 ,", ": 8 ,"), Files.readString(pack))
        assertEquals(metadata, Files.readString(descriptor))
        assertEquals(labels, Files.readString(language))
        assertEquals(hook.replace("ModConfig.ModConfigEvent", "net.minecraftforge.fml.event.config.ModConfigEvent"),
            Files.readString(entry))
        assertTrue(Files.readString(src).contains("Section(__mpConfigBuilder, \"No comment\")"))
        val migrated = snapshot()
        val second = run()
        assertEquals(0, second.totalChanges + second.totalErrors + second.totalSkipped)
        assertEquals(migrated, snapshot())
    }

    @Test fun literalIdentityAndBothLoaderVersionsAreMandatory() {
        install()
        for (variant in listOf(
            metadata.replace("config_owner", "config_peer"),
            metadata.replace("javafml", "lowcodefml"),
            metadata.replace("[35,)", "[37,)"),
            metadata.replace("[35,)", "[35,40)"),
            metadata.replace("license=\"MIT\"", ""),
            metadata.replace("[[mods]]", "[[mods]]\nmodId=\"duplicate\""),
            metadata.replace("version=\"1.0.0\"", "version=\"\\u0031\""),
            metadata + "\n[[mods]]\nmodId=\"other\"",
            metadata + "\n[[dependencies.config_owner]]",
            metadata.dropLast(1)
        )) {
            Files.writeString(descriptor, variant)
            refuse()
        }
        Files.writeString(descriptor, metadata.replace("[35,)", "[36,41)").replace("\n", "\r\n"))
        val accepted = run()
        assertEquals(3, accepted.totalChanges)
        assertEquals(0, accepted.totalErrors + accepted.totalSkipped)
    }

    @Test fun neitherOwnerNamesNorAliasesOrUnrelatedRootsCanStandInForNativeCalls() {
        install()
        for (source in listOf(
            hook.replace("config_owner", "config_peer"),
            hook.replace(local, ""),
            hook.replace(local, "$local $local"),
            hook.replace("Type.CLIENT", "Type.SERVER"),
            hook.replace("Settings.LOCAL", "Settings.SHARED"),
            hook.replace(local, local.replace("Settings.LOCAL", "Settings.LOCAL, \"custom.toml\"")),
            hook.replace(local, "ModLoadingContext c = ModLoadingContext.get(); c.registerConfig(Type.CLIENT, Settings.LOCAL);"),
            hook.replace(local, "if (true) $local"),
            hook.replace(local, local.replace("Settings.LOCAL", "((Settings) null).LOCAL")),
            hook.replace(local, local.replace("Type.CLIENT", "((Type) null).CLIENT"))
        )) {
            Files.writeString(entry, source)
            refuse()
        }
        Files.writeString(entry, hook)
        for (decl in listOf(
            config.replace("b.getRight()", "a.getRight()"),
            config.replace("a.getRight()", "a.getValue()"),
            config.replace("static final ForgeConfigSpec", "static ForgeConfigSpec")
        )) {
            Files.writeString(src, decl)
            refuse()
        }
    }

    @Test fun duplicateDecodedKeysAndMixedAssetsNeverLeakAnyPartOfThePackage() {
        install()
        val escaped = "\\" + "u0061"
        for (bad in listOf("""{"a":"A","a":"B"}""", """{"a":"A","$escaped":"B"}""",
            """{"a":false}""", """{"a":"B",}""", """{"a":"B"} {}""")) {
            Files.writeString(language, bad)
            refuse()
        }
        Files.writeString(language, labels)
        for (bad in listOf(rawPack.replace(": 6 ,", ": 7 ,"), rawPack.replace(": 6 ,", ": 8 ,"),
            rawPack.replace(": 6 ,", ": 6 ,\"pack_format\":6,"), rawPack.replace(": 6 ,", ": 6.0 ,"))) {
            Files.writeString(pack, bad)
            refuse()
        }
        Files.writeString(pack, rawPack)
        for (extra in listOf("META-INF/accesstransformer.cfg", "META-INF/coremods.json",
            "assets/peer/lang/en_us.json", "assets/config_owner/textures/icon.png")) {
            val path = resources.resolve(extra)
            Files.createDirectories(path.parent)
            Files.writeString(path, labels)
            refuse()
            Files.delete(path)
        }
    }

    @Test fun thePriorProfileRemainsNarrowAndAChangedManifestCannotReuseAPlan() {
        install()
        refuse(Forge1165ConfigListenerPass.declarationsProfile)
        refuse(markers = inputs().dropLast(1))
        val bundle = Forge1165ConfigPackage.read(project)
        Files.writeString(descriptor, metadata.replace("Example", "Edited"))
        assertThrows(IllegalArgumentException::class.java) { bundle.verify(false) }
        Files.writeString(descriptor, metadata)
        Files.writeString(language, labels.replace("墨水", "紙"))
        assertThrows(IllegalArgumentException::class.java) { bundle.verify(false) }
        Files.writeString(language, labels)
        Files.writeString(pack, rawPack.replace(": 6 ,", ": 8 ,"))
        assertThrows(IllegalArgumentException::class.java) { bundle.verify(false) }
        bundle.verify(true)
    }
}
