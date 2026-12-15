package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Ports old Forge per-registry handlers composed solely of iteration over that registry's mappings. */
internal class NativeMissingMappings : Pass {
    private var output: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput): NativeMissingMappings {
        output = files
        return this
    }

    override val name = "Forge keyed missing-mappings handlers"
    override val order = 12

    private val old = "net.minecraftforge.event.RegistryEvent"
    private val target = "net.minecraftforge.registries.MissingMappingsEvent"
    private val subscribes = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private val registries = "net.minecraftforge.registries.ForgeRegistries"
    private val keys = mapOf(
        "Item" to ("net.minecraft.world.item.Item" to "ITEMS"),
        "Block" to ("net.minecraft.world.level.block.Block" to "BLOCKS"),
        "EntityType<?>" to ("net.minecraft.world.entity.EntityType" to "ENTITY_TYPES"),
    )
    private val actions = mapOf("ignore" to 0, "warn" to 0, "fail" to 0, "remap" to 1, "getId" to 0, "getRegistry" to 0)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)
    internal data class Edit(val start: Int, val end: Int, val replacement: String)
    internal data class AttestedDraft(val edits: List<Edit>, val iterableKeys: Map<Int, String>)

    /** The lexical shape supplies only spans; the old javac scanner must authorize each invocation. */
    internal fun planAttested(source: String, file: Path, proven: Collection<TypedMissingMappingsHistoricalBinding.Site>): AttestedDraft {
        require(proven.isNotEmpty() && proven.all { it.callStart() in 0L until source.length.toLong() })
        val sites = proven.associate { it.callStart().toInt() to it.keyField() }
        require(sites.size == proven.size)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val (edits, _) = plan(source,file,parser,sites)
        require(sites.keys.all { site -> edits.count { it.start == site } == 1 })
        return AttestedDraft(edits,sites)
    }
    private class Refusal : IllegalArgumentException {
        constructor() : super()
        constructor(detail: String) : super(detail)
    }
    private fun requireShape(ok: Boolean) { if (!ok) throw Refusal() }

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val callbackUses = mutableSetOf<String>()
        val owners = lazy {
            sourceOwnersWithCallbackUses(project, java, null, callbackUses)
                ?.mapTo(mutableSetOf()) { it.javaLookupKey() }
        }
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val source = Files.readString(file)
                if (old !in source || "RegistryEvent.MissingMappings" !in source) continue
                try {
                    val (edits, receipts) = plan(source, file, parser, ordinaryOwners = owners, callbackUses = callbackUses)
                    if (apply && edits.isNotEmpty()) {
                        val updated = edits.sortedByDescending(Edit::start).fold(source) { text, edit ->
                            text.replaceRange(edit.start, edit.end, edit.replacement)
                        }
                        val sink = output
                        if (sink == null) Files.writeString(file, updated) else sink.writeString(file, updated)
                    }
                    changes.addAll(receipts)
                } catch (failure: Refusal) {
                    val reason = failure.message ?: "missing-mappings handler is not a proven registry-only subscriber"
                    skipped += "${project.relativize(file)}: $reason"
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }

    // GameData posts once per affected registry on the Forge bus. The new keyed
    // iteration runs after EventBus dispatch: it cannot restore a notification
    // skipped due to a prior cancellation on the transformed target event.
    private fun requireDelivery(method: MethodDeclaration, unit: CompilationUnit, source: String,
                                owners: Set<String>, payload: String) {
        val flag = (method.annotations.singleOrNull() as? NormalAnnotationExpr)?.pairs?.singleOrNull()
        if (flag == null || flag.nameAsString != "receiveCanceled" ||
            !flag.value.isBooleanLiteralExpr || flag.value.toString() != "true")
            throw Refusal("unverified canceled-event delivery for RegistryEvent.MissingMappings; subscribers unchanged")
        if (hasUnprovedInheritedQualifier(method) ||
            !unambiguousRoot(unit, source, owners, "net", true) ||
            !unambiguousRoot(unit, source, owners, "SubscribeEvent", false) ||
            listOf(old, target, subscribes, registries, payload, "net.minecraftforge.eventbus.api.Event",
                "net.minecraftforge.eventbus.api.GenericEvent", "net.minecraftforge.eventbus.api.IGenericEvent",
                "net.minecraftforge.fml.event.IModBusEvent").any { sourceOwnsQualifiedType(owners, it) })
            throw Refusal("unproved stock missing-mappings subscription owner")
    }

    // Stock GameData posts MissingMappings on the Forge bus in both versions. Both
    // ForgeRegistry factories build the base Mapping with the same registry and id.
    // The typed profile has its own proof contract; do not extend its surface here.
    private fun checkMappingReads(
        source: String, unit: CompilationUnit, method: MethodDeclaration, loop: ForEachStmt,
        fields: List<FieldAccessExpr>, payload: String, owners: Set<String>
    ) {
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: throw Refusal()
        requireShape(owner.isTopLevelType && !owner.isInterface && method.isStatic &&
            !hasUnprovedInheritedQualifier(method) &&
            owner.methods.count { it.nameAsString == method.nameAsString } == 1)
        val subscriber = owner.annotations.singleOrNull { it.nameAsString == "Mod.EventBusSubscriber" }
            as? NormalAnnotationExpr ?: throw Refusal()
        val mod = "net.minecraftforge.fml.common.Mod"
        requireShape(subscriber.pairs.singleOrNull { it.nameAsString == "bus" }?.value?.toString() ==
            "Mod.EventBusSubscriber.Bus.FORGE")
        requireShape(unit.findAll(SimpleName::class.java).none { it.identifier != it.identifier.javaLookupKey() })
        for (name in listOf(old, registries, payload, subscribes, mod)) {
            val imported = unit.imports.singleOrNull { it.name.identifier == name.substringAfterLast('.') }
            requireShape(imported != null && !imported.isStatic && !imported.isAsterisk &&
                imported.nameAsString == name && !sourceOwnsQualifiedType(owners, name))
        }
        requireShape(!sourceOwnsQualifiedType(owners, target) &&
            unambiguousRoot(unit, source, owners, "net", true) &&
            unambiguousRoot(unit, source, owners, "Mod", false) &&
            unambiguousRoot(unit, source, owners, "ForgeRegistries", false))

        // Keep name binding local to this executable. A field write is never a getter.
        requireShape(loop.body.findAll(TypeDeclaration::class.java).isEmpty() &&
            loop.body.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent } &&
            loop.body.findAll(LambdaExpr::class.java).isEmpty())
        for (field in fields) {
            var leaf: Node = field
            while (leaf.parentNode.orElse(null) is EnclosedExpr) leaf = leaf.parentNode.orElseThrow()
            when (val parent = leaf.parentNode.orElse(null)) {
                is AssignExpr -> requireShape(parent.target !== leaf)
                is UnaryExpr -> requireShape(parent.operator !in setOf(
                    UnaryExpr.Operator.POSTFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                    UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.PREFIX_INCREMENT))
            }
        }
    }

    private fun plan(source: String, path: Path, parser: JavaParser,
                     typedSites: Map<Int, String>? = null, ordinaryOwners: Lazy<Set<String>?>? = null,
                     callbackUses: Set<String>? = null): Pair<List<Edit>, List<Change>> {
        val consumed = mutableSetOf<Int>()
        requireShape(!Regex("\\r(?!\\n)").containsMatchIn(source))
        val parsed = parser.parse(source)
        requireShape(parsed.isSuccessful)
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
        val oldImport = imports["RegistryEvent"]?.singleOrNull()?.takeIf { it.nameAsString == old }
            ?: return emptyList<Edit>() to emptyList()
        val types = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        fun imported(simple: String, qualified: String) =
            simple !in types && imports[simple]?.singleOrNull()?.nameAsString == qualified
        requireShape("RegistryEvent" !in types && "net" !in types && imported("SubscribeEvent", subscribes))
        requireShape(imported("ForgeRegistries", registries) &&
            unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == "ForgeRegistries" } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString == "ForgeRegistries" })

        fun offset(p: Position): Int {
            var start = 0
            repeat(p.line - 1) { start = source.indexOf('\n', start) + 1 }
            return start + p.column - 1
        }
        fun edit(node: Node, replacement: String): Edit {
            val range = node.range.orElseThrow()
            val start = offset(range.begin)
            val end = offset(range.end) + 1
            val replaced = source.substring(start, end)
            requireShape("/*" !in replaced && "//" !in replaced)
            return Edit(start, end, replacement)
        }

        val edits = mutableListOf(edit(oldImport, ""))
        val changes = mutableListOf<Change>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val param = method.parameters.singleOrNull() ?: continue
            val type = param.type as? ClassOrInterfaceType ?: continue
            if (type.nameWithScope != "RegistryEvent.MissingMappings") continue
            val kind = type.typeArguments.orElse(null)?.singleOrNull()?.asString() ?: throw Refusal()
            val (qualified, key) = keys[kind] ?: throw Refusal()
            requireShape(imported(qualified.substringAfterLast('.'), qualified))
            requireShape(method.isPublic && !method.isSynchronized && method.type.isVoidType && !param.isVarArgs &&
                method.annotations.any { it.nameAsString == "SubscribeEvent" })
            val loop = method.body.orElse(null)?.statements?.singleOrNull() as? ForEachStmt ?: throw Refusal()
            val local = loop.variable.variables.singleOrNull() ?: throw Refusal()
            val localType = local.type as? ClassOrInterfaceType ?: throw Refusal()
            requireShape(localType.nameWithScope == "RegistryEvent.MissingMappings.Mapping" &&
                localType.typeArguments.orElse(null)?.singleOrNull()?.asString() == kind)
            val iterable = loop.iterable as? MethodCallExpr ?: throw Refusal()
            val receiver = iterable.scope.orElse(null) as? NameExpr ?: throw Refusal()
            requireShape(iterable.nameAsString == "getAllMappings" && iterable.arguments.isEmpty() &&
                iterable.typeArguments.isEmpty && receiver.nameAsString == param.nameAsString)
            val mapping = local.nameAsString
            requireShape(loop.body.findAll(VariableDeclarator::class.java).none { it.nameAsString == mapping } &&
                loop.body.findAll(Parameter::class.java).none { it.nameAsString == mapping } &&
                loop.body.findAll(NameExpr::class.java).none { it.nameAsString == param.nameAsString })
            val fields = mutableListOf<FieldAccessExpr>()
            for (use in loop.body.findAll(NameExpr::class.java).filter { it.nameAsString == mapping }) {
                when (val owner = use.parentNode.orElse(null)) {
                    is FieldAccessExpr -> {
                        requireShape(owner.scope === use)
                        val getter = when (owner.nameAsString) {
                            "key" -> "getKey()"
                            "id" -> "getId()"
                            "registry" -> "getRegistry()"
                            else -> throw Refusal()
                        }
                        fields += owner
                        edits += edit(owner.name, getter)
                    }
                    is MethodCallExpr -> requireShape(owner.scope.orElse(null) === use &&
                        actions[owner.nameAsString] == owner.arguments.size)
                    else -> throw Refusal()
                }
            }
            if (fields.any { it.nameAsString != "key" }) {
                requireShape(typedSites == null && type.findAll(AnnotationExpr::class.java).isEmpty() &&
                    localType.findAll(AnnotationExpr::class.java).isEmpty())
                checkMappingReads(source, unit, method, loop, fields, qualified,
                    ordinaryOwners?.value ?: throw Refusal("unavailable source owners for missing mapping reads"))
            }
            edits += edit(type, target)
            edits += edit(localType, "$target.Mapping<$kind>")
            if (typedSites == null) {
                // In an expression a statically imported field can hide the imported type.
                if (unit.imports.any { it.isStatic && !it.isAsterisk && it.name.identifier == "ForgeRegistries" }) {
                    throw Refusal("explicit static import may shadow ForgeRegistries in the generated mapping key")
                }
                requireDelivery(method, unit, source,
                    ordinaryOwners?.value ?: throw Refusal("missing-mappings subscription owner census unavailable"), qualified)
                // A generic listener reference cannot follow a change to a plain Event.
                // Leave the whole original subscriber group, not just its external caller.
                if (callbackUses == null || method.nameAsString.javaLookupKey() in callbackUses)
                    throw Refusal("additional callback use is not proved safe for RegistryEvent.MissingMappings; subscribers unchanged")
                edits += edit(iterable, "${receiver.nameAsString}.getAllMappings(ForgeRegistries.Keys.$key)")
            } else {
                val pos = offset(iterable.begin.orElseThrow())
                requireShape(typedSites[pos] == key && consumed.add(pos))
                edits += edit(iterable, "${receiver.nameAsString}.getAllMappings(net.minecraftforge.registries.ForgeRegistries.Keys.$key)")
            }
            changes += Change(path, type.begin.orElseThrow().line, "Route missing mappings to the original typed registry",
                type.asString(), "$target : ForgeRegistries.Keys.$key", Confidence.MEDIUM, "forge-keyed-missing-mappings")
        }
        if (changes.isEmpty()) return emptyList<Edit>() to emptyList()
        requireShape(unit.findAll(SimpleName::class.java).filter { it.identifier == "RegistryEvent" }.all { name ->
            val pos = offset(name.begin.orElseThrow())
            edits.any { pos in it.start until it.end }
        })
        requireShape(typedSites == null || consumed == typedSites.keys)
        return edits to changes
    }
}
