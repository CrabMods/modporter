package com.modporter.rules.forge1122to1165

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Generates `META-INF/mods.toml` and `pack.mcmeta` (`pack_format = 6`) from 1.12.2 mod metadata
 * and rewrites `@Mod`, `@Mod.Instance`, `@SidedProxy`, `@Mod.EventHandler`, and
 * `@Mod.EventBusSubscriber` to Forge 1.16.5 lifecycle contracts.
 */
internal class Forge1122To1165ModsTomlAndBootstrapPass(
    private val sdkContext: Forge1122SdkContext? = null,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 to 1.16.5 mods.toml and @Mod bootstrap"
    override val order = 20
    override val migratesBuildRoot = false
    override val registeredRuleIds = setOf(RULE_MODS_TOML, RULE_PACK_MCMETA, RULE_MOD_BOOTSTRAP)

    companion object {
        const val RULE_MODS_TOML = "forge1122-1165.mods-toml"
        const val RULE_PACK_MCMETA = "forge1122-1165.pack-mcmeta"
        const val RULE_MOD_BOOTSTRAP = "forge1122-1165.mod-bootstrap"

        private val modBusEventFqns = setOf(
            "net.minecraftforge.event.RegistryEvent",
            "net.minecraftforge.client.event.ModelRegistryEvent",
            "net.minecraftforge.client.event.ColorHandlerEvent",
            "net.minecraftforge.client.event.TextureStitchEvent",
            "net.minecraftforge.client.event.ParticleFactoryRegisterEvent",
            "net.minecraftforge.fml.common.event.FMLPreInitializationEvent",
            "net.minecraftforge.fml.common.event.FMLInitializationEvent",
            "net.minecraftforge.fml.common.event.FMLPostInitializationEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent",
            "net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent",
            "net.minecraftforge.fml.event.lifecycle.InterModProcessEvent",
            "net.minecraftforge.event.entity.EntityAttributeCreationEvent",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean =
        Forge1122ProjectMetadata.javaFiles(projectDir).isNotEmpty() ||
            projectDir.resolve("src/main/resources/mcmod.info").isRegularFile()

    override fun analyze(projectDir: Path): PassResult = run(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, apply: Boolean): PassResult {
        val modDir = projectDir.toAbsolutePath().normalize()
        val baseMetadata = Forge1122ProjectMetadata.inspect(modDir, modDir)
        val extraLegacyCoreModIds = sdkContext?.legacyCoreModIdsFor(modDir).orEmpty()
        val metadata = if (extraLegacyCoreModIds.isEmpty()) {
            baseMetadata
        } else {
            baseMetadata.copy(legacyCoreModIds = baseMetadata.legacyCoreModIds + extraLegacyCoreModIds)
        }
        sdkContext?.bindProject(modDir, metadata)
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val portedCandidateIds = sdkContext?.portCandidates
            ?.verifyFor(com.modporter.platforms.PlatformCoordinate("forge", "1.16.5"))
            .orEmpty()
            .flatMap { c ->
                listOfNotNull(
                    c.entry.sourceModule.substringAfter(':').lowercase().takeIf { it.isNotEmpty() },
                    c.entry.coordinate.split(':').getOrNull(1)?.lowercase()?.takeIf { it.isNotEmpty() },
                )
            }
            .toSet()
        val modsToml = modDir.resolve("src/main/resources/META-INF/mods.toml")
        val beforeToml = if (modsToml.isRegularFile()) modsToml.readText() else ""
        val afterToml = renderModsToml(metadata, portedCandidateIds)
        if (beforeToml != afterToml) {
            changes += Change(modsToml, 1, "Generate META-INF/mods.toml for Forge 1.16.5", beforeToml, afterToml, Confidence.HIGH, RULE_MODS_TOML)
            if (apply) {
                Files.createDirectories(modsToml.parent)
                Files.writeString(modsToml, afterToml, UTF_8)
            }
        }

        val packMcmeta = modDir.resolve("src/main/resources/pack.mcmeta")
        val beforePack = if (packMcmeta.isRegularFile()) packMcmeta.readText() else ""
        val afterPack = renderPackMcmeta(beforePack, metadata)
        if (beforePack != afterPack) {
            changes += Change(packMcmeta, 1, "Update pack.mcmeta pack_format to 6 for Minecraft 1.16.5", beforePack, afterPack, Confidence.HIGH, RULE_PACK_MCMETA)
            if (apply) {
                Files.createDirectories(packMcmeta.parent)
                Files.writeString(packMcmeta, afterPack, UTF_8)
            }
        }

        val sourceRoots = Forge1122ProjectMetadata.sourceRoots(modDir)
        val solver = sdkContext?.createSourceSolver(sourceRoots)
        val parserConfig = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        if (solver != null) parserConfig.setSymbolResolver(JavaSymbolSolver(solver))
        StaticJavaParser.setConfiguration(parserConfig)

        val parsedUnits = Forge1122ProjectMetadata.javaFiles(modDir).map { file ->
            val before = file.readText()
            var replacedText = before
            for ((token, value) in metadata.sourceReplacements) {
                if (token in replacedText) replacedText = replacedText.replace(token, value)
            }
            val cu = runCatching { StaticJavaParser.parse(replacedText) }.getOrNull()
            Triple(file, before to replacedText, cu)
        }
        val stringConstants = collectProjectStringConstants(parsedUnits.mapNotNull { it.third })

        for ((file, texts, cu) in parsedUnits) {
            val (before, replacedText) = texts
            var astModified = false
            if (cu != null) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (transformModClass(cu, cls, metadata, stringConstants, errors)) astModified = true
                    if (transformEventBusSubscriber(cu, cls, metadata)) astModified = true
                }
            }
            if (astModified || replacedText != before) {
                val after = if (astModified && cu != null) cu.toString() else replacedText
                if (after != before) {
                    changes += Change(file, 1, "Rewrite @Mod bootstrap and event bus wiring for Forge 1.16.5", before, after, Confidence.HIGH, RULE_MOD_BOOTSTRAP)
                    if (apply) Files.writeString(file, after, UTF_8)
                }
            }
        }

        if (metadata.mainModClassFqn == null && parsedUnits.isNotEmpty() && sourceRoots.isNotEmpty()) {
            val pkgSegmentsList = parsedUnits.mapNotNull { (_, _, cu) ->
                cu?.packageDeclaration?.orElse(null)?.nameAsString?.split('.')?.takeIf { it.isNotEmpty() }
            }
            val commonSegments = if (pkgSegmentsList.isEmpty()) {
                emptyList()
            } else {
                var prefix = pkgSegmentsList.first()
                for (segs in pkgSegmentsList.drop(1)) {
                    var match = 0
                    while (match < prefix.size && match < segs.size && prefix[match] == segs[match]) match++
                    prefix = prefix.take(match)
                    if (prefix.isEmpty()) break
                }
                prefix
            }
            val basePkg = if (commonSegments.size >= 2) commonSegments.joinToString(".") else metadata.group
            val bootstrapPkg = "$basePkg.modporter_bootstrap"
            val bootstrapFile = sourceRoots.first().resolve("${bootstrapPkg.replace('.', '/')}/ModporterLibraryBootstrap.java")
            if (!bootstrapFile.isRegularFile()) {
                val bootstrapCode = """package $bootstrapPkg;
                    |
                    |import net.minecraftforge.fml.common.Mod;
                    |
                    |@Mod("${escapeToml(metadata.modId)}")
                    |public final class ModporterLibraryBootstrap {
                    |    public ModporterLibraryBootstrap() {
                    |    }
                    |}
                    |""".trimMargin()
                changes += Change(bootstrapFile, 1, "Generate @Mod bootstrap class for pure-library Forge 1.16.5 loading", "", bootstrapCode, Confidence.HIGH, RULE_MOD_BOOTSTRAP)
                if (apply) {
                    Files.createDirectories(bootstrapFile.parent)
                    Files.writeString(bootstrapFile, bootstrapCode, UTF_8)
                }
            }
        }

        return PassResult(name, changes, errors)
    }

    private fun transformModClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        metadata: Forge1122ModMetadata,
        stringConstants: Map<String, String>,
        errors: MutableList<String>,
    ): Boolean {
        val modAnn = cls.annotations.firstOrNull { isModAnnotation(it) } ?: return false
        var changed = false

        val idArg = when (modAnn) {
            is NormalAnnotationExpr -> modAnn.pairs.firstOrNull { it.nameAsString == "modid" }?.value?.clone()
                ?: StringLiteralExpr(metadata.modId)
            is SingleMemberAnnotationExpr -> modAnn.memberValue.clone()
            else -> StringLiteralExpr(metadata.modId)
        }
        modAnn.replace(SingleMemberAnnotationExpr(StaticJavaParser.parseName("Mod"), idArg))
        cu.addImport("net.minecraftforge.fml.common.Mod")
        changed = true

        val bootstrapStatements = mutableListOf<String>()
        var instanceFieldName: String? = null
        var proxyClientClass: String? = null
        var proxyServerClass: String? = null
        var proxyFieldName: String? = null
        var proxyFieldType: String? = null

        for (field in cls.fields.toList()) {
            val instAnn = field.annotations.firstOrNull {
                val n = it.nameAsString
                n == "Instance" || n == "Mod.Instance" || n.endsWith(".Mod.Instance")
            }
            if (instAnn != null) {
                field.annotations.remove(instAnn)
                val firstVar = field.variables.firstOrNull()
                instanceFieldName = firstVar?.nameAsString
                val init = firstVar?.initializer?.orElse(null)
                if (init is com.github.javaparser.ast.expr.ObjectCreationExpr && init.type.nameAsString == cls.nameAsString) {
                    firstVar.removeInitializer()
                    if (field.isFinal) {
                        field.removeModifier(Modifier.Keyword.FINAL)
                    }
                }
                changed = true
            }

            val metaAnn = field.annotations.firstOrNull {
                val n = it.nameAsString
                n == "Metadata" || n == "Mod.Metadata" || n.endsWith(".Mod.Metadata")
            }
            if (metaAnn != null) {
                field.annotations.remove(metaAnn)
                changed = true
            }

            val proxyAnn = field.annotations.firstOrNull {
                val n = it.nameAsString
                n == "SidedProxy" || n.endsWith(".SidedProxy")
            }
            if (proxyAnn != null) {
                val pairs = when (proxyAnn) {
                    is NormalAnnotationExpr -> proxyAnn.pairs.associate { it.nameAsString to it.value }
                    else -> emptyMap()
                }
                val resolvedClient = resolveClassExpr(cu, cls, pairs["clientSide"], stringConstants)
                val resolvedServer = resolveClassExpr(cu, cls, pairs["serverSide"], stringConstants)
                if (resolvedClient != null && resolvedServer != null) {
                    proxyClientClass = resolvedClient
                    proxyServerClass = resolvedServer
                    proxyFieldName = field.variables.firstOrNull()?.nameAsString
                    proxyFieldType = field.commonType.asString()
                    field.annotations.remove(proxyAnn)
                    changed = true
                } else {
                    errors += "${cls.nameAsString}: could not resolve @SidedProxy clientSide=${pairs["clientSide"]} serverSide=${pairs["serverSide"]}"
                }
            }
        }

        if (instanceFieldName != null) {
            bootstrapStatements += "$instanceFieldName = this;"
        }
        if (proxyFieldName != null && proxyClientClass != null && proxyServerClass != null) {
            val clientCreatorName = "ModporterClientProxyCreator"
            val serverCreatorName = "ModporterServerProxyCreator"
            val pType = proxyFieldType ?: "Object"
            fun ensureCreatorClass(holderName: String, implClass: String) {
                if (cls.members.none { it is ClassOrInterfaceDeclaration && it.nameAsString == holderName }) {
                    val decl = StaticJavaParser.parseBodyDeclaration(
                        """
                        private static final class $holderName {
                            static java.util.function.Supplier<$pType> supplier() {
                                return () -> new $implClass();
                            }
                        }
                        """.trimIndent()
                    )
                    cls.addMember(decl)
                }
            }
            ensureCreatorClass(clientCreatorName, proxyClientClass)
            ensureCreatorClass(serverCreatorName, proxyServerClass)
            bootstrapStatements += "$proxyFieldName = net.minecraftforge.fml.DistExecutor.unsafeRunForDist(() -> $clientCreatorName.supplier(), () -> $serverCreatorName.supplier());"
        }

        val commonMethods = mutableListOf<Triple<String, String?, String?>>()
        val clientMethods = mutableListOf<Pair<String, String?>>()
        val serverMethods = mutableListOf<Pair<String, String?>>()
        var needsLog4jImport = false

        for (method in cls.methods.toList()) {
            val ehAnn = method.annotations.firstOrNull {
                val n = it.nameAsString
                n == "EventHandler" || n == "Mod.EventHandler" || n.endsWith(".Mod.EventHandler")
            } ?: continue
            val distGuard = method.annotations.firstOrNull {
                val n = it.nameAsString
                n == "SideOnly" || n.endsWith(".SideOnly") || n == "OnlyIn" || n.endsWith(".OnlyIn")
            }?.toString()?.let { txt ->
                when {
                    "CLIENT" in txt -> "net.minecraftforge.api.distmarker.Dist.CLIENT"
                    "SERVER" in txt -> "net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER"
                    else -> null
                }
            }
            method.annotations.remove(ehAnn)
            changed = true
            val param = method.parameters.firstOrNull() ?: continue
            val pType = param.typeAsString.substringAfterLast('.')
            val pName = param.nameAsString
            val hasOverload = cls.methods.count { it.nameAsString == method.nameAsString } > 1
            val useLambda = method.isStatic || hasOverload
            val targetReceiver = if (method.isStatic) cls.nameAsString else "this"
            fun listenerExprFor(evtFqn: String): String =
                if (useLambda) "($evtFqn modporterEvt) -> $targetReceiver.${method.nameAsString}(modporterEvt)" else "this::${method.nameAsString}"
            when (pType) {
                "FMLPreInitializationEvent", "FMLInitializationEvent", "FMLPostInitializationEvent" -> {
                    if (methodReferencesLoggerFromEvent(method, pName)) {
                        replaceEventLogCalls(method, pName, cls.nameAsString)
                        needsLog4jImport = true
                    }
                    replaceSideCheckInMethod(method, pName)
                    replaceModStateInMethod(method, pName, pType)
                    if (pType == "FMLPreInitializationEvent") {
                        val regPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
                        deferRegistryDependentEventBusRegistrations(method, regPkg)
                    }
                    // Listener priority orders a single mod bus, not different mods' parallel
                    // setup queues. A required predecessor must finish its pre-init work first.
                    val requiresOrdering = metadata.dependencies.any { it.mandatory && it.ordering == "AFTER" }
                    // Item renderers can consume tile renderers during post-init.
                    // Client setup must have drained its render-thread queue by then.
                    val usesClientRegistry = "net.minecraftforge.fml.client.registry.clientregistry" in metadata.importedFqns
                    val barrier = when {
                        requiresOrdering && pType == "FMLInitializationEvent" -> "InterModEnqueueEvent"
                        (requiresOrdering || usesClientRegistry) && pType == "FMLPostInitializationEvent" -> "InterModProcessEvent"
                        else -> null
                    }
                    val pending = "modporterPending_" + method.nameAsString + "_" + pType
                    val defer = barrier != null && !hasOverload && cls.fields.none { it.variables.any { v -> v.nameAsString == pending } }
                    wrapParallelLifecycleMethodWithEnqueueWork(method, pName, pType, pending.takeIf { defer })
                    if (defer && method.body.orElse(null)?.toString()?.contains("$pending = modporterLifecycleTask") == true) {
                        val qualifier = if (method.isStatic) "static " else ""
                        cls.addMember(StaticJavaParser.parseBodyDeclaration("private ${qualifier}volatile Runnable $pending;"))
                        val eventType = "net.minecraftforge.fml.event.lifecycle.$barrier"
                        val later = "($eventType modporterEvent) -> { Runnable task = $targetReceiver.$pending; " +
                            "$targetReceiver.$pending = null; if (task != null) modporterEvent.enqueueWork(task); }"
                        commonMethods += Triple(later, distGuard, null)
                    }
                    val evtFqn = "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent"
                    param.setType(evtFqn)
                    cu.addImport(evtFqn)
                    val priority = when (pType) {
                        "FMLInitializationEvent" -> "LOW"
                        "FMLPostInitializationEvent" -> "LOWEST"
                        else -> null
                    }
                    commonMethods += Triple(listenerExprFor(evtFqn), distGuard, priority)
                }
                "FMLServerAboutToStartEvent" -> {
                    val evtFqn = "net.minecraftforge.fml.event.server.FMLServerAboutToStartEvent"
                    param.setType(evtFqn)
                    cu.addImport(evtFqn)
                    serverMethods += listenerExprFor(evtFqn) to distGuard
                }
                "FMLServerStartingEvent" -> {
                    val evtFqn = "net.minecraftforge.fml.event.server.FMLServerStartingEvent"
                    param.setType(evtFqn)
                    cu.addImport(evtFqn)
                    serverMethods += listenerExprFor(evtFqn) to distGuard
                }
                "FMLServerStartedEvent" -> {
                    val evtFqn = "net.minecraftforge.fml.event.server.FMLServerStartedEvent"
                    param.setType(evtFqn)
                    cu.addImport(evtFqn)
                    serverMethods += listenerExprFor(evtFqn) to distGuard
                }
                "FMLServerStoppingEvent" -> {
                    val evtFqn = "net.minecraftforge.fml.event.server.FMLServerStoppingEvent"
                    param.setType(evtFqn)
                    cu.addImport(evtFqn)
                    serverMethods += listenerExprFor(evtFqn) to distGuard
                }
                "FMLServerStoppedEvent" -> {
                    val evtFqn = "net.minecraftforge.fml.event.server.FMLServerStoppedEvent"
                    param.setType(evtFqn)
                    cu.addImport(evtFqn)
                    serverMethods += listenerExprFor(evtFqn) to distGuard
                }
                "FMLLoadCompleteEvent" -> {
                    wrapParallelLifecycleMethodWithEnqueueWork(method, pName, pType)
                    val evtFqn = "net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent"
                    param.setType(evtFqn)
                    cu.addImport(evtFqn)
                    commonMethods += Triple(listenerExprFor(evtFqn), distGuard, null)
                }
                "IMCEvent" -> {
                    val localCompatPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
                    val compatPkg = sdkContext?.bridgePackage("ModporterLegacyWorldCompat", localCompatPkg) ?: localCompatPkg
                    val evtFqn = "net.minecraftforge.fml.event.lifecycle.InterModProcessEvent"
                    val listener = "($evtFqn modporterEvt) -> modporterEvt.enqueueWork(() -> $targetReceiver.${method.nameAsString}($compatPkg.ModporterLegacyWorldCompat.FMLInterModComms.IMCEvent.fromEvent(modporterEvt)))"
                    commonMethods += Triple(listener, distGuard, null)
                }
            }
        }

        // Also upgrade non-@EventHandler helper methods inside @Mod classes that accept legacy FML lifecycle events
        for (method in cls.methods) {
            for (param in method.parameters) {
                val pType = param.typeAsString.substringAfterLast('.')
                val pName = param.nameAsString
                if (pType in setOf("FMLPreInitializationEvent", "FMLInitializationEvent", "FMLPostInitializationEvent")) {
                    if (methodReferencesLoggerFromEvent(method, pName)) {
                        replaceEventLogCalls(method, pName, cls.nameAsString)
                        needsLog4jImport = true
                    }
                    replaceSideCheckInMethod(method, pName)
                    replaceModStateInMethod(method, pName, pType)
                    param.setType("net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent")
                    cu.addImport("net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent")
                    changed = true
                }
            }
        }

        if (commonMethods.isNotEmpty()) {
            bootstrapStatements += "net.minecraftforge.eventbus.api.IEventBus modEventBus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();"
            for ((listenerExpr, distGuard, priority) in commonMethods) {
                val addCall = if (priority != null) {
                    "modEventBus.addListener(net.minecraftforge.eventbus.api.EventPriority.$priority, $listenerExpr);"
                } else {
                    "modEventBus.addListener($listenerExpr);"
                }
                bootstrapStatements += if (distGuard != null) {
                    "if (net.minecraftforge.fml.loading.FMLEnvironment.dist == $distGuard) { $addCall }"
                } else {
                    addCall
                }
            }
        }
        if (clientMethods.isNotEmpty()) {
            if (commonMethods.isEmpty()) {
                bootstrapStatements += "net.minecraftforge.eventbus.api.IEventBus modEventBus = net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus();"
            }
            for ((listenerExpr, distGuard) in clientMethods) {
                bootstrapStatements += if (distGuard != null) {
                    "if (net.minecraftforge.fml.loading.FMLEnvironment.dist == $distGuard) { modEventBus.addListener($listenerExpr); }"
                } else {
                    "modEventBus.addListener($listenerExpr);"
                }
            }
        }
        for ((listenerExpr, distGuard) in serverMethods) {
            bootstrapStatements += if (distGuard != null) {
                "if (net.minecraftforge.fml.loading.FMLEnvironment.dist == $distGuard) { net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener($listenerExpr); }"
            } else {
                "net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener($listenerExpr);"
            }
        }

        if (needsLog4jImport) {
            cu.addImport("org.apache.logging.log4j.LogManager")
        }

        if (bootstrapStatements.isNotEmpty()) {
            val ctor = cls.constructors.firstOrNull { it.parameters.isEmpty() } ?: cls.addConstructor(Modifier.Keyword.PUBLIC)
            val body = ctor.body
            for (stmtText in bootstrapStatements) {
                val stmt = StaticJavaParser.parseStatement(stmtText)
                if (body.statements.none { it.toString() == stmt.toString() }) {
                    body.addStatement(stmt)
                }
            }
            changed = true
        }

        // Remove stale 1.12 FML lifecycle / annotation imports from this CU
        val stalePrefixes = listOf(
            "net.minecraftforge.fml.common.Mod.EventHandler",
            "net.minecraftforge.fml.common.Mod.Instance",
            "net.minecraftforge.fml.common.Mod.Metadata",
            "net.minecraftforge.fml.common.SidedProxy",
            "net.minecraftforge.fml.common.event.FMLPreInitializationEvent",
            "net.minecraftforge.fml.common.event.FMLInitializationEvent",
            "net.minecraftforge.fml.common.event.FMLPostInitializationEvent",
            "net.minecraftforge.fml.common.event.FMLServerAboutToStartEvent",
            "net.minecraftforge.fml.common.event.FMLServerStartingEvent",
            "net.minecraftforge.fml.common.event.FMLServerStartedEvent",
            "net.minecraftforge.fml.common.event.FMLServerStoppingEvent",
            "net.minecraftforge.fml.common.event.FMLServerStoppedEvent",
            "net.minecraftforge.fml.common.event.FMLLoadCompleteEvent",
        )
        cu.imports.removeIf { imp -> imp.nameAsString in stalePrefixes }

        return changed
    }

    private fun deferRegistryDependentEventBusRegistrations(method: MethodDeclaration, helperPkg: String) {
        val mutatedLocals = HashSet<String>()
        for (assign in method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
            val t = assign.target
            if (t is NameExpr) mutatedLocals += t.nameAsString
        }
        for (unary in method.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java)) {
            val e = unary.expression
            if (e is NameExpr && unary.operator in setOf(
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_INCREMENT,
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_DECREMENT,
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_INCREMENT,
                    com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_DECREMENT,
                )
            ) {
                mutatedLocals += e.nameAsString
            }
        }
        for (stmt in method.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
            val mc = stmt.expression as? MethodCallExpr ?: continue
            if (mc.nameAsString != "register" || mc.arguments.size != 1) continue
            if (!mc.scope.map { it.toString().endsWith("MinecraftForge.EVENT_BUS") }.orElse(false)) continue
            val arg = mc.getArgument(0) as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: continue
            val touchesRegistryOrFluid = arg.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any {
                it.type.nameAsString in setOf("ItemStack", "FluidStack")
            } || arg.findAll(MethodCallExpr::class.java).any {
                it.scope.map { s -> s.toString().substringAfterLast('.') == "FluidUtil" }.orElse(false)
            }
            if (!touchesRegistryOrFluid) continue
            if (arg.findAll(NameExpr::class.java).any { it.nameAsString in mutatedLocals }) continue
            stmt.replace(StaticJavaParser.parseStatement("$helperPkg.ModporterModBusRegistrations.runWhenRegistriesReady(() -> $mc);"))
        }
    }

    private fun isModBusEventParam(p: com.github.javaparser.ast.body.Parameter): Boolean {
        val typeName = (runCatching { p.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: p.typeAsString)
            .substringBefore('<')
            .trim()
        return modBusEventFqns.any { modEvt ->
            val simple = modEvt.substringAfterLast('.')
            typeName == modEvt || typeName.startsWith("$modEvt.") || typeName == simple || typeName.startsWith("$simple.")
        }
    }

    private fun transformEventBusSubscriber(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        metadata: Forge1122ModMetadata,
    ): Boolean {
        if (cls.nameAsString == "ModporterModBusSubscriber") return false
        val ann = cls.annotations.firstOrNull {
            val n = it.nameAsString
            n == "EventBusSubscriber" || n == "Mod.EventBusSubscriber" || n.endsWith(".Mod.EventBusSubscriber")
        } ?: return false

        if (!cls.isPublic) {
            val wasStatic = cls.isStatic
            cls.removeModifier(Modifier.Keyword.PRIVATE, Modifier.Keyword.PROTECTED, Modifier.Keyword.STATIC)
            cls.addModifier(Modifier.Keyword.PUBLIC)
            if (wasStatic) cls.addModifier(Modifier.Keyword.STATIC)
        }

        val subscribeMethods = cls.methods.filter { method ->
            method.annotations.any { it.nameAsString.endsWith("SubscribeEvent") } && method.parameters.isNotEmpty()
        }
        val modBusMethods = subscribeMethods.filter { isModBusEventParam(it.parameters.first()) }
        val forgeBusMethods = subscribeMethods.filterNot { isModBusEventParam(it.parameters.first()) }
        val isMixedBus = modBusMethods.isNotEmpty() && forgeBusMethods.isNotEmpty()
        val isModBus = modBusMethods.isNotEmpty() && forgeBusMethods.isEmpty()

        val pairs = NodeList<MemberValuePair>()
        val existingPairs = when (ann) {
            is NormalAnnotationExpr -> ann.pairs.associate { it.nameAsString to it.value }
            is SingleMemberAnnotationExpr -> if (ann.memberValue.isStringLiteralExpr) {
                mapOf("modid" to ann.memberValue)
            } else {
                mapOf("value" to ann.memberValue)
            }
            else -> emptyMap()
        }
        val modIdVal = existingPairs["modid"]?.clone() ?: StringLiteralExpr(metadata.modId)
        pairs.add(MemberValuePair("modid", modIdVal))
        val distExpr = existingPairs["value"]?.let { updateSideToDistExpr(it.clone()) }
        if (distExpr != null) {
            pairs.add(MemberValuePair("value", distExpr.clone()))
        }
        if (isModBus) {
            pairs.add(MemberValuePair("bus", StaticJavaParser.parseExpression("net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD")))
        }
        ann.replace(NormalAnnotationExpr(ann.name.clone(), pairs))

        if (isMixedBus) {
            val holder = ClassOrInterfaceDeclaration(
                NodeList(Modifier.publicModifier(), Modifier.staticModifier(), Modifier.finalModifier()),
                false,
                "ModporterModBusSubscriber",
            )
            val holderPairs = NodeList<MemberValuePair>(
                MemberValuePair("modid", modIdVal.clone()),
            )
            if (distExpr != null) {
                holderPairs.add(MemberValuePair("value", distExpr.clone()))
            }
            holderPairs.add(MemberValuePair("bus", StaticJavaParser.parseExpression("net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.MOD")))
            holder.addAnnotation(
                NormalAnnotationExpr(
                    StaticJavaParser.parseName("net.minecraftforge.fml.common.Mod.EventBusSubscriber"),
                    holderPairs,
                )
            )
            val usedForwardNames = HashSet<String>()
            for (method in modBusMethods) {
                val subAnns = method.annotations.filter { it.nameAsString.endsWith("SubscribeEvent") }.map { it.clone() }
                val distAnns = method.annotations.filter {
                    val n = it.nameAsString
                    n == "OnlyIn" || n.endsWith(".OnlyIn") || n == "SideOnly" || n.endsWith(".SideOnly")
                }.map { it.clone() }
                var fwdName = method.nameAsString
                var suffix = 1
                while (!usedForwardNames.add(fwdName)) {
                    fwdName = "${method.nameAsString}_$suffix"
                    suffix++
                }
                val fwdMethod = holder.addMethod(fwdName, Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                subAnns.forEach { fwdMethod.addAnnotation(it) }
                distAnns.forEach { fwdMethod.addAnnotation(it) }
                val param = method.parameters.first()
                fwdMethod.addParameter(param.type.clone(), "event")
                fwdMethod.setBody(StaticJavaParser.parseBlock("{ ${cls.nameAsString}.${method.nameAsString}(event); }"))
                method.annotations.removeIf { it.nameAsString.endsWith("SubscribeEvent") }
            }
            cls.addMember(holder)
        }

        val hasOtherSideRefs = cu.types.any { "Side" in it.toString() }
        if (!hasOtherSideRefs) {
            cu.imports.removeIf { it.nameAsString == "net.minecraftforge.fml.relauncher.Side" }
        }
        if (existingPairs.containsKey("value")) cu.addImport("net.minecraftforge.api.distmarker.Dist")
        return true
    }

    private fun updateSideToDistExpr(expr: Expression): Expression {
        val s = expr.toString()
            .replace("Side.CLIENT", "Dist.CLIENT")
            .replace("Side.SERVER", "Dist.DEDICATED_SERVER")
            .replace("net.minecraftforge.fml.relauncher.", "net.minecraftforge.api.distmarker.")
        return runCatching { StaticJavaParser.parseExpression<Expression>(s) }.getOrDefault(expr)
    }

    private fun isModAnnotation(ann: AnnotationExpr): Boolean {
        val n = ann.nameAsString
        if (n == "Mod.EventBusSubscriber" || n.endsWith(".Mod.EventBusSubscriber")) return false
        return n == "Mod" || n == "net.minecraftforge.fml.common.Mod"
    }

    private data class RawStringConstant(
        val cu: CompilationUnit,
        val cls: ClassOrInterfaceDeclaration,
        val expr: Expression,
    )

    private fun enclosingClassFqn(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration): String {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val parts = mutableListOf(cls.nameAsString)
        var cur: com.github.javaparser.ast.Node? = cls.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) parts.add(0, cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        val nested = parts.joinToString(".")
        return if (pkg.isEmpty()) nested else "$pkg.$nested"
    }

    private fun collectProjectStringConstants(units: List<CompilationUnit>): Map<String, String> {
        val raw = LinkedHashMap<String, RawStringConstant>()
        val simpleChainCounts = HashMap<String, Int>()
        val simpleChainToFqn = LinkedHashMap<String, String>()
        for (cu in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = enclosingClassFqn(cu, cls)
                val chain = if (pkg.isEmpty()) fqn else fqn.removePrefix("$pkg.")
                for (field in cls.fields) {
                    if (!(cls.isInterface || (field.isStatic && field.isFinal))) continue
                    val fType = field.commonType.asString()
                    if (fType != "String" && fType != "java.lang.String") continue
                    for (v in field.variables) {
                        val init = v.initializer.orElse(null) ?: continue
                        val constFqn = "$fqn.${v.nameAsString}"
                        raw[constFqn] = RawStringConstant(cu, cls, init)
                        val chainKey = "$chain.${v.nameAsString}"
                        simpleChainCounts[chainKey] = (simpleChainCounts[chainKey] ?: 0) + 1
                        simpleChainToFqn[chainKey] = constFqn
                        if (chain != cls.nameAsString) {
                            val shortKey = "${cls.nameAsString}.${v.nameAsString}"
                            simpleChainCounts[shortKey] = (simpleChainCounts[shortKey] ?: 0) + 1
                            simpleChainToFqn[shortKey] = constFqn
                        }
                    }
                }
            }
        }
        val resolved = LinkedHashMap<String, String>()
        for (pass in 1..4) {
            var progressed = false
            for ((fqnKey, entry) in raw) {
                if (fqnKey in resolved) continue
                val value = resolveClassExpr(entry.cu, entry.cls, entry.expr, resolved) ?: continue
                resolved[fqnKey] = value
                progressed = true
            }
            for ((chainKey, count) in simpleChainCounts) {
                if (count == 1) {
                    val fullFqn = simpleChainToFqn[chainKey] ?: continue
                    val value = resolved[fullFqn] ?: continue
                    resolved.putIfAbsent(chainKey, value)
                }
            }
            if (!progressed) break
        }
        return resolved
    }

    private fun resolveClassExpr(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        expr: Expression?,
        stringConstants: Map<String, String>,
        depth: Int = 0,
    ): String? {
        if (expr == null || depth > 8) return null
        return when (expr) {
            is StringLiteralExpr -> expr.asString()
            is EnclosedExpr -> resolveClassExpr(cu, cls, expr.inner, stringConstants, depth + 1)
            is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.PLUS) {
                val left = resolveClassExpr(cu, cls, expr.left, stringConstants, depth + 1) ?: return null
                val right = resolveClassExpr(cu, cls, expr.right, stringConstants, depth + 1) ?: return null
                left + right
            } else {
                null
            }
            is NameExpr -> {
                val name = expr.nameAsString
                var cur: ClassOrInterfaceDeclaration? = cls
                while (cur != null) {
                    val curCls = cur
                    val encFqn = enclosingClassFqn(cu, curCls)
                    stringConstants["$encFqn.$name"]?.let { return it }
                    val localInit = curCls.fields
                        .filter { curCls.isInterface || (it.isStatic && it.isFinal) }
                        .flatMap { it.variables }
                        .firstOrNull { it.nameAsString == name }
                        ?.initializer?.orElse(null)
                    if (localInit != null) {
                        resolveClassExpr(cu, curCls, localInit, stringConstants, depth + 1)?.let { return it }
                    }
                    cur = curCls.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                }
                for (imp in cu.imports) {
                    if (!imp.isStatic) continue
                    val impName = imp.nameAsString
                    if (!imp.isAsterisk && impName.endsWith(".$name")) {
                        stringConstants[impName]?.let { return it }
                    } else if (imp.isAsterisk) {
                        stringConstants["$impName.$name"]?.let { return it }
                    }
                }
                null
            }
            is FieldAccessExpr -> {
                val full = "${expr.scope}.${expr.nameAsString}"
                stringConstants[full]?.let { return it }
                val scopeStr = expr.scope.toString()
                val fieldName = expr.nameAsString
                var cur: ClassOrInterfaceDeclaration? = cls
                while (cur != null) {
                    val curCls = cur
                    if (scopeStr == curCls.nameAsString) {
                        val encFqn = enclosingClassFqn(cu, curCls)
                        stringConstants["$encFqn.$fieldName"]?.let { return it }
                        val localInit = curCls.fields
                            .filter { curCls.isInterface || (it.isStatic && it.isFinal) }
                            .flatMap { it.variables }
                            .firstOrNull { it.nameAsString == fieldName }
                            ?.initializer?.orElse(null)
                        if (localInit != null) {
                            resolveClassExpr(cu, curCls, localInit, stringConstants, depth + 1)?.let { return it }
                        }
                    }
                    cur = curCls.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                }
                val head = scopeStr.substringBefore('.')
                for (imp in cu.imports) {
                    if (imp.isStatic) continue
                    val impName = imp.nameAsString
                    if (!imp.isAsterisk && impName.substringAfterLast('.') == head) {
                        val suffix = if (scopeStr == head) "" else ".${scopeStr.removePrefix("$head.")}"
                        stringConstants["$impName$suffix.$fieldName"]?.let { return it }
                    } else if (imp.isAsterisk) {
                        stringConstants["$impName.$full"]?.let { return it }
                    }
                }
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                if (pkg.isNotEmpty()) {
                    stringConstants["$pkg.$full"]?.let { return it }
                }
                null
            }
            else -> null
        }
    }

    private fun wrapParallelLifecycleMethodWithEnqueueWork(
        method: MethodDeclaration,
        paramName: String,
        legacyEventType: String,
        pending: String? = null,
    ) {
        if (!method.type.isVoidType) return
        val body = method.body.orElse(null) ?: return
        if (body.statements.isEmpty()) return
        if ("enqueueWork(" in body.toString()) return
        val paramReassigned = method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any {
            (it.target as? NameExpr)?.nameAsString == paramName
        }
        if (paramReassigned) return

        val loaderPhase = when (legacyEventType) {
            "FMLPreInitializationEvent" -> "PREINITIALIZATION"
            "FMLInitializationEvent" -> "INITIALIZATION"
            "FMLPostInitializationEvent" -> "POSTINITIALIZATION"
            else -> "AVAILABLE"
        }

        val taskBody = BlockStmt()
        for (stmt in body.statements) {
            taskBody.addStatement(stmt.clone())
        }
        val guardedBody = if (method.thrownExceptions.isNotEmpty()) {
            val innerTry = com.github.javaparser.ast.stmt.TryStmt()
            innerTry.tryBlock = taskBody
            val catchParam = com.github.javaparser.ast.body.Parameter(
                StaticJavaParser.parseType("Exception"),
                "modporterLifecycleEx",
            )
            val throwStmt = StaticJavaParser.parseStatement("throw new RuntimeException(modporterLifecycleEx);")
            innerTry.catchClauses = NodeList(
                com.github.javaparser.ast.stmt.CatchClause(catchParam, BlockStmt(NodeList(throwStmt)))
            )
            BlockStmt(NodeList(innerTry))
        } else {
            taskBody
        }

        val failLoudCatch = com.github.javaparser.ast.stmt.CatchClause(
            com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("Throwable"), "modporterLifecycleErr"),
            StaticJavaParser.parseBlock(
                """{
                org.apache.logging.log4j.LogManager.getLogger().error("Modporter lifecycle phase $loaderPhase failed", modporterLifecycleErr);
                if (modporterLifecycleErr instanceof RuntimeException) throw (RuntimeException) modporterLifecycleErr;
                if (modporterLifecycleErr instanceof Error) throw (Error) modporterLifecycleErr;
                throw new RuntimeException(modporterLifecycleErr);
                }""".trimIndent()
            )
        )
        val failLoudTry = com.github.javaparser.ast.stmt.TryStmt()
        failLoudTry.tryBlock = guardedBody
        failLoudTry.catchClauses = NodeList(failLoudCatch)

        val stateTry = com.github.javaparser.ast.stmt.TryStmt()
        stateTry.tryBlock = BlockStmt(NodeList(failLoudTry))
        stateTry.setFinallyBlock(
            StaticJavaParser.parseBlock(
                """{
                if (modporterSwitchedContainer) {
                    net.minecraftforge.fml.ModLoadingContext.get().setActiveContainer(modporterPrevContainer, modporterPrevExt);
                }
                if (modporterPrevLoaderState != null) {
                    System.setProperty("modporter.1165.loaderState", modporterPrevLoaderState);
                } else {
                    System.clearProperty("modporter.1165.loaderState");
                }
                }""".trimIndent()
            )
        )

        val lambdaBody = BlockStmt()
        lambdaBody.addStatement(StaticJavaParser.parseStatement("""String modporterPrevLoaderState = System.getProperty("modporter.1165.loaderState");"""))
        lambdaBody.addStatement(StaticJavaParser.parseStatement("net.minecraftforge.fml.ModContainer modporterPrevContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();"))
        lambdaBody.addStatement(StaticJavaParser.parseStatement("Object modporterPrevExt = net.minecraftforge.fml.ModLoadingContext.get().extension();"))
        lambdaBody.addStatement(StaticJavaParser.parseStatement("""System.setProperty("modporter.1165.loaderState", "$loaderPhase");"""))
        lambdaBody.addStatement(StaticJavaParser.parseStatement("boolean modporterSwitchedContainer = modporterActiveContainer != null && modporterActiveContainer != modporterPrevContainer;"))
        lambdaBody.addStatement(StaticJavaParser.parseStatement("if (modporterSwitchedContainer) { net.minecraftforge.fml.ModLoadingContext.get().setActiveContainer(modporterActiveContainer, modporterActiveExt); }"))
        lambdaBody.addStatement(stateTry)

        val lambda = com.github.javaparser.ast.expr.LambdaExpr(
            NodeList(),
            lambdaBody,
            true,
        )
        val taskVar = com.github.javaparser.ast.expr.VariableDeclarationExpr(
            com.github.javaparser.ast.body.VariableDeclarator(
                StaticJavaParser.parseType("Runnable"),
                "modporterLifecycleTask",
                lambda,
            )
        )
        val wrapped = BlockStmt()
        wrapped.addStatement(StaticJavaParser.parseStatement("final net.minecraftforge.fml.ModContainer modporterActiveContainer = net.minecraftforge.fml.ModLoadingContext.get().getActiveContainer();"))
        wrapped.addStatement(StaticJavaParser.parseStatement("final Object modporterActiveExt = net.minecraftforge.fml.ModLoadingContext.get().extension();"))
        wrapped.addStatement(com.github.javaparser.ast.stmt.ExpressionStmt(taskVar))
        wrapped.addStatement(
            StaticJavaParser.parseStatement(
                if (pending != null) "if ($paramName != null) { $pending = modporterLifecycleTask; } else { modporterLifecycleTask.run(); }"
                else "if ($paramName != null) { $paramName.enqueueWork(modporterLifecycleTask); } else { modporterLifecycleTask.run(); }"
            )
        )
        method.setBody(wrapped)
    }

    private fun methodReferencesLoggerFromEvent(method: MethodDeclaration, paramName: String): Boolean =
        method.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "getModLog" && it.scope.orElse(null)?.toString() == paramName
        }

    private fun replaceEventLogCalls(method: MethodDeclaration, paramName: String, clsName: String) {
        method.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getModLog" && it.scope.orElse(null)?.toString() == paramName
        }.forEach { call ->
            call.replace(StaticJavaParser.parseExpression("LogManager.getLogger($clsName.class)"))
        }
    }

    private fun replaceSideCheckInMethod(method: MethodDeclaration, paramName: String) {
        method.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getSide" && it.scope.orElse(null)?.toString() == paramName
        }.forEach { call ->
            call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.loading.FMLEnvironment.dist"))
        }
    }

    private fun replaceModStateInMethod(method: MethodDeclaration, paramName: String, pType: String) {
        val stateConst = when (pType) {
            "FMLPreInitializationEvent" -> "PREINITIALIZED"
            "FMLInitializationEvent" -> "INITIALIZED"
            else -> "POSTINITIALIZED"
        }
        method.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "getModState" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == paramName
        }.forEach { call ->
            call.replace(StaticJavaParser.parseExpression("net.minecraftforge.fml.common.LoaderState.ModState.$stateConst"))
        }
    }

    private fun renderModsToml(
        m: Forge1122ModMetadata,
        portedCandidateIds: Set<String> = emptySet(),
    ): String = buildString {
        appendLine("modLoader=\"javafml\"")
        appendLine("loaderVersion=\"[36,)\"")
        appendLine("license=\"${escapeToml(m.license)}\"")
        appendLine()
        appendLine("[[mods]]")
        appendLine("modId=\"${escapeToml(m.modId)}\"")
        appendLine("version=\"${escapeToml(m.version)}\"")
        appendLine("displayName=\"${escapeToml(m.name)}\"")
        if (m.url.isNotBlank()) appendLine("displayURL=\"${escapeToml(m.url)}\"")
        if (m.logoFile.isNotBlank()) appendLine("logoFile=\"${escapeToml(m.logoFile)}\"")
        if (m.credits.isNotBlank()) appendLine("credits=\"${escapeToml(m.credits)}\"")
        if (m.authors.isNotEmpty()) appendLine("authors=\"${escapeToml(m.authors.joinToString(", "))}\"")
        appendLine("description='''${m.description.replace("'''", "\"\"\"")}'''")
        appendLine()
        appendLine("[[dependencies.${m.modId}]]")
        appendLine("modId=\"forge\"")
        appendLine("mandatory=true")
        appendLine("versionRange=\"[36,)\"")
        appendLine("ordering=\"NONE\"")
        appendLine("side=\"BOTH\"")
        appendLine()
        appendLine("[[dependencies.${m.modId}]]")
        appendLine("modId=\"minecraft\"")
        appendLine("mandatory=true")
        appendLine("versionRange=\"[1.16.5,1.17)\"")
        appendLine("ordering=\"NONE\"")
        appendLine("side=\"BOTH\"")
        for (dep in m.dependencies) {
            val effectiveMandatory = dep.mandatory && !(dep.modId in m.legacyCoreModIds && dep.modId !in portedCandidateIds)
            appendLine()
            appendLine("[[dependencies.${m.modId}]]")
            appendLine("modId=\"${escapeToml(dep.modId)}\"")
            appendLine("mandatory=$effectiveMandatory")
            appendLine("versionRange=\"${escapeToml(dep.versionRange)}\"")
            appendLine("ordering=\"${dep.ordering}\"")
            appendLine("side=\"BOTH\"")
        }
    }

    private fun renderPackMcmeta(before: String, m: Forge1122ModMetadata): String {
        val parsed = runCatching { Json.parseToJsonElement(before).jsonObject }.getOrNull()
        val packObj = parsed?.get("pack")?.let { it as? JsonObject }
        val desc = packObj?.get("description")?.toString()?.trim('"') ?: "${m.name} resources"
        val updated = buildJsonObject {
            put("pack", buildJsonObject {
                put("description", desc)
                put("pack_format", 6)
            })
        }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), updated) + "\n"
    }

    private fun escapeToml(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "\\n")
}
