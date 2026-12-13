package com.modporter.rules.forge189to1122

import java.nio.file.Files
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
            assertTrue("net.minecraftforge.gradle:ForgeGradle:3.+" in buildAfter)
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
            assertTrue("net.minecraftforge.gradle:ForgeGradle:3.+" in buildAfter)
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
}
