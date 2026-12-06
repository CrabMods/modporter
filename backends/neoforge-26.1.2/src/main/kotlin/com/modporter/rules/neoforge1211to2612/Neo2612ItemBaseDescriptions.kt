package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Retains the removed 1.21.1 Item#getDescription() contract without substituting the component-based target name.
 *
 * The target Item#getDescriptionId() is public final and its String is initialized by Item.Properties. A generated
 * Item mixin records that exact String reference on the first legacy-description call and creates a fresh translated
 * Component for every call, matching the call-visible legacy cache and object-identity behavior. Source or linked
 * legacy overrides cannot dispatch through the target final getter and therefore fail before any AST mutation.
 */
internal class Neo2612ItemBaseDescriptions(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins,
    private val claimedDescription: (MethodDeclaration) -> Boolean = { false }
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var used = false
    private val owner = Neo2612ModMetadata.supportOwner(project)
    private val pkg get() = "com.modporter.generated.${requireNotNull(owner)}.v2612.item"
    private val helper get() = "$pkg.LegacyItemBaseDescriptions"
    private val access get() = "$pkg.LegacyItemDescriptionAccess"
    private val ownerToken get() = requireNotNull(owner).replace(Regex("[^A-Za-z0-9_]"), "_")
    private val bridge get() = "modporter\$${ownerToken}\$legacyDescription"
    private val cacheField get() = "modporter\$${ownerToken}\$legacyDescriptionId"

    private val contract = Json.parseToJsonElement(resource("item-description-contract.json")).jsonObject.also { root ->
        require(root.getValue("from").jsonPrimitive.content == "neoforge@1.21.1")
        require(root.getValue("to").jsonPrimitive.content == "neoforge@26.1.2")
    }
    private val oldItem = contract.getValue("legacyItem").jsonObject
    private val targetItem = contract.getValue("targetItem").jsonObject
    private val itemClass = oldItem.getValue("owner").jsonPrimitive.content
    private val targetSource = targetItem.getValue("source").jsonPrimitive.content
    private val targetSourceSha256 = targetItem.getValue("sourceSha256").jsonPrimitive.content
    private val knownSourceItems by lazy { reviewedSourceItems(units) }

    private fun resource(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")
    ).bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    init {
        for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }) {
            if (method.isStatic || method.parameters.isNotEmpty()) continue
            val legacyName = method.nameAsString in LEGACY_DECLARATIONS
            val bridgeCollision = owner != null && method.nameAsString == bridge
            if (!legacyName && !bridgeCollision) continue
            val resolved = try {
                method.resolve()
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot classify possible Item description declaration: ${method.declarationAsString}", failure)
            }
            if (!itemOwner(resolved.declaringType())) continue
            if (method.nameAsString == "getDescriptionId" && claimedDescription(method)) continue
            if (method.nameAsString == bridge) {
                throw IllegalArgumentException(
                    "Source Item subclass collides with the generated final legacy-description bridge: ${method.declarationAsString}"
                )
            }
            throw IllegalArgumentException(
                "Source Item ${method.nameAsString} declaration needs a virtual legacy-description transport before the " +
                    "26.1.2 final description-id getter can replace it: ${method.declarationAsString}"
            )
        }

        for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != GET_DESCRIPTION) continue
                val resolved = try {
                    reference.resolve()
                } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot classify possible Item#getDescription method reference: $reference", failure)
                }
                if (!legacyDescription(resolved)) continue
                throw IllegalArgumentException(
                    "Item#getDescription method reference needs a bound-receiver adapter that preserves creation-time evaluation and null checking: $reference"
                )
            }

            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != GET_DESCRIPTION || call.arguments.isNotEmpty()) continue
                val resolved = try {
                    Neo2612Resolution.method(call, types)
                } catch (failure: Exception) {
                    if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(itemClass), types)) continue
                    throw IllegalArgumentException("Cannot classify possible Item#getDescription call: $call", failure)
                }
                if (!legacyDescription(resolved)) continue
                require(resolved.declaringType().qualifiedName == itemClass) {
                    "Linked Item#getDescription override needs a source-bound virtual transport: $call"
                }
                val receiver = call.scope.orElse(null) ?: implicitItemReceiver(call)
                require(receiver !is SuperExpr) {
                    "Item#getDescription super dispatch needs a direct-owner transport: $call"
                }
                require(owner != null) { "Item#getDescription calls need an owning support package" }
                used = true
                add(unit) {
                    call.setName("description")
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.arguments.addFirst(receiver)
                }
            }
        }

        for (unit in actions.keys) {
            require(!JavaParserFactory.getContext(unit, types).solveSymbol("com").isSolved) {
                "Item description helper package is shadowed by a source value named com"
            }
        }

        if (used) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyItemDescriptionMixin",
                source = resource("LegacyItemDescriptionMixin.java.template")
                    .replace("@ACCESS@", access)
                    .replace("@BRIDGE@", bridge)
                    .replace("@CACHE_FIELD@", cacheField),
                target = itemClass,
                targetSource = targetSource,
                targetSourceSha256 = targetSourceSha256,
                family = "legacy Item description"
            ))
        }
    }

    private fun implicitItemReceiver(call: MethodCallExpr): ThisExpr {
        val owner = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .firstOrNull { it is TypeDeclaration<*> || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }
        val type = (owner as? ClassOrInterfaceDeclaration)?.resolve()
        val host = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== owner }
        require(type != null && itemOwner(type) && host.none { it is MethodDeclaration && it.isStatic ||
            it is InitializerDeclaration && it.isStatic || it is FieldDeclaration && it.isStatic }) {
            "Implicit Item#getDescription has no proven local Item receiver: $call"
        }
        return ThisExpr()
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = if (!used) emptyMap() else linkedMapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemDescriptionAccess.java") to
            resource("LegacyItemDescriptionAccess.java.template")
                .replace("@PACKAGE@", pkg)
                .replace("@BRIDGE@", bridge),
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemBaseDescriptions.java") to
            resource("LegacyItemBaseDescriptions.java.template")
                .replace("@PACKAGE@", pkg)
                .replace("@BRIDGE@", bridge)
                .replace("@KNOWN_SOURCE_ITEMS@", knownSourceItems.joinToString(", ") { "\"$it\"" })
    )

    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(
        ReportNote(
            "Item descriptions",
            "1.21.1 Item#getDescription calls use the target item's final translation-key getter rather than its component-based name. " +
                "The key reference is cached per Item at the first legacy call and every call creates a fresh translated Component; " +
                "receiver evaluation, receiver null failure, and equal-but-distinct Item identity are retained without an equality map. " +
                "Unqualified instance calls on an Item use their local this receiver. Source and linked legacy overrides, " +
                "method references, unresolved enclosing receivers, super dispatch and bridge collisions fail before mutation. " +
                "Only top-level source Item classes whose unique AST and resolved canonical names agree, whose complete method owners and descriptors resolve, and whose ancestry is override-free bypass runtime reflection; " +
                "unknown runtime classes request only the three named zero-argument declarations and ignore private/static non-overrides. JVM linkage or " +
                "security failure while inspecting an unknown class becomes a fail-closed IllegalStateException, so this does not establish arbitrary " +
                "subclass dedicated-server common-load safety. Generated-source and differential fixtures do not by themselves prove native Mixin application."
        )
    )

    /** Simple source names that make this family relevant to masked-source preflight. */
    fun names(): Set<String> = LEGACY_DECLARATIONS

    private data class ReviewedMethod(
        val owner: String,
        val name: String,
        val returnType: String,
        val parameterTypes: List<String>,
        val access: AccessSpecifier,
        val isStatic: Boolean,
        val transported: Boolean
    )

    private fun reviewedSourceItems(units: List<CompilationUnit>): Set<String> {
        val declarations = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
            .filter { declaration ->
                !declaration.isInterface && !declaration.isLocalClassDeclaration &&
                    declaration.parentNode.orElse(null) is CompilationUnit
            }
        val named = declarations.mapNotNull { declaration ->
            declaration.fullyQualifiedName.orElse(null)?.let { canonical -> canonical to declaration }
        }
        val counts = named.groupingBy { it.first }.eachCount()
        if (counts.containsKey(itemClass)) return emptySet()
        return named.asSequence()
            .filter { (canonical) -> counts.getValue(canonical) == 1 }
            .mapNotNull { (canonical, declaration) ->
                val type = runCatching { declaration.resolve() }.getOrNull() ?: return@mapNotNull null
                val resolvedName = runCatching { type.qualifiedName }.getOrNull() ?: return@mapNotNull null
                if (resolvedName != canonical || resolvedName == itemClass) return@mapNotNull null
                canonical to type
            }
            .filter { (_, type) -> reviewedItemLineage(type) }
            .map { it.first }
            .toSortedSet()
    }

    private fun reviewedItemLineage(type: ResolvedReferenceTypeDeclaration): Boolean {
        val ancestors = runCatching { type.allAncestors.toList() }.getOrNull() ?: return false
        val ancestorNames = ancestors.map { ancestor ->
            runCatching { ancestor.qualifiedName }.getOrNull() ?: return false
        }
        if (ancestorNames.count { it == itemClass } != 1) return false
        val lineage = runCatching {
            listOf(type) + ancestors.map { ancestor -> ancestor.typeDeclaration.orElseThrow() }
        }.getOrNull() ?: return false
        val lineageNames = lineage.map { current ->
            runCatching { current.qualifiedName }.getOrNull() ?: return false
        }
        if (lineageNames.size != lineageNames.toSet().size) return false
        for ((index, current) in lineage.withIndex()) {
            val methods = reviewedDeclaredMethods(current, lineageNames[index]) ?: return false
            if (lineageNames[index] == itemClass) {
                if (!reviewedLegacyItemHooks(methods)) return false
            } else if (methods.any(::unsupportedLegacyOverride)) {
                return false
            }
        }
        return true
    }

    private fun reviewedDeclaredMethods(
        type: ResolvedReferenceTypeDeclaration,
        expectedOwner: String
    ): List<ReviewedMethod>? = runCatching {
        type.declaredMethods.map { method ->
            val owner = method.declaringType().qualifiedName
            check(owner == expectedOwner)
            ReviewedMethod(
                owner = owner,
                name = method.name,
                returnType = reviewedDescriptorType(method.returnType),
                parameterTypes = (0 until method.numberOfParams).map { index ->
                    reviewedDescriptorType(method.getParam(index).type)
                },
                access = method.accessSpecifier(),
                isStatic = method.isStatic,
                transported = method.name == "getDescriptionId" && method.numberOfParams == 0 &&
                    (method.toAst().orElse(null) as? MethodDeclaration)?.let(claimedDescription) == true
            )
        }
    }.getOrNull()

    private fun reviewedDescriptorType(type: ResolvedType): String {
        val erased = type.erasure()
        when {
            erased.isPrimitive || erased.isVoid -> Unit
            erased.isArray -> reviewedDescriptorType(erased.asArrayType().componentType)
            erased.isReferenceType -> erased.asReferenceType().typeDeclaration.orElseThrow()
            else -> error("Unsupported unresolved method descriptor type: ${erased.describe()}")
        }
        return erased.describe()
    }

    private fun reviewedLegacyItemHooks(methods: List<ReviewedMethod>): Boolean {
        val hooks = methods.filter { method ->
            method.name in LEGACY_DECLARATIONS && method.parameterTypes.isEmpty() && !method.isStatic
        }
        return hooks.size == 3 &&
            hooks.any { it.name == GET_DESCRIPTION && it.returnType == "net.minecraft.network.chat.Component" && it.access == AccessSpecifier.PUBLIC } &&
            hooks.any { it.name == "getDescriptionId" && it.returnType == "java.lang.String" && it.access == AccessSpecifier.PUBLIC } &&
            hooks.any { it.name == "getOrCreateDescriptionId" && it.returnType == "java.lang.String" && it.access == AccessSpecifier.PROTECTED }
    }

    private fun unsupportedLegacyOverride(method: ReviewedMethod): Boolean {
        if (method.transported || method.name !in LEGACY_DECLARATIONS || method.parameterTypes.isNotEmpty() || method.isStatic) return false
        return when (method.name) {
            GET_DESCRIPTION, "getDescriptionId" -> method.access == AccessSpecifier.PUBLIC
            "getOrCreateDescriptionId" -> method.access == AccessSpecifier.PUBLIC || method.access == AccessSpecifier.PROTECTED
            else -> false
        }
    }
    private fun legacyDescription(method: ResolvedMethodDeclaration): Boolean =
        method.name == GET_DESCRIPTION && method.numberOfParams == 0 && itemOwner(method.declaringType())

    private fun itemOwner(type: ResolvedReferenceTypeDeclaration): Boolean =
        type.qualifiedName == itemClass || type.allAncestors.any { it.qualifiedName == itemClass }

    private companion object {
        const val GET_DESCRIPTION = "getDescription"
        val LEGACY_DECLARATIONS = setOf(GET_DESCRIPTION, "getDescriptionId", "getOrCreateDescriptionId")
    }
}
