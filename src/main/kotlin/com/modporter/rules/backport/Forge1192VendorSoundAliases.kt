package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.TypePatternExpr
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
import kotlinx.serialization.json.longOrNull
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.IdentityHashMap
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Match only real vendor audio objects with identical asset index identity, not audio or EVENT names in general. */
internal class MojangSoundIndex private constructor(private val entries: Map<String, Blob>) {
    internal data class Blob(val sha1: String, val size: Long)
    private val inverse = entries.entries.groupBy({ it.value }, { it.key })

    fun alias(target: MojangSoundIndex, resource: String): String {
        require(resource.matches(Regex("""(?:minecraft:)?[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*""")) &&
            resource.substringAfter(':').split('/').none { it == "." || it == ".." }) { "Invalid vendor sound resource: $resource" }
        val path = resource.substringAfter(':')
        val sourceObject = entries[path]
        val targetObject = target.entries[path]
        if (sourceObject == null) {
            // Replaying this pass may see a canonical target-only alias, but never accept an
            // arbitrary target-only asset without the exact reverse source identity.
            require(targetObject != null && inverse[targetObject]?.isNotEmpty() == true &&
                target.inverse[targetObject] == listOf(path)) { "Unproved source vendor sound: $resource" }
            return resource
        }
        if (targetObject != null) {
            require(targetObject == sourceObject) { "Same-name target vendor sound changed content: $resource" }
            return resource
        }
        val choices = target.inverse[sourceObject].orEmpty()
        require(choices.size == 1) {
            if (choices.isEmpty()) "No identical target vendor sound: $resource"
            else "Ambiguous identical target vendor sound: $resource"
        }
        return if (resource.startsWith("minecraft:")) "minecraft:${choices.single()}" else choices.single()
    }

    companion object {
        private const val prefix = "minecraft/sounds/"
        private val hash = Regex("[a-f0-9]{40}")
        private val path = Regex("""[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*""")
        internal fun parse(input: ByteArray, expectedSha256: String): MojangSoundIndex {
            val seen = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input))
            require(seen == expectedSha256) { "Unexpected reviewed Mojang sound index digest" }
            val doc = Json.parseToJsonElement(input.decodeToString()) as? JsonObject
                ?: throw IllegalArgumentException("Mojang asset index object")
            val objects = doc["objects"] as? JsonObject ?: throw IllegalArgumentException("Mojang asset index objects")
            val audio = linkedMapOf<String,Blob>()
            for ((k,v) in objects) {
                if (!k.startsWith(prefix) || !k.endsWith(".ogg")) continue
                val key = k.removePrefix(prefix).removeSuffix(".ogg")
                require(key.matches(path) && key.split('/').none { it=="." || it==".." }) { "Invalid official sound path" }
                val member = v as? JsonObject ?: throw IllegalArgumentException("Mojang sound member")
                val digest = (member["hash"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val size = (member["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
                require(digest!=null && digest.matches(hash) && size!=null && size>0L) { "Mojang sound object integrity fields" }
                audio[key]=Blob(digest,size)
            }
            require(audio.isNotEmpty()) { "No official audio objects in pinned index" }
            return MojangSoundIndex(audio)
        }
    }
}

internal object Forge1192VendorSoundAliases : Pass {
    override val name = "Forge 1.19.2 identical vendor sound paths"
    override val order = 23
    private const val evidence = "MODPORTER_FORGE1192_REVIEWED_ARTIFACT_DIRECTORY"
    internal const val sourceFilename = "mojang-1.20.1-asset-index-5.json"
    internal const val targetFilename = "mojang-1.19.2-asset-index-1.19.json"
    // SHA-256 of the independently published objects reached from each pinned version manifest.
    internal const val sourceSHA = "0344c87b1976fa9b5435cddab2a1a42c82681edc767b302c5e6c58d856ceb4f6"
    internal const val targetSHA = "ec688c7666eaa7d42090c91969ce99b83d5dc3bea3c88c51294e110a2ce92b41"
    private const val provider = "net.minecraftforge.common.data.SoundDefinitionsProvider"
    private const val definition = "net.minecraftforge.common.data.SoundDefinition"
    private val tokens = Regex(""""(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"""")

    private data class TextEdit(val from: Int, val to: Int, val before: String, val content: String)
    private data class SourceUse(val content: String,val range: com.github.javaparser.Range)
    private data class ResourceUse(val content:String,val primitive:JsonPrimitive)
    private data class Strings(val content:String,val change:String?)
    private fun walk(dir:Path) = if (!Files.isDirectory(dir,NOFOLLOW_LINKS)) emptyList() else Files.walk(dir).use { nodes ->
        nodes.filter { Files.isRegularFile(it,NOFOLLOW_LINKS) }.sorted().toList()
    }

    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)
    internal fun withReviewedIndices(root:Path,dir:Path,write:Boolean)=run(root,write,dir)
    private fun isVanilla(s:String)= ':' !in s || s.startsWith("minecraft:")

    private fun run(root:Path,write:Boolean,reviewed:Path?=null):PassResult {
        val sources = walk(root.resolve("src/main/java")).filter { it.toString().endsWith(".java") }
        val files = listOf(root.resolve("src/main/resources"),root.resolve("src/generated/resources")).flatMap(::walk)
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val output=linkedMapOf<Path,String>()
        val changes=mutableListOf<Change>()
        val ready by lazy {
            val dir=reviewed ?: Path.of(requireNotNull(System.getenv(evidence)?.takeIf { it.isNotBlank() }) {
                "Resolve the two reviewed Mojang asset indices in $evidence"
            })
            require(Files.isDirectory(dir,NOFOLLOW_LINKS)) { "Reviewed indices directory is not an owned directory" }
            fun read(pin:String,expected:String):MojangSoundIndex {
                val p=dir.resolve(pin)
                require(Files.isRegularFile(p,NOFOLLOW_LINKS) && Files.size(p) in 1..10_000_000L) { "Missing reviewed Mojang index $pin" }
                return MojangSoundIndex.parse(Files.readAllBytes(p),expected)
            }
            read(sourceFilename,sourceSHA) to read(targetFilename,targetSHA)
        }
        // A Gradle resource root may be placed anywhere in the worktree. Any
        // visible local Minecraft sound could override a publisher index path.
        // This conservative inventory does not establish external pack priority.
        val ownAssets by lazy {
            try {
                Files.walk(root).use { paths ->
                    paths.map { path ->
                        require(!Files.isSymbolicLink(path)) { "Unproved sound asset inventory through a linked project path: $path" }
                        path.takeIf { Files.isRegularFile(it,NOFOLLOW_LINKS) }
                            ?.toString()?.replace('\\','/')
                    }.filter { it != null && it.endsWith(".ogg") }.toList()
                }
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException("Cannot verify project sound asset inventory", e)
            } catch (e: java.io.UncheckedIOException) {
                throw IllegalArgumentException("Cannot verify project sound asset inventory", e)
            }
        }
        fun overridden(s:String)=ownAssets.any { it?.endsWith("/assets/minecraft/sounds/${s.substringAfter(':')}.ogg") == true }
        fun plan(value:String):String? {
            if(!isVanilla(value) || overridden(value)) return null
            val alias=ready.first.alias(ready.second,value)
            if(alias==value) return null
            require(!overridden(alias)) { "Target audio alias is overridden in authored assets: $value → $alias" }
            return alias
        }
        fun applyInMemory(file:Path,before:String,edits:List<TextEdit>) {
            if(edits.isEmpty())return
            var result=before
            for(e in edits.sortedByDescending { it.from }) {
                val line=before.take(e.from).count { it=='\n' }+1
                result=result.replaceRange(e.from,e.to,e.content)
                changes+=Change(file,line,"Keep byte-identical official audio at its native target asset path",
                    e.before,e.content,Confidence.HIGH,"forge1192-identical-vendor-audio")
            }
            output[file]=result
        }
        try {
            for(file in sources) {
                val before=file.readText()
                if(provider !in before)continue
                val parsed=parser.parse(before)
                require(parsed.isSuccessful && parsed.result.isPresent) { "Sound provider source parse: $file" }
                val uses=sourceUses(parsed.result.get())
                val lines=before.split('\n')
                val edits=uses.mapNotNull { u ->
                    val replacement=plan(u.content) ?: return@mapNotNull null
                    val a=lines.take(u.range.begin.line-1).sumOf { it.length+1 }+u.range.begin.column-1
                    val b=lines.take(u.range.end.line-1).sumOf { it.length+1 }+u.range.end.column
                    require(before.substring(a,b)=="\"${u.content}\"") { "Ambiguous lexical sound literal: $file" }
                    TextEdit(a,b,u.content,"\"$replacement\"")
                }
                applyInMemory(file,before,edits)
            }
            for(file in files) {
                if(file.fileName.toString()!="sounds.json" || file.parent.parent?.fileName?.toString()!="assets")continue
                val before=file.readText()
                val doc=Json.parseToJsonElement(before) as? JsonObject ?: throw IllegalArgumentException("Sound event JSON object: $file")
                val uses=resourceUses(doc)
                val replacement=IdentityHashMap<JsonPrimitive,String>()
                for(u in uses) plan(u.content)?.let { replacement[u.primitive]=it }
                if(replacement.isEmpty())continue
                val ordered=mutableListOf<Strings>()
                strings(doc,replacement,ordered)
                val lex=tokens.findAll(before).toList()
                require(lex.size==ordered.size) { "Ambiguous sound JSON keys or literals: $file" }
                val edits=ordered.mapIndexedNotNull { i,u ->
                    val x=lex[i];val key=(Json.parseToJsonElement(x.value) as? JsonPrimitive)?.content
                    require(key==u.content) { "Unproved lexical sound JSON literal: $file" }
                    u.change?.let { TextEdit(x.range.first,x.range.last+1,u.content,JsonPrimitive(it).toString()) }
                }
                applyInMemory(file,before,edits)
            }
        } catch (e:IllegalArgumentException) {
            return PassResult(name,emptyList(),errors=listOf(e.message ?: "Unproved native asset alias"))
        }
        if(write)output.forEach { (p,new)->p.writeText(new) }
        return PassResult(name,changes)
    }

    private fun sourceUses(unit:CompilationUnit):List<SourceUse> {
        if(unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString==provider }!=1)return emptyList()
        val cls=unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if(cls.extendedTypes.singleOrNull()?.asString()!="SoundDefinitionsProvider")return emptyList()
        require(cls.findAll(ClassOrInterfaceDeclaration::class.java).size==1 && cls.implementedTypes.isEmpty() &&
            cls.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent } &&
            cls.getMethodsByName("sound").isEmpty() && unit.imports.none { it.isStatic && (it.isAsterisk || it.name.identifier=="sound") }) {
            "Unproved native sound factory owner"
        }
        val method=cls.getMethodsByName("registerSounds").singleOrNull() ?: return emptyList()
        require(!method.isStatic && method.type.isVoidType && method.parameters.isEmpty() &&
            method.annotations.any { it.nameAsString=="Override" }) { "Unproved native sound registration callback" }
        val usedNames=setOf("SoundType","SoundDefinition","SoundDefinitionsProvider")
        require(cls.findAll(VariableDeclarator::class.java).none { it.nameAsString in usedNames } &&
            cls.findAll(Parameter::class.java).none { it.nameAsString in usedNames } &&
            cls.findAll(TypeDeclaration::class.java).none { it.nameAsString in usedNames } &&
            cls.findAll(TypeParameter::class.java).none { it.nameAsString in usedNames } &&
            cls.findAll(TypePatternExpr::class.java).none { it.nameAsString in usedNames }) { "Native sound types are shadowed" }
        fun imported(q:String)=unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString==q }==1
        return method.findAll(MethodCallExpr::class.java).mapNotNull { call ->
            if(call.nameAsString!="sound" || call.scope.isPresent) return@mapNotNull null
            require(call.arguments.size==1 || call.arguments.size==2) { "Unproved native sound factory argument shape" }
            if(call.arguments.size==2) {
                val kind=call.arguments[1].toString()
                val owner=kind.substringBeforeLast('.',"")
                val proven=when(owner) {
                    "SoundType" -> imported("$definition.SoundType")
                    "SoundDefinition.SoundType" -> imported(definition)
                    "$definition.SoundType" -> true
                    else -> false
                }
                require(proven && kind.substringAfterLast('.') in setOf("SOUND","EVENT")) { "Unproved native sound file/event type" }
                if(kind.endsWith(".EVENT"))return@mapNotNull null
            }
            val literal=call.arguments[0] as? StringLiteralExpr ?: throw IllegalArgumentException("Unproved native sound file resource")
            val v=literal.asString()
            if(!isVanilla(v))return@mapNotNull null
            SourceUse(v,literal.range.orElseThrow())
        }
    }

    private fun resourceUses(doc:JsonObject):List<ResourceUse> {
        val out=mutableListOf<ResourceUse>()
        fun add(n:JsonElement?) {
            val v=(n as? JsonPrimitive)?.takeIf { it.isString } ?: throw IllegalArgumentException("Unproved sound name")
            if(isVanilla(v.content))out+=ResourceUse(v.content,v)
        }
        for((_,raw) in doc){
            val event=raw as? JsonObject ?: throw IllegalArgumentException("Unproved sound event entry")
            val array=event["sounds"] ?: continue
            require(array is JsonArray) { "Unproved sound array" }
            for(n in array) {
                if(n is JsonPrimitive) { add(n); continue }
                val o=n as? JsonObject ?: throw IllegalArgumentException("Unproved sound array item")
                val kind=o["type"]
                if(kind==null) add(o["name"]) else {
                    val type=(kind as? JsonPrimitive)?.takeIf { it.isString }?.content
                    require(type in setOf("sound","event")) { "Unproved sound file/event resource" }
                    if(type=="sound")add(o["name"])
                }
            }
        }
        return out
    }

    private fun strings(x:JsonElement,replacements:IdentityHashMap<JsonPrimitive,String>,out:MutableList<Strings>) {
        when(x) {
            is JsonObject -> x.forEach { (k,v)->out+=Strings(k,null);strings(v,replacements,out) }
            is JsonArray -> x.forEach { strings(it,replacements,out) }
            is JsonPrimitive -> if(x.isString)out+=Strings(x.content,replacements[x])
        }
    }
}
