package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.IdentityHashMap

/** A closed external library ABI transition. No project identity, resource IDs, or class names are built into the engine. */
internal data class RegistryDecodeFactoryEdge(
    val registryOwner: String,
    val registryName: String,
    val oldRegisterDescriptor: String,
    val newRegisterDescriptor: String,
    val stableStatInterface: String,
    val oldCodecOwner: String
)

internal class Forge1165RegistryDecodeFactoryPass(
    private val inputs: Path?,
    private val edges: List<RegistryDecodeFactoryEdge>
) : Pass {
    override val name = "Forge typed registry decoder factory"
    override val order = 3
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    private val oldBuffer = "net.minecraft.network.PacketBuffer"
    private val newBuffer = "net.minecraft.network.FriendlyByteBuf"
    private val oldWire = "(Lnet/minecraft/network/PacketBuffer;)V"
    private val newWire = "(Lnet/minecraft/network/FriendlyByteBuf;)V"
    private val wireMethods = mapOf(
        "readInt" to "()I", "readFloat" to "()F",
        "writeInt" to "(I)Lio/netty/buffer/ByteBuf;", "writeFloat" to "(F)Lio/netty/buffer/ByteBuf;"
    )
    private val factoryName = "modporterDecodeRegisteredValue"

    private fun pinned(dir: Path, name: String): Path {
        val jar = dir.resolve(name)
        val sidecar = dir.resolve(name + ".sha256")
        require(Files.isRegularFile(jar, NOFOLLOW_LINKS) && Files.isRegularFile(sidecar, NOFOLLOW_LINKS))
        val expected = Files.readString(sidecar).trim()
        require(expected.matches(Regex("[a-f0-9]{64}"))) { "Invalid named API SHA-256 receipt: " + name }
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(jar).use { stream ->
            val b = ByteArray(65536)
            while (true) {
                val read = stream.read(b)
                if (read < 0) break
                digest.update(b, 0, read)
            }
        }
        require(HexFormat.of().formatHex(digest.digest()) == expected) { "Named API digest mismatch: " + name }
        return jar
    }

    private fun matches(m: ResolvedMethodDeclaration, owner: String, n: String, d: String) =
        m.declaringType().qualifiedName == owner && m.name == n && m.toDescriptor() == d &&
            !m.isStatic && m.accessSpecifier() == AccessSpecifier.PUBLIC

    private class SourceUnit(val file: Path, val unit: CompilationUnit)
    private data class Registration(val unit: SourceUnit, val call: MethodCallExpr, val edge: RegistryDecodeFactoryEdge,
                                    val clazz: String, val classLiteralType: String)
    private data class Port(val unit: SourceUnit, val type: ClassOrInterfaceDeclaration,
                            val encode: MethodDeclaration, val decode: MethodDeclaration, val registration: Registration)

    private fun run(project: Path, write: Boolean): PassResult {
        if (edges.isEmpty()) return PassResult(name, emptyList())
        val src = project.resolve("src")
        val main = src.resolve("main")
        val java = main.resolve("java")
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val api = inputs?.resolve("forge1165to1182") ?: return PassResult(name, emptyList(), skipped =
            listOf("Registry factory requires --named-api-inputs with source and target named API receipts"))
        return try {
            require(listOf(src, main, java).none(Files::isSymbolicLink)) { "Noncanonical source roots" }
            val oldJar = JarTypeSolver(pinned(api, "source-named.jar"))
            val newJar = JarTypeSolver(pinned(api, "target-named.jar"))
            val additionalSources = Files.list(src).use { dirs ->
                dirs.filter { it != main }.anyMatch { candidate ->
                    val extra = candidate.resolve("java")
                    Files.isDirectory(extra, NOFOLLOW_LINKS) && Files.walk(extra).use { files ->
                        files.anyMatch { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                    }
                }
            }
            require(!additionalSources) { "Additional conventional Java source sets are not proven closed" }
            val local = JavaParserTypeSolver(java)
            val source = CombinedTypeSolver(local, oldJar, ReflectionTypeSolver())
            // Attach a parent containing the real Java runtime types. Project types must not shadow external proofs.
            val target = CombinedTypeSolver(newJar, ReflectionTypeSolver())
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(source)))
            val units = Files.walk(java).use { paths ->
                paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                    .sorted().map { file ->
                        val parsed = parser.parse(file)
                        require(parsed.isSuccessful) { "Unparseable source: " + file }
                        SourceUnit(file, LexicalPreservingPrinter.setup(parsed.result.orElseThrow()))
                    }.toList()
            }

            val registrations = mutableListOf<Registration>()
            for (u in units) for (call in u.unit.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.size != 2 || edges.none { it.registryName == call.nameAsString }) continue
                val old = call.resolve()
                val edge = edges.singleOrNull { matches(old, it.registryOwner, it.registryName, it.oldRegisterDescriptor) } ?: continue
                require(!local.tryToSolveType(edge.registryOwner).isSolved &&
                    !local.tryToSolveType(edge.oldCodecOwner).isSolved &&
                    !local.tryToSolveType(edge.stableStatInterface).isSolved &&
                    !local.tryToSolveType(oldBuffer).isSolved && !local.tryToSolveType(newBuffer).isSolved) {
                    "Project shadows registered external API types"
                }
                val registry = target.solveType(edge.registryOwner)
                val method = registry.declaredMethods.singleOrNull {
                    matches(it, edge.registryOwner, edge.registryName, edge.newRegisterDescriptor)
                } ?: error("Missing unique target factory registration: " + edge.registryOwner)
                val f = method.getParam(2).type.asReferenceType()
                require(f.qualifiedName == "java.util.function.Function" && f.typeParametersValues().size == 2 &&
                    f.typeParametersValues().first().describe() == newBuffer) { "Unproven factory generic input" }
                require(edge.oldRegisterDescriptor.endsWith(")V") && edge.newRegisterDescriptor ==
                    edge.oldRegisterDescriptor.removeSuffix(")V") + "Ljava/util/function/Function;)V") {
                    "Target registry does not append exactly one factory to existing metadata"
                }
                val token = call.getArgument(1) as? ClassExpr ?: error("Dynamic registration class token")
                val clazz = token.type.resolve().asReferenceType().qualifiedName
                val df = call.getArgument(0) as? FieldAccessExpr ?: error("Default instance expression not closed")
                val dfDecl = df.resolve().asField()
                // Jar/project symbol resolution can return declarations from the type solver's own
                // unconfigured AST. Resolve source expressions only in the configured parser's units.
                val parsedOwner = units.flatMap { u ->
                    u.unit.findAll(ClassOrInterfaceDeclaration::class.java)
                        .filter { it.fullyQualifiedName.orElse("") == clazz }
                }.singleOrNull() ?: error("Default instance owner absent or ambiguous in source units: " + clazz)
                val field = parsedOwner.fields.singleOrNull { f -> f.variables.any { it.nameAsString == df.nameAsString } }
                    ?: error("Default instance field declaration unknown")
                val variable = field.variables.singleOrNull { it.nameAsString == df.nameAsString }
                    ?: error("Default instance variable not unique")
                val creation = variable.initializer.orElse(null) as? ObjectCreationExpr
                    ?: error("Default instance construction escapes closure")
                require(dfDecl.declaringType().qualifiedName == clazz && field.isFinal && field.isStatic &&
                    dfDecl.type.describe() == clazz && creation.anonymousClassBody.isEmpty &&
                    creation.type.resolve().asReferenceType().qualifiedName == clazz) {
                    "Class token and default instance disagree: " + clazz
                }
                registrations += Registration(u, call, edge, clazz, token.type.toString())
            }
            if (registrations.isEmpty()) return PassResult(name, emptyList())
            require(registrations.groupBy { it.clazz }.values.all { it.size == 1 }) {
                "A class is registered through multiple factory paths"
            }

            // Outside direct legacy callback dispatch is not rewritten by this initial tranche.
            val allowedOwners = registrations.flatMap { listOf(it.clazz, it.edge.oldCodecOwner, it.edge.stableStatInterface) }.toSet()
            val classes = registrations.map { it.clazz }.toSet()
            val tokens = IdentityHashMap<ClassExpr, Boolean>()
            registrations.forEach { tokens[it.call.getArgument(1) as ClassExpr] = true }
            for (u in units) {
                for (tok in u.unit.findAll(ClassExpr::class.java)) {
                    if (tok in tokens || tok.type.toString().substringAfterLast('.') !in classes.map { it.substringAfterLast('.') }) continue
                    val other = tok.type.resolve().asReferenceType().qualifiedName
                    require(other !in classes) { "Registered class token escapes closed graph: " + tok }
                }
                for (ref in u.unit.findAll(MethodReferenceExpr::class.java).filter { ref -> edges.any { it.registryName == ref.identifier } }) {
                    val m = ref.resolve()
                    require(edges.none { matches(m, it.registryOwner, it.registryName, it.oldRegisterDescriptor) }) {
                        "Legacy registration escapes as a method reference: " + ref
                    }
                }
                for (call in u.unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "decode" }) {
                    val m = call.resolve()
                    require(m.declaringType().qualifiedName !in allowedOwners || m.toDescriptor() != oldWire) {
                        "Legacy decode remains directly referenced: " + call
                    }
                }
                for (ref in u.unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in setOf("decode", "encode") })
                    require(ref.resolve().declaringType().qualifiedName !in allowedOwners) {
                        "Legacy wire method reference remains: " + ref
                    }
            }

            val plans = mutableListOf<Port>()
            for (r in registrations) {
                val decl = units.flatMap { u -> u.unit.findAll(ClassOrInterfaceDeclaration::class.java)
                    .filter { it.fullyQualifiedName.orElse("") == r.clazz }.map { u to it } }.singleOrNull()
                    ?: error("Registration class absent or ambiguous in original graph: " + r.clazz)
                val (u, type) = decl
                require(type.parentNode.orElse(null) is CompilationUnit && type.isPublic && !type.isAbstract &&
                    !type.isInterface && type.getMethodsByName(factoryName).isEmpty()) { "Unsafe factory class: " + r.clazz }
                val ctor = type.constructors.singleOrNull { it.parameters.isEmpty() }
                require(ctor != null && ctor.isPublic && ctor.thrownExceptions.isEmpty()) { "No safe original no-arg constructor" }
                val ancestry = type.resolve().allAncestors.map { it.qualifiedName }.toSet()
                require(r.edge.stableStatInterface in ancestry && r.edge.oldCodecOwner in ancestry) { "Unproven old callback inheritance" }
                val oldCodec = source.solveType(r.edge.oldCodecOwner)
                require(listOf("encode", "decode").all { n ->
                    oldCodec.declaredMethods.count { matches(it, r.edge.oldCodecOwner, n, oldWire) && it.isAbstract } == 1
                }) { "Missing old callback declaration" }
                val newCodec = target.solveType(r.edge.stableStatInterface)
                require(newCodec.declaredMethods.count { matches(it, r.edge.stableStatInterface, "encode", newWire) && it.isAbstract } == 1 &&
                    (listOf(newCodec) + newCodec.allAncestors.mapNotNull { it.typeDeclaration.orElse(null) })
                        .flatMap { it.declaredMethods }.none { it.name == "decode" && it.toDescriptor() in setOf(newWire, oldWire) }) {
                    "Target callback shape does not match factory contract"
                }

                fun callback(n: String): MethodDeclaration {
                    val m = type.getMethodsByName(n).singleOrNull { matches(it.resolve(), r.clazz, n, oldWire) }
                        ?: error("Original typed callback absent: " + n)
                    require(m.annotations.count { it.resolve().qualifiedName == "java.lang.Override" } == 1 &&
                        m.parameters.size == 1 && !m.getParameter(0).isVarArgs && m.thrownExceptions.isEmpty()) {
                        "Original source does not prove callback/parameter: " + n
                    }
                    val param = m.getParameter(0)
                    val body = m.body.orElseThrow()
                    for (use in body.findAll(NameExpr::class.java).filter { it.nameAsString == param.nameAsString }) {
                        require(use.resolve().toAst().orElse(null) === param) { "Unresolved or shadowed buffer value" }
                        val call = use.parentNode.orElse(null) as? MethodCallExpr ?: error("Buffer escapes method call")
                        require(call.scope.orElse(null) === use) { "Buffer escapes scope" }
                        val bufferMethod = call.resolve()
                        val d = wireMethods[bufferMethod.name] ?: error("Unsupported buffer method")
                        require(matches(bufferMethod, oldBuffer, bufferMethod.name, d) &&
                            target.solveType(newBuffer).declaredMethods.count { matches(it, newBuffer, bufferMethod.name, d) } == 1 &&
                            (!bufferMethod.name.startsWith("write") || call.parentNode.orElse(null) is ExpressionStmt)) {
                            "Unproven buffer descriptor, delegation or discarded result"
                        }
                    }
                    return m
                }
                plans += Port(u, type, callback("encode"), callback("decode"), r)
            }

            // Remove a now-unneeded import only if every PacketBuffer token in that file is accounted for.
            for ((u, ports) in plans.groupBy { it.unit }) {
                val covered = IdentityHashMap<SimpleName, Boolean>()
                for (p in ports) for (m in listOf(p.encode, p.decode))
                    m.getParameter(0).type.findAll(SimpleName::class.java).forEach { covered[it] = true }
                require(u.unit.findAll(SimpleName::class.java).none { it.identifier == "PacketBuffer" && it !in covered }) {
                    "The file still depends on the old buffer type: " + u.file
                }
            }

            val changes = mutableListOf<Change>()
            val touched = linkedSetOf<SourceUnit>()
            for (p in plans) {
                val begin = p.registration.call.begin.map { it.line }.orElse(1)
                val before = p.registration.call.toString()
                val decodeOverride = p.decode.annotations.single { it.resolve().qualifiedName == "java.lang.Override" }
                for (m in listOf(p.encode, p.decode)) {
                    val oldMethod = m.getDeclarationAsString()
                    m.getParameter(0).setType(StaticJavaParser.parseType(newBuffer))
                    if (m === p.decode) decodeOverride.remove()
                    changes += Change(p.unit.file, m.begin.map { it.line }.orElse(1), "Retain original wire body",
                        oldMethod, m.getDeclarationAsString(), Confidence.HIGH, "forge1165-forge1182-registry-decoder-factory")
                }
                val typeName = p.type.nameAsString
                val factory = "public static " + typeName + " " + factoryName + "(" + newBuffer + " buffer) {" +
                    typeName + " result = new " + typeName + "(); result.decode(buffer); return result; }"
                p.type.addMember(StaticJavaParser.parseBodyDeclaration(factory))
                changes += Change(p.unit.file, p.type.begin.map { it.line }.orElse(1),
                    "Add noncapturing factory through original no-arg constructor and decode", "", factory,
                    Confidence.HIGH, "forge1165-forge1182-registry-decoder-factory")
                p.registration.call.addArgument(StaticJavaParser.parseExpression<Expression>(
                    p.registration.classLiteralType + "::" + factoryName
                ))
                changes += Change(p.registration.unit.file, begin, "Register proven decoder factory and retain original callback body",
                    before, p.registration.call.toString(), Confidence.HIGH, "forge1165-forge1182-registry-decoder-factory")
                touched += p.unit
                touched += p.registration.unit
            }
            for (u in plans.map { it.unit }.toSet())
                u.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == oldBuffer }.forEach { it.remove() }
            val output = touched.associate { it.file to LexicalPreservingPrinter.print(it.unit) }
            if (write) for ((path, content) in output) Files.writeString(path, content)
            PassResult(name, changes)
        } catch (e: Exception) {
            PassResult(name, emptyList(), skipped = listOf("Factory graph not closed: " + (e.message ?: e.javaClass.simpleName)))
        }
    }
}
