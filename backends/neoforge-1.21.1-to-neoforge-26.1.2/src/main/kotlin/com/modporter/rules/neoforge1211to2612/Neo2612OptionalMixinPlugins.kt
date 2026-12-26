package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Generates zero-reflection `IMixinConfigPlugin` selectors for project-declared mixin configurations that declare no
 * custom plugin yet contain `@Pseudo` string-target (`@Mixin(targets = ...)`) mixins targeting optional third-party
 * mods.
 *
 * SpongeMixin (`MixinInfo#readDeclaredTargets`) queries `IMixinConfigPlugin#shouldApplyMixin(targetClassName, mixinClassName)`
 * BEFORE `readTargetClasses` loads target class metadata and logs `[mixin/]: Error loading class: ...` warnings.
 * Querying `MixinService.getService().getBytecodeProvider().getClassNode(targetClassName, true, SKIP_CODE|...)` avoids
 * `Class.forName` reflection while checking FML's game content classloader cleanly.
 */
internal object Neo2612OptionalMixinPlugins {
    const val RULE = "neo2612-optional-pseudo-mixin-plugin"
    const val SECTION = "Optional mixin plugins"
    private const val BASE_CLASS_NAME = "OptionalTargetMixinPlugin"
    private val templateText: String by lazy {
        requireNotNull(Neo2612OptionalMixinPlugins::class.java.getResourceAsStream(
            "/rules/neoforge1211to2612/OptionalTargetMixinPlugin.java.template"
        )) { "Missing bundled OptionalTargetMixinPlugin.java.template" }.bufferedReader().use { it.readText() }
    }
    private val nonOptionalTargetPrefixes = listOf(
        "net.minecraft.",
        "com.mojang.",
        "net.neoforged.",
        "java.",
        "javax.",
        "sun.",
        "jdk.",
        "org.spongepowered."
    )
    private val prettyJson = Json { prettyPrint = true }

    fun migrate(
        project: Path,
        roots: List<Path>,
        tomls: List<String>,
        read: (Path) -> String,
        update: (Path, String, String) -> Unit
    ): List<ReportNote> {
        val owner = Neo2612ModMetadata.supportOwner(project) ?: return emptyList()
        val properties = Neo2612MixinRefmaps.loadGradleProperties(project)
        val declaredConfigs = tomls.flatMap { Neo2612MixinRefmaps.declared(it, properties) }.distinct()
        if (declaredConfigs.isEmpty()) return emptyList()

        val javaRoots = (roots.map { it.resolveSibling("java") } + listOfNotNull(
            project.resolve("src/main/java"),
            project.parent?.resolve("common/src/main/java")
        )).distinct().filter { it.isDirectory() }
        if (javaRoots.isEmpty()) return emptyList()

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val projectOwnedFqns = collectProjectOwnedFqns(javaRoots, parser)
        val notes = mutableListOf<ReportNote>()
        var generatedIndex = 0

        for (configName in declaredConfigs) {
            if (isGeneratedConfig(configName)) continue
            val matches = roots.map { it.resolve(configName) }.filter { it.isRegularFile() }
            require(matches.size <= 1) {
                "Mixin configuration $configName exists in several resource roots: ${matches.joinToString()}"
            }
            val configFile = matches.singleOrNull() ?: continue
            val rawText = read(configFile)
            val parsedObj = runCatching { Json.parseToJsonElement(rawText.removePrefix("\uFEFF")).jsonObject }.getOrNull()
                ?: continue
            if (parsedObj["plugin"] != null && parsedObj["plugin"] !is JsonNull) continue
            val pkg = parsedObj["package"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (pkg.isEmpty()) continue

            val memberEntries = listOf("mixins", "client", "server")
                .flatMap { section -> (parsedObj[section] as? JsonArray).orEmpty() }
                .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            if (memberEntries.isEmpty()) continue

            val optionalMixinFqns = linkedSetOf<String>()
            for (member in memberEntries) {
                val mixinFqn = "$pkg.$member"
                if (isOptionalThirdPartyPseudoMixin(mixinFqn, pkg, member, javaRoots, projectOwnedFqns, parser)) {
                    optionalMixinFqns += mixinFqn
                }
            }
            if (optionalMixinFqns.isEmpty()) continue

            generatedIndex += 1
            val className = if (generatedIndex == 1) BASE_CLASS_NAME else "$BASE_CLASS_NAME$generatedIndex"
            val pluginPackage = "com.modporter.generated.$owner.v2612.mixin"
            val pluginFqn = "$pluginPackage.$className"

            val javaRoot = configFile.parent.let { parent ->
                // Walk from resource root sibling java if config lives in a subfolder of resources.
                roots.firstOrNull { configFile.startsWith(it) }?.resolveSibling("java")
                    ?: parent.resolveSibling("java")
            }
            val pluginFile = javaRoot.resolve("${pluginPackage.replace('.', '/')}/$className.java")
            val entriesLiteral = optionalMixinFqns.sorted().joinToString(",\n        ") { "\"${escapeJavaString(it)}\"" }
            val pluginSource = templateText
                .replace("@PACKAGE@", pluginPackage)
                .replace("@CLASS_NAME@", className)
                .replace("@MIXIN_ENTRIES@", entriesLiteral)

            require(!pluginFile.exists() || pluginFile.readText() == pluginSource) {
                "Optional target mixin plugin conflicts with an existing file: $pluginFile"
            }
            val updatedConfigText = withPlugin(rawText, pluginFqn)
            update(pluginFile, pluginSource, RULE)
            update(configFile, updatedConfigText, RULE)
            notes += ReportNote(
                SECTION,
                "`$configName` now declares `$pluginFqn`, filtering ${optionalMixinFqns.size} optional `@Pseudo` " +
                    "string-target mixin(s) (`${optionalMixinFqns.joinToString()}`) via `MixinService` bytecode lookup without reflection ($RULE)"
            )
        }
        return notes
    }

    private fun isGeneratedConfig(configName: String): Boolean {
        val norm = configName.replace('\\', '/')
        return norm.endsWith(".modporter.mixins.json") || norm.startsWith("${LibraryMixins.ROOT}/")
    }

    private fun collectProjectOwnedFqns(javaRoots: List<Path>, parser: JavaParser): Set<String> {
        val fqns = hashSetOf<String>()
        for (root in javaRoots) {
            Files.walk(root).use { stream ->
                stream.filter { it.isRegularFile() && it.extension == "java" }.forEach { file ->
                    val rel = root.relativize(file).invariantSeparatorsPathString
                    if (rel.startsWith("com/modporter/generated/")) return@forEach
                    val derivedFqn = rel.removeSuffix(".java").replace('/', '.')
                    fqns += derivedFqn
                    val unit = runCatching { parser.parse(file).result.orElse(null) }.getOrNull() ?: return@forEach
                    val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
                    for (type in unit.types) {
                        val name = type.nameAsString
                        fqns += if (pkg.isNullOrBlank()) name else "$pkg.$name"
                    }
                }
            }
        }
        return fqns
    }

    private fun isOptionalThirdPartyPseudoMixin(
        mixinFqn: String,
        pkg: String,
        member: String,
        javaRoots: List<Path>,
        projectOwnedFqns: Set<String>,
        parser: JavaParser
    ): Boolean {
        val relCandidates = listOf(
            "${pkg.replace('.', '/')}/${member.replace('.', '/')}.java",
            "${pkg.replace('.', '/')}/${member.substringBefore('$').replace('.', '/')}.java"
        ).distinct()
        val sourceFile = javaRoots.asSequence()
            .flatMap { root -> relCandidates.asSequence().map { root.resolve(it) } }
            .firstOrNull { it.isRegularFile() }
            ?: return false
        val parsed = runCatching { parser.parse(sourceFile) }.getOrNull() ?: return false
        val unit = parsed.result.orElse(null)?.takeIf { parsed.isSuccessful } ?: return false
        val targetSimpleName = member.substringAfterLast('.').substringAfterLast('$')
        val type = findType(unit, mixinFqn) ?: unit.types.firstOrNull { it.nameAsString == targetSimpleName } ?: return false

        val hasPseudo = hasMixinAnnotation(type, unit, "Pseudo", "org.spongepowered.asm.mixin.Pseudo")
        if (!hasPseudo) return false
        val mixinAnn = findMixinAnnotation(type, unit, "Mixin", "org.spongepowered.asm.mixin.Mixin")
            as? NormalAnnotationExpr ?: return false
        if (mixinAnn.pairs.any { it.nameAsString == "value" }) return false

        val targetsPair = mixinAnn.pairs.firstOrNull { it.nameAsString == "targets" } ?: return false
        val rawTargets = extractStringLiterals(targetsPair.value)
        if (rawTargets.isEmpty()) return false

        val normalizedTargets = rawTargets.mapNotNull(::normalizeTargetClassName)
        if (normalizedTargets.size != rawTargets.size) return false

        return normalizedTargets.all { target ->
            val outer = target.substringBefore('$')
            nonOptionalTargetPrefixes.none { prefix -> target.startsWith(prefix) } &&
                target !in projectOwnedFqns &&
                outer !in projectOwnedFqns
        }
    }

    private fun findType(unit: CompilationUnit, qualifiedName: String): TypeDeclaration<*>? {
        for (type in unit.types) {
            if (type.fullyQualifiedName.orElse(null) == qualifiedName) return type
            findNestedType(type, qualifiedName)?.let { return it }
        }
        return null
    }

    private fun findNestedType(parent: TypeDeclaration<*>, qualifiedName: String): TypeDeclaration<*>? {
        for (member in parent.members) {
            if (member is TypeDeclaration<*>) {
                val fqn = member.fullyQualifiedName.orElse(null)
                if (fqn == qualifiedName) return member
                findNestedType(member, qualifiedName)?.let { return it }
            }
        }
        return null
    }

    private fun hasMixinAnnotation(type: TypeDeclaration<*>, unit: CompilationUnit, simple: String, fqn: String): Boolean =
        findMixinAnnotation(type, unit, simple, fqn) != null

    private fun findMixinAnnotation(
        type: TypeDeclaration<*>,
        unit: CompilationUnit,
        simple: String,
        fqn: String
    ): AnnotationExpr? {
        val pkgPrefix = fqn.substringBeforeLast('.')
        val imported = unit.imports.any { imp ->
            !imp.isStatic && (imp.nameAsString == fqn || (imp.isAsterisk && imp.nameAsString == pkgPrefix))
        }
        return type.annotations.firstOrNull { ann ->
            val n = ann.nameAsString
            n == fqn || (imported && n == simple)
        }
    }

    private fun extractStringLiterals(expr: com.github.javaparser.ast.expr.Expression): List<String> = when (expr) {
        is StringLiteralExpr -> listOf(expr.asString())
        is ArrayInitializerExpr -> expr.values.filterIsInstance<StringLiteralExpr>().map { it.asString() }
        else -> emptyList()
    }

    private fun normalizeTargetClassName(raw: String): String? {
        var s = raw.trim()
        if (s.startsWith("L") && s.endsWith(";") && s.length > 2) {
            s = s.substring(1, s.length - 1)
        }
        s = s.replace('/', '.')
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        return s
    }

    /** Inserts `"plugin": "<pluginFqn>"` cleanly into [rawText], preserving existing bytes/layout where possible. */
    internal fun withPlugin(rawText: String, pluginFqn: String): String {
        val bom = if (rawText.startsWith("\uFEFF")) "\uFEFF" else ""
        val text = rawText.removePrefix("\uFEFF")
        val original = Json.parseToJsonElement(text).jsonObject
        val expected = JsonObject(original + ("plugin" to JsonPrimitive(pluginFqn)))
        val newline = if (text.contains("\r\n")) "\r\n" else "\n"

        // Preferred path: insert `"plugin"` line right after `"package": "...",` line preserving formatting.
        val pkgLineRegex = Regex("""(?m)^([ \t]*)"package"\s*:\s*"(?:[^"\\]|\\.)*"\s*,(?:[ \t]*\r?\n)?""")
        val match = pkgLineRegex.find(text)
        if (match != null) {
            val indent = match.groupValues[1]
            val lineEnd = match.range.last + 1
            val inserted = if (match.value.endsWith("\n")) {
                "$indent\"plugin\": \"$pluginFqn\",$newline"
            } else {
                "$newline$indent\"plugin\": \"$pluginFqn\","
            }
            val candidate = text.substring(0, lineEnd) + inserted + text.substring(lineEnd)
            val parsed = runCatching { Json.parseToJsonElement(candidate).jsonObject }.getOrNull()
            if (parsed == expected) {
                return bom + candidate
            }
        }

        val fallback = prettyJson.encodeToString(JsonObject.serializer(), expected) + newline
        val parsedFallback = Json.parseToJsonElement(fallback).jsonObject
        require(parsedFallback == expected) {
            "Cannot insert plugin declaration into mixin configuration cleanly"
        }
        return bom + fallback
    }

    private fun escapeJavaString(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
