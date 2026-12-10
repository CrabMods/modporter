package com.modporter.rules.forge189to1122

import com.github.javaparser.ast.CompilationUnit
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Restricts scaffold generation to authored flat Forge Java/resource workspaces with no build scripts. */
internal object Forge189LegacyRuntimeLayout {
    fun accepts(project: Path, units: List<CompilationUnit>): Boolean {
        if (!Files.isDirectory(project.resolve("java"), NOFOLLOW_LINKS) ||
            !Files.isDirectory(project.resolve("resources"), NOFOLLOW_LINKS) ||
            !Files.isRegularFile(project.resolve("resources/mcmod.info"), NOFOLLOW_LINKS) ||
            listOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "pom.xml", "src", "gradlew")
                .any { Files.exists(project.resolve(it), NOFOLLOW_LINKS) }) return false
        val authored = units.mapNotNull { it.packageDeclaration.orElse(null)?.nameAsString }.toSet()
        if (authored.isEmpty() || units.any { !it.packageDeclaration.isPresent }) return false
        val native = listOf("java.", "javax.", "net.minecraft.", "net.minecraftforge.",
            "com.google.common.", "io.netty.", "org.lwjgl.", "org.apache.logging.log4j.")
        return units.all { s ->
            s.imports.all { i ->
                val name = i.nameAsString
                native.any { name.startsWith(it) } || authored.any { name == it || name.startsWith("$it.") }
            }
        }
    }

    fun gradle(profile: Forge189LegacyRuntimePin.Profile = Forge189LegacyRuntimePin.difficultyOnly): String = """
        buildscript {
            repositories {
                maven { url = 'https://maven.minecraftforge.net/' }
                mavenCentral()
            }
            dependencies {
                classpath 'net.minecraftforge.gradle:ForgeGradle:3.0.197'
            }
        }
        apply plugin: 'net.minecraftforge.gradle'
        group = 'converted'
        version = '1.0'
        sourceCompatibility = targetCompatibility = '1.8'
        sourceSets.main.java.srcDirs = ['java']
        sourceSets.main.resources.srcDirs = ['resources']
        minecraft {
            mappings channel: 'snapshot', version: '20171003-1.12'
        }
        def runtimeJar = file('modporter-runtime/${profile.artifactName}')
        dependencies {
            minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2859'
            compile files(runtimeJar)
        }
        jar {
            from(runtimeJar) { into 'META-INF/libraries' }
            manifest.attributes('ContainedDeps': runtimeJar.name)
        }
        jar.finalizedBy('reobfJar')
    """.trimIndent() + "\n"
}
