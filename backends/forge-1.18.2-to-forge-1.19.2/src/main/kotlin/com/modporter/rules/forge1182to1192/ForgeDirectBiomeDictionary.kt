package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarFile

/** One separately pinned owner; never embeds a runtime or translates event dispatch. */
internal class ForgeDirectBiomeDictionary(
    private val immutableOriginalGraph: String? = null,
    private val verifiedProvider: () -> Boolean = { SharedLegacyBiomeOwner.check() },
) : Pass {
    constructor(verifiedProvider: () -> Boolean) : this(null, verifiedProvider)

    override val name = "Forge shared legacy biome dictionary"
    override val order = 0 // Attribute the untouched old ABI before any source-redirection passes.
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private val old = "net.minecraftforge.common.BiomeDictionary"
    private val modern = "com.modporter.compat.forge1182.BiomeDictionary"
    private val event = "net.minecraftforge.event.world.BiomeLoadingEvent"
    private val dictionary = "BiomeDictionary"
    private val staticCalls = setOf("getTypes", "hasType", "getBiomes", "addTypes", "hasAnyType")
    private val typeCalls = setOf("getType", "hasType", "getAll")
    private val typeFields = setOf("HOT","COLD","SPARSE","DENSE","WET","DRY","SAVANNA","CONIFEROUS","JUNGLE",
        "SPOOKY","DEAD","LUSH","MUSHROOM","MAGICAL","RARE","PLATEAU","MODIFIED","OCEAN","RIVER","WATER",
        "MESA","FOREST","PLAINS","HILLS","SWAMP","SANDY","SNOWY","WASTELAND","BEACH","VOID","UNDERGROUND",
        "PEAK","SLOPE","MOUNTAIN","OVERWORLD","NETHER","END")
    private fun isScope(owner: Node, child: Node): Boolean = when (owner) {
        is FieldAccessExpr -> owner.scope === child
        is MethodCallExpr -> owner.scope.orElse(null) === child
        else -> false
    }
    private fun migrate(project: Path, write: Boolean): PassResult {
        val root = project.resolve("src/main/java")
        if (listOf(project.resolve("src"), root.parent, root).any(Files::isSymbolicLink) ||
            !Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val files = Files.walk(root).use { it.sorted().toList() }
        if (files.any(Files::isSymbolicLink) || files.size > 12000) return PassResult(name, emptyList())
        // No source shadow of the authenticated owner and no custom project-owned relocated provider.
        if (files.any { it.toString().endsWith("/net/minecraftforge/common/BiomeDictionary.java") ||
                       it.toString().endsWith("/com/modporter/compat/forge1182/BiomeDictionary.java") })
            return PassResult(name, emptyList(), skipped = listOf("Legacy biome dictionary owner shadowed"))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val notes = mutableListOf<String>()
        val edits = mutableListOf<Change>()
        val bound by lazy {
            val input = System.getProperty("modporter.forge1182.originalDictionaryClasspath") ?: return@lazy emptyMap<Path, TypedDictionaryProof.Edit>()
            if (!verifiedProvider()) {
                check(immutableOriginalGraph == null) { "The explicitly shared dictionary owner changed after preflight" }
                return@lazy emptyMap<Path, TypedDictionaryProof.Edit>()
            }
            runCatching { TypedDictionaryProof.prove(root, Path.of(input), immutableOriginalGraph).associateBy { root.resolve(it.file()).normalize() } }
                .getOrElse {
                    if (immutableOriginalGraph != null) throw it
                    emptyMap<Path, TypedDictionaryProof.Edit>()
                }
        }
        for (file in files.filter { it.fileName.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS) }) {
            val before = Files.readString(file)
            if (event in before) notes += "${root.relativize(file)}: LEGACY_BIOME_EVENT_UNCHANGED_NO_EQUIVALENT_SOURCE"
            if (old !in before) continue
            val parsed = parser.parse(before)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElseThrow()
            val imp = unit.imports.singleOrNull { it.nameAsString == old && !it.isStatic && !it.isAsterisk } ?: continue
            if (unit.imports.any { it !== imp && (it.name.identifier == dictionary || it.isStatic && it.isAsterisk ||
                    it.nameAsString.startsWith("$old.")) }) continue
            if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(Parameter::class.java).any { it.nameAsString == dictionary } ||
                unit.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any { dictionary in it.type.asString() } ||
                unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    dictionary in it.scope.toString() && !(it.scope.toString() == "BiomeDictionary.Type" &&
                        it.identifier == "getType" && it.typeArguments.isEmpty)
                } ||
                unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == dictionary }) continue
            val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == dictionary }
            if (types.any { t ->
                val parent = t.parentNode.orElse(null) as? ClassOrInterfaceType
                t.scope.isPresent || parent?.scope?.orElse(null) !== t || parent?.nameAsString != "Type"
            }) continue
            if (unit.findAll(NameExpr::class.java).filter { it.nameAsString == dictionary }.any { n ->
                val p = n.parentNode.orElse(null)
                when (p) {
                    is MethodCallExpr -> !isScope(p, n) || p.nameAsString !in staticCalls
                    is FieldAccessExpr -> {
                        val top = p.parentNode.orElse(null)
                        p.nameAsString != "Type" || !isScope(p, n) || when (top) {
                            is FieldAccessExpr -> !isScope(top, p) || top.nameAsString !in typeFields
                            is MethodCallExpr -> !isScope(top, p) || top.nameAsString !in typeCalls
                            else -> true
                        }
                    }
                    else -> true
                }
            }) continue
            val fact = bound[file.normalize()]
            if (fact == null ||
                fact.begin() < 0 || fact.end() < fact.begin() || fact.end() > before.length ||
                fact.replacement() != modern || fact.sourceSha() != TypedDictionaryProof.textSha(before)) {
                notes += "${root.relativize(file)}: one approved shared provider and fresh original compiler facts are required"
                continue
            }
            val begin = fact.begin().toInt()
            val end = fact.end().toInt()
            if (before.substring(begin, end) != old) {
                notes += "${root.relativize(file)}: exact attributed import span changed after verification"
                continue
            }
            val after = before.replaceRange(begin, end, fact.replacement())
            if (write) {
                if (Files.readString(file) != before) {
                    notes += "${root.relativize(file)}: original source changed before writing attributed edit"
                    continue
                }
                Files.writeString(file, after)
            }
            edits += Change(file, imp.begin.get().line, "Use the single pinned Forge legacy biome dictionary owner",
                before, after, Confidence.HIGH, "forge-direct-legacy-biome-dictionary")
        }
        return PassResult(name, edits, skipped = notes)
    }
}

/** Explicit opt-in, with an external publisher/reviewer-supplied artifact digest; no JAR loading. */
internal object SharedLegacyBiomeOwner {
    fun check(): Boolean = runCatching {
        val spec = System.getProperty("modporter.forge1182.sharedBiomeOwner") ?: return false
        val (sha, location) = spec.split("\t", limit = 2).takeIf { it.size == 2 } ?: return false
        val path = Path.of(location)
        if (!sha.matches(Regex("[a-f0-9]{64}")) || !path.isAbsolute ||
            !Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) !in 1..2_000_000) return false
        val actual = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)).joinToString("") { "%02x".format(it) }
        if (actual != sha) return false
        JarFile(path.toFile(), false).use { jar ->
            val names = jar.entries().toList().map { it.name }
            if (names.distinct().size != names.size || names.any { it.endsWith(".jar") }) return false
            val metadata = jar.getJarEntry("META-INF/mods.toml") ?: return false
            if (metadata.size !in 1..8192) return false
            val toml = jar.getInputStream(metadata).bufferedReader().use { it.readText() }
            val mod = toml.substringAfter("[[mods]]","").substringBefore("[[")
            val base = "com/modporter/compat/forge1182/BiomeDictionary"
            listOf("$base.class", "${base}\$Type.class", "COPYING.LGPL-2.1", "PROVENANCE.txt").all { it in names } &&
                Regex("""(?m)^modId\s*=\s*"modporter_legacy_biome_1182"\s*$""").containsMatchIn(mod) &&
                Regex("""(?m)^version\s*=\s*"1\.0\.0"\s*$""").containsMatchIn(mod)
        }
    }.getOrDefault(false)
}
