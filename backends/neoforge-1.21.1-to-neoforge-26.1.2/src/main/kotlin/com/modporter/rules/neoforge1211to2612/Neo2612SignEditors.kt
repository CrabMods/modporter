package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.IfStmt
import java.nio.file.Path

/** Native sign editors submit the background before the text. Only consume
 * the old depth translations when the entire matching hook is accounted for. */
internal class Neo2612SignEditors(private val project: Path) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gui" }
    private var preview = false
    private val parameters = listOf("net.minecraft.client.gui.GuiGraphics", "net.minecraft.world.level.block.state.BlockState")

    fun plan(unit: CompilationUnit, poses: (CompilationUnit, Set<MethodDeclaration>) -> List<() -> Unit>): List<() -> Unit>? {
        val editor = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val base = editor.extendedTypes.singleOrNull() ?: return null
        if (base.nameAsString !in setOf("SignEditScreen", "AbstractSignEditScreen", "HangingSignEditScreen")) return null
        val parent = runCatching { base.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return null
        if (parent != "net.minecraft.client.gui.screens.inventory.${base.nameAsString}") return null
        val draw = editor.getMethodsByName("renderSignBackground").singleOrNull() ?: return null
        val offset = editor.getMethodsByName("offsetSign").singleOrNull()
        val reviewed = mutableSetOf<MethodDeclaration>()
        val edits = mutableListOf<() -> Unit>()
        for (hook in listOfNotNull(draw, offset)) {
            require(!hook.isStatic && hook.isProtected && hook.type.isVoidType && hook.body.isPresent &&
                hook.parameters.map { it.type.resolve().describe() } == parameters &&
                unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == hook.nameAsString } &&
                unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == hook.nameAsString }) {
                "Sign editor has an unbound or reused hook: ${hook.nameAsString}"
            }
        }
        if (offset != null) {
            val gui = offset.getParameter(0).nameAsString
            val translate = offset.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "translate" }
            val y = translate?.arguments?.getOrNull(1) as? DoubleLiteralExpr
            require(y != null && y.value.endsWith("f", true) &&
                offset.body.orElseThrow() == StaticJavaParser.parseBlock("{ $gui.pose().translate((float) this.width / 2.0F, $y, 50.0F); }")) {
                "Sign offset does not match the centered vanilla sign transform: $offset"
            }
            reviewed += offset
            edits += {
                offset.setName("getSignYOffset")
                offset.parameters.clear()
                offset.setType("float")
                offset.setBody(StaticJavaParser.parseBlock("{ return $y; }"))
            }
        }
        val state = draw.getParameter(1).nameAsString
        if (draw.findAll(NameExpr::class.java).any { it.nameAsString == state }) {
            require(base.nameAsString == "SignEditScreen") { "Unbound sign background state: $draw" }
            edits += preview(editor, draw)
            reviewed += draw
            preview = true
        }
        edits += {
            draw.setName("extractSignBackground")
            draw.parameters.removeAt(1)
        }
        return poses(unit, reviewed) + edits
    }

    private fun preview(editor: ClassOrInterfaceDeclaration, draw: MethodDeclaration): () -> Unit {
        val gui = draw.getParameter(0).nameAsString
        val state = draw.getParameter(1).nameAsString
        val model = editor.fields.flatMap { it.variables }.singleOrNull {
            it.type.asString().endsWith("SignRenderer.SignModel") &&
                runCatching { it.type.resolve().describe() }.getOrNull() == "net.minecraft.client.renderer.blockentity.SignRenderer.SignModel"
        } ?: throw IllegalArgumentException("The sign preview has no bound source sign model")
        val field = model.nameAsString
        val declaration = model.parentNode.orElseThrow() as com.github.javaparser.ast.body.FieldDeclaration
        require(declaration.variables.size == 1 && model.initializer.isEmpty && !declaration.isStatic) {
            "The sign model must be a separate instance field initialized by init"
        }
        val init = editor.getMethodsByName("init").singleOrNull()
        require(init != null && init.parameters.isEmpty() && init.body.orElse(null) == StaticJavaParser.parseBlock(
            "{ super.init(); this.$field = SignRenderer.createSignModel(this.minecraft.getEntityModels(), this.woodType); }")) {
            "The sign preview model is not the vanilla sign model"
        }
        val locals = draw.findAll(VariableDeclarator::class.java)
        require(locals.size == 3) { "Unbound sign model draw: $draw" }
        val (ground, material, vertices) = locals.map { it.nameAsString }
        val texture = locals[1].initializer.orElse(null) as? MethodCallExpr
        val front = (draw.findAll(IfStmt::class.java).getOrNull(1)?.condition as? UnaryExpr)?.expression as? NameExpr
        require(texture != null && front != null &&
            runCatching { texture.resolve().returnType.describe() }.getOrNull() == "net.minecraft.client.resources.model.Material" &&
            editor.fields.any { f -> f.elementType.asString() == "boolean" && f.variables.any { it.nameAsString == front.nameAsString } } &&
            draw.body.orElseThrow() == StaticJavaParser.parseBlock("""{
                if (this.$field != null) {
                    boolean $ground = $state.getBlock() instanceof StandingSignBlock;
                    $gui.pose().translate(0.0F, 31.0F, 0.0F);
                    if (!$front) { $gui.pose().mulPose(Axis.YP.rotationDegrees(180)); }
                    $gui.pose().scale(MAGIC_SCALE_NUMBER, MAGIC_SCALE_NUMBER, -MAGIC_SCALE_NUMBER);
                    Material $material = $texture;
                    VertexConsumer $vertices = $material.buffer($gui.bufferSource(), this.$field::renderType);
                    this.$field.stick.visible = $ground;
                    this.$field.root.render($gui.pose(), $vertices, 15728880, OverlayTexture.NO_OVERLAY);
                }
            }""")) { "Unproven custom sign depth, transform or sprite: $draw" }
        val name = front.nameAsString
        val helper = "$pkg.LegacySignPreview"
        return {
            // The lexical printer stores a field's common type on the declaration.
            // Rebuild that declaration so the old qualified type leaves no tokens behind.
            val copy = StaticJavaParser.parseBodyDeclaration(declaration.toString()).asFieldDeclaration()
            copy.variables.single().setType(StaticJavaParser.parseType("net.minecraft.client.model.Model.Simple"))
            check(declaration.replace(StaticJavaParser.parseBodyDeclaration(copy.toString())))
            init.setBody(StaticJavaParser.parseBlock("""{
                super.init();
                this.$field = net.minecraft.client.renderer.blockentity.StandingSignRenderer.createSignModel(
                    this.minecraft.getEntityModels(), this.woodType, net.minecraft.world.level.block.PlainSignBlock.Attachment.GROUND);
            }"""))
            draw.setBody(StaticJavaParser.parseBlock("""{
                if (this.$field != null) {
                    boolean $ground = this.sign.getBlockState().getBlock() instanceof net.minecraft.world.level.block.StandingSignBlock;
                    var $material = $texture;
                    $helper.submit($gui, this.$field, $material.atlasLocation(), $material.texture(), $name, $ground, MAGIC_SCALE_NUMBER);
                }
            }"""))
        }
    }

    fun generated(): Map<Path, String> {
        if (!preview) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacySignPreview.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", Neo2612Datagen().modId(project))
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacySignPreview.java") to source)
    }
}
