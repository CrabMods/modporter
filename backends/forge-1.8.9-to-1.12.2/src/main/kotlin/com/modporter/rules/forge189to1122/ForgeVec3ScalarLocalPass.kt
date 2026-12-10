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
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.IdentityHashMap

/** Migrate Vec3 only when every local observation is a mapped scalar coordinate read. */
internal class ForgeVec3ScalarLocalPass : Pass {
    override val name = "Forge scalar-only Vec3 locals"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val lines = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = lines.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class Local(val source: Source, val decl: ClassOrInterfaceDeclaration)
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
                    else skips += "Unparsed Java prevents safe Vec3 scope resolution: $file"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skips.isNotEmpty()) return PassResult(name, emptyList(), skipped = skips)
        val topNames = sources.flatMap { s -> s.unit.types.map { qualify(s.pkg, it.nameAsString) } }.toSet()
        if (topNames.any { it in knownNative || it == legacyOwner || it == targetOwner }) {
            return PassResult(name, emptyList(), skipped = listOf("Project declares a competing native vector or receiver type"))
        }
        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { Local(s, it) }
        }.groupBy { qualify(it.source.pkg, it.decl.nameAsString) }
        // Opaque custom getLook(F) overrides may require a separate migration of their output contract.
        val customLook = sources.any { s ->
            s.unit.findAll(MethodDeclaration::class.java).any { it.nameAsString == "getLook" && it.parameters.size == 1 }
        }

        val changes = mutableListOf<Change>()
        for (source in sources) {
            val imp = source.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == oldType }
            if (imp.size != 1 || imp.single().nameAsString != legacyOwner) continue
            val edits = plan(source, imp.single().name.range.orElse(null), classes, topNames, customLook)
            if (edits == null) {
                skips += "Vec3 is not confined to proved scalar coordinates in ${source.path}; kept original"
                continue
            }
            if (write && edits.isNotEmpty()) {
                try {
                    var next = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        next = next.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skips)
    }

    private fun plan(source: Source, importRange: Range?, classes: Map<String, List<Local>>,
                     top: Set<String>, customLook: Boolean): List<Edit>? {
        val u = source.unit
        if (u.imports.any { (!it.isAsterisk && it.name.identifier == newType) ||
                it.isStatic && (it.isAsterisk || it.name.identifier == oldType)
            } || u.findAll(SimpleName::class.java).any {
                it.identifier == newType || (it.identifier == oldType && it.parentNode.orElse(null) !is ClassOrInterfaceType)
            } || qualify(source.pkg, oldType) in top || qualify(source.pkg, newType) in top) return null
        val typeRefs = u.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == oldType }
        if (typeRefs.isEmpty()) return emptyList()
        if (typeRefs.any { it.nameWithScope != oldType || it.typeArguments.isPresent || it.annotations.isNotEmpty() }) return null
        val approved = IdentityHashMap<ClassOrInterfaceType, Boolean>()
        val edits = mutableListOf<Edit>()
        fun add(range: Range?, before: String, after: String, description: String): Boolean {
            val r = range ?: return false
            val offset = source.offset(r, before) ?: return false
            edits += Edit(offset, Change(source.path, r.begin.line, description, before, after,
                Confidence.HIGH, "forge189-vec3-scalar-local"))
            return true
        }

        for (ref in typeRefs) {
            val variable = ref.parentNode.orElse(null) as? VariableDeclarator ?: continue
            val variables = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
            val method = variable.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
            val cls = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
            if (variables.variables.size != 1 || cls.parentNode.orElse(null) !== u ||
                variable.findAncestor(TypeDeclaration::class.java).orElse(null) !== cls ||
                anonymous(variable) || !closed(Local(source, cls), classes, top, mutableSetOf())) return null
            val name = variable.nameAsString
            if (method.findAll(VariableDeclarator::class.java).count { it.nameAsString == name } != 1 ||
                method.findAll(Parameter::class.java).any { it.nameAsString == name }) return null
            val init = unparen(variable.initializer.orElse(null) ?: return null)
            when (init) {
                is ObjectCreationExpr -> {
                    val ty = init.type
                    if (ty.nameWithScope != oldType || ty.annotations.isNotEmpty() || ty.typeArguments.isPresent ||
                        init.arguments.size != 3 || init.anonymousClassBody.isPresent || init.typeArguments.isPresent) return null
                    approved[ty] = true
                }
                is MethodCallExpr -> {
                    val receiver = unparen(init.scope.orElse(null) ?: return null) as? NameExpr ?: return null
                    val rn = receiver.nameAsString
                    val p = method.parameters.singleOrNull { it.nameAsString == rn } ?: return null
                    if (customLook || init.nameAsString != "getLook" || init.arguments.size != 1 ||
                        init.typeArguments.isPresent || p.isVarArgs || !p.type.isClassOrInterfaceType ||
                        method.findAll(VariableDeclarator::class.java).any { it.nameAsString == rn } ||
                        method.findAll(Parameter::class.java).any { it !== p && it.nameAsString == rn } ||
                        resolve(source, p.type.asClassOrInterfaceType(), top)?.let { it in nativeReceivers } != true) return null
                }
                else -> return null
            }

            val varEnd = variable.end.orElse(null) ?: return null
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == name }
            if (uses.isEmpty()) return null
            for (use in uses) {
                val position = use.begin.orElse(null) ?: return null
                if (!position.isAfter(varEnd) || anonymous(use) ||
                    use.findAncestor(MethodDeclaration::class.java).orElse(null) !== method) return null
                val parent = use.parentNode.orElse(null) as? FieldAccessExpr ?: return null
                if (parent.scope !== use || isWrite(parent)) return null
                val after = coordinates[parent.nameAsString] ?: return null
                if (!add(parent.name.range.orElse(null), parent.nameAsString, after,
                        "Preserve exact mapped double coordinate of the immutable vector")) return null
            }
            approved[ref] = true
        }
        // An exported signature, opaque escape, use as equals/hash/class, or unsupported constructor
        // protects the entire compilation unit. Do not migrate half the shared import.
        if (typeRefs.any { !approved.containsKey(it) }) return null
        for (ref in typeRefs) if (!add(ref.name.range.orElse(null), oldType, newType,
                "Retarget a closed scalar-only Minecraft vector type")) return null
        if (!add(importRange, legacyOwner, targetOwner, "Retarget exact Minecraft Vec type import")) return null
        return edits
    }

    private fun closed(local: Local, classes: Map<String, List<Local>>, top: Set<String>, seen: MutableSet<String>): Boolean {
        val fq = qualify(local.source.pkg, local.decl.nameAsString)
        if (!seen.add(fq) || classes[fq]?.size != 1) return false
        try {
            if (local.decl.findAll(TypeDeclaration::class.java).any {
                    it !== local.decl && it.nameAsString in reserved
                } || local.decl.findAll(TypeParameter::class.java).any { it.nameAsString in reserved }) return false
            return (local.decl.extendedTypes + local.decl.implementedTypes).all { t ->
                val r = resolve(local.source, t, top) ?: return@all false
                r == "java.lang.Object" || classes[r]?.singleOrNull()?.let { closed(it, classes, top, seen) } == true
            }
        } finally {
            seen.remove(fq)
        }
    }

    private fun resolve(source: Source, t: ClassOrInterfaceType, top: Set<String>): String? {
        if (t.typeArguments.isPresent) return null
        val n = t.nameWithScope
        val first = n.substringBefore('.')
        val same = qualify(source.pkg, first)
        if (source.unit.findAll(TypeParameter::class.java).any { it.nameAsString == first } ||
            source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first &&
                it.parentNode.orElse(null) !== source.unit }) return null
        if (n.contains('.')) return n.takeIf { same !in top &&
            source.unit.imports.none { !it.isAsterisk && it.name.identifier == first } && (it in top || it in knownNative) }
        val imp = source.unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == n }
        if (imp.size == 1) return imp.single().nameAsString.takeIf { same !in top || same == it }
        if (imp.isNotEmpty() || source.unit.imports.any { it.isAsterisk }) return null
        return when {
            same in top -> same
            n == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun anonymous(n: Node): Boolean = generateSequence<Node>(n.parentNode.orElse(null)) { it.parentNode.orElse(null) }
        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }

    private fun isWrite(n: FieldAccessExpr): Boolean {
        var value: Node = n
        var parent = value.parentNode.orElse(null)
        while (parent is EnclosedExpr && parent.inner === value) {
            value = parent
            parent = value.parentNode.orElse(null)
        }
        return parent is AssignExpr && parent.target === value ||
            parent is UnaryExpr && parent.expression === value && parent.operator in increments
    }
    private fun unparen(e: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression =
        if (e is EnclosedExpr) unparen(e.inner) else e
    private fun qualify(pkg: String, name: String) = if (pkg.isEmpty()) name else "$pkg.$name"

    private companion object {
        const val oldType = "Vec3"
        const val newType = "Vec3d"
        const val legacyOwner = "net.minecraft.util.Vec3"
        const val targetOwner = "net.minecraft.util.math.Vec3d"
        val nativeReceivers = setOf("net.minecraft.entity.EntityLivingBase",
            "net.minecraft.entity.player.EntityPlayer", "net.minecraft.entity.player.EntityPlayerMP")
        val knownNative = nativeReceivers + "java.lang.Object"
        val reserved = knownNative.map { it.substringAfterLast('.') }.toSet() + setOf(oldType, newType, "net")
        val coordinates = mapOf("xCoord" to "x", "yCoord" to "y", "zCoord" to "z")
        val increments = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
        val ignored = setOf(".git", ".gradle", "build")
    }
}
