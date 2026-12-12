package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.AnnotationDeclaration
import com.github.javaparser.ast.body.AnnotationMemberDeclaration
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

/** Typed source declaration capsule for a direct native owner's static feature roster. */
internal class Forge1122FeatureProducerSource(module: Path, oldAbi: String, guava: Path) {
    data class Row(val category: String, val id: String, val enabled: Boolean, val configurable: Boolean, val field: String)
    data class Capsule(val owner: String, val rows: List<Row>, val sources: Map<String,String>)
    private val module = module.toRealPath()
    private val root = this.module.resolve("src/main/java")
    private val graph = linkedMapOf<Path,ByteArray>()
    private val sourceRoots = listOf(root) + gradleChildren()
    private val forge = JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(oldAbi))
    private val solver = CombinedTypeSolver(listOf(forge, JarTypeSolver(guava.also {
        require(it.isAbsolute && Files.isRegularFile(it,NOFOLLOW_LINKS) && it.toRealPath() == it &&
            sha(Files.readAllBytes(it)) == "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480")
    })) + sourceRoots.map(::JavaParserTypeSolver) + JdkClassFileTypeSolver())
    private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        .setSymbolResolver(JavaSymbolSolver(solver)))
    private val files = linkedMapOf<Path,ByteArray>()

    private fun gradleChildren(): List<Path> {
        val cfg=module.resolve("settings.gradle")
        val build=module.resolve("build.gradle")
        if (!Files.isRegularFile(cfg,NOFOLLOW_LINKS) || !Files.isRegularFile(build,NOFOLLOW_LINKS)) return emptyList()
        val include=Regex("""^\s*include\s+['"]:([A-Za-z0-9_.-]+)['"]\s*$""")
        require(cfg.toRealPath()==cfg && build.toRealPath()==build)
        val settings=Files.readAllBytes(cfg).also { graph[cfg]=it }.decodeToString(throwOnInvalidSequence=true)
        val includes=settings.lineSequence().mapNotNull {include.matchEntire(it)?.groupValues?.get(1)}.toList()
        val deps=Files.readAllBytes(build).also { graph[build]=it }.decodeToString(throwOnInvalidSequence=true)
        fun preserve(dir: Path) {
            for (name in listOf("build.gradle","build.gradle.kts","gradle.properties")) {
                val p=dir.resolve(name)
                if (!Files.exists(p,NOFOLLOW_LINKS)) continue
                require(Files.isRegularFile(p,NOFOLLOW_LINKS) && p.toRealPath()==p)
                val bytes=Files.readAllBytes(p)
                require(graph.putIfAbsent(p,bytes)?.contentEquals(bytes)!=false)
            }
        }
        preserve(module)
        return includes.distinct().filter { name ->
            deps.lineSequence().any { Regex("""^\s*(?:compile|implementation|api)\s+project\(['"]:${Regex.escape(name)}['"]\)\s*(?://.*)?$""").matches(it) }
        }.map { module.resolve(it).resolve("src/main/java") }
            .filter { Files.isDirectory(it,NOFOLLOW_LINKS) && it.toRealPath() == it }
            .onEach { preserve(it.parent.parent.parent) }
    }

    fun observe(): Capsule? {
        val candidates=Files.walk(root).use { paths -> paths.filter {
            Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
        }.sorted().map { p ->
            val text=Files.readString(p)
            if ("getSuggestedConfigurationFile" !in text || "@Mod" !in text) null
            else runCatching { observeOwner(p) }.getOrNull()
        }.filter {it!=null}.toList() }
        return candidates.singleOrNull()
    }

    private fun observeOwner(path: Path): Capsule? {
        files.clear()
        files.putAll(graph)
        val klass=parse(path)?.types?.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val ann=klass.annotations.singleOrNull { it.resolve().qualifiedName == MOD }?.asNormalAnnotationExpr() ?: return null
        val owner=ann.pairs.singleOrNull { it.nameAsString=="modid" }?.value?.let(::constant) ?: return null
        val entry=klass.methods.singleOrNull { m ->
            m.parameters.singleOrNull()?.type?.resolve()?.describe()==PRE &&
                m.annotations.any {it.resolve().qualifiedName=="$MOD.EventHandler"}
        } ?: return null
        val statements=entry.body.orElse(null)?.statements ?: return null
        val chunks=statements.windowed(3).mapNotNull { block ->
            val calls=block.map { call(it) ?: return@mapNotNull null }
            val startup=calls[2]
            val arg=startup.arguments.singleOrNull()?.takeIf {it.isMethodCallExpr}?.asMethodCallExpr() ?: return@mapNotNull null
            val native=arg.resolve()
            if (native !is JavassistMethodDeclaration || native.declaringType().qualifiedName!=PRE ||
                native.name!="getSuggestedConfigurationFile" || native.returnType.describe()!="java.io.File" ||
                arg.scope.orElse(null)?.toString()!=entry.parameters.single().nameAsString) return@mapNotNull null
            val scope=startup.scope.orElse(null)?.takeIf {it.isNameExpr}?.asNameExpr() ?: return@mapNotNull null
            val field=scope.resolve().takeIf {it.isField}?.asField() ?: return@mapNotNull null
            if (field.declaringType().qualifiedName!=klass.resolve().qualifiedName ||
                calls.take(2).any {it.scope.orElse(null)?.toString()!=scope.nameAsString}) return@mapNotNull null
            val ctorField=klass.fields.singleOrNull {f -> f.isFinal && f.variables.singleOrNull()?.nameAsString==field.name} ?: return@mapNotNull null
            val ctor=ctorField.variables.single().initializer.orElse(null)?.takeIf {it.isObjectCreationExpr}?.asObjectCreationExpr() ?: return@mapNotNull null
            val helperType=startup.resolve().declaringType().qualifiedName
            if (ctor.type.resolve().describe()!=helperType || ctor.arguments.singleOrNull()?.let(::constant)!=owner) return@mapNotNull null
            val helper=sourceType(helperType) as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
            val fileInit=helper.methods.singleOrNull {it.nameAsString==startup.nameAsString &&
                it.parameters.singleOrNull()?.type?.resolve()?.describe()=="java.io.File"} ?: return@mapNotNull null
            val forward=call(fileInit.body.orElse(null)?.statements?.singleOrNull()) ?: return@mapNotNull null
            val created=forward.arguments.singleOrNull()?.takeIf {it.isObjectCreationExpr}?.asObjectCreationExpr() ?: return@mapNotNull null
            if (forward.resolve().declaringType().qualifiedName != helperType || created.type.resolve().describe()!=CONFIG ||
                created.arguments.singleOrNull()?.toString()!=fileInit.parameters.single().nameAsString) return@mapNotNull null
            val next=helper.methods.singleOrNull {it.nameAsString==forward.nameAsString &&
                it.parameters.singleOrNull()?.type?.resolve()?.describe()==CONFIG} ?: return@mapNotNull null
            val body=next.body.orElse(null)?.statements ?: return@mapNotNull null
            val roles=calls.take(2).map {registration ->
                val reg=helper.methods.singleOrNull {it.nameAsString==registration.nameAsString} ?: return@mapNotNull null
                if (registration.resolve().declaringType().qualifiedName!=helperType) return@mapNotNull null
                val expectedParam=reg.parameters.singleOrNull() ?: return@mapNotNull null
                val update=call(reg.body.orElse(null)?.statements?.singleOrNull()) ?: return@mapNotNull null
                if (update.nameAsString!="add" || update.arguments.singleOrNull()?.toString()!=expectedParam.nameAsString ||
                    update.resolve().declaringType().qualifiedName != "java.util.Set") return@mapNotNull null
                val set=update.scope.orElse(null)?.toString() ?: return@mapNotNull null
                val loop=body.filter {it.isForEachStmt}.map {it.asForEachStmt()}.singleOrNull {
                    it.iterable.toString()==set && call(it.body)?.arguments?.singleOrNull()?.toString()==it.variable.variables.single().nameAsString
                } ?: return@mapNotNull null
                val collect=call(loop.body) ?: return@mapNotNull null
                if (collect.arguments.singleOrNull()?.toString()!=loop.variable.variables.single().nameAsString) return@mapNotNull null
                val manager=sourceType(collect.resolve().declaringType().qualifiedName) as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
                val managerName=collect.scope.orElse(null)?.takeIf {it.isNameExpr}?.asNameExpr()?.nameAsString ?: return@mapNotNull null
                // Bind the collected feature manager to the same Configuration and to the
                // registration call publishing the resulting property table for GUI use.
                val bind = body.mapNotNull { statement ->
                    statement.takeIf {it.isExpressionStmt}?.asExpressionStmt()?.expression
                        ?.takeIf {it.isVariableDeclarationExpr}?.asVariableDeclarationExpr()?.variables?.singleOrNull()
                }.singleOrNull { v ->
                    val init=v.initializer.orElse(null)?.takeIf {it.isMethodCallExpr}?.asMethodCallExpr()
                    init?.scope?.orElse(null)?.toString()==managerName &&
                        init?.arguments?.singleOrNull()?.toString()==next.parameters.single().nameAsString
                } ?: return@mapNotNull null
                val properties=bind.initializer.orElseThrow().asMethodCallExpr().resolve()
                if (properties.declaringType().qualifiedName!=manager.resolve().qualifiedName ||
                    properties.returnType.describe().substringBefore('<')!="com.google.common.collect.Table") return@mapNotNull null
                val publish=body.mapNotNull(::call).singleOrNull {it.arguments.map(Expression::toString)==listOf(managerName,bind.nameAsString)}
                    ?: return@mapNotNull null
                val receiver=publish.scope.orElse(null)?.takeIf {it.isFieldAccessExpr}?.asFieldAccessExpr()?.resolve()
                    ?.takeIf {it.isField}?.asField() ?: return@mapNotNull null
                val registry=sourceType(receiver.declaringType().qualifiedName) as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
                val register=publish.resolve()
                if (!receiver.isStatic || receiver.type.describe()!=registry.resolve().qualifiedName ||
                    register.declaringType().qualifiedName!=registry.resolve().qualifiedName ||
                    register.returnType.describe()!="void" || register.numberOfParams!=2 ||
                    register.getParam(1).type.describe().substringBefore('<')!="com.google.common.collect.Table" ||
                    registry.findAll(MethodCallExpr::class.java).none { call ->
                        call.nameAsString=="activeModContainer" && runCatching {
                            val native=call.resolve()
                            native is JavassistMethodDeclaration && native.declaringType().qualifiedName=="net.minecraftforge.fml.common.Loader"
                        }.getOrDefault(false)
                    }) return@mapNotNull null
                val collector=manager.methods.singleOrNull {it.nameAsString==collect.nameAsString} ?: return@mapNotNull null
                val holder=registration.arguments.singleOrNull()?.takeIf {it.isClassExpr}?.asClassExpr()?.type?.resolve()?.describe() ?: return@mapNotNull null
                val sourceHolder=klass.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull {it.resolve().qualifiedName==holder} ?: return@mapNotNull null
                if (!sourceHolder.isPublic || !sourceHolder.isStatic || sourceHolder.extendedTypes.isNotEmpty()) return@mapNotNull null
                val all=klass.findAll(MethodCallExpr::class.java).filter {it.nameAsString==registration.nameAsString &&
                    it.scope.orElse(null)?.toString()==scope.nameAsString}
                if (all.size!=1) return@mapNotNull null
                rows(collector,sourceHolder) ?: return@mapNotNull null
            }
            roles.flatten().takeIf { it.map { r -> r.category to r.id }.toSet().size==it.size }
        }
        val results=chunks.singleOrNull()?.takeIf {it.isNotEmpty()} ?: return null
        if (files.any { (p,b) -> p.toRealPath()!=p || !Files.readAllBytes(p).contentEquals(b) }) return null
        return Capsule(owner,results,files.mapKeys {module.relativize(it.key).toString()}.mapValues {sha(it.value)})
    }

    private fun rows(collector: MethodDeclaration, holder: ClassOrInterfaceDeclaration): List<Row>? {
        val loop=collector.body.orElse(null)?.statements?.singleOrNull()?.takeIf {it.isForEachStmt}?.asForEachStmt() ?: return null
        val fields=loop.iterable.takeIf {it.isMethodCallExpr}?.asMethodCallExpr() ?: return null
        val nativeFields=fields.resolve()
        if (nativeFields.declaringType().qualifiedName!="java.lang.Class" || fields.nameAsString!="getFields" ||
            fields.arguments.isNotEmpty() || fields.scope.orElse(null)?.toString()!=collector.parameters.single().nameAsString) return null
        val body=loop.body.takeIf {it.isBlockStmt}?.asBlockStmt()?.statements ?: return null
        if (body.size!=3) return null
        val found=body[0].takeIf {it.isExpressionStmt}?.asExpressionStmt()?.expression
            ?.takeIf {it.isVariableDeclarationExpr}?.asVariableDeclarationExpr()?.variables?.singleOrNull() ?: return null
        val get=found.initializer.orElse(null)?.takeIf {it.isMethodCallExpr}?.asMethodCallExpr() ?: return null
        if (get.resolve().declaringType().qualifiedName!="java.lang.reflect.Field" || get.nameAsString!="getAnnotation" ||
            get.scope.orElse(null)?.toString()!=loop.variable.variables.single().nameAsString) return null
        val annotation=get.arguments.singleOrNull()?.takeIf {it.isClassExpr}?.asClassExpr()?.type?.resolve()?.describe() ?: return null
        val condition=body[1].takeIf {it.isIfStmt}?.asIfStmt() ?: return null
        val eq=condition.condition.takeIf {it.isBinaryExpr}?.asBinaryExpr() ?: return null
        if (eq.operator!=com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS ||
            eq.left.toString()!=found.nameAsString || !eq.right.isNullLiteralExpr || !condition.thenStmt.isContinueStmt || condition.elseStmt.isPresent) return null
        val put=call(body[2]) ?: return null
        if (put.nameAsString!="put" || put.scope.orElse(null)?.calculateResolvedType()?.describe()?.substringBefore('<')!="com.google.common.collect.Table" ||
            put.arguments.size!=3) return null
        val category=constant(put.arguments[0]) ?: return null
        val id=member(put.arguments[1],found.nameAsString,annotation,"java.lang.String") ?: return null
        val new=put.arguments[2].takeIf {it.isObjectCreationExpr}?.asObjectCreationExpr() ?: return null
        if (new.arguments.size!=2 || new.anonymousClassBody.isPresent) return null
        val enabled=member(new.arguments[0],found.nameAsString,annotation,"boolean") ?: return null
        val configurable=member(new.arguments[1],found.nameAsString,annotation,"boolean") ?: return null
        val declaration=sourceType(annotation) as? AnnotationDeclaration ?: return null
        fun flag(key: String, supplied: Map<String,Expression>): Boolean? =
            (supplied[key] ?: declaration.members.filterIsInstance<AnnotationMemberDeclaration>()
                .singleOrNull {it.nameAsString==key}?.defaultValue?.orElse(null))
                ?.takeIf {it.isBooleanLiteralExpr}?.asBooleanLiteralExpr()?.value
        return holder.fields.flatMap { f ->
            val selected=f.annotations.singleOrNull {it.resolve().qualifiedName==annotation} ?: return@flatMap emptyList()
            if (!f.isPublic || !f.isStatic || f.variables.size!=1 || !selected.isNormalAnnotationExpr) return null
            val supplied=selected.asNormalAnnotationExpr().pairs.associate {it.nameAsString to it.value}
            val key=supplied[id]?.let(::constant) ?: return null
            val on=flag(enabled,supplied) ?: return null
            val configurableFlag=flag(configurable,supplied) ?: return null
            listOf(Row(category,key,on,configurableFlag,holder.resolve().qualifiedName+"."+f.variables.single().nameAsString))
        }
    }

    private fun sourceType(name: String): com.github.javaparser.ast.body.TypeDeclaration<*>? {
        if (!name.matches(Regex("[A-Za-z_$][A-Za-z_0-9$]*(\\.[A-Za-z_$][A-Za-z_0-9$]*)*"))) return null
        val paths=sourceRoots.map{it.resolve(name.replace('.','/')+".java")}.filter {Files.isRegularFile(it,NOFOLLOW_LINKS)}
        return paths.singleOrNull()?.let(::parse)?.types?.singleOrNull()
    }

    private fun parse(p: Path): com.github.javaparser.ast.CompilationUnit? {
        require(p.toRealPath()==p)
        val b=Files.readAllBytes(p)
        val result=parser.parse(b.decodeToString(throwOnInvalidSequence=true))
        require(files.putIfAbsent(p,b)?.contentEquals(b) != false) { "Source changed during feature attribution" }
        return result.result.orElse(null)?.takeIf {result.isSuccessful}
    }
    private fun constant(e: Expression): String? {
        if (e.isStringLiteralExpr) return e.asStringLiteralExpr().asString()
        val v=when {e.isNameExpr -> e.asNameExpr().resolve();e.isFieldAccessExpr->e.asFieldAccessExpr().resolve();else->return null}
        val f=v.takeIf {it.isField}?.asField() ?: return null
        val type=sourceType(f.declaringType().qualifiedName) ?: return null
        return type.fields.singleOrNull {it.isStatic&&it.isFinal && it.variables.singleOrNull()?.nameAsString==f.name}?.variables?.single()
            ?.initializer?.orElse(null)?.takeIf {it.isStringLiteralExpr}?.asStringLiteralExpr()?.asString()
    }
    private fun member(e: Expression, receiver: String, annotation: String, type: String): String? {
        val m=e.takeIf {it.isMethodCallExpr}?.asMethodCallExpr() ?: return null
        if (m.scope.orElse(null)?.toString()!=receiver || m.arguments.isNotEmpty()) return null
        // JavaParser resolves annotation member calls through their frozen declaration below.
        val decl=sourceType(annotation) as? AnnotationDeclaration ?: return null
        return m.nameAsString.takeIf { k -> decl.members.filterIsInstance<AnnotationMemberDeclaration>()
            .any {it.nameAsString==k && it.type.resolve().describe()==type} }
    }
    private fun call(s: Statement?): MethodCallExpr? =
        s?.takeIf {it.isExpressionStmt}?.asExpressionStmt()?.expression?.takeIf {it.isMethodCallExpr}?.asMethodCallExpr()
    private fun sha(b: ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b))
    private companion object {
        const val MOD="net.minecraftforge.fml.common.Mod"
        const val PRE="net.minecraftforge.fml.common.event.FMLPreInitializationEvent"
        const val CONFIG="net.minecraftforge.common.config.Configuration"
    }
}
