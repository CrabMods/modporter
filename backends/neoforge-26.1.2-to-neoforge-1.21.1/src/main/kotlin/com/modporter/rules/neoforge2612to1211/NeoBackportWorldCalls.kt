package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit

/** Direct calls only. Never infer the old arguments of an arbitrary forward rewrite. */
internal object NeoBackportWorldCalls {
    const val SECTION = "backport-world-calls"
    private const val MOB = "net.minecraft.world.entity.Mob"
    private const val LEASHABLE = "net.minecraft.world.entity.Leashable"
    private const val LOOT = "net.minecraft.world.level.storage.loot.LootContext"
    private const val PARAMS = "net.minecraft.world.level.storage.loot.parameters.LootContextParams"
    private const val KEY = "net.minecraft.util.context.ContextKey"
    private val leashNames = setOf("dropLeash", "removeLeash")
    private const val READER = "net.minecraft.world.level.LevelReader"
    private const val HEIGHT = "net.minecraft.world.level.LevelHeightAccessor"
    private val heightNames = setOf("getMinY", "getMaxY")

    fun candidate(source: String) = "dropLeash" in source || "removeLeash" in source ||
        "getOptionalParameter" in source || heightNames.any { it in source }

    fun edits(source: String, unit: CompilationUnit, starts: List<Int>, resolved: Boolean): List<Edit> {
        val edits = mutableListOf<Edit>()
        fun relevant(name: String): Boolean = when (name) {
            in leashNames -> MOB in source || LEASHABLE in source
            "getOptionalParameter" -> LOOT in source
            in heightNames -> READER in source || HEIGHT in source || "net.minecraft.world.level.*" in source
            else -> false
        }
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (!relevant(ref.identifier)) continue
            require(resolved && ref.resolve().declaringType().qualifiedName !in setOf(LEASHABLE, LOOT, MOB, READER, HEIGHT)) {
                "Native world method reference needs a function adapter"
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (!relevant(name)) continue
            val receiver = call.scope.orElse(null) ?: continue
            require(resolved) { "Source classpath required for $name" }
            val type = receiver.calculateResolvedType().describe()
            if (name in heightNames) {
                val method = call.resolve()
                val owner = method.declaringType().qualifiedName
                if (owner !in setOf(READER, HEIGHT) && type !in setOf(READER, HEIGHT)) continue
                require(type in setOf(READER, HEIGHT) && (owner == HEIGHT || owner == READER && name == "getMinY") &&
                    !method.isStatic && method.returnType.describe() == "int" && method.numberOfParams == 0 &&
                    !call.typeArguments.isPresent && call.arguments.isEmpty() && receiver.isNameExpr) {
                    "Unproved world height call: $name"
                }
                val pos = call.begin.orElseThrow()
                val end = call.end.orElseThrow()
                val offset = starts[pos.line - 1] + pos.column - 1
                val token = source.substring(offset, starts[end.line - 1] + end.column)
                val id = receiver.asNameExpr().nameAsString
                require(token == "$id.$name()") { "Noncanonical height call would lose source tokens" }
                // getMaxY is inclusive. Restrict the arithmetic expression to a value
                // context so it cannot replace a statement expression or void lambda.
                val target = if (name == "getMinY") "$id.getMinBuildHeight()" else {
                    require(call.parentNode.orElse(null) is BinaryExpr) { "Unproved maximum height value context" }
                    "($id.getMaxBuildHeight() - 1)"
                }
                edits += Edit(offset, token, target)
                continue
            }
            if (name in leashNames && type !in setOf(MOB, LEASHABLE) ||
                name == "getOptionalParameter" && type != LOOT) continue
            val method = call.resolve()
            require(!method.isStatic && !call.typeArguments.isPresent) { "Unexpected native $name binding" }
            val pos = call.name.begin.orElseThrow()
            val offset = starts[pos.line - 1] + pos.column - 1
            if (name in leashNames) {
                require(method.declaringType().qualifiedName == LEASHABLE && method.returnType.isVoid &&
                    method.numberOfParams == 0 && call.arguments.isEmpty()) { "Unproved Leashable.$name signature" }
                // 26.1.2 delegates with sync=true and dropItem=true/false respectively.
                // Keep target Mob virtual dispatch so it also clears the movement restriction.
                val end = call.end.orElseThrow()
                val token = source.substring(offset, starts[end.line - 1] + end.column)
                require(token == "$name()") { "Noncanonical leash call would lose source tokens" }
                edits += Edit(offset, token, "dropLeash(true, ${name == "dropLeash"})")
            } else {
                require(method.declaringType().qualifiedName == LOOT && method.numberOfParams == 1 &&
                    method.getParam(0).type.asReferenceType().qualifiedName == KEY &&
                    call.arguments.size == 1 && call.getArgument(0).isFieldAccessExpr) { "Unproved loot parameter read" }
                val key = call.getArgument(0).asFieldAccessExpr()
                val field = key.resolve().asField()
                require(field.isStatic && field.declaringType().qualifiedName == PARAMS &&
                    field.type.asReferenceType().qualifiedName == KEY &&
                    key.nameAsString in setOf("ATTACKING_ENTITY", "THIS_ENTITY")) {
                    "Loot parameter lacks a verified 1.21.1 counterpart"
                }
                edits += Edit(offset, name, "getParamOrNull")
            }
        }
        return edits
    }
}
