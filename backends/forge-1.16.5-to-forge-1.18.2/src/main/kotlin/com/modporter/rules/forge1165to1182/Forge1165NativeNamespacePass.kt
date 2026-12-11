package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.ClassTree
import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.util.TreePath
import com.sun.source.tree.Tree
import com.sun.source.tree.TypeParameterTree
import com.sun.source.tree.VariableTree
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile
import javax.lang.model.element.Modifier
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Proof work observed in direct route tests; no command-line switch. */
internal enum class Forge1165NamespaceProofWork { MAPPING_PIN, MAPPING_TEXT, CLASS_CATALOGUE, TARGET_PACKAGE_OR_TYPE, TARGET_SOURCE_BINDING }
internal data class Forge1165MappingIO(
    val readBytes:Int, val fullPayloadBytes:Int, val decodedTextChars:Int, val scratchBufferBytes:Int,
)

/**
 * Source namespace only. It never substitutes a removed class, a changed class kind,
 * a member, or a new gameplay behavior. The target build remains a distinct gate.
 */
internal class Forge1165NativeNamespacePass private constructor(
    private val sourceSdk: Path,
    private val targetSdk: Path,
    private val tsrg: Path,
    private val official: Path,
    private val revalidateForgePair: () -> Unit,
    private val marker: Path,
    private val markerPreimage: String,
    private val cornerMode: Boolean,
    private val angleMode: Boolean,
    private val clampMode: Boolean,
    private val scalarMode: Boolean,
    private val voxelMode: Boolean,
    private val interactionMode: Boolean,
    private val interpolationMode: Boolean,
    private val hsvMode: Boolean,
    private val terrainMode: Boolean,
    private val uuidMode: Boolean,
    private val jsonInputs: Forge1165To1182PinnedSdkPair.GsonAncestors?,
    private val utilInputs: Forge1165To1182PinnedSdkPair.GuavaAncestors?,
    private val observeProof: ((Forge1165NamespaceProofWork) -> Unit)?,
    private val observeMappingIO: ((Forge1165MappingIO) -> Unit)?,
) : Pass {
    private val jsonMode=jsonInputs!=null
    private val utilMode=utilInputs!=null
    override val name = modeName(cornerMode,angleMode,clampMode,scalarMode,voxelMode,interactionMode,jsonMode,interpolationMode,hsvMode,utilMode,terrainMode,uuidMode)
    private val mathMode = angleMode || clampMode || scalarMode || interpolationMode || hsvMode || terrainMode
    private val evidenceProfile = when {
        cornerMode -> cornerProfile
        angleMode -> angleProfile
        clampMode -> clampProfile
        scalarMode -> scalarProfile
        voxelMode -> voxelProfile
        interactionMode -> interactionProfile
        jsonMode -> jsonProfile
        utilMode -> utilProfile
        interpolationMode -> interpolationProfile
        hsvMode -> hsvProfile
        terrainMode -> terrainProfile
        uuidMode -> uuidProfile
        else -> null
    }
    private val mathSignatures=when {
        interpolationMode -> Forge1165NativeStaticMathContracts.interpolation
        hsvMode -> Forge1165NativeStaticMathContracts.hsvPipeline
        terrainMode -> Forge1165NativeStaticMathContracts.terrain
        scalarMode -> Forge1165NativeStaticMathContracts.scalars
        angleMode -> Forge1165NativeStaticMathContracts.angles
        clampMode -> Forge1165NativeStaticMathContracts.clamp
        else -> emptySet()
    }
    private val mathNames=mathSignatures.mapTo(linkedSetOf()) { it.name }
    override val order = 99
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Edit(val from: Int,val to: Int,val before: String,val after: String,val constructorFactory:Boolean=false,val mathSignature:Forge1165NativeStaticMathContracts.Signature?=null,val voxelBox:List<Long>?=null,val voxelOperand:Boolean=false,val interaction:Forge1165NativeInteractionContracts.Contract?=null,val interactionConsumer:Boolean=false,val json:Forge1165NativeJsonContracts.Edge?=null,val util:Forge1165NativeUtilMakeContracts.Binding?=null,val uuid:Boolean=false)
    private data class Snapshot(val path: Path, val raw: String) {
        val uri: URI = path.toUri()
        fun source(): JavaFileObject = object : SimpleJavaFileObject(uri, JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = raw
        }
    }
    private val simple = Regex("[a-zA-Z_$][a-zA-Z0-9_$]*")
    private val fullyNamed = Regex("[a-zA-Z_$][a-zA-Z0-9_$]*(\\.[a-zA-Z_$][a-zA-Z0-9_$]*)+")
    private val pinTsrg = "8e6553b5c9136c83edae0d5eb1094a01b1a9c929b4cddf26e7c58dd664b88be8"
    private val pinOfficial = "7931ed6d723eceb1d621d05a76e10ddf643bf468c6ecf1c4ecf377bd72cf8b8c"

    private fun requirePhysical(path: Path) {
        require(path.isAbsolute && path.toRealPath() == path && Files.isRegularFile(path, NOFOLLOW_LINKS)) {
            "Namespace authority is not a physical file"
        }
    }
    private data class PhysicalIdentity(val key:Any,val size:Long,val modified:java.nio.file.attribute.FileTime)
    private fun identity(file:Path):PhysicalIdentity {
        requirePhysical(file)
        val attr=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        return PhysicalIdentity(requireNotNull(attr.fileKey()) { "Native tool input lacks physical identity" },attr.size(),attr.lastModifiedTime())
    }
    private fun rejectIndirectClasspath(file:Path) {
        java.util.jar.JarFile(file.toFile(),false).use { jar ->
            val attrs=jar.manifest?.mainAttributes
            require(attrs?.getValue(java.util.jar.Attributes.Name.CLASS_PATH)==null &&
                attrs?.getValue(java.util.jar.Attributes.Name.MULTI_RELEASE)==null) {
                "Native namespace SDK must not contain an indirect or multi-release classpath"
            }
        }
    }
    private fun readPhysical(path:Path,cap:Int):String {
        requirePhysical(path)
        return Files.newInputStream(path,java.nio.file.StandardOpenOption.READ,NOFOLLOW_LINKS).use {
            val bytes=it.readNBytes(cap+1)
            require(bytes.size<=cap) { "Physical source input exceeds byte limit" }
            bytes.decodeToString(throwOnInvalidSequence=true)
        }
    }
    private val mappingLimit = 16_000_000

    private fun mappingDigestMatches(digest:ByteArray,expected:String) {
        require(HexFormat.of().formatHex(digest)==expected) {
            "Namespace mapping does not match independently pinned producer bytes"
        }
    }
    private fun pinned(path: Path, expected: String): String {
        observeProof?.invoke(Forge1165NamespaceProofWork.MAPPING_PIN)
        requirePhysical(path)
        val bytes=Files.newInputStream(path,java.nio.file.StandardOpenOption.READ,NOFOLLOW_LINKS).use {
            it.readNBytes(mappingLimit+1)
        }
        require(bytes.size<=mappingLimit) { "Unexpected mapping inventory size" }
        mappingDigestMatches(MessageDigest.getInstance("SHA-256").digest(bytes),expected)
        observeProof?.invoke(Forge1165NamespaceProofWork.MAPPING_TEXT)
        val text=bytes.decodeToString(throwOnInvalidSequence=true)
        observeMappingIO?.invoke(Forge1165MappingIO(bytes.size,bytes.size,text.length,0))
        return text
    }
    private fun verifyMappingPin(path:Path,expected:String) {
        observeProof?.invoke(Forge1165NamespaceProofWork.MAPPING_PIN)
        requirePhysical(path)
        val digest=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(65536)
        var total=0
        Files.newInputStream(path,java.nio.file.StandardOpenOption.READ,NOFOLLOW_LINKS).use { input ->
            while(true) {
                val remaining=mappingLimit+1-total
                val count=input.read(buffer,0,minOf(remaining,buffer.size))
                if(count<0) break
                if(count==0) continue
                total+=count
                require(total<=mappingLimit) { "Unexpected mapping inventory size" }
                digest.update(buffer,0,count)
            }
        }
        // These are fixed SHA pins of the known producer text. The full byte check
        // still runs; a check-only caller doesn't need to materialize that text.
        observeMappingIO?.invoke(Forge1165MappingIO(total,0,0,buffer.size))
        mappingDigestMatches(digest.digest(),expected)
    }
    private fun catalog(): Map<String,String> {
        observeProof?.invoke(Forge1165NamespaceProofWork.CLASS_CATALOGUE)
        val rawOld = pinned(tsrg, pinTsrg)
        val rawOfficial = pinned(official, pinOfficial)
        fun unique(rows: Sequence<Pair<String,String>>): Map<String,String> = buildMap {
            rows.forEach { (a,b) -> require(put(a,b) == null) { "Ambiguous producer mapping" } }
        }
        val old = unique(rawOld.lineSequence().filter { it.isNotEmpty() && !it.first().isWhitespace() }
            .map { line -> val (raw,named)=line.split(" "); named.replace('/','.') to raw })
        val moj = unique(rawOfficial.lineSequence().filter { it.isNotEmpty() && !it.first().isWhitespace() && !it.startsWith('#') }
            .map { line -> val (named,raw)=line.removeSuffix(":").split(" -> "); raw to named })
        val result = ZipFile(sourceSdk.toFile()).use { a -> ZipFile(targetSdk.toFile()).use { b ->
            old.mapNotNull { (from,obf) ->
                val toBinary = moj[obf] ?: return@mapNotNull null
                val fromSource = from.replace('$','.')
                val toSource = toBinary.replace('$','.')
                if (fromSource == toSource || anyInvalid(fromSource) || anyInvalid(toSource)) return@mapNotNull null
                if (a.getEntry(from.replace('.','/')+".class") == null ||
                    b.getEntry(toBinary.replace('.','/')+".class") == null) return@mapNotNull null
                fromSource to toSource
            }
        } }
        val olds=result.groupingBy { it.first }.eachCount()
        val news=result.groupingBy { it.second }.eachCount()
        return result.filter { olds[it.first]==1 && news[it.second]==1 }.toMap()
    }
    private fun anyInvalid(name: String) = !fullyNamed.matches(name) || '$' in name ||
        !(name.startsWith("net.minecraft.") || name.startsWith("com.mojang.blaze3d."))

    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try { inspect(projectDir, write) }
        catch (ex: Exception) { PassResult(name, emptyList(), errors=listOf(ex.message ?: "Native namespace evidence failed")) }
    }
    private fun inspect(projectDir: Path, write: Boolean): PassResult {
        val sdkSnapshot=(listOf(sourceSdk,targetSdk,tsrg,official,marker)+listOfNotNull(jsonInputs?.oldJar,jsonInputs?.targetJar,utilInputs?.oldJar,utilInputs?.targetJar)).associateWith(::identity)
        revalidateForgePair(); rejectIndirectClasspath(sourceSdk); rejectIndirectClasspath(targetSdk)
        jsonInputs?.let {
            it.revalidate(); rejectIndirectClasspath(it.oldJar); rejectIndirectClasspath(it.targetJar)
            Forge1165NativeJsonContracts.rejectShadowingSdk(sourceSdk)
            Forge1165NativeJsonContracts.rejectShadowingSdk(targetSdk)
        }
        utilInputs?.let {
            it.revalidate(); rejectIndirectClasspath(it.oldJar); rejectIndirectClasspath(it.targetJar)
        }
        require(readPhysical(marker,16384)==markerPreimage) { "Native namespace selection changed" }
        // Static math needs exact producer mapping identities, not their decoded text.
        val namedCatalogue=if(mathMode) {
            verifyMappingPin(tsrg,pinTsrg)
            verifyMappingPin(official,pinOfficial)
            emptyMap()
        } else catalog()
        val frozenInteractionOwners=if (interactionMode)
            Forge1165NativeInteractionContracts.Contract.entries.map { it.oldOwner }.toSet() else emptySet()
        val replacements=when {
            voxelMode -> namedCatalogue.filterKeys {
                it == Forge1165NativeVoxelBoxes.oldBlock || it == Forge1165NativeVoxelBoxes.oldShape
            }
            interactionMode -> namedCatalogue.filterKeys { it in frozenInteractionOwners }
            jsonMode -> namedCatalogue.filterKeys { it==Forge1165NativeJsonContracts.oldOwner }
            utilMode || uuidMode -> namedCatalogue.filterKeys { it==Forge1165NativeUtilMakeContracts.oldOwner }
            else -> namedCatalogue
        }
        val root=projectDir.toAbsolutePath().normalize()
        require(root.toRealPath()==root) { "Project root has redirected identity" }
        val src=root.resolve("src/main/java")
        if (!Files.exists(src,NOFOLLOW_LINKS)) return PassResult(name,emptyList())
        require(src.toRealPath()==src) { "Redirected author source root" }
        checkSourceRootClosure(root,src)
        var total=0L
        val snapshots=Files.walk(src).use { paths -> paths.sorted().map { p ->
            require(!Files.isSymbolicLink(p)) { "Project contains redirected source" }
            p
        }.filter { it.fileName.toString().endsWith(".java") && Files.isRegularFile(it,NOFOLLOW_LINKS) }
            .map {
                val n=Files.size(it); require(n<=2_097_152 && total+n<=12_582_912) { "Source attribution cohort exceeds limit" }
                total+=n; Snapshot(it,readPhysical(it,2_097_152))
            }.toList() }
        if (snapshots.isEmpty()) return PassResult(name,emptyList())
        val byUri=snapshots.associateBy { it.uri }
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "A full JDK is required for native symbol attribution" }
        val stages=linkedMapOf<Snapshot,Pair<List<Edit>,String>>()
        val held=linkedSetOf<String>()
        val execution=RuleExecution()
        val exactFactories=linkedMapOf<Path,MutableList<RuleExecution.Match>>()
        fun finishPolicy(base:PassResult):PassResult=evidenceProfile?.let {
            execution.recordIn(base.copy(registeredRuleIds=base.registeredRuleIds+it))
        } ?: base
        fun skip(f: Snapshot, why: String) { held.add("${root.relativize(f.path)}: $why") }
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { oldManager ->
            oldManager.setLocationFromPaths(StandardLocation.CLASS_PATH,listOfNotNull(sourceSdk,jsonInputs?.oldJar,utilInputs?.oldJar))
            compiler.getStandardFileManager(DiagnosticCollector(),null,Charsets.UTF_8).use { newManager ->
                newManager.setLocationFromPaths(StandardLocation.CLASS_PATH,listOfNotNull(targetSdk,jsonInputs?.targetJar,utilInputs?.targetJar))
                val targetProbe=object: SimpleJavaFileObject(URI.create("string:///ModPorterNamespaceTargetProbe.java"),JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = "final class ModPorterNamespaceTargetProbe {}"
                }
                val old=compiler.getTask(null,oldManager,diagnostics,listOf("-proc:none"),null,snapshots.map { it.source() }) as JavacTask
                val units=old.parse().toList()
                old.analyze()
                val trees=Trees.instance(old)
                // Static descriptor matching rebinds its actual edited sources separately after
                // scanning. An empty target probe is needed only when a namespace type or an
                // old native wildcard package is inspected, not on every math-only invocation.
                val targetNames by lazy(LazyThreadSafetyMode.NONE) {
                    observeProof?.invoke(Forge1165NamespaceProofWork.TARGET_PACKAGE_OR_TYPE)
                    val new=compiler.getTask(null,newManager,DiagnosticCollector(),listOf("-proc:none"),null,listOf(targetProbe)) as JavacTask
                    new.parse()
                    new.analyze()
                    new.elements
                }
                val shape=mutableMapOf<String,Boolean>()
                val shadows=linkedSetOf<String>()
                val lexicallyBlocked=linkedSetOf<URI>()
                units.forEach { unit ->
                    newScanner(unit,trees,shadows,lexicallyBlocked)
                }
                if (shadows.isNotEmpty()) return PassResult(name, emptyList(), skipped=listOf(
                    "Source-declared native namespace symbols: ${shadows.sorted().joinToString()}"))
                require(units.map { it.sourceFile.toUri() }.toSet()==byUri.keys) { "Original compilation-unit snapshot mismatch" }
                for (unit in units) {
                    val f=byUri.getValue(unit.sourceFile.toUri())
                    if (unit.sourceFile.toUri() in lexicallyBlocked) {
                        skip(f,"Package prefix is shadowed by authored Java"); continue
                    }
                    val pos=trees.sourcePositions
                    val wildcardImports=unit.imports.filterNot { it.isStatic }.map { it.qualifiedIdentifier.toString() }
                        .filter { it.endsWith(".*") }.map { it.dropLast(2) }
                    val unknownWildcard=wildcardImports.any { !it.startsWith("java.") && !it.startsWith("javax.") &&
                        !it.startsWith("net.minecraft.") && !it.startsWith("com.mojang.blaze3d.") }
                    // Preserve the original wildcard import. Attribute supported references independently.
                    // An old native package not present on target still requires a distinct import/ABI step.
                    wildcardImports.filter { it.startsWith("net.minecraft.") || it.startsWith("com.mojang.blaze3d.") }
                        .filter { targetNames.getPackageElement(it)==null }
                        .forEach { skip(f,"Unchanged wildcard needs package/consumer migration: $it.*") }
                    val edits=mutableSetOf<Edit>()
                    val okImports=linkedSetOf<String>()
                    var failed=false
                    var explicitCornerHold: String?=null
                    var unsupportedMath=false
                    var unsupportedVoxel=false
                    var unsupportedInteraction=false
                    var unsupportedJson=false
                    val jsonMatches=linkedMapOf<RuleExecution.Match,String?>()
                    val utilMatches=if(utilMode) linkedMapOf<RuleExecution.Match,String?>() else null
                    val uuidMatches=if(uuidMode) linkedMapOf<RuleExecution.Match,String?>() else null
                    var uuidHasUnchangedOwnerUse=false
                    val uuidOwnerOld=Forge1165NativeUtilMakeContracts.oldOwner
                    val uuidOwnerTarget=Forge1165NativeUtilMakeContracts.targetOwner
                    val uuidImport=if(uuidMode) unit.imports.singleOrNull {
                        !it.isStatic && it.qualifiedIdentifier.toString()==uuidOwnerOld
                    } else null
                    val interactionMatches=linkedMapOf<RuleExecution.Match,String?>()
                    val coveredInner=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<com.sun.source.tree.MethodInvocationTree,Boolean>())
                    val voxelMatches=linkedMapOf<RuleExecution.Match, String?>()
                    val oldBlockImport=unit.imports.singleOrNull { !it.isStatic &&
                        it.qualifiedIdentifier.toString()==Forge1165NativeVoxelBoxes.oldBlock }
                    val mathMatches=mutableListOf<RuleExecution.Match>()
                    val interpolationOperandHolds=if(interpolationMode || terrainMode) mutableSetOf<RuleExecution.Match>() else null
                    val terrainWildcard=terrainMode && unit.imports.any {
                        it.qualifiedIdentifier.toString()=="net.minecraft.util.math.*"
                    }
                    val mathOldImport=unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==mathOld }
                    val dropped=linkedSetOf<String>()
                    val oldNames=unit.imports.mapNotNull { declaration ->
                        if (declaration.isStatic) null else declaration.qualifiedIdentifier.toString()
                    }.filter { it in replacements }.associateBy { it.substringAfterLast('.') }
                    fun span(t: Tree): Pair<Int,Int>? {
                        val start=pos.getStartPosition(unit,t); val end=pos.getEndPosition(unit,t)
                        if (start < 0 || end < start || end > f.raw.length) return null
                        return start.toInt() to end.toInt()
                    }
                    object: TreePathScanner<Unit,Boolean>() {
                        override fun visitMethodInvocation(t: com.sun.source.tree.MethodInvocationTree, withinImport: Boolean) {
                            if(utilMatches!=null) {
                                val api=Forge1165NativeUtilMakeContracts
                                val method=trees.getElement(currentPath) as? ExecutableElement
                                if(api.owner(method)==api.oldOwner) {
                                    val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                    val match=execution.match(utilProfile,f.path,line)
                                    val call=api.binding(method,t.arguments,currentPath,trees,old=true)
                                    val selector=t.methodSelect as? MemberSelectTree
                                    val receiver=selector?.let {
                                        trees.getElement(TreePath(TreePath(currentPath,it),it.expression)) as? TypeElement
                                    }
                                    val at=selector?.let(::span)
                                    val raw=at?.let { f.raw.substring(it.first,it.second) }
                                    val explicit=unit.imports.any { !it.isStatic && it.qualifiedIdentifier.toString()==api.oldOwner }
                                    if(call==null || receiver==null || !receiver.qualifiedName.contentEquals(api.oldOwner) ||
                                        trees.getPath(receiver)!=null || at==null || raw==null || t.typeArguments.isNotEmpty() ||
                                        replacements[api.oldOwner]!=api.targetOwner ||
                                        !(raw=="${api.oldOwner}.make" || (explicit && raw=="Util.make"))) {
                                        utilMatches[match]="Unproven Util selector, generic signature, or direct non-null lambda"
                                    } else {
                                        utilMatches[match]=null
                                        edits.add(Edit(at.first,at.second,raw,"${api.targetOwner}.make",util=call))
                                    }
                                    t.arguments.forEach { scan(it,withinImport) }
                                    return
                                }
                            }
                            if (jsonMode) {
                                val api=Forge1165NativeJsonContracts
                                val method=trees.getElement(currentPath) as? ExecutableElement
                                if (api.owner(method)==api.oldOwner) {
                                    val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                    val match=execution.match(jsonProfile,f.path,line)
                                    jsonMatches[match]=null
                                    val selector=t.methodSelect as? MemberSelectTree
                                    val receiver=selector?.let {
                                        trees.getElement(TreePath(TreePath(currentPath,it),it.expression)) as? TypeElement
                                    }
                                    val at=selector?.let(::span)
                                    val raw=at?.let { f.raw.substring(it.first,it.second) }
                                    val edge=api.exact(method,trees,old=true)
                                    val explicit=unit.imports.any { !it.isStatic && it.qualifiedIdentifier.toString()==api.oldOwner }
                                    if (edge==null || receiver==null || !receiver.qualifiedName.contentEquals(api.oldOwner) ||
                                        trees.getPath(receiver)!=null || at==null || raw==null || t.typeArguments.isNotEmpty() ||
                                        replacements[api.oldOwner]!=api.targetOwner || !resolvedArguments(t,currentPath,trees) ||
                                        !(raw=="${api.oldOwner}.${edge.oldName}" || (explicit && raw=="JSONUtils.${edge.oldName}"))) {
                                        unsupportedJson=true
                                        jsonMatches[match]="Unproven legacy JSON overload or an evaluated/opaque selector; no static rewrite"
                                    } else edits.add(Edit(at.first,at.second,raw,"${api.targetOwner}.${edge.targetName}",json=edge))
                                    t.arguments.forEach { scan(it,withinImport) }
                                    return
                                }
                            }
                            if (interactionMode) {
                                if (coveredInner.contains(t)) {
                                    t.arguments.forEach { scan(it,withinImport) }
                                    return
                                }
                                val method=trees.getElement(currentPath) as? ExecutableElement
                                val owner=Forge1165NativeInteractionContracts.binaryOwner(method,old=true)
                                val methodName=method?.simpleName?.toString()
                                val chain=Forge1165NativeInteractionContracts.directChain(currentPath,trees,old=true)
                                if (owner!=null && methodName!=null &&
                                    (chain!=null || methodName==owner.oldFactory || Forge1165NativeInteractionContracts.trackedConsumer(methodName))) {
                                    val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                    val match=execution.match(interactionProfile,f.path,line)
                                    interactionMatches[match]=null
                                    val begin=chain?.factorySelector?.let(::span)
                                    val raw=begin?.let { f.raw.substring(it.first,it.second) }
                                    val consumerSpan=chain?.consumerSelector?.let(::span)
                                    val consumerStart=consumerSpan?.second?.minus(owner.oldConsumer.length)
                                    val rawConsumer=if(consumerStart!=null && consumerSpan!=null && consumerStart>=consumerSpan.first)
                                        f.raw.substring(consumerStart,consumerSpan.second) else null
                                    val short=owner.oldOwner.substringAfterLast('.')
                                    val explicit=unit.imports.any { !it.isStatic && it.qualifiedIdentifier.toString()==owner.oldOwner }
                                    if (chain==null || begin==null || raw==null || consumerStart==null || consumerSpan==null ||
                                        rawConsumer==null || rawConsumer!=owner.oldConsumer || replacements[owner.oldOwner]!=owner.newOwner ||
                                        !(raw=="${owner.oldOwner}.${owner.oldFactory}" || (explicit && raw=="$short.${owner.oldFactory}"))) {
                                        unsupportedInteraction=true
                                        interactionMatches[match]="Legacy interaction result has no exact direct native factory/consumer and closed source selector"
                                    } else {
                                        coveredInner.add(chain.inner)
                                        edits.add(Edit(begin.first,begin.second,raw,"${owner.newOwner}.${owner.factory(false)}",interaction=owner))
                                        edits.add(Edit(consumerStart,consumerSpan.second,rawConsumer,owner.newConsumer,
                                            interaction=owner,interactionConsumer=true))
                                    }
                                }
                            }
                            if (voxelMode) {
                                val oldShape = Forge1165NativeVoxelBoxes
                                val method=trees.getElement(currentPath) as? ExecutableElement
                                if (method?.simpleName?.contentEquals(oldShape.oldMethod)==true &&
                                    (method.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals(oldShape.oldBlock)==true) {
                                    val selector=t.methodSelect as? MemberSelectTree
                                    val receiver=selector?.let {
                                        trees.getElement(TreePath(TreePath(currentPath,it),it.expression)) as? TypeElement
                                    }
                                    val at=selector?.let(::span)
                                    val text=at?.let { f.raw.substring(it.first,it.second) }
                                    val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                    val decision=execution.match(voxelProfile,f.path,line)
                                    voxelMatches[decision]=null
                                    val boxPlan=oldShape.plan(t.arguments)
                                    if (!oldShape.exact(method,trees,old=true) || receiver==null ||
                                        !receiver.qualifiedName.contentEquals(oldShape.oldBlock) || trees.getPath(receiver)!=null ||
                                        at==null || text==null || t.typeArguments.isNotEmpty() ||
                                        !(text=="${oldShape.oldBlock}.${oldShape.oldMethod}" ||
                                            (text=="Block.${oldShape.oldMethod}" && oldBlockImport!=null)) ||
                                        replacements[oldShape.oldBlock]!=oldShape.newBlock || replacements[oldShape.oldShape]!=oldShape.newShape ||
                                        boxPlan==null) {
                                        unsupportedVoxel=true
                                        voxelMatches[decision]="Voxel box requires an exact qualified native call with finite non-thin literal endpoints with matching old/target voxel precision"
                                    } else {
                                        val swaps=mutableListOf<Edit>()
                                        for ((a,b) in boxPlan.swaps) {
                                            val left=span(t.arguments[a])
                                            val right=span(t.arguments[b])
                                            val leftText=left?.let { f.raw.substring(it.first,it.second) }
                                            val rightText=right?.let { f.raw.substring(it.first,it.second) }
                                            if (left==null || right==null || leftText==null || rightText==null ||
                                                !oldShape.plainOperand(t.arguments[a],leftText) ||
                                                !oldShape.plainOperand(t.arguments[b],rightText)) {
                                                unsupportedVoxel=true
                                                voxelMatches[decision]="Reversed voxel bounds have annotated or non-plain literal tokens; source left intact"
                                                break
                                            }
                                            swaps.add(Edit(left.first,left.second,leftText,rightText,voxelOperand=true))
                                            swaps.add(Edit(right.first,right.second,rightText,leftText,voxelOperand=true))
                                        }
                                        if (voxelMatches[decision]==null) {
                                            edits.add(Edit(at.first,at.second,text,"${oldShape.newBlock}.${oldShape.newMethod}",
                                                voxelBox=boxPlan.normalizedBits))
                                            edits.addAll(swaps)
                                        }
                                    }
                                    t.arguments.forEach { scan(it,withinImport) }
                                    return
                                }
                            }
                            if (!mathMode) { super.visitMethodInvocation(t,withinImport); return }
                            val select=t.methodSelect as? MemberSelectTree
                            val scope=select?.let { sel ->
                                val p=TreePath(TreePath(currentPath,sel),sel.expression)
                                (trees.getElement(p) as? TypeElement)?.takeIf { trees.getPath(it)==null }?.qualifiedName?.toString()
                            }
                            val m=trees.getElement(currentPath) as? ExecutableElement
                            val authorMethod=m?.simpleName?.toString()
                            val originalOwner=m?.enclosingElement as? TypeElement
                            val isOldOwner=originalOwner?.qualifiedName?.toString()==mathOld
                            val originalSignature=m?.let { binaryMathSignature(it,mathOld,trees) }
                            val hold=if((scalarMode || terrainMode) && originalSignature!=null) Forge1165NativeStaticMathContracts.scalarHolds[originalSignature] else null
                            if(hold!=null) {
                                unsupportedMath=true
                                val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                execution.match(requireNotNull(evidenceProfile),f.path,line).refuse(hold)
                                t.arguments.forEach { scan(it,withinImport) }
                                return
                            }
                            val boundOld=authorMethod!=null && authorMethod in mathNames && isOldOwner
                            val methodName=select?.identifier?.toString() ?: authorMethod
                            val unresolvedExactScope=scope==mathOld && methodName!=null && methodName in mathNames &&
                                (m==null || m.returnType.kind==TypeKind.ERROR)
                            if (!boundOld && !unresolvedExactScope) {
                                super.visitMethodInvocation(t,withinImport)
                                return
                            }
                            val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                            val match=execution.match(requireNotNull(evidenceProfile),f.path,line)
                            mathMatches.add(match)
                            val shape=originalSignature?.takeIf { it in mathSignatures }
                            val at=select?.let(::span)
                            val closedInterpolationOperands=when {
                                terrainMode && shape!=null -> t.arguments.size==shape.arguments.size &&
                                    t.arguments.zip(shape.arguments).all { (arg,kind) ->
                                        trees.getTypeMirror(TreePath(currentPath,arg))?.kind==kind
                                    }
                                interpolationMode -> t.arguments.all {
                                    trees.getTypeMirror(TreePath(currentPath,it))?.kind==TypeKind.DOUBLE
                                }
                                else -> true
                            }
                            if(!closedInterpolationOperands) interpolationOperandHolds?.add(match)
                            val callBound=closedInterpolationOperands && shape!=null && m!=null &&
                                mathOperandsProven(t.arguments,shape,m,currentPath,trees,old.types)
                            val raw=at?.let { f.raw.substring(it.first,it.second) }
                            val simpleQualified=raw=="MathHelper.$methodName" && mathOldImport!=null
                            if (scope!=mathOld || !callBound || shape==null || at==null || raw==null || t.typeArguments.isNotEmpty() ||
                                !(simpleQualified || raw=="$mathOld.$methodName")) unsupportedMath=true
                            else edits.add(Edit(at.first,at.second,raw,"$mathTarget.${targetMathName(shape)}",mathSignature=shape))
                            t.arguments.forEach { scan(it,withinImport) }
                            if(t.typeArguments.isNotEmpty()) t.typeArguments.forEach { scan(it,withinImport) }
                        }

                        override fun visitMemberReference(t: com.sun.source.tree.MemberReferenceTree, withinImport: Boolean) {
                            if (utilMatches!=null &&
                                Forge1165NativeUtilMakeContracts.owner(trees.getElement(currentPath) as? ExecutableElement)==Forge1165NativeUtilMakeContracts.oldOwner) {
                                val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                utilMatches[execution.match(utilProfile,f.path,line)]="Legacy Util method reference is outside the verified static invocation"
                                return
                            }
                            if (jsonMode) {
                                val m=trees.getElement(currentPath) as? ExecutableElement
                                if (Forge1165NativeJsonContracts.owner(m)==Forge1165NativeJsonContracts.oldOwner) {
                                    val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                    jsonMatches[execution.match(jsonProfile,f.path,line)]="Legacy JSON method reference is outside the proved static invocation surface"
                                    unsupportedJson=true
                                }
                            }
                            if (interactionMode) {
                                val m=trees.getElement(currentPath) as? ExecutableElement
                                if (Forge1165NativeInteractionContracts.binaryOwner(m,old=true)!=null) {
                                    val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                    interactionMatches[execution.match(interactionProfile,f.path,line)]="Legacy interaction result method reference escapes the directly consumed factory"
                                    unsupportedInteraction=true
                                }
                            }
                            if (voxelMode) {
                                val method=trees.getElement(currentPath) as? ExecutableElement
                                if (method?.simpleName?.contentEquals(Forge1165NativeVoxelBoxes.oldMethod)==true &&
                                    (method.enclosingElement as? TypeElement)?.qualifiedName?.contentEquals(Forge1165NativeVoxelBoxes.oldBlock)==true) {
                                    val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                    voxelMatches[execution.match(voxelProfile,f.path,line)]="Voxel box method references lack bound literal operands"
                                    unsupportedVoxel=true
                                }
                            }
                            super.visitMemberReference(t,withinImport)
                        }

                        override fun visitNewClass(t: NewClassTree, withinImport: Boolean) {
                            if (!cornerMode) { super.visitNewClass(t,withinImport); return }
                            val constructor=trees.getElement(currentPath) as? ExecutableElement
                            val decl=constructor?.enclosingElement as? TypeElement
                            val legacy="net.minecraft.util.math.MutableBoundingBox"
                            val oldVec="net.minecraft.util.math.vector.Vector3i"
                            if(constructor==null || decl==null || decl.qualifiedName.toString()!=legacy ||
                                constructor.parameters.map { it.asType().toString() }!=listOf(oldVec,oldVec)) {
                                super.visitNewClass(t,withinImport); return
                            }
                            val line=unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                            val decision=execution.match(cornerProfile,f.path,line)
                            val stock=trees.getPath(constructor)==null && trees.getPath(decl)==null &&
                                Modifier.PUBLIC in constructor.modifiers && t.classBody==null &&
                                t.enclosingExpression==null && t.typeArguments.isEmpty()
                            val nativeArgs=t.arguments.size==2 && t.arguments.all { expr ->
                                exactFreshCoordinates(TreePath(currentPath,expr),trees)
                            }
                            val factory="net.minecraft.world.level.levelgen.structure.BoundingBox.fromCorners"
                            val expectedTarget=replacements[legacy]+".fromCorners"==factory &&
                                replacements[oldVec]=="net.minecraft.core.Vec3i" &&
                                replacements["net.minecraft.util.math.BlockPos"]=="net.minecraft.core.BlockPos"
                            val body=span(t);val type=span(t.identifier)
                            val prefix=if(body!=null&&type!=null&&type.second>body.first) f.raw.substring(body.first,type.second) else ""
                            if(!stock || !nativeArgs || !expectedTarget || body==null || type==null ||
                                prefix !in setOf("new MutableBoundingBox","new $legacy")) {
                                failed=true
                                explicitCornerHold="Bounding-box corner reads are open or the native constructor proof is incomplete"
                                decision.refuse(requireNotNull(explicitCornerHold))
                                return
                            }
                            edits.add(Edit(body.first,type.second,prefix,factory,constructorFactory=true))
                            exactFactories.getOrPut(f.path) { mutableListOf() }.add(decision)
                            t.arguments.forEach { scan(it,withinImport) }
                        }

                        override fun visitImport(t: ImportTree, withinImport: Boolean) {
                            if(uuidMatches!=null) {
                                val q=t.qualifiedIdentifier.toString()
                                if(!t.isStatic && q==uuidOwnerOld) return // remove only after the full file cohort is known
                                if(t.isStatic && q.startsWith("$uuidOwnerOld.")) {
                                    uuidHasUnchangedOwnerUse=true
                                    if(q=="$uuidOwnerOld.DUMMY_UUID" || q=="$uuidOwnerOld.*") {
                                        val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                        uuidMatches[execution.match(uuidProfile,f.path,line)]="Static import cannot prove the exact native UUID selector"
                                    }
                                    return
                                }
                            }
                            if (utilMatches!=null && t.isStatic && t.qualifiedIdentifier.toString()
                                    .startsWith(Forge1165NativeUtilMakeContracts.oldOwner+".")) {
                                val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                utilMatches[execution.match(utilProfile,f.path,line)]="Static import of legacy Util is outside the proved selector"
                                return
                            }
                            if (jsonMode && t.isStatic && t.qualifiedIdentifier.toString()
                                    .startsWith(Forge1165NativeJsonContracts.oldOwner+".")) unsupportedJson=true
                            if (interactionMode && t.isStatic && frozenInteractionOwners.any {
                                    t.qualifiedIdentifier.toString().startsWith("$it.")
                                }) unsupportedInteraction=true
                            if (voxelMode && t.isStatic && t.qualifiedIdentifier.toString().startsWith(Forge1165NativeVoxelBoxes.oldBlock+".")) {
                                unsupportedVoxel=true
                            }
                            if (mathMode) {
                                val fq=t.qualifiedIdentifier.toString()
                                if (t.isStatic && (fq.startsWith("$mathOld.") || fq=="net.minecraft.util.math.*")) unsupportedMath=true
                                if (!t.isStatic && fq=="net.minecraft.util.math.*") unsupportedMath=true
                                if (t==mathOldImport) {
                                    val element=trees.getElement(TreePath(currentPath,t.qualifiedIdentifier)) as? TypeElement
                                    val at=span(t)
                                    if(element==null || element.qualifiedName.toString()!=mathOld || trees.getPath(element)!=null ||
                                        at==null || f.raw.substring(at.first,at.second)!="import $mathOld;") unsupportedMath=true
                                    else edits.add(Edit(at.first,at.second,"import $mathOld;",""))
                                } else if(!t.isStatic && fq==mathOld) unsupportedMath=true
                                return
                            }
                            if (!t.isStatic && t.qualifiedIdentifier.toString() in replacements) {
                                val fq=t.qualifiedIdentifier.toString()
                                val element=trees.getElement(com.sun.source.util.TreePath(currentPath,t.qualifiedIdentifier)) as? TypeElement
                                val to=replacements.getValue(fq)
                                if (element==null || !valid(element,fq,to,trees,targetNames,shape)) {
                                    dropped.add(fq);return
                                }
                                val (s,e)=span(t) ?: run { failed=true;return }
                                val text=f.raw.substring(s,e)
                                if (text!="import $fq;") { failed=true;return }
                                edits.add(Edit(s,e,text,""))
                                okImports.add(fq)
                                return
                            }
                            super.visitImport(t,true)
                        }
                        override fun visitIdentifier(t: IdentifierTree, withinImport: Boolean) {
                            val elem=trees.getElement(currentPath)
                            if(uuidMatches!=null && nativeUuid(elem,trees,old=true)) {
                                val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                uuidMatches[execution.match(uuidProfile,f.path,line)]="An unqualified UUID field would require changing a separate import contract"
                                return
                            }
                            val ty=elem as? TypeElement
                            if (mathMode) {
                                if(ty?.qualifiedName?.toString()==mathOld || (ty?.asType()?.kind==TypeKind.ERROR && t.name.toString()=="MathHelper")) unsupportedMath=true
                                return
                            }
                            if (ty==null || ty.asType().kind==TypeKind.ERROR) {
                                if (t.name.toString() in oldNames &&
                                    (elem==null || elem.asType().kind==TypeKind.ERROR)) failed=true
                                return
                            }
                            offer(ty,t,withinImport)
                        }
                        override fun visitMemberSelect(t: MemberSelectTree, withinImport: Boolean) {
                            if(uuidMatches!=null && nativeUuid(trees.getElement(currentPath),trees,old=true)) {
                                val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                val match=execution.match(uuidProfile,f.path,line)
                                val receiver=trees.getElement(TreePath(currentPath,t.expression)) as? TypeElement
                                val at=span(t)
                                val raw=at?.let { f.raw.substring(it.first,it.second) }
                                if(receiver==null || receiver.qualifiedName.toString()!=uuidOwnerOld || trees.getPath(receiver)!=null ||
                                    replacements[uuidOwnerOld]!=uuidOwnerTarget || at==null || raw==null ||
                                    !(raw=="$uuidOwnerOld.DUMMY_UUID" || (uuidImport!=null && raw=="Util.DUMMY_UUID"))) {
                                    uuidMatches[match]="Unproven typed native UUID selector or an evaluated receiver"
                                } else {
                                    uuidMatches[match]=null
                                    edits.add(Edit(at.first,at.second,raw,"$uuidOwnerTarget.NIL_UUID",uuid=true))
                                }
                                return
                            }
                            if (voxelMode) {
                                val resolvedScope=trees.getElement(TreePath(currentPath,t.expression)) as? TypeElement
                                if (resolvedScope?.qualifiedName?.contentEquals(Forge1165NativeVoxelBoxes.oldBlock)==true)
                                    unsupportedVoxel=true
                            }
                            val ty=trees.getElement(currentPath) as? TypeElement
                            if (mathMode) {
                                if (ty?.qualifiedName?.toString()==mathOld) unsupportedMath=true
                                super.visitMemberSelect(t,withinImport)
                                return
                            }
                            if (ty!=null && offer(ty,t,withinImport)) return
                            super.visitMemberSelect(t,withinImport)
                        }
                        private fun offer(ty: TypeElement,t: Tree,importContext: Boolean): Boolean {
                            val from=ty.qualifiedName.toString()
                            if (uuidMatches!=null && from==uuidOwnerOld) {
                                uuidHasUnchangedOwnerUse=true
                                return true
                            }
                            if (utilMatches!=null && from==Forge1165NativeUtilMakeContracts.oldOwner) {
                                val line=unit.lineMap.getLineNumber(pos.getStartPosition(unit,t)).toInt().coerceAtLeast(1)
                                utilMatches[execution.match(utilProfile,f.path,line)]="Uncovered use of the legacy Util owner"
                                return true
                            }
                            if (jsonMode && from==Forge1165NativeJsonContracts.oldOwner) {
                                unsupportedJson=true
                                return false
                            }
                            if (interactionMode && from in frozenInteractionOwners) {
                                unsupportedInteraction=true
                                return false
                            }
                            if (voxelMode && from==Forge1165NativeVoxelBoxes.oldBlock) {
                                // Only the proven call selector and its otherwise-unused import
                                // belong to this rule. Do not migrate a constructor, superclass,
                                // variable type, class literal or unrelated static Block member.
                                unsupportedVoxel=true
                                return false
                            }
                            val to=replacements[from] ?: return false
                            if (!valid(ty,from,to,trees,targetNames,shape)) {
                                dropped.add(from);return false
                            }
                            val (s,e)=span(t) ?: return false
                            val token=f.raw.substring(s,e)
                            val shortType=token==ty.simpleName.toString() && simple.matches(token)
                            val nestedType=ty.nestingKind==javax.lang.model.element.NestingKind.MEMBER &&
                                fullyNamed.matches(token) && token.substringAfterLast('.')==ty.simpleName.toString() &&
                                (t as? MemberSelectTree)?.let {
                                    trees.getElement(com.sun.source.util.TreePath(currentPath,it.expression)) == ty.enclosingElement
                                }==true
                            if (token!=from && (importContext || !(shortType || nestedType))) return false
                            if (t is IdentifierTree && unknownWildcard && from !in oldNames.values) {
                                dropped.add(from)
                                return false
                            }
                            if (t is IdentifierTree && from in oldNames.values && from !in okImports) {
                                // Imports are visited before type/expression references.
                                failed=true; return false
                            }
                            edits.add(Edit(s,e,token,to))
                            return true
                        }
                    }.scan(unit,false)
                    if (uuidMatches!=null) {
                        if(uuidMatches.isEmpty()) continue
                        if(!uuidHasUnchangedOwnerUse && uuidImport!=null) {
                            val tp=trees.getElement(TreePath(TreePath(TreePath(unit),uuidImport),uuidImport.qualifiedIdentifier)) as? TypeElement
                            val at=span(uuidImport)
                            if(tp==null || !valid(tp,uuidOwnerOld,uuidOwnerTarget,trees,targetNames,shape) ||
                                at==null || f.raw.substring(at.first,at.second)!="import $uuidOwnerOld;") failed=true
                            else edits.add(Edit(at.first,at.second,"import $uuidOwnerOld;",""))
                        }
                        if(failed || uuidMatches.values.any { it!=null } || edits.none { it.uuid }) {
                            uuidMatches.forEach { (match,reason) -> match.refuse(reason ?: "Unproven UUID field selector or import preimage") }
                            continue
                        }
                        exactFactories[f.path]=uuidMatches.keys.toMutableList()
                        if (uuidHasUnchangedOwnerUse)
                            skip(f,"Other legacy Util references are unchanged; their import remains when needed")
                        unit.imports.filterNot { it.isStatic }.map { it.qualifiedIdentifier.toString() }
                            .filter { it !in replacements && it in namedCatalogue && targetNames.getTypeElement(it)==null }
                            .forEach { skip(f,"Unchanged native import outside the zero-UUID slice: $it") }
                    }
                    if (utilMatches!=null) {
                        if(utilMatches.isEmpty()) continue
                        if(failed || utilMatches.values.any { it!=null } || edits.none { it.util!=null }) {
                            utilMatches.forEach { (match,reason) ->
                                match.refuse(reason ?: "Uncovered legacy Util use in the same Java file")
                            }
                            continue
                        }
                        exactFactories[f.path]=utilMatches.keys.toMutableList()
                        unit.imports.filterNot { it.isStatic }.map { it.qualifiedIdentifier.toString() }
                            .filter { it !in replacements && it in namedCatalogue && targetNames.getTypeElement(it)==null }
                            .forEach { skip(f,"Unchanged native import outside the Util.make slice: $it") }
                    }
                    if (jsonMode) {
                        if (jsonMatches.isEmpty()) continue
                        if (unsupportedJson || failed || edits.none { it.json!=null }) {
                            jsonMatches.forEach { (match,reason) -> match.refuse(reason ?: "Uncovered legacy JSON helper use in the same Java file") }
                            continue
                        }
                        exactFactories[f.path]=jsonMatches.keys.toMutableList()
                        unit.imports.filterNot { it.isStatic }.map { it.qualifiedIdentifier.toString() }
                            .filter { it !in replacements && it in namedCatalogue && targetNames.getTypeElement(it)==null }
                            .forEach { skip(f,"Unchanged native import outside the JSON helper slice: $it") }
                    }
                    if (interactionMode) {
                        if (interactionMatches.isEmpty()) continue
                        if (unsupportedInteraction || failed || edits.none { it.interaction!=null }) {
                            interactionMatches.forEach { (match,reason) -> match.refuse(reason ?: "Uncovered legacy result uses in the same Java file") }
                            continue
                        }
                        exactFactories[f.path]=interactionMatches.keys.toMutableList()
                        unit.imports.filterNot { it.isStatic }.map { it.qualifiedIdentifier.toString() }
                            .filter { it !in replacements && it in namedCatalogue && targetNames.getTypeElement(it)==null }
                            .forEach { skip(f,"Unchanged native import outside the interaction result slice: $it") }
                    }
                    if (voxelMode) {
                        if (voxelMatches.isEmpty()) continue
                        if (unsupportedVoxel || failed || edits.none { it.voxelBox!=null }) {
                            voxelMatches.forEach { (match, reason) -> match.refuse(reason ?: "Cannot migrate the complete native voxel-box use in this file") }
                            continue
                        }
                        exactFactories[f.path]=voxelMatches.keys.toMutableList()
                        unit.imports.filterNot { it.isStatic }.map { it.qualifiedIdentifier.toString() }
                            .filter { it !in replacements && it in namedCatalogue && targetNames.getTypeElement(it)==null }
                            .forEach { skip(f,"Unchanged native import outside the voxel-box slice: $it") }
                    }
                    if (mathMode) {
                        if(mathMatches.isEmpty()) continue
                        if(unsupportedMath || edits.none { it.mathSignature!=null }) {
                            mathMatches.forEach {
                                it.refuse(if(interpolationOperandHolds?.contains(it)==true)
                                    if(terrainMode) "Terrain caller must retain the exact primitive operand widths and native target descriptor"
                                    else "Interpolation requires primitive double operands; target float overload or implicit conversion is outside the proved contract"
                                else if(terrainWildcard) "Unmigrated uses of the legacy wildcard import keep the terrain file unchanged"
                                else "Cannot prove every legacy static owner use has a closed native selector")
                            }
                            continue
                        }
                        exactFactories[f.path]=mathMatches
                    }
                    if (failed) {
                        if(explicitCornerHold==null)skip(f,"Unproven type reference, source span or ambiguous import")
                        continue
                    }
                    if (dropped.isNotEmpty()) skip(f,"Native type kind/access/arity differs or is unresolved: ${dropped.sorted().joinToString()}")
                    val list=edits.sortedBy { it.from }
                    if (list.isEmpty()) continue
                    var last=0
                    val after=buildString {
                        for (edit in list) {
                            require(edit.from>=last && f.raw.substring(edit.from,edit.to)==edit.before) { "Overlapping or stale namespace plan" }
                            append(f.raw,last,edit.from); append(edit.after); last=edit.to
                        }
                        append(f.raw,last,f.raw.length)
                    }
                    if (after!=f.raw) stages[f]=list to after
                }
            }
        }
        var verificationRounds=0
        while(stages.isNotEmpty()) {
            val unresolved=targetUnproven(compiler,snapshots,stages)
            if(unresolved.isEmpty()) break
            for(s in unresolved) {
                stages.remove(s)
                if (mathMode || voxelMode || interactionMode || jsonMode || utilMode || uuidMode) exactFactories.remove(s.path)?.forEach {
                    it.refuse("Postimage does not rebind to the exact independently verified native static signature")
                }
                skip(s,"Postimage has unproven target type attribution; write withheld")
            }
            if(++verificationRounds==3 && stages.isNotEmpty()) {
                stages.keys.forEach { skip(it,"Target attribution cohort did not stabilize") }
                stages.clear()
            }
        }
        val result=stages.map { (f, staged) ->
            val label=if(cornerMode || mathMode || voxelMode || interactionMode || jsonMode || utilMode || uuidMode) "Remap ${staged.first.size} exact native Java source spans"
                else "Remap ${staged.first.size} native Java type source spans"
            Change(f.path,1,label,f.raw,staged.second,Confidence.HIGH,when {
                staged.first.any { it.voxelBox!=null } -> voxelProfile
                staged.first.any { it.interaction!=null } -> interactionProfile
                staged.first.any { it.json!=null } -> jsonProfile
                staged.first.any { it.util!=null } -> utilProfile
                staged.first.any { it.uuid } -> uuidProfile
                staged.first.any { it.mathSignature!=null } -> requireNotNull(evidenceProfile)
                staged.first.any { it.constructorFactory } -> cornerProfile
                else -> profile
            })
        }
        val sourceComparison = Forge1165StrictSourceComparison()
        val verify = {
            revalidateForgePair(); rejectIndirectClasspath(sourceSdk); rejectIndirectClasspath(targetSdk)
            jsonInputs?.let { it.revalidate(); rejectIndirectClasspath(it.oldJar); rejectIndirectClasspath(it.targetJar) }
            utilInputs?.let { it.revalidate(); rejectIndirectClasspath(it.oldJar); rejectIndirectClasspath(it.targetJar) }
            verifyMappingPin(tsrg,pinTsrg); verifyMappingPin(official,pinOfficial)
            require(sdkSnapshot.all { (p,before)->identity(p)==before } && readPhysical(marker,16384)==markerPreimage) {
                "Native namespace input snapshot changed"
            }
            checkSourceRootClosure(root,src)
            Files.walk(src).use { walk ->
                val live=walk.filter { Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }.toList()
                require(live.toSet()==snapshots.map { it.path }.toSet()) { "Native namespace source cohort changed" }
            }
            snapshots.forEach {
                requirePhysical(it.path)
                require(sourceComparison.matches(it.path,it.raw,2_097_152)) { "Native Java source changed" }
            }
        }
        verify()
        if (!write) {
            stages.keys.forEach { f->exactFactories[f.path]?.forEach { it.accept() } }
            return finishPolicy(PassResult(name,result,skipped=held.toList()))
        }
        val io=Forge1165NamespaceWriteback().publish(stages.map { (f,p) ->
            Forge1165NamespaceWriteback.Plan(f.path,f.raw,p.second)
        },verify)
        io.written.forEach { p->exactFactories[p]?.forEach { it.accept() } }
        return finishPolicy(PassResult(name,result.filterIndexed { i,_-> stages.keys.elementAt(i).path in io.written },
            skipped=held.toList(),errors=io.errors))
    }
    /** The opt-in applies only to the complete standard production Java root. */
    private fun checkSourceRootClosure(project:Path, runtime:Path) {
        val src=project.resolve("src")
        val tests=src.resolve("test")
        require(runtime.toRealPath()==runtime && Files.isDirectory(runtime,NOFOLLOW_LINKS)) { "Runtime Java root changed" }
        Files.walk(src).use { all ->
            all.filter { !it.startsWith(tests) }.forEach {
                require(!Files.isSymbolicLink(it)) { "Redirected path in declared production source tree: ${src.relativize(it)}" }
                if(Files.isRegularFile(it,NOFOLLOW_LINKS)) {
                    val name=it.fileName.toString()
                    require(!name.endsWith(".kt") && !name.equals("module-info.java") &&
                        (!name.endsWith(".java") || it.startsWith(runtime))) {
                        "Unmodeled production source root or language: ${src.relativize(it)}"
                    }
                }
            }
        }
    }
    private fun exactFreshCoordinates(path: TreePath, binding: Trees):Boolean {
        var current=path
        while(current.leaf is ParenthesizedTree) {
            current=TreePath(current,(current.leaf as ParenthesizedTree).expression)
        }
        val n=current.leaf as? NewClassTree ?: return false
        if(n.classBody!=null || n.enclosingExpression!=null || n.typeArguments.isNotEmpty() || n.arguments.size!=3)return false
        val ctor=binding.getElement(current) as? ExecutableElement ?: return false
        val owner=ctor.enclosingElement as? TypeElement ?: return false
        return owner.qualifiedName.toString() in setOf("net.minecraft.util.math.BlockPos","net.minecraft.util.math.vector.Vector3i") &&
            binding.getPath(ctor)==null && binding.getPath(owner)==null && Modifier.PUBLIC in ctor.modifiers &&
            ctor.parameters.map { it.asType().kind }==listOf(TypeKind.INT,TypeKind.INT,TypeKind.INT)
    }
    private fun targetMathName(source:Forge1165NativeStaticMathContracts.Signature):String =
        if(hsvMode && source==Forge1165NativeStaticMathContracts.hsvToRgb.source)
            Forge1165NativeStaticMathContracts.hsvToRgb.target.name else source.name

    private fun verifiedMathSignature(m:ExecutableElement,owner:String,trees:Trees):Forge1165NativeStaticMathContracts.Signature? {
        val actual=binaryMathSignature(m,owner,trees) ?: return null
        if (!hsvMode) return actual.takeIf { it in mathSignatures }
        val color=Forge1165NativeStaticMathContracts.hsvToRgb
        return when(actual) {
            color.target -> color.source
            Forge1165NativeStaticMathContracts.floatClamp -> actual
            else -> null
        }
    }
    private fun binaryMathSignature(m:ExecutableElement,owner:String,trees:Trees):Forge1165NativeStaticMathContracts.Signature? {
        val declaring=m.enclosingElement as? TypeElement ?: return null
        if(declaring.qualifiedName.toString()!=owner || trees.getPath(m)!=null ||
            trees.getPath(declaring)!=null || Modifier.PUBLIC !in m.modifiers ||
            Modifier.STATIC !in m.modifiers || Modifier.PUBLIC !in declaring.modifiers) return null
        val candidate=m.parameters.firstOrNull()?.asType() as? javax.lang.model.type.DeclaredType
        val randomDeclaration=candidate?.asElement() as? TypeElement
        val pkg=randomDeclaration?.enclosingElement as? javax.lang.model.element.PackageElement
        val module=pkg?.enclosingElement as? javax.lang.model.element.ModuleElement
        val exactRandom=randomDeclaration!=null && randomDeclaration.qualifiedName.contentEquals("java.util.Random") &&
            trees.getPath(randomDeclaration)==null && module?.qualifiedName?.contentEquals("java.base")==true
        val kinds=(if(exactRandom) m.parameters.drop(1) else m.parameters).map { it.asType().kind }
        return Forge1165NativeStaticMathContracts.Signature(m.simpleName.toString(),kinds,m.returnType.kind,exactRandom)
    }
    private fun mathOperandsProven(
        operands:List<com.sun.source.tree.ExpressionTree>, signature:Forge1165NativeStaticMathContracts.Signature,
        method:ExecutableElement, path:TreePath, trees:Trees, types:javax.lang.model.util.Types,
    ):Boolean {
        if(operands.size!=signature.arity || operands.any {
            val kind=trees.getTypeMirror(TreePath(path,it))?.kind
            kind==null || kind in setOf(TypeKind.NONE,TypeKind.ERROR,TypeKind.OTHER,TypeKind.VOID)
        }) return false
        if(terrainMode && operands.zip(signature.arguments).any { (operand,kind) ->
                trees.getTypeMirror(TreePath(path,operand))?.kind!=kind
            }) return false
        if(!signature.jdkRandomFirst) return true
        val actual=trees.getTypeMirror(TreePath(path,operands.first())) ?: return false
        return types.isAssignable(actual,method.parameters.first().asType())
    }
    private fun resolvedArguments(call:com.sun.source.tree.MethodInvocationTree,path:TreePath,trees:Trees):Boolean =
        call.arguments.all {
            val kind=trees.getTypeMirror(TreePath(path,it))?.kind
            kind!=null && kind !in setOf(TypeKind.ERROR,TypeKind.NONE,TypeKind.OTHER,TypeKind.VOID)
        }

    private data class RequiredType(val start: Int,val end: Int,val qualifiedName: String,val constructorFactory:Boolean=false,
        val mathSignature:Forge1165NativeStaticMathContracts.Signature?=null,val voxelBox:List<Long>?=null,val interaction:Forge1165NativeInteractionContracts.Contract?=null,val interactionConsumer:Boolean=false,val json:Forge1165NativeJsonContracts.Edge?=null,val util:Forge1165NativeUtilMakeContracts.Binding?=null,val uuid:Boolean=false)
    private fun targetUnproven(
        compiler: javax.tools.JavaCompiler,
        original: List<Snapshot>,
        stages: Map<Snapshot, Pair<List<Edit>,String>>,
    ): Set<Snapshot> {
        observeProof?.invoke(Forge1165NamespaceProofWork.TARGET_SOURCE_BINDING)
        val pending=stages.mapValues { (_,stage) ->
            var delta=0
            stage.first.mapNotNull { op ->
                val begin=op.from+delta
                delta+=op.after.length-op.before.length
                op.after.takeIf { it.isNotEmpty() && !op.voxelOperand }?.let { RequiredType(begin, begin+it.length, it,op.constructorFactory,op.mathSignature,op.voxelBox,op.interaction,op.interactionConsumer,op.json,op.util,op.uuid) }
            }.toMutableSet()
        }
        val channel=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(channel,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOfNotNull(targetSdk,jsonInputs?.targetJar,utilInputs?.targetJar))
            val rewritten=original.map { s -> stages[s]?.let { Snapshot(s.path,it.second) } ?: s }
            val sourceByUri=original.associateBy { it.uri }
            val j=compiler.getTask(null,fm,channel,listOf("-proc:none"),null,rewritten.map { it.source() }) as JavacTask
            val units=j.parse().toList()
            j.analyze()
            val binding=Trees.instance(j)
            for (unit in units) {
                val s=sourceByUri[unit.sourceFile.toUri()] ?: continue
                val required=pending[s] ?: continue
                val p=binding.sourcePositions
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitMethodInvocation(call:com.sun.source.tree.MethodInvocationTree,extra:Unit) {
                        val m=binding.getElement(currentPath) as? ExecutableElement
                        val owner=(m?.enclosingElement as? TypeElement)?.qualifiedName?.toString()
                        if (utilMode) {
                            val api=Forge1165NativeUtilMakeContracts
                            api.binding(m,call.arguments,currentPath,binding,old=false)?.let { witness ->
                                val select=call.methodSelect
                                required.remove(RequiredType(p.getStartPosition(unit,select).toInt(),p.getEndPosition(unit,select).toInt(),
                                    "${api.targetOwner}.make",util=witness))
                            }
                        }
                        if (jsonMode && resolvedArguments(call,currentPath,binding)) {
                            Forge1165NativeJsonContracts.exact(m,binding,old=false)?.let { edge ->
                                val select=call.methodSelect
                                required.remove(RequiredType(p.getStartPosition(unit,select).toInt(),
                                    p.getEndPosition(unit,select).toInt(),
                                    "${Forge1165NativeJsonContracts.targetOwner}.${edge.targetName}",json=edge))
                            }
                        }
                        if (interactionMode) Forge1165NativeInteractionContracts.directChain(currentPath,binding,old=false)?.let { chain ->
                            val contract=chain.contract
                            val factory=chain.factorySelector
                            val end=p.getEndPosition(unit,chain.consumerSelector).toInt()
                            required.remove(RequiredType(p.getStartPosition(unit,factory).toInt(),
                                p.getEndPosition(unit,factory).toInt(),"${contract.newOwner}.${contract.factory(false)}",
                                interaction=contract))
                            required.remove(RequiredType(end-contract.newConsumer.length,end,contract.newConsumer,
                                interaction=contract,interactionConsumer=true))
                        }
                        if(voxelMode && Forge1165NativeVoxelBoxes.exact(m,binding,old=false)) {
                            Forge1165NativeVoxelBoxes.orderedBits(call.arguments)?.let { bits ->
                                val select=call.methodSelect
                                required.remove(RequiredType(p.getStartPosition(unit,select).toInt(),p.getEndPosition(unit,select).toInt(),
                                    "${Forge1165NativeVoxelBoxes.newBlock}.${Forge1165NativeVoxelBoxes.newMethod}",voxelBox=bits))
                            }
                        }
                        if(mathMode && m!=null) {
                            val k=verifiedMathSignature(m,mathTarget,binding)
                            val callBound=k!=null && mathOperandsProven(call.arguments,k,m,currentPath,binding,j.types)
                            if(k!=null && callBound) {
                                val select=call.methodSelect
                                required.remove(RequiredType(p.getStartPosition(unit,select).toInt(),p.getEndPosition(unit,select).toInt(),
                                    "$mathTarget.${targetMathName(k)}",mathSignature=k))
                            }
                        }
                        if(owner=="net.minecraft.world.level.levelgen.structure.BoundingBox" &&
                            m!=null && m.simpleName.toString()=="fromCorners" && binding.getPath(m)==null &&
                            Modifier.STATIC in m.modifiers && Modifier.PUBLIC in m.modifiers &&
                            m.returnType.toString()==owner &&
                            m.parameters.map { it.asType().toString() }==listOf("net.minecraft.core.Vec3i","net.minecraft.core.Vec3i")) {
                            val select=call.methodSelect
                            required.remove(RequiredType(p.getStartPosition(unit,select).toInt(),p.getEndPosition(unit,select).toInt(),
                                "$owner.fromCorners",true))
                        }
                        super.visitMethodInvocation(call,extra)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,extra:Unit) {
                        val element=binding.getElement(currentPath)
                        if(uuidMode && nativeUuid(element,binding,old=false)) {
                            val receiver=binding.getElement(TreePath(currentPath,t.expression)) as? TypeElement
                            if(receiver?.qualifiedName?.contentEquals(Forge1165NativeUtilMakeContracts.targetOwner)==true &&
                                binding.getPath(receiver)==null) {
                                required.remove(RequiredType(p.getStartPosition(unit,t).toInt(),p.getEndPosition(unit,t).toInt(),
                                    "${Forge1165NativeUtilMakeContracts.targetOwner}.NIL_UUID",uuid=true))
                            }
                        }
                        val e=element as? TypeElement
                        if (e!=null && e.asType().kind!=TypeKind.ERROR && binding.getPath(e)==null) {
                            required.remove(RequiredType(p.getStartPosition(unit,t).toInt(),p.getEndPosition(unit,t).toInt(),
                                e.qualifiedName.toString()))
                        }
                        super.visitMemberSelect(t,extra)
                    }
                }.scan(unit,Unit)
            }
        }
        return pending.filterValues { it.isNotEmpty() }.keys
    }
    private fun nativeUuid(symbol:javax.lang.model.element.Element?, trees:Trees, old:Boolean):Boolean {
        val field=symbol as? javax.lang.model.element.VariableElement ?: return false
        val owner=field.enclosingElement as? TypeElement ?: return false
        val valueType=(field.asType() as? javax.lang.model.type.DeclaredType)?.asElement() as? TypeElement ?: return false
        return field.kind==javax.lang.model.element.ElementKind.FIELD &&
            field.simpleName.contentEquals(if(old) "DUMMY_UUID" else "NIL_UUID") &&
            owner.qualifiedName.contentEquals(if(old) Forge1165NativeUtilMakeContracts.oldOwner else Forge1165NativeUtilMakeContracts.targetOwner) &&
            trees.getPath(field)==null && trees.getPath(owner)==null && trees.getPath(valueType)==null &&
            field.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) &&
            valueType.qualifiedName.contentEquals("java.util.UUID")
    }
    private fun valid(type: TypeElement,from: String,to: String,tree: Trees,targetNames: javax.lang.model.util.Elements,
        cache: MutableMap<String,Boolean>): Boolean =
        type.qualifiedName.toString()==from && type.asType().kind!=TypeKind.ERROR && tree.getPath(type)==null &&
            cache.getOrPut(from) {
                val dst=targetNames.getTypeElement(to) ?: return@getOrPut false
                Modifier.PUBLIC in type.modifiers && Modifier.PUBLIC in dst.modifiers &&
                    type.kind==dst.kind && type.typeParameters.size==dst.typeParameters.size &&
                    (Modifier.FINAL in type.modifiers)==(Modifier.FINAL in dst.modifiers)
            }
    private fun newScanner(unit: CompilationUnitTree,tree: Trees,shadows: MutableSet<String>,blocked: MutableSet<URI>) {
        val roots=setOf("net","com")
        object: TreePathScanner<Unit,Unit>() {
            private fun prefix(n: String) { if(n in roots) blocked.add(unit.sourceFile.toUri()) }
            override fun visitClass(t: ClassTree, x: Unit) {
                prefix(t.simpleName.toString())
                val fq=(tree.getElement(currentPath) as? TypeElement)?.qualifiedName?.toString().orEmpty()
                if(fq.startsWith("net.minecraft.") || fq.startsWith("com.mojang.blaze3d.") || (jsonMode && fq.startsWith("com.google.gson.")) ||
                    (utilMode && (fq.startsWith("com.google.common.") || fq.startsWith("java.util.function.")))) shadows.add(fq)
                super.visitClass(t,x)
            }
            override fun visitVariable(t:VariableTree,x: Unit) { prefix(t.name.toString()); super.visitVariable(t,x) }
            override fun visitTypeParameter(t:TypeParameterTree,x: Unit) { prefix(t.name.toString());super.visitTypeParameter(t,x) }
            override fun visitImport(t:ImportTree,x: Unit) {
                if(!t.isStatic) prefix(t.qualifiedIdentifier.toString().substringAfterLast('.'))
                super.visitImport(t,x)
            }
        }.scan(unit,Unit)
    }
    companion object {
        const val profile="forge-native-java-namespace"
        const val cornerProfile="forge-native-java-geometry-corners-v1"
        const val uuidProfile="forge-native-java-static-zero-uuid-restored-v1"
        const val terrainProfile="forge-native-java-static-terrain-values-restored-v1"
        const val utilProfile="forge-native-java-static-util-make-restored-v1"
        const val hsvProfile="forge-native-java-static-hsv-rgb-restored-v1"
        const val interpolationProfile="forge-native-java-static-interpolation-restored-v1"
        const val jsonProfile="forge-native-java-json-helpers-restored-v1"
        const val interactionProfile="forge-native-java-interaction-result-v1"
        const val voxelProfile="forge-native-java-voxel-box-v1"
        const val angleProfile="forge-native-java-static-angle-v1"
        private const val mathOld=Forge1165NativeStaticMathContracts.sourceOwner
        private const val mathTarget=Forge1165NativeStaticMathContracts.targetOwner
        const val clampProfile="forge-native-java-static-clamp-v1"
        const val scalarProfile="forge-native-java-static-scalar-v1"
        private fun modeName(corners:Boolean,angles:Boolean,clamps:Boolean,scalars:Boolean,voxels:Boolean,interaction:Boolean,json:Boolean,interpolation:Boolean,hsv:Boolean,util:Boolean,terrain:Boolean,uuid:Boolean)=when {
            json -> "Forge typed native JSON helpers"
            util -> "Forge typed native generic Util.make"
            terrain -> "Forge typed native closed terrain values"
            uuid -> "Forge typed native zero UUID"
            interpolation -> "Forge typed native double interpolation"
            hsv -> "Forge typed native HSV color conversion"
            interaction -> "Forge typed native interaction results"
            voxels -> "Forge typed native voxel boxes"
            corners -> "Forge typed native bounding-box corners"
            angles -> "Forge typed native static angles"
            clamps -> "Forge typed native static clamp"
            scalars -> "Forge typed native static scalars"
            else -> "Forge typed native Java namespace"
        }
        fun optIn(marker:Path?, selectCorners:Boolean=false, selectAngles:Boolean=false,
            selectClamps:Boolean=false, selectScalars:Boolean=false, selectVoxelBoxes:Boolean=false, selectInteraction:Boolean=false, selectJson:Boolean=false, selectInterpolation:Boolean=false, selectHsv:Boolean=false, selectUtil:Boolean=false, selectTerrain:Boolean=false, selectUuid:Boolean=false):Pass? =
            optInObserved(marker,selectCorners,selectAngles,selectClamps,selectScalars,selectVoxelBoxes,selectInteraction,selectJson,selectInterpolation,selectHsv,selectUtil,selectTerrain,selectUuid)

        internal fun optInObserved(marker:Path?, selectCorners:Boolean=false, selectAngles:Boolean=false,
            selectClamps:Boolean=false, selectScalars:Boolean=false, selectVoxelBoxes:Boolean=false, selectInteraction:Boolean=false, selectJson:Boolean=false, selectInterpolation:Boolean=false, selectHsv:Boolean=false, selectUtil:Boolean=false, selectTerrain:Boolean=false, selectUuid:Boolean=false,
            observeProof: ((Forge1165NamespaceProofWork) -> Unit)?=null,
            observeMappingIO: ((Forge1165MappingIO) -> Unit)?=null):Pass? = marker?.toAbsolutePath()?.normalize()?.let { p ->
            object : Pass {
                override val name=modeName(selectCorners,selectAngles,selectClamps,selectScalars,selectVoxelBoxes,selectInteraction,selectJson,selectInterpolation,selectHsv,selectUtil,selectTerrain,selectUuid)
                override val order=99
                override val registeredRuleIds=when { selectCorners -> setOf(cornerProfile); selectAngles -> setOf(angleProfile); selectClamps -> setOf(clampProfile); selectScalars -> setOf(scalarProfile); selectVoxelBoxes -> setOf(voxelProfile); selectInteraction -> setOf(interactionProfile); selectJson -> setOf(jsonProfile); selectInterpolation -> setOf(interpolationProfile); selectHsv -> setOf(hsvProfile); selectUtil -> setOf(utilProfile); selectTerrain -> setOf(terrainProfile); selectUuid -> setOf(uuidProfile); else -> emptySet() }
                override fun analyze(projectDir:Path)=run(projectDir,false)
                override fun apply(projectDir:Path)=run(projectDir,true)
                private fun run(projectDir:Path,write:Boolean):PassResult = try {
                    require(p.toRealPath()==p && Files.isRegularFile(p,NOFOLLOW_LINKS)) { "Expected a physical namespace marker" }
                    val raw=Files.newInputStream(p, java.nio.file.StandardOpenOption.READ,NOFOLLOW_LINKS).use {
                        val bytes=it.readNBytes(16385)
                        require(bytes.size<=16384) { "Native namespace marker exceeds limit" }
                        bytes.decodeToString(throwOnInvalidSequence=true)
                    }
                    val lines=raw.removeSuffix("\n").split('\n')
                    require(listOf(selectCorners,selectAngles,selectClamps,selectScalars,selectVoxelBoxes,selectInteraction,selectJson,selectInterpolation,selectHsv,selectUtil,selectTerrain,selectUuid).count { it }<=1) { "Exactly one native profile at a time" }
                    val expected=when { selectCorners -> cornerProfile; selectAngles -> angleProfile; selectClamps -> clampProfile; selectScalars -> scalarProfile; selectVoxelBoxes -> voxelProfile; selectInteraction -> interactionProfile; selectJson -> jsonProfile; selectInterpolation -> interpolationProfile; selectHsv -> hsvProfile; selectUtil -> utilProfile; selectTerrain -> terrainProfile; selectUuid -> uuidProfile; else -> profile }
                    require(lines.size==(if(selectJson || selectUtil) 7 else 5) && lines[0]==expected) {
                        if(selectJson) "Expected native JSON profile, four pinned Forge files and two pinned Mojang Gson libraries"
                        else if(selectUtil) "Expected native Util.make profile, four pinned Forge files and two pinned Mojang Guava libraries"
                        else "Expected selected native profile and four pinned files"
                    }
                    val json=if(selectJson) Forge1165To1182PinnedSdkPair.GsonAncestors.open(Path.of(lines[5]),Path.of(lines[6])) else null
                    val util=if(selectUtil) Forge1165To1182PinnedSdkPair.GuavaAncestors.open(Path.of(lines[5]),Path.of(lines[6])) else null
                    val a=Path.of(lines[1]); val b=Path.of(lines[2])
                    val reverify = when {
                        selectJson -> Forge1165To1182PinnedSdkPair.JsonNamedProducer.open(a,b)::revalidate
                        selectUtil || selectUuid -> Forge1165To1182PinnedSdkPair.UtilProducer.open(a,b)::revalidate
                        selectInterpolation || selectHsv || selectTerrain -> Forge1165To1182PinnedSdkPair.RestoredNativeMathPair.open(a,b)::revalidate
                        else -> Forge1165To1182PinnedSdkPair.open(a,b)::revalidate
                    }
                    Forge1165NativeNamespacePass(a,b,Path.of(lines[3]),Path.of(lines[4]),
                        reverify,p,raw,selectCorners,selectAngles,selectClamps,selectScalars,selectVoxelBoxes,selectInteraction,selectInterpolation,selectHsv,selectTerrain,selectUuid,json,util,observeProof,observeMappingIO).run(projectDir,write)
                } catch(ex:Exception) {
                    PassResult(name,emptyList(),errors=listOf(ex.message ?: "Namespace identity rejected"))
                }
            }
        }
    }
}
