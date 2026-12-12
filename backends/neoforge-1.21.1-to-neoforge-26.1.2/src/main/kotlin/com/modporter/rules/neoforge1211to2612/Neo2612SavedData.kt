package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * NeoForge 1.21.1 saved data (SavedData.java:15-61, DimensionDataStorage.java:26-142) on 26.1.2 SavedDataStorage
 * (SavedDataStorage.java:41-256) and SavedDataType (SavedDataType.java:10-13).
 *
 * 1.21.1 data wrote its compound with `save(CompoundTag, HolderLookup.Provider)` and was read by a `SavedData.Factory`
 * (constructor, deserializer, data fix type) under a name, as `<1.21.1 dimension folder>/data/<name>.dat`. 26.1.2 data is
 * a codec value of a SavedDataType whose id names `<26.1.2 dimension folder>/data/<namespace>/<path>.dat`.
 *
 * Exact transport (generated `LegacySavedData`, `LegacySavedDataStorage` and the `LegacySavedDataFileMixin` mixin):
 * - a project class that `extends SavedData` extends `LegacySavedData`, which declares the 1.21.1 abstract
 *   `save(CompoundTag, HolderLookup.Provider)`, so its `@Override` and callers keep their meaning. A static helper invoking
 *   this method on a generic parameter can add `LegacyPersistentData` to its bound when all source calls pass project data;
 * - `SavedData.Factory` is the generated record with the 1.21.1 components (api-types.json);
 * - `DimensionDataStorage` is the 26.1.2 SavedDataStorage (api-types.json), and its `computeIfAbsent(factory, name)`,
 *   `get(factory, name)` and `set(name, data)` run the 1.21.1 bodies through `LegacySavedDataStorage` with the receiver
 *   and arguments evaluated in source order. The name keys a SavedDataType whose codec calls the 1.21.1 save and
 *   deserializer with the storage's registries, and the generated mixin resolves its file to the 1.21.1 file, so an
 *   existing world reads and writes the same file with the same NBT layout (`data` + `DataVersion`). A 1.21.1 data fix
 *   type keeps its constant when 26.1.2 declares it (target-members-26.1.2.tsv.gz); 26.1.2 fixes the file with it from
 *   the recorded version, as both versions do.
 *
 * Project map data (a project class extending 1.21.1 MapItemSavedData, lead item 2) keeps the 26.1.2 MapItemSavedData as its
 * superclass and implements the generated `LegacyPersistentData` with its own 1.21.1 `save`, so the storage above keeps its
 * 1.21.1 file. Its `super.save(tag, registries)` and the static `MapItemSavedData.load(tag, registries)` run the 1.21.1
 * bodies through the generated `LegacyMapItemSavedData`: the same keys, 26.1.2 value forms plus a data version on write, and
 * on read 1.21.1 data (no version) fixed with the vanilla SAVED_DATA_MAP_DATA fixer from 3955 and read with the 1.21.1 rules.
 *
 * Everything else fails closed: other DimensionDataStorage members and constructors, method references to them, project
 * data extending another vanilla SavedData subclass (raids: its 26.1.2 form is a codec) or map data without its own save,
 * and calls of the removed `SavedData#save(File, Provider)` or of `save(CompoundTag, Provider)` through a vanilla SavedData
 * type other than a map data subclass's own super call.
 */
internal class Neo2612SavedData(private val mixins: Neo2612GeneratedMixins, private val units: List<CompilationUnit>) {
    private val users = mutableSetOf<Path>()
    private val mapUsers = mutableSetOf<Path>()
    private val backupUsers = mutableSetOf<Path>()
    private val notes = mutableMapOf<Path, MutableSet<ReportNote>>()
    private val detectedBackups by lazy { collectBackupSaves() }
    private val projectTypes by lazy {
        units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java) }
            .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
    }

    fun notes(project: Path): List<ReportNote> = notes[key(project)].orEmpty().toList()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val text = unit.toString()
        if (!text.contains("SavedData") && !text.contains("DimensionDataStorage")) return
        val base = lazy { "${packageName(project)}.LegacySavedData" }
        val bounded = mutableSetOf<TypeParameter>()
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for (extended in declaration.extendedTypes) {
                if (declaration.isInterface) continue
                val parent = runCatching { extended.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
                if (parent.qualifiedName == SAVED_DATA) {
                    use(project)
                    actions += extended to { extended.replace(StaticJavaParser.parseClassOrInterfaceType(base.value)) }
                    planBackupSave(project, declaration, types, actions)
                } else if (parent.qualifiedName == MAP_DATA) {
                    require(declaration.methods.any { it.nameAsString == "save" && it.parameters.size == 2 && !it.isStatic &&
                        runCatching { it.getParameter(0).type.resolve().describe() }.getOrNull() == COMPOUND }) {
                        "$CHANGED: project map data ${declaration.nameAsString} inherits the 1.21.1 MapItemSavedData#save (MapItemSavedData.java:158), " +
                            "which 26.1.2 replaced with MapItemSavedData.CODEC; it needs its own save(CompoundTag, Provider) to keep its 1.21.1 file"
                    }
                    use(project)
                    mapUsers.add(key(project))
                    mapNote(project, unit, declaration)
                    actions += declaration to { declaration.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("${packageName(project)}.LegacyPersistentData")) }
                } else if (platform(parent.qualifiedName) && isA(parent, SAVED_DATA)) {
                    throw IllegalArgumentException("$CHANGED: project data ${declaration.nameAsString} extends the vanilla saved data " +
                        "${parent.qualifiedName}, whose 26.1.2 form is a codec-based SavedDataType value: ${declaration.nameAsString} extends $extended")
                }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != "Factory") continue
            val qualified = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (qualified == FACTORY) use(project)
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString !in setOf("Factory", "DimensionDataStorage")) continue
            val owner = runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            require(owner != STORAGE) { "$CHANGED: a project-built 1.21.1 DimensionDataStorage has no 26.1.2 counterpart (SavedDataStorage.java:58 needs its level): $creation" }
            if (owner == FACTORY && creation.arguments.size == 3) fixType(creation.getArgument(2), creation)
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name !in CALL_NAMES) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            if (owner == MAP_DATA && name in setOf("save", "load") && call.arguments.size == 2) {
                val helper = "${packageName(project)}.LegacyMapItemSavedData"
                if (name == "load") {
                    require(call.scope.orElse(null)?.toString() in setOf("MapItemSavedData", MAP_DATA)) { "Static MapItemSavedData#load needs a type receiver: $call" }
                    mapUsers.add(key(project))
                    actions += call to { call.setScope(StaticJavaParser.parseExpression(helper)) }
                } else {
                    require(call.scope.orElse(null) is SuperExpr) {
                        "$CHANGED: 26.1.2 MapItemSavedData (a codec, MapItemSavedData.java:49-62) has no save; only a project map data class's own " +
                            "super.save(tag, registries) keeps the 1.21.1 body: $call"
                    }
                    mapUsers.add(key(project))
                    actions += call to { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "save", NodeList(ThisExpr(), call.getArgument(0), call.getArgument(1)))) }
                }
                continue
            }
            if (owner == SAVED_DATA && name == "save") {
                val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                if (parameters == listOf(COMPOUND, PROVIDER)) {
                    val bound = projectSaveBound(call, types)
                    if (bound != null) {
                        if (bounded.add(bound)) actions += bound to {
                            bound.typeBound.add(StaticJavaParser.parseClassOrInterfaceType("${packageName(project)}.LegacyPersistentData"))
                        }
                        continue
                    }
                }
                throw IllegalArgumentException("$CHANGED: 26.1.2 SavedData (SavedData.java:3-17) has no save method; only a project data class keeps the " +
                    "1.21.1 save(CompoundTag, Provider) through LegacySavedData: $call")
            }
            if (owner != STORAGE) continue
            val scope = call.scope.orElseThrow { IllegalArgumentException("An implicit DimensionDataStorage receiver needs explicit transport: $call") }
            val helper = "${packageName(project)}.LegacySavedDataStorage"
            when {
                name in setOf("computeIfAbsent", "get") && call.arguments.size == 2 -> {
                    use(project)
                    note(project, unit, call, call.getArgument(1))
                    actions += call to { staticCall(call, helper, name) }
                }
                name == "set" && call.arguments.size == 2 -> {
                    val data = runCatching { Neo2612Resolution.type(call.getArgument(1), types) }.getOrNull()
                        ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                    require(data != null && !platform(data.qualifiedName) && isA(data, SAVED_DATA)) {
                        "$CHANGED: only project data (a LegacySavedData) can be stored under a 1.21.1 name: $call"
                    }
                    use(project)
                    note(project, unit, call, call.getArgument(0))
                    actions += call to { staticCall(call, helper, name) }
                }
                else -> throw IllegalArgumentException("$CHANGED: 1.21.1 DimensionDataStorage#$name has no 26.1.2 counterpart in this transport: $call")
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in CALL_NAMES) continue
            val owner = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            require(owner != STORAGE && !(owner == SAVED_DATA && reference.identifier == "save")) {
                "$CHANGED: a method reference to 1.21.1 saved data storage needs explicit transport: $reference"
            }
        }
    }

    /** Keep SavedData as the first bound (and erasure) while exposing the project's migrated writer. */
    private fun projectSaveBound(call: MethodCallExpr, types: TypeSolver): TypeParameter? {
        val receiver = call.scope.orElse(null) as? NameExpr ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (!method.isStatic || !method.type.isVoidType) return null
        val variable = runCatching { Neo2612Resolution.type(receiver, types) }.getOrNull()?.takeIf { it.isTypeVariable }?.asTypeParameter()
            ?: return null
        if (!variable.declaredOnMethod() || !runCatching { receiver.resolve().isParameter }.getOrDefault(false)) return null
        val bound = method.typeParameters.singleOrNull { it.nameAsString == variable.name } ?: return null
        val base = bound.typeBound.singleOrNull() ?: return null
        if (runCatching { base.resolve().describe() }.getOrNull() != SAVED_DATA) return null
        val index = method.parameters.indexOfFirst { it.nameAsString == receiver.nameAsString && it.type.asString() == bound.nameAsString }
        if (index < 0 || method.parameters.any { it.isVarArgs } || method.parameters.withIndex().any { (position, parameter) ->
                position != index && parameter.type.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == bound.nameAsString }
            }) return null
        if (method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == receiver.nameAsString }) return null

        val target = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return null
        var found = false
        for (unit in units) {
            if (unit.findAll(MethodReferenceExpr::class.java).any { reference ->
                    reference.identifier == method.nameAsString &&
                        runCatching { reference.resolve().qualifiedSignature }.getOrNull().let { it == null || it == target }
                }) return null
            for (caller in unit.findAll(MethodCallExpr::class.java)) {
                if (caller.nameAsString != method.nameAsString || caller.arguments.size != method.parameters.size) continue
                val resolved = runCatching { Neo2612Resolution.method(caller, types).qualifiedSignature }.getOrNull() ?: return null
                if (resolved != target) continue
                if (caller.typeArguments.isPresent || !portedSavedData(caller.getArgument(index), types)) return null
                found = true
            }
        }
        return bound.takeIf { found }
    }

    private fun portedSavedData(argument: Expression, types: TypeSolver): Boolean = runCatching {
        val data = Neo2612Resolution.type(argument, types).asReferenceType().typeDeclaration.orElseThrow()
        data.qualifiedName in projectTypes && isA(data, SAVED_DATA) && data.allAncestors.all { ancestor ->
            if (ancestor.qualifiedName == SAVED_DATA || ancestor.qualifiedName in projectTypes) true
            else ancestor.typeDeclaration.map { !isA(it, SAVED_DATA) }.orElse(false)
        }
    }.getOrDefault(false)

    fun generated(project: Path): Map<Path, String> {
        if (key(project) !in users) return emptyMap()
        val pkg = packageName(project)
        val folder = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        val output = linkedMapOf(
            folder.resolve("LegacySavedData.java") to template("LegacySavedData").replace("@PACKAGE@", pkg),
            folder.resolve("LegacyPersistentData.java") to template("LegacyPersistentData").replace("@PACKAGE@", pkg),
            folder.resolve("LegacySavedDataStorage.java") to template("LegacySavedDataStorage").replace("@PACKAGE@", pkg)
                .replace("@MODID@", Neo2612Datagen().modId(project)))
        if (key(project) in mapUsers) output[folder.resolve("LegacyMapItemSavedData.java")] = template("LegacyMapItemSavedData").replace("@PACKAGE@", pkg)
        return output
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) {
        "Missing saved data template $name"
    }.bufferedReader().use { it.readText() }

    private fun collectBackupSaves(): Map<String, Set<String>> {
        val idsByOwner = mutableMapOf<String, MutableSet<String>>()
        for (unit in units) {
            for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (declaration.isInterface) continue
                val fqn = declaration.fullyQualifiedName.orElse(null) ?: continue
                val method = declaration.getMethodsByName("save").singleOrNull { candidate ->
                    candidate.parameters.size == 2 &&
                        runCatching { candidate.parameters.map { it.type.resolve().describe() } == listOf("java.io.File", PROVIDER) }.getOrDefault(false)
                } ?: continue
                val body = method.body.orElse(null) ?: continue
                val callsBackupHelper = body.findAll(MethodCallExpr::class.java).any { call ->
                    call.nameAsString == "saveWithDatOld" || call.nameAsString.contains("DatOld", ignoreCase = true) ||
                        (call.nameAsString == "safeReplaceFile" && call.arguments.any { arg ->
                            arg.findAll(StringLiteralExpr::class.java).any { it.asString().endsWith(".dat_old") }
                        })
                }
                if (!callsBackupHelper) continue
                val constants = declaration.fields.filter { it.isStatic }.flatMap { it.variables }.mapNotNull { v ->
                    (v.initializer.orElse(null) as? StringLiteralExpr)?.asString()?.let { v.nameAsString to it }
                }.toMap()
                val ids = mutableSetOf<String>()
                for (call in declaration.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "computeIfAbsent" || call.arguments.size != 2) continue
                    val arg = call.getArgument(1)
                    when (arg) {
                        is StringLiteralExpr -> ids += arg.asString()
                        is NameExpr -> constants[arg.nameAsString]?.let { ids += it }
                    }
                }
                for (otherUnit in units) {
                    if (ids.isNotEmpty()) break
                    for (call in otherUnit.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString != "computeIfAbsent" || call.arguments.size != 2) continue
                        val callType = runCatching { call.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                        if (callType != fqn) continue
                        val arg = call.getArgument(1)
                        if (arg is StringLiteralExpr) ids += arg.asString()
                    }
                }
                if (ids.isNotEmpty()) idsByOwner[fqn] = ids
            }
        }
        return idsByOwner
    }

    private fun planBackupSave(project: Path, declaration: ClassOrInterfaceDeclaration, types: TypeSolver,
                               actions: MutableList<Pair<Node, () -> Unit>>) {
        val fqn = declaration.fullyQualifiedName.orElse(null) ?: return
        val ids = detectedBackups[fqn] ?: return
        val method = declaration.getMethodsByName("save").singleOrNull { candidate ->
            candidate.parameters.size == 2 &&
                runCatching { candidate.parameters.map { it.type.resolve().describe() } == listOf("java.io.File", PROVIDER) }.getOrDefault(false)
        } ?: return
        if (backupUsers.add(key(project))) {
            val allIds = detectedBackups.values.flatten().distinct().sorted().joinToString(", ") { "\"$it\"" }
            val source = template("LegacySavedDataBackupMixin")
                .replace("@HELPER@", "${packageName(project)}.LegacySavedDataStorage")
                .replace("@BACKUP_IDS@", allIds)
            mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacySavedDataBackupMixin", source,
                "net.minecraft.world.level.storage.SavedDataStorage", "net/minecraft/world/level/storage/SavedDataStorage.java",
                STORAGE_SHA256, family = "legacy saved-data backups"))
        }
        actions += method to { method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
    }

    /** The first use in [project] registers the generated file mixin. */
    private fun use(project: Path) {
        if (!users.add(key(project))) return
        val source = template("LegacySavedDataFileMixin").replace("@HELPER@", "${packageName(project)}.LegacySavedDataStorage")
        mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacySavedDataFileMixin", source, "net.minecraft.world.level.storage.SavedDataStorage",
            "net/minecraft/world/level/storage/SavedDataStorage.java", STORAGE_SHA256, family = "1.21.1 saved data"))
    }

    /** `storage.m(a, b)` becomes `Helper.m(storage, a, b)`: receiver and arguments keep their source order. */
    private fun staticCall(call: MethodCallExpr, helper: String, name: String) {
        val receiver = call.scope.orElseThrow()
        val arguments = NodeList<Expression>(receiver)
        call.arguments.toList().forEach { arguments.add(it) }
        call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), name, arguments))
    }

    private fun fixType(argument: Expression, creation: ObjectCreationExpr) {
        if (argument is NullLiteralExpr) return
        val field = runCatching { (argument as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }
            .getOrNull()?.takeIf {
                // JavaParser exposes enum members as enum constants with the source
                // solver and can expose them as static fields with bytecode solvers.
                when {
                    it.isEnumConstant -> it.asEnumConstant().type.describe() == DATA_FIX_TYPES
                    it.isField -> it.asField().isStatic && it.asField().declaringType().qualifiedName == DATA_FIX_TYPES
                    else -> false
                }
            }
        require(field != null && Neo2612AccessTransformers.targetMembers('F', DATA_FIX_TYPES, field.name).isNotEmpty()) {
            "$CHANGED: a 1.21.1 saved data fix type needs a DataFixTypes constant that 26.1.2 declares (target-members-26.1.2.tsv.gz): $creation"
        }
    }

    private fun note(project: Path, unit: CompilationUnit, call: MethodCallExpr, name: Expression) {
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            unit.types.firstOrNull { it.isAncestorOf(call) }?.fullyQualifiedName?.orElse(null) ?: "?"
        }
        val line = call.begin.map { it.line }.orElse(0)
        notes.getOrPut(key(project)) { linkedSetOf() } += ReportNote(SECTION, "`$file:$line` `${call.toString().replace(Regex("\\s+"), " ")}`: " +
            "keeps the 1.21.1 file `<1.21.1 dimension folder>/data/<$name>.dat` (DimensionDataStorage.java:39-41; overworld `<world>/data`, " +
            "nether `DIM-1/data`, end `DIM1/data`, other dimensions `dimensions/<namespace>/<path>/data`) and its `data`/`DataVersion` " +
            "layout through LegacySavedDataStorage and LegacySavedDataFileMixin; a deserializer returning null is logged as a 26.1.2 saved data " +
            "parse error (SavedDataStorage.java:100-104) where 1.21.1 returned no data silently (platform change, lead decision 5)")
    }

    private fun mapNote(project: Path, unit: CompilationUnit, declaration: ClassOrInterfaceDeclaration) {
        notes.getOrPut(key(project)) { linkedSetOf() } += ReportNote(SECTION, "`${declaration.fullyQualifiedName.orElse(declaration.nameAsString)}`: project map data " +
            "keeps its 1.21.1 file and keys through LegacyMapItemSavedData; the port adds `modporter:data_version` to the compound it writes and writes " +
            "banner names as 26.1.2 NBT text components (1.21.1: JSON strings); a compound without the version is 1.21.1 data, fixed with the vanilla " +
            "SAVED_DATA_MAP_DATA fixer from 3955 (as 26.1.2 fixes vanilla map files) and read with the 1.21.1 MapItemSavedData#load rules")
    }

    private fun packageName(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.saveddata"

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    private fun platform(name: String) = name.startsWith("net.minecraft.") || name.startsWith("net.neoforged.")

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    companion object {
        private const val SAVED_DATA = "net.minecraft.world.level.saveddata.SavedData"
        private const val MAP_DATA = "net.minecraft.world.level.saveddata.maps.MapItemSavedData"
        private const val COMPOUND = "net.minecraft.nbt.CompoundTag"
        private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        private const val FACTORY = "net.minecraft.world.level.saveddata.SavedData.Factory"
        private const val STORAGE = "net.minecraft.world.level.storage.DimensionDataStorage"
        private const val DATA_FIX_TYPES = "net.minecraft.util.datafix.DataFixTypes"
        private const val SECTION = "1.21.1 saved data files"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/world/level/storage/SavedDataStorage.java */
        private const val STORAGE_SHA256 = "9c954a5ba6f4cfa06ced123f96b77e8d91cecd223139001479c30165714c6de1"
        private const val CHANGED = "1.21.1 SavedData.Factory and DimensionDataStorage (SavedData.java:54, DimensionDataStorage.java:43-82) became 26.1.2 " +
            "SavedDataType values (SavedDataType.java:10-13) of SavedDataStorage (SavedDataStorage.java:74-116)"
        private val CALL_NAMES = setOf("computeIfAbsent", "get", "set", "save", "load", "readTagFromDisk")

        /** Source APIs this family migrates, for the per-file symbol gate. */
        val names = listOf(SAVED_DATA, STORAGE, "net.minecraft.world.level.saveddata.maps.MapItemSavedData")
    }
}
