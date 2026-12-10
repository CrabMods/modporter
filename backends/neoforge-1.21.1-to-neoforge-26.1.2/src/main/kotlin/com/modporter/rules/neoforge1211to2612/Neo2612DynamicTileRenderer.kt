package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Move dynamic texture-atlas tile renderers from immediate vertex draws to GUI extraction. */
internal class Neo2612DynamicTileRenderer(private val project: Path, private val targetPonderPinned: Boolean) {
    private val ownerId by lazy {
        requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Dynamic tile renderer requires a mod_id or rootProject.name"
        }
    }
    private val modId by lazy { Neo2612ModMetadata.modIdOrNull(project) ?: ownerId }
    private val pkg by lazy { "com.modporter.generated.$ownerId.v2612.gui" }
    private var used = false

    fun replacement(source: CompilationUnit): String? {
        if (!targetPonderPinned) return null
        val renderer = source.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (source.imports.none { it.nameAsString == "net.minecraft.client.renderer.texture.DynamicTexture" }) return null
        val tile = renderer.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull() ?: return null
        if (tile.getFieldByName("texture").isEmpty || tile.getFieldByName("renderType").isEmpty ||
            tile.getFieldByName("linearFiltering").isEmpty || tile.getFieldByName("requiresUpload").isEmpty ||
            tile.getFieldByName("location").isEmpty) return null
        val draw = tile.getMethodsByName("draw").singleOrNull() ?: return null
        val vertices = draw.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addVertex" }
        if (vertices.size != 4 || !vertices.all { it.arguments.lastOrNull()?.toString() == "0" }) return null
        val render = renderer.getMethodsByName("render").singleOrNull() ?: return null
        val renderBody = render.body.orElse(null) ?: return null
        if (renderBody.statements.firstOrNull()?.toString() != "BufferSource bufferSource = graphics.bufferSource();") return null
        val unit = transport(source, "$pkg.LegacyTrainMapTile")
        used = true
        return unit.toString()
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val name = "LegacyTrainMapTile"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to
            template.replace("@PACKAGE@", pkg).replace("@MODID@", modId))
    }

    companion object {
        const val RULE = "neo2612-dynamic-tile-renderer"
        private val IMPORTS = mapOf(
            "net.minecraft.client.gui.GuiGraphics" to "net.minecraft.client.gui.GuiGraphicsExtractor",
            "net.minecraft.resources.ResourceLocation" to "net.minecraft.resources.Identifier",
            "net.createmod.catnip.data.Couple" to "net.createmod.catnip.api.data.Couple"
        )
        private val REMOVED_IMPORTS = setOf(
            "org.joml.Matrix4f", "com.mojang.blaze3d.vertex.PoseStack", "com.mojang.blaze3d.vertex.VertexConsumer",
            "net.minecraft.client.renderer.LightTexture",
            "net.minecraft.client.renderer.MultiBufferSource", "net.minecraft.client.renderer.MultiBufferSource.BufferSource",
            "net.minecraft.client.renderer.RenderType", "net.minecraft.util.FastColor"
        )

        internal fun transport(source: CompilationUnit, helper: String): CompilationUnit {
            val unit = source.clone()
            val renderer = unit.primaryType.orElseThrow() as ClassOrInterfaceDeclaration
            val tile = renderer.members.filterIsInstance<ClassOrInterfaceDeclaration>().single()
            val render = renderer.getMethodsByName("render").single()
            val draw = tile.getMethodsByName("draw").single()
            val vertices = draw.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addVertex" }
            require(vertices.size == 4 && vertices.all { it.arguments.last().toString() == "0" })
            val renderBody = render.body.orElseThrow()
            require(renderBody.statements[0].toString() == "BufferSource bufferSource = graphics.bufferSource();")
            require(renderBody.findAll(MethodCallExpr::class.java).any { it.toString() == "tmi.draw(pose, bufferSource, linearFiltering)" })
            val upload = draw.body.orElseThrow().statements.filterIsInstance<IfStmt>()
                .single { it.condition.toString() == "requiresUpload" }
            require(upload.thenStmt.asBlockStmt().statements.map(Any::toString) ==
                listOf("texture.upload();", "requiresUpload = false;"))
            render.getParameter(0).setType("GuiGraphicsExtractor")
            renderBody.statements.removeFirst()
            renderBody.findAll(VariableDeclarator::class.java).single { it.nameAsString == "pose" }
                .setType("org.joml.Matrix3x2fStack")
            for (call in renderBody.findAll(MethodCallExpr::class.java)) when (call.nameAsString) {
                "pushPose" -> call.setName("pushMatrix")
                "popPose" -> call.setName("popMatrix")
                "translate" -> call.arguments.removeLast()
                "draw" -> {
                    call.setArgument(0, StaticJavaParser.parseExpression("graphics"))
                    call.arguments.removeAt(1)
                }
            }
            draw.parameters.removeAt(1)
            draw.getParameter(0).setType("GuiGraphicsExtractor")
            draw.getParameter(0).setName("graphics")
            draw.setBody(StaticJavaParser.parseBlock("""
                {
                    if (texture.getPixels().isClosed())
                        return;
                    if (requiresUpload) {
                        texture.upload();
                        requiresUpload = false;
                    }
                    if (graphics != null)
                        $helper.submit(graphics, texture, WIDTH, HEIGHT, linearFiltering);
                }
            """.trimIndent()))

            check(tile.getFieldByName("renderType").orElseThrow().remove())
            check(tile.getFieldByName("linearFiltering").orElseThrow().remove())
            tile.getFieldByName("location").orElseThrow().getVariable(0).setType("Identifier")
            val constructor = tile.constructors.single().body
            for (statement in constructor.statements.toList()) {
                when {
                    statement.toString() == "texture = new DynamicTexture(128, 128, true);" ->
                        check(statement.replace(StaticJavaParser.parseStatement(
                            "texture = new DynamicTexture(() -> \"ModPorter dynamic tile \" + sectionKey, WIDTH, HEIGHT, true);")))
                    statement.toString().startsWith("location = textureManager.register(") ->
                        check(statement.replace(StaticJavaParser.parseStatement(
                            "location = $helper.registerTexture(textureManager, texture, sectionKey.getFirst(), sectionKey.getSecond());")))
                    statement.toString() == "linearFiltering = false;" || statement.toString().startsWith("renderType = RenderTypes.") ->
                        check(statement.remove())
                }
            }
            tile.getMethodsByName("close").single().setBody(StaticJavaParser.parseBlock(
                "{ Minecraft.getInstance().getTextureManager().release(location); }"))
            // The target texture keeps its closed NativeImage reference. The source returned null after close.
            tile.getMethodsByName("getImage").single().setBody(StaticJavaParser.parseBlock("""
                {
                    untouched = false;
                    requiresUpload = true;
                    var pixels = texture.getPixels();
                    return pixels.isClosed() ? null : pixels;
                }
            """.trimIndent()))
            val staleClose = renderer.getMethodsByName("finishDrawing").single().findAll(MethodCallExpr::class.java)
                .first { it.toString() == "tmi.close()" }
            check(staleClose.parentNode.orElseThrow().remove())

            renderer.getMethodsByName("setPixel").single().findAll(MethodCallExpr::class.java)
                .single { it.nameAsString == "setPixelRGBA" }.setName("setPixelABGR")
            val pixel = renderer.getMethodsByName("getPixel").single().findAll(MethodCallExpr::class.java)
                .single { it.nameAsString == "getPixelRGBA" }
            pixel.setName("getPixel")
            check(pixel.replace(StaticJavaParser.parseExpression("net.minecraft.util.ARGB.toABGR($pixel)")))
            val blend = renderer.getMethodsByName("blendPixel").single().findAll(MethodCallExpr::class.java)
                .single { it.nameAsString == "blendPixel" }
            check(blend.replace(StaticJavaParser.parseExpression(
                "$helper.blendPixel(instance.getImage(), xCoord, zCoord, alpha << 24 | color & 0x00ffffff)")))

            unit.imports.removeIf { it.nameAsString in REMOVED_IMPORTS || it.nameAsString.endsWith(".RenderTypes") }
            for (entry in unit.imports) IMPORTS[entry.nameAsString]?.let(entry::setName)
            return unit
        }
    }
}
