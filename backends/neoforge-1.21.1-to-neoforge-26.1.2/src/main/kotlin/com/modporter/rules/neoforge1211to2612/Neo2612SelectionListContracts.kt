package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr

/** Restore the 1.21.1 selection callback arguments from the new per-entry layout. */
internal object Neo2612SelectionListContracts {
    private const val ROOT = "net.minecraft.client.gui.components."
    private const val GUI = "net.minecraft.client.gui.GuiGraphics"
    private const val TARGET = "net.minecraft.client.gui.GuiGraphicsExtractor"
    private const val SCROLL_AREA = ROOT + "AbstractScrollArea"
    private val lists = setOf(ROOT + "ObjectSelectionList", ROOT + "AbstractSelectionList", ROOT + "ContainerObjectSelectionList")
    private val entries = lists.map { "$it.Entry" }.toSet()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val handledScrollCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val base = owner.extendedTypes.singleOrNull() ?: continue
            if (base.nameAsString !in setOf("ObjectSelectionList", "AbstractSelectionList", "ContainerObjectSelectionList", "Entry") &&
                owner.getMethodsByName("render").none { it.parameters.size == 10 && it.isAnnotationPresent("Override") } &&
                owner.getMethodsByName("renderBack").none { it.parameters.size == 10 && it.isAnnotationPresent("Override") }) continue
            val reference = runCatching { base.resolve().asReferenceType() }.getOrNull() ?: continue
            val parent = reference.qualifiedName
            val listOwner = parent in lists ||
                runCatching { reference.allAncestors.any { it.qualifiedName in lists } }.getOrDefault(false)
            // Mod entry hierarchies often introduce an abstract entry and a
            // generic widget entry before implementing the list callback.
            val entryOwner = parent in entries || !listOwner &&
                runCatching { reference.allAncestors.any { it.qualifiedName in entries } }.getOrDefault(false)
            if (!listOwner && !entryOwner) continue
            var entryRenderMethod: MethodDeclaration? = null
            var entryRenderBackMethod: MethodDeclaration? = null
            for (method in owner.methods.toList()) {
                if (method.isStatic || !method.type.isVoidType || !method.isAnnotationPresent("Override")) continue
                val params = method.parameters
                if (params.isEmpty() || runCatching { params[0].type.resolve().describe() }.getOrNull() != GUI) continue
                val tail = params.drop(1).map { it.type.asString() }
                val name = method.nameAsString
                if (entryOwner) {
                    if (name == "render" && tail == List(7) { "int" } + listOf("boolean", "float")) {
                        entryRenderMethod = method
                    } else if (name == "renderBack" && tail == List(7) { "int" } + listOf("boolean", "float")) {
                        entryRenderBackMethod = method
                    }
                    continue
                }
                when {
                    name in setOf("renderListBackground", "renderListSeparators") && tail.isEmpty() -> {
                        val renamed = name.replaceFirst("render", "extract")
                        val supers = method.findAll(MethodCallExpr::class.java).filter {
                            it.scope.orElse(null)?.isSuperExpr == true && it.nameAsString == name && it.arguments.size == 1
                        }
                        actions += {
                            method.setName(renamed)
                            supers.forEach { it.setName(renamed) }
                        }
                    }
                    name == "renderSelection" && tail == List(5) { "int" } -> {
                        val entry = base.typeArguments.orElseThrow().single()
                        actions += bridge(owner, method, "extractSelection", """
                            @Override protected void extractSelection($TARGET g, $entry entry, int outline) {
                                this.renderSelection(g, entry.getContentY(), entry.getWidth(), entry.getContentHeight(), outline, -16777216);
                            }
                        """)
                    }
                    name == "renderDecorations" && tail == listOf("int", "int") -> {
                        actions += bridge(owner, method, "extractScrollbar", """
                            @Override protected void extractScrollbar($TARGET g, int x, int y) {
                                super.extractScrollbar(g, x, y);
                                this.renderDecorations(g, x, y);
                            }
                        """)
                    }
                }
            }
            if (entryOwner) {
                if (entryRenderMethod != null || entryRenderBackMethod != null) {
                    val renderCall = "this.render(g, this.list.children().indexOf(this), this.getContentY(), this.getContentX(), this.getWidth(), this.getContentHeight(), x, y, hovered, partial);"
                    val renderBackCall = "this.renderBack(g, this.list.children().indexOf(this), this.getContentY(), this.getContentX(), this.getWidth(), this.getContentHeight(), x, y, hovered, partial);"
                    val bodyStmts = when {
                        entryRenderBackMethod != null && entryRenderMethod != null -> "$renderBackCall\n$renderCall"
                        entryRenderBackMethod != null -> if (parent !in entries) "$renderBackCall\nsuper.extractContent(g, x, y, hovered, partial);" else renderBackCall
                        else -> renderCall
                    }
                    require(owner.getMethodsByName("extractContent").isEmpty()) { "Ambiguous selection list callback: extractContent" }
                    val rMethod = entryRenderMethod
                    val rbMethod = entryRenderBackMethod
                    actions += {
                        rMethod?.getAnnotationByName("Override")?.ifPresent { it.remove() }
                        rbMethod?.getAnnotationByName("Override")?.ifPresent { it.remove() }
                        owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                            @Override public void extractContent($TARGET g, int x, int y, boolean hovered, float partial) {
                                $bodyStmts
                            }
                        """.trimIndent()))
                    }
                }
                continue
            }
            if (!listOwner) continue
            // 1.21.1 AbstractSelectionList#itemHeight -> 26.1.2 defaultEntryHeight.
            val declaresOwnItemHeight = owner.fields.any { f -> f.variables.any { it.nameAsString == "itemHeight" } }
            if (!declaresOwnItemHeight) {
                for (fa in owner.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString != "itemHeight") continue
                    if (fa.scope !is ThisExpr && fa.scope !is SuperExpr) continue
                    val resolved = runCatching { fa.resolve() }.getOrNull()
                    if (resolved != null && (!resolved.isField || resolved.asField().declaringType().qualifiedName !in lists)) continue
                    actions += { fa.setName("defaultEntryHeight") }
                }
                for (ne in owner.findAll(NameExpr::class.java)) {
                    if (ne.nameAsString != "itemHeight") continue
                    val resolved = runCatching { ne.resolve() }.getOrNull() ?: continue
                    if (resolved.isField && resolved.asField().declaringType().qualifiedName in lists) {
                        actions += { ne.setName("defaultEntryHeight") }
                    }
                }
            }
            var selected = false
            for (call in owner.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null)
                val local = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === owner
                if (!(local && (scope == null || scope is ThisExpr && scope.typeName.isEmpty)) &&
                    !(scope is ThisExpr && scope.typeName.orElse(null)?.identifier == owner.nameAsString)) continue
                if (owner.getMethodsByName(call.nameAsString).isNotEmpty()) continue
                if (call.arguments.isEmpty()) {
                    when (call.nameAsString) {
                        "getMaxScroll" -> { handledScrollCalls += call; actions += { call.setName("maxScrollAmount") } }
                        "getScrollAmount" -> { handledScrollCalls += call; actions += { call.setName("scrollAmount") } }
                        "getMaxPosition" -> actions += {
                            val prefix = scope?.let { "$it." } ?: ""
                            check(call.replace(StaticJavaParser.parseExpression("(" + prefix + "contentHeight() - 4)")))
                        }
                    }
                }
                if (call.nameAsString == "isSelectedItem" && call.arguments.size == 1) selected = true
            }
            if (selected) actions += {
                owner.addMember(StaticJavaParser.parseMethodDeclaration("""
                    protected boolean isSelectedItem(int index) {
                        return java.util.Objects.equals(this.getSelected(), this.children().get(index));
                    }
                """.trimIndent()))
            }
        }
        // External list.getScrollAmount() / list.getMaxScroll() on AbstractSelectionList / AbstractScrollArea subtypes.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in handledScrollCalls || call.arguments.isNotEmpty()) continue
            val targetName = when (call.nameAsString) {
                "getScrollAmount" -> "scrollAmount"
                "getMaxScroll" -> "maxScrollAmount"
                else -> continue
            }
            val scope = call.scope.orElse(null) ?: continue
            val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
            val decl = scopeType.typeDeclaration.orElse(null) ?: continue
            val isScrollable = decl.qualifiedName in lists || decl.qualifiedName == SCROLL_AREA ||
                runCatching { decl.allAncestors.any { it.qualifiedName in lists || it.qualifiedName == SCROLL_AREA } }.getOrDefault(false)
            if (!isScrollable) continue
            val methodDecl = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
            if (methodDecl != null && methodDecl !in lists && methodDecl != SCROLL_AREA) continue
            actions += { call.setName(targetName) }
        }
        return actions
    }

    private fun bridge(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration, target: String, body: String): () -> Unit {
        require(owner.getMethodsByName(target).isEmpty()) { "Ambiguous selection list callback: $target" }
        return {
            method.getAnnotationByName("Override").ifPresent { it.remove() }
            owner.addMember(StaticJavaParser.parseMethodDeclaration(body.trimIndent()))
        }
    }
}
