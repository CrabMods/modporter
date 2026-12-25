package com.modporter.rules.forge1192to1201

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1192ToForge1201BidirectionalContractsTest {
    @TempDir lateinit var temp: Path

    @Test fun `rewrites all paired 1_19_2 to 1_20_1 math, telemetry, atlas, and display context contracts`() {
        val sdkLock = buildSdkLock(temp.resolve("sdk-match"), includeTargets = true)
        val modDir = createProject(
            temp.resolve("match-mod"),
            mapOf(
                "com/example/bi/PairedTypes.java" to """
                    package com.example.bi;

                    import com.mojang.math.Matrix3f;
                    import com.mojang.math.Matrix4f;
                    import com.mojang.math.Quaternion;
                    import com.mojang.math.Vector3d;
                    import com.mojang.math.Vector3f;
                    import com.mojang.math.Vector4f;
                    import net.minecraft.client.ClientTelemetryManager;
                    import net.minecraft.client.renderer.block.model.ItemTransforms;
                    import net.minecraft.client.renderer.texture.AtlasSet;

                    public class PairedTypes {
                        public Matrix3f m3;
                        public Matrix4f m4;
                        public Quaternion q;
                        public Vector3d v3d;
                        public Vector3f v3f;
                        public Vector4f v4f;
                        public ClientTelemetryManager telemetry;
                        public AtlasSet atlas;
                        public ItemTransforms.TransformType mode = ItemTransforms.TransformType.GUI;
                    }
                """.trimIndent(),
            ),
        )

        val result = runMigration(modDir, sdkLock)
        assertEquals(0, result.totalErrors, "Unexpected errors: ${result.passResults.flatMap { it.errors }}")
        val ported = modDir.resolve("src/main/java/com/example/bi/PairedTypes.java").readText()
        assertTrue("import org.joml.Matrix3f;" in ported, ported)
        assertTrue("import org.joml.Matrix4f;" in ported, ported)
        assertTrue("import org.joml.Quaternionf;" in ported, ported)
        assertTrue("import org.joml.Vector3d;" in ported, ported)
        assertTrue("import org.joml.Vector3f;" in ported, ported)
        assertTrue("import org.joml.Vector4f;" in ported, ported)
        assertTrue("import net.minecraft.client.telemetry.ClientTelemetryManager;" in ported, ported)
        assertTrue("import net.minecraft.client.resources.model.AtlasSet;" in ported, ported)
        assertTrue("import net.minecraft.world.item.ItemDisplayContext;" in ported, ported)
        assertTrue("public Quaternionf q;" in ported, ported)
        assertTrue("public ItemDisplayContext mode = ItemDisplayContext.GUI;" in ported, ported)
        assertFalse("com.mojang.math.Matrix4f" in ported, ported)
        assertFalse("com.mojang.math.Quaternion" in ported, ported)
        assertFalse("net.minecraft.client.renderer.texture.AtlasSet" in ported, ported)
    }

    @Test fun `leaves unrelated user symbols untouched and withholds rewrites when target SDK omits targets or owner is shadowed`() {
        val sdkWithTargets = buildSdkLock(temp.resolve("sdk-unrelated"), includeTargets = true)
        val unrelatedDir = createProject(
            temp.resolve("unrelated-mod"),
            mapOf(
                "com/example/custom/AtlasSet.java" to "package com.example.custom; public class AtlasSet {}",
                "com/example/custom/ClientTelemetryManager.java" to "package com.example.custom; public class ClientTelemetryManager {}",
                "com/example/custom/Matrix4f.java" to "package com.example.custom; public class Matrix4f {}",
                "com/example/custom/Quaternion.java" to "package com.example.custom; public class Quaternion {}",
                "com/example/use/UnrelatedUse.java" to """
                    package com.example.use;

                    import com.example.custom.AtlasSet;
                    import com.example.custom.ClientTelemetryManager;
                    import com.example.custom.Matrix4f;
                    import com.example.custom.Quaternion;

                    public class UnrelatedUse {
                        public AtlasSet atlas;
                        public ClientTelemetryManager telemetry;
                        public Matrix4f m4;
                        public Quaternion q;
                    }
                """.trimIndent(),
                "com/example/shadow/ShadowedAtlas.java" to """
                    package com.example.shadow;

                    import net.minecraft.client.renderer.texture.AtlasSet;

                    public class ShadowedAtlas {
                        public static class AtlasSet { public static final int TAG = 1; }
                        public int v = AtlasSet.TAG;
                    }
                """.trimIndent(),
            ),
        )

        val unrelatedRes = runMigration(unrelatedDir, sdkWithTargets)
        assertEquals(0, unrelatedRes.totalErrors, "Unexpected errors: ${unrelatedRes.passResults.flatMap { it.errors }}")
        val unrelated = unrelatedDir.resolve("src/main/java/com/example/use/UnrelatedUse.java").readText()
        assertTrue("import com.example.custom.AtlasSet;" in unrelated, unrelated)
        assertTrue("import com.example.custom.ClientTelemetryManager;" in unrelated, unrelated)
        assertTrue("import com.example.custom.Matrix4f;" in unrelated, unrelated)
        assertTrue("import com.example.custom.Quaternion;" in unrelated, unrelated)
        assertFalse("org.joml." in unrelated, unrelated)
        assertFalse("Quaternionf" in unrelated, unrelated)

        val shadowed = unrelatedDir.resolve("src/main/java/com/example/shadow/ShadowedAtlas.java").readText()
        assertTrue("public static class AtlasSet" in shadowed, shadowed)
        assertTrue("AtlasSet.TAG" in shadowed, shadowed)
        assertFalse("net.minecraft.client.resources.model.AtlasSet" in shadowed, shadowed)

        val sdkMissing = buildSdkLock(temp.resolve("sdk-missing"), includeTargets = false)
        val missingDir = createProject(
            temp.resolve("missing-mod"),
            mapOf(
                "com/example/missing/MissingPaired.java" to """
                    package com.example.missing;

                    import com.mojang.math.Quaternion;
                    import net.minecraft.client.ClientTelemetryManager;
                    import net.minecraft.client.renderer.texture.AtlasSet;

                    public class MissingPaired {
                        public Quaternion q;
                        public ClientTelemetryManager telemetry;
                        public AtlasSet atlas;
                    }
                """.trimIndent(),
            ),
        )
        runMigration(missingDir, sdkMissing)
        val missingText = missingDir.resolve("src/main/java/com/example/missing/MissingPaired.java").readText()
        assertTrue("import com.mojang.math.Quaternion;" in missingText, missingText)
        assertTrue("import net.minecraft.client.ClientTelemetryManager;" in missingText, missingText)
        assertTrue("import net.minecraft.client.renderer.texture.AtlasSet;" in missingText, missingText)
        assertFalse("org.joml.Quaternionf" in missingText, missingText)
        assertFalse("net.minecraft.client.telemetry.ClientTelemetryManager" in missingText, missingText)
        assertFalse("net.minecraft.client.resources.model.AtlasSet" in missingText, missingText)
    }

    private fun runMigration(modDir: Path, sdkLock: Path) = run {
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.19.2"), PlatformCoordinate("forge", "1.20.1"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        val sdkPair = SdkPair.resolve(sdkLock, ctx)
        MigrationEngine.run(modDir, ctx, PipelineOptions(offline = true, sdkPair = sdkPair), dryRun = false)
    }

    private fun createProject(dir: Path, javaSources: Map<String, String>): Path {
        dir.createDirectories()
        dir.resolve("build.gradle").writeText(
            """
            plugins { id 'net.minecraftforge.gradle' version '5.1.+' }
            minecraft { mappings channel: 'official', version: '1.19.2' }
            dependencies { minecraft 'net.minecraftforge:forge:1.19.2-43.5.0' }
            """.trimIndent(),
        )
        val metaInf = dir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[43,)"
            [[mods]]
            modId="bicontract"
            version="1.0.0"
            """.trimIndent(),
        )
        dir.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"description":"bi","pack_format":9}}""")
        for ((rel, body) in javaSources) {
            val file = dir.resolve("src/main/java/$rel")
            file.parent.createDirectories()
            file.writeText(body)
        }
        return dir
    }

    private fun buildSdkLock(dir: Path, includeTargets: Boolean): Path {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.19.2"),
            dir.resolve("forge-1.19.2.jar"),
            mapOf(
                "com/mojang/math/Matrix3f.java" to "package com.mojang.math; public class Matrix3f {}",
                "com/mojang/math/Matrix4f.java" to "package com.mojang.math; public class Matrix4f {}",
                "com/mojang/math/Quaternion.java" to "package com.mojang.math; public class Quaternion {}",
                "com/mojang/math/Vector3d.java" to "package com.mojang.math; public class Vector3d {}",
                "com/mojang/math/Vector3f.java" to "package com.mojang.math; public class Vector3f {}",
                "com/mojang/math/Vector4f.java" to "package com.mojang.math; public class Vector4f {}",
                "net/minecraft/client/ClientTelemetryManager.java" to "package net.minecraft.client; public class ClientTelemetryManager {}",
                "net/minecraft/client/renderer/texture/AtlasSet.java" to "package net.minecraft.client.renderer.texture; public class AtlasSet {}",
                "net/minecraft/client/renderer/block/model/ItemTransforms.java" to "package net.minecraft.client.renderer.block.model; public class ItemTransforms { public enum TransformType { GUI } }",
            ),
        )
        val dstSources = linkedMapOf(
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
        )
        if (includeTargets) {
            dstSources["org/joml/Matrix3f.java"] = "package org.joml; public class Matrix3f {}"
            dstSources["org/joml/Matrix4f.java"] = "package org.joml; public class Matrix4f {}"
            dstSources["org/joml/Quaternionf.java"] = "package org.joml; public class Quaternionf {}"
            dstSources["org/joml/Vector3d.java"] = "package org.joml; public class Vector3d {}"
            dstSources["org/joml/Vector3f.java"] = "package org.joml; public class Vector3f {}"
            dstSources["org/joml/Vector4f.java"] = "package org.joml; public class Vector4f {}"
            dstSources["net/minecraft/client/telemetry/ClientTelemetryManager.java"] = "package net.minecraft.client.telemetry; public class ClientTelemetryManager {}"
            dstSources["net/minecraft/client/resources/model/AtlasSet.java"] = "package net.minecraft.client.resources.model; public class AtlasSet {}"
            dstSources["net/minecraft/world/item/ItemDisplayContext.java"] = "package net.minecraft.world.item; public enum ItemDisplayContext { GUI }"
        }
        val dstJar = compileStubJar(dir.resolve("dst-1.20.1"), dir.resolve("forge-1.20.1.jar"), dstSources)
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.19.2-to-forge-1.20.1",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        return lock
    }

    private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
        val classesDir = srcRoot.resolve("classes").createDirectories()
        val javaFiles = sources.map { (rel, body) ->
            val p = srcRoot.resolve("src/$rel")
            p.parent.createDirectories()
            p.writeText(body)
            p
        }
        val javac = ToolProvider.getSystemJavaCompiler()
        val fm = javac.getStandardFileManager(null, null, null)
        val ok = javac.getTask(null, fm, null, listOf("-d", classesDir.toString()), null, fm.getJavaFileObjectsFromPaths(javaFiles)).call()
        fm.close()
        assertTrue(ok, "Synthetic SDK stub compilation failed for $outJar")
        JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                    jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                    jar.write(Files.readAllBytes(cls))
                    jar.closeEntry()
                }
            }
        }
        return outJar
    }

    private fun sha256(path: Path): String =
        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
            .joinToString("") { "%02x".format(it) }
}
