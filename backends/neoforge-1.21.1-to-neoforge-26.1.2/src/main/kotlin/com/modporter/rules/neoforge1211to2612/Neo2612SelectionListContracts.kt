package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ThisExpr

/** Restore the 1.21.1 selection callback arguments from the new per-entry layout. */
internal object Neo2612SelectionListContracts {
    private const val ROOT = "net.minecraft.client.gui.components."
    private const val GUI = "net.minecraft.client.gui.GuiGraphics"
    private const val TARGET = "net.minecraft.client.gui.GuiGraphicsExtractor"
    private val lists = setOf(ROOT + "ObjectSelectionList", ROOT + "AbstractSelectionList", ROOT + "ContainerObjectSelectionList")
    private val entries = lists.map { "$it.Entry" }.toSet()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val base = owner.extendedTypes.singleOrNull() ?: continue
            if (base.nameAsString !in setOf("ObjectSelectionList", "AbstractSelectionList", "ContainerObjectSelectionList", "Entry") &&
                owner.getMethodsByName("render").none { it.parameters.size == 10 && it.isAnnotationPresent("Override") }) continue
            val reference = runCatching { base.resolve().asReferenceType() }.getOrNull() ?: continue
            val parent = reference.qualifiedName
            // Mod entry hierarchies often introduce an abstract entry and a
            // generic widget entry before implementing the list callback.
            val entryOwner = parent in entries || parent !in lists &&
                runCatching { reference.allAncestors.any { it.qualifiedName in entries } }.getOrDefault(false)
            if (parent !in lists && !entryOwner) continue
            for (method in owner.methods.toList()) {
                if (method.isStatic || !method.type.isVoidType || !method.isAnnotationPresent("Override")) continue
                val params = method.parameters
                if (params.isEmpty() || runCatching { params[0].type.resolve().describe() }.getOrNull() != GUI) continue
                val tail = params.drop(1).map { it.type.asString() }
                val name = method.nameAsString
                if (entryOwner) {
                    if (name == "render" && tail == List(7) { "int" } + listOf("boolean", "float")) {
                        actions += bridge(owner, method, "extractContent", """
                            @Override public void extractContent($TARGET g, int x, int y, boolean hovered, float partial) {
                                this.render(g, this.list.children().indexOf(this), this.getContentY(), this.getContentX(),
                                    this.getWidth(), this.getContentHeight(), x, y, hovered, partial);
                            }
                        """)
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
            if (parent !in lists) continue
            var selected = false
            for (call in owner.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null)
                val local = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === owner
                if (!(local && (scope == null || scope is ThisExpr && scope.typeName.isEmpty)) &&
                    !(scope is ThisExpr && scope.typeName.orElse(null)?.identifier == owner.nameAsString)) continue
                if (owner.getMethodsByName(call.nameAsString).isNotEmpty()) continue
                if (call.arguments.isEmpty()) {
                    when (call.nameAsString) {
                        "getMaxScroll" -> actions += { call.setName("maxScrollAmount") }
                        "getScrollAmount" -> actions += { call.setName("scrollAmount") }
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
