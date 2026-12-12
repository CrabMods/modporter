package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

class ForgeGeneratedBlockPackTest {
    @TempDir lateinit var root: Path
    private val formats = ForgePackSurfaceReview.Formats(8, 9, 9, 10)
    private val source get() = root.toRealPath().resolve("project")
    private val main get() = source.resolve("src/main/resources")
    private val generated get() = source.resolve("src/generated/resources")
    private val meta get() = main.resolve("pack.mcmeta")
    private val build get() = source.resolve("build.gradle")
    private val state = "assets/basalt/blockstates/cube.json"
    private val loot = "data/basalt/loot_tables/blocks/cube.json"
    private val mesh = "assets/basalt/models/block/solid.json"
    private val classPath = "com/modporter/rules/forge1182to1192/ForgeGeneratedBlockPackTest.class"
    private val image = ByteArrayOutputStream().apply {
        ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), "png", this)
    }.toByteArray()

    private fun hash(bytes: ByteArray, algorithm: String = "SHA-256") =
        HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes))

    private fun input(format: Int = 8) {
        Files.createDirectories(main)
        Files.createDirectories(generated)
        Files.writeString(build, "plugins { id 'java' }\nsourceSets.main.resources { srcDir 'src/generated/resources' }\n")
        fun put(folder: Path, path: String, value: String) {
            val file = folder.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, value)
        }
        val metadata = """
            {
              "pack": {
                "_comment": "leave this \"pack_format\": 3 in the description",
                "pack_format": FORMAT,
                "description": "Lava tiles / 雪"
              }
            }
        """.trimIndent().replace("FORMAT", format.toString()).replace("\n", "\r\n")
        put(main, "pack.mcmeta", metadata)
        put(main, "META-INF/mods.toml", """
            modLoader="javafml"
            loaderVersion="[40,)"
            license="MIT"
            [[mods]]
            modId="basalt"
            version="1.0"
        """.trimIndent())
        put(main, mesh, """
            {"elements":[{"from":[1,0,1],"to":[15,16,15],
              "faces":{"east":{"texture":"#surface","uv":[1,0,15,16]}}}]}
        """.trimIndent())
        put(main, "assets/basalt/lang/en_us.json", """{"block.basalt.cube":"Cube"}""")
        val file = main.resolve("assets/basalt/textures/block/dark.png")
        Files.createDirectories(file.parent)
        Files.write(file, image)
        for (id in listOf("cube", "second")) {
            put(generated, "assets/basalt/blockstates/$id.json", """{"variants":{"":{"model":"basalt:block/$id"}}}""")
            put(generated, "assets/basalt/models/item/$id.json", """{"parent":"basalt:block/$id"}""")
            put(generated, "assets/basalt/models/block/$id.json", """
                {"parent":"basalt:block/solid","textures":{"surface":"basalt:block/dark","particle":"#surface"}}
            """.trimIndent())
            put(generated, "data/basalt/loot_tables/blocks/$id.json", """
                {"type":"minecraft:block","pools":[{"rolls":1.0,"bonus_rolls":0.0,
                  "entries":[{"type":"minecraft:item","name":"basalt:$id"}],
                  "conditions":[{"condition":"minecraft:survives_explosion"}]}]}
            """.trimIndent())
        }
    }

    private fun inventory(dir: Path) = Files.walk(dir).use { stream ->
        stream.filter { Files.isRegularFile(it) }.toList().associate {
            dir.relativize(it).joinToString("/") to Files.readAllBytes(it)
        }
    }

    private fun pin(release: (MutableMap<String, ByteArray>) -> Unit = {},
                    stage: (MutableMap<String, ByteArray>) -> Unit = {}): String {
        val entries = inventory(main) + inventory(generated) +
            mapOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\n\r\n".toByteArray())
        fun jar(old: Boolean, adjust: (MutableMap<String, ByteArray>) -> Unit): List<String> {
            val copy = entries.toMutableMap()
            if (old) copy[classPath] = requireNotNull(javaClass.getResourceAsStream("/$classPath")).use { it.readBytes() }
            adjust(copy)
            val path = Files.createTempFile(root.toRealPath(), if (old) "old" else "staged", ".jar")
            ZipOutputStream(Files.newOutputStream(path)).use { zip ->
                copy.forEach { (key, bytes) ->
                    zip.putNextEntry(ZipEntry(key))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            return listOf(hash(Files.readAllBytes(path)), path.toString())
        }
        return (jar(true, release) + jar(false, stage) + listOf(hash(Files.readAllBytes(build)), "-")).joinToString("\t")
    }

    private fun rejected(pin: String = pin(), versions: ForgePackSurfaceReview.Formats = formats) {
        val before = inventory(source).mapValues { hash(it.value) }
        val pass = ForgeGeneratedBlockPack(pin, versions)
        for (result in listOf(pass.preflight.analyze(source), pass.preflight.apply(source), pass.apply(source))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.acceptedMatches.isEmpty())
            assertEquals("forge-generated-block-typed-pack", result.refusals.single().ruleId)
        }
        assertEquals(before, inventory(source).mapValues { hash(it.value) })
    }

    private fun edit(path: Path, old: String, target: String) {
        val original = Files.readString(path)
        assertTrue(old in original)
        Files.writeString(path, original.replace(old, target))
    }

    @Test fun twoBlocksSharedGeometryAndNoCache() {
        input()
        val initial = Files.readString(meta)
        val other = inventory(source).mapValues { hash(it.value) } - GeneratedPackArtifacts.PATH
        val pass = ForgeGeneratedBlockPack(pin(), formats)
        assertEquals(0, pass.preflight.apply(source).errorCount)
        val preview = pass.analyze(source)
        assertEquals(1, preview.changeCount)
        assertEquals(initial, Files.readString(meta))
        val applied = pass.apply(source)
        assertEquals(preview, applied)
        assertEquals(4, applied.changes.single().line)
        assertEquals(initial.replace("\"pack_format\": 8,",
            "\"pack_format\": 9,\r\n    \"forge:resource_pack_format\": 9,\r\n    \"forge:data_pack_format\": 10,"),
            Files.readString(meta))
        assertEquals(other, inventory(source).mapValues { hash(it.value) } - GeneratedPackArtifacts.PATH)
        val stable = pass.apply(source)
        assertEquals(0, stable.errorCount)
        assertEquals(0, stable.changeCount)
    }

    @Test fun legacyAggregateAndNativeCharacterCache() {
        input(3)
        val rows = inventory(generated).map { (name, bytes) ->
            hash(bytes.toString(Charsets.UTF_8).toByteArray(Charsets.UTF_16LE), "SHA-1") + " " + name
        }
        Files.createDirectory(generated.resolve(".cache"))
        Files.writeString(generated.resolve(".cache/cache"), rows.joinToString("\n"))
        val pass = ForgeGeneratedBlockPack(pin(release = {
            val path = "META-INF/mods.toml"
            it[path] = it.getValue(path).decodeToString().replace("\n", "\r\n").toByteArray()
        }), formats)
        assertEquals(1, pass.apply(source).acceptedMatches.size)
    }

    @Test fun outcomeAfterAbortNeverPublishes() {
        input()
        val pass = ForgeGeneratedBlockPack(pin(), formats)
        val before = Files.readString(meta)
        val result = pass.apply(source, listOf(PassResult("source", emptyList(), errors = listOf("stop"))))
        assertTrue(result.changes.isEmpty() && result.notes.isNotEmpty())
        assertEquals(before, Files.readString(meta))
    }

    @Test fun stalePlanningSnapshot() {
        input()
        val proof = pin()
        val plan = GeneratedPackArtifacts.review(source, proof)
        edit(generated.resolve(loot), "1.0", "2.0")
        assertThrows(IllegalArgumentException::class.java) { GeneratedPackArtifacts.publish(source, proof, plan) }
        assertEquals(plan.before(), Files.readString(meta))
    }

    @Test fun exposedPack() {
        input()
        edit(main.resolve("META-INF/mods.toml"), "[[mods]]", "showAsResourcePack=true\n[[mods]]")
        rejected()
    }
    @Test fun foreignModel() {
        input()
        edit(generated.resolve(state), "basalt:block/cube", "other:block/cube")
        rejected()
    }
    @Test fun customGeometry() {
        input()
        edit(main.resolve(mesh), "\"elements\"", "\"loader\":\"other:custom\",\"elements\"")
        rejected()
    }
    @Test fun customDrop() {
        input()
        edit(generated.resolve(loot), "survives_explosion", "random_chance")
        rejected()
    }
    @Test fun staleCache() {
        input()
        Files.createDirectory(generated.resolve(".cache"))
        Files.writeString(generated.resolve(".cache/cache"), "0".repeat(40) + " $state\n")
        rejected()
    }
    @Test fun wrongParticle() {
        input()
        edit(generated.resolve("assets/basalt/models/block/cube.json"), "#surface", "#missing")
        rejected()
    }
    @Test fun duplicatePackFormat() {
        input()
        edit(meta, "\"pack_format\": 8,", "\"pack_format\": 8, \"pack_format\": 8,")
        rejected()
    }
    @Test fun suppliedOverride() {
        input()
        edit(meta, "\"description\":", "\"forge:data_pack_format\": 9, \"description\":")
        rejected()
    }
    @Test fun notImplicitLegacyTwo() { input(2); rejected() }
    @Test fun unownedRole() { input(); rejected(versions = formats.copy(oldData = 8)) }
    @Test fun missingPayload() { input(); rejected(pin(stage = { it.remove(state) })) }
    @Test fun extraReleasePayload() { input(); rejected(pin(release = { it["other/pack.mcmeta"] = byteArrayOf(1) })) }
    @Test fun aliasInRelease() { input(); rejected(pin(release = { it["Pack.mcmeta"] = it.getValue("pack.mcmeta") })) }
    @Test fun traversalInStage() { input(); rejected(pin(stage = { it["folder/../escaped"] = byteArrayOf(1) })) }
    @Test fun hiddenManifest() {
        input()
        rejected(pin(release = {
            it["META-INF/MANIFEST.MF"] = "Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n".toByteArray()
        }))
    }
    @Test fun generatedJava() {
        input()
        Files.createDirectories(source.resolve("src/generated/java"))
        rejected()
    }
    @Test fun rawSourceDrift() {
        input()
        val proof = pin()
        edit(generated.resolve(state), "cube", "second")
        rejected(proof)
    }
    @Test fun filteredBuild() {
        input()
        Files.writeString(build, Files.readString(build) + "processResources { exclude 'data/**' }\n")
        rejected()
    }
    @Test fun buildDigestDrift() {
        input()
        val proof = pin()
        Files.writeString(build, Files.readString(build) + "// unrelated\n")
        rejected(proof)
    }
    @Test fun duplicateMainGenerated() {
        input()
        Files.copy(meta, generated.resolve("pack.mcmeta"))
        rejected()
    }
    @Test fun corruptPin() { input(); rejected("0".repeat(64) + pin().drop(64)) }
    @Test fun blankProof() { input(); rejected("") }
}
