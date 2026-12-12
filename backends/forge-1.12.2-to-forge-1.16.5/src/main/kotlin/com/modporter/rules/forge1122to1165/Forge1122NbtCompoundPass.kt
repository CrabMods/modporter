package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserVariableDeclaration
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Verified native compound accessor family only. Does not rewrite tag keys, persisted formats,
 * compressed IO, UUID/long-array encoding, or inventory schema. Experimental route.
 */
internal class Forge1122NbtCompoundPass(
    private val sdk: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val dependencyManifest: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val coordinateTarget: String? = null,
    private val coordinateGuava: String? = System.getenv(Forge1122CoordinateNbtStage.GUAVA_ENV),
    private val borrowedPositionTarget: String? = null,
    private val borrowedGuava: String? = System.getenv(Forge1122CoordinateNbtStage.BORROWED_GUAVA_ENV),
    private val primitiveArrayOwned: Boolean = false,
    private val compoundMergeOwned: Boolean = false,
    private val keyViewOwned: Boolean = false,
    private val stableProducers: Forge1122StableProducerPass? = null,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 typed NBT compound access"
    override val order = 86
    override val registeredRuleIds = buildSet {
        if(coordinateTarget!=null)add(Forge1122CoordinateNbtStage.RULE)
        if(borrowedPositionTarget!=null)add(Forge1122CoordinateNbtStage.BORROWED_RULE)
    }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val output = mutableListOf<Pair<Path, String>>()
        val positionMatches=RuleExecution()
        val solverCaches = Forge1122ScopedSolverCaches()
        try {
            val project = projectDir.toRealPath()
            val sources = project.resolve("src/main/java").toRealPath()
            require(Files.isDirectory(sources) && sources.startsWith(project))
            val elements = mutableListOf<com.github.javaparser.resolution.TypeSolver>()
            elements += JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(sdk))
            elements += solverCaches.source(sources)
            val dependencies = PinnedSourceRoots.read(dependencyManifest)
            require(dependencies.none { it.root == sources })
            dependencies.forEach { elements += solverCaches.source(it.root) }
            elements += JdkClassFileTypeSolver()
            val solver = solverCaches.root(elements)
            val position=coordinateTarget?.let { Forge1122CoordinateNbtStage(sdk,it,coordinateGuava,dependencyManifest,sources) }
            val borrowed=borrowedPositionTarget?.let { Forge1122CoordinateNbtStage(sdk,it,borrowedGuava,dependencyManifest,sources) }
            val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8)
                .setSymbolResolver(JavaSymbolSolver(solver)))
            val listAbiReady = lazy { targetAbi?.let { Forge1165NativeNbtListAbi.verify(it) } == true }
            val files = Files.walk(sources).use { paths -> paths.filter {
                Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
            }.sorted().toList() }
            for (file in files) {
                require(file.toRealPath().startsWith(sources))
                if(position!=null || borrowed!=null || primitiveArrayOwned || compoundMergeOwned || keyViewOwned) {
                    val bytes=Files.readAllBytes(file)
                    val raw=bytes.decodeToString(throwOnInvalidSequence=true)
                    // A selected two-sided primitive-array check owns this candidate even when it refuses.
                    // Do not let the older source-only matcher install the fallback.
                    if(primitiveArrayOwned && Forge1122NativePrimitiveArrayNbtPass.candidate(raw))continue
                    if(compoundMergeOwned && Forge1122NativeClosedCompoundMergePass.candidate(raw))continue
                    if(keyViewOwned && Forge1122NativeNbtKeyViewPass.candidate(raw))continue
                    val branch=when {
                        borrowed!=null && Forge1122CoordinateNbtStage.candidateBorrowed(raw) ->
                            Forge1122CoordinateNbtStage.BORROWED_RULE to borrowed
                        position!=null && Forge1122CoordinateNbtStage.candidate(raw) ->
                            Forge1122CoordinateNbtStage.RULE to position
                        else -> null
                    }
                    if(branch!=null) {
                        val (rule,stage)=branch
                        val isBorrowed=rule==Forge1122CoordinateNbtStage.BORROWED_RULE
                        val match=positionMatches.match(rule,file,1)
                        val made=runCatching { if(isBorrowed)stage.planBorrowed(file,bytes,raw)
                            else stage.plan(file,bytes,raw) }
                        val local=made.getOrNull()
                        if(local==null) match.refuse(made.exceptionOrNull()?.message ?: "native coordinate codec proof failed")
                        else {
                            val done=runCatching { if(write)stage.install(local) }
                            if(done.isSuccess) {
                                match.accept()
                                changes+=Change(file,1,if(isBorrowed)"Guarded borrowed ItemStack coordinate read"
                                    else "Closed three-key native position codec",
                                    if(isBorrowed)"ItemStack.getTagCompound + NBTUtil.getPosFromTag" else "NBTUtil.getPosFromTag/createPosTag",
                                    if(isBorrowed)"ItemStack.getTag + NBTUtil.readBlockPos" else "NBTUtil.readBlockPos/writeBlockPos",
                                    Confidence.HIGH,rule)
                            } else match.refuse(done.exceptionOrNull()?.message ?: "native coordinate codec install failed")
                        }
                        continue
                    }
                }
                val parsed = parser.parse(file)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    errors += "$file: ${parsed.problems}"
                    continue
                }
                val unit = parsed.result.get()
                // The target gzip overload uses try-with-resources. Migrating only the compound
                // would change which exception wins if the write and close both fail.
                val legacyGzip = unit.findFirst(MethodCallExpr::class.java, ::isLegacyGzipWrite).orElse(null)
                if (legacyGzip != null) {
                    skipped += "$file:${legacyGzip.begin.map { it.line }.orElse(0)} native gzip write held: " +
                        "legacy write/close failure ordering requires the validated GZIP rewrite"
                    continue
                }
                // Like the writer, the InputStream reader changed from finally to
                // try-with-resources. A compound-only rewrite would change the primary error.
                val legacyGzipRead = unit.findFirst(MethodCallExpr::class.java, ::isLegacyGzipRead).orElse(null)
                if (legacyGzipRead != null) {
                    skipped += "$file:${legacyGzipRead.begin.map { it.line }.orElse(0)} native gzip read held: " +
                        "legacy read/close failure ordering requires a validated GZIP reader rewrite"
                    continue
                }
                // Target FloatNBT/DoubleNBT canonicalize -0.0 to +0.0 before insertion.
                // Do not emit a partially migrated compound while the floating storage is unproved.
                val floating = unit.findFirst(MethodCallExpr::class.java, ::isLegacyFloatingSetter).orElse(null)
                if (floating != null) {
                    // Never delegate by spellings alone. Defaults, unpaired tags, raw
                    // floating values and unrelated writers keep this safety stop.
                    if (stableProducers != null &&
                        unit.findAll(MethodCallExpr::class.java).count(::isLegacyFloatingSetter) == 3 &&
                        stableProducers.ownsVectorCompound(project, file, unit.tokenRange.orElseThrow().toString())) continue
                    skipped += "$file:${floating.begin.map { it.line }.orElse(0)} native floating NBT setter held: " +
                        "legacy signed zero storage needs a verified floating-value contract"
                    continue
                }
                // The target native raw reader also canonicalizes -0.0. Only hold a positively
                // linked raw input result with a floating observation, not unrelated integral readers.
                val floatingRead = unit.findFirst(MethodCallExpr::class.java, ::observesFloatingRawRead).orElse(null)
                if (floatingRead != null) {
                    skipped += "$file:${floatingRead.begin.map { it.line }.orElse(0)} native floating NBT read held: " +
                        "target raw decoding discards legacy negative zero"
                    continue
                }
                val packageName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                if (unit.types.any {
                        val fqn = "$packageName.${it.nameAsString}"
                        fqn in types || (targetAbi != null && (fqn == OLD_LIST || fqn == TARGET_LIST || fqn in types.values))
                    }) {
                    errors += "$file: authored declaration shadows a native NBT owner"
                    continue
                }
                val plan = NbtCompoundCalls.inspect(unit) { listAbiReady.value }
                plan.refused.forEach { (call, reason) -> skipped += "$file:${call.begin.map { it.line }.orElse(0)} $reason: $call" }
                if (plan.edits.isEmpty()) continue
                if (stableProducers?.reservesNativeTagGraph == true) {
                    // A late graph refusal must also leave this file unchanged. Only a
                    // literal owner token is covered by that graph's candidate inventory.
                    if (unit.tokenRange.orElseThrow().none { it.text == "NBTTagCompound" || it.text == "NBTBase" }) {
                        skipped += "$file: implicit compound use outside the selected native callback graph"
                    }
                    continue
                }

                val oldImports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in types }
                val importedSimple = oldImports.map { it.nameAsString.substringAfterLast('.') }.toSet()
                val otherImports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it !in oldImports }
                    .map { it.nameAsString }.toSet()
                val authored = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                val unresolved = mutableListOf<ClassOrInterfaceType>()
                val typeEdits = unit.findAll(ClassOrInterfaceType::class.java).mapNotNull { type ->
                    // Java has no type-import aliases. Other terminal names cannot bind either native owner.
                    if (type.nameAsString !in nativeCompoundSimpleNames) return@mapNotNull null
                    val from = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (from == null) {
                        if (type.nameWithScope in types || (!type.scope.isPresent && type.nameAsString in importedSimple)) unresolved += type
                        return@mapNotNull null
                    }
                    types[from]?.let { Triple(type, from, it) }
                }
                if (unresolved.isNotEmpty() || typeEdits.any { (node, old, _) -> node.scope.isPresent && node.nameWithScope != old }) {
                    skipped += "$file: unresolved or unsupported compound type spelling; this file was not edited"
                    continue
                }
                val qualify = types.values.filterTo(mutableSetOf()) { target ->
                    val short = target.substringAfterLast('.')
                    short in authored || otherImports.any { it != target && it.substringAfterLast('.') == short }
                }
                if (qualify.isNotEmpty() && ("net" in authored || otherImports.any { it.substringAfterLast('.') == "net" })) {
                    skipped += "$file: qualified target compound type collides with an authored type named net"
                    continue
                }
                val joint = if (unit.findAll(MethodCallExpr::class.java)
                        .any { it.nameAsString == "getTagList" && it.arguments.size == 2 }) {
                    Forge1122ClosedNbtListReads.inspect(unit, plan, typeEdits.map { it.first })
                } else null
                joint?.refused?.forEach { skipped += "$file:$it" }
                val accepted = joint?.takeIf { it.calls.isNotEmpty() && listAbiReady.value }
                if (joint != null && joint.calls.isNotEmpty() && accepted == null)
                    skipped += "$file: closed NBT list read held: authenticated target ABI not supplied"

                val built = if (unit.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == "NBTTagList" }) {
                    Forge1122FreshNbtListWrites.inspect(unit, plan, typeEdits.map { it.first })
                } else null
                built?.refused?.forEach { skipped += "$file:$it" }
                val acceptedBuild = built?.takeIf { it.calls.isNotEmpty() && listAbiReady.value }
                if (built != null && built.calls.isNotEmpty() && acceptedBuild == null)
                    skipped += "$file: fresh NBT list write held: authenticated target ABI not supplied"

                // Choosing a new simple import is safe only when this compilation unit has no
                // existing identifier of that spelling, wildcard/ordinary imports notwithstanding.
                val listTypes = accepted?.types.orEmpty().filter { it.targetFqn == TARGET_LIST }
                    .map { it.source to Forge1122NbtListReads.RULE } +
                    acceptedBuild?.types.orEmpty().map { it to Forge1122FreshNbtListWrites.RULE }
                val allNames = if (listTypes.isEmpty()) emptyList() else unit.findAll(SimpleName::class.java)
                val listCollision = allNames.any { it.identifier == "ListNBT" } ||
                    unit.imports.any { it.nameAsString.substringAfterLast('.') == "ListNBT" }
                val safeList = accepted?.takeUnless { listCollision }
                if (accepted != null && safeList == null)
                    skipped += "$file: closed NBT list read held: target ListNBT spelling is already used"
                val safeBuild = acceptedBuild?.takeUnless { listCollision }
                if (acceptedBuild != null && safeBuild == null)
                    skipped += "$file: fresh NBT list write held: target ListNBT spelling is already used"
                // Imports and local declarations are shared by the scalar and typed-list plans.
                // Do not change those owners while a native use still requires its legacy ABI.
                // In particular hasKey() alone must not strand an unconverted getTagList().
                if (plan.refused.any { (call, _) -> NbtCompoundCalls.touchesNativeOwner(call) } ||
                    !joint?.refused.isNullOrEmpty() || !built?.refused.isNullOrEmpty() ||
                    (!joint?.calls.isNullOrEmpty() && safeList == null) ||
                    (!built?.calls.isNullOrEmpty() && safeBuild == null)) continue
                val confirmedListTypes = if (listCollision) emptyList() else listTypes
                check(confirmedListTypes.indices.all { i ->
                    confirmedListTypes.take(i).none { it.first === confirmedListTypes[i].first }
                }) { "NBT list read and write plans overlap at $file" }
                val retainOldListImport = allNames.any { name ->
                    name.identifier == "NBTTagList" && confirmedListTypes.none { it.first.name === name }
                }
                LexicalPreservingPrinter.setup(unit)
                if (confirmedListTypes.isNotEmpty()) {
                    for ((node, rule) in confirmedListTypes) {
                        changes += Change(file, node.begin.map { it.line }.orElse(0), "Closed native NBT list local",
                            node.nameAsString, "ListNBT", Confidence.HIGH, rule)
                        check(node.replace(StaticJavaParser.parseClassOrInterfaceType("ListNBT")))
                    }
                    unit.addImport(TARGET_LIST)
                    if (!retainOldListImport) unit.imports.filter {
                        !it.isStatic && !it.isAsterisk && it.nameAsString == OLD_LIST
                    }.forEach { it.remove() }
                    for ((call, replacement) in safeList?.calls.orEmpty()) {
                        changes += Change(file, call.begin.map { it.line }.orElse(0), "Closed native NBT list read",
                            call.nameAsString, replacement, Confidence.HIGH, Forge1122NbtListReads.RULE)
                        call.setName(replacement)
                    }
                }
                for (call in safeBuild?.calls.orEmpty()) {
                    changes += Change(file, call.begin.map { it.line }.orElse(0), "Fresh homogeneous native NBT append",
                        call.nameAsString, "add", Confidence.HIGH, Forge1122FreshNbtListWrites.RULE)
                    call.setName("add")
                }
                for ((node, from, target) in typeEdits.asReversed()) {
                    val useQualified = node.scope.isPresent || target in qualify
                    val replacement = StaticJavaParser.parseClassOrInterfaceType(if (useQualified) target else target.substringAfterLast('.'))
                    node.typeArguments.ifPresent { list ->
                        val copied = NodeList<Type>()
                        list.forEach { copied.add(it.clone()) }
                        replacement.setTypeArguments(copied)
                    }
                    val annotations = NodeList<AnnotationExpr>()
                    node.annotations.forEach { annotations.add(it.clone()) }
                    replacement.setAnnotations(annotations)
                    if (!useQualified && target !in otherImports && oldImports.none { it.nameAsString == from }) unit.addImport(target)
                    check(node.replace(replacement)) { "Could not preserve resolved type at $file" }
                }
                for (old in oldImports) {
                    val target = types.getValue(old.nameAsString)
                    if (target in qualify || target in otherImports) old.remove() else old.setName(target)
                }
                for ((call, replacement) in plan.edits) {
                    changes += Change(file, call.begin.map { it.line }.orElse(0), "Resolved native NBT compound", call.nameAsString,
                        replacement, Confidence.HIGH, NbtCompoundCalls.RULE)
                    call.setName(replacement)
                }
                val rendered = LexicalPreservingPrinter.print(unit)
                if (safeList != null || safeBuild != null)
                    check(JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8)).parse(rendered).isSuccessful) {
                        "Closed native NBT list lexical output is not valid Java: $file"
                    }
                output += file to rendered
            }
            dependencies.forEach { it.verify() }
            if (write && errors.isEmpty()) output.forEach { (path, value) -> Files.writeString(path, value, UTF_8) }
        } catch (e: Exception) {
            errors += e.message ?: e.javaClass.name
        } finally {
            solverCaches.close()
        }
        return positionMatches.recordIn(PassResult(name,if(errors.isEmpty())changes
            else changes.filter {it.ruleId in registeredRuleIds},errors,skipped))
    }

    private fun isLegacyGzipWrite(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "writeCompressed" || call.arguments.size != 2) return false
        val method = runCatching { call.resolve() }.getOrNull() ?: return false
        return method.isStatic && method.declaringType().qualifiedName == "net.minecraft.nbt.CompressedStreamTools" &&
            method.numberOfParams == 2 && method.returnType.describe() == "void" &&
            method.getParam(0).type.describe() == "net.minecraft.nbt.NBTTagCompound" &&
            method.getParam(1).type.describe() == "java.io.OutputStream"
    }

    private fun isLegacyGzipRead(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "readCompressed" || call.arguments.size != 1) return false
        val method = runCatching { call.resolve() }.getOrNull() ?: return false
        return method.isStatic && method.declaringType().qualifiedName == "net.minecraft.nbt.CompressedStreamTools" &&
            method.numberOfParams == 1 && method.returnType.describe() == "net.minecraft.nbt.NBTTagCompound" &&
            method.getParam(0).type.describe() == "java.io.InputStream"
    }

    private fun isLegacyFloatingSetter(call: MethodCallExpr): Boolean {
        val expected = when (call.nameAsString) {
            "setFloat" -> "float"
            "setDouble" -> "double"
            else -> return false
        }
        if (call.arguments.size != 2) return false
        val native = runCatching { call.resolve() }.getOrNull() ?: return false
        return !native.isStatic && native.declaringType().qualifiedName == NbtCompoundCalls.OWNER &&
            native.numberOfParams == 2 && native.returnType.describe() == "void" &&
            native.getParam(0).type.describe() == "java.lang.String" && native.getParam(1).type.describe() == expected
    }

    private fun observesFloatingRawRead(call: MethodCallExpr): Boolean {
        val kind = when (call.nameAsString) {
            "getFloat" -> "float"
            "getDouble" -> "double"
            else -> return false
        }
        if (call.arguments.size != 1) return false
        return runCatching {
            val native = call.resolve()
            !native.isStatic && native.declaringType().qualifiedName == NbtCompoundCalls.OWNER &&
                native.numberOfParams == 1 && native.returnType.describe() == kind &&
                native.getParam(0).type.describe() == "java.lang.String" &&
                call.scope.map { isNativeRawReadResult(it, 24) }.orElse(false)
        }.getOrDefault(false)
    }

    private fun isNativeRawReadResult(value: Expression, steps: Int): Boolean {
        if (steps == 0) return false
        if (value.isEnclosedExpr) return isNativeRawReadResult(value.asEnclosedExpr().inner, steps - 1)
        if (value.isNameExpr) {
            val local = value.asNameExpr().resolve() as? JavaParserVariableDeclaration ?: return false
            val binding = local.variableDeclarator
            if (binding.parentNode.orElse(null) !is VariableDeclarationExpr) return false
            return binding.initializer.map { isNativeRawReadResult(it, steps - 1) }.orElse(false)
        }
        val call = if (value.isMethodCallExpr) value.asMethodCallExpr() else return false
        if (call.nameAsString != "read" || call.arguments.size !in 1..2) return false
        val method = call.resolve()
        return method.isStatic && method.declaringType().qualifiedName == "net.minecraft.nbt.CompressedStreamTools" &&
            method.returnType.describe() == NbtCompoundCalls.OWNER &&
            (0 until method.numberOfParams).map { method.getParam(it).type.describe() } in setOf(
                listOf("java.io.DataInputStream"), listOf("java.io.DataInput", "net.minecraft.nbt.NBTSizeTracker"),
            )
    }

    companion object {
        private const val OLD_LIST = "net.minecraft.nbt.NBTTagList"
        private const val TARGET_LIST = "net.minecraft.nbt.ListNBT"
        private val types = mapOf(
            NbtCompoundCalls.OWNER to "net.minecraft.nbt.CompoundNBT",
            "net.minecraft.nbt.NBTBase" to "net.minecraft.nbt.INBT",
        )
        private val nativeCompoundSimpleNames = types.keys.map { it.substringAfterLast('.') }.toSet()
    }
}
