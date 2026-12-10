package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import kotlinx.serialization.json.*
import java.nio.file.Path

/** Old by-Item reads address the native map by registry id, independently of the new per-stack cooldown group. */
internal class Neo2612ItemCooldowns(private val project:Path,private val units:List<CompilationUnit>,private val types:TypeSolver,
    private val mixins:Neo2612GeneratedMixins) {
    private var used=false
    private var checked=false
    private val owner="net.minecraft.world.item.ItemCooldowns"
    private val item="net.minecraft.world.item.Item"
    private val signatures=mapOf("isOnCooldown" to listOf(item),"getCooldownPercent" to listOf(item,"float"),
        "addCooldown" to listOf(item,"int"),"removeCooldown" to listOf(item))
    private val pkg get()="com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items"
    private fun resource(name:String)=requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")).bufferedReader().use{it.readText()}
    private fun validateOverrides() {
        if(checked)return
        checked=true
        for(unit in units)for(method in unit.findAll(MethodDeclaration::class.java)) {
            if(method.nameAsString !in signatures.keys+setOf("onCooldownStarted","onCooldownEnded")||method.isStatic)continue
            val resolved=method.resolve();val type=resolved.declaringType()
            if(type.qualifiedName==owner||type.allAncestors.any{it.qualifiedName==owner})
                throw IllegalArgumentException("Source ItemCooldowns override needs an Item-to-id hook contract: ${resolved.qualifiedSignature}")
        }
    }
    fun plan(unit:CompilationUnit):List<()->Unit> {
        val actions=mutableListOf<()->Unit>()
        for(call in unit.findAll(MethodCallExpr::class.java)) {
            val expected=signatures[call.nameAsString]?:continue
            if(call.arguments.size!=expected.size)continue
            val method=Neo2612Resolution.method(call,types)
            if(method.declaringType().qualifiedName!=owner||(0 until method.numberOfParams).map{method.getParam(it).type.erasure().describe()}!=expected)continue
            validateOverrides()
            val receiver=call.scope.orElse(null)?:throw IllegalArgumentException("Implicit ItemCooldowns receiver needs its source class: $call")
            require(!receiver.isSuperExpr){"Cooldown super call needs the source override body: $call"}
            if(!used) {
                val sourcePath="net/minecraft/world/item/ItemCooldowns.java"
                val sha=resource("item-cooldown-contract.json").let{kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject.getValue("targetSourceSha256").jsonPrimitive.content}
                for((name,target)in listOf("LegacyCooldownStateAccessor" to owner,"LegacyCooldownEntryAccessor" to "$owner\$CooldownInstance")) {
                    mixins.register(project,Neo2612GeneratedMixins.Mixin(name,resource("$name.java.template"),target,sourcePath,sha,family="by-item cooldown API"))
                }
                used=true
            }
            actions += {call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemCooldowns"));call.arguments.addFirst(receiver)}
        }
        for(reference in unit.findAll(MethodReferenceExpr::class.java).filter{it.identifier in signatures}) {
            val method=reference.resolve()
            require(method.declaringType().qualifiedName!=owner){"Cooldown reference needs captured-receiver transport: $reference"}
        }
        return actions
    }
    fun generated():Map<Path,String> =if(!used)emptyMap()else mapOf(project.resolve("src/main/java/${pkg.replace('.','/')}/LegacyItemCooldowns.java") to
        resource("LegacyItemCooldowns.java.template").replace("@PACKAGE@",pkg).replace("@ACCESSORS@",mixins.packageName(project)))
}
