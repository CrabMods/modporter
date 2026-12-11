package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.core.pipeline.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.net.URLClassLoader
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import java.util.jar.Attributes
import java.lang.annotation.Retention
import java.lang.annotation.Target

/** Native EventBus annotation/priority ABI relocation, not event payload or registration migration. */
internal class Forge1122NativeEventAnnotationPass(
    private val source: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val eventbus: String? = System.getenv(EVENTBUS_ABI_ENV),
): ProjectScopedPass {
    override val name="Forge 1.12.2 typed EventBus subscription annotations"
    override val order=98
    override fun analyze(projectDir: Path)=rewrite(projectDir,false)
    override fun apply(projectDir: Path)=rewrite(projectDir,true)
    override fun finishProject(projectDir: Path)=Unit

    private fun rewrite(projectDir: Path, write: Boolean): PassResult {
        if (source==null || eventbus==null) return PassResult(name,emptyList())
        val changes=mutableListOf<Change>()
        val held=mutableListOf<String>()
        try {
            val old=Forge1122StatePropertiesPass.verifyAbi(source)
            val next=Path.of(eventbus)
            require(next.isAbsolute && next.toRealPath()==next && Files.isRegularFile(next,NOFOLLOW_LINKS))
            require(sha(next)==EVENT_BUS_SHA) { "Target EventBus ABI identity not published/proved" }
            prove(old,next)
            val root=projectDir.toRealPath().resolve("src/main/java")
            require(root.toRealPath()==root)
            fun config()=ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            val parser=JavaParser(config().setSymbolResolver(JavaSymbolSolver(CombinedTypeSolver(
                JarTypeSolver(old),JavaParserTypeSolver(root,config()),ReflectionTypeSolver()))))
            val syntax=JavaParser(config())
            val files=Files.walk(root).use { fs -> fs.filter {
                Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
            }.sorted().toList() }
            Forge1122NativeOwnerSourceGuard.check(root, mapOf(
                SOURCE to setOf("SubscribeEvent","EventPriority"),
                DESTINATION to setOf("SubscribeEvent","EventPriority"),
            ))
            files.forEach { file ->
                val bytes=Files.readAllBytes(file)
                val before=bytes.decodeToString(throwOnInvalidSequence=true)
                if (Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(before)) {
                    if (SOURCE in before || Forge1122NativeOwnerSourceGuard.referencesPackage(before,SOURCE))
                        held += "$file: native EventBus token ranges contain Java unicode escapes"
                    return@forEach
                }
                if (!before.contains(SOURCE) && !before.contains("SubscribeEvent") && !before.contains("EventPriority")) return@forEach
                val parsed=parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    held += "$file: subscription attribution source did not parse";return@forEach
                }
                val u=parsed.result.get()
                val imports=u.imports.filter { it.nameAsString in map.keys && !it.isStatic && !it.isAsterisk }
                if (SOURCE !in before && u.imports.any { it.nameAsString.startsWith("$SOURCE.") }) {
                    held += "$file: noncanonical source spelling needs exact native token ranges";return@forEach
                }
                val annotation=u.findAll(AnnotationExpr::class.java).filter {
                    it.nameAsString in setOf("SubscribeEvent","$SOURCE.SubscribeEvent")
                }
                if (u.findAll(FieldAccessExpr::class.java).any { it.toString()=="$SOURCE.EventPriority" } ||
                    u.findAll(ClassOrInterfaceType::class.java).any { it.toString()=="$SOURCE.EventPriority" }) {
                    held += "$file: fully qualified EventPriority requires whole-use attribution";return@forEach
                }
                if (imports.isEmpty() && annotation.none {it.nameAsString.startsWith(SOURCE)}) return@forEach
                if (u.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("SubscribeEvent","EventPriority") } ||
                    u.findAll(StringLiteralExpr::class.java).any { it.asString().startsWith("$SOURCE.") } ||
                    u.imports.any { it.isAsterisk && it.nameAsString==SOURCE ||
                        it.isStatic && it.nameAsString.startsWith("$SOURCE.EventPriority.") }) {
                    held += "$file: authored shadow, wildcard or reflective event annotation use";return@forEach
                }
                if (annotation.any { runCatching { it.resolve().qualifiedName }.getOrNull()!="$SOURCE.SubscribeEvent" }) {
                    held += "$file: actual native subscription annotation owner could not be proved";return@forEach
                }
                if (u.findAll(ClassOrInterfaceType::class.java).any {
                        it.nameAsString=="SubscribeEvent" &&
                            (it.scope.map { scope -> scope.toString()==SOURCE }.orElse(false) ||
                                imports.any { entry -> entry.nameAsString=="$SOURCE.SubscribeEvent" })
                    }) {
                    held += "$file: subscription annotation type is used outside a native annotation occurrence";return@forEach
                }
                if (imports.any { it.nameAsString=="$SOURCE.EventPriority" }) {
                    val priorityType = u.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "EventPriority" }
                    val nonAnnotationQualifier = u.findAll(NameExpr::class.java).filter { it.nameAsString == "EventPriority" }.any { q ->
                        val field = q.parentNode.orElse(null) as? FieldAccessExpr
                        val pair = field?.parentNode?.orElse(null) as? MemberValuePair
                        val parent = pair?.parentNode?.orElse(null) as? AnnotationExpr
                        field == null || pair == null || field.scope !== q || field.nameAsString !in PRIORITY_CONSTANTS || pair.value !== field ||
                            pair.nameAsString != "priority" || parent == null ||
                            runCatching { q.resolve() }.isSuccess ||
                            runCatching { parent.resolve().qualifiedName }.getOrNull() != "$SOURCE.SubscribeEvent"
                    }
                    if (priorityType || nonAnnotationQualifier) {
                        held += "$file: EventPriority used outside a native subscription annotation priority constant";return@forEach
                    }
                }
                val tokens=imports.map {
                    Forge1122NativePlayerPositionAlias.Rename(it.name.range.orElseThrow(),it.nameAsString,map.getValue(it.nameAsString))
                }+annotation.filter {it.nameAsString.startsWith(SOURCE)}.map {
                    Forge1122NativePlayerPositionAlias.Rename(it.name.range.orElseThrow(),it.nameAsString,map.getValue(it.nameAsString))
                }
                if (tokens.isEmpty()) return@forEach
                val after=EntityPositionTokenEdits.apply(before,emptyList(),tokens)
                require(syntax.parse(after).isSuccessful)
                if (write) {
                    Forge1122StatePropertiesPass.verifyAbi(source)
                    require(file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes))
                    val t=Files.createTempFile(file.parent,".modporter-eventbus-",".stage")
                    try {
                        Files.writeString(t,after)
                        Files.setPosixFilePermissions(t,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
                        require(sha(next)==EVENT_BUS_SHA && file.toRealPath()==file && Files.readAllBytes(file).contentEquals(bytes))
                        Files.move(t,file,java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    } finally { Files.deleteIfExists(t) }
                }
                tokens.forEach { changes += Change(file,it.span.begin.line,"Native subscription annotation and priority package",it.old,it.target,
                    Confidence.HIGH,"forge1122-1165.native-event-annotation") }
            }
            require(sha(next)==EVENT_BUS_SHA)
            return PassResult(name,changes,skipped=held)
        } catch(failure:Exception){
            return PassResult(name,changes,skipped=held,errors=listOf(failure.message ?: failure.javaClass.simpleName))
        }
    }

    private fun prove(old:Path,next:Path) {
        fun read(jar:Path,pkg:String): List<Any> {
            JarFile(jar.toFile()).use { archive ->
                require(archive.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null) {
                    "Native EventBus ABI cannot use an unpinned manifest classpath"
                }
                for (type in listOf("SubscribeEvent","EventPriority")) {
                    val resource=pkg.replace('.','/') + "/$type.class"
                    require(archive.stream().filter { it.name==resource }.count()==1L) {
                        "Expected exactly one native EventBus definition of $resource"
                    }
                }
            }
            return URLClassLoader(arrayOf(jar.toUri().toURL()),null).use { l ->
            val a=l.loadClass("$pkg.SubscribeEvent")
            check(a.isAnnotation && a.declaredMethods.map{it.name}.toSet()==setOf("priority","receiveCanceled"))
            val p=l.loadClass("$pkg.EventPriority")
            require(listOf(a,p).all { Path.of(it.protectionDomain.codeSource.location.toURI())==jar }) {
                "An EventBus descriptor resolved from an unexpected native ABI"
            }
            check(a.getMethod("priority").returnType==p && a.getMethod("receiveCanceled").returnType==Boolean::class.javaPrimitiveType)
            listOf(a.getAnnotation(Retention::class.java).value.name,
                a.getAnnotation(Target::class.java).value.map {it.name},p.enumConstants.map {(it as Enum<*>).name},
                (a.getMethod("priority").defaultValue as Enum<*>).name,a.getMethod("receiveCanceled").defaultValue)
            }
        }
        require(read(old,SOURCE)==read(next,DESTINATION)) { "Native subscription reachability, priority and cancellation defaults differ" }
    }

    private fun sha(p:Path)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
    companion object {
        const val EVENTBUS_ABI_ENV="MODPORTER_FORGE1165_EVENTBUS_ABI"
        private const val SOURCE="net.minecraftforge.fml.common.eventhandler"
        private const val DESTINATION="net.minecraftforge.eventbus.api"
        private const val EVENT_BUS_SHA="8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e"
        private val PRIORITY_CONSTANTS = setOf("HIGHEST","HIGH","NORMAL","LOW","LOWEST")
        private val map=listOf("SubscribeEvent","EventPriority").associate { "$SOURCE.$it" to "$DESTINATION.$it" }
    }
}
