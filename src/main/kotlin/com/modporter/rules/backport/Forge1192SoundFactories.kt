package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * The two static SoundEvent factories and their legacy constructors
 * populate the same location/range/flag triple. Do not inline "new" at
 * the call site: that could initialize SoundEvent before evaluating the
 * arguments. A private static bridge on the already active class keeps
 * each original argument, its conversions and its evaluation order.
 */
internal object Forge1192SoundFactories : Pass {
    override val name = "Forge 1.19.2 sound event factories"
    override val order = 106
    private const val ID = "forge1192-sound-event-factories"
    override val registeredRuleIds = setOf(ID)
    private const val SOUND = "net.minecraft.sounds.SoundEvent"
    private const val LOCATION = "net.minecraft.resources.ResourceLocation"
    private const val BINDING = "An unambiguous static SoundEvent receiver is required"
    private const val HOST = "Sound factories require a closed static method or field on an ordinary class"
    private const val LINKAGE = "Sound factory references or static imports require a separate linkage proof"
    private const val TOKEN = "Sound factory qualification or source positions cannot be preserved"
    private const val SHAPE = "Unsupported SoundEvent factory invocation"
    private const val NAME = "Cannot reserve a private sound factory name in this scope"
    private const val OWNER = "The project can replace a native sound factory or location type"
    private const val GRAPH = "Cannot verify a stable Java source graph for sound events"

    private enum class Factory(val member: String, val arity: Int, val bridge: String) {
        VARIABLE("createVariableRangeEvent", 1, "modporter\$variableSound"),
        FIXED("createFixedRangeEvent", 2, "modporter\$fixedSound");

        fun declaration(nl: String): String {
            val parameter = if (this == FIXED) ", float range" else ""
            val value = if (this == FIXED) ", range" else ""
            return nl + "    private static $SOUND $bridge($LOCATION location$parameter) {" +
                nl + "        return new $SOUND(location$value);" + nl + "    }" + nl
        }
    }

    private data class Edit(val start: Int, val change: Change)
    private val factories = Factory.entries.associateBy { it.member }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun spelling(expr: Expression): String? = when (expr) {
        is NameExpr -> expr.nameAsString
        is FieldAccessExpr -> spelling(expr.scope)?.let { it + "." + expr.nameAsString }
        is TypeExpr -> expr.type.asString()
        else -> null
    }

    private fun candidate(unit: CompilationUnit, receiver: String?): Boolean =
        receiver == SOUND || receiver == "SoundEvent" && unit.imports.any {
            !it.isStatic && (it.nameAsString == SOUND ||
                it.isAsterisk && it.nameAsString == SOUND.substringBeforeLast('.'))
        }

    private fun clear(unit: CompilationUnit, owner: String): Boolean {
        val masks = if (owner == SOUND) setOf("net") else setOf("net", "SoundEvent")
        if (unit.imports.any { it.isAsterisk || it.isStatic || it.name.identifier == "net" }) return false
        if (owner != SOUND && unit.imports.count { it.name.identifier == "SoundEvent" } != 1) return false
        return unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in masks } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString in masks } &&
            unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in masks } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString in masks } &&
            unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in masks }
    }

    private fun host(unit: CompilationUnit, call: MethodCallExpr): ClassOrInterfaceDeclaration? {
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (top.isInterface || top.extendedTypes.isNotEmpty() || top.implementedTypes.isNotEmpty() ||
            top.typeParameters.isNotEmpty() || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        var part: Node = call
        while (true) {
            val parent = part.parentNode.orElse(null) ?: return null
            if (parent === top) break
            if (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent ||
                parent is TypeDeclaration<*> || parent is AnnotationExpr) return null
            part = parent
        }
        return when (part) {
            is FieldDeclaration -> if (part.isStatic) top else null
            is MethodDeclaration -> if (part.isStatic) top else null
            is InitializerDeclaration -> if (part.isStatic) top else null
            else -> null
        }
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val none = PassResult(name, emptyList())
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { text ->
            "SoundEvent" in text && factories.keys.any { it in text }
        }
        if (candidates.isEmpty()) return none
        fun refuse(path: Path, line: Int, why: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, path, line, why)))
        fun first(why: String): PassResult {
            val (file, text) = candidates.entries.first()
            val at = text.lineSequence().indexOfFirst { line -> factories.keys.any { it in line } }
            return refuse(file, at + 1, why)
        }

        val conventional = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = conventional ?: nested?.java ?: return first(GRAPH)
        val main = root.resolve("src/main/java")
        if (graph.filterKeys { it.startsWith(main) } != input) return first(GRAPH)

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val after = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        for ((file, text) in candidates) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return first(GRAPH)
            val unit = parsed.result.get()
            for (imp in unit.imports) {
                if (imp.isStatic && (imp.isAsterisk && imp.nameAsString == SOUND ||
                        factories.keys.any { imp.nameAsString == "$SOUND.$it" }))
                    return refuse(file, imp.begin.get().line, LINKAGE)
            }
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier in factories && candidate(unit, spelling(ref.scope)))
                    return refuse(file, ref.begin.get().line, LINKAGE)
            }
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val edits = mutableListOf<Edit>()
            val used = linkedSetOf<Factory>()
            var end = -1
            var endLine = -1
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val factory = factories[call.nameAsString] ?: continue
                val value = call.scope.orElse(null) ?: continue
                val owner = spelling(value) ?: continue
                if (!candidate(unit, owner)) continue
                val at = value.begin.orElse(null) ?: return first(TOKEN)
                val line = at.line
                if (!clear(unit, owner)) return refuse(file, line, BINDING)
                val type = host(unit, call) ?: return refuse(file, line, HOST)
                if (call.typeArguments.isPresent || call.arguments.size != factory.arity)
                    return refuse(file, line, SHAPE)
                if (factory.bridge in text) return refuse(file, line, NAME)
                if ("\\u" in text || text.any(Character::isIdentifierIgnorable))
                    return refuse(file, line, TOKEN)
                val token = "$owner." + factory.member
                val start = starts.getOrNull(line - 1)?.plus(at.column - 1) ?: return first(TOKEN)
                val last = call.name.end.orElse(null) ?: return first(TOKEN)
                if (last.line != line || last.column - at.column + 1 != token.length ||
                    !text.startsWith(token, start)) return refuse(file, line, TOKEN)
                val brace = type.end.orElse(null) ?: return first(TOKEN)
                end = starts.getOrNull(brace.line - 1)?.plus(brace.column - 1) ?: return first(TOKEN)
                endLine = brace.line
                if (text.getOrNull(end) != '}' || end <= start) return first(TOKEN)
                used += factory
                edits += Edit(start, Change(file, line, "Preserve sound factory argument evaluation",
                    token, factory.bridge, Confidence.HIGH, ID))
            }
            if (edits.isEmpty()) continue
            val nl = if ("\r\n" in text) "\r\n" else "\n"
            val additions = Factory.entries.filter { it in used }.joinToString("") { it.declaration(nl) }
            edits += Edit(end, Change(file, endLine, "Adapt native sound constructors after argument evaluation",
                "}", additions + "}", Confidence.HIGH, ID))
            var rendered = text
            for ((offset, edit) in edits.sortedByDescending { it.start }) {
                if (!rendered.startsWith(edit.before, offset)) return first(TOKEN)
                rendered = rendered.replaceRange(offset, offset + edit.before.length, edit.after)
            }
            if (!parser.parse(rendered).isSuccessful) return first(TOKEN)
            after[file] = rendered
            changes += edits.map { it.change }
        }
        if (changes.isEmpty()) return none
        for (text in graph.values) {
            if ("Mixin" !in text || ("SoundEvent" !in text && "ResourceLocation" !in text)) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return first(GRAPH)
            if (parsed.result.get().findAll(AnnotationExpr::class.java).any {
                    it.name.identifier == "Mixin" &&
                        ("SoundEvent" in it.toString() || "ResourceLocation" in it.toString())
                }) return first(OWNER)
        }
        if (Forge1192NativeOwnerCensus.conflict(root, setOf(SOUND, LOCATION)) != null)
            return refuse(changes.first().file, changes.first().line, OWNER)
        if (write) {
            val published = if (nested == null) Forge1192JavaSources.publishMainWithPeers(root, graph, after)
                else Forge1192JavaSources.publishCoordinates(root, nested, after)
            if (!published) return first(GRAPH)
        }
        return PassResult(name, changes)
    }
}
