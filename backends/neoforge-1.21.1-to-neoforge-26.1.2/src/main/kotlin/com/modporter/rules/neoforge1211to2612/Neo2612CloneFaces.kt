// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import java.nio.file.Path
import java.util.IdentityHashMap

/** Binds reads of the old pick packet's block face to a negotiated, scoped extension of the target pick operation. */
internal class Neo2612CloneFaces(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val owners = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val pkg get() = "com.modporter.generated.$modId.v2612.block"

    fun bind(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration, reads: List<NameExpr>, localName: String): () -> Unit {
        val predicates = mutableListOf<InstanceOfExpr>()
        val getters = mutableListOf<MethodCallExpr>()
        for (read in reads) {
            when (val parent = read.parentNode.orElse(null)) {
                is InstanceOfExpr -> {
                    require(parent.expression === read && parent.pattern.isEmpty && blockHit(parent.type.resolve().describe())) { unsupported(method) }
                    predicates += parent
                }
                is CastExpr -> {
                    require(parent.expression === read && blockHit(parent.type.resolve().describe())) { unsupported(method) }
                    var cast: Expression = parent
                    while (cast.parentNode.orElse(null) is EnclosedExpr) cast = cast.parentNode.orElseThrow() as EnclosedExpr
                    val call = cast.parentNode.orElse(null) as? MethodCallExpr
                    require(call != null && call.scope.orElse(null) === cast && call.nameAsString == "getDirection" && call.arguments.isEmpty() &&
                        runCatching { blockHit(call.resolve().declaringType().qualifiedName) }.getOrDefault(false)) { unsupported(method) }
                    getters += call
                }
                else -> throw IllegalArgumentException(unsupported(method))
            }
        }
        require(predicates.isNotEmpty() && getters.isNotEmpty() && getters.all { getter ->
            generateSequence(getter.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .takeWhile { it !== method }.filterIsInstance<com.github.javaparser.ast.stmt.IfStmt>()
                .any { branch -> predicates.any { it === branch.condition } && branch.thenStmt.isAncestorOf(getter) }
        }) { unsupported(method) }
        attach(owner)
        val level = method.getParameter(2).nameAsString
        val pos = method.getParameter(3).nameAsString
        val player = method.getParameter(4).nameAsString
        return {
            predicates.forEach { it.replace(BinaryExpr(NameExpr(localName), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS)) }
            getters.forEach { it.replace(NameExpr(localName)) }
            method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement(
                "net.minecraft.core.Direction $localName = $pkg.LegacyPickFace.face($level, $pos, $player);"))
        }
    }

    fun attach(owner: ClassOrInterfaceDeclaration) {
        val unit = owner.findCompilationUnit().orElseThrow()
        if (owners.isEmpty()) mixins.register(project, Neo2612GeneratedMixins.Mixin(
            name = "LegacyPickFaceClientMixin",
            source = template("LegacyPickFaceClientMixin").replace("@SUPPORT@", pkg),
            target = "net.minecraft.client.Minecraft",
            targetSource = "net/minecraft/client/Minecraft.java",
            targetSourceSha256 = "a4fe3103cebcc922747eca227b8d0118103b4a6fb721b5e7e271e92f1726b231",
            side = Neo2612GeneratedMixins.Side.CLIENT,
            family = "legacy block pick face"
        ))
        val classes = owners.getOrPut(unit) { mutableListOf() }
        if (classes.none { it === owner }) classes += owner
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = owners[unit].orEmpty().map { owner ->
        { owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyPickFace.UsesFace")); Unit }
    }

    fun printed(unit: CompilationUnit, text: String): String = owners[unit].orEmpty().fold(text) { current, owner ->
        Neo2612PrintedSource.classHeader(owner, current)
    }

    fun isUsed(): Boolean = owners.isNotEmpty()

    fun generated(): Map<Path, String> = if (!isUsed()) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyPickFace.java") to
            template("LegacyPickFace").replace("@PACKAGE@", pkg).replace("@MODID@", modId)
    )

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    private fun unsupported(method: MethodDeclaration): String =
        "Player-sensitive clone transport cannot reconstruct the removed HitResult outside a guarded block-face read: ${method.declarationAsString}"

    private fun blockHit(type: String): Boolean = type == "net.minecraft.world.phys.BlockHitResult"
}
