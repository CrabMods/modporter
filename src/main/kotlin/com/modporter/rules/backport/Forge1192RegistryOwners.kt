package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Migrate only explicitly imported, unshadowed and reviewed built-in registry fields. */
internal object Forge1192RegistryOwners : Pass {
    override val name = "Forge 1.19.2 built-in registry owners"
    override val order = 31
    private const val FIELD = "forge1192-registry-owner"
    private const val KEY = "forge1192-native-tag-key-owner"
    private const val TYPE_KEY = "forge1192-native-entity-type-key"
    private const val SCOPED_READ = "forge1192-lexical-registry-read"
    override val registeredRuleIds = setOf(FIELD, KEY, TYPE_KEY, SCOPED_READ, Forge1192WorldRegistryKeys.ID, Forge1192WorldRegistryKeys.LIVE, Forge1192RegistryIdentifiers.ID)
    private const val old = "net.minecraft.core.registries.BuiltInRegistries"
    private const val target = "net.minecraft.core.Registry"
    private const val oldSimple = "BuiltInRegistries"
    private const val newSimple = "Registry"
    // Verified 1.19.2 ABI: FLUID/ITEM are DefaultedRegistry, MOB_EFFECT/CUSTOM_STAT
    // and SOUND_EVENT remain Registry, all keep the exact original element type.
    private val supported = mapOf("CUSTOM_STAT" to "CUSTOM_STAT", "FLUID" to "FLUID", "ITEM" to "ITEM",
        "MOB_EFFECT" to "MOB_EFFECT", "SOUND_EVENT" to "SOUND_EVENT", "BLOCK" to "BLOCK",
        "PLACEMENT_MODIFIER_TYPE" to "PLACEMENT_MODIFIERS", "POS_RULE_TEST" to "POS_RULE_TEST")
    private val oldPattern = Regex("""\bBuiltInRegistries\b""")

    // Keep the original registry read before argument evaluation. Changing
    // this to EntityType.getKey(value) would move the read after value, and
    // ForgeRegistries has its own bootstrap order. In both SDKs a missing
    // entity type defaults to pig; a missing block entity type has no key.
    private data class Lookup(val receiver: String, val entry: String)
    private val lookups = mapOf(
        "ENTITY_TYPE" to Lookup("net.minecraft.world.entity.Entity", "net.minecraft.world.entity.EntityType"),
        "BLOCK_ENTITY_TYPE" to Lookup("net.minecraft.world.level.block.entity.BlockEntity", "net.minecraft.world.level.block.entity.BlockEntityType"),
    )
    private const val location = "net.minecraft.resources.ResourceLocation"

    private fun exactLookup(unit: CompilationUnit, field: FieldAccessExpr, family: Lookup): Boolean {
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.scope.orElse(null) !== field || call.nameAsString != "getKey" || call.typeArguments.isPresent ||
            call.arguments.size != 1) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (!method.isStatic || method.typeParameters.isNotEmpty() || unit.imports.any { it.isStatic || it.isAsterisk }) return false
        if (call.findAncestor(TypeDeclaration::class.java).orElse(null) !== method.parentNode.orElse(null)) return false
        val reserved = setOf("net", "Registry", "BuiltInRegistries", family.entry.substringAfterLast('.'),
            family.receiver.substringAfterLast('.'), "ResourceLocation")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved } ||
            unit.imports.any { it.name.identifier == "net" }) return false
        fun exact(type: String, expected: String, suffix: String = ""): Boolean {
            if (type == expected + suffix) return true
            val name = expected.substringAfterLast('.')
            return type == name + suffix && unit.imports.singleOrNull { it.name.identifier == name }?.nameAsString == expected
        }
        when (val result = call.parentNode.orElse(null)) {
            is ReturnStmt -> if (!exact(method.type.toString(), location)) return false
            is VariableDeclarator -> if (result.initializer.orElse(null) !== call || !exact(result.type.toString(), location)) return false
            else -> return false
        }
        val arg = call.arguments.single()
        val variable = when (arg) {
            is MethodCallExpr -> {
                if (arg.nameAsString != "getType" || arg.arguments.isNotEmpty() || arg.typeArguments.isPresent) return false
                arg.scope.orElse(null) as? NameExpr ?: return false
            }
            is NameExpr -> arg
            else -> return false
        }
        val name = variable.nameAsString
        val parameter = method.parameters.singleOrNull { it.nameAsString == name } ?: return false
        if (parameter.isVarArgs || method.findAll(Parameter::class.java).any { it !== parameter && it.nameAsString == name } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return false
        val type = parameter.type.toString()
        return if (arg is NameExpr) exact(type, family.entry, "<?>") else exact(type, family.receiver)
    }

    private const val deferredRegister = "net.minecraftforge.registries.DeferredRegister"
    private const val forgeRegistries = "net.minecraftforge.registries.ForgeRegistries"

    // ResourceKey<Registry<T>> and T must agree on both sides. This table
    // names keys (not live entries); do not select the IForgeRegistry overload.
    private val deferredTypes = mapOf(
        "RECIPE_TYPE" to "net.minecraft.world.item.crafting.RecipeType",
        "RECIPE_SERIALIZER" to "net.minecraft.world.item.crafting.RecipeSerializer",
        "STRUCTURE_PIECE" to "net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType",
        "STRUCTURE_PROCESSOR" to "net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType",
        "STRUCTURE_TYPE" to "net.minecraft.world.level.levelgen.structure.StructureType",
    )
    // Only native registry fields present with the same IForgeRegistry<T>
    // on both versions. A name ending in S is not evidence of a binding.
    // Use the vanilla element type, but leave this live overload untouched.
    private val bootstrapKeys = mapOf(
        "BLOCKS" to "BLOCK",
        "ITEMS" to "ITEM",
        "MENU_TYPES" to "MENU",
        "FEATURES" to "FEATURE",
        "FLUIDS" to "FLUID",
        "MOB_EFFECTS" to "MOB_EFFECT",
        "SOUND_EVENTS" to "SOUND_EVENT",
        "ENCHANTMENTS" to "ENCHANTMENT",
        "PAINTING_VARIANTS" to "PAINTING_VARIANT",
        "BLOCK_ENTITY_TYPES" to "BLOCK_ENTITY_TYPE",
        "ENTITY_TYPES" to "ENTITY_TYPE",
        "PARTICLE_TYPES" to "PARTICLE_TYPE",
        "RECIPE_TYPES" to "RECIPE_TYPE",
        "RECIPE_SERIALIZERS" to "RECIPE_SERIALIZER",
    )

    // These vanilla keys can also name entries in ForgeRegistries. The
    // initializer still takes the ResourceKey overload. Use the element
    // of the corresponding Registry<T>, not the type of a live registry.
    private val concreteKeys = mapOf(
        "BLOCK" to "net.minecraft.world.level.block.Block",
        "ITEM" to "net.minecraft.world.item.Item",
        "FLUID" to "net.minecraft.world.level.material.Fluid",
        "SOUND_EVENT" to "net.minecraft.sounds.SoundEvent",
        "MOB_EFFECT" to "net.minecraft.world.effect.MobEffect",
        "ENCHANTMENT" to "net.minecraft.world.item.enchantment.Enchantment",
        "PAINTING_VARIANT" to "net.minecraft.world.entity.decoration.PaintingVariant",
    )
    private val wildcardKeys = mapOf(
        "MENU" to "net.minecraft.world.inventory.MenuType",
        "FEATURE" to "net.minecraft.world.level.levelgen.feature.Feature",
        "ENTITY_TYPE" to "net.minecraft.world.entity.EntityType",
        "BLOCK_ENTITY_TYPE" to "net.minecraft.world.level.block.entity.BlockEntityType",
        "PARTICLE_TYPE" to "net.minecraft.core.particles.ParticleType",
    )
    private val deferredElements = deferredTypes + concreteKeys + wildcardKeys

    private fun keyFactory(name: String) = name == "create" || name == "createOptional"

    private fun deferredCandidate(unit: CompilationUnit, qualified: Boolean = false): FieldAccessExpr? {
        if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == deferredRegister }) return null
        for (decl in unit.types) for (field in decl.fields) for (part in field.variables) {
            val call = part.initializer.orElse(null) as? MethodCallExpr ?: continue
            if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != "DeferredRegister" ||
                !keyFactory(call.nameAsString)) continue
            val key = call.arguments.firstOrNull() as? FieldAccessExpr ?: continue
            val matches = if (qualified) qualifiedKeys(key.scope)
                else (key.scope as? NameExpr)?.nameAsString == "Registries"
            if (matches && (key.nameAsString in deferredElements || key.nameAsString == "CREATIVE_MODE_TAB")) return key
        }
        return null
    }

    private const val eventBus = "net.minecraftforge.eventbus.api.IEventBus"

    // A holder may also expose a straight registration relay. Only the
    // registry keys in field initializers move. Keep every call, receiver,
    // argument and the original order, even if unlike declaration order.
    private fun registrationRelay(method: MethodDeclaration, slots: Set<String>, reserved: Set<String>): Boolean {
        if (!method.isPublic || !method.isStatic || method.modifiers.size != 2 || !method.type.isVoidType ||
            method.typeParameters.isNotEmpty() || method.receiverParameter.isPresent ||
            method.thrownExceptions.isNotEmpty()) return false
        val bus = method.parameters.singleOrNull() ?: return false
        if (bus.isVarArgs || bus.type.toString() != "IEventBus" || bus.nameAsString in reserved ||
            bus.nameAsString in slots) return false
        val pending = slots.toMutableSet()
        val body = method.body.orElse(null) ?: return false
        for (statement in body.statements) {
            if (!statement.isExpressionStmt) return false
            val call = statement.asExpressionStmt().expression as? MethodCallExpr ?: return false
            val owner = call.scope.orElse(null) as? NameExpr ?: return false
            val argument = call.arguments.singleOrNull() as? NameExpr ?: return false
            if (call.nameAsString != "register" || call.typeArguments.isPresent ||
                argument.nameAsString != bus.nameAsString || !pending.remove(owner.nameAsString)) return false
        }
        return pending.isEmpty()
    }

    private data class DeferredPlan(val text: String, val changes: List<Change>, val dependencies: Set<String>)

    private fun deferredPlan(
        unit: CompilationUnit, file: Path, text: String, source: Path, graph: Map<Path, String>,
        qualified: Boolean = false,
    ): DeferredPlan? {
        if ("\\u" in text || text.any(Character::isIdentifierIgnorable) ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty() || unit.packageDeclaration.isEmpty ||
            unit.imports.any { it.isStatic || it.isAsterisk }) return null
        val holder = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (holder.isInterface || holder.typeParameters.isNotEmpty() || holder.extendedTypes.isNotEmpty() ||
            holder.implementedTypes.isNotEmpty() ||
            holder.members.any { !it.isFieldDeclaration && !it.isMethodDeclaration }) return null
        val methods = holder.methods
        if (methods.size > 1) return null
        val relay = methods.singleOrNull()
        val clause = unit.imports.singleOrNull { it.nameAsString == sourceKeys }
        if (qualified != (clause == null)) return null
        val required = mutableSetOf(deferredRegister, forgeRegistries, sourceKeys)
        if (relay != null) required += eventBus
        val reserved = (required + target + concreteKeys.getValue("BLOCK") + concreteKeys.getValue("ITEM") +
            deferredTypes.values + "java.lang.String")
            .mapTo(mutableSetOf()) { it.substringAfterLast('.') } + setOf("java", "net")
        if (holder.nameAsString in reserved) return null
        // Only reserve a short name such as Fluid if the SDK element is
        // imported here. An unrelated class may already own a namespace.
        val importedElements = unit.imports.filter { it.nameAsString in deferredElements.values }
            .map { it.name.identifier }
        if (holder.nameAsString in importedElements) return null
        val seen = mutableSetOf<String>()
        val selected = mutableListOf<Pair<FieldAccessExpr, String>>()
        var constant: String? = null
        var localOwner: String? = null
        var namespace: String? = null
        var importedOwner: String? = null
        val id = Regex("[a-z][a-z0-9_.-]*")
        // Reading Registry for the first time inside an otherwise pure
        // key declaration could bring bootstrap forward on the old SDK.
        // Keep an earlier direct ForgeRegistries bootstrap in the same
        // initialized class; do not substitute a caller's runtime order.
        for (field in holder.fields) {
            val variable = field.variables.singleOrNull() ?: return null
            if (!field.isStatic || !field.isFinal || variable.nameAsString in reserved ||
                variable.nameAsString in importedElements ||
                !seen.add(variable.nameAsString)) return null
            val start = variable.initializer.orElse(null) ?: return null
            val type = variable.type.toString()
            if (type == "String") {
                if (namespace != null || constant != null ||
                    !start.isStringLiteralExpr || !id.matches(start.asStringLiteralExpr().value)) return null
                if (!field.isPrivate) {
                    // Exposed names stay constant variables: keep both the declaration
                    // and its spelling at every call site. No eager member read.
                    val owner = holder.nameAsString
                    if (!field.isPublic || field.modifiers.size != 3 || !holder.isPublic ||
                        holder.fields.any { it.variables.any { v -> v.nameAsString == owner } } ||
                        !Forge1192RegistryReadContext.localDeferredNamespace(unit, file, source, graph)) return null
                    localOwner = owner
                }
                constant = variable.nameAsString
                continue
            }
            val call = start as? MethodCallExpr ?: return null
            if (!keyFactory(call.nameAsString) || call.arguments.size != 2 || call.typeArguments.isPresent ||
                (call.scope.orElse(null) as? NameExpr)?.nameAsString != "DeferredRegister") return null
            val key = call.arguments.first() as? FieldAccessExpr ?: return null
            val base = (key.scope as? NameExpr)?.nameAsString
                ?: if (qualified && qualifiedKeys(key.scope)) sourceKeys else return null
            val value = call.arguments.last()
            // A qualified constant must be bound at the first registration.
            // Never mix a token such as a.b with a literal spelling "a.b".
            val mod = when {
                constant != null -> {
                    val name = when (value) {
                        is NameExpr -> value.nameAsString
                        is FieldAccessExpr -> {
                            val qualifier = (value.scope as? NameExpr)?.nameAsString ?: return null
                            if (qualifier != localOwner) return null
                            value.nameAsString
                        }
                        else -> return null
                    }
                    if (name != constant) return null
                    name
                }
                value is FieldAccessExpr -> {
                    val owner = (value.scope as? NameExpr)?.nameAsString ?: return null
                    if (owner in reserved || owner in importedElements) return null
                    if (namespace == null) {
                        importedOwner = Forge1192RegistryReadContext.deferredNamespace(
                            unit, file, source, graph, owner, value.nameAsString,
                        ) ?: return null
                    } else if (importedOwner == null) return null
                    "$owner.${value.nameAsString}"
                }
                value.isStringLiteralExpr && importedOwner == null ->
                    value.asStringLiteralExpr().value.takeIf(id::matches) ?: return null
                else -> return null
            }
            val slot = key.nameAsString
            if (namespace != null && namespace != mod) return null
            val entry = if (base == "ForgeRegistries") {
                // No createOptional(IForgeRegistry, String) overload exists.
                if (selected.isNotEmpty() || call.nameAsString != "create") return null
                namespace = mod
                bootstrapKeys[slot] ?: return null
            } else {
                if (namespace == null || base != (if (qualified) sourceKeys else "Registries")) return null
                // Preserve each call's own optionality, including mixed holders.
                selected += key to call.nameAsString
                slot
            }
            val family = deferredElements[entry] ?: return null
            val scalar = entry == "STRUCTURE_PIECE" || entry in concreteKeys
            val argument = family.substringAfterLast('.') + if (scalar) "" else "<?>"
            if (type != "DeferredRegister<$argument>") return null
            required += family
        }
        if (relay != null) {
            val slots = constant?.let { seen - it } ?: seen
            if (!registrationRelay(relay, slots, reserved + importedElements)) return null
        }
        // The external constant belongs to the verified project, not the SDK.
        val imports = (if (qualified) required - sourceKeys else required) + listOfNotNull(importedOwner)
        if (selected.isEmpty() || unit.imports.size != imports.size ||
            unit.imports.map { it.nameAsString }.toSet() != imports) return null

        // Token offsets, not replace-all or pretty printing. A detached
        // comment, repeated spelling or CRLF outside a span stays intact.
        val tokens = unit.tokenRange.orElse(null) ?: return null
        val positions = java.util.IdentityHashMap<com.github.javaparser.JavaToken, Int>()
        var offset = 0
        for (token in tokens) {
            positions[token] = offset
            if (!text.startsWith(token.text, offset)) return null
            offset += token.text.length
        }
        if (offset != text.length) return null
        val edits = mutableListOf<Triple<Int, String, String>>()
        fun edit(node: Node, old: String, replacement: String): Boolean {
            val range = node.tokenRange.orElse(null) ?: return false
            val at = positions[range.begin] ?: return false
            if (range.toString() != old || !text.startsWith(old, at)) return false
            edits += Triple(at, old, replacement)
            return true
        }
        if (clause != null && !edit(clause.name, sourceKeys, target)) return null
        val from = if (qualified) sourceKeys else "Registries"
        val to = if (qualified) target else "Registry"
        val changes = mutableListOf<Change>()
        for ((key, factory) in selected) {
            val earlier = from + "." + key.nameAsString
            val later = to + "." + key.nameAsString + "_REGISTRY"
            if (!edit(key, earlier, later)) return null
            changes += Change(file, key.begin.orElseThrow().line,
                "Preserve the deferred registry key, element and $factory overload", earlier, later,
                Confidence.HIGH, SCOPED_READ)
        }
        val result = StringBuilder(text)
        var limit = text.length
        for ((at, old, replacement) in edits.asReversed()) {
            if (at + old.length > limit) return null
            result.replace(at, at + old.length, replacement)
            limit = at
        }
        return DeferredPlan(result.toString(), changes, required + target + setOf(
            "net.minecraft.resources.ResourceKey", location, "java.lang.String",
            "net.minecraftforge.registries.IForgeRegistry",
        ))
    }

    private const val sourceKeys = "net.minecraft.core.registries.Registries"
    private const val nativeTagKey = "net.minecraft.tags.TagKey"
    // The old and modern registries have the identical ResourceKey IDs and
    // element types. This bridge is only for verified TagKey.create sites,
    // not CreativeModeTab or other newly registry-backed systems.
    private val tagKeyOwners = mapOf("ENTITY_TYPE" to "ENTITY_TYPE_REGISTRY", "FLUID" to "FLUID_REGISTRY",
        "SOUND_EVENT" to "SOUND_EVENT_REGISTRY")

    // Java allows whitespace (including line breaks) between qualified-name
    // tokens. This is only a parser shortlist, never proof of the owner.
    private val keyName = Regex("""\bRegistries\b""")
    private fun keyCandidate(text: String): Boolean =
        "minecraft" in text && "registries" in text && keyName.containsMatchIn(text)

    // A comment between identifiers changes the printer's spelling but not
    // the Java owner. Find such reads structurally before deciding there
    // are no uses or planning edits to other occurrences in the same file.
    private fun commentedBuiltIn(
        fields: List<FieldAccessExpr>, imported: Boolean
    ): FieldAccessExpr? {
        for (field in fields) {
            val scope = field.scope
            val candidate = if (scope is NameExpr) imported && scope.nameAsString == oldSimple
                else rooted(scope, listOf(oldSimple, "registries", "core", "minecraft"))
            if (!candidate) continue
            val text = field.tokenRange.orElse(null)?.toString() ?: return field
            if ("/*" in text || "//" in text) return field
        }
        return null
    }

    private fun qualifiedKeys(scope: Expression): Boolean =
        rooted(scope, listOf("Registries", "registries", "core", "minecraft"))

    // An expression that looks like a package can start with a local value.
    // Check tokens here; the caller must also prove the root is unshadowed.
    private fun rooted(scope: Expression, reversed: List<String>): Boolean {
        var node = scope
        for (name in reversed) {
            if (!node.isFieldAccessExpr) return false
            val part = node.asFieldAccessExpr()
            if (part.nameAsString != name) return false
            node = part.scope
        }
        return node.isNameExpr && node.asNameExpr().nameAsString == "net"
    }

    // BLOCK and ITEM are also common non-tag inputs. Never enlist the
    // whole registry, e.g. a holder lookup, just because the name occurs.
    // These are candidates; the all-reads and owner proofs still apply.
    private val contentTagKeys = mapOf("BLOCK" to "BLOCK_REGISTRY", "ITEM" to "ITEM_REGISTRY")
    private fun qualifiedFactory(call: MethodCallExpr, slot: String): Boolean {
        val scope = call.scope.orElse(null) ?: return false
        return slot in contentTagKeys && rooted(scope, listOf("TagKey", "tags", "minecraft"))
    }

    private fun shortFactory(call: MethodCallExpr, imported: Boolean): Boolean =
        imported && (call.scope.orElse(null) as? NameExpr)?.nameAsString == "TagKey"

    // Wildcards are evidence to diagnose, never enough to choose a factory.
    private fun possibleFactory(unit: CompilationUnit): Boolean = unit.imports.any {
        it.isStatic && it.nameAsString == (if (it.isAsterisk) nativeTagKey else "$nativeTagKey.create")
    }

    private fun factoryFor(unit: CompilationUnit, keys: List<Expression>): ImportDeclaration? {
        val entry = unit.imports.singleOrNull {
            it.isStatic && !it.isAsterisk && it.nameAsString == "$nativeTagKey.create"
        } ?: return null
        if (unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        // Do not relax the ban on other static imports for an unused method.
        return entry.takeIf {
            keys.any { key ->
                val call = key.parentNode.orElse(null) as? MethodCallExpr
                call?.nameAsString == "create" && call.scope.isEmpty && call.arguments.firstOrNull() === key
            }
        }
    }

    // An enclosing method wins before any static import, even if the imported
    // overload looks more specific. Values named create are in a different
    // namespace. Both callers already exclude open and anonymous hierarchies.
    private fun importedFactory(call: MethodCallExpr, slot: String, entry: ImportDeclaration?): Boolean {
        if (entry == null || slot !in contentTagKeys || call.scope.isPresent || call.typeArguments.isPresent)
            return false
        var parent: Node? = call.parentNode.orElse(null)
        while (parent != null) {
            if (parent is ClassOrInterfaceDeclaration && parent.methods.any { it.nameAsString == "create" })
                return false
            parent = parent.parentNode.orElse(null)
        }
        return true
    }

    private fun tagCandidates(unit: CompilationUnit): Map<String, String> {
        val imported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == nativeTagKey }
        val unqualified = possibleFactory(unit)
        val slots = mutableMapOf<String, String>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "create" || call.arguments.size != 2) continue
            val slot = when (val key = call.arguments[0]) {
                is NameExpr -> key.nameAsString
                is FieldAccessExpr -> {
                    if ((key.scope as? NameExpr)?.nameAsString != "Registries" && !qualifiedKeys(key.scope)) continue
                    key.nameAsString
                }
                else -> continue
            }
            val targetKey = contentTagKeys[slot] ?: continue
            if (!shortFactory(call, imported) && !qualifiedFactory(call, slot) &&
                !(unqualified && call.scope.isEmpty)) continue
            slots[slot] = targetKey
        }
        return if (slots.isEmpty()) tagKeyOwners else tagKeyOwners + slots
    }

    private fun unsafeKeySpelling(unit: CompilationUnit, keyTargets: Map<String, String>): Pair<Node, String>? {
        val direct = unit.imports.firstOrNull { !it.isAsterisk && !it.isStatic && it.nameAsString == sourceKeys }
        val wildcard = unit.imports.any {
            it.isAsterisk && !it.isStatic && it.nameAsString == sourceKeys.substringBeforeLast('.')
        } && (direct != null || unit.imports.none { !it.isAsterisk && it.name.identifier == "Registries" })
        fun commented(node: Node): Boolean {
            val raw = node.tokenRange.orElse(null)?.toString() ?: return true
            return "/*" in raw || "//" in raw
        }
        val fields = unit.findAll(FieldAccessExpr::class.java)
        var selected: String? = null
        for (field in fields) {
            val rule = when {
                field.nameAsString in keyTargets -> KEY
                Forge1192WorldRegistryKeys.handles(field.nameAsString) -> Forge1192WorldRegistryKeys.ID
                else -> continue
            }
            if ((field.scope as? NameExpr)?.nameAsString == "Registries") {
                if (wildcard) return field to rule
                if (direct == null) continue
            } else if (!qualifiedKeys(field.scope)) continue
            selected = rule
            if (direct != null && (commented(direct) || direct.comment.isPresent)) return direct to rule
            if (commented(field)) return field to rule
        }
        // Also account for uses of the class itself, e.g. a different
        // static call on the qualified owner in the same file.
        val rule = selected ?: return null
        if (direct != null && unit.imports.count { !it.isAsterisk && it.name.identifier == "Registries" } != 1)
            return direct to rule
        for (owner in fields) {
            if (qualifiedKeys(owner.scope) && owner.nameAsString !in keyTargets &&
                !Forge1192WorldRegistryKeys.handles(owner.nameAsString)) return owner to rule
            if (qualifiedKeys(owner) && (owner.parentNode.orElse(null) as? FieldAccessExpr)?.scope !== owner)
                return owner to rule
        }
        return null
    }

    // A sole static key has no expression receiver. Do not infer its owner
    // from a field name, or redirect a whole wildcard import.
    private fun keyClause(unit: CompilationUnit, keyTargets: Map<String, String>): Pair<ImportDeclaration, String>? {
        fun known(name: String) = name in keyTargets || Forge1192WorldRegistryKeys.handles(name)
        for (entry in unit.imports) {
            if (!entry.isStatic) continue
            val slot = entry.name.identifier
            if (entry.isAsterisk && entry.nameAsString == sourceKeys) {
                val use = unit.findAll(NameExpr::class.java).firstOrNull { known(it.nameAsString) }
                if (use != null) return entry to use.nameAsString
            } else if (!entry.isAsterisk && known(slot) && entry.nameAsString == "$sourceKeys.$slot") {
                return entry to slot
            }
        }
        return null
    }

    // The destination is a field, not a method. Only the actual name child
    // is disjoint; a matching receiver, argument or binding is still unsafe.
    private fun methodName(name: SimpleName): Boolean = when (val parent = name.parentNode.orElse(null)) {
        is MethodDeclaration -> parent.name === name
        is MethodCallExpr -> parent.name === name
        else -> false
    }

    private fun staticKey(
        unit: CompilationUnit, file: Path, source: String, entry: ImportDeclaration, slot: String,
        keyTargets: Map<String, String>,
    ): Forge1192WorldRegistryKeys.Plan? {
        val tag = slot in keyTargets
        val destination = keyTargets[slot] ?: (slot + "_REGISTRY")
        val ownerNames = Forge1192WorldRegistryKeys.owners.map { it.substringAfterLast('.') }.toSet() +
            setOf("TagKey", "net", slot, destination)
        val uses = unit.findAll(NameExpr::class.java).filter { it.nameAsString == slot }
        val factory = if (slot in contentTagKeys) factoryFor(unit, uses) else null
        val raw = entry.tokenRange.orElse(null)?.toString() ?: return null
        if (entry.isAsterisk || "\\u" in source || "/*" in raw || "//" in raw ||
            unit.imports.any { it !== entry && it !== factory &&
                (it.isStatic || it.isAsterisk || it.nameAsString == sourceKeys ||
                it.name.identifier == slot || it.name.identifier == destination) } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" } ||
            unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString in ownerNames || it !is ClassOrInterfaceDeclaration || it.isInterface ||
                    it.extendedTypes.isNotEmpty() || it.implementedTypes.isNotEmpty()
            } || unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in ownerNames } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in ownerNames } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in ownerNames } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in ownerNames }) return null
        val names = unit.findAll(SimpleName::class.java)
        if (uses.isEmpty() || names.count { it.identifier == slot } != uses.size ||
            names.any { it.identifier == "Registries" ||
                (it.identifier == destination && (slot !in contentTagKeys || !methodName(it)))
            }) return null
        val factories = unit.imports.filter { it.name.identifier == "TagKey" }
        if (tag && (factories.size > 1 || factories.any { it.nameAsString != nativeTagKey })) return null
        for (use in uses) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (tag) {
                if (call.nameAsString != "create" || call.typeArguments.isPresent ||
                    call.arguments.size != 2 || call.arguments.first() !== use) return null
                if (!shortFactory(call, factories.size == 1) && !importedFactory(call, slot, factory) &&
                    (!qualifiedFactory(call, slot) || unit.imports.any { it.name.identifier == "net" })) return null
            } else if (!Forge1192WorldRegistryKeys.staticCreation(unit, use)) return null
        }
        LexicalPreservingPrinter.setup(unit)
        entry.setName("$target.$destination")
        val changes = uses.map { use ->
            val line = use.begin.orElse(null)?.line ?: return null
            use.setName(destination)
            Change(file, line, "Preserve the statically imported native registry key", slot, destination,
                Confidence.HIGH, if (tag) KEY else Forge1192WorldRegistryKeys.ID)
        }
        return Forge1192WorldRegistryKeys.Plan(LexicalPreservingPrinter.print(unit), changes)
    }

    private fun adaptTagKeyOwners(
        unit: CompilationUnit, file: Path, keyTargets: Map<String, String>,
    ): Pair<String, List<Change>>? {
        val sourceImport = unit.imports.singleOrNull {
            it.nameAsString == sourceKeys && !it.isStatic && !it.isAsterisk
        }
        val accesses = unit.findAll(FieldAccessExpr::class.java).filter {
            (sourceImport != null && (it.scope as? NameExpr)?.nameAsString == "Registries") || qualifiedKeys(it.scope)
        }
        if (accesses.isEmpty()) return null
        val factory = factoryFor(unit, accesses)
        val brief = accesses.count { it.scope is NameExpr }
        val targetImported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == target }
        val preserveName = brief > 0 && targetImported == null && Forge1192WorldRegistryKeys.annotationUsesRegistry(unit)
        val qualified = accesses.size != brief || preserveName || accesses.any { field ->
            val call = field.parentNode.orElse(null) as? MethodCallExpr
            call != null && qualifiedFactory(call, field.nameAsString)
        }
        if (qualified && (unit.imports.any { it.isAsterisk || it.name.identifier == "net" } ||
                unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" })) return null
        val names = if (qualified) setOf("Registry", "Registries", "TagKey", "net")
            else setOf("Registry", "Registries", "TagKey")
        if (unit.imports.any {
                (it.isStatic && it !== factory) || (!it.isAsterisk && it.nameAsString.substringAfterLast('.') in names &&
                    it.nameAsString !in setOf(sourceKeys, target, nativeTagKey))
            }) return null
        val factories = unit.imports.count { !it.isAsterisk && it.nameAsString == nativeTagKey }
        if (factories > 1) return null
        if (unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString in names || it !is ClassOrInterfaceDeclaration ||
                    it.extendedTypes.isNotEmpty() || it.implementedTypes.isNotEmpty()
            } || unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in names } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in names }) return null
        if (unit.findAll(ClassOrInterfaceType::class.java).any {
                it.nameAsString == "Registries" || (targetImported == null && it.nameAsString == "Registry")
            } || (targetImported == null && unit.findAll(NameExpr::class.java).any { it.nameAsString == "Registry" })) return null

        if (unit.findAll(NameExpr::class.java).count { it.nameAsString == "Registries" } != brief) return null
        if (accesses.any { field ->
                val constructor = field.parentNode.orElse(null) as? MethodCallExpr
                field.nameAsString !in keyTargets || constructor == null ||
                    constructor.nameAsString != "create" || constructor.arguments.size != 2 ||
                    constructor.arguments.first() !== field ||
                    (!shortFactory(constructor, factories == 1) &&
                        !importedFactory(constructor, field.nameAsString, factory) &&
                        (!qualifiedFactory(constructor, field.nameAsString) || constructor.typeArguments.isPresent))
            }) return null

        LexicalPreservingPrinter.setup(unit)
        val changes = accesses.map { field ->
            val before = field.toString()
            val line = field.begin.orElse(null)?.line ?: return null
            val selectedKey = keyTargets.getValue(field.nameAsString)
            val receiver = if (field.scope is NameExpr && !preserveName) NameExpr(newSimple)
                else FieldAccessExpr(FieldAccessExpr(NameExpr("net"), "minecraft"), "core").let { FieldAccessExpr(it, newSimple) }
            field.setScope(receiver)
            field.setName(selectedKey)
            Change(file, line, "Keep the exact native registry key when constructing a tag", before, field.toString(),
                Confidence.HIGH, KEY)
        }
        if (sourceImport != null) {
            if (brief == 0 || preserveName || targetImported != null) sourceImport.remove() else sourceImport.setName(target)
        }
        return LexicalPreservingPrinter.print(unit) to changes
    }

    // A single-type import establishes neither side of an expression-name lookup.
    // Inherited members and anonymous receiver bodies can hide an SDK type just
    // as a local variable can. Inspect enclosing scopes, not unrelated siblings.
    // An unused explicit import still has to resolve at compile time. Keep its
    // position and line ending. Reject attached comments, escaped spellings,
    // textual links, type uses and every possible use of the destination name.
    private fun unusedImport(text: String, entry: ImportDeclaration): String? {
        if (entry.comment.isPresent || "\\u" in text ||
            text.any(Character::isIdentifierIgnorable)) return null
        val line = entry.begin.orElse(null)?.line ?: return null
        val directive = "import $old;"
        if (entry.tokenRange.orElse(null)?.toString() != directive ||
            text.split('\n').getOrNull(line - 1)?.removeSuffix("\r") != directive) return null
        val other = text.replaceFirst(directive, "")
        if (oldSimple in other || newSimple in other) return null
        return text.replaceFirst(directive, "import $target;")
    }

    private fun openReceiver(field: FieldAccessExpr): Boolean {
        var scope: Node? = field.parentNode.orElse(null)
        while (scope != null) {
            when (scope) {
                is ClassOrInterfaceDeclaration ->
                    if (scope.extendedTypes.isNotEmpty() || scope.implementedTypes.isNotEmpty()) return true
                is TypeDeclaration<*> -> return true
                is ObjectCreationExpr -> if (scope.anonymousClassBody.isPresent) return true
            }
            scope = scope.parentNode.orElse(null)
        }
        return false
    }

    private fun refuse(file: Path, line: Int, reason: String, id: String = FIELD) =
        PassResult(name, emptyList(), refusals = listOf(RuleRefusal(id, file, line, reason)))

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    /** Share exactly the text of a successful analysis, never intermediate edits. */
    internal fun preview(projectDir: Path): Pair<PassResult, Map<Path, String>> {
        val staged = linkedMapOf<Path, String>()
        val result = run(projectDir, false, staged)
        return result to staged.toMap()
    }

    private class Replay(val input: Map<Path, String>) {
        var completed: Map<Path, String>? = null
    }

    /**
     * Only a complete, rederived result may project the files that ordinary apply
     * would write beside held world-key units. The ordinary preview above stays
     * all-or-nothing. Early refusals never reach complete(), even with zero edits.
     */
    internal fun replay(
        root: Path, view: Map<Path, String>, approved: PassResult
    ): Map<Path, String> {
        val frame = Replay(view)
        val observed = run(root, false, replay = frame)
        require(approved == observed.copy(registeredRuleIds = registeredRuleIds))
        val outputs = requireNotNull(frame.completed)
        require(observed.refusals.all {
            it.ruleId == Forge1192WorldRegistryKeys.ID && it.file in view && it.file !in outputs
        })
        return outputs
    }

    private fun run(
        projectDir: Path, write: Boolean, preview: MutableMap<Path, String>? = null, replay: Replay? = null
    ): PassResult {
        require(!write || (preview == null && replay == null))
        val source = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(source)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val changes = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        val originals = linkedMapOf<Path, String>()
        val owners = linkedSetOf<String>()
        val graph = linkedMapOf<Path, String>()
        val scopedOwners = linkedSetOf<String>()
        var scopedPeers: Map<Path, String>? = null
        var scopedBuilds: Forge1192JavaSources.CoordinateWitness? = null
        val nestedProofs = mutableSetOf<Path>()
        // Bind the whole unit, not just one familiar spelling. Nested builds
        // can disclose shadows but cannot supply our inputs or receive edits.
        val conventional by lazy(LazyThreadSafetyMode.NONE) {
            replay?.input ?: Forge1192JavaSources.snapshotWithPeers(projectDir)
        }
        fun bind(file: Path, nestedOnly: Boolean, proof: (Map<Path, String>) -> Set<String>?): Set<String>? {
            val standard = scopedPeers ?: conventional
            if (nestedOnly && standard != null && scopedBuilds == null) return null
            val nested = if (standard == null) Forge1192JavaSources.coordinateWitness(projectDir) else null
            val snapshot = standard ?: nested?.java ?: return null
            val verified = proof(snapshot) ?: return null
            if (scopedPeers == null) {
                scopedPeers = snapshot
                scopedBuilds = nested
            }
            if (scopedBuilds != null) nestedProofs.add(file)
            return verified
        }
        fun acceptHolder(file: Path, original: String, plan: DeferredPlan): Boolean {
            val all = conventional ?: return false
            if (all[file] != original || scopedBuilds != null || scopedPeers != null && scopedPeers != all)
                return false
            scopedPeers = all
            scopedOwners += plan.dependencies
            originals[file] = original
            outputs[file] = plan.text
            changes += plan.changes
            return true
        }
        val worldHolds = mutableListOf<RuleRefusal>()
        fun complete(): PassResult {
            if (worldHolds.isEmpty()) preview?.putAll(outputs)
            replay?.completed = outputs.toMap()
            return PassResult(name, changes, refusals = worldHolds)
        }
        Files.walk(source).use { paths ->
            for (file in paths.filter { Files.isRegularFile(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()) {
                val initial = replay?.input?.getValue(file) ?: file.readText()
                graph[file] = initial
                var before = initial
                if (keyCandidate(before)) {
                    val p = parser.parse(before)
                    if (!p.isSuccessful || p.result.isEmpty) {
                        return PassResult(name, emptyList(), errors = listOf("Cannot safely parse native tag keys in $file"))
                    }
                    val unit = p.result.get()
                    // A wholly qualified key is also a possible tag or world key.
                    // Only a closed holder can own this unit before those checks.
                    // Its exact token spans never introduce a new simple import.
                    val qualified = deferredCandidate(unit, qualified = true)
                    if (qualified != null) {
                        val plan = conventional?.let { deferredPlan(unit, file, initial, source, it, qualified = true) }
                        if (plan != null && acceptHolder(file, initial, plan)) continue
                    }
                    val keyTargets = tagCandidates(unit)
                    val spelling = unsafeKeySpelling(unit, keyTargets)
                    if (spelling != null) return refuse(file, spelling.first.begin.orElseThrow().line,
                        "Unresolved registry import or a comment inside the owner edit", spelling.second)
                    val clause = keyClause(unit, keyTargets)
                    val staticTag = clause != null && clause.second in keyTargets
                    val world = if (clause == null) {
                        Forge1192WorldRegistryKeys.stage(unit, file, initial) { count ->
                            // A constant namespace must come from this main root. Never
                            // borrow the nested-build witness used by other content tags.
                            val snapshot = conventional ?: return@stage false
                            if (snapshot[file] != initial || scopedPeers != null && scopedPeers != snapshot)
                                return@stage false
                            val verified = Forge1192RegistryReadContext.contentTags(
                                file, source, snapshot, count, biomeFields = true,
                            ) ?: return@stage false
                            scopedPeers = snapshot
                            scopedOwners += verified
                            true
                        }
                    } else staticKey(unit, file, initial, clause.first, clause.second, keyTargets)
                        ?: return refuse(file, clause.first.begin.orElseThrow().line,
                            "Static key requires a single proven import, destination and creation context",
                            if (staticTag) KEY else Forge1192WorldRegistryKeys.ID)
                    if (world != null) {
                        val issue = world.reason
                        if (issue != null) {
                            if (!world.mixed || oldPattern.containsMatchIn(initial))
                                return refuse(file, world.line, issue, Forge1192WorldRegistryKeys.ID)
                            worldHolds += RuleRefusal(Forge1192WorldRegistryKeys.ID, file, world.line, issue)
                            continue
                        }
                        if (staticTag) owners += setOf(sourceKeys, nativeTagKey, target)
                        else scopedOwners += Forge1192WorldRegistryKeys.owners
                        if (world.palette) scopedOwners += Forge1192WorldRegistryKeys.paletteOwners
                        if (world.changes.any { it.ruleId == Forge1192WorldRegistryKeys.LIVE })
                            scopedOwners += setOf(Forge1192WorldRegistryKeys.WORLD_DATA, Forge1192WorldRegistryKeys.WORLD_GEN)
                        originals[file] = initial
                        before = world.text
                        outputs[file] = before
                        changes += world.changes
                    } else {
                        val adapted = adaptTagKeyOwners(unit, file, keyTargets)
                        if (adapted != null) {
                            val (updated, changesForTags) = adapted
                            if ("\\u" in initial) return refuse(file, changesForTags.first().line,
                                "Unicode escapes prevent a lexical tag-owner proof", KEY)
                            owners += setOf(sourceKeys, nativeTagKey, target)
                            originals[file] = initial
                            before = updated
                            outputs[file] = updated
                            val verified = if (changesForTags.isNotEmpty() && changesForTags.all {
                                    (it.before == "Registries.ITEM" && it.after == "Registry.ITEM_REGISTRY") ||
                                        (it.before == "Registries.BLOCK" && it.after == "Registry.BLOCK_REGISTRY")
                                } && !oldPattern.containsMatchIn(updated)) {
                                bind(file, true) { snapshot ->
                                    Forge1192RegistryReadContext.contentTags(file, source, snapshot, changesForTags.size)
                                }
                            } else null
                            if (verified == null) changes += changesForTags
                            else {
                                scopedOwners += verified
                                changes += changesForTags.map { it.copy(ruleId = SCOPED_READ) }
                            }
                        } else {
                            val needsPath = Forge1192WorldRegistryKeys.annotationUsesRegistry(unit)
                            val nativeKeys = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == sourceKeys }
                            val nativeFactory = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == nativeTagKey }
                            val unqualified = possibleFactory(unit)
                            val unresolved = unit.findAll(FieldAccessExpr::class.java).firstOrNull { field ->
                                val call = field.parentNode.orElse(null) as? MethodCallExpr
                                field.nameAsString in keyTargets && (qualifiedKeys(field.scope) ||
                                    (needsPath || field.nameAsString in contentTagKeys) && nativeKeys &&
                                    (field.scope as? NameExpr)?.nameAsString == "Registries" &&
                                    call?.nameAsString == "create" && call.arguments.firstOrNull() === field &&
                                    (shortFactory(call, nativeFactory) || qualifiedFactory(call, field.nameAsString) ||
                                        unqualified && call.scope.isEmpty && field.nameAsString in contentTagKeys))
                            }
                            if (unresolved != null) return refuse(file, unresolved.begin.orElseThrow().line,
                                if (unresolved.nameAsString in contentTagKeys)
                                    "Block or item tag key needs an exact native constructor and every use closed"
                                else "Qualified tag key requires one proven native owner for all uses", KEY)
                            val deferred = (if (nativeKeys) deferredCandidate(unit) else null) ?: qualified
                            if (deferred != null) {
                                val plan = conventional?.let { deferredPlan(unit, file, initial, source, it) }
                                if (plan == null || !acceptHolder(file, initial, plan))
                                    return refuse(file, deferred.begin.orElseThrow().line,
                                        "Deferred native keys require ordered, unshadowed, exact registration fields", SCOPED_READ)
                                continue
                            }
                        }
                    }
                }
                if (!oldPattern.containsMatchIn(before)) continue
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return PassResult(name, emptyList(), errors = listOf("Cannot safely parse $file"))
                val unit = parsed.result.get()
                val imported = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == old }
                val fields = unit.findAll(FieldAccessExpr::class.java)
                val commented = commentedBuiltIn(fields, imported.isNotEmpty())
                if (commented != null) return refuse(file, commented.begin.orElseThrow().line,
                    "A comment within the built-in registry access must be preserved")
                val oldAccesses = fields.filter {
                    it.scope.toString() == oldSimple || it.scope.toString() == old
                }
                Forge1192RegistryReadContext.holderConflict(unit, oldAccesses, imported.isNotEmpty())?.let { origin ->
                    return refuse(file, origin.begin.orElseThrow().line,
                        "A built-in lookup must not expose a reference-only holder or change overload selection")
                }
                if (imported.isEmpty() && oldAccesses.isEmpty() && unit.imports.none { it.nameAsString.startsWith("$old.") }) continue
                fun fail() = PassResult(name, emptyList(), errors = listOf("Unproved built-in registry owner in $file"))
                if (oldAccesses.isEmpty() && imported.size == 1 && before == initial) {
                    val entry = imported.single()
                    val updated = unusedImport(before, entry) ?: return fail()
                    val verified = bind(file, false) { Forge1192RegistryReadContext.unusedTypeOwner(unit, file, source, it) }
                        ?: return fail()
                    scopedOwners += verified
                    owners += setOf(old, target)
                    originals[file] = initial
                    outputs[file] = updated
                    changes += Change(file, entry.begin.orElseThrow().line,
                        "Retarget a proven unused built-in type import", old, target, Confidence.HIGH, SCOPED_READ)
                    continue
                }
                // Equal root registry descriptors do not imply equal members. In particular the
                // native 1.20.1 root includes creative, decorated-pot and rule-modifier keys absent in 1.19.2.
                val usesWholeRoot = oldAccesses.any {
                    it.nameAsString == "REGISTRY" && (it.scope.toString() == old || imported.isNotEmpty())
                } || unit.imports.any { it.isStatic && it.nameAsString == "$old.REGISTRY" }
                if (usesWholeRoot) return PassResult(name, emptyList(), errors = listOf(
                    "Unproved whole built-in registry graph in $file: native root membership differs between Forge 1.20.1 and 1.19.2; cannot substitute Registry.REGISTRY"
                ))
                val simpleAccesses = oldAccesses.filter { it.scope.toString() == oldSimple }
                val targetImported = unit.imports.any { it.nameAsString == target && !it.isStatic && !it.isAsterisk }
                val preserveName = simpleAccesses.isNotEmpty() && !targetImported &&
                    Forge1192WorldRegistryKeys.annotationUsesRegistry(unit)
                val qualifiedAccesses = oldAccesses.size != simpleAccesses.size || preserveName
                if (imported.size > 1 || oldAccesses.isEmpty() || oldAccesses.any { it.nameAsString !in supported && it.nameAsString !in lookups } ||
                    simpleAccesses.isNotEmpty() && imported.size != 1) return fail()
                if (unit.imports.any { it.nameAsString.startsWith("$old.") || it.nameAsString.substringAfterLast('.') == newSimple && it.nameAsString != target }) return fail()
                val blocked = setOf(oldSimple, newSimple) + if (qualifiedAccesses) setOf("net") else emptySet()
                val line = oldAccesses.first().begin.map { it.line }.orElse(1)
                if ("\\u" in initial ||
                    // Even a non-static wildcard can import a nested type named net.
                    // A dotted expression alone does not prove a package root.
                    unit.imports.any {
                        it.isStatic && (it.isAsterisk || it.name.identifier in blocked) ||
                            qualifiedAccesses && (it.isAsterisk || it.name.identifier == "net")
                    } ||
                    unit.findAll(TypeParameter::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in blocked })
                    return refuse(file, line, "Unproved registry expression binding: import, type, pattern or escaped identifier")
                val scoped = oldAccesses.filter(::openReceiver)
                if (preserveName && (scoped.isNotEmpty() || imported.any {
                        val spelling = it.tokenRange.orElse(null)?.toString() ?: return@any true
                        it.comment.isPresent || "/*" in spelling || "//" in spelling
                    })) return refuse(file, line, "Cannot qualify the registry owner without a closed root and intact comments")
                val itemReads = if (scoped.isEmpty() && before == initial && !preserveName &&
                    simpleAccesses.size == oldAccesses.size && oldAccesses.all { it.nameAsString == "ITEM" }) {
                    bind(file, true) { snapshot ->
                        Forge1192RegistryReadContext.itemViews(unit, oldAccesses, file, source, snapshot)
                    }
                } else null
                if (itemReads != null) scopedOwners += itemReads
                var graphProof: Set<String>? = null
                for (access in scoped) {
                    val fluid = access.nameAsString == "FLUID"
                    val record = unit.types.singleOrNull() is RecordDeclaration
                    if (graphProof == null && (fluid || access.nameAsString == "BLOCK")) {
                        graphProof = bind(file, false) { snapshot ->
                            when {
                                fluid -> Forge1192RegistryReadContext.fluidKey(unit, oldAccesses, file, source, snapshot)
                                record -> Forge1192RegistryReadContext.optionalBlock(unit, oldAccesses, file, source, snapshot)
                                unit.imports.any { it.isAsterisk } ->
                                    Forge1192RegistryReadContext.inventory(unit, oldAccesses, file, source, snapshot)
                                else -> Forge1192RegistryReadContext.blockView(unit, oldAccesses, file, source, snapshot)
                            }
                        }
                    }
                    val verified = graphProof ?: Forge1192RegistryReadContext.prove(unit, access)
                        ?: return refuse(file, access.begin.map { it.line }.orElse(line),
                            "An inherited member or anonymous receiver can hide the source or target registry owner")
                    scopedOwners += verified
                }
                if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in blocked } ||
                    unit.findAll(Parameter::class.java).any { it.nameAsString in blocked }) return fail()
                if (unit.findAll(NameExpr::class.java).count { it.nameAsString == oldSimple } != simpleAccesses.size) return fail()
                if (unit.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == oldSimple || !targetImported && it.nameAsString == newSimple
                }) return fail()
                if (!targetImported && unit.findAll(NameExpr::class.java).any { it.nameAsString == newSimple }) return fail()
                for (field in oldAccesses) {
                    val family = lookups[field.nameAsString] ?: continue
                    if (!exactLookup(unit, field, family)) return refuse(file, field.begin.map { it.line }.orElse(line),
                        "An entity type registry must be an exact getKey read on a native value", TYPE_KEY)
                    owners += setOf(family.receiver, family.entry, location, "net.minecraft.core.DefaultedRegistry")
                }
                LexicalPreservingPrinter.setup(unit)
                for (field in oldAccesses) {
                    val src = field.toString()
                    val scope = if (field.scope.toString() == old || preserveName) {
                        parser.parseExpression<Expression>(target).result.orElseThrow()
                    } else NameExpr(newSimple)
                    val lookup = field.nameAsString in lookups
                    field.setScope(scope)
                    if (!lookup) field.setName(supported.getValue(field.nameAsString))
                    changes += Change(file, field.begin.map { it.line }.orElse(1),
                        if (lookup) "Preserve native entity type key lookup and default" else "Retarget an actual 1.19.2 built-in registry field",
                        src, field.toString(), Confidence.HIGH, when {
                            lookup -> TYPE_KEY
                            itemReads != null || scoped.any { it === field } -> SCOPED_READ
                            else -> FIELD
                        })
                }
                imported.singleOrNull()?.let { oldImport ->
                    if (targetImported || preserveName || simpleAccesses.isEmpty()) oldImport.remove()
                    else oldImport.setName(target)
                }
                owners += setOf(old, target)
                originals[file] = initial
                outputs[file] = LexicalPreservingPrinter.print(unit)
            }
        }
        if (outputs.isEmpty()) {
            replay?.completed = emptyMap()
            return PassResult(name, emptyList(), refusals = worldHolds)
        }
        val identityFailure = Forge1192RegistryIdentifiers.stage(source, originals, outputs, changes)
        if (identityFailure != null) return PassResult(name, emptyList(), refusals = listOf(identityFailure))
        if (changes.any { it.ruleId == Forge1192RegistryIdentifiers.ID }) owners += Forge1192RegistryIdentifiers.OWNER
        val builds = scopedBuilds
        val peers = when {
            scopedOwners.isEmpty() -> null
            builds != null -> Forge1192JavaSources.coordinateWitness(projectDir)?.takeIf { it == builds }?.java
            else -> replay?.input ?: Forge1192JavaSources.snapshotWithPeers(projectDir)
        }
        val conflict = Forge1192NativeOwnerCensus.conflict(projectDir, owners + scopedOwners)
        if (conflict != null) {
            val first = changes.first()
            return refuse(first.file, first.line, "Registry declaration not owned by the SDK: $conflict", first.ruleId)
        }
        val lookup = changes.firstOrNull { it.ruleId == TYPE_KEY }
        val scoped = changes.firstOrNull { it.ruleId == SCOPED_READ || it.ruleId == Forge1192WorldRegistryKeys.ID ||
                it.ruleId == Forge1192WorldRegistryKeys.LIVE }
        if (scoped != null) {
            fun hold(reason: String) = refuse(scoped.file, scoped.line, reason, scoped.ruleId)
            val all = peers ?: return hold("Registry reads require an unlinked Java-only source graph")
            // No proof may lend a nested-build witness to an unrelated read.
            if (builds != null) {
                val reason = "A nested Java witness requires a complete set of proved registry reads"
                // Do not blame an earlier proved read for a different unit
                // that prevents publication of the whole transaction.
                val gap = changes.firstOrNull { it.ruleId != SCOPED_READ || it.file !in nestedProofs }
                if (gap != null) return refuse(gap.file, gap.line, reason, gap.ruleId)
                val pending = worldHolds.firstOrNull()
                if (pending != null) return refuse(pending.file, pending.line, reason, pending.ruleId)
            }
            if (scopedPeers != null && all != scopedPeers)
                return hold("Registry read graph changed before publication")
            if (all.filterKeys { it.startsWith(source) } != graph || originals.any { (file, text) -> graph[file] != text })
                return hold("Registry subject changed before publication")
            if (lookup != null && !Forge1192JavaSources.closedRoot(projectDir))
                return hold("Entity lookup still requires a closed main source set")
            Forge1192RegistryReadContext.conflict(all, scopedOwners)?.let { return hold(it) }
            if (write) {
                val published = if (builds == null) Forge1192JavaSources.publishMainWithPeers(projectDir, all, outputs)
                    else Forge1192JavaSources.publishCoordinates(projectDir, builds, outputs)
                if (!published) return hold("Registry owner source graph changed during publication")
            }
            return complete()
        }
        if (lookup != null) {
            if (!Forge1192JavaSources.closedRoot(projectDir) || originals.any { (file, text) -> graph[file] != text } ||
                write && !Forge1192JavaSources.publish(projectDir, graph, outputs))
                return refuse(lookup.file, lookup.line, "Entity lookup needs a stable, closed Java source graph", TYPE_KEY)
            return complete()
        }
        if (write) for ((file, original) in originals) {
            if (file.readText() != original) return refuse(file, 1, "Registry source changed before publication")
        }
        if (write) outputs.forEach { (file, output) -> file.writeText(output) }
        return complete()
    }
}
