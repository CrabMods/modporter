package com.modporter.rules.forge189to1122

import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.ClassTree
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.LambdaExpressionTree
import com.sun.source.tree.VariableTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.NewClassTree
import com.sun.source.tree.Tree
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

/** An explicitly proven native object construction, not a general textual type mapping. */
internal data class TypedConstructionContract(
    val oldOwner: String,
    val targetOwner: String,
    val parameters: List<String>,
    val connection: ConnectionConsumer,
    val targetParameters: List<String> = parameters,
    val blockPosition: BlockPosition? = null,
    val systemTranslation: Boolean = false
) {
    data class ConnectionConsumer(
        val declaringType: String,
        val methodName: String,
        val parameterType: String,
        val receiverOwner: String,
        val oldReceiverField: String,
        val targetReceiverField: String
    )

    /** Optional strict position leaf; never a general BlockPos type migration. */
    data class BlockPosition(val oldOwner: String, val newOwner: String)

    enum class Kind {
        IMPORT, CONSTRUCTOR, POSITION_IMPORT, POSITION_CONSTRUCTOR, POSITION_LOCAL,
        TRANSLATION_IMPORT, TRANSLATION_CONSTRUCTOR, TRANSLATION_LOCAL, TRANSLATION_STYLE, FORMAT_IMPORT, FORMAT_OWNER, DIRECT_CONNECTION
    }
    data class Site(val start: Int, val end: Int, val replacement: String, val line: Int, val kind: Kind)

    fun select(file: Path, unit: CompilationUnitTree, trees: Trees, source: String, target: Boolean): List<Site> =
        selectWithConnection(file, unit, trees, source, target, false)

    fun selectWithConnection(file: Path, unit: CompilationUnitTree, trees: Trees, source: String, target: Boolean,
                             includeConnection: Boolean): List<Site> {
        val owner = if (target) targetOwner else oldOwner
        val replacementOwner = if (target) oldOwner else targetOwner
        val sites = mutableListOf<Site>()
        val translation = if (systemTranslation) TypedChatTranslationOperand(file,unit,trees,source,target) else null
        val accepted = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())

        fun native(e: Element?, name: String) =
            e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e) == null
        fun stock(e: Element?) = native(e, owner)
        val positionOwner = blockPosition?.let { if (target) it.newOwner else it.oldOwner }
        val newPositionOwner = blockPosition?.let { if (target) it.oldOwner else it.newOwner }
        val localDefinitions = mutableMapOf<VariableElement, TreePath>()
        val usedLocals = mutableSetOf<VariableElement>()
        val positionReads = Collections.newSetFromMap(IdentityHashMap<Tree, Boolean>())
        if (positionOwner != null) object : TreePathScanner<Unit, Unit>() {
            override fun visitVariable(node: VariableTree, ignored: Unit?) {
                val variable = trees.getElement(currentPath) as? VariableElement
                if (variable?.kind == ElementKind.LOCAL_VARIABLE) localDefinitions[variable] = currentPath
                super.visitVariable(node, ignored)
            }
        }.scan(unit, null)
        fun nativeDirectConsumer(path: TreePath, node: NewClassTree): Boolean {
            val parent = path.parentPath ?: return false
            val call = parent.leaf as? MethodInvocationTree ?: return false
            if (call.arguments.singleOrNull() !== node || call.typeArguments.isNotEmpty()) return false
            val method = trees.getElement(parent) as? ExecutableElement ?: return false
            if (method.kind != ElementKind.METHOD || !method.simpleName.contentEquals(connection.methodName) ||
                method.modifiers != setOf(Modifier.PUBLIC) || method.isVarArgs ||
                method.returnType.kind != TypeKind.VOID || !native(method.enclosingElement, connection.declaringType))
                return false
            val param = method.parameters.singleOrNull()?.asType() as? DeclaredType ?: return false
            if (!native(param.asElement(), connection.parameterType)) return false
            val selection = call.methodSelect as? MemberSelectTree ?: return false
            val receiver = selection.expression as? MemberSelectTree ?: return false
            val field = trees.getElement(TreePath(TreePath(parent, selection), receiver)) as? VariableElement ?: return false
            val name = if (target) connection.targetReceiverField else connection.oldReceiverField
            val matches = field.kind == ElementKind.FIELD && field.simpleName.contentEquals(name) &&
                field.modifiers == setOf(Modifier.PUBLIC) && native(field.enclosingElement, connection.receiverOwner) &&
                native((field.asType() as? DeclaredType)?.asElement(), connection.declaringType)
            if (matches && includeConnection) {
                val end = trees.sourcePositions.getEndPosition(unit, receiver).toInt()
                val start = end - name.length
                if (start < 1 || end > source.length || source.substring(start-1,end) != ".$name") return false
                val other = if (target) connection.oldReceiverField else connection.targetReceiverField
                sites += Site(start,end,other,unit.lineMap.getLineNumber(start.toLong()).toInt(),Kind.DIRECT_CONNECTION)
            }
            return matches
        }
        fun line(node: Tree): Int {
            val start = trees.sourcePositions.getStartPosition(unit, node)
            require(start in 0L until source.length.toLong()) { "No exact source position for $owner" }
            return unit.lineMap.getLineNumber(start).toInt()
        }
        fun held(node: Tree, reason: String): Nothing =
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(node), reason)

        fun record(node: Tree, kind: Kind, from: String = owner, to: String = replacementOwner) {
            val start = trees.sourcePositions.getStartPosition(unit, node).toInt()
            val end = trees.sourcePositions.getEndPosition(unit, node).toInt()
            require(start >= 0 && end in (start + 1)..source.length) { "No exact source span for $owner" }
            val before = source.substring(start, end)
            val after = when {
                before == from -> to
                kind !in setOf(Kind.IMPORT, Kind.POSITION_IMPORT) && before == from.substringAfterLast('.') ->
                    to.substringAfterLast('.')
                else -> held(node, "Alternate spelling of $from is outside the exact constructor profile")
            }
            check(accepted.add(node))
            sites.add(Site(start, end, after, line(node), kind))
        }

        fun exactPositionType(path: TreePath) =
            positionOwner?.let { native(trees.getElement(path), it) } == true

        fun recordPosition(node: Tree, kind: Kind) {
            if (node !in accepted) record(node, kind, requireNotNull(positionOwner), requireNotNull(newPositionOwner))
        }

        fun freshPosition(path: TreePath) {
            val ctor = path.leaf as? NewClassTree ?: held(path.leaf, "Expected a fresh three-int stock BlockPos")
            val typed = trees.getElement(path) as? ExecutableElement
            if (ctor.classBody != null || ctor.enclosingExpression != null || ctor.typeArguments.isNotEmpty() ||
                typed?.kind != ElementKind.CONSTRUCTOR || !native(typed.enclosingElement, requireNotNull(positionOwner)) ||
                typed.modifiers != setOf(Modifier.PUBLIC) || typed.parameters.size != 3 ||
                typed.parameters.any { it.asType().kind != TypeKind.INT } || ctor.arguments.size != 3 ||
                ctor.arguments.any { trees.getTypeMirror(TreePath(path, it))?.kind != TypeKind.INT })
                held(ctor, "Expected an exact stock BlockPos(int,int,int) with three int expressions")
            recordPosition(ctor.identifier,Kind.POSITION_CONSTRUCTOR)
        }

        fun lexicalMethod(path: TreePath): Tree? {
            for (p in generateSequence(path) { it.parentPath }) {
                if (p.leaf is LambdaExpressionTree || p.leaf is ClassTree) return null
                if (p.leaf is MethodTree) return p.leaf
            }
            return null
        }

        fun positionReceiver(path: TreePath) {
            if (path.leaf is NewClassTree) {
                freshPosition(path)
                return
            }
            val local = trees.getElement(path) as? VariableElement
                ?: held(path.leaf, "Only a fresh or a closed local stock BlockPos is supported")
            val definition = localDefinitions[local]
                ?: held(path.leaf, "Open BlockPos receiver is outside the block update profile")
            val decl = definition.leaf as VariableTree
            val initializer = decl.initializer ?: held(decl, "Stock BlockPos local requires its own fresh initializer")
            if (path.leaf !is IdentifierTree || !exactPositionType(TreePath(definition,decl.type)) ||
                lexicalMethod(path) == null || lexicalMethod(path) !== lexicalMethod(definition))
                held(path.leaf, "Stock BlockPos receiver must be in its declaring lexical method")
            freshPosition(TreePath(definition,initializer))
            recordPosition(decl.type,Kind.POSITION_LOCAL)
            usedLocals += local
            positionReads += path.leaf
        }

        fun verifyPosition(path: TreePath) {
            val t = path.leaf
            if (t !is MethodInvocationTree) return positionReceiver(path)
            val member = t.methodSelect as? MemberSelectTree
                ?: held(t, "Only a direct stock BlockPos.offset(EnumFacing) is supported")
            val callee = trees.getElement(path) as? ExecutableElement
            val direction = t.arguments.singleOrNull() ?: held(t, "Expected exactly one stock EnumFacing")
            val directionType = (trees.getTypeMirror(TreePath(path,direction)) as? DeclaredType)?.asElement()
            if (t.typeArguments.isNotEmpty() || callee?.simpleName?.contentEquals("offset") != true ||
                !native(callee.enclosingElement,requireNotNull(positionOwner)) || callee.modifiers != setOf(Modifier.PUBLIC) ||
                callee.parameters.singleOrNull()?.asType()?.toString() != "net.minecraft.util.EnumFacing" ||
                !native(directionType,"net.minecraft.util.EnumFacing") ||
                !native((callee.returnType as? DeclaredType)?.asElement(),positionOwner))
                held(t, "Only exact stock BlockPos.offset(EnumFacing): BlockPos is supported")
            positionReceiver(TreePath(TreePath(path,member),member.expression))
        }

        val rootScanner = object : TreePathScanner<Unit, Unit>() {
            override fun visitImport(node: ImportTree, ignored: Unit?) {
                val selected = node.qualifiedIdentifier
                if (!node.isStatic && stock(trees.getElement(TreePath(currentPath, selected)))) {
                    record(selected, Kind.IMPORT)
                }
                if (!node.isStatic && exactPositionType(TreePath(currentPath,selected)))
                    recordPosition(selected,Kind.POSITION_IMPORT)
                super.visitImport(node, ignored)
            }
            override fun visitNewClass(node: NewClassTree, ignored: Unit?) {
                val id = node.identifier
                if (stock(trees.getElement(TreePath(currentPath, id)))) {
                    val caller = trees.getElement(currentPath) as? ExecutableElement
                    if (node.classBody != null || node.enclosingExpression != null || node.typeArguments.isNotEmpty() ||
                        caller?.kind != ElementKind.CONSTRUCTOR || !stock(caller.enclosingElement) ||
                        caller.modifiers != setOf(Modifier.PUBLIC) ||
                        caller.parameters.map { it.asType().toString() } != (if (target) targetParameters else parameters)) {
                        held(id, "Only the public stock $owner constructor $parameters is supported; no subclass or alternate constructor")
                    }
                    if (!nativeDirectConsumer(currentPath, node)) {
                        held(id, "Stock $owner construction must be the sole direct argument to the exact native player connection sendPacket")
                    }
                    if (positionOwner != null) {
                        val arg = node.arguments.getOrNull(1)
                            ?: held(node, "Stock block update requires its own position argument")
                        verifyPosition(TreePath(currentPath,arg))
                    }
                    translation?.accept(TreePath(currentPath,node.arguments.single()))
                    record(id, Kind.CONSTRUCTOR)
                }
                super.visitNewClass(node, ignored)
            }
        }
        rootScanner.scan(unit, null)

        object : TreePathScanner<Unit, Unit>() {
            override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                if (node !in accepted && stock(trees.getElement(currentPath)))
                    held(node, "Non-construction stock type use is outside the exact $owner constructor profile")
                if (node !in accepted && exactPositionType(currentPath))
                    held(node, "Open stock BlockPos type use is outside the block update profile")
                if (trees.getElement(currentPath) in usedLocals && node !in positionReads)
                    held(node, "Stock BlockPos local has an unproved consumer or reassignment")
                super.visitIdentifier(node, unused)
            }
            override fun visitMemberSelect(node: MemberSelectTree, unused: Unit?) {
                if (node !in accepted && stock(trees.getElement(currentPath)))
                    held(node, "Non-construction stock type use is outside the exact $owner constructor profile")
                if (node !in accepted && exactPositionType(currentPath))
                    held(node, "Open stock BlockPos type use is outside the block update profile")
                super.visitMemberSelect(node, unused)
            }
        }.scan(unit, null)
        if (sites.any { it.kind == Kind.IMPORT } && sites.none { it.kind == Kind.CONSTRUCTOR })
            throw ForgeTypedRegistryFieldPlanner.HeldField(file, sites.first().line,
                "No eligible native $owner construction in the file importing it")
        if (sites.any { it.kind == Kind.POSITION_IMPORT } && sites.none { it.kind == Kind.POSITION_CONSTRUCTOR })
            throw ForgeTypedRegistryFieldPlanner.HeldField(file,sites.first().line,
                "No checked position construction in source importing the stock BlockPos")
        return sites + translation?.finish().orEmpty()
    }
}
