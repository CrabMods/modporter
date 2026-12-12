package com.modporter.core.transforms.structural

import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Preserve statically constructed item variants before the generic legacy tag rewrites run. */
internal object LegacyCreativeStackTags {
    const val RULE_ID = "legacy-creative-stack-components"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val TAG = "net.minecraft.nbt.CompoundTag"
    private const val LIST = "net.minecraft.nbt.ListTag"
    private const val STRING_TAG = "net.minecraft.nbt.StringTag"

    enum class VariantKind { UNBREAKABLE, ENTITY_VARIANT }
    data class JeiVariant(val item: String, val kind: VariantKind)

    fun migrate(
        source: String,
        variants: MutableSet<JeiVariant>? = null,
        siblingSource: (String) -> String? = { null }
    ): String {
        if (!source.contains(".getOrCreateTagElement(") && !source.contains(".setTag(")) return source
        val surface = RecipeSurfaceSource.parse(StructuralRefactorPass(), source) ?: return source
        for (block in surface.unit.findAll(BlockStmt::class.java)) {
            for (index in block.statements.indices) {
                aliasWrite(surface, block, index, variants, siblingSource)
                displayVariant(surface, block, index, variants, siblingSource)
            }
        }
        return surface.apply() ?: source
    }

    /** An immediately used, unescaped compound alias is equivalent to the existing write-through chain rule. */
    private fun aliasWrite(surface: RecipeSurfaceSource, block: BlockStmt, index: Int,
        variants: MutableSet<JeiVariant>?, siblingSource: (String) -> String?) {
        val declaration = block.statements[index]
        val alias = variable(declaration) ?: return
        if (!surface.typing.isTypeName(alias.typeAsString, TAG)) return
        val read = alias.initializer.orElse(null) as? MethodCallExpr ?: return
        if (read.nameAsString != "getOrCreateTagElement" || read.arguments.size != 1 || read.scope.isEmpty) return
        val receiver = read.scope.orElseThrow() as? NameExpr ?: return
        if (surface.typing.typeOf(receiver.nameAsString, surface.start(receiver)) != STACK) return
        val key = quoted(read.getArgument(0)) ?: return
        // These are interpreted by typed component rules instead of the general custom-data write-through rule.
        if (key in setOf("BlockEntityTag", "display")) return
        val write = call(block.statements.getOrNull(index + 1)) ?: return
        if (scope(write) != alias.nameAsString || !write.nameAsString.matches(Regex("put[A-Z]\\w*"))) return
        if (block.findAll(NameExpr::class.java).count { it.nameAsString == alias.nameAsString } != 1) return
        surface.replace(declaration, "")
        surface.replace(write.scope.orElseThrow(), surface.text(read))
        if (variants != null && key == "EntityTag" && write.nameAsString == "putString" &&
            write.arguments.size == 2 && quoted(write.getArgument(0)) == "variant" &&
            creativeOutput(surface, block.statements.getOrNull(index + 2), receiver.nameAsString)
        ) {
            val stack = block.statements.getOrNull(index - 1)
            qualifiedItem(surface, stack, receiver.nameAsString, siblingSource)?.let { variants += JeiVariant(it, VariantKind.ENTITY_VARIANT) }
        }
    }

    /**
     * The old tag is built on a fresh stack from Unbreakable and a list of plain text or translated lore lines.
     * Move that graph to the exact native 1.21.1 components, leaving both the default and decorated variants available.
     */
    private fun displayVariant(surface: RecipeSurfaceSource, block: BlockStmt, index: Int,
        variants: MutableSet<JeiVariant>?, siblingSource: (String) -> String?) {
        if (index < 8) return
        val statements = block.statements
        val finalWrite = call(statements[index]) ?: return
        if (finalWrite.nameAsString != "setTag" || finalWrite.arguments.size != 1) return
        val stackName = scope(finalWrite) ?: return
        val rootName = name(finalWrite.getArgument(0)) ?: return
        val rootDisplay = call(statements[index - 1]) ?: return
        val displayName = put(rootDisplay, rootName, "display") ?: return
        val displayLore = call(statements[index - 2]) ?: return
        val loreName = put(displayLore, displayName, "Lore") ?: return
        if (!fresh(surface, statements[index - 3], displayName, TAG, 0)) return

        var previous = index - 4
        val lines = mutableListOf<String>()
        while (previous >= 0) {
            val add = call(statements[previous]) ?: break
            if (scope(add) != loreName || add.nameAsString != "add" || add.arguments.size != 1) break
            val value = add.getArgument(0) as? MethodCallExpr ?: return
            val owner = value.scope.orElse(null)?.toString() ?: return
            if (!surface.typing.isTypeName(owner, STRING_TAG) || value.nameAsString != "valueOf" || value.arguments.size != 1) return
            lines += loreLine(quoted(value.getArgument(0)) ?: return) ?: return
            previous--
        }
        if (lines.isEmpty() || previous < 3 || !fresh(surface, statements[previous], loreName, LIST, 0)) return
        val unbreakable = call(statements[previous - 1]) ?: return
        if (scope(unbreakable) != rootName || unbreakable.nameAsString != "putBoolean" ||
            unbreakable.arguments.size != 2 || quoted(unbreakable.getArgument(0)) != "Unbreakable" ||
            (unbreakable.getArgument(1) as? BooleanLiteralExpr)?.value != true
        ) return
        if (!fresh(surface, statements[previous - 2], rootName, TAG, 0) ||
            !fresh(surface, statements[previous - 3], stackName, STACK, 1)
        ) return
        val uses = block.findAll(NameExpr::class.java).groupingBy { it.nameAsString }.eachCount()
        if (uses[rootName] != 3 || uses[displayName] != 2 || uses[loreName] != lines.size + 1) return
        for (remove in previous - 2 until index) surface.replace(statements[remove], "")
        val components = "net.minecraft.core.component.DataComponents"
        val lore = "new net.minecraft.world.item.component.ItemLore(java.util.List.of(" +
            lines.asReversed().joinToString(", ") + "))"
        surface.replace(statements[index],
            "$stackName.set($components.UNBREAKABLE, new net.minecraft.world.item.component.Unbreakable(true));" +
                surface.newline + surface.indentOf(statements[index]) + "$stackName.set($components.LORE, $lore);")
        if (variants != null && creativeOutput(surface, statements.getOrNull(index + 1), stackName)) {
            val stack = statements[previous - 3]
            val original = call(statements.getOrNull(previous - 4))
            val item = (variable(stack)?.initializer?.orElse(null) as? ObjectCreationExpr)?.arguments?.singleOrNull()
            if (original?.nameAsString == "accept" && item != null && original.arguments.singleOrNull() == item) {
                qualifiedItem(surface, stack, stackName, siblingSource)?.let { variants += JeiVariant(it, VariantKind.UNBREAKABLE) }
            }
        }
    }

    private fun creativeOutput(surface: RecipeSurfaceSource, statement: Statement?, stack: String): Boolean {
        val publish = call(statement) ?: return false
        val receiver = scope(publish) ?: return false
        return publish.nameAsString == "accept" && name(publish.arguments.singleOrNull()) == stack &&
            surface.typing.typeOf(receiver, surface.start(publish)) == "net.minecraft.world.item.CreativeModeTab.Output"
    }

    private fun qualifiedItem(surface: RecipeSurfaceSource, statement: Statement?, stack: String,
        siblingSource: (String) -> String?): String? {
        val declaration = statement?.let(::variable) ?: return null
        val ctor = declaration.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        if (declaration.nameAsString != stack || !surface.typing.isTypeName(ctor.type.nameWithScope, STACK)) return null
        val getter = ctor.arguments.singleOrNull() as? MethodCallExpr ?: return null
        val field = getter.scope.orElse(null) as? com.github.javaparser.ast.expr.FieldAccessExpr ?: return null
        val owner = name(field.scope) ?: return null
        if (getter.nameAsString != "get" || getter.arguments.isNotEmpty()) return null
        val imports = surface.unit.imports.filter { !it.isAsterisk && it.name.identifier == owner }
        if (surface.unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == owner } ||
            surface.unit.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == owner } ||
            surface.unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString == owner }) return null
        val qualifiedOwner = if (imports.isNotEmpty()) {
            imports.singleOrNull()?.takeUnless { it.isStatic }?.nameAsString ?: return null
        } else {
            val pkg = surface.unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
            val sibling = siblingSource(owner) ?: return null
            val registry = RecipeSurfaceSource.parse(StructuralRefactorPass(), sibling)?.unit ?: return null
            if (registry.packageDeclaration.orElse(null)?.nameAsString != pkg) return null
            val type = registry.types.singleOrNull { it.isPublic && it.nameAsString == owner } ?: return null
            if (type.fields.none { it.isPublic && it.isStatic && it.isFinal &&
                    it.variables.any { variable -> variable.nameAsString == field.nameAsString } }) return null
            "$pkg.$owner"
        }
        return "$qualifiedOwner.${field.nameAsString}.get()"
    }

    /** Only one authored JEI plugin may own the registrations. Keep an existing subtype method intact. */
    fun withJeiSubtypes(source: String, variants: Set<JeiVariant>): String {
        if (variants.isEmpty() || variants.map { it.item }.toSet().size != variants.size ||
            !source.contains("mezz.jei.api.JeiPlugin") || !source.contains("mezz.jei.api.IModPlugin")
        ) return source
        val surface = RecipeSurfaceSource.parse(StructuralRefactorPass(), source) ?: return source
        val plugin = surface.unit.types.filterIsInstance<com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>().singleOrNull { type ->
            type.annotations.any { it.nameAsString == "JeiPlugin" } &&
                type.implementedTypes.any { surface.typing.isTypeName(it.nameWithScope, "mezz.jei.api.IModPlugin") }
        } ?: return source
        if (plugin.methods.any { it.nameAsString == "registerItemSubtypes" }) return source
        val method = buildString {
            appendLine()
            appendLine("    @Override")
            appendLine("    public void registerItemSubtypes(mezz.jei.api.registration.ISubtypeRegistration registration) {")
            for (variant in variants.sortedWith(compareBy(JeiVariant::item, JeiVariant::kind))) {
                val component = when (variant.kind) {
                    VariantKind.UNBREAKABLE -> """stack.has(net.minecraft.core.component.DataComponents.UNBREAKABLE) ? "unbreakable" : """""
                    VariantKind.ENTITY_VARIANT -> """stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag().getCompound("EntityTag").getString("variant")"""
                }
                appendLine("        registration.registerSubtypeInterpreter(${variant.item}, new mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter<net.minecraft.world.item.ItemStack>() {")
                appendLine("            public Object getSubtypeData(net.minecraft.world.item.ItemStack stack, mezz.jei.api.ingredients.subtypes.UidContext context) {")
                appendLine("                String key = getLegacyStringSubtypeInfo(stack, context);")
                appendLine("                return key.isEmpty() ? null : key;")
                appendLine("            }")
                appendLine("            public String getLegacyStringSubtypeInfo(net.minecraft.world.item.ItemStack stack, mezz.jei.api.ingredients.subtypes.UidContext context) {")
                appendLine("                return $component;")
                appendLine("            }")
                appendLine("        });")
            }
            appendLine("    }")
        }
        surface.insert(surface.end(plugin) - 1, method.replace("\n", surface.newline))
        return surface.apply() ?: source
    }

    private fun loreLine(serialized: String): String? {
        val data = runCatching { Json.parseToJsonElement(serialized) as? JsonObject }.getOrNull() ?: return null
        if (data.keys.any { it !in setOf("text", "translate", "italic", "color") }) return null
        val contentKey = data.keys.singleOrNull { it == "text" || it == "translate" } ?: return null
        val content = (data[contentKey] as? JsonPrimitive)?.takeIf { it.isString } ?: return null
        val factory = if (contentKey == "translate") "translatable" else "literal"
        var line = "net.minecraft.network.chat.Component.$factory($content)"
        if ("color" in data) {
            val color = (data["color"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (color !in setOf("black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple",
                    "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white")) return null
            line += ".withStyle(net.minecraft.ChatFormatting.${color.uppercase(java.util.Locale.ROOT)})"
        }
        if ("italic" in data) {
            val italic = (data["italic"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
            line += ".withStyle(style -> style.withItalic($italic))"
        }
        return line
    }

    private fun fresh(surface: RecipeSurfaceSource, statement: Statement, name: String, type: String, arity: Int): Boolean {
        val variable = variable(statement) ?: return false
        val constructor = variable.initializer.orElse(null) as? ObjectCreationExpr ?: return false
        return variable.nameAsString == name && surface.typing.isTypeName(variable.typeAsString, type) &&
            surface.typing.isTypeName(constructor.type.nameWithScope, type) &&
            constructor.arguments.size == arity && constructor.anonymousClassBody.isEmpty
    }

    private fun put(call: MethodCallExpr, receiver: String, key: String): String? =
        if (scope(call) == receiver && call.nameAsString == "put" && call.arguments.size == 2 && quoted(call.getArgument(0)) == key)
            name(call.getArgument(1)) else null

    private fun call(statement: Statement?) = (statement as? ExpressionStmt)?.expression as? MethodCallExpr
    private fun variable(statement: Statement) = ((statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr)
        ?.variables?.singleOrNull()
    private fun name(expression: Expression?) = (expression as? NameExpr)?.nameAsString
    private fun scope(call: MethodCallExpr) = name(call.scope.orElse(null))
    private fun quoted(expression: Expression) = (expression as? StringLiteralExpr)?.asString()
}
