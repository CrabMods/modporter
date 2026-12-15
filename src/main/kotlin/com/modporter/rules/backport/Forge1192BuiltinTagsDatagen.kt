package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PlannedChangesAwarePass
import java.nio.file.Path

/** Advance only the reviewed vanilla static-registry tag provider constructor/callback and Forge registration pair. */
internal object Forge1192BuiltinTagsDatagen : Forge1192DatagenSourcePass, PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 native built-in entity/fluid/sound tag provider ownership"
    override val order = 26
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val event = "net.minecraftforge.data.event.GatherDataEvent"
    private const val entityWriter = "net.minecraft.data.tags.EntityTypeTagsProvider"
    private const val fluidWriter = "net.minecraft.data.tags.FluidTagsProvider"
    private const val fluidTags = "net.minecraft.tags.FluidTags"
    private const val fluids = "net.minecraft.world.level.material.Fluids"
    // Only the registered vanilla constants shared by both target profiles.
    private val flowTags = setOf("WATER", "LAVA")
    private val flowValues = setOf("EMPTY", "FLOWING_WATER", "WATER", "FLOWING_LAVA", "LAVA")
    private const val entityType = "net.minecraft.world.entity.EntityType"
    private val owners = setOf(entityWriter, fluidWriter)
    // Static EntityType fields present in 1.20.1 and absent from 1.19.2.
    private val unavailableEntities = setOf("BLOCK_DISPLAY", "CAMEL", "INTERACTION", "ITEM_DISPLAY", "SNIFFER", "TEXT_DISPLAY")
    private const val vanillaEntityTagOwner = "net.minecraft.tags.EntityTypeTags"
    // This pair is new engine behavior, not just resource JSON. Forge 43.5 has no corresponding native tag constants.
    private val unsupportedVanillaEntityTags = setOf("FALL_DAMAGE_IMMUNE", "DISMOUNTS_UNDERWATER")
    private const val genericTags = "net.minecraft.data.tags.TagsProvider"
    private const val soundType = "net.minecraft.sounds.SoundEvent"
    private const val registryKeys = "net.minecraft.core.registries.Registries"
    private const val nativeRegistry = "net.minecraft.core.Registry"
    private const val holder = "net.minecraft.core.HolderLookup"
    private const val future = "java.util.concurrent.CompletableFuture"
    private const val helper = "net.minecraftforge.common.data.ExistingFileHelper"

    private data class Unit(val path: Path, val text: String, val ast: CompilationUnit, val owner: ClassOrInterfaceDeclaration) {
        val pkg get() = ast.packageDeclaration.orElseThrow().nameAsString
        val name get() = owner.nameAsString
        val fqn get() = "$pkg.$name"
        fun import(fqn: String) = ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
    }
    private data class Edit(val first: Int, val last: Int, val after: String)
    private data class Binding(
        val unit: Unit, val output: VariableDeclarator, val lookup: VariableDeclarator,
        val argument: NameExpr, val lookupArgument: NameExpr, val generator: NameExpr, val arm: BlockStmt?
    )

    private fun missingEntityFields(
        main: Path, files: Set<Path>, u: Unit, owner: String, unavailable: Set<String>
    ): List<String> {
        if (u.owner.extendedTypes.singleOrNull()?.asString() != "EntityTypeTagsProvider" ||
            u.import(entityWriter) == null || main.resolve(owner.replace('.', '/') + ".java") in files)
            return emptyList()
        // Single static import resolution is required even if a local later
        // shadows the name or the member itself is never read.
        val imported = u.ast.imports.filter {
            it.isStatic && !it.isAsterisk && it.name.identifier in unavailable &&
                it.nameAsString == "$owner.${it.name.identifier}"
        }.map { it.name.identifier }.distinct().sorted()
        if (imported.isNotEmpty() || u.owner.implementedTypes.isNotEmpty()) return imported
        val named = owner.substringAfterLast('.')
        val ambiguous = setOf(named, "net")
        // Do not diagnose an author alias or a value-qualified access as the native constants.
        if (u.ast.findAll(VariableDeclarator::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(TypePatternExpr::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString in ambiguous } ||
            u.ast.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString in ambiguous })
            return emptyList()
        return u.ast.findAll(FieldAccessExpr::class.java).filter { field ->
            field.nameAsString in unavailable &&
                (field.scope.toString() == owner ||
                    (field.scope.toString() == named && u.import(owner) != null))
        }.map { it.nameAsString }.distinct().sorted()
    }

    // Dropping a type import must not strand a value-qualified use such
    // as CompletableFuture.completedFuture(...). The caller separately
    // verifies the exact number of type nodes in both units.
    private fun onlyRemovedTypes(u: Unit, names: Set<String>): Boolean =
        u.ast.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).none {
            it.identifier in names && it.parentNode.orElse(null) !is ClassOrInterfaceType
        } && u.ast.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).none {
            it.nameAsString.substringBefore('.') in names
        }

    // Only direct tag/key and entity fields on the static registry. Do not
    // infer a callback that builds entries conditionally or via a custom tag().
    private fun plainStaticEntries(p: Unit, entity: Boolean): Boolean {
        val tagOwner = if (entity) vanillaEntityTagOwner else fluidTags
        val entryOwner = if (entity) entityType else fluids
        if (p.import(tagOwner) == null || p.import(entryOwner) == null ||
            p.owner.members.size != 2) return false
        val callback = p.owner.getMethodsByName("addTags").singleOrNull() ?: return false
        val entries = callback.body.orElse(null)?.statements ?: return false
        fun field(node: Node, owner: String, keys: Set<String>): Boolean {
            val access = node as? FieldAccessExpr ?: return false
            return (access.scope as? NameExpr)?.nameAsString == owner.substringAfterLast('.') &&
                (if (entity) access.nameAsString !in keys else access.nameAsString in keys)
        }
        return entries.isNotEmpty() && entries.all { statement ->
            val add = (statement as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@all false
            val tag = add.scope.orElse(null) as? MethodCallExpr ?: return@all false
            val receiver = tag.scope.orElse(null)
            add.nameAsString == "add" && !add.typeArguments.isPresent && add.arguments.isNotEmpty() &&
                add.arguments.all { field(it, entryOwner, if (entity) unavailableEntities else flowValues) } &&
                tag.nameAsString == "tag" && !tag.typeArguments.isPresent &&
                (receiver == null || receiver.isThisExpr && !receiver.asThisExpr().typeName.isPresent) &&
                tag.arguments.singleOrNull()?.let { field(it, tagOwner, if (entity) unsupportedVanillaEntityTags else flowTags) } == true
        }
    }

    // With no PackOutput import the residual checker cannot inspect this
    // launcher. Require the original static callback, not a custom
    // scheduler, cache key, namespace expression or open writer hierarchy.
    private fun inferredStaticWriter(p: Unit, call: ExplicitConstructorInvocationStmt): Boolean {
        val type = p.owner
        val callback = type.getMethodsByName("addTags").singleOrNull() ?: return false
        val domain = call.arguments.getOrNull(2) ?: return false
        val parent = type.extendedTypes.singleOrNull()?.asString()
        if (parent != "FluidTagsProvider" && (parent != "EntityTypeTagsProvider" || !plainStaticEntries(p, entity = true))) return false
        return type.isFinal &&
            type.constructors.single().parameters.none { it.isVarArgs } &&
            type.getMethodsByName("run").isEmpty() && type.getMethodsByName("getName").isEmpty() &&
            (callback.isProtected || callback.isPublic) && !callback.parameters.single().isVarArgs &&
            domain.isStringLiteralExpr && domain.asStringLiteralExpr().value.matches(Regex("[a-z0-9_.-]+"))
    }

    // A value receiver may be a TypeExpr in a method reference. Use the
    // identities of the declaration and the previously proven constructor slots.
    private fun closedLookupUses(u: Unit, lookup: VariableDeclarator, arguments: List<NameExpr>): Boolean {
        val names = u.ast.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
        val allowed = listOf(lookup.name) + arguments.map { it.name }
        val occurrences = names.filter { it.identifier == lookup.nameAsString }
        return occurrences.size == allowed.size && occurrences.all { node -> allowed.any { it === node } } &&
            names.count { it.identifier == "getLookupProvider" } == 1 &&
            u.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).none {
                it.identifier == "getLookupProvider" || it.identifier == "getPackOutput"
            }
    }

    // One static entity and one static fluid provider; never fuse gates.
    // Preserve either two eager registrations with independent reads, or one
    // whole server arm containing both true calls. Never convert between them.
    private fun sharedTagInputs(root: Path, group: List<Binding>, buildPlans: List<PassResult>): Boolean {
        if (group.size != 2) return false
        val (first, second) = group
        val u = first.unit
        val arm = first.arm
        if (second.unit !== u || second.output !== first.output || second.lookup !== first.lookup ||
            second.arm !== arm || (arm == null && !first.output.type.isVarType) ||
            first.generator.nameAsString != second.generator.nameAsString ||
            !Forge1192DatagenOutputBinding.onlyTagOutputReads(u.ast, first.output, group.map { it.argument }) ||
            !closedLookupUses(u, first.lookup, group.map { it.lookupArgument })) return false
        val method = first.generator.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val parameter = method.parameters.singleOrNull() ?: return false
        val statements = (arm ?: method.body.orElse(null))?.statements ?: return false
        if (statements.size != 6) return false
        val locals = statements.take(4).map {
            val expr = (it as? ExpressionStmt)?.expression ?: return false
            if (!expr.isVariableDeclarationExpr) return false
            val local = expr.asVariableDeclarationExpr()
            if (!Forge1192DatagenOutputBinding.serverInput(local, pairedTagArm = arm != null)) return false
            local.variables.singleOrNull() ?: return false
        }
        if (locals.none { it === first.output } || locals.none { it === first.lookup }) return false
        val calls = statements.drop(4).map { (it as? ExpressionStmt)?.expression ?: return false }
        val helpers = group.map { use ->
            val call = use.generator.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (calls.none { it === call }) return false
            if (arm != null) {
                if ((call.arguments.firstOrNull() as? BooleanLiteralExpr)?.value != true) return false
            } else {
                val gate = call.arguments.firstOrNull() as? MethodCallExpr ?: return false
                if (gate.nameAsString != "includeServer" || gate.typeArguments.isPresent || gate.arguments.isNotEmpty() ||
                    (gate.scope.orElse(null) as? NameExpr)?.nameAsString != parameter.nameAsString) return false
            }
            val creation = call.arguments.getOrNull(1) as? ObjectCreationExpr ?: return false
            val slot = creation.arguments.getOrNull(2) as? NameExpr ?: return false
            locals.singleOrNull { it.nameAsString == slot.nameAsString } ?: return false
        }
        if (helpers.first() !== helpers.last()) return false
        return Forge1192DatagenOutputBinding.outputConflict(root, plans = buildPlans) == null
    }

    // The single writer or shared pair proved all four inputs in this arm.
    // Include the keyword in the exact source comparison; do not strip it
    // independently or edit the generator and helper that remain in use.
    private fun armDeclaration(uses: List<Binding>, line: ExpressionStmt, expected: String): String {
        if (uses.size !in 1..2 || uses.any { it.arm == null || it.arm !== line.parentNode.orElse(null) }) return expected
        val expression = line.expression
        return if (expression.isVariableDeclarationExpr && expression.asVariableDeclarationExpr().isFinal)
            "final $expected" else expected
    }

    // Losing the early receiver check can move a helper observation ahead
    // of a null dereference. The output read can itself dispatch, too.
    // Check both edges, independently of the lookup getter below.
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult =
        stage(projectDir, Forge1192DatagenSourcePass.readSources(projectDir), precedingResults, null)

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> kotlin.Unit): PassResult =
        stage(root, content, emptyList(), publish)

    internal fun stage(
        root: Path, content: Map<Path, String>, buildPlans: List<PassResult>,
        publish: ((Map<Path, String>) -> kotlin.Unit)?
    ): PassResult {
        val main = root.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val units = linkedMapOf<Path, Unit>()
        val edits = linkedMapOf<Path, MutableList<Edit>>()
        val changes = mutableListOf<Change>()
        fun reject(file: Path, why: String) = PassResult(name, emptyList(), errors = listOf("Unproved native built-in tag datagen ($why): $file"))
        fun parse(path: Path, source: String): Unit? {
            val result = parser.parse(source)
            val ast = result.result.orElse(null) ?: return null
            if (!result.isSuccessful || ast.packageDeclaration.isEmpty) return null
            val cls = ast.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
            val entry = Unit(path, source, ast, cls)
            return entry.takeIf { main.relativize(path).toString().replace('\\', '/') == entry.fqn.replace('.', '/') + ".java" }
        }
        fun position(u: Unit, node: Node): Pair<Int,Int>? {
            val range = node.range.orElse(null) ?: return null
            val lines = u.text.split('\n')
            val from = lines.take(range.begin.line - 1).sumOf { it.length + 1 } + range.begin.column - 1
            val to = lines.take(range.end.line - 1).sumOf { it.length + 1 } + range.end.column
            return (from to to).takeIf { from in 0 until to && to <= u.text.length }
        }
        fun edit(u: Unit, node: Node, after: String, expected: String): Boolean {
            val (from,to) = position(u,node) ?: return false
            if (u.text.substring(from,to).replace("\r\n","\n") != expected) return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(from,to,after)
            return true
        }
        fun drop(u: Unit, kept: Node, removed: Node): Boolean {
            val (_,anchor) = position(u,kept) ?: return false
            val (start,end) = position(u,removed) ?: return false
            if (anchor > start || !u.text.substring(anchor,start).matches(Regex("""\s*,\s*"""))) return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(anchor,end,"")
            return true
        }
        fun isSound(u: Unit)=u.import(genericTags)!=null && u.import(soundType)!=null &&
            u.owner.extendedTypes.singleOrNull()?.asString()=="TagsProvider<SoundEvent>"
        val providers = mutableListOf<Unit>()
        for ((file, text) in content) {
            if (owners.none { it in text } && !(genericTags in text && soundType in text) || pack !in text) continue
            val src = parse(file,text) ?: return reject(file,"owned Java file")
            val sound=isSound(src)
            if(!sound && owners.none { src.import(it)!=null && src.owner.extendedTypes.singleOrNull()?.asString()==it.substringAfterLast('.') }) continue
            if(listOf(pack,holder,future,helper).any { src.import(it)==null } || (sound && src.import(registryKeys)==null))
                return reject(file,"actual vanilla/Forge owners")
            providers += src
            units[file] = src
        }
        if (providers.isEmpty()) return PassResult(name, emptyList())
        if (providers.groupBy { it.name }.values.any { it.size != 1 }) return reject(main, "ambiguous provider names")
        val sourcePackages = content.keys.map { main.relativize(it.parent).toString().replace('\\', '/').replace('/', '.') }.toSet()
        fun resolves(u: Unit, p: Unit, creation: ObjectCreationExpr): Boolean {
            val type = creation.type.nameWithScope
            if (type == p.fqn) return true
            if (type != p.name) return false
            val explicit = u.ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == p.name }
            if (explicit.isNotEmpty()) return explicit.singleOrNull()?.nameAsString == p.fqn
            if (u.pkg == p.pkg) return true
            val wildcard = u.ast.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
            return p.pkg in wildcard && wildcard.all { it in sourcePackages } &&
                content.keys.count { it.fileName.toString() == "${p.name}.java" } == 1
        }
        // A wildcard alone says nothing about a value. An unqualified
        // argument may instead name a local, a field, or a single static
        // import. That import can also denote just a method or nested type.
        fun importedField(p: Unit, owner: String, name: String): Boolean {
            val path = main.resolve(owner.replace('.', '/') + ".java")
            val source = content[path] ?: return false
            val peer = parse(path, source) ?: return false
            val samePackage = p.pkg == peer.pkg
            if (owner != peer.fqn || !samePackage && !peer.owner.isPublic) return false
            return peer.owner.fields.any { field ->
                (peer.owner.isInterface || field.isStatic && (field.isPublic || samePackage && !field.isPrivate)) &&
                    field.variables.any { it.nameAsString == name }
            }
        }

        fun unprovedDemand(p: Unit, owner: String, unavailable: Set<String>): String? {
            if (p.import(entityWriter) == null || p.owner.extendedTypes.singleOrNull()?.asString() != "EntityTypeTagsProvider" ||
                main.resolve(owner.replace('.', '/') + ".java") in content ||
                p.owner.implementedTypes.isNotEmpty() || p.ast.imports.none {
                    it.isStatic && it.isAsterisk && it.nameAsString == owner
                }) return null
            val callback = p.owner.getMethodsByName("addTags").singleOrNull() ?: return null
            val body = callback.body.orElse(null) ?: return null
            val local = callback.parameters.mapTo(mutableSetOf()) { it.nameAsString }
            p.owner.fields.forEach { field -> field.variables.mapTo(local) { it.nameAsString } }
            // Follow the invocation chain of each top-level statement only,
            // never names inside a different scope or a delayed callback.
            for (statement in body.statements) {
                val top = (statement as? ExpressionStmt)?.expression ?: continue
                if (top.isVariableDeclarationExpr) {
                    top.asVariableDeclarationExpr().variables.mapTo(local) { it.nameAsString }
                    continue
                }
                var call = top as? MethodCallExpr ?: continue
                while (true) {
                    for (argument in call.arguments) {
                        val name = (argument as? NameExpr)?.nameAsString ?: continue
                        if (name !in unavailable || name in local || p.ast.imports.any {
                                it.isStatic && !it.isAsterisk && it.name.identifier == name &&
                                    importedField(p, it.nameAsString.substringBeforeLast('.'), name)
                            }) continue
                        val conflict = Forge1192NativeOwnerCensus.conflict(root, setOf(owner, entityWriter))
                        if (conflict != null) return "prove native static owners: $conflict"
                        return "prove the target value $name under static $owner.*"
                    }
                    call = call.scope.orElse(null) as? MethodCallExpr ?: break
                }
            }
            return null
        }

        val staticPair = providers.size == 2 && providers.map {
            it.owner.extendedTypes.singleOrNull()?.nameAsString
        }.toSet() == setOf("EntityTypeTagsProvider", "FluidTagsProvider")
        val bindings = mutableListOf<Binding>()
        for (p in providers) {
            val missingBehavior = missingEntityFields(main, content.keys, p, vanillaEntityTagOwner, unsupportedVanillaEntityTags)
            if (missingBehavior.isNotEmpty()) {
                val conflict = Forge1192NativeOwnerCensus.conflict(root, setOf(vanillaEntityTagOwner, entityWriter))
                if (conflict != null) return reject(p.path, "prove native entity tag owners: $conflict")
                return reject(p.path, "Forge 1.19.2 has no native consumer for " +
                    missingBehavior.joinToString(", ") { "EntityTypeTags.$it" } +
                    "; emitting the tag alone would change gameplay")
            }
            val missingEntries = missingEntityFields(main, content.keys, p, entityType, unavailableEntities)
            if (missingEntries.isNotEmpty()) {
                val conflict = Forge1192NativeOwnerCensus.conflict(root, setOf(entityType, entityWriter))
                if (conflict != null) return reject(p.path, "prove native entity owners: $conflict")
                return reject(p.path, "Forge 1.19.2 has no native entity field " +
                    missingEntries.joinToString(", ") { "EntityType.$it" } + "; retain the tag entries")
            }
            val unproved = unprovedDemand(p, vanillaEntityTagOwner, unsupportedVanillaEntityTags)
                ?: unprovedDemand(p, entityType, unavailableEntities)
            if (unproved != null) return reject(p.path, unproved)
            if(p.ast.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString==p.name } ||
                p.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    it.identifier=="new" && it.scope.toString().substringAfterLast('.')==p.name
                }) return reject(p.path,"provider cannot construct an unverified instance of itself")
            val ctor = p.owner.constructors.singleOrNull() ?: return reject(p.path, "one constructor")
            if(ctor.parameters.map { it.type.asString() }!=listOf("PackOutput","CompletableFuture<HolderLookup.Provider>","ExistingFileHelper"))
                return reject(p.path,"exact native tag constructor")
            val (arg,ctx,helperArg)=ctor.parameters
            val callback=p.owner.getMethodsByName("addTags").singleOrNull() ?: return reject(p.path,"one native addTags callback")
            val cbParam=callback.parameters.singleOrNull()?.takeIf { it.type.asString()=="HolderLookup.Provider" }
                ?: return reject(p.path,"one native lookup callback argument")
            if(callback.isStatic || !callback.type.isVoidType || callback.annotations.none { it.nameAsString=="Override" } ||
                callback.body.isEmpty || !Forge1192DatagenOutputBinding.onlyPlainReads(callback, cbParam.nameAsString, 0))
                return reject(p.path,"native callback does not consume its lookup")
            val superCall = ctor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: return reject(p.path, "only a native super forward")
            val sound=isSound(p)
            val lookupIndex=if(sound) 2 else 1
            if (superCall.isThis || superCall.expression.isPresent || superCall.arguments.size!=(if(sound)5 else 4) ||
                superCall.arguments[0].toString()!=arg.nameAsString || superCall.arguments[lookupIndex].toString()!=ctx.nameAsString ||
                superCall.arguments.last().toString()!=helperArg.nameAsString ||
                p.ast.findAll(NameExpr::class.java).count { it.nameAsString==ctx.nameAsString }!=1 ||
                p.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="HolderLookup" }!=2 ||
                p.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="CompletableFuture" }!=1 ||
                p.ast.findAll(NameExpr::class.java).count { it.nameAsString == arg.nameAsString } != 1 ||
                p.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } != 1 ||
                p.ast.imports.any { it.name.identifier == "DataGenerator" }) return reject(p.path, "closed native owner")
            if (!Forge1192DatagenOutputBinding.introducesGeneratorSafely(p.ast, p.text))
                return reject(p.path, "preserve existing DataGenerator bindings")
            val localBindings = mutableListOf<Binding>()
            for ((file, text) in content) {
                if (p.name !in text || file == p.path) continue
                val u = units[file] ?: (parse(file, text) ?: return reject(file, "prove provider references")).also { units[file] = it }
                if (u.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                        it.identifier == "new" && it.scope.toString().substringAfterLast('.') == p.name
                    }) return reject(file, "unknown constructor reference")
                for (creation in u.ast.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == p.name }) {
                    if (!resolves(u, p, creation)) return reject(file, "actual provider class owner")
                    val inferred = u.import(pack) == null
                    // The provider slot proves the lookup shape. Only infer it
                    // alongside an inferred output, never with partial type imports.
                    val inferredLookup = inferred && u.ast.imports.none { it.nameAsString == holder || it.nameAsString == future }
                    val inferredPeers = inferredLookup && u.ast.imports.none { it.nameAsString == generator || it.nameAsString == helper }
                    if (u.import(event) == null ||
                        (!inferredPeers && (u.import(generator) == null || u.import(helper) == null)) ||
                        (!inferredLookup && (u.import(holder) == null || u.import(future) == null)) ||
                        creation.anonymousClassBody.isPresent) return reject(file, "actual launcher owners")
                    val contained = creation.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                        ?: return reject(file, "one event handler")
                    val eventParameter = contained.parameters.singleOrNull()?.takeIf { it.type.asString() == "GatherDataEvent" }
                        ?: return reject(file, "actual Forge event")
                    val register = creation.parentNode.orElse(null) as? MethodCallExpr ?: return reject(file, "registered directly")
                    val gen = register.scope.orElse(null) as? NameExpr ?: return reject(file, "actual DataGenerator receiver")
                    val flag = register.arguments.firstOrNull()
                    val guard = flag is BooleanLiteralExpr || (flag as? MethodCallExpr)?.let {
                        it.scope.orElse(null)?.toString() == eventParameter.nameAsString && it.arguments.isEmpty() &&
                            it.nameAsString in setOf("includeClient", "includeServer")
                    } == true
                    if (!guard || register.nameAsString != "addProvider" || register.arguments.size != 2 ||
                        register.arguments[1] !== creation || (register.parentNode.orElse(null) !is ExpressionStmt))
                        return reject(file, "preserve native include gate")
                    val args=creation.arguments.map { it as? NameExpr ?: return reject(file,"three owned native constructor variables") }
                    if(args.size!=3) return reject(file,"three native input variables")
                    val (argUse,lookupUse,helperUse)=args
                    val outer = contained.body.orElse(null) ?: return reject(file, "event handler body")
                    // Consider a nested scope only if the arm is the complete proven transaction.
                    // Otherwise keep the original top-level declaration check.
                    val arm = Forge1192DatagenOutputBinding.wholeTagArm(contained, creation, staticPair)
                    val body = arm ?: outer
                    val guarded = arm != null
                    val local = body.statements.filterIsInstance<ExpressionStmt>().map { it.expression }
                        .filter { it.isVariableDeclarationExpr }.flatMap { it.asVariableDeclarationExpr().variables }
                    val generatorDecl = Forge1192DatagenOutputBinding.launcherLocal(u.ast, local, gen, generator, inferredPeers)
                    val output = local.singleOrNull { it.nameAsString == argUse.nameAsString &&
                        (if (inferred) it.type.isVarType else it.type.asString() == "PackOutput") }
                    val lookup = local.singleOrNull { it.nameAsString == lookupUse.nameAsString &&
                        (if (inferredLookup) it.type.isVarType else it.type.asString() == "CompletableFuture<HolderLookup.Provider>") }
                    val helperVariable = Forge1192DatagenOutputBinding.launcherLocal(u.ast, local, helperUse, helper, inferredPeers)
                    val e=eventParameter.nameAsString
                    if (generatorDecl?.initializer?.orElse(null)?.toString()!="$e.getGenerator()" ||
                        output?.initializer?.orElse(null)?.toString()!="${gen.nameAsString}.getPackOutput()" ||
                        lookup?.initializer?.orElse(null)?.toString()!="$e.getLookupProvider()" ||
                        helperVariable?.initializer?.orElse(null)?.toString()!="$e.getExistingFileHelper()")
                        return reject(file,"exact Forge lookup and file helper provenance")
                    val stable = if (guarded)
                        Forge1192DatagenOutputBinding.stableTagArm(contained, creation, generatorDecl, output, lookup, helperVariable, staticPair)
                    else if (inferred)
                        Forge1192DatagenOutputBinding.stableInferredTags(contained, creation, generatorDecl, output, lookup, helperVariable)
                    else Forge1192DatagenOutputBinding.stable(contained, creation, generatorDecl, output, lookup, helperVariable)
                    if (!stable)
                        return Forge1192DatagenOutputBinding.refuse(name, "forge1192-builtin-tags", file, creation)
                    if (Forge1192DatagenOutputBinding.referencesOutputGetter(root, contained, gen, importedGenerator = !inferredPeers))
                        return reject(file, "unmigrated getPackOutput method reference")
                    if (Forge1192DatagenOutputBinding.extraOutputInvocation(
                            root, contained, requireNotNull(generatorDecl), requireNotNull(output), body))
                        return reject(file, "unmigrated getPackOutput invocation")
                    if (inferred || guarded) {
                        val writerOwners = if (p.owner.extendedTypes.singleOrNull()?.asString() == "EntityTypeTagsProvider")
                            setOf(entityWriter, vanillaEntityTagOwner, entityType) else setOf(fluidWriter)
                        val paired = staticPair
                        val members = if (paired) setOf(entityWriter, vanillaEntityTagOwner, entityType,
                            fluidWriter, fluidTags, fluids) else writerOwners
                        val sdk = setOf(pack, generator, event, holder, future, helper) + members
                        val closed = if (inferred)
                            Forge1192DatagenOutputBinding.closedInferredTagLauncher(
                                root, p.ast, u.ast, creation, sdk, paired, buildPlans)
                        else Forge1192DatagenOutputBinding.closedTypedTagArm(
                            root, p.ast, u.ast, creation, sdk, paired, buildPlans)
                        if ((!paired && providers.size != 1) || !inferredStaticWriter(p, superCall) || !closed ||
                            (paired && fluidWriter in writerOwners && !plainStaticEntries(p, entity = false)) ||
                            !onlyRemovedTypes(p, setOf("HolderLookup", "CompletableFuture", "PackOutput")) ||
                            !onlyRemovedTypes(u, if (inferred) setOf("HolderLookup", "CompletableFuture")
                                else setOf("HolderLookup", "CompletableFuture", "PackOutput")) ||
                            (!paired && !Forge1192DatagenOutputBinding.onlyTagOutputReads(
                                u.ast, requireNotNull(output), listOf(argUse))))
                            return reject(file, if (entityWriter in writerOwners)
                                "closed static entity tag writer and one direct inferred output"
                            else "closed static fluid writer and one direct inferred output")
                        if (!paired && !closedLookupUses(u, requireNotNull(lookup), listOf(lookupUse)))
                            return reject(file, "one direct inferred lookup")
                    }
                    localBindings += Binding(u, requireNotNull(output), requireNotNull(lookup), argUse, lookupUse, gen, arm)
                }
            }
            if (localBindings.size != 1) return reject(p.path, "unique incoming provider construction")
            bindings += localBindings
            if(sound) {
                val reg=superCall.arguments[1]
                val owned=reg as? com.github.javaparser.ast.expr.FieldAccessExpr
                if(owned?.nameAsString!="SOUND_EVENT" || owned.scope.toString()!="Registries" ||
                    p.ast.findAll(NameExpr::class.java).count { it.nameAsString=="Registries" }!=1 ||
                    p.ast.findAll(NameExpr::class.java).any { it.nameAsString=="Registry" } ||
                    p.ast.findAll(VariableDeclarator::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in setOf("Registry","Registries") } ||
                    p.ast.imports.any { (it.isStatic && it.isAsterisk) || it.name.identifier=="Registry" } ||
                    !edit(p,reg,"Registry.SOUND_EVENT","Registries.SOUND_EVENT") ||
                    !edit(p,p.import(registryKeys)!!.name,nativeRegistry,registryKeys))
                    return reject(p.path,"native static sound registry and no unrelated dynamic lookup")
            }
            if (!edit(p,p.import(pack)!!.name,generator,pack) || !edit(p,arg.type,"DataGenerator","PackOutput") ||
                !drop(p,arg,ctx) || !drop(p,superCall.arguments[lookupIndex-1],superCall.arguments[lookupIndex]) ||
                !edit(p,cbParam,"",cbParam.toString()) || !edit(p,p.import(holder)!!,"","import $holder;") ||
                !edit(p,p.import(future)!!,"","import $future;")) return reject(p.path,"exact closed constructor and callback edits")
            changes += Change(p.path,arg.range.orElseThrow().begin.line,"Use the actual native built-in registry and tag callback without changing tag contents",
                "PackOutput + per-provider HolderLookup", "DataGenerator + native static registry", Confidence.HIGH, "forge1192-builtin-tags")
        }
        if (bindings.size > 1 && bindings.any { it.output.type.isVarType || it.arm != null } &&
            (!staticPair || !sharedTagInputs(root, bindings, buildPlans)))
            return reject(bindings.first().unit.path, "one closed pair of tag writers sharing both locals")
        for ((u, grouped) in bindings.groupBy { it.unit }) {
            for ((_,out,_,argument,lookupArg,gen) in grouped) {
                if (!edit(u,argument,gen.nameAsString,out.nameAsString) || !drop(u,argument,lookupArg)) return reject(u.path,"exact closed caller argument")
                changes += Change(u.path,argument.range.orElseThrow().begin.line,"Retain exact Forge addProvider gate and unrelated lookup consumers",
                    out.nameAsString,gen.nameAsString,Confidence.HIGH,"forge1192-builtin-tags")
            }
            val localLookups=grouped.groupBy { it.lookup }
            if(localLookups.size==1) {
                val (lookup,uses)=localLookups.entries.single()
                val typeUses = if (lookup.type.isVarType) 0 else 1
                if (Forge1192DatagenOutputBinding.onlyPlainReads(u.ast, lookup.nameAsString, uses.size) &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "HolderLookup" } == typeUses &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "CompletableFuture" } == typeUses) {
                    // Even an otherwise unused future is obtained through a
                    // virtual call. A local event subtype can observe the read.
                    val dispatch = Forge1192NativeOwnerCensus.conflict(root, setOf(event),
                        virtualRoots = setOf("GatherDataEvent"), virtualMembers = setOf("getLookupProvider"))
                    if (dispatch != null) return reject(u.path, "preserve event lookup dispatch: $dispatch")
                    val declaration=lookup.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path,"exact standalone lookup binding")
                    if (uses.any { it.output.type.isVarType }) {
                        val receiver = (lookup.initializer.orElse(null) as? MethodCallExpr)?.scope?.orElse(null) as? NameExpr
                            ?: return reject(u.path, "direct lookup receiver")
                        val type = if (lookup.type.isVarType) "var" else "CompletableFuture<HolderLookup.Provider>"
                        val expected = armDeclaration(uses, declaration,
                            "$type ${lookup.nameAsString} = $receiver.getLookupProvider();")
                        if (declaration.toString() != expected) return reject(u.path, "exact inferred lookup declaration")
                    }
                    if (!edit(u, declaration, "", declaration.toString()))
                        return reject(u.path, "exact otherwise-unused lookup edits")
                    if (!lookup.type.isVarType) {
                        for (owner in listOf(holder, future)) {
                            val name = u.import(owner) ?: return reject(u.path, "exact lookup import")
                            if (!edit(u, name, "", "import $owner;"))
                                return reject(u.path, "exact otherwise-unused lookup edits")
                        }
                    }
                } else if (uses.any { it.output.type.isVarType }) return reject(u.path, "closed inferred lookup imports")
                else if (staticPair && uses.any { it.arm != null }) return reject(u.path, "closed paired lookup")
            }
            val localOutputs = grouped.groupBy { it.output }
            if (localOutputs.size == 1) {
                val (out, uses) = localOutputs.entries.single()
                if (out.type.isVarType) {
                    // An inferred pair has already checked the same two edges.
                    if (bindings.size == 1) {
                        val dispatch = Forge1192DatagenOutputBinding.outputConflict(
                            root, providers.singleOrNull()?.name, u.ast, buildPlans)
                        if (dispatch != null) return reject(u.path, "preserve generator dispatch: $dispatch")
                    }
                    val declaration = out.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path, "standalone inferred output")
                    val receiver = uses.map { it.generator.nameAsString }.distinct().singleOrNull()
                        ?: return reject(u.path, "one proven output generator")
                    val expected = armDeclaration(uses, declaration,
                        "var ${out.nameAsString} = $receiver.getPackOutput();")
                    if (!edit(u, declaration, "", expected)) return reject(u.path, "exact inferred output declaration")
                    continue
                }
                if (Forge1192DatagenOutputBinding.onlyPlainReads(u.ast, out.nameAsString, uses.size) &&
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString == "PackOutput" } == 1) {
                    val dispatch = Forge1192DatagenOutputBinding.outputConflict(
                        root, providers.singleOrNull()?.name, bindings.singleOrNull()?.unit?.ast, buildPlans)
                    if (dispatch != null) return reject(u.path, "preserve generator dispatch: $dispatch")
                    val declaration = out.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                        ?: return reject(u.path, "exact PackOutput declaration")
                    val import = u.import(pack) ?: return reject(u.path, "one PackOutput import")
                    if (!edit(u, declaration, "", declaration.toString()) ||
                        !edit(u, import, "", "import $pack;")) return reject(u.path, "exact unused output edits")
                } else if (staticPair && uses.any { it.arm != null }) return reject(u.path, "closed paired output")
            }
        }
        val output = linkedMapOf<Path, String>()
        for ((file, replacements) in edits) {
            val before = content.getValue(file)
            val ordered = replacements.sortedByDescending { it.first }
            if (ordered.zipWithNext().any { (a, b) -> b.last > a.first }) return reject(file, "overlapping owner edits")
            var updated = before
            for ((from, to, value) in ordered) updated = updated.replaceRange(from, to, value)
            if (parse(file, updated) == null) return reject(file, "generated Java parse")
            output[file] = updated
        }
        publish?.invoke(output)
        return PassResult(name, changes)
    }
}
