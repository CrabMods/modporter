package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * A mod's own 1.21.1 `net.minecraft.client.color.item.ItemColor` implementations (lead request, client round 15).
 *
 * 26.1.2 has no ItemColor (item tints are data-driven ItemTintSources). A library's ItemColor references become its
 * generated LegacyItemColors.ItemColor (Neo2612LibraryClientContracts), and a consumer linking library tables retypes them
 * to the library's interface (Neo2612LinkedClientContracts). A mod without linked tables gets the same generated
 * interface (LibraryItemColors.java.template, `int getColor(ItemStack stack, int tintIndex)`, 1.21.1 ItemColor's single
 * method), so its implementations, fields and parameters keep their bodies. 1.21.1 RegisterColorHandlersEvent.Item
 * #register(color, items) stored the colour object once per item and ItemColors#getColor called its getColor; the item
 * visual family turns the registration into LegacyItemVisuals#registerColor(ColorFunction, ...), whose generated tint calls
 * the function where 1.21.1 ItemColors did, so an ItemColor-typed argument is passed as `argument::getColor` (evaluated once,
 * at the registration, as 1.21.1 evaluated it). Anonymous ItemColor classes and ItemColor method references have no
 * proven printer transport and fail closed.
 */
class Neo2612ProjectItemColors(
    private val linked: () -> Boolean,
    private val forceGenerate: () -> Boolean = { false }
) {
    companion object {
        const val ITEM_COLOR = "net.minecraft.client.color.item.ItemColor"
        const val ITEM_COLORS = "net.minecraft.client.color.item.ItemColors"
        private const val EVENT = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item"
        private const val MINECRAFT = "net.minecraft.client.Minecraft"
    }

    private var generate = false
    private val notes = mutableListOf<ReportNote>()
    fun notes(): List<ReportNote> = notes.toList()

    private fun pkg(project: Path) = "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Project ItemColor implementations need a literal owning mod_id for their generated interface"
    }}.v2612.client"

    private fun itemColor(type: com.github.javaparser.resolution.types.ResolvedType): Boolean = runCatching {
        type.isReferenceType && type.asReferenceType().let { reference ->
            reference.qualifiedName == ITEM_COLOR || reference.allAncestors.any { it.qualifiedName == ITEM_COLOR }
        }
    }.getOrDefault(false)

    private fun isItemColorsAccessor(decl: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean {
        val ast = decl.toAst().orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return isItemColorsAccessorAst(ast)
    }

    private fun isItemColorsAccessorAst(type: ClassOrInterfaceDeclaration): Boolean {
        if (!type.isInterface || type.methods.size != 1 || type.fields.isNotEmpty()) return false
        val mixinAnn = type.getAnnotationByName("Mixin").orElse(null) ?: return false
        val targetExpr = when (mixinAnn) {
            is SingleMemberAnnotationExpr -> mixinAnn.memberValue
            is NormalAnnotationExpr -> mixinAnn.pairs.singleOrNull { it.nameAsString == "value" }?.value
            else -> null
        } as? ClassExpr ?: return false
        val targetFqn = runCatching { targetExpr.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return false
        if (targetFqn != ITEM_COLORS) return false
        val getter = type.methods.single()
        if (getter.parameters.isNotEmpty() || !getter.getAnnotationByName("Accessor").isPresent) return false
        val retType = runCatching { getter.type.resolve().asReferenceType() }.getOrNull() ?: return false
        if (retType.qualifiedName != "java.util.Map") return false
        val typeArgs = retType.typeParametersValues()
        return typeArgs.size == 2 &&
            typeArgs[0].isReferenceType && typeArgs[0].asReferenceType().qualifiedName in setOf("net.minecraft.world.item.Item", "net.minecraft.world.level.ItemLike") &&
            typeArgs[1].isReferenceType && typeArgs[1].asReferenceType().qualifiedName == ITEM_COLOR
    }

    fun retires(project: Path, unit: CompilationUnit, mixins: Neo2612GeneratedMixins): Boolean {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!isItemColorsAccessorAst(type)) return false
        val fqn = type.fullyQualifiedName.orElse(null) ?: return false
        val resourcesRoot = project.resolve("src/main/resources")
        if (resourcesRoot.isDirectory()) {
            Files.walk(resourcesRoot).use { stream ->
                stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".mixins.json") }.forEach { config ->
                    val pkg = Regex(""""package"\s*:\s*"([^"]+)"""").find(config.readText())?.groupValues?.get(1) ?: return@forEach
                    if (fqn.startsWith("$pkg.")) {
                        val rel = resourcesRoot.relativize(config).toString().replace('\\', '/')
                        mixins.retire(project, rel, fqn.removePrefix("$pkg."))
                    }
                }
            }
        }
        return true
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        if (ClientContracts.isLibrary(project)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        // ItemColor-typed colour arguments of item colour registrations: the item visual family's ColorFunction sink.
        // Skip wrapper-class registrations that delegate directly to LegacyItemColors.register(ItemColor, ItemLike...).
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getItemColors" && call.arguments.isEmpty()) {
                val declaring = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                if (declaring == MINECRAFT) {
                    val replacement = "${pkg(project)}.LegacyItemColors.instance()"
                    generate = true
                    actions += { call.replace(StaticJavaParser.parseExpression(replacement)) }
                    continue
                }
            }
            if (call.nameAsString != "register" || call.arguments.isEmpty()) continue
            if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != EVENT) continue
            val method = call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
            val isParamEvent = method?.parameters?.any {
                runCatching { it.type.resolve().let { t -> t.isReferenceType && t.asReferenceType().qualifiedName == EVENT } }.getOrDefault(false)
            } == true
            if (!isParamEvent) continue
            val color = call.getArgument(0)
            if (color is LambdaExpr || color is MethodReferenceExpr) continue
            val type = runCatching { color.calculateResolvedType() }.getOrNull()
                ?: throw IllegalArgumentException("Item colour registration `$call` passes a colour whose 1.21.1 type does not resolve")
            if (!itemColor(type)) continue
            val receiver = when (color) {
                is NameExpr, is FieldAccessExpr, is ObjectCreationExpr, is MethodCallExpr, is ThisExpr -> color.clone()
                else -> EnclosedExpr(color.clone())
            }
            notes += ReportNote("Item colours", "`$call`: the 1.21.1 ItemColor `$color` is registered as `${receiver}::getColor`, evaluated once at the " +
                "registration as 1.21.1 evaluated it, and called where 1.21.1 ItemColors#getColor called it")
            actions += { check(color.replace(MethodReferenceExpr(receiver, null, "getColor"))) { "Item colour argument left its registration: $call" } }
        }
        // Standalone ((AccessorItemColors) ics).accessor() calls -> (ics).entries() backed by LegacyItemColors.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.isNotEmpty()) continue
            val scope = call.scope.orElse(null) ?: continue
            val unwrappedScope = generateSequence<Expression>(scope) { e -> (e as? EnclosedExpr)?.inner }.last()
            val cast = unwrappedScope as? CastExpr ?: continue
            val accessorDecl = runCatching { cast.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (!isItemColorsAccessor(accessorDecl)) continue
            val accessorFqn = accessorDecl.qualifiedName
            generate = true
            actions += {
                val targetExpr = cast.expression.clone()
                val receiver = when (targetExpr) {
                    is NameExpr, is FieldAccessExpr, is MethodCallExpr, is ThisExpr -> targetExpr
                    else -> EnclosedExpr(targetExpr)
                }
                call.replace(MethodCallExpr(receiver, "entries"))
                unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == accessorFqn }
            }
        }
        // ItemColor and ItemColors references: the linked library rule retypes ItemColor when this mod links library client tables.
        if (linked()) return actions
        val isMixin = Neo2612EntityRendering.isMixinUnit(unit)
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter {
            (it.nameAsString == "ItemColor" && ClientContracts.qualified(it) == ITEM_COLOR) ||
                (!isMixin && it.nameAsString == "ItemColors" && ClientContracts.qualified(it) == ITEM_COLORS)
        }
        if (types.isEmpty()) return actions
        val colorReplacement = "${pkg(project)}.LegacyItemColors.ItemColor"
        val colorsReplacement = "${pkg(project)}.LegacyItemColors"
        val declarations = linkedMapOf<Node, MutableSet<String>>()
        for (type in types) {
            val isItemColors = type.nameAsString == "ItemColors"
            val replacement = if (isItemColors) colorsReplacement else colorReplacement
            if (type.findAncestor(ObjectCreationExpr::class.java).map { creation -> creation.type.findAll(ClassOrInterfaceType::class.java).any { it === type } }.orElse(false) ||
                type.findAncestor(MethodReferenceExpr::class.java).isPresent || type.findAncestor(ClassExpr::class.java).isPresent) {
                throw IllegalArgumentException("`${type.parentNode.orElse(type)}` names 1.21.1 ${type.nameAsString} in a creation, method reference or class literal, " +
                    "which has no proven printer transport onto the generated $replacement")
            }
            val declaration = ClientContracts.declarationOf(type)
            if (declaration != null) declarations.getOrPut(declaration) { linkedSetOf() } += type.nameAsString
            else actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(replacement)) }
        }
        for ((declaration, simples) in declarations) {
            val original = ClientContracts.declaredType(declaration)
            for (simple in simples) {
                val replacement = if (simple == "ItemColors") colorsReplacement else colorReplacement
                actions += { ClientContracts.retype(declaration, simple, replacement, original) }
            }
        }
        actions += { ClientContracts.dropUnused(unit, setOf("ItemColor", "ItemColors")) }
        generate = true
        notes += ReportNote("Item colours", "${unit.storage.map { it.fileName }.orElse("<source>")}: 1.21.1 ItemColor/ItemColors references become the generated " +
            "$colorsReplacement, preserving the single getColor signature and lookup contract")
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (!generate && !forceGenerate()) return emptyMap()
        val pkg = pkg(project)
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LibraryItemColors.java.template")).bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemColors.java") to template.replace("@PACKAGE@", pkg))
    }
}
