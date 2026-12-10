package com.modporter.rules.forge1122to1165
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Java half of a verified Forge field/AT move. CFG/AT output must be staged in the same transaction. */
internal object ForgeTypedNativeFieldRebind {
    data class Binding(val oldOwner:String,val oldName:String,val newOwner:String,val newName:String,val type:String)
    data class Decision(val java:String?,val edits:Int,val held:String?)
    fun plan(unit:CompilationUnit,b:List<Binding>):Decision {
        fun hold(s:String)=Decision(null,0,s)
        if (b.isEmpty() || b.map{it.oldOwner to it.oldName}.distinct().size!=b.size) return hold("ambiguous route bindings")
        val owners=b.groupBy{it.oldOwner}
        val candidates=b.groupBy{it.oldName}
        if(owners.values.any{group->group.map{it.newOwner}.distinct().size!=1}) return hold("ambiguous native type mapping")
        val localFq=unit.types.map { t -> (unit.packageDeclaration.map{it.nameAsString}.orElse("")+"."+t.nameAsString).trimStart('.') }
        if(localFq.any{it in owners}) return hold("authored native owner shadow")
        val fields=mutableListOf<Pair<FieldAccessExpr,Binding>>()
        for (f in unit.findAll(FieldAccessExpr::class.java)) {
            val requested=candidates[f.nameAsString] ?:continue
            val r=runCatching{f.resolve()}.getOrElse{return hold("could not resolve candidate field")}
            if(!r.isField)continue
            val field=r.asField()
            val rule=requested.singleOrNull{it.oldOwner==field.declaringType().qualifiedName} ?:continue
            val receiver=runCatching{f.scope.calculateResolvedType().describe()}.getOrNull()
            if(field.isStatic||field.type.describe()!=rule.type||receiver!=rule.oldOwner)
                return hold("unsupported native field receiver, descriptor or static access")
            fields+=f to rule
        }
        for (f in unit.findAll(NameExpr::class.java)) {
            val possible=candidates[f.nameAsString] ?:continue
            val resolved=runCatching{f.resolve()}.getOrElse{return hold("ambiguous implicit native field")}
            if(resolved.isField && possible.any{it.oldOwner==resolved.asField().declaringType().qualifiedName})
                return hold("implicit native field must be reviewed")
        }
        if(fields.isEmpty())return Decision(null,0,null)
        val prefixes=owners.values.map{it.first().newOwner.substringBefore('.')}.toSet()
        if(unit.findAll(TypeDeclaration::class.java).any{it.nameAsString in prefixes}
            || unit.findAll(TypeParameter::class.java).any{it.nameAsString in prefixes}
            || unit.findAll(VariableDeclarator::class.java).any{it.nameAsString in prefixes}
            || unit.findAll(Parameter::class.java).any{it.nameAsString in prefixes}
            || unit.imports.any{!it.isAsterisk&&it.nameAsString.substringAfterLast('.') in prefixes})
            return hold("qualified name cannot be guaranteed against source shadowing")
        val typeEdits=mutableListOf<Pair<ClassOrInterfaceType,String>>()
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            val possible=owners.keys.any{it==type.nameWithScope||it.substringAfterLast('.')==type.nameAsString}
            if(!possible)continue
            val res=runCatching{type.resolve().asReferenceType().qualifiedName}.getOrElse{return hold("native type unresolved")}
            val replacement=owners[res]?.first()?.newOwner ?:continue
            if(type.typeArguments.isPresent || type.annotations.isNotEmpty())return hold("compound native type needs independent rule")
            typeEdits+=type to replacement
        }
        if (typeEdits.isEmpty()) return hold("no native type owner to migrate")
        LexicalPreservingPrinter.setup(unit)
        for ((f,replacement) in fields)f.setName(replacement.newName)
        for ((use,replacement) in typeEdits.asReversed())
            check(use.replace(StaticJavaParser.parseClassOrInterfaceType(replacement)))
        unit.imports.filter{!it.isStatic && !it.isAsterisk && it.nameAsString in owners}.forEach{it.remove()}
        return Decision(LexicalPreservingPrinter.print(unit),fields.size,null)
    }
}
