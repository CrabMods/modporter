package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.NestingKind
import javax.lang.model.element.TypeElement
import javax.lang.model.type.TypeKind

/** Rebind only proven logical-side roles; never infer sides from names or walk parent groups. */
internal class Forge1165EffectiveSidePass private constructor(
    marker: Path, private val contract: Contract,
) : Forge1165FmlOwnerPass(
    marker, contract.id, 1, contract.title, contract.refusal, contract.change,
) {
    private enum class Contract(val id: String, val title: String, val refusal: String, val change: String) {
        PREDICATES(
            profile, "Forge typed native EffectiveSide predicates",
            "Require a direct typed EffectiveSide.get() predicate; mixed, escaped and reflective owners remain untouched",
            "Move the stock Forge side predicate without changing its thread group or duplicating any operation",
        ),
        THREADS(
            logicalThreadProfile, "Forge logical thread identity and immediate launches",
            "Require stock side checks or an immediate native lambda launch; no escaping thread or group",
            "Move native logical-side checks and thread launches without changing side, order or callback",
        ),
        RELAY(
            logicalRelayProfile, "Forge ABI-stable logical side forwarders",
            "Require a direct public static no-argument LogicalSide relay or a stock side predicate",
            "Retain the original public side descriptor and call site while moving the native reader",
        ),
    }

    constructor(marker: Path) : this(marker, Contract.PREDICATES)

    private val logicalThreads get() = contract == Contract.THREADS

    override fun openInputs(source: List<Path>, target: List<Path>) =
        if (logicalThreads) Forge1165TranslatableConstructorPass.openNativeLogicalThreadComponents(source.single(), target.single())
        else Forge1165TranslatableConstructorPass.openNativeFmlComponents(source.single(), target.single())

    override fun binder(
        task: JavacTask, trees: Trees, old: Boolean, execution: RuleExecution, ruleId: String,
    ): (Snapshot, CompilationUnitTree) -> Row {
        val tr = trees
        val ex = execution
        val owner=if(old)oldOwner else targetOwner
        val sideReader=requireNotNull(task.elements.getTypeElement(owner))
        val side=requireNotNull(task.elements.getTypeElement("net.minecraftforge.fml.LogicalSide"))
        require(tr.getPath(sideReader)==null && tr.getPath(side)==null && sideReader.kind==ElementKind.CLASS &&
            side.kind==ElementKind.ENUM) { "Authored source shadows stock Forge side types" }
        val method=sideReader.enclosedElements.filterIsInstance<ExecutableElement>().single {
            it.kind==ElementKind.METHOD && it.simpleName.contentEquals("get") && it.parameters.isEmpty() &&
                it.typeParameters.isEmpty() && !it.isVarArgs &&
                it.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                task.types.isSameType(it.returnType,side.asType())
        }
        val methods=setOf("isClient","isServer").associateWith { n ->
            side.enclosedElements.filterIsInstance<ExecutableElement>().single {
                it.kind==ElementKind.METHOD && it.simpleName.contentEquals(n) && it.parameters.isEmpty() &&
                    it.typeParameters.isEmpty() && !it.isVarArgs && Modifier.PUBLIC in it.modifiers &&
                    Modifier.STATIC !in it.modifiers && it.returnType.kind==TypeKind.BOOLEAN
            }
        }
        val threads = if (logicalThreads) Forge1165LogicalThreadBindings(task, tr, old, side) else null
        if (contract == Contract.RELAY) {
            require(task.elements.getBinaryName(side).contentEquals("net.minecraftforge.fml.LogicalSide") &&
                side.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.FINAL)) &&
                side.enclosedElements.filter { it.kind == ElementKind.ENUM_CONSTANT }
                    .map { it.simpleName.toString() } == listOf("CLIENT", "SERVER")) {
                "The native return type must retain its binary name and logical side constants"
            }
        }
        val owners = listOfNotNull(owner, threads?.owner)
        return { f, u ->
            val pos = tr.sourcePositions
            fun span(t:Tree):IntRange? {
                val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
            }
            fun mark(t:Tree)=ex.match(ruleId,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
            val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>();val scanned=mutableListOf<TreePath>()
            val covered=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
            val pkg = u.packageName?.toString().orEmpty()
            var blocked = pkg == "net.minecraftforge" || pkg.startsWith("net.minecraftforge.")
            object:TreePathScanner<Unit,Unit>() {
                override fun visitImport(t:ImportTree,x:Unit) {
                    val q=t.qualifiedIdentifier.toString()
                    if(q.substringAfterLast('.')=="net")blocked=true
                    val imported = owners.firstOrNull { q == it || q.startsWith("$it.") }
                    if (threads != null && q == owner.substringBeforeLast('.') + ".*") {
                        blocked = true
                        hits.add(Hit(mark(t), null, emptyList()))
                    }
                    if (imported != null) {
                        val r=span(t)
                        if(t.isStatic || q!=imported || r==null ||
                            !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(imported)+"[ \t]*;"))) {
                            blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                        } else if(old) imports.add(Edit(r.first,r.last+1,""))
                    }
                }
                override fun visitClass(t:ClassTree,x:Unit) {
                    if(t.simpleName.contentEquals("net"))blocked=true
                    super.visitClass(t,x)
                }
                override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                    if(t.name.contentEquals("net"))blocked=true
                    super.visitTypeParameter(t,x)
                }
                override fun visitVariable(t:VariableTree,x:Unit) {
                    if(t.name.contentEquals("net"))blocked=true
                    super.visitVariable(t,x)
                }
                private fun recordReader(path: TreePath, site: Tree, role: String) {
                    val reader = path.leaf as? MethodInvocationTree ?: return
                    val get = reader.methodSelect as? MemberSelectTree ?: return
                    if (reader.arguments.isNotEmpty() || reader.typeArguments.isNotEmpty()) return
                    val selected = TreePath(path, get)
                    val qualifier = TreePath(selected, get.expression)
                    val range = span(qualifier.leaf) ?: return
                    if (tr.getElement(selected) != method || tr.getElement(qualifier) != sideReader ||
                        f.text.substring(range) !in setOf(owner, owner.substringAfterLast('.'))) return
                    covered.add(get)
                    covered.add(qualifier.leaf)
                    val edits = if (old) listOf(Edit(range.first, range.last + 1, targetOwner)) else emptyList()
                    hits.add(Hit(mark(site), role, edits))
                }
                // Accept the public method as a closed forwarding site, not any expression
                // that happens to return a side. Preserve its full erased linkage on both ends.
                private fun relayRole(reader: TreePath): String? {
                    val exit = reader.parentPath ?: return null
                    val returned = exit.leaf as? ReturnTree ?: return null
                    if (returned.expression !== reader.leaf) return null
                    val body = exit.parentPath ?: return null
                    val block = body.leaf as? BlockTree ?: return null
                    if (block.statements.singleOrNull() !== returned) return null
                    val declaration = body.parentPath ?: return null
                    val tree = declaration.leaf as? MethodTree ?: return null
                    val member = tr.getElement(declaration) as? ExecutableElement ?: return null
                    val declaringType = member.enclosingElement as? TypeElement ?: return null
                    if (tree.body !== block || member.kind != ElementKind.METHOD ||
                        member.modifiers != setOf(Modifier.PUBLIC, Modifier.STATIC) ||
                        member.parameters.isNotEmpty() || member.typeParameters.isNotEmpty() ||
                        member.annotationMirrors.isNotEmpty() || member.thrownTypes.isNotEmpty() ||
                        !task.types.isSameType(member.returnType, side.asType()) ||
                        declaringType.kind != ElementKind.CLASS || declaringType.nestingKind != NestingKind.TOP_LEVEL ||
                        Modifier.PUBLIC !in declaringType.modifiers || declaringType.typeParameters.isNotEmpty()) return null
                    return "relay:${task.elements.getBinaryName(declaringType)}.${member.simpleName}()Lnet/minecraftforge/fml/LogicalSide;"
                }

                override fun visitMethodInvocation(t: MethodInvocationTree, x: Unit) {
                    val sel = t.methodSelect as? MemberSelectTree
                    if (sel != null && t.arguments.isEmpty() && t.typeArguments.isEmpty()) {
                        val selected = TreePath(currentPath, sel)
                        val predicate = sel.identifier.toString()
                        val test = methods[predicate]
                        if (test != null && tr.getElement(selected) == test) {
                            recordReader(TreePath(selected, sel.expression), t, predicate)
                        }
                        if (contract == Contract.RELAY) {
                            relayRole(currentPath)?.let { role -> recordReader(currentPath, t, role) }
                        }
                        if (threads != null) {
                            threads.identity(currentPath)?.let { role -> recordReader(currentPath, t, role) }
                            threads.launch(currentPath)?.let { launch ->
                                val range = span(launch.ownerTree)
                                if (range != null && f.text.substring(range) in
                                    setOf(threads.owner, threads.owner.substringAfterLast('.'))) {
                                    covered.add(launch.ownerTree)
                                    covered.add(launch.field)
                                    covered.add(launch.method)
                                    val edits = if (old) listOf(Edit(range.first, range.last + 1,
                                        Forge1165LogicalThreadBindings.targetOwner)) else emptyList()
                                    hits.add(Hit(mark(t), launch.role, edits))
                                }
                            }
                        }
                    }
                    super.visitMethodInvocation(t, x)
                }
                override fun visitLiteral(t:LiteralTree,x:Unit) {
                    if(t.value==oldOwner || t.value==targetOwner ||
                        (threads != null && Forge1165LogicalThreadBindings.binaryNames.any { it == t.value })) {
                        blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                    }
                    super.visitLiteral(t,x)
                }
                override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                    scanned.add(currentPath);super.visitIdentifier(t,x)
                }
                override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                    scanned.add(currentPath);super.visitMemberSelect(t,x)
                }
                override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                    scanned.add(currentPath);super.visitMemberReference(t,x)
                }
            }.scan(u,Unit)
            for(p in scanned) {
                val e=tr.getElement(p)
                if ((e==sideReader || e?.enclosingElement==sideReader || threads?.belongsToThreadType(e)==true) &&
                    p.leaf !in covered) {
                    blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                }
            }
            Row(hits, imports, blocked)
        }
    }

    companion object {
        const val profile="forge-native-java-effective-side-predicate-v1"
        const val logicalThreadProfile = "forge-native-java-logical-threads-v1"
        const val logicalRelayProfile = "forge-native-java-logical-relay-v1"
        fun logicalThreads(marker: Path) = Forge1165EffectiveSidePass(marker, Contract.THREADS)
        fun logicalRelay(marker: Path) = Forge1165EffectiveSidePass(marker, Contract.RELAY)
        private const val oldOwner="net.minecraftforge.fml.common.thread.EffectiveSide"
        private const val targetOwner="net.minecraftforge.fml.util.thread.EffectiveSide"
    }
}
