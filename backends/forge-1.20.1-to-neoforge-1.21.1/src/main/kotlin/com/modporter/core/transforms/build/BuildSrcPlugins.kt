package com.modporter.core.transforms.build

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * A multi-project build that applies its loader plugin by id from convention code puts the plugin
 * on the `buildSrc` classpath instead of a `plugins { id(...) version ... }` block. There
 * ForgeGradle (`net.minecraftforge.gradle:ForgeGradle`) becomes ModDevGradle
 * (`net.neoforged:moddev-gradle`, the artifact behind plugin id `net.neoforged.moddev`), served by
 * the NeoForged maven; MixinGradle goes, because NeoForge reads mixin configs from the mod's
 * metadata and Mojang names need no refmap.
 */
internal object BuildSrcPlugins {
    const val MODDEV_VERSION = "2.0.140"
    private const val NEOFORGED_MAVEN = "https://maven.neoforged.net/releases"
    private val forgeGradle = Regex("""(["'])net\.minecraftforge\.gradle:ForgeGradle:[^"']+\1""")
    private val mixinGradle = Regex("""(?m)^[ \t]*(?:implementation|api|classpath)\s*\(?\s*["']org\.spongepowered:mixingradle:[^"']+["']\s*\)?[ \t]*\r?\n""")

    internal fun candidateBuildFiles(projectDir: Path): List<Path> =
        listOf("build.gradle.kts", "build.gradle")
            .map { projectDir.resolve("buildSrc").resolve(it).toAbsolutePath().normalize() }

    fun migrate(projectDir: Path, dryRun: Boolean, ownershipRoot: Path = projectDir): List<Change> {
        val normalizedRoot = ownershipRoot.toAbsolutePath().normalize()
        val canonicalRoot = runCatching { normalizedRoot.toRealPath() }.getOrNull()
        val changes = mutableListOf<Change>()
        for (file in candidateBuildFiles(projectDir)) {
            val buildSrcDir = projectDir.resolve("buildSrc").toAbsolutePath().normalize()
            if (!Files.exists(buildSrcDir, LinkOption.NOFOLLOW_LINKS) && !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) continue
            val validationErrors = mutableListOf<String>()
            BuildSystemPass.validateManagedBuildPath(file, normalizedRoot, canonicalRoot, validationErrors)
            if (validationErrors.isNotEmpty()) {
                throw IllegalStateException(validationErrors.first())
            }
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue
            val name = file.fileName.toString()
            val original = file.readText()
            var text = forgeGradle.replace(original) { "${it.groupValues[1]}net.neoforged:moddev-gradle:$MODDEV_VERSION${it.groupValues[1]}" }
            text = mixinGradle.replace(text, "")
            if (text.contains("net.neoforged:moddev-gradle") && !text.contains(NEOFORGED_MAVEN)) {
                val repositories = Regex("""(?m)^repositories\s*\{[ \t]*\r?\n""").find(text)
                if (repositories != null) {
                    val newline = if (text.contains("\r\n")) "\r\n" else "\n"
                    val repository = if (name.endsWith(".kts")) {
                        "    maven {${newline}        name = \"NeoForged\"${newline}        url = uri(\"$NEOFORGED_MAVEN\")${newline}    }$newline"
                    } else {
                        "    maven {${newline}        name = 'NeoForged'${newline}        url = '$NEOFORGED_MAVEN'${newline}    }$newline"
                    }
                    text = text.substring(0, repositories.range.last + 1) + repository + text.substring(repositories.range.last + 1)
                }
            }
            if (text == original) continue
            changes += Change(file, 0, "buildSrc puts ModDevGradle instead of ForgeGradle/MixinGradle on the plugin classpath",
                "net.minecraftforge.gradle:ForgeGradle / org.spongepowered:mixingradle", "net.neoforged:moddev-gradle:$MODDEV_VERSION",
                Confidence.HIGH, "build-buildsrc-moddev")
            if (!dryRun) BuildSystemPass.writeOwnedBuildFileText(file, text, ownershipRoot)
        }
        return changes
    }
}
