package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * GameTest-only roles. A synthetic survival player is NOT the 1.19.2
 * makeMockPlayer(): that factory reports creative. The native online
 * player pipeline and externally supplied identities are outside this pass.
 */
internal object Forge1192GameTestPlayers : Pass {
    override val name = "Forge 1.19.2 native GameTest player construction"
    override val order = 55
    private const val ACTOR = "forge1192-game-test-survival-actor"
    private const val FACTORY = "forge1192-game-test-survival-factory"
    private const val SESSION = "forge1192-game-test-embedded-player"
    override val registeredRuleIds = setOf(ACTOR, FACTORY, SESSION)

    private const val HELPER = "net.minecraft.gametest.framework.GameTestHelper"
    private const val ANNOTATION = "net.minecraft.gametest.framework.GameTest"
    private const val SUITE = "net.minecraftforge.gametest.GameTestHolder"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val SERVER = "net.minecraft.server.level.ServerPlayer"
    private const val PROFILE = "com.mojang.authlib.GameProfile"
    private const val SURVIVAL = "makeMockSurvivalPlayer"
    private const val BRIDGE = "modporter\$survivalActor"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val ITEM = "net.minecraft.world.item.Item"
    private val itemAncestry = setOf(ITEM, "java.lang.Object", "net.minecraft.world.level.ItemLike",
        "net.minecraft.world.flag.FeatureElement", "net.minecraftforge.common.extensions.IForgeItem")
    private val frame = setOf(HELPER, ANNOTATION, SUITE)
    private val connection = setOf(SERVER, PROFILE, "java.util.UUID", "net.minecraft.network.Connection",
        "net.minecraft.network.protocol.PacketFlow", "io.netty.channel.embedded.EmbeddedChannel")
    private val owners = frame + connection + setOf(PLAYER, STACK, "java.lang.Override", "net.minecraft.core.BlockPos",
        "net.minecraft.world.entity.player.ProfilePublicKey", "net.minecraft.server.MinecraftServer",
        "net.minecraft.server.level.ServerLevel", "net.minecraft.server.players.PlayerList")
    private val roots = setOf("java", "com", "net", "io")
    private val reserved = owners.map { it.substringAfterLast('.') }.toSet() + roots
    private const val CONSTRUCTOR = "ServerPlayer"
    private val escape = Regex("""[\p{Cf}\u0000-\u0008\u000e-\u001b\u007f-\u009f]""")
    private val bridge = """

    private static $PLAYER $BRIDGE($HELPER source) {
        return new $PLAYER(source.getLevel(), net.minecraft.core.BlockPos.ZERO, 0.0F,
                new $PROFILE(java.util.UUID.randomUUID(), "test-mock-player"), null) {
            @java.lang.Override public boolean isSpectator() { return false; }
            @java.lang.Override public boolean isCreative() { return false; }
        };
    }
""".trimEnd() + "\n"

    private data class Edit(val at: Int, val change: Change)
    private data class ItemRead(val owner: String, val method: String)
    private data class Plan(val entries: Set<String>, val edits: List<Edit>, val reads: Set<ItemRead>)

    private val inventoryReads = mapOf("getUseItem" to 0, "getItemInHand" to 1,
        "getMainHandItem" to 0, "getOffhandItem" to 0)
    private val directUses = inventoryReads + mapOf("isCreative" to 0, "isSpectator" to 0,
        "getUUID" to 0, "setItemInHand" to 2)

    // The native and generated anonymous players have different concrete
    // classes. Never leak one to an unknown consumer, even via an alias.
    // A same-package, unambiguous static item reader is the only extra hop.
    private fun verifyUses(
        method: MethodDeclaration, id: String, suite: CompilationUnit? = null,
        roleOnly: Boolean = false,
    ): Set<ItemRead> {
        val reads = mutableSetOf<ItemRead>()
        val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == id }
        require(uses.isNotEmpty())
        // A bound reference like actor::getUseItem may parse with a TypeExpr
        // scope rather than a NameExpr. Check the scope tokens as names too.
        require(method.findAll(MethodReferenceExpr::class.java).none { reference ->
            reference.scope.findAll(SimpleName::class.java).any { it.identifier == id }
        })
        val safe = if (suite == null) inventoryReads else directUses
        for (ref in uses) {
            require(ref.findAncestor(LambdaExpr::class.java).isEmpty)
            require(ref.findAncestor(MethodDeclaration::class.java).orElseThrow() === method)
            val call = ref.parentNode.orElseThrow() as MethodCallExpr
            require(call.typeArguments.isEmpty)
            val target = call.scope.orElseThrow()
            if (roleOnly) require(target === ref && call.nameAsString in setOf("isCreative", "isSpectator"))
            if (target === ref) {
                require(safe[call.nameAsString] == call.arguments.size)
                continue
            }
            require(suite != null && call.arguments.single() === ref)
            val owner = (target as NameExpr).nameAsString
            require(owner !in reserved && suite.imports.none { it.name.identifier == owner })
            require(suite.findAll(VariableDeclarator::class.java).none { it.nameAsString == owner })
            require(suite.findAll(Parameter::class.java).none { it.nameAsString == owner })
            require(suite.findAll(TypeParameter::class.java).none { it.nameAsString == owner })
            require(suite.findAll(TypePatternExpr::class.java).none { it.nameAsString == owner })
            val pkg = suite.packageDeclaration.orElseThrow().nameAsString
            reads += ItemRead("$pkg.$owner", call.nameAsString)
        }
        return reads
    }

    private fun verifyReader(root: Path, unit: CompilationUnit, read: ItemRead) {
        require(unit.imports.none { it.isAsterisk || it.isStatic })
        for (fqn in listOf(PLAYER, STACK)) {
            val simple = fqn.substringAfterLast('.')
            require(unit.imports.single { it.name.identifier == simple }.nameAsString == fqn)
        }
        val type = unit.types.single() as ClassOrInterfaceDeclaration
        require(!type.isInterface && type.isPublic && type.typeParameters.isEmpty())
        require(unit.findAll(TypeDeclaration::class.java).size == 1)
        require(type.implementedTypes.isEmpty())
        // An inherited member type can hide the imported Player and cause
        // a different overload to win. Only the two SDKs' direct Item parent
        // is known here: neither ancestry declares a member Player or ItemStack.
        if (type.extendedTypes.isNotEmpty()) {
            val parent = type.extendedTypes.single()
            require(parent.nameAsString == "Item" && parent.scope.isEmpty &&
                parent.typeArguments.isEmpty && parent.annotations.isEmpty())
            require(unit.imports.single { it.name.identifier == "Item" }.nameAsString == ITEM)
            require(Forge1192NativeOwnerCensus.conflict(root, itemAncestry) == null)
        }
        val method = type.methods.single { it.nameAsString == read.method }
        require(method.isStatic && method.isPublic && method.body.isPresent &&
            method.typeParameters.isEmpty() && method.type.toString() == "ItemStack")
        require(method.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        val arg = method.parameters.single()
        require(arg.type.toString() == "Player" && !arg.isVarArgs)
        verifyUses(method, arg.nameAsString)
    }
    private fun Node.raw(): String = tokenRange.orElseThrow().toString()
    private fun Expression.named(id: String) = this is NameExpr && nameAsString == id
    private fun Statement.expression(): Expression = (this as ExpressionStmt).expression
    private fun Statement.local(type: String): VariableDeclarator {
        val variables = expression() as VariableDeclarationExpr
        val local = variables.variables.single()
        require(local.type.toString() == type && local.initializer.isPresent && local.nameAsString !in reserved)
        return local
    }
    private fun Expression.construct(type: String, argc: Int): ObjectCreationExpr {
        val ctor = this as ObjectCreationExpr
        require(ctor.scope.isEmpty && ctor.type.toString() == type && ctor.anonymousClassBody.isEmpty &&
            ctor.typeArguments.isEmpty && ctor.arguments.size == argc)
        return ctor
    }
    private fun Node.method(type: ClassOrInterfaceDeclaration): MethodDeclaration {
        val method = findAncestor(MethodDeclaration::class.java).orElseThrow()
        require(method.parentNode.orElse(null) === type)
        return method
    }
    private fun MethodDeclaration.helper(): String {
        val arg = parameters.first()
        require(arg.type.toString() == "GameTestHelper" && !arg.isVarArgs && arg.nameAsString !in reserved)
        return arg.nameAsString
    }

    // A test-only GameProfile has a freshly generated identity. In 1.19.2
    // vanilla supplies no profile public key to its synthetic players. Do not
    // infer this for an arbitrary ServerPlayer, or an incoming login profile.
    private fun embedded(ctor: ObjectCreationExpr, type: ClassOrInterfaceDeclaration) {
        val m = ctor.method(type)
        require(m.isPrivate && m.isStatic && m.type.toString() == "ServerPlayer" && m.parameters.size == 1)
        val argument = m.helper()
        val stmts = m.body.orElseThrow().statements
        require(stmts.size in 5..6)
        val offset = stmts.size - 5
        val player = stmts[offset].local("ServerPlayer")
        require(player.initializer.get() === ctor)
        val args = ctor.construct("ServerPlayer", 3).arguments
        require(args[0].toString() == "$argument.getLevel().getServer()" && args[1].toString() == "$argument.getLevel()")
        val profile = args[2].construct("GameProfile", 2).arguments
        if (offset == 0) {
            require(profile[0].toString() == "UUID.randomUUID()")
            require(profile[1] is StringLiteralExpr && profile[1].asStringLiteralExpr().value.isNotEmpty())
        } else {
            val id = stmts.first().local("UUID")
            require(id.initializer.get().toString() == "UUID.randomUUID()" && profile[0].named(id.nameAsString))
            val name = profile[1] as BinaryExpr
            require(name.operator == BinaryExpr.Operator.PLUS && name.left is StringLiteralExpr)
            val suffix = name.right as MethodCallExpr
            require(suffix.nameAsString == "substring" && suffix.typeArguments.isEmpty && suffix.arguments.size == 2)
            require(suffix.scope.orElseThrow().toString() == "${id.nameAsString}.toString().replace(\"-\", \"\")")
            require(suffix.arguments[0].toString() == "0" && suffix.arguments[1].toString().toInt() in 1..32)
        }
        val channel = stmts[offset + 1].local("Connection")
        require(channel.initializer.get().construct("Connection", 1).arguments[0].toString() == "PacketFlow.SERVERBOUND")
        require(stmts[offset + 2].expression().construct("EmbeddedChannel", 1).arguments[0].named(channel.nameAsString))
        val placement = stmts[offset + 3].expression() as MethodCallExpr
        require(placement.nameAsString == "placeNewPlayer" && placement.typeArguments.isEmpty &&
            placement.scope.orElseThrow().toString() == "$argument.getLevel().getServer().getPlayerList()" &&
            placement.arguments.size == 2 && placement.arguments[0].named(channel.nameAsString) &&
            placement.arguments[1].named(player.nameAsString))
        require((stmts.last() as ReturnStmt).expression.orElseThrow().named(player.nameAsString))
    }

    private fun plan(file: Path, source: String, u: CompilationUnit, witnessed: Boolean): Plan? {
        val calls = u.findAll(MethodCallExpr::class.java)
        val actors = calls.filter { it.nameAsString == SURVIVAL }
        val players = u.findAll(ObjectCreationExpr::class.java)
            .filter { it.type.nameAsString == "ServerPlayer" && it.arguments.size == 3 }
        if (actors.isEmpty() && players.isEmpty() &&
            u.findAll(MethodReferenceExpr::class.java).none { it.identifier == SURVIVAL }) return null
        require("\\u" !in source && !escape.containsMatchIn(source) && BRIDGE !in source)
        require(u.imports.none { it.isAsterisk || it.isStatic })
        if (witnessed) require(actors.isNotEmpty() && players.isEmpty())
        val required = if (witnessed) frame - ANNOTATION else
            frame + (if (actors.isNotEmpty()) setOf(PLAYER) else emptySet()) +
                (if (players.isNotEmpty()) connection else emptySet())
        require(required.all { fqn -> u.imports.count { it.nameAsString == fqn } == 1 })
        require(u.imports.none { it.nameAsString !in owners && it.name.identifier in reserved })
        val type = u.types.single() as ClassOrInterfaceDeclaration
        require(type.isPublic && type.isFinal && !type.isInterface &&
            type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty() && type.typeParameters.isEmpty())
        require(type.annotations.filter { it.name.identifier == "GameTestHolder" }.single().nameAsString == "GameTestHolder")
        require(u.findAll(TypeDeclaration::class.java).size == 1)
        require(u.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent })
        require(u.findAll(TypeParameter::class.java).none { it.nameAsString in reserved })
        require(u.findAll(VariableDeclarator::class.java).none { it.nameAsString in reserved })
        require(u.findAll(Parameter::class.java).none { it.nameAsString in reserved })
        require(u.findAll(TypePatternExpr::class.java).none { it.nameAsString in reserved })
        require(u.findAll(MethodReferenceExpr::class.java).none { it.identifier == SURVIVAL })
        val entries = if (witnessed) Forge1192GameTestAssertions.verifyQualifiedFlow(type, calls)
            else Forge1192GameTestAssertions.verifyFlow(type, calls)
        val starts = listOf(0) + source.indices.filter { source[it] == '\n' }.map { it + 1 }
        val edits = mutableListOf<Edit>()
        fun edit(node: Node, tail: Boolean, code: String, summary: String, id: String) {
            val range = node.range.orElseThrow()
            val pos = if (tail) range.end else range.begin
            val at = starts[pos.line - 1] + pos.column - 1
            val before = if (tail) "}" else node.raw()
            require(source.startsWith(before, at))
            edits += Edit(at, Change(file, pos.line, summary, before, code, Confidence.HIGH, id))
        }
        val reads = mutableSetOf<ItemRead>()
        for (call in actors) {
            require(call.typeArguments.isEmpty && call.arguments.isEmpty())
            val method = call.method(type)
            if (witnessed) require(method.nameAsString in entries)
            require(method.findAll(MethodCallExpr::class.java).none {
                it.nameAsString in setOf("getClass", "isInstance", "isAssignableFrom")
            })
            val helper = method.helper()
            require(call.scope.orElseThrow().named(helper) && call.raw() == "$helper.$SURVIVAL()")
            val local = call.parentNode.orElseThrow() as VariableDeclarator
            require(local.initializer.orElseThrow() === call)
            // Both factories declare Player. Keep var in place: never infer
            // the anonymous implementation type by inlining its constructor.
            require(local.type.toString() == if (witnessed) "var" else "Player")
            val declaration = local.parentNode.orElseThrow() as VariableDeclarationExpr
            val statement = declaration.parentNode.orElseThrow() as ExpressionStmt
            require(statement.parentNode.orElseThrow() === method.body.orElseThrow())
            reads += verifyUses(method, local.nameAsString, u, roleOnly = witnessed)
            edit(call, false, "$BRIDGE($helper)", "Preserve native GameTest survival actor", ACTOR)
        }
        for (ctor in players) {
            embedded(ctor, type)
            val profile = ctor.arguments[2]
            edit(profile, false, profile.raw() + ", null", "Supply the absent key of a fresh embedded GameTest player", SESSION)
        }
        if (actors.isNotEmpty()) {
            val code = if ("\r\n" in source) bridge.replace("\n", "\r\n") else bridge
            edit(type, true, code + "}", "Bind the native non-creative GameTest player contract", FACTORY)
        }
        require(edits.isNotEmpty())
        return Plan(entries, edits, reads)
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(root: Path, write: Boolean): PassResult {
        val main = Forge1192JavaSources.readSources(root)
        val inputs = main.filterValues { HELPER in it && SUITE in it && (SURVIVAL in it || (CONSTRUCTOR in it && "new" in it)) }
        if (inputs.isEmpty()) return PassResult(name, emptyList())
        var at = inputs.keys.first()
        var checkingActorRead = false
        fun hold() = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(
            if (checkingActorRead || SURVIVAL in inputs[at].orEmpty()) ACTOR else SESSION, at, 1,
            "Require a closed native GameTest helper and non-escaping synthetic player roles"
        )))
        val ordinary = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (ordinary == null) Forge1192JavaSources.coordinateWitness(root) else null
        val snapshot = ordinary ?: nested?.java ?: return hold()
        if (snapshot.filterKeys { it.startsWith(root.resolve("src/main/java")) } != main ||
            Forge1192NativeOwnerCensus.conflict(root, owners) != null) return hold()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val units = mutableMapOf<Path, CompilationUnit>()
        fun parse(path: Path) = units.getOrPut(path) {
            val result = parser.parse(snapshot.getValue(path))
            require(result.isSuccessful && result.result.isPresent)
            result.result.get()
        }
        val plans = mutableMapOf<Path, Plan>()
        try {
            for ((file, src) in inputs) {
                at = file
                plans[file] = plan(file, src, parse(file), nested != null) ?: continue
            }
            if (plans.isEmpty()) return PassResult(name, emptyList())
            // A second Java source set is legal for inventory-only cases,
            // but an earlier held helper check must not leave a half-migrated
            // test. Ask the authoritative pass, never guess from a filename.
            if (plans.keys.any { file ->
                    parse(file).findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == "assertTrue" || call.nameAsString == "assertFalse"
                    }
                } && Forge1192GameTestAssertions.analyze(root).refusals.isNotEmpty()) return hold()
            val readers = plans.values.flatMap { it.reads }.toSet()
            val wanted = readers.map { it.owner.substringAfterLast('.') }.toSet()
            val proved = mutableSetOf<ItemRead>()
            val entries = plans.values.flatMap { it.entries }.toSet()
            for ((file, text) in snapshot) {
                at = file
                if (nested == null && "\\u" !in text && "GameTest" !in text && entries.none { it in text } &&
                    wanted.none { it in text } &&
                    !escape.containsMatchIn(text)) continue
                val u = parse(file)
                if (nested != null) verifyWitnessUnit(u, text, file in plans)
                for (type in u.types.filter { it.nameAsString in wanted }) {
                    val pkg = u.packageDeclaration.orElse(null)?.nameAsString ?: continue
                    for (read in readers.filter { it.owner == "$pkg.${type.nameAsString}" }) {
                        checkingActorRead = true
                        require(file in main && proved.add(read))
                        require("\\u" !in text && !escape.containsMatchIn(text))
                        verifyReader(root, u, read)
                        checkingActorRead = false
                    }
                }
                require(u.findAll(ClassOrInterfaceDeclaration::class.java).none { t ->
                    t.extendedTypes.any { it.nameAsString == "GameTestHelper" }
                })
                require(u.findAll(MethodCallExpr::class.java).none { it.nameAsString in entries })
                require(u.findAll(MethodReferenceExpr::class.java).none { it.identifier in entries })
                require(u.findAll(SimpleName::class.java).none { e -> e.identifier.any(Character::isIdentifierIgnorable) })
            }
            require(proved == readers)
        } catch (e: RuntimeException) {
            if (e !is IllegalArgumentException && e !is NoSuchElementException &&
                e !is ClassCastException && e !is IndexOutOfBoundsException) throw e
            return hold()
        }
        val output = plans.mapValues { (file, plan) ->
            val sb = StringBuilder(snapshot.getValue(file))
            for ((start, change) in plan.edits.sortedByDescending { it.at })
                sb.replace(start, start + change.before.length, change.after)
            sb.toString()
        }
        if (write) {
            val committed = if (nested == null) Forge1192JavaSources.publishMainWithPeers(root, snapshot, output)
                else Forge1192JavaSources.publishCoordinates(root, nested, output)
            if (!committed) return hold()
        }
        return PassResult(name, plans.values.flatMap { it.edits.map { edit -> edit.change } })
    }

    // A coordinate witness proves the inventory, not native ownership. Inspect
    // all Java units (including nested peers), but never publish edits to them.
    private fun verifyWitnessUnit(unit: CompilationUnit, text: String, planned: Boolean) {
        require("\\u" !in text && !escape.containsMatchIn(text))
        require(unit.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
        require(unit.findAll(Name::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
        require(unit.imports.none { it.isAsterisk || it.isStatic })
        require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in reserved })
        require(unit.findAll(AnnotationExpr::class.java).none { it.name.identifier == "Mixin" })
        if (!planned) {
            require(unit.findAll(MethodCallExpr::class.java).none { it.nameAsString == SURVIVAL })
            require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == SURVIVAL })
            return
        }
        require(unit.imports.none { it.name.identifier == "GameTest" })
        require(unit.findAll(AnnotationExpr::class.java)
            .filter { it.name.identifier == "GameTest" }.all { it.nameAsString == ANNOTATION })
    }
}
