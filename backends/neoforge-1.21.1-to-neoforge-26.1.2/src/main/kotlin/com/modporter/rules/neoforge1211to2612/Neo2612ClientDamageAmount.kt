package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/** Carries the actual amount from the native client damage dispatcher to source-owned event publishers. */
internal class Neo2612ClientDamageAmount(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val ownerId by lazy { requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Client damage requires a mod id" } }
    private val pkg get() = "com.modporter.generated.$ownerId.v2612.damage"
    val bridge get() = "modporter\$${ownerId.replace(Regex("[^A-Za-z0-9_]"), "_")}\$hurtClientWithAmount"
    private val owners = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private var invulnerabilityAccessorRegistered = false

    fun supports(unit: CompilationUnit): Boolean =
        !ClientContracts.isLibrary(project) && unit.storage.map { it.path.startsWith(project.resolve("src/main/java")) }.orElse(false)

    fun requireInvulnerabilityAccessor(): String {
        if (!invulnerabilityAccessorRegistered) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyEntityInvulnerabilityAccessor",
                source = resource("LegacyEntityInvulnerabilityAccessor"),
                target = "net.minecraft.world.entity.Entity",
                targetSource = "net/minecraft/world/entity/Entity.java",
                targetSourceSha256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd",
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy entity base invulnerability check"
            ))
            invulnerabilityAccessorRegistered = true
        }
        return "${mixins.packageName(project)}.LegacyEntityInvulnerabilityAccessor"
    }

    fun add(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, resolved: ResolvedReferenceTypeDeclaration) {
        require(!ClientContracts.isLibrary(project) && unit.storage.orElseThrow().path.startsWith(project.resolve("src/main/java"))) {
            "Client damage amount transport requires a main-source-set mod: ${resolved.qualifiedName}"
        }
        require(resolved.allMethods.none { it.name == bridge }) { "${resolved.qualifiedName} already uses $bridge" }
        if (owners.isEmpty()) mixins.register(project, Neo2612GeneratedMixins.Mixin(
            name = "LegacyClientDamageAmountMixin",
            source = resource("LegacyClientDamageAmountMixin").replace("@CONTRACT@", "$pkg.LegacyClientDamageAmount"),
            target = "net.minecraft.world.entity.Entity",
            targetSource = "net/minecraft/world/entity/Entity.java",
            targetSourceSha256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd",
            side = Neo2612GeneratedMixins.Side.CLIENT,
            family = "legacy incoming damage event with native client amount"
        ))
        owners.getOrPut(unit) { mutableListOf() } += owner
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = owners[unit].orEmpty().map { owner ->
        { owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyClientDamageAmount")); Unit }
    }

    fun printed(unit: CompilationUnit, text: String): String = owners[unit].orEmpty().fold(text) { current, owner ->
        Neo2612PrintedSource.classHeader(owner, current)
    }

    fun generated(): Map<Path, String> = if (owners.isEmpty()) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyClientDamageAmount.java") to
            resource("LegacyClientDamageAmount").replace("@PACKAGE@", pkg)
    )

    fun notes(): List<ReportNote> = if (owners.isEmpty()) emptyList() else listOf(ReportNote(
        "Source incoming damage events on the client",
        "For the recognized legacy client early return, the native hurtOrSimulate dispatcher forwards the actual " +
            "damage source and amount to the original NeoForge event post. The server posts once in its original order."
    ))

    private fun resource(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }.replace("@BRIDGE@", bridge)
}
