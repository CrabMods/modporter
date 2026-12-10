package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Retains explicit sky darkening refreshes and reads through the native Level API. */
internal class Forge1165SkyDarkeningPass(private val inputs: Path?) : Pass {
    override val name = "Forge typed sky darkening"
    override val order = 20
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    private val oldEntity = "net.minecraft.entity.Entity"
    private val oldWorld = "net.minecraft.world.World"
    private val newEntity = "net.minecraft.world.entity.Entity"
    private val newLevel = "net.minecraft.world.level.Level"
    private val receivers = mapOf(oldEntity to newEntity,
        "net.minecraft.entity.LivingEntity" to "net.minecraft.world.entity.LivingEntity",
        "net.minecraft.entity.player.PlayerEntity" to "net.minecraft.world.entity.player.Player")
    private val methods = mapOf("getSkylightSubtracted" to ("getSkyDarken" to "()I"),
        "calculateInitialSkylight" to ("updateSkyBrightness" to "()V"))

    private fun read(directory: Path, role: String): JarTypeSolver {
        val classpath = directory.resolve(role + "-named.jar")
        val sidecar = directory.resolve(role + "-named.jar.sha256")
        require(Files.isRegularFile(classpath, NOFOLLOW_LINKS) && Files.isRegularFile(sidecar, NOFOLLOW_LINKS)) {
            "Missing named API or digest: " + role
        }
        val expected = Files.readString(sidecar).trim()
        val md = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(classpath).use { f ->
            val b = ByteArray(65536)
            while (true) {
                val n = f.read(b)
                if (n < 0) break
                md.update(b, 0, n)
            }
        }
        require(expected.matches(Regex("[a-f0-9]{64}")) && HexFormat.of().formatHex(md.digest()) == expected) {
            "Named API digest mismatch: " + role
        }
        return JarTypeSolver(classpath)
    }

    private fun field(d: ResolvedFieldDeclaration, owner: String, name: String, type: String) =
        d.declaringType().qualifiedName == owner && d.name == name && d.type.describe() == type &&
            !d.isStatic && d.accessSpecifier() == AccessSpecifier.PUBLIC

    private fun getter(d: ResolvedMethodDeclaration, owner: String, name: String, descriptor: String) =
        d.declaringType().qualifiedName == owner && d.name == name && d.toDescriptor() == descriptor &&
            !d.isStatic && !d.isAbstract && d.accessSpecifier() == AccessSpecifier.PUBLIC

    private fun nativeWorld(a: FieldAccessExpr): Boolean {
        if (a.nameAsString != "world" || a.scope.isSuperExpr || a.name.comment.isPresent ||
            a.name.allContainedComments.isNotEmpty()) return false
        val f = a.resolve()
        return f.isField && field(f.asField(), oldEntity, "world", oldWorld)
    }

    private class UnitSource(val path: Path, val unit: CompilationUnit)
    private data class Plan(val file: UnitSource, val inner: FieldAccessExpr, val old: String, val line: Int,
                            val render: () -> String)

    private fun process(project: Path, write: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main")
        val java = main.resolve("java")
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val data = inputs?.resolve("forge1165to1182") ?: return PassResult(name, emptyList(), skipped =
            listOf("Sky darkening requires --named-api-inputs"))
        return try {
            require(listOf(src, main, java, data).none(Files::isSymbolicLink)) { "Ambiguous Java or API root" }
            val local = JavaParserTypeSolver(java)
            val ownerNames = setOf(oldEntity, oldWorld, newEntity, newLevel) + receivers.keys + receivers.values
            require(ownerNames.none { local.tryToSolveType(it).isSolved }) { "Project shadows a native entity or world owner" }
            val old = CombinedTypeSolver(local, read(data, "source"), ReflectionTypeSolver())
            val target = CombinedTypeSolver(read(data, "target"), ReflectionTypeSolver())
            require(target.solveType(newEntity).declaredFields.count { field(it, newEntity, "level", newLevel) } == 1) {
                "Missing authentic target level field shape"
            }
            val level = target.solveType(newLevel)
            require(methods.values.all { (member, desc) ->
                level.declaredMethods.count { getter(it, newLevel, member, desc) } == 1
            }) { "Missing exact target sky darkening members" }
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(old)))
            val units = Files.walk(java).use { f ->
                f.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted()
                    .map { path ->
                        val parsed = parser.parse(path)
                        require(parsed.isSuccessful) { "Unparseable Java: " + path }
                        UnitSource(path, LexicalPreservingPrinter.setup(parsed.result.orElseThrow()))
                    }.toList()
            }
            val plan = mutableListOf<Plan>()
            val skipped = mutableListOf<String>()
            for (u in units) for (a in u.unit.findAll(MethodCallExpr::class.java)) {
                val (newName, desc) = methods[a.nameAsString] ?: continue
                if (a.arguments.isNotEmpty() || a.typeArguments.isPresent ||
                    a.name.comment.isPresent || a.name.allContainedComments.isNotEmpty()) continue
                val w = a.scope.orElse(null) as? FieldAccessExpr ?: continue
                try {
                    if (!nativeWorld(w) || !getter(a.resolve(), oldWorld, a.nameAsString, desc)) continue
                    val carrier = w.scope.calculateResolvedType()
                    if (!carrier.isReferenceType) continue
                    val corresponding = receivers[carrier.asReferenceType().qualifiedName] ?: continue
                    val to = target.tryToSolveType(corresponding)
                    if (!to.isSolved || (corresponding != newEntity &&
                            to.correspondingDeclaration.allAncestors.none { it.qualifiedName == newEntity })) {
                        skipped += u.path.toString() + ": corresponding native entity hierarchy not found"
                        continue
                    }
                    plan += Plan(u, w, a.toString(), a.begin.map { it.line }.orElse(1)) {
                        a.setName(newName); a.toString()
                    }
                } catch (e: Exception) {
                    skipped += u.path.toString() + ": exact paired sky darkening selector unresolved"
                }
            }
            if (plan.isEmpty()) return PassResult(name, emptyList(), skipped=skipped)
            val extras = Files.list(src).use { folders ->
                folders.filter { it != main }.anyMatch { folder ->
                    val other = folder.resolve("java")
                    Files.isDirectory(other, NOFOLLOW_LINKS) && Files.walk(other).use { f ->
                        f.anyMatch { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                    }
                }
            }
            require(!extras) { "Additional Java source roots not proven free of sky darkening overrides" }
            val watchedFields = setOf("world", "level")
            val watchedMethods = methods.keys + methods.values.map { it.first }
            for (u in units) {
                for (owner in u.unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val fields = owner.fields.any { f -> f.variables.any { it.nameAsString in watchedFields } }
                    val methods = owner.methods.any { !it.isStatic && it.nameAsString in watchedMethods && it.parameters.isEmpty() }
                    if (!fields && !methods) continue
                    require(owner.annotations.none { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }) {
                        "Mixin sky darkening member requires separate dispatch evidence"
                    }
                    if (owner.extendedTypes.isEmpty()) continue
                    val ancestry = owner.resolve().allAncestors.map { it.qualifiedName }
                    require(ancestry.none { it in ownerNames }) { "Project locally hides or overrides native sky darkening state" }
                }
                for (a in u.unit.findAll(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }) {
                    val affects = a.anonymousClassBody.orElseThrow().any {
                        when (it) {
                            is FieldDeclaration -> it.variables.any { v -> v.nameAsString in watchedFields }
                            is MethodDeclaration -> it.nameAsString in watchedMethods && it.parameters.isEmpty() && !it.isStatic
                            else -> false
                        }
                    }
                    if (!affects) continue
                    val t = a.type.resolve().asReferenceType()
                    require((listOf(t.qualifiedName) + t.typeDeclaration.orElseThrow().allAncestors.map { it.qualifiedName })
                        .none { it in ownerNames }) { "Anonymous sky darkening shadow or override" }
                }
                for (r in u.unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in methods }) {
                    val desc = methods.getValue(r.identifier).second
                    require(!getter(r.resolve(), oldWorld, r.identifier, desc)) {
                        "Typed sky darkening reference requires separate capture proof"
                    }
                }
                val reflective = methods.flatMap { (member, spec) -> listOf(member, member + spec.second) }.toSet()
                for (s in u.unit.findAll(StringLiteralExpr::class.java))
                    require(s.asString() !in reflective) { "Reflective sky darkening selector not proven" }
            }

            val changes = plan.map { e ->
                e.inner.setName("level")
                Change(e.file.path, e.line, "Retain native sky darkening query or explicit recomputation in place",
                    e.old, e.render(), Confidence.HIGH, "forge1165-forge1182-sky-darkening")
            }
            val output = plan.map { it.file }.distinct().associate { it.path to LexicalPreservingPrinter.print(it.unit) }
            if (write) for ((path, text) in output) Files.writeString(path, text)
            PassResult(name, changes, skipped=skipped)
        } catch (e: Exception) {
            PassResult(name, emptyList(), skipped = listOf("Sky darkening not proven: " +
                (e.message ?: e.javaClass.simpleName)))
        }
    }
}
