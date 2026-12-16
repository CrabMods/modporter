package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Direct Screen callback, not a blanket GuiGraphics -> PoseStack substitution.
 * Both native Component overloads use visual-order text and integer width/2,
 * then issue a shadowed draw. Neither a String nor a tooltip is this overload. */
internal object Forge1192ScreenFrame : Pass {
    override val name = "Forge 1.19.2 centered screen component"
    override val order = 44
    private const val FRAME = "forge1192-screen-centered-component"
    private const val GRID = "forge1192-screen-button-grid"
    private const val TIP = "forge1192-screen-tooltip-contract"
    override val registeredRuleIds = setOf(FRAME, TIP, GRID, Forge1192SettingsPanel.ID)
    private const val GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val GUI = "net.minecraft.client.gui.GuiComponent"
    private const val FONT = "net.minecraft.client.gui.Font"
    private const val COMPONENT = "net.minecraft.network.chat.Component"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val POSE = "com.mojang.blaze3d.vertex.PoseStack"
    private const val TOOLTIP = "net.minecraft.client.gui.components.Tooltip"
    private val owners = setOf(GRAPHICS, SCREEN, GUI, FONT, COMPONENT, STACK, POSE)
    private val reserved = owners.map { it.substringAfterLast('.') }.toSet() +
        setOf("net", "com", "font", "height", "width", "title", "Override", "Nonnull")
    private val renderCalls = setOf("render", "renderWithTooltip")
    private val arithmetic = setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS,
        BinaryExpr.Operator.MULTIPLY, BinaryExpr.Operator.DIVIDE)

    // A top-level source type in the screen's package wins over the implicit
    // java.lang import, including on a secondary source root. Check only the
    // packages we are emitting into; a distant project's Math is harmless.
    private fun bridgeOwners(screenOwners: Collection<String>): Set<String> {
        val names = Forge1192SettingsPanel.owners
        val implicit = names.filter { it.startsWith("java.lang.") }.map { it.substringAfterLast('.') }
        val packages = screenOwners.map { it.substringBeforeLast('.') }.distinct()
        return names + packages.flatMap { pkg -> implicit.map { simple -> "$pkg.$simple" } }
    }

    // A direct Screen frame declares no nested type or extra callback. Only
    // plain this selects the same retained fields here; do not infer a peer,
    // an enclosing instance, or the owner of a widget callback.
    private fun Expression.currentInstance() = this is ThisExpr && typeName.isEmpty

    private fun Expression.frameMember(allowThis: Boolean): String? = when (this) {
        is NameExpr -> nameAsString
        is FieldAccessExpr -> if (allowThis && scope.currentInstance() && typeArguments.isEmpty) nameAsString else null
        else -> null
    }

    private fun integer(value: Expression, names: Set<String>, allowThis: Boolean = false): Boolean = when (value) {
        is IntegerLiteralExpr -> true
        is NameExpr -> value.nameAsString in names
        is FieldAccessExpr -> value.frameMember(allowThis) in setOf("width", "height")
        is EnclosedExpr -> integer(value.inner, names, allowThis)
        is BinaryExpr -> value.operator in arithmetic && integer(value.left, names, allowThis) &&
            integer(value.right, names, allowThis)
        is UnaryExpr -> value.operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS) &&
            integer(value.expression, names, allowThis)
        else -> false
    }

    private fun call(statement: Statement): MethodCallExpr? =
        (statement as? ExpressionStmt)?.expression as? MethodCallExpr

    private fun Expression.named(id: String) = this is NameExpr && nameAsString == id

    private fun matchesLabel(
        label: Expression, type: ClassOrInterfaceDeclaration, constants: Set<String>, grid: Boolean,
    ): Boolean {
        val ctor = type.constructors.singleOrNull() ?: return false
        val parameter = ctor.parameters.singleOrNull() ?: return false
        if (parameter.isVarArgs || parameter.nameAsString in reserved ||
            ctor.typeParameters.isNotEmpty() || ctor.thrownExceptions.isNotEmpty()) return false
        val statements = ctor.body.statements
        val init = statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return false
        if (init.isThis || init.expression.isPresent || init.typeArguments.isPresent) return false
        val arg = init.arguments.singleOrNull() ?: return false
        val fields = type.fields.filterNot { it.variables.single().nameAsString in constants }
        if (label.frameMember(!grid) == "title") return parameter.type.asString() == "Component" &&
            arg.named(parameter.nameAsString) && statements.size == 1 && fields.isEmpty()

        val field = fields.singleOrNull { it.variables.single().typeAsString == "ItemStack" } ?: return false
        val state = fields.filter { it !== field }
        if ((!grid && state.isNotEmpty()) || state.any { !it.isPrivate || it.isStatic || !it.isFinal ||
                it.variables.single().initializer.isPresent } || statements.size != state.size + 2) return false
        for ((extra, line) in state.zip(statements.drop(2))) {
            val variable = extra.variables.single()
            val assign = (line as? ExpressionStmt)?.expression as? AssignExpr ?: return false
            val create = assign.value as? ObjectCreationExpr ?: return false
            if (assign.operator != AssignExpr.Operator.ASSIGN || assign.target.toString() !in
                setOf(variable.nameAsString, "this." + variable.nameAsString) ||
                create.type.asString() != variable.typeAsString || create.anonymousClassBody.isPresent ||
                create.arguments.singleOrNull()?.named(parameter.nameAsString) != true) return false
        }
        val item = field.variables.single()
        if (!field.isPrivate || field.isStatic || !field.isFinal || item.initializer.isPresent ||
            item.type.asString() != "ItemStack" || parameter.type.asString() != "ItemStack" ||
            item.nameAsString in reserved) return false
        val set = (statements[1] as? ExpressionStmt)?.expression as? AssignExpr ?: return false
        val target = set.target as? FieldAccessExpr ?: return false
        val receiver = target.scope as? ThisExpr ?: return false
        if (receiver.typeName.isPresent || set.operator != AssignExpr.Operator.ASSIGN ||
            target.nameAsString != item.nameAsString || !set.value.named(parameter.nameAsString)) return false
        val literal = arg as? MethodCallExpr ?: return false
        if (literal.scope.orElse(null)?.named("Component") != true || literal.nameAsString != "literal" ||
            literal.typeArguments.isPresent || literal.arguments.singleOrNull() !is StringLiteralExpr) return false
        val read = label as? MethodCallExpr ?: return false
        return read.scope.orElse(null)?.frameMember(!grid) == item.nameAsString && read.nameAsString == "getDisplayName" &&
            !read.typeArguments.isPresent && read.arguments.isEmpty()
    }

    private data class Patch(val start: Int, val end: Int, val text: String)
    private data class Plan(val source: String, val line: Int, val gridOwner: String? = null,
                            val settings: Forge1192SettingsPanel.Plan? = null)

    private fun plan(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, body: String,
                     grid: Forge1192ButtonPanel.Grid?): Plan? {
        val rawImports = unit.imports.map { it.nameAsString }
        if (unit.imports.any { it.isAsterisk || it.isStatic } || rawImports.toSet().size != rawImports.size ||
            (grid == null && rawImports.any { it !in setOf(GRAPHICS, SCREEN, COMPONENT, STACK, "javax.annotation.Nonnull") }) ||
            COMPONENT !in rawImports || unit.types.singleOrNull() !== type || type.nameAsString in reserved ||
            type.isInterface || type.implementedTypes.isNotEmpty() || type.typeParameters.isNotEmpty() ||
            (grid == null && type.members.size != type.fields.size + 2) || type.constructors.size != 1 ||
            unit.findAll(TypeDeclaration::class.java).size != 1 || "\\u" in body ||
            body.any(Character::isIdentifierIgnorable)) return null
        val method = type.getMethodsByName("render").singleOrNull() ?: return null
        val params = method.parameters
        if (method.nameAsString != "render" || method.isStatic || !method.isPublic || !method.type.isVoidType ||
            method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty() ||
            method.annotations.singleOrNull()?.nameAsString != "Override" ||
            params.map { it.type.asString() } != listOf("GuiGraphics", "int", "int", "float") ||
            params.any { it.isVarArgs || it.annotations.any { a -> a.nameAsString != "Nonnull" ||
                !a.isMarkerAnnotationExpr || "javax.annotation.Nonnull" !in rawImports } } ||
            unit.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "GuiGraphics" } != 1) return null
        val names = params.map { it.nameAsString }
        if (names.toSet().size != 4 || names.any { it in reserved }) return null
        val constants = mutableSetOf<String>()
        for (field in type.fields) {
            val item = field.variables.singleOrNull() ?: return null
            if (item.nameAsString in reserved || item.nameAsString in names) return null
            if (field.isStatic) {
                if (!field.isFinal || item.type.asString() != "int" ||
                    !integer(item.initializer.orElse(null) ?: return null, constants) ||
                    !constants.add(item.nameAsString)) return null
            } else if (STACK !in rawImports) return null
        }
        val statements = method.body.orElse(null)?.statements ?: return null
        if (statements.size !in 2..3) return null
        if (statements.size == 3) {
            val background = call(statements.first()) ?: return null
            if (background.nameAsString != "renderBackground" || background.typeArguments.isPresent ||
                (background.scope.isPresent && (grid != null || !background.scope.get().currentInstance())) ||
                background.arguments.singleOrNull()?.named(names[0]) != true) return null
        }
        val parent = call(statements.last()) ?: return null
        val scope = parent.scope.orElse(null) as? SuperExpr ?: return null
        if (scope.typeName.isPresent || parent.nameAsString != "render" || parent.typeArguments.isPresent ||
            parent.arguments.size != 4 || !parent.arguments.indices.all { parent.arguments[it].named(names[it]) }) return null
        val draw = call(statements[statements.size - 2]) ?: return null
        val graphics = draw.scope.orElse(null) as? NameExpr ?: return null
        val args = draw.arguments
        if (!graphics.named(names[0]) || draw.nameAsString != "drawCenteredString" || draw.typeArguments.isPresent ||
            args.size != 5 || args[0].frameMember(grid == null) != "font" ||
            !matchesLabel(args[1], type, constants, grid != null) ||
            args.drop(2).any { !integer(it, constants + setOf("width", "height"), grid == null) }) return null
        val font = args[0].tokenRange.orElse(null)?.toString() ?: return null

        val lines = listOf(0) + body.indices.filter { body[it] == '\n' }.map { it + 1 }
        fun edit(node: Node, expected: String, replacement: String): Patch? {
            val range = node.range.orElse(null) ?: return null
            val start = (lines.getOrNull(range.begin.line - 1) ?: return null) + range.begin.column - 1
            val end = (lines.getOrNull(range.end.line - 1) ?: return null) + range.end.column
            if (start !in 0 until end || end > body.length || body.substring(start, end) != expected) return null
            return Patch(start, end, replacement)
        }
        val patches = mutableListOf(
            edit(unit.imports.single { it.nameAsString == GRAPHICS }.name, GRAPHICS, POSE) ?: return null,
            edit(params[0].type, "GuiGraphics", "PoseStack") ?: return null,
            edit(graphics, names[0], GUI) ?: return null,
            edit(args[0], font, names[0] + ", " + font) ?: return null,
        )
        if (grid != null) {
            for ((node, replacement) in grid.changes) {
                val exact = node.tokenRange.orElse(null)?.toString() ?: return null
                patches += edit(node, exact, replacement) ?: return null
            }
            val tail = statements.last()
            val current = tail.tokenRange.orElse(null)?.toString() ?: return null
            val newline = if ("\r\n" in body) "\r\n" else "\n"
            val flush = "modporterFlush(" + names.take(3).joinToString(", ") + ");"
            patches += edit(tail, current, current + newline + "        " + flush) ?: return null
            val bridge = Forge1192ButtonPanelBridge.source.prependIndent("    ").trimStart().replace("\n", newline)
            patches += edit(method.annotations.single(), "@Override", bridge + newline + newline + "    @Override") ?: return null
        }
        val result = StringBuilder(body)
        var limit = body.length
        for ((start, end, text) in patches.sortedByDescending { it.start }) {
            if (end > limit) return null
            result.replace(start, end, text)
            limit = start
        }
        return Plan(result.toString(), draw.begin.orElseThrow().line,
            if (grid == null) null else unit.packageDeclaration.orElseThrow().nameAsString + "." + type.nameAsString)
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(root: Path, write: Boolean): PassResult {
        val java = root.resolve("src/main/java")
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        fun sources() = Files.walk(java).use { paths ->
            paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                .sorted().toList().associateWith { Files.readString(it) }
        }
        val input = sources()
        val output = linkedMapOf<Path, Plan>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        for ((file, body) in input) {
            if ("GuiGraphics" !in body || "drawCenteredString" !in body || "Screen" !in body) continue
            fun reject(reason: String, rule: String = FRAME, line: Int = 1) =
                PassResult(name, emptyList(), refusals = listOf(RuleRefusal(rule, file, line, reason)))
            val parsed = parser.parse(body)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return reject("Cannot prove the native screen callback")
            val unit = parsed.result.get()
            val imports = unit.imports.filterNot { it.isAsterisk || it.isStatic }.map { it.nameAsString }
            if (GRAPHICS !in imports || SCREEN !in imports) continue
            val type = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
                .singleOrNull { it.extendedTypes.singleOrNull()?.asString() == "Screen" } ?: continue
            val draw = type.findAll(MethodCallExpr::class.java).firstOrNull { it.nameAsString == "drawCenteredString" }
                ?: continue
            if (Forge1192MenuRows.claims(unit, type) || Forge1192PagedControls.claims(unit, type)) continue
            val at = draw.begin.orElseThrow().line
            val tooltip = type.findAll(MethodCallExpr::class.java).firstOrNull { it.nameAsString in setOf("tooltip", "setTooltip") }
            val grid = if (TOOLTIP in imports && tooltip != null) Forge1192ButtonPanel.inspect(unit, type) ?: return reject(
                "Keep tooltip creation, replacement, narration and delayed focus handling together; a lazy OnTooltip is not equivalent",
                TIP, tooltip.name.begin.orElseThrow().line) else null
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return reject("Missing screen owner", line = at)
            if (file != java.resolve(pkg.replace('.', '/')).resolve(type.nameAsString + ".java"))
                return reject("Unproved source owner for screen class", line = at)
            if (grid == null && TOOLTIP !in imports && tooltip == null) {
                val settings = Forge1192SettingsPanel.inspect(unit, type, body)
                if (settings != null) {
                    if (!parser.parse(settings.source).isSuccessful)
                        return reject("Invalid settings panel postimage", Forge1192SettingsPanel.ID, at)
                    output[file] = Plan(settings.source, at, settings = settings)
                    continue
                }
            }
            val plan = plan(unit, type, body, grid) ?: return reject(
                "Unproved screen frame: require one native Component label, a retained pose and exact callback order", line = at)
            if (grid != null && !parser.parse(plan.source).isSuccessful)
                return reject("Invalid native button grid postimage", TIP, at)
            output[file] = plan
        }
        if (output.isEmpty()) return PassResult(name, emptyList())
        val settings = output.values.mapNotNull { it.settings }
        if (settings.isNotEmpty()) {
            fun hold(reason: String): PassResult {
                val (path, first) = output.entries.first()
                return PassResult(name, emptyList(), refusals =
                    listOf(RuleRefusal(Forge1192SettingsPanel.ID, path, first.line, reason)))
            }
            val snapshot = Forge1192JavaSources.snapshotWithPeers(root)
                ?: return hold("Settings panels require a stable Java-only source graph")
            if (settings.size != output.size || settings.map { it.owner.substringAfterLast('.') }.distinct().size != settings.size)
                return hold("Keep the settings registration and all screen callers together")
            if (snapshot.filterKeys { it.startsWith(java) } != input)
                return hold("Settings sources changed while planning")
            val witnessed = mutableSetOf<String>()
            for ((file, source) in snapshot) {
                if (file in output) continue
                if ("\\u" in source || source.any(Character::isIdentifierIgnorable))
                    return hold("Ambiguous settings peer at $file")
                val result = parser.parse(source)
                if (!result.isSuccessful || result.result.isEmpty ||
                    !Forge1192SettingsPanel.acceptsPeer(result.result.get(), settings, witnessed.takeIf { file in input }))
                    return hold("Unverified settings registration, callback or mixin at $file")
            }
            // A reference from a test or secondary source root cannot supply
            // the missing main caller. Every peer above must still be safe.
            if (settings.any { it.takesContext && it.owner !in witnessed })
                return hold("No direct main caller forwarding the settings loading context")
            val roots = settings.filter { it.takesContext }.map { it.owner.substringBefore('.') }
            val conflict = Forge1192NativeOwnerCensus.conflict(root, owners + bridgeOwners(settings.map { it.owner }) + roots)
            if (conflict != null) return hold(conflict)
            if (write && !Forge1192JavaSources.publishMainWithPeers(root, snapshot, output.mapValues { it.value.source }))
                return hold("Settings source graph changed before publication")
            return PassResult(name, output.map { (file, plan) ->
                Change(file, plan.line, "Preserve native settings registration, callback order, wide button slices and focus",
                    input.getValue(file), plan.source, Confidence.HIGH, Forge1192SettingsPanel.ID)
            })
        }
        // A call via Screen (or an inferred receiver) need not spell the name of
        // our subclass. Resolve the pending cohort before checking the other files:
        // independent callbacks may each contain super.render, and text in a
        // comment or string, or the prefix of a different type, isn't a use.
        val classes = output.keys.mapTo(linkedSetOf()) { it.fileName.toString().removeSuffix(".java") }
        val grids = output.values.mapNotNull { it.gridOwner }.associateBy { it.substringAfterLast('.') }
        for ((file, text) in input) {
            if (file in output) continue
            fun open() = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(FRAME, file, 1,
                "Open screen consumers or subclasses; keep callback and callers together")))
            if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return open()
            if ("render" !in text && classes.none { it in text }) continue
            val scan = parser.parse(text)
            if (!scan.isSuccessful || scan.result.isEmpty) return open()
            val peer = scan.result.get()
            val mentions = (peer.findAll(SimpleName::class.java).map { it.identifier } +
                peer.imports.map { it.name.identifier }).filter { it in classes }.toSet()
            for (name in mentions) {
                val owner = grids[name] ?: return open()
                if (!Forge1192ButtonPanel.installed(peer, owner)) return open()
            }
            if (peer.findAll(MethodReferenceExpr::class.java).any { it.identifier in renderCalls } ||
                peer.findAll(MethodCallExpr::class.java).any { it.nameAsString in renderCalls && it.arguments.size == 4 })
                return open()
        }
        val conflict = Forge1192NativeOwnerCensus.conflict(root,
            if (grids.isEmpty()) owners else owners + bridgeOwners(grids.values), closedJavaTree = true)
        if (conflict != null || (write && sources() != input)) {
            val (path, plan) = output.entries.first()
            return PassResult(name, emptyList(), refusals = listOf(RuleRefusal(FRAME, path, plan.line,
                conflict ?: "Screen sources changed before publication")))
        }
        if (write) for ((file, plan) in output) Files.writeString(file, plan.source)
        return PassResult(name, output.map { (file, plan) ->
            val description = if (plan.gridOwner == null) "Keep centered Component visual order, integer centering and native shadow"
                else "Keep button order, eager tooltip updates, narration, keyboard navigation and deferred placement"
            Change(file, plan.line, description, input.getValue(file), plan.source, Confidence.HIGH,
                if (plan.gridOwner == null) FRAME else GRID)
        })
    }
}
