package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.PrimitiveType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Retain native registration, allowing literal IDs or dynamic paths proved portable without conversion. */
internal class ForgeConstantNativeMesherRegistrationPass(private val beforeWrite: (Path) -> Unit = {}) : Pass {
    override val name = "Forge portable native mesher registration"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class Source(val snapshot: Forge189SourcePreimage.Snapshot, val unit: CompilationUnit)
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        // Most routes have no candidate. Do not parse unrelated Java (or report a
        // conservative cohort hold for it) unless a movable old import can be present.
        val paths = runCatching { javaInventory(project) }.getOrElse { return PassResult(name, emptyList()) }
        if (paths.none(::hasRawCandidate)) return PassResult(name, emptyList())

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = try {
            paths.map { p ->
                val snapshot = Forge189SourcePreimage.capture(p)
                // Do not let Java's Unicode-escape translation introduce unseen lexical bindings.
                if (unicodeEscape.containsMatchIn(snapshot.text)) {
                    return PassResult(name, emptyList(), skipped = listOf("Unicode escapes prevent native mesher owner proof: $p"))
                }
                val parsed = parser.parse(snapshot.text)
                val unit = parsed.result.orElse(null)
                if (!parsed.isSuccessful || unit == null) {
                    return PassResult(name, emptyList(), skipped = listOf("Unparsed Java prevents native mesher owner proof: $p"))
                }
                Source(snapshot, unit)
            }
        } catch (e: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not read native mesher source inventory: ${e.message}"))
        }
        // Source FQN shadows defeat a lexical platform import even when they are in a different file.
        if (sources.any { source ->
                val pkg = source.unit.packageDeclaration.map { it.nameAsString }.orElse("")
                source.unit.types.any { "$pkg.${it.nameAsString}" in nativeOwners }
            }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing native mesher owner"))
        val expected = sources.associate { it.snapshot.path to it.snapshot }.toMutableMap()
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val edit = prove(source) ?: continue
            if (write) {
                val snap = source.snapshot
                try {
                    beforeWrite(snap.path)
                    val paths = javaInventory(project)
                    require(paths.size == expected.size && paths.all(expected::containsKey)) {
                        "Java source inventory changed since native mesher analysis"
                    }
                    for (path in paths) {
                        val old = expected.getValue(path)
                        val found = Forge189SourcePreimage.capture(path)
                        require(old.parentKey == found.parentKey && old.key == found.key &&
                            old.bytes.contentEquals(found.bytes)) { "Native mesher witness changed since analysis: $path" }
                    }
                    val after = snap.text.replaceRange(edit.offset, edit.offset + legacy.length, destination)
                    Forge189SourcePreimage.replace(snap, after)
                    expected[snap.path] = snap.copy(bytes = after.toByteArray(Charsets.UTF_8), text = after)
                } catch (e: Exception) {
                    return PassResult(name, changes, errors = listOf("Could not update native mesher import ${snap.path}: ${e.message}"))
                }
            }
            changes += edit.change
        }
        return PassResult(name, changes)
    }

    private fun hasRawCandidate(path: Path): Boolean {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return false
        val text = runCatching { Files.readString(path) }.getOrNull() ?: return false
        if (legacy !in text || "getItemModelMesher" !in text) return false
        val code = SourceMask.mask(text)
        return legacyImport.containsMatchIn(code) && "getItemModelMesher" in code
    }

    private fun javaInventory(project: Path): List<Path> =
        Files.walk(project.toAbsolutePath().normalize()).use { stream ->
            stream.filter { path ->
                path.fileName.toString().endsWith(".java") && project.toAbsolutePath().normalize()
                    .relativize(path).none { it.toString() in ignored } &&
                    (Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.isSymbolicLink(path))
            }.sorted().toList()
        }

    private fun prove(source: Source): Edit? {
        val u = source.unit
        val imports = u.imports
        if (imports.any { it.isAsterisk || (it.isStatic && it.name.identifier in reserved) }) return null
        fun binds(simple: String, owner: String): Boolean =
            imports.filter { !it.isStatic && it.name.identifier == simple }.singleOrNull()?.nameAsString == owner
        if (!binds("Minecraft", minecraft) || !binds("Items", items) || !binds("ModelResourceLocation", legacy)) return null
        val type = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (type.isInterface || type.extendedTypes.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            type.typeParameters.isNotEmpty()) return null
        if (u.findAll(StringLiteralExpr::class.java).any { it.asString() in reflectiveNames }) return null
        if (u.findAll(SimpleName::class.java).any {
                it.identifier in qualifiers && it.parentNode.orElse(null) !is NameExpr
            }) return null
        val ctorUses = u.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "ModelResourceLocation" }
        if (ctorUses.isEmpty() || ctorUses.any { !closedRegistration(it, type) }) return null
        val allUses = u.findAll(SimpleName::class.java).filter { it.identifier == "ModelResourceLocation" }
        if (allUses.size != ctorUses.size || allUses.any { use -> ctorUses.none { it.type.name === use } }) return null

        val range = imports.single { it.nameAsString == legacy }.name.range.orElse(null) ?: return null
        if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != legacy.length) return null
        val original = source.snapshot.text
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(original).map { it.range.last + 1 }.toList()
        val offset = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
        if (!original.startsWith(legacy, offset)) return null
        return Edit(offset, Change(source.snapshot.path, range.begin.line,
            "Relocate portable model IDs in direct native mesher registration of stock registered items",
            legacy, destination, Confidence.HIGH, "forge189-native-portable-mesher-registration"))
    }

    private fun closedRegistration(ctor: ObjectCreationExpr, owner: ClassOrInterfaceDeclaration): Boolean {
        if (ctor.scope.isPresent || ctor.type.scope.isPresent || ctor.type.typeArguments.isPresent ||
            ctor.typeArguments.isPresent || ctor.anonymousClassBody.isPresent || ctor.arguments.size != 2) return false
        val variant = literal(ctor.arguments[1]) ?: return false
        if (!Forge189PortableModelKeyDomain.literalVariant(variant)) return false
        val call = ctor.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.nameAsString != "register" || call.arguments.size != 3 || call.arguments[2] !== ctor ||
            call.typeArguments.isPresent || call.arguments[1] !is IntegerLiteralExpr ||
            (call.parentNode.orElse(null) as? ExpressionStmt)?.expression !== call) return false
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (enclosing.parentNode.orElse(null) !== owner ||
            generateSequence<Node>(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .takeWhile { it !== enclosing }
                .any { it is TypeDeclaration<*> || it is ObjectCreationExpr ||
                    it is com.github.javaparser.ast.expr.LambdaExpr }) return false
        if (!portableKey(ctor.arguments[0], enclosing)) return false
        val item = call.arguments[0] as? FieldAccessExpr ?: return false
        if ((item.scope as? NameExpr)?.nameAsString != "Items" || item.nameAsString !in registeredItems) return false
        val mesher = getter(call, "getItemModelMesher") ?: return false
        val renderer = getter(mesher, "getRenderItem") ?: return false
        val client = getter(renderer, "getMinecraft") ?: return false
        return (client.scope.orElse(null) as? NameExpr)?.nameAsString == "Minecraft"
    }

    /**
     * The left operand must already be a proved, explicitly namespaced String id. String + int
     * appends ASCII decimal text (including a minus sign for negative values), not locale text.
     * No evaluation is performed here; the authored expression stays in place byte for byte.
     */
    private fun portableKey(expr: Expression, method: MethodDeclaration, depth: Int = 0): Boolean {
        if (depth > 8) return false
        literal(expr)?.let { return Forge189PortableModelKeyDomain.qualifiedKey(it) }
        if (expr is EnclosedExpr) return portableKey(expr.inner, method, depth + 1)
        val plus = expr as? BinaryExpr ?: return false
        if (plus.operator != BinaryExpr.Operator.PLUS || !portableKey(plus.left, method, depth + 1)) return false
        val right = generateSequence(plus.right) { (it as? EnclosedExpr)?.inner }.last()
        val fragment = literal(right)
        if (fragment != null) return Forge189PortableModelKeyDomain.pathTail(fragment)
        val variable = (right as? NameExpr)?.nameAsString ?: return false
        val intFormal = method.parameters.singleOrNull { it.nameAsString == variable } ?: return false
        val type = intFormal.type as? PrimitiveType ?: return false
        return type.type == PrimitiveType.Primitive.INT && !intFormal.isVarArgs &&
            method.findAll(Parameter::class.java).count { it.nameAsString == variable } == 1 &&
            method.findAll(VariableDeclarator::class.java).none { it.nameAsString == variable }
    }

    private fun getter(parent: MethodCallExpr, name: String): MethodCallExpr? =
        (parent.scope.orElse(null) as? MethodCallExpr)?.takeIf {
            it.nameAsString == name && it.arguments.isEmpty() && !it.typeArguments.isPresent
        }

    private fun literal(expr: Expression, depth: Int = 0): String? {
        if (depth > 8) return null
        return when (expr) {
            is StringLiteralExpr -> expr.asString()
            is EnclosedExpr -> literal(expr.inner, depth + 1)
            is BinaryExpr -> {
                if (expr.operator != BinaryExpr.Operator.PLUS) return null
                val left = literal(expr.left, depth + 1) ?: return null
                val right = literal(expr.right, depth + 1) ?: return null
                if (left.length + right.length <= 1024) left + right else null
            }
            else -> null
        }
    }

    private companion object {
        const val minecraft = "net.minecraft.client.Minecraft"
        const val items = "net.minecraft.init.Items"
        const val legacy = "net.minecraft.client.resources.model.ModelResourceLocation"
        const val destination = "net.minecraft.client.renderer.block.model.ModelResourceLocation"
        val nativeOwners = setOf(minecraft, items, legacy, destination, "net.minecraft.client.renderer.ItemModelMesher",
            "net.minecraft.client.renderer.entity.RenderItem", "net.minecraft.client.renderer.RenderItem",
            "net.minecraftforge.client.ItemModelMesherForge")
        val qualifiers = setOf("Minecraft", "Items")
        val reserved = qualifiers + "ModelResourceLocation"
        val reflectiveNames = setOf(legacy, destination, "ModelResourceLocation")
        // Exact common registry identities; old fields may already have been ported by the Items pass.
        val registeredItems = setOf("apple", "APPLE", "arrow", "ARROW", "bow", "BOW", "stick", "STICK")
        val legacyImport = Regex("""(?:^|[;\r\n])\s*import\s+${Regex.escape(legacy)}\s*;""")
        val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
        val ignored = setOf(".git", ".gradle", "build")
    }
}

/** Source-side subset of the native portable model-key domain, not a key converter. */
internal object Forge189PortableModelKeyDomain {
    private val namespace = "[a-z0-9_.-]{2,}"
    private val path = "[a-z0-9_/.-]+"
    private val qualified = Regex("$namespace:$path")
    private val suffix = Regex("[a-z0-9_/.-]*")
    private val variant = Regex("[a-z0-9_.,=-]+")

    fun qualifiedKey(value: String): Boolean = qualified.matches(value)
    fun pathTail(value: String): Boolean = suffix.matches(value)
    fun literalVariant(value: String): Boolean = variant.matches(value)
}
