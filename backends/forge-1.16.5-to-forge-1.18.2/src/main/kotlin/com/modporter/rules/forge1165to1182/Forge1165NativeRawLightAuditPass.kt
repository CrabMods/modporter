package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/** Read-only route diagnostic. A binary method owner is not a proof of the runtime receiver. */
internal class Forge1165NativeRawLightAuditPass private constructor(private val marker: Path) : Pass {
    override val name = "Forge native raw-light dispatch audit"
    override val order = 43

    override fun apply(projectDir: Path) = held("Raw-light audit is Analyze only; no automatic light write is authorized")

    override fun analyze(projectDir: Path): PassResult = try {
        val lines = read(marker, 16384).removeSuffix("\n").split('\n')
        require(lines.size == 3 && lines[0] == profile) {
            "Expected raw-light audit profile with the two stock SDK paths"
        }
        val pair = Forge1165To1182PinnedSdkPair.open(Path.of(lines[1]), Path.of(lines[2]))
        val src = projectDir.toAbsolutePath().normalize().resolve("src/main/java")
        require(Files.isDirectory(src, NOFOLLOW_LINKS) && src.toRealPath() == src) { "Expected a physical Java source root" }
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val old = pair.sourceSolver()
        val target = pair.targetSolver()
        val attributed = CombinedTypeSolver(old, ReflectionTypeSolver(true), JavaParserTypeSolver(src, config))
        val parser = JavaParser(config.setSymbolResolver(JavaSymbolSolver(attributed)))
        require(shapes.all { s ->
            old.solveType(s.oldOwner).declaredMethods.count { native(it, s, false) } == 1 &&
                target.solveType(s.newOwner).declaredMethods.count { native(it, s, true) } == 1
        }) { "Could not prove exact two-sided stock ABI" }
        val findings = mutableListOf<String>()
        var size = 0L
        var count = 0
        Files.walk(src).use { paths ->
            paths.sorted().forEach { path ->
                require(!Files.isSymbolicLink(path)) { "Symbolic link in audited Java cohort" }
                if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.toString().endsWith(".java")) return@forEach
                val text = read(path, 2097152)
                size += text.length
                require(++count <= 1024 && size <= 16777216) { "Java cohort exceeds audit limits" }
                val p = parser.parse(text)
                require(p.isSuccessful) { "Cannot parse audited unit: " + src.relativize(path) }
                val u = p.result.orElseThrow()
                val pkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
                require(listOf("net.minecraft", "net.minecraftforge").none { pkg == it || pkg.startsWith("$it.") }) {
                    "Authored source shadows a protected stock package"
                }
                fun report(at: Int, message: String) {
                    if (findings.size == 200) error("Raw-light audit findings exceed limit")
                    findings.add("${src.relativize(path)}:$at: $message")
                }
                for (call in u.findAll(MethodCallExpr::class.java)) {
                    val s = shapes.singleOrNull { it.oldName == call.nameAsString } ?: continue
                    if (call.arguments.size != 2) continue
                    val method = runCatching { call.resolve() }.getOrNull()
                    val line = call.begin.map { it.line }.orElse(1)
                    if (method == null) {
                        report(line, "Unresolved raw-light lookalike; no equivalence or write")
                    } else if (native(method, s, false)) {
                        val receiver = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrDefault("<implicit or unresolved>")
                        report(line, "Stock declared owner ${s.oldOwner} with static receiver $receiver; " +
                            "target stock name ${s.newName}. HOLD: actual receiver/override migration is not established")
                    } else {
                        report(line, "Authored or non-stock declaration ${method.declaringType().qualifiedName}; no rewrite")
                    }
                }
                for (m in u.findAll(MethodDeclaration::class.java)) {
                    val s = shapes.singleOrNull { it.oldName == m.nameAsString } ?: continue
                    if (!m.isPublic || m.isStatic || m.parameters.size != 2) continue
                    val owner = m.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                    val authentic = runCatching {
                        m.resolve().toDescriptor() == oldDesc && owner.resolve().allAncestors.any { it.qualifiedName == s.oldOwner }
                    }.getOrDefault(false)
                    if (authentic) report(m.begin.map { it.line }.orElse(1),
                        "Authored override of ${s.oldOwner}.${s.oldName}: preserve its body and virtual dispatch separately")
                }
            }
        }
        pair.revalidate()
        PassResult(name, emptyList(), skipped = findings)
    } catch (e: IOException) {
        held("Raw-light audit evidence is unreadable: ${e.javaClass.simpleName}")
    } catch (e: RuntimeException) {
        held(e.message ?: "Could not attribute raw-light cohort")
    }

    private data class Shape(val oldOwner: String, val oldName: String, val newOwner: String, val newName: String)
    private val shapes = listOf(
        Shape("net.minecraft.world.IBlockDisplayReader", "getLightSubtracted",
              "net.minecraft.world.level.BlockAndTintGetter", "getRawBrightness"),
        Shape("net.minecraft.world.IWorldReader", "getNeighborAwareLightSubtracted",
              "net.minecraft.world.level.LevelReader", "getMaxLocalRawBrightness")
    )

    private fun native(m: ResolvedMethodDeclaration, s: Shape, target: Boolean) =
        m.declaringType().qualifiedName == (if (target) s.newOwner else s.oldOwner) &&
            m.name == (if (target) s.newName else s.oldName) && m.toAst().isEmpty &&
            !m.isStatic && !m.isAbstract && m.accessSpecifier() == AccessSpecifier.PUBLIC &&
            m.toDescriptor() == (if (target) "(Lnet/minecraft/core/BlockPos;I)I" else oldDesc)

    private fun read(path: Path, max: Int): String {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && path.toRealPath() == path) { "Not a physical audit input" }
        val bytes = Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { it.readNBytes(max + 1) }
        require(bytes.size <= max) { "Audit input exceeds size limit" }
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
    private fun held(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    companion object {
        private const val oldDesc = "(Lnet/minecraft/util/math/BlockPos;I)I"
        const val profile = "native-raw-light-audit-v1"
        fun optIn(marker: Path?) = marker?.toAbsolutePath()?.normalize()?.let(::Forge1165NativeRawLightAuditPass)
    }
}
