package com.modporter.rules.forge189to1122

import com.sun.source.tree.LiteralTree
import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.ParenthesizedTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import java.util.Locale
import javax.lang.model.element.Element
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind

/** A source-only preflight for the otherwise source-compatible Forge registry API. */
internal class ForgeTileRegistrationSpellingPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, TypedRegistryFieldSchema(owner, "", emptyList()), profile,
        targetPin, previewOnly = true) {
    override val inspectionTitle = "Forge pinned tile registration key spelling"

    private data class Site(val file: Path, val start: Long, val line: Int, val key: String?,
        val tile: String?, val hold: String?)

    override fun inspect(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>,
        oldSdk: Path, targetSdk: Path): List<InspectionOutcome> {
        require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact tile registration profile" }
        val old = planner.analyze(sources, listOf(oldSdk), "old") { scopes -> scopes.flatMap(::sites) }
        val admitted = old.filter { it.hold == null }
        val target = if (admitted.isEmpty()) emptySet() else
            planner.analyze(sources, listOf(targetSdk), "target") { scopes -> scopes.flatMap(::sites).toSet() }
        val duplicateKeys = old.mapNotNull { it.key?.let(::targetKey) }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val repeatedClasses = old.mapNotNull(Site::tile).groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        return old.map { site ->
            val hold = site.hold ?: when {
                site.key?.let(::targetKey) in duplicateKeys -> "Different calls in the unchanged Java cohort map to the same target tile key"
                site.tile in repeatedClasses -> "The unchanged Java cohort registers the same tile class more than once"
                site !in target -> "The unchanged target call does not bind the exact native tile registration overload"
                else -> null
            }
            InspectionOutcome(site.file, site.line, hold)
        }
    }

    private fun sites(scope: ForgeTypedRegistryFieldPlanner.Scope): List<Site> = with(scope) {
        val found = mutableListOf<Site>()
        fun stock(type: Element?, name: String) =
            type is TypeElement && type.qualifiedName.contentEquals(name) && trees.getPath(type) == null
        fun typed(t: TreePath?, name: String): Boolean =
            t != null && stock((trees.getTypeMirror(t) as? DeclaredType)?.asElement(), name)
        fun registry(method: Element?): Boolean =
            method is ExecutableElement && method.simpleName.contentEquals("registerTileEntity") &&
                stock(method.enclosingElement, owner) && Modifier.STATIC in method.modifiers
        fun nativeStringOverload(method: ExecutableElement): Boolean =
            !method.isVarArgs && method.modifiers.contains(Modifier.PUBLIC) && method.returnType.kind == TypeKind.VOID &&
                method.parameters.size == 2 &&
                stock((method.parameters[0].asType() as? DeclaredType)?.asElement(), "java.lang.Class") &&
                stock((method.parameters[1].asType() as? DeclaredType)?.asElement(), "java.lang.String")
        fun add(node: Tree, key: String?, tile: String?, hold: String?) {
            val start = trees.sourcePositions.getStartPosition(unit,node)
            require(start >= 0) { "Cannot locate exact native tile registration call" }
            found.add(Site(file,start,unit.lineMap.getLineNumber(start).toInt(),key,tile,hold))
        }
        fun unparen(path: TreePath): TreePath {
            val node = path.leaf
            return if (node is ParenthesizedTree) unparen(TreePath(path,node.expression)) else path
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                val method = trees.getElement(currentPath) as? ExecutableElement
                if (registry(method)) {
                    val invocation = currentPath
                    if (!nativeStringOverload(requireNotNull(method)) || node.arguments.size != 2) {
                        add(node,null,null,"Only the checked native registerTileEntity(Class,String) overload is supported")
                    } else {
                        val klass = unparen(TreePath(invocation,node.arguments[0]))
                        val select = klass.leaf as? MemberSelectTree
                        val tile = if (select?.identifier?.contentEquals("class") == true &&
                            typed(klass, "java.lang.Class")) {
                            (trees.getElement(TreePath(klass,select.expression)) as? TypeElement)?.qualifiedName?.toString()
                        } else null
                        val name = unparen(TreePath(invocation,node.arguments[1]))
                        val str = (name.leaf as? LiteralTree)?.value as? String
                            ?: (trees.getElement(name) as? VariableElement)?.constantValue as? String
                        val hold = when {
                            str == null -> "Tile registration key is not a verified literal or Java constant field"
                            !canonical.matches(str) -> "Tile registration key may change under target namespace or case normalization"
                            tile.isNullOrBlank() -> "Tile registration requires an exact class literal in this spelling check"
                            else -> null
                        }
                        add(node,str,tile,hold)
                    }
                }
                super.visitMethodInvocation(node,unused)
            }
            override fun visitMemberReference(node: MemberReferenceTree, unused: Unit?) {
                if (registry(trees.getElement(currentPath)))
                    add(node,null,null,"Native tile registry method reference has no exact key and class argument")
                super.visitMemberReference(node,unused)
            }
        }.scan(unit,null)
        found
    }

    /** Forge 2859 ResourceLocation: the first colon splits, but a one-letter namespace falls back. */
    private fun targetKey(raw: String): String {
        val split = raw.indexOf(':')
        val namespace = if (split > 1) raw.substring(0,split) else "minecraft"
        val path = if (split >= 0) raw.substring(split+1) else raw
        return namespace.lowercase(Locale.ROOT) + ":" + path.lowercase(Locale.ROOT)
    }

    companion object {
        const val profile = "forge1122-typed-tile-registration-spelling-preview-v1"
        private const val owner = "net.minecraftforge.fml.common.registry.GameRegistry"
        private const val targetPin = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val canonical = Regex("[a-z0-9_.-]{2,}:[a-z0-9/._-]+")
    }
}
