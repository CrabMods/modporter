package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Preserve a smithing preview's entity-bound accessory layer when vanilla renders only an ArmorStandRenderState. */
internal object Neo2612SmithingPreview {
    private const val SCREEN = "net.minecraft.client.gui.screens.inventory.SmithingScreen"
    private const val STAND = "net.minecraft.world.entity.decoration.ArmorStand"
    private const val STATE = "net.minecraft.client.renderer.entity.state.ArmorStandRenderState"
    private const val PREVIEW = "armorStandPreview"
    private const val STAND_FIELD = "modporterSmithingStand"
    private const val CALLBACK = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val UPDATE = "updateArmorStandPreview(Lnet/minecraft/world/item/ItemStack;)V"

    fun plan(unit: CompilationUnit, legacyLayers: String?): List<() -> Unit> {
        fun names(reference: String, qualified: String): Boolean = reference == qualified ||
            reference == qualified.substringAfterLast('.') && unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified }
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val mixin = type.getAnnotationByName("Mixin").orElse(null) as? SingleMemberAnnotationExpr ?: return emptyList()
        val target = mixin.memberValue as? ClassExpr ?: return emptyList()
        if (!names(target.typeAsString, SCREEN)) return emptyList()
        val shadow = type.fields.singleOrNull { field ->
            field.getAnnotationByName("Shadow").isPresent && field.variables.singleOrNull()?.let {
                it.nameAsString == PREVIEW && names(it.typeAsString, STAND)
            } == true
        } ?: return emptyList()
        require(legacyLayers != null) { "Smithing preview ArmorStand access needs the migrated accessory render layer" }

        val callback = type.methods.singleOrNull {
            val inject = it.getAnnotationByName("Inject").orElse(null) as? NormalAnnotationExpr ?: return@singleOrNull false
            val args = inject.pairs.associate { pair -> pair.nameAsString to pair.value }
            val targetMethod = args["method"]
            targetMethod?.isStringLiteralExpr == true && targetMethod.asStringLiteralExpr().asString() == UPDATE &&
                args["at"]?.toString() == "@At(\"HEAD\")" && args["cancellable"]?.toString() == "true" &&
                it.parameters.size == 2 && names(it.getParameter(0).typeAsString, STACK) &&
                names(it.getParameter(1).typeAsString, CALLBACK)
        } ?: throw IllegalArgumentException("Smithing preview needs its source updateArmorStandPreview HEAD callback")
        val body = callback.body.orElseThrow()
        val accesses = body.findAll(FieldAccessExpr::class.java).filter { it.scope.isThisExpr && it.nameAsString == PREVIEW }
        require(accesses.isNotEmpty() && accesses.size == type.findAll(FieldAccessExpr::class.java).count { it.nameAsString == PREVIEW } &&
            type.findAll(NameExpr::class.java).none { it.nameAsString == PREVIEW } &&
            type.fields.none { field -> field.variables.any { it.nameAsString == STAND_FIELD } }
        ) { "Smithing preview has an unbound ArmorStand use or a conflicting field" }
        val cancel = body.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "cancel" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == callback.getParameter(1).nameAsString
        }
        val cancelStatement = cancel?.parentNode?.orElse(null) as? ExpressionStmt
        val cancelBlock = cancelStatement?.parentNode?.orElse(null) as? BlockStmt
        require(cancelStatement != null && cancelBlock != null) { "Smithing preview needs a single cancellable accessory branch" }

        return listOf {
            shadow.variables.single().setType(STATE)
            shadow.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Nullable" }
            shadow.addAnnotation("org.spongepowered.asm.mixin.Final")
            type.addMember(StaticJavaParser.parseBodyDeclaration("@org.spongepowered.asm.mixin.Unique private $STAND $STAND_FIELD;"))
            accesses.forEach { it.setName(STAND_FIELD) }

            // 1.21.1's subInit created an unspawned ArmorStand with this pose. 26.1.2 still owns
            // the screen's render state; the synthetic entity is only the accessory layer's input.
            val attach = StaticJavaParser.parseBlock("""
                {
                    var modporterLevel = net.minecraft.client.Minecraft.getInstance().level;
                    if (modporterLevel == null) {
                        this.$PREVIEW.setRenderData($legacyLayers.ENTITY, null);
                        return;
                    }
                    if (this.$STAND_FIELD == null || this.$STAND_FIELD.level() != modporterLevel) {
                        this.$STAND_FIELD = new $STAND(modporterLevel, 0.0D, 0.0D, 0.0D);
                        this.$STAND_FIELD.setNoBasePlate(true);
                        this.$STAND_FIELD.setShowArms(true);
                        this.$STAND_FIELD.setYBodyRot(this.$PREVIEW.bodyRot);
                        this.$STAND_FIELD.setXRot(this.$PREVIEW.xRot);
                        this.$STAND_FIELD.setYHeadRot(this.$STAND_FIELD.getYRot());
                        this.$STAND_FIELD.yHeadRotO = this.$STAND_FIELD.getYRot();
                    }
                    this.$PREVIEW.setRenderData($legacyLayers.ENTITY, this.$STAND_FIELD);
                }
            """.trimIndent())
            attach.statements.forEachIndexed { index, statement -> body.addStatement(index, statement.clone()) }

            val reset = StaticJavaParser.parseBlock("""
                {
                    this.$PREVIEW.leftHandItemStack = $STACK.EMPTY;
                    this.$PREVIEW.leftHandItemState.clear();
                    this.$PREVIEW.headEquipment = $STACK.EMPTY;
                    this.$PREVIEW.headItem.clear();
                    this.$PREVIEW.chestEquipment = $STACK.EMPTY;
                    this.$PREVIEW.legsEquipment = $STACK.EMPTY;
                    this.$PREVIEW.feetEquipment = $STACK.EMPTY;
                }
            """.trimIndent())
            val insertion = cancelBlock.statements.indexOfFirst { it === cancelStatement }
            reset.statements.forEachIndexed { index, statement -> cancelBlock.addStatement(insertion + index, statement.clone()) }
        }
    }
}
