package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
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
 *   did) and returns it. Project overrides returning their `super.saveWithoutId(...)` forwarding chain are migrated
 *   to `ValueOutput`.
 */
internal class Neo2612EntityData {
    private val users = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString == "saveWithoutId") {
                migrateSaveOverride(method)?.let { actions += method to it }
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
                    val unmigrated = unmigratedCompoundSaveOwners(project)
                    val receiverDecl = runCatching {
                        Neo2612Resolution.type(scope, types).takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                    }.getOrNull()
                    require(unmigrated.isEmpty() || (receiverDecl != null && receiverDecl.qualifiedName != ENTITY &&
                        receiverDecl.qualifiedName !in unmigrated &&
                        receiverDecl.packageName.startsWith("net.minecraft."))) {
                        "A project entity overrides saveWithoutId(CompoundTag) without migration; the 26.1.2 ValueOutput save would bypass it: $call"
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

    private fun isSaveOverrideCandidate(method: MethodDeclaration): Boolean {
        if (method.isStatic || method.parameters.size != 1 || !method.isAnnotationPresent("Override")) return false
        val input = method.parameters.single()
        val paramType = runCatching { input.type.resolve().describe() }.getOrNull()
        val returnType = runCatching { method.type.resolve().describe() }.getOrNull()
        if (paramType != COMPOUND || returnType != COMPOUND) return false
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return runCatching { owner.resolve().allAncestors.any { it.qualifiedName == ENTITY } }.getOrDefault(false)
    }

    private fun migrateSaveOverride(method: MethodDeclaration): (() -> Unit)? {
        if (!isSaveOverrideCandidate(method)) return null
        val body = method.body.orElse(null) ?: return null
        if (body.statements.isEmpty()) return null
        val input = method.parameters.single()
        val exit = body.statements.last() as? ReturnStmt ?: return null
        val value = exit.expression.orElse(null) ?: return null

        val superSave: MethodCallExpr
        val rewrite: () -> Unit
        if (value is NameExpr && body.statements.size >= 2) {
            val declaration = body.statements[body.statements.size - 2] as? ExpressionStmt ?: return null
            val varExpr = declaration.expression as? VariableDeclarationExpr ?: return null
            val local = varExpr.variables.singleOrNull() ?: return null
            if (value.nameAsString != local.nameAsString) return null
            superSave = local.initializer.orElse(null) as? MethodCallExpr ?: return null
            rewrite = {
                check(declaration.replace(StaticJavaParser.parseStatement("super.saveWithoutId(output);")))
                check(exit.remove())
            }
        } else if (body.statements.size == 1 && value is ConditionalExpr) {
            if (value.thenExpr.toString() != input.nameAsString) return null
            superSave = value.elseExpr as? MethodCallExpr ?: return null
            val guard = value.condition.clone()
            rewrite = {
                check(exit.replace(StaticJavaParser.parseStatement("if (!($guard)) { super.saveWithoutId(output); }")))
            }
        } else {
            return null
        }

        if (superSave.scope.orElse(null) !is SuperExpr || superSave.nameAsString != "saveWithoutId" ||
            superSave.arguments.singleOrNull()?.toString() != input.nameAsString) {
            return null
        }
        return {
            rewrite()
            input.setName("output")
            input.setType("net.minecraft.world.level.storage.ValueOutput")
            method.setType(VoidType())
        }
    }

    private val unmigratedCompoundSaves = mutableMapOf<Path, Set<String>>()

    /** Any project entity class declaring `saveWithoutId(CompoundTag)` that cannot be auto-migrated. */
    private fun unmigratedCompoundSaveOwners(project: Path): Set<String> = unmigratedCompoundSaves.getOrPut(project) {
        val declaration = Regex("""\bCompoundTag\s+saveWithoutId\s*\(\s*(?:final\s+)?(?:net\.minecraft\.nbt\.)?CompoundTag\b""")
        val parser = com.github.javaparser.JavaParser()
        val unmigrated = mutableSetOf<String>()
        for (file in Neo2612SourceSets.conventionalJavaRoots(project).flatMap { Neo2612SourceSets.javaFiles(it) }) {
            val masked = com.modporter.platforms.SourceMask.mask(file.toFile().readText())
            if (!declaration.containsMatchIn(masked)) continue
            val parsed = runCatching { parser.parse(file) }.getOrNull()?.result?.orElse(null) ?: continue
            for (method in parsed.findAll(MethodDeclaration::class.java)) {
                if (method.nameAsString != "saveWithoutId" || method.parameters.size != 1 || method.isStatic) continue
                val paramName = method.getParameter(0).typeAsString.substringAfterLast('.')
                val retName = method.typeAsString.substringAfterLast('.')
                if (paramName != "CompoundTag" || retName != "CompoundTag") continue
                val body = method.body.orElse(null)
                val exit = body?.statements?.lastOrNull() as? ReturnStmt
                val value = exit?.expression?.orElse(null)
                val inputName = method.getParameter(0).nameAsString
                val migratable = when {
                    value is NameExpr && (body.statements.size) >= 2 -> {
                        val decl = (body.statements[body.statements.size - 2] as? ExpressionStmt)?.expression as? VariableDeclarationExpr
                        val local = decl?.variables?.singleOrNull()
                        val init = local?.initializer?.orElse(null) as? MethodCallExpr
                        local != null && value.nameAsString == local.nameAsString &&
                            init != null && init.scope.orElse(null) is SuperExpr && init.nameAsString == "saveWithoutId" &&
                            init.arguments.singleOrNull()?.toString() == inputName
                    }
                    body != null && body.statements.size == 1 && value is ConditionalExpr -> {
                        val elseCall = value.elseExpr as? MethodCallExpr
                        value.thenExpr.toString() == inputName &&
                            elseCall != null && elseCall.scope.orElse(null) is SuperExpr && elseCall.nameAsString == "saveWithoutId" &&
                            elseCall.arguments.singleOrNull()?.toString() == inputName
                    }
                    else -> false
                }
                if (!migratable) {
                    val ownerFqn = method.findAncestor(ClassOrInterfaceDeclaration::class.java)
                        .flatMap { it.fullyQualifiedName }.orElse(file.toString())
                    unmigrated += ownerFqn
                }
            }
        }
        unmigrated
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
        val names = listOf(ENTITY_TYPE, "saveWithoutId")
    }
}
