package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Transport only the native ordered, short-circuit loot OR callback and its serialized condition ID. */
internal object Forge1192LootAlternatives : Pass {
    override val name = "Forge 1.19.2 loot OR condition ownership"
    override val order = 27
    private const val nativePackage = "net.minecraft.world.level.storage.loot.predicates"
    private const val oldSimple = "AnyOfCondition"
    private const val nativeSimple = "AlternativeLootItemCondition"
    private const val oldOwner = "$nativePackage.$oldSimple"
    private const val nativeOwner = "$nativePackage.$nativeSimple"
    private val nativeIdentifiers = setOf("any_of", "minecraft:any_of")
    private val token = Regex(""""(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"""")

    private data class Edit(val start: Int, val end: Int, val value: String)
    private data class RawString(val content: String, val replacement: String?)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun walk(dir: Path, ext: String) = if (!Files.isDirectory(dir)) emptyList() else Files.walk(dir).use { nodes ->
        nodes.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(ext) }.sorted().toList()
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val java = root.resolve("src/main/java")
        val javaFiles = walk(java, ".java")
        val scopes = javaFiles.map { java.relativize(it.parent).joinToString(".") }.toSet()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val pending = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        fun reject(path: Path, reason: String) =
            PassResult(name, emptyList(), errors = listOf("Unproved native loot OR ($reason): $path"))
        for (file in javaFiles) {
            val before = file.readText()
            if (oldSimple !in before) continue
            val result = parser.parse(before)
            val u = result.result.orElse(null) ?: return reject(file, "Java parse")
            if (!result.isSuccessful) return reject(file, "Java parse")
            val explicit = u.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == oldSimple }
            val wildcards = u.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
            if (explicit.isNotEmpty() && explicit.singleOrNull()?.nameAsString != oldOwner) continue
            if (explicit.isEmpty() && nativePackage !in wildcards) continue
            val simple = u.findAll(NameExpr::class.java).filter { it.nameAsString == oldSimple }
            if (simple.isEmpty() && explicit.isEmpty()) continue
            if (simple.isEmpty() || u.imports.any { it.isStatic && (it.isAsterisk || it.nameAsString.startsWith("$oldOwner.")) } ||
                (explicit.isEmpty() && wildcards.any { it != nativePackage && it !in scopes }) ||
                javaFiles.any { it.fileName.toString() in setOf("$oldSimple.java", "$nativeSimple.java") } ||
                u.imports.any { !it.isAsterisk && it.name.identifier == nativeSimple && it.nameAsString != nativeOwner })
                return reject(file, "actual unshadowed owner")
            val banned = setOf(oldSimple, nativeSimple)
            val exactProvider = u.imports.any {
                !it.isStatic && !it.isAsterisk && it.nameAsString=="net.minecraftforge.common.data.GlobalLootModifierProvider"
            }
            if (u.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
                    cls.implementedTypes.isNotEmpty() || cls.extendedTypes.isNotEmpty() &&
                        (!exactProvider || cls.extendedTypes.singleOrNull()?.asString()!="GlobalLootModifierProvider")
                } || u.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent })
                return reject(file,"no unknown inherited owner shadow")
            if (u.findAll(TypeDeclaration::class.java).any { it.nameAsString in banned } ||
                u.findAll(VariableDeclarator::class.java).any { it.nameAsString in banned } ||
                u.findAll(Parameter::class.java).any { it.nameAsString in banned } ||
                u.findAll(TypeParameter::class.java).any { it.nameAsString in banned } ||
                u.findAll(TypePatternExpr::class.java).any { it.nameAsString in banned } ||
                u.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == oldSimple })
                return reject(file, "no shadow/other use of builder type")
            val edits = mutableListOf<Edit>()
            val lines = before.split('\n')
            fun edit(n: Node, expected: String, after: String): Boolean {
                val pos = n.range.orElse(null) ?: return false
                val from = lines.take(pos.begin.line-1).sumOf { it.length+1 } + pos.begin.column - 1
                val to = lines.take(pos.end.line-1).sumOf { it.length+1 } + pos.end.column
                if (from !in 0 until to || to > before.length || before.substring(from,to) != expected) return false
                edits += Edit(from,to,after)
                return true
            }
            for (scope in simple) {
                val call = scope.parentNode.orElse(null) as? MethodCallExpr ?: return reject(file, "simple static factory")
                if (call.scope.orElse(null) !== scope || call.nameAsString != "anyOf" || call.typeArguments.isPresent ||
                    !edit(scope,oldSimple,nativeSimple) || !edit(call.name,"anyOf","alternative"))
                    return reject(file, "reviewed factory API")
                changes += Change(file, scope.range.orElseThrow().begin.line, "Keep ordered short-circuit loot OR in native 1.19.2",
                    "$oldSimple.anyOf", "$nativeSimple.alternative", Confidence.HIGH, "forge1192-loot-native-or")
            }
            val oldImport = explicit.singleOrNull()
            if (oldImport != null) {
                if (u.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == nativeOwner }) {
                    if (!edit(oldImport.name,oldOwner,nativeOwner)) return reject(file, "exact old import")
                } else if (!edit(oldImport,"import $oldOwner;","")) return reject(file, "exact redundant old import")
            }
            var after = before
            for (e in edits.sortedByDescending { it.start }) after = after.replaceRange(e.start,e.end,e.value)
            if (!parser.parse(after).isSuccessful) return reject(file, "target Java parse")
            pending[file] = after
        }
        for (base in listOf(root.resolve("src/main/resources/data"), root.resolve("src/generated/resources/data"))) {
            for (file in walk(base,".json")) {
                val relative = base.relativize(file)
                if (relative.nameCount < 3) continue
                val kind = relative.getName(1).toString()
                if (kind !in setOf("loot_modifiers","loot_tables","predicates")) continue
                val before = file.readText()
                if ("any_of" !in before && "\\u" !in before) continue
                val json = try { Json.parseToJsonElement(before) } catch (_: IllegalArgumentException) { return reject(file,"native resource parse") }
                val mapped = IdentityHashMap<JsonPrimitive,String>()
                try { readResource(json,kind,mapped) } catch (e: IllegalArgumentException) {
                    return reject(file,e.message ?: "known conditions")
                }
                if (mapped.isEmpty()) continue
                val decoded = mutableListOf<RawString>()
                strings(json,mapped,decoded)
                val bare = token.findAll(before).toList()
                if (bare.size != decoded.size) return reject(file, "ambiguous JSON strings or duplicate keys")
                var after = before
                for (i in bare.indices.reversed()) {
                    val hit = bare[i]
                    val value = (Json.parseToJsonElement(hit.value) as? JsonPrimitive)?.content ?: return reject(file,"JSON string token")
                    if (value != decoded[i].content) return reject(file,"unproved exact JSON token range")
                    val replacement = decoded[i].replacement ?: continue
                    after = after.replaceRange(hit.range.first,hit.range.last+1,JsonPrimitive(replacement).toString())
                    val line = before.take(hit.range.first).count { it=='\n' }+1
                    changes += Change(file,line,"Keep the native loot OR condition ID and authored term ordering",value,replacement,
                        Confidence.HIGH,"forge1192-loot-native-or")
                }
                pending[file] = after
            }
        }
        if(write) pending.forEach { (file,after) -> file.writeText(after) }
        return PassResult(name,changes)
    }

    private fun strings(n: JsonElement,mapped: IdentityHashMap<JsonPrimitive,String>,out: MutableList<RawString>) {
        when(n) {
            is JsonObject -> n.forEach { (k,v) -> out += RawString(k,null);strings(v,mapped,out) }
            is JsonArray -> n.forEach { strings(it,mapped,out) }
            is JsonPrimitive -> if(n.isString) out += RawString(n.content,mapped[n])
        }
    }

    private fun id(o: JsonObject,k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun standard(s: String?): String? = if (s?.contains(':') == true) s.takeIf { it.startsWith("minecraft:") }?.substringAfter(':') else s
    private fun condition(n: JsonElement,mapped: IdentityHashMap<JsonPrimitive,String>) {
        val o=n as? JsonObject ?: return
        val ident = (o["condition"] as? JsonPrimitive)?.takeIf { it.isString } ?: return
        when(standard(ident.content)) {
            "any_of" -> {
                require(ident.content in nativeIdentifiers && o.keys==setOf("condition","terms")) { "exact native OR object shape" }
                val terms = o["terms"] as? JsonArray ?: throw IllegalArgumentException("native loot OR terms array")
                require(terms.all { it is JsonObject && id(it,"condition")!=null }) { "typed ordered loot OR terms" }
                mapped[ident] = if (ident.content.startsWith("minecraft:")) "minecraft:alternative" else "alternative"
                terms.forEach { condition(it,mapped) }
            }
            "alternative", "all_of" -> (o["terms"] as? JsonArray)?.forEach { condition(it,mapped) }
            "inverted" -> o["term"]?.let { condition(it,mapped) }
        }
    }
    private fun conditions(o:JsonObject,mapped:IdentityHashMap<JsonPrimitive,String>) =
        (o["conditions"] as? JsonArray)?.forEach { condition(it,mapped) }
    private fun functions(o:JsonObject,mapped:IdentityHashMap<JsonPrimitive,String>) =
        (o["functions"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach {
            if(standard(id(it,"function"))!=null) conditions(it,mapped)
        }
    private fun entries(o:JsonObject,k:String,mapped:IdentityHashMap<JsonPrimitive,String>) {
        (o[k] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach {
            val type=standard(id(it,"type")) ?: return@forEach
            if(type !in setOf("item","tag","loot_table","dynamic","empty","group","sequence","alternatives")) return@forEach
            conditions(it,mapped); functions(it,mapped)
            if(type in setOf("group","sequence","alternatives")) entries(it,"children",mapped)
        }
    }
    private fun readResource(n: JsonElement, kind: String,mapped: IdentityHashMap<JsonPrimitive,String>) {
        if(kind=="predicates") {
            if(n is JsonArray) n.forEach { condition(it,mapped) } else condition(n,mapped)
            return
        }
        val root = n as? JsonObject ?: return
        if(kind=="loot_modifiers") {
            if (id(root,"type")!=null) conditions(root,mapped)
            return
        }
        functions(root,mapped)
        (root["pools"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach {
            conditions(it,mapped);functions(it,mapped);entries(it,"entries",mapped)
        }
    }
}
