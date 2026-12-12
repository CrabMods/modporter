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
    private const val EVENT_NAME = "RegisterParticleProvidersEvent"
    private val annotations = setOf(SUBSCRIBER, SUBSCRIBE, DIST, EVENT)
    private val sdk = annotations + setOf(MOD, OBJECT, SIMPLE, FACTORY,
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

    /** Require an imported public constant on the matching @Mod class,
     * not just an annotation containing a familiar key or mod ID. */
    private fun subscriber(site: Entry, support: (String) -> Entry): MethodDeclaration {
        val (file, unit, owner) = site
        unit.bind(annotations)
        require(owner.isPublic && !owner.isInterface && !owner.isAbstract && owner.typeParameters.isEmpty())
        require(owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty())
        require(unit.findAll(TypeDeclaration::class.java).size == 1)
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        val annotation = requireNotNull(owner.annotations.singleOrNull() as? NormalAnnotationExpr)
        require(annotation.nameAsString == "EventBusSubscriber" && annotation.pairs.size == 3)
        val pairs = annotation.pairs.associate { it.nameAsString to it.value }
        require(pairs["bus"]?.toString() == "EventBusSubscriber.Bus.MOD" && pairs["value"]?.toString() == "Dist.CLIENT")
        val id = requireNotNull(pairs["modid"] as? FieldAccessExpr)
        val idOwner = requireNotNull(id.scope as? NameExpr).nameAsString
        val host = support(idOwner)
        require(host.path != file)
        host.unit.bind(setOf(MOD))
        val mod = requireNotNull(host.type.annotations.singleOrNull { it.nameAsString == "Mod" } as? SingleMemberAnnotationExpr)
        require(mod.memberValue.toString() == id.toString())
        val value = host.field(id.nameAsString, "String")
        require(value.isStringLiteralExpr && Regex("[a-z][a-z0-9_]{1,63}").matches(value.asStringLiteralExpr().value))
        val param = requireNotNull(unit.findAll(Parameter::class.java).singleOrNull { it.type.toString() == EVENT_NAME })
        require(!param.isVarArgs && param.annotations.isEmpty())
        val method = requireNotNull(param.parentNode.orElse(null) as? MethodDeclaration)
        require(method.parentNode.orElse(null) === owner && method.parameters.size == 1)
        require(method.isPublic && method.isStatic && method.type.isVoidType && method.typeParameters.isEmpty())
        require(method.annotations.singleOrNull()?.toString() == "@SubscribeEvent")
        require(owner.getMethodsByName(method.nameAsString).size == 1)
        return method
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

    private fun edits(site: Entry, text: String, method: MethodDeclaration, support: (String) -> Entry): List<Edit> {
        require("\\u" !in text && '\u0000' !in text)
        val receiver = method.getParameter(0).nameAsString
        val body = requireNotNull(method.body.orElse(null))
        val calls = body.statements.map { statement ->
            val call = requireNotNull((statement as? ExpressionStmt)?.expression as? MethodCallExpr)
            require(call.nameAsString == MODERN && call.arguments.size == 2 && call.typeArguments.isEmpty)
            require((call.scope.orElse(null) as? NameExpr)?.nameAsString == receiver)
            require(call.findAll(NameExpr::class.java).count { it.nameAsString == receiver } == 1)
            simpleType(call.getArgument(0), support)
            spriteFactory(call.getArgument(1))
            call
        }
        require(calls.isNotEmpty() && calls.size <= 256)
        require(site.unit.findAll(MethodCallExpr::class.java).count { it.nameAsString == MODERN } == calls.size)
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
        require(unit.findAll(Parameter::class.java).none { it.nameAsString in roots })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in roots })
        require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in roots })
        val other = lookup(name)
        other.unit.bind(setOf("net.minecraftforge.eventbus.api.Event"))
        require(other.type.isFinal && other.type.extendedTypes.singleOrNull()?.toString() == "Event")
        require(other.type.implementedTypes.isEmpty() && other.unit.findAll(TypeDeclaration::class.java).size == 1)
    }

    private fun closedDispatch(unit: CompilationUnit, callback: String, local: Boolean, lookup: (String) -> Entry) {
        val forbidden = setOf(callback, "postEvent", "post", "registerSpecial", "registerSprite", "onRegisterParticleProviders")
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "post" && callback != "post") differentEvent(unit, call, lookup)
            else require(call.nameAsString !in forbidden && (local || call.nameAsString != MODERN))
        }
        require(unit.findAll(MethodReferenceExpr::class.java).none {
            it.identifier in forbidden || it.identifier == MODERN
        })
        require(unit.findAll(MethodDeclaration::class.java).none {
            it.nameAsString in setOf(MODERN, "registerSpecial", "registerSprite") ||
                !it.isStatic && it.nameAsString == "register" && it.parameters.size == 2
        })
        // Reject alternative construction, stored values, subclasses and
        // casts. The only permitted event occurrence is the callback type.
        require(unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == EVENT_NAME } == if (local) 1 else 0)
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
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return null
        val file = graph.keys.singleOrNull {
            it.startsWith(main) && EVENT in graph.getValue(it) && MODERN in graph.getValue(it) &&
                SUBSCRIBER in graph.getValue(it)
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
        try {
            val site = entry(file)
            val supports = mutableMapOf<String, Entry>()
            fun resolve(name: String): Entry = supports.getOrPut(name) {
                val fqn = site.unit.exact(name)
                val path = main.resolve(fqn.replace('.', '/') + ".java")
                require(path in graph && path != file && name !in reserved)
                entry(path)
            }
            val method = subscriber(site, ::resolve)
            val source = graph.getValue(file)
            planned = edits(site, source, method, ::resolve)
            val supportNames = supports.keys + site.type.nameAsString
            val needles = supportNames + setOf(EVENT_NAME, MODERN, "register", "post", "ParticleEngine",
                "onRegisterParticleProviders", method.nameAsString, "\\u")
            require(Forge1192NativeOwnerCensus.conflict(root, sdk) == null)
            for ((path, text) in graph) {
                require(text.none { Character.isIdentifierIgnorable(it) })
                if (needles.none { it in text }) continue
                val unit = parse(path)
                require(unit.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
                closedDispatch(unit, method.nameAsString, path == file) { fqn ->
                    val target = main.resolve(fqn.replace('.', '/') + ".java")
                    require(target in graph)
                    entry(target)
                }
                require(unit.findAll(TypeDeclaration::class.java).none { type ->
                    type.nameAsString in supportNames && type !== site.type && supports.values.none { it.type === type }
                })
            }
            require(site.unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in supportNames })
            require(site.unit.findAll(Parameter::class.java).none { it.nameAsString in supportNames })
            require(site.unit.findAll(TypeParameter::class.java).none { it.nameAsString in supportNames })
            val code = StringBuilder(source)
            for ((from, change) in planned.asReversed()) code.replace(from, from + change.before.length, change.after)
            out = code.toString()
            val result = parser.parse(out)
            require(result.isSuccessful && result.result.isPresent)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, mapOf(file to out)))
            return PassResult(pass, emptyList(), errors = listOf("Particle subscriber graph changed before publication"))
        return PassResult(pass, planned.map { it.change }, notes = listOf(ReportNote("Native sprite subscriber",
            "Scoped to Forge's own client MOD-bus event and SimpleParticleType fields. " +
                "External synthetic dispatch, atlas reloads and rendered particles are not verified.")))
    }
}
