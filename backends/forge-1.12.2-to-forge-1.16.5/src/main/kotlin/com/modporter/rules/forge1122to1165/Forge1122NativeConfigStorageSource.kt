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

/** Exact registered Post storage contract. Does not assert all author writes/registrations have migrated. */
internal class Forge1122NativeConfigStorageSource(abi: String, guava: Path, module: Path) {
    data class Evidence(val owner: String, val ownerSha: String, val storageType: String, val storageSha: String)
    private val root = module.toRealPath().resolve("src/main/java")
    private val forge = Forge1122StatePropertiesPass.verifyAbi(abi)
    private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private val solver = CombinedTypeSolver(JarTypeSolver(forge), JarTypeSolver(guava.also {
        require(it.isAbsolute && Files.isRegularFile(it,NOFOLLOW_LINKS) && it.toRealPath() == it &&
            sha(Files.readAllBytes(it)) == "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480") {
            "Expected exact Guava 21 for legacy ConfigStorage attribution"
        }
    }),JavaParserTypeSolver(root),JdkClassFileTypeSolver())
    private val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        .setSymbolResolver(JavaSymbolSolver(solver)))

    private data class Parsed(val cls: ClassOrInterfaceDeclaration, val path: Path, val bytes: ByteArray)

    fun observe(flow: Forge1122LegacyPreInitConfigFlow.Flow): Evidence? {
        val owner = parse(flow.owner) ?: return null
        if (sha(owner.bytes) != flow.sha256) return null
        val pre = owner.cls.methods.singleOrNull { m ->
            m.parameters.size == 1 && m.parameters.single().type.resolve().describe() == PRE &&
                m.annotations.any { it.resolve().qualifiedName == "$MOD.EventHandler" }
        } ?: return null
        val candidates = pre.body.orElse(null)?.statements?.mapNotNull { s ->
            val call = invoke(s) ?: return@mapNotNull null
            if (!native(call,BUS,"register",listOf("java.lang.Object"),"void") || !eventBus(call.scope.orElse(null))) return@mapNotNull null
            val field = call.arguments.singleOrNull()?.takeIf { it.isFieldAccessExpr }?.asFieldAccessExpr()?.resolve()
                ?.takeIf { it.isField }?.asField() ?: return@mapNotNull null
            if (!field.isStatic || field.type.describe() != field.declaringType().qualifiedName) return@mapNotNull null
            val subject = parse(field.declaringType().qualifiedName) ?: return@mapNotNull null
            subject.takeIf { storage(it.cls, field.name) }
        }.orEmpty()
        val storage = candidates.singleOrNull() ?: return null
        if (!Files.readAllBytes(owner.path).contentEquals(owner.bytes) || !Files.readAllBytes(storage.path).contentEquals(storage.bytes))
            return null
        return Evidence(flow.modId,flow.sha256,storage.cls.resolve().qualifiedName,sha(storage.bytes))
    }

    private fun storage(c: ClassOrInterfaceDeclaration, singleton: String): Boolean {
        if (c.isInterface || c.extendedTypes.isNotEmpty() || c.implementedTypes.isNotEmpty() || c.members.size != 6 ||
            c.fields.size != 2 || c.methods.size != 4 || c.annotations.isNotEmpty()) return false
        val type = c.resolve().qualifiedName
        val one = c.fields.singleOrNull { it.variables.singleOrNull()?.nameAsString == singleton } ?: return false
        val init = one.variables.single().initializer.orElse(null)?.takeIf { it.isObjectCreationExpr }?.asObjectCreationExpr()
            ?: return false
        if (!one.isPublic || !one.isFinal || !one.isStatic || init.arguments.isNotEmpty() ||
            init.anonymousClassBody.isPresent || init.resolve().declaringType().qualifiedName != type) return false
        val values = c.fields.single { it !== one }
        val ov = values.variables.singleOrNull() ?: return false
        val table = ov.nameAsString
        val make = ov.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        if (!values.isPrivate || values.isStatic || ov.type.resolve().describe() != "$MULTIMAP<java.lang.String, $CONFIG>" ||
            !native(make,GUAVA_MAP,"create",emptyList(),GUAVA_MAP,rawResult=true)) return false
        val hook = c.methods.singleOrNull { m ->
            m.annotations.singleOrNull()?.let { it.isMarkerAnnotationExpr && it.resolve().qualifiedName == SUBSCRIBE } == true
        } ?: return false
        if (!hook.isPublic || hook.isStatic || !hook.type.isVoidType || hook.parameters.singleOrNull()?.type?.resolve()?.describe() != POST)
            return false
        val dispatch = invoke(hook.body.orElse(null)?.statements?.singleOrNull()) ?: return false
        if (dispatch.scope.isPresent || dispatch.arguments.size != 1) return false
        val id = dispatch.arguments.single().takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        if (!native(id,EVENT,"getModID",emptyList(),"java.lang.String") ||
            id.scope.orElse(null)?.toString() != hook.parameters.single().nameAsString) return false
        val saveAll = c.methods.singleOrNull { it.nameAsString == dispatch.nameAsString } ?: return false
        if (dispatch.resolve().declaringType().qualifiedName != type ||
            saveAll.parameters.singleOrNull()?.type?.resolve()?.describe() != "java.lang.String" ||
            !saveAll.type.isVoidType || saveAll.isStatic) return false
        val loop = saveAll.body.orElse(null)?.statements?.singleOrNull()?.takeIf { it.isForEachStmt }?.asForEachStmt() ?: return false
        val config = loop.variable.variables.singleOrNull() ?: return false
        val list = loop.iterable.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        if (config.type.resolve().describe() != CONFIG || !lookup(list,table,saveAll.parameters.single().nameAsString)) return false
        val body = unwrap(loop.body)?.takeIf { it.isIfStmt }?.asIfStmt() ?: return false
        if (body.elseStmt.isPresent) return false
        val changed = body.condition.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        val save = invoke(body.thenStmt) ?: return false
        if (changed.scope.orElse(null)?.toString() != config.nameAsString || save.scope.orElse(null)?.toString() != config.nameAsString ||
            !native(changed,CONFIG,"hasChanged",emptyList(),"boolean") ||
            !native(save,CONFIG,"save",emptyList(),"void")) return false

        // Remaining methods are only active native owner registration and a same-owner raw accessor.
        val others = c.methods.filter { it !== saveAll && it !== hook }
        val register = others.singleOrNull { it.parameters.singleOrNull()?.type?.resolve()?.describe() == CONFIG } ?: return false
        val accessor = others.single { it !== register }
        val code = register.body.orElse(null)?.statements ?: return false
        if (code.size != 4 || !register.isPublic || register.isStatic || !register.type.isVoidType) return false
        val container = variable(code[0]) ?: return false
        val active = container.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        val loader = active.scope.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        if (!native(active,LOADER,"activeModContainer",emptyList(),CONTAINER) ||
            !native(loader,LOADER,"instance",emptyList(),LOADER)) return false
        val require = invoke(code[1]) ?: return false
        if (require.nameAsString != "checkNotNull" || require.arguments.size != 2 ||
            require.arguments[0].toString() != container.nameAsString || !require.arguments[1].isStringLiteralExpr ||
            require.resolve().declaringType().qualifiedName != "com.google.common.base.Preconditions") return false
        val own = variable(code[2]) ?: return false
        val getId = own.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        if (getId.scope.orElse(null)?.toString() != container.nameAsString ||
            !native(getId,CONTAINER,"getModId",emptyList(),"java.lang.String")) return false
        val put = invoke(code[3]) ?: return false
        if (put.nameAsString != "put" || put.resolve().declaringType().qualifiedName != MULTIMAP ||
            put.scope.orElse(null)?.toString() != table ||
            put.arguments.map { it.toString() } != listOf(own.nameAsString,register.parameters.single().nameAsString)) return false
        val ret = accessor.body.orElse(null)?.statements?.singleOrNull()?.takeIf { it.isReturnStmt }?.asReturnStmt()
            ?.expression?.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr() ?: return false
        return accessor.parameters.singleOrNull()?.type?.resolve()?.describe() == "java.lang.String" &&
            lookup(ret,table,accessor.parameters.single().nameAsString)
    }

    private fun parse(type: String): Parsed? {
        if (!type.matches(Regex("[A-Za-z_$][A-Za-z_0-9$]*(\\.[A-Za-z_$][A-Za-z_0-9$]*)*"))) return null
        val file = root.resolve(type.replace('.','/') + ".java")
        if (!Files.isRegularFile(file,NOFOLLOW_LINKS) || file.toRealPath() != file) return null
        val bytes = Files.readAllBytes(file)
        val parsed = parser.parse(bytes.decodeToString(throwOnInvalidSequence=true))
        val cls = parsed.result.orElse(null)?.types?.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        return if (parsed.isSuccessful && cls.resolve().qualifiedName == type) Parsed(cls,file,bytes) else null
    }

    private fun unwrap(s: Statement): Statement? = if (s.isBlockStmt) s.asBlockStmt().statements.singleOrNull() else s
    private fun invoke(s: Statement?) = s?.let(::unwrap)?.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
        ?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr()
    private fun variable(s: Statement) = s.takeIf { it.isExpressionStmt }?.asExpressionStmt()?.expression
        ?.takeIf { it.isVariableDeclarationExpr }?.asVariableDeclarationExpr()?.variables?.singleOrNull()
    private fun lookup(c: MethodCallExpr, table: String, owner: String) =
        c.nameAsString == "get" && c.scope.orElse(null)?.toString() == table &&
            c.arguments.singleOrNull()?.toString() == owner && c.resolve().declaringType().qualifiedName == MULTIMAP
    private fun eventBus(e: Expression?) = e?.takeIf { it.isFieldAccessExpr }?.asFieldAccessExpr()?.resolve()?.let {
        it.isField && it.name == "EVENT_BUS" && it.asField().declaringType().qualifiedName == "net.minecraftforge.common.MinecraftForge"
    } == true
    private fun native(c: MethodCallExpr, type: String, name: String, args: List<String>, result: String, rawResult: Boolean=false): Boolean {
        if (c.nameAsString != name || c.arguments.size != args.size) return false
        val m = c.resolve()
        return m is JavassistMethodDeclaration && m.declaringType().qualifiedName == type &&
            (0 until m.numberOfParams).map { m.getParam(it).type.describe() } == args &&
            (if(rawResult) m.returnType.describe().substringBefore('<') else m.returnType.describe()) == result
    }
    private companion object {
        const val MOD = "net.minecraftforge.fml.common.Mod"
        const val PRE = "net.minecraftforge.fml.common.event.FMLPreInitializationEvent"
        const val BUS = "net.minecraftforge.fml.common.eventhandler.EventBus"
        const val SUBSCRIBE = "net.minecraftforge.fml.common.eventhandler.SubscribeEvent"
        const val EVENT = "net.minecraftforge.fml.client.event.ConfigChangedEvent"
        const val POST = "$EVENT.PostConfigChangedEvent"
        const val CONFIG = "net.minecraftforge.common.config.Configuration"
        const val LOADER = "net.minecraftforge.fml.common.Loader"
        const val CONTAINER = "net.minecraftforge.fml.common.ModContainer"
        const val MULTIMAP = "com.google.common.collect.Multimap"
        const val GUAVA_MAP = "com.google.common.collect.ArrayListMultimap"
    }
}
