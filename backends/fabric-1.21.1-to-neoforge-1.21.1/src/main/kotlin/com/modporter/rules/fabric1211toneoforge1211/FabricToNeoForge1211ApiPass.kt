package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.CatchClause
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory

/**
 * Cross-loader Fabric API 1.21.1 -> NeoForge 1.21.1 AST pass.
 * Preserves exact evaluation count and order (single-evaluation block wrappers for callback objects).
 * Fail-closed: any remaining unsupported net.fabricmc.* import is explicitly refused.
 */
internal class FabricToNeoForge1211ApiPass(
    private val sdk: FabricToNeoForge1211SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> NeoForge 1.21.1 Cross-Loader API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "f2n.1211.api.entrypoint-main",
        "f2n.1211.api.entrypoint-client",
        "f2n.1211.api.entrypoint-server",
        "f2n.1211.api.modmenu-config-screen",
        "f2n.1211.api.environment-annotation",
        "f2n.1211.api.fabric-loader-is-mod-loaded",
        "f2n.1211.api.fabric-loader-env-type",
        "f2n.1211.api.fabric-loader-config-dir",
        "f2n.1211.api.fabric-loader-game-dir",
        "f2n.1211.api.fabric-loader-dev-env",
        "f2n.1211.api.fabric-loader-mod-container",
        "f2n.1211.api.command-registration",
        Fabric1211ArrayEvent.RULE,
        "f2n.1211.api.client-command-registration",
        "f2n.1211.api.server-lifecycle-events",
        "f2n.1211.api.server-tick-events",
        "f2n.1211.api.server-entity-events",
        "f2n.1211.api.server-chunk-events",
        "f2n.1211.api.server-world-events",
        "f2n.1211.api.server-living-entity-events",
        "f2n.1211.api.server-player-events",
        "f2n.1211.api.server-entity-world-change-events",
        "f2n.1211.api.server-message-events",
        "f2n.1211.api.entity-sleep-events",
        "f2n.1211.api.server-play-connection-events",
        "f2n.1211.api.attack-entity-callback",
        "f2n.1211.api.attack-block-callback",
        "f2n.1211.api.use-block-callback",
        "f2n.1211.api.use-entity-callback",
        "f2n.1211.api.use-item-callback",
        "f2n.1211.api.player-block-break-events",
        "f2n.1211.api.fabric-particle-types",
        "f2n.1211.api.particle-factory-registry",
        "f2n.1211.api.client-tick-events",
        "f2n.1211.api.client-play-connection-events",
        "f2n.1211.api.hud-render-callback",
        "f2n.1211.api.screen-events",
        "f2n.1211.api.item-tooltip-callback",
        "f2n.1211.api.item-group-events",
        "f2n.1211.api.fabric-item-group",
        "f2n.1211.api.fabric-block-entity-builder",
        "f2n.1211.api.entity-default-attributes",
        "f2n.1211.api.color-provider-registry",
        "f2n.1211.api.loot-table-events",
        "f2n.1211.api.empty-datagen-stub-strip",
        "f2n.1211.api.block-render-layer-map",
        "f2n.1211.api.block-entity-renderer-registry",
        "f2n.1211.api.entity-renderer-registry",
        "f2n.1211.api.entity-model-layer-registry",
        "f2n.1211.api.menu-screens-register",
        "f2n.1211.api.entity-data-serializer",
        "f2n.1211.api.entity-builder-build-null",
        "f2n.1211.api.fuel-registry",
        "f2n.1211.api.flammable-block-registry",
        "f2n.1211.api.strippable-block-registry",
        "f2n.1211.api.trade-offer-helper",
        "f2n.1211.api.builtin-resource-pack",
        "f2n.1211.api.gamerule-registry",
        "f2n.1211.api.keybinding-helper",
        "f2n.1211.api.networking-send",
        "f2n.1211.api.payload-networking",
        "f2n.1211.api.registry-register-deferred",
        "f2n.1211.api.unused-fabric-import-cleanup",
        "f2n.1211.api.refusal-client-play-packet-sender",
        "f2n.1211.api.refusal-server-play-packet-sender",
        "f2n.1211.api.refusal-payload-networking",
        "f2n.1211.api.refusal-server-living-entity-events",
        "f2n.1211.api.refusal-server-player-events",
        "f2n.1211.api.refusal-server-entity-world-change-events",
        "f2n.1211.api.refusal-server-message-events",
        "f2n.1211.api.refusal-entity-sleep-events",
        "f2n.1211.api.refusal-fuel-registry",
        "f2n.1211.api.refusal-composting-chance-registry",
        "f2n.1211.api.refusal-flammable-block-registry",
        "f2n.1211.api.refusal-strippable-block-registry",
        "f2n.1211.api.refusal-trade-offer-helper",
        "f2n.1211.api.refusal-resource-manager-helper",
        "f2n.1211.api.refusal-item-group-events",
        "f2n.1211.api.refusal-loot-table-events",
        "f2n.1211.api.refusal-player-block-break-events",
        "f2n.1211.api.refusal-particle-registry",
        "f2n.1211.api.refusal-menu-screens-no-owner",
        "f2n.1211.api.refusal-entrypoint-constructor",
        "f2n.1211.api.refusal-eager-registry-use",
        "f2n.1211.api.refusal-missing-mod-id",
        "f2n.1211.api.refusal-unsupported-api",
        Fabric1211AccessWidener.RULE,
        "f2n.1211.api.refusal-access-widener",
        "f2n.1211.api.refusal-residual-fabric-import",
    )

    companion object {
        private const val BLOCK = "net.minecraft.world.level.block.Block"

        private fun freshLocal(cu: CompilationUnit, stem: String): String {
            val used = cu.findAll(SimpleName::class.java).mapTo(hashSetOf()) { it.identifier }
            return generateSequence(stem) { it + "_" }.first { it !in used }
        }

        private val java21Parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        private fun parseExpr(code: String): Expression =
            java21Parser.parseExpression<Expression>(code).result.orElseThrow {
                IllegalArgumentException("Java 21 parseExpression failed for: $code")
            }

        private fun parseBlk(code: String): BlockStmt =
            java21Parser.parseBlock(code).result.orElseThrow {
                IllegalArgumentException("Java 21 parseBlock failed for: $code")
            }

        private fun parseTyp(code: String): Type =
            java21Parser.parseType(code).result.orElseThrow {
                IllegalArgumentException("Java 21 parseType failed for: $code")
            }

        private fun parseDecl(code: String): BodyDeclaration<*> =
            java21Parser.parseBodyDeclaration<BodyDeclaration<*>>(code).result.orElseThrow {
                IllegalArgumentException("Java 21 parseBodyDeclaration failed for: $code")
            }

        private fun parseStmt(code: String): com.github.javaparser.ast.stmt.Statement =
            java21Parser.parseStatement(code).result.orElseThrow {
                IllegalArgumentException("Java 21 parseStatement failed for: $code")
            }

        private val UNSUPPORTED_FABRIC_IMPORTS = listOf(
            "net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents" to "WorldRenderEvents has no direct 1:1 lossless NeoForge event contract",
            "net.fabricmc.fabric.api.renderer.v1." to "Fabric Renderer API (FRAPI) has no direct lossless NeoForge 1.21.1 equivalent",
            "net.fabricmc.fabric.api.transfer.v1." to "Fabric Transfer API requires explicit NeoForge capability migration",
            "net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder" to "Legacy FabricEntityTypeBuilder is deprecated/unsupported; migrate explicitly to EntityType.Builder",
            "net.fabricmc.loader.impl." to "Fabric Loader internals are not portable to NeoForge",
            "net.fabricmc.accesswidener." to "Access wideners require explicit NeoForge access transformer conversion",
        )

        private val SERVER_LIFECYCLE_MAP = mapOf(
            "SERVER_STARTING" to Triple("net.neoforged.neoforge.event.server.ServerAboutToStartEvent", "ServerStarting", "onServerStarting"),
            "SERVER_STARTED" to Triple("net.neoforged.neoforge.event.server.ServerStartedEvent", "ServerStarted", "onServerStarted"),
            "SERVER_STOPPING" to Triple("net.neoforged.neoforge.event.server.ServerStoppingEvent", "ServerStopping", "onServerStopping"),
            "SERVER_STOPPED" to Triple("net.neoforged.neoforge.event.server.ServerStoppedEvent", "ServerStopped", "onServerStopped"),
        )

        private val FABRIC_CALLBACK_INTERFACES = mapOf(
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStarting" to (setOf("onServerStarting") to "f2n.1211.api.server-lifecycle-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStarted" to (setOf("onServerStarted") to "f2n.1211.api.server-lifecycle-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStopping" to (setOf("onServerStopping") to "f2n.1211.api.server-lifecycle-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.ServerStopped" to (setOf("onServerStopped") to "f2n.1211.api.server-lifecycle-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.Load" to (setOf("onWorldLoad") to "f2n.1211.api.server-world-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents.Unload" to (setOf("onWorldUnload") to "f2n.1211.api.server-world-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.Load" to (setOf("onChunkLoad") to "f2n.1211.api.server-chunk-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.Unload" to (setOf("onChunkUnload") to "f2n.1211.api.server-chunk-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.Load" to (setOf("onLoad") to "f2n.1211.api.server-entity-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents.Unload" to (setOf("onUnload") to "f2n.1211.api.server-entity-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.StartTick" to (setOf("onStartTick") to "f2n.1211.api.server-tick-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.EndTick" to (setOf("onEndTick") to "f2n.1211.api.server-tick-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.StartWorldTick" to (setOf("onStartTick") to "f2n.1211.api.server-tick-events"),
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.EndWorldTick" to (setOf("onEndTick") to "f2n.1211.api.server-tick-events"),
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.StartTick" to (setOf("onStartTick") to "f2n.1211.api.client-tick-events"),
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.EndTick" to (setOf("onEndTick") to "f2n.1211.api.client-tick-events"),
            "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback" to (setOf("onHudRender") to "f2n.1211.api.hud-render-callback"),
            "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback" to (setOf("register") to "f2n.1211.api.command-registration"),
            "net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback" to (setOf("register") to "f2n.1211.api.client-command-registration"),
            "net.fabricmc.fabric.api.event.player.AttackEntityCallback" to (setOf("interact") to "f2n.1211.api.attack-entity-callback"),
            "net.fabricmc.fabric.api.event.player.AttackBlockCallback" to (setOf("interact") to "f2n.1211.api.attack-block-callback"),
            "net.fabricmc.fabric.api.event.player.UseBlockCallback" to (setOf("interact") to "f2n.1211.api.use-block-callback"),
            "net.fabricmc.fabric.api.event.player.UseEntityCallback" to (setOf("interact") to "f2n.1211.api.use-entity-callback"),
            "net.fabricmc.fabric.api.event.player.UseItemCallback" to (setOf("interact") to "f2n.1211.api.use-item-callback"),
            "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.Before" to (setOf("beforeBlockBreak") to "f2n.1211.api.player-block-break-events"),
            "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.Canceled" to (setOf("onBlockBreakCanceled") to "f2n.1211.api.player-block-break-events"),
            "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" to (setOf("getTooltip") to "f2n.1211.api.item-tooltip-callback"),
            "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.AfterDeath" to (setOf("afterDeath") to "f2n.1211.api.server-living-entity-events"),
            "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.AllowDamage" to (setOf("allowDamage") to "f2n.1211.api.server-living-entity-events"),
            "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.AfterDamage" to (setOf("afterDamage") to "f2n.1211.api.server-living-entity-events"),
            "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.CopyFrom" to (setOf("copyFromPlayer") to "f2n.1211.api.server-player-events"),
            "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.Join" to (setOf("onJoin") to "f2n.1211.api.server-player-events"),
            "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.Leave" to (setOf("onLeave") to "f2n.1211.api.server-player-events"),
            "net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents.AfterPlayerChange" to (setOf("afterChangeWorld") to "f2n.1211.api.server-entity-world-change-events"),
            "net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents.AllowSleeping" to (setOf("allowSleep") to "f2n.1211.api.entity-sleep-events"),
            "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.Disconnect" to (setOf("onPlayDisconnect") to "f2n.1211.api.server-play-connection-events"),
        )
    }

    override fun isApplicable(projectDir: Path): Boolean =
        FabricToNeoForge1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "neoforge@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeoForge1211ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val notes = mutableListOf<ReportNote>()
        val exec = RuleExecution()

        val modId = info.metadata?.neoForgeId

        val aw = info.metadata?.accessWidener
        if (!aw.isNullOrBlank()) {
            val plan = runCatching { Fabric1211AccessWidener.plan(info, sdk, aw) }
            plan.onSuccess { translated ->
                val rule = Fabric1211AccessWidener.RULE
                sdk.stageWrite(translated.output, translated.text)
                sdk.stageDelete(translated.input)
                changes.add(Change(translated.output, 1, "Convert named class and method access directives",
                    aw, translated.text, Confidence.HIGH, rule))
                exec.match(rule, translated.input, 1).accept()
            }.onFailure { error ->
                exec.match("f2n.1211.api.refusal-access-widener",
                    info.fabricModJson ?: root.resolve("src/main/resources/fabric.mod.json"), 1)
                    .refuse("NON_LOSSLESS_FEATURE: Access widener '$aw' cannot be mapped safely: " + error.message)
            }
        }

        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        val mainEpSet = info.metadata?.mainEntrypoints?.toSet().orEmpty()
        val clientEpSet = info.metadata?.clientEntrypoints?.toSet().orEmpty()
        val serverEpSet = info.metadata?.serverEntrypoints?.toSet().orEmpty()
        val modMenuEpSet = info.metadata?.otherEntrypoints?.get("modmenu")?.toSet().orEmpty()

        // The mapping pass has already translated Minecraft names to the target namespace.
        val targetResolver by lazy { sdk.createTargetSolver(info)?.let { JavaSymbolSolver(it) } }
        val parsedFiles = linkedMapOf<Path, CompilationUnit>()
        val javaFiles = info.allJavaFiles
        var completeParse = true
        for (javaFile in javaFiles) {
            val res = parser.parse(sdk.readProjectText(javaFile))
            if (!res.isSuccessful) completeParse = false
            val cu = res.result.orElse(null) ?: continue
            parsedFiles[javaFile] = cu
        }

        val allParsedClassFqns = parsedFiles.values.flatMap { cu ->
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            cu.findAll(ClassOrInterfaceDeclaration::class.java).map { cls ->
                if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
            }
        }.toSet()

        val primaryMainFqn: String? = mainEpSet.firstOrNull { it in allParsedClassFqns } ?: run {
            parsedFiles.values.firstNotNullOfOrNull { cu ->
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                cu.findAll(ClassOrInterfaceDeclaration::class.java)
                    .firstOrNull { it.implementedTypes.any { t -> t.nameAsString == "ModInitializer" } }
                    ?.let { cls -> if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}" }
            }
        }
        val primaryClientFqn: String? = clientEpSet.firstOrNull { it in allParsedClassFqns } ?: run {
            parsedFiles.values.firstNotNullOfOrNull { cu ->
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                cu.findAll(ClassOrInterfaceDeclaration::class.java)
                    .firstOrNull { it.implementedTypes.any { t -> t.nameAsString == "ClientModInitializer" } }
                    ?.let { cls -> if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}" }
            }
        }

        var needsModBusRegistrationHelper = false
        var needsModBusCreativeTabQueue = false
        var needsEntityDataSerializerQueue = false
        var needsEntityAttributesQueue = false
        var needsClientKeyMappingQueue = false
        var needsClientEntityRendererQueue = false
        var needsClientBlockEntityRendererQueue = false
        var needsClientModelLayerQueue = false
        var needsClientRenderLayerQueue = false
        var needsClientItemColorQueue = false
        var needsClientBlockColorQueue = false
        var needsClientMenuScreenQueue = false
        var needsClientParticleProviderQueue = false
        var needsModBusBuiltinPackQueue = false
        var needsModBusFlammableQueue = false
        var needsModBusPayloadHelper = false
        val strippedEmptyDatagenFqns = linkedSetOf<String>()
        val modifiedFiles = linkedSetOf<Path>()

        // Pre-scan ServerPlayConnectionEvents.Join callback classes across all files to verify PacketSender is unused
        val safeServerJoinClasses = linkedSetOf<String>()
        for ((_, preCu) in parsedFiles) {
            if (preCu.imports.none { it.nameAsString == "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents" || it.nameAsString == "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.Join" }) continue
            for (cls in preCu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val implJoin = cls.implementedTypes.any { it.nameWithScope == "ServerPlayConnectionEvents.Join" || it.nameWithScope == "Join" }
                if (!implJoin) continue
                val readyMd = cls.methods.firstOrNull { it.nameAsString == "onPlayReady" && it.parameters.size == 3 } ?: continue
                val senderParamName = readyMd.parameters[1].nameAsString
                val senderUsed = readyMd.body.map { blk -> blk.findAll(NameExpr::class.java).any { it.nameAsString == senderParamName } }.orElse(true)
                if (!senderUsed) {
                    safeServerJoinClasses.add(cls.nameAsString)
                }
            }
        }

        // Check all consumers against the original AST before editing any callback declaration.
        if (completeParse && parsedFiles.size == javaFiles.size) {
            val plans = parsedFiles.mapNotNull { (path, cu) ->
                Fabric1211ArrayEvent.plan(cu, parsedFiles.values)?.let { path to it }
            }
            for ((path, plan) in plans) {
                plan.apply(java21Parser)
                modifiedFiles.add(path)
                changes.add(Change(path, plan.line, "Preserve default-phase array callback dispatch",
                    "EventFactory.createArrayBacked", "typed listener snapshots", Confidence.HIGH, Fabric1211ArrayEvent.RULE))
                exec.match(Fabric1211ArrayEvent.RULE, path, plan.line).accept()
            }
        }

        for ((javaFile, cu) in parsedFiles) {
            var modified = false

            // 1. Refuse known unsupported Fabric-only imports explicitly (strip genuinely dead unused non-wildcard imports)
            val explicitlyRefusedImports = mutableSetOf<String>()
            for (imp in cu.imports.toList()) {
                val impName = imp.nameAsString
                for ((prefix, reason) in UNSUPPORTED_FABRIC_IMPORTS) {
                    if (impName == prefix.removeSuffix(".") || impName.startsWith(prefix)) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        val simple = impName.substringAfterLast('.')
                        if (!imp.isAsterisk && !isIdentifierReferencedInTypes(cu, simple)) {
                            cu.imports.remove(imp)
                            changes.add(Change(javaFile, line, "Remove unused Fabric import '$impName'", "import $impName;", "", Confidence.HIGH, "f2n.1211.api.unused-fabric-import-cleanup"))
                            exec.match("f2n.1211.api.unused-fabric-import-cleanup", javaFile, line).accept()
                            modified = true
                        } else {
                            exec.match("f2n.1211.api.refusal-unsupported-api", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: Unsupported Fabric import '$impName': $reason.")
                            explicitlyRefusedImports.add(impName)
                        }
                    }
                }
            }

            // 1b. Strip supported Fabric callback interface `implements` & local variable interface types
            // Handles BOTH direct nested imports (`import ...ServerWorldEvents.Load` -> `implements Load`)
            // AND outer event-class imports (`import ...ServerWorldEvents` -> `implements ServerWorldEvents.Load`).
            val importedNames = cu.imports.map { it.nameAsString }.toSet()
            val directCallbackIfaces = importedNames.filter { it in FABRIC_CALLBACK_INTERFACES }.toSet()
            val matchedTypeRuleIds = linkedMapOf<String, Pair<Set<String>, String>>()
            for ((ifaceFqn, entry) in FABRIC_CALLBACK_INTERFACES) {
                val (methods, ruleId) = entry
                if (ifaceFqn in importedNames) {
                    matchedTypeRuleIds[ifaceFqn.substringAfterLast('.')] = methods to ruleId
                    matchedTypeRuleIds[ifaceFqn] = methods to ruleId
                } else {
                    val outerFqn = ifaceFqn.substringBeforeLast('.')
                    if (outerFqn in importedNames) {
                        val outerSimple = outerFqn.substringAfterLast('.')
                        val nestedSimple = ifaceFqn.substringAfterLast('.')
                        matchedTypeRuleIds["$outerSimple.$nestedSimple"] = methods to ruleId
                        matchedTypeRuleIds[ifaceFqn] = methods to ruleId
                    }
                }
            }
            if (matchedTypeRuleIds.isNotEmpty()) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val matchedEntries = cls.implementedTypes
                        .mapNotNull { t -> matchedTypeRuleIds[t.nameWithScope]?.let { t to it } }
                    if (matchedEntries.isNotEmpty()) {
                        val methodsToUnoverride = matchedEntries.flatMap { it.second.first }.toSet()
                        val distinctRuleIds = matchedEntries.map { it.second.second }.distinct()
                        cls.implementedTypes.removeIf { t -> t.nameWithScope in matchedTypeRuleIds }
                        for (m in cls.methods) {
                            if (m.nameAsString in methodsToUnoverride) {
                                m.annotations.removeIf { it.nameAsString == "Override" }
                            }
                        }
                        val line = cls.begin.map { it.line }.orElse(1)
                        for (ruleId in distinctRuleIds) {
                            changes.add(Change(javaFile, line, "Remove Fabric callback interface from class declaration", "implements <FabricCallback>", "plain listener class", Confidence.HIGH, ruleId))
                            exec.match(ruleId, javaFile, line).accept()
                        }
                        modified = true
                    }
                }
                for (vd in cu.findAll(VariableDeclarator::class.java)) {
                    if (vd.initializer.isPresent && vd.type is ClassOrInterfaceType) {
                        val t = vd.type as ClassOrInterfaceType
                        if (t.nameWithScope in matchedTypeRuleIds) {
                            vd.setType(VarType())
                            modified = true
                        }
                    }
                }
            }
            val activeCallbackIfaces = directCallbackIfaces

            // 2. Transform @Environment(EnvType.*) -> @OnlyIn(Dist.*) and EnvType.* -> Dist.* (handles both imported and FQN forms!)
            val hasEnvAnnImport = cu.imports.any { it.nameAsString == "net.fabricmc.api.Environment" }
            val hasEnvTypeImport = cu.imports.any { it.nameAsString == "net.fabricmc.api.EnvType" }
            var addedDistImport = false
            var addedOnlyInImport = false

            for (ann in cu.findAll(AnnotationExpr::class.java).toList()) {
                if ((hasEnvAnnImport && ann.nameAsString == "Environment") || ann.nameAsString == "net.fabricmc.api.Environment") {
                    val line = ann.begin.map { it.line }.orElse(1)
                    ann.setName("OnlyIn")
                    addedOnlyInImport = true
                    changes.add(Change(javaFile, line, "Replace Fabric @Environment with NeoForge @OnlyIn", "@Environment", "@OnlyIn", Confidence.HIGH, "f2n.1211.api.environment-annotation"))
                    exec.match("f2n.1211.api.environment-annotation", javaFile, line).accept()
                    modified = true
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scStr = fa.scope.toString()
                if ((hasEnvTypeImport && scStr == "EnvType") || scStr == "net.fabricmc.api.EnvType") {
                    val mapped = when (fa.nameAsString) {
                        "CLIENT" -> "CLIENT"
                        "SERVER" -> "DEDICATED_SERVER"
                        else -> null
                    } ?: continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    fa.setScope(NameExpr("Dist"))
                    fa.setName(mapped)
                    addedDistImport = true
                    changes.add(Change(javaFile, line, "Replace EnvType.${fa.nameAsString} with Dist.$mapped", "EnvType", "Dist.$mapped", Confidence.HIGH, "f2n.1211.api.fabric-loader-env-type"))
                    exec.match("f2n.1211.api.fabric-loader-env-type", javaFile, line).accept()
                    modified = true
                }
            }

            // 3. Transform FabricLoader.getInstance() utility calls (both chained and un-reassigned local FabricLoader variables)
            val hasFabricLoaderImport = cu.imports.any { it.nameAsString == "net.fabricmc.loader.api.FabricLoader" }
            if (hasFabricLoaderImport) {
                fun isSupportedFabricLoaderCall(call: MethodCallExpr): Boolean = when (call.nameAsString) {
                    "isModLoaded", "getModContainer" -> call.arguments.size == 1
                    "getConfigDir", "getGameDir", "getEnvironmentType", "isDevelopmentEnvironment" -> call.arguments.isEmpty()
                    else -> false
                }
                fun rewriteFabricLoaderCall(call: MethodCallExpr): Boolean {
                    val line = call.begin.map { it.line }.orElse(1)
                    return when (call.nameAsString) {
                        "isModLoaded" -> if (call.arguments.size == 1) {
                            call.replace(parseExpr("ModList.get().isLoaded(${call.arguments.joinToString(", ")})"))
                            cu.addImport("net.neoforged.fml.ModList")
                            changes.add(Change(javaFile, line, "Replace FabricLoader.isModLoaded with ModList.get().isLoaded", "FabricLoader.isModLoaded(...)", "ModList.get().isLoaded(...)", Confidence.HIGH, "f2n.1211.api.fabric-loader-is-mod-loaded"))
                            exec.match("f2n.1211.api.fabric-loader-is-mod-loaded", javaFile, line).accept()
                            modified = true
                            true
                        } else false
                        "getConfigDir" -> if (call.arguments.isEmpty()) {
                            call.replace(parseExpr("FMLPaths.CONFIGDIR.get()"))
                            cu.addImport("net.neoforged.fml.loading.FMLPaths")
                            changes.add(Change(javaFile, line, "Replace FabricLoader.getConfigDir() with FMLPaths.CONFIGDIR.get()", "FabricLoader.getConfigDir()", "FMLPaths.CONFIGDIR.get()", Confidence.HIGH, "f2n.1211.api.fabric-loader-config-dir"))
                            exec.match("f2n.1211.api.fabric-loader-config-dir", javaFile, line).accept()
                            modified = true
                            true
                        } else false
                        "getGameDir" -> if (call.arguments.isEmpty()) {
                            call.replace(parseExpr("FMLPaths.GAMEDIR.get()"))
                            cu.addImport("net.neoforged.fml.loading.FMLPaths")
                            changes.add(Change(javaFile, line, "Replace FabricLoader.getGameDir() with FMLPaths.GAMEDIR.get()", "FabricLoader.getGameDir()", "FMLPaths.GAMEDIR.get()", Confidence.HIGH, "f2n.1211.api.fabric-loader-game-dir"))
                            exec.match("f2n.1211.api.fabric-loader-game-dir", javaFile, line).accept()
                            modified = true
                            true
                        } else false
                        "getEnvironmentType" -> if (call.arguments.isEmpty()) {
                            call.replace(parseExpr("FMLEnvironment.dist"))
                            cu.addImport("net.neoforged.fml.loading.FMLEnvironment")
                            changes.add(Change(javaFile, line, "Replace FabricLoader.getEnvironmentType() with FMLEnvironment.dist", "FabricLoader.getEnvironmentType()", "FMLEnvironment.dist", Confidence.HIGH, "f2n.1211.api.fabric-loader-env-type"))
                            exec.match("f2n.1211.api.fabric-loader-env-type", javaFile, line).accept()
                            modified = true
                            true
                        } else false
                        "isDevelopmentEnvironment" -> if (call.arguments.isEmpty()) {
                            call.replace(parseExpr("(!FMLEnvironment.production)"))
                            cu.addImport("net.neoforged.fml.loading.FMLEnvironment")
                            changes.add(Change(javaFile, line, "Replace FabricLoader.isDevelopmentEnvironment() with (!FMLEnvironment.production)", "FabricLoader.isDevelopmentEnvironment()", "(!FMLEnvironment.production)", Confidence.HIGH, "f2n.1211.api.fabric-loader-dev-env"))
                            exec.match("f2n.1211.api.fabric-loader-dev-env", javaFile, line).accept()
                            modified = true
                            true
                        } else false
                        "getModContainer" -> if (call.arguments.size == 1) {
                            call.replace(parseExpr("ModList.get().getModContainerById(${call.arguments.joinToString(", ")})"))
                            cu.addImport("net.neoforged.fml.ModList")
                            changes.add(Change(javaFile, line, "Replace FabricLoader.getModContainer with ModList.get().getModContainerById", "FabricLoader.getModContainer(...)", "ModList.get().getModContainerById(...)", Confidence.HIGH, "f2n.1211.api.fabric-loader-mod-container"))
                            exec.match("f2n.1211.api.fabric-loader-mod-container", javaFile, line).accept()
                            modified = true
                            true
                        } else false
                        else -> false
                    }
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val scope = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    val isFabricGetInstance = scope.nameAsString == "getInstance" &&
                        scope.arguments.isEmpty() &&
                        scope.scope.map { it.toString() == "FabricLoader" || it.toString() == "net.fabricmc.loader.api.FabricLoader" }.orElse(false)
                    if (!isFabricGetInstance) continue
                    rewriteFabricLoaderCall(call)
                }
                // 3b. Local un-reassigned `FabricLoader loader = FabricLoader.getInstance();` variables used exclusively for supported calls / null checks
                for (blk in cu.findAll(BlockStmt::class.java).toList()) {
                    val stmts = blk.statements.toList()
                    for ((idx, stmt) in stmts.withIndex()) {
                        val exprStmt = stmt as? ExpressionStmt ?: continue
                        val vde = exprStmt.expression as? VariableDeclarationExpr ?: continue
                        if (vde.variables.size != 1) continue
                        val vd = vde.variables[0]
                        val typeOk = vd.type is VarType ||
                            vd.typeAsString == "FabricLoader" ||
                            vd.typeAsString == "net.fabricmc.loader.api.FabricLoader"
                        if (!typeOk) continue
                        val init = vd.initializer.orElse(null)?.let { unwrapEnclosed(it) } as? MethodCallExpr ?: continue
                        val isGetInst = init.nameAsString == "getInstance" &&
                            init.arguments.isEmpty() &&
                            init.scope.map { it.toString() == "FabricLoader" || it.toString() == "net.fabricmc.loader.api.FabricLoader" }.orElse(false)
                        if (!isGetInst) continue
                        val varName = vd.nameAsString
                        val followingStmts = stmts.subList(idx + 1, stmts.size)
                        val uses = followingStmts.flatMap { s -> s.findAll(NameExpr::class.java) }
                            .filter { ne -> ne.nameAsString == varName && ne.lexicalBinding() === vd }
                        val callsToRewrite = mutableListOf<MethodCallExpr>()
                        val nullChecksToRewrite = mutableListOf<Pair<BinaryExpr, Boolean>>()
                        var allSafe = true
                        for (ne in uses) {
                            val p = ne.parentNode.orElse(null)
                            if (p is AssignExpr && p.target === ne) {
                                allSafe = false
                                break
                            }
                            if (p is MethodCallExpr && p.scope.orElse(null) === ne && isSupportedFabricLoaderCall(p)) {
                                callsToRewrite.add(p)
                            } else if (p is BinaryExpr &&
                                (p.operator == BinaryExpr.Operator.EQUALS || p.operator == BinaryExpr.Operator.NOT_EQUALS) &&
                                ((p.left === ne && p.right is NullLiteralExpr) || (p.right === ne && p.left is NullLiteralExpr))
                            ) {
                                nullChecksToRewrite.add(p to (p.operator == BinaryExpr.Operator.NOT_EQUALS))
                            } else {
                                allSafe = false
                                break
                            }
                        }
                        if (allSafe && callsToRewrite.isNotEmpty()) {
                            for (c in callsToRewrite) rewriteFabricLoaderCall(c)
                            for ((be, isNonNull) in nullChecksToRewrite) {
                                be.replace(parseExpr(if (isNonNull) "true" else "false"))
                            }
                            stmt.remove()
                            modified = true
                        }
                    }
                }
            }

            if (addedOnlyInImport) cu.addImport("net.neoforged.api.distmarker.OnlyIn")
            if (addedDistImport) cu.addImport("net.neoforged.api.distmarker.Dist")

            // 4. CommandRegistrationCallback -> RegisterCommandsEvent (supports inline lambda, method ref, factory method, & Consumer<RegisterCommandsEvent>)
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback" }) {
                // 4a. Rewrite factory methods returning CommandRegistrationCallback
                for (md in cu.findAll(MethodDeclaration::class.java)) {
                    if (md.typeAsString == "CommandRegistrationCallback") {
                        val line = md.begin.map { it.line }.orElse(1)
                        var rewroteReturn = false
                        for (ret in md.findAll(ReturnStmt::class.java)) {
                            val expr = ret.expression.orElse(null)?.let { unwrapEnclosed(it) }
                            if (expr is LambdaExpr && expr.parameters.size == 3) {
                                val p0 = expr.parameters[0].nameAsString
                                val p1 = expr.parameters[1].nameAsString
                                val p2 = expr.parameters[2].nameAsString
                                ret.setExpression(
                                    parseExpr(
                                        "(RegisterCommandsEvent _f2nEv) -> { var $p0 = _f2nEv.getDispatcher(); var $p1 = _f2nEv.getBuildContext(); var $p2 = _f2nEv.getCommandSelection(); ${wrapLambdaBodyAsBlock(expr)} }"
                                    )
                                )
                                rewroteReturn = true
                            }
                        }
                        if (rewroteReturn) {
                            md.setType(parseTyp("java.util.function.Consumer<RegisterCommandsEvent>"))
                            cu.addImport("net.neoforged.neoforge.event.RegisterCommandsEvent")
                            changes.add(Change(javaFile, line, "Convert CommandRegistrationCallback factory return type to Consumer<RegisterCommandsEvent>", "CommandRegistrationCallback", "Consumer<RegisterCommandsEvent>", Confidence.HIGH, "f2n.1211.api.command-registration"))
                            exec.match("f2n.1211.api.command-registration", javaFile, line).accept()
                            modified = true
                        }
                    }
                }
                // 4b. Rewrite CommandRegistrationCallback.EVENT.register(...)
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scopeStr = call.scope.map { it.toString() }.orElse("")
                    if (scopeStr != "CommandRegistrationCallback.EVENT") continue
                    val arg = unwrapEnclosed(call.arguments[0])
                    val line = call.begin.map { it.line }.orElse(1)
                    val listenerExpr = when (arg) {
                        is LambdaExpr -> if (arg.parameters.size == 3) {
                            val p0 = arg.parameters[0].nameAsString
                            val p1 = arg.parameters[1].nameAsString
                            val p2 = arg.parameters[2].nameAsString
                            "NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent _f2nEv) -> { var $p0 = _f2nEv.getDispatcher(); var $p1 = _f2nEv.getBuildContext(); var $p2 = _f2nEv.getCommandSelection(); ${wrapLambdaBodyAsBlock(arg)} })"
                        } else null
                        is MethodReferenceExpr ->
                            "NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent _f2nEv) -> ${arg.scope}.${arg.identifier}(_f2nEv.getDispatcher(), _f2nEv.getBuildContext(), _f2nEv.getCommandSelection()))"
                        else ->
                            "NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent.class, $arg)"
                    }
                    if (listenerExpr != null) {
                        call.replace(parseExpr(listenerExpr))
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.RegisterCommandsEvent")
                        changes.add(Change(javaFile, line, "Convert CommandRegistrationCallback to NeoForge RegisterCommandsEvent", "CommandRegistrationCallback.EVENT.register(...)", "NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent)", Confidence.HIGH, "f2n.1211.api.command-registration"))
                        exec.match("f2n.1211.api.command-registration", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 4c. ClientCommandRegistrationCallback + FabricClientCommandSource + ClientCommandManager -> RegisterClientCommandsEvent + CommandSourceStack + Commands
            val hasClientCmdReg = cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback" }
            val hasClientCmdSrc = cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource" }
            val hasClientCmdMgr = cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.command.v2.ClientCommandManager" }
            if (hasClientCmdMgr) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.scope.map { it.toString() }.orElse("") == "ClientCommandManager" &&
                        (call.nameAsString == "literal" || call.nameAsString == "argument")
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.setScope(NameExpr("Commands"))
                        cu.addImport("net.minecraft.commands.Commands")
                        changes.add(Change(javaFile, line, "Map ClientCommandManager.${call.nameAsString} to Commands.${call.nameAsString}", "ClientCommandManager", "Commands", Confidence.HIGH, "f2n.1211.api.client-command-registration"))
                        exec.match("f2n.1211.api.client-command-registration", javaFile, line).accept()
                        modified = true
                    }
                }
            }
            if (hasClientCmdReg) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "ClientCommandRegistrationCallback.EVENT") continue
                    val arg = unwrapEnclosed(call.arguments[0])
                    val line = call.begin.map { it.line }.orElse(1)
                    val listenerExpr = when (arg) {
                        is LambdaExpr -> if (arg.parameters.size == 2) {
                            val p0 = arg.parameters[0].nameAsString
                            val p1 = arg.parameters[1].nameAsString
                            "NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent _f2nEv) -> { var $p0 = _f2nEv.getDispatcher(); var $p1 = _f2nEv.getBuildContext(); ${wrapLambdaBodyAsBlock(arg)} })"
                        } else null
                        is MethodReferenceExpr ->
                            "NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent _f2nEv) -> ${arg.scope}.${arg.identifier}(_f2nEv.getDispatcher(), _f2nEv.getBuildContext()))"
                        else -> null
                    }
                    if (listenerExpr != null) {
                        call.replace(parseExpr(listenerExpr))
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.client.event.RegisterClientCommandsEvent")
                        changes.add(Change(javaFile, line, "Convert ClientCommandRegistrationCallback to RegisterClientCommandsEvent", "ClientCommandRegistrationCallback.EVENT.register(...)", "RegisterClientCommandsEvent", Confidence.HIGH, "f2n.1211.api.client-command-registration"))
                        exec.match("f2n.1211.api.client-command-registration", javaFile, line).accept()
                        modified = true
                    }
                }
            }
            if (hasClientCmdSrc || hasClientCmdReg || hasClientCmdMgr) {
                val clientCmdSrcVars = cu.findAll(com.github.javaparser.ast.body.Parameter::class.java)
                    .filter { it.typeAsString == "FabricClientCommandSource" }
                    .map { it.nameAsString }
                    .toMutableSet()
                cu.findAll(VariableDeclarator::class.java)
                    .filter { it.typeAsString == "FabricClientCommandSource" }
                    .forEach { clientCmdSrcVars.add(it.nameAsString) }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.arguments.size != 1) continue
                    if (call.nameAsString != "sendFeedback" && call.nameAsString != "sendError") continue
                    val sc = call.scope.orElse(null)?.let { unwrapEnclosed(it) } ?: continue
                    val isClientSrcReceiver = (sc is NameExpr && sc.nameAsString in clientCmdSrcVars) ||
                        (sc is MethodCallExpr && sc.nameAsString == "getSource" && sc.arguments.isEmpty()) ||
                        (sc is com.github.javaparser.ast.expr.CastExpr && sc.typeAsString.substringAfterLast('.') == "FabricClientCommandSource")
                    if (!isClientSrcReceiver) continue
                    val oldName = call.nameAsString
                    val newName = if (oldName == "sendFeedback") "sendSystemMessage" else "sendFailure"
                    val line = call.begin.map { it.line }.orElse(1)
                    call.setName(newName)
                    changes.add(Change(javaFile, line, "Map FabricClientCommandSource.$oldName to CommandSourceStack.$newName", oldName, newName, Confidence.HIGH, "f2n.1211.api.client-command-registration"))
                    exec.match("f2n.1211.api.client-command-registration", javaFile, line).accept()
                    modified = true
                }
                for (mr in cu.findAll(MethodReferenceExpr::class.java).toList()) {
                    if (mr.scope.toString() == "FabricClientCommandSource") {
                        val line = mr.begin.map { it.line }.orElse(1)
                        mr.setScope(NameExpr("CommandSourceStack"))
                        if (mr.identifier == "sendFeedback") mr.setIdentifier("sendSystemMessage")
                        else if (mr.identifier == "sendError") mr.setIdentifier("sendFailure")
                        cu.addImport("net.minecraft.commands.CommandSourceStack")
                        changes.add(Change(javaFile, line, "Map FabricClientCommandSource method ref to CommandSourceStack", "FabricClientCommandSource", "CommandSourceStack", Confidence.HIGH, "f2n.1211.api.client-command-registration"))
                        exec.match("f2n.1211.api.client-command-registration", javaFile, line).accept()
                        modified = true
                    }
                }
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (t.nameAsString == "FabricClientCommandSource") {
                        val line = t.begin.map { it.line }.orElse(1)
                        t.setName("CommandSourceStack")
                        cu.addImport("net.minecraft.commands.CommandSourceStack")
                        changes.add(Change(javaFile, line, "Map FabricClientCommandSource type to CommandSourceStack", "FabricClientCommandSource", "CommandSourceStack", Confidence.HIGH, "f2n.1211.api.client-command-registration"))
                        exec.match("f2n.1211.api.client-command-registration", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 5. ServerLifecycleEvents.* -> NeoForge.EVENT_BUS
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ServerLifecycleEvents") continue
                    val (neoEventFqn, _, cbMethod) = SERVER_LIFECYCLE_MAP[scope.nameAsString] ?: continue
                    val neoEventSimple = neoEventFqn.substringAfterLast('.')
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 1) {
                                val p0 = lam.parameters[0].nameAsString
                                "NeoForge.EVENT_BUS.addListener(($neoEventSimple _f2nEv) -> { var $p0 = _f2nEv.getServer(); ${wrapLambdaBodyAsBlock(lam)} })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener(($neoEventSimple _f2nEv) -> ${mr.scope}.${mr.identifier}(_f2nEv.getServer()))"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener(($neoEventSimple _f2nEv) -> $cbVar.$cbMethod(_f2nEv.getServer()))"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport(neoEventFqn)
                        changes.add(Change(javaFile, line, "Convert ServerLifecycleEvents.${scope.nameAsString} to $neoEventSimple", "ServerLifecycleEvents.${scope.nameAsString}", neoEventSimple, Confidence.HIGH, "f2n.1211.api.server-lifecycle-events"))
                        exec.match("f2n.1211.api.server-lifecycle-events", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6. ServerTickEvents.* -> ServerTickEvent / LevelTickEvent
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ServerTickEvents") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    when (scope.nameAsString) {
                        "START_SERVER_TICK", "END_SERVER_TICK" -> {
                            val evType = if (scope.nameAsString == "START_SERVER_TICK") "ServerTickEvent.Pre" else "ServerTickEvent.Post"
                            val cbMethod = if (scope.nameAsString == "START_SERVER_TICK") "onStartTick" else "onEndTick"
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 1) {
                                        val p0 = lam.parameters[0].nameAsString
                                        "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { var $p0 = _f2nEv.getServer(); ${wrapLambdaBodyAsBlock(lam)} })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> ${mr.scope}.${mr.identifier}(_f2nEv.getServer()))"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> $cbVar.$cbMethod(_f2nEv.getServer()))"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.tick.ServerTickEvent")
                                changes.add(Change(javaFile, line, "Convert ServerTickEvents.${scope.nameAsString} to $evType", "ServerTickEvents.${scope.nameAsString}", evType, Confidence.HIGH, "f2n.1211.api.server-tick-events"))
                                exec.match("f2n.1211.api.server-tick-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        "START_WORLD_TICK", "END_WORLD_TICK" -> {
                            val evType = if (scope.nameAsString == "START_WORLD_TICK") "LevelTickEvent.Pre" else "LevelTickEvent.Post"
                            val cbMethod = if (scope.nameAsString == "START_WORLD_TICK") "onStartTick" else "onEndTick"
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 1) {
                                        val p0 = lam.parameters[0].nameAsString
                                        "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel $p0) { ${wrapLambdaBodyAsBlock(lam)} } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl) { ${mr.scope}.${mr.identifier}(_f2nLvl); } })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl) { $cbVar.$cbMethod(_f2nLvl); } })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.tick.LevelTickEvent")
                                cu.addImport("net.minecraft.server.level.ServerLevel")
                                changes.add(Change(javaFile, line, "Convert ServerTickEvents.${scope.nameAsString} to $evType", "ServerTickEvents.${scope.nameAsString}", evType, Confidence.HIGH, "f2n.1211.api.server-tick-events"))
                                exec.match("f2n.1211.api.server-tick-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                    }
                }
            }

            // 6b. ServerEntityEvents.ENTITY_LOAD / ENTITY_UNLOAD -> EntityJoinLevelEvent / EntityLeaveLevelEvent
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ServerEntityEvents") continue
                    val (evFqn, evSimple, cbMethod) = when (scope.nameAsString) {
                        "ENTITY_LOAD" -> Triple("net.neoforged.neoforge.event.entity.EntityJoinLevelEvent", "EntityJoinLevelEvent", "onLoad")
                        "ENTITY_UNLOAD" -> Triple("net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent", "EntityLeaveLevelEvent", "onUnload")
                        else -> continue
                    }
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 2) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                "NeoForge.EVENT_BUS.addListener(($evSimple _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel $p1) { var $p0 = _f2nEv.getEntity(); ${wrapLambdaBodyAsBlock(lam)} } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener(($evSimple _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl) { ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nLvl); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener(($evSimple _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl) { $cbVar.$cbMethod(_f2nEv.getEntity(), _f2nLvl); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport(evFqn)
                        cu.addImport("net.minecraft.server.level.ServerLevel")
                        changes.add(Change(javaFile, line, "Convert ServerEntityEvents.${scope.nameAsString} to $evSimple", "ServerEntityEvents.${scope.nameAsString}", evSimple, Confidence.HIGH, "f2n.1211.api.server-entity-events"))
                        exec.match("f2n.1211.api.server-entity-events", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6c. ServerChunkEvents.CHUNK_LOAD / CHUNK_UNLOAD -> ChunkEvent.Load / ChunkEvent.Unload
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ServerChunkEvents") continue
                    val (evType, cbMethod) = when (scope.nameAsString) {
                        "CHUNK_LOAD" -> "ChunkEvent.Load" to "onChunkLoad"
                        "CHUNK_UNLOAD" -> "ChunkEvent.Unload" to "onChunkUnload"
                        else -> continue
                    }
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 2) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel $p0 && _f2nEv.getChunk() instanceof LevelChunk $p1) { ${wrapLambdaBodyAsBlock(lam)} } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl && _f2nEv.getChunk() instanceof LevelChunk _f2nChk) { ${mr.scope}.${mr.identifier}(_f2nLvl, _f2nChk); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl && _f2nEv.getChunk() instanceof LevelChunk _f2nChk) { $cbVar.$cbMethod(_f2nLvl, _f2nChk); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.level.ChunkEvent")
                        cu.addImport("net.minecraft.server.level.ServerLevel")
                        cu.addImport("net.minecraft.world.level.chunk.LevelChunk")
                        changes.add(Change(javaFile, line, "Convert ServerChunkEvents.${scope.nameAsString} to $evType", "ServerChunkEvents.${scope.nameAsString}", evType, Confidence.HIGH, "f2n.1211.api.server-chunk-events"))
                        exec.match("f2n.1211.api.server-chunk-events", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6d. ServerWorldEvents.LOAD / UNLOAD -> LevelEvent.Load / LevelEvent.Unload
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ServerWorldEvents") continue
                    val (evType, cbMethod) = when (scope.nameAsString) {
                        "LOAD" -> "LevelEvent.Load" to "onWorldLoad"
                        "UNLOAD" -> "LevelEvent.Unload" to "onWorldUnload"
                        else -> continue
                    }
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 2) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel $p1) { var $p0 = $p1.getServer(); ${wrapLambdaBodyAsBlock(lam)} } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl) { ${mr.scope}.${mr.identifier}(_f2nLvl.getServer(), _f2nLvl); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { if (_f2nEv.getLevel() instanceof ServerLevel _f2nLvl) { $cbVar.$cbMethod(_f2nLvl.getServer(), _f2nLvl); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.level.LevelEvent")
                        cu.addImport("net.minecraft.server.level.ServerLevel")
                        changes.add(Change(javaFile, line, "Convert ServerWorldEvents.${scope.nameAsString} to $evType", "ServerWorldEvents.${scope.nameAsString}", evType, Confidence.HIGH, "f2n.1211.api.server-world-events"))
                        exec.match("f2n.1211.api.server-world-events", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6e. AttackEntityCallback.EVENT.register(...) -> NeoForge AttackEntityEvent
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.player.AttackEntityCallback" } ||
                "net.fabricmc.fabric.api.event.player.AttackEntityCallback" in activeCallbackIfaces
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "AttackEntityCallback.EVENT") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 5) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                val p2 = lam.parameters[2].nameAsString
                                val p3 = lam.parameters[3].nameAsString
                                val p4 = lam.parameters[4].nameAsString
                                "NeoForge.EVENT_BUS.addListener((AttackEntityEvent _f2nEv) -> { var _f2nRes = ((java.util.function.Supplier<InteractionResult>) () -> { var $p0 = _f2nEv.getEntity(); var $p1 = $p0.level(); var $p2 = InteractionHand.MAIN_HAND; var $p3 = _f2nEv.getTarget(); EntityHitResult $p4 = null; ${wrapLambdaBodyAsReturnBlock(lam)} }).get(); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCanceled(true); } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener((AttackEntityEvent _f2nEv) -> { var _f2nRes = ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getEntity().level(), InteractionHand.MAIN_HAND, _f2nEv.getTarget(), null); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCanceled(true); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener((AttackEntityEvent _f2nEv) -> { var _f2nRes = $cbVar.interact(_f2nEv.getEntity(), _f2nEv.getEntity().level(), InteractionHand.MAIN_HAND, _f2nEv.getTarget(), null); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCanceled(true); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.entity.player.AttackEntityEvent")
                        cu.addImport("net.minecraft.world.InteractionHand")
                        cu.addImport("net.minecraft.world.InteractionResult")
                        if (unwrapEnclosed(arg) is LambdaExpr) cu.addImport("net.minecraft.world.phys.EntityHitResult")
                        changes.add(Change(javaFile, line, "Convert AttackEntityCallback to NeoForge AttackEntityEvent", "AttackEntityCallback.EVENT.register(...)", "AttackEntityEvent", Confidence.HIGH, "f2n.1211.api.attack-entity-callback"))
                        exec.match("f2n.1211.api.attack-entity-callback", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6f. UseBlockCallback.EVENT.register(...) -> NeoForge PlayerInteractEvent.RightClickBlock
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.player.UseBlockCallback" } ||
                "net.fabricmc.fabric.api.event.player.UseBlockCallback" in activeCallbackIfaces
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "UseBlockCallback.EVENT") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 4) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                val p2 = lam.parameters[2].nameAsString
                                val p3 = lam.parameters[3].nameAsString
                                "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock _f2nEv) -> { var _f2nRes = ((java.util.function.Supplier<InteractionResult>) () -> { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getLevel(); var $p2 = _f2nEv.getHand(); var $p3 = _f2nEv.getHitVec(); ${wrapLambdaBodyAsReturnBlock(lam)} }).get(); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCancellationResult(_f2nRes); _f2nEv.setCanceled(true); } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock _f2nEv) -> { var _f2nRes = ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand(), _f2nEv.getHitVec()); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCancellationResult(_f2nRes); _f2nEv.setCanceled(true); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickBlock _f2nEv) -> { var _f2nRes = $cbVar.interact(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand(), _f2nEv.getHitVec()); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCancellationResult(_f2nRes); _f2nEv.setCanceled(true); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                        cu.addImport("net.minecraft.world.InteractionResult")
                        changes.add(Change(javaFile, line, "Convert UseBlockCallback to NeoForge PlayerInteractEvent.RightClickBlock", "UseBlockCallback.EVENT.register(...)", "PlayerInteractEvent.RightClickBlock", Confidence.HIGH, "f2n.1211.api.use-block-callback"))
                        exec.match("f2n.1211.api.use-block-callback", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6g. UseEntityCallback.EVENT.register(...) -> NeoForge PlayerInteractEvent.EntityInteract
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.player.UseEntityCallback" } ||
                "net.fabricmc.fabric.api.event.player.UseEntityCallback" in activeCallbackIfaces
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "UseEntityCallback.EVENT") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 5) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                val p2 = lam.parameters[2].nameAsString
                                val p3 = lam.parameters[3].nameAsString
                                val p4 = lam.parameters[4].nameAsString
                                "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.EntityInteract _f2nEv) -> { var _f2nRes = ((java.util.function.Supplier<InteractionResult>) () -> { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getLevel(); var $p2 = _f2nEv.getHand(); var $p3 = _f2nEv.getTarget(); EntityHitResult $p4 = null; ${wrapLambdaBodyAsReturnBlock(lam)} }).get(); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCancellationResult(_f2nRes); _f2nEv.setCanceled(true); } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.EntityInteract _f2nEv) -> { var _f2nRes = ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand(), _f2nEv.getTarget(), null); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCancellationResult(_f2nRes); _f2nEv.setCanceled(true); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.EntityInteract _f2nEv) -> { var _f2nRes = $cbVar.interact(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand(), _f2nEv.getTarget(), null); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCancellationResult(_f2nRes); _f2nEv.setCanceled(true); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                        cu.addImport("net.minecraft.world.InteractionResult")
                        if (unwrapEnclosed(arg) is LambdaExpr) cu.addImport("net.minecraft.world.phys.EntityHitResult")
                        changes.add(Change(javaFile, line, "Convert UseEntityCallback to NeoForge PlayerInteractEvent.EntityInteract", "UseEntityCallback.EVENT.register(...)", "PlayerInteractEvent.EntityInteract", Confidence.HIGH, "f2n.1211.api.use-entity-callback"))
                        exec.match("f2n.1211.api.use-entity-callback", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6h. AttackBlockCallback.EVENT.register(...) -> NeoForge PlayerInteractEvent.LeftClickBlock
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.player.AttackBlockCallback" } ||
                "net.fabricmc.fabric.api.event.player.AttackBlockCallback" in activeCallbackIfaces
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "AttackBlockCallback.EVENT") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 5) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                val p2 = lam.parameters[2].nameAsString
                                val p3 = lam.parameters[3].nameAsString
                                val p4 = lam.parameters[4].nameAsString
                                "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.LeftClickBlock _f2nEv) -> { if (_f2nEv.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START && _f2nEv.getAction() != PlayerInteractEvent.LeftClickBlock.Action.CLIENT_HOLD) return; var _f2nRes = ((java.util.function.Supplier<InteractionResult>) () -> { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getLevel(); var $p2 = _f2nEv.getHand(); var $p3 = _f2nEv.getPos(); var $p4 = _f2nEv.getFace(); ${wrapLambdaBodyAsReturnBlock(lam)} }).get(); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCanceled(true); } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.LeftClickBlock _f2nEv) -> { if (_f2nEv.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START && _f2nEv.getAction() != PlayerInteractEvent.LeftClickBlock.Action.CLIENT_HOLD) return; var _f2nRes = ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand(), _f2nEv.getPos(), _f2nEv.getFace()); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCanceled(true); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.LeftClickBlock _f2nEv) -> { if (_f2nEv.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START && _f2nEv.getAction() != PlayerInteractEvent.LeftClickBlock.Action.CLIENT_HOLD) return; var _f2nRes = $cbVar.interact(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand(), _f2nEv.getPos(), _f2nEv.getFace()); if (_f2nRes != InteractionResult.PASS) { _f2nEv.setCanceled(true); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                        cu.addImport("net.minecraft.world.InteractionResult")
                        changes.add(Change(javaFile, line, "Convert AttackBlockCallback to NeoForge PlayerInteractEvent.LeftClickBlock", "AttackBlockCallback.EVENT.register(...)", "PlayerInteractEvent.LeftClickBlock", Confidence.HIGH, "f2n.1211.api.attack-block-callback"))
                        exec.match("f2n.1211.api.attack-block-callback", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6i. UseItemCallback.EVENT.register(...) -> NeoForge PlayerInteractEvent.RightClickItem
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.player.UseItemCallback" } ||
                "net.fabricmc.fabric.api.event.player.UseItemCallback" in activeCallbackIfaces
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "UseItemCallback.EVENT") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 3) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                val p2 = lam.parameters[2].nameAsString
                                "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickItem _f2nEv) -> { var _f2nRes = ((java.util.function.Supplier<net.minecraft.world.InteractionResultHolder<net.minecraft.world.item.ItemStack>>) () -> { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getLevel(); var $p2 = _f2nEv.getHand(); ${wrapLambdaBodyAsReturnBlock(lam)} }).get(); if (_f2nRes.getResult() != InteractionResult.PASS) { if (_f2nRes.getResult().consumesAction() && _f2nRes.getObject() != null && _f2nRes.getObject() != _f2nEv.getEntity().getItemInHand(_f2nEv.getHand())) { _f2nEv.getEntity().setItemInHand(_f2nEv.getHand(), _f2nRes.getObject()); } _f2nEv.setCancellationResult(_f2nRes.getResult()); _f2nEv.setCanceled(true); } })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickItem _f2nEv) -> { var _f2nRes = ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand()); if (_f2nRes.getResult() != InteractionResult.PASS) { if (_f2nRes.getResult().consumesAction() && _f2nRes.getObject() != null && _f2nRes.getObject() != _f2nEv.getEntity().getItemInHand(_f2nEv.getHand())) { _f2nEv.getEntity().setItemInHand(_f2nEv.getHand(), _f2nRes.getObject()); } _f2nEv.setCancellationResult(_f2nRes.getResult()); _f2nEv.setCanceled(true); } })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener((PlayerInteractEvent.RightClickItem _f2nEv) -> { var _f2nRes = $cbVar.interact(_f2nEv.getEntity(), _f2nEv.getLevel(), _f2nEv.getHand()); if (_f2nRes.getResult() != InteractionResult.PASS) { if (_f2nRes.getResult().consumesAction() && _f2nRes.getObject() != null && _f2nRes.getObject() != _f2nEv.getEntity().getItemInHand(_f2nEv.getHand())) { _f2nEv.getEntity().setItemInHand(_f2nEv.getHand(), _f2nRes.getObject()); } _f2nEv.setCancellationResult(_f2nRes.getResult()); _f2nEv.setCanceled(true); } })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")
                        cu.addImport("net.minecraft.world.InteractionResult")
                        changes.add(Change(javaFile, line, "Convert UseItemCallback to NeoForge PlayerInteractEvent.RightClickItem", "UseItemCallback.EVENT.register(...)", "PlayerInteractEvent.RightClickItem", Confidence.HIGH, "f2n.1211.api.use-item-callback"))
                        exec.match("f2n.1211.api.use-item-callback", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 6j. PlayerBlockBreakEvents.BEFORE / AFTER / CANCELED -> NeoForge BlockEvent.BreakEvent
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "PlayerBlockBreakEvents") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val evArgs = "((net.minecraft.world.level.Level) _f2nEv.getLevel()), _f2nEv.getPlayer(), _f2nEv.getPos(), _f2nEv.getState(), _f2nEv.getLevel().getBlockEntity(_f2nEv.getPos())"
                    when (scope.nameAsString) {
                        "BEFORE" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 5) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        val p2 = lam.parameters[2].nameAsString
                                        val p3 = lam.parameters[3].nameAsString
                                        val p4 = lam.parameters[4].nameAsString
                                        "NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent _f2nEv) -> { boolean _f2nAllow = ((java.util.function.BooleanSupplier) () -> { net.minecraft.world.level.Level $p0 = (net.minecraft.world.level.Level) _f2nEv.getLevel(); var $p1 = _f2nEv.getPlayer(); var $p2 = _f2nEv.getPos(); var $p3 = _f2nEv.getState(); var $p4 = _f2nEv.getLevel().getBlockEntity(_f2nEv.getPos()); ${wrapLambdaBodyAsReturnBlock(lam)} }).getAsBoolean(); if (!_f2nAllow) { _f2nEv.setCanceled(true); } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent _f2nEv) -> { if (!${mr.scope}.${mr.identifier}($evArgs)) { _f2nEv.setCanceled(true); } })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent _f2nEv) -> { if (!$cbVar.beforeBlockBreak($evArgs)) { _f2nEv.setCanceled(true); } })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.level.BlockEvent")
                                changes.add(Change(javaFile, line, "Convert PlayerBlockBreakEvents.BEFORE to NeoForge BlockEvent.BreakEvent", "PlayerBlockBreakEvents.BEFORE.register(...)", "BlockEvent.BreakEvent", Confidence.HIGH, "f2n.1211.api.player-block-break-events"))
                                exec.match("f2n.1211.api.player-block-break-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        "AFTER" -> {
                            val unsafeAfterBreakMethods = setOf(
                                "setBlock", "setBlockAndUpdate", "setBlockState",
                                "removeBlock", "destroyBlock",
                                "getBlockState", "getBlockEntity", "getFluidState", "isEmptyBlock",
                            )
                            val lam = arg as? LambdaExpr
                            if (lam == null || lam.parameters.size != 5) {
                                exec.match("f2n.1211.api.refusal-player-block-break-events", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: Non-inline PlayerBlockBreakEvents.AFTER handler cannot be statically verified as free of post-break block-state queries/mutations on NeoForge pre-break BlockEvent.BreakEvent.")
                                continue
                            }
                            val unsafeCall = lam.body.findAll(MethodCallExpr::class.java).firstOrNull { mc ->
                                mc.nameAsString in unsafeAfterBreakMethods
                            }?.nameAsString ?: lam.body.findAll(MethodReferenceExpr::class.java).firstOrNull { mr ->
                                mr.identifier in unsafeAfterBreakMethods
                            }?.identifier
                            if (unsafeCall != null) {
                                exec.match("f2n.1211.api.refusal-player-block-break-events", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: PlayerBlockBreakEvents.AFTER calls '$unsafeCall(...)', which observes/mutates post-break block state and cannot be mapped losslessly onto pre-break NeoForge BlockEvent.BreakEvent.")
                                continue
                            }
                            val p0 = lam.parameters[0].nameAsString
                            val p1 = lam.parameters[1].nameAsString
                            val p2 = lam.parameters[2].nameAsString
                            val p3 = lam.parameters[3].nameAsString
                            val p4 = lam.parameters[4].nameAsString
                            call.replace(
                                parseExpr(
                                    "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, BlockEvent.BreakEvent.class, _f2nEv -> { net.minecraft.world.level.Level $p0 = (net.minecraft.world.level.Level) _f2nEv.getLevel(); var $p1 = _f2nEv.getPlayer(); var $p2 = _f2nEv.getPos(); var $p3 = _f2nEv.getState(); var $p4 = _f2nEv.getLevel().getBlockEntity(_f2nEv.getPos()); ${wrapLambdaBodyAsBlock(lam)} })"
                                )
                            )
                            cu.addImport("net.neoforged.neoforge.common.NeoForge")
                            cu.addImport("net.neoforged.neoforge.event.level.BlockEvent")
                            cu.addImport("net.neoforged.bus.api.EventPriority")
                            changes.add(Change(javaFile, line, "Convert PlayerBlockBreakEvents.AFTER to NeoForge BlockEvent.BreakEvent (LOWEST, non-canceled)", "PlayerBlockBreakEvents.AFTER.register(...)", "BlockEvent.BreakEvent", Confidence.HIGH, "f2n.1211.api.player-block-break-events"))
                            exec.match("f2n.1211.api.player-block-break-events", javaFile, line).accept()
                            modified = true
                        }
                        "CANCELED" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 5) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        val p2 = lam.parameters[2].nameAsString
                                        val p3 = lam.parameters[3].nameAsString
                                        val p4 = lam.parameters[4].nameAsString
                                        "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, BlockEvent.BreakEvent.class, _f2nEv -> { if (_f2nEv.isCanceled()) { net.minecraft.world.level.Level $p0 = (net.minecraft.world.level.Level) _f2nEv.getLevel(); var $p1 = _f2nEv.getPlayer(); var $p2 = _f2nEv.getPos(); var $p3 = _f2nEv.getState(); var $p4 = _f2nEv.getLevel().getBlockEntity(_f2nEv.getPos()); ${wrapLambdaBodyAsBlock(lam)} } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, BlockEvent.BreakEvent.class, _f2nEv -> { if (_f2nEv.isCanceled()) ${mr.scope}.${mr.identifier}($evArgs); })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, BlockEvent.BreakEvent.class, _f2nEv -> { if (_f2nEv.isCanceled()) $cbVar.onBlockBreakCanceled($evArgs); })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.level.BlockEvent")
                                cu.addImport("net.neoforged.bus.api.EventPriority")
                                changes.add(Change(javaFile, line, "Convert PlayerBlockBreakEvents.CANCELED to NeoForge BlockEvent.BreakEvent (LOWEST, receiveCanceled)", "PlayerBlockBreakEvents.CANCELED.register(...)", "BlockEvent.BreakEvent", Confidence.HIGH, "f2n.1211.api.player-block-break-events"))
                                exec.match("f2n.1211.api.player-block-break-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        else -> {
                            exec.match("f2n.1211.api.refusal-player-block-break-events", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: PlayerBlockBreakEvents.${scope.nameAsString} has no automated lossless NeoForge BlockEvent.BreakEvent equivalent.")
                        }
                    }
                }
            }

            // 6k. ServerPlayerEvents.COPY_FROM / AFTER_RESPAWN / JOIN / LEAVE -> PlayerEvent.Clone / PlayerRespawnEvent / PlayerLoggedInEvent / PlayerLoggedOutEvent
            run {
                val hasSpeImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.entity.event.v1")
                        )
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    val ownerStr = scope.scope.toString()
                    val isSpe = ownerStr == "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents" ||
                        (hasSpeImport && ownerStr == "ServerPlayerEvents")
                    if (!isSpe) continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    when (scope.nameAsString) {
                        "COPY_FROM" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 3) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        val p2 = lam.parameters[2].nameAsString
                                        "NeoForge.EVENT_BUS.addListener((PlayerEvent.Clone _f2nEv) -> { if (_f2nEv.getOriginal() instanceof net.minecraft.server.level.ServerPlayer $p0 && _f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer $p1) { boolean $p2 = !_f2nEv.isWasDeath(); ${wrapLambdaBodyAsBlock(lam)} } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.Clone _f2nEv) -> { if (_f2nEv.getOriginal() instanceof net.minecraft.server.level.ServerPlayer _f2nOld && _f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nNew) { ${mr.scope}.${mr.identifier}(_f2nOld, _f2nNew, !_f2nEv.isWasDeath()); } })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.Clone _f2nEv) -> { if (_f2nEv.getOriginal() instanceof net.minecraft.server.level.ServerPlayer _f2nOld && _f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nNew) { $cbVar.copyFromPlayer(_f2nOld, _f2nNew, !_f2nEv.isWasDeath()); } })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                                changes.add(Change(javaFile, line, "Convert ServerPlayerEvents.COPY_FROM to NeoForge PlayerEvent.Clone", "ServerPlayerEvents.COPY_FROM.register(...)", "PlayerEvent.Clone", Confidence.HIGH, "f2n.1211.api.server-player-events"))
                                exec.match("f2n.1211.api.server-player-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        "AFTER_RESPAWN" -> {
                            val lam = arg as? LambdaExpr
                            if (lam == null || lam.parameters.size != 3) {
                                exec.match("f2n.1211.api.refusal-server-player-events", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: Non-inline ServerPlayerEvents.AFTER_RESPAWN handler cannot be statically verified as not using oldPlayer on NeoForge PlayerEvent.PlayerRespawnEvent.")
                                continue
                            }
                            val p0 = lam.parameters[0].nameAsString
                            val p1 = lam.parameters[1].nameAsString
                            val p2 = lam.parameters[2].nameAsString
                            if (lam.body.findAll(NameExpr::class.java).any { it.nameAsString == p0 }) {
                                exec.match("f2n.1211.api.refusal-server-player-events", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: ServerPlayerEvents.AFTER_RESPAWN references oldPlayer ('$p0'), which NeoForge PlayerEvent.PlayerRespawnEvent does not expose.")
                                continue
                            }
                            call.replace(
                                parseExpr(
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerRespawnEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer $p1) { boolean $p2 = _f2nEv.isEndConquered(); ${wrapLambdaBodyAsBlock(lam)} } })"
                                )
                            )
                            cu.addImport("net.neoforged.neoforge.common.NeoForge")
                            cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                            changes.add(Change(javaFile, line, "Convert ServerPlayerEvents.AFTER_RESPAWN (unused oldPlayer) to NeoForge PlayerEvent.PlayerRespawnEvent", "ServerPlayerEvents.AFTER_RESPAWN.register(...)", "PlayerEvent.PlayerRespawnEvent", Confidence.HIGH, "f2n.1211.api.server-player-events"))
                            exec.match("f2n.1211.api.server-player-events", javaFile, line).accept()
                            modified = true
                        }
                        "JOIN" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 1) {
                                        val p0 = lam.parameters[0].nameAsString
                                        "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer $p0) { ${wrapLambdaBodyAsBlock(lam)} } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nSp) { ${mr.scope}.${mr.identifier}(_f2nSp); } })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nSp) { $cbVar.onJoin(_f2nSp); } })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                                changes.add(Change(javaFile, line, "Convert ServerPlayerEvents.JOIN to NeoForge PlayerEvent.PlayerLoggedInEvent", "ServerPlayerEvents.JOIN.register(...)", "PlayerEvent.PlayerLoggedInEvent", Confidence.HIGH, "f2n.1211.api.server-player-events"))
                                exec.match("f2n.1211.api.server-player-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        "LEAVE" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 1) {
                                        val p0 = lam.parameters[0].nameAsString
                                        "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer $p0) { ${wrapLambdaBodyAsBlock(lam)} } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nSp) { ${mr.scope}.${mr.identifier}(_f2nSp); } })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nSp) { $cbVar.onLeave(_f2nSp); } })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                                changes.add(Change(javaFile, line, "Convert ServerPlayerEvents.LEAVE to NeoForge PlayerEvent.PlayerLoggedOutEvent", "ServerPlayerEvents.LEAVE.register(...)", "PlayerEvent.PlayerLoggedOutEvent", Confidence.HIGH, "f2n.1211.api.server-player-events"))
                                exec.match("f2n.1211.api.server-player-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        else -> {
                            exec.match("f2n.1211.api.refusal-server-player-events", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: ServerPlayerEvents.${scope.nameAsString} has no automated lossless NeoForge PlayerEvent equivalent.")
                        }
                    }
                }
            }

            // 6l. ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD -> PlayerEvent.PlayerChangedDimensionEvent
            run {
                val hasSewcImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.entity.event.v1")
                        )
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    val ownerStr = scope.scope.toString()
                    val isSewc = ownerStr == "net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents" ||
                        (hasSewcImport && ownerStr == "ServerEntityWorldChangeEvents")
                    if (!isSewc) continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    if (scope.nameAsString == "AFTER_PLAYER_CHANGE_WORLD") {
                        val replaced = replaceEventRegistration(
                            call = call,
                            arg = arg,
                            lambdaHandler = { lam ->
                                if (lam.parameters.size == 3) {
                                    val p0 = lam.parameters[0].nameAsString
                                    val p1 = lam.parameters[1].nameAsString
                                    val p2 = lam.parameters[2].nameAsString
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer $p0 && $p0.getServer() != null) { net.minecraft.server.level.ServerLevel $p1 = $p0.getServer().getLevel(_f2nEv.getFrom()); net.minecraft.server.level.ServerLevel $p2 = $p0.getServer().getLevel(_f2nEv.getTo()); if ($p1 != null && $p2 != null) { ${wrapLambdaBodyAsBlock(lam)} } } })"
                                } else null
                            },
                            methodRefHandler = { mr ->
                                "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nSp && _f2nSp.getServer() != null) { net.minecraft.server.level.ServerLevel _f2nFrom = _f2nSp.getServer().getLevel(_f2nEv.getFrom()); net.minecraft.server.level.ServerLevel _f2nTo = _f2nSp.getServer().getLevel(_f2nEv.getTo()); if (_f2nFrom != null && _f2nTo != null) { ${mr.scope}.${mr.identifier}(_f2nSp, _f2nFrom, _f2nTo); } } })"
                            },
                            callbackObjHandler = { cbVar ->
                                "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof net.minecraft.server.level.ServerPlayer _f2nSp && _f2nSp.getServer() != null) { net.minecraft.server.level.ServerLevel _f2nFrom = _f2nSp.getServer().getLevel(_f2nEv.getFrom()); net.minecraft.server.level.ServerLevel _f2nTo = _f2nSp.getServer().getLevel(_f2nEv.getTo()); if (_f2nFrom != null && _f2nTo != null) { $cbVar.afterChangeWorld(_f2nSp, _f2nFrom, _f2nTo); } } })"
                            }
                        )
                        if (replaced) {
                            cu.addImport("net.neoforged.neoforge.common.NeoForge")
                            cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                            changes.add(Change(javaFile, line, "Convert ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD to NeoForge PlayerEvent.PlayerChangedDimensionEvent", "ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(...)", "PlayerEvent.PlayerChangedDimensionEvent", Confidence.HIGH, "f2n.1211.api.server-entity-world-change-events"))
                            exec.match("f2n.1211.api.server-entity-world-change-events", javaFile, line).accept()
                            modified = true
                        }
                    } else {
                        exec.match("f2n.1211.api.refusal-server-entity-world-change-events", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: ServerEntityWorldChangeEvents.${scope.nameAsString} has no automated lossless post-transfer NeoForge event equivalent.")
                    }
                }
            }

            // 6m. ServerMessageEvents.ALLOW_CHAT_MESSAGE / CHAT_MESSAGE -> NeoForge ServerChatEvent (inline lambda only, params unused, msg restricted to decoratedContent/signedContent)
            run {
                val hasSmeImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.message.v1.ServerMessageEvents") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.message.v1")
                        )
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    val ownerStr = scope.scope.toString()
                    val isSme = ownerStr == "net.fabricmc.fabric.api.message.v1.ServerMessageEvents" ||
                        (hasSmeImport && ownerStr == "ServerMessageEvents")
                    if (!isSme) continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    if (scope.nameAsString != "ALLOW_CHAT_MESSAGE" && scope.nameAsString != "CHAT_MESSAGE") {
                        exec.match("f2n.1211.api.refusal-server-message-events", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: ServerMessageEvents.${scope.nameAsString} has no automated lossless NeoForge ServerChatEvent equivalent.")
                        continue
                    }
                    val lam = unwrapEnclosed(arg) as? LambdaExpr
                    if (lam == null || lam.parameters.size != 3) {
                        exec.match("f2n.1211.api.refusal-server-message-events", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: Non-inline ServerMessageEvents.${scope.nameAsString} handler cannot be statically verified as not using signed PlayerChatMessage / ChatType.Bound on NeoForge ServerChatEvent.")
                        continue
                    }
                    val pMsg = lam.parameters[0].nameAsString
                    val pSender = lam.parameters[1].nameAsString
                    val pParams = lam.parameters[2].nameAsString
                    val clonedLam = lam.clone()
                    if (clonedLam.body.findAll(NameExpr::class.java).any { it.nameAsString == pParams }) {
                        exec.match("f2n.1211.api.refusal-server-message-events", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: ServerMessageEvents.${scope.nameAsString} uses ChatType.Bound ('$pParams'), which NeoForge ServerChatEvent does not expose.")
                        continue
                    }
                    val msgUses = clonedLam.body.findAll(NameExpr::class.java).filter { it.nameAsString == pMsg }
                    val msgAllSafe = msgUses.all { ne ->
                        val mc = ne.parentNode.orElse(null) as? MethodCallExpr
                        mc != null && mc.scope.orElse(null) === ne && mc.arguments.isEmpty() &&
                            (mc.nameAsString == "decoratedContent" || mc.nameAsString == "signedContent")
                    }
                    if (!msgAllSafe) {
                        exec.match("f2n.1211.api.refusal-server-message-events", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: ServerMessageEvents.${scope.nameAsString} uses PlayerChatMessage ('$pMsg') beyond decoratedContent()/signedContent(), which NeoForge ServerChatEvent does not expose.")
                        continue
                    }
                    for (ne in msgUses.toList()) {
                        val mc = ne.parentNode.orElse(null) as MethodCallExpr
                        val rep = if (mc.nameAsString == "decoratedContent") "_f2nEv.getMessage()" else "_f2nEv.getRawText()"
                        mc.replace(parseExpr(rep))
                    }
                    val senderDecl = if (clonedLam.body.findAll(NameExpr::class.java).any { it.nameAsString == pSender }) {
                        "net.minecraft.server.level.ServerPlayer $pSender = _f2nEv.getPlayer(); "
                    } else ""
                    if (scope.nameAsString == "ALLOW_CHAT_MESSAGE") {
                        call.replace(
                            parseExpr(
                                "NeoForge.EVENT_BUS.addListener((ServerChatEvent _f2nEv) -> { boolean _f2nAllow = ((java.util.function.BooleanSupplier) () -> { $senderDecl${wrapLambdaBodyAsReturnBlock(clonedLam)} }).getAsBoolean(); if (!_f2nAllow) { _f2nEv.setCanceled(true); } })"
                            )
                        )
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.ServerChatEvent")
                    } else {
                        call.replace(
                            parseExpr(
                                "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, ServerChatEvent.class, _f2nEv -> { $senderDecl${wrapLambdaBodyAsBlock(clonedLam)} })"
                            )
                        )
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.ServerChatEvent")
                        cu.addImport("net.neoforged.bus.api.EventPriority")
                    }
                    changes.add(Change(javaFile, line, "Convert ServerMessageEvents.${scope.nameAsString} to NeoForge ServerChatEvent", "ServerMessageEvents.${scope.nameAsString}.register(...)", "ServerChatEvent", Confidence.HIGH, "f2n.1211.api.server-message-events"))
                    exec.match("f2n.1211.api.server-message-events", javaFile, line).accept()
                    modified = true
                }
            }

            // 6n. EntitySleepEvents.ALLOW_SLEEPING -> NeoForge CanPlayerSleepEvent (all other sleep events fail closed!)
            run {
                val hasEseImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.entity.event.v1")
                        )
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    val ownerStr = scope.scope.toString()
                    val isEse = ownerStr == "net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents" ||
                        (hasEseImport && ownerStr == "EntitySleepEvents")
                    if (!isEse) continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    if (scope.nameAsString == "ALLOW_SLEEPING") {
                        val callback = unwrapEnclosed(arg)
                        val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                        if (stmt == null || (callback is LambdaExpr && callback.parameters.size != 2)) {
                            exec.match("f2n.1211.api.refusal-entity-sleep-events", javaFile, line)
                                .refuse("EVALUATION_ORDER_UNSAFE: ALLOW_SLEEPING needs a standalone registration and a two-argument callback.")
                            continue
                        }
                        val cb = freshLocal(cu, "_f2nSleep")
                        val event = freshLocal(cu, "_f2nEv")
                        val problem = freshLocal(cu, "_f2nProb")
                        // Target-type the reference here for eager null checks and selection of
                        // the Player overload even if the event supplies a ServerPlayer.
                        val functional = callback is MethodReferenceExpr || callback is LambdaExpr
                        val type = if (functional) {
                            "java.util.function.BiFunction<net.minecraft.world.entity.player.Player, net.minecraft.core.BlockPos, net.minecraft.world.entity.player.Player.BedSleepingProblem>"
                        } else "var"
                        val invoke = if (functional) "apply" else "allowSleep"
                        val replaced = stmt.replace(parseBlk("""
                            {
                                final $type $cb = $arg;
                                NeoForge.EVENT_BUS.addListener((CanPlayerSleepEvent $event) -> {
                                    if ($event.getProblem() == null) {
                                        var $problem = $cb.$invoke($event.getEntity(), $event.getPos());
                                        if ($problem != null) $event.setProblem($problem);
                                    }
                                });
                            }
                        """.trimIndent()))
                        if (replaced) {
                            cu.addImport("net.neoforged.neoforge.common.NeoForge")
                            cu.addImport("net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent")
                            changes.add(Change(javaFile, line, "Convert EntitySleepEvents.ALLOW_SLEEPING to NeoForge CanPlayerSleepEvent", "EntitySleepEvents.ALLOW_SLEEPING.register(...)", "CanPlayerSleepEvent", Confidence.HIGH, "f2n.1211.api.entity-sleep-events"))
                            exec.match("f2n.1211.api.entity-sleep-events", javaFile, line).accept()
                            modified = true
                        }
                    } else {
                        exec.match("f2n.1211.api.refusal-entity-sleep-events", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: EntitySleepEvents.${scope.nameAsString} has no automated lossless NeoForge 1.21.1 sleep event equivalent.")
                    }
                }
            }

            // 7. ClientTickEvents.* -> ClientTickEvent.Pre / Post
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ClientTickEvents") continue
                    val (evType, cbMethod) = when (scope.nameAsString) {
                        "START_CLIENT_TICK" -> "ClientTickEvent.Pre" to "onStartTick"
                        "END_CLIENT_TICK" -> "ClientTickEvent.Post" to "onEndTick"
                        else -> continue
                    }
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 1) {
                                val p0 = lam.parameters[0].nameAsString
                                "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { var $p0 = Minecraft.getInstance(); ${wrapLambdaBodyAsBlock(lam)} })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> ${mr.scope}.${mr.identifier}(Minecraft.getInstance()))"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> $cbVar.$cbMethod(Minecraft.getInstance()))"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.client.event.ClientTickEvent")
                        cu.addImport("net.minecraft.client.Minecraft")
                        changes.add(Change(javaFile, line, "Convert ClientTickEvents.${scope.nameAsString} to $evType", "ClientTickEvents.${scope.nameAsString}", evType, Confidence.HIGH, "f2n.1211.api.client-tick-events"))
                        exec.match("f2n.1211.api.client-tick-events", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 7b. HudRenderCallback.EVENT.register(...) -> RenderGuiEvent.Post
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback" } ||
                "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback" in activeCallbackIfaces
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "HudRenderCallback.EVENT") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 2) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                "NeoForge.EVENT_BUS.addListener((RenderGuiEvent.Post _f2nEv) -> { var $p0 = _f2nEv.getGuiGraphics(); var $p1 = _f2nEv.getPartialTick(); ${wrapLambdaBodyAsBlock(lam)} })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener((RenderGuiEvent.Post _f2nEv) -> ${mr.scope}.${mr.identifier}(_f2nEv.getGuiGraphics(), _f2nEv.getPartialTick()))"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener((RenderGuiEvent.Post _f2nEv) -> $cbVar.onHudRender(_f2nEv.getGuiGraphics(), _f2nEv.getPartialTick()))"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.client.event.RenderGuiEvent")
                        changes.add(Change(javaFile, line, "Convert HudRenderCallback to RenderGuiEvent.Post", "HudRenderCallback.EVENT.register(...)", "RenderGuiEvent.Post", Confidence.HIGH, "f2n.1211.api.hud-render-callback"))
                        exec.match("f2n.1211.api.hud-render-callback", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 7c. ScreenEvents.AFTER_INIT / BEFORE_INIT -> ScreenEvent.Init.Post / ScreenEvent.Init.Pre
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ScreenEvents") continue
                    val (evType, cbMethod) = when (scope.nameAsString) {
                        "AFTER_INIT" -> "ScreenEvent.Init.Post" to "afterInit"
                        "BEFORE_INIT" -> "ScreenEvent.Init.Pre" to "beforeInit"
                        else -> continue
                    }
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 4) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                val p2 = lam.parameters[2].nameAsString
                                val p3 = lam.parameters[3].nameAsString
                                "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { var $p0 = Minecraft.getInstance(); var $p1 = _f2nEv.getScreen(); int $p2 = $p1.width; int $p3 = $p1.height; ${wrapLambdaBodyAsBlock(lam)} })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { var _f2nScr = _f2nEv.getScreen(); ${mr.scope}.${mr.identifier}(Minecraft.getInstance(), _f2nScr, _f2nScr.width, _f2nScr.height); })"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener(($evType _f2nEv) -> { var _f2nScr = _f2nEv.getScreen(); $cbVar.$cbMethod(Minecraft.getInstance(), _f2nScr, _f2nScr.width, _f2nScr.height); })"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.client.event.ScreenEvent")
                        cu.addImport("net.minecraft.client.Minecraft")
                        changes.add(Change(javaFile, line, "Convert ScreenEvents.${scope.nameAsString} to $evType", "ScreenEvents.${scope.nameAsString}", evType, Confidence.HIGH, "f2n.1211.api.screen-events"))
                        exec.match("f2n.1211.api.screen-events", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 7d. ClientPlayConnectionEvents.JOIN / DISCONNECT -> ClientPlayerNetworkEvent.LoggingIn / LoggingOut
            // Fail-closed: if JOIN references PacketSender (param 1) or uses a non-inline handler, refuse explicitly!
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ClientPlayConnectionEvents") continue
                    val arg = unwrapEnclosed(call.arguments[0])
                    val line = call.begin.map { it.line }.orElse(1)
                    when (scope.nameAsString) {
                        "JOIN" -> {
                            if (arg is LambdaExpr && arg.parameters.size == 3) {
                                val p0 = arg.parameters[0].nameAsString
                                val p1 = arg.parameters[1].nameAsString
                                val p2 = arg.parameters[2].nameAsString
                                val senderUsed = arg.body.findAll(NameExpr::class.java).any { it.nameAsString == p1 }
                                if (senderUsed) {
                                    exec.match("f2n.1211.api.refusal-client-play-packet-sender", javaFile, line)
                                        .refuse("UNSUPPORTED_LOADER_API: ClientPlayConnectionEvents.JOIN uses Fabric PacketSender '$p1', which has no lossless NeoForge ClientPlayerNetworkEvent equivalent.")
                                } else {
                                    val handlerDecl = if (arg.body.findAll(NameExpr::class.java).any { it.nameAsString == p0 }) "var $p0 = $p2.getConnection(); " else ""
                                    call.replace(
                                        parseExpr("NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn _f2nEv) -> { var $p2 = Minecraft.getInstance(); $handlerDecl${wrapLambdaBodyAsBlock(arg)} })")
                                    )
                                    cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                    cu.addImport("net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent")
                                    cu.addImport("net.minecraft.client.Minecraft")
                                    changes.add(Change(javaFile, line, "Convert ClientPlayConnectionEvents.JOIN to ClientPlayerNetworkEvent.LoggingIn", "ClientPlayConnectionEvents.JOIN", "ClientPlayerNetworkEvent.LoggingIn", Confidence.HIGH, "f2n.1211.api.client-play-connection-events"))
                                    exec.match("f2n.1211.api.client-play-connection-events", javaFile, line).accept()
                                    modified = true
                                }
                            } else {
                                exec.match("f2n.1211.api.refusal-client-play-packet-sender", javaFile, line)
                                    .refuse("UNSUPPORTED_LOADER_API: Non-inline ClientPlayConnectionEvents.JOIN handler requires Fabric PacketSender, which has no lossless NeoForge equivalent.")
                            }
                        }
                        "DISCONNECT" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 2) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        val handlerDecl = if (lam.body.findAll(NameExpr::class.java).any { it.nameAsString == p0 }) "var $p0 = $p1.getConnection(); " else ""
                                        "NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut _f2nEv) -> { var $p1 = Minecraft.getInstance(); $handlerDecl${wrapLambdaBodyAsBlock(lam)} })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut _f2nEv) -> { var _f2nMc = Minecraft.getInstance(); ${mr.scope}.${mr.identifier}(_f2nMc.getConnection(), _f2nMc); })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut _f2nEv) -> { var _f2nMc = Minecraft.getInstance(); $cbVar.onPlayDisconnect(_f2nMc.getConnection(), _f2nMc); })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent")
                                cu.addImport("net.minecraft.client.Minecraft")
                                changes.add(Change(javaFile, line, "Convert ClientPlayConnectionEvents.DISCONNECT to ClientPlayerNetworkEvent.LoggingOut", "ClientPlayConnectionEvents.DISCONNECT", "ClientPlayerNetworkEvent.LoggingOut", Confidence.HIGH, "f2n.1211.api.client-play-connection-events"))
                                exec.match("f2n.1211.api.client-play-connection-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                    }
                }
            }

            // 8. ItemTooltipCallback.EVENT.register(...) -> ItemTooltipEvent (inline lambda, method ref, or callback object)
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" } ||
                "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" in activeCallbackIfaces
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "ItemTooltipCallback.EVENT") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    val replaced = replaceEventRegistration(
                        call = call,
                        arg = arg,
                        lambdaHandler = { lam ->
                            if (lam.parameters.size == 4) {
                                val p0 = lam.parameters[0].nameAsString
                                val p1 = lam.parameters[1].nameAsString
                                val p2 = lam.parameters[2].nameAsString
                                val p3 = lam.parameters[3].nameAsString
                                "NeoForge.EVENT_BUS.addListener((ItemTooltipEvent _f2nEv) -> { var $p0 = _f2nEv.getItemStack(); var $p1 = _f2nEv.getContext(); var $p2 = _f2nEv.getFlags(); var $p3 = _f2nEv.getToolTip(); ${wrapLambdaBodyAsBlock(lam)} })"
                            } else null
                        },
                        methodRefHandler = { mr ->
                            "NeoForge.EVENT_BUS.addListener((ItemTooltipEvent _f2nEv) -> ${mr.scope}.${mr.identifier}(_f2nEv.getItemStack(), _f2nEv.getContext(), _f2nEv.getFlags(), _f2nEv.getToolTip()))"
                        },
                        callbackObjHandler = { cbVar ->
                            "NeoForge.EVENT_BUS.addListener((ItemTooltipEvent _f2nEv) -> $cbVar.getTooltip(_f2nEv.getItemStack(), _f2nEv.getContext(), _f2nEv.getFlags(), _f2nEv.getToolTip()))"
                        }
                    )
                    if (replaced) {
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.entity.player.ItemTooltipEvent")
                        changes.add(Change(javaFile, line, "Convert ItemTooltipCallback to NeoForge ItemTooltipEvent", "ItemTooltipCallback.EVENT.register(...)", "NeoForge.EVENT_BUS.addListener(ItemTooltipEvent)", Confidence.HIGH, "f2n.1211.api.item-tooltip-callback"))
                        exec.match("f2n.1211.api.item-tooltip-callback", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 8b. ServerLivingEntityEvents (AFTER_DEATH / ALLOW_DEATH / ALLOW_DAMAGE / AFTER_DAMAGE)
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents" } ||
                activeCallbackIfaces.any { it.startsWith("net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.") }
            ) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ServerLivingEntityEvents") continue
                    val arg = call.arguments[0]
                    val line = call.begin.map { it.line }.orElse(1)
                    when (scope.nameAsString) {
                        "AFTER_DEATH" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 2) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (LivingDeathEvent _f2nEv) -> { if (!_f2nEv.isCanceled()) { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getSource(); ${wrapLambdaBodyAsBlock(lam)} } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (LivingDeathEvent _f2nEv) -> { if (!_f2nEv.isCanceled()) ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getSource()); })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (LivingDeathEvent _f2nEv) -> { if (!_f2nEv.isCanceled()) $cbVar.afterDeath(_f2nEv.getEntity(), _f2nEv.getSource()); })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.bus.api.EventPriority")
                                cu.addImport("net.neoforged.neoforge.event.entity.living.LivingDeathEvent")
                                changes.add(Change(javaFile, line, "Convert ServerLivingEntityEvents.AFTER_DEATH to LivingDeathEvent (LOWEST)", "ServerLivingEntityEvents.AFTER_DEATH", "LivingDeathEvent", Confidence.HIGH, "f2n.1211.api.server-living-entity-events"))
                                exec.match("f2n.1211.api.server-living-entity-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        "ALLOW_DEATH" -> {
                            val unwrappedArg = unwrapEnclosed(arg)
                            if (unwrappedArg is LambdaExpr && unwrappedArg.parameters.size == 3) {
                                val p0 = unwrappedArg.parameters[0].nameAsString
                                val p1 = unwrappedArg.parameters[1].nameAsString
                                val p2 = unwrappedArg.parameters[2].nameAsString
                                val amountUsed = unwrappedArg.body.findAll(NameExpr::class.java).any { it.nameAsString == p2 }
                                if (amountUsed) {
                                    exec.match("f2n.1211.api.refusal-server-living-entity-events", javaFile, line)
                                        .refuse("NON_LOSSLESS_FEATURE: ServerLivingEntityEvents.ALLOW_DEATH references damageAmount '$p2', which NeoForge LivingDeathEvent does not expose.")
                                } else {
                                    val bodyRet = wrapLambdaBodyAsReturnBlock(unwrappedArg)
                                    call.replace(
                                        parseExpr("NeoForge.EVENT_BUS.addListener((LivingDeathEvent _f2nEv) -> { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getSource(); java.util.function.BooleanSupplier _f2nFn = () -> { $bodyRet }; if (!_f2nFn.getAsBoolean()) _f2nEv.setCanceled(true); })")
                                    )
                                    cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                    cu.addImport("net.neoforged.neoforge.event.entity.living.LivingDeathEvent")
                                    changes.add(Change(javaFile, line, "Convert ServerLivingEntityEvents.ALLOW_DEATH to LivingDeathEvent", "ServerLivingEntityEvents.ALLOW_DEATH", "LivingDeathEvent", Confidence.HIGH, "f2n.1211.api.server-living-entity-events"))
                                    exec.match("f2n.1211.api.server-living-entity-events", javaFile, line).accept()
                                    modified = true
                                }
                            } else {
                                exec.match("f2n.1211.api.refusal-server-living-entity-events", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: Non-inline ServerLivingEntityEvents.ALLOW_DEATH requires damageAmount parameter not present on NeoForge LivingDeathEvent.")
                            }
                        }
                        "ALLOW_DAMAGE" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 3) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        val p2 = lam.parameters[2].nameAsString
                                        val bodyRet = wrapLambdaBodyAsReturnBlock(lam)
                                        "NeoForge.EVENT_BUS.addListener((LivingIncomingDamageEvent _f2nEv) -> { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getSource(); float $p2 = _f2nEv.getAmount(); java.util.function.BooleanSupplier _f2nFn = () -> { $bodyRet }; if (!_f2nFn.getAsBoolean()) _f2nEv.setCanceled(true); })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((LivingIncomingDamageEvent _f2nEv) -> { if (!${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getSource(), _f2nEv.getAmount())) _f2nEv.setCanceled(true); })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((LivingIncomingDamageEvent _f2nEv) -> { if (!$cbVar.allowDamage(_f2nEv.getEntity(), _f2nEv.getSource(), _f2nEv.getAmount())) _f2nEv.setCanceled(true); })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent")
                                changes.add(Change(javaFile, line, "Convert ServerLivingEntityEvents.ALLOW_DAMAGE to LivingIncomingDamageEvent", "ServerLivingEntityEvents.ALLOW_DAMAGE", "LivingIncomingDamageEvent", Confidence.HIGH, "f2n.1211.api.server-living-entity-events"))
                                exec.match("f2n.1211.api.server-living-entity-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        "AFTER_DAMAGE" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 5) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        val p2 = lam.parameters[2].nameAsString
                                        val p3 = lam.parameters[3].nameAsString
                                        val p4 = lam.parameters[4].nameAsString
                                        "NeoForge.EVENT_BUS.addListener((LivingDamageEvent.Post _f2nEv) -> { var $p0 = _f2nEv.getEntity(); var $p1 = _f2nEv.getSource(); float $p2 = _f2nEv.getOriginalDamage(); float $p3 = _f2nEv.getNewDamage(); boolean $p4 = _f2nEv.getBlockedDamage() > 0.0f; ${wrapLambdaBodyAsBlock(lam)} })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((LivingDamageEvent.Post _f2nEv) -> ${mr.scope}.${mr.identifier}(_f2nEv.getEntity(), _f2nEv.getSource(), _f2nEv.getOriginalDamage(), _f2nEv.getNewDamage(), _f2nEv.getBlockedDamage() > 0.0f))"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((LivingDamageEvent.Post _f2nEv) -> $cbVar.afterDamage(_f2nEv.getEntity(), _f2nEv.getSource(), _f2nEv.getOriginalDamage(), _f2nEv.getNewDamage(), _f2nEv.getBlockedDamage() > 0.0f))"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.entity.living.LivingDamageEvent")
                                changes.add(Change(javaFile, line, "Convert ServerLivingEntityEvents.AFTER_DAMAGE to LivingDamageEvent.Post", "ServerLivingEntityEvents.AFTER_DAMAGE", "LivingDamageEvent.Post", Confidence.HIGH, "f2n.1211.api.server-living-entity-events"))
                                exec.match("f2n.1211.api.server-living-entity-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                        else -> {
                            exec.match("f2n.1211.api.refusal-server-living-entity-events", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: ServerLivingEntityEvents.${scope.nameAsString} has no automated lossless NeoForge 1.21.1 rule.")
                        }
                    }
                }
            }

            // 8c. ServerPlayConnectionEvents.JOIN / DISCONNECT -> PlayerEvent.PlayerLoggedInEvent / PlayerLoggedOutEvent
            // Fail-closed: if JOIN references PacketSender or uses an unverified non-inline callback, refuse explicitly!
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents" || it.nameAsString == "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.Join" }) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val implJoin = cls.implementedTypes.any { it.nameWithScope == "ServerPlayConnectionEvents.Join" || it.nameWithScope == "Join" }
                    if (!implJoin) continue
                    val line = cls.begin.map { it.line }.orElse(1)
                    val readyMd = cls.methods.firstOrNull { it.nameAsString == "onPlayReady" && it.parameters.size == 3 }
                    val senderUsed = readyMd?.let { md ->
                        val sName = md.parameters[1].nameAsString
                        md.body.map { blk -> blk.findAll(NameExpr::class.java).any { it.nameAsString == sName } }.orElse(true)
                    } ?: true
                    if (readyMd != null && !senderUsed) {
                        cls.implementedTypes.removeIf { it.nameWithScope == "ServerPlayConnectionEvents.Join" || it.nameWithScope == "Join" }
                        readyMd.annotations.removeIf { it.nameAsString == "Override" }
                        readyMd.parameters.removeAt(1)
                        changes.add(Change(javaFile, line, "Adapt ServerPlayConnectionEvents.Join listener class (unused PacketSender removed)", "implements ServerPlayConnectionEvents.Join", "plain listener class", Confidence.HIGH, "f2n.1211.api.server-play-connection-events"))
                        exec.match("f2n.1211.api.server-play-connection-events", javaFile, line).accept()
                        modified = true
                    } else {
                        exec.match("f2n.1211.api.refusal-server-play-packet-sender", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: ServerPlayConnectionEvents.Join uses Fabric PacketSender, which has no lossless NeoForge PlayerLoggedInEvent equivalent.")
                    }
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "ServerPlayConnectionEvents") continue
                    val arg = unwrapEnclosed(call.arguments[0])
                    val line = call.begin.map { it.line }.orElse(1)
                    when (scope.nameAsString) {
                        "JOIN" -> {
                            if (arg is LambdaExpr && arg.parameters.size == 3) {
                                val p0 = arg.parameters[0].nameAsString
                                val p1 = arg.parameters[1].nameAsString
                                val p2 = arg.parameters[2].nameAsString
                                val senderUsed = arg.body.findAll(NameExpr::class.java).any { it.nameAsString == p1 }
                                if (senderUsed) {
                                    exec.match("f2n.1211.api.refusal-server-play-packet-sender", javaFile, line)
                                        .refuse("UNSUPPORTED_LOADER_API: ServerPlayConnectionEvents.JOIN uses Fabric PacketSender '$p1', which has no lossless NeoForge PlayerLoggedInEvent equivalent.")
                                } else {
                                    val hDecl = if (arg.body.findAll(NameExpr::class.java).any { it.nameAsString == p0 }) "var $p0 = _f2nSp.connection; " else ""
                                    val sDecl = if (arg.body.findAll(NameExpr::class.java).any { it.nameAsString == p2 }) "var $p2 = _f2nSp.getServer(); " else ""
                                    call.replace(
                                        parseExpr("NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof ServerPlayer _f2nSp) { $hDecl$sDecl${wrapLambdaBodyAsBlock(arg)} } })")
                                    )
                                    cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                    cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                                    cu.addImport("net.minecraft.server.level.ServerPlayer")
                                    changes.add(Change(javaFile, line, "Convert ServerPlayConnectionEvents.JOIN to PlayerEvent.PlayerLoggedInEvent", "ServerPlayConnectionEvents.JOIN", "PlayerEvent.PlayerLoggedInEvent", Confidence.HIGH, "f2n.1211.api.server-play-connection-events"))
                                    exec.match("f2n.1211.api.server-play-connection-events", javaFile, line).accept()
                                    modified = true
                                }
                            } else if (arg is ObjectCreationExpr && arg.type.nameAsString in safeServerJoinClasses) {
                                val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                                if (stmt != null) {
                                    stmt.replace(
                                        parseBlk("{ final var _f2nCb = $arg; NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof ServerPlayer _f2nSp) _f2nCb.onPlayReady(_f2nSp.connection, _f2nSp.getServer()); }); }")
                                    )
                                    cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                    cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                                    cu.addImport("net.minecraft.server.level.ServerPlayer")
                                    changes.add(Change(javaFile, line, "Convert ServerPlayConnectionEvents.JOIN callback object to PlayerEvent.PlayerLoggedInEvent", "ServerPlayConnectionEvents.JOIN.register(...)", "PlayerEvent.PlayerLoggedInEvent", Confidence.HIGH, "f2n.1211.api.server-play-connection-events"))
                                    exec.match("f2n.1211.api.server-play-connection-events", javaFile, line).accept()
                                    modified = true
                                }
                            } else {
                                exec.match("f2n.1211.api.refusal-server-play-packet-sender", javaFile, line)
                                    .refuse("UNSUPPORTED_LOADER_API: Unverified ServerPlayConnectionEvents.JOIN handler may require Fabric PacketSender, which has no lossless NeoForge equivalent.")
                            }
                        }
                        "DISCONNECT" -> {
                            val replaced = replaceEventRegistration(
                                call = call,
                                arg = arg,
                                lambdaHandler = { lam ->
                                    if (lam.parameters.size == 2) {
                                        val p0 = lam.parameters[0].nameAsString
                                        val p1 = lam.parameters[1].nameAsString
                                        val hDecl = if (lam.body.findAll(NameExpr::class.java).any { it.nameAsString == p0 }) "var $p0 = _f2nSp.connection; " else ""
                                        val sDecl = if (lam.body.findAll(NameExpr::class.java).any { it.nameAsString == p1 }) "var $p1 = _f2nSp.getServer(); " else ""
                                        "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof ServerPlayer _f2nSp) { $hDecl$sDecl${wrapLambdaBodyAsBlock(lam)} } })"
                                    } else null
                                },
                                methodRefHandler = { mr ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof ServerPlayer _f2nSp) ${mr.scope}.${mr.identifier}(_f2nSp.connection, _f2nSp.getServer()); })"
                                },
                                callbackObjHandler = { cbVar ->
                                    "NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent _f2nEv) -> { if (_f2nEv.getEntity() instanceof ServerPlayer _f2nSp) $cbVar.onPlayDisconnect(_f2nSp.connection, _f2nSp.getServer()); })"
                                }
                            )
                            if (replaced) {
                                cu.addImport("net.neoforged.neoforge.common.NeoForge")
                                cu.addImport("net.neoforged.neoforge.event.entity.player.PlayerEvent")
                                cu.addImport("net.minecraft.server.level.ServerPlayer")
                                changes.add(Change(javaFile, line, "Convert ServerPlayConnectionEvents.DISCONNECT to PlayerEvent.PlayerLoggedOutEvent", "ServerPlayConnectionEvents.DISCONNECT", "PlayerEvent.PlayerLoggedOutEvent", Confidence.HIGH, "f2n.1211.api.server-play-connection-events"))
                                exec.match("f2n.1211.api.server-play-connection-events", javaFile, line).accept()
                                modified = true
                            }
                        }
                    }
                }
            }

            // 9. ItemGroupEvents.modifyEntriesEvent(tabKey).register(...) + FabricItemGroupEntries
            fun rewriteCreativeTabEntries(scopeNode: Node, entriesParamName: String): Boolean {
                var ok = true
                for (mc in scopeNode.findAll(MethodCallExpr::class.java).toList()) {
                    if (!mc.scope.map { it.toString() == entriesParamName }.orElse(false)) continue
                    val line = mc.begin.map { it.line }.orElse(1)
                    when (mc.nameAsString) {
                        "add" -> {
                            mc.setName("accept")
                        }
                        "addAfter", "addBefore" -> {
                            val stmt = mc.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                            if (stmt == null || mc.arguments.size < 2 || mc.arguments[0] is LambdaExpr || mc.arguments[0] is MethodReferenceExpr) {
                                exec.match("f2n.1211.api.refusal-item-group-events", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: FabricItemGroupEntries.${mc.nameAsString}(...) with predicate/non-statement form has no automated lossless NeoForge BuildCreativeModeTabContentsEvent mapping.")
                                ok = false
                                continue
                            }
                            val anchorExpr = mc.arguments[0].toString()
                            val restArgs = mc.arguments.drop(1).joinToString(", ") { it.toString() }
                            val isAfter = mc.nameAsString == "addAfter"
                            val insertMethod = if (isAfter) "insertAfter" else "insertBefore"
                            val advanceAnchor = if (isAfter) "_f2nAnchor = _f2nSt;" else ""
                            val blockCode = """
                                {
                                    Object _f2nAnchorRaw = $anchorExpr;
                                    var _f2nAnchor = (_f2nAnchorRaw instanceof net.minecraft.world.item.ItemStack _f2nAs ? _f2nAs : ((net.minecraft.world.level.ItemLike) _f2nAnchorRaw).asItem().getDefaultInstance());
                                    var _f2nVis = net.minecraft.world.item.CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS;
                                    Object[] _f2nRawArgs = new Object[]{ $restArgs };
                                    int _f2nLen = _f2nRawArgs.length;
                                    if (_f2nLen > 1 && _f2nRawArgs[_f2nLen - 1] instanceof net.minecraft.world.item.CreativeModeTab.TabVisibility _f2nTv) {
                                        _f2nVis = _f2nTv;
                                        _f2nLen--;
                                    }
                                    for (int _f2nI = 0; _f2nI < _f2nLen; _f2nI++) {
                                        Object _f2nRaw = _f2nRawArgs[_f2nI];
                                        java.lang.Iterable<?> _f2nItems = (_f2nRaw instanceof java.util.Collection<?> _f2nCol) ? _f2nCol : java.util.List.of(_f2nRaw);
                                        for (Object _f2nEl : _f2nItems) {
                                            var _f2nSt = (_f2nEl instanceof net.minecraft.world.item.ItemStack _f2nIs ? _f2nIs : ((net.minecraft.world.level.ItemLike) _f2nEl).asItem().getDefaultInstance());
                                            $entriesParamName.$insertMethod(_f2nAnchor, _f2nSt, _f2nVis);
                                            $advanceAnchor
                                        }
                                    }
                                }
                            """.trimIndent()
                            stmt.replace(parseBlk(blockCode))
                        }
                        "prepend" -> {
                            val stmt = mc.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                            if (stmt == null || mc.arguments.isEmpty()) {
                                exec.match("f2n.1211.api.refusal-item-group-events", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: FabricItemGroupEntries.prepend(...) has no automated lossless NeoForge BuildCreativeModeTabContentsEvent mapping.")
                                ok = false
                                continue
                            }
                            val allArgs = mc.arguments.joinToString(", ") { it.toString() }
                            val blockCode = """
                                {
                                    var _f2nVis = net.minecraft.world.item.CreativeModeTab.TabVisibility.PARENT_AND_SEARCH_TABS;
                                    Object[] _f2nRawArgs = new Object[]{ $allArgs };
                                    int _f2nLen = _f2nRawArgs.length;
                                    if (_f2nLen > 1 && _f2nRawArgs[_f2nLen - 1] instanceof net.minecraft.world.item.CreativeModeTab.TabVisibility _f2nTv) {
                                        _f2nVis = _f2nTv;
                                        _f2nLen--;
                                    }
                                    var _f2nList = new java.util.ArrayList<net.minecraft.world.item.ItemStack>();
                                    for (int _f2nI = 0; _f2nI < _f2nLen; _f2nI++) {
                                        Object _f2nRaw = _f2nRawArgs[_f2nI];
                                        java.lang.Iterable<?> _f2nItems = (_f2nRaw instanceof java.util.Collection<?> _f2nCol) ? _f2nCol : java.util.List.of(_f2nRaw);
                                        for (Object _f2nEl : _f2nItems) {
                                            _f2nList.add(_f2nEl instanceof net.minecraft.world.item.ItemStack _f2nIs ? _f2nIs : ((net.minecraft.world.level.ItemLike) _f2nEl).asItem().getDefaultInstance());
                                        }
                                    }
                                    for (int _f2nIdx = _f2nList.size() - 1; _f2nIdx >= 0; _f2nIdx--) {
                                        $entriesParamName.insertFirst(_f2nList.get(_f2nIdx), _f2nVis);
                                    }
                                }
                            """.trimIndent()
                            stmt.replace(parseBlk(blockCode))
                        }
                    }
                }
                return ok
            }
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries" }) {
                for (md in cu.findAll(MethodDeclaration::class.java)) {
                    val entryParams = md.parameters.filter { it.typeAsString == "FabricItemGroupEntries" }
                    if (entryParams.isNotEmpty()) {
                        var allOk = true
                        for (p in entryParams) {
                            val pName = p.nameAsString
                            p.setType(parseTyp("BuildCreativeModeTabContentsEvent"))
                            if (!rewriteCreativeTabEntries(md, pName)) allOk = false
                        }
                        if (allOk) {
                            cu.addImport("net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent")
                            val line = md.begin.map { it.line }.orElse(1)
                            changes.add(Change(javaFile, line, "Convert FabricItemGroupEntries parameter to BuildCreativeModeTabContentsEvent", "FabricItemGroupEntries", "BuildCreativeModeTabContentsEvent", Confidence.HIGH, "f2n.1211.api.item-group-events"))
                            exec.match("f2n.1211.api.item-group-events", javaFile, line).accept()
                            modified = true
                        }
                    }
                }
            }
            if (primaryMainFqn != null && cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (scope.nameAsString != "modifyEntriesEvent" || scope.arguments.size != 1) continue
                    if (scope.scope.map { it.toString() }.orElse("") != "ItemGroupEvents") continue
                    val tabKeyExpr = scope.arguments[0].toString()
                    val arg = unwrapEnclosed(call.arguments[0])
                    val line = call.begin.map { it.line }.orElse(1)
                    val exprStr = when (arg) {
                        is LambdaExpr -> if (arg.parameters.size == 1) {
                            val p0 = arg.parameters[0].nameAsString
                            val clonedBody = arg.clone()
                            if (rewriteCreativeTabEntries(clonedBody, p0)) {
                                "$primaryMainFqn.f2nRegisterCreativeTab($tabKeyExpr, ($p0) -> { ${wrapLambdaBodyAsBlock(clonedBody)} })"
                            } else null
                        } else null
                        is MethodReferenceExpr ->
                            "$primaryMainFqn.f2nRegisterCreativeTab($tabKeyExpr, ${arg.scope}::${arg.identifier})"
                        else -> null
                    }
                    if (exprStr != null) {
                        call.replace(parseExpr(exprStr))
                        needsModBusCreativeTabQueue = true
                        changes.add(Change(javaFile, line, "Convert ItemGroupEvents.modifyEntriesEvent to BuildCreativeModeTabContentsEvent", "ItemGroupEvents.modifyEntriesEvent(...)", "BuildCreativeModeTabContentsEvent", Confidence.HIGH, "f2n.1211.api.item-group-events"))
                        exec.match("f2n.1211.api.item-group-events", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 9a2. FabricDefaultAttributeRegistry.register(entityType, attrs) -> NeoForge EntityAttributeCreationEvent
            if (primaryMainFqn != null && cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "register" && call.arguments.size == 2 &&
                        call.scope.map { it.toString() == "FabricDefaultAttributeRegistry" }.orElse(false)
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.replace(parseExpr("$primaryMainFqn.f2nRegisterEntityAttributes(() -> ${call.arguments[0]}, () -> ${call.arguments[1]})"))
                        needsEntityAttributesQueue = true
                        changes.add(Change(javaFile, line, "Convert FabricDefaultAttributeRegistry.register to EntityAttributeCreationEvent", "FabricDefaultAttributeRegistry.register(...)", "f2nRegisterEntityAttributes(...)", Confidence.HIGH, "f2n.1211.api.entity-default-attributes"))
                        exec.match("f2n.1211.api.entity-default-attributes", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 9b. FabricItemGroup.builder() -> CreativeModeTab.builder()
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "builder" && call.arguments.isEmpty() &&
                        call.scope.map { it.toString() == "FabricItemGroup" }.orElse(false)
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.setScope(NameExpr("CreativeModeTab"))
                        cu.addImport("net.minecraft.world.item.CreativeModeTab")
                        changes.add(Change(javaFile, line, "Convert FabricItemGroup.builder() to CreativeModeTab.builder()", "FabricItemGroup.builder()", "CreativeModeTab.builder()", Confidence.HIGH, "f2n.1211.api.fabric-item-group"))
                        exec.match("f2n.1211.api.fabric-item-group", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 9c. FabricBlockEntityTypeBuilder.create(factory, blocks...).build() -> BlockEntityType.Builder.of(factory, blocks...).build(null)
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "build" && call.arguments.isEmpty()) {
                        val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                        if (inner.nameAsString == "create" && inner.scope.map { it.toString() == "FabricBlockEntityTypeBuilder" }.orElse(false)) {
                            val line = call.begin.map { it.line }.orElse(1)
                            val argsStr = inner.arguments.joinToString(", ")
                            call.replace(parseExpr("BlockEntityType.Builder.of($argsStr).build(null)"))
                            cu.addImport("net.minecraft.world.level.block.entity.BlockEntityType")
                            changes.add(Change(javaFile, line, "Convert FabricBlockEntityTypeBuilder.create(...).build() to BlockEntityType.Builder.of(...).build(null)", "FabricBlockEntityTypeBuilder.create(...).build()", "BlockEntityType.Builder.of(...).build(null)", Confidence.HIGH, "f2n.1211.api.fabric-block-entity-builder"))
                            exec.match("f2n.1211.api.fabric-block-entity-builder", javaFile, line).accept()
                            modified = true
                        }
                    }
                }
            }

            // 9d. BlockRenderLayerMap.INSTANCE.putBlock(block, layer) -> deferred FMLClientSetupEvent ItemBlockRenderTypes.setRenderLayer
            val clientTargetOwner = primaryClientFqn ?: primaryMainFqn
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.scope.map { it.toString() == "BlockRenderLayerMap.INSTANCE" }.orElse(false)) {
                        val line = call.begin.map { it.line }.orElse(1)
                        if (call.nameAsString == "putBlock" && call.arguments.size == 2) {
                            if (clientTargetOwner != null) {
                                call.replace(parseExpr("$clientTargetOwner.f2nRegisterBlockRenderLayer(() -> ${call.arguments[0]}, () -> ${call.arguments[1]})"))
                                needsClientRenderLayerQueue = true
                            } else {
                                call.replace(parseExpr("ItemBlockRenderTypes.setRenderLayer(${call.arguments[0]}, ${call.arguments[1]})"))
                                cu.addImport("net.minecraft.client.renderer.ItemBlockRenderTypes")
                            }
                            changes.add(Change(javaFile, line, "Convert BlockRenderLayerMap.INSTANCE.putBlock to deferred FMLClientSetupEvent ItemBlockRenderTypes.setRenderLayer", "BlockRenderLayerMap.INSTANCE.putBlock(...)", "f2nRegisterBlockRenderLayer(...)", Confidence.HIGH, "f2n.1211.api.block-render-layer-map"))
                            exec.match("f2n.1211.api.block-render-layer-map", javaFile, line).accept()
                            modified = true
                        }
                    }
                }
            }

            // 9d2. BlockEntityRenderers.register(beType, provider) -> deferred EntityRenderersEvent.RegisterRenderers
            if (clientTargetOwner != null && cu.imports.any { it.nameAsString == "net.minecraft.client.renderer.blockentity.BlockEntityRenderers" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "register" && call.arguments.size == 2 &&
                        call.scope.map { it.toString() == "BlockEntityRenderers" }.orElse(false)
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.replace(parseExpr("$clientTargetOwner.f2nRegisterBlockEntityRenderer(() -> ${call.arguments[0]}, ${call.arguments[1]})"))
                        needsClientBlockEntityRendererQueue = true
                        changes.add(Change(javaFile, line, "Defer BlockEntityRenderers.register to EntityRenderersEvent.RegisterRenderers", "BlockEntityRenderers.register(...)", "f2nRegisterBlockEntityRenderer(...)", Confidence.HIGH, "f2n.1211.api.block-entity-renderer-registry"))
                        exec.match("f2n.1211.api.block-entity-renderer-registry", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 9e. EntityRendererRegistry.register(type, provider) -> deferred EntityRenderersEvent.RegisterRenderers (lazy Supplier for EntityType)
            if (clientTargetOwner != null && cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "register" && call.arguments.size == 2 &&
                        call.scope.map { it.toString() == "EntityRendererRegistry" }.orElse(false)
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.replace(parseExpr("$clientTargetOwner.f2nRegisterEntityRenderer(() -> ${call.arguments[0]}, ${call.arguments[1]})"))
                        needsClientEntityRendererQueue = true
                        changes.add(Change(javaFile, line, "Convert EntityRendererRegistry.register to deferred EntityRenderersEvent.RegisterRenderers", "EntityRendererRegistry.register(...)", "EntityRenderersEvent.RegisterRenderers", Confidence.HIGH, "f2n.1211.api.entity-renderer-registry"))
                        exec.match("f2n.1211.api.entity-renderer-registry", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 9e2. EntityModelLayerRegistry.registerModelLayer(location, supplier) -> EntityRenderersEvent.RegisterLayerDefinitions
            if (clientTargetOwner != null && cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.rendering.v1.EntityModelLayerRegistry" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "registerModelLayer" && call.arguments.size == 2 &&
                        call.scope.map { it.toString() == "EntityModelLayerRegistry" }.orElse(false)
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.replace(parseExpr("$clientTargetOwner.f2nRegisterModelLayer(${call.arguments[0]}, ${call.arguments[1]})"))
                        needsClientModelLayerQueue = true
                        changes.add(Change(javaFile, line, "Convert EntityModelLayerRegistry.registerModelLayer to EntityRenderersEvent.RegisterLayerDefinitions", "EntityModelLayerRegistry.registerModelLayer(...)", "EntityRenderersEvent.RegisterLayerDefinitions", Confidence.HIGH, "f2n.1211.api.entity-model-layer-registry"))
                        exec.match("f2n.1211.api.entity-model-layer-registry", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 9e2b. MenuScreens.register(menuType, screenConstructor) (direct, FQN, wildcard, static import) -> RegisterMenuScreensEvent (fail-closed if no owner!)
            run {
                val hasMenuScreensImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.minecraft.client.gui.screens.MenuScreens") ||
                            (imp.isAsterisk && imp.nameAsString == "net.minecraft.client.gui.screens")
                        )
                }
                val hasStaticMenuScreensRegister = cu.imports.any { imp ->
                    imp.isStatic && (
                        imp.nameAsString == "net.minecraft.client.gui.screens.MenuScreens.register" ||
                            (imp.isAsterisk && imp.nameAsString == "net.minecraft.client.gui.screens.MenuScreens")
                        )
                }
                var rewroteStaticRegister = false
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 2) continue
                    val sc = call.scope.map { it.toString() }.orElse("")
                    val isFqn = sc == "net.minecraft.client.gui.screens.MenuScreens"
                    val isImported = hasMenuScreensImport && sc == "MenuScreens"
                    val isStatic = hasStaticMenuScreensRegister && call.scope.isEmpty
                    if (!isFqn && !isImported && !isStatic) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (clientTargetOwner != null) {
                        call.replace(parseExpr("$clientTargetOwner.f2nRegisterMenuScreen(() -> ${call.arguments[0]}, ${call.arguments[1]})"))
                        needsClientMenuScreenQueue = true
                        if (isStatic) rewroteStaticRegister = true
                        changes.add(Change(javaFile, line, "Convert MenuScreens.register to NeoForge RegisterMenuScreensEvent", "MenuScreens.register(...)", "f2nRegisterMenuScreen(...)", Confidence.HIGH, "f2n.1211.api.menu-screens-register"))
                        exec.match("f2n.1211.api.menu-screens-register", javaFile, line).accept()
                        modified = true
                    } else {
                        exec.match("f2n.1211.api.refusal-menu-screens-no-owner", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: MenuScreens.register(...) cannot execute directly on NeoForge 1.21.1 and no @Mod entrypoint owner exists to host RegisterMenuScreensEvent.")
                    }
                }
                if (rewroteStaticRegister && cu.findAll(MethodCallExpr::class.java).none { it.scope.isEmpty && it.nameAsString == "register" }) {
                    cu.imports.removeIf { it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.client.gui.screens.MenuScreens.register" }
                }
            }

            // 9e3. ColorProviderRegistry.ITEM / BLOCK -> RegisterColorHandlersEvent.Item / Block
            if (clientTargetOwner != null && cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size < 2) continue
                    val sc = call.scope.map { it.toString() }.orElse("")
                    val line = call.begin.map { it.line }.orElse(1)
                    val providerExpr = call.arguments[0].toString()
                    val targetsStr = call.arguments.drop(1).joinToString(", ") { it.toString() }
                    when (sc) {
                        "ColorProviderRegistry.ITEM" -> {
                            call.replace(parseExpr("$clientTargetOwner.f2nRegisterItemColor($providerExpr, () -> new net.minecraft.world.level.ItemLike[]{ $targetsStr })"))
                            needsClientItemColorQueue = true
                            changes.add(Change(javaFile, line, "Convert ColorProviderRegistry.ITEM.register to RegisterColorHandlersEvent.Item", "ColorProviderRegistry.ITEM.register(...)", "f2nRegisterItemColor(...)", Confidence.HIGH, "f2n.1211.api.color-provider-registry"))
                            exec.match("f2n.1211.api.color-provider-registry", javaFile, line).accept()
                            modified = true
                        }
                        "ColorProviderRegistry.BLOCK" -> {
                            call.replace(parseExpr("$clientTargetOwner.f2nRegisterBlockColor($providerExpr, () -> new net.minecraft.world.level.block.Block[]{ $targetsStr })"))
                            needsClientBlockColorQueue = true
                            changes.add(Change(javaFile, line, "Convert ColorProviderRegistry.BLOCK.register to RegisterColorHandlersEvent.Block", "ColorProviderRegistry.BLOCK.register(...)", "f2nRegisterBlockColor(...)", Confidence.HIGH, "f2n.1211.api.color-provider-registry"))
                            exec.match("f2n.1211.api.color-provider-registry", javaFile, line).accept()
                            modified = true
                        }
                    }
                }
            }

            // 9e3b. FabricParticleTypes.simple([alwaysShow]) -> new SimpleParticleType(false/alwaysShow)
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.particle.v1.FabricParticleTypes" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.scope.map { it.toString() != "FabricParticleTypes" }.orElse(true)) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (call.nameAsString == "simple" && call.arguments.size in 0..1) {
                        val alwaysShow = call.arguments.firstOrNull()?.toString() ?: "false"
                        call.replace(parseExpr("new SimpleParticleType($alwaysShow)"))
                        cu.addImport("net.minecraft.core.particles.SimpleParticleType")
                        changes.add(Change(javaFile, line, "Convert FabricParticleTypes.simple to NeoForge public SimpleParticleType constructor", "FabricParticleTypes.simple(...)", "new SimpleParticleType($alwaysShow)", Confidence.HIGH, "f2n.1211.api.fabric-particle-types"))
                        exec.match("f2n.1211.api.fabric-particle-types", javaFile, line).accept()
                        modified = true
                    } else {
                        exec.match("f2n.1211.api.refusal-particle-registry", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: FabricParticleTypes.${call.nameAsString}(...) has no automated lossless NeoForge particle type rule.")
                    }
                }
            }

            // 9e3c. ParticleFactoryRegistry.getInstance().register(type, factory) -> RegisterParticleProvidersEvent (Dist.CLIENT entrypoint required for Dedicated Server side isolation!)
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.particle.v1.ParticleFactoryRegistry" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (inner.nameAsString != "getInstance" || inner.arguments.isNotEmpty()) continue
                    if (inner.scope.map { it.toString() != "ParticleFactoryRegistry" }.orElse(true)) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (call.nameAsString == "register" && call.arguments.size == 2) {
                        if (primaryClientFqn != null) {
                            call.replace(parseExpr("$primaryClientFqn.f2nRegisterParticleProvider(() -> ${call.arguments[0]}, ${call.arguments[1]})"))
                            needsClientParticleProviderQueue = true
                            changes.add(Change(javaFile, line, "Convert ParticleFactoryRegistry.getInstance().register to RegisterParticleProvidersEvent", "ParticleFactoryRegistry.getInstance().register(...)", "f2nRegisterParticleProvider(...)", Confidence.HIGH, "f2n.1211.api.particle-factory-registry"))
                            exec.match("f2n.1211.api.particle-factory-registry", javaFile, line).accept()
                            modified = true
                        } else {
                            exec.match("f2n.1211.api.refusal-particle-registry", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: ParticleFactoryRegistry.getInstance().register(...) requires a dedicated client entrypoint (Dist.CLIENT @Mod) to isolate RegisterParticleProvidersEvent from Dedicated Server classloading.")
                        }
                    } else {
                        exec.match("f2n.1211.api.refusal-particle-registry", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: ParticleFactoryRegistry.getInstance().${call.nameAsString}(...) has no automated lossless NeoForge RegisterParticleProvidersEvent equivalent.")
                    }
                }
            }

            // 9e4. LootTableEvents.MODIFY.register((key, tableBuilder, source, registries) -> ...) -> LootTableLoadEvent
            val hasLootTableEvents = cu.imports.any {
                it.nameAsString == "net.fabricmc.fabric.api.loot.v3.LootTableEvents" ||
                    it.nameAsString == "net.fabricmc.fabric.api.loot.v2.LootTableEvents"
            }
            if (hasLootTableEvents) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "register" || call.arguments.size != 1) continue
                    val scope = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (scope.scope.toString() != "LootTableEvents") continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (scope.nameAsString != "MODIFY") {
                        exec.match("f2n.1211.api.refusal-loot-table-events", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: LootTableEvents.${scope.nameAsString} has no automated lossless NeoForge LootTableLoadEvent mapping.")
                        continue
                    }
                    val lam = call.arguments[0] as? LambdaExpr
                    if (lam == null || lam.parameters.size !in 3..4) {
                        exec.match("f2n.1211.api.refusal-loot-table-events", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: Non-inline LootTableEvents.MODIFY handler has no automated lossless NeoForge LootTableLoadEvent mapping.")
                        continue
                    }
                    val keyP = lam.parameters[0].nameAsString
                    val tbP = lam.parameters[1].nameAsString
                    val srcP = lam.parameters[2].nameAsString
                    val regP = lam.parameters.getOrNull(3)?.nameAsString

                    val clonedLam = lam.clone()
                    val tbUses = clonedLam.body.findAll(NameExpr::class.java).filter { it.nameAsString == tbP }
                    val tbAllPoolCalls = tbUses.all { ne ->
                        val p = ne.parentNode.orElse(null) as? MethodCallExpr
                        p != null && p.scope.orElse(null) === ne &&
                            (p.nameAsString == "withPool" || p.nameAsString == "pool") &&
                            p.arguments.size == 1
                    }
                    val srcUses = clonedLam.body.findAll(NameExpr::class.java).filter { it.nameAsString == srcP }
                    val srcAllIsBuiltin = srcUses.all { ne ->
                        val p = ne.parentNode.orElse(null) as? MethodCallExpr
                        p != null && p.scope.orElse(null) === ne &&
                            p.nameAsString == "isBuiltin" &&
                            p.arguments.isEmpty()
                    }
                    if (!tbAllPoolCalls || !srcAllIsBuiltin) {
                        exec.match("f2n.1211.api.refusal-loot-table-events", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: LootTableEvents.MODIFY uses tableBuilder/source operations beyond addPool/isBuiltin that have no lossless NeoForge LootTableLoadEvent mapping.")
                        continue
                    }
                    for (ne in tbUses.toList()) {
                        val mc = ne.parentNode.orElse(null) as MethodCallExpr
                        val poolArg = mc.arguments[0].toString()
                        mc.replace(parseExpr("_f2nEv.getTable().addPool(($poolArg).build())"))
                    }
                    for (ne in srcUses.toList()) {
                        val mc = ne.parentNode.orElse(null) as MethodCallExpr
                        mc.replace(parseExpr("true"))
                    }
                    val regDecl = if (regP != null && clonedLam.body.findAll(NameExpr::class.java).any { it.nameAsString == regP }) {
                        "var $regP = _f2nEv.getRegistries(); "
                    } else ""
                    val keyDecl = if (clonedLam.body.findAll(NameExpr::class.java).any { it.nameAsString == keyP }) {
                        "var $keyP = _f2nEv.getKey(); "
                    } else ""
                    call.replace(
                        parseExpr("NeoForge.EVENT_BUS.addListener((LootTableLoadEvent _f2nEv) -> { $keyDecl$regDecl${wrapLambdaBodyAsBlock(clonedLam)} })")
                    )
                    cu.addImport("net.neoforged.neoforge.common.NeoForge")
                    cu.addImport("net.neoforged.neoforge.event.LootTableLoadEvent")
                    changes.add(Change(javaFile, line, "Convert LootTableEvents.MODIFY to NeoForge LootTableLoadEvent", "LootTableEvents.MODIFY.register(...)", "LootTableLoadEvent", Confidence.HIGH, "f2n.1211.api.loot-table-events"))
                    exec.match("f2n.1211.api.loot-table-events", javaFile, line).accept()
                    modified = true
                }
            }

            // 9e5. Strip empty Fabric template DataGeneratorEntrypoint no-op stubs (fail-closed: non-empty datagen, custom config, generated resources, or any consumer stays refused!)
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint" }) {
                val hasGeneratedFiles = listOf("src/main/generated", "src/generated/resources").any { rel ->
                    val genDir = root.resolve(rel)
                    genDir.isDirectory() && Files.walk(genDir).use { s -> s.anyMatch { Files.isRegularFile(it) } }
                }
                val hasCustomDatagenConfig = hasCustomConfigureDataGeneration(info.buildGradleText)
                val dgPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val isDataGen = cls.implementedTypes.any { it.nameAsString == "DataGeneratorEntrypoint" }
                    if (!isDataGen) continue
                    val initMethod = cls.methods.singleOrNull { it.nameAsString == "onInitializeDataGenerator" && it.parameters.size == 1 }
                    val isEmptyBody = initMethod?.body?.map { it.statements.isEmpty() }?.orElse(false) == true
                    val hasOnlyEmptyInit = cls.members.size == 1 && cls.extendedTypes.isEmpty() && cls.implementedTypes.size == 1 && isEmptyBody
                    val clsSimple = cls.nameAsString
                    val clsFqn = if (dgPkg.isEmpty()) clsSimple else "$dgPkg.$clsSimple"
                    val referencedInOtherFiles = parsedFiles.any { (otherPath, otherCu) ->
                        otherPath != javaFile && (
                            otherCu.imports.any { it.nameAsString == clsFqn } ||
                                isIdentifierReferencedInTypes(otherCu, clsSimple)
                            )
                    }
                    val referencedInSameFile = cu.types.any { td ->
                        td !== cls && (
                            td.findAll(NameExpr::class.java).any { it.nameAsString == clsSimple } ||
                                td.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == clsSimple }
                            )
                    }
                    val otherNonStubDatagen = info.metadata?.otherEntrypoints?.get("fabric-datagen").orEmpty()
                        .any { ep -> ep != clsFqn }
                    if (hasOnlyEmptyInit && !hasGeneratedFiles && !hasCustomDatagenConfig && !referencedInOtherFiles && !referencedInSameFile && !otherNonStubDatagen) {
                        val line = cls.begin.map { it.line }.orElse(1)
                        cls.implementedTypes.removeIf { it.nameAsString == "DataGeneratorEntrypoint" }
                        cls.members.remove(initMethod)
                        cu.imports.removeIf { imp ->
                            imp.nameAsString.startsWith("net.fabricmc.fabric.api.datagen.v1.") &&
                                !imp.isAsterisk &&
                                !isIdentifierReferencedInTypes(cu, imp.nameAsString.substringAfterLast('.'))
                        }
                        strippedEmptyDatagenFqns.add(clsFqn)
                        changes.add(Change(javaFile, line, "Strip empty Fabric template DataGeneratorEntrypoint no-op stub", "implements DataGeneratorEntrypoint (empty)", "empty class", Confidence.HIGH, "f2n.1211.api.empty-datagen-stub-strip"))
                        exec.match("f2n.1211.api.empty-datagen-stub-strip", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 9e6. FuelRegistry.INSTANCE.add(itemOrTag, burnTime) -> NeoForge FurnaceFuelBurnTimeEvent
            // Evaluates arguments once left-to-right at registration time, refuses negative burn time, and resolves ItemLike#asItem() inside the listener.
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.registry.FuelRegistry" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.map { it.toString() }.orElse("")
                    if (sc != "FuelRegistry.INSTANCE" && sc != "FuelRegistry") continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (sc == "FuelRegistry.INSTANCE" && call.nameAsString == "add" && call.arguments.size == 2) {
                        val itemArg = call.arguments[0]
                        val timeArg = call.arguments[1]
                        val constTime = evalConstantIntOrNull(timeArg)
                        if (constTime != null && constTime < 0) {
                            exec.match("f2n.1211.api.refusal-fuel-registry", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: FuelRegistry.INSTANCE.add burn time ($timeArg) is negative and invalid on NeoForge FurnaceFuelBurnTimeEvent.")
                            continue
                        }
                        val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                        if (stmt == null) {
                            exec.match("f2n.1211.api.refusal-fuel-registry", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: FuelRegistry.INSTANCE.add(...) outside an expression statement cannot be safely rewritten.")
                            continue
                        }
                        val itemExpr = itemArg.toString()
                        val timeExpr = timeArg.toString()
                        val isDeferredStaticField = isStaticFieldReference(itemArg)
                        val blockCode = if (isDeferredStaticField) {
                            """
                            {
                                final Object _f2nFuelInit = $itemExpr;
                                final int _f2nBurnTime = $timeExpr;
                                if (_f2nBurnTime < 0) throw new IllegalArgumentException("Fuel burn time must be non-negative: " + _f2nBurnTime);
                                NeoForge.EVENT_BUS.addListener((FurnaceFuelBurnTimeEvent _f2nEv) -> {
                                    Object _f2nFuel = _f2nFuelInit != null ? _f2nFuelInit : $itemExpr;
                                    if (_f2nFuel instanceof net.minecraft.world.level.ItemLike _f2nIl) {
                                        if (_f2nEv.getItemStack().is(_f2nIl.asItem())) _f2nEv.setBurnTime(_f2nBurnTime);
                                    } else if (_f2nFuel instanceof net.minecraft.tags.TagKey<?> _f2nTk) {
                                        @SuppressWarnings("unchecked") var _f2nIt = (net.minecraft.tags.TagKey<net.minecraft.world.item.Item>) _f2nTk;
                                        if (_f2nEv.getItemStack().is(_f2nIt)) _f2nEv.setBurnTime(_f2nBurnTime);
                                    }
                                });
                            }
                            """.trimIndent()
                        } else {
                            """
                            {
                                final Object _f2nFuel = $itemExpr;
                                final int _f2nBurnTime = $timeExpr;
                                if (_f2nBurnTime < 0) throw new IllegalArgumentException("Fuel burn time must be non-negative: " + _f2nBurnTime);
                                NeoForge.EVENT_BUS.addListener((FurnaceFuelBurnTimeEvent _f2nEv) -> {
                                    if (_f2nFuel instanceof net.minecraft.world.level.ItemLike _f2nIl) {
                                        if (_f2nEv.getItemStack().is(_f2nIl.asItem())) _f2nEv.setBurnTime(_f2nBurnTime);
                                    } else if (_f2nFuel instanceof net.minecraft.tags.TagKey<?> _f2nTk) {
                                        @SuppressWarnings("unchecked") var _f2nIt = (net.minecraft.tags.TagKey<net.minecraft.world.item.Item>) _f2nTk;
                                        if (_f2nEv.getItemStack().is(_f2nIt)) _f2nEv.setBurnTime(_f2nBurnTime);
                                    }
                                });
                            }
                            """.trimIndent()
                        }
                        stmt.replace(parseBlk(blockCode))
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.furnace.FurnaceFuelBurnTimeEvent")
                        changes.add(Change(javaFile, line, "Convert FuelRegistry.INSTANCE.add to NeoForge FurnaceFuelBurnTimeEvent", "FuelRegistry.INSTANCE.add(...)", "FurnaceFuelBurnTimeEvent", Confidence.HIGH, "f2n.1211.api.fuel-registry"))
                        exec.match("f2n.1211.api.fuel-registry", javaFile, line).accept()
                        modified = true
                    } else {
                        exec.match("f2n.1211.api.refusal-fuel-registry", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: FuelRegistry.${call.nameAsString}(...) has no automated lossless NeoForge FurnaceFuelBurnTimeEvent equivalent.")
                    }
                }
            }

            // 9e6. TradeOfferHelper.registerVillagerOffers / registerWanderingTraderOffers -> VillagerTradesEvent / WandererTradesEvent
            run {
                val hasTohImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.object.builder.v1.trade.TradeOfferHelper") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.object.builder.v1.trade")
                        )
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.map { it.toString() }.orElse("")
                    val isToh = sc == "net.fabricmc.fabric.api.object.builder.v1.trade.TradeOfferHelper" ||
                        (hasTohImport && sc == "TradeOfferHelper")
                    if (!isToh) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    when {
                        call.nameAsString == "registerVillagerOffers" && call.arguments.size == 3 && stmt != null -> {
                            val profExpr = call.arguments[0].toString()
                            val levelArg = call.arguments[1]
                            val factoryArg = unwrapEnclosed(call.arguments[2])
                            if (factoryArg is LambdaExpr && factoryArg.parameters.size != 1) {
                                exec.match("f2n.1211.api.refusal-trade-offer-helper", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: 2-arg TradeOfferHelper.VillagerOffersAdder (rebalanced flag) has no automated lossless NeoForge VillagerTradesEvent equivalent.")
                                continue
                            }
                            val literalLevel = when (levelArg) {
                                is com.github.javaparser.ast.expr.IntegerLiteralExpr -> levelArg.asNumber().toInt()
                                is com.github.javaparser.ast.expr.UnaryExpr -> if (levelArg.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.MINUS) -1 else null
                                else -> null
                            }
                            if (literalLevel != null && literalLevel !in 1..5) {
                                exec.match("f2n.1211.api.refusal-trade-offer-helper", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: TradeOfferHelper.registerVillagerOffers level '$literalLevel' is outside valid range 1..5.")
                                continue
                            }
                            val blockCode = """
                                {
                                    final net.minecraft.world.entity.npc.VillagerProfession _f2nProf = $profExpr;
                                    final int _f2nLevel = $levelArg;
                                    if (_f2nLevel < 1 || _f2nLevel > 5) throw new IllegalArgumentException("Villager trade level must be 1..5: " + _f2nLevel);
                                    final java.util.function.Consumer<java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing>> _f2nFactory = $factoryArg;
                                    NeoForge.EVENT_BUS.addListener((VillagerTradesEvent _f2nEv) -> {
                                        if (_f2nEv.getType() == _f2nProf) {
                                            var _f2nTrades = _f2nEv.getTrades().get(_f2nLevel);
                                            if (_f2nTrades != null) {
                                                _f2nFactory.accept(_f2nTrades);
                                            }
                                        }
                                    });
                                }
                            """.trimIndent()
                            stmt.replace(parseBlk(blockCode))
                            cu.addImport("net.neoforged.neoforge.common.NeoForge")
                            cu.addImport("net.neoforged.neoforge.event.village.VillagerTradesEvent")
                            changes.add(Change(javaFile, line, "Convert TradeOfferHelper.registerVillagerOffers to NeoForge VillagerTradesEvent", "TradeOfferHelper.registerVillagerOffers(...)", "VillagerTradesEvent", Confidence.HIGH, "f2n.1211.api.trade-offer-helper"))
                            exec.match("f2n.1211.api.trade-offer-helper", javaFile, line).accept()
                            modified = true
                        }
                        call.nameAsString == "registerWanderingTraderOffers" && call.arguments.size == 2 && stmt != null -> {
                            val poolArg = call.arguments[0]
                            val factoryArg = unwrapEnclosed(call.arguments[1])
                            if (factoryArg is LambdaExpr && factoryArg.parameters.size != 1) {
                                exec.match("f2n.1211.api.refusal-trade-offer-helper", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: TradeOfferHelper.registerWanderingTraderOffers requires a 1-arg Consumer<List<ItemListing>>.")
                                continue
                            }
                            val literalPool = when (poolArg) {
                                is com.github.javaparser.ast.expr.IntegerLiteralExpr -> poolArg.asNumber().toInt()
                                is com.github.javaparser.ast.expr.UnaryExpr -> if (poolArg.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.MINUS) -1 else null
                                else -> null
                            }
                            if (literalPool != null && literalPool !in 1..2) {
                                exec.match("f2n.1211.api.refusal-trade-offer-helper", javaFile, line)
                                    .refuse("NON_LOSSLESS_FEATURE: TradeOfferHelper.registerWanderingTraderOffers pool '$literalPool' must be 1 (generic) or 2 (rare).")
                                continue
                            }
                            val blockCode = """
                                {
                                    final int _f2nPool = $poolArg;
                                    if (_f2nPool != 1 && _f2nPool != 2) throw new IllegalArgumentException("Wandering trader pool must be 1 or 2: " + _f2nPool);
                                    final java.util.function.Consumer<java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing>> _f2nFactory = $factoryArg;
                                    NeoForge.EVENT_BUS.addListener((WandererTradesEvent _f2nEv) -> {
                                        _f2nFactory.accept(_f2nPool == 1 ? _f2nEv.getGenericTrades() : _f2nEv.getRareTrades());
                                    });
                                }
                            """.trimIndent()
                            stmt.replace(parseBlk(blockCode))
                            cu.addImport("net.neoforged.neoforge.common.NeoForge")
                            cu.addImport("net.neoforged.neoforge.event.village.WandererTradesEvent")
                            changes.add(Change(javaFile, line, "Convert TradeOfferHelper.registerWanderingTraderOffers to NeoForge WandererTradesEvent", "TradeOfferHelper.registerWanderingTraderOffers(...)", "WandererTradesEvent", Confidence.HIGH, "f2n.1211.api.trade-offer-helper"))
                            exec.match("f2n.1211.api.trade-offer-helper", javaFile, line).accept()
                            modified = true
                        }
                        else -> {
                            exec.match("f2n.1211.api.refusal-trade-offer-helper", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: TradeOfferHelper.${call.nameAsString}(...) has no automated lossless NeoForge VillagerTradesEvent/WandererTradesEvent equivalent.")
                        }
                    }
                }
            }

            // 9e7. ResourceManagerHelper.registerBuiltinResourcePack(...) -> NeoForge AddPackFindersEvent
            run {
                val hasRmhImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.resource.ResourceManagerHelper") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.resource")
                        )
                }
                val hasRpatImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.resource.ResourcePackActivationType") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.resource")
                        )
                }
                val hasStaticRpat = cu.imports.any { imp ->
                    imp.isStatic && imp.nameAsString.startsWith("net.fabricmc.fabric.api.resource.ResourcePackActivationType")
                }
                fun resolveActivationMode(expr: Expression): Int? {
                    val s = expr.toString().trim()
                    return when {
                        s == "net.fabricmc.fabric.api.resource.ResourcePackActivationType.NORMAL" || (hasRpatImport && s == "ResourcePackActivationType.NORMAL") || (hasStaticRpat && s == "NORMAL") -> 0
                        s == "net.fabricmc.fabric.api.resource.ResourcePackActivationType.DEFAULT_ENABLED" || (hasRpatImport && s == "ResourcePackActivationType.DEFAULT_ENABLED") || (hasStaticRpat && s == "DEFAULT_ENABLED") -> 1
                        s == "net.fabricmc.fabric.api.resource.ResourcePackActivationType.ALWAYS_ENABLED" || (hasRpatImport && s == "ResourcePackActivationType.ALWAYS_ENABLED") || (hasStaticRpat && s == "ALWAYS_ENABLED") -> 2
                        else -> null
                    }
                }
                val resourcepacksDir = root.resolve("src/main/resources/resourcepacks")
                fun defaultEnabledHasClientAssets(packIdExpr: Expression): Boolean {
                    if (!Files.isDirectory(resourcepacksDir)) return true
                    val literalPath = (packIdExpr as? MethodCallExpr)
                        ?.arguments
                        ?.lastOrNull()
                        ?.let { it as? com.github.javaparser.ast.expr.StringLiteralExpr }
                        ?.asString()
                    if (!literalPath.isNullOrBlank()) {
                        val specificDir = resourcepacksDir.resolve(literalPath).normalize()
                        if (specificDir.startsWith(resourcepacksDir.normalize()) && Files.isDirectory(specificDir)) {
                            return Files.isDirectory(specificDir.resolve("assets"))
                        }
                    }
                    return Files.list(resourcepacksDir).use { stream ->
                        stream.anyMatch { Files.isDirectory(it.resolve("assets")) }
                    }
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.map { it.toString() }.orElse("")
                    val isRmh = sc == "net.fabricmc.fabric.api.resource.ResourceManagerHelper" ||
                        (hasRmhImport && sc == "ResourceManagerHelper")
                    if (!isRmh) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (call.nameAsString == "registerBuiltinResourcePack" && call.arguments.size in 3..4) {
                        val activationMode = resolveActivationMode(call.arguments.last())
                        if (activationMode == null) {
                            exec.match("f2n.1211.api.refusal-resource-manager-helper", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: ResourceManagerHelper.registerBuiltinResourcePack requires a static ResourcePackActivationType constant (NORMAL, DEFAULT_ENABLED, or ALWAYS_ENABLED).")
                            continue
                        }
                        if (primaryMainFqn == null) {
                            exec.match("f2n.1211.api.refusal-resource-manager-helper", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: ResourceManagerHelper.registerBuiltinResourcePack requires a primary @Mod entrypoint to host NeoForge AddPackFindersEvent.")
                            continue
                        }
                        if (activationMode == 1 && defaultEnabledHasClientAssets(call.arguments[0])) {
                            exec.match("f2n.1211.api.refusal-resource-manager-helper", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: ResourcePackActivationType.DEFAULT_ENABLED cannot be losslessly preserved for client assets/ resource packs (or missing src/main/resources/resourcepacks/) on NeoForge 1.21.1 AddPackFindersEvent.")
                            continue
                        }
                        val replacementCode = if (call.arguments.size == 3) {
                            "$primaryMainFqn.f2nRegisterBuiltinResourcePack(${call.arguments[0]}, ${call.arguments[1]}, $activationMode)"
                        } else {
                            "$primaryMainFqn.f2nRegisterBuiltinResourcePack(${call.arguments[0]}, ${call.arguments[1]}, ${call.arguments[2]}, $activationMode)"
                        }
                        call.replace(parseExpr(replacementCode))
                        needsModBusBuiltinPackQueue = true
                        changes.add(Change(javaFile, line, "Convert ResourceManagerHelper.registerBuiltinResourcePack to NeoForge AddPackFindersEvent", "ResourceManagerHelper.registerBuiltinResourcePack(...)", "f2nRegisterBuiltinResourcePack(...)", Confidence.HIGH, "f2n.1211.api.builtin-resource-pack"))
                        exec.match("f2n.1211.api.builtin-resource-pack", javaFile, line).accept()
                        modified = true
                    } else {
                        exec.match("f2n.1211.api.refusal-resource-manager-helper", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: ResourceManagerHelper.${call.nameAsString}(...) has no automated lossless NeoForge equivalent.")
                    }
                }
            }

            // 9e8. StrippableBlockRegistry.register(input, stripped) -> NeoForge BlockEvent.BlockToolModificationEvent (ItemAbilities.AXE_STRIP)
            run {
                val hasSbrImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.registry.StrippableBlockRegistry") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.registry")
                        )
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.map { it.toString() }.orElse("")
                    val isSbr = sc == "net.fabricmc.fabric.api.registry.StrippableBlockRegistry" ||
                        (hasSbrImport && sc == "StrippableBlockRegistry")
                    if (!isSbr) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (call.nameAsString == "register" && call.arguments.size == 2) {
                        val stmt = call.parentNode.orElse(null) as? ExpressionStmt
                        if (stmt == null) {
                            exec.match("f2n.1211.api.refusal-strippable-block-registry", javaFile, line)
                                .refuse("EVALUATION_ORDER_UNSAFE: StrippableBlockRegistry.register requires a standalone registration.")
                            continue
                        }
                        val input = freshLocal(cu, "_f2nIn")
                        val output = freshLocal(cu, "_f2nOut")
                        val event = freshLocal(cu, "_f2nEv")
                        val result = freshLocal(cu, "_f2nRes")
                        stmt.replace(parseBlk("""
                            {
                                final net.minecraft.world.level.block.Block $input = ${call.arguments[0]};
                                final net.minecraft.world.level.block.Block $output = ${call.arguments[1]};
                                NeoForge.EVENT_BUS.addListener((BlockEvent.BlockToolModificationEvent $event) -> {
                                    if ($event.getItemAbility() == net.neoforged.neoforge.common.ItemAbilities.AXE_STRIP && $event.getState().is($input)) {
                                        net.minecraft.world.level.block.state.BlockState $result = $output.defaultBlockState();
                                        if ($event.getState().hasProperty(net.minecraft.world.level.block.RotatedPillarBlock.AXIS) && $result.hasProperty(net.minecraft.world.level.block.RotatedPillarBlock.AXIS)) {
                                            $result = $result.setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS, $event.getState().getValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS));
                                        }
                                        $event.setFinalState($result);
                                    }
                                });
                            }
                        """.trimIndent()))
                        cu.addImport("net.neoforged.neoforge.common.NeoForge")
                        cu.addImport("net.neoforged.neoforge.event.level.BlockEvent")
                        changes.add(Change(javaFile, line, "Convert StrippableBlockRegistry.register to NeoForge BlockEvent.BlockToolModificationEvent (AXE_STRIP)", "StrippableBlockRegistry.register(...)", "BlockEvent.BlockToolModificationEvent", Confidence.HIGH, "f2n.1211.api.strippable-block-registry"))
                        exec.match("f2n.1211.api.strippable-block-registry", javaFile, line).accept()
                        modified = true
                    } else {
                        exec.match("f2n.1211.api.refusal-strippable-block-registry", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: StrippableBlockRegistry.${call.nameAsString}(...) has no automated lossless NeoForge BlockToolModificationEvent equivalent.")
                    }
                }
            }

            // 9e9. FlammableBlockRegistry.getDefaultInstance().add(block, burn, spread) -> FMLCommonSetupEvent + FireBlock.setFlammable(block, burn, spread)
            run {
                val hasFbrImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.registry.FlammableBlockRegistry") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.registry")
                        )
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    val innerOwner = inner.scope.map { it.toString() }.orElse("")
                    val isFbr = innerOwner == "net.fabricmc.fabric.api.registry.FlammableBlockRegistry" ||
                        (hasFbrImport && innerOwner == "FlammableBlockRegistry")
                    if (!isFbr) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (inner.nameAsString != "getDefaultInstance" || inner.arguments.isNotEmpty()) {
                        exec.match("f2n.1211.api.refusal-flammable-block-registry", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: FlammableBlockRegistry.${inner.nameAsString}(...) targeting custom FireBlock instances has no automated lossless NeoForge equivalent.")
                        continue
                    }
                    if (call.nameAsString == "add" && call.arguments.size == 3) {
                        val blkArg = call.arguments[0]
                        val blkStr = blkArg.toString()
                        val burnArg = call.arguments[1]
                        val spreadArg = call.arguments[2]
                        val negBurn = (burnArg as? com.github.javaparser.ast.expr.UnaryExpr)?.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.MINUS
                        val negSpread = (spreadArg as? com.github.javaparser.ast.expr.UnaryExpr)?.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.MINUS
                        if (negBurn || negSpread) {
                            exec.match("f2n.1211.api.refusal-flammable-block-registry", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: FlammableBlockRegistry.add(...) with negative burn/spread chance is invalid.")
                            continue
                        }
                        // Only the first formal distinguishes add(Block,int,int) from
                        // add(TagKey<Block>,int,int). Require positive assignability proof.
                        val blockOverload = runCatching {
                            val resolver = targetResolver ?: return@runCatching false
                            resolver.inject(cu)
                            val type = blkArg.calculateResolvedType()
                            type.isReferenceType && type.asReferenceType().let { ref ->
                                ref.qualifiedName == BLOCK || ref.getAllAncestors().any { it.qualifiedName == BLOCK }
                            }
                        }.getOrDefault(false)
                        if (!blockOverload) {
                            exec.match("f2n.1211.api.refusal-flammable-block-registry", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: Cannot prove FlammableBlockRegistry.add(Block, int, int). TagKey<Block> rules require dynamic reload support.")
                            continue
                        }
                        if (primaryMainFqn == null) {
                            exec.match("f2n.1211.api.refusal-flammable-block-registry", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: FlammableBlockRegistry.getDefaultInstance().add(...) requires a primary @Mod entrypoint to host FMLCommonSetupEvent.")
                            continue
                        }
                        call.replace(parseExpr("$primaryMainFqn.f2nRegisterFlammable($blkStr, $burnArg, $spreadArg)"))
                        needsModBusFlammableQueue = true
                        changes.add(Change(javaFile, line, "Convert FlammableBlockRegistry.getDefaultInstance().add to FMLCommonSetupEvent FireBlock.setFlammable", "FlammableBlockRegistry.getDefaultInstance().add(...)", "f2nRegisterFlammable(...)", Confidence.HIGH, "f2n.1211.api.flammable-block-registry"))
                        exec.match("f2n.1211.api.flammable-block-registry", javaFile, line).accept()
                        modified = true
                    } else {
                        exec.match("f2n.1211.api.refusal-flammable-block-registry", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: FlammableBlockRegistry.getDefaultInstance().${call.nameAsString}(...) has no automated lossless NeoForge FireBlock.setFlammable equivalent.")
                    }
                }
            }

            // 9e10. CompostingChanceRegistry & direct ComposterBlock.COMPOSTABLES mutations -> EXPLICIT FAIL-CLOSED REFUSAL (NeoForge 1.21.1 ComposterBlock.getValue exclusively reads NeoForgeDataMaps.COMPOSTABLES JSON data maps!)
            run {
                val hasCcrImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.registry.CompostingChanceRegistry") ||
                            (imp.isAsterisk && imp.nameAsString == "net.fabricmc.fabric.api.registry")
                        )
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    val sc = fa.scope.toString()
                    if (sc == "net.fabricmc.fabric.api.registry.CompostingChanceRegistry" || (hasCcrImport && sc == "CompostingChanceRegistry")) {
                        val line = fa.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.api.refusal-composting-chance-registry", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: CompostingChanceRegistry has no imperative runtime API on NeoForge 1.21.1 (ComposterBlock.getValue exclusively queries NeoForgeDataMaps.COMPOSTABLES at data/neoforge/data_maps/item/compostables.json).")
                    }
                }
                val hasComposterImport = cu.imports.any { imp ->
                    !imp.isStatic && (
                        (!imp.isAsterisk && imp.nameAsString == "net.minecraft.world.level.block.ComposterBlock") ||
                            (imp.isAsterisk && imp.nameAsString == "net.minecraft.world.level.block")
                        )
                }
                val composterMutators = setOf("put", "putAll", "remove", "removeFloat", "clear", "compute", "computeIfAbsent", "computeIfPresent", "merge")
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString !in composterMutators) continue
                    val sc = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                    if (sc.nameAsString != "COMPOSTABLES") continue
                    val ownerStr = sc.scope.toString()
                    val isComposter = ownerStr == "net.minecraft.world.level.block.ComposterBlock" ||
                        (hasComposterImport && ownerStr == "ComposterBlock")
                    if (isComposter) {
                        val line = call.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.api.refusal-composting-chance-registry", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: Direct mutation ComposterBlock.COMPOSTABLES.${call.nameAsString}(...) is ignored on NeoForge 1.21.1 (ComposterBlock.getValue exclusively queries NeoForgeDataMaps.COMPOSTABLES at data/neoforge/data_maps/item/compostables.json).")
                    }
                }
            }

            // 9f. GameRuleRegistry.register + GameRuleFactory.createBooleanRule/createIntRule -> GameRules.register / BooleanValue.create / IntegerValue.create
            if (cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry" || it.nameAsString == "net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.map { it.toString() }.orElse("")
                    val line = call.begin.map { it.line }.orElse(1)
                    if (sc == "GameRuleRegistry" && call.nameAsString == "register" && call.arguments.size == 3) {
                        call.setScope(NameExpr("GameRules"))
                        cu.addImport("net.minecraft.world.level.GameRules")
                        changes.add(Change(javaFile, line, "Convert GameRuleRegistry.register to GameRules.register", "GameRuleRegistry.register(...)", "GameRules.register(...)", Confidence.HIGH, "f2n.1211.api.gamerule-registry"))
                        exec.match("f2n.1211.api.gamerule-registry", javaFile, line).accept()
                        modified = true
                    } else if (sc == "GameRuleFactory" && call.nameAsString == "createBooleanRule" && call.arguments.size in 1..2) {
                        call.replace(parseExpr("GameRules.BooleanValue.create(${call.arguments.joinToString(", ")})"))
                        cu.addImport("net.minecraft.world.level.GameRules")
                        changes.add(Change(javaFile, line, "Convert GameRuleFactory.createBooleanRule to GameRules.BooleanValue.create", "GameRuleFactory.createBooleanRule(...)", "GameRules.BooleanValue.create(...)", Confidence.HIGH, "f2n.1211.api.gamerule-registry"))
                        exec.match("f2n.1211.api.gamerule-registry", javaFile, line).accept()
                        modified = true
                    } else if (sc == "GameRuleFactory" && call.nameAsString == "createIntRule" && call.arguments.size in 1..2) {
                        call.replace(parseExpr("GameRules.IntegerValue.create(${call.arguments.joinToString(", ")})"))
                        cu.addImport("net.minecraft.world.level.GameRules")
                        changes.add(Change(javaFile, line, "Convert GameRuleFactory.createIntRule to GameRules.IntegerValue.create", "GameRuleFactory.createIntRule(...)", "GameRules.IntegerValue.create(...)", Confidence.HIGH, "f2n.1211.api.gamerule-registry"))
                        exec.match("f2n.1211.api.gamerule-registry", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 10. KeyBindingHelper.registerKeyBinding(key)
            if (clientTargetOwner != null && cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "registerKeyBinding" || call.arguments.size != 1) continue
                    if (call.scope.map { it.toString() }.orElse("") != "KeyBindingHelper") continue
                    val line = call.begin.map { it.line }.orElse(1)
                    call.replace(parseExpr("$clientTargetOwner.f2nRegisterKeyMapping(${call.arguments[0]})"))
                    needsClientKeyMappingQueue = true
                    changes.add(Change(javaFile, line, "Convert KeyBindingHelper.registerKeyBinding to RegisterKeyMappingsEvent", "KeyBindingHelper.registerKeyBinding(...)", "RegisterKeyMappingsEvent", Confidence.HIGH, "f2n.1211.api.keybinding-helper"))
                    exec.match("f2n.1211.api.keybinding-helper", javaFile, line).accept()
                    modified = true
                }
            }

            // 11. Networking: PayloadTypeRegistry + ServerPlayNetworking / ClientPlayNetworking -> RegisterPayloadHandlersEvent + IPayloadContext + PacketDistributor
            val hasPayloadReg = cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry" }
            val hasServerNet = cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" }
            val hasClientNet = cu.imports.any { it.nameAsString == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" }
            val payloadTargetOwner = primaryMainFqn ?: primaryClientFqn
            fun rewritePayloadContextCalls(scopeNode: Node, ctxName: String, isClient: Boolean, anchorLine: Int): Boolean {
                var ok = true
                val generatedCtxNodes = java.util.IdentityHashMap<NameExpr, Boolean>()
                // Process innermost calls first so nested calls on ctxName are rewritten before enclosing calls
                val callsBottomUp = scopeNode.findAll(MethodCallExpr::class.java)
                    .sortedByDescending { nodeDepth(it, scopeNode) }
                for (mc in callsBottomUp) {
                    val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                    if (sc.nameAsString != ctxName || isIdentifierShadowedInScope(sc, scopeNode, ctxName)) continue
                    if (mc.arguments.isEmpty()) {
                        when (mc.nameAsString) {
                            "client" -> mc.replace(parseExpr("net.minecraft.client.Minecraft.getInstance()"))
                            "server" -> {
                                val repl = parseExpr("$ctxName.player().getServer()")
                                repl.findAll(NameExpr::class.java).filter { it.nameAsString == ctxName }.forEach { generatedCtxNodes[it] = true }
                                mc.replace(repl)
                            }
                            "player" -> {
                                val repl = parseExpr(
                                    if (isClient) "((net.minecraft.client.player.LocalPlayer) $ctxName.player())"
                                    else "((net.minecraft.server.level.ServerPlayer) $ctxName.player())"
                                )
                                repl.findAll(NameExpr::class.java).filter { it.nameAsString == ctxName }.forEach { generatedCtxNodes[it] = true }
                                mc.replace(repl)
                            }
                        }
                    }
                }
                // Refuse any MethodReferenceExpr on ctxName (e.g., ctx::responseSender, ctx::player)
                for (mref in scopeNode.findAll(MethodReferenceExpr::class.java)) {
                    if (mref.scope.toString() == ctxName && !isIdentifierShadowedInScope(mref, scopeNode, ctxName)) {
                        exec.match("f2n.1211.api.refusal-payload-networking", javaFile, mref.begin.map { it.line }.orElse(anchorLine))
                            .refuse("UNSUPPORTED_LOADER_API: Fabric networking context method reference '$mref' has no automated lossless NeoForge IPayloadContext rule.")
                        ok = false
                    }
                }
                // Refuse any remaining unshadowed NameExpr(ctxName) not produced by our 0-arg client()/server()/player() rewrites
                for (ne in scopeNode.findAll(NameExpr::class.java)) {
                    if (ne.nameAsString != ctxName) continue
                    if (generatedCtxNodes.containsKey(ne)) continue
                    if (isIdentifierShadowedInScope(ne, scopeNode, ctxName)) continue
                    val useDesc = ne.parentNode.map { it.toString() }.orElse(ctxName)
                    exec.match("f2n.1211.api.refusal-payload-networking", javaFile, ne.begin.map { it.line }.orElse(anchorLine))
                        .refuse("UNSUPPORTED_LOADER_API: Fabric networking context '$ctxName' escapes or invokes unsupported member '$useDesc' with no lossless NeoForge IPayloadContext rule.")
                    ok = false
                }
                return ok
            }
            if (hasClientNet || hasServerNet) {
                // Rewrite handler method parameters typed ClientPlayNetworking.Context / ServerPlayNetworking.Context -> IPayloadContext
                for (md in cu.findAll(MethodDeclaration::class.java)) {
                    for (p in md.parameters) {
                        val tStr = p.typeAsString
                        val isClientCtx = hasClientNet && (tStr == "ClientPlayNetworking.Context" || tStr == "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context")
                        val isServerCtx = hasServerNet && (tStr == "ServerPlayNetworking.Context" || tStr == "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.Context")
                        if (isClientCtx || isServerCtx) {
                            val line = p.begin.map { it.line }.orElse(1)
                            val ok = md.body.map { blk -> rewritePayloadContextCalls(blk, p.nameAsString, isClientCtx, line) }.orElse(true)
                            if (ok) {
                                p.setType(parseTyp("IPayloadContext"))
                                cu.addImport("net.neoforged.neoforge.network.handling.IPayloadContext")
                                changes.add(Change(javaFile, line, "Convert $tStr parameter to NeoForge IPayloadContext", tStr, "IPayloadContext", Confidence.HIGH, "f2n.1211.api.payload-networking"))
                                exec.match("f2n.1211.api.payload-networking", javaFile, line).accept()
                                modified = true
                            }
                        }
                    }
                }
            }
            if (hasPayloadReg) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (inner.scope.map { it.toString() != "PayloadTypeRegistry" }.orElse(true)) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (payloadTargetOwner == null) {
                        exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                            .refuse("NON_LOSSLESS_FEATURE: PayloadTypeRegistry.${inner.nameAsString}().${call.nameAsString}(...) requires a primary @Mod entrypoint to host RegisterPayloadHandlersEvent.")
                        continue
                    }
                    if (call.nameAsString == "register" && call.arguments.size == 2 && inner.arguments.isEmpty()) {
                        when (inner.nameAsString) {
                            "playC2S" -> {
                                call.replace(parseExpr("$payloadTargetOwner.f2nRegisterPayloadC2S(${call.arguments[0]}, ${call.arguments[1]})"))
                                needsModBusPayloadHelper = true
                                changes.add(Change(javaFile, line, "Convert PayloadTypeRegistry.playC2S().register to NeoForge RegisterPayloadHandlersEvent", "PayloadTypeRegistry.playC2S().register(...)", "f2nRegisterPayloadC2S(...)", Confidence.HIGH, "f2n.1211.api.payload-networking"))
                                exec.match("f2n.1211.api.payload-networking", javaFile, line).accept()
                                modified = true
                            }
                            "playS2C" -> {
                                call.replace(parseExpr("$payloadTargetOwner.f2nRegisterPayloadS2C(${call.arguments[0]}, ${call.arguments[1]})"))
                                needsModBusPayloadHelper = true
                                changes.add(Change(javaFile, line, "Convert PayloadTypeRegistry.playS2C().register to NeoForge RegisterPayloadHandlersEvent", "PayloadTypeRegistry.playS2C().register(...)", "f2nRegisterPayloadS2C(...)", Confidence.HIGH, "f2n.1211.api.payload-networking"))
                                exec.match("f2n.1211.api.payload-networking", javaFile, line).accept()
                                modified = true
                            }
                            else -> {
                                exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                                    .refuse("UNSUPPORTED_LOADER_API: PayloadTypeRegistry.${inner.nameAsString}() has no automated lossless NeoForge rule.")
                            }
                        }
                    } else {
                        exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: PayloadTypeRegistry.${inner.nameAsString}().${call.nameAsString}(...) has no automated lossless NeoForge rule.")
                    }
                }
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.scope.map { it.toString() == "PayloadTypeRegistry" }.orElse(false) &&
                        call.parentNode.orElse(null) !is MethodCallExpr
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: Standalone PayloadTypeRegistry.${call.nameAsString}(...) has no automated lossless NeoForge rule.")
                    }
                }
            }
            if (hasServerNet || hasClientNet) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = call.scope.map { it.toString() }.orElse("")
                    val isServerCall = hasServerNet && sc == "ServerPlayNetworking"
                    val isClientCall = hasClientNet && sc == "ClientPlayNetworking"
                    if (!isServerCall && !isClientCall) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    if (isServerCall && call.nameAsString == "send" && call.arguments.size == 2) {
                        call.replace(parseExpr("PacketDistributor.sendToPlayer(${call.arguments[0]}, ${call.arguments[1]})"))
                        cu.addImport("net.neoforged.neoforge.network.PacketDistributor")
                        changes.add(Change(javaFile, line, "Convert ServerPlayNetworking.send to PacketDistributor.sendToPlayer", "ServerPlayNetworking.send(...)", "PacketDistributor.sendToPlayer(...)", Confidence.HIGH, "f2n.1211.api.networking-send"))
                        exec.match("f2n.1211.api.networking-send", javaFile, line).accept()
                        modified = true
                    } else if (isClientCall && call.nameAsString == "send" && call.arguments.size == 1) {
                        call.replace(parseExpr("PacketDistributor.sendToServer(${call.arguments[0]})"))
                        cu.addImport("net.neoforged.neoforge.network.PacketDistributor")
                        changes.add(Change(javaFile, line, "Convert ClientPlayNetworking.send to PacketDistributor.sendToServer", "ClientPlayNetworking.send(...)", "PacketDistributor.sendToServer(...)", Confidence.HIGH, "f2n.1211.api.networking-send"))
                        exec.match("f2n.1211.api.networking-send", javaFile, line).accept()
                        modified = true
                    } else if (isServerCall && call.nameAsString == "registerGlobalReceiver" && call.arguments.size == 2) {
                        if (payloadTargetOwner == null) {
                            exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: ServerPlayNetworking.registerGlobalReceiver requires a primary @Mod entrypoint to host RegisterPayloadHandlersEvent.")
                            continue
                        }
                        val idArg = call.arguments[0]
                        val handlerArg = unwrapEnclosed(call.arguments[1])
                        if (handlerArg is LambdaExpr && handlerArg.parameters.size == 2) {
                            val ctxName = handlerArg.parameters[1].nameAsString
                            if (rewritePayloadContextCalls(handlerArg.body, ctxName, isClient = false, anchorLine = line)) {
                                call.replace(parseExpr("$payloadTargetOwner.f2nRegisterServerPayloadHandler($idArg, $handlerArg)"))
                                needsModBusPayloadHelper = true
                                changes.add(Change(javaFile, line, "Convert ServerPlayNetworking.registerGlobalReceiver to NeoForge RegisterPayloadHandlersEvent", "ServerPlayNetworking.registerGlobalReceiver(...)", "f2nRegisterServerPayloadHandler(...)", Confidence.HIGH, "f2n.1211.api.payload-networking"))
                                exec.match("f2n.1211.api.payload-networking", javaFile, line).accept()
                                modified = true
                            }
                        } else if (handlerArg is MethodReferenceExpr) {
                            call.replace(parseExpr("$payloadTargetOwner.f2nRegisterServerPayloadHandler($idArg, $handlerArg)"))
                            needsModBusPayloadHelper = true
                            changes.add(Change(javaFile, line, "Convert ServerPlayNetworking.registerGlobalReceiver method reference to NeoForge RegisterPayloadHandlersEvent", "ServerPlayNetworking.registerGlobalReceiver(...)", "f2nRegisterServerPayloadHandler(...)", Confidence.HIGH, "f2n.1211.api.payload-networking"))
                            exec.match("f2n.1211.api.payload-networking", javaFile, line).accept()
                            modified = true
                        } else {
                            exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: Non-inline ServerPlayNetworking.registerGlobalReceiver handler has no automated lossless NeoForge rule.")
                        }
                    } else if (isClientCall && call.nameAsString == "registerGlobalReceiver" && call.arguments.size == 2) {
                        if (payloadTargetOwner == null) {
                            exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: ClientPlayNetworking.registerGlobalReceiver requires a primary @Mod entrypoint to host RegisterPayloadHandlersEvent.")
                            continue
                        }
                        val idArg = call.arguments[0]
                        val handlerArg = unwrapEnclosed(call.arguments[1])
                        if (handlerArg is LambdaExpr && handlerArg.parameters.size == 2) {
                            val ctxName = handlerArg.parameters[1].nameAsString
                            if (rewritePayloadContextCalls(handlerArg.body, ctxName, isClient = true, anchorLine = line)) {
                                call.replace(parseExpr("$payloadTargetOwner.f2nRegisterClientPayloadHandler($idArg, $handlerArg)"))
                                needsModBusPayloadHelper = true
                                changes.add(Change(javaFile, line, "Convert ClientPlayNetworking.registerGlobalReceiver to NeoForge RegisterPayloadHandlersEvent", "ClientPlayNetworking.registerGlobalReceiver(...)", "f2nRegisterClientPayloadHandler(...)", Confidence.HIGH, "f2n.1211.api.payload-networking"))
                                exec.match("f2n.1211.api.payload-networking", javaFile, line).accept()
                                modified = true
                            }
                        } else if (handlerArg is MethodReferenceExpr) {
                            call.replace(parseExpr("$payloadTargetOwner.f2nRegisterClientPayloadHandler($idArg, $handlerArg)"))
                            needsModBusPayloadHelper = true
                            changes.add(Change(javaFile, line, "Convert ClientPlayNetworking.registerGlobalReceiver method reference to NeoForge RegisterPayloadHandlersEvent", "ClientPlayNetworking.registerGlobalReceiver(...)", "f2nRegisterClientPayloadHandler(...)", Confidence.HIGH, "f2n.1211.api.payload-networking"))
                            exec.match("f2n.1211.api.payload-networking", javaFile, line).accept()
                            modified = true
                        } else {
                            exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                                .refuse("UNSUPPORTED_LOADER_API: Non-inline ClientPlayNetworking.registerGlobalReceiver handler has no automated lossless NeoForge rule.")
                        }
                    } else {
                        exec.match("f2n.1211.api.refusal-payload-networking", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: $sc.${call.nameAsString}(...) has no automated lossless NeoForge networking equivalent.")
                    }
                }
            }

            // 11a2. EntityType.Builder.build() (0-arg Fabric patch) -> build("") (handles Official Mojang-mapped Fabric mods too!)
            if (cu.imports.any { it.nameAsString == "net.minecraft.world.entity.EntityType" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString != "build" || call.arguments.isNotEmpty()) continue
                    var curExpr: Expression? = call.scope.orElse(null)
                    var isEntityBuilderChain = false
                    while (curExpr is MethodCallExpr) {
                        val scStr = curExpr.scope.map { it.toString() }.orElse("")
                        if (scStr == "EntityType.Builder" || scStr == "net.minecraft.world.entity.EntityType.Builder") {
                            isEntityBuilderChain = true
                            break
                        }
                        curExpr = curExpr.scope.orElse(null)
                    }
                    if (isEntityBuilderChain) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.addArgument(StringLiteralExpr(""))
                        changes.add(Change(javaFile, line, "Add empty DataFixer id to EntityType.Builder.build(\"\")", "EntityType.Builder.build()", "EntityType.Builder.build(\"\")", Confidence.HIGH, "f2n.1211.api.entity-builder-build-null"))
                        exec.match("f2n.1211.api.entity-builder-build-null", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 11b. EntityDataSerializers.registerSerializer(handler) -> NeoForge RegisterEvent(NeoForgeRegistries.Keys.ENTITY_DATA_SERIALIZERS)
            if (primaryMainFqn != null && cu.imports.any { it.nameAsString == "net.minecraft.network.syncher.EntityDataSerializers" }) {
                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "registerSerializer" && call.arguments.size == 1 &&
                        call.scope.map { it.toString() == "EntityDataSerializers" }.orElse(false)
                    ) {
                        val line = call.begin.map { it.line }.orElse(1)
                        call.replace(parseExpr("$primaryMainFqn.f2nRegisterEntityDataSerializer(() -> ${call.arguments[0]})"))
                        needsEntityDataSerializerQueue = true
                        changes.add(Change(javaFile, line, "Defer EntityDataSerializers.registerSerializer to NeoForge RegisterEvent(ENTITY_DATA_SERIALIZERS)", "EntityDataSerializers.registerSerializer(...)", "f2nRegisterEntityDataSerializer(...)", Confidence.HIGH, "f2n.1211.api.entity-data-serializer"))
                        exec.match("f2n.1211.api.entity-data-serializer", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 12. Registry.register(BuiltInRegistries.*, id, value) -> LAZY deferred RegisterEvent queue
            // NeoForge 1.21.1 freezes BuiltInRegistries BEFORE mod construction; constructing Block/Item/EntityType/Fluid
            // eagerly during <clinit> or @Mod ctor throws IllegalStateException: Registry is already frozen!
            if (primaryMainFqn != null && cu.imports.any { it.nameAsString == "net.minecraft.core.Registry" }) {
                val intrusiveRegistries = setOf("BLOCK", "ITEM", "ENTITY_TYPE", "FLUID", "GAME_EVENT")
                val deferredStaticDeclsByClass = linkedMapOf<ClassOrInterfaceDeclaration, MutableList<Pair<String, String>>>()
                val consumedRegistryCalls = mutableSetOf<MethodCallExpr>()

                for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call in consumedRegistryCalls) continue
                    if ((call.nameAsString != "register" && call.nameAsString != "registerForHolder") || call.arguments.size != 3) continue
                    if (call.scope.map { it.toString() }.orElse("") != "Registry") continue
                    val regArg = call.arguments[0].toString()
                    if (!regArg.startsWith("BuiltInRegistries.") && !regArg.startsWith("net.minecraft.core.registries.BuiltInRegistries.")) continue
                    val regShortName = regArg.substringAfterLast('.')
                    val idArg = call.arguments[1].toString()
                    val valArg = call.arguments[2].toString()
                    val line = call.begin.map { it.line }.orElse(1)

                    // Case 0: Registry.registerForHolder(BuiltInRegistries.*, idOrKey, value) -> DeferredHolder<R, T>
                    if (call.nameAsString == "registerForHolder") {
                        val parentNode = call.parentNode.orElse(null)
                        val expectsHolderRef = when (parentNode) {
                            is VariableDeclarator -> parentNode.typeAsString.contains("Reference")
                            is com.github.javaparser.ast.stmt.ReturnStmt -> {
                                val md = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                                md != null && md.typeAsString.contains("Reference")
                            }
                            is com.github.javaparser.ast.expr.CastExpr -> parentNode.typeAsString.contains("Reference")
                            else -> false
                        }
                        if (expectsHolderRef) {
                            exec.match("f2n.1211.api.refusal-eager-registry-use", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: Registry.registerForHolder($regArg, ...) typed as Holder.Reference<T> cannot be mapped to NeoForge DeferredHolder<T> (implements Holder<T>, not Holder.Reference<T>).")
                            continue
                        }
                        if (regShortName in intrusiveRegistries) {
                            if (call.arguments[2] is com.github.javaparser.ast.expr.ObjectCreationExpr) {
                                call.replace(parseExpr("$primaryMainFqn.f2nRegisterDeferredHolderLazy($regArg, $idArg, () -> $valArg)"))
                                needsModBusRegistrationHelper = true
                                changes.add(Change(javaFile, line, "Defer intrusive Registry.registerForHolder($regArg, ...) to lazy NeoForge DeferredHolder", "Registry.registerForHolder(...)", "f2nRegisterDeferredHolderLazy(...)", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                                exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                                modified = true
                            } else {
                                exec.match("f2n.1211.api.refusal-eager-registry-use", javaFile, line)
                                    .refuse("EVALUATION_ORDER_UNSAFE: Eager intrusive value passed to Registry.registerForHolder($regArg, ...) cannot construct intrusive holders before NeoForge RegisterEvent.")
                            }
                            continue
                        }
                        call.replace(parseExpr("$primaryMainFqn.f2nRegisterDeferredHolder($regArg, $idArg, $valArg)"))
                        needsModBusRegistrationHelper = true
                        changes.add(Change(javaFile, line, "Defer Registry.registerForHolder($regArg, ...) to NeoForge DeferredHolder + RegisterEvent", "Registry.registerForHolder(...)", "f2nRegisterDeferredHolder(...)", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                        exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                        modified = true
                        continue
                    }

                    val parent = call.parentNode.orElse(null)
                    // Case A: Static field initializer: `public static final T FIELD = Registry.register(...);`
                    if (parent is VariableDeclarator) {
                        val fd = parent.parentNode.orElse(null) as? FieldDeclaration
                        val ownerCls = fd?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
                        if (fd != null && fd.isStatic && fd.variables.size == 1 && ownerCls != null) {
                            val fieldName = parent.nameAsString
                            fd.removeModifier(Modifier.Keyword.FINAL)
                            parent.removeInitializer()
                            val stmtCode = "$primaryMainFqn.f2nRegisterDeferredLazy($regArg, () -> $idArg, () -> { var _f2nVal = $valArg; ${ownerCls.nameAsString}.$fieldName = _f2nVal; return _f2nVal; });"
                            deferredStaticDeclsByClass.getOrPut(ownerCls) { mutableListOf() }.add(fieldName to stmtCode)
                            needsModBusRegistrationHelper = true
                            changes.add(Change(javaFile, line, "Defer static field '$fieldName' construction & registration on $regArg to NeoForge RegisterEvent", "static final $fieldName = Registry.register(...)", "deferred RegisterEvent registration for $fieldName", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                            exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                            modified = true
                            continue
                        }

                        // Case E2: Paired Block + BlockItem static helper called exclusively by static field initializers in the same class:
                        // `Block reg = Registry.register(BuiltInRegistries.BLOCK, id, blockParam); registerItemHelper(..., reg); return reg;`
                        val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val encOwnerCls = encMethod?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                        val valNameExprE2 = call.arguments[2] as? NameExpr
                        if (encMethod != null && encMethod.isStatic && encOwnerCls != null && valNameExprE2 != null && regShortName == "BLOCK") {
                            val helperBody = encMethod.body.orElse(null)
                            val stmts = helperBody?.statements.orEmpty()
                            val localVarName = parent.nameAsString
                            val pName = valNameExprE2.nameAsString
                            val valParamIdx = encMethod.parameters.indexOfFirst { it.nameAsString == pName }
                            if (stmts.size == 3 &&
                                valParamIdx >= 0 &&
                                encMethod.findAll(NameExpr::class.java).count { it.nameAsString == pName } == 1 &&
                                stmts[2] is ReturnStmt &&
                                (stmts[2] as ReturnStmt).expression.map { it is NameExpr && it.nameAsString == localVarName }.orElse(false)
                            ) {
                                val midCall = (stmts[1] as? ExpressionStmt)?.expression as? MethodCallExpr
                                val itemHelperMd = if (midCall != null && midCall.scope.isEmpty) {
                                    encOwnerCls.methods.firstOrNull { m ->
                                        m.isStatic && m.type.isVoidType && m.nameAsString == midCall.nameAsString && m.parameters.size == midCall.arguments.size
                                    }
                                } else null
                                val localArgIdx = midCall?.arguments?.indexOfFirst { it is NameExpr && it.nameAsString == localVarName } ?: -1
                                val itemHelperStmts = itemHelperMd?.body?.map { it.statements }?.orElse(null)
                                val lastItemRegCall = (itemHelperStmts?.lastOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr
                                val isValidItemHelper = itemHelperMd != null && localArgIdx >= 0 &&
                                    itemHelperStmts != null && itemHelperStmts.isNotEmpty() &&
                                    lastItemRegCall != null &&
                                    lastItemRegCall.scope.map { it.toString() == "Registry" }.orElse(false) &&
                                    lastItemRegCall.nameAsString == "register" &&
                                    lastItemRegCall.arguments.size == 3 &&
                                    lastItemRegCall.arguments[0].toString().endsWith(".ITEM") &&
                                    !lastItemRegCall.arguments[1].findAll(NameExpr::class.java).any { it.nameAsString == itemHelperMd.parameters[localArgIdx].nameAsString }
                                if (isValidItemHelper && itemHelperMd != null && midCall != null && lastItemRegCall != null) {
                                    val helperName = encMethod.nameAsString
                                    val helperArity = encMethod.parameters.size
                                    val allProjectCalls = parsedFiles.values.flatMap { otherCu ->
                                        otherCu.findAll(MethodCallExpr::class.java).filter { mc ->
                                            mc.nameAsString == helperName && mc.arguments.size == helperArity && (
                                                (otherCu === cu && mc.scope.isEmpty) ||
                                                    mc.scope.map { it.toString() == encOwnerCls.nameAsString }.orElse(false)
                                                )
                                        }
                                    }
                                    val allAreSameClassStaticFields = allProjectCalls.isNotEmpty() && allProjectCalls.all { mc ->
                                        val vd = mc.parentNode.orElse(null) as? VariableDeclarator
                                        val fd2 = vd?.parentNode?.orElse(null) as? FieldDeclaration
                                        fd2 != null && fd2.isStatic && fd2.variables.size == 1 && fd2.parentNode.orElse(null) === encOwnerCls
                                    }
                                    val itemHelperAllCallsInsideHelper = parsedFiles.values.flatMap { otherCu ->
                                        otherCu.findAll(MethodCallExpr::class.java).filter { mc ->
                                            mc.nameAsString == itemHelperMd.nameAsString && mc.arguments.size == itemHelperMd.parameters.size
                                        }
                                    }.all { it === midCall }
                                    if (allAreSameClassStaticFields && itemHelperAllCallsInsideHelper) {
                                        val origParamType = encMethod.parameters[valParamIdx].typeAsString
                                        encMethod.parameters[valParamIdx].setType(parseTyp("java.util.function.Supplier<$origParamType>"))
                                        encMethod.parameters[valParamIdx].setName("_f2nValSup")
                                        encMethod.addParameter(parseTyp("java.util.function.Consumer<$origParamType>"), "_f2nSetter")
                                        encMethod.setType(parseTyp("void"))

                                        // Adapt paired item helper to take Supplier<Block> and defer ITEM registration lazily
                                        val itemBlockParam = itemHelperMd.parameters[localArgIdx]
                                        val itemBlockParamName = itemBlockParam.nameAsString
                                        val itemBlockParamType = itemBlockParam.typeAsString
                                        val itemRegArg = lastItemRegCall.arguments[0].toString()
                                        val itemIdArg = lastItemRegCall.arguments[1].toString()
                                        val itemValArg = lastItemRegCall.arguments[2].toString()
                                        val precedingItemStmts = itemHelperStmts.dropLast(1).joinToString(" ") { it.toString() }
                                        itemBlockParam.setType(parseTyp("java.util.function.Supplier<$itemBlockParamType>"))
                                        itemBlockParam.setName("_f2nBlkSup")
                                        itemHelperMd.setBody(
                                            parseBlk(
                                                "{ $primaryMainFqn.f2nRegisterDeferredLazy($itemRegArg, () -> $itemIdArg, () -> { $itemBlockParamType $itemBlockParamName = _f2nBlkSup.get(); $precedingItemStmts return $itemValArg; }); }"
                                            )
                                        )
                                        consumedRegistryCalls.add(lastItemRegCall)

                                        val newMidArgs = midCall.arguments.mapIndexed { idx, a ->
                                            if (idx == localArgIdx) "_f2nRef::get" else a.toString()
                                        }.joinToString(", ")
                                        encMethod.setBody(
                                            parseBlk(
                                                "{ final java.util.concurrent.atomic.AtomicReference<$origParamType> _f2nRef = new java.util.concurrent.atomic.AtomicReference<>(); $primaryMainFqn.f2nRegisterDeferredLazy($regArg, () -> $idArg, () -> { var _f2nVal = _f2nValSup.get(); _f2nRef.set(_f2nVal); _f2nSetter.accept(_f2nVal); return _f2nVal; }); ${midCall.nameAsString}($newMidArgs); }"
                                            )
                                        )
                                        for (mc in allProjectCalls) {
                                            val vd = mc.parentNode.orElse(null) as VariableDeclarator
                                            val fd2 = vd.parentNode.orElse(null) as FieldDeclaration
                                            val fName = vd.nameAsString
                                            val fType = vd.typeAsString
                                            val callArgs = mc.arguments.mapIndexed { idx, a ->
                                                if (idx == valParamIdx) "() -> $a" else a.toString()
                                            }.toMutableList()
                                            val assignExpr = if (fType != origParamType) "($fType) _f2nV" else "_f2nV"
                                            callArgs.add("_f2nV -> ${encOwnerCls.nameAsString}.$fName = $assignExpr")
                                            fd2.removeModifier(Modifier.Keyword.FINAL)
                                            vd.removeInitializer()
                                            val stmtCode = "$helperName(${callArgs.joinToString(", ")});"
                                            deferredStaticDeclsByClass.getOrPut(encOwnerCls) { mutableListOf() }.add(fName to stmtCode)
                                        }
                                        needsModBusRegistrationHelper = true
                                        changes.add(Change(javaFile, line, "Defer paired Block+Item registration helper '$helperName' and its ${allProjectCalls.size} field(s) to NeoForge RegisterEvent", "Registry.register(BLOCK) + ${midCall.nameAsString}(...)", "deferred RegisterEvent Block+Item helper $helperName", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                                        exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                                        modified = true
                                        continue
                                    }
                                }
                            }
                        }

                        // Case B: Local variable initializer inside a method (`var tieItem = Registry.register(...);`)
                        if (encMethod != null) {
                            val varName = parent.nameAsString
                            val allUses = encMethod.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
                            val allDeferred = allUses.all { use ->
                                var curAnc = use.parentNode.orElse(null)
                                var insideLambda = false
                                while (curAnc != null && curAnc !== encMethod) {
                                    if (curAnc is LambdaExpr) {
                                        insideLambda = true
                                        break
                                    }
                                    curAnc = curAnc.parentNode.orElse(null)
                                }
                                insideLambda
                            }
                            if (allDeferred) {
                                parent.setType(VarType())
                                call.replace(
                                    parseExpr("$primaryMainFqn.f2nRegisterDeferredSupplier($regArg, () -> $idArg, () -> $valArg)")
                                )
                                for (use in allUses) {
                                    use.replace(parseExpr("$varName.get()"))
                                }
                                needsModBusRegistrationHelper = true
                                changes.add(Change(javaFile, line, "Defer local variable '$varName' registration on $regArg to lazy RegisterEvent Supplier", "Registry.register(...)", "f2nRegisterDeferredSupplier(...)", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                                exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                                modified = true
                                continue
                            } else if (regShortName in intrusiveRegistries) {
                                exec.match("f2n.1211.api.refusal-eager-registry-use", javaFile, line)
                                    .refuse("EVALUATION_ORDER_UNSAFE: Local variable '$varName' registered on intrusive registry '$regArg' is used eagerly before NeoForge RegisterEvent.")
                                continue
                            }
                        }
                    }

                    // Case C: Standalone statement (`Registry.register(BuiltInRegistries.*, id, val);`)
                    if (parent is ExpressionStmt) {
                        // Case C2: Eager static field in the SAME class registered inside a method
                        // e.g. `public static final MyBlock B = new MyBlock(...);` + `Registry.register(BuiltInRegistries.BLOCK, id, B);`
                        val valNameExpr = call.arguments[2] as? NameExpr
                        val ownerCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val matchingField = if (valNameExpr != null && ownerCls != null && regShortName in intrusiveRegistries) {
                            ownerCls.fields.firstOrNull { fd ->
                                fd.isStatic && fd.variables.size == 1 &&
                                    fd.variables[0].nameAsString == valNameExpr.nameAsString &&
                                    fd.variables[0].initializer.isPresent
                            }
                        } else null
                        if (matchingField != null && ownerCls != null) {
                            val vd = matchingField.variables[0]
                            val fName = vd.nameAsString
                            val origInit = vd.initializer.get().toString()
                            matchingField.removeModifier(Modifier.Keyword.FINAL)
                            vd.removeInitializer()
                            call.replace(
                                parseExpr("$primaryMainFqn.f2nRegisterDeferredLazy($regArg, () -> $idArg, () -> { var _f2nVal = $origInit; ${ownerCls.nameAsString}.$fName = _f2nVal; return _f2nVal; })")
                            )
                            needsModBusRegistrationHelper = true
                            changes.add(Change(javaFile, line, "Defer static field '$fName' construction & registration on $regArg to NeoForge RegisterEvent", "Registry.register($regArg, ..., $fName)", "f2nRegisterDeferredLazy(...)", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                            exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                            modified = true
                            continue
                        }

                        call.replace(
                            parseExpr("$primaryMainFqn.f2nRegisterDeferredLazy($regArg, () -> $idArg, () -> $valArg)")
                        )
                        needsModBusRegistrationHelper = true
                        changes.add(Change(javaFile, line, "Defer standalone Registry.register($regArg, ...) to lazy NeoForge RegisterEvent", "Registry.register(...)", "f2nRegisterDeferredLazy(...)", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                        exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                        modified = true
                        continue
                    }

                    // Case E: Static helper wrapper (`public static T register(T val, String id) { ... return Registry.register(BuiltInRegistries.*, id, val); }`)
                    // called exclusively by static field initializers inside the same class!
                    if (parent is ReturnStmt) {
                        val helperMd = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val ownerCls = helperMd?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                        val valNameExpr = call.arguments[2] as? NameExpr
                        if (helperMd != null && helperMd.isStatic && ownerCls != null && valNameExpr != null) {
                            val pName = valNameExpr.nameAsString
                            val valParamIdx = helperMd.parameters.indexOfFirst { it.nameAsString == pName }
                            val pUsesInHelper = helperMd.findAll(NameExpr::class.java).filter { it.nameAsString == pName }
                            if (valParamIdx >= 0 && pUsesInHelper.size == 1) {
                                val helperName = helperMd.nameAsString
                                val helperArity = helperMd.parameters.size
                                val allProjectCalls = parsedFiles.values.flatMap { otherCu ->
                                    otherCu.findAll(MethodCallExpr::class.java).filter { mc ->
                                        mc.nameAsString == helperName && mc.arguments.size == helperArity && (
                                            (otherCu === cu && mc.scope.isEmpty) ||
                                                mc.scope.map { it.toString() == ownerCls.nameAsString }.orElse(false)
                                            )
                                    }
                                }
                                val allAreSameClassStaticFields = allProjectCalls.isNotEmpty() && allProjectCalls.all { mc ->
                                    val vd = mc.parentNode.orElse(null) as? VariableDeclarator
                                    val fd = vd?.parentNode?.orElse(null) as? FieldDeclaration
                                    fd != null && fd.isStatic && fd.variables.size == 1 && fd.parentNode.orElse(null) === ownerCls
                                }
                                if (allAreSameClassStaticFields) {
                                    val origParamType = helperMd.parameters[valParamIdx].typeAsString
                                    helperMd.parameters[valParamIdx].setType(parseTyp("java.util.function.Supplier<$origParamType>"))
                                    helperMd.parameters[valParamIdx].setName("_f2nValSup")
                                    helperMd.addParameter(parseTyp("java.util.function.Consumer<$origParamType>"), "_f2nSetter")
                                    helperMd.setType(parseTyp("void"))
                                    parent.replace(
                                        parseStmt("$primaryMainFqn.f2nRegisterDeferredLazy($regArg, () -> $idArg, () -> { var _f2nVal = _f2nValSup.get(); _f2nSetter.accept(_f2nVal); return _f2nVal; });")
                                    )
                                    for (mc in allProjectCalls) {
                                        val vd = mc.parentNode.orElse(null) as VariableDeclarator
                                        val fd = vd.parentNode.orElse(null) as FieldDeclaration
                                        val fName = vd.nameAsString
                                        val fType = vd.typeAsString
                                        val callArgs = mc.arguments.mapIndexed { idx, a ->
                                            if (idx == valParamIdx) "() -> $a" else a.toString()
                                        }.toMutableList()
                                        val assignExpr = if (fType != origParamType) "($fType) _f2nV" else "_f2nV"
                                        callArgs.add("_f2nV -> ${ownerCls.nameAsString}.$fName = $assignExpr")
                                        fd.removeModifier(Modifier.Keyword.FINAL)
                                        vd.removeInitializer()
                                        val stmtCode = "$helperName(${callArgs.joinToString(", ")});"
                                        deferredStaticDeclsByClass.getOrPut(ownerCls) { mutableListOf() }.add(fName to stmtCode)
                                    }
                                    needsModBusRegistrationHelper = true
                                    changes.add(Change(javaFile, line, "Defer static registration helper '$helperName' and its ${allProjectCalls.size} field(s) on $regArg to NeoForge RegisterEvent", "return Registry.register(...)", "deferred Supplier/Consumer helper $helperName", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                                    exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                                    modified = true
                                    continue
                                }
                            }
                        }
                    }

                    // Case D: Non-intrusive expression return value (fallback to eager value + deferred registration)
                    if (regShortName in intrusiveRegistries) {
                        exec.match("f2n.1211.api.refusal-eager-registry-use", javaFile, line)
                            .refuse("EVALUATION_ORDER_UNSAFE: Eager expression use of Registry.register($regArg, ...) cannot construct intrusive holders before NeoForge RegisterEvent.")
                        continue
                    }
                    call.replace(parseExpr("$primaryMainFqn.f2nRegisterDeferred($regArg, $idArg, $valArg)"))
                    needsModBusRegistrationHelper = true
                    changes.add(Change(javaFile, line, "Defer vanilla Registry.register($regArg, ...) to NeoForge RegisterEvent", "Registry.register(...)", "f2nRegisterDeferred(...)", Confidence.HIGH, "f2n.1211.api.registry-register-deferred"))
                    exec.match("f2n.1211.api.registry-register-deferred", javaFile, line).accept()
                    modified = true
                }

                // Emit one static initializer block per class with deferred static fields + convert bound method refs on deferred fields to lazy lambdas
                for ((ownerCls, entries) in deferredStaticDeclsByClass) {
                    val deferredNames = entries.map { it.first }.toSet()
                    val staticBlk = ownerCls.addStaticInitializer()
                    for ((_, stmtCode) in entries) {
                        staticBlk.addStatement(parseStmt(stmtCode))
                    }
                    // Convert bound method references like `CHAIN_DRIVE_TRACK::getDefaultInstance` in static field initializers
                    // into lazy lambdas `() -> CHAIN_DRIVE_TRACK.getDefaultInstance()` so <clinit> does not capture null!
                    for (fd in ownerCls.fields) {
                        if (!fd.isStatic) continue
                        for (mr in fd.findAll(MethodReferenceExpr::class.java).toList()) {
                            val scopeStr = mr.scope.toString()
                            if (scopeStr in deferredNames) {
                                mr.replace(parseExpr("() -> $scopeStr.${mr.identifier}()"))
                                modified = true
                            }
                        }
                    }
                }
            }

            // Clean up Fabric imports that are no longer referenced anywhere in cu.types
            val removableFabricImports = listOf(
                "net.fabricmc.loader.api.FabricLoader" to "FabricLoader",
                "net.fabricmc.api.EnvType" to "EnvType",
                "net.fabricmc.api.Environment" to "Environment",
                "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback" to "CommandRegistrationCallback",
                "net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback" to "ClientCommandRegistrationCallback",
                "net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource" to "FabricClientCommandSource",
                "net.fabricmc.fabric.api.client.command.v2.ClientCommandManager" to "ClientCommandManager",
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents" to "ServerLifecycleEvents",
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents" to "ServerTickEvents",
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents" to "ServerEntityEvents",
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents" to "ServerChunkEvents",
                "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents" to "ServerWorldEvents",
                "net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents" to "ServerLivingEntityEvents",
                "net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents" to "ServerPlayerEvents",
                "net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents" to "ServerEntityWorldChangeEvents",
                "net.fabricmc.fabric.api.message.v1.ServerMessageEvents" to "ServerMessageEvents",
                "net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents" to "EntitySleepEvents",
                "net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents" to "ServerPlayConnectionEvents",
                "net.fabricmc.fabric.api.networking.v1.PacketSender" to "PacketSender",
                "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry" to "PayloadTypeRegistry",
                "net.fabricmc.fabric.api.registry.FuelRegistry" to "FuelRegistry",
                "net.fabricmc.fabric.api.registry.StrippableBlockRegistry" to "StrippableBlockRegistry",
                "net.fabricmc.fabric.api.registry.FlammableBlockRegistry" to "FlammableBlockRegistry",
                "net.fabricmc.fabric.api.object.builder.v1.trade.TradeOfferHelper" to "TradeOfferHelper",
                "net.fabricmc.fabric.api.resource.ResourceManagerHelper" to "ResourceManagerHelper",
                "net.fabricmc.fabric.api.resource.ResourcePackActivationType" to "ResourcePackActivationType",
                "net.fabricmc.fabric.api.event.player.AttackEntityCallback" to "AttackEntityCallback",
                "net.fabricmc.fabric.api.event.player.AttackBlockCallback" to "AttackBlockCallback",
                "net.fabricmc.fabric.api.event.player.UseBlockCallback" to "UseBlockCallback",
                "net.fabricmc.fabric.api.event.player.UseEntityCallback" to "UseEntityCallback",
                "net.fabricmc.fabric.api.event.player.UseItemCallback" to "UseItemCallback",
                "net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents" to "PlayerBlockBreakEvents",
                "net.fabricmc.fabric.api.particle.v1.FabricParticleTypes" to "FabricParticleTypes",
                "net.fabricmc.fabric.api.client.particle.v1.ParticleFactoryRegistry" to "ParticleFactoryRegistry",
                "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents" to "ClientTickEvents",
                "net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents" to "ClientPlayConnectionEvents",
                "net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback" to "HudRenderCallback",
                "net.fabricmc.fabric.api.client.screen.v1.ScreenEvents" to "ScreenEvents",
                "net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback" to "ItemTooltipCallback",
                "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents" to "ItemGroupEvents",
                "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries" to "FabricItemGroupEntries",
                "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup" to "FabricItemGroup",
                "net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder" to "FabricBlockEntityTypeBuilder",
                "net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry" to "FabricDefaultAttributeRegistry",
                "net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap" to "BlockRenderLayerMap",
                "net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry" to "EntityRendererRegistry",
                "net.fabricmc.fabric.api.client.rendering.v1.EntityModelLayerRegistry" to "EntityModelLayerRegistry",
                "net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry" to "ColorProviderRegistry",
                "net.fabricmc.fabric.api.loot.v3.LootTableEvents" to "LootTableEvents",
                "net.fabricmc.fabric.api.loot.v2.LootTableEvents" to "LootTableEvents",
                "net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry" to "GameRuleRegistry",
                "net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory" to "GameRuleFactory",
                "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper" to "KeyBindingHelper",
                "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking" to "ServerPlayNetworking",
                "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking" to "ClientPlayNetworking",
            )
            for ((fqn, simple) in removableFabricImports) {
                if (cu.imports.any { it.nameAsString == fqn } && !isIdentifierReferencedInTypes(cu, simple)) {
                    cu.imports.removeIf { it.nameAsString == fqn }
                    modified = true
                }
            }
            for (cbFqn in directCallbackIfaces) {
                val simple = cbFqn.substringAfterLast('.')
                if (cu.imports.any { it.nameAsString == cbFqn } && !isIdentifierReferencedInTypes(cu, simple)) {
                    cu.imports.removeIf { it.nameAsString == cbFqn }
                    modified = true
                }
            }

            // 13. Transform entrypoints -> @Mod
            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = if (pkgName.isEmpty()) cls.nameAsString else "$pkgName.${cls.nameAsString}"
                val implMain = cls.implementedTypes.any { it.nameAsString == "ModInitializer" } || fqn in mainEpSet
                val implClient = cls.implementedTypes.any { it.nameAsString == "ClientModInitializer" } || fqn in clientEpSet
                val implServer = cls.implementedTypes.any { it.nameAsString == "DedicatedServerModInitializer" } || fqn in serverEpSet

                if (cls.isAnnotationPresent("Mod")) {
                    sdk.markSynthesizedModAnnotation(root)
                }

                if ((implMain || implClient || implServer) && modId == null) {
                    val line = cls.begin.map { it.line }.orElse(1)
                    exec.match("f2n.1211.api.refusal-missing-mod-id", javaFile, line)
                        .refuse("NON_LOSSLESS_FEATURE: Missing required mod id in fabric.mod.json; cannot synthesize NeoForge @Mod entrypoint for '$fqn'.")
                    continue
                }

                if (implMain && modId != null) {
                    val line = cls.begin.map { it.line }.orElse(1)
                    cls.implementedTypes.removeIf { it.nameAsString == "ModInitializer" }
                    cu.imports.removeIf { it.nameAsString == "net.fabricmc.api.ModInitializer" }
                    val envDist = when (info.metadata.environment.lowercase()) {
                        "client" -> "Dist.CLIENT"
                        "server" -> "Dist.DEDICATED_SERVER"
                        else -> null
                    }
                    if (!cls.isAnnotationPresent("Mod")) {
                        if (envDist != null) {
                            cls.addAnnotation(
                                NormalAnnotationExpr().apply {
                                    setName("Mod")
                                    addPair("value", StringLiteralExpr(modId))
                                    addPair("dist", NameExpr(envDist))
                                }
                            )
                            cu.addImport("net.neoforged.api.distmarker.Dist")
                        } else {
                            cls.addAnnotation(SingleMemberAnnotationExpr(Name("Mod"), StringLiteralExpr(modId)))
                        }
                        cu.addImport("net.neoforged.fml.common.Mod")
                    }
                    sdk.markSynthesizedModAnnotation(root)
                    val onInit = cls.getMethodsByName("onInitialize").firstOrNull { it.parameters.isEmpty() }
                    if (onInit != null) {
                        onInit.annotations.removeIf { it.nameAsString == "Override" }
                        if (!wireEntrypointCallInConstructor(cls, "onInitialize")) {
                            exec.match("f2n.1211.api.refusal-entrypoint-constructor", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: Entrypoint class '$fqn' declares explicit non-zero-arg or non-public constructor(s) and cannot be automatically wired to invoke onInitialize().")
                        }
                    }
                    val annLabel = if (envDist != null) "@Mod(value = \"$modId\", dist = $envDist)" else "@Mod(\"$modId\")"
                    changes.add(Change(javaFile, line, "Convert Fabric ModInitializer '$fqn' to NeoForge $annLabel", "implements ModInitializer", annLabel, Confidence.HIGH, "f2n.1211.api.entrypoint-main"))
                    exec.match("f2n.1211.api.entrypoint-main", javaFile, line).accept()
                    modified = true
                }

                if (implClient && modId != null) {
                    val line = cls.begin.map { it.line }.orElse(1)
                    cls.implementedTypes.removeIf { it.nameAsString == "ClientModInitializer" }
                    cu.imports.removeIf { it.nameAsString == "net.fabricmc.api.ClientModInitializer" }
                    if (!cls.isAnnotationPresent("Mod")) {
                        cls.addAnnotation(
                            NormalAnnotationExpr().apply {
                                setName("Mod")
                                addPair("value", StringLiteralExpr(modId))
                                addPair("dist", NameExpr("Dist.CLIENT"))
                            }
                        )
                        cu.addImport("net.neoforged.fml.common.Mod")
                        cu.addImport("net.neoforged.api.distmarker.Dist")
                    }
                    sdk.markSynthesizedModAnnotation(root)
                    val onClient = cls.getMethodsByName("onInitializeClient").firstOrNull { it.parameters.isEmpty() }
                    if (onClient != null) {
                        onClient.annotations.removeIf { it.nameAsString == "Override" }
                        if (!wireEntrypointCallInConstructor(cls, "onInitializeClient")) {
                            exec.match("f2n.1211.api.refusal-entrypoint-constructor", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: Client entrypoint class '$fqn' declares explicit non-zero-arg or non-public constructor(s) and cannot be automatically wired to invoke onInitializeClient().")
                        }
                    }
                    changes.add(Change(javaFile, line, "Convert Fabric ClientModInitializer '$fqn' to NeoForge @Mod(value = \"$modId\", dist = Dist.CLIENT)", "implements ClientModInitializer", "@Mod(value = \"$modId\", dist = Dist.CLIENT)", Confidence.HIGH, "f2n.1211.api.entrypoint-client"))
                    exec.match("f2n.1211.api.entrypoint-client", javaFile, line).accept()
                    modified = true
                }

                if (implServer && modId != null) {
                    val line = cls.begin.map { it.line }.orElse(1)
                    cls.implementedTypes.removeIf { it.nameAsString == "DedicatedServerModInitializer" }
                    cu.imports.removeIf { it.nameAsString == "net.fabricmc.api.DedicatedServerModInitializer" }
                    if (!cls.isAnnotationPresent("Mod")) {
                        cls.addAnnotation(
                            NormalAnnotationExpr().apply {
                                setName("Mod")
                                addPair("value", StringLiteralExpr(modId))
                                addPair("dist", NameExpr("Dist.DEDICATED_SERVER"))
                            }
                        )
                        cu.addImport("net.neoforged.fml.common.Mod")
                        cu.addImport("net.neoforged.api.distmarker.Dist")
                    }
                    sdk.markSynthesizedModAnnotation(root)
                    val onServer = cls.getMethodsByName("onInitializeServer").firstOrNull { it.parameters.isEmpty() }
                    if (onServer != null) {
                        onServer.annotations.removeIf { it.nameAsString == "Override" }
                        if (!wireEntrypointCallInConstructor(cls, "onInitializeServer")) {
                            exec.match("f2n.1211.api.refusal-entrypoint-constructor", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: Dedicated server entrypoint class '$fqn' declares explicit non-zero-arg or non-public constructor(s) and cannot be automatically wired to invoke onInitializeServer().")
                        }
                    }
                    changes.add(Change(javaFile, line, "Convert Fabric DedicatedServerModInitializer '$fqn' to NeoForge @Mod(value = \"$modId\", dist = Dist.DEDICATED_SERVER)", "implements DedicatedServerModInitializer", "@Mod(value = \"$modId\", dist = Dist.DEDICATED_SERVER)", Confidence.HIGH, "f2n.1211.api.entrypoint-server"))
                    exec.match("f2n.1211.api.entrypoint-server", javaFile, line).accept()
                    modified = true
                }

                // 13b. ModMenuApi -> NeoForge @Mod(value = modId, dist = Dist.CLIENT) + IConfigScreenFactory
                val implModMenu = cls.implementedTypes.any { it.nameAsString == "ModMenuApi" } || fqn in modMenuEpSet
                if (implModMenu && modId != null) {
                    val getFactory = cls.getMethodsByName("getModConfigScreenFactory").firstOrNull { it.parameters.isEmpty() }
                    val hasOtherModMenuOverrides = cls.methods.any {
                        it.nameAsString in setOf("getProvidedConfigScreenFactories", "attachCustomBadges", "updateBadges")
                    }
                    if (getFactory != null && !hasOtherModMenuOverrides) {
                        val line = cls.begin.map { it.line }.orElse(1)
                        cls.implementedTypes.removeIf { it.nameAsString == "ModMenuApi" }
                        cu.imports.removeIf {
                            it.nameAsString == "com.terraformersmc.modmenu.api.ModMenuApi" ||
                                it.nameAsString == "com.terraformersmc.modmenu.api.ConfigScreenFactory"
                        }
                        getFactory.annotations.removeIf { it.nameAsString == "Override" }
                        getFactory.setType(
                            parseTyp(
                                "java.util.function.Function<net.minecraft.client.gui.screens.Screen, net.minecraft.client.gui.screens.Screen>"
                            )
                        )
                        if (!cls.isAnnotationPresent("Mod")) {
                            cls.addAnnotation(
                                NormalAnnotationExpr().apply {
                                    setName("Mod")
                                    addPair("value", StringLiteralExpr(modId))
                                    addPair("dist", NameExpr("Dist.CLIENT"))
                                }
                            )
                            cu.addImport("net.neoforged.fml.common.Mod")
                            cu.addImport("net.neoforged.api.distmarker.Dist")
                        }
                        sdk.markSynthesizedModAnnotation(root)
                        cu.addImport("net.neoforged.fml.ModContainer")
                        cu.addImport("net.neoforged.neoforge.client.gui.IConfigScreenFactory")
                        if (!wireModMenuConstructor(cls)) {
                            exec.match("f2n.1211.api.refusal-entrypoint-constructor", javaFile, line)
                                .refuse("NON_LOSSLESS_FEATURE: ModMenuApi entrypoint class '$fqn' declares incompatible constructor(s) and cannot be automatically wired to register IConfigScreenFactory.")
                        }
                        changes.add(Change(javaFile, line, "Convert Fabric ModMenuApi '$fqn' to NeoForge IConfigScreenFactory extension point", "implements ModMenuApi", "@Mod(value = \"$modId\", dist = Dist.CLIENT) + IConfigScreenFactory", Confidence.HIGH, "f2n.1211.api.modmenu-config-screen"))
                        exec.match("f2n.1211.api.modmenu-config-screen", javaFile, line).accept()
                        modified = true
                    }
                }
            }

            // 14. Fail-closed residual check: any remaining net.fabricmc.* import OR FQN AST reference is refused explicitly!
            for (imp in cu.imports) {
                val impName = imp.nameAsString
                if (impName.startsWith("net.fabricmc.") && impName !in explicitlyRefusedImports) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    exec.match("f2n.1211.api.refusal-residual-fabric-import", javaFile, line)
                        .refuse("UNSUPPORTED_LOADER_API: Residual Fabric import '$impName' has no automated lossless NeoForge 1.21.1 rule.")
                }
            }
            val reportedAstRefs = linkedSetOf<Pair<Int, String>>()
            for (td in cu.types) {
                for (t in td.findAll(ClassOrInterfaceType::class.java)) {
                    val full = t.nameWithScope
                    if (!full.startsWith("net.fabricmc.")) continue
                    val parent = t.parentNode.orElse(null)
                    if (parent is ClassOrInterfaceType && parent.nameWithScope.startsWith("net.fabricmc.")) continue
                    val line = t.begin.map { it.line }.orElse(1)
                    if (reportedAstRefs.add(line to full)) {
                        exec.match("f2n.1211.api.refusal-residual-fabric-import", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: Residual FQN Fabric type '$full' has no automated lossless NeoForge 1.21.1 rule.")
                    }
                }
                for (fa in td.findAll(FieldAccessExpr::class.java)) {
                    val full = fa.toString()
                    if (!full.startsWith("net.fabricmc.")) continue
                    val parent = fa.parentNode.orElse(null)
                    if (parent is FieldAccessExpr && parent.toString().startsWith("net.fabricmc.")) continue
                    val line = fa.begin.map { it.line }.orElse(1)
                    if (reportedAstRefs.add(line to full)) {
                        exec.match("f2n.1211.api.refusal-residual-fabric-import", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: Residual FQN Fabric reference '$full' has no automated lossless NeoForge 1.21.1 rule.")
                    }
                }
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    val full = ann.nameAsString
                    if (!full.startsWith("net.fabricmc.")) continue
                    val line = ann.begin.map { it.line }.orElse(1)
                    if (reportedAstRefs.add(line to full)) {
                        exec.match("f2n.1211.api.refusal-residual-fabric-import", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: Residual FQN Fabric annotation '@$full' has no automated lossless NeoForge 1.21.1 rule.")
                    }
                }
                for (n in td.findAll(Name::class.java)) {
                    val full = n.asString()
                    if (!full.startsWith("net.fabricmc.")) continue
                    val parent = n.parentNode.orElse(null)
                    if (parent is Name && parent.asString().startsWith("net.fabricmc.")) continue
                    if (parent is AnnotationExpr) continue
                    val line = n.begin.map { it.line }.orElse(1)
                    if (reportedAstRefs.add(line to full)) {
                        exec.match("f2n.1211.api.refusal-residual-fabric-import", javaFile, line)
                            .refuse("UNSUPPORTED_LOADER_API: Residual FQN Fabric name '$full' has no automated lossless NeoForge 1.21.1 rule.")
                    }
                }
            }

            if (modified) modifiedFiles.add(javaFile)
        }

        // Fail-closed check: any declared fabric-datagen entrypoint not stripped as an empty stub must not be silently ignored
        val unstrippedDatagenEps = info.metadata?.otherEntrypoints?.get("fabric-datagen").orEmpty()
            .filter { it !in strippedEmptyDatagenFqns }
        for (ep in unstrippedDatagenEps) {
            val anchor = info.fabricModJson ?: root.resolve("src/main/resources/fabric.mod.json")
            exec.match("f2n.1211.api.refusal-unsupported-api", anchor, 1)
                .refuse("UNSUPPORTED_LOADER_API: fabric-datagen entrypoint '$ep' is not an empty no-op stub and has no automated NeoForge DataGenerator migration.")
        }

        // Inject mod-bus registration helpers onto primary @Mod / @Mod(dist=CLIENT) classes ONLY when used
        val needsMainModBusHelper = primaryMainFqn != null && (
            needsModBusRegistrationHelper || needsModBusCreativeTabQueue ||
                needsEntityDataSerializerQueue || needsEntityAttributesQueue || needsModBusBuiltinPackQueue || needsModBusFlammableQueue || needsModBusPayloadHelper ||
                (needsClientKeyMappingQueue && primaryClientFqn == null) ||
                (needsClientEntityRendererQueue && primaryClientFqn == null) ||
                (needsClientBlockEntityRendererQueue && primaryClientFqn == null) ||
                (needsClientModelLayerQueue && primaryClientFqn == null) ||
                (needsClientRenderLayerQueue && primaryClientFqn == null) ||
                (needsClientItemColorQueue && primaryClientFqn == null) ||
                (needsClientBlockColorQueue && primaryClientFqn == null) ||
                (needsClientMenuScreenQueue && primaryClientFqn == null)
            )
        val needsClientModBusHelper = primaryClientFqn != null && (
            (needsModBusPayloadHelper && primaryMainFqn == null) ||
                needsClientKeyMappingQueue || needsClientEntityRendererQueue ||
                needsClientBlockEntityRendererQueue || needsClientModelLayerQueue || needsClientRenderLayerQueue ||
                needsClientItemColorQueue || needsClientBlockColorQueue || needsClientMenuScreenQueue ||
                needsClientParticleProviderQueue
            )

        if (needsMainModBusHelper || needsClientModBusHelper) {
            if (modId == null) {
                val anchor = info.fabricModJson ?: root.resolve("src/main/resources/fabric.mod.json")
                exec.match("f2n.1211.api.refusal-missing-mod-id", anchor, 1)
                    .refuse("NON_LOSSLESS_FEATURE: Missing required mod id in fabric.mod.json; cannot synthesize NeoForge mod-bus registration helpers without a declared mod id.")
            } else {
                if (needsMainModBusHelper) {
                    injectModBusHelpers(
                        parsedFiles = parsedFiles,
                        targetFqn = primaryMainFqn,
                        modId = modId,
                        addDeferredRegistry = needsModBusRegistrationHelper,
                        addCreativeTabs = needsModBusCreativeTabQueue,
                        addEntityDataSerializers = needsEntityDataSerializerQueue,
                        addEntityAttributes = needsEntityAttributesQueue,
                        addBuiltinPacks = needsModBusBuiltinPackQueue,
                        addFlammables = needsModBusFlammableQueue,
                        addPayloadNetworking = needsModBusPayloadHelper,
                        addKeyMappings = needsClientKeyMappingQueue && primaryClientFqn == null,
                        addEntityRenderers = needsClientEntityRendererQueue && primaryClientFqn == null,
                        addBlockEntityRenderers = needsClientBlockEntityRendererQueue && primaryClientFqn == null,
                        addModelLayers = needsClientModelLayerQueue && primaryClientFqn == null,
                        addBlockRenderLayers = needsClientRenderLayerQueue && primaryClientFqn == null,
                        addItemColors = needsClientItemColorQueue && primaryClientFqn == null,
                        addBlockColors = needsClientBlockColorQueue && primaryClientFqn == null,
                        addMenuScreens = needsClientMenuScreenQueue && primaryClientFqn == null,
                        addParticleProviders = false,
                        modifiedFiles = modifiedFiles,
                    )
                }
                if (needsClientModBusHelper) {
                    injectModBusHelpers(
                        parsedFiles = parsedFiles,
                        targetFqn = primaryClientFqn,
                        modId = modId,
                        addDeferredRegistry = false,
                        addCreativeTabs = false,
                        addEntityDataSerializers = false,
                        addEntityAttributes = false,
                        addBuiltinPacks = false,
                        addFlammables = false,
                        addPayloadNetworking = needsModBusPayloadHelper && primaryMainFqn == null,
                        addKeyMappings = needsClientKeyMappingQueue,
                        addEntityRenderers = needsClientEntityRendererQueue,
                        addBlockEntityRenderers = needsClientBlockEntityRendererQueue,
                        addModelLayers = needsClientModelLayerQueue,
                        addBlockRenderLayers = needsClientRenderLayerQueue,
                        addItemColors = needsClientItemColorQueue,
                        addBlockColors = needsClientBlockColorQueue,
                        addMenuScreens = needsClientMenuScreenQueue,
                        addParticleProviders = needsClientParticleProviderQueue,
                        modifiedFiles = modifiedFiles,
                    )
                }
            }
        }

        for (f in modifiedFiles) {
            val cu = parsedFiles[f] ?: continue
            sdk.stageWrite(f, cu.toString())
        }

        val result = exec.recordIn(
            PassResult(
                passName = name,
                changes = changes,
                notes = notes,
                registeredRuleIds = registeredRuleIds,
            )
        )
        if (result.refusals.isNotEmpty()) {
            sdk.recordRefusal()
        }
        if (!sdk.stagedPipeline) {
            sdk.flushOrDiscard(write = write, clearModFlag = false)
        }
        return result
    }

    /**
     * Rewrites a Fabric `EVENT.register(arg)` call preserving exact single-evaluation semantics:
     * - LambdaExpr -> direct NeoForge event listener lambda
     * - MethodReferenceExpr -> direct NeoForge event listener delegating to scope.method(...)
     * - Callback instance expression (e.g. `new MyListener()` or variable `listener`) ->
     *   replaces the enclosing ExpressionStmt with `{ final var _f2nCb = arg; NeoForge.EVENT_BUS.addListener(...); }`
     *   so `arg` is evaluated exactly once at registration time.
     */
    private fun unwrapEnclosed(expr: Expression): Expression {
        var cur = expr
        while (cur is EnclosedExpr) cur = cur.inner
        return cur
    }

    private fun replaceEventRegistration(
        call: MethodCallExpr,
        arg: Expression,
        lambdaHandler: (LambdaExpr) -> String?,
        methodRefHandler: (MethodReferenceExpr) -> String,
        callbackObjHandler: (String) -> String,
    ): Boolean {
        when (val rawArg = unwrapEnclosed(arg)) {
            is LambdaExpr -> {
                val expr = lambdaHandler(rawArg) ?: return false
                call.replace(parseExpr(expr))
                return true
            }
            is MethodReferenceExpr -> {
                call.replace(parseExpr(methodRefHandler(rawArg)))
                return true
            }
            else -> {
                val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
                val block = parseBlk(
                    "{ final var _f2nCb = $rawArg; ${callbackObjHandler("_f2nCb")}; }"
                )
                stmt.replace(block)
                return true
            }
        }
    }

    private fun injectModBusHelpers(
        parsedFiles: Map<Path, CompilationUnit>,
        targetFqn: String?,
        modId: String,
        addDeferredRegistry: Boolean,
        addCreativeTabs: Boolean,
        addEntityDataSerializers: Boolean,
        addEntityAttributes: Boolean,
        addBuiltinPacks: Boolean,
        addFlammables: Boolean,
        addPayloadNetworking: Boolean,
        addKeyMappings: Boolean,
        addEntityRenderers: Boolean,
        addBlockEntityRenderers: Boolean,
        addModelLayers: Boolean,
        addBlockRenderLayers: Boolean,
        addItemColors: Boolean,
        addBlockColors: Boolean,
        addMenuScreens: Boolean,
        addParticleProviders: Boolean,
        modifiedFiles: MutableSet<Path>,
    ) {
        if (targetFqn == null) return
        for ((path, cu) in parsedFiles) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val cls = cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { c ->
                val fqn = if (pkg.isEmpty()) c.nameAsString else "$pkg.${c.nameAsString}"
                fqn == targetFqn
            } ?: continue

            cu.addImport("net.neoforged.bus.api.IEventBus")
            val ctor = cls.constructors.firstOrNull { c ->
                c.isPublic && c.parameters.any { it.typeAsString.endsWith("IEventBus") }
            } ?: cls.constructors.firstOrNull { c ->
                c.isPublic && c.parameters.isEmpty()
            } ?: cls.constructors.firstOrNull { c ->
                c.isPublic && c.parameters.all { it.typeAsString.endsWith("ModContainer") || it.typeAsString.endsWith("IEventBus") }
            } ?: cls.constructors.firstOrNull() ?: cls.addConstructor(Modifier.Keyword.PUBLIC)
            if (ctor.parameters.none { it.typeAsString.endsWith("IEventBus") }) {
                ctor.addParameter("IEventBus", "f2nModEventBus")
            }
            val busParam = ctor.parameters.first { it.typeAsString.endsWith("IEventBus") }.nameAsString

            if (addDeferredRegistry) {
                // Insert queue BEFORE existing static fields + lazy null-check so <clinit> field order never NPEs!
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.registries.RegisterEvent>> F2N_REGISTRATIONS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> void f2nRegisterDeferredLazy(net.minecraft.core.Registry<V> registry, java.util.function.Supplier<?> idOrKeySupplier, java.util.function.Supplier<T> valueSupplier) {
                            if (F2N_REGISTRATIONS == null) F2N_REGISTRATIONS = new java.util.ArrayList<>();
                            F2N_REGISTRATIONS.add(event -> event.register(registry.key(), helper -> {
                                Object _idObj = idOrKeySupplier.get();
                                net.minecraft.resources.ResourceLocation _loc = (_idObj instanceof net.minecraft.resources.ResourceKey<?> _rk) ? _rk.location() : (net.minecraft.resources.ResourceLocation) _idObj;
                                helper.register(_loc, valueSupplier.get());
                            }));
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> java.util.function.Supplier<T> f2nRegisterDeferredSupplier(net.minecraft.core.Registry<V> registry, java.util.function.Supplier<?> idOrKeySupplier, java.util.function.Supplier<T> valueSupplier) {
                            final java.util.concurrent.atomic.AtomicReference<T> _ref = new java.util.concurrent.atomic.AtomicReference<>();
                            f2nRegisterDeferredLazy(registry, idOrKeySupplier, () -> {
                                T _val = valueSupplier.get();
                                _ref.set(_val);
                                return _val;
                            });
                            return _ref::get;
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> T f2nRegisterDeferred(net.minecraft.core.Registry<V> registry, net.minecraft.resources.ResourceLocation id, T value) {
                            f2nRegisterDeferredLazy(registry, () -> id, () -> value);
                            return value;
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> T f2nRegisterDeferred(net.minecraft.core.Registry<V> registry, net.minecraft.resources.ResourceKey<V> key, T value) {
                            f2nRegisterDeferredLazy(registry, () -> key, () -> value);
                            return value;
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> net.minecraft.core.Holder<V> f2nRegisterDeferredHolder(net.minecraft.core.Registry<V> registry, net.minecraft.resources.ResourceLocation id, T value) {
                            f2nRegisterDeferredLazy(registry, () -> id, () -> value);
                            return net.neoforged.neoforge.registries.DeferredHolder.create(registry.key(), id);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> net.minecraft.core.Holder<V> f2nRegisterDeferredHolder(net.minecraft.core.Registry<V> registry, net.minecraft.resources.ResourceKey<V> key, T value) {
                            f2nRegisterDeferredLazy(registry, () -> key, () -> value);
                            return net.neoforged.neoforge.registries.DeferredHolder.create(key);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> net.minecraft.core.Holder<V> f2nRegisterDeferredHolderLazy(net.minecraft.core.Registry<V> registry, net.minecraft.resources.ResourceLocation id, java.util.function.Supplier<T> valueSupplier) {
                            f2nRegisterDeferredLazy(registry, () -> id, valueSupplier);
                            return net.neoforged.neoforge.registries.DeferredHolder.create(registry.key(), id);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <V, T extends V> net.minecraft.core.Holder<V> f2nRegisterDeferredHolderLazy(net.minecraft.core.Registry<V> registry, net.minecraft.resources.ResourceKey<V> key, java.util.function.Supplier<T> valueSupplier) {
                            f2nRegisterDeferredLazy(registry, () -> key, valueSupplier);
                            return net.neoforged.neoforge.registries.DeferredHolder.create(key);
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.registries.RegisterEvent _ev) -> { if (F2N_REGISTRATIONS != null) { for (var _fn : F2N_REGISTRATIONS) { _fn.accept(_ev); } } });")
                )
            }
            if (addEntityDataSerializers) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Supplier<net.minecraft.network.syncher.EntityDataSerializer<?>>> F2N_DATA_SERIALIZERS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static void f2nRegisterEntityDataSerializer(java.util.function.Supplier<net.minecraft.network.syncher.EntityDataSerializer<?>> supplier) {
                            if (F2N_DATA_SERIALIZERS == null) F2N_DATA_SERIALIZERS = new java.util.ArrayList<>();
                            F2N_DATA_SERIALIZERS.add(supplier);
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.registries.RegisterEvent _ev) -> { if (F2N_DATA_SERIALIZERS != null) { _ev.register(net.neoforged.neoforge.registries.NeoForgeRegistries.Keys.ENTITY_DATA_SERIALIZERS, _helper -> { int _idx = 0; for (var _sup : F2N_DATA_SERIALIZERS) { _helper.register(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(\"$modId\", \"f2n_serializer_\" + (_idx++)), _sup.get()); } }); } });")
                )
            }
            if (addCreativeTabs) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent>> F2N_TAB_HANDLERS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static void f2nRegisterCreativeTab(net.minecraft.resources.ResourceKey<net.minecraft.world.item.CreativeModeTab> tabKey, java.util.function.Consumer<net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent> handler) {
                            if (F2N_TAB_HANDLERS == null) F2N_TAB_HANDLERS = new java.util.ArrayList<>();
                            F2N_TAB_HANDLERS.add(event -> { if (event.getTabKey().equals(tabKey)) handler.accept(event); });
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent _ev) -> { if (F2N_TAB_HANDLERS != null) { for (var _fn : F2N_TAB_HANDLERS) { _fn.accept(_ev); } } });")
                )
            }
            if (addEntityAttributes) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent>> F2N_ENTITY_ATTRIBUTES;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static void f2nRegisterEntityAttributes(java.util.function.Supplier<? extends net.minecraft.world.entity.EntityType<? extends net.minecraft.world.entity.LivingEntity>> typeSupplier, java.util.function.Supplier<?> attributesSupplier) {
                            if (F2N_ENTITY_ATTRIBUTES == null) F2N_ENTITY_ATTRIBUTES = new java.util.ArrayList<>();
                            F2N_ENTITY_ATTRIBUTES.add(event -> {
                                Object _raw = attributesSupplier.get();
                                net.minecraft.world.entity.ai.attributes.AttributeSupplier _built = (_raw instanceof net.minecraft.world.entity.ai.attributes.AttributeSupplier.Builder _b)
                                    ? _b.build()
                                    : (net.minecraft.world.entity.ai.attributes.AttributeSupplier) _raw;
                                event.put(typeSupplier.get(), _built);
                            });
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent _ev) -> { if (F2N_ENTITY_ATTRIBUTES != null) { for (var _fn : F2N_ENTITY_ATTRIBUTES) { _fn.accept(_ev); } } });")
                )
            }
            if (addKeyMappings) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<net.minecraft.client.KeyMapping> F2N_KEY_MAPPINGS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static net.minecraft.client.KeyMapping f2nRegisterKeyMapping(net.minecraft.client.KeyMapping mapping) {
                            if (F2N_KEY_MAPPINGS == null) F2N_KEY_MAPPINGS = new java.util.ArrayList<>();
                            F2N_KEY_MAPPINGS.add(mapping);
                            return mapping;
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent _ev) -> { if (F2N_KEY_MAPPINGS != null) { for (var _km : F2N_KEY_MAPPINGS) { _ev.register(_km); } } });")
                )
            }
            if (addEntityRenderers || addBlockEntityRenderers) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers>> F2N_ENTITY_RENDERERS;"
                    )
                )
                if (addEntityRenderers) {
                    cls.addMember(
                        parseDecl(
                            """
                            public static <E extends net.minecraft.world.entity.Entity> void f2nRegisterEntityRenderer(java.util.function.Supplier<net.minecraft.world.entity.EntityType<? extends E>> typeSupplier, net.minecraft.client.renderer.entity.EntityRendererProvider<E> provider) {
                                if (F2N_ENTITY_RENDERERS == null) F2N_ENTITY_RENDERERS = new java.util.ArrayList<>();
                                F2N_ENTITY_RENDERERS.add(event -> event.registerEntityRenderer(typeSupplier.get(), provider));
                            }
                            """.trimIndent()
                        )
                    )
                }
                if (addBlockEntityRenderers) {
                    cls.addMember(
                        parseDecl(
                            """
                            public static <T extends net.minecraft.world.level.block.entity.BlockEntity> void f2nRegisterBlockEntityRenderer(java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<? extends T>> typeSupplier, net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider<T> provider) {
                                if (F2N_ENTITY_RENDERERS == null) F2N_ENTITY_RENDERERS = new java.util.ArrayList<>();
                                F2N_ENTITY_RENDERERS.add(event -> event.registerBlockEntityRenderer(typeSupplier.get(), provider));
                            }
                            """.trimIndent()
                        )
                    )
                }
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers _ev) -> { if (F2N_ENTITY_RENDERERS != null) { for (var _fn : F2N_ENTITY_RENDERERS) { _fn.accept(_ev); } } });")
                )
            }
            if (addModelLayers) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterLayerDefinitions>> F2N_MODEL_LAYERS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static void f2nRegisterModelLayer(net.minecraft.client.model.geom.ModelLayerLocation location, java.util.function.Supplier<net.minecraft.client.model.geom.builders.LayerDefinition> provider) {
                            if (F2N_MODEL_LAYERS == null) F2N_MODEL_LAYERS = new java.util.ArrayList<>();
                            F2N_MODEL_LAYERS.add(event -> event.registerLayerDefinition(location, provider));
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterLayerDefinitions _ev) -> { if (F2N_MODEL_LAYERS != null) { for (var _fn : F2N_MODEL_LAYERS) { _fn.accept(_ev); } } });")
                )
            }
            if (addBlockRenderLayers) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<Runnable> F2N_BLOCK_RENDER_LAYERS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        @SuppressWarnings("deprecation")
                        public static void f2nRegisterBlockRenderLayer(java.util.function.Supplier<net.minecraft.world.level.block.Block> blockSupplier, java.util.function.Supplier<net.minecraft.client.renderer.RenderType> layerSupplier) {
                            if (F2N_BLOCK_RENDER_LAYERS == null) F2N_BLOCK_RENDER_LAYERS = new java.util.ArrayList<>();
                            F2N_BLOCK_RENDER_LAYERS.add(() -> net.minecraft.client.renderer.ItemBlockRenderTypes.setRenderLayer(blockSupplier.get(), layerSupplier.get()));
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.fml.event.lifecycle.FMLClientSetupEvent _ev) -> { _ev.enqueueWork(() -> { if (F2N_BLOCK_RENDER_LAYERS != null) { for (var _r : F2N_BLOCK_RENDER_LAYERS) { _r.run(); } } }); });")
                )
            }
            if (addItemColors) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item>> F2N_ITEM_COLORS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static void f2nRegisterItemColor(net.minecraft.client.color.item.ItemColor provider, java.util.function.Supplier<net.minecraft.world.level.ItemLike[]> itemsSupplier) {
                            if (F2N_ITEM_COLORS == null) F2N_ITEM_COLORS = new java.util.ArrayList<>();
                            F2N_ITEM_COLORS.add(event -> event.register(provider, itemsSupplier.get()));
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item _ev) -> { if (F2N_ITEM_COLORS != null) { for (var _fn : F2N_ITEM_COLORS) { _fn.accept(_ev); } } });")
                )
            }
            if (addBlockColors) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block>> F2N_BLOCK_COLORS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static void f2nRegisterBlockColor(net.minecraft.client.color.block.BlockColor provider, java.util.function.Supplier<net.minecraft.world.level.block.Block[]> blocksSupplier) {
                            if (F2N_BLOCK_COLORS == null) F2N_BLOCK_COLORS = new java.util.ArrayList<>();
                            F2N_BLOCK_COLORS.add(event -> event.register(provider, blocksSupplier.get()));
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block _ev) -> { if (F2N_BLOCK_COLORS != null) { for (var _fn : F2N_BLOCK_COLORS) { _fn.accept(_ev); } } });")
                )
            }
            if (addMenuScreens) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.client.event.RegisterMenuScreensEvent>> F2N_MENU_SCREENS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <M extends net.minecraft.world.inventory.AbstractContainerMenu, U extends net.minecraft.client.gui.screens.Screen & net.minecraft.client.gui.screens.inventory.MenuAccess<M>> void f2nRegisterMenuScreen(java.util.function.Supplier<net.minecraft.world.inventory.MenuType<M>> menuSupplier, net.minecraft.client.gui.screens.MenuScreens.ScreenConstructor<M, U> factory) {
                            if (F2N_MENU_SCREENS == null) F2N_MENU_SCREENS = new java.util.ArrayList<>();
                            F2N_MENU_SCREENS.add(event -> event.register(menuSupplier.get(), factory));
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.client.event.RegisterMenuScreensEvent _ev) -> { if (F2N_MENU_SCREENS != null) { for (var _fn : F2N_MENU_SCREENS) { _fn.accept(_ev); } } });")
                )
            }
            if (addParticleProviders) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent>> F2N_PARTICLE_PROVIDERS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <T extends net.minecraft.core.particles.ParticleOptions> void f2nRegisterParticleProvider(java.util.function.Supplier<? extends net.minecraft.core.particles.ParticleType<T>> typeSupplier, net.minecraft.client.particle.ParticleEngine.SpriteParticleRegistration<T> factory) {
                            if (F2N_PARTICLE_PROVIDERS == null) F2N_PARTICLE_PROVIDERS = new java.util.ArrayList<>();
                            F2N_PARTICLE_PROVIDERS.add(event -> event.registerSpriteSet(typeSupplier.get(), factory));
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <T extends net.minecraft.core.particles.ParticleOptions> void f2nRegisterParticleProvider(java.util.function.Supplier<? extends net.minecraft.core.particles.ParticleType<T>> typeSupplier, net.minecraft.client.particle.ParticleProvider<T> provider) {
                            if (F2N_PARTICLE_PROVIDERS == null) F2N_PARTICLE_PROVIDERS = new java.util.ArrayList<>();
                            F2N_PARTICLE_PROVIDERS.add(event -> event.registerSpecial(typeSupplier.get(), provider));
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent _ev) -> { if (F2N_PARTICLE_PROVIDERS != null) { for (var _fn : F2N_PARTICLE_PROVIDERS) { _fn.accept(_ev); } } });")
                )
            }
            if (addBuiltinPacks) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<java.util.function.Consumer<net.neoforged.neoforge.event.AddPackFindersEvent>> F2N_BUILTIN_PACKS;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static boolean f2nRegisterBuiltinResourcePack(net.minecraft.resources.ResourceLocation packId, net.neoforged.fml.ModContainer container, int activationMode) {
                            return f2nRegisterBuiltinResourcePack(packId, container, net.minecraft.network.chat.Component.literal(packId.toString()), activationMode);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static boolean f2nRegisterBuiltinResourcePack(net.minecraft.resources.ResourceLocation packId, net.neoforged.fml.ModContainer container, String displayName, int activationMode) {
                            return f2nRegisterBuiltinResourcePack(packId, container, net.minecraft.network.chat.Component.literal(displayName), activationMode);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static boolean f2nRegisterBuiltinResourcePack(net.minecraft.resources.ResourceLocation packId, net.neoforged.fml.ModContainer container, net.minecraft.network.chat.Component displayName, int activationMode) {
                            if (F2N_BUILTIN_PACKS == null) F2N_BUILTIN_PACKS = new java.util.ArrayList<>();
                            final var _f2nLoc = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(container.getModId(), "resourcepacks/" + packId.getPath());
                            final var _f2nRoot = container.getModInfo().getOwningFile().getFile().findResource(_f2nLoc.getPath());
                            final boolean _f2nHasData = java.nio.file.Files.isDirectory(_f2nRoot.resolve("data"));
                            final boolean _f2nHasAssets = java.nio.file.Files.isDirectory(_f2nRoot.resolve("assets"));
                            if (activationMode == 1 && _f2nHasAssets) {
                                throw new UnsupportedOperationException("DEFAULT_ENABLED client resource packs are not supported on NeoForge 1.21.1: " + packId);
                            }
                            final var _f2nSrc = activationMode == 0
                                ? net.minecraft.server.packs.repository.PackSource.create(net.minecraft.server.packs.repository.PackSource.BUILT_IN::decorate, false)
                                : net.minecraft.server.packs.repository.PackSource.BUILT_IN;
                            final boolean _f2nAlways = activationMode == 2;
                            if (_f2nHasData) {
                                F2N_BUILTIN_PACKS.add(event -> event.addPackFinders(_f2nLoc, net.minecraft.server.packs.PackType.SERVER_DATA, displayName, _f2nSrc, _f2nAlways, net.minecraft.server.packs.repository.Pack.Position.TOP));
                            }
                            if (_f2nHasAssets) {
                                F2N_BUILTIN_PACKS.add(event -> event.addPackFinders(_f2nLoc, net.minecraft.server.packs.PackType.CLIENT_RESOURCES, displayName, _f2nSrc, _f2nAlways, net.minecraft.server.packs.repository.Pack.Position.TOP));
                            }
                            return _f2nHasData || _f2nHasAssets;
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.event.AddPackFindersEvent _ev) -> { if (F2N_BUILTIN_PACKS != null) { for (var _fn : F2N_BUILTIN_PACKS) { _fn.accept(_ev); } } });")
                )
            }
            if (addFlammables) {
                cls.members.add(
                    0,
                    parseDecl(
                        "private static java.util.List<Runnable> F2N_FLAMMABLES;"
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static void f2nRegisterFlammable(net.minecraft.world.level.block.Block block, int burnChance, int spreadChance) {
                            if (burnChance < 0 || spreadChance < 0) throw new IllegalArgumentException("Flammable burn/spread chances must be non-negative: " + burnChance + ", " + spreadChance);
                            if (F2N_FLAMMABLES == null) F2N_FLAMMABLES = new java.util.ArrayList<>();
                            F2N_FLAMMABLES.add(() -> ((net.minecraft.world.level.block.FireBlock) net.minecraft.world.level.block.Blocks.FIRE).setFlammable(block, burnChance, spreadChance));
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent _ev) -> _ev.enqueueWork(() -> { if (F2N_FLAMMABLES != null) { for (var _fn : F2N_FLAMMABLES) { _fn.run(); } } }));")
                )
            }
            if (addPayloadNetworking) {
                cls.members.add(0, parseDecl("private static java.util.Map<net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?>, net.neoforged.neoforge.network.handling.IPayloadHandler<?>> F2N_CLIENT_PAYLOAD_HANDLERS;"))
                cls.members.add(0, parseDecl("private static java.util.Map<net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?>, net.neoforged.neoforge.network.handling.IPayloadHandler<?>> F2N_SERVER_PAYLOAD_HANDLERS;"))
                cls.members.add(0, parseDecl("private static java.util.Map<net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?>, net.minecraft.network.codec.StreamCodec<?, ?>> F2N_S2C_PAYLOADS;"))
                cls.members.add(0, parseDecl("private static java.util.Map<net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?>, net.minecraft.network.codec.StreamCodec<?, ?>> F2N_C2S_PAYLOADS;"))
                cls.addMember(
                    parseDecl(
                        """
                        public static <T extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> void f2nRegisterPayloadC2S(net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<T> id, net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, T> codec) {
                            if (F2N_C2S_PAYLOADS == null) F2N_C2S_PAYLOADS = new java.util.LinkedHashMap<>();
                            F2N_C2S_PAYLOADS.put(id, codec);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <T extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> void f2nRegisterPayloadS2C(net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<T> id, net.minecraft.network.codec.StreamCodec<? super net.minecraft.network.RegistryFriendlyByteBuf, T> codec) {
                            if (F2N_S2C_PAYLOADS == null) F2N_S2C_PAYLOADS = new java.util.LinkedHashMap<>();
                            F2N_S2C_PAYLOADS.put(id, codec);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <T extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> void f2nRegisterServerPayloadHandler(net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<T> id, net.neoforged.neoforge.network.handling.IPayloadHandler<T> handler) {
                            if (F2N_SERVER_PAYLOAD_HANDLERS == null) F2N_SERVER_PAYLOAD_HANDLERS = new java.util.HashMap<>();
                            F2N_SERVER_PAYLOAD_HANDLERS.put(id, handler);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        public static <T extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> void f2nRegisterClientPayloadHandler(net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<T> id, net.neoforged.neoforge.network.handling.IPayloadHandler<T> handler) {
                            if (F2N_CLIENT_PAYLOAD_HANDLERS == null) F2N_CLIENT_PAYLOAD_HANDLERS = new java.util.HashMap<>();
                            F2N_CLIENT_PAYLOAD_HANDLERS.put(id, handler);
                        }
                        """.trimIndent()
                    )
                )
                cls.addMember(
                    parseDecl(
                        """
                        @SuppressWarnings({"unchecked", "rawtypes"})
                        private static void f2nFlushPayloads(net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent _ev) {
                            if (F2N_SERVER_PAYLOAD_HANDLERS != null) {
                                for (var _id : F2N_SERVER_PAYLOAD_HANDLERS.keySet()) {
                                    if (F2N_C2S_PAYLOADS == null || !F2N_C2S_PAYLOADS.containsKey(_id)) {
                                        throw new IllegalStateException("Orphan Fabric C2S payload handler without PayloadTypeRegistry.playC2S(): " + _id.id());
                                    }
                                }
                            }
                            if (F2N_CLIENT_PAYLOAD_HANDLERS != null) {
                                for (var _id : F2N_CLIENT_PAYLOAD_HANDLERS.keySet()) {
                                    if (F2N_S2C_PAYLOADS == null || !F2N_S2C_PAYLOADS.containsKey(_id)) {
                                        throw new IllegalStateException("Orphan Fabric S2C payload handler without PayloadTypeRegistry.playS2C(): " + _id.id());
                                    }
                                }
                            }
                            var _reg = _ev.registrar("1");
                            java.util.Set<net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<?>> _bidi = new java.util.LinkedHashSet<>();
                            if (F2N_C2S_PAYLOADS != null && F2N_S2C_PAYLOADS != null) {
                                for (var _id : F2N_C2S_PAYLOADS.keySet()) {
                                    if (F2N_S2C_PAYLOADS.containsKey(_id)) _bidi.add(_id);
                                }
                            }
                            for (var _id : _bidi) {
                                net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type _tid = _id;
                                net.minecraft.network.codec.StreamCodec _codec = F2N_C2S_PAYLOADS.get(_id);
                                net.minecraft.network.codec.StreamCodec _s2cCodec = F2N_S2C_PAYLOADS.get(_id);
                                if (!java.util.Objects.equals(_codec, _s2cCodec)) {
                                    throw new IllegalStateException("Mismatched C2S/S2C StreamCodecs for bidirectional payload " + _id.id());
                                }
                                _reg.playBidirectional(_tid, _codec, (_payload, _ctx) -> {
                                    var _map = _ctx.flow().isClientbound() ? F2N_CLIENT_PAYLOAD_HANDLERS : F2N_SERVER_PAYLOAD_HANDLERS;
                                    net.neoforged.neoforge.network.handling.IPayloadHandler _h = _map != null ? _map.get(_id) : null;
                                    if (_h != null) _h.handle(_payload, _ctx);
                                });
                            }
                            if (F2N_C2S_PAYLOADS != null) {
                                for (var _e : F2N_C2S_PAYLOADS.entrySet()) {
                                    if (_bidi.contains(_e.getKey())) continue;
                                    net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type _tid = _e.getKey();
                                    net.minecraft.network.codec.StreamCodec _codec = _e.getValue();
                                    _reg.playToServer(_tid, _codec, (_payload, _ctx) -> {
                                        net.neoforged.neoforge.network.handling.IPayloadHandler _h = F2N_SERVER_PAYLOAD_HANDLERS != null ? F2N_SERVER_PAYLOAD_HANDLERS.get(_e.getKey()) : null;
                                        if (_h != null) _h.handle(_payload, _ctx);
                                    });
                                }
                            }
                            if (F2N_S2C_PAYLOADS != null) {
                                for (var _e : F2N_S2C_PAYLOADS.entrySet()) {
                                    if (_bidi.contains(_e.getKey())) continue;
                                    net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type _tid = _e.getKey();
                                    net.minecraft.network.codec.StreamCodec _codec = _e.getValue();
                                    _reg.playToClient(_tid, _codec, (_payload, _ctx) -> {
                                        net.neoforged.neoforge.network.handling.IPayloadHandler _h = F2N_CLIENT_PAYLOAD_HANDLERS != null ? F2N_CLIENT_PAYLOAD_HANDLERS.get(_e.getKey()) : null;
                                        if (_h != null) _h.handle(_payload, _ctx);
                                    });
                                }
                            }
                        }
                        """.trimIndent()
                    )
                )
                ctor.body.addStatement(
                    parseStmt("$busParam.addListener((net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent _ev) -> f2nFlushPayloads(_ev));")
                )
            }
            modifiedFiles.add(path)
            return
        }
    }

    private fun wrapLambdaBodyAsBlock(lambda: LambdaExpr): String {
        val body = lambda.body
        return when (body) {
            is BlockStmt -> body.statements.joinToString(" ") { it.toString() }
            is ExpressionStmt -> body.toString()
            else -> "${body};"
        }
    }

    private fun wrapLambdaBodyAsReturnBlock(lambda: LambdaExpr): String {
        val body = lambda.body
        return when (body) {
            is BlockStmt -> body.statements.joinToString(" ") { it.toString() }
            is ExpressionStmt -> "return ${body.expression};"
            else -> "return $body;"
        }
    }

    private fun isIdentifierReferencedInTypes(cu: CompilationUnit, simpleName: String): Boolean {
        for (td in cu.types) {
            if (td.findAll(NameExpr::class.java).any { it.nameAsString == simpleName }) return true
            if (td.findAll(ClassOrInterfaceType::class.java).any { it.scope.isEmpty && it.nameAsString == simpleName }) return true
            if (td.findAll(AnnotationExpr::class.java).any { it.nameAsString == simpleName }) return true
        }
        return false
    }

    private fun nodeDepth(node: Node, root: Node): Int {
        var d = 0
        var cur: Node? = node
        while (cur != null && cur !== root) {
            d++
            cur = cur.parentNode.orElse(null)
        }
        return d
    }

    private fun isIdentifierShadowedInScope(node: Node, stopAt: Node, ident: String): Boolean {
        var cur: Node? = node
        var prev: Node? = null
        while (cur != null && cur !== stopAt) {
            when (cur) {
                is LambdaExpr -> if (cur.parameters.any { it.nameAsString == ident }) return true
                is CatchClause -> if (cur.parameter.nameAsString == ident) return true
                is ForEachStmt -> if (cur.variable.variables.any { it.nameAsString == ident }) return true
                is BlockStmt -> {
                    for (stmt in cur.statements) {
                        if (stmt === prev) break
                        if (stmt is ExpressionStmt) {
                            val expr = stmt.expression
                            if (expr is com.github.javaparser.ast.expr.VariableDeclarationExpr &&
                                expr.variables.any { it.nameAsString == ident }
                            ) {
                                return true
                            }
                        }
                    }
                }
            }
            prev = cur
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun wireEntrypointCallInConstructor(cls: ClassOrInterfaceDeclaration, methodName: String): Boolean {
        if (cls.constructors.isEmpty()) {
            val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
            ctor.createBody().addStatement("this.$methodName();")
            return true
        }
        val zeroArgPublic = cls.constructors.firstOrNull { it.isPublic && it.parameters.isEmpty() } ?: return false
        val alreadyCalled = zeroArgPublic.body.findAll(MethodCallExpr::class.java).any { mc ->
            mc.nameAsString == methodName && mc.arguments.isEmpty() &&
                (mc.scope.isEmpty || mc.scope.map { it.toString() == "this" }.orElse(false))
        }
        if (!alreadyCalled) {
            zeroArgPublic.body.addStatement("this.$methodName();")
        }
        return true
    }

    private fun wireModMenuConstructor(cls: ClassOrInterfaceDeclaration): Boolean {
        val regCall = "modContainer.registerExtensionPoint(IConfigScreenFactory.class, (container, parent) -> this.getModConfigScreenFactory().apply(parent));"
        if (cls.constructors.isEmpty()) {
            val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
            ctor.addParameter("ModContainer", "modContainer")
            ctor.createBody().addStatement(regCall)
            return true
        }
        val targetCtor = cls.constructors.firstOrNull { it.isPublic && it.parameters.isEmpty() }
            ?: cls.constructors.firstOrNull { c -> c.isPublic && c.parameters.size == 1 && c.parameters[0].typeAsString.endsWith("ModContainer") }
            ?: return false
        val containerParam = targetCtor.parameters.firstOrNull { it.typeAsString.endsWith("ModContainer") }?.nameAsString ?: run {
            targetCtor.addParameter("ModContainer", "modContainer")
            "modContainer"
        }
        val alreadyRegistered = targetCtor.body.findAll(MethodCallExpr::class.java).any { it.nameAsString == "registerExtensionPoint" }
        if (!alreadyRegistered) {
            targetCtor.body.addStatement(
                "$containerParam.registerExtensionPoint(IConfigScreenFactory.class, (container, parent) -> this.getModConfigScreenFactory().apply(parent));"
            )
        }
        return true
    }

    private fun evalConstantIntOrNull(expr: Expression): Int? = when (expr) {
        is EnclosedExpr -> evalConstantIntOrNull(expr.inner)
        is IntegerLiteralExpr -> expr.asNumber().toInt()
        is UnaryExpr -> {
            val inner = evalConstantIntOrNull(expr.expression)
            when (expr.operator) {
                UnaryExpr.Operator.MINUS -> inner?.let { -it }
                UnaryExpr.Operator.PLUS -> inner
                else -> null
            }
        }
        else -> null
    }

    private fun isPureIdentifierChain(expr: Expression): Boolean = when (expr) {
        is NameExpr -> true
        is FieldAccessExpr -> isPureIdentifierChain(expr.scope)
        else -> false
    }

    private fun isStaticFieldReference(expr: Expression): Boolean {
        if (expr is FieldAccessExpr && isPureIdentifierChain(expr)) {
            val ownerName = when (val sc = expr.scope) {
                is NameExpr -> sc.nameAsString
                is FieldAccessExpr -> sc.nameAsString
                else -> null
            }
            return ownerName != null && ownerName.firstOrNull()?.isUpperCase() == true
        }
        if (expr is NameExpr) {
            var cur: Node? = expr.parentNode.orElse(null)
            while (cur != null) {
                if (cur is ClassOrInterfaceDeclaration) {
                    if (cur.fields.any { fd -> fd.isStatic && fd.variables.any { it.nameAsString == expr.nameAsString } }) {
                        return true
                    }
                }
                cur = cur.parentNode.orElse(null)
            }
        }
        return false
    }

    private fun hasCustomConfigureDataGeneration(buildText: String?): Boolean {
        if (buildText == null || !buildText.contains("configureDataGeneration")) return false
        val cleaned = buildText.lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        val regex = Regex("""\bconfigureDataGeneration\s*(\(\s*\)|\{)""")
        for (m in regex.findAll(cleaned)) {
            val opener = m.groupValues[1]
            if (opener.startsWith("(")) continue
            val openIdx = m.range.last
            var depth = 0
            var i = openIdx
            var closeIdx = -1
            while (i < cleaned.length) {
                when (cleaned[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            closeIdx = i
                            break
                        }
                    }
                }
                i++
            }
            if (closeIdx <= openIdx) return true
            val body = cleaned.substring(openIdx + 1, closeIdx)
                .lines()
                .map { it.trim().trimEnd(';') }
                .filter { it.isNotEmpty() }
            val onlyDefaultClientFlag = body.all { line ->
                Regex("""^client\s*=\s*(?:true|false)$""").matches(line)
            }
            if (!onlyDefaultClientFlag) return true
        }
        return false
    }
}
