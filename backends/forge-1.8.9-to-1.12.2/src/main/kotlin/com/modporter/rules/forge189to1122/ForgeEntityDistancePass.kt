package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** SRG-exact Entity distance renames. No distance formula or threshold is rewritten. */
internal class ForgeEntityDistancePass : Pass {
    override val name = "Forge Entity distance signatures"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val lines = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(r: Range, token: String): Int? {
            if (r.begin.line != r.end.line || r.end.column - r.begin.column + 1 != token.length) return null
            val start = lines.getOrNull(r.begin.line - 1)?.plus(r.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class Local(val source: Source, val type: ClassOrInterfaceDeclaration)
    private enum class Ancestry { OTHER, ENTITY, ATTACK }
    private data class Rule(val target: String, val srg: String, val result: String)
    private data class Edit(val offset: Int, val change: Change)

    private fun run(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val errors = mutableListOf<String>()
        val skips = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { file ->
                    Files.isRegularFile(file, NOFOLLOW_LINKS) && file.fileName.toString().endsWith(".java") &&
                        project.relativize(file).none { it.toString() in ignored }
                }.sorted().forEach { file ->
                    val text = Files.readString(file)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(file, text, unit)
                    else skips += "Unparsed Java prevents Entity distance binding: $file"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skips.isNotEmpty()) return PassResult(name, emptyList(), skipped = skips)
        val names = sources.flatMap { s -> s.unit.types.map { qualify(s.pkg, it.nameAsString) } }.toSet()
        if (names.any { it in roots }) return PassResult(name, emptyList(),
            skipped = listOf("Project declares a competing native Entity distance owner"))
        if (sources.any { s -> s.unit.findAll(MethodDeclaration::class.java).any {
                it.nameAsString in dispatchNames && it.parameters.size == 1
            } }) return PassResult(name, emptyList(),
            skipped = listOf("A possible custom distance override is outside this call-site rule"))
        val types = sources.flatMap { s -> s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { Local(s, it) } }
            .groupBy { qualify(it.source.pkg, it.type.nameAsString) }

        val changes = mutableListOf<Change>()
        for (source in sources) {
            val edits = mutableListOf<Edit>()
            for (call in source.unit.findAll(MethodCallExpr::class.java)) {
                val old = call.nameAsString
                val rule = rules[old] ?: continue
                if (call.arguments.size != 1 || call.typeArguments.isPresent) continue
                val host = call.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                if (host.parentNode.orElse(null) !== source.unit || method.parentNode.orElse(null) !== host ||
                    generateSequence<Node>(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) continue
                val ctx = Local(source, host)
                val ancestry = ancestry(ctx, types, names, mutableSetOf()) ?: continue

                fun formal(e: NameExpr): Boolean {
                    val nm = e.nameAsString
                    val p = method.parameters.singleOrNull { it.nameAsString == nm } ?: return false
                    if (p.isVarArgs || method.findAll(VariableDeclarator::class.java).any { it.nameAsString == nm } ||
                        method.findAll(Parameter::class.java).any { it !== p && it.nameAsString == nm }) return false
                    return nativeEntity(resolve(ctx.source, p.type, names))
                }
                fun entity(e: Expression): Boolean = when (val x = unparen(e)) {
                    is ThisExpr -> !x.typeName.isPresent && ancestry != Ancestry.OTHER
                    is NameExpr -> formal(x)
                    is CastExpr -> nativeEntity(resolve(ctx.source, x.type, names))
                    is MethodCallExpr -> {
                        val self = x.scope.orElse(null)?.let(::unparen) as? ThisExpr
                        ancestry == Ancestry.ATTACK && self != null && !self.typeName.isPresent &&
                            x.nameAsString == "getAttackTarget" && x.arguments.isEmpty() && !x.typeArguments.isPresent
                    }
                    else -> false
                }
                val receiver = call.scope.orElse(null) ?: continue
                if (!entity(receiver)) continue
                // Target getDistanceSq has both Entity and BlockPos overloads. Do not guess conversion.
                if (rule.result == "D" && !entity(call.arguments.single())) continue
                val range = call.name.range.orElse(null) ?: continue
                val offset = source.offset(range, old) ?: continue
                edits += Edit(offset, Change(source.file, range.begin.line,
                    "Rename native Entity.${rule.srg}(Lnet/minecraft/entity/Entity;)${rule.result}",
                    old, rule.target, Confidence.HIGH, "forge189-entity-distance"))
            }
            if (write && edits.isNotEmpty()) {
                try {
                    var next = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        next = next.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.file, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.file}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skips)
    }

    private fun ancestry(local: Local, types: Map<String, List<Local>>, names: Set<String>,
                         seen: MutableSet<String>): Ancestry? {
        val fq = qualify(local.source.pkg, local.type.nameAsString)
        if (!seen.add(fq) || types[fq]?.size != 1) return null
        try {
            // Local parent member types could shadow the exact imported native type names.
            if (local.type.findAll(TypeDeclaration::class.java).any {
                    it !== local.type && it.nameAsString in reserved
                } || local.type.findAll(TypeParameter::class.java).any { it.nameAsString in reserved }) return null
            fun binding(t: Type): Ancestry? {
                val n = resolve(local.source, t, names) ?: return null
                return roots[n] ?: types[n]?.singleOrNull()?.let { ancestry(it, types, names, seen) }
            }
            val cl = local.type
            if (cl.isInterface) return if (cl.extendedTypes.all { binding(it) == Ancestry.OTHER }) Ancestry.OTHER else null
            if (cl.implementedTypes.any { binding(it) != Ancestry.OTHER } || cl.extendedTypes.size > 1) return null
            val parent = cl.extendedTypes.singleOrNull()?.let { binding(it) ?: return null } ?: Ancestry.OTHER
            if (parent == Ancestry.ATTACK && cl.methods.any { it.nameAsString == "getAttackTarget" && it.parameters.isEmpty() }) {
                return Ancestry.ENTITY
            }
            return parent
        } finally {
            seen.remove(fq)
        }
    }

    private fun resolve(source: Source, type: Type, names: Set<String>): String? {
        if (!type.isClassOrInterfaceType) return null
        val node = type.asClassOrInterfaceType()
        val n = node.nameWithScope
        val first = n.substringBefore('.')
        if (node.typeArguments.isPresent || source.unit.findAll(TypeParameter::class.java).any { it.nameAsString == first } ||
            source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == first && it.parentNode.orElse(null) !== source.unit
            }) return null
        val imported = source.unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == first }
        val inPackage = qualify(source.pkg, first)
        if (n.contains('.')) return n.takeIf {
            inPackage !in names &&
                source.unit.imports.none { !it.isAsterisk && it.name.identifier == first } &&
                (it in names || it in roots)
        }
        if (imported.size == 1) return imported.single().nameAsString
        if (imported.isNotEmpty() || source.unit.imports.any { it.isAsterisk }) return null
        return when {
            inPackage in names -> inPackage
            n == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun nativeEntity(fq: String?): Boolean = fq != null && roots[fq] in setOf(Ancestry.ENTITY, Ancestry.ATTACK)
    private fun unparen(e: Expression): Expression = if (e is EnclosedExpr) unparen(e.inner) else e
    private fun qualify(pkg: String, type: String) = if (pkg.isEmpty()) type else "$pkg.$type"

    private companion object {
        val ignored = setOf(".git", ".gradle", "build")
        val roots = mapOf(
            "java.lang.Object" to Ancestry.OTHER,
            "net.minecraft.entity.IRangedAttackMob" to Ancestry.OTHER,
            "net.minecraft.entity.Entity" to Ancestry.ENTITY,
            "net.minecraft.entity.EntityLivingBase" to Ancestry.ENTITY,
            "net.minecraft.entity.EntityLiving" to Ancestry.ATTACK,
            "net.minecraft.entity.passive.EntityTameable" to Ancestry.ATTACK,
            "net.minecraft.entity.player.EntityPlayer" to Ancestry.ENTITY,
            "net.minecraft.entity.player.EntityPlayerMP" to Ancestry.ENTITY
        )
        val reserved = roots.keys.map { it.substringAfterLast('.') }.toSet() + "net"
        val rules = mapOf("getDistanceSqToEntity" to Rule("getDistanceSq", "func_70068_e", "D"),
            "getDistanceToEntity" to Rule("getDistance", "func_70032_d", "F"))
        val dispatchNames = rules.keys + rules.values.map { it.target }
    }
}
