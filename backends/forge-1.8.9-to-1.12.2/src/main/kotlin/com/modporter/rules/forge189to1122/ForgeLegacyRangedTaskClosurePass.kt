package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.Range
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Closed authored legacy ranged callback + old native goal. Requires an independently verified versioned runtime. */
internal class ForgeLegacyRangedTaskClosurePass(private val capabilityVerified: Boolean) : Pass {
    override val name = "Forge native legacy ranged task and callback closure"
    override val order = 2

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg: String = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length)
                return null
            val off = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return off.takeIf { text.startsWith(token, it) }
        }
    }
    private data class Decl(val source: Source, val owner: ClassOrInterfaceDeclaration)
    private data class Edit(val source: Source, val offset: Int, val c: Change)
    data class PlannedEdit(val file: Path, val offset: Int, val change: Change)
    data class Plan(val result: PassResult, val edits: List<PlannedEdit>)

    fun plan(project: Path): Plan {
        val edits = mutableListOf<PlannedEdit>()
        val result = process(project, false, edits)
        return Plan(result, edits)
    }

    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(project: Path, write: Boolean, capture: MutableList<PlannedEdit>? = null): PassResult {
        val collection = mutableListOf<Source>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream -> stream.filter { p ->
                Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                    project.relativize(p).none { it.toString() in ignored }
            }.sorted().forEach { p ->
                val text = Files.readString(p)
                val parsed = parser.parse(text)
                val unit = parsed.result.orElse(null)
                if (!parsed.isSuccessful || unit == null) errors += "Unparsed authored ranged task source $p"
                else collection += Source(p, text, unit)
            } }
        } catch (e: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Ranged task source inventory failed: ${e.message}"))
        }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors = errors)
        if (collection.none { s ->
            s.unit.imports.any { it.nameAsString == oldCallback || it.nameAsString == oldGoal } ||
                s.unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in oldNames }
        }) return PassResult(name, emptyList())
        if (collection.any { s ->
                s.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
                    s.unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
                    s.unit.findAll(NameExpr::class.java).any { it.nameAsString in names } ||
                    s.unit.findAll(StringLiteralExpr::class.java).any {
                        it.asString() in oldNames || it.asString() == oldCallback || it.asString() == oldGoal
                    } ||
                    s.unit.findAll(FieldDeclaration::class.java).any { d -> d.variables.any { it.nameAsString == "tasks" } }
            }) return hold("A competing sourced owner or scheduler field can observe the legacy ranged cohort")
        val declarations = collection.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { Decl(s, it) }
        }.groupBy { fq(it.source.pkg, it.owner.nameAsString) }
        val edits = mutableListOf<Edit>()
        fun add(s: Source, range: Range?, before: String, after: String): Boolean {
            range ?: return false
            val off = s.offset(range, before) ?: return false
            edits += Edit(s, off, Change(s.path, range.begin.line,
                "Preserve exact old native ranged callback or task constructor",
                before, after, Confidence.HIGH, "forge189-closed-legacy-ranged-callback-goal"))
            return true
        }
        var goalCount = 0
        var callbackCount = 0
        for (s in collection) {
            val u = s.unit
            val uses = u.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString in names }
            val relevantImports = u.imports.filter { it.name.identifier in names }
            if (uses.isEmpty() && relevantImports.isEmpty()) continue
            if (u.imports.any { it.isStatic || it.isAsterisk }) return hold("Unclosed imports in old ranged rule cohort")
            val owner = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return hold("Ranged owner isn't a single class")
            if (owner.isInterface || !livingRoot(Decl(s, owner), declarations, mutableSetOf()))
                return hold("Couldn't bind inherited scheduler to a verified EntityLiving hierarchy")
            val sourceIface = uses.filter { it.nameAsString == oldCallback.substringAfterLast('.') }.singleOrNull()
                ?: return hold("Old ranged interface has a non-declaration/mixed use")
            if (sourceIface.scope.isPresent || sourceIface.typeArguments.isPresent || sourceIface.annotations.isNotEmpty() ||
                owner.implementedTypes.none { it === sourceIface } || !hasLegacyCallback(s, owner))
                return hold("Authored ranged callback cannot be bound to the unchanged two-arg legacy method")
            val typeImp = relevantImports.filter { it.nameAsString == oldCallback }.singleOrNull()
                ?: return hold("Old ranged interface import isn't verified")
            if (!add(s, typeImp.name.range.orElse(null), oldCallback, newCallback) ||
                !add(s, sourceIface.name.range.orElse(null), sourceIface.nameAsString, newCallback.substringAfterLast('.')))
                return hold("Unlocatable ranged interface text")
            callbackCount++
            val goalUses = uses.filter { it !== sourceIface }
            val ctorImp = relevantImports.filter { it.nameAsString == oldGoal }.singleOrNull()
            if (goalUses.isEmpty() && ctorImp == null && relevantImports.size == 1) continue
            if (goalUses.isEmpty() || ctorImp == null || relevantImports.size != 2)
                return hold("Old ranged goal escapes closed direct native scheduler use")
            for (g in goalUses) {
                val ctor = g.parentNode.orElse(null) as? ObjectCreationExpr
                    ?: return hold("Old goal object escapes its constructor")
                if (g.nameAsString != oldGoal.substringAfterLast('.') || g.scope.isPresent || g.typeArguments.isPresent ||
                    g.annotations.isNotEmpty() || ctor.type !== g || !closedNativeGoal(ctor, owner))
                    return hold("Constructor is not the proved native scheduler and fixed numeric signature")
                if (!add(s, g.name.range.orElse(null), g.nameAsString, newGoal.substringAfterLast('.')))
                    return hold("Unlocatable legacy ranged constructor")
                if (!add(s, ctor.arguments[0].range.orElse(null), "this",
                        "\"${Forge189LegacyRuntimePin.rangedAbi}\", this"))
                    return hold("Unlocatable approved ranged ABI constructor argument")
                goalCount++
            }
            if (!add(s, ctorImp.name.range.orElse(null), oldGoal, newGoal)) return hold("Unlocatable native goal import")
        }
        if (edits.isEmpty()) return PassResult(name, emptyList())
        if (callbackCount == 0 || goalCount == 0 || !capabilityVerified)
            return hold("Verified shared ranged-task runtime capability is required before changing any source")
        val originals = edits.map { it.source }.distinct()
        val target = linkedMapOf<Path, String>()
        for (s in originals) {
            var result = s.text
            for ((_, off, e) in edits.filter { it.source === s }.sortedByDescending { it.offset })
                result = result.replaceRange(off, off + e.before.length, e.after)
            if (!parser.parse(result).isSuccessful) return hold("Changed ranged cohort could not be parsed")
            target[s.path] = result
        }
        if (write) {
            val attempted = mutableListOf<Source>()
            try {
                for (s in originals) { attempted += s; Files.writeString(s.path, target.getValue(s.path)) }
            } catch (e: Exception) {
                errors += "Ranged cohort write failed: ${e.message}"
                for (s in attempted) try { Files.writeString(s.path, s.text) }
                    catch (rollback: Exception) { errors += "Ranged rollback failed for ${s.path}: ${rollback.message}" }
                return PassResult(name, emptyList(), errors = errors)
            }
        }
        capture?.addAll(edits.map { PlannedEdit(it.source.path, it.offset, it.c) })
        return PassResult(name, edits.map { it.c })
    }

    private fun closedNativeGoal(ctor: ObjectCreationExpr, owner: ClassOrInterfaceDeclaration): Boolean {
        if (ctor.scope.isPresent || ctor.typeArguments.isPresent || ctor.anonymousClassBody.isPresent) return false
        val a = ctor.arguments
        if (a.size !in 4..5 || !isThis(a[0]) || !isDouble(a[1]) ||
            (2 until a.size - 1).any { a[it] !is IntegerLiteralExpr } || !isFloat(a.last())) return false
        val call = ctor.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val field = call.scope.orElse(null) as? FieldAccessExpr ?: return false
        val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val declaringCtor = stmt.findAncestor(ConstructorDeclaration::class.java).orElse(null) ?: return false
        if (declaringCtor.parentNode.orElse(null) !== owner || stmt.parentNode.orElse(null) !== declaringCtor.body ||
            stmt.expression !== call || call.nameAsString != "addTask" || call.typeArguments.isPresent ||
            call.arguments.size != 2 || call.arguments[0] !is IntegerLiteralExpr || call.arguments[1] !== ctor ||
            field.nameAsString != "tasks" || !isThis(field.scope)) return false
        return true
    }

    private fun hasLegacyCallback(source: Source, owner: ClassOrInterfaceDeclaration): Boolean {
        val fn = owner.getMethodsByName("attackEntityWithRangedAttack").singleOrNull() ?: return false
        if (!fn.isPublic || fn.isStatic || !fn.type.isVoidType || fn.parameters.size != 2 ||
            fn.typeParameters.isNotEmpty() || fn.thrownExceptions.isNotEmpty() || !fn.body.isPresent ||
            fn.parameters.any { it.isVarArgs } || fn.parameters[1].type.asString() != "float") return false
        return Forge189TypedCallbackScope.bindsNativeFormal(source.unit, fn,
            NameExpr(fn.parameters[0].nameAsString), nativeLivingBase)
    }

    private fun livingRoot(decl: Decl, known: Map<String, List<Decl>>, seen: MutableSet<String>): Boolean {
        val unit = decl.source.unit
        if (!seen.add(fq(decl.source.pkg, decl.owner.nameAsString)) ||
            unit.imports.any { it.isStatic || it.isAsterisk }) return false
        val parent = decl.owner.extendedTypes.singleOrNull() ?: return false
        if (parent.scope.isPresent || parent.typeArguments.isPresent) return false
        val simple = parent.nameAsString
        val imports = unit.imports.filter { it.name.identifier == simple }
        val scoped = fq(decl.source.pkg, simple)
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simple && it.parentNode.orElse(null) !== unit } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString == simple }) return false
        val name = if (imports.isEmpty()) scoped else imports.singleOrNull()?.nameAsString ?: return false
        if (name in nativeRoots && name !in known) return true
        return known[name]?.singleOrNull()?.let { livingRoot(it, known, seen) } ?: false
    }

    private fun hold(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))
    private fun fq(pkg: String, simple: String) = if (pkg.isEmpty()) simple else "$pkg.$simple"
    private fun isThis(n: Node) = n is ThisExpr && !n.typeName.isPresent
    private fun isFloat(n: Node) = n is DoubleLiteralExpr && n.value.lastOrNull()?.lowercaseChar() == 'f'
    private fun isDouble(n: Node) = n is DoubleLiteralExpr && n.value.lastOrNull()?.lowercaseChar() != 'f'

    private companion object {
        const val oldCallback = "net.minecraft.entity.IRangedAttackMob"
        const val oldGoal = "net.minecraft.entity.ai.EntityAIArrowAttack"
        const val newCallback = "com.modporter.runtime.forge1122.legacy.ai.LegacyRangedAttackMob"
        const val newGoal = "com.modporter.runtime.forge1122.legacy.ai.LegacyRangedAttackGoal"
        const val nativeLivingBase = "net.minecraft.entity.EntityLivingBase"
        val oldNames = setOf(oldCallback.substringAfterLast('.'), oldGoal.substringAfterLast('.'))
        val names = setOf(oldCallback, oldGoal, newCallback, newGoal).map { it.substringAfterLast('.') }.toSet()
        val ignored = setOf(".git", ".gradle", "build")
        val nativeRoots = setOf(
            "net.minecraft.entity.EntityLiving", "net.minecraft.entity.EntityCreature",
            "net.minecraft.entity.passive.EntityAnimal", "net.minecraft.entity.passive.EntityTameable",
            "net.minecraft.entity.monster.EntityMob"
        )
    }
}
