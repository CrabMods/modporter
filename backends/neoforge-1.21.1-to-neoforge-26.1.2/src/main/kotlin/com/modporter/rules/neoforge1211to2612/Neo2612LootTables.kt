package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * RandomizableContainer's 1.21.1 compound methods, not the new ValueInput defaults: an absent/wrong-typed table
 * leaves existing state untouched; only a LongTag is a seed. The new loader clears state and accepts other numbers.
 * Source RandomizableContainer.java sha256: 1491e695bbc27914168ac7dc136fff8791352915618be5ed076b63688a601475.
 */
internal class Neo2612LootTables(private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver,
                                 private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins()) {
    private val owner = "net.minecraft.world.RandomizableContainer"
    private val tag = "net.minecraft.nbt.CompoundTag"
    private val names = setOf("tryLoadLootTable", "trySaveLootTable")
    private val pkg get() = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.storage"
    private var used = false
    private var blockEntityProviderUsed = false
    private var checked = false
    private val blockLootProvider = "net.minecraft.data.loot.BlockLootSubProvider"
    private val lootContextParamSets = "net.minecraft.world.level.storage.loot.parameters.LootContextParamSets"
    private val lootContextMixinDescriptors = mapOf(
        "register(Ljava/lang/String;Ljava/util/function/Consumer;)Lnet/minecraft/world/level/storage/loot/parameters/LootContextParamSet;" to
            "register(Ljava/lang/String;Ljava/util/function/Consumer;)Lnet/minecraft/util/context/ContextKeySet;",
        "Lnet/minecraft/resources/ResourceLocation;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;" to
            "Lnet/minecraft/resources/Identifier;withDefaultNamespace(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;"
    )
    private val legacyLootContextMixins by lazy {
        units.filter { unit ->
            unit.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
                val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: return@any false
                val target = mixin.findAll(ClassExpr::class.java).singleOrNull()
                    ?.type?.let { runCatching { it.resolve().describe() }.getOrNull() }
                if (target != lootContextParamSets) return@any false
                val literals = type.findAll(StringLiteralExpr::class.java).map { it.asString() }.toSet()
                lootContextMixinDescriptors.keys.all { it in literals }
            }
        }
    }
    private val lootContextRegisterInvokers by lazy {
        units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.flatMap { type ->
            val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: return@flatMap emptyList()
            val target = mixin.findAll(ClassExpr::class.java).singleOrNull()
                ?.type?.let { runCatching { it.resolve().describe() }.getOrNull() }
            if (target != lootContextParamSets) return@flatMap emptyList()
            val ownerName = type.fullyQualifiedName.orElse(null) ?: return@flatMap emptyList()
            type.methods.mapNotNull { method ->
                val invoker = method.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" }
                    ?: return@mapNotNull null
                val targetName = (invoker as? SingleMemberAnnotationExpr)?.memberValue
                    ?.let { (it as? StringLiteralExpr)?.asString() }
                    ?: method.nameAsString.removePrefix("call").replaceFirstChar { it.lowercase() }
                if (targetName != "register") return@mapNotNull null
                ownerName to method.nameAsString
            }
        }.toSet()
    }
    private var legacyContextIdRegistered = false
    private val blockLootTools = mapOf("HAS_SILK_TOUCH" to "hasSilkTouch", "HAS_SHEARS_OR_SILK_TOUCH" to "hasShearsOrSilkTouch")
    private data class LootAccessor(val owner: String, val declaration: MethodDeclaration, val annotation: AnnotationExpr, val target: String)
    private val lootAccessors by lazy {
        units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java) }.flatMap { type ->
            val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: return@flatMap emptyList()
            val target = mixin.findAll(ClassExpr::class.java).singleOrNull()
            if (!type.isInterface || target?.type?.let { runCatching { it.resolve().describe() }.getOrNull() } != blockLootProvider) return@flatMap emptyList()
            val ownerName = type.fullyQualifiedName.orElseThrow()
            type.methods.mapNotNull { method ->
                val accessor = method.annotations.filterIsInstance<SingleMemberAnnotationExpr>().singleOrNull {
                    it.nameAsString.substringAfterLast('.') == "Accessor"
                } ?: return@mapNotNull null
                val field = (accessor.memberValue as? StringLiteralExpr)?.asString() ?: return@mapNotNull null
                val destination = blockLootTools[field] ?: return@mapNotNull null
                require(method.isStatic && method.parameters.isEmpty() &&
                    method.type.resolve().describe() == "net.minecraft.world.level.storage.loot.predicates.LootItemCondition.Builder" &&
                    method.body.orElseThrow().statements.singleOrNull()?.toString() == "throw new AssertionError();") {
                    "Block loot condition accessor does not match the original static builder field: $method"
                }
                LootAccessor(ownerName, method, accessor, destination)
            }
        }.groupBy { it.declaration.nameAsString }
    }
    private fun sourceMethod(method: com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration) =
        method.name in names && method.numberOfParams == 1 && method.getParam(0).type.describe() == tag &&
            (method.declaringType().qualifiedName == owner || method.declaringType().allAncestors.any { it.qualifiedName == owner })

    private fun overrides() {
        if (checked) return
        checked = true
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in names || method.parameters.size != 1 || method.isStatic) continue
            require(!sourceMethod(method.resolve())) { "Source loot-table override needs a virtual compound hook transport: $method" }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        bindBlockEntityProvider(unit, actions)
        bindBlockLootTools(unit, actions)
        migrateLegacyLootContextMixins(unit, actions)
        registerNamespacedLootContext(unit)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in names || call.arguments.size != 1) continue
            val method = Neo2612Resolution.method(call, types)
            if (!sourceMethod(method)) continue
            overrides()
            require(method.declaringType().qualifiedName == owner) { "Loot-table call does not bind the source default body: $call" }
            val scope = call.scope.orElse(null)
            val receiver = when (scope) {
                null, is SuperExpr -> {
                    require(scope !is SuperExpr || scope.typeName.isEmpty) { "Qualified super loot-table call needs its enclosing receiver: $call" }
                    require(generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .takeWhile { it !is ClassOrInterfaceDeclaration }.none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) {
                        "Implicit outer loot-table call inside an anonymous class needs a qualified receiver: $call"
                    }
                    val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve()
                    require(enclosing.qualifiedName == owner || enclosing.allAncestors.any { it.qualifiedName == owner }) {
                        "Implicit outer loot-table call needs a qualified receiver: $call"
                    }
                    ThisExpr()
                }
                else -> scope
            }
            used = true
            actions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyLootTables")); call.arguments.addFirst(receiver) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in names) continue
            require(!sourceMethod(reference.resolve())) { "Loot-table method reference needs captured-receiver transport: $reference" }
        }
        return actions
    }

    private fun migrateLegacyLootContextMixins(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        if (unit !in legacyLootContextMixins) return
        val fields = unit.findAll(StringLiteralExpr::class.java).filter { it.asString() in lootContextMixinDescriptors }
        require(fields.map { it.asString() }.toSet() == lootContextMixinDescriptors.keys) { "Legacy loot context mixin has an unknown ABI" }
        val replacements = fields.map { it to lootContextMixinDescriptors.getValue(it.asString()) }
        actions += { replacements.forEach { (literal, descriptor) -> literal.setValue(descriptor) } }
    }

    private fun registerNamespacedLootContext(unit: CompilationUnit) {
        if (legacyContextIdRegistered || legacyLootContextMixins.isNotEmpty() || lootContextRegisterInvokers.isEmpty()) return
        val hasNamespacedCall = unit.findAll(MethodCallExpr::class.java).any { call ->
            if (call.arguments.size != 2) return@any false
            val id = (call.getArgument(0) as? StringLiteralExpr)?.asString() ?: return@any false
            if (!id.contains(':')) return@any false
            val ownerName = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: return@any false
            (ownerName to call.nameAsString) in lootContextRegisterInvokers
        }
        if (!hasNamespacedCall) return
        legacyContextIdRegistered = true
        val name = "LegacyLootContextIdMixin"
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name, source,
            lootContextParamSets,
            "net/minecraft/world/level/storage/loot/parameters/LootContextParamSets.java",
            "cd087b3cd5a65f8e73bc6df72a745b14f1ba9901140e00d3179e7adc9c5be7c7",
            family = "legacy namespaced loot context identifier"))
    }

    private fun bindBlockLootTools(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        if (lootAccessors.isEmpty()) return
        for (accessor in lootAccessors.values.flatten().filter { it.declaration.findCompilationUnit().orElse(null) === unit }) {
            actions += {
                check(accessor.annotation.replace(StaticJavaParser.parseAnnotation(
                    "@org.spongepowered.asm.mixin.gen.Invoker(\"${accessor.target}\")"
                )))
                accessor.declaration.setStatic(false).setBody(null)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in lootAccessors }) {
            val resolved = Neo2612Resolution.method(call, types)
            val accessor = lootAccessors.getValue(call.nameAsString).singleOrNull { it.owner == resolved.declaringType().qualifiedName }
                ?: continue
            val sourceScope = call.scope.orElse(null)
            val sourceName = sourceScope?.toString()
            val simple = accessor.owner.substringAfterLast('.')
            val context = sourceScope?.let { JavaParserFactory.getContext(it, types) }
            val provider = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve()
            val anonymous = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .takeWhile { it !is ClassOrInterfaceDeclaration }.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }
            val instanceMethod = call.findAncestor(MethodDeclaration::class.java).map { !it.isStatic }.orElse(false)
            require(call.arguments.isEmpty() && sourceName != null && sourceName in setOf(simple, accessor.owner) &&
                context?.solveSymbol(sourceName.substringBefore('.'))?.isSolved == false && !anonymous && instanceMethod &&
                provider.allAncestors.any { it.qualifiedName == blockLootProvider }) {
                "The removed block loot field needs its enclosing BlockLootSubProvider receiver: $call"
            }
            actions += { call.setScope(StaticJavaParser.parseExpression("((${accessor.owner}) (Object) this)")) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in lootAccessors }) {
            require(lootAccessors.getValue(reference.identifier).none { it.owner == reference.resolve().declaringType().qualifiedName }) {
                "Block loot condition method reference needs a captured provider: $reference"
            }
        }
    }

    /** The target inline codec still constructs the block-entity getter with the source NBT contract. */
    private fun bindBlockEntityProvider(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val source = "net.minecraft.world.level.storage.loot.providers.nbt.ContextNbtProvider"
        if (unit.imports.none { it.nameAsString.startsWith(source) } && !unit.toString().contains(source)) return
        val singleImport = unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString == "$source.BLOCK_ENTITY" }
        fun bind(access: Expression, declaration: ResolvedValueDeclaration) {
            if (!declaration.isField || declaration.asField().declaringType().qualifiedName != source) return
            blockEntityProviderUsed = true
            actions += {
                check(access.replace(StaticJavaParser.parseExpression("$pkg.LegacyLootNbt.BLOCK_ENTITY")))
            }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "BLOCK_ENTITY" ||
                access.scope.toString() !in setOf(source, source.substringAfterLast('.'))) continue
            val declaration = access.resolve()
            if (!declaration.isField || declaration.asField().declaringType().qualifiedName != source) continue
            require(!JavaParserFactory.getContext(access.scope, types).solveSymbol(access.scope.toString().substringBefore('.')).isSolved) {
                "Block entity loot provider read through an evaluated receiver: $access"
            }
            bind(access, declaration)
        }
        if (singleImport.isNotEmpty() || unit.imports.any { it.isStatic && it.isAsterisk && it.nameAsString == source }) {
            for (name in unit.findAll(NameExpr::class.java).filter { it.nameAsString == "BLOCK_ENTITY" }) bind(name, name.resolve())
        }
        singleImport.forEach { imported -> actions += { imported.remove() } }
    }

    fun generated(): Map<Path, String> = buildMap {
        val source = listOfNotNull("LegacyLootTables".takeIf { used }, "LegacyLootNbt".takeIf { blockEntityProviderUsed })
        for (name in source) {
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
            put(project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java"), template)
        }
    }
}
