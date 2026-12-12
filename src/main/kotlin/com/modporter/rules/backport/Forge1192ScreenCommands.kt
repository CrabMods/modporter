package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.*
import java.nio.file.Path

/** Non-previewable preset commands fired by a screen. Modern sendCommand and
 * legacy commandSigned both enter Forge's local dispatcher before the signed
 * command path. Neither chatSigned("/" + input, ...) nor commandUnsigned does.
 * Keep the original close, player re-read, and string evaluation in place. */
internal object Forge1192ScreenCommands : Pass {
    override val name = "Forge 1.19.2 preset screen commands"
    override val order = 46
    private const val ID = "forge1192-screen-command-signed"
    override val registeredRuleIds = setOf(ID)
    private const val GAME = "net.minecraft.client.Minecraft"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val PLAYER = "net.minecraft.client.player.LocalPlayer"
    private const val CONNECTION = "net.minecraft.client.multiplayer.ClientPacketListener"
    private const val DISPATCHER = "com.mojang.brigadier.CommandDispatcher"
    private const val COMMANDS = "net.minecraft.commands.Commands"
    private const val SOURCE = "net.minecraft.commands.CommandSourceStack"
    private const val STRING = "com.mojang.brigadier.arguments.StringArgumentType"
    private const val SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent"
    private const val EVENT = "net.minecraftforge.event.RegisterCommandsEvent"
    private const val MOD = "net.minecraftforge.fml.common.Mod"
    private val dispatch = setOf(DISPATCHER, COMMANDS, SOURCE, STRING)
    private val owners = dispatch + setOf(MOD, EVENT, SUBSCRIBE, GAME, SCREEN, PLAYER, CONNECTION, "java.lang.String",
        "net.minecraft.network.chat.Component", "net.minecraftforge.client.ClientCommandHandler")
    private val sensitive = owners.map { it.substringAfterLast('.') }.toSet()
    private val word = Regex("[a-zA-Z0-9_.:+-]+")
    private data class PathShape(val literals: List<String>, val lastWord: Boolean)
    private data class Request(val call: MethodCallExpr, val replacement: String, val paths: List<PathShape>)
    private data class Registration(val owner: CompilationUnit, val name: String, val root: Branch)
    private data class Branch(
        val literal: String?, val plain: Boolean, val executes: Boolean, val children: List<MethodCallExpr>,
    )
    private fun stop(): Nothing = throw IllegalArgumentException("unverified command route")
    private fun Node.parent() = parentNode.orElse(null)
    private fun Node.raw() = tokenRange.orElseThrow().toString()
    private fun Expression.name(id: String) = this is NameExpr && nameAsString == id
    private fun Expression.call(id: String, size: Int) = (this as? MethodCallExpr)?.takeIf {
        it.nameAsString == id && it.arguments.size == size && !it.typeArguments.isPresent
    } ?: stop()
    private fun Statement.expr() = (this as? ExpressionStmt)?.expression ?: stop()
    private fun Expression.literal(): String {
        val token = this as? StringLiteralExpr ?: stop()
        require('\\' !in token.value && token.raw() == "\"" + token.value + "\"")
        return token.value
    }

    /** Only a literal command, optionally followed by one data operand. This
     * operand stays in the caller, with Java's original String conversion. */
    private fun shape(value: Expression): PathShape {
        val prefix: String
        if (value is BinaryExpr) {
            require(value.operator == BinaryExpr.Operator.PLUS)
            val right = value.right
            require(right is NameExpr || right is MethodCallExpr && right.arguments.isEmpty() &&
                !right.typeArguments.isPresent && right.scope.orElse(null) is NameExpr)
            val first = value.left.literal()
            require(first.endsWith(" "))
            prefix = first.dropLast(1)
        } else prefix = value.literal()
        val path = prefix.split(' ')
        require(path.isNotEmpty() && path.all { word.matches(it) })
        return PathShape(path, value is BinaryExpr)
    }

    private fun binding(unit: CompilationUnit, required: Set<String>) {
        val imports = unit.imports.associate { it.name.identifier to it.nameAsString }
        require(imports.size == unit.imports.size && unit.imports.none { it.isStatic || it.isAsterisk } &&
            imports.values.containsAll(required) && imports.none { (name, owner) -> name in sensitive && owner !in owners })
        require(unit.findAll(VariableDeclarator::class.java).none { it.nameAsString in sensitive } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString in sensitive } &&
            unit.findAll(TypeParameter::class.java).none { it.nameAsString in sensitive })
    }

    private fun request(unit: CompilationUnit, send: MethodCallExpr): Request {
        binding(unit, setOf(GAME, SCREEN))
        val method = send.findAncestor(MethodDeclaration::class.java).orElse(null) ?: stop()
        val type = method.parent() as? ClassOrInterfaceDeclaration ?: stop()
        val command = method.parameters.singleOrNull() ?: stop()
        require(unit.types.singleOrNull() === type && type.extendedTypes.singleOrNull()?.asString() == "Screen" &&
            !type.isInterface && !type.isAbstract && type.typeParameters.isEmpty() &&
            type.getMethodsByName(method.nameAsString).size == 1 &&
            method.annotations.isEmpty() && method.isPrivate && !method.isStatic && !method.isSynchronized &&
            method.type.isVoidType && method.typeParameters.isEmpty() && method.thrownExceptions.isEmpty() &&
            command.typeAsString == "String" && !command.isVarArgs && command.annotations.isEmpty())
        val body = method.body.orElse(null)?.statements ?: stop()
        require(body.size == 2)
        val local = (body[0].expr() as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: stop()
        val client = local.nameAsString
        val get = local.initializer.orElse(null)?.call("getInstance", 0) ?: stop()
        require(local.typeAsString == "Minecraft" && get.scope.orElse(null)?.name("Minecraft") == true)
        val check = body[1] as? IfStmt ?: stop()
        val guard = check.condition as? BinaryExpr ?: stop()
        val then = (check.thenStmt as? BlockStmt)?.statements ?: stop()
        val player = "$client.player"
        val connection = "$player.connection"
        fun nonNull(term: Expression, path: String) =
            term is BinaryExpr && term.operator == BinaryExpr.Operator.NOT_EQUALS &&
                term.left.toString() == path && term.right is NullLiteralExpr
        require(!check.elseStmt.isPresent && guard.operator == BinaryExpr.Operator.AND &&
            nonNull(guard.left, player) && nonNull(guard.right, connection) && then.size == 2)
        val dismiss = then[0].expr().call("setScreen", 1)
        require(dismiss.scope.orElse(null)?.name(client) == true && dismiss.arguments.single() is NullLiteralExpr &&
            then[1].expr() === send && send.scope.orElse(null)?.toString() == connection &&
            send.call("sendCommand", 1).arguments.single().name(command.nameAsString) &&
            send.tokenRange.orElseThrow().none { it.category.isComment })
        require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == method.nameAsString })
        val paths = mutableListOf<PathShape>()
        for (token in unit.findAll(SimpleName::class.java).filter { it.identifier == method.nameAsString }) {
            if (token === method.name) continue
            val call = token.parent() as? MethodCallExpr ?: stop()
            require(call.name === token && call.arguments.size == 1 && !call.typeArguments.isPresent &&
                !call.scope.isPresent && call.parent() is ExpressionStmt &&
                call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === type &&
                call.findAncestor(ObjectCreationExpr::class.java).orElse(null)?.anonymousClassBody?.isPresent != true)
            paths += shape(call.arguments.single())
        }
        require(paths.isNotEmpty())
        return Request(send, "$player.commandSigned(${command.nameAsString}, null)", paths)
    }

    // Inspect only the path used by a control. An unrelated command may have
    // other argument kinds, but ambiguity, redirects, builder aliases, and any
    // previewable or user-defined argument on our route must stay unmodified.
    private fun branch(start: MethodCallExpr): Branch {
        var call = start
        var executable = false
        val children = mutableListOf<MethodCallExpr>()
        while (true) {
            require(!call.typeArguments.isPresent)
            val scope = call.scope.orElse(null) ?: stop()
            if (scope.name("Commands")) {
                val literal = when (call.nameAsString) {
                    "literal" -> call.arguments.singleOrNull()?.literal() ?: stop()
                    "argument" -> {
                        require(call.arguments.size == 2 && call.arguments[0] is StringLiteralExpr)
                        null
                    }
                    else -> stop()
                }
                val arg = call.arguments.getOrNull(1) as? MethodCallExpr
                val plain = arg != null && arg.scope.orElse(null)?.name("StringArgumentType") == true &&
                    arg.arguments.isEmpty() && !arg.typeArguments.isPresent &&
                    arg.nameAsString in setOf("word", "string", "greedyString")
                return Branch(literal, plain, executable, children)
            }
            val value = call.arguments.singleOrNull() ?: stop()
            when (call.nameAsString) {
                "then" -> children += value as? MethodCallExpr ?: stop()
                "executes" -> { require(!executable); executable = true }
                "requires", "suggests" -> Unit
                else -> stop()
            }
            call = scope as? MethodCallExpr ?: stop()
        }
    }

    private fun verify(path: PathShape, root: Branch) {
        var node = root
        for (segment in path.literals.drop(1)) {
            val children = node.children.map(::branch)
            require(children.none { it.literal == null })
            node = children.singleOrNull { it.literal == segment } ?: stop()
        }
        if (path.lastWord) {
            node = branch(node.children.singleOrNull() ?: stop())
            require(node.plain && node.children.isEmpty())
        }
        require(node.executes)
    }

    private fun CompilationUnit.type(): ClassOrInterfaceDeclaration {
        val owner = types.singleOrNull() as? ClassOrInterfaceDeclaration ?: stop()
        require(owner.isPublic && !owner.isInterface && !owner.isAbstract && owner.typeParameters.isEmpty() &&
            owner.extendedTypes.isEmpty() && owner.implementedTypes.isEmpty())
        return owner
    }

    private fun CompilationUnit.fqn() =
        (packageDeclaration.orElse(null)?.nameAsString ?: stop()) + "." + type().nameAsString

    private fun CompilationUnit.references(peer: CompilationUnit) {
        val full = peer.fqn()
        require(imports.any { it.nameAsString == full } ||
            packageDeclaration.orElse(null)?.nameAsString == full.substringBeforeLast('.'))
        val name = peer.type().nameAsString
        require(imports.none { it.name.identifier == name && it.nameAsString != full } &&
            findAll(VariableDeclarator::class.java).none { it.nameAsString == name } &&
            findAll(Parameter::class.java).none { it.nameAsString == name } &&
            findAll(TypeParameter::class.java).none { it.nameAsString == name })
    }

    /** Do not infer registration from an unused table of literals. Resolve a
     * matching Forge-bus subscriber and @Mod entry in the submitted sources.
     * This describes the declared command tree, not a remote server's state. */
    private fun attachment(all: Collection<CompilationUnit>, main: List<CompilationUnit>, route: Registration) {
        val hook = all.singleOrNull { unit ->
            unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getDispatcher" }
        } ?: stop()
        val entry = all.singleOrNull { unit ->
            unit.types.any { type -> type.annotations.any { it.nameAsString == "Mod" } }
        } ?: stop()
        require(main.any { it === hook } && main.any { it === entry })
        binding(hook, setOf(SUBSCRIBE, EVENT, MOD))
        binding(entry, setOf(MOD))
        hook.references(route.owner)
        val mod = entry.type().annotations.singleOrNull { it.nameAsString == "Mod" } as? SingleMemberAnnotationExpr ?: stop()
        val bus = hook.type().annotations.singleOrNull { it.nameAsString == "Mod.EventBusSubscriber" }
            as? NormalAnnotationExpr ?: stop()
        val member = bus.pairs.singleOrNull()?.takeIf { it.nameAsString == "modid" }?.value ?: stop()
        when (val declaration = mod.memberValue) {
            is StringLiteralExpr -> require(declaration.literal() == member.literal())
            is FieldAccessExpr -> {
                hook.references(entry)
                require(declaration.scope.name(entry.type().nameAsString) && member.toString() == declaration.toString())
                val field = entry.type().getFieldByName(declaration.nameAsString).orElse(null) ?: stop()
                val value = field.variables.singleOrNull() ?: stop()
                require(field.isPublic && field.isStatic && field.isFinal && value.typeAsString == "String")
                (value.initializer.orElse(null) ?: stop()).literal()
            }
            else -> stop()
        }
        val dispatcher = hook.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "getDispatcher" } ?: stop()
        val call = dispatcher.parent() as? MethodCallExpr ?: stop()
        val statement = call.parent() as? ExpressionStmt ?: stop()
        val block = statement.parent() as? BlockStmt ?: stop()
        val method = block.parent() as? MethodDeclaration ?: stop()
        val event = method.parameters.singleOrNull() ?: stop()
        require(dispatcher.arguments.isEmpty() && !dispatcher.typeArguments.isPresent &&
            dispatcher.scope.orElse(null)?.name(event.nameAsString) == true &&
            call.arguments.singleOrNull() === dispatcher && call.nameAsString == route.name &&
            !call.typeArguments.isPresent && call.scope.orElse(null)?.name(route.owner.type().nameAsString) == true &&
            block.statements.firstOrNull() === statement && method.parent() === hook.type() &&
            event.typeAsString == "RegisterCommandsEvent" && !event.isVarArgs &&
            method.annotations.singleOrNull()?.nameAsString == "SubscribeEvent" &&
            method.isPublic && method.isStatic && method.type.isVoidType && method.typeParameters.isEmpty())
        for (unit in all) {
            for (type in listOf(route.owner, hook, entry)) {
                val name = type.type().nameAsString
                require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == name && it !== type.type() })
            }
        }
    }

    private fun registrations(unit: CompilationUnit, wanted: Set<String>): List<Registration> {
        val roots = mutableListOf<Registration>()
        val calls = unit.findAll(MethodCallExpr::class.java)
        for (literal in calls) {
            if (literal.nameAsString != "literal") continue
            // Reject computed roots, aliases, and foreign builders. They may
            // merge a previewable node into the statically known command tree.
            if (literal.scope.orElse(null)?.name("Component") == true) {
                require(unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.network.chat.Component" })
                continue
            }
            binding(unit, dispatch - STRING)
            require(literal.scope.orElse(null)?.name("Commands") == true)
            val argument = literal.arguments.singleOrNull()?.literal() ?: stop()
            if (argument !in wanted) continue
            var expression = literal
            while (true) {
                val parent = expression.parent() as? MethodCallExpr ?: stop()
                if (parent.scope.orElse(null) !== expression) break
                expression = parent
            }
            val register = expression.parent() as? MethodCallExpr ?: stop()
            require(!register.typeArguments.isPresent && register.arguments.singleOrNull() === expression)
            if (register.nameAsString == "then") continue
            val stmt = register.parent() as? ExpressionStmt ?: stop()
            val block = stmt.parent() as? BlockStmt ?: stop()
            val method = block.parent() as? MethodDeclaration ?: stop()
            val dispatcher = method.parameters.singleOrNull() ?: stop()
            require(register.nameAsString == "register" && method.isPublic && method.isStatic && method.type.isVoidType &&
                unit.type().getMethodsByName(method.nameAsString).size == 1 &&
                method.typeParameters.isEmpty() && dispatcher.typeAsString == "CommandDispatcher<CommandSourceStack>" &&
                !dispatcher.isVarArgs && register.scope.orElse(null)?.name(dispatcher.nameAsString) == true &&
                block.statements.size == 1 && method.parent() === unit.types.singleOrNull())
            val node = branch(expression)
            require(node.literal == argument)
            roots += Registration(unit, method.nameAsString, node)
        }
        return roots
    }

    private fun peer(unit: CompilationUnit, targets: Set<String>) {
        require(unit.findAll(MethodReferenceExpr::class.java).none {
            it.identifier in setOf("literal", "getDispatcher", "register", "addChild", "redirect")
        })
        require(unit.findAll(MethodCallExpr::class.java).none { it.nameAsString in setOf("addChild", "redirect", "fork") })
        require(unit.findAll(SimpleName::class.java).none {
            it.identifier in setOf("LiteralArgumentBuilder", "LiteralCommandNode", "RegisterClientCommandsEvent")
        })
        require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in sensitive })
        require(unit.findAll(ClassOrInterfaceDeclaration::class.java).none { type ->
            type.extendedTypes.any { it.nameAsString in setOf("ClientPacketListener", "LocalPlayer", "Minecraft") }
        })
        require(unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent &&
            it.type.nameAsString in setOf("ClientPacketListener", "LocalPlayer", "Minecraft") })
        for (mixin in unit.findAll(AnnotationExpr::class.java).filter { it.name.identifier == "Mixin" }) {
            val target = when (mixin) {
                is SingleMemberAnnotationExpr -> mixin.memberValue
                is NormalAnnotationExpr -> {
                    require(mixin.pairs.all { it.nameAsString in setOf("value", "priority", "remap") })
                    mixin.pairs.singleOrNull { it.nameAsString == "value" }?.value
                }
                else -> null
            } as? ClassExpr ?: stop()
            require(target.typeAsString.substringAfterLast('.') !in targets)
        }
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(root: Path, write: Boolean): PassResult {
        val main = root.resolve("src/main/java")
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { "sendCommand" in it && "connection" in it && "Screen" in it }
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        val first = candidates.keys.first()
        fun hold(path: Path, reason: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, path, 1, reason)))
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return hold(first, "Open command source graph")
        if (graph.filterKeys { it.startsWith(main) } != input) return hold(first, "Command inputs changed")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true).setTabSize(1))
        val parsed = linkedMapOf<Path, CompilationUnit>()
        val requests = linkedMapOf<Path, Request>()
        val packages = linkedSetOf<String>()
        for ((file, source) in graph) {
            if (source.any(Character::isIdentifierIgnorable)) return hold(file, "Ambiguous command identifier")
            val unit = parser.parse(source).takeIf { it.isSuccessful }?.result?.orElse(null)
                ?: return hold(file, "Unresolved command peer")
            parsed[file] = unit
            if (file !in candidates || unit.imports.none { it.nameAsString == SCREEN }) continue
            val sites = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "sendCommand" }
            if (sites.isEmpty()) continue
            try {
                val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: stop()
                val owner = unit.types.singleOrNull()?.nameAsString ?: stop()
                require(file == main.resolve(pkg.replace('.', '/')).resolve("$owner.java"))
                requests[file] = request(unit, sites.singleOrNull() ?: stop())
                packages += pkg
            } catch (_: IllegalArgumentException) {
                return hold(file, "Require one typed player connection, null guards, close and private preset call")
            }
        }
        if (requests.isEmpty()) return PassResult(name, emptyList())
        val paths = requests.values.flatMap { it.paths }
        val wanted = paths.map { it.literals.first() }.toSet()
        val roots = mutableListOf<Registration>()
        val targets = sensitive + requests.keys.map { parsed.getValue(it).types.single().nameAsString }
        for ((file, unit) in parsed) {
            try {
                peer(unit, targets)
                val local = registrations(unit, wanted)
                if (local.isNotEmpty()) {
                    require(file.startsWith(main))
                    if (paths.any { it.lastWord && local.any { r -> r.root.literal == it.literals.first() } })
                        require(unit.imports.any { it.nameAsString == STRING })
                    roots += local
                }
            } catch (_: IllegalArgumentException) {
                return hold(file, "Unverified command registration, client owner, mixin or dispatch")
            }
        }
        try {
            val registration = roots.singleOrNull() ?: stop()
            val mainUnits = parsed.filterKeys { it.startsWith(main) }.values.toList()
            require(parsed.values.sumOf { unit -> unit.findAll(MethodDeclaration::class.java).count { method ->
                method.parameters.any { it.typeAsString.substringBefore('<').substringAfterLast('.') == "CommandDispatcher" }
            } } == 1)
            attachment(parsed.values, mainUnits, registration)
            for (path in paths) {
                require(registration.root.literal == path.literals.first())
                verify(path, registration.root)
            }
        } catch (_: IllegalArgumentException) {
            return hold(first, "Require a unique executable literal path with at most one terminal Brigadier string")
        }
        Forge1192NativeOwnerCensus.conflict(root, owners + packages.map { "$it.String" })?.let { return hold(first, it) }
        val output = linkedMapOf<Path, String>()
        for ((file, plan) in requests) {
            val source = input.getValue(file)
            val range = plan.call.range.orElse(null) ?: return hold(file, "Missing command token window")
            val lines = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
            val start = (lines.getOrNull(range.begin.line - 1) ?: return hold(file, "Missing start")) + range.begin.column - 1
            val end = (lines.getOrNull(range.end.line - 1) ?: return hold(file, "Missing end")) + range.end.column
            if (start !in 0 until end || end > source.length || source.substring(start, end) != plan.call.raw())
                return hold(file, "Unstable encoded command source")
            val post = source.replaceRange(start, end, plan.replacement)
            if (!parser.parse(post).isSuccessful) return hold(file, "Invalid command postimage")
            output[file] = post
        }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, output))
            return hold(first, "Command graph changed before publication")
        return PassResult(name, output.map { (file, source) ->
            Change(file, requests.getValue(file).call.begin.orElseThrow().line,
                "Use the native signed command path without synthesizing a chat message or preview",
                input.getValue(file), source, Confidence.HIGH, ID)
        })
    }
}
