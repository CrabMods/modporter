package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * AST + symbol-ownership pass converting Yarn-mapped Minecraft 1.21.1 references
 * to official Mojang 1.21.1 names using the pinned Intermediary/Yarn/ProGuard join.
 * Official Mojang-mapped Fabric 1.21.1 inputs pass through untouched (no-op).
 * Never runs blind regex on source text, comments, or unrelated user symbols.
 */
internal class FabricToNeoForge1211MappingPass(
    private val sdk: FabricToNeoForge1211SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> NeoForge 1.21.1 Yarn-to-Mojang Mapping"
    override val order = 10

    override val registeredRuleIds = setOf(
        "f2n.1211.mapping.class-rename",
        "f2n.1211.mapping.method-rename",
        "f2n.1211.mapping.field-rename",
        "f2n.1211.mapping.refusal-ambiguous-mode",
        "f2n.1211.mapping.refusal-missing-tables",
    )

    override fun isApplicable(projectDir: Path): Boolean =
        FabricToNeoForge1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "neoforge@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeoForge1211ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode == FabricToNeoForge1211ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(
                RuleRefusal(
                    "f2n.1211.mapping.refusal-ambiguous-mode",
                    root.resolve("build.gradle"),
                    1,
                    "Ambiguous mapping mode: build.gradle declares both Yarn and officialMojangMappings."
                )
            )
            return PassResult(name, changes, refusals = refusals, notes = notes, registeredRuleIds = registeredRuleIds)
        }

        if (info.mappingMode == FabricToNeoForge1211ProjectLayout.MappingMode.OFFICIAL) {
            notes.add(ReportNote("Mapping", "Source project uses Official Mojang mappings; Yarn->Mojang pass is a no-op."))
            return PassResult(name, changes, refusals = refusals, notes = notes, registeredRuleIds = registeredRuleIds)
        }

        val tables = sdk.mappings
        if (!tables.loaded) {
            refusals.add(
                RuleRefusal(
                    "f2n.1211.mapping.refusal-missing-tables",
                    root.resolve("build.gradle"),
                    1,
                    "Yarn->Mojang mapping tables are missing from --sdk-lock source classpath (need intermediary-1.21.1, yarn-1.21.1, mojang-client-mappings-1.21.1.txt)."
                )
            )
            return PassResult(name, changes, refusals = refusals, notes = notes, registeredRuleIds = registeredRuleIds)
        }

        val sourceSolver = sdk.createSourceSolver(info)
        val parserConfig = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        if (sourceSolver != null) {
            parserConfig.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        }
        val parser = JavaParser(parserConfig)

        for (javaFile in info.allJavaFiles) {
            val orig = javaFile.readText(UTF_8)
            val parseRes = parser.parse(orig)
            val cu = parseRes.result.orElse(null)
            if (cu == null) {
                notes.add(ReportNote("Mapping", "Skipped unparseable Java file ${javaFile.fileName} during mapping pass: ${parseRes.problems.firstOrNull()?.message}"))
                continue
            }

            // First resolve imported class map so AST type references can match safely even if solver misses an external type
            val importedYarnToMoj = linkedMapOf<String, String>()
            val simpleNameToYarn = linkedMapOf<String, String>()
            var fileModified = false

            // 1. Rewrite method calls & field accesses BEFORE class imports/types so symbol resolver still sees Yarn source types
            val pendingMethodRenames = mutableListOf<Pair<MethodCallExpr, String>>()
            val pendingFieldRenames = mutableListOf<Pair<FieldAccessExpr, String>>()
            val pendingNameFieldRenames = mutableListOf<Pair<NameExpr, String>>()

            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                val ownerFqn = runCatching { resolved.declaringType().qualifiedName }.getOrNull() ?: continue
                val oldName = call.nameAsString
                val mapped = tables.resolveMethod(ownerFqn, oldName) ?: continue
                if (mapped != oldName) {
                    pendingMethodRenames.add(call to mapped)
                }
            }

            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val resolved = runCatching { fa.resolve() }.getOrNull() ?: continue
                if (!resolved.isField) continue
                val ownerFqn = runCatching { resolved.asField().declaringType().qualifiedName }.getOrNull() ?: continue
                val oldName = fa.nameAsString
                val mapped = tables.resolveField(ownerFqn, oldName) ?: continue
                if (mapped != oldName) {
                    pendingFieldRenames.add(fa to mapped)
                }
            }

            for (ne in cu.findAll(NameExpr::class.java)) {
                val resolved = runCatching { ne.resolve() }.getOrNull() ?: continue
                if (!resolved.isField) continue
                val ownerFqn = runCatching { resolved.asField().declaringType().qualifiedName }.getOrNull() ?: continue
                val oldName = ne.nameAsString
                val mapped = tables.resolveField(ownerFqn, oldName) ?: continue
                if (mapped != oldName) {
                    pendingNameFieldRenames.add(ne to mapped)
                }
            }

            for ((call, mapped) in pendingMethodRenames) {
                val old = call.nameAsString
                val line = call.begin.map { it.line }.orElse(1)
                call.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn method '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.method-rename"))
                accepted.add("f2n.1211.mapping.method-rename")
                fileModified = true
            }
            for ((fa, mapped) in pendingFieldRenames) {
                val old = fa.nameAsString
                val line = fa.begin.map { it.line }.orElse(1)
                fa.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn field '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.field-rename"))
                accepted.add("f2n.1211.mapping.field-rename")
                fileModified = true
            }
            for ((ne, mapped) in pendingNameFieldRenames) {
                val old = ne.nameAsString
                val line = ne.begin.map { it.line }.orElse(1)
                ne.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn field '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.field-rename"))
                accepted.add("f2n.1211.mapping.field-rename")
                fileModified = true
            }

            // 2. Collect & rewrite imports
            for (imp in cu.imports) {
                val impName = imp.nameAsString
                if (imp.isAsterisk) continue
                if (imp.isStatic) {
                    val lastDot = impName.lastIndexOf('.')
                    if (lastDot <= 0) continue
                    val owner = impName.substring(0, lastDot)
                    val member = impName.substring(lastDot + 1)
                    val mojOwner = resolveYarnClassName(owner, tables)
                    val mojMember = tables.resolveField(owner, member) ?: tables.resolveMethod(owner, member)
                    val newOwner = mojOwner ?: owner
                    val newMember = mojMember ?: member
                    val newImp = "$newOwner.$newMember"
                    if (newImp != impName) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.setName(newImp)
                        changes.add(Change(javaFile, line, "Map Yarn static import -> Mojang", impName, newImp, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                        accepted.add("f2n.1211.mapping.class-rename")
                        fileModified = true
                    }
                    continue
                }
                val moj = resolveYarnClassName(impName, tables) ?: continue
                importedYarnToMoj[impName] = moj
                simpleNameToYarn[impName.substringAfterLast('.')] = impName
                if (moj != impName) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    imp.setName(moj)
                    changes.add(Change(javaFile, line, "Map Yarn class import -> Mojang", impName, moj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    accepted.add("f2n.1211.mapping.class-rename")
                    fileModified = true
                }
            }

            // 3. Rewrite simple and qualified ClassOrInterfaceType references matching mapped Yarn classes
            for (typeNode in cu.findAll(ClassOrInterfaceType::class.java)) {
                val scope = typeNode.scope.orElse(null)
                if (scope == null) {
                    val oldSimple = typeNode.nameAsString
                    val yarnFqn = simpleNameToYarn[oldSimple] ?: continue
                    val mojFqn = importedYarnToMoj[yarnFqn] ?: continue
                    val newSimple = mojFqn.substringAfterLast('.').substringAfterLast('$')
                    if (newSimple != oldSimple) {
                        val line = typeNode.begin.map { it.line }.orElse(1)
                        typeNode.setName(newSimple)
                        changes.add(Change(javaFile, line, "Map Yarn type '$oldSimple' -> Mojang '$newSimple'", oldSimple, newSimple, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                        accepted.add("f2n.1211.mapping.class-rename")
                        fileModified = true
                    }
                } else {
                    val full = typeNode.nameWithScope
                    val moj = resolveYarnClassName(full, tables) ?: continue
                    if (moj != full) {
                        val line = typeNode.begin.map { it.line }.orElse(1)
                        typeNode.replace(parser.parseClassOrInterfaceType(moj).result.orElse(typeNode))
                        changes.add(Change(javaFile, line, "Map Yarn FQN type '$full' -> Mojang '$moj'", full, moj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                        accepted.add("f2n.1211.mapping.class-rename")
                        fileModified = true
                    }
                }
            }

            // 4. Rewrite static class qualifier NameExprs (e.g., MathHelper.floor -> Mth.floor)
            for (ne in cu.findAll(NameExpr::class.java)) {
                val parent = ne.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) !== ne) continue
                if (parent is FieldAccessExpr && parent.scope !== ne) continue
                if (parent !is MethodCallExpr && parent !is FieldAccessExpr) continue
                val oldSimple = ne.nameAsString
                val yarnFqn = simpleNameToYarn[oldSimple] ?: continue
                val mojFqn = importedYarnToMoj[yarnFqn] ?: continue
                val newSimple = mojFqn.substringAfterLast('.').substringAfterLast('$')
                if (newSimple != oldSimple) {
                    val line = ne.begin.map { it.line }.orElse(1)
                    ne.setName(newSimple)
                    changes.add(Change(javaFile, line, "Map Yarn class qualifier '$oldSimple' -> Mojang '$newSimple'", oldSimple, newSimple, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    accepted.add("f2n.1211.mapping.class-rename")
                    fileModified = true
                }
            }

            if (fileModified && write) {
                javaFile.writeText(cu.toString(), UTF_8)
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            notes = notes,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun resolveYarnClassName(fqn: String, tables: FabricToNeoForge1211SdkContext.MappingTables): String? {
        tables.resolveClass(fqn)?.let { return it }
        // Support nested classes written with dots (e.g., Outer.Inner -> Outer$Inner)
        val parts = fqn.split('.')
        for (i in parts.size - 1 downTo 1) {
            val candidate = parts.subList(0, i).joinToString(".") + "$" + parts.subList(i, parts.size).joinToString("$")
            val mapped = tables.resolveClass(candidate)
            if (mapped != null) {
                return mapped.replace('$', '.')
            }
        }
        return null
    }
}
