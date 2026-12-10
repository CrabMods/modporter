package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import java.util.IdentityHashMap

/**
 * A source/target-verified native tooltip text operation, never selected by a mod or filename.
 * Intentionally supports only closed serialized or literal plain String values: an escaping component can change
 * overload resolution and requires an independently proven native consumer migration.
 * This object has no SDK authority of its own and is not registered by default.
 */
internal class Forge1165NativeTooltipTextRule(private val oldBinary: TypeSolver, private val newBinary: TypeSolver) {
    data class TextEdit(val start: Int, val endExclusive: Int, val before: String, val after: String)
    data class TextResult(val output: String, val edits: List<TextEdit>, val skipped: List<String> = emptyList())

    fun checkCohort(units: Collection<CompilationUnit>): Boolean =
        units.all {
            val name = it.packageDeclaration.map { p -> p.nameAsString }.orElse("")
            name != "net.minecraft" && !name.startsWith("net.minecraft.") &&
                name != "net.minecraftforge" && !name.startsWith("net.minecraftforge.") &&
                it.findAll(TypeDeclaration::class.java).none { t -> t.nameAsString == "net" } &&
                it.findAll(Parameter::class.java).none { t -> t.nameAsString == "net" } &&
                it.findAll(VariableDeclarator::class.java).none { t -> t.nameAsString == "net" }
        }

    fun plan(raw: String, unit: CompilationUnit, cohort: Collection<CompilationUnit>): TextResult {
        if (cohort.none { it === unit } || !checkCohort(cohort)) {
            return TextResult(raw, emptyList(), listOf("Authored shadow in a protected native namespace"))
        }
        if (!runCatching { contract() }.getOrDefault(false)) {
            return TextResult(raw, emptyList(), listOf("Native text ABI pair not established"))
        }
        val edits = mutableListOf<TextEdit>()
        fun add(e: TextEdit) { check(edits.none { it.start < e.endExclusive && e.start < it.endExclusive }); edits.add(e) }
        val candidates = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("toJson","getString") }
        for (c in candidates) {
            if (c.scope.isEmpty) continue
            val local = mutableListOf<TextEdit>()
            val exact = runCatching {
                val s = c.resolve()
                val scope = c.scope.get()
                if(c.nameAsString=="getString") {
                    if(c.arguments.isNotEmpty() || !method(s, oldComponent, "getString", emptyList(), string, false)) return@runCatching false
                    // Plain text rendering of a translatable key is external language data, not
                    // a source-only cross-version proof. Literal component trees alone are closed.
                    return@runCatching chain(scope, raw, local, IdentityHashMap(), false)
                }
                if (c.arguments.size != 1 || !method(s, oldSerializer, "toJson", listOf(oldComponent), string, true)) return@runCatching false
                val oldSpelling = slice(raw, scope.range.orElseThrow())
                if (oldSpelling !in setOf("ITextComponent.Serializer", oldSerializer)) return@runCatching false
                local.add(edit(raw, scope, oldSpelling, newSerializer))
                chain(c.getArgument(0), raw, local, IdentityHashMap(), true)
            }.getOrDefault(false)
            if (exact) {
                if (local.any { e -> edits.any { it.start < e.endExclusive && e.start < it.endExclusive } }) {
                    return TextResult(raw, emptyList(), listOf("Overlapping component ownership not proven"))
                }
                local.forEach(::add)
            }
        }
        if (edits.isEmpty()) {
            val sawOld = unit.findAll(ObjectCreationExpr::class.java).any {
                it.type.nameAsString in setOf("StringTextComponent", "TranslationTextComponent")
            }
            return TextResult(raw, emptyList(), if (sawOld) listOf("Component escapes a proven native text consumer") else emptyList())
        }
        val patched = applyEdits(raw, edits)
        val model = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(patched)
        if (!model.isSuccessful) return TextResult(raw, emptyList(), listOf("Edited native text did not reparse"))
        val outputAst = model.result.orElseThrow()
        val obsolete = setOf(oldLiteral, oldTranslatable, oldFormatting, oldComponent)
        val oldSimple = obsolete.map { it.substringAfterLast('.') }.toSet()
        // Do not remove an import needed by any other authored use. A component escape in the
        // same compilation unit leaves the unit intact instead of emitting an uncompilable half edit.
        val specialImports = outputAst.imports.filter { it.nameAsString.startsWith("net.minecraft.util.text.") }
        if (specialImports.any { it.isStatic || it.isAsterisk || it.nameAsString !in obsolete } ||
            outputAst.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).any {
                it.asString() in oldSimple && it.findAncestor(ImportDeclaration::class.java).isEmpty
            }) {
            return TextResult(raw, emptyList(), listOf("Unconverted text symbol or import remains in the authored unit"))
        }
        for (i in unit.imports.filter { it.nameAsString in obsolete }) {
            // Keep surrounding comments/whitespace by deleting exactly the declaration token range.
            val s = slice(raw, i.range.orElseThrow())
            if (s != "import " + i.nameAsString + ";") {
                return TextResult(raw, emptyList(), listOf("Non-canonical import spelling left untouched"))
            }
            add(edit(raw, i, s, ""))
        }
        return TextResult(applyEdits(raw, edits), edits.sortedBy { it.start })
    }

    private fun contract(): Boolean {
        fun check(s: TypeSolver, owner: String, name: String, args: List<String>, ret: String, static: Boolean = false): Boolean =
            s.solveType(owner).declaredMethods.count { method(it,owner,name,args,ret,static) } == 1
        fun ctor(s: TypeSolver, owner: String, args: List<String>): Boolean =
            s.solveType(owner).constructors.count { c -> c.accessSpecifier() == AccessSpecifier.PUBLIC &&
                c.numberOfParams == args.size && args.indices.all { c.getParam(it).type.describe() == args[it] } } == 1
        return ctor(oldBinary, oldLiteral,listOf(string)) && ctor(newBinary,newLiteral,listOf(string)) &&
            ctor(oldBinary,oldTranslatable,listOf(string,"java.lang.Object[]")) &&
            ctor(newBinary,newTranslatable,listOf(string,"java.lang.Object[]")) &&
            check(oldBinary,oldSerializer,"toJson",listOf(oldComponent),string,true) &&
            check(newBinary,newSerializer,"toJson",listOf(newComponent),string,true) &&
            check(oldBinary,oldComponent,"getString",emptyList(),string) &&
            check(newBinary,newComponent,"getString",emptyList(),string) &&
            check(oldBinary,oldMutable,"appendString",listOf(string),oldMutable) &&
            check(oldBinary,oldMutable,"appendSibling",listOf(oldComponent),oldMutable) &&
            check(oldBinary,oldBase,"appendSibling",listOf(oldComponent),oldMutable) &&
            check(oldBinary,oldMutable,"mergeStyle",listOf(oldFormatting),oldMutable) &&
            check(newBinary,newMutable,"append",listOf(string),newMutable) &&
            check(newBinary,newMutable,"append",listOf(newComponent),newMutable) &&
            check(newBinary,newBase,"append",listOf(newComponent),newMutable) &&
            check(newBinary,newMutable,"withStyle",listOf(newFormatting),newMutable)
    }

    private fun method(d: ResolvedMethodDeclaration, owner: String, name: String, args: List<String>, ret: String, static: Boolean): Boolean =
        d.declaringType().qualifiedName == owner && d.name == name && d.isStatic == static &&
            d.accessSpecifier() == AccessSpecifier.PUBLIC && d.numberOfParams == args.size &&
            args.indices.all { d.getParam(it).type.describe() == args[it] } && d.returnType.describe() == ret

    private fun chain(x: Expression, raw: String, out: MutableList<TextEdit>, seen: IdentityHashMap<Expression,Boolean>, translate: Boolean): Boolean {
        if (seen.put(x,true) != null) return false
        when(x) {
            is EnclosedExpr -> return chain(x.inner,raw,out,seen,translate)
            is ObjectCreationExpr -> {
                if (x.scope.isPresent || x.anonymousClassBody.isPresent || x.type.annotations.isNotEmpty() || x.type.typeArguments.isPresent) return false
                val decl = x.resolve()
                val owner=decl.declaringType().qualifiedName
                if (decl.accessSpecifier()!=AccessSpecifier.PUBLIC) return false
                val next=when(owner) {
                    oldLiteral -> {
                        if (decl.numberOfParams!=1 || decl.getParam(0).type.describe()!=string ||
                            x.arguments.size!=1 || !stringOperand(x.getArgument(0))) return false
                        newLiteral
                    }
                    oldTranslatable -> {
                        if (!translate || x.arguments.isEmpty() || !stringOperand(x.getArgument(0))) return false
                        if (decl.numberOfParams!=1 && (decl.numberOfParams!=2 || decl.getParam(1).type.describe()!="java.lang.Object[]")) return false
                        if (decl.getParam(0).type.describe()!=string) return false
                        for (a in x.arguments.drop(1)) if (!stringOperand(a) && !chain(a,raw,out,seen,translate)) return false
                        newTranslatable
                    }
                    else -> return false
                }
                val spelling = slice(raw, x.type.range.orElseThrow())
                if (spelling!=owner && spelling!=owner.substringAfterLast('.')) return false
                out.add(edit(raw,x.type,spelling,next))
                return true
            }
            is MethodCallExpr -> {
                if (x.arguments.size!=1 || x.scope.isEmpty || !chain(x.scope.get(),raw,out,seen,translate)) return false
                val m=x.resolve()
                val a=x.getArgument(0)
                val next=when(x.nameAsString) {
                    "appendString" -> {
                        if (!method(m,oldMutable,"appendString",listOf(string),oldMutable,false) || !stringOperand(a)) return false
                        "append"
                    }
                    "appendSibling" -> {
                        if (!listOf(oldMutable,oldBase).any { method(m,it,"appendSibling",listOf(oldComponent),oldMutable,false) } ||
                            !chain(a,raw,out,seen,translate)) return false
                        "append"
                    }
                    "mergeStyle" -> {
                        if (!method(m,oldMutable,"mergeStyle",listOf(oldFormatting),oldMutable,false) ||
                            a !is FieldAccessExpr || !a.resolve().isEnumConstant ||
                            a.calculateResolvedType().describe()!=oldFormatting) return false
                        val c = a.scope
                        val s=slice(raw,c.range.orElseThrow())
                        if (s!="TextFormatting" && s!=oldFormatting) return false
                        val targetConstant = newBinary.solveType(newFormatting).asEnum().enumConstants
                            .any { it.name == a.nameAsString && it.type.describe()==newFormatting }
                        if(!targetConstant) return false
                        out.add(edit(raw,c,s,newFormatting))
                        "withStyle"
                    }
                    else -> return false
                }
                out.add(edit(raw,x.name,x.nameAsString,next))
                return true
            }
            else -> return false
        }
    }

    // The operand is not moved or duplicated. Restrict to a trusted static String type, not
    // char[], arbitrary Objects, null literals or author overloads with a matching name.
    private fun stringOperand(a: Expression): Boolean =
        !a.isNullLiteralExpr && runCatching{a.calculateResolvedType().describe()==string}.getOrDefault(false)

    private fun offset(s: String, line: Int, col: Int): Int {
        var i=0
        repeat(line-1) { i=s.indexOf('\n',i)+1; require(i>0) }
        return i+col-1
    }
    private fun slice(raw:String,r:Range):String = raw.substring(offset(raw,r.begin.line,r.begin.column),
        offset(raw,r.end.line,r.end.column)+1)
    private fun edit(raw:String,n:Node,from:String,to:String):TextEdit {
        val r=n.range.orElseThrow()
        val a=offset(raw,r.begin.line,r.begin.column);val b=offset(raw,r.end.line,r.end.column)+1
        require(raw.substring(a,b)==from)
        return TextEdit(a,b,from,to)
    }
    private fun applyEdits(raw:String,parts:List<TextEdit>):String {
        val b=StringBuilder(raw)
        for (e in parts.sortedByDescending{it.start}) {
            require(b.substring(e.start,e.endExclusive)==e.before)
            b.replace(e.start,e.endExclusive,e.after)
        }
        return b.toString()
    }

    private companion object {
        const val string = "java.lang.String"
        const val oldComponent = "net.minecraft.util.text.ITextComponent"
        const val newComponent = "net.minecraft.network.chat.Component"
        const val oldSerializer = oldComponent + ".Serializer"
        const val newSerializer = newComponent + ".Serializer"
        const val oldMutable = "net.minecraft.util.text.IFormattableTextComponent"
        const val newMutable = "net.minecraft.network.chat.MutableComponent"
        const val oldBase = "net.minecraft.util.text.TextComponent"
        const val newBase = "net.minecraft.network.chat.BaseComponent"
        const val oldLiteral = "net.minecraft.util.text.StringTextComponent"
        const val newLiteral = "net.minecraft.network.chat.TextComponent"
        const val oldTranslatable = "net.minecraft.util.text.TranslationTextComponent"
        const val newTranslatable = "net.minecraft.network.chat.TranslatableComponent"
        const val oldFormatting = "net.minecraft.util.text.TextFormatting"
        const val newFormatting = "net.minecraft.ChatFormatting"
    }
}
