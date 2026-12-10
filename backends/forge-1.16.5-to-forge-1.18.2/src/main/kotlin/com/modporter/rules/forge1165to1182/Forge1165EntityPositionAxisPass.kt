package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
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
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

/** Native world-coordinate reads only; normalized dimensions, BlockPos and interpolating overloads are distinct. */
internal class Forge1165EntityPositionAxisPass(private val inputs: Path?) : Pass {
    override val name = "Forge typed absolute position axes"
    override val order = 16
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private val old = "net.minecraft.entity.Entity"
    private val next = "net.minecraft.world.entity.Entity"
    private val nativeReceivers = mapOf(
        old to next,
        "net.minecraft.entity.LivingEntity" to "net.minecraft.world.entity.LivingEntity",
        "net.minecraft.entity.player.PlayerEntity" to "net.minecraft.world.entity.player.Player"
    )
    private val moves = mapOf("getPosX" to "getX", "getPosY" to "getY", "getPosZ" to "getZ")

    private fun api(root: Path, role: String): JarTypeSolver {
        val jar = root.resolve(role + "-named.jar")
        val receipt = root.resolve(role + "-named.jar.sha256")
        require(Files.isRegularFile(jar, NOFOLLOW_LINKS) && Files.isRegularFile(receipt, NOFOLLOW_LINKS)) {
            "Missing named API or digest: " + role
        }
        val expected = Files.readString(receipt).trim()
        val hash = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(jar).use { f ->
            val buf = ByteArray(65536)
            while (true) {
                val n = f.read(buf)
                if (n < 0) break
                hash.update(buf, 0, n)
            }
        }
        require(expected.matches(Regex("[a-f0-9]{64}")) && HexFormat.of().formatHex(hash.digest()) == expected) {
            "Named API SHA-256 mismatch: " + role
        }
        return JarTypeSolver(jar)
    }


    private fun matches(d: ResolvedMethodDeclaration, owner: String, member: String) =
        d.declaringType().qualifiedName == owner && d.name == member && d.toDescriptor() == "()D" &&
            !d.isStatic && !d.isAbstract && d.accessSpecifier() == AccessSpecifier.PUBLIC

    // Exact native bytecode marks all three reads final. Don't infer that from the owner text.
    private fun flags(pins: Path, role: String, owner: String): Set<String> {
        val jar = pins.resolve(role + "-named.jar")
        val name = owner.replace('.', '/') + ".class"
        ZipFile(jar.toFile()).use { zip ->
            val entries = zip.entries().asSequence().filter { it.name == name }.toList()
            require(entries.size == 1) { "Expected one canonical native axis class in " + role }
            DataInputStream(zip.getInputStream(entries[0])).use { f ->
                val cls = ClassFile(f)
                require(cls.name == owner) { "Native position owner mismatch in " + role }
                return cls.methods.filter {
                    it.descriptor == "()D" && (it.accessFlags and (AccessFlag.FINAL or AccessFlag.PUBLIC)) ==
                        (AccessFlag.FINAL or AccessFlag.PUBLIC) &&
                        (it.accessFlags and (AccessFlag.STATIC or AccessFlag.ABSTRACT)) == 0
                }.map { it.name }.toSet()
            }
        }
    }

    private fun process(project: Path, write: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main")
        val root = main.resolve("java")
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val pins = inputs?.resolve("forge1165to1182") ?: return PassResult(name, emptyList(),
            skipped=listOf("Native absolute axes require explicitly paired named API inputs"))
        return try {
            require(listOf(src, main, root, pins).none(Files::isSymbolicLink)) { "Ambiguous source or named API roots" }
            val local = JavaParserTypeSolver(root)
            require((nativeReceivers.keys + nativeReceivers.values)
                .none { local.tryToSolveType(it).isSolved }) { "Project shadows a native position owner" }
            val a = CombinedTypeSolver(api(pins,"source"), ReflectionTypeSolver())
            val b = CombinedTypeSolver(api(pins,"target"), ReflectionTypeSolver())
            val beforeOwner = a.solveType(old)
            val afterOwner = b.solveType(next)
            val oldFinal = flags(pins,"source",old)
            val newFinal = flags(pins,"target",next)
            val axes = moves.filter { (srcMember, targetMember) ->
                srcMember in oldFinal && targetMember in newFinal &&
                    beforeOwner.declaredMethods.count { matches(it,old,srcMember) } == 1 &&
                    afterOwner.declaredMethods.count { matches(it,next,targetMember) } == 1
            }
            if (axes.isEmpty()) return PassResult(name, emptyList(), skipped=listOf("No exact native position axis ABI"))
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(CombinedTypeSolver(local,a))))
            val changes = mutableListOf<Change>()
            val skipped = mutableListOf<String>()
            val writes = linkedMapOf<Path,String>()
            Files.walk(root).use { files ->
                files.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted()
                    .forEach { f ->
                        val parsed = parser.parse(f)
                        require(parsed.isSuccessful) { "Unparseable source: " + f }
                        val unit = LexicalPreservingPrinter.setup(parsed.result.orElseThrow())
                        val changesHere = unit.findAll(MethodCallExpr::class.java).mapNotNull { invoke ->
                            if (invoke.nameAsString !in moves || invoke.arguments.isNotEmpty() ||
                                invoke.typeArguments.isPresent || invoke.name.comment.isPresent ||
                                invoke.name.allContainedComments.isNotEmpty()) return@mapNotNull null
                            val scope = invoke.scope.orElse(null) ?: return@mapNotNull null
                            if (scope.isSuperExpr) return@mapNotNull null
                            try {
                                val type = scope.calculateResolvedType()
                                if (!type.isReferenceType || !matches(invoke.resolve(),old,invoke.nameAsString))
                                    return@mapNotNull null
                                val targetReceiver = nativeReceivers[type.asReferenceType().qualifiedName] ?: return@mapNotNull null
                                val nativeTarget = b.tryToSolveType(targetReceiver)
                                if (!nativeTarget.isSolved || (targetReceiver != next &&
                                        nativeTarget.correspondingDeclaration.allAncestors
                                            .none { it.qualifiedName == next })) return@mapNotNull null
                                val member = axes[invoke.nameAsString]
                                if (member == null) {
                                    skipped += f.toString()+": target lacks exact axis "+invoke.nameAsString
                                    return@mapNotNull null
                                }
                                invoke to member
                            } catch (e: Exception) {
                                skipped += f.toString()+": partial positional ABI, caller left unchanged"
                                null
                            }
                        }
                        if (changesHere.isEmpty()) return@forEach
                        for ((call,member) in changesHere) {
                            val before = call.toString()
                            call.setName(member)
                            changes += Change(f, call.begin.map { it.line }.orElse(1),
                                "Rename native absolute double coordinate without touching caller conversion or receiver",
                                before,call.toString(),Confidence.HIGH,"forge1165-forge1182-position-axis")
                        }
                        writes[f] = LexicalPreservingPrinter.print(unit)
                    }
            }
            if (write) for ((f,text) in writes) Files.writeString(f,text)
            PassResult(name,changes,skipped=skipped)
        } catch (e: Exception) {
            PassResult(name, emptyList(), skipped=listOf("Native position axes not proven: "+(e.message?:e.javaClass.simpleName)))
        }
    }
}
