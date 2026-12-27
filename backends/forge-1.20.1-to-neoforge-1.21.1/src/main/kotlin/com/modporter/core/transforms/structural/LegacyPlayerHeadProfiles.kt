package com.modporter.core.transforms.structural

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.modporter.mapping.LegacyMembers
import com.modporter.mapping.TargetMembers

/** A fresh player head uses PROFILE. A copied CUSTOM_DATA tag cannot supply the skull texture. */
internal object LegacyPlayerHeadProfiles {
    const val RULE_ID = "legacy-player-head-profile"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val TAG = "net.minecraft.nbt.CompoundTag"
    private const val UTILS = "net.minecraft.nbt.NbtUtils"
    private const val PROFILE = "com.mojang.authlib.GameProfile"
    private const val RESOLVABLE = "net.minecraft.world.item.component.ResolvableProfile"
    private const val COMPONENTS = "net.minecraft.core.component.DataComponents"
    private val declarations = ProjectSourceDeclarations.EMPTY

    private val available by lazy {
        LegacyMembers.declaresMethod(UTILS, "writeGameProfile",
            "(Lnet/minecraft/nbt/CompoundTag;Lcom/mojang/authlib/GameProfile;)Lnet/minecraft/nbt/CompoundTag;") &&
            "(Lcom/mojang/authlib/GameProfile;)V" in TargetMembers.methodDescriptors(RESOLVABLE, "<init>") &&
            TargetMembers.fieldSignatures(COMPONENTS)["PROFILE"] ==
                "Lnet/minecraft/core/component/DataComponentType<Lnet/minecraft/world/item/component/ResolvableProfile;>;"
    }

    data class Plan(val text: String, val refused: List<Int>)

    fun plan(source: String): Plan {
        val unchanged = Plan(source, emptyList())
        if ("SkullOwner" !in source || "getOrCreateTag" !in source || "writeGameProfile" !in source) return unchanged
        val parsed = RecipeSurfaceSource.parse(StructuralRefactorPass(), source) ?: return unchanged
        val refused = mutableListOf<Int>()
        for (put in parsed.unit.findAll(MethodCallExpr::class.java)) {
            if (put.nameAsString != "put" || put.arguments.size != 2 ||
                (put.getArgument(0) as? StringLiteralExpr)?.value != "SkullOwner") continue
            val tag = put.scope.orElse(null) as? MethodCallExpr ?: continue
            if (tag.nameAsString != "getOrCreateTag" || tag.arguments.isNotEmpty()) continue
            val stack = tag.scope.orElse(null) as? NameExpr ?: continue
            val write = put.getArgument(1) as? MethodCallExpr ?: continue
            if (write.nameAsString != "writeGameProfile" || write.arguments.size != 2) continue
            val utils = write.scope.orElse(null) as? NameExpr ?: continue
            val profile = write.getArgument(1) as? NameExpr ?: continue
            if (!parsed.typing.isTypeName(utils.nameAsString, UTILS) || !stack.hasType(STACK)) continue
            if (!available || !parsed.provenWrite(put, stack, write, profile)) {
                refused += put.begin.get().line
                continue
            }
            parsed.replace(put, "${stack.nameAsString}.set($COMPONENTS.PROFILE, new $RESOLVABLE(${profile.nameAsString}))")
        }
        return if (refused.isEmpty()) Plan(checkNotNull(parsed.apply()), emptyList()) else Plan(source, refused)
    }

    private fun NameExpr.hasType(expected: String): Boolean {
        val binding = declarations.valueDeclaration(this) ?: return false
        return declarations.resolve(binding.type, binding.site) == ProjectSourceDeclarations.TypeRef.Named(expected)
    }

    private fun RecipeSurfaceSource.provenWrite(
        put: MethodCallExpr, stack: NameExpr, write: MethodCallExpr, profile: NameExpr
    ): Boolean {
        val statement = put.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return false
        val index = block.statements.indexOfFirst { it === statement }
        fun local(at: Int): VariableDeclarator? {
            val stmt = block.statements.getOrNull(at) as? ExpressionStmt ?: return null
            return (stmt.expression as? VariableDeclarationExpr)?.variables?.singleOrNull()
        }
        // Adjacent local initializers rule out intervening stores, aliases and null assignments.
        val item = local(index - 2) ?: return false
        val value = local(index - 1) ?: return false
        if (declarations.valueDeclaration(stack)?.site !== item || declarations.valueDeclaration(profile)?.site !== value ||
            !profile.hasType(PROFILE) || "\\u" in source || '\r' in source.replace("\r\n", "") ||
            unit.imports.any { it.name.identifier == "net" } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "net" } ||
            put.allContainedComments.isNotEmpty() || text(put).contains("/*") || text(put).contains("//")
        ) return false
        val owner = put.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        if (owner.parentNode.orElse(null) !== unit || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty()) return false
        val fresh = item.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        val head = fresh.arguments.singleOrNull() as? FieldAccessExpr ?: return false
        val items = head.scope as? NameExpr ?: return false
        if (fresh.anonymousClassBody.isPresent || !typing.isTypeName(fresh.type.asString(), STACK) ||
            !typing.isTypeName(items.nameAsString, "net.minecraft.world.item.Items") || head.nameAsString != "PLAYER_HEAD"
        ) return false
        val compound = write.getArgument(0) as? ObjectCreationExpr ?: return false
        if (compound.anonymousClassBody.isPresent || compound.arguments.isNotEmpty() ||
            !typing.isTypeName(compound.type.asString(), TAG)) return false
        val read = value.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (read.nameAsString != "getGameProfile" || read.arguments.isNotEmpty()) return false
        var receiver = read.scope.orElse(null) ?: return false
        while (receiver is EnclosedExpr) receiver = receiver.inner
        return when (receiver) {
            is CastExpr -> typing.isTypeName(receiver.type.asString(), PLAYER)
            is NameExpr -> receiver.hasType(PLAYER) || receiver.hasType("net.minecraft.server.level.ServerPlayer")
            else -> false
        }
    }
}
