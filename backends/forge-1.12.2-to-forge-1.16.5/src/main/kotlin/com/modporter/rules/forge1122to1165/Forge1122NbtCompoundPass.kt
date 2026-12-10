package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Verified native compound accessor family only. Does not rewrite tag keys, persisted formats,
 * compressed IO, UUID/long-array encoding, or inventory schema. Experimental route.
 */
internal class Forge1122NbtCompoundPass(
    private val sdk: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val dependencyManifest: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV)
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 typed NBT compound access"
    override val order = 86
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val output = mutableListOf<Pair<Path, String>>()
        try {
            val project = projectDir.toRealPath()
            val sources = project.resolve("src/main/java").toRealPath()
            require(Files.isDirectory(sources) && sources.startsWith(project))
            val solver = CombinedTypeSolver()
            solver.add(JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(sdk)))
            solver.add(JavaParserTypeSolver(sources))
            val dependencies = PinnedSourceRoots.read(dependencyManifest)
            require(dependencies.none { it.root == sources })
            dependencies.forEach { solver.add(JavaParserTypeSolver(it.root)) }
            solver.add(ReflectionTypeSolver())
            val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8)
                .setSymbolResolver(JavaSymbolSolver(solver)))
            val files = Files.walk(sources).use { paths -> paths.filter {
                Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
            }.sorted().toList() }
            for (file in files) {
                require(file.toRealPath().startsWith(sources))
                val parsed = parser.parse(file)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    errors += "$file: ${parsed.problems}"
                    continue
                }
                val unit = parsed.result.get()
                val packageName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                if (unit.types.any { "$packageName.${it.nameAsString}" in types }) {
                    errors += "$file: authored declaration shadows a native NBT owner"
                    continue
                }
                val plan = NbtCompoundCalls.inspect(unit)
                plan.refused.forEach { (call, reason) -> skipped += "$file:${call.begin.map { it.line }.orElse(0)} $reason: $call" }
                if (plan.edits.isEmpty()) continue

                val oldImports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in types }
                val importedSimple = oldImports.map { it.nameAsString.substringAfterLast('.') }.toSet()
                val otherImports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it !in oldImports }
                    .map { it.nameAsString }.toSet()
                val authored = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                val unresolved = mutableListOf<ClassOrInterfaceType>()
                val typeEdits = unit.findAll(ClassOrInterfaceType::class.java).mapNotNull { type ->
                    // Java has no type-import aliases. Other terminal names cannot bind either native owner.
                    if (type.nameAsString !in nativeCompoundSimpleNames) return@mapNotNull null
                    val from = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (from == null) {
                        if (type.nameWithScope in types || (!type.scope.isPresent && type.nameAsString in importedSimple)) unresolved += type
                        return@mapNotNull null
                    }
                    types[from]?.let { Triple(type, from, it) }
                }
                if (unresolved.isNotEmpty() || typeEdits.any { (node, old, _) -> node.scope.isPresent && node.nameWithScope != old }) {
                    skipped += "$file: unresolved or unsupported compound type spelling; this file was not edited"
                    continue
                }
                val qualify = types.values.filterTo(mutableSetOf()) { target ->
                    val short = target.substringAfterLast('.')
                    short in authored || otherImports.any { it != target && it.substringAfterLast('.') == short }
                }
                if (qualify.isNotEmpty() && ("net" in authored || otherImports.any { it.substringAfterLast('.') == "net" })) {
                    skipped += "$file: qualified target compound type collides with an authored type named net"
                    continue
                }
                LexicalPreservingPrinter.setup(unit)
                for ((node, from, target) in typeEdits.asReversed()) {
                    val useQualified = node.scope.isPresent || target in qualify
                    val replacement = StaticJavaParser.parseClassOrInterfaceType(if (useQualified) target else target.substringAfterLast('.'))
                    node.typeArguments.ifPresent { list ->
                        val copied = NodeList<Type>()
                        list.forEach { copied.add(it.clone()) }
                        replacement.setTypeArguments(copied)
                    }
                    val annotations = NodeList<AnnotationExpr>()
                    node.annotations.forEach { annotations.add(it.clone()) }
                    replacement.setAnnotations(annotations)
                    if (!useQualified && target !in otherImports && oldImports.none { it.nameAsString == from }) unit.addImport(target)
                    check(node.replace(replacement)) { "Could not preserve resolved type at $file" }
                }
                for (old in oldImports) {
                    val target = types.getValue(old.nameAsString)
                    if (target in qualify || target in otherImports) old.remove() else old.setName(target)
                }
                for ((call, replacement) in plan.edits) {
                    changes += Change(file, call.begin.map { it.line }.orElse(0), "Resolved native NBT compound", call.nameAsString,
                        replacement, Confidence.HIGH, NbtCompoundCalls.RULE)
                    call.setName(replacement)
                }
                output += file to LexicalPreservingPrinter.print(unit)
            }
            dependencies.forEach { it.verify() }
            if (write && errors.isEmpty()) output.forEach { (path, value) -> Files.writeString(path, value, UTF_8) }
        } catch (e: Exception) {
            errors += e.message ?: e.javaClass.name
        }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors, skipped)
    }

    companion object {
        private val types = mapOf(
            NbtCompoundCalls.OWNER to "net.minecraft.nbt.CompoundNBT",
            "net.minecraft.nbt.NBTBase" to "net.minecraft.nbt.INBT",
        )
        private val nativeCompoundSimpleNames = types.keys.map { it.substringAfterLast('.') }.toSet()
    }
}
