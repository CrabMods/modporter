package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The exact Minecraft chat constructors removed between the source and target profiles. */
internal class LegacyChatFactories(private val supported: Set<String>? = null) : PlannedChangesAwarePass {
    private var noticeAuthority: ForgeNamedResourceContracts? = null
    private var ordinaryOutput: ProjectCopy.PortOutput? = null

    @JvmSynthetic
    internal fun forOutput(output: ProjectCopy.PortOutput) = also {
        check(supported == null && noticeAuthority == null)
        it.ordinaryOutput = output
    }

    @JvmSynthetic
    internal fun forCommonOutput(output: ProjectCopy.PortOutput): LegacyChatFactories {
        check(supported == setOf("TranslatableComponent") && noticeAuthority == null)
        ordinaryOutput = output
        return this
    }

    // Keep the original constructor for the older shared profile. Only the provider
    // for a verified, explicitly selected notice graph installs a preview authority.
    internal constructor(authority: ForgeNamedResourceContracts) : this() { noticeAuthority = authority }

    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult {
        val source = noticeAuthority ?: return analyze(projectDir)
        return try {
            val staged = source.chatPostimages(projectDir, precedingResults)
            val inspected = migrate(projectDir, false, staged)
            require(source.chatPostimages(projectDir, precedingResults) == staged) { "Notice graph changed during chat preview" }
            inspected
        } catch (e: Exception) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Invalid chat preview handoff"))
        }
    }

    override val name = "Forge chat constructor factories"
    override val order = 10

    private data class Api(val simpleName: String, val factory: String, val rule: String) {
        val sourceType get() = "net.minecraft.network.chat.$simpleName"
    }

    private val apis = listOf(
        Api("TextComponent", "literal", "forge-chat-literal-factory"),
        Api("TranslatableComponent", "translatable", "forge-chat-translatable-factory"),
    ).filter { supported == null || it.simpleName in supported }
    private val chatPackage = "net.minecraft.network.chat"
    private val component = "$chatPackage.Component"
    private val stableReceivers = setOf("append", "setStyle", "withStyle")

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private data class Edit(val start: Int, val end: Int, val text: String)
    private data class Result(
        val source: String, val changes: List<Change>, val importsTranslationTarget: Boolean,
        val wildcardPackage: String?,
        val wildcardParents: Set<String>?,
    )
    private class Refusal(message: String) : IllegalArgumentException(message)

    private fun migrate(
        project: Path, apply: Boolean,
        staged: Map<Path, Pair<String, String>> = emptyMap()
    ): PassResult {
        require(!apply || staged.isEmpty()) { "A dry-run image is not write authority" }
        val parts = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val sourceRoot = parts.last()
        if (parts.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(sourceRoot, NOFOLLOW_LINKS)) return PassResult(name, emptyList())

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val sourceAncestry = if (supported == null) SourceClassAncestry.fromProperty() else null
        val skipped = mutableListOf<String>()
        val changes = mutableListOf<Change>()
        val declarations = lazy(LazyThreadSafetyMode.NONE) { sourceDeclaredOwners(project, sourceRoot) }
        Files.walk(sourceRoot).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val actual = Files.readString(file)
                val view = staged[file.toAbsolutePath().normalize()]
                if (view != null && actual != view.first)
                    return PassResult(name, emptyList(), errors = listOf("Notice source changed during chat preview"))
                // Inspect the same already-validated unit that Apply would now encounter.
                // Unclaimed files and any other legacy constructors still take the ordinary path.
                val source = view?.second ?: actual
                if (apis.none { it.sourceType in source } && (supported != null ||
                    "$chatPackage.*" !in source || apis.none { it.simpleName in source })) continue
                try {
                    val widgetLabels = if (supported == null && noticeAuthority == null)
                        emptyWidgetLabels(file, source, parser) { declarations.value } else null
                    val migration = widgetLabels ?: plan(file, source, sourceRoot, parser, sourceAncestry) {
                        declarations.value
                    } ?: continue
                    // A wildcard can hide either project owner just as an explicit import can.
                    if (migration.importsTranslationTarget) {
                        val owners = declarations.value
                            ?: refuse("cannot establish project chat owners; chat import left unchanged")
                        if (component in owners)
                            refuse("project declares $component; chat import left unchanged")
                        val legacy = "$chatPackage.TranslatableComponent"
                        if (legacy in owners)
                            refuse("project declares $legacy; chat import left unchanged")
                        // Other source roots can add same-package types that outrank a wildcard,
                        // but not single-type imports in this compilation unit.
                        val from = migration.wildcardPackage
                        if (from != null) {
                            val localComponent = "$from.Component"
                            if (localComponent in owners)
                                refuse("project declares $localComponent; chat import left unchanged")
                            val localLegacy = "$from.TranslatableComponent"
                            if (localLegacy in owners)
                                refuse("project declares $localLegacy; chat import left unchanged")
                            val bases = migration.wildcardParents
                                ?: refuse("cannot establish enclosing chat owners; chat import left unchanged")
                            for (base in bases) if (base in owners)
                                refuse("project declares $base; chat import left unchanged")
                        }
                    }
                    if (apply) {
                        val sink = ordinaryOutput
                        if (sink == null) Files.writeString(file, migration.source) else sink.writeString(file, migration.source)
                    }
                    changes.addAll(migration.changes)
                } catch (e: Refusal) {
                    skipped += "${project.relativize(file)}: ${e.message}"
                }
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }

    /**
     * The read-only message slots of the stock widget constructors take
     * Component on both versions. Keep a shared empty value, not a fresh one.
     */
    private fun emptyWidgetLabels(
        file: Path, source: String, parser: JavaParser, owners: () -> Set<String>?,
    ): Result? {
        val from = "$chatPackage.TextComponent"
        val to = "$chatPackage.CommonComponents"
        if (from !in source || "EMPTY" !in source || Regex("\\r(?!\\n)").containsMatchIn(source)) return null
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return null
        val unit = parsed.result.orElse(null) ?: return null
        if (unit.imports.any { it.isAsterisk }) return null
        val legacyImport = unit.imports.singleOrNull { it.name.identifier == "TextComponent" } ?: return null
        if (legacyImport.isStatic || legacyImport.nameAsString != from ||
            unit.imports.any { it.name.identifier.javaLookupKey() == "CommonComponents" }) return null
        val sites = unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java).filter {
            (it.scope as? NameExpr)?.nameAsString == "TextComponent" && it.nameAsString == "EMPTY"
        }
        if (sites.isEmpty() || Regex("""\bTextComponent\b""").findAll(source).count() != sites.size + 1 ||
            Regex("""\bCommonComponents\b""").containsMatchIn(source)) return null
        val book = owners()?.mapTo(mutableSetOf()) { it.javaLookupKey() } ?: return null
        if (listOf(from, to, component).any { sourceOwnsQualifiedType(book, it) } ||
            !unambiguousRoot(unit, source, book, "TextComponent", false) ||
            !unambiguousRoot(unit, source, book, "CommonComponents", true)) return null

        val importRange = legacyImport.name.range.orElse(null) ?: return null
        val importStart = source.offset(importRange.begin)
        val importEnd = source.offset(importRange.end) + 1
        if (source.substring(importStart, importEnd) != from) return null
        val replacements = mutableListOf(Edit(importStart, importEnd, to))
        val receipts = mutableListOf<Change>()
        for (site in sites) {
            if (site.typeArguments.isPresent) return null
            var arg: Node = site
            while (arg.parentNode.orElse(null) is EnclosedExpr) arg = arg.parentNode.get()
            val superCall = arg.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: return null
            if (superCall.isThis || superCall.expression.isPresent || superCall.typeArguments.isPresent) return null
            val block = superCall.parentNode.orElse(null) as? BlockStmt ?: return null
            if (block.statements.firstOrNull() !== superCall) return null
            val ctor = block.parentNode.orElse(null) as? com.github.javaparser.ast.body.ConstructorDeclaration ?: return null
            val owner = ctor.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
            val base = owner.extendedTypes.singleOrNull() ?: return null
            if (owner.isInterface || owner.implementedTypes.isNotEmpty() || base.scope.isPresent ||
                base.typeArguments.isPresent || base.annotations.isNotEmpty())
                return null
            val parentName = base.nameAsString
            val (arity, position) = when (parentName) {
                "AbstractWidget" -> 5 to 4
                "Button" -> 6 to 4
                "EditBox" -> 6 to 5
                else -> return null
            }
            val widget = "net.minecraft.client.gui.components.$parentName"
            if (sourceOwnsQualifiedType(book, widget) ||
                unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == parentName }
                    ?.let { !it.isStatic && it.nameAsString == widget } != true ||
                !unambiguousRoot(unit, source, book, parentName, false) ||
                superCall.arguments.size != arity || superCall.arguments[position] !== arg) return null
            // A nested widget is supported only through its actual plain member-class chain.
            var outside = owner.parentNode.orElse(null)
            while (outside is ClassOrInterfaceDeclaration) {
                if (outside.extendedTypes.isNotEmpty() || outside.implementedTypes.isNotEmpty()) return null
                outside = outside.parentNode.orElse(null)
            }
            if (outside !== unit) return null

            val range = site.scope.range.orElse(null) ?: return null
            val start = source.offset(range.begin)
            val end = source.offset(range.end) + 1
            if (source.substring(start, end) != "TextComponent") return null
            replacements += Edit(start, end, "CommonComponents")
            receipts += Change(file, range.begin.line, "Use the target shared empty widget message",
                "TextComponent", "CommonComponents", Confidence.HIGH, "forge-chat-widget-empty-message")
        }
        val result = replacements.sortedByDescending(Edit::start).fold(source) {
            body, edit -> body.replaceRange(edit.start, edit.end, edit.text)
        }
        return Result(result, receipts, false, null, null)
    }

    /**
     * Flatten only a fresh stock translation directly into a Java String local.
     * Keep the zero-argument Component.getString read at its original position.
     */
    private fun freshTranslationString(
        unit: CompilationUnit, source: String, api: Api, created: ObjectCreationExpr,
        read: MethodCallExpr, declaredOwners: () -> Set<String>?,
    ): Boolean {
        if (supported != null || noticeAuthority != null || api.simpleName != "TranslatableComponent" ||
            created.arguments.size != 1 || created.anonymousClassBody.isPresent ||
            read.nameAsString != "getString" || read.arguments.isNotEmpty() || read.typeArguments.isPresent) return false
        var result: Node = read
        while (result.parentNode.orElse(null) is EnclosedExpr) result = result.parentNode.get()
        val binding = result.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val type = binding.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return false
        if (binding.initializer.orElse(null) !== result || type.typeArguments.isPresent ||
            type.annotations.isNotEmpty() || type.nameAsString != "String" || type.scope.isPresent) return false
        val decl = binding.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        val stmt = decl.parentNode.orElse(null) as? ExpressionStmt ?: return false
        if (decl.variables.singleOrNull() !== binding || stmt.parentNode.orElse(null) !is BlockStmt ||
            unit.imports.any { it.isAsterisk || it.name.identifier.javaLookupKey() == "String" }) return false
        val roles = setOf("java.lang.String", "$chatPackage.TranslatableComponent", "$chatPackage.Component",
            "$chatPackage.BaseComponent", "$chatPackage.MutableComponent", "$chatPackage.FormattedText",
            "$chatPackage.contents.TranslatableContents")
        val owners = declaredOwners()?.mapTo(mutableSetOf()) { it.javaLookupKey() } ?: return false
        if (roles.any { sourceOwnsQualifiedType(owners, it) } ||
            !unambiguousRoot(unit, source, owners, "String", true)) return false
        var parent: Node? = stmt
        while (parent != null) {
            when (parent) {
                is ClassOrInterfaceDeclaration ->
                    if (parent.extendedTypes.isNotEmpty() || parent.implementedTypes.isNotEmpty()) return false
                is ObjectCreationExpr -> if (parent.anonymousClassBody.isPresent) return false
                is com.github.javaparser.ast.body.EnumDeclaration -> return false
                is com.github.javaparser.ast.body.RecordDeclaration -> return false
            }
            parent = parent.parentNode.orElse(null)
        }
        return true
    }

    /**
     * Retain a single shared private title and the exact stock provider slot.
     * Nothing about event delivery, networking, or constructor/lambda order changes.
     */
    private fun privateMenuTitle(
        unit: CompilationUnit, source: String, api: Api, created: ObjectCreationExpr,
        declaredOwners: () -> Set<String>?, sourceRoot: Path, parser: JavaParser,
    ): ClassOrInterfaceType? {
        if (supported != null || noticeAuthority != null || api.simpleName != "TranslatableComponent" ||
            created.arguments.size != 1 || created.anonymousClassBody.isPresent || created.scope.isPresent ||
            created.typeArguments.isPresent || created.type.typeArguments.isPresent ||
            unit.imports.any { it.isAsterisk } ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            !ForgeJavaLexicalLayout.stableEscapeLayout(source, unit)) return null
        val roles = declaredOwners()?.mapTo(mutableSetOf()) { it.javaLookupKey() } ?: return null
        val provider = "net.minecraft.world.SimpleMenuProvider"
        val player = "net.minecraft.world.entity.player.Player"
        val stock = setOf(api.sourceType, component, "$chatPackage.MutableComponent", "$chatPackage.contents.TranslatableContents",
            provider, player, "net.minecraft.world.MenuProvider", "net.minecraft.world.inventory.MenuConstructor")
        if (stock.any { sourceOwnsQualifiedType(roles, it) }) return null
        for (qualified in listOf(api.sourceType, provider, player)) {
            val root = qualified.substringAfterLast('.')
            val imp = unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == root } ?: return null
            if (imp.isStatic || imp.nameAsString != qualified || !unambiguousRoot(unit, source, roles, root, false)) return null
        }
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.implementedTypes.isNotEmpty()) return null
        if (owner.extendedTypes.isNotEmpty() && !closedMenuTitleAncestors(
                unit, owner, sourceRoot, parser, setOf("Component", api.simpleName, "SimpleMenuProvider", "Player")
            )) return null
        val variable = created.parentNode.orElse(null) as? VariableDeclarator ?: return null
        val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return null
        val type = variable.type as? ClassOrInterfaceType ?: return null
        if (!field.isPrivate || !field.isStatic || !field.isFinal || field.isVolatile ||
            field.annotations.isNotEmpty() || field.variables.singleOrNull() !== variable ||
            field.parentNode.orElse(null) !== owner || variable.initializer.orElse(null) !== created ||
            type.nameWithScope != api.simpleName || type.typeArguments.isPresent || type.annotations.isNotEmpty()) return null
        val name = variable.nameAsString.javaLookupKey()
        val references = unit.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == name }
        if (references.size != 2) return null
        val ref = references.singleOrNull { it !== variable.name }?.parentNode?.orElse(null) as? NameExpr ?: return null
        val make = ref.parentNode.orElse(null) as? ObjectCreationExpr ?: return null
        if (make.scope.isPresent || make.anonymousClassBody.isPresent || make.typeArguments.isPresent ||
            make.type.nameWithScope != "SimpleMenuProvider" || make.type.typeArguments.isPresent ||
            make.arguments.size != 2 || make.arguments[0] !is LambdaExpr || make.arguments[1] !== ref) return null
        val open = make.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (open.nameAsString != "openMenu" || open.arguments.singleOrNull() !== make || open.typeArguments.isPresent) return null
        val receiver = open.scope.orElse(null) as? NameExpr ?: return null
        val method = open.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (method.parentNode.orElse(null) !== owner ||
            method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString }?.takeIf { !it.isVarArgs }
                ?.type?.toString() != "Player" || method.body.isEmpty) return null
        val body = method.body.orElseThrow()
        var ancestor = open.parentNode.orElse(null)
        while (ancestor != null && ancestor !== body) {
            if (ancestor is LambdaExpr || ancestor is TypeDeclaration<*> ||
                ancestor is ObjectCreationExpr && ancestor.anonymousClassBody.isPresent) return null
            ancestor = ancestor.parentNode.orElse(null)
        }
        if (ancestor !== body || body.findAll(VariableDeclarator::class.java).any { it.nameAsString == receiver.nameAsString } ||
            body.findAll(Parameter::class.java).any { it.nameAsString == receiver.nameAsString }) return null
        return type
    }

    /**
     * Resolve only an authored class chain in the canonical main Java tree.
     * Explicit SDK or dependency ancestors intentionally do not terminate it.
     */
    private fun closedMenuTitleAncestors(
        start: CompilationUnit, leaf: ClassOrInterfaceDeclaration, root: Path, parser: JavaParser,
        blockedNames: Set<String>,
    ): Boolean {
        val project = root.parent?.parent?.parent ?: return false
        val counts = mutableMapOf<String, Int>()
        if (sourceDeclaredOwnersWithCounts(project, root, counts) == null) return false
        val seen = mutableSetOf<String>()
        var unit = start
        var current = leaf
        while (true) {
            if (current.isInterface || current.implementedTypes.isNotEmpty() || current.annotations.isNotEmpty() ||
                unit.imports.any { it.isAsterisk }) return false
            if (current.extendedTypes.isEmpty()) return true
            val parent = current.extendedTypes.singleOrNull() ?: return false
            if (parent.scope.isPresent || parent.annotations.isNotEmpty()) return false
            val simple = parent.nameAsString
            if (!Regex("[A-Za-z_$][A-Za-z0-9_$]*").matches(simple)) return false
            val imports = unit.imports.filter { it.name.identifier.javaLookupKey() == simple.javaLookupKey() }
            if (imports.size > 1 || imports.any { it.isStatic || it.isAsterisk }) return false
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
            val qualified = imports.singleOrNull()?.nameAsString ?: "$pkg.$simple"
            if (counts[qualified.javaLookupKey()] != 1 || !seen.add(qualified) || seen.size > 32) return false
            val parts = qualified.split('.')
            if (parts.size < 2 || parts.last() != simple ||
                parts.any { !Regex("[A-Za-z_$][A-Za-z0-9_$]*").matches(it) }) return false
            var file = root
            for (part in parts.dropLast(1) + "$simple.java") {
                file = file.resolve(part)
                if (Files.isSymbolicLink(file)) return false
            }
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 262_144) return false
            val bytes = Files.readString(file)
            val result = parser.parse(bytes)
            unit = result.result.orElse(null) ?: return false
            if (!result.isSuccessful || !ForgeJavaLexicalLayout.stableEscapeLayout(bytes, unit) ||
                unit.packageDeclaration.orElse(null)?.nameAsString != parts.dropLast(1).joinToString(".")) return false
            current = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
            if (current.nameAsString != simple || current.members.any { it is TypeDeclaration<*> &&
                    it.nameAsString.javaLookupKey() in blockedNames } ||
                current.fields.any { field -> field.variables.any { it.nameAsString.javaLookupKey() in blockedNames } })
                return false
        }
    }

    private fun plan(
        file: Path, source: String, sourceRoot: Path, parser: JavaParser, ancestry: SourceClassAncestry?,
        declaredOwners: () -> Set<String>?,
    ): Result? {
        if (Regex("\r(?!\n)").containsMatchIn(source)) refuse("unsupported line ending")
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) refuse("cannot resolve constructors in invalid Java")
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports
        val byImport = apis.mapNotNull { api ->
            val matching = imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == api.sourceType }
            if (matching.size > 1) refuse("duplicate legacy chat import")
            matching.singleOrNull()?.let { api to it }
        }.toMap()
        val admittedBases = mutableListOf<Pair<ClassOrInterfaceDeclaration, String?>>()
        val wildcardProof = if (supported == null && imports.count { !it.isStatic && it.isAsterisk } == 1 &&
            imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == chatPackage } &&
            imports.none { it.isStatic && it.isAsterisk })
            nativeWildcardProof(file, sourceRoot, unit, parser, ancestry, admittedBases)
        else SourceClassAncestry.ExpressionOwner.UNVERIFIED
        val wildcard = wildcardProof != SourceClassAncestry.ExpressionOwner.UNVERIFIED
        val inferred = if (!wildcard) emptyList() else apis.filter { api ->
            api !in byImport && imports.none { !it.isAsterisk && it.name.identifier == api.simpleName } &&
                unit.findAll(ObjectCreationExpr::class.java).any { it.type.nameWithScope == api.simpleName }
        }
        val active = byImport.keys + inferred
        if (active.isEmpty()) return null
        if (imports.any { imp -> imp.isStatic && active.any { imp.nameAsString.startsWith(it.sourceType + ".") } })
            refuse("legacy chat static member")

        val allNames = unit.findAll(SimpleName::class.java).filter { it.findAncestor(ImportDeclaration::class.java).isEmpty }
        val componentImports = imports.filter { !it.isAsterisk && it.name.identifier == "Component" }
        val canonical = componentImports.singleOrNull()?.takeIf { !it.isStatic && it.nameAsString == component }
        if (componentImports.size != (if (canonical == null) 0 else 1))
            refuse("ambiguous Component import")
        val componentNames = allNames.filter { it.identifier == "Component" }
        if (canonical == null && !wildcard && componentNames.isNotEmpty()) refuse("unresolved existing Component name")
        if (componentNames.any { node ->
                val parent = node.parentNode.orElse(null)
                parent is VariableDeclarator || parent is Parameter || parent is TypeDeclaration<*> || parent is TypeParameter
            }) refuse("Component name is locally shadowed")

        val factories = mutableListOf<Edit>()
        val receipts = mutableListOf<Change>()
        var wildcardSites = emptyList<ObjectCreationExpr>()
        for (api in active) {
            val calls = unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == api.simpleName }
            val privateTitle = calls.singleOrNull()?.let { privateMenuTitle(unit, source, api, it, declaredOwners, sourceRoot, parser) }
            val acceptedNames = calls.map { it.type.name } + listOfNotNull(privateTitle?.name)
            if (privateTitle != null) {
                val range = privateTitle.range.orElseThrow()
                val start = source.offset(range.begin)
                val end = source.offset(range.end) + 1
                val before = source.substring(start, end)
                if (before != api.simpleName) refuse("unsupported private title type spelling")
                factories += Edit(start, end, "Component")
                receipts += Change(file, range.begin.line, "Preserve the private shared menu title", before, "Component",
                    Confidence.HIGH, api.rule)
            }
            if (calls.isEmpty() || allNames.any { n ->
                    n.identifier == api.simpleName && acceptedNames.none { it === n }
                }) refuse("legacy chat concrete type is used outside a constructor")
            for (call in calls) {
                if ((call.type.nameWithScope != api.simpleName && call.type.nameWithScope != api.sourceType) ||
                    call.scope.isPresent || call.anonymousClassBody.isPresent ||
                    call.typeArguments.isPresent || call.type.typeArguments.isPresent ||
                    (if (api.factory == "literal") call.arguments.size != 1 else call.arguments.isEmpty())
                ) refuse("unsupported legacy chat construction")
                var expression: Node = call
                while (expression.parentNode.orElse(null) is EnclosedExpr) expression = expression.parentNode.get()
                val parent = expression.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === expression && parent.nameAsString !in stableReceivers &&
                    !freshTranslationString(unit, source, api, call, parent, declaredOwners))
                    refuse("constructor chains into an unverified concrete member")
                if (supported == null && parent is MethodCallExpr &&
                    parent.arguments.any { it === expression } && opaqueParameterReceiver(parent))
                    refuse("direct chat argument reaches an unproved parameter receiver")
                if (parent is VariableDeclarator && parent.type.isVarType)
                    refuse("var would change the inferred concrete type")
                val range = call.range.orElseThrow()
                val start = source.offset(range.begin)
                val end = source.offset(call.type.range.orElseThrow().end) + 1
                val previous = source.substring(start, end)
                val matchingPrefix = Regex("""new[ \t\r\n]+${Regex.escape(call.type.nameWithScope)}""")
                if (!matchingPrefix.matches(previous)) refuse("comments or unusual tokens in constructor prefix")
                if (supported == null && noticeAuthority == null && componentPatternShadowsFactory(call))
                    refuse("Component name is locally shadowed")
                val next = "Component.${api.factory}"
                factories += Edit(start, end, next)
                receipts += Change(file, range.begin.line, "Use the target Component factory", previous, next,
                    Confidence.MEDIUM, api.rule)
            }
            if (wildcard && active.size == 1) wildcardSites = calls
        }
        if (factories.isNotEmpty() && wildcardProof == SourceClassAncestry.ExpressionOwner.VALUE_SHADOW) {
            val projectTypes = declaredOwners()?.mapTo(mutableSetOf()) { it.javaLookupKey() }
                ?: refuse("cannot establish project chat owners; chat import left unchanged")
            val currentPackage = unit.packageDeclaration.orElseThrow().nameAsString
            val stockRoles = setOf(component) + active.map { it.sourceType }
            val lexicalTypes = setOf("$currentPackage.Component") + active.map { "$currentPackage.${it.simpleName}" }
            if ((stockRoles + lexicalTypes).any { sourceOwnsQualifiedType(projectTypes, it) })
                refuse("project chat owner prevents native factory binding; source retained")
            refuse("inherited Component value shadows the target chat factory; source retained")
        }
        val importEdits = byImport.values.sortedBy { it.range.orElseThrow().begin }.mapIndexed { i, node ->
            val range = node.range.orElseThrow()
            val start = source.offset(range.begin)
            val end = source.offset(range.end) + 1
            val previous = source.substring(start, end)
            // Dropping comments attached inside an import would sever user metadata.
            if (previous.contains("/*") || previous.contains("//")) refuse("comment inside legacy chat import")
            Edit(start, end, if (i == 0 && canonical == null && !wildcard) "import $component;" else "")
        }
        val result = (factories + importEdits).sortedByDescending(Edit::start)
            .fold(source) { body, edit -> body.replaceRange(edit.start, edit.end, edit.text) }
        val importsTranslationTarget = supported == null && noticeAuthority == null &&
            active.singleOrNull()?.simpleName == "TranslatableComponent" &&
            (!wildcard || (byImport.isEmpty() && canonical == null))
        val wildcardPackage = if (importsTranslationTarget && wildcard) {
            unit.packageDeclaration.orElseThrow().nameAsString
        } else null
        val bases = if (wildcardPackage == null) emptySet() else wildcardParents(wildcardSites, admittedBases)
        return Result(result, receipts, importsTranslationTarget, wildcardPackage, bases)
    }

    // A positive instanceof pattern is definitely in scope in its then arm,
    // not in the else arm or an unrelated method in the same compilation unit.
    private fun componentPatternShadowsFactory(site: ObjectCreationExpr): Boolean {
        var child: Node = site
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return false
            val test = when {
                parent is IfStmt && parent.thenStmt === child -> parent.condition
                parent is ConditionalExpr && parent.thenExpr === child -> parent.condition
                else -> null
            }
            if (test is InstanceOfExpr) {
                val binding = test.pattern.orElse(null) as? TypePatternExpr
                if (binding?.name?.identifier == "Component") return true
            }
            child = parent
        }
    }

    /**
     * A simple value name that binds a callable/lambda parameter remains open:
     * its recipient can observe the original constructor's nominal Java class.
     * Do not borrow an outer parameter's spelling across a class member boundary.
     */
    private fun opaqueParameterReceiver(call: MethodCallExpr): Boolean =
        call.scope.orElse(null)?.let { clearName(it) }?.let { receiver ->
            reachesParameter(call, receiver, 24)
        } ?: false

    private fun clearName(value: com.github.javaparser.ast.expr.Expression): String? {
        var scope = value
        while (scope is EnclosedExpr) scope = scope.inner
        return (scope as? NameExpr)?.nameAsString
    }

    private fun reachesParameter(site: Node, receiver: String, budget: Int): Boolean {
        if (budget == 0) return false
        var child: Node = site
        var parent = child.parentNode.orElse(null)
        while (parent != null) {
            when (parent) {
                is CallableDeclaration<*> -> return parent.parameters.any { it.nameAsString == receiver }
                is LambdaExpr -> if (parent.parameters.any { it.nameAsString == receiver }) return true
                is TypeDeclaration<*> -> return false
                is ObjectCreationExpr -> if (parent.anonymousClassBody.orElse(null)?.any { it === child } == true)
                    return false
                is BlockStmt -> {
                    val statement = parent.statements.indexOfFirst { it === child }
                    // A single preceding declaration in the same block is the Java value
                    // binding. Resolve its initializer at that declaration, not the callsite.
                    if (statement > 0) for (candidate in parent.statements.take(statement).asReversed()) {
                        val declaration = (candidate as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
                        if (declaration.variables.none { it.nameAsString == receiver }) continue
                        val single = declaration.variables.singleOrNull() ?: return false
                        if (!declaration.isFinal) return false
                        val initial = single.initializer.orElse(null) ?: return false
                        return clearName(initial)?.let { reachesParameter(candidate, it, budget - 1) } ?: false
                    }
                }
            }
            child = parent
            parent = child.parentNode.orElse(null)
        }
        return false
    }

    // The stock member proof applies only inside the exact declaration that used it.
    // A sibling class cannot supply inherited names at a constructor in another class.
    private fun wildcardParents(
        sites: List<ObjectCreationExpr>,
        admittedBases: List<Pair<ClassOrInterfaceDeclaration, String?>>,
    ): Set<String>? {
        val required = linkedSetOf<String>()
        for (site in sites) {
            var node: Node = site
            while (true) {
                for ((scope, owner) in admittedBases) {
                    if (scope !== node) continue
                    if (owner == null) return null
                    required += owner
                }
                node = node.parentNode.orElse(null) ?: break
            }
        }
        return required
    }

    /**
     * Narrow wildcard proof: there is one wildcard, no competing package-local
     * symbol and no unknown enclosing ancestry. Item and its two interfaces
     * have none of the three relevant nested names on these exact profiles.
     */
    private fun nativeWildcardProof(
        file: Path, root: Path, unit: CompilationUnit, parser: JavaParser, ancestry: SourceClassAncestry?,
        admittedBases: MutableList<Pair<ClassOrInterfaceDeclaration, String?>>,
    ): SourceClassAncestry.ExpressionOwner {
        val unknown = SourceClassAncestry.ExpressionOwner.UNVERIFIED
        var inheritedValue = false
        val from = unit.packageDeclaration.orElse(null)?.nameAsString ?: return unknown
        if (from == chatPackage || from == "java.lang" || root.resolve(from.replace('.', '/')) != file.parent)
            return unknown
        val dangerous = apis.map { it.simpleName }.toSet() + "Component"
        val possibleShadows = dangerous + "Item"
        if (unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString in possibleShadows || it !is ClassOrInterfaceDeclaration
            } || unit.findAll(TypeParameter::class.java).any { it.nameAsString in possibleShadows }) return unknown
        val nativeItem = "net.minecraft.world.item.Item"
        val parents = unit.findAll(ClassOrInterfaceDeclaration::class.java)
        if (parents.any { it.implementedTypes.isNotEmpty() } ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return unknown
        for (type in parents) for (base in type.extendedTypes) {
            val name = base.nameWithScope
            if (name == nativeItem || name == "Item" && unit.imports.any {
                    !it.isStatic && !it.isAsterisk && it.nameAsString == nativeItem
                }) {
                // The native shortcut is conditional: a project owner invalidates it.
                var ambiguous = false
                if (name != nativeItem) for (entry in unit.imports) {
                    if (!entry.isAsterisk && entry.name.identifier == name &&
                        (entry.isStatic || entry.nameAsString != nativeItem)) {
                        ambiguous = true
                        break
                    }
                }
                val owner = if (ambiguous) null else nativeItem
                admittedBases.add(type to owner)
                continue
            }
            if (ancestry == null || parents.size != 1 || !type.isTopLevelType) return unknown
            val first = name.substringBefore('.')
            if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first } ||
                unit.findAll(TypeParameter::class.java).any { it.nameAsString == first }) return unknown
            val imp = unit.imports.singleOrNull {
                !it.isAsterisk && !it.isStatic && it.name.identifier == first
            } ?: return unknown
            when (ancestry.expressionOwner(
                imp.nameAsString + name.removePrefix(first), dangerous, setOf("Component"),
                setOf(nativeItem, "java.lang.Object"),
                { pkg ->
                    val dir = root.resolve(pkg.replace('.', '/'))
                    Files.isDirectory(dir, NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)
                },
            )) {
                SourceClassAncestry.ExpressionOwner.UNVERIFIED -> return unknown
                SourceClassAncestry.ExpressionOwner.VALUE_SHADOW -> inheritedValue = true
                SourceClassAncestry.ExpressionOwner.CLEAR -> Unit
            }
        }
        val cleanPeers = Files.list(file.parent).use { candidates ->
            candidates.filter { it.fileName.toString().endsWith(".java") }.allMatch { peer ->
                if (!Files.isRegularFile(peer, NOFOLLOW_LINKS)) return@allMatch false
                val parsed = parser.parse(Files.readString(peer))
                parsed.isSuccessful && parsed.result.orElseThrow().let { other ->
                    other.packageDeclaration.orElse(null)?.nameAsString == from &&
                        other.types.none { it.nameAsString in dangerous }
                }
            }
        }
        return if (!cleanPeers) unknown
            else if (inheritedValue) SourceClassAncestry.ExpressionOwner.VALUE_SHADOW
            else SourceClassAncestry.ExpressionOwner.CLEAR
    }

    private fun String.offset(position: Position): Int {
        var start = 0
        repeat(position.line - 1) {
            val next = indexOf('\n', start)
            if (next < 0) refuse("ambiguous Java token position")
            start = next + 1
        }
        return start + position.column - 1
    }

    private fun refuse(reason: String): Nothing = throw Refusal(reason)
}
