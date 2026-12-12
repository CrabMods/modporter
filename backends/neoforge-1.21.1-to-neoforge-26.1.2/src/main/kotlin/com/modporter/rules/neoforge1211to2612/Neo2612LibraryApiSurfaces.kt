package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

/**
 * Shared predicates and dependency-JAR verification helpers for external third-party library
 * API surfaces (`net.createmod.*`, `dev.engine_room.*`, `com.tterrag.registrate.*`, `mezz.jei.*`,
 * `top.theillusivec4.curios.*`, `cc.tweaked.*`, `dev.ftb.mods.*`, `xaero.map.*`, `com.aetherteam.nitrogen.*`, etc.).
 *
 * Project-declared types are always excluded: an API surface migration never treats a project's own
 * declared classes as an external dependency contract.
 */
internal object Neo2612LibraryApiSurfaces {
    const val BOTANIA_MODULE = "vazkii.botania:botania-neoforge-1.21.1"
    const val TARGET_BOTANIA = "curse.maven:botania-revived-1725641:10205416"
    const val PONDER_MODULE = "net.createmod.ponder:ponder-neoforge"
    const val TARGET_PONDER = "$PONDER_MODULE:1.0.52+mc26.1.2"
    const val CATNIP_MODULE = "net.createmod.catnip:catnip-neoforge"
    const val TARGET_CATNIP = "$CATNIP_MODULE:1.0.52+mc26.1.2"

    fun projectDeclaredTypes(units: Collection<CompilationUnit>): Set<String> {
        val declared = hashSetOf<String>()
        for (unit in units) {
            for (type in unit.findAll(TypeDeclaration::class.java)) {
                type.fullyQualifiedName.ifPresent { declared.add(it) }
            }
        }
        return declared
    }

    fun isExternalLibraryType(ownerFqn: String, projectDeclaredTypes: Set<String>): Boolean {
        val topLevel = ownerFqn.substringBefore('$')
        return ownerFqn !in projectDeclaredTypes && topLevel !in projectDeclaredTypes
    }

    fun hasModule(modules: List<ResolvedSourceModule>, key: String): Boolean =
        modules.any { it.key == key }

    fun matchesSourcePonderClass(modules: List<ResolvedSourceModule>, owner: String, sha256: String): Boolean =
        matchesSourceClass(modules, PONDER_MODULE, "1.0.87+mc1.21.1", owner, sha256)

    fun matchesSourceClass(
        modules: List<ResolvedSourceModule>,
        key: String,
        version: String,
        owner: String,
        sha256: String
    ): Boolean {
        val matches = modules.filter { it.key == key }
        val jar = matches.map { it.file }.distinct().singleOrNull() ?: return false
        if (matches.any { it.version != version }) return false
        return runCatching {
            ZipFile(jar.toFile()).use { artifact ->
                val entry = artifact.getEntry(owner.replace('.', '/') + ".class") ?: return@use false
                val data = artifact.getInputStream(entry).use { it.readAllBytes() }
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)) == sha256
            }
        }.getOrDefault(false)
    }
}
