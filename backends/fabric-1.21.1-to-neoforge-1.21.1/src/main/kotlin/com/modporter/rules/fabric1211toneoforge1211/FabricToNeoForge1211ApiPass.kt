package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Cross-loader Fabric API 1.21.1 -> NeoForge 1.21.1 API pass.
 * Handles:
 * - Entrypoints: ModInitializer / ClientModInitializer / DedicatedServerModInitializer -> @Mod / Dist checks
 * - FabricLoader.getInstance().isModLoaded(id) -> ModList.get().isLoaded(id)
 * - FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT -> FMLEnvironment.dist == Dist.CLIENT
 * - Explicit refusals for unsupported Fabric-only APIs with no provable lossless NeoForge equivalent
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
        "f2n.1211.api.fabric-loader-is-mod-loaded",
        "f2n.1211.api.fabric-loader-env-type",
        "f2n.1211.api.fabric-loader-config-dir",
        "f2n.1211.api.refusal-unsupported-api",
        "f2n.1211.api.refusal-access-widener",
    )

    companion object {
        private val UNSUPPORTED_FABRIC_IMPORTS = listOf(
            "net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents" to "WorldRenderEvents has no direct 1:1 lossless NeoForge event contract",
            "net.fabricmc.fabric.api.renderer.v1." to "Fabric Renderer API (FRAPI) has no direct lossless NeoForge 1.21.1 equivalent",
            "net.fabricmc.fabric.api.transfer.v1." to "Fabric Transfer API requires explicit NeoForge capability migration",
            "net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder" to "Legacy FabricEntityTypeBuilder is deprecated/unsupported; migrate explicitly to EntityType.Builder",
            "net.fabricmc.loader.impl." to "Fabric Loader internals are not portable to NeoForge",
            "net.fabricmc.accesswidener." to "Access wideners require explicit NeoForge access transformer conversion",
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
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        val modId = info.metadata?.id

        // Refuse access wideners explicitly if declared in fabric.mod.json
        val aw = info.metadata?.accessWidener
        if (!aw.isNullOrBlank()) {
            refusals.add(
                RuleRefusal(
                    "f2n.1211.api.refusal-access-widener",
                    info.fabricModJson ?: root.resolve("src/main/resources/fabric.mod.json"),
                    1,
                    "Access widener '$aw' has no automatic lossless NeoForge access transformer mapping; explicit refusal."
                )
            )
        }

        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        val mainEpSet = info.metadata?.mainEntrypoints?.toSet().orEmpty()
        val clientEpSet = info.metadata?.clientEntrypoints?.toSet().orEmpty()
        val serverEpSet = info.metadata?.serverEntrypoints?.toSet().orEmpty()

        for (javaFile in info.allJavaFiles) {
            val orig = javaFile.readText(UTF_8)
            val parseRes = parser.parse(orig)
            val cu = parseRes.result.orElse(null) ?: continue

            var modified = false

            // 1. Refuse unsupported Fabric-only imports explicitly
            for (imp in cu.imports) {
                val impName = imp.nameAsString
                for ((prefix, reason) in UNSUPPORTED_FABRIC_IMPORTS) {
                    if (impName == prefix.removeSuffix(".") || impName.startsWith(prefix)) {
                        refusals.add(
                            RuleRefusal(
                                "f2n.1211.api.refusal-unsupported-api",
                                javaFile,
                                imp.begin.map { it.line }.orElse(1),
                                "Unsupported Fabric import '$impName': $reason."
                            )
                        )
                    }
                }
            }

            // 2. Transform FabricLoader utility calls when imported cleanly
            val hasFabricLoaderImport = cu.imports.any { it.nameAsString == "net.fabricmc.loader.api.FabricLoader" }
            val hasEnvTypeImport = cu.imports.any { it.nameAsString == "net.fabricmc.api.EnvType" }
            var addedModListImport = false
            var addedFmlPathsImport = false
            var addedFmlEnvImport = false
            var addedDistImport = false

            if (hasFabricLoaderImport) {
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    val scope = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    val isFabricGetInstance = scope.nameAsString == "getInstance" &&
                        scope.scope.map { it.toString() == "FabricLoader" }.orElse(false)
                    if (!isFabricGetInstance) continue
                    val line = call.begin.map { it.line }.orElse(1)
                    when (call.nameAsString) {
                        "isModLoaded" -> {
                            val replacement = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>("ModList.get().isLoaded(${call.arguments.joinToString(", ")})")
                            call.replace(replacement)
                            addedModListImport = true
                            changes.add(Change(javaFile, line, "Replace FabricLoader.getInstance().isModLoaded with ModList.get().isLoaded", "FabricLoader.getInstance().isModLoaded(...)", "ModList.get().isLoaded(...)", Confidence.HIGH, "f2n.1211.api.fabric-loader-is-mod-loaded"))
                            accepted.add("f2n.1211.api.fabric-loader-is-mod-loaded")
                            modified = true
                        }
                        "getConfigDir" -> {
                            val replacement = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>("FMLPaths.CONFIGDIR.get()")
                            call.replace(replacement)
                            addedFmlPathsImport = true
                            changes.add(Change(javaFile, line, "Replace FabricLoader.getInstance().getConfigDir() with FMLPaths.CONFIGDIR.get()", "FabricLoader.getInstance().getConfigDir()", "FMLPaths.CONFIGDIR.get()", Confidence.HIGH, "f2n.1211.api.fabric-loader-config-dir"))
                            accepted.add("f2n.1211.api.fabric-loader-config-dir")
                            modified = true
                        }
                        "getEnvironmentType" -> {
                            val replacement = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>("FMLEnvironment.dist")
                            call.replace(replacement)
                            addedFmlEnvImport = true
                            changes.add(Change(javaFile, line, "Replace FabricLoader.getInstance().getEnvironmentType() with FMLEnvironment.dist", "FabricLoader.getInstance().getEnvironmentType()", "FMLEnvironment.dist", Confidence.HIGH, "f2n.1211.api.fabric-loader-env-type"))
                            accepted.add("f2n.1211.api.fabric-loader-env-type")
                            modified = true
                        }
                    }
                }
            }

            if (hasEnvTypeImport && addedFmlEnvImport) {
                for (fa in cu.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java)) {
                    if (fa.scope.toString() == "EnvType") {
                        val mapped = when (fa.nameAsString) {
                            "CLIENT" -> "CLIENT"
                            "SERVER" -> "DEDICATED_SERVER"
                            else -> null
                        } ?: continue
                        fa.setScope(NameExpr("Dist"))
                        fa.setName(mapped)
                        addedDistImport = true
                        modified = true
                    }
                }
            }

            if (addedModListImport) {
                cu.addImport("net.neoforged.fml.ModList")
            }
            if (addedFmlPathsImport) {
                cu.addImport("net.neoforged.fml.loading.FMLPaths")
            }
            if (addedFmlEnvImport) {
                cu.addImport("net.neoforged.fml.loading.FMLEnvironment")
            }
            if (addedDistImport) {
                cu.addImport("net.neoforged.api.distmarker.Dist")
                cu.imports.removeIf { it.nameAsString == "net.fabricmc.api.EnvType" }
            }
            if ((addedModListImport || addedFmlPathsImport || addedFmlEnvImport) &&
                !cu.toString().contains("FabricLoader")
            ) {
                cu.imports.removeIf { it.nameAsString == "net.fabricmc.loader.api.FabricLoader" }
            }

            // 3. Transform entrypoints -> @Mod
            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = if (pkgName.isEmpty()) cls.nameAsString else "$pkgName.${cls.nameAsString}"
                val implMain = cls.implementedTypes.any { it.nameAsString == "ModInitializer" } || fqn in mainEpSet
                val implClient = cls.implementedTypes.any { it.nameAsString == "ClientModInitializer" } || fqn in clientEpSet
                val implServer = cls.implementedTypes.any { it.nameAsString == "DedicatedServerModInitializer" } || fqn in serverEpSet

                if (implMain && modId != null) {
                    val line = cls.begin.map { it.line }.orElse(1)
                    cls.implementedTypes.removeIf { it.nameAsString == "ModInitializer" }
                    cu.imports.removeIf { it.nameAsString == "net.fabricmc.api.ModInitializer" }
                    if (!cls.isAnnotationPresent("Mod")) {
                        cls.addAnnotation(SingleMemberAnnotationExpr(com.github.javaparser.ast.expr.Name("Mod"), StringLiteralExpr(modId)))
                        cu.addImport("net.neoforged.fml.common.Mod")
                    }
                    // Rename onInitialize() to constructor if no constructor exists, otherwise leave hook comment/note
                    val onInit = cls.getMethodsByName("onInitialize").firstOrNull { it.parameters.isEmpty() }
                    if (onInit != null) {
                        onInit.annotations.removeIf { it.nameAsString == "Override" }
                        if (cls.constructors.isEmpty()) {
                            val ctor = cls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                            val body = ctor.createBody()
                            body.addStatement("this.onInitialize();")
                        }
                    }
                    changes.add(Change(javaFile, line, "Convert Fabric ModInitializer '$fqn' to NeoForge @Mod(\"$modId\")", "implements ModInitializer", "@Mod(\"$modId\")", Confidence.HIGH, "f2n.1211.api.entrypoint-main"))
                    accepted.add("f2n.1211.api.entrypoint-main")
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
                    val onClient = cls.getMethodsByName("onInitializeClient").firstOrNull { it.parameters.isEmpty() }
                    if (onClient != null) {
                        onClient.annotations.removeIf { it.nameAsString == "Override" }
                        if (cls.constructors.isEmpty()) {
                            val ctor = cls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                            ctor.createBody().addStatement("this.onInitializeClient();")
                        }
                    }
                    changes.add(Change(javaFile, line, "Convert Fabric ClientModInitializer '$fqn' to NeoForge @Mod(value = \"$modId\", dist = Dist.CLIENT)", "implements ClientModInitializer", "@Mod(value = \"$modId\", dist = Dist.CLIENT)", Confidence.HIGH, "f2n.1211.api.entrypoint-client"))
                    accepted.add("f2n.1211.api.entrypoint-client")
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
                    val onServer = cls.getMethodsByName("onInitializeServer").firstOrNull { it.parameters.isEmpty() }
                    if (onServer != null) {
                        onServer.annotations.removeIf { it.nameAsString == "Override" }
                        if (cls.constructors.isEmpty()) {
                            val ctor = cls.addConstructor(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                            ctor.createBody().addStatement("this.onInitializeServer();")
                        }
                    }
                    changes.add(Change(javaFile, line, "Convert Fabric DedicatedServerModInitializer '$fqn' to NeoForge @Mod(value = \"$modId\", dist = Dist.DEDICATED_SERVER)", "implements DedicatedServerModInitializer", "@Mod(value = \"$modId\", dist = Dist.DEDICATED_SERVER)", Confidence.HIGH, "f2n.1211.api.entrypoint-server"))
                    accepted.add("f2n.1211.api.entrypoint-server")
                    modified = true
                }
            }

            if (modified && write) {
                javaFile.writeText(cu.toString(), UTF_8)
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            notes = notes,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
