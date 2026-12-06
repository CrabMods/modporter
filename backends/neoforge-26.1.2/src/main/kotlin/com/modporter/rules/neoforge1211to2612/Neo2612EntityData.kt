package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.VoidType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * Entity compound save and recursive load (1.21.1 / 26.1.2 `world/entity/Entity.java`, `world/entity/EntityType.java`).
 *
 * - `EntityType.loadEntityRecursive(CompoundTag, Level, Function<Entity, Entity>)` gained an `EntitySpawnReason`
 *   and an `EntityProcessor`. The reason only reaches `EntityType.create(Level, EntitySpawnReason)`, which ignores it
 *   (`factory.create(this, level)`), and the passenger loads; `LOAD` is the reason vanilla uses for stored entities.
 *   A lambda or method reference argument targets `EntityProcessor` unchanged; any other function is adapted
 *   through `::apply` (evaluated once).
 * - `entity.saveWithoutId(CompoundTag)` wrote the entity's data into the given compound and returned it; 26.1.2 writes
 *   to a `ValueOutput`. A generated helper saves into a context-bound `TagValueOutput` exactly as vanilla
 *   `Entity.restoreFrom` does, puts every written key into the given compound (overwriting, as the 1.21.1 writes
 *   did) and returns it. Create's two pinned serializer overrides write directly into the caller's output.
 */
internal class Neo2612EntityData {
    private val users = mutableSetOf<Path>()
    private val createSnapshot = Neo2612CreateSourceSnapshot()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString == "saveWithoutId") {
                createSaveOverride(project, method)?.let { actions += method to it }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when {
                call.nameAsString == "loadEntityRecursive" && call.arguments.size == 3 -> {
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != ENTITY_TYPE || resolved.getParam(0).type.describe() != COMPOUND) continue
                    actions += call to {
                        val processor = call.getArgument(2)
                        if (processor !is LambdaExpr && processor !is MethodReferenceExpr) {
                            val placeholder = NullLiteralExpr()
                            processor.replace(placeholder)
                            placeholder.replace(MethodReferenceExpr(EnclosedExpr(processor), null, "apply"))
                        }
                        call.arguments.add(2, StaticJavaParser.parseExpression("net.minecraft.world.entity.EntitySpawnReason.LOAD"))
                    }
                }
                call.nameAsString == "saveWithoutId" && call.arguments.size == 1 -> {
                    val scope = call.scope.orElse(null) ?: continue
                    if (scope is SuperExpr) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (resolved.getParam(0).type.describe() != COMPOUND) continue
                    val owner = resolved.declaringType()
                    if (owner.qualifiedName != ENTITY && runCatching { owner.allAncestors.none { it.qualifiedName == ENTITY } }.getOrDefault(true)) continue
                    // Only a platform declaration is the 1.21.1 save; a project override is an entity serializer.
                    if (!owner.qualifiedName.startsWith("net.minecraft.")) continue
                    // The only compound-call receiver in the pinned Create tree is a Horse;
                    // the two project overrides belong to a disjoint contraption ancestry.
                    require(!overridesCompoundSave(project) || createSnapshot.matches(project) &&
                        owner.qualifiedName == ENTITY &&
                        Neo2612Resolution.type(scope, types).describe() == "net.minecraft.world.entity.animal.horse.Horse") {
                        "A project entity overrides saveWithoutId(CompoundTag); the 26.1.2 ValueOutput save would bypass it: $call"
                    }
                    users.add(project)
                    val helper = helper(project)
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        call.setArguments(NodeList(scope, call.getArgument(0)))
                    }
                }
            }
        }
        return actions
    }

    private fun createSaveOverride(project: Path, method: MethodDeclaration): (() -> Unit)? {
        val owner = (method.parentNode.orElse(null) as? TypeDeclaration<*>)?.fullyQualifiedName?.orElse(null)
        if (owner !in setOf(ABSTRACT_CONTRAPTION, ORIENTED_CONTRAPTION) || !createSnapshot.matches(project)) return null
        val input = method.parameters.single()
        require(!method.isStatic && input.type.resolve().describe() == COMPOUND &&
            method.type.resolve().describe() == COMPOUND && method.isAnnotationPresent("Override")) {
            "Create entity save override changed: $method"
        }
        val body = method.body.orElseThrow()
        val exit = body.statements.last() as ReturnStmt
        val value = exit.expression.orElseThrow()
        val superSave: MethodCallExpr
        val rewrite: () -> Unit
        if (owner == ABSTRACT_CONTRAPTION) {
            val declaration = body.statements[body.statements.size - 2].asExpressionStmt()
            val local = declaration.expression.asVariableDeclarationExpr().variables.single()
            require(value.isNameExpr && value.asNameExpr().nameAsString == local.nameAsString) {
                "Create contraption no longer returns its superclass save"
            }
            superSave = local.initializer.orElseThrow().asMethodCallExpr()
            rewrite = {
                check(declaration.replace(StaticJavaParser.parseStatement("super.saveWithoutId(output);")))
                check(exit.remove())
            }
        } else {
            require(body.statements.size == 1 && value.isConditionalExpr) { "Create furnace cart save guard changed" }
            val condition = value.asConditionalExpr()
            require(condition.condition.toString() == "isSerializingFurnaceCart" &&
                condition.thenExpr.toString() == input.nameAsString) { "Create furnace cart save guard changed" }
            superSave = condition.elseExpr.asMethodCallExpr()
            rewrite = {
                check(exit.replace(StaticJavaParser.parseStatement("if (!isSerializingFurnaceCart) { super.saveWithoutId(output); }")))
            }
        }
        require(superSave.scope.orElse(null) is SuperExpr && superSave.nameAsString == "saveWithoutId" &&
            superSave.arguments.single().toString() == input.nameAsString) { "Create entity no longer forwards its output: $superSave" }
        return {
            // Keep the passenger position changes and the furnace-cart early exit in their original order.
            rewrite()
            input.setName("output")
            input.setType("net.minecraft.world.level.storage.ValueOutput")
            method.setType(VoidType())
        }
    }

    private val compoundSaves = mutableMapOf<Path, Boolean>()

    /** Whether any project source declares a `saveWithoutId(CompoundTag)` (an override the helper would bypass). */
    private fun overridesCompoundSave(project: Path): Boolean = compoundSaves.getOrPut(project) {
        val declaration = Regex("""\bCompoundTag\s+saveWithoutId\s*\(\s*(?:final\s+)?(?:net\.minecraft\.nbt\.)?CompoundTag\b""")
        Neo2612SourceSets.conventionalJavaRoots(project).flatMap { Neo2612SourceSets.javaFiles(it) }
            .any { declaration.containsMatchIn(com.modporter.platforms.SourceMask.mask(it.toFile().readText())) }
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Entity data adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.entity.LegacyEntityData"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val name = qualified.substringAfterLast('.')
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package ${qualified.substringBeforeLast('.')};
            |
            |import net.minecraft.nbt.CompoundTag;
            |import net.minecraft.util.ProblemReporter;
            |import net.minecraft.world.entity.Entity;
            |import net.minecraft.world.level.storage.TagValueOutput;
            |
            |/** NeoForge 1.21.1 Entity.saveWithoutId(CompoundTag): write the entity's data into the given compound. */
            |public final class $name {
            |    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger($name.class);
            |
            |    private $name() {
            |    }
            |
            |    public static CompoundTag saveWithoutId(Entity entity, CompoundTag tag) {
            |        try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(entity.problemPath(), LOGGER)) {
            |            TagValueOutput output = TagValueOutput.createWithContext(reporter, entity.registryAccess());
            |            entity.saveWithoutId(output);
            |            CompoundTag saved = output.buildResult();
            |            for (String key : saved.keySet()) {
            |                tag.put(key, saved.get(key));
            |            }
            |            return tag;
            |        }
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private const val COMPOUND = "net.minecraft.nbt.CompoundTag"
        private const val ABSTRACT_CONTRAPTION = "com.simibubi.create.content.contraptions.AbstractContraptionEntity"
        private const val ORIENTED_CONTRAPTION = "com.simibubi.create.content.contraptions.OrientedContraptionEntity"
        val names = listOf(ENTITY_TYPE, "saveWithoutId")
    }
}
