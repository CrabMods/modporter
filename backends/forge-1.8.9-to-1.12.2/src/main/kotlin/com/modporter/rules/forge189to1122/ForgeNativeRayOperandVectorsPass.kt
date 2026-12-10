package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Relocate just the closed native vector operand graph; the world trace, hit/miss/null and result are not rewritten. */
internal class ForgeNativeRayOperandVectorsPass : Pass {
    override val name = "Forge native ray operand vector primitives"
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
    private data class Edit(val offset: Int, val change: Change)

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
                    if (!read.isSuccessful || u == null) errors += "Unparsed Java prevents safe native ray vector source inventory: $p"
                    else sources += UnitSource(p, text, u, preimage)
                }
            }
        } catch (failure: Exception) { return PassResult(name, emptyList(), errors = listOf("Could not inventory ray vector operands: ${failure.message}")) }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors = errors)
        if (sources.any { s ->
                s.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in observedTypes } ||
                    s.unit.findAll(TypeParameter::class.java).any { it.nameAsString in observedTypes } ||
                    s.unit.findAll(MethodDeclaration::class.java).any { it.nameAsString in setOf("getLook","rayTraceBlocks") } ||
                    s.unit.findAll(StringLiteralExpr::class.java).any { it.asString() in setOf(oldVec,newVec,"Vec3","Vec3d") }
            }) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        for (src in sources) {
            val u = src.unit
            val imported = exactImport(u,oldVec) ?: continue
            if (u.imports.any { it.isStatic || it.isAsterisk || it.name.identifier == "Vec3d" } ||
                u.findAll(VariableDeclarator::class.java).any { it.nameAsString in observedTypes } ||
                u.findAll(Parameter::class.java).any { it.nameAsString in observedTypes }) continue
            val all = u.findAll(SimpleName::class.java).filter { it.identifier == "Vec3" }
            val matches = u.findAll(MethodCallExpr::class.java).mapNotNull { bind(u,it) }
            if (matches.isEmpty()) continue
            val tokens = matches.flatMap { it.types }
            if (tokens.size != all.size || all.any { a -> tokens.none { it === a } }) continue
            val edits = mutableListOf<Edit>()
            fun plan(node: Node,before:String,after:String): Boolean {
                val range = node.range.orElse(null) ?: return false
                val at = src.at(range,before) ?: return false
                edits += Edit(at,Change(src.path,range.begin.line,
                    "Relocate the proved native ray operand vector primitive only",
                    before,after,Confidence.HIGH,rule))
                return true
            }
            if (!plan(imported.name,oldVec,newVec) || tokens.any { !plan(it,"Vec3","Vec3d") } ||
                matches.flatMap { it.fields }.any { !plan(it,it.identifier,it.identifier.substring(0,1)) }) continue
            if (write) try {
                var out = src.text
                for ((at,c) in edits.sortedByDescending { it.offset }) out = out.replaceRange(at,at+c.before.length,c.after)
                if (!parser.parse(out).isSuccessful) {
                    errors += "Rewritten native vector operands did not parse: ${src.path}"
                    continue
                }
                Forge189SourcePreimage.replace(src.preimage,out)
            } catch (failure: Exception) {
                errors += "Could not update native vector operands ${src.path}: ${failure.message}"
                continue
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors)
    }

    private data class Bound(val types: List<SimpleName>,val fields: List<SimpleName>)
    internal fun hasExactTargetOperands(u: CompilationUnit, trace: MethodCallExpr): Boolean =
        exactImport(u, newVec) != null && bind(u, trace, true) != null

    private fun bind(u:CompilationUnit, trace:MethodCallExpr, converted: Boolean = false): Bound? {
        if (trace.nameAsString!="rayTraceBlocks" || trace.typeArguments.isPresent || trace.arguments.size!=5 ||
            trace.arguments.drop(2).map { (it as? BooleanLiteralExpr)?.value } != listOf(false,false,true)) return null
        val method=trace.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val hit=trace.parentNode.orElse(null) as? VariableDeclarator ?: return null
        val hitDecl=hit.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val hitStmt=hitDecl.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val block=hitStmt.parentNode.orElse(null) as? BlockStmt ?: return null
        if (!direct(hit,method) || !Forge189TypedCallbackScope.bindsNativeFormal(u,method,trace.scope.orElse(null),nativeWorld))
            return null
        fun declaration(expr:Node?): VariableDeclarator? {
            val name=(expr as? NameExpr)?.nameAsString ?: return null
            if (method.parameters.any { it.nameAsString==name }) return null
            val d=method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString==name } ?: return null
            val stmt=d.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt ?: return null
            val at = expr?.range?.orElse(null)?.begin ?: return null
            val introduced = d.range.orElse(null)?.end ?: return null
            if (!introduced.isBefore(at) || d.parentNode.orElse(null) !is VariableDeclarationExpr || stmt.parentNode.orElse(null) !== block ||
                block.statements.indexOf(stmt) !in 0 until block.statements.indexOf(hitStmt)) return null
            return d
        }
        fun typeOf(v:VariableDeclarator):ClassOrInterfaceType? =
            (v.type as? ClassOrInterfaceType)?.takeIf { plainVector(it, converted) }
        fun usedOnly(v:VariableDeclarator,vararg uses:Node):Boolean {
            val actual=method.findAll(NameExpr::class.java).filter { it.nameAsString==v.nameAsString }
            return actual.size==uses.size && actual.all { found -> uses.any { it===found } }
        }
        val start=declaration(trace.arguments[0]) ?: return null
        val end=declaration(trace.arguments[1]) ?: return null
        val endInit=end.initializer.orElse(null) as? MethodCallExpr ?: return null
        val startInit=start.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        if (!plainVector(startInit.type, converted) || startInit.scope.isPresent || startInit.typeArguments.isPresent ||
            startInit.anonymousClassBody.isPresent || startInit.arguments.size!=3 ||
            endInit.nameAsString!="addVector" || endInit.arguments.size!=3 || endInit.typeArguments.isPresent ||
            declaration(endInit.scope.orElse(null)) !== start || !usedOnly(start,trace.arguments[0],endInit.scope.get()) ||
            !usedOnly(end,trace.arguments[1])) return null
        val fields=mutableListOf<FieldAccessExpr>()
        var factor: String?=null
        for ((idx,component) in (if (converted) listOf("x","y","z") else listOf("xCoord","yCoord","zCoord")).withIndex()) {
            val mul=endInit.arguments[idx] as? BinaryExpr ?: return null
            val field=mul.left as? FieldAccessExpr ?: return null
            if (mul.operator!=BinaryExpr.Operator.MULTIPLY || field.nameAsString!=component) return null
            val rhs=mul.right
            if (rhs !is NameExpr && rhs !is IntegerLiteralExpr) return null
            if (factor!=null && factor!=rhs.toString()) return null
            factor=rhs.toString()
            if (rhs is NameExpr) {
                val td=declaration(rhs)?.type ?: method.parameters.singleOrNull { it.nameAsString==rhs.nameAsString }?.type
                if ((td as? PrimitiveType)?.type !in setOf(PrimitiveType.Primitive.INT,PrimitiveType.Primitive.DOUBLE)) return null
            }
            fields+=field
        }
        val look=declaration(fields.first().scope) ?: return null
        if (fields.any { declaration(it.scope) !== look } || !usedOnly(look,*fields.map { it.scope }.toTypedArray())) return null
        val lookInit=look.initializer.orElse(null) as? MethodCallExpr ?: return null
        val until=lookInit.arguments.singleOrNull() as? DoubleLiteralExpr ?: return null
        if (until.value.lowercase() !in setOf("1.0f","1f") || lookInit.nameAsString!="getLook" || lookInit.typeArguments.isPresent ||
            !Forge189TypedCallbackScope.bindsNativeFormal(u,method,lookInit.scope.orElse(null),nativePlayer)) return null
        val player=(lookInit.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        fun component(node:Node,name:String):Boolean {
            val f=node as? FieldAccessExpr ?: return false
            return f.nameAsString==name && (f.scope as? NameExpr)?.nameAsString==player
        }
        val y=startInit.arguments[1] as? BinaryExpr ?: return null
        val yRight=y.right
        if (yRight is CastExpr && (yRight.type as? PrimitiveType)?.type!=PrimitiveType.Primitive.DOUBLE) return null
        val eye=(if (yRight is CastExpr) yRight.expression else yRight) as? MethodCallExpr ?: return null
        if (!component(startInit.arguments[0],"posX") || !component(startInit.arguments[2],"posZ") ||
            y.operator!=BinaryExpr.Operator.PLUS || !component(y.left,"posY") || eye.nameAsString!="getEyeHeight" ||
            eye.arguments.isNotEmpty() || eye.typeArguments.isPresent || (eye.scope.orElse(null) as? NameExpr)?.nameAsString!=player) return null
        val types=listOf(typeOf(start)?.name ?: return null,typeOf(look)?.name ?: return null,
            typeOf(end)?.name ?: return null,startInit.type.name)
        return Bound(types,fields.map { it.name })
    }
    private fun plainVector(t:ClassOrInterfaceType, converted: Boolean)=t.nameAsString==(if (converted) "Vec3d" else "Vec3") && !t.scope.isPresent &&
        !t.typeArguments.isPresent && t.annotations.isEmpty()
    private fun exactImport(u:CompilationUnit,fq:String):ImportDeclaration? =
        u.imports.filter { it.name.identifier==fq.substringAfterLast('.') }.singleOrNull()?.takeIf { it.nameAsString==fq }
    private fun direct(node:Node,method:MethodDeclaration)=
        generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it!==method }
            .none { it is TypeDeclaration<*> || it is com.github.javaparser.ast.expr.LambdaExpr ||
                (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }
    private companion object {
        const val oldVec="net.minecraft.util.Vec3"
        const val newVec="net.minecraft.util.math.Vec3d"
        const val nativeWorld="net.minecraft.world.World"
        const val nativePlayer="net.minecraft.entity.player.EntityPlayer"
        const val rule="forge189-native-vector-operands-only"
        val ignored=setOf(".git",".gradle","build")
        val observedTypes=setOf("Vec3","Vec3d","World","EntityPlayer")
    }
}
