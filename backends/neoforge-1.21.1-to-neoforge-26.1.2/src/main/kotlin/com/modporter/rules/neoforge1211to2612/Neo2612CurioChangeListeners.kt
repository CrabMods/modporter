// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.zip.ZipFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class CurioChangeEventEvidence(
    val sourceCommit: String,
    val sourceMainJarSha256: String,
    val sourceApiJarSha256: String,
    val sourceApiEntry: String,
    val sourceApiEntrySha256: String,
    val sourceEventClassEntry: String,
    val sourceEventClassSha256: String,
    val sourceHandlerClassEntry: String,
    val sourceHandlerClassSha256: String,
    val targetCommit: String,
    val targetMainJarSha256: String,
    val targetApiJarSha256: String,
    val targetApiEntry: String,
    val targetApiEntrySha256: String,
    val targetEventClassEntry: String,
    val targetEventClassSha256: String,
    val targetItemClassEntry: String,
    val targetItemClassSha256: String,
    val targetStateClassEntry: String,
    val targetStateClassSha256: String,
    val targetCommonEventsClassEntry: String,
    val targetCommonEventsClassSha256: String,
    val targetStacksHandlerClassEntry: String,
    val targetStacksHandlerClassSha256: String,
    val sources: List<String>
)

/** `curio-change-events.json`: the closed old-base to new-concrete Curios event fan-out. */
@Serializable
internal data class CurioChangeEventContract(
    val schemaVersion: Int,
    val module: String,
    val sourceVersions: List<String>,
    val targetCoordinate: String,
    val baseEvent: String,
    val concreteEvents: List<String>,
    val evidence: CurioChangeEventEvidence
)

/**
 * A 1.21.1 Curios `CurioChangeEvent` subscriber on Curios 15 receives both concrete replacement events.
 *
 * Curios 9.2.3 posts one concrete base event. Curios 15 makes that base abstract and posts `Item` for active-stack
 * transitions and `State` for same-item count/component changes. The original source method remains the public static
 * helper with its exact parameter, body, synchronization and direct-call ABI. Its event annotation moves onto two late
 * wrappers, each of which casts its concrete event to the base before calling the helper so overload selection cannot
 * change. No event is reconstructed or filtered.
 */
class Neo2612CurioChangeListeners(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val modules: List<ResolvedSourceModule>
) {
    private data class Listener(
        val unit: CompilationUnit,
        val owner: ClassOrInterfaceDeclaration?,
        val anonymousOwner: ObjectCreationExpr?,
        val method: MethodDeclaration,
        val subscribe: AnnotationExpr,
        val wrappers: List<Pair<String, String>>
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var listenerCount = 0

    init {
        val listeners = units.flatMap(::listeners)
        if (listeners.isNotEmpty()) {
            requireContract()
            rejectUnsupportedProjectUses()
            rejectLinkedSubclasses()
            listeners.forEach(::prepare)
        }
    }

    private fun listeners(unit: CompilationUnit): List<Listener> {
        val found = mutableListOf<Listener>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val named = method.annotations.filter { simpleName(it) == "SubscribeEvent" }
            if (named.isEmpty()) continue
            val referencesBase = method.parameters.any { parameter -> referencesBase(parameter.type, unit) }
            if (!referencesBase) continue
            require(named.size == 1 && annotationType(named.single()) == SUBSCRIBE_EVENT) {
                "Curio change listener needs one qualified NeoForge @SubscribeEvent: $method"
            }
            val subscribe = named.single()
            validateSubscribe(subscribe, method)
            val anonOwner = anonymousEventBusOwner(method)
            val isAnonInstance = anonOwner != null && !method.isStatic
            require(method.isPublic && (method.isStatic || isAnonInstance) && !method.isAbstract && !method.isNative && method.type.isVoidType &&
                method.body.isPresent && method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty()) {
                "Curio change listener needs one public static non-generic void body without checked throws: $method"
            }
            require(method.parameters.size == 1 && !method.getParameter(0).isVarArgs && method.getParameter(0).annotations.isEmpty() &&
                resolved(method.getParameter(0).type) == contract.baseEvent) {
                "Curio change listener needs one unannotated exact ${contract.baseEvent} parameter: $method"
            }
            val behavioral = method.annotations.filter { it !== subscribe }.filterNot { annotationType(it) in HARMLESS_METHOD_ANNOTATIONS }
            require(behavioral.isEmpty()) {
                "Curio change listener has another behavioral annotation that cannot be copied: ${behavioral.first()} on $method"
            }
            val reserved = if (isAnonInstance) {
                anonOwner!!.anonymousClassBody.orElseThrow().filterIsInstance<MethodDeclaration>().mapTo(linkedSetOf()) { it.nameAsString }
            } else {
                owner(method).methods.mapTo(linkedSetOf()) { it.nameAsString }
            }
            val wrappers = contract.concreteEvents.map { concrete ->
                val suffix = concrete.substringAfterLast('.').replaceFirstChar(Char::lowercaseChar)
                val name = free(reserved, "${method.nameAsString}\$modporter\$curio${suffix.replaceFirstChar(Char::uppercaseChar)}")
                reserved += name
                name to concrete
            }
            found += Listener(unit, if (isAnonInstance) null else owner(method), if (isAnonInstance) anonOwner else null, method, subscribe, wrappers)
        }
        return found
    }

    private fun prepare(listener: Listener) {
        listenerCount++
        actions.getOrPut(listener.unit) { mutableListOf() } += {
            listener.method.annotations.remove(listener.subscribe)
        }
        late.getOrPut(listener.unit) { mutableListOf() } += {
            for ((name, concrete) in listener.wrappers) {
                val wrapper = MethodDeclaration()
                    .setPublic(true)
                    .setStatic(listener.anonymousOwner == null)
                    .setType("void")
                    .setName(name)
                wrapper.addAnnotation(listener.subscribe.clone())
                wrapper.addParameter(StaticJavaParser.parseType(concrete), "event")
                val call = if (listener.anonymousOwner != null) {
                    MethodCallExpr(com.github.javaparser.ast.expr.ThisExpr(), listener.method.nameAsString)
                        .addArgument(StaticJavaParser.parseExpression("(${contract.baseEvent}) event"))
                } else {
                    MethodCallExpr(listener.method.nameAsString)
                        .addArgument(StaticJavaParser.parseExpression("(${contract.baseEvent}) event"))
                }
                wrapper.setBody(BlockStmt().addStatement(ExpressionStmt(call)))
                if (listener.anonymousOwner != null) {
                    listener.anonymousOwner.anonymousClassBody.orElseThrow().add(wrapper)
                } else {
                    listener.owner!!.addMember(wrapper)
                }
            }
        }
    }

    private fun validateSubscribe(annotation: AnnotationExpr, method: MethodDeclaration) {
        require(annotation !is com.github.javaparser.ast.expr.SingleMemberAnnotationExpr) {
            "Curio change listener @SubscribeEvent has unsupported attributes: $method"
        }
        if (annotation is NormalAnnotationExpr) {
            val names = annotation.pairs.map { it.nameAsString }
            require(names.size == names.toSet().size && names.all { it in SUBSCRIBE_ATTRIBUTES }) {
                "Curio change listener @SubscribeEvent has unsupported attributes: $method"
            }
        }
    }

    private fun isVerifiedCuriosModule(module: ResolvedSourceModule): Boolean {
        if (module.key == contract.module && module.version in contract.sourceVersions) return true
        if (module.key == CURIOS_CURSEMAVEN_MODULE && pinnedCurseMaven == CURIOS_CURSEMAVEN_TARGET && Files.isRegularFile(module.file)) {
            val sha = runCatching {
                ZipFile(module.file.toFile()).use { zip ->
                    val entry = zip.getEntry(contract.evidence.sourceEventClassEntry) ?: return@use null
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                }
            }.getOrNull()
            return sha == contract.evidence.sourceEventClassSha256
        }
        return false
    }

    private fun anonymousEventBusOwner(method: MethodDeclaration): ObjectCreationExpr? {
        val creation = method.parentNode.orElse(null) as? ObjectCreationExpr ?: return null
        if (creation.anonymousClassBody.isEmpty || creation.arguments.isNotEmpty()) return null
        val createdType = resolved(creation.type)
        if (createdType != "java.lang.Object" && creation.type.nameAsString != "Object") return null
        val registerCall = creation.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (registerCall.nameAsString != "register" || registerCall.arguments.size != 1 || registerCall.getArgument(0) !== creation) return null
        val owner = runCatching { registerCall.resolve().declaringType() }.getOrNull()
        val isBus = owner != null && (owner.qualifiedName == EVENT_BUS ||
            runCatching { owner.asReferenceType().allAncestors.any { it.qualifiedName == EVENT_BUS } }.getOrDefault(false))
        if (isBus) return creation
        val receiverType = registerCall.scope.orElse(null)?.let { runCatching { it.calculateResolvedType().asReferenceType() }.getOrNull() }
        return if (receiverType != null && (receiverType.qualifiedName == EVENT_BUS ||
                runCatching { receiverType.allAncestors.any { it.qualifiedName == EVENT_BUS } }.getOrDefault(false))) creation else null
    }

    private fun requireContract() {
        val resolved = modules.filter { it.key == contract.module }.map { it.version }.distinct()
        val curseCurios = modules.filter { it.key == CURIOS_CURSEMAVEN_MODULE }
        val verifiedCurseCurios = curseCurios.isNotEmpty() && curseCurios.all(::isVerifiedCuriosModule)
        val reason = when {
            contract.schemaVersion != 1 -> "the Curio change contract schema is ${contract.schemaVersion}, not 1"
            resolved.isEmpty() && !verifiedCurseCurios -> "the project's resolved 1.21.1 classpath has no ${contract.module}"
            resolved.isNotEmpty() && resolved.any { it !in contract.sourceVersions } ->
                "the Curio change contract was derived from ${contract.module} ${contract.sourceVersions.joinToString()}, and the project resolves ${resolved.joinToString()}"
            pinned != contract.targetCoordinate ->
                "the 26.1.2 pin of ${contract.module} is $pinned, not the contract's ${contract.targetCoordinate}"
            contract.concreteEvents != listOf("${contract.baseEvent}.Item", "${contract.baseEvent}.State") ->
                "the Curio change contract does not name exactly Item and State target events"
            else -> null
        }
        require(reason == null) { "Curio change listener without a closed contract: $reason" }
    }

    private fun rejectUnsupportedProjectUses() {
        val subclasses = sourceSubclasses()
        require(subclasses.isEmpty()) {
            "Project CurioChangeEvent subclass needs its own 26.1.2 fan-out contract: ${subclasses.first()}"
        }
        for (unit in units) {
            val construction = unit.findAll(ObjectCreationExpr::class.java).firstOrNull { resolved(it.type) == contract.baseEvent }
            require(construction == null) { "Project construction of CurioChangeEvent cannot target the abstract 26.1.2 base: $construction" }
            val constructor = unit.findAll(MethodReferenceExpr::class.java).firstOrNull { reference ->
                reference.identifier == "new" && when (val scope = reference.scope) {
                    is TypeExpr -> resolved(scope.type) == contract.baseEvent
                    else -> resolvedExpression(scope) == contract.baseEvent
                }
            }
            require(constructor == null) { "Project CurioChangeEvent constructor reference cannot target the abstract 26.1.2 base: $constructor" }
            val post = unit.findAll(MethodCallExpr::class.java).firstOrNull { call ->
                call.nameAsString == "post" && call.arguments.any { argument ->
                    resolvedExpression(argument)?.let { it == contract.baseEvent || it in subclasses } == true
                }
            }
            require(post == null) { "Manual CurioChangeEvent post needs an explicit 26.1.2 concrete event: $post" }
            val registration = unit.findAll(MethodCallExpr::class.java).firstOrNull { call ->
                eventBusListenerCall(call) && call.arguments.any(::registersAbstractBase)
            }
            require(registration == null) { "Explicit registration of abstract CurioChangeEvent needs concrete Item and State listeners: $registration" }
        }
    }

    /** Finds source subclasses from direct declared parents without resolving Minecraft-wide ancestor graphs. */
    private fun sourceSubclasses(): Set<String> {
        data class SourceType(val name: String, val unit: CompilationUnit, val declaration: ClassOrInterfaceDeclaration)
        val sourceTypes = units.flatMap { unit ->
            unit.findAll(ClassOrInterfaceDeclaration::class.java).map { declaration ->
                val name = declaration.fullyQualifiedName.orElseGet {
                    "<local ${declaration.nameAsString} at ${declaration.range.orElse(null)}>"
                }
                SourceType(name, unit, declaration)
            }
        }
        val parents = sourceTypes.associate { source ->
            source.name to source.declaration.extendedTypes.mapNotNull { directType(it, source.unit) }
        }
        val subclasses = linkedSetOf<String>()
        var changed: Boolean
        do {
            changed = false
            for ((name, directParents) in parents) {
                if (name !in subclasses && directParents.any { it == contract.baseEvent || it in subclasses }) {
                    subclasses += name
                    changed = true
                }
            }
        } while (changed)
        return subclasses
    }

    /** Refuses only real linked direct subclasses; no Minecraft-wide type solving or speculative name scan. */
    private fun rejectLinkedSubclasses() {
        val needle = contract.baseEvent.replace('.', '/').toByteArray(Charsets.UTF_8)
        for (module in modules.distinctBy { it.file.toAbsolutePath().normalize() }) {
            if (module.key == contract.module || module.key == CURIOS_CURSEMAVEN_MODULE || platformModule(module) || !Files.isRegularFile(module.file) ||
                module.file.fileName.toString().substringAfterLast('.', "") != "jar") continue
            ZipFile(module.file.toFile()).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".class") || entry.name == "module-info.class") continue
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    if (!contains(bytes, needle)) continue
                    val file = runCatching { javassist.bytecode.ClassFile(DataInputStream(bytes.inputStream())) }
                        .getOrElse { throw IllegalArgumentException("Cannot inspect linked CurioChangeEvent reference ${module.key}:${entry.name}: ${it.message}") }
                    require(file.superclass != contract.baseEvent) {
                        "Linked module ${module.key}:${module.version} declares unsupported CurioChangeEvent subclass ${file.name}"
                    }
                }
            }
        }
    }

    /** Accepts only calls whose declaration or receiver is resolved to IEventBus. */
    private fun eventBusListenerCall(call: MethodCallExpr): Boolean {
        if (call.nameAsString !in LISTENER_REGISTRATIONS) return false
        val owner = runCatching { call.resolve().declaringType() }.getOrNull()
        if (owner != null && (owner.qualifiedName == EVENT_BUS ||
                runCatching { owner.asReferenceType().allAncestors.any { it.qualifiedName == EVENT_BUS } }.getOrDefault(false))) return true
        val receiver = call.scope.orElse(null) ?: return false
        val type = runCatching { receiver.calculateResolvedType().asReferenceType() }.getOrNull() ?: return false
        return type.qualifiedName == EVENT_BUS ||
            runCatching { type.allAncestors.any { it.qualifiedName == EVENT_BUS } }.getOrDefault(false)
    }

    private fun registersAbstractBase(argument: com.github.javaparser.ast.expr.Expression): Boolean = when (argument) {
        is ClassExpr -> resolvedClass(argument) == contract.baseEvent
        is LambdaExpr -> argument.parameters.singleOrNull()?.type?.takeUnless { it.isUnknownType }?.let { type ->
            argument.findCompilationUnit().map { referencesBase(type, it) }.orElse(false)
        } == true
        is MethodReferenceExpr -> methodReferenceBase(argument)
        else -> runCatching { argument.calculateResolvedType().describe() }.getOrNull() ==
            "java.util.function.Consumer<${contract.baseEvent}>"
    }

    private fun methodReferenceBase(reference: MethodReferenceExpr): Boolean {
        val resolved = runCatching { reference.resolve() }.getOrNull()
        if (resolved != null) {
            return resolved.numberOfParams == 1 &&
                runCatching { resolved.getParam(0).type.describe() }.getOrNull() == contract.baseEvent
        }
        val scope = (reference.scope as? TypeExpr)?.type?.let(::resolved) ?: return false
        return units.asSequence().flatMap { it.findAll(MethodDeclaration::class.java).asSequence() }.any { method ->
            method.nameAsString == reference.identifier && method.parameters.size == 1 &&
                method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null) == scope &&
                resolved(method.getParameter(0).type) == contract.baseEvent
        }
    }

    private fun referencesBase(type: Type, unit: CompilationUnit): Boolean {
        val exact = resolved(type)
        if (exact != null) return exact == contract.baseEvent
        val candidate = type as? ClassOrInterfaceType ?: return false
        return directType(candidate, unit) == contract.baseEvent
    }

    private fun directType(type: ClassOrInterfaceType, unit: CompilationUnit): String? {
        resolved(type)?.let { return it }
        val lexical = type.nameWithScope
        if (lexical == contract.baseEvent) return lexical
        unit.imports.firstOrNull {
            !it.isStatic && !it.isAsterisk && it.name.identifier == type.nameAsString
        }?.let { return it.nameAsString }
        return unit.packageDeclaration.map { "${it.nameAsString}.$lexical" }.orElse(lexical)
    }

    private fun resolved(type: Type): String? = runCatching {
        type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else it.describe() }
    }.getOrNull()

    private fun resolvedExpression(expression: com.github.javaparser.ast.expr.Expression): String? = runCatching {
        expression.calculateResolvedType().asReferenceType().qualifiedName
    }.getOrNull()

    private fun resolvedClass(expression: ClassExpr): String? = runCatching {
        expression.type.resolve().asReferenceType().qualifiedName
    }.getOrNull()

    private fun annotationType(annotation: AnnotationExpr): String? = runCatching { annotation.resolve().qualifiedName }.getOrNull()
    private fun simpleName(annotation: AnnotationExpr) = annotation.nameAsString.substringAfterLast('.')
    private fun owner(method: MethodDeclaration) = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()

    private fun free(used: Set<String>, base: String): String {
        if (base !in used) return base
        var suffix = 1
        while ("$base$suffix" in used) suffix++
        return "$base$suffix"
    }

    private fun contains(bytes: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > bytes.size) return false
        outer@ for (start in 0..bytes.size - needle.size) {
            for (offset in needle.indices) if (bytes[start + offset] != needle[offset]) continue@outer
            return true
        }
        return false
    }

    private fun platformModule(module: ResolvedSourceModule): Boolean =
        module.group == "net.minecraft" || module.group.startsWith("net.minecraft.") ||
            module.group == "net.neoforged" || module.group.startsWith("net.neoforged.") ||
            module.group == "org.spongepowered" || module.group.startsWith("org.spongepowered.")

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()

    fun notes(): List<ReportNote> = if (listenerCount == 0) emptyList() else listOf(
        ReportNote("Curios events", "Fanned out $listenerCount legacy CurioChangeEvent subscriber(s) to Curios 15 Item and State without reconstructing or filtering events.")
    )

    companion object {
        internal val contract: CurioChangeEventContract by lazy {
            Json { ignoreUnknownKeys = false }.decodeFromString(
                CurioChangeEventContract.serializer(),
                requireNotNull(Neo2612CurioChangeListeners::class.java.getResourceAsStream("/rules/neoforge1211to2612/curio-change-events.json"))
                    .bufferedReader().use { it.readText() }
            )
        }
        private val pinned: String? by lazy {
            val text = requireNotNull(Neo2612CurioChangeListeners::class.java.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json"))
                .bufferedReader().use { it.readText() }
            kotlinx.serialization.json.Json.parseToJsonElement(text).let { root ->
                (root as kotlinx.serialization.json.JsonObject)["pins"].let { it as kotlinx.serialization.json.JsonArray }
                    .map { it as kotlinx.serialization.json.JsonObject }
                    .firstOrNull { (it["module"] as kotlinx.serialization.json.JsonPrimitive).content == contract.module }
                    ?.let { (it["coordinate"] as kotlinx.serialization.json.JsonPrimitive).content }
            }
        }
        private val pinnedCurseMaven: String? by lazy {
            val text = requireNotNull(Neo2612CurioChangeListeners::class.java.getResourceAsStream("/rules/neoforge1211to2612/dependencies.json"))
                .bufferedReader().use { it.readText() }
            kotlinx.serialization.json.Json.parseToJsonElement(text).let { root ->
                (root as kotlinx.serialization.json.JsonObject)["pins"].let { it as kotlinx.serialization.json.JsonArray }
                    .map { it as kotlinx.serialization.json.JsonObject }
                    .firstOrNull { (it["module"] as kotlinx.serialization.json.JsonPrimitive).content == CURIOS_CURSEMAVEN_MODULE }
                    ?.let { (it["coordinate"] as kotlinx.serialization.json.JsonPrimitive).content }
            }
        }
        private const val CURIOS_CURSEMAVEN_MODULE = "curse.maven:curios-309927"
        private const val CURIOS_CURSEMAVEN_TARGET = "curse.maven:curios-309927:8463519"
        private const val SUBSCRIBE_EVENT = "net.neoforged.bus.api.SubscribeEvent"
        private const val EVENT_BUS = "net.neoforged.bus.api.IEventBus"
        private val SUBSCRIBE_ATTRIBUTES = setOf("priority", "receiveCanceled")
        private val HARMLESS_METHOD_ANNOTATIONS = setOf("java.lang.SuppressWarnings", "java.lang.Deprecated")
        private val LISTENER_REGISTRATIONS = setOf("addListener", "addGenericListener")
    }
}
