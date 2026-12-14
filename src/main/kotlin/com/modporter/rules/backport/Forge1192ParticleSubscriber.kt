package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Forge's physical-client hook posts a freshly constructed, non-final
 * RegisterParticleProvidersEvent. Only accept the automatic MOD-bus entry
 * below, never a general parameter, an event alias or a manually posted event.
 * Both APIs pass the factory through to the same sprite-registration SAM.
 * Pin that SAM explicitly: 43 also overloads register for a direct provider.
 */
internal object Forge1192ParticleSubscriber {
    const val ID = "forge1192-simple-sprite-subscriber"
    private const val EVENT = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
    private const val SUBSCRIBER = "net.minecraftforge.fml.common.Mod.EventBusSubscriber"
    private const val SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val DIST = "net.minecraftforge.api.distmarker.Dist"
    private const val MOD = "net.minecraftforge.fml.common.Mod"
    private const val OBJECT = "net.minecraftforge.registries.RegistryObject"
    private const val SIMPLE = "net.minecraft.core.particles.SimpleParticleType"
    private const val FACTORY = "net.minecraft.client.particle.ParticleEngine.SpriteParticleRegistration"
    private const val MODERN = "registerSpriteSet"
    private const val CLIENT = "net.minecraft.client.Minecraft"
    private const val GLOBAL = "net.minecraftforge.common.MinecraftForge"
    private const val SETUP = "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent"
    private const val EVENT_NAME = "RegisterParticleProvidersEvent"
    private val annotations = setOf(SUBSCRIBER, SUBSCRIBE, DIST, EVENT)
    private val sdk = annotations + setOf(MOD, OBJECT, SIMPLE, FACTORY, CLIENT, SETUP,
        "net.minecraftforge.eventbus.api.Event", "net.minecraftforge.common.MinecraftForge",
        "net.minecraft.core.particles.ParticleType", "net.minecraft.core.particles.ParticleOptions",
        "net.minecraft.client.particle.SpriteSet", "net.minecraft.client.particle.ParticleProvider",
        "net.minecraftforge.client.ForgeHooksClient", "net.minecraftforge.fml.ModLoader", "java.lang.String")
    private val reserved = sdk.mapTo(mutableSetOf("net")) { it.substringAfterLast('.') }
    private data class Edit(val from: Int, val change: Change)
    private data class Entry(val path: Path, val unit: CompilationUnit, val type: ClassOrInterfaceDeclaration)

    private fun CompilationUnit.exact(simple: String): String {
        val entry = requireNotNull(imports.singleOrNull { it.name.identifier == simple })
        require(!entry.isStatic && !entry.isAsterisk)
        return entry.nameAsString
    }

    private fun CompilationUnit.bind(names: Set<String>) {
        require(imports.none { it.isStatic || it.isAsterisk })
        for (fqn in names) require(exact(fqn.substringAfterLast('.')) == fqn)
        require(findAll(TypeDeclaration::class.java).none { it.nameAsString in reserved })
        require(findAll(TypeParameter::class.java).none { it.nameAsString in reserved })
        require(findAll(VariableDeclarator::class.java).none { it.nameAsString in reserved })
        require(findAll(TypePatternExpr::class.java).none { it.nameAsString in reserved })
        require(findAll(Parameter::class.java).none { it.nameAsString in reserved })
        require(imports.none { it.name.identifier == "net" })
    }

    private fun Entry.field(name: String, expected: String): Expression {
        val f = requireNotNull(type.getFieldByName(name).orElse(null))
        require(f.isPublic && f.isStatic && f.isFinal)
        val v = requireNotNull(f.variables.singleOrNull())
        require(v.nameAsString == name && v.type.toString() == expected)
        return requireNotNull(v.initializer.orElse(null))
    }

    private data class Subscription(
        val automatic: MethodDeclaration,
        val manual: MethodDeclaration?,
        val wire: MethodReferenceExpr?,
    )

    /** A global-bus listener is not a second automatic MOD subscriber.
     * Establish that its reference is disjoint. Never retarget the listener,
     * replace its calls, or infer that it receives Forge's fresh instance. */
    private fun globalListener(
        site: Entry, host: Entry, id: FieldAccessExpr, other: MethodDeclaration,
    ): MethodReferenceExpr {
        host.unit.bind(setOf(MOD, GLOBAL, SETUP, DIST, SUBSCRIBE))
        val name = site.type.nameAsString
        val pkg = site.unit.packageDeclaration.get().nameAsString
        require(host.unit.exact(name) == "$pkg.$name")
        require(host.type.extendedTypes.isEmpty() && host.type.implementedTypes.isEmpty())
        require(host.unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == name })
        require(host.unit.findAll(TypePatternExpr::class.java).none { it.nameAsString == name })
        require(host.unit.findAll(Parameter::class.java).none { it.nameAsString == name })
        require(host.unit.findAll(TypeParameter::class.java).none { it.nameAsString == name })
        val ref = requireNotNull(host.unit.findAll(MethodReferenceExpr::class.java)
            .singleOrNull { it.identifier == other.nameAsString })
        require(ref.scope.toString() == name && ref.typeArguments.isEmpty)
        val listener = requireNotNull(ref.parentNode.orElse(null) as? MethodCallExpr)
        require(listener.scope.orElse(null)?.toString() == "MinecraftForge.EVENT_BUS")
        require(listener.nameAsString == "addListener" && listener.arguments.singleOrNull() === ref &&
            listener.typeArguments.isEmpty)
        val setup = requireNotNull(ref.findAncestor(MethodDeclaration::class.java).orElse(null))
        require(setup.isStatic && setup.isPublic && setup.type.isVoidType && setup.typeParameters.isEmpty())
        require(setup.annotations.singleOrNull()?.toString() == "@SubscribeEvent")
        require(setup.parameters.singleOrNull()?.type?.toString() == "FMLClientSetupEvent" &&
            !setup.getParameter(0).isVarArgs)
        val statement = requireNotNull(listener.parentNode.orElse(null) as? ExpressionStmt)
        require(statement.expression === listener && statement.parentNode.orElse(null) === setup.body.orElse(null))
        val container = requireNotNull(setup.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)
        require(container.parentNode.orElse(null) === host.type && container.isPublic && container.isStatic &&
            !container.isInterface && container.typeParameters.isEmpty() && container.extendedTypes.isEmpty() &&
            container.implementedTypes.isEmpty())
        val subscription = requireNotNull(container.annotations.singleOrNull() as? NormalAnnotationExpr)
        require(subscription.nameAsString == "Mod.EventBusSubscriber" && subscription.pairs.size == 3)
        val args = subscription.pairs.associate { it.nameAsString to it.value.toString() }
        require(args["value"] == "Dist.CLIENT" && args["bus"] == "Mod.EventBusSubscriber.Bus.MOD")
        require(args["modid"] == id.toString() || args["modid"] == id.nameAsString)
        return ref
    }

    /** Require an imported public constant on the matching @Mod class,
     * not just an annotation containing a familiar key or mod ID. */
    // AutomaticEventSubscriber registers the annotated class itself, not
    // the file's top-level class. For a member class, prove both the owner
    // and its enclosing scope before resolving any event or table names.
    private fun Entry.subscriberSite(): Entry {
        val declarations = unit.findAll(TypeDeclaration::class.java)
        if (declarations.size == 1) return this
        require(declarations.size == 2 && type.annotations.isEmpty())
        require(!type.isAbstract && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty())
        val member = requireNotNull(type.members.singleOrNull() as? ClassOrInterfaceDeclaration)
        require(member.isStatic && member.members.singleOrNull() is MethodDeclaration)
        require('$' !in type.nameAsString && '$' !in member.nameAsString && type.nameAsString != member.nameAsString)
        return copy(type = member)
    }

    private fun subscriber(site: Entry, support: (String) -> Entry): Subscription {
        val (file, unit, owner) = site
        val qualified = owner.annotations.singleOrNull()?.nameAsString == "Mod.EventBusSubscriber"
        val qualifier = if (qualified) "Mod.EventBusSubscriber" else "EventBusSubscriber"
        unit.bind(if (qualified) annotations - SUBSCRIBER + MOD else annotations)
        require(owner.isPublic && !owner.isInterface && !owner.isAbstract && owner.typeParameters.isEmpty())
        require(owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty())
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        val annotation = requireNotNull(owner.annotations.singleOrNull() as? NormalAnnotationExpr)
        require(annotation.nameAsString == qualifier && annotation.pairs.size == 3)
        val pairs = annotation.pairs.associate { it.nameAsString to it.value }
        require(pairs["bus"]?.toString() == "$qualifier.Bus.MOD" && pairs["value"]?.toString() == "Dist.CLIENT")
        val id = requireNotNull(pairs["modid"] as? FieldAccessExpr)
        val idOwner = requireNotNull(id.scope as? NameExpr).nameAsString
        val host = support(idOwner)
        require(host.path != file)
        host.unit.bind(setOf(MOD))
        val mod = requireNotNull(host.type.annotations.singleOrNull { it.nameAsString == "Mod" } as? SingleMemberAnnotationExpr)
        require(mod.memberValue.toString() == id.toString())
        val value = host.field(id.nameAsString, "String")
        require(value.isStringLiteralExpr && Regex("[a-z][a-z0-9_]{1,63}").matches(value.asStringLiteralExpr().value))
        val handlers = unit.findAll(Parameter::class.java).filter { it.type.toString() == EVENT_NAME }.map { param ->
            require(!param.isVarArgs && param.annotations.isEmpty())
            val method = requireNotNull(param.parentNode.orElse(null) as? MethodDeclaration)
            require(method.parentNode.orElse(null) === owner && method.parameters.size == 1)
            require(method.isPublic && method.isStatic && method.type.isVoidType && method.typeParameters.isEmpty())
            require(owner.getMethodsByName(method.nameAsString).size == 1)
            method
        }
        require(handlers.size in 1..2)
        val auto = requireNotNull(handlers.singleOrNull { it.annotations.singleOrNull()?.toString() == "@SubscribeEvent" })
        val other = handlers.singleOrNull { it !== auto }
        val reference = other?.let {
            require(it.annotations.isEmpty())
            globalListener(site, host, id, it)
        }
        return Subscription(auto, other, reference)
    }


    private fun simpleType(argument: Expression, support: (String) -> Entry) {
        val get = requireNotNull(argument as? MethodCallExpr)
        require(get.nameAsString == "get" && get.arguments.isEmpty() && get.typeArguments.isEmpty)
        val access = requireNotNull(get.scope.orElse(null) as? FieldAccessExpr)
        val table = support(requireNotNull(access.scope as? NameExpr).nameAsString)
        table.unit.bind(setOf(OBJECT, SIMPLE))
        require(table.type.extendedTypes.isEmpty() && table.type.implementedTypes.isEmpty())
        val init = table.field(access.nameAsString, "RegistryObject<SimpleParticleType>")
        require(init is MethodCallExpr && init.nameAsString == "register")
    }

    private fun spriteFactory(arg: Expression) {
        when (arg) {
            is MethodReferenceExpr -> require(arg.identifier == "new" && arg.typeArguments.isEmpty &&
                arg.scope.isTypeExpr && arg.scope.asTypeExpr().type.isClassOrInterfaceType)
            is LambdaExpr -> {
                val sprite = requireNotNull(arg.parameters.singleOrNull())
                require(sprite.type.isUnknownType && !sprite.isVarArgs)
                val ctor = requireNotNull(arg.expressionBody.orElse(null) as? ObjectCreationExpr)
                require(ctor.anonymousClassBody.isEmpty && ctor.scope.isEmpty && ctor.arguments.isNotEmpty())
                require((ctor.getArgument(0) as? NameExpr)?.nameAsString == sprite.nameAsString)
                require(ctor.findAll(NameExpr::class.java).count { it.nameAsString == sprite.nameAsString } == 1)
            }
            else -> throw IllegalArgumentException("open particle factory")
        }
    }

    /** Preserve an independent engine registration literally, including
     * evaluation order. This is not permission to modernize an engine call. */
    private fun enginePrefix(site: Entry, call: MethodCallExpr, receiver: String, support: (String) -> Entry) {
        site.unit.bind(setOf(CLIENT))
        require(call.nameAsString == "register" && call.typeArguments.isEmpty && call.arguments.size == 2)
        require(call.scope.orElse(null)?.toString() == "Minecraft.getInstance().particleEngine")
        require(call.findAll(SimpleName::class.java).none { it.identifier == receiver })
        simpleType(call.getArgument(0), support)
        require(call.getArgument(1) is MethodReferenceExpr)
        spriteFactory(call.getArgument(1))
    }

    private fun registrations(
        site: Entry, method: MethodDeclaration, automatic: Boolean, support: (String) -> Entry,
    ): List<MethodCallExpr> {
        val receiver = method.getParameter(0).nameAsString
        val body = requireNotNull(method.body.orElse(null))
        val calls = mutableListOf<MethodCallExpr>()
        for (statement in body.statements) {
            val call = requireNotNull((statement as? ExpressionStmt)?.expression as? MethodCallExpr)
            if (automatic && calls.isEmpty() && call.nameAsString == "register") {
                enginePrefix(site, call, receiver, support)
                continue
            }
            require(call.nameAsString == MODERN && call.arguments.size == 2 && call.typeArguments.isEmpty)
            require((call.scope.orElse(null) as? NameExpr)?.nameAsString == receiver)
            require(call.findAll(NameExpr::class.java).count { it.nameAsString == receiver } == 1)
            // JavaParser can represent event::method as a TypeExpr. A reference
            // rooted at the event may capture it in the deferred sprite factory.
            // A constructor's scope is necessarily a type, not that variable.
            for (ref in call.findAll(MethodReferenceExpr::class.java)) {
                if (ref.identifier == "new" || !ref.scope.isTypeExpr) continue
                val owner = ref.scope.asTypeExpr().type as? ClassOrInterfaceType ?: continue
                require(owner.nameWithScope.substringBefore('.') != receiver)
            }
            simpleType(call.getArgument(0), support)
            spriteFactory(call.getArgument(1))
            calls += call
        }
        require(calls.size in 1..256)
        return calls
    }

    private fun edits(site: Entry, text: String, calls: List<MethodCallExpr>): List<Edit> {
        require("\\u" !in text && '\u0000' !in text)
        val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        fun offset(pos: com.github.javaparser.Position) = requireNotNull(starts.getOrNull(pos.line - 1)) + pos.column - 1
        val cast = "($FACTORY<$SIMPLE>) "
        return calls.map { call ->
            val start = requireNotNull(call.name.begin.orElse(null))
            val from = offset(start)
            val to = offset(requireNotNull(call.getArgument(1).begin.orElse(null)))
            require(from in 0 until to && to < text.length && text.startsWith(MODERN, from))
            val before = text.substring(from, to)
            val after = "register" + before.removePrefix(MODERN) + cast
            Edit(from, Change(site.path, start.line, "Retain the automatic client sprite factory overload",
                before, after, Confidence.HIGH, ID))
        }
    }

    // Publishing an unrelated final event on the global Forge bus does not
    // supply the MOD-bus callback. Do not apply this exemption to an alias,
    // an unknown producer or any constructor with an unresolved superclass.
    private fun differentEvent(unit: CompilationUnit, call: MethodCallExpr, lookup: (String) -> Entry) {
        require(call.scope.orElse(null)?.toString() == "net.minecraftforge.common.MinecraftForge.EVENT_BUS")
        require(call.arguments.size == 1 && call.typeArguments.isEmpty)
        val value = requireNotNull(call.getArgument(0) as? ObjectCreationExpr)
        require(value.anonymousClassBody.isEmpty && value.scope.isEmpty && value.type.typeArguments.isEmpty)
        val name = value.type.nameWithScope
        require('.' in name && name != EVENT)
        val roots = setOf("net", name.substringBefore('.'))
        require(unit.imports.none { it.isAsterisk || it.isStatic || it.name.identifier in roots })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in roots })
        require(unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in roots })
        require(unit.findAll(Parameter::class.java).none { it.nameAsString in roots })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in roots })
        require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in roots })
        val other = lookup(name)
        other.unit.bind(setOf("net.minecraftforge.eventbus.api.Event"))
        require(other.type.isFinal && other.type.extendedTypes.singleOrNull()?.toString() == "Event")
        require(other.type.implementedTypes.isEmpty() && other.unit.findAll(TypeDeclaration::class.java).size == 1)
    }

    private fun closedDispatch(
        unit: CompilationUnit, binding: Subscription, local: Boolean, inertPeer: Boolean, lookup: (String) -> Entry,
    ) {
        val callback = binding.automatic.nameAsString
        val external = binding.manual?.nameAsString
        require(unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == external })
        val forbidden = setOf(callback, "postEvent", "post", "registerSpecial", "registerSprite", "onRegisterParticleProviders")
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "post" && callback != "post") differentEvent(unit, call, lookup)
            else require(call.nameAsString !in forbidden && (local || call.nameAsString != MODERN))
        }
        require(unit.findAll(MethodReferenceExpr::class.java).none {
            (it.identifier == external && it !== binding.wire) || it.identifier in forbidden || it.identifier == MODERN
        })
        require(unit.findAll(MethodDeclaration::class.java).none {
            it.nameAsString in setOf(MODERN, "registerSpecial", "registerSprite") ||
                !it.isStatic && it.nameAsString == "register" && it.parameters.size == 2
        })
        // A read-only peer may receive an event it does not reference.
        // A cast, construction, subclass, alias or a reference in its body
        // is not evidence of an inert parameter.
        val uses = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == EVENT_NAME }
        if (inertPeer && uses.isNotEmpty()) {
            require(unit.exact(EVENT_NAME) == EVENT)
            for (use in uses) {
                val param = requireNotNull(use.parentNode.orElse(null) as? Parameter)
                require(param.type === use && !param.isVarArgs && param.type.toString() == EVENT_NAME)
                val method = requireNotNull(param.parentNode.orElse(null) as? MethodDeclaration)
                require(method.isPublic && method.isStatic && method.type.isVoidType && method.parameters.size == 1)
                val body = requireNotNull(method.body.orElse(null))
                require(body.findAll(SimpleName::class.java).none { it.identifier == param.nameAsString })
            }
        } else require(uses.size == if (!local) 0 else if (binding.manual == null) 1 else 2)
        require(unit.findAll(ClassOrInterfaceDeclaration::class.java).none { declaration ->
            declaration.extendedTypes.any { it.nameAsString == "ParticleEngine" }
        })
        require(unit.findAll(ObjectCreationExpr::class.java).none {
            it.anonymousClassBody.isPresent && it.type.nameAsString == "ParticleEngine"
        })
    }

    /** A null plan leaves existing conservative diagnostics in charge. */
    fun plan(root: Path, pass: String, write: Boolean): PassResult? {
        val main = root.resolve("src/main/java")
        val conventional = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = conventional ?: nested?.java ?: return null
        val file = graph.keys.singleOrNull {
            it.startsWith(main) && EVENT in graph.getValue(it) && MODERN in graph.getValue(it) &&
                (SUBSCRIBER in graph.getValue(it) ||
                    MOD in graph.getValue(it) && "EventBusSubscriber" in graph.getValue(it))
        } ?: return null
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val parsed = mutableMapOf<Path, CompilationUnit>()
        fun parse(path: Path): CompilationUnit = parsed.getOrPut(path) {
            val outcome = parser.parse(graph.getValue(path))
            require(outcome.isSuccessful && outcome.result.isPresent)
            outcome.result.get()
        }
        fun entry(path: Path): Entry {
            val unit = parse(path)
            val type = requireNotNull(unit.types.singleOrNull() as? ClassOrInterfaceDeclaration)
            require(type.isPublic && !type.isInterface && type.typeParameters.isEmpty())
            val pkg = requireNotNull(unit.packageDeclaration.orElse(null)).nameAsString
            require(path == main.resolve(pkg.replace('.', '/')).resolve("${type.nameAsString}.java"))
            return Entry(path, unit, type)
        }

        val planned: List<Edit>
        val out: String
        val residual: List<String>
        try {
            val shell = entry(file)
            val site = shell.subscriberSite()
            val member = site !== shell
            val supports = mutableMapOf<String, Entry>()
            fun resolve(name: String, table: Boolean): Entry = supports.getOrPut(name) {
                // Only the registry table may be package-local. The mod id
                // owner still needs a single explicit non-static import.
                val fqn = if (member && table && site.unit.imports.none { it.name.identifier == name })
                    site.unit.packageDeclaration.get().nameAsString + "." + name
                else site.unit.exact(name)
                val path = main.resolve(fqn.replace('.', '/') + ".java")
                require(path in graph && path != file && name !in reserved)
                entry(path)
            }
            val binding = subscriber(site) { resolve(it, table = false) }
            fun registry(name: String): Entry = resolve(name, table = true)
            val source = graph.getValue(file)
            val calls = registrations(site, binding.automatic, true, ::registry)
            val held = binding.manual?.let { registrations(site, it, false, ::registry) }.orEmpty()
            require(site.unit.findAll(MethodCallExpr::class.java).count { it.nameAsString == MODERN } ==
                calls.size + held.size)
            planned = edits(site, source, calls)
            // A second declaration with the member's binary name is not
            // independently loadable, even when its simple name differs.
            val owners = if (member) setOf(shell.type.nameAsString,
                shell.type.nameAsString + '$' + site.type.nameAsString) else emptySet()
            if (member) require(site.type.nameAsString !in supports && owners.none { it in supports })
            val supportNames = supports.keys + site.type.nameAsString + owners
            val needles = supportNames + setOf(EVENT_NAME, MODERN, "register", "post", "ParticleEngine",
                "onRegisterParticleProviders", binding.automatic.nameAsString, "\\u") + listOfNotNull(binding.manual?.nameAsString)
            require(Forge1192NativeOwnerCensus.conflict(root, sdk) == null)
            for ((path, text) in graph) {
                require(text.none { Character.isIdentifierIgnorable(it) })
                if (needles.none { it in text }) continue
                val unit = parse(path)
                require(unit.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
                val peer = nested?.builds?.any { path.startsWith(it) } == true
                closedDispatch(unit, binding, path == file, peer) { fqn ->
                    val target = main.resolve(fqn.replace('.', '/') + ".java")
                    require(target in graph)
                    entry(target)
                }
                require(unit.findAll(TypeDeclaration::class.java).none { type ->
                    if (type.nameAsString !in supportNames || type === site.type || type === shell.type ||
                        supports.values.any { it.type === type })
                        false
                    else {
                        // An explicitly imported table can have a namesake
                        // in another package of a witnessed read-only build.
                        val bound = supports[type.nameAsString]
                        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
                        !peer || bound == null || type.parentNode.orElse(null) !== unit || pkg == null ||
                            pkg == bound.unit.packageDeclaration.get().nameAsString
                    }
                })
            }
            require(site.unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in supportNames })
            require(site.unit.findAll(TypePatternExpr::class.java).none { it.nameAsString in supportNames })
            require(site.unit.findAll(Parameter::class.java).none { it.nameAsString in supportNames })
            require(site.unit.findAll(TypeParameter::class.java).none { it.nameAsString in supportNames })
            val code = StringBuilder(source)
            for ((from, change) in planned.asReversed()) code.replace(from, from + change.before.length, change.after)
            out = code.toString()
            val result = parser.parse(out)
            require(result.isSuccessful && result.result.isPresent)
            // Inspect the same proposed bytes in Analyze and Apply. A
            // successful automatic edit must not swallow a global-bus error.
            residual = Forge1192ParticleSpriteProviders.remaining(root, file, out)
            require(residual.size == held.size)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val published = when {
            !write -> true
            nested != null -> Forge1192JavaSources.publishCoordinates(root, nested, mapOf(file to out))
            else -> Forge1192JavaSources.publishMainWithPeers(root, graph, mapOf(file to out))
        }
        if (!published)
            return PassResult(pass, emptyList(), errors = listOf("Particle subscriber graph changed before publication"))
        return PassResult(pass, planned.map { it.change }, errors = residual, notes = listOf(ReportNote("Native sprite subscriber",
            "Scoped to Forge's own client MOD-bus event and SimpleParticleType fields. " +
                "External synthetic dispatch, atlas reloads and rendered particles are not verified.")))
    }
}
