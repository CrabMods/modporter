package com.modporter.rules.forge1165to1182

import com.sun.source.util.Trees
import java.nio.file.Path
import java.util.jar.JarFile
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror

internal object Forge1165NativeJsonContracts {
    fun rejectShadowingSdk(path:Path) {
        JarFile(path.toFile(),false).use { jar ->
            require(listOf("JsonElement","JsonObject","JsonArray","JsonPrimitive","JsonSyntaxException").none {
                jar.getJarEntry("com/google/gson/$it.class")!=null
            }) { "Forge SDK shadows the separate Mojang Gson authority" }
        }
    }

    const val oldOwner="net.minecraft.util.JSONUtils"
    const val targetOwner="net.minecraft.util.GsonHelper"
    private const val element="com.google.gson.JsonElement"
    private const val obj="com.google.gson.JsonObject"
    private const val array="com.google.gson.JsonArray"
    private const val string="java.lang.String"

    data class Edge(val oldName:String,val targetName:String,val parameters:List<String>,val result:String)

    private val contracts = buildList {
        fun member(a:String,b:String,result:String) {
            add(Edge(a,b,listOf(obj,string),result))
            add(Edge(a,b,listOf(obj,string,result),result))
        }
        member("getString","getAsString",string)
        member("getInt","getAsInt","int")
        member("getFloat","getAsFloat","float")
        member("getJsonObject","getAsJsonObject",obj)
        member("getJsonArray","getAsJsonArray",array)
        add(Edge("getString","convertToString",listOf(element,string),string))
        add(Edge("getInt","convertToInt",listOf(element,string),"int"))
        add(Edge("getFloat","convertToFloat",listOf(element,string),"float"))
        add(Edge("isJsonArray","isArrayNode",listOf(obj,string),"boolean"))
    }

    fun owner(method: ExecutableElement?): String? =
        (method?.enclosingElement as? TypeElement)?.qualifiedName?.toString()

    fun exact(method: ExecutableElement?,trees:Trees,old:Boolean): Edge? {
        if (method==null) return null
        val host=method.enclosingElement as? TypeElement ?: return null
        if (!host.qualifiedName.contentEquals(if (old) oldOwner else targetOwner) ||
            trees.getPath(host)!=null || trees.getPath(method)!=null || !method.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) ||
            method.isVarArgs || method.typeParameters.isNotEmpty()) return null
        val parameters=method.parameters.map { type(it.asType(),trees) ?: return null }
        val result=type(method.returnType,trees) ?: return null
        return contracts.singleOrNull {
            method.simpleName.contentEquals(if (old) it.oldName else it.targetName) && it.parameters==parameters && it.result==result
        }
    }

    private fun type(mirror:TypeMirror,trees:Trees):String? {
        if (mirror.kind in setOf(TypeKind.INT,TypeKind.FLOAT,TypeKind.BOOLEAN)) return mirror.toString()
        if (mirror.kind!=TypeKind.DECLARED) return null
        val declared=mirror as DeclaredType
        val host=declared.asElement() as? TypeElement ?: return null
        if (declared.typeArguments.isNotEmpty() || trees.getPath(host)!=null) return null
        return host.qualifiedName.toString().takeIf { it in setOf(element,obj,array,string) }
    }
}
