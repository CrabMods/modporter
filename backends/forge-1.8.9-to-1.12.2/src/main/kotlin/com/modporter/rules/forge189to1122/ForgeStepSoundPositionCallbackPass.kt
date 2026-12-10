package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Relocate only the unobserved position formal of the exact native step callback; leave the original sound behavior in source. */
internal class ForgeStepSoundPositionCallbackPass(private val beforeWrite: (Path) -> Unit = {}) : Pass {
    override val name = "Forge native step-sound position callback signature"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class UnitSource(val path: Path, val text: String, val unit: CompilationUnit,
                                  val preimage: Forge189SourcePreimage.Snapshot) {
        private val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun at(range: Range, before: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != before.length) return null
            return starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1)?.takeIf { text.startsWith(before, it) }
        }
    }

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val errors = mutableListOf<String>()
        val sources = mutableListOf<UnitSource>()
        try {
            Files.walk(project).use { files ->
                files.filter { p -> Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                    project.relativize(p).none { it.toString() in ignored } }.sorted().forEach { p ->
                    val preimage = Forge189SourcePreimage.capture(p)
                    val text = preimage.text
                    val read = parser.parse(text)
                    val u = read.result.orElse(null)
                    if (!read.isSuccessful || u == null) errors += "Unparsed Java prevents safe native step callback source inventory: $p"
                    else sources += UnitSource(p, text, u, preimage)
                }
            }
        } catch (failure: Exception) { return PassResult(name, emptyList(), errors = listOf("Could not inventory step callbacks: ${failure.message}")) }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors = errors)
        if (sources.any { src ->
                src.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in protectedNames } ||
                    src.unit.findAll(TypeParameter::class.java).any { it.nameAsString in protectedNames } ||
                    src.unit.findAll(MethodCallExpr::class.java).any { it.nameAsString in callbackNames } ||
                    src.unit.findAll(MethodReferenceExpr::class.java).any { it.identifier in callbackNames } ||
                    src.unit.findAll(StringLiteralExpr::class.java).any {
                        it.asString() in callbackNames || it.asString() == oldPos || it.asString() == newPos
                    }
            }) return PassResult(name, emptyList())
        val declarations = sources.flatMap { src ->
            src.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { Decl(src, it) }
        }.groupBy { fq(it.source.unit, it.owner.nameAsString) }
        val changes = mutableListOf<Change>()
        for (src in sources) {
            val u = src.unit
            val native = exactImport(u, oldPos) ?: continue
            if (exactImport(u, nativeBlock) == null || u.imports.any { it.isStatic || it.isAsterisk ||
                    (it.name.identifier == "Override" && it.nameAsString != "java.lang.Override")
                }) continue
            val uses = u.findAll(SimpleName::class.java).filter { it.identifier == "BlockPos" }
            val position = uses.singleOrNull()?.parentNode?.orElse(null) as? ClassOrInterfaceType ?: continue
            val p = position.parentNode.orElse(null) as? Parameter ?: continue
            val fn = p.parentNode.orElse(null) as? MethodDeclaration ?: continue
            val owner = fn.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (u.types.singleOrNull() !== owner || owner.isInterface || p.type !== position ||
                !plain(position,"BlockPos") || fn.nameAsString != "playStepSound" || fn.isStatic ||
                !(fn.isProtected || fn.isPublic) || !fn.type.isVoidType || fn.typeParameters.isNotEmpty() ||
                fn.parameters.size != 2 || fn.parameters[0] !== p || fn.parameters.any { it.isVarArgs } ||
                fn.thrownExceptions.isNotEmpty() ||
                owner.getMethodsByName("playStepSound").size != 1) continue
            val block = fn.parameters[1].type as? ClassOrInterfaceType ?: continue
            val body = fn.body.orElse(null) ?: continue
            if (!plain(block, "Block") || body.findAll(NameExpr::class.java).any { it.nameAsString == p.nameAsString } ||
                !inherits(Decl(src,owner),declarations,mutableSetOf())) continue
            val range = native.name.range.orElse(null) ?: continue
            val offset = src.at(range,oldPos) ?: continue
            val c = Change(src.path,range.begin.line,
                "Preserve native Entity.func_180429_a step callback; change only unobserved BlockPos type owner",
                oldPos,newPos,Confidence.HIGH,rule)
            if (write) try {
                val out = src.text.replaceRange(offset,offset+oldPos.length,newPos)
                if (!parser.parse(out).isSuccessful) {
                    errors += "Native step callback target did not parse: ${src.path}"
                    continue
                }
                beforeWrite(src.path)
                Forge189SourcePreimage.replace(src.preimage, out)
            } catch (failure: Exception) {
                errors += "Could not update native step callback ${src.path}: ${failure.message}"
                continue
            }
            changes += c
        }
        return PassResult(name, changes, errors)
    }
    private data class Decl(val source: UnitSource, val owner: ClassOrInterfaceDeclaration)

    private fun inherits(decl: Decl, known: Map<String,List<Decl>>, seen: MutableSet<String>): Boolean {
        val u = decl.source.unit
        if (!seen.add(fq(u,decl.owner.nameAsString)) || u.imports.any { it.isStatic || it.isAsterisk }) return false
        val parent = decl.owner.extendedTypes.singleOrNull() ?: return false
        val n = parent.nameAsString
        if (!plain(parent,n) || u.findAll(TypeParameter::class.java).any { it.nameAsString == n } ||
            u.findAll(TypeDeclaration::class.java).any { it.nameAsString == n && it.parentNode.orElse(null) !== u }) return false
        val imports = u.imports.filter { it.name.identifier == n }
        val key = if (imports.isEmpty()) fq(u,n) else imports.singleOrNull()?.nameAsString ?: return false
        if (key in roots && key !in known && (fq(u,n)==key || fq(u,n) !in known)) return true
        return known[key]?.singleOrNull()?.let { inherits(it,known,seen) } ?: false
    }
    private fun exactImport(u: CompilationUnit, fq: String): ImportDeclaration? =
        u.imports.filter { it.name.identifier == fq.substringAfterLast('.') }.singleOrNull()?.takeIf {
            !it.isAsterisk && !it.isStatic && it.nameAsString == fq
        }
    private fun plain(type: ClassOrInterfaceType, simple: String) =
        type.nameAsString == simple && !type.scope.isPresent && !type.typeArguments.isPresent && type.annotations.isEmpty()
    private fun fq(u: CompilationUnit,n: String) =
        u.packageDeclaration.orElse(null)?.nameAsString?.let { "$it.$n" } ?: n
    private companion object {
        const val oldPos = "net.minecraft.util.BlockPos"
        const val newPos = "net.minecraft.util.math.BlockPos"
        const val nativeBlock = "net.minecraft.block.Block"
        const val rule = "forge189-native-step-sound-position-callback"
        val ignored = setOf(".git",".gradle","build")
        val protectedNames = setOf("BlockPos","Block","Override")
        val callbackNames = setOf("playStepSound","func_180429_a")
        val roots = setOf("net.minecraft.entity.Entity","net.minecraft.entity.EntityLivingBase",
            "net.minecraft.entity.EntityLiving","net.minecraft.entity.EntityCreature",
            "net.minecraft.entity.passive.EntityAnimal","net.minecraft.entity.passive.EntityTameable",
            "net.minecraft.entity.monster.EntityMob","net.minecraft.entity.monster.EntityZombie")
    }
}
