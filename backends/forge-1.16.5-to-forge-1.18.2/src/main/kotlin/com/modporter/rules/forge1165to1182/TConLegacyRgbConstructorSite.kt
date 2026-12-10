package com.modporter.rules.forge1165to1182

import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.resolution.TypeSolver

/**
 * Plans the old fixed-color constructor source slice. This is intentionally not a Pass:
 * caller must authenticate the runtime and close the native supplier cohort.
 * No code outside the single authenticated constructor invocation is touched.
 */
internal class TConLegacyRgbConstructorSite(private val old: TypeSolver, private val target: TypeSolver) {
    data class Site(val className: String, val rgb: Int, val start: Int, val end: Int,
        val expected: String, val replacement: String)

    fun analyze(raw: String, unit: CompilationUnit): List<Site> = runCatching {
        if (unit.tokenRange.orElseThrow().toString().trimEnd() != raw.trimEnd() || !nativeContract()) return emptyList()
        val authored = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (protectedNamespaces.any { it == authored || authored.startsWith("$it.") } ||
            shadowsBridgePrefix(unit)) return emptyList()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty()) return emptyList()
        owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().mapNotNull { clazz ->
            runCatching { site(raw,clazz) }.getOrNull()
        }
    }.getOrDefault(emptyList())

    /**
     * The generated call starts with the package prefix "com". In Java expression context,
     * an authored binding of that first name can take priority over the package spelling.
     * No wildcard imports or such authored declarations belong to this closed source profile.
     */
    private fun shadowsBridgePrefix(unit: CompilationUnit): Boolean =
        unit.imports.any { it.isAsterisk || it.nameAsString.substringAfterLast('.') == "com" } ||
            unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString == "com" } ||
            unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == "com" } ||
            unit.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == "com" } ||
            unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == "com" } ||
            unit.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java).any { it.nameAsString == "com" } ||
            unit.findAll(com.github.javaparser.ast.body.EnumConstantDeclaration::class.java).any { it.nameAsString == "com" }

    private fun site(raw: String, clazz: ClassOrInterfaceDeclaration): Site? {
        if (!clazz.isPrivate || !clazz.isStatic || !clazz.isFinal || clazz.isInterface || clazz.isAbstract ||
            clazz.extendedTypes.size != 1 || clazz.implementedTypes.isNotEmpty() || clazz.typeParameters.isNotEmpty()) return null
        val parent = clazz.extendedTypes.single().resolve()
        if (!parent.isReferenceType || parent.asReferenceType().qualifiedName != modifier) return null
        // The setter executes after the target super ctor; an authored initializer or hook
        // could observe the default before it. Also do not change authored style dispatch.
        if (clazz.members.filterIsInstance<InitializerDeclaration>().any { !it.isStatic } ||
            clazz.fields.any { f -> !f.isStatic && f.variables.any { it.initializer.isPresent } } ||
            clazz.methods.any { it.nameAsString in changedVirtualApis }) return null
        val ctor = clazz.constructors.singleOrNull() ?: return null
        if (clazz.members.size != 1 || clazz.annotations.isNotEmpty() || !ctor.isPrivate || ctor.annotations.isNotEmpty() ||
            ctor.parameters.isNotEmpty() || ctor.thrownExceptions.isNotEmpty() || ctor.body.statements.size != 1) return null
        val entry = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return null
        if (entry.isThis || entry.expression.isPresent || entry.arguments.size != 1 || entry.typeArguments.isPresent) return null
        val literal = entry.getArgument(0) as? IntegerLiteralExpr ?: return null
        val number = literal.asNumber().toLong()
        if (number !in 0..0xFFFFFFL) return null
        val c = entry.resolve()
        if (c.declaringType().qualifiedName != modifier || c.numberOfParams != 1 ||
            c.getParam(0).type.describe() != "int" || c.accessSpecifier() != AccessSpecifier.PUBLIC ||
            c.toAst().isPresent) return null
        val range = entry.range.orElseThrow()
        val a = offset(raw, range.begin.line, range.begin.column)
        val b = offset(raw, range.end.line, range.end.column)+1
        val want = "super(${literal.value});"
        if (raw.substring(a,b) != want) return null
        val startLine = offset(raw, range.begin.line,1)
        val indentation = raw.substring(startLine,a)
        if (indentation.any { it != ' ' && it != '\t' }) return null
        val eol = if (raw.contains("\r\n")) "\r\n" else "\n"
        val lineEnd = raw.indexOf('\n',b).let { if (it==-1) raw.length else it }
        if (raw.substring(b,lineEnd).any { !it.isWhitespace() }) return null
        return Site(clazz.resolve().qualifiedName, number.toInt(), a,b,want,
            "super();$eol$indentation$bridge.bind(this, ${literal.value});")
    }

    private fun nativeContract(): Boolean {
        val source = old.solveType(modifier)
        val dest = target.solveType(modifier)
        if (source.toAst().isPresent || dest.toAst().isPresent) return false
        val from = source.constructors.count { c ->
            c.accessSpecifier()==AccessSpecifier.PUBLIC && c.numberOfParams==1 &&
                c.getParam(0).type.describe()=="int"
        }
        val to = dest.constructors.count { c -> c.accessSpecifier()==AccessSpecifier.PUBLIC && c.numberOfParams==0 }
        val lookup = dest.declaredMethods.count { m ->
            m.name=="getTextColor" && m.accessSpecifier()==AccessSpecifier.PUBLIC && !m.isStatic &&
                m.numberOfParams==0 && m.returnType.describe()=="net.minecraft.network.chat.TextColor"
        }
        return from==1 && to==1 && lookup==1
    }

    private fun offset(raw:String,line:Int,column:Int):Int {
        var i=0
        repeat(line-1) { i=raw.indexOf('\n',i)+1; require(i>0) }
        return i+column-1
    }

    private companion object {
        const val modifier="slimeknights.tconstruct.library.modifiers.Modifier"
        const val bridge="com.modporter.runtime.forge1182.tcon.LegacyModifierRgb"
        val protectedNamespaces=setOf("net.minecraft","net.minecraftforge","slimeknights.mantle","slimeknights.tconstruct","com.modporter.runtime")
        val changedVirtualApis=setOf("registerHooks","getColor","getTextColor","getDisplayName","applyStyle")
    }
}
