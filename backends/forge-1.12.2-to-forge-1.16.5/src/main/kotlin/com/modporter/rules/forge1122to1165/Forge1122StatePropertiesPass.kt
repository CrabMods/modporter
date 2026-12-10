package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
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
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarFile

internal class Forge1122StatePropertiesPass(
    private val sourceAbiPath: String? = System.getenv(SOURCE_ABI_ENV),
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 BlockState property API"
    override val order = 85

    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(projectDir: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val outputs = mutableListOf<Pair<Path, String>>()
        try {
            val abi = verifyAbi(sourceAbiPath)
            val project = projectDir.toRealPath()
            val source = project.resolve("src/main/java")
            require(Files.isDirectory(source) && source.toRealPath().startsWith(project)) {
                "Select a Java module with a local src/main/java"
            }
            // Authenticated platform owners precede project source; the latter resolves authored types.
            val solver = CombinedTypeSolver(JarTypeSolver(abi), JavaParserTypeSolver(source), ReflectionTypeSolver())
            val parser = JavaParser(ParserConfiguration().setCharacterEncoding(UTF_8)
                .setSymbolResolver(JavaSymbolSolver(solver)))
            val files = Files.walk(source).use { entries ->
                entries.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java") }
                    .sorted().toList()
            }
            for (file in files) {
                require(file.toRealPath().startsWith(project)) { "Java source outside selected project: $file" }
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
                calls.unresolved.forEach { skipped += "$file:${it.begin.map { p -> p.line }.orElse(0)} unresolved: $it" }
                if (calls.edits.isEmpty()) continue

                // Work on original source facts. FQNs are resolved, never inferred from a simple name.
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && TYPES.containsKey(it.nameAsString) }
                val types = unit.findAll(ClassOrInterfaceType::class.java).mapNotNull { node ->
                    val old = runCatching { node.resolve().asReferenceType().qualifiedName }.getOrNull()
                        ?: return@mapNotNull null
                    TYPES[old]?.let { Triple(node, old, it) }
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
                val collision = targets.any { fqn ->
                    val simple = fqn.substringAfterLast('.')
                    simple in declared || occupied.any { it != fqn && it.substringAfterLast('.') == simple }
                }
                if (collision) {
                    errors += "$file: a target native type collides with an authored or imported type"
                    continue
                }
                LexicalPreservingPrinter.setup(unit)
                for ((node, old, new) in types) {
                    if (node.scope.isPresent && node.nameWithScope != old) {
                        errors += "$file: unsupported qualified native type $node"
                        continue
                    }
                    if (node.scope.isPresent) {
                        node.setScope(StaticJavaParser.parseClassOrInterfaceType(new.substringBeforeLast('.')))
                    } else if (imports.none { it.nameAsString == old } && new !in occupied) {
                        // A source wildcard supplied this symbol. Add an explicit target import.
                        unit.addImport(new)
                    }
                    node.setName(new.substringAfterLast('.'))
                }
                imports.forEach { i ->
                    val new = TYPES.getValue(i.nameAsString)
                    if (new in occupied) i.remove() else i.setName(new)
                }
                for ((field, name) in fields) {
                    field.setScope(if ('.' in name) StaticJavaParser.parseExpression(name) else NameExpr(name))
                }
                for ((call, replacement) in calls.edits) changes += Change(
                    file, call.begin.map { it.line }.orElse(0), "Resolved native block state API",
                    call.nameAsString, replacement, Confidence.HIGH, BlockStatePropertyCalls.RULE_ID
                )
                BlockStatePropertyCalls.apply(calls)
                outputs += file to LexicalPreservingPrinter.print(unit)
            }
            // No writes on a refused compiler input or failed source tree scan.
            if (apply && errors.isEmpty()) {
                outputs.forEach { (file, body) -> Files.writeString(file, body, UTF_8) }
            }
        } catch (e: Exception) {
            errors += (e.message ?: e.javaClass.name)
        }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors, skipped)
    }

    companion object {
        const val SOURCE_ABI_ENV = "MODPORTER_FORGE1122_SOURCE_ABI"
        private const val SOURCE_ABI_SHA = "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec"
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
            require(!setting.isNullOrBlank()) { "Set $SOURCE_ABI_ENV to the verified Forge 2859 named native ABI" }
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
            require(java.util.HexFormat.of().formatHex(digest.digest()) == SOURCE_ABI_SHA) {
                "The Forge 1.12.2 named source ABI does not match the verified Forge 2859 SHA-256"
            }
            JarFile(path.toFile()).use { jar ->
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
