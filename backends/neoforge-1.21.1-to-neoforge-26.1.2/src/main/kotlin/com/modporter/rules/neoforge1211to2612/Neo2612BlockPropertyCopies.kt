package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import kotlinx.serialization.json.*
import java.nio.file.Path

/** Copying a target vanilla block must not silently import a changed default from that version. */
internal class Neo2612BlockPropertyCopies {
    private var used=false
    private val owner="net.minecraft.world.level.block.state.BlockBehaviour.Properties"
    private val methods=setOf("ofFullCopy","ofLegacyCopy")
    private fun helper(project: Path)="com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.block.LegacyBlockPropertyCopies"
    private fun typeScope(scope:Expression,types:TypeSolver):Boolean {
        if(scope !is NameExpr && scope !is FieldAccessExpr && scope !is TypeExpr)return false
        val context=JavaParserFactory.getContext(scope,types);val text=scope.toString()
        if (context.solveSymbol(text.substringBefore('.')).isSolved) return false
        if (context.solveType(text).isSolved) return true
        // Block.Properties is an inherited nested type. JavaParser can bind the
        // factory but fail to resolve that spelling as a type in isolation.
        if (scope !is FieldAccessExpr || scope.nameAsString != "Properties") return false
        val qualifier = context.solveType(scope.scope.toString())
        if (!qualifier.isSolved || !qualifier.correspondingDeclaration.isReferenceType) return false
        val declaration = qualifier.correspondingDeclaration.asReferenceType()
        if (declaration.allFields.any { it.name == "Properties" }) return false
        return (listOf(declaration) + declaration.allAncestors.mapNotNull { it.typeDeclaration.orElse(null) })
            .any { it.qualifiedName == owner.substringBeforeLast('.') }
    }
    fun plan(project:Path,unit:CompilationUnit,types:TypeSolver):List<Pair<Node,()->Unit>> {
        val actions=mutableListOf<Pair<Node,()->Unit>>()
        for(call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in methods && it.arguments.size==1 }) {
            val method=try { Neo2612Resolution.method(call,types) } catch(failure:RuntimeException) {
                if(Neo2612Resolution.cannotBeOwnedBy(call,setOf(owner),types))continue else throw failure
            }
            if(method.declaringType().qualifiedName!=owner || !method.isStatic || method.getParam(0).type.describe()!="net.minecraft.world.level.block.state.BlockBehaviour")continue
            require(!JavaParserFactory.getContext(call,types).solveSymbol("com").isSolved) { "Block property copy helper package is shadowed: $call" }
            val evaluate=call.scope.map { !typeScope(it,types) }.orElse(false);val target=helper(project)
            actions+=call to {
                val qualifier=call.scope.orElse(null);call.removeScope()
                if(evaluate)call.arguments.addFirst(qualifier!!)
                call.setScope(StaticJavaParser.parseExpression(target))
            };used=true
        }
        for(reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in methods }) {
            val method=reference.resolve()
            if(method.declaringType().qualifiedName!=owner || !method.isStatic || method.numberOfParams!=1)continue
            require(typeScope(reference.scope,types)) { "Static property factory reference needs a source type qualifier: $reference" }
            val target=helper(project);actions+=reference to { reference.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(target))) };used=true
        }
        return actions
    }
    fun generated(project:Path):Map<Path,String> {
        if(!used)return emptyMap()
        val rules=Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/block-property-copies.json")).bufferedReader().use { it.readText() }).jsonObject
        require(rules.getValue("from").jsonPrimitive.content=="neoforge@1.21.1" && rules.getValue("to").jsonPrimitive.content=="neoforge@26.1.2")
        val defaults=rules.getValue("defaults").jsonArray.joinToString("\n        ") { node ->
            val r=node.jsonObject;require(r.getValue("property").jsonPrimitive.content=="mapColor")
            "if (block == ${r.getValue("block").jsonPrimitive.content}) properties.mapColor(${r.getValue("sourceValue").jsonPrimitive.content});"
        }
        val target=helper(project)
        val source=requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockPropertyCopies.java.template")).bufferedReader().use { it.readText() }
            .replace("@PACKAGE@",target.substringBeforeLast('.')).replace("@DEFAULTS@",defaults)
        return mapOf(project.resolve("src/main/java/${target.replace('.','/')}.java") to source)
    }
    companion object { val names=listOf("net.minecraft.world.level.block.state.BlockBehaviour.Properties","ofFullCopy","ofLegacyCopy") }
}
