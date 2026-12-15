package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Report an observed legacy source binding, not a replacement or a runtime finding. */
internal class ForgeLegacyBiomeManualBindingNotice private constructor() : Pass {
    companion object {
        fun select(context: MigrationContext, claimed: Boolean): ForgeLegacyBiomeManualBindingNotice? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeLegacyBiomeManualBindingNotice()
        }
    }

    override val name = "Forge legacy biome listener diagnosis"
    override val order = 15
    override val registeredRuleIds = setOf("forge-native-legacy-biome-manual-binding")
    private val event = "net.minecraftforge.event.world.BiomeLoadingEvent"
    private val bus = "net.minecraftforge.eventbus.api.IEventBus"
    private val priority = "net.minecraftforge.eventbus.api.EventPriority"
    private val priorities = setOf("HIGHEST", "HIGH", "NORMAL", "LOW", "LOWEST")

    override fun analyze(projectDir: Path): PassResult {
        val src = projectDir.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink) || !Files.isDirectory(main, NOFOLLOW_LINKS))
            return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val owners by lazy { sourceOwnersWithCallbackUses(projectDir, main, null, mutableSetOf()) }
        val notes = mutableListOf<String>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val input = Files.readString(file)
                if (event !in input || bus !in input || "addListener" !in input || "::" !in input) continue
                val parsed = parser.parse(input)
                if (!parsed.isSuccessful) continue
                val unit = parsed.result.orElseThrow()
                if (!ForgeJavaLexicalLayout.stableEscapeLayout(input, unit) || !hasBinding(unit)) continue
                val found = owners?.mapTo(mutableSetOf()) { it.javaLookupKey() } ?: continue
                if (listOf(event, bus, priority).any { sourceOwnsQualifiedType(found, it) }) continue
                notes += "${projectDir.relativize(file)}: stock legacy BiomeLoadingEvent method-reference registration has no automatic Forge 1.19.2 replacement; source retained"
            }
        }
        return PassResult(name, emptyList(), skipped = notes)
    }

    override fun apply(projectDir: Path): PassResult = analyze(projectDir)

    private fun hasBinding(unit: CompilationUnit): Boolean {
        fun exact(full: String): Boolean = unit.imports.count {
            !it.isStatic && !it.isAsterisk && it.nameAsString == full
        } == 1 && unit.imports.count { it.name.identifier == full.substringAfterLast('.') } == 1
        if (!exact(event) || !exact(bus)) return false
        val guarded = setOf("BiomeLoadingEvent", "IEventBus", "EventPriority")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString.javaLookupKey() in guarded } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString.javaLookupKey() in guarded } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString.javaLookupKey() in guarded } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString.javaLookupKey() in guarded }) return false
        for (owner in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            if (owner.isInterface || owner.extendedTypes.isNotEmpty()) continue
            val simpleOwner = owner.nameAsString.javaLookupKey()
            if (unit.findAll(VariableDeclarator::class.java).any { it.nameAsString.javaLookupKey() == simpleOwner } ||
                unit.findAll(Parameter::class.java).any { it.nameAsString.javaLookupKey() == simpleOwner } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString.javaLookupKey() == simpleOwner }) continue
            for (registrar in owner.methods) {
                val parameter = registrar.parameters.singleOrNull() ?: continue
                if (parameter.isVarArgs || !parameter.type.plain("IEventBus")) continue
                for (stmt in registrar.body.orElse(null)?.statements.orEmpty()) {
                    val call = stmt.toExpressionStmt().orElse(null)?.expression?.toMethodCallExpr()?.orElse(null) ?: continue
                    if (call.nameAsString != "addListener" || call.typeArguments.isPresent ||
                        call.scope.orElse(null)?.toNameExpr()?.orElse(null)?.nameAsString != parameter.nameAsString) continue
                    val ref = call.arguments.lastOrNull() as? MethodReferenceExpr ?: continue
                    if (ref.scope.toString() != owner.nameAsString || ref.typeArguments.isPresent) continue
                    if (call.arguments.size != 1 && !(call.arguments.size == 2 && exact(priority) &&
                            priorities.any { call.arguments[0].toString() == "EventPriority.$it" })) continue
                    val callback = owner.methods.filter { it.nameAsString.javaLookupKey() == ref.identifier.javaLookupKey() }
                        .singleOrNull() ?: continue
                    val evt = callback.parameters.singleOrNull() ?: continue
                    if (callback.isStatic && callback.type.isVoidType && callback.typeParameters.isEmpty() &&
                        callback.body.isPresent && !evt.isVarArgs && evt.type.plain("BiomeLoadingEvent")) return true
                }
            }
        }
        return false
    }

    private fun Type.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty() && annotations.isEmpty() && typeArguments.isEmpty()
}
