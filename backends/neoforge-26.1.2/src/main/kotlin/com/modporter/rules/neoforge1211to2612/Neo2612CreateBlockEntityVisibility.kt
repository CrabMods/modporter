package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** Preserve Create's compiled global/section partition and the camera of a chain's own submission. */
internal class Neo2612CreateBlockEntityVisibility(
    private val project: Path,
    private val enabled: Boolean,
    private val mixins: Neo2612GeneratedMixins
) {
    private val pkg by lazy { "com.modporter.generated." + Neo2612Datagen().modId(project) + ".v2612.client.render" }
    private var offscreen = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val owner = type.fullyQualifiedName.orElse(null)
        return when (owner) {
            "com.simibubi.create.content.kinetics.belt.BeltRenderer" -> listOf(conditional(type, "BeltBlockEntity", "be.isController()"))
            "com.simibubi.create.content.fluids.tank.FluidTankRenderer" -> listOf(conditional(type, "FluidTankBlockEntity", "be.isController()"))
            "com.simibubi.create.content.trains.display.FlapDisplayRenderer" -> listOf(conditional(type, "FlapDisplayBlockEntity", "be.isController"))
            "com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRenderer" -> listOf(camera(type))
            else -> emptyList()
        }
    }

    private fun conditional(type: ClassOrInterfaceDeclaration, entity: String, condition: String): () -> Unit {
        val method = type.getMethodsByName("shouldRenderOffScreen").single()
        require(method.isPublic && method.typeAsString == "boolean" &&
            method.parameters.single().typeAsString == entity && method.getParameter(0).nameAsString == "be" &&
            method.body.orElseThrow().statements.single().asReturnStmt().expression.orElseThrow().toString() == condition)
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

    private fun camera(type: ClassOrInterfaceDeclaration): () -> Unit {
        val helper = type.getMethodsByName("renderChains").single()
        require(helper.isPrivate && helper.parameters.map { it.nameAsString } == listOf("be", "ms", "buffer", "light", "overlay"))
        val entry = type.getMethodsByName("renderSafe").single()
        val call = type.findAll(MethodCallExpr::class.java).single { it.nameAsString == "renderChains" }
        require(call.findAncestor(MethodDeclaration::class.java).orElse(null) === entry &&
            call.arguments.map(Any::toString) == listOf("be", "ms", "buffer", "light", "overlay") &&
            entry.getParameter(3).nameAsString == "buffer")
        val position = helper.findAll(MethodCallExpr::class.java).single {
            it.nameAsString in setOf("getPosition", "position") && it.arguments.isEmpty() &&
                it.scope.orElse(null)?.toString() == "Minecraft.getInstance().getBlockEntityRenderDispatcher().camera"
        }
        return {
            check(position.replace(StaticJavaParser.parseExpression("$pkg.LegacyBlockEntityRenderer.cameraPosition(buffer)")))
        }
    }

    private fun register(name: String, target: String, source: String, digest: String) {
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name,
            template(name).replace("@RENDER_PACKAGE@", pkg), "net.minecraft.client.renderer.$target",
            "net/minecraft/client/renderer/$source", digest,
            Neo2612GeneratedMixins.Side.CLIENT, family = "Create block entity visibility"))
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
