
package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeOwnerSourceGuardTest {
    @TempDir lateinit var dir: Path
    private val owners = mapOf(
        "net.minecraft.util" to setOf("Direction","EnumFacing"),
        "net.minecraftforge.fml.common.eventhandler" to setOf("SubscribeEvent","EventPriority"),
        "net.minecraftforge.eventbus.api" to setOf("SubscribeEvent","EventPriority"),
    )
    private fun java(source: String) = Files.writeString(dir.resolve("Unexpected.java"), source)

    @Test fun unicodeEscapedOwnerAndIdentifierCannotHide() {
        java("package \\u006eet.minecr\\u0061ft.util; public enum Dir\\u0065ction { NORTH }")
        assertThrows(IllegalArgumentException::class.java) { Forge1122NativeOwnerSourceGuard.check(dir, owners) }
    }

    @Test fun escapedEventBusTypeAndCommentSeparatedPackageCannotHide() {
        java("package net./*gap*/minecraftforge.eventbus.api; @interface Subs\\uu0063ribeEvent {}")
        assertThrows(IllegalArgumentException::class.java) { Forge1122NativeOwnerSourceGuard.check(dir, owners) }
    }

    @Test fun unrelatedOrNestedTypeDoesNotReplaceNativeBinaryOwner() {
        java("package user; class Safe { enum Direction { NORTH } String s = \"net.minecraft.util.EnumFacing\"; }")
        assertDoesNotThrow { Forge1122NativeOwnerSourceGuard.check(dir, owners) }
    }

    @Test fun nestedTypeInNativePackageIsDifferentBinaryOwner() {
        java("package net.minecraft.util; class Container { enum Direction { NORTH } }")
        assertDoesNotThrow { Forge1122NativeOwnerSourceGuard.check(dir, owners) }
    }

    @Test fun escapedNativeUseIsIdentifiedBeforeTrustingRawRanges() {
        val src="import net.minecraftforge.fml.common.eventh\\u0061ndler.SubscribeEvent; class C {}"
        assertTrue(Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(src))
        assertTrue(Forge1122NativeOwnerSourceGuard.referencesPackage(src,"net.minecraftforge.fml.common.eventhandler"))
    }

    @Test fun symlinkedPackageDirectoryCannotBeSilentlyExcluded() {
        val physical=Files.createDirectory(dir.resolve("physical"))
        val src=Files.createDirectory(dir.resolve("src"))
        Files.writeString(physical.resolve("Direction.java"), "package net.minecraft.util; enum Direction {}")
        try {
            Files.createSymbolicLink(src.resolve("disguised"), physical)
        } catch (e: Exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
            return
        }
        assertThrows(IllegalArgumentException::class.java) { Forge1122NativeOwnerSourceGuard.check(src, owners) }
    }

    @Test fun noncanonicalFileCannotBeSilentlyExcluded() {
        val real = Files.writeString(dir.resolve("External.txt"), "package net.minecraft.util; enum Direction {}")
        try {
            Files.createSymbolicLink(dir.resolve("Direction.java"), real)
        } catch (e: Exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic-link creation unavailable: ${e.message}")
            return
        }
        assertThrows(IllegalArgumentException::class.java) { Forge1122NativeOwnerSourceGuard.check(dir, owners) }
    }
}
