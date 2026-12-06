// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path
import java.security.MessageDigest
import java.util.IdentityHashMap
import kotlin.io.path.readBytes

/** The reviewed first-hop Create generator keeps its reflection, dispatch and per-test settings. */
internal class Neo2612ReflectiveCreateTests(project: Path, units: List<Pair<CompilationUnit, Path>>, mixins: Neo2612GeneratedMixins) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val handled = IdentityHashMap<Node, Boolean>()
    private val replacements = IdentityHashMap<CompilationUnit, String>()
    private val expressions = IdentityHashMap<CompilationUnit, MutableList<Expression>>()
    private val sourceRoot = project.resolve("src/main/java")
    private var active = false

    init {
        val byFile = units.mapNotNull { (unit, _) -> unit.storage.orElse(null)?.path?.toAbsolutePath()?.normalize()?.let { it to unit } }.toMap()
        val source = SOURCES.mapValues { (path, _) -> byFile[sourceRoot.resolve(path).toAbsolutePath().normalize()] }
        if (source.values.none { it == null } && source.all { (path, unit) ->
                val file = requireNotNull(unit).storage.orElseThrow().path
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } == SOURCES.getValue(path)
            }) {
            val importer = requireNotNull(source[REGISTRAR])
            val factory = requireNotNull(source[FACTORY])
            planRegistrar(importer)
            planFactory(factory)
            val holders = importer.findAll(VariableDeclarator::class.java).single { it.nameAsString == "testHolders" }
                .initializer.orElseThrow().asArrayInitializerExpr().values.map { it.asClassExpr().typeAsString }
            for (holder in holders) {
                val unit = requireNotNull(byFile[sourceRoot.resolve("${CREATE_ROOT}tests/$holder.java").toAbsolutePath().normalize()]) {
                    "Create GameTest holder $holder is missing from the literal generator array"
                }
                planHolder(unit)
            }
            for ((path, name) in REPLACEMENTS) replacements[requireNotNull(source[path])] = template(name)
            val placementMixin = "LegacyCreateTestStructureMixin"
            mixins.register(project, Neo2612GeneratedMixins.Mixin(placementMixin, readTemplate(placementMixin),
                "net.minecraft.world.level.block.entity.TestInstanceBlockEntity",
                "net/minecraft/world/level/block/entity/TestInstanceBlockEntity.java",
                "112a6221ed681d6ac218bab1b1a763bb453d71f781122e360a7fbcb1dfd3f0ea",
                family = "Create legacy GameTest structure placement"))
            active = true
        }
    }

    private fun planRegistrar(unit: CompilationUnit) {
        aliasTypes(unit, TEST_FUNCTION, "$PACKAGE.LegacyCreateTestDefinition")
        val owner = unit.getClassByName("CreateGameTests").orElseThrow()
        val register = owner.getMethodsByName("registerTests").single()
        val generate = owner.getMethodsByName("generateTests").single()
        val generator = generate.annotations.single { it.nameAsString == "GameTestGenerator" }
        mark(register)
        mark(generator)
        add(unit) { register.remove(); generator.remove() }
        removeImports(unit, setOf(TEST_FUNCTION, "$FRAMEWORK.GameTestGenerator", "net.neoforged.neoforge.event.RegisterGameTestsEvent",
            "net.neoforged.bus.api.SubscribeEvent"))
    }

    private fun planFactory(unit: CompilationUnit) {
        aliasTypes(unit, TEST_FUNCTION, "$PACKAGE.LegacyCreateTestDefinition")
        aliasTypes(unit, GAME_TEST, "$PACKAGE.LegacyCreateGameTest")
        removeImports(unit, setOf(TEST_FUNCTION, GAME_TEST, "net.minecraft.world.level.block.entity.StructureBlockEntity"))
        val owner = unit.getClassByName("CreateTestFunction").orElseThrow()
        val run = owner.getMethodsByName("run").single()
        val origin = run.findAll(VariableDeclarator::class.java).single { it.nameAsString == "be" }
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
        unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "function" && it.scope.map { scope ->
            scope is MethodCallExpr && scope.nameAsString == "modporter\$asTestFunction"
        }.orElse(false) }.forEach(::mark)
    }

    private fun planHolder(unit: CompilationUnit) {
        val tests = unit.findAll(AnnotationExpr::class.java).filter { annotation ->
            annotation.nameAsString.endsWith("GameTest") && annotation.resolve().qualifiedName == GAME_TEST
        }
        require(tests.isNotEmpty()) { "A literal Create GameTest holder has no source tests: ${unit.storage.orElseThrow().fileName}" }
        for (test in tests) {
            require(test is NormalAnnotationExpr && test.pairs.all { it.nameAsString in TEST_ATTRIBUTES }) {
                "Create GameTest metadata uses an unsupported attribute: $test"
            }
            val method = test.parentNode.orElse(null) as? MethodDeclaration
            require(method != null && method.isPublic && method.isStatic && method.type.isVoidType &&
                method.parameters.size == 1 && method.getParameter(0).type.resolve().describe() == HELPER) {
                "Create reflective GameTest must be public static void and use its source helper: $test"
            }
            mark(test)
            add(unit) { test.setName("$PACKAGE.LegacyCreateGameTest") }
        }
        removeImports(unit, setOf(GAME_TEST))
    }

    private fun aliasTypes(unit: CompilationUnit, source: String, target: String) {
        val aliases = unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString == source.substringAfterLast('.') && it.resolve().asReferenceType().qualifiedName == source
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
    fun generated(): Map<Path, String> = if (!active) emptyMap() else listOf("LegacyCreateGameTest", "LegacyCreateTestDefinition", "LegacyCreateGameTests")
        .associate { name -> sourceRoot.resolve("${PACKAGE.replace('.', '/')}/$name.java") to template(name) }

    private fun template(name: String): String = readTemplate(name).replace("@PACKAGE@", PACKAGE)

    private fun readTemplate(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    private companion object {
        const val CREATE_ROOT = "com/simibubi/create/infrastructure/gametest/"
        const val FRAMEWORK = "net.minecraft.gametest.framework"
        const val GAME_TEST = "$FRAMEWORK.GameTest"
        const val TEST_FUNCTION = "$FRAMEWORK.TestFunction"
        const val HELPER = "com.simibubi.create.infrastructure.gametest.CreateGameTestHelper"
        const val PACKAGE = "com.modporter.generated.create.v2612.gametest"
        const val REGISTRAR = "${CREATE_ROOT}CreateGameTests.java"
        const val FACTORY = "${CREATE_ROOT}CreateTestFunction.java"
        const val CALLBACK = "com/modporter/generated/gametest/LegacyGameTestCallback.java"
        const val ORIGIN = "com/modporter/generated/gametest/mixin/LegacyGameTestOriginMixin.java"
        const val WARMUP = "com/modporter/generated/gametest/mixin/LegacyGameTestWarmupMixin.java"
        const val COMMAND = "com/simibubi/create/foundation/mixin/TestCommandMixin.java"
        val TEST_ATTRIBUTES = setOf("template", "timeoutTicks", "batch", "rotationSteps", "required", "setupTicks", "attempts", "requiredSuccesses")
        val REPLACEMENTS = mapOf(CALLBACK to "LegacyCreateGameTestCallback", ORIGIN to "LegacyCreateGameTestOriginMixin",
            WARMUP to "LegacyCreateGameTestWarmupMixin", COMMAND to "LegacyCreateTestCommandMixin")
        val SOURCES = mapOf(
            REGISTRAR to "361c5ef95f660c8ec381862438a502d2e77e9b5957202e6bbc370949cda3f789",
            FACTORY to "963205b94399f7dabc563f169e2ba694dbf40e1b8d70b5f6bbfd07533dd7a82a",
            "${CREATE_ROOT}GameTestGroup.java" to "89bdea235f6fab7c636e290cfcc4524b89e3b671d2634e9ae31be906938de2ef",
            CALLBACK to "439e5aa8d395517c14bb98c2549ececdce68112895aabfaa37edfbd1d43cad85",
            ORIGIN to "715eab78a417b1154c809aa901dfbefb07fffc8ed63152ab326fc942e2b5719f",
            WARMUP to "7ff598f961feec3d27d7003e22b81a99f5a47610cad301527f28f94ffcf5d0df",
            COMMAND to "6f780c035931ae44eafe835a8a1aadcea54cee8b20f8e54a887c6e90c064afcd"
        )
    }
}
