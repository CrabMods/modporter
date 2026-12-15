package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import kotlin.io.path.createTempDirectory
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Forge189To1122GradleBuildPassTest {
    @Test
    fun `upgrades ForgeGradle 2 build with replaceIn and wrapper to ForgeGradle 3`() {
        val dir = createTempDirectory("fg189-gradle")
        try {
            Files.writeString(dir.resolve("build.properties"), """
                mc_version=1.8.9
                forge_version=11.15.0.1663
                mod_name=example
                version=0.2
            """.trimIndent())
            Files.writeString(dir.resolve("build.gradle"), """
                buildscript {
                    repositories {
                        jcenter()
                        maven {
                            name = "forge"
                            url = "http://files.minecraftforge.net/maven"
                        }
                    }
                    dependencies {
                        classpath 'net.minecraftforge.gradle:ForgeGradle:2.1-SNAPSHOT'
                    }
                }
                apply plugin: 'net.minecraftforge.gradle.forge'
                ext.configFile = file('build.properties')
                ext.config = parseConfig(configFile)
                version = config.version
                group = "com.example"
                archivesBaseName = config.mod_name
                minecraft {
                    version = "${'$'}{config.mc_version}-${'$'}{config.forge_version}"
                    runDir = "run"
                    mappings = "stable_20"
                    replace 'GRADLE:VERSION', config.version
                    replaceIn 'Constants.java'
                }
                processResources {
                    inputs.property "mcversion", project.minecraft.version
                    from(sourceSets.main.resources.srcDirs) {
                        include 'mcmod.info'
                        expand 'version':project.version, 'mcversion':project.minecraft.version
                    }
                }
            """.trimIndent())
            Files.createDirectories(dir.resolve("gradle/wrapper"))
            Files.writeString(dir.resolve("gradle/wrapper/gradle-wrapper.properties"),
                "distributionUrl=https\\://services.gradle.org/distributions/gradle-2.7-bin.zip\n")

            val result = Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())

            val buildAfter = Files.readString(dir.resolve("build.gradle"))
            assertTrue("net.minecraftforge.gradle:ForgeGradle:3.0.197" in buildAfter)
            assertTrue("apply plugin: 'net.minecraftforge.gradle'" in buildAfter)
            assertTrue("mappings channel: 'snapshot', version: '20171003-1.12'" in buildAfter)
            assertTrue("minecraft 'net.minecraftforge:forge:1.12.2-14.23.5.2860'" in buildAfter)
            assertTrue("jar.finalizedBy('reobfJar')" in buildAfter)
            assertTrue("modporterPrepareReplacedSources" in buildAfter)
            assertTrue("if (f.name == 'Constants.java')" in buildAfter)
            assertFalse("project.minecraft.version" in buildAfter)

            val propsAfter = Files.readString(dir.resolve("build.properties"))
            assertTrue("mc_version=1.12.2" in propsAfter)
            assertTrue("forge_version=14.23.5.2860" in propsAfter)

            val wrapperAfter = Files.readString(dir.resolve("gradle/wrapper/gradle-wrapper.properties"))
            assertTrue("gradle-4.9-bin.zip" in wrapperAfter)
            assertTrue("distributionSha256Sum=e66e69dce8173dd2004b39ba93586a184628bc6c28461bc771d6835f7f9b0d28" in wrapperAfter)
            Files.writeString(dir.resolve("build.gradle"), buildAfter.replace("ForgeGradle:3.0.197", "ForgeGradle:3.+"))
            Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(buildAfter == Files.readString(dir.resolve("build.gradle")))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `synthesizes ForgeGradle 3 build for flat gradle-less project`() {
        val dir = createTempDirectory("fg189-flat")
        try {
            Files.createDirectories(dir.resolve("java/example"))
            Files.createDirectories(dir.resolve("resources"))
            val result = Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())
            val buildAfter = Files.readString(dir.resolve("build.gradle"))
            assertTrue("srcDirs = ['java']" in buildAfter)
            assertTrue("srcDirs = ['resources']" in buildAfter)
            assertTrue("net.minecraftforge.gradle:ForgeGradle:3.0.197" in buildAfter)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `handles spaced srcDir include clauses, upgrades java 1_6_1_7 compatibility, and rewrites properties and classes output`() {
        val dir = createTempDirectory("fg189-custom-layout")
        try {
            Files.createDirectories(dir.resolve("custom mod src/minecraft/mods/ex"))
            Files.createDirectories(dir.resolve("custom mod src/minecraft/assets/ex"))
            Files.createDirectories(dir.resolve("src/api/java/example"))
            Files.writeString(dir.resolve("custom mod src/minecraft/mods/ex/Sample.java"), "package mods.ex; public class Sample {}")
            Files.writeString(dir.resolve("src/api/java/example/ApiStub.java"), "package example; public class ApiStub {}")
            Files.writeString(dir.resolve("mod.properties"), "mcversion=1.8.9\nforgeversion=11.15.1.1764\n")
            Files.writeString(dir.resolve("build.gradle"), """
                apply plugin: 'net.minecraftforge.gradle.forge'
                sourceCompatibility = 1.6
                targetCompatibility = 1.7
                sourceSets {
                    main {
                        resources {
                            srcDir 'custom mod src/minecraft' include('assets/**', '*.info')
                        }
                        java {
                            srcDir 'custom mod src/minecraft' include('mods/**')
                        }
                    }
                }
                task extraJar(type: Jar) {
                    from('build/classes/main')
                }
                artifacts {
                    archives sourceJar
                }
                idea { module { inheritOutputDirs = true } }
            """.trimIndent())

            val javaRoots = Forge189JavaLayout.sourceRoots(dir, includeTests = false, resources = false)
            val resRoots = Forge189JavaLayout.sourceRoots(dir, includeTests = false, resources = true)
            assertTrue("custom mod src/minecraft" in javaRoots, javaRoots.toString())
            assertTrue("custom mod src/minecraft" in resRoots, resRoots.toString())

            val result = Forge189To1122GradleBuildPass().apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())

            val buildAfter = Files.readString(dir.resolve("build.gradle"))
            assertTrue("apply plugin: 'idea'" in buildAfter, buildAfter)
            assertTrue("task sourceJar(type: Jar)" in buildAfter, buildAfter)
            assertTrue("sourceCompatibility = '1.8'" in buildAfter, buildAfter)
            assertTrue("targetCompatibility = '1.8'" in buildAfter, buildAfter)
            assertTrue("from(sourceSets.main.output)" in buildAfter, buildAfter)
            assertFalse("build/classes/main" in buildAfter, buildAfter)
            assertTrue("sourceSets.api.output" in buildAfter, buildAfter)
            assertTrue("compileJava.dependsOn(compileApiJava)" in buildAfter, buildAfter)

            val propsAfter = Files.readString(dir.resolve("mod.properties"))
            assertTrue("mcversion=1.12.2" in propsAfter, propsAfter)
            assertTrue("forgeversion=14.23.5.2860" in propsAfter, propsAfter)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `stages targetClasspath libs and appends fileTree even when legacy eclipse libs path exists`() {
        val dir = createTempDirectory("fg189-stage-libs")
        val lockDir = createTempDirectory("fg189-sdk-lock")
        try {
            fun writeDummyJar(name: String, entry: String): Pair<Path, String> {
                val path = lockDir.resolve(name)
                JarOutputStream(Files.newOutputStream(path)).use { out ->
                    out.putNextEntry(ZipEntry(entry))
                    out.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
                    out.closeEntry()
                }
                val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                return path to HexFormat.of().formatHex(digest)
            }
            val (_, srcHash) = writeDummyJar("src-sdk.jar", "Src.class")
            val (_, tgtHash) = writeDummyJar("tgt-sdk.jar", "Tgt.class")
            val (_, depHash) = writeDummyJar("dep-1.12.2.jar", "Dep.class")
            val lockFile = lockDir.resolve("sdk.json")
            Files.writeString(lockFile, """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.8.9-to-forge-1.12.2",
                  "source": { "path": "src-sdk.jar", "sha256": "$srcHash" },
                  "target": { "path": "tgt-sdk.jar", "sha256": "$tgtHash" },
                  "sourceClasspath": [],
                  "targetClasspath": [
                    { "path": "dep-1.12.2.jar", "sha256": "$depHash" }
                  ]
                }
            """.trimIndent())
            val route = requireNotNull(MigrationRoutes.get("forge-1.8.9-to-forge-1.12.2"))
            val context = MigrationContext(
                route,
                PlatformProfiles.get(route.source),
                PlatformProfiles.get(route.target),
                allowExperimental = true
            )
            val sdkPair = SdkPair.resolve(lockFile, context)

            Files.writeString(dir.resolve("build.gradle"), """
                repositories {
                    maven { url "http://legacy.example/maven" }
                }
                apply plugin: 'net.minecraftforge.gradle.forge'
                dependencies {
                    compile files("eclipse/libs/dep-1.8.9.jar")
                    compile "example:lib:1.0:dev"
                    deobfCompile "example:mod:1.8.9-1.0"
                }
                task("uploadJars", dependsOn: "reobf") {}
            """.trimIndent())

            val result = Forge189To1122GradleBuildPass(sdkPair).apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())

            val buildAfter = Files.readString(dir.resolve("build.gradle"))
            assertTrue("compile fileTree(dir: 'libs', include: ['*.jar'])" in buildAfter, buildAfter)
            assertFalse("http://legacy.example/maven" in buildAfter, buildAfter)
            assertTrue("// modporter-1122: superseded by targetClasspath libs/" in buildAfter, buildAfter)
            assertTrue("dependsOn: \"reobfJar\"" in buildAfter, buildAfter)
            assertTrue("jar.finalizedBy('reobfJar')" in buildAfter, buildAfter)
            assertTrue(Files.isRegularFile(dir.resolve("libs/dep-1.12.2.jar")))
        } finally {
            dir.toFile().deleteRecursively()
            lockDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `bundles Forge API sourceSets_api packages absent from targetClasspath without bundling target libs`() {
        val dir = createTempDirectory("fg189-api-bundle")
        val lockDir = createTempDirectory("fg189-api-sdk")
        try {
            fun writeDummyJar(name: String, className: String, isInterface: Boolean = false): Pair<Path, String> {
                val path = lockDir.resolve(name)
                val cf = javassist.bytecode.ClassFile(isInterface, className, null)
                JarOutputStream(Files.newOutputStream(path)).use { out ->
                    out.putNextEntry(ZipEntry(className.replace('.', '/') + ".class"))
                    cf.write(java.io.DataOutputStream(out))
                    out.closeEntry()
                }
                val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                return path to HexFormat.of().formatHex(digest)
            }
            val (_, srcHash) = writeDummyJar("src-sdk.jar", "Src")
            val (_, tgtHash) = writeDummyJar("tgt-sdk.jar", "Tgt")
            val (_, depHash) = writeDummyJar("dep-1.12.2.jar", "ext.api.IExtApi", isInterface = true)
            val lockFile = lockDir.resolve("sdk.json")
            Files.writeString(lockFile, """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.8.9-to-forge-1.12.2",
                  "source": { "path": "src-sdk.jar", "sha256": "$srcHash" },
                  "target": { "path": "tgt-sdk.jar", "sha256": "$tgtHash" },
                  "sourceClasspath": [],
                  "targetClasspath": [
                    { "path": "dep-1.12.2.jar", "sha256": "$depHash" }
                  ]
                }
            """.trimIndent())
            val route = requireNotNull(MigrationRoutes.get("forge-1.8.9-to-forge-1.12.2"))
            val context = MigrationContext(
                route,
                PlatformProfiles.get(route.source),
                PlatformProfiles.get(route.target),
                allowExperimental = true
            )
            val sdkPair = SdkPair.resolve(lockFile, context)

            Files.createDirectories(dir.resolve("src/api/java/example/api"))
            Files.createDirectories(dir.resolve("src/api/java/ext/api"))
            Files.createDirectories(dir.resolve("src/api/java/stub"))
            Files.writeString(dir.resolve("src/api/java/example/api/package-info.java"), """
                @net.minecraftforge.fml.common.API(owner = "example", apiVersion = "1.0", provides = "ExampleAPI")
                package example.api;
            """.trimIndent())
            Files.writeString(dir.resolve("src/api/java/example/api/ISampleApi.java"),
                "package example.api; public interface ISampleApi {}")
            Files.writeString(dir.resolve("src/api/java/ext/api/package-info.java"), """
                @net.minecraftforge.fml.common.API(owner = "ext", apiVersion = "1.0", provides = "ExtAPI")
                package ext.api;
            """.trimIndent())
            Files.writeString(dir.resolve("src/api/java/ext/api/IExtApi.java"),
                "package ext.api; public interface IExtApi {}")
            Files.writeString(dir.resolve("src/api/java/stub/UnannotatedStub.java"),
                "package stub; public class UnannotatedStub {}")
            Files.writeString(dir.resolve("build.gradle"), "apply plugin: 'net.minecraftforge.gradle.forge'\n")

            val result = Forge189To1122GradleBuildPass(sdkPair).apply(dir)
            assertTrue(result.errors.isEmpty(), result.errors.toString())

            val buildAfter = Files.readString(dir.resolve("build.gradle"))
            assertTrue("sourceSets.api.output" in buildAfter, buildAfter)
            assertTrue("include 'example/api/**'" in buildAfter, buildAfter)
            assertFalse("ext/api/**" in buildAfter, buildAfter)
            assertFalse("stub/**" in buildAfter, buildAfter)
        } finally {
            dir.toFile().deleteRecursively()
            lockDir.toFile().deleteRecursively()
        }
    }
}
