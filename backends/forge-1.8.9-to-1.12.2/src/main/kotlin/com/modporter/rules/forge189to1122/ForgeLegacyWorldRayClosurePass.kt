package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Plans an explicitly pinned old ray call plus a closed position-only consumer; never writes alone. */
internal class ForgeLegacyWorldRayClosurePass(private val verifiedRayProfile: Boolean) {
    internal data class Plan(val result: PassResult, val edits: List<Triple<Path, Int, Change>> = emptyList())
    private data class Input(val file: Path, val text: String, val unit: CompilationUnit) {
        private val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun offset(n: Node, expected: String): Int? {
            val r = n.range.orElse(null) ?: return null
            if (r.begin.line != r.end.line || r.end.column - r.begin.column + 1 != expected.length) return null
            return starts.getOrNull(r.begin.line - 1)?.plus(r.begin.column - 1)?.takeIf { text.startsWith(expected, it) }
        }
    }
    private data class Closure(val trace: MethodCallExpr, val receiver: NameExpr, val hitType: SimpleName,
                               val positionType: SimpleName, val height: Boolean)

    fun plan(project: Path): Plan {
        if (!verifiedRayProfile) return Plan(PassResult(name, emptyList()))
        val input = try {
            val files = Files.walk(project).use { stream -> stream.filter { p ->
                p.fileName.toString().endsWith(".java") && project.relativize(p).none { it.toString() in ignored } &&
                    (Files.isRegularFile(p, NOFOLLOW_LINKS) || Files.isSymbolicLink(p))
            }.sorted().toList() }
            if (files.none { path ->
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && runCatching {
                        val text = Files.readString(path)
                        oldHit in text && "rayTraceBlocks" in text &&
                            Regex("""\bimport\s+${Regex.escape(oldHit)}\s*;""").containsMatchIn(SourceMask.mask(text))
                    }.getOrDefault(false)
                }) return Plan(PassResult(name, emptyList()))
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
            files.map { p ->
                val snapshot = Forge189SourcePreimage.capture(p)
                if (unicodeEscape.containsMatchIn(snapshot.text)) return Plan(PassResult(name, emptyList()))
                val parsed = parser.parse(snapshot.text)
                val u = parsed.result.orElse(null)
                if (!parsed.isSuccessful || u == null) return Plan(PassResult(name, emptyList(),
                    errors = listOf("Unparsed Java prevents safe ray-compatibility source proof: $p")))
                Input(p, snapshot.text, u)
            }
        } catch (e: Exception) {
            return Plan(PassResult(name, emptyList(), errors = listOf("Could not inventory the native ray closure: ${e.message}")))
        }

        if (input.any { s ->
                s.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
                    s.unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved } ||
                    s.unit.findAll(StringLiteralExpr::class.java).any { it.asString() in reflected }
            }) return Plan(PassResult(name, emptyList()))

        val edits = mutableListOf<Triple<Path, Int, Change>>()
        for (s in input) {
            val hitImport = exactImport(s.unit, oldHit) ?: continue
            val posImport = exactImport(s.unit, oldPos) ?: continue
            if (s.unit.imports.any { it.isAsterisk || it.isStatic || it.name.identifier == "RayTraceResult" } ||
                s.unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in reserved } ||
                s.unit.findAll(Parameter::class.java).any { it.nameAsString in reserved }) continue
            val cohort = s.unit.findAll(MethodCallExpr::class.java).mapNotNull { close(s.unit, it) }
            if (cohort.isEmpty()) continue
            fun ownsEveryUse(simple: String, expected: List<SimpleName>): Boolean {
                val observed = s.unit.findAll(SimpleName::class.java).filter { it.identifier == simple }
                return observed.size == expected.size && observed.all { n -> expected.any { it === n } }
            }
            if (!ownsEveryUse("MovingObjectPosition", cohort.map { it.hitType }) ||
                !ownsEveryUse("BlockPos", cohort.map { it.positionType })) continue

            val local = mutableListOf<Triple<Path, Int, Change>>()
            fun edit(node: Node, before: String, after: String): Boolean {
                val offset = s.offset(node, before) ?: return false
                val line = node.range.orElse(null)?.begin?.line ?: return false
                local += Triple(s.file, offset, Change(s.file, line,
                    "Preserve the closed legacy ray traversal and native position read",
                    before, after, Confidence.HIGH, rule))
                return true
            }
            if (!edit(hitImport.name, oldHit, newHit) || !edit(posImport.name, oldPos, newPos)) continue
            var unclipped = true
            for (c in cohort) {
                val owner = c.receiver.nameAsString
                val at = s.offset(c.receiver, owner)
                val methodName = s.offset(c.trace.name, "rayTraceBlocks")
                val line = c.receiver.range.orElse(null)?.begin?.line
                if (at == null || methodName == null || line == null ||
                    line != c.trace.name.range.orElse(null)?.begin?.line ||
                    !edit(c.hitType, "MovingObjectPosition", "RayTraceResult")) {
                    unclipped = false
                    break
                }
                val opener = s.text.indexOf('(', methodName + "rayTraceBlocks".length)
                if (opener <= methodName) { unclipped = false; break }
                val before = s.text.substring(at, opener + 1)
                if (!Regex(Regex.escape(owner) + """[ \t]*\.[ \t]*rayTraceBlocks[ \t]*\(""").matches(before)) {
                    unclipped = false
                    break
                }
                val hook = if (c.height) "traceThenStockHeight" else "trace"
                local += Triple(s.file, at, Change(s.file, line,
                    "Dispatch explicitly verified legacy ray policy and original ordered operands",
                    before, "$runtimeOwner.$hook(\"$abi\", $owner, ", Confidence.HIGH, rule))
            }
            if (unclipped) edits += local
        }
        return Plan(PassResult(name, edits.map { it.third }), edits)
    }

    private fun close(u: CompilationUnit, ray: MethodCallExpr): Closure? {
        if (!ForgeNativeRayOperandVectorsPass().hasExactTargetOperands(u, ray)) return null
        val method = ray.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val nativeWorld = ray.scope.orElse(null) as? NameExpr ?: return null
        val hit = ray.parentNode.orElse(null) as? VariableDeclarator ?: return null
        if (hit.initializer.orElse(null) !== ray || !uniqueLocal(method, hit)) return null
        val hitType = simple(hit, "MovingObjectPosition") ?: return null
        val onlyUse = method.findAll(NameExpr::class.java).filter { it.nameAsString == hit.nameAsString }.singleOrNull()
            ?: return null
        val get = onlyUse.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (get.scope.orElse(null) !== onlyUse || get.nameAsString != "getBlockPos" ||
            get.arguments.isNotEmpty() || get.typeArguments.isPresent || !immediate(get, method)) return null
        val next = get.parentNode.orElse(null)
        val height = next is MethodCallExpr && next.nameAsString == "getHeight" &&
            next.arguments.singleOrNull() === get && !next.typeArguments.isPresent &&
            (next.scope.orElse(null) as? NameExpr)?.nameAsString == nativeWorld.nameAsString &&
            Forge189TypedCallbackScope.bindsNativeFormal(u, method, next.scope.orElse(null), world)
        val pos = (if (height) next?.parentNode?.orElse(null) else next) as? VariableDeclarator ?: return null
        if (pos.initializer.orElse(null) !== (if (height) next else get) || !uniqueLocal(method, pos)) return null
        val posType = simple(pos, "BlockPos") ?: return null
        val exprs = method.findAll(NameExpr::class.java).filter { it.nameAsString == pos.nameAsString }
        if (exprs.isEmpty() || exprs.any { n ->
                val use = n.parentNode.orElse(null) as? MethodCallExpr ?: return@any true
                use.scope.orElse(null) !== n || use.nameAsString !in coordinates ||
                    use.arguments.isNotEmpty() || use.typeArguments.isPresent || !immediate(n, method)
            }) return null
        val hitStmt = hit.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt ?: return null
        val posStmt = pos.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt ?: return null
        val block = hitStmt.parentNode.orElse(null) as? BlockStmt ?: return null
        if (posStmt.parentNode.orElse(null) !== block || block.statements.indexOf(posStmt) <= block.statements.indexOf(hitStmt))
            return null
        return Closure(ray, nativeWorld, hitType, posType, height)
    }

    private fun immediate(node: Node, method: MethodDeclaration): Boolean =
        generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== method }
            .none { it is TypeDeclaration<*> || it is LambdaExpr ||
                (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }

    private fun uniqueLocal(method: MethodDeclaration, local: VariableDeclarator): Boolean =
        (local.parentNode.orElse(null) as? VariableDeclarationExpr)?.variables?.singleOrNull() === local &&
            method.findAll(VariableDeclarator::class.java).count { it.nameAsString == local.nameAsString } == 1 &&
            method.findAll(Parameter::class.java).none { it.nameAsString == local.nameAsString }

    private fun simple(v: VariableDeclarator, name: String): SimpleName? =
        (v.type as? ClassOrInterfaceType)?.takeIf { it.nameAsString == name && !it.scope.isPresent &&
            !it.typeArguments.isPresent && it.annotations.isEmpty() }?.name

    private fun exactImport(u: CompilationUnit, fq: String): ImportDeclaration? =
        u.imports.filter { it.name.identifier == fq.substringAfterLast('.') }
            .singleOrNull()?.takeIf { !it.isAsterisk && !it.isStatic && it.nameAsString == fq }

    internal companion object {
        const val abi = "forge1122-legacy-world-ray/1"
        private const val name = "Forge legacy stock World ray and position closure"
        private const val rule = "forge189-legacy-stock-world-ray"
        private const val runtimeOwner = "com.modporter.runtime.forge1122.legacy.LegacyWorldRayTrace"
        private const val world = "net.minecraft.world.World"
        private const val oldHit = "net.minecraft.util.MovingObjectPosition"
        private const val newHit = "net.minecraft.util.math.RayTraceResult"
        private const val oldPos = "net.minecraft.util.BlockPos"
        private const val newPos = "net.minecraft.util.math.BlockPos"
        private val reserved = setOf("MovingObjectPosition", "RayTraceResult", "BlockPos", "World",
            "EntityPlayer", "Vec3", "Vec3d", "LegacyWorldRayTrace")
        private val reflected = reserved + setOf(oldHit, newHit, oldPos, newPos, world, runtimeOwner)
        private val ignored = setOf(".git", ".gradle", "build")
        private val coordinates = setOf("getX", "getY", "getZ")
        private val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    }
}
