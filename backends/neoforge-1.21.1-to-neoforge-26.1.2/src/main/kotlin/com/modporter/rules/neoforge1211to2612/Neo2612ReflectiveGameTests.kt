// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.util.IdentityHashMap

/** Reflective `@GameTestGenerator` holders keep their reflection, dispatch, and per-test settings. */
internal class Neo2612ReflectiveGameTests(project: Path, units: List<Pair<CompilationUnit, Path>>, mixins: Neo2612GeneratedMixins) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val handled = IdentityHashMap<Node, Boolean>()
    private val replacements = IdentityHashMap<CompilationUnit, String>()
    private val expressions = IdentityHashMap<CompilationUnit, MutableList<Expression>>()
    private val sourceRoot = project.resolve("src/main/java")
    private val modId = Neo2612ModMetadata.modIdOrNull(project)
    private val pkg = modId?.let { "com.modporter.generated.$it.v2612.gametest" }
    private var active = false

    private var registrarFqn: String? = null
    private var registrarSimple: String? = null
    private var generateMethodName: String? = null
    private var factoryFqn: String? = null
    private var factorySimple: String? = null
    private var namesMapField: String? = null
    private var asTestFnMethod: String? = null

    init {
        val byFile = units.mapNotNull { (unit, _) ->
            unit.storage.orElse(null)?.path?.toAbsolutePath()?.normalize()?.let { it to unit }
        }.toMap()
        val byFqn = units.mapNotNull { (unit, _) ->
            unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)?.let { it to unit }
        }.toMap()
        val match = modId?.let { findReflectiveGenerator(units) }
        if (match != null) {
            val (importer, owner, generateMethod, holdersField) = match
            registrarFqn = owner.fullyQualifiedName.orElseThrow()
            registrarSimple = owner.nameAsString
            generateMethodName = generateMethod.nameAsString

            val registrarPkg = importer.packageDeclaration.map { it.nameAsString }.orElse("")
            val holderNames = holdersField.initializer.orElseThrow().asArrayInitializerExpr().values
                .filterIsInstance<ClassExpr>()
                .map { classExpr ->
                    runCatching { classExpr.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        ?: if (registrarPkg.isEmpty()) classExpr.typeAsString else "$registrarPkg.${classExpr.typeAsString}"
                }

            val factory = findTestFunctionFactory(units)
            if (factory != null) {
                val (factoryUnit, factoryClass) = factory
                factoryFqn = factoryClass.fullyQualifiedName.orElseThrow()
                factorySimple = factoryClass.nameAsString
                namesMapField = factoryClass.fields.firstOrNull { field ->
                    field.isStatic && field.variables.any { v ->
                        val typeStr = v.typeAsString
                        typeStr.startsWith("Map<String,") && v.nameAsString == "NAMES_TO_FUNCTIONS"
                    }
                }?.variables?.first()?.nameAsString ?: factoryClass.fields.firstOrNull { field ->
                    field.isStatic && field.variables.any { it.typeAsString.startsWith("Map<String,") }
                }?.variables?.first()?.nameAsString
                asTestFnMethod = factoryClass.methods.firstOrNull {
                    it.parameters.isEmpty() && it.nameAsString == "modporter\$asTestFunction"
                }?.nameAsString ?: factoryClass.methods.firstOrNull { method ->
                    method.parameters.isEmpty() && runCatching {
                        method.type.resolve().asReferenceType().qualifiedName == TEST_FUNCTION
                    }.getOrDefault(false)
                }?.nameAsString
                planFactory(factoryUnit, factoryClass)
            }

            planRegistrar(importer, owner, generateMethod)
            for (holderFqn in holderNames) {
                val holderUnit = byFqn[holderFqn]
                    ?: byFile[sourceRoot.resolve("${holderFqn.replace('.', '/')}.java").toAbsolutePath().normalize()]
                    ?: throw IllegalArgumentException("Reflective GameTest holder $holderFqn is missing from the project sources")
                planHolder(holderUnit)
            }

            byFile[sourceRoot.resolve(CALLBACK).toAbsolutePath().normalize()]?.let {
                replacements[it] = template("LegacyReflectiveGameTestCallback")
            }
            byFile[sourceRoot.resolve(ORIGIN).toAbsolutePath().normalize()]?.let {
                replacements[it] = template("LegacyReflectiveGameTestOriginMixin")
            }
            byFile[sourceRoot.resolve(WARMUP).toAbsolutePath().normalize()]?.let {
                replacements[it] = template("LegacyReflectiveGameTestWarmupMixin")
            }
            findTestCommandMixin(units)?.let { (cmdUnit, cmdClass, cmdMethod, nbtKey) ->
                val mixinPkg = cmdUnit.packageDeclaration.map { it.nameAsString }.orElse("")
                replacements[cmdUnit] = readTemplate("LegacyTestCommandMixin")
                    .replace("@MIXIN_PACKAGE@", mixinPkg)
                    .replace("@PACKAGE@", requireNotNull(pkg))
                    .replace("@MIXIN_CLASS@", cmdClass.nameAsString)
                    .replace("@METHOD_NAME@", cmdMethod.nameAsString)
                    .replace("@NBT_KEY@", nbtKey)
            }

            val placementMixin = "LegacyTestStructureMixin"
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                placementMixin,
                readTemplate(placementMixin).replace("@GAMETEST_PACKAGE@", requireNotNull(pkg)),
                "net.minecraft.world.level.block.entity.TestInstanceBlockEntity",
                "net/minecraft/world/level/block/entity/TestInstanceBlockEntity.java",
                "112a6221ed681d6ac218bab1b1a763bb453d71f781122e360a7fbcb1dfd3f0ea",
                family = "legacy reflective GameTest structure placement"
            ))
            active = true
        }
    }

    private data class GeneratorMatch(
        val unit: CompilationUnit,
        val owner: ClassOrInterfaceDeclaration,
        val generateMethod: MethodDeclaration,
        val holdersField: VariableDeclarator
    )

    private fun findReflectiveGenerator(units: List<Pair<CompilationUnit, Path>>): GeneratorMatch? {
        for ((unit, _) in units) {
            for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val generateMethod = owner.methods.firstOrNull { method ->
                    method.parameters.isEmpty() && method.annotations.any {
                        it.nameAsString.substringAfterLast('.') == "GameTestGenerator" &&
                            runCatching { it.resolve().qualifiedName == "$FRAMEWORK.GameTestGenerator" }.getOrDefault(false)
                    }
                } ?: continue
                val holdersField = owner.fields.flatMap { it.variables }.firstOrNull { variable ->
                    val type = variable.typeAsString.replace(" ", "")
                    val init = variable.initializer.orElse(null)
                    (type == "Class<?>[]" || type == "java.lang.Class<?>[]") &&
                        init != null && init.isArrayInitializerExpr &&
                        init.asArrayInitializerExpr().values.isNotEmpty() &&
                        init.asArrayInitializerExpr().values.all { it is ClassExpr }
                } ?: continue
                return GeneratorMatch(unit, owner, generateMethod, holdersField)
            }
        }
        return null
    }

    private fun findTestFunctionFactory(units: List<Pair<CompilationUnit, Path>>): Pair<CompilationUnit, ClassOrInterfaceDeclaration>? {
        for ((unit, _) in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val extendsTestFn = runCatching {
                    type.resolve().allAncestors.any { it.qualifiedName == TEST_FUNCTION }
                }.getOrDefault(false)
                val constructsTestFn = unit.findAll(ObjectCreationExpr::class.java).any {
                    it.type.nameAsString == "TestFunction" &&
                        runCatching { it.type.resolve().asReferenceType().qualifiedName == TEST_FUNCTION }.getOrDefault(false)
                } || unit.findAll(MethodReferenceExpr::class.java).any {
                    it.scope.toString() == "TestFunction" &&
                        runCatching { it.resolve().declaringType().qualifiedName == TEST_FUNCTION }.getOrDefault(false)
                }
                val hasStructureBlockRun = type.methods.any { method ->
                    method.nameAsString == "run" && method.findAll(VariableDeclarator::class.java).any { v ->
                        runCatching { v.type.resolve().describe() == STRUCTURE_BLOCK_ENTITY }.getOrDefault(false)
                    }
                }
                if ((extendsTestFn || constructsTestFn) && hasStructureBlockRun) {
                    return unit to type
                }
            }
        }
        return null
    }

    private data class CommandMixinMatch(
        val unit: CompilationUnit,
        val owner: ClassOrInterfaceDeclaration,
        val method: MethodDeclaration,
        val nbtKey: String
    )

    private fun findTestCommandMixin(units: List<Pair<CompilationUnit, Path>>): CommandMixinMatch? {
        for ((unit, _) in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val mixin = type.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
                val target = mixin.findAll(ClassExpr::class.java).singleOrNull()
                    ?.type?.let { runCatching { it.resolve().describe() }.getOrNull() }
                if (target != "$FRAMEWORK.TestCommand") continue
                for (method in type.methods) {
                    val redirectsFindTestFn = method.annotations.any { ann ->
                        ann.findAll(StringLiteralExpr::class.java).any { it.asString().contains("findTestFunction") }
                    }
                    val readsPersistentData = method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getPersistentData" }
                    if (!redirectsFindTestFn || !readsPersistentData) continue
                    val getStringCall = method.findAll(MethodCallExpr::class.java).firstOrNull { call ->
                        call.nameAsString == "getString" && call.arguments.size == 1 &&
                            call.getArgument(0) is StringLiteralExpr
                    } ?: continue
                    val nbtKey = (getStringCall.getArgument(0) as StringLiteralExpr).asString()
                    return CommandMixinMatch(unit, type, method, nbtKey)
                }
            }
        }
        return null
    }

    private fun planRegistrar(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, generate: MethodDeclaration) {
        val targetPkg = requireNotNull(pkg)
        aliasTypes(unit, TEST_FUNCTION, "$targetPkg.LegacyTestDefinition")
        owner.methods.filter { method ->
            method.parameters.size == 1 && runCatching {
                method.getParameter(0).type.resolve().describe() == "net.neoforged.neoforge.event.RegisterGameTestsEvent"
            }.getOrDefault(false)
        }.forEach { register ->
            mark(register)
            add(unit) { register.remove() }
        }
        val generator = generate.annotations.single { it.nameAsString.substringAfterLast('.') == "GameTestGenerator" }
        mark(generator)
        add(unit) { generator.remove() }
        removeImports(unit, setOf(TEST_FUNCTION, "$FRAMEWORK.GameTestGenerator", "net.neoforged.neoforge.event.RegisterGameTestsEvent",
            "net.neoforged.bus.api.SubscribeEvent"))
    }

    private fun planFactory(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration) {
        val targetPkg = requireNotNull(pkg)
        aliasTypes(unit, TEST_FUNCTION, "$targetPkg.LegacyTestDefinition")
        aliasTypes(unit, GAME_TEST, "$targetPkg.LegacyReflectiveGameTest")
        removeImports(unit, setOf(TEST_FUNCTION, GAME_TEST, STRUCTURE_BLOCK_ENTITY))
        val run = owner.getMethodsByName("run").single()
        val origin = run.findAll(VariableDeclarator::class.java).single { v ->
            runCatching { v.type.resolve().describe() == STRUCTURE_BLOCK_ENTITY }.getOrDefault(false)
        }
        mark(origin)
        add(unit) {
            origin.setType("net.minecraft.world.level.block.entity.TestInstanceBlockEntity")
            origin.setInitializer("helper.testInfo.getTestInstanceBlockEntity()")
        }
        val constructors = unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "TestFunction" }
        val references = unit.findAll(MethodReferenceExpr::class.java).filter { it.scope.toString() == "TestFunction" }
        (constructors + references).forEach(::mark)
        expressions.getOrPut(unit) { mutableListOf() } += constructors + references +
            unit.findAll(ClassExpr::class.java).filter { it.typeAsString == "GameTest" }
        asTestFnMethod?.let { methodName ->
            unit.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "function" && it.scope.map { scope ->
                    scope is MethodCallExpr && scope.nameAsString == methodName
                }.orElse(false)
            }.forEach(::mark)
        }
    }

    private fun planHolder(unit: CompilationUnit) {
        val targetPkg = requireNotNull(pkg)
        val tests = unit.findAll(AnnotationExpr::class.java).filter { annotation ->
            annotation.nameAsString.endsWith("GameTest") &&
                runCatching { annotation.resolve().qualifiedName == GAME_TEST }.getOrDefault(false)
        }
        require(tests.isNotEmpty()) { "A literal reflective GameTest holder has no source tests: ${unit.storage.orElseThrow().fileName}" }
        for (test in tests) {
            require(test is NormalAnnotationExpr && test.pairs.all { it.nameAsString in TEST_ATTRIBUTES }) {
                "Reflective GameTest metadata uses an unsupported attribute: $test"
            }
            val method = test.parentNode.orElse(null) as? MethodDeclaration
            val paramOk = method != null && method.parameters.size == 1 && runCatching {
                val resolved = method.getParameter(0).type.resolve().asReferenceType()
                resolved.qualifiedName == GAME_TEST_HELPER ||
                    resolved.allAncestors.any { it.qualifiedName == GAME_TEST_HELPER }
            }.getOrDefault(false)
            require(method != null && method.isPublic && method.isStatic && method.type.isVoidType && paramOk) {
                "Reflective GameTest must be public static void and take a GameTestHelper parameter: $test"
            }
            mark(test)
            add(unit) { test.setName("$targetPkg.LegacyReflectiveGameTest") }
        }
        removeImports(unit, setOf(GAME_TEST))
    }

    private fun aliasTypes(unit: CompilationUnit, source: String, target: String) {
        val aliases = unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString == source.substringAfterLast('.') &&
                runCatching { it.resolve().asReferenceType().qualifiedName == source }.getOrDefault(false)
        }
        aliases.forEach { type ->
            mark(type)
            add(unit) { type.replace(StaticJavaParser.parseClassOrInterfaceType(target)) }
        }
    }

    private fun removeImports(unit: CompilationUnit, names: Set<String>) {
        for (imported in unit.imports.filter { it.nameAsString in names }) {
            mark(imported)
            add(unit) { imported.remove() }
        }
    }

    private fun mark(node: Node) { handled[node] = true }
    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }

    fun handles(node: Node): Boolean = generateSequence(node) { it.parentNode.orElse(null) }.any(handled::containsKey)
    fun replacement(unit: CompilationUnit): String? = replacements[unit]
    fun plan(unit: CompilationUnit, reprints: MutableList<Expression>): List<() -> Unit> {
        reprints += expressions[unit].orEmpty()
        return actions[unit].orEmpty()
    }

    fun generated(): Map<Path, String> {
        if (!active) return emptyMap()
        val targetPkg = requireNotNull(pkg)
        val targetMod = requireNotNull(modId)
        val factoryImport = factoryFqn?.let { "import $it;\n" } ?: ""
        val keyForLegacyName = if (factorySimple != null && namesMapField != null && asTestFnMethod != null) {
            """
                public static ResourceKey<GameTestInstance> keyForLegacyName(String name) {
                    // The original reflective scan populates the names used in the project's test block data.
                    if (Definitions.TESTS.isEmpty()) throw new IllegalStateException("Legacy GameTest generator has no tests");
                    ${factorySimple} test = ${factorySimple}.${namesMapField}.get(name);
                    if (test == null) throw new IllegalStateException("Legacy test block references missing test " + name);
                    return ResourceKey.create(Registries.TEST_INSTANCE, identity(test.${asTestFnMethod}()));
                }
            """.trimIndent().prependIndent("    ") + "\n"
        } else {
            """
                public static ResourceKey<GameTestInstance> keyForLegacyName(String name) {
                    throw new IllegalStateException("Legacy test block lookup has no source factory for " + name);
                }
            """.trimIndent().prependIndent("    ") + "\n"
        }
        return listOf("LegacyReflectiveGameTest", "LegacyTestDefinition", "LegacyReflectiveGameTests").associate { name ->
            val rendered = template(name)
                .replace("@MODID@", targetMod)
                .replace("@REGISTRAR_FQN@", requireNotNull(registrarFqn))
                .replace("@REGISTRAR_SIMPLE@", requireNotNull(registrarSimple))
                .replace("@GENERATE_METHOD@", requireNotNull(generateMethodName))
                .replace("@FACTORY_IMPORT@", factoryImport)
                .replace("@KEY_FOR_LEGACY_NAME@", keyForLegacyName)
            sourceRoot.resolve("${targetPkg.replace('.', '/')}/$name.java") to rendered
        }
    }

    private fun template(name: String): String = readTemplate(name).replace("@PACKAGE@", requireNotNull(pkg))

    private fun readTemplate(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    private companion object {
        const val FRAMEWORK = "net.minecraft.gametest.framework"
        const val GAME_TEST = "$FRAMEWORK.GameTest"
        const val TEST_FUNCTION = "$FRAMEWORK.TestFunction"
        const val GAME_TEST_HELPER = "$FRAMEWORK.GameTestHelper"
        const val STRUCTURE_BLOCK_ENTITY = "net.minecraft.world.level.block.entity.StructureBlockEntity"
        const val CALLBACK = "com/modporter/generated/gametest/LegacyGameTestCallback.java"
        const val ORIGIN = "com/modporter/generated/gametest/mixin/LegacyGameTestOriginMixin.java"
        const val WARMUP = "com/modporter/generated/gametest/mixin/LegacyGameTestWarmupMixin.java"
        val TEST_ATTRIBUTES = setOf("template", "timeoutTicks", "batch", "rotationSteps", "required", "setupTicks", "attempts", "requiredSuccesses")
    }
}
