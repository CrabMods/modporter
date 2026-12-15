package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Keep the exact query and the original result or terminal. isPresent checks
 * validity without forcing the supplier, whereas resolve may evaluate it now.
 * Both releases look up item and energy tokens by payload without registering
 * anything. The target holder looks up all four built-ins together. Do not
 * migrate initializers, registrations, or the two mutable legacy fluid fields.
 */
internal class ForgeCapabilityQueries private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeCapabilityQueries? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeCapabilityQueries(output)
        }
    }

    override val name = "Forge built-in capability queries"
    override val order = 29
    private val rule = "forge-native-capability-query"
    override val registeredRuleIds = setOf(rule)

    private class Token(val owner: String, val field: String, val payload: String, val target: String)
    private val tokens = listOf(
        Token("net.minecraftforge.items.CapabilityItemHandler", "ITEM_HANDLER_CAPABILITY",
            "net.minecraftforge.items.IItemHandler", "ITEM_HANDLER"),
        Token("net.minecraftforge.energy.CapabilityEnergy", "ENERGY",
            "net.minecraftforge.energy.IEnergyStorage", "ENERGY")
    )
    private val holder = "net.minecraftforge.common.capabilities.ForgeCapabilities"
    private val provider = "net.minecraftforge.common.capabilities.ICapabilityProvider"
    private val itemStack = "net.minecraft.world.item.ItemStack"
    private val result = "net.minecraftforge.common.util.LazyOptional"
    private val optional = "java.util.Optional"
    private val direction = "net.minecraft.core.Direction"
    private val stock = setOf(provider, result, direction) + tokens.flatMap { listOf(it.owner, it.payload) }
    private val bindings = stock + setOf(holder,
        "net.minecraftforge.common.capabilities.Capability", "net.minecraftforge.common.capabilities.CapabilityManager",
        "net.minecraftforge.common.capabilities.CapabilityToken", "net.minecraftforge.fluids.capability.IFluidHandler",
        "net.minecraftforge.fluids.capability.IFluidHandlerItem")
    private val reserved = (stock + holder).mapTo(mutableSetOf()) { it.substringAfterLast('.') }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val java = project.resolve("src/main/java")
        if (listOf(project.resolve("src"), java.parent, java).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1))
        val owners by lazy { collectOwners(project, java) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(java).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                val interfaceText = provider in text
                if ((!interfaceText && "ItemStack" !in text) || "getCapability" !in text ||
                    tokens.none { it.owner in text }) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    // On the new alternative, do not claim malformed sources from lexical hints alone.
                    if (interfaceText)
                        skipped += "${project.relativize(file)}: invalid capability query source"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (unit.imports.none { entry -> tokens.any { it.owner == entry.nameAsString } }) continue
                if (!interfaceText && !hasItemStackQuery(unit)) continue
                val edits = plan(file, text, unit, owners)
                if (edits == null) {
                    skipped += "${project.relativize(file)}: unproved built-in capability query group"
                    continue
                }
                if (apply) {
                    val revised = StringBuilder(text)
                    for ((at, edit) in edits.toSortedMap(reverseOrder()))
                        revised.replace(at, at + edit.before.length, edit.after)
                    output.writeString(file, revised.toString())
                }
                changes += edits.toSortedMap().values
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
    }

    private fun collectOwners(project: Path, java: Path): Set<String>? {
        val src = project.resolve("src")
        val generated = src.resolve("generated/java")
        val unknown = try {
            Files.walk(src).use { paths ->
                paths.anyMatch { file ->
                    if (file.startsWith(src.resolve("test")) || file.startsWith(src.resolve("main/resources")) ||
                        file.startsWith(src.resolve("generated/resources"))) return@anyMatch false
                    Files.isSymbolicLink(file) || when (file.fileName.toString().substringAfterLast('.', "")) {
                        "java" -> !file.startsWith(java) && !file.startsWith(generated)
                        "kt", "kts", "groovy", "scala", "class" -> true
                        else -> false
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (unknown) return null
        return sourceDeclaredOwners(project, java)?.mapTo(mutableSetOf()) { it.javaLookupKey() }
    }

    private fun Type.isPlain(simple: String) = this is ClassOrInterfaceType &&
        !scope.isPresent && !typeArguments.isPresent && nameAsString == simple

    private fun queryOf(last: MethodCallExpr): MethodCallExpr? = when (last.nameAsString) {
        "getCapability" -> last
        "isPresent", "resolve" -> if (!last.typeArguments.isPresent && last.arguments.isEmpty())
            last.scope.orElse(null) as? MethodCallExpr else null
        else -> null
    }

    // Discovery alone is not a binding proof. A real, foreign look-alike reaches the usual hold.
    private fun hasItemStackQuery(unit: CompilationUnit): Boolean =
        unit.findAll(MethodDeclaration::class.java).any { method ->
            val receiver = method.parameters.firstOrNull() ?: return@any false
            val type = receiver.type as? ClassOrInterfaceType ?: return@any false
            if (type.nameAsString != "ItemStack") return@any false
            val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return@any false
            val last = statement.expression.orElse(null) as? MethodCallExpr ?: return@any false
            val call = queryOf(last) ?: return@any false
            if (call.nameAsString != "getCapability" ||
                (call.scope.orElse(null) as? NameExpr)?.nameAsString != receiver.nameAsString) return@any false
            val tokenRef = call.arguments.firstOrNull() as? FieldAccessExpr ?: return@any false
            val tokenOwner = (tokenRef.scope as? NameExpr)?.nameAsString ?: return@any false
            tokens.any { it.owner.substringAfterLast('.') == tokenOwner && it.field == tokenRef.nameAsString }
        }

    private fun plan(
        file: Path, text: String, unit: CompilationUnit, owners: Set<String>?,
    ): Map<Int, Change>? {
        if (owners == null || text.any { Character.isSurrogate(it) } ||
            !unambiguousRoot(unit, text, owners, "net", true) || bindings.any { sourceOwnsQualifiedType(owners, it) } ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty()) return null
        val imported = mutableSetOf<String>()
        for (entry in unit.imports) {
            if (entry.isStatic || entry.isAsterisk ||
                (entry.nameAsString !in stock && entry.nameAsString != optional && entry.nameAsString != itemStack) ||
                !imported.add(entry.nameAsString)) return null
        }
        val itemStackImport = itemStack in imported
        if (provider !in imported && !itemStackImport) return null
        // Stock ItemStack is final and inherits the same capability provider dispatch.
        // Do not add this binding requirement to units that only use the Forge interface.
        val receiverNames = if (itemStackImport) {
            if (sourceOwnsQualifiedType(owners, itemStack)) return null
            reserved + "ItemStack"
        } else reserved
        val names = if (optional in imported) {
            if (!unambiguousRoot(unit, text, owners, "java", true) || sourceOwnsQualifiedType(owners, optional))
                return null
            receiverNames + "Optional"
        } else receiverNames
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || !owner.isFinal || owner.nameAsString.javaLookupKey() in names ||
            owner.typeParameters.isNotEmpty() || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty())
            return null

        val offsets = mutableListOf(0)
        text.forEachIndexed { i, c -> if (c == '\n') offsets += i + 1 }
        val edits = mutableMapOf<Int, Change>()
        fun replace(node: Node, before: String, after: String): Boolean {
            val begin = node.begin.orElse(null) ?: return false
            val end = node.end.orElse(null) ?: return false
            val at = (offsets.getOrNull(begin.line - 1) ?: return false) + begin.column - 1
            if (end.line != begin.line || end.column - begin.column + 1 != before.length ||
                at < 0 || at in edits || !text.startsWith(before, at)) return false
            edits[at] = Change(file, begin.line, "Use the native Forge capability token",
                before, after, Confidence.HIGH, rule)
            return true
        }

        val used = mutableSetOf<String>()
        val signatures = mutableSetOf<Pair<String, Int>>()
        var hasConstructor = false
        var resolves = false
        var queriesItemStack = false
        for (member in owner.members) {
            if (member is ConstructorDeclaration) {
                if (hasConstructor || !member.isPrivate || member.nameAsString != owner.nameAsString ||
                    member.parameters.isNotEmpty() || member.receiverParameter.isPresent ||
                    member.typeParameters.isNotEmpty() || member.thrownExceptions.isNotEmpty() ||
                    member.body.statements.isNotEmpty()) return null
                hasConstructor = true
                continue
            }
            val method = member as? MethodDeclaration ?: return null
            val args = method.parameters
            if (!method.isPublic || !method.isStatic || args.size !in 1..2 || method.receiverParameter.isPresent ||
                method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty() ||
                !signatures.add(method.nameAsString.javaLookupKey() to args.size)) return null
            if (args.any { it.isVarArgs || it.nameAsString != it.nameAsString.javaLookupKey() || it.nameAsString in names })
                return null
            val itemStackReceiver = itemStackImport && args[0].type.isPlain("ItemStack")
            if (!itemStackReceiver && (provider !in imported || !args[0].type.isPlain("ICapabilityProvider"))) return null
            queriesItemStack = queriesItemStack || itemStackReceiver
            if (args.size == 2 && (direction !in imported || !args[1].type.isPlain("Direction") ||
                args[1].nameAsString == args[0].nameAsString)) return null
            val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
            val last = statement.expression.orElse(null) as? MethodCallExpr ?: return null
            val query = queryOf(last) ?: return null
            if (query.nameAsString != "getCapability" || query.typeArguments.isPresent ||
                (query.scope.orElse(null) as? NameExpr)?.nameAsString != args[0].nameAsString ||
                query.arguments.size != args.size) return null
            if (args.size == 2 && (query.arguments[1] as? NameExpr)?.nameAsString != args[1].nameAsString) return null
            val access = query.arguments[0] as? FieldAccessExpr ?: return null
            val qualifier = access.scope as? NameExpr ?: return null
            val token = tokens.singleOrNull { it.owner.substringAfterLast('.') == qualifier.nameAsString } ?: return null
            if (token.owner !in imported || access.nameAsString != token.field || access.typeArguments.isPresent)
                return null
            if (last.nameAsString == "isPresent") {
                val primitive = method.type as? PrimitiveType ?: return null
                if (primitive.type != PrimitiveType.Primitive.BOOLEAN) return null
            } else {
                val container = if (last.nameAsString == "resolve") {
                    resolves = true
                    optional
                } else result
                val wrapper = method.type as? ClassOrInterfaceType ?: return null
                val payload = wrapper.typeArguments.orElse(null)?.singleOrNull() ?: return null
                if (container !in imported || token.payload !in imported || wrapper.scope.isPresent ||
                    wrapper.nameAsString != container.substringAfterLast('.') ||
                    !payload.isPlain(token.payload.substringAfterLast('.'))) return null
            }
            if (!replace(access, "${qualifier.nameAsString}.${token.field}", "ForgeCapabilities.${token.target}")) return null
            used += token.owner
        }

        // Only consolidate imports after every old qualifier has been proved.
        val old = unit.imports.filter { entry -> tokens.any { it.owner == entry.nameAsString } }
        if (used.isEmpty() || used.size != old.size || (optional in imported) != resolves ||
            itemStackImport != queriesItemStack) return null
        for ((index, entry) in old.withIndex()) {
            val target = if (index == 0) "import $holder;" else ""
            if (!replace(entry, "import ${entry.nameAsString};", target)) return null
        }
        return edits
    }
}
