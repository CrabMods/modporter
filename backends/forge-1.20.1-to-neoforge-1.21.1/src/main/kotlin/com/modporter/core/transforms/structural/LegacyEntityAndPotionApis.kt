package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * SDK-verified 1.20.1 -> 1.21.1 entity, AI behavior, and potion holder AST migrations:
 *
 * 1. `Mob#finalizeSpawn(ServerLevelAccessor, DifficultyInstance, MobSpawnType, SpawnGroupData, null)`:
 *    1.21.1 removed the trailing unused `CompoundTag` parameter. Calls passing a literal `null`
 *    5th argument with `MobSpawnType` evidence drop the 5th argument losslessly; non-null tag
 *    arguments are left untouched so no data is silently dropped.
 * 2. `BehaviorUtils#lockGazeAndWalkToEachOther(LivingEntity, LivingEntity, float)`:
 *    1.21.1 added a 4th `int closeEnoughDist` parameter (vanilla 1.20.1 hardcoded `2`).
 * 3. Local `Potion x = Potions.CONST;` variables where every assignment comes from `Potions.*`
 *    (which changed from `Potion` to `Holder<Potion>` in 1.20.5/1.21.1) and every read is used
 *    as a `Holder<Potion>` (e.g. inside `BuiltInRegistries.POTION.wrapAsHolder(x)` or
 *    `new PotionContents(x)`): upgrade variable type to `Holder<Potion>` and unwrap `wrapAsHolder`.
 */
internal object LegacyEntityAndPotionApis {
    const val RULE_FINALIZE_SPAWN = "forge-1.20.1-to-neoforge-1.21.1.structural.mob-finalize-spawn-null-tag"
    const val RULE_BEHAVIOR_LOCK_GAZE = "forge-1.20.1-to-neoforge-1.21.1.structural.behavior-utils-lock-gaze-distance"
    const val RULE_POTION_HOLDER_LOCAL = "forge-1.20.1-to-neoforge-1.21.1.structural.potion-holder-locals"

    private const val BEHAVIOR_UTILS = "net.minecraft.world.entity.ai.behavior.BehaviorUtils"
    private const val MOB_SPAWN_TYPE = "net.minecraft.world.entity.MobSpawnType"
    private const val POTION = "net.minecraft.world.item.alchemy.Potion"
    private const val POTIONS = "net.minecraft.world.item.alchemy.Potions"
    private const val HOLDER = "net.minecraft.core.Holder"

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): List<Change> {
        val srcDir = projectDir.resolve("src/main/java")
        val files = JavaSourceText.walkJavaSourceRoots(srcDir).use { paths ->
            paths.filter { it.extension == "java" }.toList()
        }
        if (files.isEmpty()) return emptyList()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val changes = mutableListOf<Change>()

        for (file in files) {
            val source = runCatching { file.readText() }.getOrNull() ?: continue
            val mayFinalize = source.contains("finalizeSpawn(")
            val mayBehavior = source.contains("lockGazeAndWalkToEachOther(")
            val mayPotion = source.contains("Potions.") && source.contains("Potion ")
            if (!mayFinalize && !mayBehavior && !mayPotion) continue

            val unit = parser.parse(source).result.orElse(null) ?: continue
            val typing = SourceValueTypes(pass, source)
            LexicalPreservingPrinter.setup(unit)

            var finalizeLine: Int? = null
            var behaviorLine: Int? = null
            var potionLine: Int? = null
            var needsHolderImport = false

            if (mayFinalize) {
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "finalizeSpawn" || call.arguments.size != 5) continue
                    var tagArg: Expression = call.arguments[4]
                    while (tagArg is CastExpr || tagArg is EnclosedExpr) {
                        tagArg = if (tagArg is CastExpr) tagArg.expression else (tagArg as EnclosedExpr).inner
                    }
                    if (tagArg !is NullLiteralExpr) continue
                    val spawnTypeArg = call.arguments[2]
                    val hasMobSpawnType = isMobSpawnTypeExpr(spawnTypeArg, typing)
                    if (!hasMobSpawnType) continue
                    call.arguments.removeAt(4)
                    finalizeLine = finalizeLine ?: call.begin.map { it.line }.orElse(1)
                }
            }

            if (mayBehavior) {
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "lockGazeAndWalkToEachOther" || call.arguments.size != 3) continue
                    val scope = call.scope.orElse(null)?.toString() ?: continue
                    if (!typing.isTypeName(scope, BEHAVIOR_UTILS)) continue
                    call.addArgument(parser.parseExpression<Expression>("2").result.orElseThrow())
                    behaviorLine = behaviorLine ?: call.begin.map { it.line }.orElse(1)
                }
            }

            if (mayPotion) {
                for (varDeclExpr in unit.findAll(VariableDeclarationExpr::class.java)) {
                    if (varDeclExpr.variables.size != 1) continue
                    val variable = varDeclExpr.variables[0]
                    val type = variable.type as? ClassOrInterfaceType ?: continue
                    if (!typing.isTypeName(type.nameWithScope, POTION) || type.typeArguments.isPresent) continue
                    val init = variable.initializer.orElse(null) ?: continue
                    if (!isPotionsConstant(init, typing)) continue
                    val block = varDeclExpr.findAncestor(BlockStmt::class.java).orElse(null) ?: continue
                    val varName = variable.nameAsString
                    val refs = block.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
                    if (refs.isEmpty()) continue

                    val wrapCallsToUnwrap = mutableListOf<MethodCallExpr>()
                    var allCompatible = true
                    for (ref in refs) {
                        val parent = ref.parentNode.orElse(null)
                        if (parent is AssignExpr && parent.target === ref && parent.operator == AssignExpr.Operator.ASSIGN) {
                            if (!isPotionsConstant(parent.value, typing)) {
                                allCompatible = false
                                break
                            }
                            continue
                        }
                        if (parent is MethodCallExpr &&
                            parent.nameAsString == "wrapAsHolder" &&
                            parent.arguments.size == 1 &&
                            parent.arguments[0] === ref &&
                            parent.scope.map { it.toString().endsWith("BuiltInRegistries.POTION") }.orElse(false)
                        ) {
                            wrapCallsToUnwrap += parent
                            continue
                        }
                        if (parent is ObjectCreationExpr &&
                            parent.type.nameAsString == "PotionContents" &&
                            parent.arguments.size == 1 &&
                            parent.arguments[0] === ref
                        ) {
                            continue
                        }
                        allCompatible = false
                        break
                    }
                    if (!allCompatible) continue

                    variable.setType(parser.parseClassOrInterfaceType("Holder<Potion>").result.orElseThrow())
                    for (wrapCall in wrapCallsToUnwrap) {
                        wrapCall.replace(NameExpr(varName))
                    }
                    needsHolderImport = true
                    potionLine = potionLine ?: variable.begin.map { it.line }.orElse(1)
                }
            }

            if (finalizeLine == null && behaviorLine == null && potionLine == null) continue
            var printed = LexicalPreservingPrinter.print(unit)
            if (needsHolderImport) {
                printed = JavaSourceText.addImport(printed, HOLDER)
            }
            check(parser.parse(printed).isSuccessful) { "LegacyEntityAndPotionApis emitted invalid Java: $file" }
            if (!dryRun) file.writeText(printed)

            finalizeLine?.let { line ->
                changes += Change(
                    file = file,
                    line = line,
                    description = "Drop removed null CompoundTag 5th argument on Mob#finalizeSpawn call",
                    before = "finalizeSpawn(level, difficulty, spawnType, spawnData, null)",
                    after = "finalizeSpawn(level, difficulty, spawnType, spawnData)",
                    confidence = Confidence.HIGH,
                    ruleId = RULE_FINALIZE_SPAWN
                )
            }
            behaviorLine?.let { line ->
                changes += Change(
                    file = file,
                    line = line,
                    description = "Supply vanilla 1.20.1 close-enough distance (2) to BehaviorUtils#lockGazeAndWalkToEachOther",
                    before = "BehaviorUtils.lockGazeAndWalkToEachOther(first, second, speed)",
                    after = "BehaviorUtils.lockGazeAndWalkToEachOther(first, second, speed, 2)",
                    confidence = Confidence.HIGH,
                    ruleId = RULE_BEHAVIOR_LOCK_GAZE
                )
            }
            potionLine?.let { line ->
                changes += Change(
                    file = file,
                    line = line,
                    description = "Upgrade local Potion variable assigned from Potions.* constants to Holder<Potion>",
                    before = "Potion potion = Potions.X; ... BuiltInRegistries.POTION.wrapAsHolder(potion)",
                    after = "Holder<Potion> potion = Potions.X; ... potion",
                    confidence = Confidence.HIGH,
                    ruleId = RULE_POTION_HOLDER_LOCAL
                )
            }
        }
        return changes
    }

    private fun isMobSpawnTypeExpr(expr: Expression, typing: SourceValueTypes): Boolean {
        if (expr is FieldAccessExpr && typing.isTypeName(expr.scope.toString(), MOB_SPAWN_TYPE)) {
            return true
        }
        if (expr is NameExpr) {
            val varName = expr.nameAsString
            var current: Node? = expr.parentNode.orElse(null)
            while (current != null) {
                if (current is com.github.javaparser.ast.body.CallableDeclaration<*>) {
                    val param = current.parameters.firstOrNull { it.nameAsString == varName }
                    if (param != null) return typing.isTypeName(param.type.asString(), MOB_SPAWN_TYPE)
                }
                if (current is BlockStmt) {
                    val v = current.findAll(VariableDeclarator::class.java)
                        .firstOrNull { it.nameAsString == varName }
                    if (v != null) return typing.isTypeName(v.type.asString(), MOB_SPAWN_TYPE)
                }
                current = current.parentNode.orElse(null)
            }
        }
        return false
    }

    private fun isPotionsConstant(expr: Expression, typing: SourceValueTypes): Boolean {
        val access = expr as? FieldAccessExpr ?: return false
        return typing.isTypeName(access.scope.toString(), POTIONS)
    }
}
