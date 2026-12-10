package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The verified HotBath fog-color graph. Ordinary JOML vectors are not this old Forge ABI. */
internal object Forge1192HotBathFogColor : Pass by Forge1192FogColorCohort(listOf(
    FogColorCarrier("com/crabmod/hotbath/custom_fluid/CustomFluidRegistry.java",
        "25e44cc7e76894e932150c3ef3cb91d9e40abdcc9cb7a6f6442b53cab8465d33", 2, 1, false),
    FogColorCarrier("com/crabmod/hotbath/custom_fluid/DynamicFluidType.java",
        "cb62294f44d9a5e2d229cfc5f50b4113dc1164c15397f9492bedc60955d30ad1", 3, 0, true),
    FogColorCarrier("com/crabmod/hotbath/fluid_details/BaseFluidType.java",
        "e0138abcee4063a0b83b10b26505c97fdec89f6212931ab1d3de014fa7d60f8a", 5, 0, true),
    FogColorCarrier("com/crabmod/hotbath/fluid_details/FluidsColor.java",
        "9563875960a5ca3eb12ab3bb0084698117617fb6996c2878f0993a96ca2412c2", 2, 1, false),
    FogColorCarrier("com/crabmod/hotbath/fluid_details/HotBathFluidClientExtensions.java",
        "e31ac0b9e3ce3796a87c6bfddecb84a3cf7fbf998f42998df1ef1caa44fc451d", 6, 1, true),
))

internal data class FogColorCarrier(
    val file: String,
    val sourceTokenSha256: String,
    val vectorTypes: Int,
    val rgbConstructors: Int,
    val forgeHook: Boolean,
)

/** Separate significant tokens with byte lengths so ignored comments/trivia cannot join tokens. */
internal fun fogColorTokenShape(unit: CompilationUnit): String? {
    val tokens = unit.tokenRange.orElse(null) ?: return null
    val digest = MessageDigest.getInstance("SHA-256")
    for (token in tokens) {
        if (token.category.isWhitespaceOrComment || token.text.isEmpty()) continue
        val bytes = token.text.toByteArray(Charsets.UTF_8)
        digest.update(("${bytes.size}:").toByteArray(Charsets.UTF_8))
        digest.update(bytes)
    }
    return HexFormat.of().formatHex(digest.digest())
}

/** Only an explicitly verified complete component may change; never a project-wide import pass. */
internal class Forge1192FogColorCohort(private val carriers: List<FogColorCarrier>) : Pass {
    override val name = "Forge 1.19.2 verified HotBath fog color carriers"
    override val order = 45

    private val from = "org.joml.Vector3f"
    private val to = "com.mojang.math.Vector3f"
    private val vector = "Vector3f"
    private val api = "net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions"

    init {
        require(carriers.size >= 2 && carriers.map { it.file }.distinct().size == carriers.size)
        require(carriers.any { it.forgeHook })
        require(carriers.all { it.file.matches(Regex("""[A-Za-z_][A-Za-z0-9_/]*.java""")) })
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun verifyHook(unit: CompilationUnit, method: MethodDeclaration): Boolean {
        val imported = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }
        if (listOf(api, "net.minecraft.client.Camera", "net.minecraft.client.multiplayer.ClientLevel").any { it !in imported })
            return false
        if (method.type.asString() != vector || !method.isPublic ||
            method.annotations.none { it.nameAsString == "Override" } ||
            method.parameters.any { it.isVarArgs } ||
            method.parameters.map { it.type.asString() } != listOf("Camera", "float", "ClientLevel", "int", "float", vector))
            return false
        var host: Node? = method.parentNode.orElse(null)
        while (host != null) {
            if (host is ObjectCreationExpr && host.anonymousClassBody.isPresent) {
                return host.type.nameWithScope == api.substringAfterLast('.')
            }
            if (host is ClassOrInterfaceDeclaration) {
                return host.implementedTypes.any { it.nameWithScope == api.substringAfterLast('.') }
            }
            host = host.parentNode.orElse(null)
        }
        return false
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val source = root.resolve("src/main/java")
        fun fail(path: Path, why: String) = PassResult(name, emptyList(),
            errors = listOf("Unproved HotBath fog-color owner group at $path: $why"))
        if (carriers.none { Files.exists(source.resolve(it.file), NOFOLLOW_LINKS) })
            return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        fun parse(text: String): CompilationUnit? = parser.parse(text).let {
            if (it.isSuccessful) it.result.orElse(null) else null
        }
        val pending = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        var currentOwner: String? = null
        for (carrier in carriers) {
            val path = source.resolve(carrier.file)
            var parent: Path? = path
            while (parent != null && parent.startsWith(root)) {
                if (Files.isSymbolicLink(parent)) return fail(path, "symlink in carrier path")
                if (parent == root) break
                parent = parent.parent
            }
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return fail(path, "missing carrier")
            val text = path.readText()
            val unit = parse(text) ?: return fail(path, "Java parse incomplete")
            val owner = unit.imports.singleOrNull {
                it.nameAsString.substringAfterLast('.') == vector && !it.isStatic && !it.isAsterisk
            } ?: return fail(path, "ambiguous vector import")
            val imported = owner.nameAsString
            if (imported !in setOf(from, to)) return fail(path, "not the reviewed source or target vector")
            if (currentOwner != null && currentOwner != imported) return fail(path, "partially migrated cohort")
            currentOwner = imported
            val range = owner.name.range.orElse(null) ?: return fail(path, "no exact import token span")
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val start = (starts.getOrNull(range.begin.line - 1) ?: return fail(path, "bad token line")) + range.begin.column - 1
            val end = (starts.getOrNull(range.end.line - 1) ?: return fail(path, "bad token line")) + range.end.column
            if (start !in 0 until end || end > text.length || text.substring(start, end) != imported)
                return fail(path, "import token not an exact owner")
            val canonical = if (imported == from) unit else
                parse(text.replaceRange(start, end, from)) ?: return fail(path, "cannot normalize migrated owner")
            if (fogColorTokenShape(canonical) != carrier.sourceTokenSha256)
                return fail(path, "carrier shape changed outside reviewed trivia")
            val types = unit.findAll(ClassOrInterfaceType::class.java).count { it.nameWithScope == vector }
            val constructorCalls = unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameWithScope == vector }
            val hooks = unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString == "modifyFogColor" }
            if (types != carrier.vectorTypes || constructorCalls.size != carrier.rgbConstructors ||
                constructorCalls.any { it.arguments.size != 3 || it.anonymousClassBody.isPresent || it.typeArguments.isPresent } ||
                hooks.size != if (carrier.forgeHook) 1 else 0)
                return fail(path, "RGB carrier or native hook count differed")
            if (hooks.any { !verifyHook(unit, it) }) return fail(path, "not the exact Forge fog-color override")
            if (imported == from) {
                pending[path] = text.replaceRange(start, end, to)
                changes += Change(path, range.begin.line, "Retarget verified Forge fog-color vector owner",
                    from, to, Confidence.HIGH, "forge1192-hotbath-fog-color")
            }
        }
        if (write) pending.forEach { (path, text) -> path.writeText(text) }
        return PassResult(name, changes)
    }
}
