package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Missing target methods, not aliases. A material or rendering query cannot
 * stand in for solidity, nor does a light status flag initialize light sources. */
internal object Forge1192WorldCallDiagnostics : Pass {
    override val name = "Forge 1.19.2 world call diagnostics"
    override val order = 102
    private const val SOLID = "forge1192-block-state-solidity"
    private const val LIGHT = "forge1192-chunk-light-sources"
    private const val REPLACE = "forge1192-block-state-replacement"
    private const val STATE = "net.minecraft.world.level.block.state.BlockState"
    private const val CHUNK = "net.minecraft.world.level.chunk.LevelChunk"
    private const val PACKET = "forge1192-entity-spawn-packet"
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private val packetNames = setOf("net", "Entity")
    private const val MODEL_RESULT = "forge1192-modify-baking-result"
    private const val MODEL_EVENT = "net.minecraftforge.client.event.ModelEvent"
    private const val MODEL_MEMBER = "ModifyBakingResult"
    private const val TOOLTIP_IMAGE = "forge1192-tooltip-image"
    private const val TOOLTIP = "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent"
    private const val TOOLTIP_FONT = "net.minecraft.client.gui.Font"
    private const val TOOLTIP_GUI = "net.minecraft.client.gui.GuiGraphics"
    private val tooltipTypes = setOf(TOOLTIP, TOOLTIP_FONT, TOOLTIP_GUI)
    private val tooltipNames = tooltipTypes.map { it.substringAfterLast('.') }.toSet() + "net"
    private const val DECORATOR = "forge1192-item-decorator-render"
    private val decoratorTypes = setOf(
        "net.minecraftforge.client.IItemDecorator",
        "net.minecraft.client.gui.GuiGraphics",
        "net.minecraft.client.gui.Font",
        "net.minecraft.world.item.ItemStack",
    )
    private val decoratorNames = decoratorTypes.map { it.substringAfterLast('.') }.toSet() + "net"
    private val graphicsSignature = listOf("GuiGraphics", "Font", "ItemStack", "int", "int", "float")
    private const val BUTTON_FACTORY = "forge1192-button-builder-factory"
    private val buttonTypes = setOf("net.minecraft.client.gui.components.Button", "net.minecraft.network.chat.Component")
    private val buttonNames = setOf("net", "Button", "Component")
    private const val FIGHT_WRITE = "forge1192-server-level-fight-write"
    private const val ARENA_CHECK = "forge1192-dragon-fight-arena-check"
    private const val SERVER = "net.minecraft.server.level.ServerLevel"
    private const val FEATURES = "forge1192-server-level-features"
    private const val SEQUENCES = "forge1192-server-level-random-sequences"
    private val levelNames = setOf("net", "ServerLevel")
    private const val TELEPORT = "forge1192-server-player-teleport"
    private const val PLAYER = "net.minecraft.server.level.ServerPlayer"
    private val travelTypes = setOf(PLAYER, SERVER)
    private val travelNames = setOf("net", "ServerPlayer", "ServerLevel")
    private const val FIGHT = "net.minecraft.world.level.dimension.end.EndDragonFight"
    private val fightTypes = setOf(SERVER, FIGHT)
    private val fightNames = setOf("net", "ServerLevel", "EndDragonFight")
    private const val ORIGIN_READ = "forge1192-ender-dragon-origin-read"
    private const val ORIGIN_WRITE = "forge1192-ender-dragon-origin-write"
    private const val DRAGON = "net.minecraft.world.entity.boss.enderdragon.EnderDragon"
    private const val POSITION = "net.minecraft.core.BlockPos"
    private val originTypes = setOf(DRAGON, POSITION)
    private val originNames = setOf("net", "EnderDragon", "BlockPos")
    override val registeredRuleIds = setOf(
        SOLID, LIGHT, PACKET, DECORATOR, REPLACE, BUTTON_FACTORY, FIGHT_WRITE, ARENA_CHECK,
        ORIGIN_READ, ORIGIN_WRITE, TELEPORT, FEATURES, SEQUENCES, MODEL_RESULT, TOOLTIP_IMAGE,
    )
    private val owners = setOf(STATE, CHUNK)
    private val reserved = setOf("net", "BlockState", "LevelChunk")

    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)

    private fun inspect(root: Path): PassResult {
        val none = PassResult(name, emptyList())
        val ordinary = Forge1192JavaSources.snapshotWithPeers(root)
        val witness = if (ordinary == null) Forge1192JavaSources.coordinateWitness(root) else null
        // Nested sources can disprove a native owner, never contribute diagnostics.
        val sources = ordinary ?: witness?.java ?: return none
        val main = root.resolve("src/main/java")
        val candidates = sources.filter { (file, source) ->
            file.startsWith(main) && ("isSolid" in source || "canBeReplaced" in source || "initializeLightSources" in source) &&
                "\\u" !in source && source.none(Character::isIdentifierIgnorable)
        }
        val calls = if (candidates.isNotEmpty() && Forge1192NativeOwnerCensus.conflict(root, owners) == null)
            candidates else emptyMap()

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val refusals = mutableListOf<RuleRefusal>()
        for ((file, source) in calls) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            if (!closedNames(unit, reserved)) continue
            for (host in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty()) continue
                for (method in host.methods) {
                    val body = method.body.orElse(null) ?: continue
                    for (call in body.findAll(MethodCallExpr::class.java)) {
                        val rule = when (call.nameAsString) {
                            "isSolid" -> SOLID
                            "canBeReplaced" -> REPLACE
                            "initializeLightSources" -> LIGHT
                            else -> continue
                        }
                        if (call.arguments.isNotEmpty() || call.typeArguments.isPresent) continue
                        val receiver = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
                        val query = rule != LIGHT
                        val statement = directStatement(call, query) ?: continue
                        val owner = if (query) STATE else CHUNK
                        if (!bound(unit, method, body, statement, receiver, owner, allowQualified = true)) continue
                        val line = call.name.begin.orElse(null)?.line ?: continue
                        val reason = when (rule) {
                            SOLID -> "BlockState.isSolid() is unavailable on Forge 1.19.2; " +
                                "no proven equivalent solidity test."
                            REPLACE -> "BlockState.canBeReplaced() is unavailable on Forge 1.19.2; " +
                                "the BlockPlaceContext and Fluid overloads need caller intent. No argument inferred."
                            else -> "LevelChunk.initializeLightSources() is unavailable on Forge 1.19.2; " +
                                "light status flags do not initialize light sources."
                        }
                        refusals += RuleRefusal(rule, file, line, reason)
                    }
                }
            }
        }
        refusals += packetRefusals(root, main, sources, parser)
        refusals += decoratorRefusals(root, main, sources, parser)
        refusals += modelRefusals(root, main, sources, parser)
        refusals += tooltipRefusals(root, main, sources, parser)
        refusals += buttonRefusals(root, main, sources, parser)
        refusals += fightRefusals(root, main, sources, parser)
        refusals += serverRefusals(root, main, sources, parser)
        if (refusals.isEmpty()) return none
        val stable = if (witness == null) sources == Forge1192JavaSources.snapshotWithPeers(root)
            else witness == Forge1192JavaSources.coordinateWitness(root)
        if (!stable) return none
        return PassResult(name, emptyList(), refusals = refusals)
    }

    // The earlier event exposes the mutable map before the missing-model lookup.
    // Forge 1.19.2 has already selected that model when it posts BakingCompleted.
    // Even identical getModels signatures cannot justify renaming the event.
    private fun modelRefusals(
        root: Path, main: Path, sources: Map<Path, String>, parser: JavaParser,
    ): List<RuleRefusal> {
        val candidates = sources.filter { (file, text) ->
            file.startsWith(main) && MODEL_MEMBER in text &&
                "\\u" !in text && text.none(Character::isIdentifierIgnorable)
        }
        if (candidates.isEmpty()) return emptyList()
        val owners = setOf("$MODEL_EVENT.$MODEL_MEMBER", "$MODEL_EVENT\$$MODEL_MEMBER")
        if (Forge1192NativeOwnerCensus.conflict(root, owners) != null) return emptyList()
        val missing = mutableListOf<RuleRefusal>()
        for ((file, text) in candidates) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            val line = modelLine(root, unit) ?: continue
            missing += RuleRefusal(MODEL_RESULT, file, line,
                "ModelEvent.ModifyBakingResult is unavailable on Forge 1.19.2; " +
                    "BakingCompleted fires at a different point in the model reload. No event substituted.")
        }
        return missing
    }

    private fun modelLine(root: Path, unit: CompilationUnit): Int? {
        val member = "$MODEL_EVENT.$MODEL_MEMBER"
        // Even an unused single-type import must resolve. Report that dependency,
        // not an invented binding for a same-named member in the class body.
        val direct = unit.imports.firstOrNull { !it.isAsterisk && it.nameAsString == member }
        if (direct != null) return direct.name.begin.orElse(null)?.line
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty()) return null
        val wildcards = unit.imports.filter { it.isAsterisk }
        val explicit = unit.imports.filterNot { it.isAsterisk }
        val imported = explicit.filter { it.name.identifier == "ModelEvent" }
        val outer = imported.singleOrNull()?.let { !it.isStatic && it.nameAsString == MODEL_EVENT } == true
        fun byDemand(name: String, owner: String): Boolean {
            val star = wildcards.singleOrNull() ?: return false
            if (star.nameAsString != owner || (star.isStatic && owner != MODEL_EVENT) ||
                explicit.any { it.name.identifier == name }) return false
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
            return Forge1192NativeOwnerCensus.conflict(root, setOf("$pkg.$name")) == null
        }
        for (type in host.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != MODEL_MEMBER) continue
            val rootName = when (type.nameWithScope) {
                member -> if (wildcards.isEmpty() && explicit.none { it.name.identifier == "net" }) "net" else continue
                "ModelEvent.$MODEL_MEMBER" ->
                    if (outer || byDemand("ModelEvent", MODEL_EVENT.substringBeforeLast('.'))) "ModelEvent" else continue
                MODEL_MEMBER -> if (byDemand(MODEL_MEMBER, MODEL_EVENT)) MODEL_MEMBER else continue
                else -> continue
            }
            if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == rootName } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString == rootName }) continue
            // A nested or anonymous class may inherit a different type of that name.
            if (!inModelHost(type, host)) continue
            return type.name.begin.orElse(null)?.line
        }
        return null
    }

    private fun inModelHost(type: ClassOrInterfaceType, host: ClassOrInterfaceDeclaration): Boolean {
        var node: Node? = type.parentNode.orElse(null)
        while (node != null && node !== host) {
            if (node is TypeDeclaration<*> || node is ObjectCreationExpr && node.anonymousClassBody.isPresent) return false
            node = node.parentNode.orElse(null)
        }
        return node === host
    }

    // Both contracts require ServerLevel. An unrelated shadow of ServerPlayer
    // can veto the teleport finding, but must not hide a direct level query.
    private fun serverRefusals(
        root: Path, main: Path, sources: Map<Path, String>, parser: JavaParser,
    ): List<RuleRefusal> {
        fun hasRead(text: String) = "enabledFeatures" in text || "getRandomSequences" in text
        val candidates = sources.filter { (file, source) ->
            file.startsWith(main) && ("teleportTo" in source || hasRead(source)) &&
                "\\u" !in source && source.none(Character::isIdentifierIgnorable)
        }
        val checkTravel = candidates.values.any { "teleportTo" in it } &&
            Forge1192NativeOwnerCensus.conflict(root, travelTypes) == null
        val checkReads = candidates.values.any { hasRead(it) } &&
            Forge1192NativeOwnerCensus.conflict(root, setOf(SERVER)) == null
        if (!checkTravel && !checkReads) return emptyList()
        val missing = mutableListOf<RuleRefusal>()
        for ((file, source) in candidates) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            val travel = checkTravel && "teleportTo" in source && closedNames(unit, travelNames)
            val reads = checkReads && hasRead(source) && closedNames(unit, levelNames)
            if (!travel && !reads) continue
            val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            if (host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty()) continue
            for (method in host.methods) {
                val body = method.body.orElse(null) ?: continue
                for (statement in body.statements) {
                    if (reads && statement is ReturnStmt) {
                        levelReadRefusal(unit, file, method, body, statement)?.let { missing += it }
                    }
                    // Do not discard argument evaluation to fit the older overload.
                    if (!travel || statement !is ExpressionStmt) continue
                    val call = statement.expression as? MethodCallExpr ?: continue
                    if (call.nameAsString != "teleportTo" || call.typeArguments.isPresent || call.arguments.size != 7) continue
                    val player = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
                    val world = (call.arguments[0] as? NameExpr)?.nameAsString ?: continue
                    if (!bound(unit, method, body, statement, player, PLAYER, allowQualified = false) ||
                        !bound(unit, method, body, statement, world, SERVER, allowQualified = false)) continue
                    val line = call.name.begin.orElse(null)?.line ?: continue
                    missing += RuleRefusal(TELEPORT, file, line,
                        "ServerPlayer.teleportTo has no seven-argument overload on Forge 1.19.2; " +
                            "the six-argument ServerLevel overload has no slot for the extra argument. No argument removed.")
                }
            }
        }
        return missing
    }

    private fun levelReadRefusal(
        unit: CompilationUnit, file: Path, method: MethodDeclaration, body: BlockStmt, statement: ReturnStmt,
    ): RuleRefusal? {
        val call = statement.expression.orElse(null) as? MethodCallExpr ?: return null
        if (call.typeArguments.isPresent || call.arguments.isNotEmpty()) return null
        val receiver = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val line = call.name.begin.orElse(null)?.line ?: return null
        if (!bound(unit, method, body, statement, receiver, SERVER, allowQualified = false)) return null
        return when (call.nameAsString) {
            "enabledFeatures" -> RuleRefusal(FEATURES, file, line,
                "ServerLevel.enabledFeatures() is unavailable on Forge 1.19.2; no feature flags inferred.")
            "getRandomSequences" -> RuleRefusal(SEQUENCES, file, line,
                "ServerLevel.getRandomSequences() is unavailable on Forge 1.19.2; " +
                    "getRandom() returns a RandomSource, not the sequence registry.")
            else -> null
        }
    }

    // A fight and its origin are separate contracts. Check their owners
    // independently: a shadow of one must not silence the other.
    private fun fightRefusals(
        root: Path, main: Path, sources: Map<Path, String>, parser: JavaParser,
    ): List<RuleRefusal> {
        fun hasFightCall(source: String) = "setDragonFight" in source || "skipArenaLoadedCheck" in source
        fun hasOriginCall(source: String) = "getFightOrigin" in source || "setFightOrigin" in source
        val candidates = sources.filter { (file, source) ->
            file.startsWith(main) && (hasFightCall(source) || hasOriginCall(source)) &&
                "\\u" !in source && source.none(Character::isIdentifierIgnorable)
        }
        val checkFight = candidates.values.any { hasFightCall(it) } &&
            Forge1192NativeOwnerCensus.conflict(root, fightTypes) == null
        val checkOrigin = candidates.values.any { hasOriginCall(it) } &&
            Forge1192NativeOwnerCensus.conflict(root, originTypes) == null
        if (!checkFight && !checkOrigin) return emptyList()

        val missing = mutableListOf<RuleRefusal>()
        for ((file, source) in candidates) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            val fights = checkFight && hasFightCall(source) && closedNames(unit, fightNames)
            val origins = checkOrigin && hasOriginCall(source) && closedNames(unit, originNames) &&
                originTypes.all { owner ->
                    unit.imports.singleOrNull { it.name.identifier == owner.substringAfterLast('.') }?.nameAsString == owner
                }
            if (!fights && !origins) continue
            val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            if (host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty()) continue
            for (method in host.methods) {
                val body = method.body.orElse(null) ?: continue
                for (statement in body.statements) {
                    if (statement !is ExpressionStmt) continue
                    if (origins) originRefusal(unit, file, method, body, statement)?.let { missing += it }
                    if (!fights) continue
                    val call = statement.expression as? MethodCallExpr ?: continue
                    if (call.typeArguments.isPresent) continue
                    val receiver = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
                    val line = call.name.begin.orElse(null)?.line ?: continue
                    when (call.nameAsString) {
                        "setDragonFight" -> {
                            val fight = call.arguments.singleOrNull() as? NameExpr ?: continue
                            if (!bound(unit, method, body, statement, receiver, SERVER, allowQualified = false) ||
                                !bound(unit, method, body, statement, fight.nameAsString, FIGHT, allowQualified = false)) continue
                            missing += RuleRefusal(FIGHT_WRITE, file, line,
                                "ServerLevel.setDragonFight(EndDragonFight) is unavailable on Forge 1.19.2; " +
                                    "reading the current fight does not install a new one.")
                        }
                        "skipArenaLoadedCheck" -> {
                            if (call.arguments.isNotEmpty() ||
                                !bound(unit, method, body, statement, receiver, FIGHT, allowQualified = false)) continue
                            missing += RuleRefusal(ARENA_CHECK, file, line,
                                "EndDragonFight.skipArenaLoadedCheck() is unavailable on Forge 1.19.2; " +
                                    "dropping this call would change arena loading behavior.")
                        }
                    }
                }
            }
        }
        return missing
    }

    // Restrict the read to a directly initialized BlockPos and the write
    // to a bare statement. A constant origin is not a stateful property.
    private fun originRefusal(
        unit: CompilationUnit, file: Path, method: MethodDeclaration, body: BlockStmt, statement: ExpressionStmt,
    ): RuleRefusal? {
        val expr = statement.expression
        val call = when (expr) {
            is VariableDeclarationExpr -> {
                val local = expr.variables.singleOrNull() ?: return null
                if (local.type.toString() != "BlockPos") return null
                val read = local.initializer.orElse(null) as? MethodCallExpr ?: return null
                if (read.nameAsString != "getFightOrigin" || read.arguments.isNotEmpty()) return null
                read
            }
            is MethodCallExpr -> {
                if (expr.nameAsString != "setFightOrigin") return null
                val pos = expr.arguments.singleOrNull() as? NameExpr ?: return null
                if (!bound(unit, method, body, statement, pos.nameAsString, POSITION, allowQualified = false)) return null
                expr
            }
            else -> return null
        }
        if (call.typeArguments.isPresent) return null
        val dragon = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        if (!bound(unit, method, body, statement, dragon, DRAGON, allowQualified = false)) return null
        val line = call.name.begin.orElse(null)?.line ?: return null
        return if (expr is VariableDeclarationExpr)
            RuleRefusal(ORIGIN_READ, file, line,
                "EnderDragon.getFightOrigin() is unavailable on Forge 1.19.2; " +
                    "a fixed position cannot represent a per-dragon origin.")
        else
            RuleRefusal(ORIGIN_WRITE, file, line,
                "EnderDragon.setFightOrigin(BlockPos) is unavailable on Forge 1.19.2; " +
                    "dropping this call would discard the origin update.")
    }

    // A standalone factory is not a Screen. An older widget constructor
    // alone does not prove the same narration or tooltip behavior.
    private fun buttonRefusals(
        root: Path, main: Path, sources: Map<Path, String>, parser: JavaParser,
    ): List<RuleRefusal> {
        val candidates = sources.filter { (file, source) ->
            file.startsWith(main) && "Button" in source && "builder" in source && "bounds" in source &&
                "\\u" !in source && source.none(Character::isIdentifierIgnorable)
        }
        if (candidates.isEmpty() || Forge1192NativeOwnerCensus.conflict(root, buttonTypes) != null)
            return emptyList()

        val missing = mutableListOf<RuleRefusal>()
        for ((file, source) in candidates) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            if (!closedNames(unit, buttonNames) || buttonTypes.any { owner ->
                    unit.imports.singleOrNull { it.name.identifier == owner.substringAfterLast('.') }?.nameAsString != owner
                }) continue
            val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            if (!host.isFinal || host.isInterface || host.extendedTypes.isNotEmpty() ||
                host.implementedTypes.isNotEmpty() || host.typeParameters.isNotEmpty() ||
                host.fields.any { field -> field.variables.any { it.nameAsString == "Button" } } ||
                host.findAll(AnnotationExpr::class.java).isNotEmpty()) continue
            for (method in host.methods) {
                val builder = directButtonFactory(method) ?: continue
                val line = builder.name.begin.orElse(null)?.line ?: continue
                missing += RuleRefusal(BUTTON_FACTORY, file, line,
                    "Button.builder(Component, Button.OnPress) is unavailable on Forge 1.19.2; " +
                        "review the widget construction, tooltip and narration explicitly. No constructor inferred.")
            }
        }
        return missing
    }

    private fun directButtonFactory(method: MethodDeclaration): MethodCallExpr? {
        if (!method.isStatic || method.type.toString() != "Button" || method.receiverParameter.isPresent ||
            method.typeParameters.isNotEmpty() || method.parameters.any { it.isVarArgs }) return null
        val types = method.parameters.associate { it.nameAsString to it.type.toString() }
        if (types.size != method.parameters.size || "Button" in types) return null
        val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val build = statement.expression.orElse(null) as? MethodCallExpr ?: return null
        val bounds = build.scope.orElse(null) as? MethodCallExpr ?: return null
        val builder = bounds.scope.orElse(null) as? MethodCallExpr ?: return null
        if (build.nameAsString != "build" || build.arguments.isNotEmpty() ||
            bounds.nameAsString != "bounds" || bounds.arguments.size != 4 ||
            builder.nameAsString != "builder" || builder.arguments.size != 2 ||
            listOf(build, bounds, builder).any { it.typeArguments.isPresent } ||
            (builder.scope.orElse(null) as? NameExpr)?.nameAsString != "Button") return null
        val label = builder.arguments[0] as? NameExpr ?: return null
        val action = builder.arguments[1] as? NameExpr ?: return null
        if (types[label.nameAsString] != "Component" || types[action.nameAsString] != "Button.OnPress") return null
        for (value in bounds.arguments) {
            if (value.isIntegerLiteralExpr) continue
            val name = value as? NameExpr ?: return null
            if (types[name.nameAsString] != "int") return null
        }
        return builder
    }

    // Both versions have a default renderImage, but only the six-parameter
    // method is dispatched on 1.19.2. Replacing virtual GuiGraphics operations
    // with static helpers, or simply dropping the old override, loses behavior.
    private fun tooltipRefusals(
        root: Path, main: Path, sources: Map<Path, String>, parser: JavaParser,
    ): List<RuleRefusal> {
        val candidates = sources.filter { (file, text) ->
            file.startsWith(main) && "ClientTooltipComponent" in text && "GuiGraphics" in text &&
                "renderImage" in text && "\\u" !in text && text.none(Character::isIdentifierIgnorable)
        }
        if (candidates.isEmpty() || Forge1192NativeOwnerCensus.conflict(root, tooltipTypes) != null)
            return emptyList()

        val missing = mutableListOf<RuleRefusal>()
        for ((file, text) in candidates) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            if (!closedNames(unit, tooltipNames)) continue
            fun matchesType(spelling: String, owner: String): Boolean {
                if (spelling == owner) return true
                return spelling == owner.substringAfterLast('.') &&
                    unit.imports.singleOrNull { it.name.identifier == spelling }?.nameAsString == owner
            }
            for (host in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (host.isInterface || host.extendedTypes.isNotEmpty() || !plainEnclosingTypes(host, unit)) continue
                val base = host.implementedTypes.singleOrNull() ?: continue
                if (!matchesType(base.asString(), TOOLTIP)) continue
                for (method in host.methods) {
                    if (method.nameAsString != "renderImage" || !method.isPublic || method.isStatic ||
                        !method.type.isVoidType || !method.body.isPresent || method.typeParameters.isNotEmpty() ||
                        method.receiverParameter.isPresent) continue
                    val params = method.parameters
                    if (params.size != 4 || params.any { it.isVarArgs } ||
                        !matchesType(params[0].typeAsString, TOOLTIP_FONT) || params[1].typeAsString != "int" ||
                        params[2].typeAsString != "int" || !matchesType(params[3].typeAsString, TOOLTIP_GUI)) continue
                    val line = method.name.begin.orElse(null)?.line ?: continue
                    missing += RuleRefusal(TOOLTIP_IMAGE, file, line,
                        "ClientTooltipComponent.renderImage(Font, int, int, GuiGraphics) does not override " +
                            "the Forge 1.19.2 callback. The six-argument default draws nothing. " +
                            "Review the rendering code; no replacement inferred.")
                }
            }
        }
        return missing
    }

    // A lexical outer class can contribute inherited types which shadow imports.
    // Do not infer the contract through anonymous classes, local types or bases.
    private fun plainEnclosingTypes(host: ClassOrInterfaceDeclaration, unit: CompilationUnit): Boolean {
        var parent = host.parentNode.orElse(null)
        while (parent is ClassOrInterfaceDeclaration) {
            if (parent.extendedTypes.isNotEmpty() || parent.implementedTypes.isNotEmpty()) return false
            parent = parent.parentNode.orElse(null)
        }
        return parent === unit
    }

    // Removing GuiGraphics would discard the rendering context. Report the
    // incompatible interface contract; do not change the signature or body.
    private fun decoratorRefusals(
        root: Path, main: Path, sources: Map<Path, String>, parser: JavaParser,
    ): List<RuleRefusal> {
        val candidates = sources.filter { (file, source) ->
            file.startsWith(main) && "implements" in source && "IItemDecorator" in source &&
                "GuiGraphics" in source && "\\u" !in source && source.none(Character::isIdentifierIgnorable)
        }
        if (candidates.isEmpty() || Forge1192NativeOwnerCensus.conflict(root, decoratorTypes) != null)
            return emptyList()

        val missing = mutableListOf<RuleRefusal>()
        for ((file, source) in candidates) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            if (!closedNames(unit, decoratorNames) || decoratorTypes.any { owner ->
                    unit.imports.singleOrNull { it.name.identifier == owner.substringAfterLast('.') }?.nameAsString != owner
                }) continue
            val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            if (host.isInterface || host.isAbstract || host.extendedTypes.isNotEmpty() ||
                host.implementedTypes.singleOrNull()?.toString() != "IItemDecorator") continue
            val method = host.methods.singleOrNull { it.nameAsString == "render" } ?: continue
            if (!method.isPublic || method.isStatic || !method.body.isPresent || method.type.toString() != "boolean" ||
                method.typeParameters.isNotEmpty() || method.receiverParameter.isPresent ||
                method.parameters.any { it.isVarArgs } || method.parameters.map { it.type.toString() } != graphicsSignature)
                continue
            if (host.findAll(AnnotationExpr::class.java).any {
                    it.parentNode.orElse(null) !== method ||
                        (it.nameAsString != "Override" && it.nameAsString != "java.lang.Override")
                }) continue
            val line = method.name.begin.orElse(null)?.line ?: continue
            missing += RuleRefusal(DECORATOR, file, line,
                "IItemDecorator.render(Font, ItemStack, int, int, float) is required on Forge 1.19.2; " +
                    "the GuiGraphics overload does not implement it. Review the rendering code explicitly.")
        }
        return missing
    }

    // An abstract API slot is a compile-time obligation. A vanilla packet
    // and a mod-specific payload are not interchangeable; infer neither.
    private fun packetRefusals(
        root: Path, main: Path, sources: Map<Path, String>, parser: JavaParser,
    ): List<RuleRefusal> {
        val candidates = sources.filter { (file, source) ->
            file.startsWith(main) && "extends" in source && "Entity" in source &&
                "\\u" !in source && source.none(Character::isIdentifierIgnorable)
        }
        if (candidates.isEmpty() || Forge1192NativeOwnerCensus.conflict(root, setOf(ENTITY)) != null)
            return emptyList()

        val missing = mutableListOf<RuleRefusal>()
        for ((file, source) in candidates) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElse(null) ?: continue
            if (!closedNames(unit, packetNames)) continue
            val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            if (host.isInterface || host.isAbstract || host.implementedTypes.isNotEmpty()) continue
            if (host.findAll(AnnotationExpr::class.java).any {
                    it.nameAsString != "Override" && it.nameAsString != "java.lang.Override"
                }) continue
            val base = host.extendedTypes.singleOrNull() ?: continue
            when (base.toString()) {
                ENTITY -> Unit
                "Entity" -> if (unit.imports.singleOrNull { it.name.identifier == "Entity" }?.nameAsString != ENTITY)
                    continue
                else -> continue
            }
            if (host.methods.any { it.nameAsString == "getAddEntityPacket" && it.parameters.isEmpty() }) continue
            val line = host.name.begin.orElse(null)?.line ?: continue
            missing += RuleRefusal(PACKET, file, line,
                "Entity.getAddEntityPacket() is abstract on Forge 1.19.2; this concrete class needs an explicit " +
                    "spawn packet implementation.")
        }
        return missing
    }

    private fun closedNames(unit: CompilationUnit, reserved: Set<String>): Boolean =
        unit.imports.none { it.isStatic || it.isAsterisk || it.name.identifier == "net" } &&
            unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in reserved } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString in reserved }

    // Only boolean conditions/returns and standalone initialization statements.
    // In particular, do not walk through a lambda or an anonymous class.
    private fun directStatement(call: MethodCallExpr, query: Boolean): Statement? {
        if (!query) return call.parentNode.orElse(null) as? ExpressionStmt
        var child: Node = call
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return null
            when (parent) {
                is ReturnStmt -> return parent
                is IfStmt -> return parent.takeIf { it.condition === child }
                is EnclosedExpr -> Unit
                is UnaryExpr -> if (parent.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return null
                is BinaryExpr -> if (parent.operator != BinaryExpr.Operator.AND &&
                    parent.operator != BinaryExpr.Operator.OR) return null
                else -> return null
            }
            child = parent
        }
    }

    private fun bound(
        unit: CompilationUnit, method: MethodDeclaration, body: BlockStmt, statement: Statement,
        receiver: String, owner: String, allowQualified: Boolean,
    ): Boolean {
        if (statement.parentNode.orElse(null) !== body) return false
        if (method.findAll(Parameter::class.java).any { it.nameAsString == receiver } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == receiver }) return false
        val local = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == receiver }
            ?: return false
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        if (declaration.variables.size != 1 || !local.initializer.isPresent) return false
        val earlier = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return false
        if (body.statements.takeWhile { it !== statement }.none { it === earlier }) return false
        val simple = owner.substringAfterLast('.')
        return when (local.type.toString()) {
            owner -> allowQualified
            simple -> unit.imports.singleOrNull { it.name.identifier == simple }?.nameAsString == owner
            else -> false
        }
    }
}
