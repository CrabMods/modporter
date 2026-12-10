package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Adapts only exact native ancestry, restoring old override-first and hoe-fallback behavior. */
internal class ForgeLegacyToolHook : Pass {
    override val name = "Forge legacy tool-action context hook"
    override val order = 25
    private val replacement = "com.modporter.compat.forge1192.LegacyToolHooks"
    private val methodName = "getToolModifiedState"
    private val parameterTypes = linkedMapOf(
        "BlockState" to "net.minecraft.world.level.block.state.BlockState",
        "Level" to "net.minecraft.world.level.Level",
        "BlockPos" to "net.minecraft.core.BlockPos",
        "Player" to "net.minecraft.world.entity.player.Player",
        "ItemStack" to "net.minecraft.world.item.ItemStack",
        "ToolAction" to "net.minecraftforge.common.ToolAction",
    )
    private val nativeParent = "net.minecraft.world.level.block.RotatedPillarBlock"
    private data class Edit(val start: Int, val end: Int, val value: String)
    private data class Plan(val file: Path, val text: String, val changes: List<Change>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val root = roots.last()
        if (roots.any(Files::isSymbolicLink)) return unmodified("Java source root is linked")
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val helper = root.resolve(replacement.replace('.', '/') + ".java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val plans = mutableListOf<Plan>()
        Files.walk(root).use { files ->
            for (file in files.sorted().toList()) {
                if (file == helper || !file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (nativeParent !in text || methodName !in text || Regex("\\r(?!\\n)").containsMatchIn(text)) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                val known = parameterTypes.values + nativeParent
                val simple = known.map { it.substringAfterLast('.') }.toSet() + setOf("Override", "SuppressWarnings", "com", "net")
                val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                if (typeNames.any { it in simple } || unit.imports.any { it.isStatic || it.isAsterisk ||
                        it.name.identifier in setOf("Override", "SuppressWarnings", "com", "net", "LegacyToolHooks") }) continue
                val imports = unit.imports.groupBy { it.name.identifier }
                if (unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "com" } ||
                    unit.findAll(Parameter::class.java).any { it.nameAsString == "com" }) continue
                if (known.any { imports[it.substringAfterLast('.')]?.singleOrNull()?.nameAsString != it }) continue
                val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
                if (owner.isInterface || owner.implementedTypes.isNotEmpty() || owner.typeParameters.isNotEmpty() ||
                    owner.extendedTypes.singleOrNull()?.nameWithScope != "RotatedPillarBlock" ||
                    owner.findAll(MethodReferenceExpr::class.java).any { it.identifier == methodName }) continue
                val method = owner.methods.singleOrNull { it.nameAsString == methodName } ?: continue
                if (!method.isPublic || method.isStatic || method.isSynchronized || method.typeAsString != "BlockState" ||
                    method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty() ||
                    method.parameters.map { it.typeAsString } != parameterTypes.keys.toList() ||
                    method.parameters.any { it.isVarArgs || !it.annotations.isEmpty() }) continue
                if (method.annotations.any { it.nameAsString !in setOf("SuppressWarnings", "Override", "Nullable") } ||
                    (method.annotations.any { it.nameAsString == "Nullable" } &&
                        (imports["Nullable"]?.singleOrNull()?.nameAsString != "javax.annotation.Nullable" || "Nullable" in typeNames)))
                    continue
                val annotation = method.annotations.singleOrNull { it.nameAsString == "Override" } as? MarkerAnnotationExpr ?: continue
                val body = method.body.orElse(null) ?: continue
                val tail = body.statements.lastOrNull() as? ReturnStmt ?: continue
                val base = tail.expression.orElse(null) as? MethodCallExpr ?: continue
                val access = base.scope.orElse(null) as? SuperExpr ?: continue
                val params = method.parameters.map { it.nameAsString }
                if (access.typeName.isPresent || base.nameAsString != methodName || base.typeArguments.isPresent ||
                    base.arguments.map { (it as? NameExpr)?.nameAsString } != params ||
                    body.findAll(MethodCallExpr::class.java).count { it.nameAsString == methodName } != 1) continue

                fun line(p: Int): Int {
                    var start = 0
                    repeat(p - 1) { start = text.indexOf('\n', start) + 1 }
                    return start
                }
                fun edit(node: Node, replacement: String): Edit? {
                    val span = node.range.orElseThrow()
                    val begin = line(span.begin.line) + span.begin.column - 1
                    val end = line(span.end.line) + span.end.column
                    val previous = text.substring(begin, end)
                    if ("/*" in previous || "//" in previous) return null
                    return Edit(begin, end, replacement)
                }
                val beginning = method.begin.orElseThrow()
                val start = line(beginning.line)
                val indent = text.substring(start, start + beginning.column - 1)
                if (indent.any { it != ' ' && it != '\t' }) continue
                val eol = if ("\r\n" in text) "\r\n" else "\n"
                val modern = listOf(
                    "@Override",
                    "public BlockState $methodName(BlockState state, net.minecraft.world.item.context.UseOnContext context, ToolAction action, boolean simulate) {",
                    "  return $replacement.invoke(state, context, action, simulate, this::$methodName);",
                    "}",
                    "",
                ).joinToString(eol) { if (it.isEmpty()) "" else indent + it } + eol
                val tokenRemoval = edit(annotation, "") ?: continue
                val annotationLine = line(annotation.begin.orElseThrow().line)
                val following = text.indexOf('\n', tokenRemoval.end)
                val removeAnnotation = if (following >= 0 &&
                    text.substring(annotationLine, following).trim() == "@Override") {
                    Edit(annotationLine, following + 1, "")
                } else tokenRemoval
                val replaced = edit(base, "$replacement.defaultAction(${params[0]}, ${params[4]}, ${params[5]})") ?: continue
                val plan = listOf(Edit(start, start, modern), removeAnnotation, replaced)
                val after = plan.sortedWith(compareByDescending<Edit> { it.start }.thenByDescending { it.end }).fold(text) { before, edit ->
                    before.replaceRange(edit.start, edit.end, edit.value)
                }
                plans += Plan(file, after, listOf(
                    Change(file, beginning.line, "Bridge the new context to the original virtual override",
                        methodName, "$methodName with old context and fallback", Confidence.MEDIUM, "forge-legacy-tool-action-context"),
                    Change(file, base.begin.orElseThrow().line, "Retain the old superclass action before the hoe fallback",
                        "super.$methodName", "$replacement.defaultAction", Confidence.MEDIUM, "forge-legacy-tool-default-action"),
                ))
            }
        }
        if (plans.isEmpty()) return PassResult(name, emptyList())
        if (root.relativize(helper).toList().runningFold(root) { path, name -> path.resolve(name) }.any(Files::isSymbolicLink))
            return unmodified("Tool compatibility path is linked")
        val exists = Files.exists(helper, NOFOLLOW_LINKS)
        if (exists && (!Files.isRegularFile(helper, NOFOLLOW_LINKS) || Files.readString(helper) != source))
            return unmodified("Tool compatibility source is already occupied")
        if (apply) {
            if (!exists) {
                Files.createDirectories(helper.parent)
                Files.writeString(helper, source)
            }
            for (plan in plans) Files.writeString(plan.file, plan.text)
        }
        val generated = if (exists) emptyList() else listOf(Change(helper, 1, "Generate exact old tool-action phases",
            "", replacement, Confidence.MEDIUM, "forge-legacy-tool-context-source"))
        return PassResult(name, plans.flatMap(Plan::changes) + generated)
    }

    private fun unmodified(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    private val source = """
        package com.modporter.compat.forge1192;

        import net.minecraft.core.BlockPos;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.item.AxeItem;
        import net.minecraft.world.item.HoneycombItem;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.Items;
        import net.minecraft.world.item.ShovelItem;
        import net.minecraft.world.item.context.UseOnContext;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.Blocks;
        import net.minecraft.world.level.block.WeatheringCopper;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraftforge.common.ToolAction;
        import net.minecraftforge.common.ToolActions;

        public final class LegacyToolHooks {
            private LegacyToolHooks() {}

            @FunctionalInterface
            public interface OriginalHook {
                BlockState apply(BlockState state, Level level, BlockPos pos, Player player, ItemStack stack, ToolAction action);
            }

            public static BlockState invoke(BlockState state, UseOnContext context, ToolAction action,
                                            boolean simulate, OriginalHook original) {
                BlockState result = original.apply(state, context.getLevel(), context.getClickedPos(),
                                                   context.getPlayer(), context.getItemInHand(), action);
                if (result != null || action != ToolActions.HOE_TILL ||
                    !context.getItemInHand().canPerformAction(ToolActions.HOE_TILL)) return result;
                Block block = state.getBlock();
                if (block == Blocks.ROOTED_DIRT) {
                    if (!simulate && !context.getLevel().isClientSide) {
                        Block.popResourceFromFace(context.getLevel(), context.getClickedPos(), context.getClickedFace(),
                                                  new ItemStack(Items.HANGING_ROOTS));
                    }
                    return Blocks.DIRT.defaultBlockState();
                }
                boolean tillable = block == Blocks.GRASS_BLOCK || block == Blocks.DIRT_PATH ||
                                   block == Blocks.DIRT || block == Blocks.COARSE_DIRT;
                if (tillable && context.getLevel().getBlockState(context.getClickedPos().above()).isAir()) {
                    return (block == Blocks.COARSE_DIRT ? Blocks.DIRT : Blocks.FARMLAND).defaultBlockState();
                }
                return null;
            }

            public static BlockState defaultAction(BlockState state, ItemStack stack, ToolAction action) {
                if (!stack.canPerformAction(action)) return null;
                if (action == ToolActions.AXE_STRIP) return AxeItem.getAxeStrippingState(state);
                if (action == ToolActions.AXE_SCRAPE) return WeatheringCopper.getPrevious(state).orElse(null);
                if (action == ToolActions.AXE_WAX_OFF) {
                    Block uncoated = HoneycombItem.WAX_OFF_BY_BLOCK.get().get(state.getBlock());
                    return uncoated == null ? null : uncoated.withPropertiesOf(state);
                }
                if (action == ToolActions.SHOVEL_FLATTEN) return ShovelItem.getShovelPathingState(state);
                return null;
            }
        }
    """.trimIndent() + "\n"
}
