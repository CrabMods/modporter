package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Container screens keep the 1.21.1 AbstractContainerScreen contract through a generated
 * screen base: `renderBg` after the transparent background, `renderLabels`, explicit slot
 * tooltips, and the 1.21.1 image size. A constant constructor-time size becomes the 26.1.2
 * constructor size; any other write keeps its source shape against mutable fields of the
 * generated base, which redirects every 26.1.2 AbstractContainerScreen read of the size.
 */
class Neo2612ContainerScreens {
    private var used = false
    private var effectUsed = false
    private var mutableSize = false
    private val handled = Collections.newSetFromMap(IdentityHashMap<AssignExpr, Boolean>())

    private companion object {
        const val SCREEN = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
        const val EFFECT_SCREEN = "net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen"
        /** 1.21.1 AbstractContainerScreen hooks whose 26.1.2 extraction counterpart changed shape. */
        val UNBOUND_HOOKS = setOf("renderSlot", "renderSlotHighlight", "renderSlotContents", "renderFloatingItem")
        /** 1.21.1 hooks the generated base still dispatches under their legacy names. */
        val LEGACY_HOOKS = setOf("renderBg", "renderLabels", "renderTooltip")
        /** 1.21.1 `protected int imageWidth = 176; protected int imageHeight = 166;` */
        val DEFAULT_SIZE = mapOf("imageWidth" to "176", "imageHeight" to "166")

        /**
         * 26.1.2 AbstractContainerScreen reads its final image size in exactly these members:
         * init (centring), renderSlotContents (item seed), hasClickedOutside and the NeoForge
         * getImageWidth/getImageHeight getters; the constructor's inventoryLabelY reads the
         * constructor value, as 1.21.1 read the size before any subclass write. The fields below
         * hide the final ones for source code, start from the constructor size, and each read
         * site is re-stated from the 26.1.2 source with the mutable value.
         */
        val MUTABLE_IMAGE_SIZE = """
    /** 1.21.1 AbstractContainerScreen.imageWidth/imageHeight were mutable; source writes land here. */
    protected int imageWidth = super.imageWidth;
    protected int imageHeight = super.imageHeight;

    /** 1.21.1 init centred the image with its current size before subclass init code ran. */
    @Override
    protected void init() {
        super.init();
        this.leftPos = (this.width - this.imageWidth) / 2;
        this.topPos = (this.height - this.imageHeight) / 2;
    }

    @Override
    protected void renderSlotContents(net.minecraft.client.gui.GuiGraphicsExtractor graphics, net.minecraft.world.item.ItemStack itemStack,
            net.minecraft.world.inventory.Slot slot, @org.jspecify.annotations.Nullable String itemCount) {
        int x = slot.x; int y = slot.y;
        int seed = slot.x + slot.y * this.imageWidth;
        if (slot.isFake()) {
            graphics.fakeItem(itemStack, x, y, seed);
        } else {
            graphics.item(itemStack, x, y, seed);
        }

        var font = net.neoforged.neoforge.client.extensions.common.IClientItemExtensions.of(itemStack).getFont(itemStack, net.neoforged.neoforge.client.extensions.common.IClientItemExtensions.FontContext.ITEM_COUNT);
        graphics.itemDecorations(font != null ? font : this.font, itemStack, x, y, itemCount);
    }

    @Override
    protected boolean hasClickedOutside(double mx, double my, int xo, int yo) {
        return mx < xo || my < yo || mx >= xo + this.imageWidth || my >= yo + this.imageHeight;
    }

    @Override
    public int getImageWidth() {
        return this.imageWidth;
    }

    @Override
    public int getImageHeight() {
        return this.imageHeight;
    }
"""
    }

    private fun sizeField(expression: Expression): String? {
        val name = when (expression) { is NameExpr -> expression.nameAsString; is FieldAccessExpr -> expression.nameAsString; else -> return null }
        if (name !in DEFAULT_SIZE) return null
        if (expression is FieldAccessExpr && !expression.scope.isThisExpr && !expression.scope.isSuperExpr) {
            val declaration = expression.resolve()
            return if (declaration.isField && declaration.asField().declaringType().qualifiedName == SCREEN) name else null
        }
        val declaration = if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve()
        return if (declaration.isField && declaration.asField().declaringType().qualifiedName == SCREEN) name else null
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val types = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface }
        // An unresolvable hierarchy keeps its source shape: its legacy hook names cannot link
        // and any image-size write is still refused by the assignment check below.
        val screens = types.filter { type -> type.extendedTypes.isNonEmpty &&
            runCatching { type.resolve().allAncestors.any { it.qualifiedName == SCREEN || it.qualifiedName == EFFECT_SCREEN } }.getOrDefault(false) }
        if (screens.isEmpty() && sizeWrites(unit).isEmpty()) return actions
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gui"
        var rebasedEffectInUnit = false
        for (type in screens) {
            for (method in type.methods) {
                if (method.nameAsString in UNBOUND_HOOKS && method.resolve().declaringType().allAncestors.any { ancestor ->
                        ancestor.qualifiedName == SCREEN && ancestor.declaredMethods.any { it.name == method.nameAsString } }) {
                    throw IllegalArgumentException("Container slot rendering hook needs a target extraction contract: ${type.nameAsString}.${method.nameAsString}")
                }
            }
            val direct = type.extendedTypes.indexOfFirst {
                val qname = runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull()
                qname == SCREEN || qname == EFFECT_SCREEN
            }
            if (direct < 0) {
                // Legacy hook names reach the generated base only through source parents.
                val sdkParent = generateSequence(type.resolve().asClass().superClass.orElse(null)) { parent ->
                    if (parent.typeDeclaration.orElseThrow().toAst().isPresent) parent.typeDeclaration.orElseThrow().asClass().superClass.orElse(null) else null
                }.last()
                require(sdkParent.qualifiedName == SCREEN || sdkParent.qualifiedName == EFFECT_SCREEN || type.methods.none { it.nameAsString in LEGACY_HOOKS }) {
                    "SDK container screen subclass needs its own target background contract: ${type.nameAsString} extends ${sdkParent.qualifiedName}"
                }
                continue
            }
            used = true
            val extended = type.extendedTypes[direct]
            val isEffectBase = extended.resolve().asReferenceType().qualifiedName == EFFECT_SCREEN
            if (isEffectBase) {
                effectUsed = true
                rebasedEffectInUnit = true
            }
            val baseName = if (isEffectBase) "LegacyEffectRenderingInventoryScreen" else "LegacyContainerScreen"
            actions += {
                val replacement = StaticJavaParser.parseClassOrInterfaceType("$pkg.$baseName")
                extended.typeArguments.ifPresent { replacement.setTypeArguments(it.map { argument -> argument.clone() }.let { list -> com.github.javaparser.ast.NodeList(list) }) }
                type.extendedTypes[direct] = replacement
            }
            // The constructor-size form is all-or-nothing per class: a class with any other write keeps
            // every write against the generated mutable size instead of mixing the two forms.
            val conversion = mutableListOf<() -> Unit>()
            val converted = Collections.newSetFromMap(IdentityHashMap<AssignExpr, Boolean>())
            val convertible = try {
                for (constructor in type.constructors) planImageSize(type, constructor, conversion, converted)
                sizeWrites(type).all { it is AssignExpr && it in converted }
            } catch (refused: IllegalArgumentException) { false }
            if (convertible) { actions += conversion; handled += converted }
        }
        for (write in sizeWrites(unit)) {
            if (write is AssignExpr && write in handled) continue
            val target = if (write is AssignExpr) write.target else (write as UnaryExpr).expression
            require(mutableTarget(target)) { "Container image size is assigned outside a generated-base screen instance: $write" }
            mutableSize = true
        }
        if (rebasedEffectInUnit) {
            actions += {
                unit.imports.filter { it.nameAsString == EFFECT_SCREEN }.forEach { imported ->
                    val simple = "EffectRenderingInventoryScreen"
                    val hasOther = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == simple && !it.scope.isPresent } ||
                        unit.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                    if (!hasOther) imported.remove()
                }
            }
        }
        return actions
    }

    private val updates = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
        UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)

    private fun sizeWrites(root: Node): List<Expression> =
        root.findAll(AssignExpr::class.java).filter { sizeField(it.target) != null } +
            root.findAll(UnaryExpr::class.java).filter { it.operator in updates && sizeField(it.expression) != null }

    /**
     * A write the generated mutable size receives: an unqualified, `this.` or `super.` field of
     * the innermost enclosing class, with no anonymous class rebinding the name in between, in a
     * class whose superclass chain reaches AbstractContainerScreen through a source class that
     * this rule rebases onto the generated screen.
     */
    private fun mutableTarget(target: Expression): Boolean {
        if (target is FieldAccessExpr) {
            val scope = target.scope
            val own = (scope is ThisExpr && scope.typeName.isEmpty) || (scope is SuperExpr && scope.typeName.isEmpty)
            if (!own) return false
        } else if (target !is NameExpr) return false
        val owner = target.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val between = generateSequence(target.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== owner }
        if (between.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
        return runCatching { rebasedScreen(owner.resolve().asClass()) }.getOrDefault(false)
    }

    private tailrec fun rebasedScreen(type: com.github.javaparser.resolution.declarations.ResolvedClassDeclaration): Boolean {
        val parent = type.superClass.orElse(null) ?: return false
        if (parent.qualifiedName == SCREEN || parent.qualifiedName == EFFECT_SCREEN) return type.toAst().isPresent
        val declaration = parent.typeDeclaration.orElse(null) ?: return false
        if (!declaration.toAst().isPresent || !declaration.isClass) return false
        return rebasedScreen(declaration.asClass())
    }

    private fun planImageSize(type: ClassOrInterfaceDeclaration, constructor: ConstructorDeclaration, actions: MutableList<() -> Unit>,
                              handled: MutableSet<AssignExpr>) {
        val statements = constructor.body.statements
        val assignments = statements.mapNotNull { statement ->
            ((statement as? ExpressionStmt)?.expression as? AssignExpr)?.takeIf { sizeField(it.target) != null }
        }
        if (assignments.isEmpty()) return
        val invocation = statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        require(invocation != null && !invocation.isThis && invocation.arguments.size == 3 &&
            invocation.resolve().declaringType().qualifiedName in setOf(SCREEN, EFFECT_SCREEN)) {
            "Container image size needs the source super(menu, inventory, title) contract: ${type.nameAsString}"
        }
        require(assignments.all { it.operator == AssignExpr.Operator.ASSIGN } && assignments.groupBy { sizeField(it.target) }.values.all { it.size == 1 }) {
            "Container image size is computed from its own legacy value: ${type.nameAsString}"
        }
        val parameters = constructor.parameters.map { it.nameAsString }.toSet()
        val reassigned = constructor.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet() +
            constructor.findAll(UnaryExpr::class.java).mapNotNull { (it.expression as? NameExpr)?.nameAsString }.toSet()
        fun constant(expression: Expression): Boolean = when (expression) {
            is IntegerLiteralExpr, is CharLiteralExpr -> true
            is EnclosedExpr -> constant(expression.inner)
            is CastExpr -> expression.type.isPrimitiveType && constant(expression.expression)
            is UnaryExpr -> expression.operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS, UnaryExpr.Operator.BITWISE_COMPLEMENT) && constant(expression.expression)
            is BinaryExpr -> constant(expression.left) && constant(expression.right)
            is ConditionalExpr -> constant(expression.condition) && constant(expression.thenExpr) && constant(expression.elseExpr)
            is NameExpr, is FieldAccessExpr -> {
                val declaration: ResolvedValueDeclaration = if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve()
                when {
                    declaration.isParameter && expression is NameExpr && expression.nameAsString in parameters && expression.nameAsString !in reassigned -> true
                    declaration.isField && declaration.asField().isStatic -> {
                        val variable = declaration.asField().toAst().orElse(null)?.let { node ->
                            (node as? FieldDeclaration)?.variables?.singleOrNull { it.nameAsString == declaration.name } ?: node as? VariableDeclarator
                        }
                        val field = variable?.findAncestor(FieldDeclaration::class.java)?.orElse(null)
                        field != null && field.isFinal && variable.initializer.map { it is IntegerLiteralExpr || it is CharLiteralExpr }.orElse(false)
                    }
                    else -> false
                }
            }
            else -> false
        }
        val last = statements.indexOfFirst { it === assignments.last().findAncestor(ExpressionStmt::class.java).orElseThrow() }
        for (assignment in assignments) require(constant(assignment.value)) {
            "Container image size needs a constructor-time value without instance state or effects: $assignment"
        }
        // 1.21.1 code between super(...) and the assignment observed the default size.
        for (statement in statements.subList(1, last + 1)) {
            if (assignments.any { it.findAncestor(ExpressionStmt::class.java).orElseThrow() === statement }) continue
            require(statement.findAll(Expression::class.java).none { expression -> sizeField(expression) != null ||
                    expression is MethodCallExpr || expression is ObjectCreationExpr || expression is LambdaExpr || expression is MethodReferenceExpr }) {
                "Container image size is observed before its legacy assignment: $statement"
            }
        }
        handled += assignments
        val values = assignments.associate { requireNotNull(sizeField(it.target)) to it.value }
        actions += {
            DEFAULT_SIZE.forEach { (field, fallback) -> invocation.addArgument(values[field]?.clone() ?: StaticJavaParser.parseExpression(fallback)) }
            assignments.forEach { it.findAncestor(ExpressionStmt::class.java).orElseThrow().remove() }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.gui"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyContainerScreen.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
            .replace(Regex("@MUTABLE_IMAGE_SIZE@\\r?\\n"), if (mutableSize) MUTABLE_IMAGE_SIZE else "")
        val out = linkedMapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyContainerScreen.java") to template)
        if (effectUsed) {
            val effectTemplate = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyEffectRenderingInventoryScreen.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
            out[project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyEffectRenderingInventoryScreen.java")] = effectTemplate
        }
        return out
    }
}
