package com.modporter.rules.neoforge1211toforge1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Lowers statically proven `DataComponents.TOOL` `new Tool(List.of(...), defaultSpeed, damagePerBlock)`
 * item constructor attachments into Forge 1.20.1 `Item` overrides:
 * - `getDestroySpeed(ItemStack, BlockState)`
 * - `isCorrectToolForDrops(BlockState)` (when any rule sets `correctForDrops` literal)
 * - `mineBlock(ItemStack, Level, BlockState, BlockPos, LivingEntity)` (when `damagePerBlock > 0`)
 *
 * Unproven, dynamic, or escaping `DataComponents.TOOL` usages are left untouched so
 * [Neo1211ToForge1201ApiPass] rejects them loudly.
 */
internal class Neo1211BackportToolComponent(
    private val symbols: Neo1211SourceClasspath
) : Pass {
    override val name = "Backport proven DataComponents.TOOL to Forge 1.20.1 Item overrides"
    override val order = 3
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")

    private data class ToolRuleSpec(
        val blockTagExpr: String,
        val speedExpr: String?,
        val correctForDrops: Boolean?
    )

    private data class ToolSpec(
        val rules: List<ToolRuleSpec>,
        val defaultSpeedExpr: String,
        val damagePerBlock: Int
    )

    override fun analyze(projectDir: Path): PassResult = process(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, apply = true)

    private fun process(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(symbols.parserConfiguration())
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        Files.walk(project).use { stream ->
            stream.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "java" }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val srcIdx = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (srcIdx == null || parts.take(srcIdx).any { it in excluded }) return@forEach
                val before = file.readText()
                if ("DataComponents" !in before || "TOOL" !in before) return@forEach
                try {
                    val after = rewriteUnit(before, parser)
                    if (after != null && after != before) {
                        if (apply) file.writeText(after)
                        changes += Change(
                            file, 1,
                            "Lower proven DataComponents.TOOL to Forge 1.20.1 Item overrides",
                            before, after, Confidence.HIGH, "backport-data-component-tool-1201"
                        )
                    }
                } catch (e: IllegalArgumentException) {
                    errors += "${project.relativize(file)}: ${e.message}"
                }
            }
        }
        return PassResult(name, changes, errors)
    }

    private fun rewriteUnit(source: String, parser: JavaParser): String? {
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return null
        val unit = parsed.result.orElseThrow()

        val hasDc = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.core.component.DataComponents" } ||
            "net.minecraft.core.component.DataComponents" in source
        if (!hasDc) return null

        val hasToolImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.item.component.Tool" }
        val hasBlockStateImport = unit.imports.any {
            !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.level.block.state.BlockState"
        } && unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).none { it.nameAsString == "BlockState" } &&
            unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).none { it.nameAsString == "BlockState" }
        val blockStateType = if (hasBlockStateImport) "BlockState" else "net.minecraft.world.level.block.state.BlockState"
        val toolCalls = unit.findAll(MethodCallExpr::class.java).filter { c ->
            c.nameAsString == "component" && c.arguments.size == 2 &&
                c.getArgument(0).toString().let { it == "DataComponents.TOOL" || it == "net.minecraft.core.component.DataComponents.TOOL" }
        }
        if (toolCalls.isEmpty()) return null

        val starts = computeLineStarts(source)
        fun bounds(node: Node): Pair<Int, Int> {
            val r = node.range.orElseThrow()
            return (starts[r.begin.line - 1] + r.begin.column - 1) to
                (starts[r.end.line - 1] + r.end.column)
        }

        // Only rewrite when EVERY DataComponents.TOOL call in this file is inside an Item subclass constructor super(...) call
        // with a statically proven Tool spec.
        data class Edit(val start: Int, val before: String, val after: String)
        val edits = mutableListOf<Edit>()
        val removedFactories = mutableSetOf<MethodDeclaration>()
        val modifiedClasses = linkedMapOf<ClassOrInterfaceDeclaration, ToolSpec>()

        for (call in toolCalls) {
            val superStmt = call.findAncestor(ExplicitConstructorInvocationStmt::class.java).orElse(null)
                ?.takeIf { !it.isThis } ?: return null
            val cls = superStmt.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
            val extendsItem = cls.extendedTypes.any { t ->
                t.nameWithScope == "Item" || t.nameWithScope == "net.minecraft.world.item.Item" ||
                    t.nameWithScope in setOf("TieredItem", "DiggerItem", "PickaxeItem", "AxeItem", "ShovelItem", "HoeItem", "SwordItem")
            }
            if (!extendsItem) return null
            // Refuse if the class already defines conflicting overrides.
            if (cls.getMethodsByName("getDestroySpeed").isNotEmpty() ||
                cls.getMethodsByName("isCorrectToolForDrops").isNotEmpty() ||
                cls.getMethodsByName("mineBlock").isNotEmpty()
            ) {
                return null
            }

            val arg1 = call.getArgument(1)
            val factoryMethod: MethodDeclaration? = when {
                arg1.isMethodCallExpr -> {
                    val mc = arg1.asMethodCallExpr()
                    if (mc.scope.isPresent || mc.arguments.isNotEmpty()) return null
                    val m = cls.getMethodsByName(mc.nameAsString).singleOrNull { it.isStatic && it.parameters.isEmpty() }
                        ?: return null
                    val body = m.body.orElse(null) ?: return null
                    if (body.statements.size != 1 || body.getStatement(0) !is ReturnStmt) return null
                    m
                }
                arg1.isObjectCreationExpr -> null
                else -> return null
            }

            val toolExpr = if (factoryMethod != null) {
                (factoryMethod.body.orElseThrow().getStatement(0) as ReturnStmt).expression.orElse(null)
                    ?: return null
            } else {
                arg1
            }

            val spec = parseToolSpec(toolExpr, hasToolImport) ?: return null
            val prev = modifiedClasses[cls]
            if (prev != null && prev != spec) return null
            modifiedClasses[cls] = spec

            // Remove `.component(DataComponents.TOOL, ...)` keeping the scope expression intact.
            val scope = call.scope.orElse(null) ?: return null
            val (_, scopeEnd) = bounds(scope)
            val (_, callEnd) = bounds(call)
            edits += Edit(scopeEnd, source.substring(scopeEnd, callEnd), "")

            if (factoryMethod != null) {
                // Only remove the factory if it is never referenced anywhere else in the compilation unit.
                val fName = factoryMethod.nameAsString
                val refCount = unit.findAll(MethodCallExpr::class.java).count { it.nameAsString == fName }
                val methRefCount = unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)
                    .count { it.identifier == fName }
                if (refCount == 1 && methRefCount == 0) {
                    removedFactories += factoryMethod
                }
            }
        }

        // Remove unreferenced factory methods.
        for (fm in removedFactories) {
            var (fs, fe) = bounds(fm)
            while (fs > 0 && (source[fs - 1] == ' ' || source[fs - 1] == '\t')) fs--
            while (fe < source.length && (source[fe] == '\r' || source[fe] == '\n')) fe++
            edits += Edit(fs, source.substring(fs, fe), "")
        }

        // Inject Forge 1.20.1 Item overrides into each modified class.
        for ((cls, spec) in modifiedClasses) {
            val closePos = cls.range.orElseThrow().end
            val insertAt = starts[closePos.line - 1] + closePos.column - 1
            val overrideText = buildOverrides(spec, blockStateType)
            edits += Edit(insertAt, "", overrideText)
        }

        // Remove `import net.minecraft.world.item.component.Tool;` if no other reference remains.
        val projectedCheck = StringBuilder(source)
        var guardEnd = source.length
        for (e in edits.sortedByDescending { it.start }) {
            val end = e.start + e.before.length
            require(e.start >= 0 && end <= guardEnd) { "Overlapping DataComponents.TOOL edit at ${e.start}" }
            projectedCheck.replace(e.start, end, e.after)
            guardEnd = e.start
        }
        val intermediate = projectedCheck.toString()
        val hasRemainingTool = Regex("""(?<![A-Za-z0-9_$])Tool(?![A-Za-z0-9_$])""")
            .containsMatchIn(intermediate.replace(Regex("""(?m)^import\s+net\.minecraft\.world\.item\.component\.Tool;\r?\n?"""), ""))
        val hasRemainingDc = Regex("""(?<![A-Za-z0-9_$])DataComponents(?![A-Za-z0-9_$])""")
            .containsMatchIn(intermediate.replace(Regex("""(?m)^import\s+net\.minecraft\.core\.component\.DataComponents;\r?\n?"""), ""))

        var result = intermediate
        if (!hasRemainingTool) {
            result = result.replace(Regex("""(?m)^import\s+net\.minecraft\.world\.item\.component\.Tool;\r?\n?"""), "")
        }
        if (!hasRemainingDc) {
            result = result.replace(Regex("""(?m)^import\s+net\.minecraft\.core\.component\.DataComponents;\r?\n?"""), "")
        }
        return result
    }

    private fun parseToolSpec(expr: Expression, hasToolImport: Boolean): ToolSpec? {
        val ctor = expr as? ObjectCreationExpr ?: return null
        if (ctor.anonymousClassBody.isPresent || ctor.arguments.size != 3) return null
        val tn = ctor.type.nameWithScope
        if (tn != "net.minecraft.world.item.component.Tool" && !(hasToolImport && tn == "Tool")) return null

        val rulesArg = ctor.getArgument(0) as? MethodCallExpr ?: return null
        val rulesScope = rulesArg.scope.orElse(null)?.toString() ?: return null
        if (rulesScope != "List" && rulesScope != "java.util.List" && rulesScope != "Collections" && rulesScope != "java.util.Collections") {
            return null
        }
        if (rulesArg.nameAsString !in setOf("of", "emptyList")) return null

        val rules = mutableListOf<ToolRuleSpec>()
        for (ruleExpr in rulesArg.arguments) {
            val rc = ruleExpr as? MethodCallExpr ?: return null
            val rScope = rc.scope.orElse(null)?.toString() ?: return null
            if (rScope != "Tool.Rule" && rScope != "net.minecraft.world.item.component.Tool.Rule") return null
            when (rc.nameAsString) {
                "minesAndDrops" -> {
                    if (rc.arguments.size != 2) return null
                    rules += ToolRuleSpec(rc.getArgument(0).toString(), rc.getArgument(1).toString(), true)
                }
                "deniesDrops" -> {
                    if (rc.arguments.size != 1) return null
                    rules += ToolRuleSpec(rc.getArgument(0).toString(), null, false)
                }
                "overrideSpeed" -> {
                    if (rc.arguments.size != 2) return null
                    rules += ToolRuleSpec(rc.getArgument(0).toString(), rc.getArgument(1).toString(), null)
                }
                else -> return null
            }
        }

        val speedExpr = ctor.getArgument(1).toString()
        val dmgArg = ctor.getArgument(2)
        if (!dmgArg.isIntegerLiteralExpr) return null
        val dmg = dmgArg.asIntegerLiteralExpr().asNumber().toInt()
        if (dmg < 0) return null
        return ToolSpec(rules, speedExpr, dmg)
    }

    private fun buildOverrides(spec: ToolSpec, blockStateType: String): String = buildString {
        append("\n    @Override\n")
        append("    public float getDestroySpeed(net.minecraft.world.item.ItemStack stack, $blockStateType state) {\n")
        for (rule in spec.rules) {
            if (rule.speedExpr != null) {
                append("        if (state.is(${rule.blockTagExpr})) return ${rule.speedExpr};\n")
            }
        }
        append("        return ${spec.defaultSpeedExpr};\n")
        append("    }\n")

        if (spec.rules.any { it.correctForDrops != null }) {
            append("\n    @Override\n")
            append("    public boolean isCorrectToolForDrops($blockStateType state) {\n")
            for (rule in spec.rules) {
                if (rule.correctForDrops != null) {
                    append("        if (state.is(${rule.blockTagExpr})) return ${rule.correctForDrops};\n")
                }
            }
            append("        return false;\n")
            append("    }\n")
        }

        if (spec.damagePerBlock > 0) {
            append("\n    @Override\n")
            append("    public boolean mineBlock(net.minecraft.world.item.ItemStack stack, net.minecraft.world.level.Level level, $blockStateType state, net.minecraft.core.BlockPos pos, net.minecraft.world.entity.LivingEntity entity) {\n")
            append("        if (!level.isClientSide && state.getDestroySpeed(level, pos) != 0.0F) {\n")
            append("            stack.hurtAndBreak(${spec.damagePerBlock}, entity, modporterBreakEntity -> modporterBreakEntity.broadcastBreakEvent(net.minecraft.world.entity.EquipmentSlot.MAINHAND));\n")
            append("        }\n")
            append("        return true;\n")
            append("    }\n")
        }
    }

    private fun computeLineStarts(text: String): List<Int> {
        val starts = mutableListOf(0)
        for (i in text.indices) {
            if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) starts += i + 1
        }
        return starts
    }
}
