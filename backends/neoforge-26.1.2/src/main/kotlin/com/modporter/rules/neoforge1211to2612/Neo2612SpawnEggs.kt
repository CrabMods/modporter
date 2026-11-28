package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * 1.21.1 spawn eggs on 26.1.2 (vanilla 26.1.2 SpawnEggItem(Properties) names its entity type in the ENTITY_DATA
 * component and has no colours; NeoForge 26.1.2 has no DeferredSpawnEggItem):
 * - `DeferredSpawnEggItem` (every type use, construction and subclass) becomes the generated LegacySpawnEggItem with the
 *   same constructor (LegacySpawnEggItem.java.template), and `new SpawnEggItem(type, background, highlight, properties)`
 *   constructs it with the type evaluated once at construction, as 1.21.1 did.
 * - Colours: 1.21.1 NeoForge DeferredSpawnEggItem (ColorRegisterHandler, EventPriority.HIGHEST) and vanilla ItemColors
 *   (for SpawnEggItem.eggs()) registered `FastColor.ARGB32.opaque(egg.getColor(layer))` before any mod colour handler;
 *   the generated item tint (Neo2612ItemVisuals) returns `ARGB.opaque(egg.getColor(layer))` for the egg unless this mod
 *   registered its own colour for it.
 * - Models: the 1.21.1 `minecraft:item/template_spawn_egg` parent becomes item/generated with byte copies of its two
 *   textures in the mod's namespace (Neo2612VanillaResources, LegacyItemModelProvider).
 * A 1.21.1 subclass replacing DeferredSpawnEggItem#getDefaultType, or a SpawnEggItem subclass passing colours to super,
 * has no 26.1.2 counterpart and fails closed.
 */
class Neo2612SpawnEggs {
    private companion object {
        const val DEFERRED = "net.neoforged.neoforge.common.DeferredSpawnEggItem"
        const val VANILLA = "net.minecraft.world.item.SpawnEggItem"
        const val BUILDER = "com.tterrag.registrate.builders.EntityBuilder"
    }
    private var owner: String? = null
    /** The project builds 1.21.1 spawn eggs (LegacySpawnEggItem) / looks eggs up by entity type (LegacySpawnEggs). */
    private var egg = false
    private var lookup = false
    private val assetOwners = linkedSetOf<Neo2612GeneratedMixins.Owner>()

    /** A non-main mod calling the library's old colored spawn egg API owns its own texture IDs. */
    internal fun observeLibraryUse(project: Path, unit: CompilationUnit, types: TypeSolver) {
        if (!ClientContracts.isLibrary(project)) return
        val use = unit.findAll(MethodCallExpr::class.java).firstOrNull { call ->
            if (call.nameAsString !in setOf("spawnEgg", "defaultSpawnEgg") || call.arguments.size != 2) return@firstOrNull false
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                ?: Neo2612Resolution.methodOnErasure(call, types) ?: return@firstOrNull false
            method.declaringType().qualifiedName == BUILDER && method.numberOfParams == 2 &&
                (0..1).all { method.getParam(it).type.describe() == "int" }
        } ?: return
        val base = project.toAbsolutePath().normalize()
        val file = unit.storage.orElseThrow().path.toAbsolutePath().normalize()
        require(file.startsWith(base)) { "Library spawn egg use is outside its project: $file" }
        val relative = base.relativize(file)
        require(relative.nameCount >= 4 && relative.getName(0).toString() == "src" && relative.getName(2).toString() == "java") {
            "Cannot identify the owning source set of library spawn egg $use in $file"
        }
        val sourceSet = relative.getName(1).toString()
        if (sourceSet == "main") return
        val owner = requireNotNull(Neo2612ModMetadata.sourceSetOwner(project, sourceSet)) {
            "Source set $sourceSet has no single mod to own the library spawn egg $use"
        }
        require(Neo2612ModMetadata.namespaceOwner(project, owner.modId) == owner) {
            "Library spawn egg namespace ${owner.modId} has ambiguous source-set ownership"
        }
        assetOwners += owner
    }

    internal fun libraryAssetOwners(): Set<Neo2612GeneratedMixins.Owner> = if (egg) assetOwners.toSet() else emptySet()

    private fun item(project: Path): String {
        val id = Neo2612ModMetadata.modIdOrNull(project) ?: requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Spawn eggs need a literal owning mod_id (or a library rootProject.name) for their generated item class"
        }
        require(owner == null || owner == id)
        owner = id
        return "com.modporter.generated.$id.v2612.item.LegacySpawnEggItem"
    }

    private fun qualified(type: ClassOrInterfaceType) = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    internal fun plan(project: Path, unit: CompilationUnit, visuals: Neo2612ItemVisuals?): List<() -> Unit> {
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "DeferredSpawnEggItem" && qualified(it) == DEFERRED }
        val creations = unit.findAll(ObjectCreationExpr::class.java)
            .filter { it.type.nameAsString == "SpawnEggItem" && it.arguments.size == 4 && qualified(it.type) == VANILLA }
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val ancestors = runCatching { declaration.resolve().allAncestors.map { it.qualifiedName } }.getOrNull() ?: continue
            if (DEFERRED in ancestors) require(declaration.methods.none { it.nameAsString == "getDefaultType" && it.parameters.isEmpty() }) {
                "${declaration.nameAsString} replaces 1.21.1 DeferredSpawnEggItem#getDefaultType, which 26.1.2 spawn eggs no longer consult (SpawnEggItem.getType reads ENTITY_DATA)"
            } else if (VANILLA in ancestors) require(declaration.constructors.flatMap { it.findAll(ExplicitConstructorInvocationStmt::class.java) }
                    .none { !it.isThis && it.arguments.size == 4 }) {
                "${declaration.nameAsString} passes 1.21.1 spawn egg colours to SpawnEggItem(type, background, highlight, properties), which 26.1.2 removed; its subclass needs the generated egg base"
            }
        }
        require(creations.none { it.anonymousClassBody.isPresent }) { "Anonymous 1.21.1 SpawnEggItem subclass needs the generated egg base: ${creations.first { it.anonymousClassBody.isPresent }}" }
        // 1.21.1 SpawnEggItem.byId(type) answered the type's egg or null; 26.1.2 answers Optional<Holder<Item>> (LegacySpawnEggs).
        val lookups = unit.findAll(MethodCallExpr::class.java).filter { call -> call.nameAsString == "byId" && call.arguments.size == 1 &&
            runCatching { call.resolve().let { it.isStatic && it.declaringType().qualifiedName == VANILLA } }.getOrDefault(false) }
        val lookupActions = if (lookups.isEmpty()) emptyList() else {
            val pkg = item(project).substringBeforeLast('.')
            lookup = true
            lookups.map { call -> { call.replace(MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacySpawnEggs"), "byId", NodeList(call.getArgument(0).clone()))); Unit } }
        }
        if (types.isEmpty() && creations.isEmpty()) return lookupActions
        val item = item(project)
        if (Neo2612ModMetadata.modIdOrNull(project) != null) visuals?.spawnEggs(project, item)
        val imports = unit.imports.filter { it.nameAsString == DEFERRED }
        egg = true
        return lookupActions + listOf {
            fun rename(type: ClassOrInterfaceType) {
                type.setScope(StaticJavaParser.parseClassOrInterfaceType(item.substringBeforeLast('.')))
                type.setName(item.substringAfterLast('.'))
            }
            // The lexical printer observes a renamed outermost type, but not a type argument or a variable's (possibly
            // field-shared) type: those owners are replaced as a whole by a renamed copy.
            val owners = java.util.IdentityHashMap<com.github.javaparser.ast.type.Type, MutableList<ClassOrInterfaceType>>()
            for (type in types) {
                var outer: com.github.javaparser.ast.type.Type = type
                while (outer.parentNode.orElse(null) is com.github.javaparser.ast.type.Type) outer = outer.parentNode.get() as com.github.javaparser.ast.type.Type
                owners.getOrPut(outer) { mutableListOf() } += type
            }
            for ((outer, renamed) in owners) {
                val variable = outer.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
                if (variable == null && renamed.singleOrNull() === outer) { rename(outer as ClassOrInterfaceType); continue }
                val all = outer.findAll(ClassOrInterfaceType::class.java)
                val copy = outer.clone()
                val copies = copy.findAll(ClassOrInterfaceType::class.java)
                renamed.forEach { original -> rename(copies[all.indexOfFirst { it === original }]) }
                if (variable != null) variable.setType(copy) else outer.replace(copy)
            }
            creations.forEach { creation ->
                creation.setArgument(0, MethodCallExpr(StaticJavaParser.parseExpression(item), "constructed", NodeList(creation.getArgument(0).clone())))
                rename(creation.type)
            }
            imports.forEach { it.remove() }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        val id = owner ?: return emptyMap()
        val pkg = "com.modporter.generated.$id.v2612.item"
        fun text(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
        val folder = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        return (if (egg) mapOf(folder.resolve("LegacySpawnEggItem.java") to text("LegacySpawnEggItem")) else emptyMap()) +
            (if (lookup) mapOf(folder.resolve("LegacySpawnEggs.java") to text("LegacySpawnEggs")) else emptyMap())
    }
}
