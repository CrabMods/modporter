package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.javassistmodel.JavassistMethodDeclaration
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Exact native server registration + source permission proof; does not install or move client commands. */
internal class Forge1122CommandRegistrationSource(module: Path, abi: String) {
    data class Binding(val owner: String, val name: String, val permission: Int, val sourceSha: Map<String,String>)
    private val module=module.toRealPath()
    private val source=this.module.resolve("src/main/java")
    private val solver=CombinedTypeSolver(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(abi)),
        JavaParserTypeSolver(source),JdkClassFileTypeSolver())
    private val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        .setSymbolResolver(JavaSymbolSolver(solver)))
    private val files=linkedMapOf<Path,ByteArray>()

    fun observe(flow: Forge1122LegacyPreInitConfigFlow.Flow): Binding? {
        files.clear()
        val owner=read(flow.owner) ?: return null
        val ownerPath=source.resolve(flow.file)
        if (files[ownerPath]?.let(::sha)!=flow.sha256) return null
        val stage=owner.methods.singleOrNull { m ->
            !m.isStatic && m.type.isVoidType &&
                m.parameters.singleOrNull()?.type?.resolve()?.describe()==START &&
                m.annotations.any {it.resolve().qualifiedName=="net.minecraftforge.fml.common.Mod.EventHandler"}
        } ?: return null
        val candidates=stage.body.orElse(null)?.statements?.mapNotNull {s ->
            val registry=call(s) ?: return@mapNotNull null
            if (registry.nameAsString!="registerServerCommand" || registry.arguments.size!=1 ||
                registry.scope.orElse(null)?.toString()!=stage.parameters.single().nameAsString) return@mapNotNull null
            val operation=registry.resolve()
            if (operation !is JavassistMethodDeclaration || operation.declaringType().qualifiedName!=START ||
                operation.numberOfParams!=1 || operation.getParam(0).type.describe()!=COMMAND) return@mapNotNull null
            val created=registry.arguments.single().takeIf {it.isObjectCreationExpr}?.asObjectCreationExpr() ?: return@mapNotNull null
            if (created.anonymousClassBody.isPresent || created.arguments.size!=2 ||
                created.arguments[1].takeIf {it.isBooleanLiteralExpr}?.asBooleanLiteralExpr()?.value!=true) return@mapNotNull null
            val commandName=created.arguments[0].takeIf {it.isStringLiteralExpr}?.asStringLiteralExpr()?.asString()
                ?.takeIf {it.matches(Regex("[a-z0-9_-]+"))} ?: return@mapNotNull null
            val kind=read(created.resolve().declaringType().qualifiedName) ?: return@mapNotNull null
            val base=read(kind.extendedTypes.singleOrNull()?.resolve()?.describe() ?: return@mapNotNull null) ?: return@mapNotNull null
            val ctor=kind.constructors.singleOrNull() ?: return@mapNotNull null
            val delegate=ctor.body.statements.singleOrNull()?.takeIf {it.isExplicitConstructorInvocationStmt}
                ?.asExplicitConstructorInvocationStmt() ?: return@mapNotNull null
            if (ctor.parameters.map {it.type.resolve().describe()}!=listOf("java.lang.String","boolean") ||
                delegate.isThis || delegate.arguments.map {it.toString()}!=ctor.parameters.map {it.nameAsString}) return@mapNotNull null
            if (kind.methods.any {it.nameAsString in setOf("checkPermission","getName","getAliases")}) return@mapNotNull null
            val execute=override(kind,"execute",listOf(SERVER,SENDER,"java.lang.String[]")) ?: return@mapNotNull null
            val targets=execute.findAll(MethodCallExpr::class.java).filter {it.nameAsString=="getConfig"}
            val lookup=targets.singleOrNull()?.resolve() ?: return@mapNotNull null
            if (!lookup.isStatic ||
                !flow.processor.startsWith(lookup.declaringType().qualifiedName+".")) return@mapNotNull null
            val arguments=kind.methods.singleOrNull { method->method.findAll(MethodCallExpr::class.java)
                .count {it.nameAsString=="tryChangeValue"}==1 } ?: return@mapNotNull null
            val mutate=arguments.findAll(MethodCallExpr::class.java).single {it.nameAsString=="tryChangeValue"}.resolve()
            if (mutate.numberOfParams!=1 || mutate.getParam(0).type.describe()!="java.lang.String[]") return@mapNotNull null
            val permission=permission(base) ?: return@mapNotNull null
            commandName to permission
        }.orEmpty()
        val found=candidates.singleOrNull() ?: return null
        if (files.any {(file,bytes)->file.toRealPath()!=file || !Files.readAllBytes(file).contentEquals(bytes)}) return null
        return Binding(flow.modId,found.first,found.second,files.mapKeys {module.relativize(it.key).toString()}.mapValues {sha(it.value)})
    }

    private fun permission(base: ClassOrInterfaceDeclaration): Int? {
        if (base.implementedTypes.singleOrNull()?.resolve()?.describe()!=COMMAND ||
            base.extendedTypes.isNotEmpty() || !base.isAbstract) return null
        val m=override(base,"checkPermission",listOf(SERVER,SENDER)) ?: return null
        val r=m.body.orElse(null)?.statements?.singleOrNull()?.takeIf {it.isReturnStmt}?.asReturnStmt()?.expression?.orElse(null)
            ?.takeIf {it.isConditionalExpr}?.asConditionalExpr() ?: return null
        if (r.elseExpr.takeIf {it.isBooleanLiteralExpr}?.asBooleanLiteralExpr()?.value!=true) return null
        val permission=r.thenExpr.takeIf {it.isMethodCallExpr}?.asMethodCallExpr() ?: return null
        val call=permission.resolve()
        if (call !is JavassistMethodDeclaration || call.declaringType().qualifiedName!=SENDER ||
            call.name!="canUseCommand" || permission.arguments.size!=2 ||
            permission.scope.orElse(null)?.toString()!=m.parameters[1].nameAsString) return null
        val level=permission.arguments[0].takeIf {it.isIntegerLiteralExpr}?.asIntegerLiteralExpr()?.asNumber()?.toInt() ?: return null
        if (level !in 0..4) return null
        val boolField=finalField(r.condition,base,"boolean") ?: return null
        val nameField=finalField(permission.arguments[1],base,"java.lang.String") ?: return null
        val nameGetter=override(base,"getName",emptyList()) ?: return null
        if (finalField(returned(nameGetter) ?: return null,base,"java.lang.String")!=nameField) return null
        val aliases=override(base,"getAliases",emptyList()) ?: return null
        val noAliases=returned(aliases)?.takeIf {it.isMethodCallExpr}?.asMethodCallExpr() ?: return null
        if (noAliases.nameAsString!="emptyList" || noAliases.arguments.isNotEmpty() ||
            noAliases.resolve().declaringType().qualifiedName!="java.util.Collections") return null
        val c=base.constructors.singleOrNull() ?: return null
        if (c.parameters.map {it.type.resolve().describe()}!=listOf("java.lang.String","boolean") || c.body.statements.size!=2) return null
        val writes=c.body.statements.map {
            it.takeIf {it.isExpressionStmt}?.asExpressionStmt()?.expression?.takeIf {it.isAssignExpr}?.asAssignExpr()
                ?: return null
        }
        val names=mapOf(nameField to c.parameters[0].nameAsString,boolField to c.parameters[1].nameAsString)
        if (writes.any { write ->
            write.operator!=com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN ||
                names[write.target.toString().removePrefix("this.")]!=write.value.toString()
        } || writes.map {it.target.toString().removePrefix("this.")}.toSet()!=names.keys) return null
        return level
    }

    private fun returned(m: MethodDeclaration): Expression? =
        m.body.orElse(null)?.statements?.singleOrNull()?.takeIf {it.isReturnStmt}
            ?.asReturnStmt()?.expression?.orElse(null)

    private fun finalField(e: Expression, base: ClassOrInterfaceDeclaration, type: String): String? {
        val r=e.takeIf {it.isNameExpr}?.asNameExpr()?.resolve()?.takeIf {it.isField}?.asField() ?: return null
        if (r.declaringType().qualifiedName != base.resolve().qualifiedName || r.type.describe()!=type || r.isStatic) return null
        return r.name.takeIf {k->base.fields.singleOrNull {it.isFinal && it.variables.singleOrNull()?.nameAsString==k}!=null}
    }

    private fun override(owner: ClassOrInterfaceDeclaration, name: String, params: List<String>): MethodDeclaration? =
        owner.methods.singleOrNull {it.nameAsString==name && it.isPublic && !it.isStatic &&
            it.parameters.map {p->p.type.resolve().describe()}==params &&
            it.annotations.any {a->a.resolve().qualifiedName=="java.lang.Override"}}

    private fun read(name: String): ClassOrInterfaceDeclaration? {
        if (!name.matches(Regex("[A-Za-z_$][A-Za-z_0-9$]*(\\.[A-Za-z_$][A-Za-z_0-9$]*)*"))) return null
        val p=source.resolve(name.replace('.','/')+".java")
        if (!Files.isRegularFile(p,NOFOLLOW_LINKS) || p.toRealPath()!=p) return null
        val bytes=Files.readAllBytes(p)
        require(files.putIfAbsent(p,bytes)?.contentEquals(bytes)!=false)
        val result=parser.parse(bytes.decodeToString(throwOnInvalidSequence=true))
        val c=result.result.orElse(null)?.types?.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        return c.takeIf {result.isSuccessful && c.resolve().qualifiedName==name}
    }

    private fun call(s: Statement) = s.takeIf {it.isExpressionStmt}?.asExpressionStmt()?.expression
        ?.takeIf {it.isMethodCallExpr}?.asMethodCallExpr()
    private fun sha(b: ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b))
    private companion object {
        const val COMMAND="net.minecraft.command.ICommand"
        const val SENDER="net.minecraft.command.ICommandSender"
        const val SERVER="net.minecraft.server.MinecraftServer"
        const val START="net.minecraftforge.fml.common.event.FMLServerStartingEvent"
    }
}
