package com.modporter.rules.forge1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.platforms.PlatformCoordinate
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
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Forge1201ToForge1192BidirectionalContractsTest {
    @TempDir lateinit var temp: Path

    private val parser = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1),
    )

    @Test fun `rewrites all paired 1_20_1 to 1_19_2 reverse contracts cleanly with verified SDK`() {
        val sdkCtx = Forge1201BackportSdkContext(buildSdkPair(temp.resolve("sdk-match"), includeTargets = true))
        val file = temp.resolve("PairedBackport.java")
        val src = """
            package test;

            import net.minecraft.client.resources.model.AtlasSet;
            import net.minecraft.client.telemetry.ClientTelemetryManager;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraftforge.common.extensions.IForgeTransformation;
            import org.joml.Matrix3f;
            import org.joml.Matrix4f;
            import org.joml.Quaternionf;
            import org.joml.Vector3d;
            import org.joml.Vector3f;
            import org.joml.Vector4f;

            public class PairedBackport implements IForgeTransformation {
                public Matrix3f m3;
                public Matrix4f m4;
                public Quaternionf q;
                public Vector3d v3d;
                public Vector3f v3f;
                public Vector4f v4f;
                public ClientTelemetryManager telemetry;
                public AtlasSet atlas;
                public ItemDisplayContext mode = ItemDisplayContext.GUI;
            }
        """.trimIndent()

        val out = Forge1201TypeAndMemberRewriters.rewrite(file, parser.parse(src).result.orElseThrow(), sdkCtx)
        assertTrue(out.refusals.isEmpty(), "Unexpected refusals: ${out.refusals}")
        val updated = assertNotNull(out.updatedSource)
        assertTrue("import com.mojang.math.Matrix3f;" in updated, updated)
        assertTrue("import com.mojang.math.Matrix4f;" in updated, updated)
        assertTrue("import com.mojang.math.Quaternion;" in updated, updated)
        assertTrue("import com.mojang.math.Vector3d;" in updated, updated)
        assertTrue("import com.mojang.math.Vector3f;" in updated, updated)
        assertTrue("import com.mojang.math.Vector4f;" in updated, updated)
        assertTrue("import net.minecraft.client.ClientTelemetryManager;" in updated, updated)
        assertTrue("import net.minecraft.client.renderer.texture.AtlasSet;" in updated, updated)
        assertTrue("import net.minecraftforge.client.extensions.IForgeTransformation;" in updated, updated)
        assertTrue("import net.minecraft.client.renderer.block.model.ItemTransforms;" in updated, updated)
        assertTrue("public Quaternion q;" in updated, updated)
        assertTrue("public ItemTransforms.TransformType mode = ItemTransforms.TransformType.GUI;" in updated, updated)
        assertFalse("org.joml." in updated, updated)
        assertFalse("ItemDisplayContext" in updated, updated)
    }

    @Test fun `leaves unrelated user symbols untouched and emits structured RuleRefusal on missing target or shadowed owner`() {
        val sdkWithTargets = Forge1201BackportSdkContext(buildSdkPair(temp.resolve("sdk-unrelated"), includeTargets = true))
        val unrelatedFile = temp.resolve("Unrelated.java")
        val unrelatedSrc = """
            package test;

            import com.example.custom.AtlasSet;
            import com.example.custom.ClientTelemetryManager;
            import com.example.custom.IForgeTransformation;
            import com.example.custom.ItemDisplayContext;

            public class Unrelated implements IForgeTransformation {
                public AtlasSet atlas;
                public ClientTelemetryManager telemetry;
                public ItemDisplayContext mode;
            }
        """.trimIndent()
        val unrelatedOut = Forge1201TypeAndMemberRewriters.rewrite(
            unrelatedFile,
            parser.parse(unrelatedSrc).result.orElseThrow(),
            sdkWithTargets,
        )
        assertTrue(unrelatedOut.changes.isEmpty())
        assertTrue(unrelatedOut.refusals.isEmpty())
        assertNull(unrelatedOut.updatedSource)

        // Shadowed top-level owner emits explicit RuleRefusal
        val shadowedSrc = """
            package test;
            import net.minecraft.client.resources.model.AtlasSet;
            public class AtlasSet {
                public static AtlasSet INSTANCE = new AtlasSet();
            }
        """.trimIndent()
        val shadowedOut = Forge1201TypeAndMemberRewriters.rewrite(
            temp.resolve("AtlasSet.java"),
            parser.parse(shadowedSrc).result.orElseThrow(),
            sdkWithTargets,
        )
        assertTrue(shadowedOut.refusals.any { "shadowed" in it.reason.lowercase() }, shadowedOut.refusals.toString())
        assertNull(shadowedOut.updatedSource)

        // Missing target SDK class emits explicit RuleRefusal
        val sdkMissing = Forge1201BackportSdkContext(buildSdkPair(temp.resolve("sdk-missing"), includeTargets = false))
        val missingSrc = """
            package test;
            import net.minecraft.client.telemetry.ClientTelemetryManager;
            import net.minecraftforge.common.extensions.IForgeTransformation;
            public class MissingTargets implements IForgeTransformation {
                public ClientTelemetryManager telemetry;
            }
        """.trimIndent()
        val missingOut = Forge1201TypeAndMemberRewriters.rewrite(
            temp.resolve("MissingTargets.java"),
            parser.parse(missingSrc).result.orElseThrow(),
            sdkMissing,
        )
        assertTrue(missingOut.refusals.any { "ClientTelemetryManager" in it.reason }, missingOut.refusals.toString())
        assertTrue(missingOut.refusals.any { "IForgeTransformation" in it.reason }, missingOut.refusals.toString())
        assertNull(missingOut.updatedSource)
    }

    private fun buildSdkPair(dir: Path, includeTargets: Boolean): SdkPair {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.20.1"),
            dir.resolve("forge-1.20.1.jar"),
            mapOf(
                "org/joml/Matrix3f.java" to "package org.joml; public class Matrix3f {}",
                "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
                "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf {}",
                "org/joml/Vector3d.java" to "package org.joml; public class Vector3d {}",
                "org/joml/Vector3f.java" to "package org.joml; public class Vector3f {}",
                "org/joml/Vector4f.java" to "package org.joml; public class Vector4f {}",
                "net/minecraft/client/telemetry/ClientTelemetryManager.java" to "package net.minecraft.client.telemetry; public class ClientTelemetryManager {}",
                "net/minecraft/client/resources/model/AtlasSet.java" to "package net.minecraft.client.resources.model; public class AtlasSet {}",
                "net/minecraftforge/common/extensions/IForgeTransformation.java" to "package net.minecraftforge.common.extensions; public interface IForgeTransformation {}",
                "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { GUI }",
            ),
        )
        val dstSources = linkedMapOf(
            "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
        )
        if (includeTargets) {
            dstSources["com/mojang/math/Matrix3f.java"] = "package com.mojang.math; public class Matrix3f {}"
            dstSources["com/mojang/math/Matrix4f.java"] = "package com.mojang.math; public class Matrix4f {}"
            dstSources["com/mojang/math/Quaternion.java"] = "package com.mojang.math; public class Quaternion {}"
            dstSources["com/mojang/math/Vector3d.java"] = "package com.mojang.math; public class Vector3d {}"
            dstSources["com/mojang/math/Vector3f.java"] = "package com.mojang.math; public class Vector3f {}"
            dstSources["com/mojang/math/Vector4f.java"] = "package com.mojang.math; public class Vector4f {}"
            dstSources["net/minecraft/client/ClientTelemetryManager.java"] = "package net.minecraft.client; public class ClientTelemetryManager {}"
            dstSources["net/minecraft/client/renderer/texture/AtlasSet.java"] = "package net.minecraft.client.renderer.texture; public class AtlasSet {}"
            dstSources["net/minecraftforge/client/extensions/IForgeTransformation.java"] = "package net.minecraftforge.client.extensions; public interface IForgeTransformation {}"
            dstSources["net/minecraft/client/renderer/block/model/ItemTransforms.java"] = "package net.minecraft.client.renderer.block.model; public class ItemTransforms { public enum TransformType { GUI } }"
        }
        val dstJar = compileStubJar(dir.resolve("dst-1.19.2"), dir.resolve("forge-1.19.2.jar"), dstSources)
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.20.1-to-forge-1.19.2",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.20.1"), PlatformCoordinate("forge", "1.19.2"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        return requireNotNull(SdkPair.resolve(lock, ctx))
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
