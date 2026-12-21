package com.modporter.rules.forge1122to1165

import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationPlan
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LootObservedAnalyzeTest {
    @Test fun checksRouteAndExactSourceBeforeCallingAnyNativeLauncher(@TempDir root:Path){
        val old=Files.createDirectories(root.resolve("legacy"))
        val target=Files.createDirectories(root.resolve("target"))
        val scratch=Files.createDirectories(root.resolve("scratch"))
        val src=Files.createDirectories(old.resolve("src/main/java"))
        Files.writeString(old.resolve("build.gradle"),"""
            apply plugin: 'net.minecraftforge.gradle.forge'
            minecraft { version = "1.12.2-14.23.5.2859" }
        """.trimIndent()+"\n")
        Files.writeString(old.resolve("settings.gradle"),"rootProject.name='test'\n")
        Files.writeString(old.resolve("gradle.properties"),"minecraft_version=1.12.2\n")
        val file=src.resolve("Test.java")
        val text="public final class Test {}\n"
        Files.writeString(file,text)
        val sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)))
        val selected=LootObservedAnalyze.SelectedSource(old,file,sha,root.resolve("must-not-be-opened.jar"))
        val route=checkNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.16.5"))
        val context=MigrationEngine.context(MigrationPlan(route.source,route.target,listOf(route)),allowExperimental=true)
        var launched=0
        val launcher=LootObservedAnalyze.TargetLauncher(target,scratch,emptyMap(),emptyMap()){
            launched++
            error("Invalid Scope reached native launcher")
        }
        assertFailsWith<IllegalArgumentException>{
            LootObservedAnalyze.analyzeTrusted(context,selected.copy(sha256="0".repeat(64)),launcher)
        }
        assertFailsWith<IllegalArgumentException>{
            LootObservedAnalyze.analyzeTrusted(context.copy(allowExperimental=false),selected,launcher)
        }
        assertFailsWith<IllegalArgumentException>{
            LootObservedAnalyze.analyzeTrusted(context,selected.copy(path=target.resolve("Foreign.java")),launcher)
        }
        assertEquals(0,launched)
        assertEquals(text,Files.readString(file))
    }
}
