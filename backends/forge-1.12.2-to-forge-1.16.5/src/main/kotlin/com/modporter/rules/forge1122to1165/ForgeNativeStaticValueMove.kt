package com.modporter.rules.forge1122to1165
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Narrow aliases for native static values proved identically initialized at both supported endpoints. */
internal object ForgeNativeStaticValueMove {
    data class Binding(val oldOwner:String,val oldMember:String,val newOwner:String,val newMember:String,val valueType:String)
    data class Plan(val text:String?,val edits:Int,val held:String?)
    fun plan(u:CompilationUnit,b:Binding):Plan {
        fun hold(s:String)=Plan(null,0,s)
        if(u.imports.any{it.isStatic && ((it.isAsterisk && it.nameAsString==b.oldOwner)||
            (!it.isAsterisk && it.nameAsString==b.oldOwner+"."+b.oldMember))})return hold("native static import needs a scoped rule")
        val sourceShort=b.oldOwner.substringAfterLast('.')
        val selected=mutableListOf<FieldAccessExpr>()
        for (call in u.findAll(FieldAccessExpr::class.java)) {
            if(call.nameAsString!=b.oldMember)continue
            val f=runCatching{call.resolve()}.getOrElse{return hold("unresolved candidate native field")}
            if(!f.isField || f.asField().declaringType().qualifiedName!=b.oldOwner) continue
            if(!f.asField().isStatic || f.type.describe()!=b.valueType)return hold("native field visibility or descriptor mismatch")
            val scope=call.scope
            if(scope.isNameExpr && scope.asNameExpr().nameAsString==sourceShort) {
                if(runCatching{scope.asNameExpr().resolve()}.isSuccess)return hold("value qualifier might have side effects")
            } else if(scope.toString()!=b.oldOwner) return hold("native constant received an unsupported qualifier")
            else if(scope.findAll(NameExpr::class.java).any{runCatching{it.resolve()}.isSuccess})return hold("qualified native name resolves to a value")
            selected+=call
        }
        if(selected.isEmpty())return Plan(null,0,null)
        val newHead=b.newOwner.substringBefore('.')
        if(u.findAll(NameExpr::class.java).any{it.nameAsString==newHead && runCatching{it.resolve()}.isSuccess}
            || u.types.any{it.nameAsString==newHead})return hold("authored value masks target namespace")
        LexicalPreservingPrinter.setup(u)
        selected.forEach { call ->
            call.setScope(StaticJavaParser.parseExpression(b.newOwner))
            call.setName(b.newMember)
        }
        if(u.findAll(NameExpr::class.java).none{it.nameAsString==sourceShort}
            && u.findAll(ClassOrInterfaceType::class.java).none{it.nameAsString==sourceShort})
            u.imports.filter{!it.isStatic && !it.isAsterisk && it.nameAsString==b.oldOwner}.forEach{it.remove()}
        return Plan(LexicalPreservingPrinter.print(u),selected.size,null)
    }
}
