package com.modporter.rules.forge1122to1165
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver

/** Only native getter-owned local aliases whose usages can be proved to keep old null/type-guard behavior. */
internal object ForgeNativeLocalReturn {
    data class Binding(val owner:String,val name:String,val args:List<String>,val oldReturn:String,val newReturn:String,val oldSafeNarrow:String)
    data class Plan(val text:String?,val count:Int,val held:String?)
    fun plan(u:CompilationUnit,target:TypeSolver,b:Binding):Plan {
        fun hold(s:String)=Plan(null,0,s)
        val targetMethod=runCatching { target.solveType(b.owner).declaredMethods.any { it.name==b.name &&
            !it.isStatic && it.numberOfParams==b.args.size &&
            it.returnType.describe()==b.newReturn && b.args.indices.all { x->it.getParam(x).type.describe()==b.args[x] }
        }}.getOrDefault(false)
        if(!targetMethod)return hold("exact target native getter signature not found")
        val oldSimple=b.oldReturn.substringAfterLast('.')
        val edits=mutableListOf<VariableDeclarator>()
        for(v in u.findAll(VariableDeclarator::class.java)) {
            val t=v.type
            if(!t.isClassOrInterfaceType||t.asClassOrInterfaceType().nameAsString!=oldSimple)continue
            if(runCatching{t.resolve().describe()}.getOrNull()!=b.oldReturn)continue
            val i=v.initializer.orElse(null)?.takeIf{it.isMethodCallExpr}?.asMethodCallExpr()?:continue
            if(i.nameAsString!=b.name || i.arguments.size!=b.args.size)continue
            val m=runCatching{i.resolve()}.getOrElse{return hold("source getter unresolved")}
            if(m.declaringType().qualifiedName!=b.owner)continue
            if(m.returnType.describe()!=b.oldReturn || m.isStatic || b.args.indices.any{m.getParam(it).type.describe()!=b.args[it]})
                return hold("unexpected legacy getter signature")
            val local=v.parentNode.orElse(null) as? VariableDeclarationExpr ?:return hold("not an ordinary local alias")
            if(local.variables.size!=1 || t.annotations.isNotEmpty() || t.asClassOrInterfaceType().typeArguments.isPresent)
                return hold("annotated or combined local declaration")
            for(id in u.findAll(NameExpr::class.java).filter{it.nameAsString==v.nameAsString}) {
                val declaration=runCatching{id.resolve()}.getOrElse{return hold("local use cannot be authenticated")}
                val resolved=declaration.toAst().orElse(null)
                // SymbolSolver may attach local declarations to the enclosing VariableDeclarationExpr.
                if(resolved!==v && resolved!==local && resolved?.isAncestorOf(v)!=true) {
                    if(resolved!=null && resolved.findRootNode()===u && resolved.range.isPresent) continue
                    if(!declaration.isVariable) continue
                }
                val p=id.parentNode.orElse(null)
                val safe=when(p) {
                    is CastExpr -> p.expression===id && runCatching{p.type.resolve().describe()}.getOrNull()==b.oldSafeNarrow
                    is InstanceOfExpr -> p.expression===id && runCatching{p.type.resolve().describe()}.getOrNull()==b.oldSafeNarrow && !p.pattern.isPresent
                    is BinaryExpr -> (p.operator==BinaryExpr.Operator.EQUALS || p.operator==BinaryExpr.Operator.NOT_EQUALS) &&
                        ((p.left===id&&p.right.isNullLiteralExpr)||(p.right===id&&p.left.isNullLiteralExpr))
                    else -> false
                }
                if(!safe)return hold("native local alias escapes equivalent null/type guards")
            }
            edits+=v
        }
        if(edits.isEmpty())return Plan(null,0,null)
        if(u.types.any{it.nameAsString==b.newReturn.substringBefore('.')})return hold("target namespace shadowed")
        LexicalPreservingPrinter.setup(u)
        edits.forEach{it.setType(StaticJavaParser.parseClassOrInterfaceType(b.newReturn))}
        if(u.findAll(ClassOrInterfaceType::class.java).none{it.nameAsString==oldSimple})
            u.imports.filter{!it.isStatic&&!it.isAsterisk&&it.nameAsString==b.oldReturn}.forEach{it.remove()}
        return Plan(LexicalPreservingPrinter.print(u),edits.size,null)
    }
}
