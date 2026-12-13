package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Typed codec registration in a normal Forge mod constructor. The target
 * Registry.CHUNK_GENERATOR is a live registry, not the ResourceKey. Access
 * to Registry can initialize the game; never move it into a free utility
 * or accept an unowned bootstrap. Retain every codec supplier as written. */
internal object Forge1192DeferredGeneratorKey : Pass {
    override val name = "Forge 1.19.2 deferred chunk generator codec key"
    override val order = 30
    const val ID = "forge1192-deferred-generator-key"
    override val registeredRuleIds = setOf(ID)
    private const val modern = "net.minecraft.core.registries.Registries"
    private const val target = "net.minecraft.core.Registry"
    private val role = setOf(modern, "net.minecraftforge.registries.DeferredRegister",
        "net.minecraftforge.registries.RegistryObject", "com.mojang.serialization.Codec",
        "net.minecraft.world.level.chunk.ChunkGenerator")
    private val loader = setOf("net.minecraftforge.fml.common.Mod", "net.minecraftforge.eventbus.api.IEventBus",
        "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
    private val owners = role + loader + setOf(target, "java.lang.String")
    private val core = owners.map { it.substringAfterLast('.') }.toSet() + setOf("net", "com")

    private fun CompilationUnit.top(required: Set<String>): ClassOrInterfaceDeclaration {
        require(imports.none { it.isAsterisk || it.isStatic } && imports.map { it.name.identifier }.distinct().size == imports.size)
        require(required.all { n -> imports.any { it.nameAsString == n } })
        require(imports.none { it.name.identifier in core && it.nameAsString !in required })
        val type = types.singleOrNull() as? ClassOrInterfaceDeclaration ?: error("top level")
        require(type.isPublic && !type.isInterface && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty())
        require(findAll(TypeDeclaration::class.java).size == 1 && findAll(TypeParameter::class.java).isEmpty())
        require(findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(findAll(SimpleName::class.java).none { it.identifier == "Registry" })
        require(findAll(AnnotationExpr::class.java).none { it.name.identifier == "Mixin" })
        return type
    }

    private fun CompilationUnit.qualified() = packageDeclaration.orElseThrow().nameAsString + "." + types.single().nameAsString

    private fun CompilationUnit.unshadowed(names: Set<String>) {
        require(types.none { it.nameAsString in names })
        require(findAll(VariableDeclarator::class.java).none { it.nameAsString in names })
        require(findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString in names })
        require(findAll(TypePatternExpr::class.java).none { it.nameAsString in names })
    }

    private fun prove(all: Map<Path, CompilationUnit>, file: Path, unit: CompilationUnit): FieldAccessExpr {
        val host = unit.top(role)
        val short = host.nameAsString
        require(host.annotations.isEmpty() && host.members.size == host.fields.size && host.fields.size > 1)
        val fields = host.fields.map { f ->
            require(f.isPublic && f.isStatic && f.isFinal && f.annotations.isEmpty())
            f.variables.single()
        }
        val deferred = fields.first()
        val binding = deferred.nameAsString
        require(deferred.type.toString() == "DeferredRegister<Codec<? extends ChunkGenerator>>")
        val call = deferred.initializer.orElseThrow().asMethodCallExpr()
        require(call.scope.orElseThrow().asNameExpr().nameAsString == "DeferredRegister" &&
            call.nameAsString == "create" && call.typeArguments.isEmpty && call.arguments.size == 2)
        val key = call.arguments[0].asFieldAccessExpr()
        require(key.scope.asNameExpr().nameAsString == "Registries" && key.nameAsString == "CHUNK_GENERATOR")
        require(unit.findAll(SimpleName::class.java).count { it.identifier == "Registries" } == 1)
        val id = call.arguments[1].asFieldAccessExpr()
        val owner = id.scope.asNameExpr().nameAsString
        unit.unshadowed(core + owner)
        val fqn = unit.imports.single { it.name.identifier == owner }.nameAsString
        require(all.values.none { p -> p.findAll(AnnotationExpr::class.java).any { a ->
            a.name.identifier == "Mixin" && (a.toString().contains(short) || a.toString().contains(owner))
        } })
        val matches = all.values.filter { u -> u.types.any { it.nameAsString == owner } }
        val entry = matches.single()
        val mod = entry.top(loader)
        require(entry.qualified() == fqn && entry.imports.any { it.nameAsString == unit.qualified() })
        entry.unshadowed(core + short)
        require(mod.fields.none { f -> f.variables.any { it.nameAsString == owner } })
        val ann = mod.annotations.single { it.nameAsString == "Mod" }.asSingleMemberAnnotationExpr()
        require(ann.memberValue == id && all.values.none { p ->
            p.packageDeclaration.orElse(null)?.nameAsString == entry.packageDeclaration.orElseThrow().nameAsString && p.types.any { it.nameAsString == "String" }
        })
        val constant = mod.fields.single { it.variables.any { v -> v.nameAsString == id.nameAsString } }
        require(constant.isStatic && constant.isFinal && constant.isPublic && constant.variables.single().let {
            it.typeAsString == "String" && it.initializer.orElseThrow().asStringLiteralExpr().asString().matches(Regex("[a-z][a-z0-9_]{1,63}"))
        })
        val ctor = mod.constructors.single()
        require(ctor.isPublic && ctor.parameters.isEmpty())
        val statements = ctor.body.statements
        val bus = statements.mapIndexedNotNull { index, stmt ->
            val e = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return@mapIndexedNotNull null
            val v = e.variables.singleOrNull() ?: return@mapIndexedNotNull null
            if (v.typeAsString == "IEventBus" && v.initializer.orElse(null)?.toString() ==
                "FMLJavaModLoadingContext.get().getModEventBus()") index to v.nameAsString else null
        }.single()
        val registration = statements.indexOfFirst {
            val e = (it as? ExpressionStmt)?.expression as? MethodCallExpr
            e != null && e.toString() == "$short.$binding.register(" + bus.second + ")"
        }
        require(registration > bus.first && ctor.findAll(AssignExpr::class.java).none { a ->
            a.target.findAll(NameExpr::class.java).any { it.nameAsString == bus.second }
        })
        require(fields.map { it.nameAsString }.distinct().size == fields.size)
        require(fields.drop(1).all {
            val recipe = it.initializer.orElseThrow().asMethodCallExpr()
            val type = it.type.toString()
            val lambda = recipe.arguments[1].asLambdaExpr()
            val codec = lambda.expressionBody.orElseThrow().asFieldAccessExpr()
            val generator = codec.scope.asNameExpr().nameAsString
            fields.none { f -> f.nameAsString == generator } && recipe.nameAsString == "register" && recipe.scope.orElseThrow().asNameExpr().nameAsString == binding &&
                recipe.typeArguments.isEmpty && recipe.arguments.size == 2 && recipe.arguments[0].isStringLiteralExpr &&
                lambda.parameters.isEmpty() && type == "RegistryObject<Codec<$generator>>" &&
                unit.imports.any { imp -> imp.name.identifier == generator }
        })
        require(unit.findAll(SimpleName::class.java).count { it.identifier == short } == 1)
        for ((path, peer) in all) if (path != file) {
            require(peer.findAll(SimpleName::class.java).count { it.identifier == short } == if (peer === entry) 1 else 0)
            require(peer.imports.none { it.isStatic && it.nameAsString.startsWith(unit.qualified() + ".") })
        }
        return key
    }

    private fun parser() = JavaParser(ParserConfiguration()
        .setTabSize(1)
        .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        .setPreprocessUnicodeEscapes(true))

    // Text is a prefilter, not authority to refuse a file with comments, strings or longer keys.
    private fun candidate(source: String): Boolean {
        if ("Registries" !in source || "CHUNK_GENERATOR" !in source || "DeferredRegister" !in source) return false
        val scan = parser().parse(source)
        if (!scan.isSuccessful || scan.result.isEmpty) return true
        val u = scan.result.get()
        return u.imports.any { it.nameAsString == modern } &&
            u.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "CHUNK_GENERATOR" } &&
            u.findAll(SimpleName::class.java).any { it.identifier == "DeferredRegister" }
    }

    /** The identical proven text for downstream dry runs, never a publication. */
    internal fun preview(root: Path): Pair<PassResult, Map<Path, String>> {
        val staged = mutableMapOf<Path, String>()
        return run(root, false, staged) to staged.toMap()
    }

    private fun run(root: Path, write: Boolean, preview: MutableMap<Path, String>? = null): PassResult {
        require(!write || preview == null)
        val candidates = Forge1192JavaSources.readSources(root).filterValues(::candidate)
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        val first = candidates.keys.first()
        fun hold(reason: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, first, 1, reason)))
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return hold("Need a closed Java registry owner graph")
        if (candidates.size != 1 || graph[first] != candidates[first] ||
            Forge1192NativeOwnerCensus.conflict(root, owners) != null)
            return hold("Overlapping or replaced native codec registration owner")
        val result = runCatching {
            val parser = parser()
            val units = graph.mapValues { (_, text) ->
                val parsed = parser.parse(text)
                require(parsed.isSuccessful && text.none { Character.isIdentifierIgnorable(it) })
                val u = parsed.result.orElseThrow()
                require(u.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
                u
            }
            val u = units.getValue(first)
            val key = prove(units, first, u)
            val src = u.imports.single { it.nameAsString == modern }
            require(listOf(first, units.keys.single { path ->
                units.getValue(path).imports.any { it.nameAsString == u.qualified() }
            }).none { "\\u" in graph.getValue(it) })
            val line = key.begin.orElseThrow().line
            val text = graph.getValue(first)
            // Splice only the three proved name ranges. In particular, do not
            // re-print a user's imports, lambda, comments, or line endings.
            val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            val edits = listOf(
                Triple(src.name, modern, target),
                Triple(key.scope.asNameExpr().name, "Registries", "Registry"),
                Triple(key.name, "CHUNK_GENERATOR", "CHUNK_GENERATOR_REGISTRY")
            ).map { (node, before, after) ->
                val begin = node.begin.orElseThrow()
                val end = node.end.orElseThrow()
                val from = starts[begin.line - 1] + begin.column - 1
                val until = starts[end.line - 1] + end.column
                require(text.substring(from, until) == before)
                Triple(from, until, after)
            }
            require(edits.zipWithNext().all { (a, b) -> a.second <= b.first })
            val output = edits.asReversed().fold(text) { current, (from, until, replacement) ->
                current.replaceRange(from, until, replacement)
            }
            val next = parser.parse(output)
            require(next.isSuccessful && next.result.isPresent)
            src.setName(target)
            key.scope.asNameExpr().name.setIdentifier("Registry")
            key.name.setIdentifier("CHUNK_GENERATOR_REGISTRY")
            require(next.result.get() == u)
            Change(first, line, "Preserve the exact deferred generator codec key and suppliers",
                "Registries.CHUNK_GENERATOR", "Registry.CHUNK_GENERATOR_REGISTRY", Confidence.HIGH, ID) to output
        }.getOrElse { return hold("Need an unshadowed deferred generator codec holder bound to a Forge mod bus") }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, mapOf(first to result.second)))
            return hold("Codec sources changed during staging")
        preview?.put(first, result.second)
        return PassResult(name, listOf(result.first))
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
}
