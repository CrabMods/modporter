package com.modporter.rules.forge189to1122

import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.ClassTree
import com.sun.source.tree.ExpressionStatementTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.LambdaExpressionTree
import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.Tree
import com.sun.source.tree.VariableTree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** Proves only the system packet's one translation operand; no general chat component migration. */
internal class TypedChatTranslationOperand(
    private val file: Path,
    private val unit: CompilationUnitTree,
    private val trees: Trees,
    private val source: String,
    target: Boolean
) {
    private val translation = if (target) newTranslation else oldTranslation
    private val movedTranslation = if (target) oldTranslation else newTranslation
    private val formatting = if (target) newFormatting else oldFormatting
    private val movedFormatting = if (target) oldFormatting else newFormatting
    private val style = if (target) "net.minecraft.util.text.Style" else "net.minecraft.util.ChatStyle"
    private val styleOwner = if (target) "net.minecraft.util.text.TextComponentBase" else "net.minecraft.util.ChatComponentStyle"
    private val styleName = if (target) "getStyle" else "getChatStyle"
    private val movedStyleName = if (target) "getChatStyle" else "getStyle"
    private val locals = mutableMapOf<VariableElement, TreePath>()
    private val usedLocals = mutableSetOf<VariableElement>()
    private val formattedLocals = mutableSetOf<VariableElement>()
    private val accepted = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())
    private val reads = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())
    private val sites = mutableListOf<TypedConstructionContract.Site>()

    init {
        object : TreePathScanner<Unit, Unit>() {
            override fun visitVariable(t: VariableTree, p: Unit?) {
                val v = trees.getElement(currentPath) as? VariableElement
                if (v?.kind == ElementKind.LOCAL_VARIABLE) locals[v] = currentPath
                super.visitVariable(t, p)
            }
        }.scan(unit, null)
    }

    private fun native(e: Element?, owner: String) =
        e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null

    private fun typed(path: TreePath, owner: String) = native(trees.getElement(path), owner)

    private fun owner(m: ExecutableElement, owner: String, method: String) =
        m.kind == ElementKind.METHOD && m.simpleName.contentEquals(method) &&
            m.modifiers == setOf(Modifier.PUBLIC) && native(m.enclosingElement, owner)

    private fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit,t).toInt()
    private fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit,t).toInt()
    private fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
    private fun hold(t: Tree, message: String): Nothing =
        throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),message)

    private fun add(t: Tree, from: String, to: String, kind: TypedConstructionContract.Kind, terminal: Boolean = false) {
        if (!accepted.add(t)) return
        val finish = end(t)
        val at = if (terminal) finish-from.length else start(t)
        if (at < start(t) || finish !in (at+1)..source.length)
            hold(t,"No exact native translation source range")
        val raw = source.substring(at,finish)
        val next = when {
            raw == from -> to
            !terminal && kind !in importKinds && raw == from.substringAfterLast('.') -> to.substringAfterLast('.')
            else -> hold(t,"Alternate native translation spelling is outside this profile")
        }
        sites += TypedConstructionContract.Site(at,finish,next,line(t),kind)
    }

    private fun enclosingMethod(path: TreePath): Tree? {
        for (p in generateSequence(path) { it.parentPath }) {
            if (p.leaf is LambdaExpressionTree || p.leaf is ClassTree) return null
            if (p.leaf is MethodTree) return p.leaf
        }
        return null
    }

    private fun fresh(path: TreePath) {
        val t = path.leaf as? NewClassTree ?: hold(path.leaf,"Expected a fresh stock translation component")
        val m = trees.getElement(path) as? ExecutableElement
        if (t.classBody != null || t.enclosingExpression != null || t.typeArguments.isNotEmpty() ||
            m?.kind != ElementKind.CONSTRUCTOR || !native(m.enclosingElement,translation) ||
            m.modifiers != setOf(Modifier.PUBLIC) || !m.isVarArgs ||
            m.parameters.map { it.asType().toString() } != listOf("java.lang.String","java.lang.Object[]") ||
            t.arguments.size != 2 || (t.arguments.first() as? LiteralTree)?.value !is String ||
            trees.getTypeMirror(TreePath(path,t.arguments[1]))?.kind != TypeKind.INT)
            hold(t,"Only a fresh stock translation with a literal key and one exact int argument is supported")
        add(t.identifier,translation,movedTranslation,TypedConstructionContract.Kind.TRANSLATION_CONSTRUCTOR)
    }

    fun accept(path: TreePath) {
        if (path.leaf is NewClassTree) return fresh(path)
        val v = trees.getElement(path) as? VariableElement ?: hold(path.leaf,"Open translation component")
        val declPath = locals[v] ?: hold(path.leaf,"Translation component is not a closed local")
        val decl = declPath.leaf as VariableTree
        val init = decl.initializer ?: hold(decl,"Translation local requires its own fresh initializer")
        if (path.leaf !is IdentifierTree || !typed(TreePath(declPath,decl.type),translation) ||
            enclosingMethod(path) == null || enclosingMethod(path) !== enclosingMethod(declPath))
            hold(path.leaf,"Translation component must stay in the declaring lexical method")
        fresh(TreePath(declPath,init))
        add(decl.type,translation,movedTranslation,TypedConstructionContract.Kind.TRANSLATION_LOCAL)
        if (!usedLocals.add(v)) hold(path.leaf,"Translation local can feed only one direct native system packet")
        reads += path.leaf
    }

    fun finish(): List<TypedConstructionContract.Site> {
        object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(t: ImportTree,p: Unit?) {
                val qualified = t.qualifiedIdentifier
                val q = TreePath(currentPath,qualified)
                if (!t.isStatic && typed(q,translation))
                    add(qualified,translation,movedTranslation,TypedConstructionContract.Kind.TRANSLATION_IMPORT)
                if (!t.isStatic && typed(q,formatting))
                    add(qualified,formatting,movedFormatting,TypedConstructionContract.Kind.FORMAT_IMPORT)
                super.visitImport(t,p)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree,p: Unit?) {
                val call = currentPath
                val select = t.methodSelect as? MemberSelectTree
                val getter = select?.expression as? MethodInvocationTree
                val access = getter?.methodSelect as? MemberSelectTree
                if (select != null && getter != null && access != null) {
                    val stylePath = TreePath(TreePath(call,select),getter)
                    val refPath = TreePath(TreePath(stylePath,access),access.expression)
                    val local = trees.getElement(refPath) as? VariableElement
                    if (local in usedLocals) {
                        val setter = trees.getElement(call) as? ExecutableElement
                        val get = trees.getElement(stylePath) as? ExecutableElement
                        val color = t.arguments.singleOrNull() as? MemberSelectTree
                        if (setter == null || get == null || color == null || local == null ||
                            call.parentPath?.leaf !is ExpressionStatementTree || refPath.leaf !is IdentifierTree ||
                            enclosingMethod(refPath) == null || enclosingMethod(refPath) !== enclosingMethod(locals.getValue(local)) ||
                            t.typeArguments.isNotEmpty() || getter.typeArguments.isNotEmpty() || getter.arguments.isNotEmpty() ||
                            !owner(get,styleOwner,styleName) || get.parameters.isNotEmpty() ||
                            !native((get.returnType as? DeclaredType)?.asElement(),style) ||
                            !owner(setter,style,"setColor") ||
                            !native((setter.parameters.singleOrNull()?.asType() as? DeclaredType)?.asElement(),formatting) ||
                            !native((setter.returnType as? DeclaredType)?.asElement(),style))
                            hold(t,"Only a standalone exact native translation style color call is supported")
                        val colorPath = TreePath(call,color)
                        val field = trees.getElement(colorPath) as? VariableElement
                        if (field?.kind != ElementKind.ENUM_CONSTANT || !native(field.enclosingElement,formatting) ||
                            field.simpleName.toString() !in approvedColors || !typed(TreePath(colorPath,color.expression),formatting))
                            hold(t,"Only a proved stock formatting color constant may style this packet")
                        if (!formattedLocals.add(local))
                            hold(t,"Only one standalone styling call is supported for this translation local")
                        reads += refPath.leaf
                        add(access,styleName,movedStyleName,TypedConstructionContract.Kind.TRANSLATION_STYLE,true)
                        add(color.expression,formatting,movedFormatting,TypedConstructionContract.Kind.FORMAT_OWNER)
                    }
                }
                super.visitMethodInvocation(t,p)
            }
        }.scan(unit,null)
        object : TreePathScanner<Unit, Unit>() {
            private fun verify(t: Tree) {
                if (t !in accepted && (typed(currentPath,translation) || typed(currentPath,formatting)))
                    hold(t,"Open native translation or formatting type use is outside the system packet profile")
                if (trees.getElement(currentPath) in usedLocals && t !in reads)
                    hold(t,"Translation local is observed, captured or reassigned")
            }
            override fun visitIdentifier(t: IdentifierTree,p: Unit?) {
                verify(t)
                super.visitIdentifier(t,p)
            }
            override fun visitMemberSelect(t: MemberSelectTree,p: Unit?) {
                verify(t)
                super.visitMemberSelect(t,p)
            }
        }.scan(unit,null)
        if (sites.any { it.kind == TypedConstructionContract.Kind.TRANSLATION_IMPORT } &&
            sites.none { it.kind == TypedConstructionContract.Kind.TRANSLATION_CONSTRUCTOR })
            hold(unit.imports.first(),"No accepted native system translation packet in this translation source")
        if (sites.any { it.kind == TypedConstructionContract.Kind.FORMAT_IMPORT } &&
            sites.none { it.kind == TypedConstructionContract.Kind.FORMAT_OWNER })
            hold(unit.imports.first(),"No accepted native formatting color use")
        return sites
    }

    companion object {
        private const val oldTranslation = "net.minecraft.util.ChatComponentTranslation"
        private const val newTranslation = "net.minecraft.util.text.TextComponentTranslation"
        private const val oldFormatting = "net.minecraft.util.EnumChatFormatting"
        private const val newFormatting = "net.minecraft.util.text.TextFormatting"
        private val approvedColors = setOf("RED","WHITE","BLUE")
        private val importKinds = setOf(TypedConstructionContract.Kind.TRANSLATION_IMPORT,TypedConstructionContract.Kind.FORMAT_IMPORT)
    }
}
