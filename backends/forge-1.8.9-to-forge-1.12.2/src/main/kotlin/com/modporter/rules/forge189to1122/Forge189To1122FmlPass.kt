package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.VoidType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** Final FML normalization pass: updates @Mod version ranges and wraps non-void @SubscribeEvent handlers. */
internal class Forge189To1122FmlPass : ProjectScopedPass {
    override val name = "Forge 1.8.9 -> 1.12.2 FML metadata & event bridge"
    override val order = 120

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val writes = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))

        for (file in Forge189JavaLayout.javaFiles(project)) {
            val source = Files.readString(file)
            if ("@Mod" !in source && "@SubscribeEvent" !in source) continue
            val parsed = parser.parse(source)
            val cu = parsed.result.orElse(null) ?: continue
            val rightShift = cu.findAll(BinaryExpr::class.java).any {
                it.operator == BinaryExpr.Operator.SIGNED_RIGHT_SHIFT || it.operator == BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT
            }
            if (!rightShift) LexicalPreservingPrinter.setup(cu)
            val relative = project.relativize(file)
            var modified = false

            // 1. @Mod(acceptedMinecraftVersions) pinned strictly to 1.8.9 -> update to [1.12.2]
            for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                if (ann.nameAsString !in setOf("Mod", "net.minecraftforge.fml.common.Mod")) continue
                val pair = ann.pairs.firstOrNull { it.nameAsString == "acceptedMinecraftVersions" }
                val lit = pair?.value as? StringLiteralExpr
                if (lit != null && "1.8.9" in lit.asString() && "1.12.2" !in lit.asString()) {
                    val prev = lit.asString()
                    lit.replace(StringLiteralExpr("[1.12.2]"))
                    changes += Change(relative, ann.begin.map { it.line }.orElse(1),
                        "Update @Mod acceptedMinecraftVersions to [1.12.2]", prev, "[1.12.2]", Confidence.HIGH, "forge189-1122-mod-mcversion")
                    modified = true
                }
            }

            // 2. Non-void @SubscribeEvent handlers fail FML validation; keep original method and delegate via void wrapper
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (method in cls.methods.toList()) {
                    val subAnn = method.annotations.firstOrNull {
                        it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent")
                    } ?: continue
                    if (method.type.isVoidType || method.parameters.size != 1) continue
                    val wrapperName = "${method.nameAsString}__modporterEvent"
                    if (cls.methods.any { it.nameAsString == wrapperName }) continue
                    val annCopy = subAnn.clone()
                    subAnn.remove()
                    val wrapper = MethodDeclaration()
                    wrapper.setPublic(true)
                    wrapper.setStatic(method.isStatic)
                    wrapper.setType(VoidType())
                    wrapper.setName(wrapperName)
                    wrapper.addAnnotation(annCopy)
                    val p = method.getParameter(0)
                    wrapper.addParameter(p.type.clone(), p.nameAsString)
                    val delegateCall = MethodCallExpr(null, method.nameAsString, NodeList<Expression>(NameExpr(p.nameAsString)))
                    wrapper.setBody(BlockStmt(NodeList(ExpressionStmt(delegateCall))))
                    cls.addMember(wrapper)
                    changes += Change(relative, method.begin.map { it.line }.orElse(1),
                        "Wrap non-void @SubscribeEvent method in void bridge", method.declarationAsString, wrapper.declarationAsString,
                        Confidence.HIGH, "forge189-1122-subscribe-void")
                    modified = true
                }
            }

            if (modified) {
                val after = if (cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) {
                    runCatching { LexicalPreservingPrinter.print(cu) }.getOrElse { cu.toString() }
                } else cu.toString()
                if (after != source) writes[file] = after
            }
        }
        if (apply) writes.forEach { (file, text) -> Files.writeString(file, text, StandardCharsets.UTF_8) }
        return PassResult(name, changes)
    }
}
