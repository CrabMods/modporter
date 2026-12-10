package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Source compute did not filter by attribute; adding the target's attribute parameter changes the result. */
internal class Neo2612AttributeComputations(private val project:Path) {
    private var used=false
    private val owner="net.minecraft.world.item.component.ItemAttributeModifiers"
    private val params=listOf("double","net.minecraft.world.entity.EquipmentSlot")
    private val pkg get()="com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items"
    fun plan(unit:CompilationUnit,types:TypeSolver):List<()->Unit> {
        val actions=mutableListOf<()->Unit>()
        for(call in unit.findAll(MethodCallExpr::class.java)) {
            if(call.nameAsString!="compute"||call.arguments.size!=2)continue
            val method=Neo2612Resolution.method(call,types)
            if(method.declaringType().qualifiedName!=owner||(0 until method.numberOfParams).map{method.getParam(it).type.describe()}!=params)continue
            val receiver=call.scope.orElseThrow{IllegalArgumentException("Attribute computation needs an explicit source receiver: $call")}
            used=true
            actions+={call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyAttributeComputations"));call.arguments.addFirst(receiver)}
        }
        for(reference in unit.findAll(MethodReferenceExpr::class.java).filter{it.identifier=="compute"}) {
            require(reference.resolve().declaringType().qualifiedName!=owner){"Attribute computation reference needs captured-receiver transport: $reference"}
        }
        return actions
    }
    fun generated():Map<Path,String> =if(!used)emptyMap()else mapOf(project.resolve("src/main/java/${pkg.replace('.','/')}/LegacyAttributeComputations.java") to
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyAttributeComputations.java.template")).bufferedReader().use{it.readText()}.replace("@PACKAGE@",pkg))
}
