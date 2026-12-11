package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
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
import com.modporter.core.pipeline.RuleExecution
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarFile

internal class Forge1122StatePropertiesPass(
    private val sourceAbiPath: String? = System.getenv(SOURCE_ABI_ENV),
    private val sourceDependencyManifest: String? = System.getenv(SOURCE_DEPENDENCIES_ENV),
    private val snowTarget: String? = null,
    private val snowGuava: String? = System.getenv(Forge1122ClosedSnowStateStage.GUAVA_ENV),
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 BlockState property API"
    override val order = 85
    override val registeredRuleIds = if (snowTarget != null) setOf(Forge1122ClosedSnowStateStage.RULE) else emptySet()

    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val outputs = mutableListOf<Pair<Path, String>>()
        val snowMatches = RuleExecution()
        try {
            val abi = verifyAbi(sourceAbiPath)
            val project = projectDir.toRealPath()
            val source = project.resolve("src/main/java")
            require(Files.isDirectory(source) && source.toRealPath().startsWith(project)) {
                "Select a Java module with a local src/main/java"
            }
            // Authenticated platform owners precede project source; the latter resolves authored types.
            val dependencyRoots = PinnedSourceRoots.read(sourceDependencyManifest)
            require(dependencyRoots.none { it.root == source.toRealPath() }) { "Dependency manifest repeats project Java source" }
            val solver = CombinedTypeSolver()
            solver.add(JarTypeSolver(abi))
            solver.add(JavaParserTypeSolver(source))
            dependencyRoots.forEach { solver.add(JavaParserTypeSolver(it.root)) }
            solver.add(ReflectionTypeSolver())
            val snow = snowTarget?.let { Forge1122ClosedSnowStateStage(sourceAbiPath,it,snowGuava,sourceDependencyManifest,source) }
            val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8)
                .setSymbolResolver(JavaSymbolSolver(solver)))
            val files = Files.walk(source).use { entries ->
                entries.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }
                    .sorted().toList()
            }
            for (file in files) {
                require(file.toRealPath().startsWith(project)) { "Java source outside selected project: $file" }
                if (snow != null) {
                    val bytes=Files.readAllBytes(file)
                    val raw=bytes.decodeToString(throwOnInvalidSequence=true)
                    if (Forge1122ClosedSnowStateStage.candidate(raw)) {
                        val hit=snowMatches.match(Forge1122ClosedSnowStateStage.RULE,file,1)
                        val proposed=runCatching { snow.plan(file,bytes,raw) }
                        val plan=proposed.getOrNull()
                        if (plan==null) {
                            hit.refuse(proposed.exceptionOrNull()?.message ?: "closed native Snow state proof failed")
                        } else {
                            val installed=runCatching { if(apply) snow.install(plan) }
                            if(installed.isSuccess) {
                                hit.accept()
                                changes += Change(file,1,"Closed native Snow property and state readback",
                                    "BlockSnow.LAYERS+withProperty/getValue","SnowBlock.LAYERS+with/get",
                                    Confidence.HIGH,Forge1122ClosedSnowStateStage.RULE)
                            } else hit.refuse(installed.exceptionOrNull()?.message ?: "Snow state source install failed")
                        }
                        continue
                    }
                }
                val parsed = parser.parse(file)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    errors += "$file: ${parsed.problems.joinToString("; ")}"
                    continue
                }
                val unit = parsed.result.get()
                val packageName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                if (unit.types.any { "$packageName.${it.nameAsString}" in TYPES }) {
                    errors += "$file: authored source defines an authenticated native owner; refusing shadowing"
                    continue
                }
                val calls = BlockStatePropertyCalls.inspect(unit)
                calls.unlisted.forEach {
                    skipped += "$file:${it.begin.map { p -> p.line }.orElse(0)} native unlisted model state requires a separate IModelData migration: ${it.nameAsString}"
                }
                calls.unresolved.forEach { skipped += "$file:${it.begin.map { p -> p.line }.orElse(0)} unresolved: $it" }
                if (calls.edits.isEmpty()) continue

                // Work on original source facts. FQNs are resolved, never inferred from a simple name.
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && TYPES.containsKey(it.nameAsString) }
                val importedOldSimple = imports.map { it.nameAsString.substringAfterLast('.') }.toSet()
                val unresolvedNativeTypes = mutableListOf<ClassOrInterfaceType>()
                val types = unit.findAll(ClassOrInterfaceType::class.java).mapNotNull { node ->
                    val old = runCatching { node.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (old == null) {
                        // An explicit old import/spelling is evidence of a dependency edge, not proof of ownership.
                        if (node.nameWithScope in TYPES || (!node.scope.isPresent && node.nameAsString in importedOldSimple)) {
                            unresolvedNativeTypes += node
                        }
                        return@mapNotNull null
                    }
                    TYPES[old]?.let { Triple(node, old, it) }
                }
                if (unresolvedNativeTypes.isNotEmpty()) {
                    unresolvedNativeTypes.forEach { type ->
                        skipped += "$file:${type.begin.map { it.line }.orElse(0)} unresolved native type dependency: $type"
                    }
                    continue
                }
                val fields = unit.findAll(FieldAccessExpr::class.java).mapNotNull { field ->
                    if (field.nameAsString != "OPEN") return@mapNotNull null
                    val old = runCatching { field.resolve().asField().declaringType().qualifiedName }.getOrNull()
                    if (old != TRAPDOOR) return@mapNotNull null
                    val scope = field.scope
                    val imported = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == TRAPDOOR }
                    if (scope.isNameExpr && scope.asNameExpr().nameAsString == "BlockTrapDoor" && imported) {
                        field to "TrapDoorBlock"
                    } else if (scope.toString() == TRAPDOOR) {
                        field to "net.minecraft.block.TrapDoorBlock"
                    } else null
                }

                val occupied = unit.imports.filter { !it.isStatic && !it.isAsterisk && it !in imports }
                    .map { it.nameAsString }.toSet()
                val declared = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                val targets = (types.map { it.third } + imports.mapNotNull { TYPES[it.nameAsString] } +
                    fields.map { "net.minecraft.block.TrapDoorBlock" }).toSet()
                val qualify = targets.filterTo(mutableSetOf()) { fqn ->
                    val simple = fqn.substringAfterLast('.')
                    simple in declared || occupied.any { it != fqn && it.substringAfterLast('.') == simple }
                }
                if (qualify.isNotEmpty() && ("net" in declared || occupied.any { it.substringAfterLast('.') == "net" })) {
                    skipped += "$file: native target qualification conflicts with a source type named net"
                    continue
                }
                if (types.any { (node, old, _) -> node.scope.isPresent && node.nameWithScope != old }) {
                    skipped += "$file: unsupported resolved native qualified type syntax"
                    continue
                }

                LexicalPreservingPrinter.setup(unit)
                // Children first so replacing a generic parent does not discard an already planned child.
                for ((node, old, new) in types.asReversed()) {
                    val fullyQualified = node.scope.isPresent || new in qualify
                    if (!fullyQualified && imports.none { it.nameAsString == old } && new !in occupied) {
                        unit.addImport(new) // Original use resolved through a wildcard.
                    }
                    val spelling = if (fullyQualified) new else new.substringAfterLast('.')
                    val replacement = StaticJavaParser.parseClassOrInterfaceType(spelling)
                    node.typeArguments.ifPresent { arguments ->
                        val cloned = NodeList<com.github.javaparser.ast.type.Type>()
                        arguments.forEach { cloned.add(it.clone()) }
                        replacement.setTypeArguments(cloned)
                    }
                    val annotations = NodeList<com.github.javaparser.ast.expr.AnnotationExpr>()
                    node.annotations.forEach { annotations.add(it.clone()) }
                    replacement.setAnnotations(annotations)
                    check(node.replace(replacement)) { "Could not replace resolved native type $old in $file" }
                }
                imports.forEach { i ->
                    val new = TYPES.getValue(i.nameAsString)
                    if (new in qualify || new in occupied) i.remove() else i.setName(new)
                }
                for ((field, name) in fields) {
                    val spelling = if ("net.minecraft.block.TrapDoorBlock" in qualify) {
                        "net.minecraft.block.TrapDoorBlock"
                    } else name
                    field.setScope(if ('.' in spelling) StaticJavaParser.parseExpression(spelling) else NameExpr(spelling))
                }
                for ((call, replacement) in calls.edits) changes += Change(
                    file, call.begin.map { it.line }.orElse(0), "Resolved native block state API",
                    call.nameAsString, replacement, Confidence.HIGH, BlockStatePropertyCalls.RULE_ID
                )
                BlockStatePropertyCalls.apply(calls)
                outputs += file to LexicalPreservingPrinter.print(unit)
            }
            // No writes on a refused compiler input or failed source tree scan.
            dependencyRoots.forEach { it.verify() }
            if (apply && errors.isEmpty()) {
                outputs.forEach { (file, body) -> Files.writeString(file, body, UTF_8) }
            }
        } catch (e: Exception) {
            errors += (e.message ?: e.javaClass.name)
        }
        return snowMatches.recordIn(PassResult(name, if (errors.isEmpty()) changes
            else changes.filter { it.ruleId == Forge1122ClosedSnowStateStage.RULE }, errors, skipped))
    }

    companion object {
        const val SOURCE_ABI_ENV = "MODPORTER_FORGE1122_SOURCE_ABI"
        const val SOURCE_DEPENDENCIES_ENV = "MODPORTER_FORGE1122_SOURCE_DEPENDENCIES"
        private const val SERVER_ABI_SHA = "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec"
        private const val CLIENT_ABI_SHA = "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        // Stock legacy Forge 2705 / MCP snapshot_20171003, without project-defined AT.
        private const val CLEAN_2705_ABI_SHA = "f0c78da010760ecf49df8ccde5d105a2a6a510c7770dc680a4ab1f1707579d2f"
        private const val TRAPDOOR = "net.minecraft.block.BlockTrapDoor"
        private val TYPES = mapOf(
            "net.minecraft.block.state.IBlockState" to "net.minecraft.block.BlockState",
            "net.minecraft.block.properties.IProperty" to "net.minecraft.state.Property",
            "net.minecraft.world.IBlockAccess" to "net.minecraft.world.IBlockReader",
            "net.minecraft.block.properties.PropertyDirection" to "net.minecraft.state.DirectionProperty",
            "net.minecraft.util.EnumFacing" to "net.minecraft.util.Direction",
            TRAPDOOR to "net.minecraft.block.TrapDoorBlock",
        )

        fun verifyAbi(setting: String?): Path {
            require(!setting.isNullOrBlank()) { "Set $SOURCE_ABI_ENV to the verified Forge 1.12.2 named native ABI" }
            val path = Path.of(setting).toRealPath()
            require(Files.isRegularFile(path)) { "Source ABI must be a regular JAR" }
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path).use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            val actualSha = java.util.HexFormat.of().formatHex(digest.digest())
            require(actualSha in setOf(SERVER_ABI_SHA, CLIENT_ABI_SHA, CLEAN_2705_ABI_SHA)) {
                "The Forge 1.12.2 named source ABI does not match a verified named Forge 1.12.2 SHA-256"
            }
            JarFile(path.toFile()).use { jar ->
                if (actualSha == CLIENT_ABI_SHA || actualSha == CLEAN_2705_ABI_SHA) {
                    require(jar.getJarEntry("net/minecraft/block/Block\$1.class") != null) { "Missing authentic client Block nested class" }
                }
                for (owner in TYPES.keys) {
                    require(jar.getJarEntry(owner.replace('.', '/') + ".class") != null) {
                        "Missing authenticated source owner $owner"
                    }
                }
            }
            return path
        }
    }
}
