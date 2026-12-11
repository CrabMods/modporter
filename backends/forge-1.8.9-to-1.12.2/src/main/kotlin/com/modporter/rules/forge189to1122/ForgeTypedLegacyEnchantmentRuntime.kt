package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.dependencies.PinnedPortCandidate
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.Element
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement

/** Preserve the old enchantment tag-list lookup without changing the stack expression. */
internal object ForgeTypedLegacyEnchantmentRuntime {
    const val profile = "forge1122-typed-shared-legacy-enchantment-level-v1"
    const val onV115Profile = "forge1122-typed-shared-legacy-enchantment-level-on-v115-v1"
    const val abi = "forge1122-legacy-enchantment-level/1"
    const val runtime = "com.modporter.runtime.forge1122.legacy.LegacyEnchantmentLevel"
    const val stack = "net.minecraft.item.ItemStack"
    private const val enchantment = "net.minecraft.enchantment.Enchantment"
    private const val helper = "net.minecraft.enchantment.EnchantmentHelper"
    private val verifiedIds = mapOf("power" to 48, "punch" to 49, "flame" to 50, "infinity" to 51, "sharpness" to 16)
    private val planner = ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stack,"",emptyList()))

    fun plan(sources: Map<Path,String>, selector: Path, pin: PinnedPortCandidate,
        cap: ForgeTypedLegacyNbtRuntime.Capability = ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL
    ): ForgeTypedLegacyNbtRuntime.Planned {
        require(cap == ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL ||
            cap == ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL_ON_V115)

        val inputs = ForgeTypedLegacyNbtRuntime.Inputs(selector.toAbsolutePath().normalize(),cap)
        inputs.verify()
        val edits = planner.analyze(sources,listOf(inputs.old), "old") { graph ->
            graph.associate { it.file to inspect(it,sources.getValue(it.file)) }
        }.filterValues { it.isNotEmpty() }
        return ForgeTypedLegacyNbtRuntime.Planned(edits, inputs, pin, cap)
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, text: String): List<ForgeTypedLegacyNbtRuntime.Edit> = with(scope) {
        require("\\u" !in text) { "Escaped Java is outside the exact legacy enchantment level profile" }
        fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
        fun hold(t: Tree, reason: String): Nothing = throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
        fun stock(e: Element?, name: String) =
            e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e)==null
        fun id(path: TreePath): Int {
            val member = path.leaf as? MemberSelectTree ?: hold(path.leaf,"Expected exact stock enchantment effectId")
            val slot = trees.getElement(path) as? VariableElement ?: hold(member,"Missing old native enchantment ID field")
            if(slot.kind != ElementKind.FIELD || !slot.simpleName.contentEquals("effectId") ||
                !stock(slot.enclosingElement,enchantment) || slot.asType().toString()!="int" ||
                slot.modifiers!=setOf(Modifier.FINAL,Modifier.PUBLIC))
                hold(member,"Expected the old declared enchantment effectId int field")
            val value = member.expression as? MemberSelectTree ?: hold(member,"Expected explicitly qualified stock enchantment")
            val valuePath = TreePath(path,value)
            val symbol = trees.getElement(valuePath) as? VariableElement ?: hold(value,"Expected a declared stock enchantment")
            val id = verifiedIds[symbol.simpleName.toString()]
            if(id==null || symbol.kind!=ElementKind.FIELD || !stock(symbol.enclosingElement,enchantment) ||
                symbol.asType().toString()!=enchantment || symbol.modifiers!=setOf(Modifier.FINAL,Modifier.PUBLIC,Modifier.STATIC) ||
                !stock(trees.getElement(TreePath(valuePath,value.expression)),enchantment))
                hold(value,"Dynamic, non-stock or value-qualified enchantment ID is outside the profile")
            return id
        }
        val edits = mutableListOf<ForgeTypedLegacyNbtRuntime.Edit>()
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                val p=currentPath
                val method=trees.getElement(p) as? ExecutableElement
                if(method!=null && stock(method.enclosingElement,helper) && method.simpleName.contentEquals("getEnchantmentLevel") &&
                    method.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) &&
                    method.parameters.map { it.asType().toString() }==listOf("int",stack) && method.returnType.toString()=="int") {
                    val callee=t.methodSelect as? MemberSelectTree ?: hold(t,"Expected explicitly qualified old native enchantment lookup")
                    val qualifier=TreePath(TreePath(p,callee),callee.expression)
                    if(!stock(trees.getElement(qualifier),helper) || t.arguments.size!=2 || t.typeArguments.isNotEmpty())
                        hold(t,"Unproved native enchantment lookup receiver or arguments")
                    val methodPath=generateSequence(p.parentPath) { it.parentPath }.firstOrNull { it.leaf is MethodTree }
                    val methodElement=methodPath?.let(trees::getElement) as? ExecutableElement
                    if(methodElement?.kind!=ElementKind.METHOD || Modifier.STATIC in methodElement.modifiers)
                        hold(t,"Native enchantment slot must be read from an ordinary authored instance method after setup")
                    val number=id(TreePath(p,t.arguments[0]))
                    val a=start(t)
                    val second=start(t.arguments[1])
                    val first=t.arguments[0]
                    if(a<0 || end(callee) !in a..start(first) || end(first) !in (start(first)+1)..second ||
                        second>text.length || !Regex("\\s*\\(\\s*").matches(text.substring(end(callee),start(first))) ||
                        !Regex("\\s*,\\s*").matches(text.substring(end(first),second)))
                        hold(t,"Cannot preserve comments or bind the exact old call prefix")
                    edits+=ForgeTypedLegacyNbtRuntime.Edit(a,Change(file,line(t),
                        "Read the old first matching signed level from the verified legacy numeric tag",
                        text.substring(a,second),"$runtime.read(\"$abi\", $number, ",Confidence.HIGH,profile))
                }
                super.visitMethodInvocation(t,u)
            }
        }.scan(unit,null)
        val sorted=edits.sortedBy(ForgeTypedLegacyNbtRuntime.Edit::offset)
        require(sorted.zipWithNext().none { (a,b) -> a.offset+a.change.before.length>b.offset }) {
            "Overlapping old enchantment prefixes cannot be applied"
        }
        return sorted
    }
}
