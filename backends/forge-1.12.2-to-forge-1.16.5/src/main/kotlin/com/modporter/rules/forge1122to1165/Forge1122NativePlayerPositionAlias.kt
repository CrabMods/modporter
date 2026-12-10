package com.modporter.rules.forge1122to1165

import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.Type
import java.nio.file.Path
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver

/** Named player reads and the corresponding source type move together; mutations are never projected here. */
internal class Forge1122NativePlayerPositionAlias private constructor(
    val oldName: String, val newName: String, private val oldChain: List<String>, private val newChain: List<String>,
    private val role: Role,
) {
    private enum class Role { ABSTRACT_PLAYER, SERVER_PLAYER }
    val oldSimple = oldName.substringAfterLast('.')
    private val newSimple = newName.substringAfterLast('.')

    data class Rename(val span: Range, val old: String, val target: String)
    data class Plan(val renames: List<Rename>, val held: String? = null, val remaining: List<String> = emptyList())

    fun proveNativeRoles(legacy: TypeSolver, target: TypeSolver): Boolean = runCatching {
        fun witness(solver: TypeSolver, chain: List<String>, listener: String): Boolean {
            val players = chain.zipWithNext().all { (child,parent) ->
                solver.solveType(child).asClass().superClass.orElseThrow().qualifiedName == parent
            }
            if (!players) return false
            val owner = solver.solveType(chain.first()).asClass()
            return when(role) {
                Role.SERVER_PLAYER -> owner.interfaces.any { it.qualifiedName == listener }
                Role.ABSTRACT_PLAYER -> listOf("isCreative", "isSpectator").all { name ->
                    owner.declaredMethods.any { m -> m.name == name && m.numberOfParams == 0 &&
                        !m.isStatic && m.isAbstract && m.returnType.describe() == "boolean" }
                }
            }
        }
        witness(legacy,oldChain,"net.minecraft.inventory.IContainerListener") &&
            witness(target,newChain,"net.minecraft.inventory.container.IContainerListener")
    }.getOrDefault(false)

    fun plan(unit: CompilationUnit): Plan {
        val nativeImport = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == oldName }
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == oldSimple }
        fun describe(type: ClassOrInterfaceType) =
            runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
        fun nestedSlot(type: ClassOrInterfaceType): Boolean =
            (type.parentNode.orElse(null) as? ClassOrInterfaceType)?.scope?.orElse(null) === type
        val nestedTypes = types.filter(::nestedSlot)
        val owners = types.filterNot(::nestedSlot).map { it to describe(it) }
        val bound = owners.filter { it.second == oldName }.map { it.first }
        val nestedImports = unit.imports.filter { it.nameAsString.startsWith("$oldName.") }
        val explicitNative = nativeImport != null || bound.isNotEmpty() || nestedImports.isNotEmpty()
        if (!explicitNative) return Plan(emptyList())
        val reflective = unit.findAll(StringLiteralExpr::class.java).any { it.asString() == oldName }
        val staticName = unit.findAll(NameExpr::class.java).any { it.nameAsString == oldSimple && runCatching { it.resolve() }.isFailure }
        val qualifiedSymbol = unit.findAll(FieldAccessExpr::class.java).any { it.toString() == oldName }
        val adjacent = reflective || staticName || qualifiedSymbol || nestedImports.isNotEmpty() || nestedTypes.isNotEmpty()
        val remaining = if (adjacent && role == Role.ABSTRACT_PLAYER)
            listOf("Legacy native player static, reflective, or nested owner requires an independent API proof") else emptyList()
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf(oldSimple, newSimple) } ||
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$newSimple") && it.nameAsString != newName })
            return Plan(emptyList(),"Authored type/name shadows native server-player alias")
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == newSimple && describe(it) != newName } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == newSimple && runCatching { it.resolve() }.isFailure })
            return Plan(emptyList(),"Existing name is not the verified target server-player type")
        if (owners.any { it.second == null } ||
            (adjacent && role == Role.SERVER_PLAYER))
            return Plan(emptyList(),"Unresolved or static native server-player type use")
        if (bound.any { it.scope.isEmpty && nativeImport == null })
            return Plan(emptyList(),"Native server-player type has no exact import or qualification")
        val renames = bound.map {
            val replacement = if (adjacent && it.scope.isEmpty) newName else newSimple
            Rename(it.name.range.orElseThrow(),oldSimple,replacement)
        }.toMutableList()
        if (nativeImport != null && !adjacent) renames += Rename(nativeImport.name.range.orElseThrow(),oldName,newName)
        return Plan(renames.distinct(),remaining=remaining)
    }

    /** The qualifier must use a type slot that this exact transaction also migrates. */
    fun receiverMoves(field: FieldAccessExpr, sameUnit: Plan?, producerPlan: (Path) -> Plan?): Boolean {
        var receiver = field.scope
        while (receiver.isEnclosedExpr) receiver = receiver.asEnclosedExpr().inner
        val source = runCatching { receiver.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
        if (source != oldName) return false
        fun owns(type: Type?, plan: Plan?) = type != null && plan?.held == null && plan?.renames.orEmpty().any { rename ->
            type.findAll(ClassOrInterfaceType::class.java).any { it.name.range.orElse(null) == rename.span &&
                rename.old == oldSimple }
        }
        if (receiver.isCastExpr) return owns(receiver.asCastExpr().type, sameUnit)
        val declaration = runCatching {
            when {
                receiver.isNameExpr -> receiver.asNameExpr().resolve().toAst().orElse(null)
                receiver.isFieldAccessExpr -> receiver.asFieldAccessExpr().resolve().toAst().orElse(null)
                receiver.isMethodCallExpr -> receiver.asMethodCallExpr().resolve().toAst().orElse(null)
                else -> null
            }
        }.getOrNull() ?: return false
        val ownerUnit = declaration.findCompilationUnit().orElse(null) ?: return false
        val plan = if (ownerUnit === field.findCompilationUnit().orElse(null)) sameUnit else {
            val observedPath = ownerUnit.storage.orElse(null)?.path ?: return false
            producerPlan(observedPath)
        }
        val type = when (declaration) {
            is Parameter -> declaration.type
            is VariableDeclarator -> declaration.type
            is VariableDeclarationExpr -> {
                val name = if (receiver.isNameExpr) receiver.asNameExpr().nameAsString else return false
                declaration.variables.singleOrNull { it.nameAsString == name }?.type
            }
            is MethodDeclaration -> declaration.type
            is FieldDeclaration -> {
                val name = when {
                    receiver.isNameExpr -> receiver.asNameExpr().nameAsString
                    receiver.isFieldAccessExpr -> receiver.asFieldAccessExpr().nameAsString
                    else -> return false
                }
                declaration.variables.singleOrNull { it.nameAsString == name }?.type
            }
            else -> null
        }
        return owns(type,plan)
    }
    companion object {
        private const val ROOT = "net.minecraft.entity.Entity"
        private const val OLD_LIVING = "net.minecraft.entity.EntityLivingBase"
        private const val NEW_LIVING = "net.minecraft.entity.LivingEntity"
        private const val OLD_PLAYER = "net.minecraft.entity.player.EntityPlayer"
        private const val NEW_PLAYER = "net.minecraft.entity.player.PlayerEntity"
        private const val OLD_SERVER = "net.minecraft.entity.player.EntityPlayerMP"
        private const val NEW_SERVER = "net.minecraft.entity.player.ServerPlayerEntity"
        val SERVER = Forge1122NativePlayerPositionAlias(OLD_SERVER,NEW_SERVER,
            listOf(OLD_SERVER,OLD_PLAYER,OLD_LIVING,ROOT),listOf(NEW_SERVER,NEW_PLAYER,NEW_LIVING,ROOT),Role.SERVER_PLAYER)
        val PLAYER = Forge1122NativePlayerPositionAlias(OLD_PLAYER,NEW_PLAYER,
            listOf(OLD_PLAYER,OLD_LIVING,ROOT),listOf(NEW_PLAYER,NEW_LIVING,ROOT),Role.ABSTRACT_PLAYER)
        val families = listOf(SERVER,PLAYER)
    }
}
