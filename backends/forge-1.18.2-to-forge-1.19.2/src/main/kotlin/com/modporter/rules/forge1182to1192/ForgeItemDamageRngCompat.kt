package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The no-player ItemStack damage path keeps the caller's Java Random and its current state. */
internal class ForgeItemDamageRngCompat : Pass {
    override val name = "Forge native durability caller RNG compatibility"
    override val order = 23
    private val shim = "com.modporter.compat.forge1192.LegacyItemDamage"
    private val item = "net.minecraft.world.item.ItemStack"
    private data class Edit(val from: Int, val end: Int, val before: String, val after: String, val line: Int)
    private data class Plan(val file: Path, val contents: String, val changes: List<Change>)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val roots = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = roots.last()
        if (roots.any(Files::isSymbolicLink)) return refuse("Java source root is linked")
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val helper = java.resolve(shim.replace('.', '/') + ".java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val plans = mutableListOf<Plan>()
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (file == helper || !file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (item !in text || "hurt" !in text || Regex("\\r(?!\\n)").containsMatchIn(text)) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful) continue
                val ast = parsed.result.orElseThrow()
                if (!ast.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == item } ||
                    ast.imports.any { it.isAsterisk || it.name.identifier in setOf("com", "LegacyItemDamage") } ||
                    ast.findAll(TypeDeclaration::class.java).any { it.nameAsString in setOf("ItemStack", "com") } ||
                    ast.findAll(TypeParameter::class.java).any { it.nameAsString in setOf("ItemStack", "com") } ||
                    ast.findAll(VariableDeclarator::class.java).any { it.nameAsString == "com" } ||
                    ast.findAll(Parameter::class.java).any { it.nameAsString == "com" }) continue

                fun offset(line: Int, column: Int): Int {
                    var start = 0
                    repeat(line - 1) { start = text.indexOf('\n', start) + 1 }
                    return start + column - 1
                }

                val edits = mutableListOf<Edit>()
                for (call in ast.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "hurt" || call.arguments.size != 3 || call.typeArguments.isPresent ||
                        !call.arguments[2].isNullLiteralExpr) continue
                    val receiver = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
                    val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    val body = method.body.orElse(null) ?: continue
                    val vars = body.findAll(VariableDeclarator::class.java).filter { it.nameAsString == receiver }
                    val parameters = method.parameters.filter { it.nameAsString == receiver }
                    if (body.findAll(Parameter::class.java).any { it.nameAsString == receiver }) continue
                    if (parameters.size == 1 && vars.isEmpty()) {
                        if (parameters.single().typeAsString != "ItemStack" || parameters.single().isVarArgs) continue
                    } else {
                        if (parameters.isNotEmpty() || vars.size != 1) continue
                        val selected = vars.single()
                        if (selected.typeAsString != "ItemStack") continue
                        val decl = selected.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
                        val stmt = decl.parentNode.orElse(null) as? ExpressionStmt ?: continue
                        val block = stmt.parentNode.orElse(null) as? BlockStmt ?: continue
                        if (!block.isAncestorOf(call) || !stmt.end.orElseThrow().isBefore(call.begin.orElseThrow())) continue
                    }
                    val begin = call.begin.orElseThrow()
                    val methodEnd = call.name.end.orElseThrow()
                    val from = offset(begin.line, begin.column)
                    val startScan = offset(methodEnd.line, methodEnd.column) + 1
                    var opening = startScan
                    while (opening < text.length && text[opening] in " \t\r\n") opening++
                    if (text.getOrNull(opening) != '(') continue
                    val before = text.substring(from, opening + 1)
                    if (!Regex(Regex.escape(receiver) + """[ \t\r\n]*\.[ \t\r\n]*hurt[ \t\r\n]*\(""").matches(before)) continue
                    edits += Edit(from, opening + 1, before, "$shim.hurt($receiver, ", begin.line)
                }

                if (edits.isEmpty()) continue
                val result = edits.sortedByDescending(Edit::from).fold(text) { source, edit ->
                    source.replaceRange(edit.from, edit.end, edit.after)
                }
                plans += Plan(file, result, edits.map {
                    Change(file, it.line, "Forward the same caller-owned Random to native durability",
                        it.before, it.after, Confidence.MEDIUM, "forge-native-durability-caller-rng")
                })
            }
        }
        if (plans.isEmpty()) return PassResult(name, emptyList())
        if (java.relativize(helper).toList().runningFold(java) { dir, name -> dir.resolve(name) }.any(Files::isSymbolicLink))
            return refuse("Durability compatibility path is a symbolic link")
        val present = Files.exists(helper, NOFOLLOW_LINKS)
        if (present && (!Files.isRegularFile(helper, NOFOLLOW_LINKS) || Files.readString(helper) != compatibility))
            return refuse("Durability compatibility source is already occupied")
        if (apply) {
            if (!present) {
                Files.createDirectories(helper.parent)
                Files.writeString(helper, compatibility)
            }
            for (plan in plans) Files.writeString(plan.file, plan.contents)
        }
        val generated = if (present) emptyList() else listOf(Change(helper, 1, "Generate borrowed Random bridge",
            "", shim, Confidence.MEDIUM, "forge-native-durability-caller-rng-source"))
        return PassResult(name, plans.flatMap(Plan::changes) + generated)
    }

    private fun refuse(reason: String) = PassResult(name, emptyList(), skipped = listOf(reason))

    private val compatibility = """
        package com.modporter.compat.forge1192;

        import java.util.Random;
        import net.minecraft.util.RandomSource;
        import net.minecraft.world.level.levelgen.PositionalRandomFactory;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.enchantment.DigDurabilityEnchantment;
        import net.minecraft.world.item.enchantment.EnchantmentHelper;
        import net.minecraft.world.item.enchantment.Enchantments;

        public final class LegacyItemDamage {
            private LegacyItemDamage() {}

            public static boolean hurt(ItemStack stack, int damage, Random random, Void noPlayer) {
                if (!stack.isDamageableItem()) return false;
                if (damage > 0) {
                    // The old Forge call used stored tags. The new general API also
                    // dispatches mod-defined Item enchantment overrides.
                    int storedLevel = EnchantmentHelper.getTagEnchantmentLevel(Enchantments.UNBREAKING, stack);
                    if (storedLevel > 0) {
                        RandomSource borrowed = borrow(random);
                        int ignored = 0;
                        for (int attempt = 0; attempt < damage; attempt++) {
                            if (DigDurabilityEnchantment.shouldIgnoreDurabilityDrop(stack, storedLevel, borrowed)) ignored++;
                        }
                        damage -= ignored;
                    }
                    if (damage <= 0) return false;
                }
                int updated = stack.getDamageValue() + damage;
                stack.setDamageValue(updated);
                return updated >= stack.getMaxDamage();
            }

            static RandomSource borrow(Random random) {
                return random == null ? null : new Borrowed(random);
            }

            private static final class Borrowed implements RandomSource {
                private final Random original;

                private Borrowed(Random original) {
                    this.original = original;
                }

                @Override public float nextFloat() { return original.nextFloat(); }
                @Override public int nextInt(int bound) { return original.nextInt(bound); }

                private static UnsupportedOperationException unproved() {
                    return new UnsupportedOperationException("Unexpected draw in native no-player durability");
                }

                @Override public RandomSource fork() { throw unproved(); }
                @Override public PositionalRandomFactory forkPositional() { throw unproved(); }
                @Override public void setSeed(long seed) { throw unproved(); }
                @Override public int nextInt() { throw unproved(); }
                @Override public long nextLong() { throw unproved(); }
                @Override public boolean nextBoolean() { throw unproved(); }
                @Override public double nextDouble() { throw unproved(); }
                @Override public double nextGaussian() { throw unproved(); }
            }
        }
    """.trimIndent() + "\n"
}
