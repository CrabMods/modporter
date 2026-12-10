package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.javassistmodel.JavassistMethodDeclaration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Observes a narrow direct legacy config-owner slice; keeps all author callbacks opaque and unmodified. */
internal class Forge1122LegacyPreInitConfigFlow(private val oldJar: String) {
    data class Flow(val file: String, val sha256: String, val line: Int, val modId: String,
                    val owner: String, val processor: String, val configType: String, val listener: String,
                    val onSave: Forge1122ConfigOnSaveListener.Evidence? = null)

    fun observe(module: Path): List<Flow> {
        val source = module.toRealPath().resolve("src/main/java")
        require(Files.isDirectory(source,NOFOLLOW_LINKS) && source.toRealPath()==source)
        val jar=Forge1122StatePropertiesPass.verifyAbi(oldJar)
        val solver=CombinedTypeSolver(JarTypeSolver(jar),JavaParserTypeSolver(source),ReflectionTypeSolver())
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            .setSymbolResolver(JavaSymbolSolver(solver)))
        val observed=mutableListOf<Flow>()
        Files.walk(source).use { files -> files.filter { Files.isRegularFile(it,NOFOLLOW_LINKS) &&
            it.fileName.toString().endsWith(".java") }.sorted().forEach { file ->
            val before=Files.readAllBytes(file)
            val s=before.decodeToString(throwOnInvalidSequence=true)
            require(file.toRealPath()==file)
            if ("getSuggestedConfigurationFile" !in s) return@forEach
            val parsed=parser.parse(s)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return@forEach
            val unit=parsed.result.get()
            val path=source.relativize(file).toString()
            val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(before))
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                runCatching { flow(method,path,digest) }.getOrNull()?.let { f ->
                    val save = runCatching { Forge1122ConfigOnSaveListener.observe(source,solver,f.listener) }.getOrNull()
                    observed.add(f.copy(onSave=save))
                }
            }
            require(Files.readAllBytes(file).contentEquals(before)) { "Legacy owner source changed during observation" }
        } }
        Forge1122StatePropertiesPass.verifyAbi(oldJar)
        return observed.sortedWith(compareBy(Flow::file,Flow::line))
    }

    private fun flow(method: MethodDeclaration, file: String, hash: String): Flow? {
        if (method.isStatic || method.parameters.size!=1 || method.type.asString()!="void" ||
            method.annotations.none { it.resolve().qualifiedName==HANDLER }) return null
        val enclosing=method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val mod = enclosing.annotations.singleOrNull { it.resolve().qualifiedName==MOD } ?: return null
        if (!mod.isNormalAnnotationExpr) return null
        val owner=mod.asNormalAnnotationExpr().pairs.singleOrNull { it.nameAsString=="modid" }
            ?.let { constant(it.value) } ?: return null
        val event=method.parameters.single()
        if (event.type.resolve().describe()!=PRE) return null
        val statements=method.body.orElse(null)?.statements ?: return null
        val candidates=statements.windowed(5,1).mapNotNull { slice ->
            val selected=local(slice[0]) ?: return@mapNotNull null
            val init=selected.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return@mapNotNull null
            if (selected.type.resolve().describe()!="java.io.File" || !selected.isFinalLocal() ||
                !nativeCall(init,PRE,"getSuggestedConfigurationFile", emptyList(),"java.io.File") ||
                init.scope.orElse(null)?.let { sameParameter(it,event) } != true) return@mapNotNull null
            val config=local(slice[1]) ?: return@mapNotNull null
            val creation=config.initializer.orElse(null)?.takeIf { it.isObjectCreationExpr }?.asObjectCreationExpr() ?: return@mapNotNull null
            val ctor=creation.resolve()
            if (config.type.resolve().describe()!=CONFIG || ctor.declaringType().qualifiedName!=CONFIG ||
                ctor.numberOfParams!=1 || ctor.getParam(0).type.describe()!="java.io.File" ||
                !sameLocal(creation.getArgument(0),selected)) return@mapNotNull null
            val process=call(slice[2]) ?: return@mapNotNull null
            if (process.arguments.size!=3 || constant(process.getArgument(0))!=owner ||
                !sameLocal(process.getArgument(1),config) || !process.getArgument(2).isClassExpr) return@mapNotNull null
            val procedure=process.resolve()
            if (!procedure.isStatic || procedure.returnType.describe()!="void" ||
                params(procedure).getOrNull(0)!="java.lang.String" || params(procedure).getOrNull(1)!=CONFIG ||
                params(procedure).getOrNull(2)?.startsWith("java.lang.Class")!=true) return@mapNotNull null
            val typed=process.getArgument(2).asClassExpr().type.resolve().describe()
            val register=call(slice[3]) ?: return@mapNotNull null
            if (register.arguments.size!=1 || !nativeCall(register,BUS,"register",listOf("java.lang.Object"),"void")) return@mapNotNull null
            val bus=register.scope.orElse(null)?.takeIf { it.isFieldAccessExpr }?.asFieldAccessExpr()?.resolve() ?: return@mapNotNull null
            if (!bus.isField || bus.name!="EVENT_BUS" ||
                bus.asField().declaringType().qualifiedName!="net.minecraftforge.common.MinecraftForge") return@mapNotNull null
            val listener=register.getArgument(0).takeIf { it.isObjectCreationExpr }?.asObjectCreationExpr() ?: return@mapNotNull null
            val ctorListener=listener.resolve()
            if (listener.arguments.size!=2 || constant(listener.getArgument(0))!=owner ||
                !sameLocal(listener.getArgument(1),config) || ctorListener.numberOfParams!=2 ||
                ctorListener.getParam(0).type.describe()!="java.lang.String" ||
                ctorListener.getParam(1).type.describe()!=CONFIG) return@mapNotNull null
            val cond=slice[4].takeIf { it.isIfStmt }?.asIfStmt() ?: return@mapNotNull null
            if (cond.elseStmt.isPresent) return@mapNotNull null
            val changed=cond.condition.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return@mapNotNull null
            val write=call(cond.thenStmt) ?: return@mapNotNull null
            if (!nativeCall(changed,CONFIG,"hasChanged",emptyList(),"boolean") ||
                !nativeCall(write,CONFIG,"save",emptyList(),"void") ||
                changed.scope.orElse(null)?.let { sameLocal(it,config) }!=true ||
                write.scope.orElse(null)?.let { sameLocal(it,config) }!=true) return@mapNotNull null
            Flow(file,hash,creation.begin.orElseThrow().line,owner,enclosing.resolve().qualifiedName,
                procedure.qualifiedSignature,typed,ctorListener.declaringType().qualifiedName)
        }
        return candidates.singleOrNull()
    }

    private fun constant(e: Expression): String? {
        if (e.isStringLiteralExpr) return e.asStringLiteralExpr().asString()
        val declaration=when {
            e.isNameExpr -> e.asNameExpr().resolve()
            e.isFieldAccessExpr -> e.asFieldAccessExpr().resolve()
            else -> return null
        }
        if (!declaration.isField || !declaration.asField().isStatic) return null
        val node=declaration.toAst().orElse(null) ?: return null
        val field=(node as? FieldDeclaration) ?: node.parentNode.orElse(null) as? FieldDeclaration ?: return null
        if (!field.isStatic || !field.isFinal) return null
        return field.variables.singleOrNull { it.nameAsString==declaration.name }?.initializer?.orElse(null)
            ?.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString()
    }

    private fun sameParameter(e: Expression, p: com.github.javaparser.ast.body.Parameter): Boolean =
        e.isNameExpr && e.asNameExpr().nameAsString==p.nameAsString && e.asNameExpr().resolve().isParameter &&
            e.asNameExpr().resolve().toAst().orElse(null)?.range == p.range

    private fun sameLocal(e: Expression, local: VariableDeclarator): Boolean {
        if (!e.isNameExpr || e.asNameExpr().nameAsString!=local.nameAsString) return false
        val n=e.asNameExpr().resolve().toAst().orElse(null) ?: return false
        return (n as? VariableDeclarator)?.range==local.range ||
            n.findAll(VariableDeclarator::class.java).any { it.nameAsString==local.nameAsString && it.range==local.range }
    }

    private fun local(s: Statement): VariableDeclarator? = s.takeIf { it.isExpressionStmt }
        ?.asExpressionStmt()?.expression?.takeIf { it.isVariableDeclarationExpr }?.asVariableDeclarationExpr()
        ?.variables?.singleOrNull()
    private fun VariableDeclarator.isFinalLocal() =
        (parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.isFinal==true

    private fun call(s: Statement): MethodCallExpr? {
        val one = if (s.isBlockStmt) s.asBlockStmt().statements.singleOrNull() ?: return null else s
        return one.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
            ?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr()
    }
    private fun params(m: ResolvedMethodDeclaration)=(0 until m.numberOfParams).map {m.getParam(it).type.describe()}
    private fun nativeCall(c: MethodCallExpr, owner: String, method: String, args: List<String>, type: String): Boolean {
        if (c.nameAsString!=method) return false
        val m=c.resolve()
        return m is JavassistMethodDeclaration && m.declaringType().qualifiedName==owner &&
            params(m)==args && m.returnType.describe()==type
    }
    private companion object {
        const val MOD="net.minecraftforge.fml.common.Mod"
        const val HANDLER="$MOD.EventHandler"
        const val PRE="net.minecraftforge.fml.common.event.FMLPreInitializationEvent"
        const val CONFIG="net.minecraftforge.common.config.Configuration"
        const val BUS="net.minecraftforge.fml.common.eventhandler.EventBus"
    }
}
