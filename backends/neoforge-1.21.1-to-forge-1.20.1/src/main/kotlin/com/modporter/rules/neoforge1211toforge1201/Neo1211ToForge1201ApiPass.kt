package com.modporter.rules.neoforge1211toforge1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Dual-SDK-verified semantic + AST/symbol API pass for `neoforge@1.21.1 -> forge@1.20.1`.
 *
 * Enforces strict refusal for unprovable reverse contracts:
 * - Custom `DataComponentType` / `DeferredRegister.createDataComponents` / unproven `DataComponents.*`
 * - `CustomPacketPayload` / `RegisterPayloadHandlersEvent`
 * - `AttachmentType`
 * - Mixed-bus or unresolved `@EventBusSubscriber`
 * - Ambiguous/conflicting type shadows
 */
internal class Neo1211ToForge1201ApiPass(
    private val context: MigrationContext,
    private val symbols: Neo1211SourceClasspath,
    private val targetMembersResource: String,
    private val reverseTableResource: String,
    private val eventBusesResource: String = Neo1211ToForge1201RulePackProvider.EVENT_BUSES_RESOURCE
) : Pass {
    override val name = "Backport NeoForge 1.21.1 Java APIs to Forge 1.20.1"
    override val order = 5
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")
    private data class SpanEdit(val start: Int, val before: String, val after: String)
    private data class EventBusTable(
        val modEvents: Set<String>,
        val forgeEvents: Set<String>,
        val modBySimple: Map<String, Set<String>>,
        val forgeBySimple: Map<String, Set<String>>,
        val ambiguousSimple: Set<String>
    )

    private data class TargetMemberIndex(
        val owners: Set<String>,
        val methodsByOwner: Map<String, Set<String>>,
        val supersByOwner: Map<String, Set<String>>
    )

    private val targetIndex: TargetMemberIndex by lazy { loadTargetIndex() }
    private val targetOwners: Set<String> get() = targetIndex.owners
    private val reverseTypes: Map<String, String> by lazy { loadReverseTypes() }
    private val eventBuses: EventBusTable by lazy { loadEventBuses() }

    private fun loadEventBuses(): EventBusTable {
        val stream = requireNotNull(javaClass.getResourceAsStream(eventBusesResource)) {
            "Missing event buses table: $eventBusesResource"
        }
        val root = Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
        val modSet = root.getValue("modBusEvents").jsonArray.map { it.jsonPrimitive.content }.toSet()
        val forgeSet = root.getValue("forgeBusEvents").jsonArray.map { it.jsonPrimitive.content }.toSet()
        val amb = root["ambiguousSimpleNames"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
        return EventBusTable(
            modEvents = modSet,
            forgeEvents = forgeSet,
            modBySimple = modSet.groupBy { it.substringAfterLast('.') }.mapValues { it.value.toSet() },
            forgeBySimple = forgeSet.groupBy { it.substringAfterLast('.') }.mapValues { it.value.toSet() },
            ambiguousSimple = amb
        )
    }

    private fun loadTargetIndex(): TargetMemberIndex {
        val stream = requireNotNull(javaClass.getResourceAsStream(targetMembersResource)) {
            "Missing Forge 1.20.1 target member index: $targetMembersResource"
        }
        val owners = HashSet<String>(10000)
        val methods = HashMap<String, MutableSet<String>>(8000)
        val supers = HashMap<String, MutableSet<String>>(8000)
        GZIPInputStream(stream).use { gz ->
            BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty() || line[0] == '#') continue
                    val parts = line.split('\t')
                    if (parts.size < 3) continue
                    val owner = parts[1].replace('$', '.')
                    owners.add(owner)
                    when (parts[0]) {
                        "M" -> methods.getOrPut(owner) { HashSet() }.add(parts[2])
                        "S" -> supers.getOrPut(owner) { HashSet() }.add(parts[2].replace('$', '.'))
                    }
                }
            }
        }
        return TargetMemberIndex(owners, methods, supers)
    }

    private fun hasTargetMethodInHierarchy(owner: String, methodName: String): Boolean {
        val queue = ArrayDeque<String>()
        val seen = HashSet<String>()
        queue.add(owner)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            if (targetIndex.methodsByOwner[cur]?.contains(methodName) == true) return true
            targetIndex.supersByOwner[cur]?.let { queue.addAll(it) }
        }
        return false
    }

    private fun isSubtypeOf(owner: String, targetSuper: String): Boolean {
        if (owner == targetSuper) return true
        val queue = ArrayDeque<String>()
        val seen = HashSet<String>()
        queue.add(owner)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            if (cur == targetSuper) return true
            targetIndex.supersByOwner[cur]?.let { queue.addAll(it) }
        }
        return false
    }

    private fun resolveTypeFqn(raw: String, unit: CompilationUnit): String? {
        val base = raw.substringBefore('<').trim()
        if (base in targetOwners) return base
        val first = base.substringBefore('.')
        val tail = if ('.' in base) "." + base.substringAfter('.') else ""
        val imported = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == first }?.nameAsString
        if (imported != null) {
            val cand = imported + tail
            if (cand in targetOwners) return cand
        }
        return null
    }

    private fun loadReverseTypes(): Map<String, String> {
        val stream = requireNotNull(javaClass.getResourceAsStream(reverseTableResource)) {
            "Missing Hop 2 reverse API table: $reverseTableResource"
        }
        val root = Json.parseToJsonElement(stream.use { it.readBytes().toString(Charsets.UTF_8) }).jsonObject
        val map = linkedMapOf<String, String>()
        for (el in root.getValue("types").jsonArray) {
            val o = el.jsonObject
            val from = o.getValue("from").jsonPrimitive.content
            val to = o.getValue("to").jsonPrimitive.content
            require(map.putIfAbsent(from, to) == null) { "Duplicate Hop 2 reverse type mapping: $from" }
        }
        return map
    }

    override fun analyze(projectDir: Path): PassResult = process(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, apply = true)

    private fun process(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(symbols.parserConfiguration())
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val javaFiles = mutableListOf<Path>()
        Files.walk(project).use { stream ->
            stream.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "java" }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val srcIdx = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (srcIdx == null || parts.take(srcIdx).any { it in excluded }) return@forEach
                javaFiles.add(file)
            }
        }
        val deferredHolderFields = scanDeferredHolderFields(javaFiles, parser)
        val recipeSerializerByFactory = scanSimpleRecipeSerializers(javaFiles, parser)
        val (savedDataFactories, removableFactoryOwners) = scanSavedDataFactories(javaFiles, parser)
        val customRegistries = scanCustomRegistries(javaFiles, parser)
        val nbtSerializableTypes = scanNbtSerializableTypes(javaFiles, parser)
        val customResultEvents = scanCustomResultEvents(javaFiles, parser)
        for (file in javaFiles) {
            val rel = project.relativize(file)
            try {
                val before = file.readText()
                val after = transformFile(
                    before,
                    parser,
                    deferredHolderFields,
                    recipeSerializerByFactory,
                    savedDataFactories,
                    removableFactoryOwners,
                    customRegistries,
                    nbtSerializableTypes,
                    customResultEvents
                )
                if (before != after) {
                    if (apply) file.writeText(after)
                    changes += Change(
                        file, 1,
                        "Backport NeoForge 1.21.1 APIs to Forge 1.20.1",
                        before, after, Confidence.HIGH, "backport-neo1211-forge1201-api"
                    )
                }
            } catch (e: IllegalArgumentException) {
                errors += "$rel: ${e.message}"
            }
        }
        return PassResult(name, changes, errors)
    }

    private fun scanDeferredHolderFields(files: List<Path>, parser: JavaParser): Set<Pair<String, String>> {
        val result = mutableSetOf<Pair<String, String>>()
        val holderSimple = setOf("DeferredItem", "DeferredBlock", "DeferredHolder")
        val holderFqn = holderSimple.map { "net.neoforged.neoforge.registries.$it" }.toSet()
        for (file in files) {
            val text = file.readText()
            if (holderSimple.none { it in text }) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            for (fd in unit.findAll(FieldDeclaration::class.java)) {
                val type = fd.elementType as? ClassOrInterfaceType ?: continue
                if (type.nameAsString !in holderSimple && type.nameWithScope !in holderFqn) continue
                val owner = fd.findAncestor(TypeDeclaration::class.java).orElse(null)?.nameAsString ?: continue
                for (v in fd.variables) {
                    result += owner to v.nameAsString
                }
            }
        }
        return result
    }

    private fun scanSimpleRecipeSerializers(files: List<Path>, parser: JavaParser): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val ambiguous = mutableSetOf<String>()
        for (file in files) {
            val text = file.readText()
            if ("SimpleCraftingRecipeSerializer" !in text) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            val pkg = unit.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            for (fd in unit.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic) continue
                val ft = fd.elementType as? ClassOrInterfaceType ?: continue
                if (ft.nameAsString != "SimpleCraftingRecipeSerializer" &&
                    ft.nameWithScope != "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
                ) continue
                val owner = fd.findAncestor(TypeDeclaration::class.java).orElse(null)?.nameAsString ?: continue
                val ownerFqn = pkg + owner
                for (v in fd.variables) {
                    val init = v.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                    if (init.arguments.size != 1) continue
                    val arg = init.getArgument(0) as? MethodReferenceExpr ?: continue
                    if (arg.identifier != "new") continue
                    val refSimple = "${arg.scope}::new"
                    val refKey = refSimple.substringAfterLast('.')
                    val targetRef = "$ownerFqn.${v.nameAsString}"
                    for (k in setOf(refSimple, "$refKey::new")) {
                        val existing = result[k]
                        if (existing != null && existing != targetRef) {
                            ambiguous += k
                        } else {
                            result[k] = targetRef
                        }
                    }
                }
            }
        }
        ambiguous.forEach { result.remove(it) }
        return result
    }

    private data class SavedDataFactoryInfo(val ctorExpr: String, val loadExpr: String)

    private fun scanSavedDataFactories(
        files: List<Path>,
        parser: JavaParser
    ): Pair<Map<String, SavedDataFactoryInfo>, Set<String>> {
        val factories = linkedMapOf<String, SavedDataFactoryInfo>()
        val simpleNames = mutableMapOf<String, MutableSet<String>>()
        val units = mutableListOf<Pair<Path, CompilationUnit>>()
        for (file in files) {
            val text = file.readText()
            if ("SavedData" !in text && "factory()" !in text) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            units += file to unit
            val pkg = unit.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            fun indexClass(prefix: String, cls: ClassOrInterfaceDeclaration) {
                val qualified = prefix + cls.nameAsString
                val extendsSaved = cls.extendedTypes.any {
                    it.nameAsString == "SavedData" || it.nameWithScope == "net.minecraft.world.level.saveddata.SavedData"
                }
                if (extendsSaved) {
                    val fMethod = cls.methods.firstOrNull { m ->
                        m.isStatic && m.nameAsString == "factory" && m.parameters.isEmpty() &&
                            m.typeAsString.let {
                                it.startsWith("Factory<") || it.startsWith("SavedData.Factory<") ||
                                    it.startsWith("net.minecraft.world.level.saveddata.SavedData.Factory<")
                            }
                    }
                    val ret = fMethod?.body?.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                    val oc = ret?.expression?.orElse(null) as? ObjectCreationExpr
                    if (oc != null && (oc.arguments.size == 2 || (oc.arguments.size == 3 && oc.getArgument(2) is NullLiteralExpr))) {
                        val info = SavedDataFactoryInfo(oc.getArgument(0).toString(), oc.getArgument(1).toString())
                        factories[qualified] = info
                        val relFromPkg = qualified.removePrefix(pkg)
                        factories[relFromPkg] = info
                        simpleNames.getOrPut(cls.nameAsString) { mutableSetOf() } += qualified
                    }
                }
                for (m in cls.members) {
                    if (m is ClassOrInterfaceDeclaration) indexClass("$qualified.", m)
                }
            }
            for (t in unit.types) {
                if (t is ClassOrInterfaceDeclaration) indexClass(pkg, t)
            }
        }
        // Only register unambiguous bare simple-name keys.
        for ((simple, fqns) in simpleNames) {
            if (fqns.size == 1) {
                factories[simple] = factories.getValue(fqns.single())
            }
        }
        // Determine which factory owners have EVERY factory() call strictly inside computeIfAbsent/get on getDataStorage().
        val nonRemovable = mutableSetOf<String>()
        if (factories.isNotEmpty()) {
            for ((_, unit) in units) {
                for (mc in unit.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString != "factory" || mc.arguments.isNotEmpty()) continue
                    val scopeStr = mc.scope.orElse(null)?.toString()
                    val ownerKey = when {
                        scopeStr != null && scopeStr in factories -> scopeStr
                        scopeStr != null && scopeStr.substringAfterLast('.') in factories -> scopeStr.substringAfterLast('.')
                        scopeStr == null -> mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString
                        else -> null
                    } ?: continue
                    val parent = mc.parentNode.orElse(null) as? MethodCallExpr
                    val ok = parent != null &&
                        parent.arguments.size == 2 &&
                        parent.getArgument(0) === mc &&
                        parent.nameAsString in setOf("computeIfAbsent", "get") &&
                        parent.scope.orElse(null)?.let { it is MethodCallExpr && it.nameAsString == "getDataStorage" } == true
                    if (!ok) {
                        nonRemovable += ownerKey
                        nonRemovable += ownerKey.substringAfterLast('.')
                    }
                }
            }
        }
        val removable = factories.keys.filter { it !in nonRemovable && it.substringAfterLast('.') !in nonRemovable }.toSet()
        return factories to removable
    }

    private data class CustomRegistryInfo(val ownerSimple: String, val ownerFqn: String, val fieldName: String, val isMapCodecElement: Boolean)

    private fun scanCustomRegistries(files: List<Path>, parser: JavaParser): Map<String, CustomRegistryInfo> {
        val result = linkedMapOf<String, CustomRegistryInfo>()
        for (file in files) {
            val text = file.readText()
            if ("makeRegistry(" !in text) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            val pkg = unit.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            for (fd in unit.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic || fd.variables.size != 1) continue
                val v = fd.getVariable(0)
                val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "makeRegistry" || init.arguments.size != 1) continue
                val ft = fd.elementType as? ClassOrInterfaceType ?: continue
                if (ft.nameAsString != "Registry" && ft.nameWithScope != "net.minecraft.core.Registry") continue
                val elemArg = ft.typeArguments.orElse(null)?.singleOrNull()?.asString() ?: ""
                val isMapCodec = elemArg.startsWith("MapCodec<") || elemArg.startsWith("com.mojang.serialization.MapCodec<")
                val owner = fd.findAncestor(TypeDeclaration::class.java).orElse(null)?.nameAsString ?: continue
                val ownerFqn = pkg + owner
                val info = CustomRegistryInfo(owner, ownerFqn, v.nameAsString, isMapCodec)
                result["$owner.${v.nameAsString}"] = info
                result["$ownerFqn.${v.nameAsString}"] = info
            }
        }
        return result
    }

    private fun scanNbtSerializableTypes(files: List<Path>, parser: JavaParser): Set<String> {
        val supers = mutableMapOf<String, MutableSet<String>>()
        val direct = mutableSetOf<String>()
        for (file in files) {
            val text = file.readText()
            if ("INBTSerializable" !in text && "extends " !in text && "implements " !in text) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val name = cls.nameAsString
                val parents = (cls.extendedTypes + cls.implementedTypes).map { it.nameAsString }
                for (p in parents) {
                    if (p == "INBTSerializable" || p.endsWith(".INBTSerializable")) {
                        direct += name
                    } else {
                        supers.getOrPut(p) { mutableSetOf() } += name
                    }
                }
            }
        }
        val all = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.addAll(direct)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!all.add(cur)) continue
            supers[cur]?.let { queue.addAll(it) }
        }
        return all
    }

    private fun scanCustomResultEvents(files: List<Path>, parser: JavaParser): Set<String> {
        val result = mutableSetOf<String>()
        val targetConstants = setOf("DENY", "DEFAULT", "ALLOW")
        for (file in files) {
            val text = file.readText()
            if ("enum Result" !in text || "getResult()" !in text || "setResult(" !in text) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val isEvent = cls.extendedTypes.any { it.nameAsString.endsWith("Event") }
                if (!isEvent) continue
                val resEnum = cls.members.filterIsInstance<com.github.javaparser.ast.body.EnumDeclaration>()
                    .firstOrNull { it.nameAsString == "Result" } ?: continue
                if (resEnum.entries.map { it.nameAsString }.toSet() != targetConstants) continue
                val hasGetter = cls.methods.any { it.nameAsString == "getResult" && it.parameters.isEmpty() && it.typeAsString == "Result" }
                val hasSetter = cls.methods.any { it.nameAsString == "setResult" && it.parameters.size == 1 && it.getParameter(0).typeAsString == "Result" }
                if (hasGetter && hasSetter) {
                    result += cls.nameAsString
                    unit.packageDeclaration.ifPresent { pkg -> result += "${pkg.nameAsString}.${cls.nameAsString}" }
                }
            }
        }
        return result
    }

    private fun transformFile(
        source: String,
        parser: JavaParser,
        deferredHolderFields: Set<Pair<String, String>> = emptySet(),
        recipeSerializerByFactory: Map<String, String> = emptyMap(),
        savedDataFactories: Map<String, SavedDataFactoryInfo> = emptyMap(),
        removableFactoryOwners: Set<String> = emptySet(),
        customRegistries: Map<String, CustomRegistryInfo> = emptyMap(),
        nbtSerializableTypes: Set<String> = emptySet(),
        customResultEvents: Set<String> = emptySet()
    ): String {
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Unparseable Java source: ${parsed.problems.joinToString { it.message }}" }
        val unit = parsed.result.orElseThrow()
        val lineStarts = computeLineStarts(source)

        // 1. Strict contract refusals for unprovable NeoForge 1.21.1-only constructs.
        rejectUnprovableConstructs(unit)

        val edits = mutableListOf<SpanEdit>()
        val pendingImports = linkedSetOf<String>()
        val declaredTypeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
        val existingImportsBySimple = unit.imports
            .filter { !it.isStatic && !it.isAsterisk }
            .associate { it.name.identifier to it.nameAsString }
        fun importName(fqn: String): String {
            val simple = fqn.substringAfterLast('.')
            val existing = existingImportsBySimple[simple]
            if (existing == fqn || (existing != null && reverseTypes[existing] == fqn)) return simple
            if (existing != null) return fqn
            if (simple in declaredTypeNames) return fqn
            val conflictPending = pendingImports.firstOrNull { it.substringAfterLast('.') == simple && it != fqn }
            if (conflictPending != null) return fqn
            pendingImports += fqn
            return simple
        }
        fun overlaps(start: Int, end: Int): Boolean =
            edits.any { e -> start < e.start + e.before.length && e.start < end }
        fun addEdit(start: Int, end: Int, replacement: String) {
            if (start < 0 || end > source.length || end < start || overlaps(start, end)) return
            edits += SpanEdit(start, source.substring(start, end), replacement)
        }
        fun bounds(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (lineStarts[r.begin.line - 1] + r.begin.column - 1) to
                (lineStarts[r.end.line - 1] + r.end.column)
        }
        fun nodeEndOffset(node: Node, token: String): Int {
            val end = node.range.orElseThrow().end
            return lineStarts[end.line - 1] + end.column - token.length
        }

        // 2. `@Mod(value = MOD_ID, dist = Dist.DEDICATED_SERVER|CLIENT)` -> `@Mod(MOD_ID)` + constructor dist guard
        val hasModImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.fml.common.Mod" }
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val modAnn = cls.annotations.firstOrNull {
                it.nameAsString == "net.neoforged.fml.common.Mod" || (hasModImport && it.nameAsString == "Mod")
            } as? NormalAnnotationExpr ?: continue
            val distPair = modAnn.pairs.firstOrNull { it.nameAsString == "dist" } ?: continue
            val valuePair = modAnn.pairs.firstOrNull { it.nameAsString == "value" }
                ?: throw IllegalArgumentException("@Mod with dist requires explicit value = ...")
            val distExpr = distPair.value.toString().trim()
            val expectedDist = when (distExpr) {
                "Dist.DEDICATED_SERVER", "net.neoforged.api.distmarker.Dist.DEDICATED_SERVER" -> "net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER"
                "Dist.CLIENT", "net.neoforged.api.distmarker.Dist.CLIENT" -> "net.minecraftforge.api.distmarker.Dist.CLIENT"
                else -> throw IllegalArgumentException("Unsupported @Mod dist expression: $distExpr")
            }
            val (ms, me) = bounds(modAnn)
            val valText = valuePair.value.toString()
            val annName = modAnn.nameAsString
            addEdit(ms, me, "@$annName($valText)")

            val ctors = cls.constructors
            require(ctors.size == 1 && ctors[0].parameters.isEmpty()) {
                "@Mod(dist = ...) constructor rewrite requires a single no-arg constructor"
            }
            val bodyStart = ctors[0].body.range.orElseThrow().begin
            val openIdx = lineStarts[bodyStart.line - 1] + bodyStart.column
            // Satisfy Java definite assignment for uninitialized instance final reference fields in the early-return branch.
            val uninitFinals = cls.fields.filter { !it.isStatic && it.isFinal }
                .flatMap { f -> f.variables }
                .filter { it.initializer.isEmpty }
                .map { v ->
                    require(v.type.isReferenceType) {
                        "@Mod(dist = ...) cannot guard constructor with uninitialized primitive final field: ${v.nameAsString}"
                    }
                    "            this.${v.nameAsString} = null;"
                }
            val initLines = if (uninitFinals.isNotEmpty()) "\n" + uninitFinals.joinToString("\n") else ""
            val guard = "\n        if (net.minecraftforge.fml.loading.FMLEnvironment.dist != $expectedDist) {$initLines\n            return;\n        }"
            addEdit(openIdx, openIdx, guard)
        }

        // 3. `@EventBusSubscriber` -> `@Mod.EventBusSubscriber(..., bus = Mod.EventBusSubscriber.Bus.MOD|FORGE)`
        val hasEbsImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.fml.common.EventBusSubscriber" }
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val ebsAnn = cls.annotations.firstOrNull {
                it.nameAsString == "net.neoforged.fml.common.EventBusSubscriber" || (hasEbsImport && it.nameAsString == "EventBusSubscriber")
            } ?: continue
            val subMethods = cls.methods.filter { m -> m.annotations.any { it.nameAsString.endsWith("SubscribeEvent") } }
            require(subMethods.isNotEmpty()) { "@EventBusSubscriber class ${cls.nameAsString} has no @SubscribeEvent methods to prove bus" }
            val explicitBus = (ebsAnn as? NormalAnnotationExpr)?.pairs
                ?.firstOrNull { it.nameAsString == "bus" }?.value?.toString()?.let { raw ->
                    when {
                        raw.endsWith(".MOD") -> "MOD"
                        raw.endsWith(".GAME") || raw.endsWith(".FORGE") -> "FORGE"
                        else -> "UNKNOWN"
                    }
                }
            val buses = subMethods.map { classifyEventBus(it, unit) }.toSet()
            require(buses.size == 1 && "UNKNOWN" !in buses) {
                "@EventBusSubscriber class ${cls.nameAsString} has mixed or unresolved event buses: $buses"
            }
            val inferredBus = buses.single()
            require(explicitBus == null || explicitBus == inferredBus) {
                "@EventBusSubscriber class ${cls.nameAsString} declares bus=$explicitBus but @SubscribeEvent methods belong to $inferredBus"
            }
            val busEnum = if (inferredBus == "MOD") {
                "net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD"
            } else {
                "net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.FORGE"
            }
            if (ebsAnn is NormalAnnotationExpr) {
                val keptPairs = ebsAnn.pairs.filter { it.nameAsString != "bus" }.map { p ->
                    val pv = p.value.toString()
                    if (p.nameAsString == "value" && "Dist." in pv) "${p.nameAsString} = $pv" else "${p.nameAsString} = $pv"
                } + "bus = $busEnum"
                val (as_, ae) = bounds(ebsAnn)
                addEdit(as_, ae, "@net.minecraftforge.fml.common.Mod.EventBusSubscriber(${keptPairs.joinToString(", ")})")
            } else {
                val (as_, ae) = bounds(ebsAnn)
                addEdit(as_, ae, "@net.minecraftforge.fml.common.Mod.EventBusSubscriber(bus = $busEnum)")
            }
        }
        // Remove standalone `import net.neoforged.fml.common.EventBusSubscriber;` when all usages were rewritten
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.neoforged.fml.common.EventBusSubscriber") {
                var (is_, ie) = bounds(imp)
                if (ie < source.length && source[ie] == '\r') ie++
                if (ie < source.length && source[ie] == '\n') ie++
                addEdit(is_, ie, "")
            }
        }

        // 4. `@Mod` constructor with `(IEventBus)`, `(ModContainer)`, or both in either order -> `()`
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isMod = cls.annotations.any {
                it.nameAsString == "net.neoforged.fml.common.Mod" || (hasModImport && it.nameAsString == "Mod")
            }
            if (!isMod) continue
            for (ctor in cls.constructors) {
                if (ctor.parameters.isEmpty() || ctor.parameters.size > 2) continue
                fun isBusType(t: String) = t == "IEventBus" || t == "net.neoforged.bus.api.IEventBus"
                fun isContainerType(t: String) = t == "ModContainer" || t == "net.neoforged.fml.ModContainer"
                val busParam = ctor.parameters.firstOrNull { isBusType(it.typeAsString) }
                val containerParam = ctor.parameters.firstOrNull { isContainerType(it.typeAsString) }
                if (busParam == null && containerParam == null) continue
                for (p in ctor.parameters) {
                    require(isBusType(p.typeAsString) || isContainerType(p.typeAsString)) {
                        "Unsupported @Mod constructor parameter: ${p.typeAsString}"
                    }
                }
                require(ctor.parameters.count { isBusType(it.typeAsString) } <= 1 &&
                    ctor.parameters.count { isContainerType(it.typeAsString) } <= 1) {
                    "Duplicate @Mod constructor parameter types in ${cls.nameAsString}"
                }
                val (ps, _) = bounds(ctor.parameters.first())
                val (_, lastEnd) = bounds(ctor.parameters.last())
                addEdit(ps, lastEnd, "")
                val bodyStart = ctor.body.range.orElseThrow().begin
                val openIdx = lineStarts[bodyStart.line - 1] + bodyStart.column
                val injected = buildString {
                    val fmlCtx by lazy { importName("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext") }
                    if (busParam != null) {
                        val busType = importName("net.minecraftforge.eventbus.api.IEventBus")
                        append("\n        $busType ${busParam.nameAsString} = $fmlCtx.get().getModEventBus();")
                    }
                    if (containerParam != null) {
                        val cName = containerParam.nameAsString
                        val getEventBusCalls = ctor.body.findAll(MethodCallExpr::class.java)
                            .filter { it.nameAsString == "getEventBus" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == cName }
                        val registerConfigCalls = ctor.body.findAll(MethodCallExpr::class.java)
                            .filter { it.nameAsString == "registerConfig" && it.scope.orElse(null)?.toString() == cName }
                        val consumedScopes: MutableSet<Node> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
                        for (mc in getEventBusCalls) {
                            consumedScopes += mc.scope.get()
                            val (cs, ce) = bounds(mc)
                            addEdit(cs, ce, "$fmlCtx.get().getModEventBus()")
                        }
                        val hasOtherUse = ctor.body.findAll(NameExpr::class.java)
                            .any { it.nameAsString == cName && it !in consumedScopes && registerConfigCalls.none { rc -> rc.scope.get() === it } }
                        if (registerConfigCalls.isNotEmpty() || hasOtherUse) {
                            val modCtx = importName("net.minecraftforge.fml.ModLoadingContext")
                            for (mc in registerConfigCalls) {
                                val scopeNode = mc.scope.get()
                                val (ss, se) = bounds(scopeNode)
                                addEdit(ss, se, "$modCtx.get()")
                            }
                            if (hasOtherUse) {
                                val mcType = importName("net.minecraftforge.fml.ModContainer")
                                append("\n        $mcType $cName = $modCtx.get().getActiveContainer();")
                            }
                        }
                    }
                }
                if (injected.isNotEmpty()) {
                    addEdit(openIdx, openIdx, injected)
                }
            }
        }

        // 5. ResourceLocation factory methods -> constructors (dual-SDK verified)
        val hasRlImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.resources.ResourceLocation" }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scopeStr = call.scope.orElse(null)?.toString() ?: continue
            val isRl = scopeStr == "net.minecraft.resources.ResourceLocation" || (hasRlImport && scopeStr == "ResourceLocation")
            if (!isRl) continue
            val (cs, ce) = bounds(call)
            when (call.nameAsString) {
                "fromNamespaceAndPath" -> if (call.arguments.size == 2) {
                    val (a0s, a0e) = bounds(call.getArgument(0))
                    val (a1s, a1e) = bounds(call.getArgument(1))
                    addEdit(cs, ce, "new $scopeStr(${source.substring(a0s, a0e)}, ${source.substring(a1s, a1e)})")
                }
                "withDefaultNamespace" -> if (call.arguments.size == 1) {
                    val (a0s, a0e) = bounds(call.getArgument(0))
                    addEdit(cs, ce, "new $scopeStr(\"minecraft\", ${source.substring(a0s, a0e)})")
                }
                "parse" -> if (call.arguments.size == 1) {
                    val (a0s, a0e) = bounds(call.getArgument(0))
                    addEdit(cs, ce, "new $scopeStr(${source.substring(a0s, a0e)})")
                }
            }
        }

        // 6. AdvancementEarnEvent `adv.id()` -> `getId()`, `adv.value().display()` -> `Optional.ofNullable(adv.getDisplay())`
        val hasAdvEvent = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.event.entity.player.AdvancementEvent" } ||
            "AdvancementEvent.AdvancementEarnEvent" in source
        if (hasAdvEvent) {
            val advLocals = mutableSetOf<String>()
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                val init = v.initializer.orElse(null)
                if (init is MethodCallExpr && init.nameAsString == "getAdvancement" && init.arguments.isEmpty()) {
                    advLocals += v.nameAsString
                    if (v.type.isVarType) {
                        val (ts, te) = bounds(v.type)
                        addEdit(ts, te, "net.minecraft.advancements.Advancement")
                    }
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null)
                if (call.nameAsString == "id" && call.arguments.isEmpty() && scope != null) {
                    val st = scope.toString()
                    if (st in advLocals || st.endsWith(".getAdvancement()")) {
                        val (ns, ne) = bounds(call.name)
                        addEdit(ns, ne, "getId")
                    }
                }
                if (call.nameAsString == "display" && call.arguments.isEmpty() && scope is MethodCallExpr &&
                    scope.nameAsString == "value" && scope.arguments.isEmpty()
                ) {
                    val inner = scope.scope.orElse(null) ?: continue
                    val (is_, ie) = bounds(inner)
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "java.util.Optional.ofNullable(${source.substring(is_, ie)}.getDisplay())")
                }
            }
        }

        // 6b. IConfigScreenFactory -> ConfigScreenHandler.ConfigScreenFactory
        val hasConfigScreenFactory = unit.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.client.gui.IConfigScreenFactory"
        } || "IConfigScreenFactory" in source
        if (hasConfigScreenFactory) {
            var rewroteCfgFactory = false
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "registerExtensionPoint" && call.arguments.size == 2) {
                    val arg0 = call.getArgument(0)
                    val a0Str = arg0.toString()
                    if (a0Str == "IConfigScreenFactory.class" || a0Str == "net.neoforged.neoforge.client.gui.IConfigScreenFactory.class") {
                        val arg1 = call.getArgument(1)
                        val lam = arg1 as? LambdaExpr
                            ?: throw IllegalArgumentException("IConfigScreenFactory registration requires a 2-parameter lambda")
                        require(lam.parameters.size == 2) {
                            "IConfigScreenFactory lambda must have 2 parameters (ModContainer, Screen)"
                        }
                        val p0Name = lam.getParameter(0).nameAsString
                        val usesP0 = lam.body.findAll(NameExpr::class.java).any { it.nameAsString == p0Name }
                        require(!usesP0) {
                            "IConfigScreenFactory lambda references ModContainer parameter '$p0Name'; Forge 1.20.1 passes Minecraft instead"
                        }
                        val (a0s, a0e) = bounds(arg0)
                        addEdit(a0s, a0e, "net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory.class")
                        val (a1s, a1e) = bounds(arg1)
                        addEdit(a1s, a1e, "() -> new net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory(${source.substring(a1s, a1e)})")
                        rewroteCfgFactory = true
                    }
                }
            }
            if (rewroteCfgFactory) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.neoforged.neoforge.client.gui.IConfigScreenFactory") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        // 6c. AdvancementHolder -> net.minecraft.advancements.Advancement
        val hasAdvHolder = unit.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.advancements.AdvancementHolder"
        } || "net.minecraft.advancements.AdvancementHolder" in source
        if (hasAdvHolder) {
            for (oc in unit.findAll(ObjectCreationExpr::class.java)) {
                require(oc.type.nameAsString != "AdvancementHolder" && oc.type.nameWithScope != "net.minecraft.advancements.AdvancementHolder") {
                    "Constructing AdvancementHolder directly has no Forge 1.20.1 equivalent"
                }
            }
            val advHolderVars = mutableSetOf<String>()
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                if (v.typeAsString in setOf("AdvancementHolder", "net.minecraft.advancements.AdvancementHolder")) {
                    advHolderVars += v.nameAsString
                }
            }
            for (p in unit.findAll(Parameter::class.java)) {
                if (p.typeAsString in setOf("AdvancementHolder", "net.minecraft.advancements.AdvancementHolder")) {
                    advHolderVars += p.nameAsString
                }
            }
            val hasAdvImport = unit.imports.any {
                !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.advancements.Advancement"
            }
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.advancements.AdvancementHolder") {
                    if (hasAdvImport) {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    } else {
                        val (is_, ie) = bounds(imp.name)
                        addEdit(is_, ie, "net.minecraft.advancements.Advancement")
                    }
                }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameWithScope == "net.minecraft.advancements.AdvancementHolder") {
                    val (ts, te) = bounds(t)
                    addEdit(ts, te, "net.minecraft.advancements.Advancement")
                } else if (t.nameWithScope == "AdvancementHolder") {
                    val (ts, te) = bounds(t)
                    addEdit(ts, te, "Advancement")
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val sc = call.scope.orElse(null)
                if (call.nameAsString == "get" && call.arguments.size == 1 && sc is MethodCallExpr &&
                    sc.nameAsString == "getAdvancements" && sc.arguments.isEmpty()
                ) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "getAdvancement")
                } else if (call.nameAsString == "id" && call.arguments.isEmpty() && sc is NameExpr && sc.nameAsString in advHolderVars) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "getId")
                } else if (call.nameAsString == "value" && call.arguments.isEmpty() && sc is NameExpr && sc.nameAsString in advHolderVars) {
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, sc.nameAsString)
                }
            }
        }

        // 6d. RegisterGuiLayersEvent + VanillaGuiLayers + LayeredDraw.Layer + DeltaTracker
        val hasGuiLayers = "RegisterGuiLayersEvent" in source || "VanillaGuiLayers" in source || "LayeredDraw" in source
        if (hasGuiLayers) {
            val guiLayerParams = mutableSetOf<String>()
            for (p in unit.findAll(Parameter::class.java)) {
                if (p.typeAsString in setOf(
                        "RegisterGuiLayersEvent",
                        "net.neoforged.neoforge.client.event.RegisterGuiLayersEvent"
                    )
                ) {
                    guiLayerParams += p.nameAsString
                    val (ts, te) = bounds(p.type)
                    addEdit(ts, te, "net.minecraftforge.client.event.RegisterGuiOverlaysEvent")
                }
            }
            if (guiLayerParams.isNotEmpty()) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.neoforged.neoforge.client.event.RegisterGuiLayersEvent") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
            val hasVanillaLayersImport = unit.imports.any {
                !it.isStatic && !it.isAsterisk && impMatches(it, "net.neoforged.neoforge.client.gui.VanillaGuiLayers")
            }
            var rewroteVanillaLayer = false
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val sc = fa.scope.toString()
                if (sc == "net.neoforged.neoforge.client.gui.VanillaGuiLayers" || (hasVanillaLayersImport && sc == "VanillaGuiLayers")) {
                    val constName = fa.nameAsString
                    require(constName in VERIFIED_VANILLA_GUI_OVERLAYS) {
                        "Unverified VanillaGuiLayers.$constName has no proven Forge 1.20.1 VanillaGuiOverlay equivalent"
                    }
                    val (fs, fe) = bounds(fa)
                    addEdit(fs, fe, "net.minecraftforge.client.gui.overlay.VanillaGuiOverlay.$constName.id()")
                    rewroteVanillaLayer = true
                }
            }
            if (rewroteVanillaLayer) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.neoforged.neoforge.client.gui.VanillaGuiLayers") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val sc = call.scope.orElse(null)?.toString() ?: continue
                if (sc !in guiLayerParams) continue
                val idIdx = when (call.nameAsString) {
                    "registerAbove", "registerBelow" -> if (call.arguments.size == 3) 1 else -1
                    "registerAboveAll", "registerBelowAll" -> if (call.arguments.size == 2) 0 else -1
                    else -> -1
                }
                if (idIdx >= 0) {
                    val idArg = call.getArgument(idIdx)
                    if (idArg !is StringLiteralExpr) {
                        val (as_, ae) = bounds(idArg)
                        val existing = edits.firstOrNull { it.start == as_ && it.start + it.before.length == ae }
                        if (existing != null) {
                            edits.remove(existing)
                            addEdit(as_, ae, "(${existing.after}).getPath()")
                        } else {
                            addEdit(as_, ae, "(${source.substring(as_, ae)}).getPath()")
                        }
                    }
                }
            }
            var rewroteLayeredDraw = false
            var rewroteDeltaTracker = false
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val layerImpl = cls.implementedTypes.firstOrNull {
                    it.nameWithScope == "LayeredDraw.Layer" || it.nameWithScope == "net.minecraft.client.gui.LayeredDraw.Layer"
                } ?: continue
                val (ls, le) = bounds(layerImpl)
                addEdit(ls, le, "net.minecraftforge.client.gui.overlay.IGuiOverlay")
                rewroteLayeredDraw = true
                for (m in cls.methods) {
                    if (m.nameAsString == "render" && m.parameters.size == 2 &&
                        m.getParameter(0).typeAsString in setOf("GuiGraphics", "net.minecraft.client.gui.GuiGraphics") &&
                        m.getParameter(1).typeAsString in setOf("DeltaTracker", "net.minecraft.client.DeltaTracker")
                    ) {
                        val gParam = m.getParameter(0)
                        val dtParam = m.getParameter(1)
                        val dtName = dtParam.nameAsString
                        val body = m.body.orElse(null)
                        if (body != null) {
                            val dtRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == dtName }
                            for (ref in dtRefs) {
                                val parent = ref.parentNode.orElse(null) as? MethodCallExpr
                                require(
                                    parent != null && parent.scope.orElse(null) === ref &&
                                        parent.nameAsString == "getGameTimeDeltaPartialTick" && parent.arguments.size == 1
                                ) {
                                    "Unsupported DeltaTracker usage '$dtName' inside LayeredDraw.Layer.render"
                                }
                                val (cs, ce) = bounds(parent)
                                addEdit(cs, ce, "modporterPartialTick")
                            }
                        }
                        val (ps, _) = bounds(gParam)
                        val (_, pe) = bounds(dtParam)
                        addEdit(
                            ps, pe,
                            "net.minecraftforge.client.gui.overlay.ForgeGui modporterGui, ${gParam.typeAsString} ${gParam.nameAsString}, float modporterPartialTick, int modporterScreenWidth, int modporterScreenHeight"
                        )
                        rewroteDeltaTracker = true
                    }
                }
            }
            if (rewroteLayeredDraw) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.client.gui.LayeredDraw") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
            if (rewroteDeltaTracker) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.client.DeltaTracker") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        // 6e. SavedData.Factory<T> + DimensionDataStorage#computeIfAbsent/get + SavedData#save/load
        val hasSavedData = "SavedData" in source || "getDataStorage()" in source || savedDataFactories.keys.any { it in source }
        if (hasSavedData) {
            var droppedHolderLookup = false
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val extendsSaved = cls.extendedTypes.any {
                    it.nameAsString == "SavedData" || it.nameWithScope == "net.minecraft.world.level.saveddata.SavedData"
                }
                if (!extendsSaved) continue
                for (m in cls.methods) {
                    if ((m.nameAsString == "save" && !m.isStatic && m.parameters.size == 2 && m.getParameter(1).typeAsString.endsWith("Provider")) ||
                        (m.nameAsString == "load" && m.isStatic && m.parameters.size == 2 && m.getParameter(1).typeAsString.endsWith("Provider"))
                    ) {
                        val p1 = m.getParameter(1)
                        val p1Name = p1.nameAsString
                        val body = m.body.orElse(null)
                        if (body != null) {
                            val usesProv = body.findAll(NameExpr::class.java).any { it.nameAsString == p1Name }
                            require(!usesProv) {
                                "SavedData.${m.nameAsString} references HolderLookup.Provider '$p1Name'; no lossless Forge 1.20.1 equivalent"
                            }
                        }
                        val (_, p0e) = bounds(m.getParameter(0))
                        val (_, p1e) = bounds(p1)
                        addEdit(p0e, p1e, "")
                        droppedHolderLookup = true
                    } else if (m.isStatic && m.nameAsString == "factory" && m.parameters.isEmpty() &&
                        cls.nameAsString in removableFactoryOwners &&
                        m.typeAsString.let { it.startsWith("Factory<") || it.startsWith("SavedData.Factory<") || it.startsWith("net.minecraft.world.level.saveddata.SavedData.Factory<") }
                    ) {
                        var (ms, me) = bounds(m)
                        while (ms > 0 && (source[ms - 1] == ' ' || source[ms - 1] == '\t')) ms--
                        while (me < source.length && (source[me] == '\r' || source[me] == '\n')) me++
                        addEdit(ms, me, "")
                    }
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString !in setOf("computeIfAbsent", "get") || call.arguments.size != 2) continue
                val sc = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (sc.nameAsString != "getDataStorage" || sc.arguments.isNotEmpty()) continue
                val arg0 = call.getArgument(0)
                val arg1 = call.getArgument(1)
                val pair: Pair<String, String>? = when {
                    arg0 is ObjectCreationExpr &&
                        arg0.type.nameAsString.let { it == "Factory" || it == "SavedData.Factory" } &&
                        (arg0.arguments.size == 2 || (arg0.arguments.size == 3 && arg0.getArgument(2) is NullLiteralExpr)) -> {
                        arg0.getArgument(1).toString() to arg0.getArgument(0).toString()
                    }
                    arg0 is MethodCallExpr && arg0.nameAsString == "factory" && arg0.arguments.isEmpty() -> {
                        val fScope = arg0.scope.orElse(null)?.toString()
                        val info = when {
                            fScope != null -> savedDataFactories[fScope] ?: savedDataFactories[fScope.substringAfterLast('.')]
                            else -> arg0.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString?.let { savedDataFactories[it] }
                        }
                        if (info == null) null else {
                            fun qualify(expr: String): String {
                                if (fScope == null || !expr.contains("::")) return expr
                                val (_, meth) = expr.split("::", limit = 2)
                                return "$fScope::$meth"
                            }
                            qualify(info.loadExpr) to qualify(info.ctorExpr)
                        }
                    }
                    else -> null
                }
                if (pair != null) {
                    val (loader, ctor) = pair
                    val (a0s, a0e) = bounds(arg0)
                    val (a1s, a1e) = bounds(arg1)
                    if (call.nameAsString == "computeIfAbsent") {
                        addEdit(a0s, a1e, "$loader, $ctor, ${source.substring(a1s, a1e)}")
                    } else {
                        addEdit(a0s, a0e, loader)
                    }
                }
            }
            if (droppedHolderLookup) {
                val stillUsesHolderLookup = Regex("""(?<![A-Za-z0-9_$])HolderLookup(?![A-Za-z0-9_$])""")
                    .containsMatchIn(source.replace(Regex("""(?m)^import\s+net\.minecraft\.core\.HolderLookup;\r?\n?"""), "")
                        .replace(Regex("""HolderLookup\.Provider\s+[A-Za-z0-9_$]+"""), ""))
                if (!stillUsesHolderLookup) {
                    for (imp in unit.imports) {
                        if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.core.HolderLookup") {
                            var (is_, ie) = bounds(imp)
                            while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                            addEdit(is_, ie, "")
                        }
                    }
                }
            }
        }

        // 6f. Model#renderToBuffer & ModelPart#render (5-arg packed ARGB int -> 8-arg r,g,b,a floats)
        val rewrittenSuperRenderCalls = mutableSetOf<MethodCallExpr>()
        val modelSuperTypes = setOf("Model", "EntityModel", "AgeableListModel", "HierarchicalModel", "HumanoidModel", "ListModel")
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val isModel = cls.extendedTypes.any { ext ->
                ext.nameAsString in modelSuperTypes ||
                    ext.nameWithScope.substringAfterLast('.') in modelSuperTypes ||
                    resolveTypeFqn(ext.nameWithScope, unit)?.let { isSubtypeOf(it, "net.minecraft.client.model.Model") } == true
            }
            if (!isModel) continue
            for (m in cls.methods) {
                if (m.nameAsString == "renderToBuffer" && m.parameters.size == 5 && m.getParameter(4).typeAsString == "int") {
                    val p4 = m.getParameter(4)
                    val colorName = p4.nameAsString
                    val (ps, pe) = bounds(p4)
                    addEdit(ps, pe, "float modporterRed, float modporterGreen, float modporterBlue, float modporterAlpha")
                    val body = m.body.orElse(null) ?: continue
                    val directPassArgs = mutableSetOf<NameExpr>()
                    for (mc in body.findAll(MethodCallExpr::class.java)) {
                        if (mc.arguments.size == 5 &&
                            (mc.nameAsString == "render" || (mc.nameAsString == "renderToBuffer" && mc.scope.orElse(null)?.isSuperExpr == true))
                        ) {
                            val a4 = mc.getArgument(4)
                            if (a4 is NameExpr && a4.nameAsString == colorName) {
                                directPassArgs += a4
                                if (mc.nameAsString == "renderToBuffer") rewrittenSuperRenderCalls += mc
                                val (a4s, a4e) = bounds(a4)
                                addEdit(a4s, a4e, "modporterRed, modporterGreen, modporterBlue, modporterAlpha")
                            }
                        }
                    }
                    val otherUses = body.findAll(NameExpr::class.java).any { it.nameAsString == colorName && it !in directPassArgs }
                    if (otherUses) {
                        val bp = body.range.orElseThrow().begin
                        val openIdx = lineStarts[bp.line - 1] + bp.column
                        addEdit(
                            openIdx, openIdx,
                            "\n        int $colorName = net.minecraft.util.FastColor.ARGB32.color((int)(modporterAlpha * 255.0F), (int)(modporterRed * 255.0F), (int)(modporterGreen * 255.0F), (int)(modporterBlue * 255.0F));"
                        )
                    }
                }
            }
        }
        for (mc in unit.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString == "renderToBuffer" && mc.arguments.size == 5 && mc !in rewrittenSuperRenderCalls) {
                val a4 = mc.getArgument(4)
                val a4Str = a4.toString().trim()
                val repl = when {
                    a4Str.equals("0xFFFFFFFF", ignoreCase = true) || a4Str == "-1" -> "1.0F, 1.0F, 1.0F, 1.0F"
                    a4 is NameExpr || a4 is FieldAccessExpr || a4 is IntegerLiteralExpr ->
                        "net.minecraft.util.FastColor.ARGB32.red($a4Str) / 255.0F, net.minecraft.util.FastColor.ARGB32.green($a4Str) / 255.0F, net.minecraft.util.FastColor.ARGB32.blue($a4Str) / 255.0F, net.minecraft.util.FastColor.ARGB32.alpha($a4Str) / 255.0F"
                    else -> null
                }
                if (repl != null) {
                    val (a4s, a4e) = bounds(a4)
                    addEdit(a4s, a4e, repl)
                }
            }
        }

        // 6g. CommonListenerCookie.createInitial(profile, false) -> GameProfile
        if ("CommonListenerCookie" in source) {
            var rewroteCookie = false
            for (block in unit.findAll(BlockStmt::class.java)) {
                for (vd in block.findAll(VariableDeclarationExpr::class.java)) {
                    if (vd.variables.size != 1) continue
                    val v = vd.getVariable(0)
                    if (v.typeAsString !in setOf("CommonListenerCookie", "net.minecraft.server.network.CommonListenerCookie")) continue
                    val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (init.nameAsString != "createInitial" || init.arguments.size != 2 ||
                        init.scope.orElse(null)?.toString() !in setOf("CommonListenerCookie", "net.minecraft.server.network.CommonListenerCookie")
                    ) continue
                    val transferred = init.getArgument(1)
                    require(transferred is BooleanLiteralExpr && !transferred.value) {
                        "CommonListenerCookie.createInitial requires literal transferred=false for Forge 1.20.1 backport"
                    }
                    val vName = v.nameAsString
                    val refs = block.findAll(NameExpr::class.java).filter { it.nameAsString == vName }
                    val validSpProfile = mutableListOf<Pair<Int, Int>>()
                    val validPlaceArgs = mutableListOf<Pair<Int, Int>>()
                    for (ref in refs) {
                        val parent = ref.parentNode.orElse(null)
                        if (parent is MethodCallExpr && parent.scope.orElse(null) === ref && parent.nameAsString == "gameProfile" && parent.arguments.isEmpty()) {
                            val oc = parent.parentNode.orElse(null) as? ObjectCreationExpr
                            require(oc != null && oc.arguments.size == 4 && oc.type.nameAsString == "ServerPlayer" && oc.getArgument(2) === parent) {
                                "Unsupported CommonListenerCookie.gameProfile() usage"
                            }
                            val arg3 = oc.getArgument(3) as? MethodCallExpr
                            require(arg3 != null && arg3.nameAsString == "clientInformation" && arg3.scope.orElse(null)?.toString() == vName) {
                                "ServerPlayer constructor must pair $vName.gameProfile() with $vName.clientInformation()"
                            }
                            val (_, a2e) = bounds(parent)
                            val (_, a3e) = bounds(arg3)
                            validSpProfile += bounds(parent).first to a2e
                            validPlaceArgs += a2e to a3e
                        } else if (parent is MethodCallExpr && parent.scope.orElse(null) === ref && parent.nameAsString == "clientInformation" && parent.arguments.isEmpty()) {
                            val oc = parent.parentNode.orElse(null) as? ObjectCreationExpr
                            require(oc != null && oc.arguments.size == 4 && oc.type.nameAsString == "ServerPlayer" && oc.getArgument(3) === parent) {
                                "Unsupported CommonListenerCookie.clientInformation() usage"
                            }
                        } else if (parent is MethodCallExpr && parent.nameAsString == "placeNewPlayer" && parent.arguments.size == 3 && parent.getArgument(2) === ref) {
                            val (_, a1e) = bounds(parent.getArgument(1))
                            val (_, a2e) = bounds(ref)
                            validPlaceArgs += a1e to a2e
                        } else {
                            throw IllegalArgumentException("Unsupported CommonListenerCookie usage '$vName' in $parent")
                        }
                    }
                    val (ts, te) = bounds(v.type)
                    val (is_, ie) = bounds(init)
                    val (p0s, p0e) = bounds(init.getArgument(0))
                    addEdit(ts, te, "com.mojang.authlib.GameProfile")
                    addEdit(is_, ie, source.substring(p0s, p0e))
                    for ((s, e) in validSpProfile) addEdit(s, e, vName)
                    for ((s, e) in validPlaceArgs) addEdit(s, e, "")
                    rewroteCookie = true
                }
            }
            if (rewroteCookie) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.server.network.CommonListenerCookie") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        // 6h. Small dual-SDK-verified 1:1 rewrites (BlockBehaviour.Properties.ofFullCopy, AttributeModifier.Operation, ICancellableEvent, BlockSource)
        if ("ofFullCopy" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "ofFullCopy" && call.arguments.size == 1 &&
                    call.scope.orElse(null)?.toString() in setOf(
                        "Properties", "Block.Properties", "BlockBehaviour.Properties",
                        "net.minecraft.world.level.block.Block.Properties",
                        "net.minecraft.world.level.block.state.BlockBehaviour.Properties"
                    )
                ) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "copy")
                }
            }
        }
        if ("AttributeModifier.Operation." in source || "Operation.ADD_" in source) {
            val opMap = mapOf(
                "ADD_MULTIPLIED_BASE" to "MULTIPLY_BASE",
                "ADD_MULTIPLIED_TOTAL" to "MULTIPLY_TOTAL",
                "ADD_VALUE" to "ADDITION"
            )
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val sc = fa.scope.toString()
                if (sc == "Operation" || sc == "AttributeModifier.Operation" ||
                    sc == "net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation"
                ) {
                    val mapped = opMap[fa.nameAsString] ?: continue
                    val (ns, ne) = bounds(fa.name)
                    addEdit(ns, ne, mapped)
                }
            }
        }
        if ("ICancellableEvent" in source) {
            var rewroteCancelable = false
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val ic = cls.implementedTypes.firstOrNull {
                    it.nameWithScope == "ICancellableEvent" || it.nameWithScope == "net.neoforged.bus.api.ICancellableEvent"
                } ?: continue
                if (cls.implementedTypes.size == 1) {
                    val (is_, ie) = bounds(ic)
                    var delStart = is_
                    val beforeImpl = source.substring(0, is_)
                    val kwIdx = beforeImpl.lastIndexOf("implements")
                    if (kwIdx >= 0 && beforeImpl.substring(kwIdx + "implements".length).isBlank()) {
                        delStart = kwIdx
                        while (delStart > 0 && (source[delStart - 1] == ' ' || source[delStart - 1] == '\t')) delStart--
                    }
                    addEdit(delStart, ie, "")
                } else {
                    val idx = cls.implementedTypes.indexOf(ic)
                    val (is_, ie) = bounds(ic)
                    var delStart = is_
                    var delEnd = ie
                    if (idx > 0) {
                        val comma = source.lastIndexOf(',', is_)
                        if (comma >= 0) delStart = comma
                    } else {
                        val comma = source.indexOf(',', ie)
                        if (comma >= 0) delEnd = comma + 1
                    }
                    addEdit(delStart, delEnd, "")
                }
                val clsStart = bounds(cls).first
                val cancelableAnn = importName("net.minecraftforge.eventbus.api.Cancelable")
                addEdit(clsStart, clsStart, "@$cancelableAnn\n")
                rewroteCancelable = true
            }
            if (rewroteCancelable) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.neoforged.bus.api.ICancellableEvent") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }
        if ("BlockSource" in source) {
            val bsMethodMap = mapOf("level" to "getLevel", "state" to "getBlockState", "pos" to "getPos")
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val bsParams = method.parameters.filter {
                    it.typeAsString in setOf("BlockSource", "net.minecraft.core.dispenser.BlockSource", "net.minecraft.core.BlockSource")
                }.map { it.nameAsString }.toSet()
                if (bsParams.isEmpty()) continue
                for (mc in method.findAll(MethodCallExpr::class.java)) {
                    if (mc.arguments.isNotEmpty()) continue
                    val sc = mc.scope.orElse(null)?.toString() ?: continue
                    if (sc !in bsParams) continue
                    val mapped = bsMethodMap[mc.nameAsString] ?: continue
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, mapped)
                }
            }
        }

        // 6i. Round 2 verified 1:1 rules: NbtIo, ChunkGenerator/BaseEntityBlock MapCodec, BlockEntity/ChunkAccess/Container/MobEffect/Screen/Blocks/ChunkProgressListener/VehicleEntity/getAdvancements, Item#getUseDuration
        // Unconditional `*.getAdvancements().get(arg)` -> `.getAdvancement(arg)`
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "get" && call.arguments.size == 1) {
                val sc = call.scope.orElse(null) as? MethodCallExpr
                if (sc != null && sc.nameAsString == "getAdvancements" && sc.arguments.isEmpty()) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "getAdvancement")
                }
            }
        }
        // NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()) -> (path).toFile(), writeCompressed(tag, path) -> (path).toFile()
        if ("NbtIo." in source) {
            val pathLikeTypes = setOf("Path", "java.nio.file.Path")
            fun isProvenPath(expr: Expression): Boolean {
                if (expr is MethodCallExpr && expr.nameAsString == "resolve") return true
                if (expr is NameExpr) return declaredTypeInScope(expr, expr.nameAsString) in pathLikeTypes
                return false
            }
            var droppedNbtAccounter = false
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val sc = call.scope.orElse(null)?.toString() ?: continue
                if (sc != "NbtIo" && sc != "net.minecraft.nbt.NbtIo") continue
                if (call.nameAsString == "readCompressed" && call.arguments.size == 2) {
                    val arg0 = call.getArgument(0)
                    val arg1 = call.getArgument(1)
                    val arg1Str = arg1.toString()
                    require(arg1Str == "NbtAccounter.unlimitedHeap()" || arg1Str == "net.minecraft.nbt.NbtAccounter.unlimitedHeap()") {
                        "Bounded NbtAccounter '$arg1Str' in NbtIo.readCompressed has no lossless Forge 1.20.1 equivalent"
                    }
                    if (isProvenPath(arg0)) {
                        val (a0s, a0e) = bounds(arg0)
                        val (_, a1e) = bounds(arg1)
                        addEdit(a0s, a1e, "(${source.substring(a0s, a0e)}).toFile()")
                        droppedNbtAccounter = true
                    }
                } else if (call.nameAsString == "writeCompressed" && call.arguments.size == 2) {
                    val arg1 = call.getArgument(1)
                    if (isProvenPath(arg1)) {
                        val (a1s, a1e) = bounds(arg1)
                        addEdit(a1s, a1e, "(${source.substring(a1s, a1e)}).toFile()")
                    }
                }
            }
            if (droppedNbtAccounter) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.nbt.NbtAccounter") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }
        // ChunkGenerator / Registries.CHUNK_GENERATOR MapCodec -> Codec + 4-arg fillFromNoise -> 5-arg
        val hasChunkGen = "Registries.CHUNK_GENERATOR" in source || unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
            cls.extendedTypes.any { it.nameAsString == "ChunkGenerator" || it.nameWithScope == "net.minecraft.world.level.chunk.ChunkGenerator" }
        }
        if (hasChunkGen) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "com.mojang.serialization.MapCodec") {
                    val (is_, ie) = bounds(imp.name)
                    addEdit(is_, ie, "com.mojang.serialization.Codec")
                }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "MapCodec") {
                    val (ts, te) = bounds(t.name)
                    addEdit(ts, te, "Codec")
                }
            }
            for (mc in unit.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString == "mapCodec" &&
                    mc.scope.orElse(null)?.toString() in setOf("RecordCodecBuilder", "com.mojang.serialization.codecs.RecordCodecBuilder")
                ) {
                    val (ns, ne) = bounds(mc.name)
                    addEdit(ns, ne, "create")
                }
            }
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.extendedTypes.none { it.nameAsString == "ChunkGenerator" || it.nameWithScope == "net.minecraft.world.level.chunk.ChunkGenerator" }) continue
                for (m in cls.methods) {
                    if (m.nameAsString == "fillFromNoise" && m.parameters.size == 4) {
                        val (p0s, _) = bounds(m.getParameter(0))
                        addEdit(p0s, p0s, "java.util.concurrent.Executor modporterExecutor, ")
                    }
                }
            }
        }
        // BaseEntityBlock / Block 1.21-only MapCodec CODEC = simpleCodec(...) + codec() override removal
        if ("simpleCodec(" in source) {
            var removedBlockCodec = false
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val isBlock = cls.extendedTypes.any { ext ->
                    ext.nameAsString in setOf("BaseEntityBlock", "Block", "HorizontalDirectionalBlock", "DirectionalBlock", "RotatedPillarBlock", "SlabBlock", "StairBlock", "WallBlock", "FenceBlock", "DoorBlock", "TrapDoorBlock", "AbstractGlassBlock", "TransparentBlock", "HalfTransparentBlock") ||
                        ext.nameWithScope in setOf("net.minecraft.world.level.block.BaseEntityBlock", "net.minecraft.world.level.block.Block") ||
                        resolveTypeFqn(ext.nameWithScope, unit)?.let { isSubtypeOf(it, "net.minecraft.world.level.block.Block") } == true
                }
                if (!isBlock) continue
                val codecField = cls.fields.firstOrNull { f ->
                    f.isStatic && f.variables.size == 1 && f.getVariable(0).nameAsString == "CODEC" &&
                        f.elementType.asString().startsWith("MapCodec<") &&
                        f.getVariable(0).initializer.orElse(null).let { it is MethodCallExpr && it.nameAsString == "simpleCodec" }
                } ?: continue
                val codecMethod = cls.methods.firstOrNull { m ->
                    m.nameAsString == "codec" && m.parameters.isEmpty() && m.typeAsString.startsWith("MapCodec<")
                } ?: continue
                val codecRefs = cls.findAll(NameExpr::class.java).filter { it.nameAsString == "CODEC" }
                val onlyInCodec = codecRefs.all { ref ->
                    ref.findAncestor(MethodDeclaration::class.java).orElse(null) === codecMethod
                }
                if (!onlyInCodec) continue
                var (fs, fe) = bounds(codecField)
                while (fs > 0 && (source[fs - 1] == ' ' || source[fs - 1] == '\t')) fs--
                while (fe < source.length && (source[fe] == '\r' || source[fe] == '\n')) fe++
                addEdit(fs, fe, "")
                var (ms, me) = bounds(codecMethod)
                while (ms > 0 && (source[ms - 1] == ' ' || source[ms - 1] == '\t')) ms--
                while (me < source.length && (source[me] == '\r' || source[me] == '\n')) me++
                addEdit(ms, me, "")
                removedBlockCodec = true
            }
            if (removedBlockCodec) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "com.mojang.serialization.MapCodec") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }
        // ChunkAccess, BlockEntity, SimpleContainer, MobEffectInstance, Blocks.SHORT_GRASS, getPersistedStatus, LoggerChunkProgressListener, VehicleEntity
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val sc = call.scope.orElse(null)
            val scStr = sc?.toString() ?: ""
            when (call.nameAsString) {
                "getBlockEntityNbtForSaving" -> if (call.arguments.size == 2) {
                    val (_, a0e) = bounds(call.getArgument(0))
                    val (_, a1e) = bounds(call.getArgument(1))
                    addEdit(a0e, a1e, "")
                }
                "loadStatic" -> if (call.arguments.size == 4 && scStr in setOf("BlockEntity", "net.minecraft.world.level.block.entity.BlockEntity")) {
                    val (_, a2e) = bounds(call.getArgument(2))
                    val (_, a3e) = bounds(call.getArgument(3))
                    addEdit(a2e, a3e, "")
                }
                "loadWithComponents" -> if (call.arguments.size == 2) {
                    val recvType = if (sc is NameExpr) declaredTypeInScope(call, sc.nameAsString) else null
                    if (recvType == null || recvType.endsWith("BlockEntity") || recvType.endsWith("BE")) {
                        val (ns, ne) = bounds(call.name)
                        val (_, a0e) = bounds(call.getArgument(0))
                        val (_, a1e) = bounds(call.getArgument(1))
                        addEdit(ns, ne, "load")
                        addEdit(a0e, a1e, "")
                    }
                }
                "saveWithoutMetadata" -> if (call.arguments.size == 1) {
                    val recvType = if (sc is NameExpr) declaredTypeInScope(call, sc.nameAsString) else null
                    if (recvType == null || recvType.endsWith("BlockEntity") || recvType.endsWith("BE")) {
                        val (a0s, a0e) = bounds(call.getArgument(0))
                        addEdit(a0s, a0e, "")
                    }
                }
                "createTag" -> if (call.arguments.size == 1 && (scStr.endsWith(".getEnderChestInventory()") || scStr.endsWith(".getInventory()"))) {
                    val (a0s, a0e) = bounds(call.getArgument(0))
                    addEdit(a0s, a0e, "")
                }
                "fromTag" -> if (call.arguments.size == 2 && (scStr.endsWith(".getEnderChestInventory()") || scStr.endsWith(".getInventory()"))) {
                    val (_, a0e) = bounds(call.getArgument(0))
                    val (_, a1e) = bounds(call.getArgument(1))
                    addEdit(a0e, a1e, "")
                }
                "save" -> if (call.arguments.isEmpty() && sc is NameExpr) {
                    val recvType = declaredTypeInScope(call, sc.nameAsString)
                    if (recvType in setOf("MobEffectInstance", "net.minecraft.world.effect.MobEffectInstance")) {
                        val (cs, ce) = bounds(call)
                        addEdit(cs, ce, "${sc.nameAsString}.save(new net.minecraft.nbt.CompoundTag())")
                    }
                }
                "getPersistedStatus" -> if (call.arguments.isEmpty()) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "getStatus")
                }
                "createCompleted" -> if (call.arguments.isEmpty() && scStr in setOf("LoggerChunkProgressListener", "net.minecraft.server.level.progress.LoggerChunkProgressListener")) {
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "new net.minecraft.server.level.progress.LoggerChunkProgressListener(0)")
                }
            }
        }
        if ("SHORT_GRASS" in source) {
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString == "SHORT_GRASS" && fa.scope.toString() in setOf("Blocks", "net.minecraft.world.level.block.Blocks")) {
                    val (ns, ne) = bounds(fa.name)
                    addEdit(ns, ne, "GRASS")
                }
            }
        }
        // Screen#renderBackground(GuiGraphics, int, int, float) -> (GuiGraphics)
        if ("renderBackground" in source) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val isScreen = cls.extendedTypes.any {
                    it.nameAsString.endsWith("Screen")
                }
                if (!isScreen) continue
                for (m in cls.methods) {
                    if (m.nameAsString == "renderBackground" && m.parameters.size == 4 &&
                        m.getParameter(0).typeAsString in setOf("GuiGraphics", "net.minecraft.client.gui.GuiGraphics")
                    ) {
                        val body = m.body.orElse(null)
                        if (body != null) {
                            for (pi in 1..3) {
                                val pn = m.getParameter(pi).nameAsString
                                val used = body.findAll(NameExpr::class.java).any { it.nameAsString == pn }
                                require(!used) {
                                    "Screen#renderBackground references parameter '$pn' which does not exist in Forge 1.20.1"
                                }
                            }
                        }
                        val (_, p0e) = bounds(m.getParameter(0))
                        val (_, p3e) = bounds(m.getParameter(3))
                        addEdit(p0e, p3e, "")
                    }
                }
                for (mc in cls.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString == "renderBackground" && mc.arguments.size == 4 &&
                        (mc.scope.isEmpty || mc.scope.get().isThisExpr || mc.scope.get().isSuperExpr)
                    ) {
                        val (_, a0e) = bounds(mc.getArgument(0))
                        val (_, a3e) = bounds(mc.getArgument(3))
                        addEdit(a0e, a3e, "")
                    }
                }
            }
        }
        // `expr instanceof VehicleEntity` -> `(expr instanceof Boat || expr instanceof AbstractMinecart)`
        if ("VehicleEntity" in source) {
            for (ioe in unit.findAll(InstanceOfExpr::class.java)) {
                val tStr = ioe.type.asString()
                if (tStr == "VehicleEntity" || tStr == "net.minecraft.world.entity.vehicle.VehicleEntity") {
                    val (is_, ie) = bounds(ioe)
                    val exprText = ioe.expression.toString()
                    addEdit(is_, ie, "(($exprText) instanceof net.minecraft.world.entity.vehicle.Boat || ($exprText) instanceof net.minecraft.world.entity.vehicle.AbstractMinecart)")
                }
            }
        }
        // Item#getUseDuration(ItemStack, LivingEntity) -> drop unused entity param, or refuse loudly if used
        if ("getUseDuration" in source) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.nameAsString == "getUseDuration" && m.parameters.size == 2 &&
                    m.getParameter(0).typeAsString in setOf("ItemStack", "net.minecraft.world.item.ItemStack") &&
                    m.getParameter(1).typeAsString in setOf("LivingEntity", "net.minecraft.world.entity.LivingEntity")
                ) {
                    val p1 = m.getParameter(1)
                    val p1Name = p1.nameAsString
                    val body = m.body.orElse(null)
                    val usesEntity = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == p1Name } == true
                    require(!usesEntity) {
                        "Item#getUseDuration(ItemStack, LivingEntity) uses entity parameter '$p1Name' which does not exist in Forge 1.20.1 Item#getUseDuration(ItemStack)"
                    }
                    val (_, p0e) = bounds(m.getParameter(0))
                    val (_, p1e) = bounds(p1)
                    addEdit(p0e, p1e, "")
                }
            }
        }

        // 7. Proven DataComponents: CUSTOM_DATA, BLOCK_ENTITY_DATA, CUSTOM_NAME, DAMAGE (unproven ones already rejected in step 1!)
        val hasDataComponents = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.core.component.DataComponents" } ||
            "DataComponents." in source
        if (hasDataComponents) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val mName = call.nameAsString
                val scope = call.scope.orElse(null) ?: continue
                val scopeStr = scope.toString()
                if (mName == "set" && call.arguments.size == 2 && call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_NAME")) {
                    val (ns, ne) = bounds(call.name)
                    val (_, a0e) = bounds(call.getArgument(0))
                    val (a1s, _) = bounds(call.getArgument(1))
                    addEdit(ns, ne, "setHoverName")
                    addEdit(a0e - call.getArgument(0).toString().length, a1s, "")
                } else if (mName == "remove" && call.arguments.size == 1 && call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_NAME")) {
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "resetHoverName()")
                } else if (mName == "get" && call.arguments.size == 1 && call.getArgument(0).toString().endsWith("DataComponents.DAMAGE")) {
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "getDamageValue()")
                } else if (mName == "set" && call.arguments.size == 2 && call.getArgument(0).toString().endsWith("DataComponents.DAMAGE")) {
                    val (ns, ne) = bounds(call.name)
                    val (a0s, _) = bounds(call.getArgument(0))
                    val (a1s, _) = bounds(call.getArgument(1))
                    addEdit(ns, ne, "setDamageValue")
                    addEdit(a0s, a1s, "")
                } else if (mName == "copyTag" && call.arguments.isEmpty() && scope is MethodCallExpr &&
                    scope.nameAsString == "getOrDefault" && scope.arguments.size == 2 &&
                    scope.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA") &&
                    scope.getArgument(1).toString().endsWith("CustomData.EMPTY")
                ) {
                    val stackScope = scope.scope.orElse(null) ?: continue
                    val (ss, se) = bounds(stackScope)
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "${source.substring(ss, se)}.getOrCreateTag().copy()")
                } else if (mName == "copyTag" && call.arguments.isEmpty() && scope is MethodCallExpr &&
                    scope.nameAsString == "get" && scope.arguments.size == 1 &&
                    scope.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA")
                ) {
                    val stackScope = scope.scope.orElse(null) ?: continue
                    val (ss, se) = bounds(stackScope)
                    val st = source.substring(ss, se)
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "($st.hasTag() ? $st.getTag().copy() : null)")
                } else if (mName == "set" && call.arguments.size == 2 &&
                    call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA") &&
                    call.getArgument(1) is MethodCallExpr &&
                    call.getArgument(1).asMethodCallExpr().nameAsString == "of" &&
                    call.getArgument(1).asMethodCallExpr().arguments.size == 1
                ) {
                    val tagExpr = call.getArgument(1).asMethodCallExpr().getArgument(0)
                    val (ts, te) = bounds(tagExpr)
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "setTag(${source.substring(ts, te)})")
                } else if (mName == "remove" && call.arguments.size == 1 &&
                    call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA")
                ) {
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "setTag(null)")
                } else if (mName == "has" && call.arguments.size == 1 &&
                    call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA")
                ) {
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "hasTag()")
                } else if (mName == "set" && call.arguments.size == 3 &&
                    (scopeStr == "CustomData" || scopeStr == "net.minecraft.world.item.component.CustomData") &&
                    call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA")
                ) {
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "${call.getArgument(1)}.setTag(${call.getArgument(2)})")
                } else if (mName == "update" && call.arguments.size == 3 &&
                    (scopeStr == "CustomData" || scopeStr == "net.minecraft.world.item.component.CustomData") &&
                    call.getArgument(0).toString().endsWith("DataComponents.CUSTOM_DATA") &&
                    call.getArgument(2).isLambdaExpr
                ) {
                    val lam = call.getArgument(2).asLambdaExpr()
                    if (lam.parameters.size == 1) {
                        val pn = lam.getParameter(0).nameAsString
                        val stackExpr = call.getArgument(1).toString()
                        val lamBody = lam.body.toString().trim().removeSurrounding("{", "}").trim()
                        val (cs, ce) = bounds(call)
                        addEdit(cs, ce, "{ net.minecraft.nbt.CompoundTag $pn = $stackExpr.getOrCreateTag(); $lamBody }")
                    }
                } else if (mName == "copyTag" && call.arguments.isEmpty() && scope is MethodCallExpr &&
                    scope.nameAsString == "getOrDefault" && scope.arguments.size == 2 &&
                    scope.getArgument(0).toString().endsWith("DataComponents.BLOCK_ENTITY_DATA") &&
                    scope.getArgument(1).toString().endsWith("CustomData.EMPTY")
                ) {
                    val stackScope = scope.scope.orElse(null) ?: continue
                    val (ss, se) = bounds(stackScope)
                    val st = source.substring(ss, se)
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "($st.getTagElement(net.minecraft.world.item.BlockItem.BLOCK_ENTITY_TAG) != null ? $st.getTagElement(net.minecraft.world.item.BlockItem.BLOCK_ENTITY_TAG).copy() : new net.minecraft.nbt.CompoundTag())")
                } else if (mName == "set" && call.arguments.size == 2 &&
                    call.getArgument(0).toString().endsWith("DataComponents.BLOCK_ENTITY_DATA") &&
                    call.getArgument(1) is MethodCallExpr &&
                    call.getArgument(1).asMethodCallExpr().nameAsString == "of" &&
                    call.getArgument(1).asMethodCallExpr().arguments.size == 1
                ) {
                    val tagExpr = call.getArgument(1).asMethodCallExpr().getArgument(0)
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "addTagElement(net.minecraft.world.item.BlockItem.BLOCK_ENTITY_TAG, $tagExpr)")
                } else if (mName == "remove" && call.arguments.size == 1 &&
                    call.getArgument(0).toString().endsWith("DataComponents.BLOCK_ENTITY_DATA")
                ) {
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "removeTagKey(net.minecraft.world.item.BlockItem.BLOCK_ENTITY_TAG)")
                } else if (mName == "has" && call.arguments.size == 1 &&
                    call.getArgument(0).toString().endsWith("DataComponents.BLOCK_ENTITY_DATA")
                ) {
                    val (ss, se) = bounds(scope)
                    val st = source.substring(ss, se)
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "($st.getTagElement(net.minecraft.world.item.BlockItem.BLOCK_ENTITY_TAG) != null)")
                } else if (mName == "set" && call.arguments.size == 3 &&
                    (scopeStr == "CustomData" || scopeStr == "net.minecraft.world.item.component.CustomData") &&
                    call.getArgument(0).toString().endsWith("DataComponents.BLOCK_ENTITY_DATA")
                ) {
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "${call.getArgument(1)}.addTagElement(net.minecraft.world.item.BlockItem.BLOCK_ENTITY_TAG, ${call.getArgument(2)})")
                }
            }
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                        "net.minecraft.core.component.DataComponents",
                        "net.minecraft.world.item.component.CustomData"
                    )
                ) {
                    var (is_, ie) = bounds(imp)
                    if (ie < source.length && source[ie] == '\r') ie++
                    if (ie < source.length && source[ie] == '\n') ie++
                    addEdit(is_, ie, "")
                }
            }
        }

        // 7b. Dual-SDK-verified ContainerHelper, hurtAndBreak, appendHoverText, BlockEntity NBT overrides
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val sc = call.scope.orElse(null)?.toString() ?: ""
            // ContainerHelper.loadAllItems(tag, list, registries) -> (tag, list)
            if ((sc == "ContainerHelper" || sc == "net.minecraft.world.ContainerHelper") &&
                (call.nameAsString == "loadAllItems" || call.nameAsString == "saveAllItems") &&
                call.arguments.size == 3
            ) {
                val (_, a1e) = bounds(call.getArgument(1))
                val (_, a2e) = bounds(call.getArgument(2))
                addEdit(a1e, a2e, "")
            } else if ((sc == "ContainerHelper" || sc == "net.minecraft.world.ContainerHelper") &&
                call.nameAsString == "saveAllItems" && call.arguments.size == 4
            ) {
                val (_, a2e) = bounds(call.getArgument(2))
                val (_, a3e) = bounds(call.getArgument(3))
                addEdit(a2e, a3e, "")
            }
            // ItemStack#hurtAndBreak(amt, livingEntity, EquipmentSlot) -> (amt, livingEntity, e -> e.broadcastBreakEvent(slot))
            if (call.nameAsString == "hurtAndBreak" && call.arguments.size == 3) {
                val arg2 = call.getArgument(2)
                val arg2Str = arg2.toString()
                if (arg2 is MethodCallExpr && arg2.nameAsString == "getSlotForHand" && arg2.arguments.size == 1 &&
                    arg2.scope.orElse(null)?.toString() in setOf("LivingEntity", "net.minecraft.world.entity.LivingEntity")
                ) {
                    val (a2s, a2e) = bounds(arg2)
                    addEdit(a2s, a2e, "modporterBreakEntity -> modporterBreakEntity.broadcastBreakEvent(${arg2.getArgument(0)})")
                } else if (!arg2.isLambdaExpr && !arg2.isMethodReferenceExpr &&
                    ("EquipmentSlot." in arg2Str || "getSlotForHand" in arg2Str)
                ) {
                    val (a2s, a2e) = bounds(arg2)
                    addEdit(a2s, a2e, "modporterBreakEntity -> modporterBreakEntity.broadcastBreakEvent($arg2Str)")
                }
            }
        }
        // Item#appendHoverText(ItemStack, Item.TooltipContext, List<Component>, TooltipFlag)
        //   -> (ItemStack, @Nullable Level, List<Component>, TooltipFlag)
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString == "appendHoverText" && method.parameters.size == 4) {
                val p1 = method.getParameter(1)
                val p1Type = p1.typeAsString
                if (p1Type == "Item.TooltipContext" || p1Type == "TooltipContext" ||
                    p1Type == "net.minecraft.world.item.Item.TooltipContext"
                ) {
                    val ctxName = p1.nameAsString
                    val (ts, te) = bounds(p1.type)
                    addEdit(ts, te, "@javax.annotation.Nullable net.minecraft.world.level.Level")
                    for (mc in method.findAll(MethodCallExpr::class.java)) {
                        if (mc.scope.orElse(null)?.toString() == ctxName && mc.arguments.isEmpty()) {
                            if (mc.nameAsString == "level") {
                                val (cs, ce) = bounds(mc)
                                addEdit(cs, ce, ctxName)
                            } else if (mc.nameAsString == "registries") {
                                val (cs, ce) = bounds(mc)
                                addEdit(cs, ce, "($ctxName != null ? $ctxName.registryAccess() : null)")
                            } else {
                                throw IllegalArgumentException("Unsupported Item.TooltipContext method '${mc.nameAsString}' in appendHoverText")
                            }
                        }
                    }
                }
            }
            // BlockEntity#loadAdditional(tag, provider) -> public void load(tag) and saveAdditional(tag, provider) -> saveAdditional(tag)
            if ((method.nameAsString == "loadAdditional" || method.nameAsString == "saveAdditional") &&
                method.parameters.size == 2 && method.getParameter(1).typeAsString.endsWith("Provider")
            ) {
                val provName = method.getParameter(1).nameAsString
                val (_, p0e) = bounds(method.getParameter(0))
                val (_, p1e) = bounds(method.getParameter(1))
                addEdit(p0e, p1e, "")
                if (method.nameAsString == "loadAdditional") {
                    if (method.isProtected) {
                        val protMod = method.modifiers.firstOrNull { it.keyword.asString() == "protected" }
                        if (protMod != null) {
                            val (pms, pme) = bounds(protMod)
                            addEdit(pms, pme, "public")
                        }
                    }
                    val (ns, ne) = bounds(method.name)
                    addEdit(ns, ne, "load")
                }
                for (mc in method.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString == "loadAdditional" && mc.arguments.size == 2 && mc.getArgument(1).toString() == provName) {
                        val (ms, me) = bounds(mc.name)
                        val (_, ma0e) = bounds(mc.getArgument(0))
                        val (_, ma1e) = bounds(mc.getArgument(1))
                        addEdit(ms, me, "load")
                        addEdit(ma0e, ma1e, "")
                    } else if (mc.nameAsString == "saveAdditional" && mc.arguments.size == 2 && mc.getArgument(1).toString() == provName) {
                        val (_, ma0e) = bounds(mc.getArgument(0))
                        val (_, ma1e) = bounds(mc.getArgument(1))
                        addEdit(ma0e, ma1e, "")
                    }
                }
            }
        }

        // 8. DeferredRegister.Items / DeferredRegister.Blocks / DeferredItem / DeferredBlock
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            when (t.nameWithScope) {
                "DeferredRegister.Items", "net.neoforged.neoforge.registries.DeferredRegister.Items" -> {
                    val (s, e) = bounds(t)
                    addEdit(s, e, "net.minecraftforge.registries.DeferredRegister<net.minecraft.world.item.Item>")
                }
                "DeferredRegister.Blocks", "net.neoforged.neoforge.registries.DeferredRegister.Blocks" -> {
                    val (s, e) = bounds(t)
                    addEdit(s, e, "net.minecraftforge.registries.DeferredRegister<net.minecraft.world.level.block.Block>")
                }
                "DeferredItem", "net.neoforged.neoforge.registries.DeferredItem" -> {
                    val (s, e) = bounds(t.name)
                    addEdit(s, e, "RegistryObject")
                }
                "DeferredBlock", "net.neoforged.neoforge.registries.DeferredBlock" -> {
                    val (s, e) = bounds(t.name)
                    addEdit(s, e, "RegistryObject")
                }
            }
        }
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                    "net.neoforged.neoforge.registries.DeferredItem",
                    "net.neoforged.neoforge.registries.DeferredBlock"
                )
            ) {
                val (s, e) = bounds(imp.name)
                addEdit(s, e, "net.minecraftforge.registries.RegistryObject")
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scopeStr = call.scope.orElse(null)?.toString() ?: continue
            if (scopeStr == "DeferredRegister" || scopeStr == "net.neoforged.neoforge.registries.DeferredRegister") {
                if (call.nameAsString == "createItems" && call.arguments.size == 1) {
                    val (a0s, a0e) = bounds(call.getArgument(0))
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "create(net.minecraftforge.registries.ForgeRegistries.ITEMS, ${source.substring(a0s, a0e)})")
                } else if (call.nameAsString == "createBlocks" && call.arguments.size == 1) {
                    val (a0s, a0e) = bounds(call.getArgument(0))
                    val (ns, _) = bounds(call.name)
                    val (_, ce) = bounds(call)
                    addEdit(ns, ce, "create(net.minecraftforge.registries.ForgeRegistries.BLOCKS, ${source.substring(a0s, a0e)})")
                }
            } else if (call.nameAsString == "registerItem" && (call.arguments.size == 2 || call.arguments.size == 3)) {
                val nameArg = call.getArgument(0)
                val factoryArg = call.getArgument(1)
                val propsExpr = if (call.arguments.size == 3) call.getArgument(2).toString() else "new net.minecraft.world.item.Item.Properties()"
                val (ns, _) = bounds(call.name)
                val (_, ce) = bounds(call)
                val supplier = if (factoryArg is MethodReferenceExpr && factoryArg.identifier == "new") {
                    "() -> new ${factoryArg.scope}($propsExpr)"
                } else {
                    "() -> ($factoryArg).apply($propsExpr)"
                }
                addEdit(ns, ce, "register($nameArg, $supplier)")
            } else if (call.nameAsString == "registerSimpleItem" && (call.arguments.size == 1 || call.arguments.size == 2)) {
                val nameArg = call.getArgument(0)
                val propsExpr = if (call.arguments.size == 2) call.getArgument(1).toString() else "new net.minecraft.world.item.Item.Properties()"
                val (ns, _) = bounds(call.name)
                val (_, ce) = bounds(call)
                addEdit(ns, ce, "register($nameArg, () -> new net.minecraft.world.item.Item($propsExpr))")
            } else if (call.nameAsString == "registerSimpleBlock" && (call.arguments.size == 1 || call.arguments.size == 2)) {
                val nameArg = call.getArgument(0)
                val propsExpr = if (call.arguments.size == 2) call.getArgument(1).toString() else "net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()"
                val (ns, _) = bounds(call.name)
                val (_, ce) = bounds(call)
                addEdit(ns, ce, "register($nameArg, () -> new net.minecraft.world.level.block.Block($propsExpr))")
            }
        }

        // 9. BufferBuilder.buildOrThrow() -> BufferBuilder.end()
        //    ItemStack.isSameItemSameComponents -> ItemStack.isSameItemSameTags
        //    MouseScrollingEvent#getScrollDeltaY() -> getScrollDelta()
        //    ItemStack#is(DeferredItem/DeferredBlock/DeferredHolder) -> .get()
        //    BuiltInRegistries.*.getHolder(ResourceLocation) -> ResourceKey.create(reg.key(), rl)
        //    Capabilities.* -> ForgeCapabilities.* and unchained getCapability(...) -> .orElse(null)
        //    RenderHighlightEvent#getDeltaTracker().getGameTimeDeltaPartialTick(...) -> getPartialTick()
        //    Player/Entity#registryAccess() -> .level().registryAccess()
        //    ItemStack.parseOptional(reg, tag) -> ItemStack.of(tag), stack.save(reg, tag) -> stack.save(tag)
        val hasRenderHighlight = "RenderHighlightEvent" in source
        val entityLikeTypes = setOf(
            "Player", "ServerPlayer", "LocalPlayer", "LivingEntity", "Entity",
            "net.minecraft.world.entity.player.Player",
            "net.minecraft.server.level.ServerPlayer",
            "net.minecraft.client.player.LocalPlayer",
            "net.minecraft.world.entity.LivingEntity",
            "net.minecraft.world.entity.Entity"
        )
        val stackLikeTypes = setOf("ItemStack", "net.minecraft.world.item.ItemStack")
        val hasItemStackImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.item.ItemStack" }
        val hasCapabilitiesRef = "Capabilities." in source || "net.neoforged.neoforge.capabilities.Capabilities" in source

        if (hasCapabilitiesRef) {
            val capFieldMap = mapOf(
                "Capabilities.ItemHandler.ITEM" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "Capabilities.ItemHandler.BLOCK" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "Capabilities.ItemHandler.ENTITY" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "Capabilities.ItemHandler.ENTITY_AUTOMATION" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "Capabilities.FluidHandler.ITEM" to "net.minecraftforge.common.capabilities.ForgeCapabilities.FLUID_HANDLER_ITEM",
                "Capabilities.FluidHandler.BLOCK" to "net.minecraftforge.common.capabilities.ForgeCapabilities.FLUID_HANDLER",
                "Capabilities.FluidHandler.ENTITY" to "net.minecraftforge.common.capabilities.ForgeCapabilities.FLUID_HANDLER",
                "Capabilities.EnergyStorage.ITEM" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY",
                "Capabilities.EnergyStorage.BLOCK" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY",
                "Capabilities.EnergyStorage.ENTITY" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY",
                "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.ITEM" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.ENTITY" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.ENTITY_AUTOMATION" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER",
                "net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.ITEM" to "net.minecraftforge.common.capabilities.ForgeCapabilities.FLUID_HANDLER_ITEM",
                "net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK" to "net.minecraftforge.common.capabilities.ForgeCapabilities.FLUID_HANDLER",
                "net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.ENTITY" to "net.minecraftforge.common.capabilities.ForgeCapabilities.FLUID_HANDLER",
                "net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.ITEM" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY",
                "net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.BLOCK" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY",
                "net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.ENTITY" to "net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY"
            )
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val mapped = capFieldMap[fa.toString()] ?: continue
                val (fs, fe) = bounds(fa)
                addEdit(fs, fe, mapped)
            }
        }
        // Unwrap Forge 1.20.1 LazyOptional returned by ItemStack#getCapability(cap) when not already chained.
        val optionalChainMethods = setOf("orElse", "orElseThrow", "orElseGet", "isPresent", "ifPresent", "resolve", "cast", "lazyMap")
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getCapability" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get()
                val isItemStackCap = hasCapabilitiesRef ||
                    (sc is NameExpr && declaredTypeInScope(call, sc.nameAsString) in stackLikeTypes)
                if (!isItemStackCap) continue
                val parentMc = call.parentNode.orElse(null) as? MethodCallExpr
                val alreadyUnwrapped = parentMc != null &&
                    parentMc.scope.orElse(null) === call &&
                    parentMc.nameAsString in optionalChainMethods
                if (!alreadyUnwrapped) {
                    val (_, ce) = bounds(call)
                    addEdit(ce, ce, ".orElse(null)")
                }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (hasRenderHighlight && call.nameAsString == "getGameTimeDeltaPartialTick" && call.arguments.size == 1) {
                val sc = call.scope.orElse(null) as? MethodCallExpr
                if (sc != null && sc.nameAsString == "getDeltaTracker" && sc.arguments.isEmpty() && sc.scope.isPresent) {
                    val evExpr = sc.scope.get()
                    val (es, ee) = bounds(evExpr)
                    val (cs, ce) = bounds(call)
                    addEdit(cs, ce, "${source.substring(es, ee)}.getPartialTick()")
                }
            }
            if (call.nameAsString == "registryAccess" && call.arguments.isEmpty() && call.scope.isPresent) {
                val sc = call.scope.get()
                if (sc is NameExpr) {
                    val decl = declaredTypeInScope(call, sc.nameAsString)
                    if (decl != null && decl in entityLikeTypes) {
                        val (_, se) = bounds(sc)
                        addEdit(se, se, ".level()")
                    }
                }
            }
            if (call.nameAsString == "parseOptional" && call.arguments.size == 2 &&
                call.scope.orElse(null)?.toString()?.let { it == "net.minecraft.world.item.ItemStack" || (hasItemStackImport && it == "ItemStack") } == true
            ) {
                val (ns, ne) = bounds(call.name)
                val (a0s, _) = bounds(call.getArgument(0))
                val (a1s, _) = bounds(call.getArgument(1))
                addEdit(ns, ne, "of")
                addEdit(a0s, a1s, "")
            }
            if (call.nameAsString == "save" && call.arguments.size == 2 && call.scope.isPresent) {
                val sc = call.scope.get()
                val scName = sc.toString()
                val scType = if (sc is NameExpr) declaredTypeInScope(call, sc.nameAsString) else null
                val isStack = (scType != null && scType in stackLikeTypes) ||
                    scName.endsWith("Stack") || scName == "stack" || scName == "itemStack"
                val arg0 = call.getArgument(0)
                val arg0Type = if (arg0 is NameExpr) declaredTypeInScope(call, arg0.nameAsString) else null
                val isReg = (arg0Type != null && arg0Type.endsWith("Provider")) ||
                    arg0.toString() in setOf("registries", "provider", "lookup", "registryAccess")
                if (isStack && isReg) {
                    val (a0s, _) = bounds(arg0)
                    val (a1s, _) = bounds(call.getArgument(1))
                    addEdit(a0s, a1s, "")
                }
            }
            if (call.nameAsString == "isSameItemSameComponents" && call.arguments.size == 2 &&
                call.scope.orElse(null)?.toString() in setOf("ItemStack", "net.minecraft.world.item.ItemStack")
            ) {
                val (ns, ne) = bounds(call.name)
                addEdit(ns, ne, "isSameItemSameTags")
            }
            if (call.nameAsString == "getScrollDeltaY" && call.arguments.isEmpty() && "MouseScrollingEvent" in source) {
                val (ns, ne) = bounds(call.name)
                addEdit(ns, ne, "getScrollDelta")
            }
            if (call.nameAsString == "buildOrThrow" && call.arguments.isEmpty() && call.scope.isPresent) {
                val st = call.scope.get().toString()
                if (st.contains("buffer") || st.contains("Buffer") || "BufferBuilder" in source) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "end")
                }
            }
            if (call.nameAsString == "is" && call.arguments.size == 1 && deferredHolderFields.isNotEmpty()) {
                val arg0 = call.getArgument(0)
                val matchesField = when (arg0) {
                    is FieldAccessExpr -> (arg0.scope.toString().substringAfterLast('.') to arg0.nameAsString) in deferredHolderFields
                    is NameExpr -> {
                        val enc = arg0.findAncestor(TypeDeclaration::class.java).orElse(null)?.nameAsString
                        enc != null && (enc to arg0.nameAsString) in deferredHolderFields
                    }
                    else -> false
                }
                if (matchesField) {
                    val (_, ae) = bounds(arg0)
                    addEdit(ae, ae, ".get()")
                }
            }
            if (call.nameAsString == "getHolder" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get().toString()
                if (sc.startsWith("BuiltInRegistries.") || sc.startsWith("net.minecraft.core.registries.BuiltInRegistries.")) {
                    val arg0 = call.getArgument(0)
                    val isRlExpr = (arg0 is ObjectCreationExpr && (arg0.type.nameAsString == "ResourceLocation" || arg0.type.nameWithScope == "net.minecraft.resources.ResourceLocation")) ||
                        (arg0 is MethodCallExpr &&
                            arg0.nameAsString in setOf("fromNamespaceAndPath", "parse", "withDefaultNamespace", "tryParse", "bySeparator") &&
                            arg0.scope.orElse(null)?.toString() in setOf("ResourceLocation", "net.minecraft.resources.ResourceLocation"))
                    if (isRlExpr) {
                        val (a0s, a0e) = bounds(arg0)
                        addEdit(a0s, a0s, "net.minecraft.resources.ResourceKey.create($sc.key(), ")
                        addEdit(a0e, a0e, ")")
                    }
                }
            }
        }

        // 9b. CustomRecipe / CraftingInput / RecipeProvider / SpecialRecipeBuilder
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val extendsCustomRecipe = cls.extendedTypes.any {
                it.nameAsString == "CustomRecipe" || it.nameWithScope == "net.minecraft.world.item.crafting.CustomRecipe"
            }
            if (extendsCustomRecipe) {
                for (ctor in cls.constructors) {
                    if (ctor.parameters.size == 1 &&
                        ctor.getParameter(0).typeAsString.let { it == "CraftingBookCategory" || it == "net.minecraft.world.item.crafting.CraftingBookCategory" }
                    ) {
                        val p0 = ctor.getParameter(0)
                        val (ps, _) = bounds(p0)
                        addEdit(ps, ps, "net.minecraft.resources.ResourceLocation modporterRecipeId, ")
                        val firstStmt = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                        if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.size == 1) {
                            val (a0s, _) = bounds(firstStmt.getArgument(0))
                            addEdit(a0s, a0s, "modporterRecipeId, ")
                        }
                    }
                }
                for (m in cls.methods) {
                    if (m.nameAsString == "assemble" && m.parameters.size == 2 &&
                        m.getParameter(1).typeAsString.endsWith("Provider")
                    ) {
                        val (ts, te) = bounds(m.getParameter(1).type)
                        addEdit(ts, te, "net.minecraft.core.RegistryAccess")
                    }
                    for (p in m.parameters) {
                        if (p.typeAsString == "CraftingInput" || p.typeAsString == "net.minecraft.world.item.crafting.CraftingInput") {
                            val pn = p.nameAsString
                            for (mc in m.findAll(MethodCallExpr::class.java)) {
                                if (mc.scope.orElse(null)?.toString() == pn && mc.nameAsString == "size" && mc.arguments.isEmpty()) {
                                    val (ns, ne) = bounds(mc.name)
                                    addEdit(ns, ne, "getContainerSize")
                                }
                            }
                        }
                    }
                }
            }

            val extendsRecipeProvider = cls.extendedTypes.any {
                it.nameAsString == "RecipeProvider" || it.nameWithScope == "net.minecraft.data.recipes.RecipeProvider"
            }
            if (extendsRecipeProvider) {
                for (ctor in cls.constructors) {
                    val firstStmt = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.size == 2) {
                        val (_, a0e) = bounds(firstStmt.getArgument(0))
                        val (_, a1e) = bounds(firstStmt.getArgument(1))
                        addEdit(a0e, a1e, "")
                    }
                }
                // Direct SpecialRecipeBuilder.special(Cls::new)
                for (mc in cls.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString == "special" && mc.arguments.size == 1 &&
                        mc.scope.orElse(null)?.toString() in setOf("SpecialRecipeBuilder", "net.minecraft.data.recipes.SpecialRecipeBuilder")
                    ) {
                        val arg0 = mc.getArgument(0)
                        if (arg0 is MethodReferenceExpr && arg0.identifier == "new") {
                            val mapped = recipeSerializerByFactory[arg0.toString()]
                                ?: recipeSerializerByFactory["${arg0.scope.toString().substringAfterLast('.')}::new"]
                            if (mapped != null) {
                                val (a0s, a0e) = bounds(arg0)
                                addEdit(a0s, a0e, mapped)
                            }
                        }
                    }
                }
                // Private helper taking Function<CraftingBookCategory, Recipe<?>> used solely in SpecialRecipeBuilder.special(param)
                for (helper in cls.methods) {
                    if (!helper.isPrivate) continue
                    val body = helper.body.orElse(null) ?: continue
                    for ((idx, param) in helper.parameters.withIndex()) {
                        val pTypeStr = param.typeAsString
                        if (!pTypeStr.contains("Function<") || !pTypeStr.contains("CraftingBookCategory") || !pTypeStr.contains("Recipe")) {
                            continue
                        }
                        val refs = body.findAll(NameExpr::class.java).filter { it.nameAsString == param.nameAsString }
                        val singleRef = refs.singleOrNull() ?: continue
                        val parentMc = singleRef.parentNode.orElse(null) as? MethodCallExpr ?: continue
                        if (parentMc.nameAsString != "special" || parentMc.arguments.singleOrNull() !== singleRef ||
                            parentMc.scope.orElse(null)?.toString() !in setOf("SpecialRecipeBuilder", "net.minecraft.data.recipes.SpecialRecipeBuilder")
                        ) continue
                        val calls = cls.findAll(MethodCallExpr::class.java).filter {
                            it.nameAsString == helper.nameAsString && it.arguments.size == helper.parameters.size &&
                                (it.scope.isEmpty || it.scope.get().isThisExpr)
                        }
                        if (calls.isEmpty()) continue
                        val replacements = calls.map { c ->
                            val a = c.getArgument(idx) as? MethodReferenceExpr ?: return@map null
                            if (a.identifier != "new") return@map null
                            val mapped = recipeSerializerByFactory[a.toString()]
                                ?: recipeSerializerByFactory["${a.scope.toString().substringAfterLast('.')}::new"]
                                ?: return@map null
                            a to mapped
                        }
                        if (replacements.any { it == null }) continue
                        val (ts, te) = bounds(param.type)
                        addEdit(ts, te, "net.minecraft.world.item.crafting.RecipeSerializer<? extends net.minecraft.world.item.crafting.CraftingRecipe>")
                        for (pair in replacements) {
                            val (expr, mapped) = pair!!
                            val (es, ee) = bounds(expr)
                            addEdit(es, ee, mapped)
                        }
                    }
                }
            }
        }
        val hasCraftingInputImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.item.crafting.CraftingInput" }
        if (hasCraftingInputImport || "net.minecraft.world.item.crafting.CraftingInput" in source) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.world.item.crafting.CraftingInput") {
                    val (is_, ie) = bounds(imp.name)
                    addEdit(is_, ie, "net.minecraft.world.inventory.CraftingContainer")
                }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameWithScope == "net.minecraft.world.item.crafting.CraftingInput" || (hasCraftingInputImport && t.nameAsString == "CraftingInput")) {
                    val (ts, te) = bounds(t)
                    addEdit(ts, te, if (hasCraftingInputImport) "CraftingContainer" else "net.minecraft.world.inventory.CraftingContainer")
                }
            }
        }
        val hasRecipeOutputImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.data.recipes.RecipeOutput" }
        if (hasRecipeOutputImport || "net.minecraft.data.recipes.RecipeOutput" in source) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.minecraft.data.recipes.RecipeOutput") {
                    var (is_, ie) = bounds(imp)
                    while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                    addEdit(is_, ie, "")
                }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameWithScope == "net.minecraft.data.recipes.RecipeOutput" || (hasRecipeOutputImport && t.nameAsString == "RecipeOutput")) {
                    val (ts, te) = bounds(t)
                    addEdit(ts, te, "java.util.function.Consumer<net.minecraft.data.recipes.FinishedRecipe>")
                }
            }
        }

        // 9c. Entity defineSynchedData(SynchedEntityData.Builder builder) -> defineSynchedData()
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            if (m.nameAsString == "defineSynchedData" && m.parameters.size == 1 &&
                m.getParameter(0).typeAsString in setOf(
                    "SynchedEntityData.Builder",
                    "net.minecraft.network.syncher.SynchedEntityData.Builder"
                )
            ) {
                val p0 = m.getParameter(0)
                val bName = p0.nameAsString
                val (ps, pe) = bounds(p0)
                addEdit(ps, pe, "")
                val body = m.body.orElse(null) ?: continue
                for (mc in body.findAll(MethodCallExpr::class.java)) {
                    if (mc.nameAsString == "define" && mc.scope.orElse(null)?.toString() == bName) {
                        val (ss, se) = bounds(mc.scope.get())
                        addEdit(ss, se, "this.entityData")
                    } else if (mc.nameAsString == "defineSynchedData" && mc.scope.orElse(null)?.isSuperExpr == true &&
                        mc.arguments.size == 1 && mc.getArgument(0).toString() == bName
                    ) {
                        val (a0s, a0e) = bounds(mc.getArgument(0))
                        addEdit(a0s, a0e, "")
                    }
                }
            }
        }

        // 9d. Split TickEvents: ClientTickEvent, LevelTickEvent, ServerTickEvent, PlayerTickEvent (.Pre/.Post)
        val splitTickMap = mapOf(
            "ClientTickEvent" to "net.minecraftforge.event.TickEvent.ClientTickEvent",
            "net.neoforged.neoforge.client.event.ClientTickEvent" to "net.minecraftforge.event.TickEvent.ClientTickEvent",
            "LevelTickEvent" to "net.minecraftforge.event.TickEvent.LevelTickEvent",
            "net.neoforged.neoforge.event.tick.LevelTickEvent" to "net.minecraftforge.event.TickEvent.LevelTickEvent",
            "ServerTickEvent" to "net.minecraftforge.event.TickEvent.ServerTickEvent",
            "net.neoforged.neoforge.event.tick.ServerTickEvent" to "net.minecraftforge.event.TickEvent.ServerTickEvent",
            "PlayerTickEvent" to "net.minecraftforge.event.TickEvent.PlayerTickEvent",
            "net.neoforged.neoforge.event.tick.PlayerTickEvent" to "net.minecraftforge.event.TickEvent.PlayerTickEvent"
        )
        val tickImportsToDrop = setOf(
            "net.neoforged.neoforge.client.event.ClientTickEvent",
            "net.neoforged.neoforge.event.tick.LevelTickEvent",
            "net.neoforged.neoforge.event.tick.ServerTickEvent",
            "net.neoforged.neoforge.event.tick.PlayerTickEvent"
        )
        var rewroteSplitTick = false
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            if (m.parameters.size != 1) continue
            val p0 = m.getParameter(0)
            val rawType = p0.typeAsString
            val suffix = when {
                rawType.endsWith(".Pre") -> ".Pre"
                rawType.endsWith(".Post") -> ".Post"
                else -> continue
            }
            val outer = rawType.removeSuffix(suffix)
            val targetTick = splitTickMap[outer] ?: continue
            val phase = if (suffix == ".Pre") "START" else "END"
            val pName = p0.nameAsString
            val (ts, te) = bounds(p0.type)
            addEdit(ts, te, targetTick)
            val body = m.body.orElse(null) ?: continue
            val bp = body.range.orElseThrow().begin
            val openIdx = lineStarts[bp.line - 1] + bp.column
            addEdit(openIdx, openIdx, "\n        if ($pName.phase != net.minecraftforge.event.TickEvent.Phase.$phase) return;")
            if (targetTick.endsWith(".LevelTickEvent")) {
                for (mc in body.findAll(MethodCallExpr::class.java)) {
                    if (mc.scope.orElse(null)?.toString() == pName && mc.nameAsString == "getLevel" && mc.arguments.isEmpty()) {
                        val (ms, me) = bounds(mc)
                        addEdit(ms, me, "$pName.level")
                    }
                }
            }
            if (targetTick.endsWith(".PlayerTickEvent")) {
                for (mc in body.findAll(MethodCallExpr::class.java)) {
                    if (mc.scope.orElse(null)?.toString() == pName && mc.nameAsString == "getEntity" && mc.arguments.isEmpty()) {
                        val (ms, me) = bounds(mc)
                        addEdit(ms, me, "$pName.player")
                    }
                }
            }
            rewroteSplitTick = true
        }
        if (rewroteSplitTick) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in tickImportsToDrop) {
                    var (is_, ie) = bounds(imp)
                    while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                    addEdit(is_, ie, "")
                }
            }
        }

        // 6j. Dual-SDK-verified generic rules (EG / 1.21.1 -> Forge 1.20.1 batch)
        // 6j-1. Remove dead unused 1.21.1-only net.minecraft.network.codec.* imports (e.g., ByteBufCodecs, StreamCodec)
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString.startsWith("net.minecraft.network.codec.")) {
                val simple = imp.name.identifier
                val usedInType = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }
                val usedInScope = unit.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null)?.toString() == simple }
                val usedInField = unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == simple }
                val usedInRef = unit.findAll(MethodReferenceExpr::class.java).any { it.scope.toString() == simple }
                if (!usedInType && !usedInScope && !usedInField && !usedInRef) {
                    var (is_, ie) = bounds(imp)
                    while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                    addEdit(is_, ie, "")
                }
            }
        }

        // 6j-2. DeferredRegister.create(BuiltInRegistries.<X>, modid) -> create(BuiltInRegistries.<X>.key(), modid)
        if ("DeferredRegister" in source && "BuiltInRegistries." in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "create" && call.arguments.size == 2 &&
                    call.scope.orElse(null)?.toString() in setOf(
                        "DeferredRegister",
                        "net.neoforged.neoforge.registries.DeferredRegister",
                        "net.minecraftforge.registries.DeferredRegister"
                    )
                ) {
                    val a0 = call.getArgument(0)
                    val a0Str = a0.toString()
                    if (a0 is FieldAccessExpr &&
                        a0.scope.toString() in setOf("BuiltInRegistries", "net.minecraft.core.registries.BuiltInRegistries")
                    ) {
                        val (a0s, a0e) = bounds(a0)
                        addEdit(a0s, a0e, "$a0Str.key()")
                    }
                }
            }
        }

        // 6j-3. Custom registry makeRegistry (Supplier<IForgeRegistry<T>>), Codec.lazyInitialized, MapCodec::codec dispatch
        if ("makeRegistry(" in source) {
            for (fd in unit.findAll(FieldDeclaration::class.java)) {
                if (!fd.isStatic || fd.variables.size != 1) continue
                val v = fd.getVariable(0)
                val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "makeRegistry" || init.arguments.size != 1) continue
                val ft = fd.elementType as? ClassOrInterfaceType ?: continue
                if (ft.nameAsString != "Registry" && ft.nameWithScope != "net.minecraft.core.Registry") continue
                val elemType = ft.typeArguments.orElse(null)?.singleOrNull()?.asString() ?: continue
                val arg0 = init.getArgument(0)
                val isEmptyLambda = arg0 is LambdaExpr && (
                    (arg0.body is BlockStmt && (arg0.body as BlockStmt).statements.isEmpty())
                )
                require(isEmptyLambda) {
                    "DeferredRegister.makeRegistry on '${v.nameAsString}' uses non-empty builder lambda with unverified Forge 1.20.1 methods"
                }
                val (ts, te) = bounds(ft)
                val supplierName = importName("java.util.function.Supplier")
                val forgeRegName = importName("net.minecraftforge.registries.IForgeRegistry")
                val regBuilderName = importName("net.minecraftforge.registries.RegistryBuilder")
                addEdit(ts, te, "$supplierName<$forgeRegName<$elemType>>")
                val (a0s, a0e) = bounds(arg0)
                addEdit(a0s, a0e, "$regBuilderName::new")
            }
        }
        if (customRegistries.isNotEmpty()) {
            val mapCodecRegKeys = customRegistries.filterValues { it.isMapCodecElement }.keys
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val sc = call.scope.orElse(null)?.toString() ?: continue
                val regInfo = customRegistries[sc]
                if (regInfo != null) {
                    when (call.nameAsString) {
                        "byNameCodec" -> if (call.arguments.isEmpty()) {
                            val (ns, ne) = bounds(call.name)
                            addEdit(ns, ne, "get().getCodec")
                        }
                        "getKey", "getValue", "containsKey" -> {
                            val (ns, ne) = bounds(call.name)
                            addEdit(ns, ne, "get().${call.nameAsString}")
                        }
                    }
                }
                if (call.nameAsString == "dispatch" && call.arguments.size == 3) {
                    val recvText = sc
                    if (mapCodecRegKeys.any { "$it.byNameCodec()" in recvText }) {
                        val a2 = call.getArgument(2)
                        val lamBody = (a2 as? LambdaExpr)?.let { lam ->
                            if (lam.parameters.size != 1) null
                            else when (val b = lam.body) {
                                is ExpressionStmt -> b.expression.toString().trim()
                                else -> b.toString().trim()
                            }
                        }
                        val isIdentity = (a2 is LambdaExpr && lamBody == a2.getParameter(0).nameAsString) ||
                            a2.toString().trim() in setOf("Function.identity()", "java.util.function.Function.identity()")
                        if (isIdentity) {
                            val (a2s, a2e) = bounds(a2)
                            addEdit(a2s, a2e, "com.mojang.serialization.MapCodec::codec")
                        }
                    }
                }
            }
        }
        if ("lazyInitialized(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "lazyInitialized" && call.arguments.size == 1 &&
                    call.scope.orElse(null)?.toString() in setOf("Codec", "com.mojang.serialization.Codec")
                ) {
                    val sc = call.scope.get()
                    val (ss, _) = bounds(sc)
                    val (_, ne) = bounds(call.name)
                    val extraCodecs = importName("net.minecraft.util.ExtraCodecs")
                    addEdit(ss, ne, "$extraCodecs.lazyInitializedCodec")
                }
            }
        }

        // 6j-4. IEventBus#post(event).isCanceled() -> IEventBus#post(event) (Forge 1.20.1 returns boolean)
        if (".isCanceled()" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "isCanceled" && call.arguments.isEmpty()) {
                    val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (inner.nameAsString == "post" && inner.arguments.size == 1) {
                        val busScope = inner.scope.orElse(null)?.toString() ?: continue
                        if (busScope.endsWith("EVENT_BUS") || busScope.endsWith("Bus") || busScope.endsWith("EventBus")) {
                            val (_, innerEnd) = bounds(inner)
                            val (_, ce) = bounds(call)
                            addEdit(innerEnd, ce, "")
                        }
                    }
                }
            }
        }

        // 6j-5. INBTSerializable serializeNBT/deserializeNBT HolderLookup.Provider parameter removal
        if ("serializeNBT" in source || "deserializeNBT" in source) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                val isSer = m.nameAsString == "serializeNBT" && m.parameters.size == 1 &&
                    m.getParameter(0).typeAsString.endsWith("HolderLookup.Provider")
                val isDeser = m.nameAsString == "deserializeNBT" && m.parameters.size == 2 &&
                    m.getParameter(0).typeAsString.endsWith("HolderLookup.Provider")
                if (!isSer && !isDeser) continue
                val p0 = m.getParameter(0)
                val p0Name = p0.nameAsString
                val body = m.body.orElse(null)
                val used = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == p0Name } == true
                require(!used) {
                    "INBTSerializable#${m.nameAsString} references HolderLookup.Provider parameter '$p0Name' which does not exist in Forge 1.20.1"
                }
                val (p0s, p0e) = bounds(p0)
                if (isSer) {
                    addEdit(p0s, p0e, "")
                } else {
                    val (p1s, _) = bounds(m.getParameter(1))
                    addEdit(p0s, p1s, "")
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val isSer = call.nameAsString == "serializeNBT" && call.arguments.size == 1
                val isDeser = call.nameAsString == "deserializeNBT" && call.arguments.size == 2
                if (!isSer && !isDeser) continue
                val recv = call.scope.orElse(null) as? NameExpr ?: continue
                var recvType = declaredTypeInScope(call, recv.nameAsString)
                if (recvType == null) {
                    val lam = call.findAncestor(LambdaExpr::class.java).orElse(null)
                    if (lam != null && lam.parameters.size == 1 && lam.getParameter(0).nameAsString == recv.nameAsString) {
                        val optCall = lam.parentNode.orElse(null) as? MethodCallExpr
                        val getterCall = optCall?.scope?.orElse(null) as? MethodCallExpr
                        val classArg = getterCall?.arguments?.firstOrNull() as? ClassExpr
                        if (classArg != null) recvType = classArg.type.asString()
                    }
                }
                val simpleRecv = recvType?.substringBefore('<')?.substringAfterLast('.')
                if (simpleRecv != null && simpleRecv in nbtSerializableTypes) {
                    val (a0s, a0e) = bounds(call.getArgument(0))
                    if (isSer) {
                        addEdit(a0s, a0e, "")
                    } else {
                        val (a1s, _) = bounds(call.getArgument(1))
                        addEdit(a0s, a1s, "")
                    }
                }
            }
        }

        // 6j-6. RegisterMenuScreensEvent -> FMLClientSetupEvent + enqueueWork(MenuScreens.register(...))
        if ("RegisterMenuScreensEvent" in source) {
            var rewroteMenuScreens = false
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.parameters.size != 1) continue
                val p0 = m.getParameter(0)
                if (p0.typeAsString !in setOf("RegisterMenuScreensEvent", "net.neoforged.neoforge.client.event.RegisterMenuScreensEvent")) continue
                val evName = p0.nameAsString
                val body = m.body.orElse(null) ?: continue
                val regCalls = mutableListOf<String>()
                for (stmt in body.statements) {
                    val expr = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                        ?: throw IllegalArgumentException("RegisterMenuScreensEvent handler '${m.nameAsString}' contains unsupported statement: $stmt")
                    require(expr.nameAsString == "register" && expr.scope.orElse(null)?.toString() == evName && expr.arguments.size == 2) {
                        "RegisterMenuScreensEvent handler '${m.nameAsString}' uses unsupported call: $expr"
                    }
                    regCalls += "net.minecraft.client.gui.screens.MenuScreens.register(${expr.getArgument(0)}, ${expr.getArgument(1)});"
                }
                val (ts, te) = bounds(p0.type)
                addEdit(ts, te, "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent")
                val (bs, be) = bounds(body)
                addEdit(bs, be, "{\n            $evName.enqueueWork(() -> {\n                ${regCalls.joinToString("\n                ")}\n            });\n        }")
                rewroteMenuScreens = true
            }
            if (rewroteMenuScreens) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.neoforged.neoforge.client.event.RegisterMenuScreensEvent") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        // 6j-7. EntityTickEvent.Pre / Post -> LivingEvent.LivingTickEvent (only when proven LivingEntity)
        if ("EntityTickEvent" in source) {
            fun unwrapParens(expr: Expression): Expression {
                var cur = expr
                while (cur is com.github.javaparser.ast.expr.EnclosedExpr) cur = cur.inner
                return cur
            }
            fun isEventGetEntity(expr: Expression, evName: String): Boolean {
                val e = unwrapParens(expr)
                return e is MethodCallExpr && e.nameAsString == "getEntity" && e.arguments.isEmpty() &&
                    e.scope.orElse(null)?.toString() == evName
            }
            fun isEntityOrAlias(expr: Expression, evName: String, aliases: Set<String>): Boolean {
                val e = unwrapParens(expr)
                return isEventGetEntity(e, evName) || (e is NameExpr && e.nameAsString in aliases)
            }
            fun stmtAlwaysReturns(stmt: com.github.javaparser.ast.stmt.Statement): Boolean = when (stmt) {
                is ReturnStmt -> true
                is BlockStmt -> stmt.statements.lastOrNull()?.let { stmtAlwaysReturns(it) } == true
                else -> false
            }
            fun collectDisjuncts(expr: Expression, out: MutableList<Expression>) {
                val e = unwrapParens(expr)
                if (e is com.github.javaparser.ast.expr.BinaryExpr &&
                    e.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.OR
                ) {
                    collectDisjuncts(e.left, out)
                    collectDisjuncts(e.right, out)
                } else {
                    out += e
                }
            }
            fun isPureAliasOrLevelDecl(
                stmt: com.github.javaparser.ast.stmt.Statement,
                evName: String,
                aliases: Set<String>
            ): Boolean {
                val es = stmt as? ExpressionStmt ?: return false
                val vde = es.expression as? VariableDeclarationExpr ?: return false
                return vde.variables.all { v ->
                    val init = v.initializer.orElse(null)?.let { unwrapParens(it) } ?: return@all false
                    isEventGetEntity(init, evName) ||
                        (init is MethodCallExpr && init.nameAsString == "level" && init.arguments.isEmpty() &&
                            init.scope.orElse(null)?.let { isEntityOrAlias(it, evName, aliases) } == true)
                }
            }
            var rewroteEntityTick = false
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.parameters.size != 1) continue
                val p0 = m.getParameter(0)
                val pType = p0.typeAsString
                if (pType !in setOf(
                        "EntityTickEvent.Pre", "EntityTickEvent.Post",
                        "net.neoforged.neoforge.event.tick.EntityTickEvent.Pre",
                        "net.neoforged.neoforge.event.tick.EntityTickEvent.Post"
                    )
                ) continue
                val evName = p0.nameAsString
                val body = m.body.orElse(null)
                    ?: throw IllegalArgumentException("EntityTickEvent handler '${m.nameAsString}' has no body to prove LivingEntity")
                val directChecks = body.findAll(InstanceOfExpr::class.java).filter { ioe ->
                    isEventGetEntity(ioe.expression, evName)
                }
                val candidateAliases = body.statements.mapNotNull { stmt ->
                    val es = stmt as? ExpressionStmt ?: return@mapNotNull null
                    val vde = es.expression as? VariableDeclarationExpr ?: return@mapNotNull null
                    vde.variables.singleOrNull()?.takeIf { v ->
                        v.typeAsString in setOf("Entity", "net.minecraft.world.entity.Entity", "var") &&
                            v.initializer.orElse(null)?.let { isEventGetEntity(it, evName) } == true
                    }?.nameAsString
                }.toSet()
                val reassigned = body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)
                    .mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet()
                val aliases = candidateAliases - reassigned
                val guardChecks = mutableListOf<InstanceOfExpr>()
                if (aliases.isNotEmpty()) {
                    var purePrefix = true
                    for (stmt in body.statements) {
                        if (stmt is com.github.javaparser.ast.stmt.IfStmt && purePrefix && stmtAlwaysReturns(stmt.thenStmt)) {
                            val disjuncts = mutableListOf<Expression>()
                            collectDisjuncts(stmt.condition, disjuncts)
                            for (d in disjuncts) {
                                if (d is com.github.javaparser.ast.expr.UnaryExpr &&
                                    d.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT
                                ) {
                                    val inner = unwrapParens(d.expression)
                                    if (inner is InstanceOfExpr && isEntityOrAlias(inner.expression, evName, aliases)) {
                                        guardChecks += inner
                                    }
                                }
                            }
                            if (guardChecks.isNotEmpty()) break
                        }
                        if (!isPureAliasOrLevelDecl(stmt, evName, aliases)) {
                            purePrefix = false
                        }
                    }
                }
                val checks = directChecks + guardChecks
                val provenLiving = checks.isNotEmpty() && checks.all { ioe ->
                    val raw = ioe.type.asString()
                    val fqn = resolveTypeFqn(raw, unit)
                        ?: if (raw in setOf("LivingEntity", "Player", "Mob", "Villager", "AbstractVillager", "ServerPlayer", "AbstractGolem", "PathfinderMob")) "net.minecraft.world.entity.$raw" else null
                    fqn != null && isSubtypeOf(fqn, "net.minecraft.world.entity.LivingEntity")
                }
                require(provenLiving) {
                    "EntityTickEvent handler '${m.nameAsString}' is not proven restricted to LivingEntity subclasses in Forge 1.20.1"
                }
                val (ts, te) = bounds(p0.type)
                addEdit(ts, te, "net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent")
                rewroteEntityTick = true
            }
            if (rewroteEntityTick) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == "net.neoforged.neoforge.event.tick.EntityTickEvent") {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        // 6j-8. PackLocationInfo + PackSelectionConfig + Pack.readMetaAndCreate(...)
        if ("PackLocationInfo" in source && "readMetaAndCreate" in source) {
            var rewrotePack = false
            for (block in unit.findAll(BlockStmt::class.java)) {
                val infoDecls = mutableMapOf<String, Triple<ExpressionStmt, String, List<Expression>>>()
                for (stmt in block.statements) {
                    val es = stmt as? ExpressionStmt ?: continue
                    val vde = es.expression as? VariableDeclarationExpr ?: continue
                    if (vde.variables.size != 1) continue
                    val v = vde.getVariable(0)
                    if (v.typeAsString !in setOf("PackLocationInfo", "net.minecraft.server.packs.PackLocationInfo")) continue
                    val oc = v.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                    if (oc.arguments.size != 4) continue
                    val knownInfo = oc.getArgument(3).toString().trim()
                    require(knownInfo in setOf("Optional.empty()", "java.util.Optional.empty()")) {
                        "PackLocationInfo '${v.nameAsString}' has non-empty knownPackInfo '$knownInfo' unsupported in Forge 1.20.1"
                    }
                    infoDecls[v.nameAsString] = Triple(es, v.nameAsString, oc.arguments.toList())
                }
                for (call in block.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "readMetaAndCreate" || call.arguments.size != 4) continue
                    if (call.scope.orElse(null)?.toString() !in setOf("Pack", "net.minecraft.server.packs.repository.Pack")) continue
                    val a0Name = (call.getArgument(0) as? NameExpr)?.nameAsString ?: continue
                    val (declStmt, _, locArgs) = infoDecls[a0Name] ?: continue
                    val supArg = call.getArgument(1) as? ObjectCreationExpr ?: continue
                    val anonBody = supArg.anonymousClassBody.orElse(null) ?: continue
                    val openPrimary = anonBody.filterIsInstance<MethodDeclaration>().firstOrNull { it.nameAsString == "openPrimary" } ?: continue
                    val openFull = anonBody.filterIsInstance<MethodDeclaration>().firstOrNull { it.nameAsString == "openFull" } ?: continue
                    val primRet = (openPrimary.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? ObjectCreationExpr ?: continue
                    val fullRet = (openFull.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? ObjectCreationExpr ?: continue
                    require(primRet.type.nameAsString == "PathPackResources" && fullRet.type.nameAsString == "PathPackResources" &&
                        primRet.arguments.size == 2 && fullRet.arguments.size == 2 &&
                        primRet.getArgument(1).toString() == fullRet.getArgument(1).toString()
                    ) {
                        "Pack.readMetaAndCreate ResourcesSupplier openPrimary/openFull paths differ or are unsupported in Forge 1.20.1"
                    }
                    val selCfg = call.getArgument(3) as? ObjectCreationExpr ?: continue
                    require(selCfg.type.nameAsString == "PackSelectionConfig" && selCfg.arguments.size == 3 &&
                        selCfg.getArgument(2).toString() == "false"
                    ) {
                        "PackSelectionConfig requires fixedPosition=false for lossless Forge 1.20.1 Pack.readMetaAndCreate"
                    }
                    val packId = locArgs[0]
                    val packTitle = locArgs[1]
                    val packSource = locArgs[2]
                    val pathExpr = primRet.getArgument(1)
                    val packType = call.getArgument(2)
                    val required = selCfg.getArgument(0)
                    val pos = selCfg.getArgument(1)
                    var (ds, de) = bounds(declStmt)
                    while (ds > 0 && (source[ds - 1] == ' ' || source[ds - 1] == '\t')) ds--
                    while (de < source.length && (source[de] == '\r' || source[de] == '\n')) de++
                    addEdit(ds, de, "")
                    val (cs, ce) = bounds(call)
                    addEdit(
                        cs, ce,
                        "Pack.readMetaAndCreate($packId, $packTitle, $required, modporterPackId -> new net.minecraft.server.packs.PathPackResources(modporterPackId, $pathExpr, true), $packType, $pos, $packSource)"
                    )
                    rewrotePack = true
                }
            }
            if (rewrotePack) {
                for (imp in unit.imports) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                            "net.minecraft.server.packs.PackLocationInfo",
                            "net.minecraft.server.packs.PackSelectionConfig"
                        )
                    ) {
                        var (is_, ie) = bounds(imp)
                        while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                        addEdit(is_, ie, "")
                    }
                }
            }
        }

        // 6j-9. Block#getCloneItemStack(LevelReader, BlockPos, BlockState) -> BlockGetter
        if ("getCloneItemStack" in source) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.nameAsString == "getCloneItemStack" && m.parameters.size == 3 &&
                    m.getParameter(0).typeAsString in setOf("LevelReader", "net.minecraft.world.level.LevelReader")
                ) {
                    val p0 = m.getParameter(0)
                    val p0Name = p0.nameAsString
                    val used = m.body.orElse(null)?.findAll(NameExpr::class.java)?.any { it.nameAsString == p0Name } == true
                    require(!used) {
                        "Block#getCloneItemStack uses LevelReader parameter '$p0Name' which is only BlockGetter in Forge 1.20.1"
                    }
                    val (ts, te) = bounds(p0.type)
                    addEdit(ts, te, "net.minecraft.world.level.BlockGetter")
                }
            }
        }

        // 6j-10. Attributes.STEP_HEIGHT & Holder<Attribute> -> Attribute
        if ("STEP_HEIGHT" in source) {
            val handledStep = mutableSetOf<FieldAccessExpr>()
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "setBaseValue" && call.arguments.size == 1) {
                    val getAttr = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (getAttr.nameAsString == "getAttribute" && getAttr.arguments.size == 1) {
                        val fa = getAttr.getArgument(0) as? FieldAccessExpr ?: continue
                        if (fa.nameAsString == "STEP_HEIGHT" && fa.scope.toString().endsWith("Attributes")) {
                            handledStep += fa
                            val recv = getAttr.scope.orElse(null)?.toString() ?: "this"
                            val (cs, ce) = bounds(call)
                            val arg0 = call.getArgument(0)
                            val stepVal = when (arg0) {
                                is com.github.javaparser.ast.expr.DoubleLiteralExpr ->
                                    arg0.value.trimEnd('d', 'D', 'f', 'F') + "F"
                                is IntegerLiteralExpr ->
                                    arg0.value + "F"
                                else -> "(float)($arg0)"
                            }
                            addEdit(cs, ce, "$recv.setMaxUpStep($stepVal)")
                        }
                    }
                }
            }
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString == "STEP_HEIGHT" && fa.scope.toString().endsWith("Attributes") && fa !in handledStep) {
                    throw IllegalArgumentException("Unsupported Attributes.STEP_HEIGHT usage outside getAttribute(...).setBaseValue(...) in Forge 1.20.1")
                }
            }
        }
        val hasMcAttribute = unit.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.entity.ai.attributes.Attribute"
        } || "net.minecraft.world.entity.ai.attributes.Attribute" in source
        if (hasMcAttribute && "Holder<" in source) {
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "Holder" || t.nameWithScope == "net.minecraft.core.Holder") {
                    val arg0 = t.typeArguments.orElse(null)?.singleOrNull() ?: continue
                    if (arg0.asString() in setOf("Attribute", "net.minecraft.world.entity.ai.attributes.Attribute")) {
                        val (ts, te) = bounds(t)
                        addEdit(ts, te, arg0.asString())
                    }
                }
            }
        }

        // 6j-11. Entity / Mob / Projectile / Event 1:1 rewrites
        if ("igniteForSeconds(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "igniteForSeconds" && call.arguments.size == 1) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "setSecondsOnFire")
                }
            }
        }
        if ("finalizeSpawn(" in source) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.nameAsString == "finalizeSpawn" && m.parameters.size == 4) {
                    val (_, p3e) = bounds(m.getParameter(3))
                    addEdit(p3e, p3e, ", @javax.annotation.Nullable net.minecraft.nbt.CompoundTag modporterSpawnTag")
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "finalizeSpawn" && call.arguments.size == 4) {
                    val isSuper = call.scope.orElse(null)?.isSuperExpr == true
                    val isMobSpawn = "MobSpawnType." in call.getArgument(2).toString()
                    if (isSuper || isMobSpawn) {
                        val (_, a3e) = bounds(call.getArgument(3))
                        addEdit(a3e, a3e, if (isSuper) ", modporterSpawnTag" else ", null")
                    }
                }
            }
        }
        if ("finalizeMobSpawn(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "finalizeMobSpawn" && call.arguments.size == 5 &&
                    call.scope.orElse(null)?.toString() in setOf(
                        "ForgeEventFactory", "net.minecraftforge.event.ForgeEventFactory",
                        "EventHooks", "net.neoforged.neoforge.event.EventHooks"
                    )
                ) {
                    val (ns, ne) = bounds(call.name)
                    val (_, a4e) = bounds(call.getArgument(4))
                    addEdit(ns, ne, "onFinalizeSpawn")
                    addEdit(a4e, a4e, ", null")
                }
            }
        }
        if ("getDefaultLootTable(" in source) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.nameAsString == "getDefaultLootTable" && m.parameters.isEmpty() &&
                    m.typeAsString.startsWith("ResourceKey<")
                ) {
                    val (ts, te) = bounds(m.type)
                    val rlType = importName("net.minecraft.resources.ResourceLocation")
                    addEdit(ts, te, rlType)
                    for (mc in m.findAll(MethodCallExpr::class.java)) {
                        if (mc.nameAsString == "create" && mc.arguments.size == 2 &&
                            mc.scope.orElse(null)?.toString() in setOf("ResourceKey", "net.minecraft.resources.ResourceKey") &&
                            mc.getArgument(0).toString().endsWith("Registries.LOOT_TABLE")
                        ) {
                            val (ms, me) = bounds(mc)
                            addEdit(ms, me, mc.getArgument(1).toString())
                        }
                    }
                }
            }
        }
        if (".getEffect().value()" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "value" && call.arguments.isEmpty()) {
                    val sc = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (sc.nameAsString == "getEffect" && sc.arguments.isEmpty()) {
                        val (cs, ce) = bounds(call)
                        addEdit(cs, ce, sc.toString())
                    }
                }
            }
        }
        if ("ignoreExplosion(" in source) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.nameAsString == "ignoreExplosion" && m.parameters.size == 1 &&
                    m.getParameter(0).typeAsString.endsWith("Explosion")
                ) {
                    val p0 = m.getParameter(0)
                    val p0Name = p0.nameAsString
                    val body = m.body.orElse(null)
                    val superCalls = body?.findAll(MethodCallExpr::class.java)?.filter {
                        it.nameAsString == "ignoreExplosion" && it.arguments.size == 1 && it.scope.orElse(null)?.isSuperExpr == true
                    }.orEmpty()
                    val superArgs = superCalls.mapNotNull { it.getArgument(0) as? NameExpr }.toSet()
                    val otherUsed = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == p0Name && it !in superArgs } == true
                    require(!otherUsed) {
                        "Entity#ignoreExplosion(Explosion) uses parameter '$p0Name' which does not exist in Forge 1.20.1"
                    }
                    val (p0s, p0e) = bounds(p0)
                    addEdit(p0s, p0e, "")
                    for (sc in superCalls) {
                        val (a0s, a0e) = bounds(sc.getArgument(0))
                        addEdit(a0s, a0e, "")
                    }
                }
            }
        }
        if ("getNewAboutToBeSetTarget(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "getNewAboutToBeSetTarget" && call.arguments.isEmpty()) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "getNewTarget")
                }
            }
        }
        if ("PositionCheck.Result." in source) {
            val resMap = mapOf("FAIL" to "DENY", "ALLOW" to "ALLOW", "DEFAULT" to "DEFAULT")
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val sc = fa.scope.toString()
                if (sc.endsWith("PositionCheck.Result")) {
                    val mapped = resMap[fa.nameAsString] ?: continue
                    val (fs, fe) = bounds(fa)
                    val evType = importName("net.minecraftforge.eventbus.api.Event")
                    addEdit(fs, fe, "$evType.Result.$mapped")
                }
            }
        }
        if ("getMobArrow(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "getMobArrow" && call.arguments.size == 4 &&
                    call.scope.orElse(null)?.toString() in setOf("ProjectileUtil", "net.minecraft.world.entity.projectile.ProjectileUtil")
                ) {
                    val a3 = call.getArgument(3)
                    require(a3 is NullLiteralExpr) {
                        "ProjectileUtil.getMobArrow 4th argument '$a3' is non-null and has no Forge 1.20.1 3-arg equivalent"
                    }
                    val (_, a2e) = bounds(call.getArgument(2))
                    val (_, a3e) = bounds(a3)
                    addEdit(a2e, a3e, "")
                }
            }
        }
        if ("SmallFireball(" in source) {
            for (oc in unit.findAll(ObjectCreationExpr::class.java)) {
                if (oc.type.nameAsString == "SmallFireball" && oc.arguments.size == 3) {
                    val a2 = oc.getArgument(2)
                    val (a2s, a2e) = bounds(a2)
                    if (a2 is ObjectCreationExpr && a2.type.nameAsString == "Vec3" && a2.arguments.size == 3) {
                        addEdit(a2s, a2e, "${a2.getArgument(0)}, ${a2.getArgument(1)}, ${a2.getArgument(2)}")
                    } else if (a2 is NameExpr) {
                        addEdit(a2s, a2e, "${a2.nameAsString}.x, ${a2.nameAsString}.y, ${a2.nameAsString}.z")
                    }
                }
            }
        }

        // 6j-12. Client rendering & screens: setupRotations, renderColoredCutoutModel, renderBlurredBackground, renderTransparentBackground, mouseScrolled
        if ("setupRotations(" in source) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val isRenderer = cls.extendedTypes.any { it.nameAsString in setOf("LivingEntityRenderer", "MobRenderer", "HumanoidMobRenderer") }
                if (!isRenderer) continue
                for (m in cls.methods) {
                    if (m.nameAsString == "setupRotations" && m.parameters.size == 6) {
                        val p5 = m.getParameter(5)
                        val p5Name = p5.nameAsString
                        val body = m.body.orElse(null)
                        val superCalls = body?.findAll(MethodCallExpr::class.java)?.filter {
                            it.nameAsString == "setupRotations" && it.arguments.size == 6 && it.scope.orElse(null)?.isSuperExpr == true
                        }.orEmpty()
                        val superArgs = superCalls.mapNotNull { it.getArgument(5) as? NameExpr }.toSet()
                        val otherUsed = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == p5Name && it !in superArgs } == true
                        require(!otherUsed) {
                            "LivingEntityRenderer#setupRotations uses scale parameter '$p5Name' which does not exist in Forge 1.20.1"
                        }
                        val (_, p4e) = bounds(m.getParameter(4))
                        val (_, p5e) = bounds(p5)
                        addEdit(p4e, p5e, "")
                        for (sc in superCalls) {
                            val (_, a4e) = bounds(sc.getArgument(4))
                            val (_, a5e) = bounds(sc.getArgument(5))
                            addEdit(a4e, a5e, "")
                        }
                    }
                }
            }
        }
        if ("renderColoredCutoutModel(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "renderColoredCutoutModel" && call.arguments.size == 7) {
                    val a6 = call.getArgument(6)
                    val a6Str = a6.toString().trim()
                    val repl = if (a6Str.equals("0xFFFFFFFF", ignoreCase = true) || a6Str == "-1") {
                        "1.0F, 1.0F, 1.0F"
                    } else {
                        "net.minecraft.util.FastColor.ARGB32.red($a6Str) / 255.0F, net.minecraft.util.FastColor.ARGB32.green($a6Str) / 255.0F, net.minecraft.util.FastColor.ARGB32.blue($a6Str) / 255.0F"
                    }
                    val (a6s, a6e) = bounds(a6)
                    addEdit(a6s, a6e, repl)
                }
            }
        }
        if ("renderBlurredBackground(" in source) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.extendedTypes.none { it.nameAsString.endsWith("Screen") }) continue
                for (m in cls.methods) {
                    if (m.nameAsString == "renderBlurredBackground" && m.parameters.size == 1) {
                        val body = m.body.orElse(null)
                        require(body == null || body.statements.isEmpty()) {
                            "Screen#renderBlurredBackground has non-empty body unsupported in Forge 1.20.1"
                        }
                        var (ms, me) = bounds(m)
                        while (ms > 0 && (source[ms - 1] == ' ' || source[ms - 1] == '\t')) ms--
                        while (me < source.length && (source[me] == '\r' || source[me] == '\n')) me++
                        addEdit(ms, me, "")
                    }
                }
            }
        }
        if ("renderTransparentBackground(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "renderTransparentBackground" && call.arguments.size == 1) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "renderBackground")
                }
            }
        }
        if ("mouseScrolled(" in source) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                if (m.nameAsString == "mouseScrolled" && m.parameters.size == 4) {
                    val p2 = m.getParameter(2)
                    val p2Name = p2.nameAsString
                    val body = m.body.orElse(null)
                    val fwdCalls = body?.findAll(MethodCallExpr::class.java)?.filter {
                        it.nameAsString == "mouseScrolled" && it.arguments.size == 4
                    }.orEmpty()
                    val fwdArgs = fwdCalls.mapNotNull { it.getArgument(2) as? NameExpr }.toSet()
                    val otherUsed = body?.findAll(NameExpr::class.java)?.any { it.nameAsString == p2Name && it !in fwdArgs } == true
                    require(!otherUsed) {
                        "mouseScrolled uses scrollX parameter '$p2Name' which does not exist in Forge 1.20.1"
                    }
                    val (p2s, _) = bounds(p2)
                    val (p3s, _) = bounds(m.getParameter(3))
                    addEdit(p2s, p3s, "")
                    for (fc in fwdCalls) {
                        val (a2s, _) = bounds(fc.getArgument(2))
                        val (a3s, _) = bounds(fc.getArgument(3))
                        addEdit(a2s, a3s, "")
                    }
                }
            }
        }

        // 6j-13. RecipeHolder, MinMaxBounds, ItemStack#getComponentsPatch, MOB_EFFECT.holderByNameCodec
        if ("RecipeHolder<" in source) {
            val recipeVars = mutableSetOf<String>()
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameAsString == "RecipeHolder" || t.nameWithScope == "net.minecraft.world.item.crafting.RecipeHolder") {
                    val targs = t.typeArguments.orElse(null)
                    val elem = targs?.singleOrNull()?.asString() ?: "?"
                    val (ts, te) = bounds(t)
                    addEdit(ts, te, if (elem == "?") "? extends net.minecraft.world.item.crafting.Recipe<?>" else elem)
                    t.findAncestor(VariableDeclarator::class.java).ifPresent { recipeVars += it.nameAsString }
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "value" && call.arguments.isEmpty()) {
                    val getCall = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (getCall.nameAsString == "get" && getCall.arguments.isEmpty() &&
                        getCall.scope.orElse(null)?.toString() in recipeVars
                    ) {
                        val (cs, ce) = bounds(call)
                        addEdit(cs, ce, getCall.toString())
                    }
                }
            }
        }
        if ("MinMaxBounds." in source) {
            for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                if (ref.scope.toString().let { it.endsWith("MinMaxBounds.Ints") || it.endsWith("MinMaxBounds.Doubles") }) {
                    val getter = when (ref.identifier) {
                        "min" -> "getMin"
                        "max" -> "getMax"
                        else -> null
                    } ?: continue
                    val (rs, re) = bounds(ref)
                    addEdit(rs, re, "modporterB -> java.util.Optional.ofNullable(modporterB.$getter())")
                }
            }
            val mmVars = mutableSetOf<String>()
            for (v in unit.findAll(VariableDeclarator::class.java)) {
                if (v.typeAsString.let { it.endsWith("MinMaxBounds.Ints") || it.endsWith("MinMaxBounds.Doubles") }) {
                    mmVars += v.nameAsString
                }
            }
            for (p in unit.findAll(Parameter::class.java)) {
                if (p.typeAsString.let { it.endsWith("MinMaxBounds.Ints") || it.endsWith("MinMaxBounds.Doubles") }) {
                    mmVars += p.nameAsString
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString in setOf("min", "max") && call.arguments.isEmpty()) {
                    val sc = call.scope.orElse(null)?.toString() ?: continue
                    val isMmLambda = call.findAncestor(LambdaExpr::class.java).orElse(null)?.let { lam ->
                        lam.parameters.size == 1 && lam.getParameter(0).nameAsString == sc &&
                            (lam.parentNode.orElse(null).let { p ->
                                p is MethodCallExpr && p.nameAsString == "xmap" &&
                                    (p.findAncestor(VariableDeclarator::class.java).orElse(null)?.typeAsString?.contains("MinMaxBounds.") == true)
                            } || lam.findAncestor(VariableDeclarator::class.java).orElse(null)?.let { vd ->
                                val ct = vd.type as? ClassOrInterfaceType
                                val firstTarg = ct?.typeArguments?.orElse(null)?.firstOrNull()?.asString() ?: ""
                                firstTarg.endsWith("MinMaxBounds.Ints") || firstTarg.endsWith("MinMaxBounds.Doubles")
                            } == true)
                    } == true
                    if (sc in mmVars || isMmLambda) {
                        val getter = if (call.nameAsString == "min") "getMin" else "getMax"
                        val (cs, ce) = bounds(call)
                        addEdit(cs, ce, "java.util.Optional.ofNullable($sc.$getter())")
                    }
                }
            }
        }
        // 6j-14. Custom Event classes declaring redundant enum Result { DENY, DEFAULT, ALLOW } -> @Event.HasResult + Event.Result
        if (customResultEvents.isNotEmpty()) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.nameAsString !in customResultEvents) continue
                val resEnum = cls.members.filterIsInstance<com.github.javaparser.ast.body.EnumDeclaration>()
                    .firstOrNull { it.nameAsString == "Result" } ?: continue
                val resField = cls.fields.firstOrNull { f -> f.variables.size == 1 && f.getVariable(0).nameAsString == "result" && f.elementType.asString() == "Result" }
                val getter = cls.methods.firstOrNull { it.nameAsString == "getResult" && it.parameters.isEmpty() && it.typeAsString == "Result" }
                val setter = cls.methods.firstOrNull { it.nameAsString == "setResult" && it.parameters.size == 1 && it.getParameter(0).typeAsString == "Result" }
                val clsStart = bounds(cls).first
                val evType = importName("net.minecraftforge.eventbus.api.Event")
                addEdit(clsStart, clsStart, "@$evType.HasResult\n")
                for (member in listOfNotNull<Node>(resEnum, resField, getter, setter)) {
                    var (ms, me) = bounds(member)
                    while (ms > 0 && (source[ms - 1] == ' ' || source[ms - 1] == '\t')) ms--
                    while (me < source.length && (source[me] == '\r' || source[me] == '\n')) me++
                    addEdit(ms, me, "")
                }
                for (fa in cls.findAll(FieldAccessExpr::class.java)) {
                    if (fa.scope.toString() == "Result" && fa.nameAsString in setOf("DENY", "DEFAULT", "ALLOW")) {
                        val (ss, se) = bounds(fa.scope)
                        addEdit(ss, se, "$evType.Result")
                    }
                }
            }
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val sc = fa.scope.toString()
                if (sc.endsWith(".Result") && sc.removeSuffix(".Result") in customResultEvents) {
                    val (ss, se) = bounds(fa.scope)
                    val evType = importName("net.minecraftforge.eventbus.api.Event")
                    addEdit(ss, se, "$evType.Result")
                }
            }
        }
        if ("getComponentsPatch().isEmpty()" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "isEmpty" && call.arguments.isEmpty()) {
                    val gcp = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (gcp.nameAsString == "getComponentsPatch" && gcp.arguments.isEmpty()) {
                        val stack = gcp.scope.orElse(null) ?: continue
                        val (cs, ce) = bounds(call)
                        addEdit(cs, ce, "!($stack).hasTag()")
                    }
                }
            }
        }
        if ("holderByNameCodec(" in source) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "holderByNameCodec" && call.arguments.isEmpty() &&
                    call.scope.orElse(null)?.toString()?.endsWith("MOB_EFFECT") == true
                ) {
                    val (ns, ne) = bounds(call.name)
                    addEdit(ns, ne, "byNameCodec")
                }
            }
        }

        // 10. Dual-SDK-verified reverse type renames (api-types.json) with self-collision, shadow & import-dedup guards
        val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
        val allCalls = unit.findAll(MethodCallExpr::class.java)
        val allFields = unit.findAll(FieldAccessExpr::class.java)
        val allRefs = unit.findAll(MethodReferenceExpr::class.java)
        val renamedSimple = mutableMapOf<String, Pair<String, String>>()

        // DeferredHolder<R, T> -> RegistryObject<T>: drop first type argument R.
        for (t in allTypes) {
            val isDh = t.nameAsString == "DeferredHolder" || t.nameWithScope == "net.neoforged.neoforge.registries.DeferredHolder"
            val targs = t.typeArguments.orElse(null)
            if (isDh && targs != null && targs.size == 2) {
                val (a0s, _) = bounds(targs[0])
                val (a1s, _) = bounds(targs[1])
                addEdit(a0s, a1s, "")
            }
        }

        val unchangedImports = unit.imports
            .filter { !it.isStatic && !it.isAsterisk && resolveReverseType(it.nameAsString) == null }
            .map { it.nameAsString }
            .toSet()
        val emittedImports = unchangedImports.toMutableSet()

        for (imp in unit.imports) {
            if (imp.isStatic || imp.isAsterisk) continue
            val fq = imp.nameAsString
            val target = resolveReverseType(fq) ?: continue
            val targetSimple = target.substringAfterLast('.')
            val srcSimple = fq.substringAfterLast('.')
            val collision = unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf(srcSimple, targetSimple) } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString in setOf(srcSimple, targetSimple) } ||
                unit.imports.any { it !== imp && !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == targetSimple && it.nameAsString != target }
            if (collision) continue
            if (!emittedImports.add(target)) {
                var (is_, ie) = bounds(imp)
                while (ie < source.length && (source[ie] == '\r' || source[ie] == '\n')) ie++
                addEdit(is_, ie, "")
            } else {
                val (s, e) = bounds(imp.name)
                addEdit(s, e, target)
            }
            if (srcSimple != targetSimple) {
                renamedSimple[srcSimple] = fq to targetSimple
            }
        }
        for ((srcSimple, pair) in renamedSimple) {
            val (fq, targetSimple) = pair
            val valueShadow = unit.findAll(SimpleName::class.java).any {
                it.asString() in setOf(srcSimple, targetSimple) && it.parentNode.orElse(null).let { p ->
                    p is VariableDeclarator || p is Parameter || p is EnumConstantDeclaration
                }
            }
            for (t in allTypes) {
                if (t.nameWithScope == srcSimple) {
                    val start = nodeEndOffset(t.name, srcSimple)
                    addEdit(start, start + srcSimple.length, targetSimple)
                }
            }
            if (!valueShadow) {
                for (call in allCalls) {
                    call.scope.orElse(null)?.let { s ->
                        if (s.toString() == srcSimple) {
                            val start = nodeEndOffset(s, srcSimple)
                            addEdit(start, start + srcSimple.length, targetSimple)
                        }
                    }
                }
                for (field in allFields) {
                    if (field.scope.toString() == srcSimple) {
                        val start = nodeEndOffset(field.scope, srcSimple)
                        addEdit(start, start + srcSimple.length, targetSimple)
                    }
                }
                for (ref in allRefs) {
                    if (ref.scope.toString() == srcSimple) {
                        val start = nodeEndOffset(ref.scope, srcSimple)
                        addEdit(start, start + srcSimple.length, targetSimple)
                    }
                }
            }
            for (decl in unit.imports.filter { it.isStatic }) {
                var at: Name? = decl.name
                while (at != null) {
                    if (at.asString() == fq) {
                        val start = nodeEndOffset(at, srcSimple)
                        addEdit(start, start + srcSimple.length, targetSimple)
                        break
                    }
                    at = at.qualifier.orElse(null)
                }
            }
        }
        // Fully-qualified occurrences not covered by an import.
        for (t in allTypes) {
            val fq = t.nameWithScope
            val target = resolveReverseType(fq) ?: continue
            val (s, e) = bounds(t)
            addEdit(s, e, target)
        }
        for (call in allCalls) {
            call.scope.orElse(null)?.let { s ->
                val target = resolveReverseType(s.toString()) ?: return@let
                val (ss, se) = bounds(s)
                addEdit(ss, se, target)
            }
        }
        for (field in allFields) {
            val target = resolveReverseType(field.scope.toString()) ?: continue
            val (ss, se) = bounds(field.scope)
            addEdit(ss, se, target)
        }

        // Apply edits safely in reverse offset order.
        val out = StringBuilder(source)
        var preceding = source.length
        for (edit in edits.distinctBy { Triple(it.start, it.before, it.after) }.sortedByDescending { it.start }) {
            val end = edit.start + edit.before.length
            require(edit.start >= 0 && end <= preceding && source.startsWith(edit.before, edit.start)) {
                "Token drift or overlapping edit at offset ${edit.start} (${edit.before})"
            }
            out.replace(edit.start, end, edit.after)
            preceding = edit.start
        }
        val seenImports = mutableSetOf<String>()
        val importLineRe = Regex("""^import\s+(?:static\s+)?([A-Za-z0-9_.*]+);\r?\n?$""")
        val deduped = StringBuilder()
        val resultStr = out.toString()
        var pos = 0
        while (pos < resultStr.length) {
            val nlIdx = resultStr.indexOf('\n', pos)
            val end = if (nlIdx >= 0) nlIdx + 1 else resultStr.length
            val line = resultStr.substring(pos, end)
            val m = importLineRe.matchEntire(line.trimStart(' ', '\t'))
            if (m != null && !seenImports.add(m.value.trim())) {
                // Skip exact duplicate import introduced by converging type rewrites (e.g., DeferredItem + DeferredHolder -> RegistryObject).
            } else {
                deduped.append(line)
            }
            pos = end
        }
        val afterMain = insertSafeImports(deduped.toString(), pendingImports)
        // Overlap-free second pass for AttributeModifier(ResourceLocation, double, Op) and hasModifier/removeModifier(<mod>.id())
        if ("AttributeModifier" !in afterMain) return afterMain
        val parsed2 = parser.parse(afterMain)
        if (!parsed2.isSuccessful) return afterMain
        val unit2 = parsed2.result.orElseThrow()
        val lineStarts2 = computeLineStarts(afterMain)
        val edits2 = mutableListOf<SpanEdit>()
        fun bounds2(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (lineStarts2[r.begin.line - 1] + r.begin.column - 1) to
                (lineStarts2[r.end.line - 1] + r.end.column)
        }
        fun addEdit2(start: Int, end: Int, replacement: String) {
            if (start < 0 || end > afterMain.length || end < start) return
            if (edits2.any { e -> start < e.start + e.before.length && e.start < end }) return
            edits2 += SpanEdit(start, afterMain.substring(start, end), replacement)
        }
        for (oc in unit2.findAll(ObjectCreationExpr::class.java)) {
            val tName = oc.type.nameAsString
            if ((tName == "AttributeModifier" || oc.type.nameWithScope == "net.minecraft.world.entity.ai.attributes.AttributeModifier") &&
                oc.arguments.size == 3
            ) {
                val a0 = oc.getArgument(0)
                val isRl = (a0 is ObjectCreationExpr && a0.type.nameAsString == "ResourceLocation") ||
                    (a0 is MethodCallExpr && a0.scope.orElse(null)?.toString()?.endsWith("ResourceLocation") == true) ||
                    (a0 is NameExpr && declaredTypeInScope(oc, a0.nameAsString)?.endsWith("ResourceLocation") == true)
                if (isRl) {
                    val (a0s, a0e) = bounds2(a0)
                    val rlText = a0.toString()
                    val rlRecv = if (a0 is NameExpr || a0 is FieldAccessExpr || a0 is MethodCallExpr || a0 is ObjectCreationExpr) {
                        rlText
                    } else {
                        "($rlText)"
                    }
                    addEdit2(
                        a0s, a0e,
                        "java.util.UUID.nameUUIDFromBytes($rlRecv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)), $rlRecv.toString()"
                    )
                }
            }
        }
        val attrModVars = mutableSetOf<String>()
        for (v in unit2.findAll(VariableDeclarator::class.java)) {
            if (v.typeAsString.endsWith("AttributeModifier")) attrModVars += v.nameAsString
        }
        for (p in unit2.findAll(Parameter::class.java)) {
            if (p.typeAsString.endsWith("AttributeModifier")) attrModVars += p.nameAsString
        }
        for (call in unit2.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "id" && call.arguments.isEmpty()) {
                val recv = call.scope.orElse(null)?.toString() ?: continue
                if (recv !in attrModVars) continue
                val parent = call.parentNode.orElse(null) as? MethodCallExpr
                val (cs, ce) = bounds2(call)
                if (parent != null && parent.nameAsString in setOf("hasModifier", "removeModifier") && parent.arguments.size == 1 && parent.getArgument(0) === call) {
                    addEdit2(cs, ce, recv)
                } else {
                    addEdit2(cs, ce, "$recv.getId()")
                }
            }
        }
        if (edits2.isEmpty()) return afterMain
        val out2 = StringBuilder(afterMain)
        var prec2 = afterMain.length
        for (e in edits2.sortedByDescending { it.start }) {
            val end = e.start + e.before.length
            require(e.start >= 0 && end <= prec2 && afterMain.startsWith(e.before, e.start)) {
                "Overlap in AttributeModifier second pass at ${e.start}"
            }
            out2.replace(e.start, end, e.after)
            prec2 = e.start
        }
        return out2.toString()
    }

    private fun resolveReverseType(fq: String): String? {
        reverseTypes[fq]?.let { return it }
        var dot = fq.lastIndexOf('.')
        while (dot > 0) {
            val outer = fq.substring(0, dot)
            val inner = fq.substring(dot + 1)
            val mappedOuter = reverseTypes[outer]
            if (mappedOuter != null) {
                val candidate = "$mappedOuter.$inner"
                if (candidate in targetOwners) return candidate
            }
            dot = fq.lastIndexOf('.', dot - 1)
        }
        return null
    }

    private fun rejectUnprovableConstructs(unit: CompilationUnit) {
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toSet()
        // Custom DataComponentType / DeferredRegister.createDataComponents
        require("net.minecraft.core.component.DataComponentType" !in imports &&
            unit.findAll(ClassOrInterfaceType::class.java).none { it.nameWithScope == "net.minecraft.core.component.DataComponentType" }
        ) {
            "Unprovable custom DataComponentType has no lossless automatic Forge 1.20.1 NBT equivalent"
        }
        require(unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == "createDataComponents" }) {
            "DeferredRegister.createDataComponents has no Forge 1.20.1 equivalent"
        }
        // Unproven DataComponents.* constants (only CUSTOM_DATA, BLOCK_ENTITY_DATA, CUSTOM_NAME, DAMAGE have proven NBT paths)
        val allowedComponents = setOf("CUSTOM_DATA", "BLOCK_ENTITY_DATA", "CUSTOM_NAME", "DAMAGE")
        val hasDc = "net.minecraft.core.component.DataComponents" in imports ||
            unit.findAll(FieldAccessExpr::class.java).any { it.scope.toString() == "net.minecraft.core.component.DataComponents" }
        if (hasDc) {
            for (fa in unit.findAll(FieldAccessExpr::class.java)) {
                val sc = fa.scope.toString()
                if (sc == "DataComponents" || sc == "net.minecraft.core.component.DataComponents") {
                    require(fa.nameAsString in allowedComponents) {
                        "Unproven DataComponents.${fa.nameAsString} has no lossless automatic Forge 1.20.1 NBT equivalent"
                    }
                }
            }
        }
        // Unproven CustomPacketPayload / RegisterPayloadHandlersEvent
        require("net.minecraft.network.protocol.common.custom.CustomPacketPayload" !in imports &&
            "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent" !in imports
        ) {
            "CustomPacketPayload / RegisterPayloadHandlersEvent requires explicit SimpleChannel contract proof"
        }
        // Unproven AttachmentType
        require("net.neoforged.neoforge.attachment.AttachmentType" !in imports &&
            "net.neoforged.neoforge.attachment.AttachmentRegister" !in imports
        ) {
            "NeoForge AttachmentType has no lossless automatic Forge 1.20.1 Capability equivalent"
        }
        // Generic @Mixin target method existence verification against Forge 1.20.1 target-members TSV.
        val importBySimple = unit.imports.filter { !it.isStatic && !it.isAsterisk }
            .associate { it.name.identifier to it.nameAsString }
        val injectAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyVariable", "Overwrite")
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull {
                it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin"
            } ?: continue
            val targetExprs: List<Expression> = when (mixinAnn) {
                is SingleMemberAnnotationExpr -> listOf(mixinAnn.memberValue)
                is NormalAnnotationExpr -> mixinAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value?.let { listOf(it) }.orEmpty()
                else -> emptyList()
            }
            val resolvedTargets = mutableListOf<String>()
            for (expr in targetExprs) {
                if (expr is ClassExpr) {
                    val raw = expr.type.asString()
                    val fqn = if ('.' in raw) raw else importBySimple[raw]
                    if (fqn != null && fqn in targetOwners) resolvedTargets += fqn
                }
            }
            if (resolvedTargets.size != 1) continue
            val targetFqn = resolvedTargets.single()
            for (m in cls.methods) {
                for (ann in m.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (annSimple !in injectAnns) continue
                    val methodVal = (ann as? NormalAnnotationExpr)?.pairs
                        ?.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                    val targetMethod = methodVal.asString().trim()
                    if (!Regex("""^[A-Za-z_][A-Za-z0-9_]*$""").matches(targetMethod)) continue
                    require(hasTargetMethodInHierarchy(targetFqn, targetMethod)) {
                        "@Mixin target $targetFqn has no method '$targetMethod' in Forge 1.20.1"
                    }
                }
            }
        }
    }

    private fun classifyEventBus(method: MethodDeclaration, unit: CompilationUnit): String {
        if (method.parameters.size != 1) return "UNKNOWN"
        val pType = method.getParameter(0).type
        val resolvedFqn = if (symbols.resolved) {
            runCatching { pType.resolve().asReferenceType().qualifiedName }.getOrNull()
        } else null
        if (resolvedFqn != null) {
            if (resolvedFqn in eventBuses.modEvents) return "MOD"
            if (resolvedFqn in eventBuses.forgeEvents) return "FORGE"
        }
        val rawType = method.getParameter(0).typeAsString
        // 1. Check exact FQN or explicit import + nested suffix (e.g., `RegisterColorHandlersEvent.Block`).
        if (rawType in eventBuses.modEvents) return "MOD"
        if (rawType in eventBuses.forgeEvents) return "FORGE"
        val firstSeg = rawType.substringBefore('.')
        val tail = if ('.' in rawType) "." + rawType.substringAfter('.') else ""
        val importedOuter = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == firstSeg }?.nameAsString
        if (importedOuter != null) {
            val candidate = importedOuter + tail
            if (candidate in eventBuses.modEvents) return "MOD"
            if (candidate in eventBuses.forgeEvents) return "FORGE"
        }
        // 2. Fallback to unambiguous simple name ONLY (strictly refuse `ambiguousSimpleNames` like "Block").
        val simple = rawType.substringAfterLast('.')
        if (simple in eventBuses.ambiguousSimple) return "UNKNOWN"
        val inMod = simple in eventBuses.modBySimple || simple in MOD_BUS_EVENTS
        val inForge = simple in eventBuses.forgeBySimple || simple in FORGE_BUS_EVENTS
        return when {
            inMod && inForge -> "UNKNOWN"
            inMod -> "MOD"
            inForge -> "FORGE"
            else -> "UNKNOWN"
        }
    }

    private fun declaredTypeInScope(node: Node, varName: String): String? {
        var cur: Node? = node
        while (cur != null) {
            when (cur) {
                is MethodDeclaration -> {
                    cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it.typeAsString }
                    cur.body.orElse(null)?.findAll(VariableDeclarator::class.java)
                        ?.firstOrNull { it.nameAsString == varName }?.let { return it.typeAsString }
                }
                is ConstructorDeclaration -> {
                    cur.parameters.firstOrNull { it.nameAsString == varName }?.let { return it.typeAsString }
                    cur.body.findAll(VariableDeclarator::class.java)
                        .firstOrNull { it.nameAsString == varName }?.let { return it.typeAsString }
                }
                is TypeDeclaration<*> -> {
                    cur.fields.flatMap { it.variables }
                        .firstOrNull { it.nameAsString == varName }?.let { return it.typeAsString }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun impMatches(imp: com.github.javaparser.ast.ImportDeclaration, fqn: String): Boolean =
        imp.nameAsString == fqn

    private fun insertSafeImports(text: String, fqns: Set<String>): String {
        if (fqns.isEmpty()) return text
        val missing = fqns.filter { fqn ->
            !Regex("""(?m)^import\s+${Regex.escape(fqn)};""").containsMatchIn(text)
        }
        if (missing.isEmpty()) return text
        val block = missing.joinToString("\n") { "import $it;" } + "\n"
        val lastImport = Regex("""(?m)^import\s+[^\r\n]+;\r?\n""").findAll(text).lastOrNull()
        if (lastImport != null) {
            return text.substring(0, lastImport.range.last + 1) + block + text.substring(lastImport.range.last + 1)
        }
        val pkgMatch = Regex("""(?m)^package\s+[^\r\n]+;\r?\n""").find(text)
        if (pkgMatch != null) {
            return text.substring(0, pkgMatch.range.last + 1) + "\n" + block + text.substring(pkgMatch.range.last + 1)
        }
        return block + "\n" + text
    }

    private fun computeLineStarts(text: String): List<Int> {
        val starts = mutableListOf(0)
        for (i in text.indices) {
            if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) starts += i + 1
        }
        return starts
    }

    companion object {
        private val VERIFIED_VANILLA_GUI_OVERLAYS = setOf(
            "AIR_LEVEL", "ARMOR_LEVEL", "BOSS_EVENT_PROGRESS", "CHAT_PANEL",
            "CROSSHAIR", "DEBUG_TEXT", "EXPERIENCE_BAR", "FOOD_LEVEL",
            "FROSTBITE", "HELMET", "HOTBAR", "ITEM_NAME",
            "JUMP_BAR", "MOUNT_HEALTH", "PLAYER_HEALTH", "PLAYER_LIST",
            "PORTAL", "POTION_ICONS", "SCOREBOARD", "SPYGLASS",
            "SUBTITLES", "TITLE_TEXT", "VIGNETTE"
        )
        private val MOD_BUS_EVENTS = setOf(
            "FMLCommonSetupEvent", "FMLClientSetupEvent", "FMLDedicatedServerSetupEvent",
            "RegisterEvent", "BuildCreativeModeTabContentsEvent", "EntityAttributeCreationEvent",
            "RegisterColorHandlersEvent", "EntityRenderersEvent", "InterModEnqueueEvent",
            "InterModProcessEvent", "ModConfigEvent", "GatherDataEvent"
        )
        private val FORGE_BUS_EVENTS = setOf(
            "ServerStartingEvent", "ServerStartedEvent", "ServerStoppingEvent", "ServerStoppedEvent",
            "RegisterCommandsEvent", "CommandEvent", "PlayerLoggedInEvent", "PlayerLoggedOutEvent",
            "ItemCraftedEvent", "AdvancementEarnEvent", "RightClickBlock", "RightClickItem",
            "EntityInteract", "ItemTooltipEvent", "BreakEvent", "Open", "Close",
            "LivingDeathEvent", "LivingHurtEvent", "LivingDamageEvent", "TickEvent"
        )
    }
}
