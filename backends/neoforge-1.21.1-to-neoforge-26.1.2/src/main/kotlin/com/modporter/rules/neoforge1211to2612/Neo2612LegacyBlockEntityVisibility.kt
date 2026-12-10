package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** Preserve compiled global/section off-screen partitions and camera-relative positions in renderer submissions. */
internal class Neo2612LegacyBlockEntityVisibility(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.client.render" }
    private var offscreen = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (type.isInterface || type.isAbstract) return emptyList()
        val isBlockEntityRenderer = runCatching {
            type.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.client.renderer.blockentity.BlockEntityRenderer" }
        }.getOrDefault(false)
        if (!isBlockEntityRenderer) return emptyList()

        val actions = mutableListOf<() -> Unit>()
        type.getMethodsByName("shouldRenderOffScreen").singleOrNull()?.let { method ->
            val param = method.parameters.singleOrNull()
            val retExpr = method.body.orElse(null)?.statements?.singleOrNull()?.asReturnStmt()?.expression?.orElse(null)?.toString()
            if (method.isPublic && method.typeAsString == "boolean" && param != null &&
                (retExpr == "${param.nameAsString}.isController()" || retExpr == "${param.nameAsString}.isController")) {
                actions += conditional(type, param.typeAsString)
            }
        }
        camera(type)?.let(actions::add)
        return actions
    }

    private fun conditional(type: ClassOrInterfaceDeclaration, entity: String): () -> Unit {
        if (!offscreen) {
            register("LegacySectionBlockEntityVisibilityMixin", "chunk.SectionCompiler", "chunk/SectionCompiler.java",
                "c455ae897e94e0acb667a432e77f8d35bb6db38ea6755b3037d1d87a985ddeac")
            register("LegacyCompiledBlockEntityVisibilityMixin", "chunk.CompiledSectionMesh", "chunk/CompiledSectionMesh.java",
                "02b50df584294e4e79c0bc73922ec1fcbbf861f4a452d96560cd2f9d5771ca3c")
            register("LegacyInstalledBlockEntityVisibilityMixin", "chunk.SectionRenderDispatcher.RenderSection", "chunk/SectionRenderDispatcher.java",
                "ad42616af6e2aae41259831b86e7e847bf6a4ffe620f280727717224a876584a")
            register("LegacyGlobalBlockEntityVisibilityMixin", "LevelRenderer", "LevelRenderer.java",
                "0dc0f37214f1228f86911674c8f3fb5a9aa34d6e328f1ec730e9208781976a11")
            offscreen = true
        }
        val contract = "$pkg.LegacyOffscreenBlockEntityRenderer<$entity>"
        return { type.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(contract)) }
    }

    private fun camera(type: ClassOrInterfaceDeclaration): (() -> Unit)? {
        val entry = type.methods.singleOrNull { it.nameAsString in setOf("renderSafe", "render") && it.parameters.size == 6 } ?: return null
        val bufferParamName = entry.parameters.firstOrNull {
            runCatching { it.type.resolve().describe() }.getOrNull() == "net.minecraft.client.renderer.MultiBufferSource"
        }?.nameAsString ?: return null
        val position = type.methods.asSequence()
            .filter { it.isPrivate && it !== entry && it.parameters.any { p -> p.nameAsString == bufferParamName } }
            .flatMap { helper ->
                val calls = type.findAll(MethodCallExpr::class.java).filter { call ->
                    call.nameAsString == helper.nameAsString &&
                        call.arguments.size == helper.parameters.size &&
                        call.findAncestor(MethodDeclaration::class.java).orElse(null) === entry
                }
                if (calls.isEmpty() || calls.any { call ->
                    val idx = helper.parameters.indexOfFirst { it.nameAsString == bufferParamName }
                    call.getArgument(idx).toString() != bufferParamName
                }) emptySequence()
                else helper.findAll(MethodCallExpr::class.java).asSequence().filter {
                    it.nameAsString in setOf("getPosition", "position") && it.arguments.isEmpty() &&
                        it.scope.orElse(null)?.toString() == "Minecraft.getInstance().getBlockEntityRenderDispatcher().camera"
                }
            }.singleOrNull() ?: return null
        return {
            check(position.replace(StaticJavaParser.parseExpression("$pkg.LegacyBlockEntityRenderer.cameraPosition($bufferParamName)")))
        }
    }

    private fun register(name: String, target: String, source: String, digest: String) {
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name,
            template(name).replace("@RENDER_PACKAGE@", pkg), "net.minecraft.client.renderer.$target",
            "net/minecraft/client/renderer/$source", digest,
            Neo2612GeneratedMixins.Side.CLIENT, family = "block entity visibility"))
    }

    fun generated(): Map<Path, String> {
        if (!offscreen) return emptyMap()
        val root = project.resolve("src/main/java/" + pkg.replace('.', '/'))
        return listOf("LegacyOffscreenBlockEntityRenderer", "LegacyOffscreenBlocks").associate { name ->
            root.resolve("$name.java") to template(name).replace("@PACKAGE@", pkg)
        }
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/$name.java.template"
    )).bufferedReader().use { it.readText() }
}
