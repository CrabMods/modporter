package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction.REPORT
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/** Exact native target-side receiver witness, explicitly not an inventory of the target compile classpath. */
internal class Forge1165NativeEntityReceiver private constructor(private val solver: CombinedTypeSolver) {
    private val cache = mutableMapOf<String, Boolean>()

    fun supports(field: FieldAccessExpr): Boolean {
        val source = runCatching { field.scope.calculateResolvedType() }.getOrNull() ?: return false
        if (!source.isReferenceType) return false
        val owner = source.asReferenceType().qualifiedName
        return cache.getOrPut(owner) {
            runCatching {
                val target = solver.tryToSolveType(owner)
                target.isSolved && (owner == ENTITY || target.correspondingDeclaration.allAncestors.any {
                    it.qualifiedName == ENTITY
                })
            }.getOrDefault(false)
        }
    }

    fun provesPlayerAlias(source: TypeSolver, alias: Forge1122NativePlayerPositionAlias): Boolean =
        alias.proveNativeRoles(source, solver)

    companion object {
        const val TARGET_ABI_ENV = "MODPORTER_FORGE1165_TARGET_ABI"
        private const val ENTITY = "net.minecraft.entity.Entity"
        private val verified = setOf(
            "4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8",
            "05789667ac7e0a807ca7b5e98917d95b5617d1bd7f0bdcab49b8d49fae01d2d2",
        )

        fun open(path: String): Forge1165NativeEntityReceiver {
            val abi = Path.of(path).toRealPath()
            require(Files.isRegularFile(abi)) { "Target native receiver ABI must be a regular JAR" }
            val md = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(abi).use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    md.update(buffer, 0, n)
                }
            }
            require(HexFormat.of().formatHex(md.digest()) in verified) { "Target named Forge ABI SHA-256 mismatch" }
            JarFile(abi.toFile()).use {
                require(it.getJarEntry("net/minecraft/entity/Entity.class") != null) { "Target native Entity owner is absent" }
            }
            val solver = CombinedTypeSolver(JarTypeSolver(abi), JdkClassFileTypeSolver())
            val entity = solver.solveType(ENTITY)
            for (getter in listOf("getPosX", "getPosY", "getPosZ")) {
                require(entity.declaredMethods.any { it.name == getter && !it.isStatic &&
                    it.numberOfParams == 0 && it.returnType.describe() == "double" }) {
                    "Target exact Entity getter not observed: $getter"
                }
            }
            return Forge1165NativeEntityReceiver(solver)
        }
    }
}

internal object EntityPositionTokenEdits {
    private data class Edit(val start: Int, val end: Int, val replacement: String)

    fun apply(source: String, safe: List<Forge1122EntityPositionReads.Edit>,
              aliases: List<Forge1122NativePlayerPositionAlias.Rename> = emptyList()): String {
        val lineStart = mutableListOf(0)
        var i = 0
        while (i < source.length) {
            when (source[i++]) {
                '\r' -> {
                    if (source.getOrNull(i) == '\n') i++
                    lineStart += i
                }
                '\n' -> lineStart += i
            }
        }
        fun point(span: Range, expected: String, replacement: String): Edit {
            check(span.begin.line == span.end.line) { "Entity position/type token cannot cross source lines" }
            val offset = lineStart[span.begin.line - 1]
            val from = offset + span.begin.column - 1
            val until = offset + span.end.column
            check(from >= 0 && until <= source.length && until > from &&
                source.substring(from, until) == expected) { "Position field token differed from decoded source" }
            check(source.getOrNull(from - 1)?.let { !Character.isJavaIdentifierPart(it) } != false &&
                source.getOrNull(until)?.let { !Character.isJavaIdentifierPart(it) } != false) {
                "Position field token has an unproved identifier boundary"
            }
            return Edit(from,until,replacement)
        }
        val reads = safe.map { (field,getter) -> point(field.name.range.orElseThrow(),field.nameAsString,"$getter()") }
        val edits = (reads + aliases.map { point(it.span,it.old,it.target) }).sortedBy { it.start }
        check(edits.zipWithNext().all { (a, b) -> a.end <= b.start }) { "Position token ranges overlap" }
        val result = StringBuilder(source)
        for (edit in edits.asReversed()) result.replace(edit.start, edit.end, edit.replacement)
        return result.toString()
    }
}

internal class Forge1122EntityPositionPass(
    private val sourceAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val sourceDependencies: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val sourceBinaryAbis: String? = System.getenv(PinnedSourceBinaryAbi.ENV),
    private val stableProducers: Forge1122StableProducerPass? = null,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 native Entity position reads"
    override val order = 88
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private data class Output(val path: Path, val before: ByteArray, val after: ByteArray)
    private data class Stage(val output: Output, val new: Path, val backup: Path)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val outputs = mutableListOf<Output>()
        try {
            val root = projectDir.toRealPath()
            val sources = root.resolve("src/main/java").toRealPath()
            require(Files.isDirectory(sources) && sources.startsWith(root))
            val dependencies = PinnedSourceRoots.read(sourceDependencies)
            require(dependencies.none { it.root == sources })
            val binaryAbis = PinnedSourceBinaryAbi.read(sourceBinaryAbis)
            val nativeSource = JarTypeSolver(Forge1122StatePropertiesPass.verifyAbi(sourceAbi))
            fun sourcesFor(astRoot: Path) = JavaParserTypeSolver(astRoot, ParserConfiguration().setTabSize(1)
                .setCharacterEncoding(UTF_8).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
            val solver = CombinedTypeSolver(nativeSource, sourcesFor(sources))
            dependencies.forEach { solver.add(sourcesFor(it.root)) }
            binaryAbis.forEach { solver.add(JarTypeSolver(it.jar)) }
            solver.add(JdkClassFileTypeSolver())
            val parser = JavaParser(ParserConfiguration().setTabSize(1).setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setSymbolResolver(JavaSymbolSolver(solver)))
            val reparse = JavaParser(ParserConfiguration().setTabSize(1).setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
            val witness = targetAbi?.let { Forge1165NativeEntityReceiver.open(it) }
            val files = Files.walk(sources).use { entries -> entries.filter {
                Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")
            }.sorted().toList() }
            // Preflight all mentions, including declarations in files that do not read a coordinate.
            // Retain only lexical plans; do not keep multiple whole Java ASTs live.
            // The closed callback graph (and only that graph) validates every player type
            // and both target signatures before writing anything. An earlier alias rename
            // would split its declaration transaction. Keep position reads independently guarded.
            val described = stableProducers?.reservesCallbackDescriptors == true
            require(!described || witness == null) { "Competing native player and callback owners" }
            val families = if (described) emptyList() else Forge1122NativePlayerPositionAlias.families
            val verified = families.filter { witness?.provesPlayerAlias(nativeSource,it) == true }.toSet()
            val plans = families.associateWith { mutableMapOf<Path, Pair<String, Forge1122NativePlayerPositionAlias.Plan>>() }
            val held = mutableSetOf<Forge1122NativePlayerPositionAlias>()
            for (file in files) {
                val text = Files.readString(file, UTF_8)
                val candidates = families.filter { text.contains(it.oldSimple) }
                if (candidates.isEmpty()) continue
                val parsed = parser.parse(text)
                for (alias in candidates) {
                    val plan = if (parsed.isSuccessful && parsed.result.isPresent) alias.plan(parsed.result.get())
                        else Forge1122NativePlayerPositionAlias.Plan(emptyList(), "Native alias source could not be parsed")
                    if (plan.held != null || (alias !in verified && plan.renames.isNotEmpty())) {
                        skipped += "$file: " + (plan.held ?: "Exact old and target native player roles not observed: ${alias.oldName}")
                        held += alias
                    }
                    plan.remaining.forEach { skipped += "$file: $it" }
                    if (plan.renames.isNotEmpty()) plans.getValue(alias)[file] = text to plan
                }
            }
            val enabled = families.filter { it in verified && it !in held }
            for (file in files) {
                require(file.toRealPath().startsWith(sources))
                val original = Files.readAllBytes(file)
                val text = UTF_8.newDecoder().onMalformedInput(REPORT).onUnmappableCharacter(REPORT)
                    .decode(ByteBuffer.wrap(original)).toString()
                val active = enabled.associateWith { alias -> plans.getValue(alias)[file]?.let { (expected, plan) ->
                    require(text == expected) { "Native alias source changed during preflight: $file" }
                    plan
                } }
                if (active.values.none { it != null } && !Regex("""\bpos[XYZ]\b""").containsMatchIn(text) && "\\u" !in text) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || parsed.result.isEmpty) {
                    errors += "$file: ${parsed.problems}"
                    continue
                }
                val unit = parsed.result.get()
                if (definesEntity(unit)) {
                    errors += "$file: authored source shadows the authenticated Entity owner"
                    continue
                }
                val plan = Forge1122EntityPositionReads.inspect(unit)
                plan.refused.forEach { (field, reason) -> skipped += "$file:${field.begin.map { it.line }.orElse(0)} $reason: $field" }
                val safe = plan.edits.filter { (field, _) ->
                    val accepted = witness?.supports(field) == true ||
                        active.any { (alias, plan) ->
                            alias.receiverMoves(field,plan) { declarationPath ->
                                val canonical = runCatching { declarationPath.toRealPath() }.getOrNull()
                                plans.getValue(alias)[canonical]?.second
                            }
                        }
                    if (!accepted) skipped += "$file:${field.begin.map { it.line }.orElse(0)} same source receiver has no proved target native Entity API: $field"
                    accepted
                }
                val renames = active.values.filterNotNull().flatMap { it.renames }
                if (safe.isEmpty() && renames.isEmpty()) continue
                val result = EntityPositionTokenEdits.apply(text,safe,renames)
                val syntax = reparse.parse(result)
                if (!syntax.isSuccessful || syntax.result.isEmpty) {
                    errors += "$file: targeted position token edits could not be reparsed: ${syntax.problems}"
                    continue
                }
                for ((field, getter) in safe) changes += Change(file, field.begin.map { it.line }.orElse(0),
                    "Resolved native Entity position read", field.nameAsString, "$getter()", Confidence.HIGH, Forge1122EntityPositionReads.RULE)
                for (rename in renames) changes += Change(file, rename.span.begin.line,
                    "Resolved native player class role", rename.old, rename.target, Confidence.HIGH,
                    if (rename.old.endsWith("EntityPlayerMP")) "forge1122-1165.native-server-player-type"
                    else "forge1122-1165.native-base-player-type")
                outputs += Output(file, original, result.toByteArray(UTF_8))
            }
            dependencies.forEach { it.verify() }
            binaryAbis.forEach { it.verify() }
            if (write && errors.isEmpty()) commit(outputs)
        } catch (e: Exception) {
            errors += e.message ?: e.javaClass.name
            errors += e.suppressed.map { "Rollback: ${it.message ?: it.javaClass.name}" }
        }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors, skipped)
    }

    private fun definesEntity(unit: CompilationUnit): Boolean =
        unit.packageDeclaration.map { it.nameAsString }.orElse("") == "net.minecraft.entity" &&
            unit.types.any { it.nameAsString == "Entity" }

    private fun commit(outputs: List<Output>) {
        val stages = mutableListOf<Stage>()
        val created = mutableListOf<Path>()
        val done = mutableListOf<Stage>()
        val recover = mutableSetOf<Path>()
        try {
            // Stage every output and rollback byte copy before any committed change.
            for (output in outputs) {
                require(Files.readAllBytes(output.path).contentEquals(output.before)) { "Source changed during planning: ${output.path}" }
                val target = Files.createTempFile(output.path.parent, ".modporter-pos-", ".stage").also { created.add(it) }
                val backup = Files.createTempFile(output.path.parent, ".modporter-pos-", ".rollback").also { created.add(it) }
                Files.write(target, output.after)
                Files.write(backup, output.before)
                Files.getFileAttributeView(output.path, java.nio.file.attribute.PosixFileAttributeView::class.java)?.let { v ->
                    val mode = v.readAttributes().permissions()
                    Files.setPosixFilePermissions(target, mode)
                    Files.setPosixFilePermissions(backup, mode)
                }
                stages += Stage(output, target, backup)
            }
            for (stage in stages) {
                require(Files.readAllBytes(stage.output.path).contentEquals(stage.output.before)) { "Source changed before commit: ${stage.output.path}" }
                Files.move(stage.new, stage.output.path, ATOMIC_MOVE, REPLACE_EXISTING)
                done += stage
            }
        } catch (e: Exception) {
            for (stage in done.asReversed()) {
                try {
                    require(Files.readAllBytes(stage.output.path).contentEquals(stage.output.after)) {
                        "Concurrent output edit; recovery copy retained at ${stage.backup}"
                    }
                    Files.move(stage.backup, stage.output.path, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (rollback: Exception) {
                    recover.add(stage.backup)
                    e.addSuppressed(rollback)
                }
            }
            throw e
        } finally {
            for (file in created) if (file !in recover) runCatching { Files.deleteIfExists(file) }
        }
    }
}
