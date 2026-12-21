package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/** Paired native Class<T> deserializers and, on the canonical ABI, typed Gson value accessors. */
internal class Forge1122NativeJsonUtilsPass(
    private val sourceAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val gsonAbi: String? = System.getenv("MODPORTER_FORGE1122_GSON_ABI"),
    private val dependencies: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val canonicalJsonTargetAbi: String? = System.getenv(CANONICAL_JSON_TARGET_ABI_ENV)
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 native Class Gson parse"
    override val order = 97
    override val registeredRuleIds = setOf(RULE)
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = run(projectDir,false)
    override fun apply(projectDir: Path) = run(projectDir,true)

    private fun run(project: Path,write: Boolean): PassResult {
        val trace=RuleExecution()
        val changes=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if (!Files.isDirectory(root,NOFOLLOW_LINKS)) return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val parser=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
            val escapedParser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
                .setPreprocessUnicodeEscapes(true))
            val files=Files.walk(root).use {list ->
                list.filter {Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")}.sorted().toList()
            }
            class Inputs(val source: Path,val target: Path,val gson: Path,val roots: List<PinnedSourceRoots>,val targetSha: String) {
                fun verify() {
                    require(Forge1122StatePropertiesPass.verifyAbi(source.toString())==source)
                    pin(target,targetSha)
                    pin(gson,GSON_SHA)
                    guard(root)
                    roots.forEach {it.verify();guard(it.root)}
                }
            }
            val authorized=lazy {
                val selectedTarget=canonicalJsonTargetAbi ?: targetAbi
                if(sourceAbi==null || selectedTarget==null || gsonAbi==null) null
                else Inputs(Path.of(sourceAbi),Path.of(selectedTarget),Path.of(gsonAbi),PinnedSourceRoots.read(dependencies),
                    if(canonicalJsonTargetAbi==null) HISTORICAL_TARGET_SHA else CANONICAL_JSON_TARGET_SHA).also {
                    it.verify()
                    JsonUtilsNativePairAbi.verify(it.source,it.target)
                }
            }
            for(file in files) {
                require(file.toRealPath()==file)
                val bytes=Files.readAllBytes(file)
                val raw=bytes.decodeToString(throwOnInvalidSequence=true)
                val escaped=Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)
                val allowLookup=canonicalJsonTargetAbi!=null
                val names=if(allowLookup) LOOKUPS+OLD else setOf(OLD)
                if(!escaped && (OLD_OWNER !in raw || names.none {it in raw})) continue
                val parsed=if(escaped) escapedParser.parse(raw) else parser.parse(raw)
                val unit=parsed.result.orElse(null)
                fun candidate(u: CompilationUnit) = u.imports.any {it.nameAsString==OLD_OWNER || it.nameAsString.startsWith("$OLD_OWNER.")} ||
                    u.findAll(MethodCallExpr::class.java).any { it.nameAsString in names && it.scope.orElse(null)?.toString()==OLD_OWNER }
                if(unit==null || !parsed.isSuccessful || !candidate(unit)) continue
                val match=trace.match(RULE,file,1)
                if(escaped) { match.refuse("escaped native JsonUtils use has no proved original token positions");continue }
                val inputs=authorized.value
                if(inputs==null) {match.refuse("exact old, target and Gson compile inputs were not all supplied");continue}
                val plan=plan(unit,names)
                if(plan==null) {match.refuse("native JsonUtils import/qualifier, Class literal, or complete use scope is unproved");continue}
                val updated=runCatching {EntityPositionTokenEdits.apply(raw,emptyList(),plan.edits)}.getOrNull()
                if(updated==null) {match.refuse("native JsonUtils token spelling is not byte-preserving");continue}
                val two=runCatching {
                    val path=file.fileName.toString()
                    val before=JsonUtilsJavacPair.prove(listOf(inputs.source,inputs.gson),path,raw,true,plan.count,allowLookup)
                    val after=JsonUtilsJavacPair.prove(listOf(inputs.target,inputs.gson),path,updated,false,plan.count,allowLookup)
                    require(before==after) {"instantiated types or surrounding invocation bindings differ"}
                }
                if(two.isFailure) {match.refuse(two.exceptionOrNull()?.message ?: "native paired attribution failed");continue}
                if(write) {
                    inputs.verify()
                    fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes)
                    require(unchanged()) {"source changed: $file"}
                    val temp=Files.createTempFile(file.parent,".modporter-native-json-",".stage")
                    try {
                        Files.writeString(temp,updated)
                        Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                        require(unchanged()) {"source changed before atomic replacement: $file"}
                        Files.move(temp,file,ATOMIC_MOVE,REPLACE_EXISTING)
                    } finally {Files.deleteIfExists(temp)}
                }
                match.accept()
                changes+=if(plan.lookup) Change(file,1,"Native JSON utility ownership and typed Gson accessors",OLD_OWNER,TARGET_OWNER,Confidence.HIGH,RULE)
                    else Change(file,1,"Native Class Gson deserializer",OLD,NEW,Confidence.HIGH,RULE)
            }
        } catch(failure:Exception) {
            errors+=failure.message ?: failure.javaClass.simpleName
        }
        return trace.recordIn(PassResult(name,changes,errors=errors))
    }

    private data class Plan(val edits: List<Forge1122NativePlayerPositionAlias.Rename>,val count: Int,val lookup:Boolean)

    private fun plan(unit: CompilationUnit,names:Set<String>): Plan? {
        val imported = unit.imports.singleOrNull {it.nameAsString==OLD_OWNER && !it.isStatic && !it.isAsterisk} ?: return null
        if(unit.imports.any {it!==imported && (it.nameAsString.startsWith("$OLD_OWNER.") || it.nameAsString.endsWith(".JSONUtils") ||
                it.isStatic && it.nameAsString==OLD_OWNER)})return null
        if(unit.findAll(StringLiteralExpr::class.java).any {it.asString() in setOf(OLD,OLD_OWNER,"JsonUtils")})return null
        val calls=unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in names &&
            (it.scope.orElse(null) as? NameExpr)?.nameAsString=="JsonUtils" }
        if(calls.isEmpty() || calls.any {
                if(it.nameAsString==OLD) it.arguments.size !in 3..4 || !it.getArgument(2).isClassExpr
                else it.arguments.size !in 2..3
            })return null
        val qualifiers=calls.map {(it.scope.orElseThrow() as NameExpr).name}
        val oldUses=unit.findAll(SimpleName::class.java).filter {it.identifier=="JsonUtils"}
        if(oldUses.size!=qualifiers.size || oldUses.any {node -> qualifiers.none {it===node}} ||
            unit.findAll(SimpleName::class.java).any {it.identifier=="JSONUtils"})return null
        val edits=mutableListOf(Forge1122NativePlayerPositionAlias.Rename(imported.name.range.orElseThrow(),OLD_OWNER,TARGET_OWNER))
        for (i in calls.indices) {
            edits+=Forge1122NativePlayerPositionAlias.Rename(qualifiers[i].range.orElseThrow(),"JsonUtils","JSONUtils")
            if(calls[i].nameAsString==OLD) edits+=Forge1122NativePlayerPositionAlias.Rename(calls[i].name.range.orElseThrow(),OLD,NEW)
        }
        return Plan(edits,calls.size,calls.any{it.nameAsString!=OLD})
    }

    private fun guard(root: Path) {
        Forge1122NativeOwnerSourceGuard.check(root,mapOf(
            "net.minecraft.util" to setOf("JsonUtils","JSONUtils"),
            "com.google.gson" to setOf("Gson","TypeAdapter","JsonParseException","JsonElement","JsonObject","JsonArray","JsonPrimitive","JsonNull","JsonSyntaxException"),
            "com.google.gson.stream" to setOf("JsonReader"),
        ))
    }

    private fun pin(path: Path,sha: String) {
        require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS))
        val hash=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use { input ->
            val buffer=ByteArray(65536)
            while(true){val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n)}
        }
        require(HexFormat.of().formatHex(hash.digest())==sha) {"unrecognized stock JsonUtils compile input: $path"}
        JarFile(path.toFile()).use {jar ->
            require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)
        }
    }

    companion object {
        const val RULE="forge1122-1165.native-jsonutils-class-gson"
        private const val OLD_OWNER="net.minecraft.util.JsonUtils"
        private const val TARGET_OWNER="net.minecraft.util.JSONUtils"
        private val LOOKUPS=setOf("getString","getInt","getFloat","getBoolean","getJsonArray","getJsonObject")
        private const val OLD="gsonDeserialize"
        private const val NEW="fromJson"
        const val CANONICAL_JSON_TARGET_ABI_ENV="MODPORTER_FORGE1122_JSON_TARGET_ABI"
        private const val CANONICAL_JSON_TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        private const val HISTORICAL_TARGET_SHA="4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8"
        private const val GSON_SHA="c6221763bd79c4f1c3dc7f750b5f29a0bb38b367b81314c4f71896e340c40825"
    }
}
