package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.resolution.TypeSolver

/** Bed, jukebox and block renderer calls whose 26.1.2 contract requires a position,
 * a different data owner, or an additional default component. */
internal object Neo2612BlockInteractionContracts {
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val BED = "net.minecraft.world.level.block.BedBlock"
    private const val PLAYABLE = "net.minecraft.world.item.JukeboxPlayable"
    private const val DISPATCHER = "net.minecraft.client.renderer.entity.EntityRenderDispatcher"
    private const val ITEM_RENDERER = "net.minecraft.client.renderer.entity.ItemRenderer"
    private const val MODEL_RESOLVER = "net.minecraft.client.renderer.item.ItemModelResolver"
    private const val RESPAWN = "net.minecraft.server.level.ServerPlayer.RespawnPosAngle"

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        fun owner(call: MethodCallExpr) = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
        val songHolders = mutableSetOf<String>()
        val calls = unit.findAll(MethodCallExpr::class.java)
        for (ctor in unit.findAll(ObjectCreationExpr::class.java)) {
            if (ctor.type.nameAsString != "RespawnPosAngle" || ctor.arguments.size != 2 ||
                runCatching { ctor.type.resolve().describe() }.getOrNull() != RESPAWN) continue
            // The old player respawn rotation always supplied pitch zero.
            actions += { ctor.addArgument(DoubleLiteralExpr("0.0F")) }
        }
        for (call in calls) {
            when (call.nameAsString) {
                "getRegistryAccess" -> if (call.arguments.isEmpty() && owner(call) == "net.neoforged.neoforge.event.TagsUpdatedEvent") {
                    actions += { call.setName("getRegistries") }
                }
                "distanceToSqr" -> if (call.arguments.size == 3 && owner(call) == DISPATCHER && call.scope.isPresent) {
                    actions += { call.setScope(MethodCallExpr(FieldAccessExpr(call.scope.get().clone(), "camera"), "position")) }
                }
                "unwrap" -> {
                    val song = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (song.nameAsString != "song" || song.arguments.isNotEmpty() || owner(song) != PLAYABLE ||
                        call.arguments.size != 1 || call.getArgument(0) !is MethodCallExpr) continue
                    val registry = call.getArgument(0).asMethodCallExpr()
                    if (registry.nameAsString != "registryAccess" || registry.arguments.isNotEmpty()) continue
                    // A direct holder no longer needs lookup. Preserve receiver and lookup evaluation order.
                    val type = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val helper = "modporter\$jukeboxSong"
                    if (songHolders.add(type.fullyQualifiedName.orElseThrow())) {
                        require(type.getMethodsByName(helper).isEmpty()) { "Song lookup helper already exists" }
                        actions += {
                            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                                private static <T> java.util.Optional<net.minecraft.core.Holder<T>> $helper(
                                        net.minecraft.core.Holder<T> song, net.minecraft.core.HolderLookup.Provider lookup) {
                                    java.util.Objects.requireNonNull(lookup);
                                    return java.util.Optional.of(song);
                                }
                            """.trimIndent()))
                        }
                    }
                    actions += {
                        check(call.replace(MethodCallExpr(helper).addArgument(song.clone()).addArgument(registry.clone())))
                    }
                }
                "canSetSpawn" -> {
                    if (call.arguments.size != 1 || owner(call) != BED) continue
                    val level = call.getArgument(0) as? NameExpr ?: continue
                    val guard = call.parentNode.orElse(null) as? UnaryExpr ?: continue
                    if (guard.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) continue
                    val branch = guard.parentNode.orElse(null) as? IfStmt ?: continue
                    if (branch.condition !== guard || branch.thenStmt.findAll(MethodCallExpr::class.java).none {
                            it.nameAsString == "explode" && it.scope.orElse(null)?.toString() == level.nameAsString
                        }) continue
                    val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    val sleep = method.findAll(MethodCallExpr::class.java).singleOrNull {
                        it.nameAsString == "startSleepInBed" && it.arguments.size == 1 && owner(it) == PLAYER
                    } ?: continue
                    val pos = sleep.getArgument(0) as? NameExpr ?: continue
                    val fixed = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        .singleOrNull { it.nameAsString == pos.nameAsString } ?: continue
                    if ((fixed.parentNode.orElse(null) as? VariableDeclarationExpr)?.isFinal != true ||
                        !fixed.begin.orElseThrow().isBefore(branch.begin.orElseThrow()) ||
                        !branch.begin.orElseThrow().isBefore(sleep.begin.orElseThrow())) continue
                    actions += {
                        check(guard.replace(StaticJavaParser.parseExpression<Expression>(
                            "$level.environmentAttributes().getValue(net.minecraft.world.attribute.EnvironmentAttributes.BED_RULE, $pos).explodes()")))
                    }
                }
                "getMessage" -> {
                    if (call.arguments.isNotEmpty()) continue
                    val ref = call.scope.orElse(null) as? NameExpr ?: continue
                    val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: continue
                    val left = lambda.parentNode.orElse(null) as? MethodCallExpr ?: continue
                    val sleep = left.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (lambda.parameters.singleOrNull()?.nameAsString != ref.nameAsString || left.nameAsString != "ifLeft" ||
                        sleep.nameAsString != "startSleepInBed" || owner(sleep) != PLAYER) continue
                    val guard = call.findAncestor(IfStmt::class.java).orElse(null)
                    actions += {
                        call.setName("message")
                        if (guard != null && guard.condition.toString() == "$ref != null" && guard.thenStmt.isAncestorOf(call)) {
                            guard.setCondition(StaticJavaParser.parseExpression("$ref != null && $ref.message() != null"))
                        }
                    }
                }
            }
        }
        val legacy = unit.imports.singleOrNull { it.nameAsString == ITEM_RENDERER }
        if (legacy != null) {
            val getters = calls.filter { it.nameAsString == "getItemRenderer" && it.arguments.isEmpty() &&
                owner(it) == "net.minecraft.client.Minecraft" }
            val button = unit.findAll(ClassOrInterfaceDeclaration::class.java).singleOrNull { type ->
                type.extendedTypes.any { runCatching { it.resolve().describe() }.getOrNull() == "net.minecraft.client.gui.components.ImageButton" }
            }
            val typesInUse = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).filter {
                it.nameAsString == "ItemRenderer" && runCatching { it.resolve().describe() }.getOrNull() == ITEM_RENDERER
            }
            if (typesInUse.isNotEmpty() && typesInUse.all { type ->
                    val parent = type.parentNode.orElse(null)
                    when (parent) {
                        is com.github.javaparser.ast.body.VariableDeclarator ->
                            getters.any { it === parent.initializer.orElse(null) } ||
                                button != null && parent.parentNode.orElse(null) is com.github.javaparser.ast.body.FieldDeclaration
                        is com.github.javaparser.ast.body.Parameter -> button != null && parent.parentNode.orElse(null) is com.github.javaparser.ast.body.ConstructorDeclaration
                        else -> false
                    }
                }) {
                actions += {
                    legacy.setName(MODEL_RESOLVER)
                    typesInUse.forEach { it.setName("ItemModelResolver") }
                    getters.forEach { it.setName("getItemModelResolver") }
                }
            }
            if (button != null) for (render in button.getMethodsByName("renderString")) {
                if (render.parameters.size != 3 || render.typeAsString != "void" ||
                    calls.none { it.nameAsString == "renderString" && it.arguments.size == 3 && owner(it) == button.fullyQualifiedName.orElse(null) }) continue
                actions += { render.annotations.removeIf { it.nameAsString == "Override" } }
            }
        }
        return actions
    }
}
