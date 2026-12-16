package com.modporter.rules.forge1182to1192

import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.WildcardType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ProjectCopy
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Renamed typed handles for the same Forge registry keys. */
internal class ForgeRegistryFieldRenames private constructor(
    private val supported: Set<String>?, entityOwned: Boolean
) : Pass {
    @JvmOverloads constructor(supported: Set<String>? = null) : this(supported, false)

    // Subtract one independently attributed role, not the 1.18.1 common subset.
    // In particular keep fully-qualified owners and the ordinary rule reports.
    internal constructor(owner: ForgeNamedResourceContracts) : this(null, true) {
        require(owner.registeredEntityNames)
    }

    override val name = "Forge registry handle renames"
    override val order = 13
    private val rule = "forge-typed-registry-handle-rename"
    private val factoryRule = "forge-registry-object-required-factory"
    private val registryObject = "net.minecraftforge.registries.RegistryObject"
    override val registeredRuleIds: Set<String>
        get() = when {
            supported != null -> emptySet()
            ordinaryImports -> setOf(rule, factoryRule)
            else -> setOf(rule)
        }
    private val registry = "net.minecraftforge.registries.ForgeRegistries"
    private val renames = mapOf("ENTITIES" to "ENTITY_TYPES", "BLOCK_ENTITIES" to "BLOCK_ENTITY_TYPES")
        .filterKeys { (supported == null || it in supported) && (!entityOwned || it != "ENTITIES") }

    // Only the ordinary route opts in. A narrowed route or a pass sharing
    // ownership with an attribution profile must not consume these imports.
    private var importedOutput: ForwardOutput? = null
    private var ordinaryImports = false
    private var qualifiedRegisters = false
    private val registerFields = mapOf("CONTAINERS" to "MENU_TYPES", "PROFESSIONS" to "VILLAGER_PROFESSIONS")
    private val registerKeys = mapOf("CONTAINER_TYPES" to "MENU_TYPES")
    private val mixedFields = registerFields + renames
    private val stablePayloads = mapOf(
        "ITEMS" to "net.minecraft.world.item.Item",
        "BLOCKS" to "net.minecraft.world.level.block.Block",
    )
    private enum class RegisterSource { STATIC_IMPORT, FIELD, MIXED_FIELDS, KEY, READER, MIXED_READERS }

    @JvmSynthetic
    // Preserve source/binary entry points used by the older branch and its existing tests.
    internal fun withExplicitImports(output: ProjectCopy.PortOutput) = withExplicitImports(ForwardOutput(output))
    @JvmSynthetic
    internal fun withOrdinaryImports(output: ProjectCopy.PortOutput) = withOrdinaryImports(ForwardOutput(output))
    @JvmSynthetic
    internal fun forCommonOutput(output: ProjectCopy.PortOutput) = forCommonOutput(ForwardOutput(output))

    @JvmSynthetic
    internal fun withExplicitImports(output: ForwardOutput) = also {
        check(supported == null && renames.size == 2)
        it.importedOutput = output
        it.ordinaryImports = false
        it.qualifiedRegisters = false
    }

    @JvmSynthetic
    internal fun withOrdinaryImports(output: ForwardOutput) = withExplicitImports(output).also {
        it.ordinaryImports = true
    }

    @JvmSynthetic
    internal fun withQualifiedRegisters(unclaimed: Boolean) = also {
        it.qualifiedRegisters = unclaimed && it.ordinaryImports
    }

    // A copy writer is not permission to migrate static imports on the common route.
    private var commonOutput: ForwardOutput? = null

    @JvmSynthetic
    internal fun forCommonOutput(output: ForwardOutput): ForgeRegistryFieldRenames {
        check(supported == setOf("BLOCK_ENTITIES") && importedOutput == null)
        commonOutput = output
        return this
    }

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val edits = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        // A declared type or package may bind even when its source spelling differs.
        val ownerCounts = mutableMapOf<String, Int>()
        val owners by lazy {
            sourceDeclaredOwnersWithCounts(project, java, ownerCounts)?.mapTo(mutableSetOf()) { it.javaLookupKey() }
        }
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                val handles = registry in text && renames.keys.any { it in text }
                // Explicit and attributed handle paths keep their existing priority.
                val registers = qualifiedRegisters && !handles && registry in text &&
                    "net.minecraftforge.registries.DeferredRegister" in text &&
                    (registerFields.keys.any { it in text } || registerKeys.keys.any { it in text })
                val keyedObjects = qualifiedRegisters && !handles && !registers && registry in text &&
                    registryObject in text && "Keys" in text && ("of" in text || registerKeys.keys.any { it in text })
                val readers = qualifiedRegisters && !handles && !registers && !keyedObjects &&
                    registry in text && registryObject !in text && registerFields.keys.any { it in text }
                if (!handles && !registers && !keyedObjects && !readers &&
                    !(ordinaryImports && registry !in text && registryObject in text && "of" in text)) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid or unsupported Java"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val sink = importedOutput
                // A single declaration group may span both families. Claim it before
                // the general entity path can leave the other active handles unchanged.
                val both = qualifiedRegisters && handles && registerFields.keys.any { it in text }
                if (both && sink != null) {
                    val nested = owners?.let { nestedMenuAndBlockEntityRegisters(unit, it, ownerCounts, java, file, text, parser) }
                    if (nested != null) {
                        if (apply) sink.writeString(file, nested.first)
                        edits += nested.second
                        continue
                    }
                }
                val mixed = both && mixedRegisterDeclarations(unit)
                val mixedReaders = both && mixedRegistryReaders(unit)
                if (registers || readers || mixed || mixedReaders) {
                    if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == registry }) continue
                    val reads = unit.findAll(FieldAccessExpr::class.java)
                    val source = when {
                        mixed -> RegisterSource.MIXED_FIELDS
                        mixedReaders -> RegisterSource.MIXED_READERS
                        !readers && reads.any { it.nameAsString in registerKeys && nativeKeys(it) } -> RegisterSource.KEY
                        reads.any { it.nameAsString in registerFields &&
                            (it.scope as? NameExpr)?.nameAsString == "ForgeRegistries" } ->
                            if (readers) RegisterSource.READER else RegisterSource.FIELD
                        else -> continue
                    }
                    val plan = qualifiedFields(unit, owners, file, text, source, java, parser, ownerCounts)
                    if (plan == null) {
                        val reason = if (readers || mixedReaders) "unproved qualified Forge registry reader group"
                            else "unproved qualified DeferredRegister field group"
                        skipped += "${project.relativize(file)}: $reason"
                    } else {
                        if (apply) requireNotNull(sink).writeString(file, plan.first)
                        edits += plan.second
                    }
                    continue
                }
                if (!handles) {
                    // A menu may already use create, yet its registry key still
                    // changed. Check every sibling before editing either token.
                    val renamedKey = keyedObjects && unit.findAll(FieldAccessExpr::class.java).any {
                        it.nameAsString in registerKeys && nativeKeys(it)
                    }
                    val calls = unit.findAll(MethodCallExpr::class.java).filter {
                        (it.scope.orElse(null) as? NameExpr)?.nameAsString == "RegistryObject" &&
                            (it.nameAsString == "of" || renamedKey &&
                                (it.nameAsString == "create" || it.nameAsString == "createOptional"))
                    }
                    if (calls.isEmpty() || unit.imports.none {
                        !it.isStatic && !it.isAsterisk && it.nameAsString == registryObject
                    }) continue
                    if (keyedObjects) {
                        if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == registry }) continue
                        if (calls.none { call ->
                            if (call.arguments.size < 2) return@none false
                            val ref = call.arguments[1] as? FieldAccessExpr
                            ref != null && nativeKeys(ref)
                        }) continue
                    }
                    val plan = registryObjectFactories(unit, calls, owners, file, text, keyedObjects)
                    if (plan == null) {
                        skipped += "${project.relativize(file)}: unproved required RegistryObject factory group"
                    } else {
                        if (apply) requireNotNull(sink).writeString(file, plan.first)
                        edits += plan.second
                    }
                    continue
                }
                if (sink != null) {
                    val selected = unit.imports.filter {
                        it.isStatic && !it.isAsterisk && it.name.identifier in renames &&
                            it.name.qualifier.orElse(null)?.asString() == registry
                    }
                    val star = if (ordinaryImports && selected.isEmpty()) unit.imports.firstOrNull {
                        it.isStatic && it.isAsterisk && it.nameAsString == registry
                    }?.takeIf {
                        unit.findAll(NameExpr::class.java).any { read -> read.nameAsString in renames }
                    } else null
                    if (selected.isNotEmpty() || star != null) {
                        val plan = importedValues(unit, selected, owners, file, text, star)
                            ?: (if (ordinaryImports && qualifiedRegisters && star == null)
                                importedGuardedEntityLookup(unit, selected, owners, file, text)
                                    ?: importedEntityValueSlots(unit, selected, owners, file, text) else null)
                        if (plan == null) {
                            val reason = if (star == null) "unproved explicit Forge registry import or value binding"
                                else "unproved on-demand Forge registry receiver group"
                            skipped += "${project.relativize(file)}: $reason"
                        } else {
                            if (apply) sink.writeString(file, plan.first)
                            edits += plan.second
                        }
                        continue
                    }
                }
                val imported = unit.imports.filter { !it.isAsterisk && it.name.identifier == "ForgeRegistries" }
                    .singleOrNull()?.let { !it.isStatic && it.nameAsString == registry } == true
                val checkedRoots = mutableMapOf<String, Boolean>()
                val changes = mutableListOf<Triple<Int, Int, String>>()
                for (field in unit.findAll(FieldAccessExpr::class.java)) {
                    val previous = field.nameAsString
                    val next = renames[previous] ?: continue
                    val simple = imported && (field.scope as? NameExpr)?.nameAsString == "ForgeRegistries"
                    val qualified = supported == null && qualifiedName(field.scope) == registry
                    if (!simple && !qualified) continue
                    val census = owners
                    val root = if (qualified) "net" else "ForgeRegistries"
                    val reason = when {
                        census == null || sourceOwnsQualifiedType(census, registry) ->
                            "historical or target Forge registry owner is not proved stock"
                        hasUnprovedInheritedQualifier(field) ->
                            "ForgeRegistries may resolve to an inherited member; attributed registry evidence is required"
                        !checkedRoots.getOrPut(root) { unambiguousRoot(unit, text, census, root, qualified) } ->
                            "ForgeRegistries is locally shadowed or the package root is ambiguous"
                        else -> null
                    }
                    if (reason != null) {
                        skipped += "${project.relativize(file)}:${field.begin.orElseThrow().line}: $reason"
                        continue
                    }
                    val start = field.name.begin.orElseThrow()
                    var lineStart = 0
                    repeat(start.line - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
                    val absolute = lineStart + start.column - 1
                    if (!text.startsWith(previous, absolute)) continue
                    changes += Triple(absolute, absolute + previous.length, next)
                    edits += Change(file, start.line, "Rename the handle for the same typed Forge registry",
                        previous, next, Confidence.HIGH, rule)
                }
                if (apply && changes.isNotEmpty()) {
                    val rewritten = changes.sortedByDescending { it.first }.fold(text) {
                        source, (from, until, next) -> source.replaceRange(from, until, next)
                    }
                    val writer = sink ?: commonOutput
                    if (writer == null) Files.writeString(file, rewritten) else writer.writeString(file, rewritten)
                }
            }
        }
        return PassResult(name, edits, skipped = skipped,
            acceptedMatches = if (supported == null) edits.map { it.ruleId } else emptyList())
    }

    /**
     * RegistryObject.of and create use the same non-optional three-argument
     * constructor. The supplier, class and two-argument forms do not provide
     * this contract. Keep the whole helper group or change only its call names.
     */
    private fun registryObjectFactories(
        unit: CompilationUnit, calls: List<MethodCallExpr>, owners: Set<String>?, file: Path, text: String,
        keyedObjects: Boolean,
    ): Pair<String, List<Change>>? {
        if (owners == null || !unambiguousRoot(unit, text, owners, "net", true) ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty()) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            owner.typeParameters.isNotEmpty() || (!keyedObjects && owner.members.size != calls.size)) return null

        val location = "net.minecraft.resources.ResourceLocation"
        val key = "net.minecraft.resources.ResourceKey"
        val registryType = "net.minecraft.core.Registry"
        val names = listOf(registryObject, location, key, registryType, "java.lang.String")
        val reserved = names.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
        val localString = if (pkg.isEmpty()) "String" else "$pkg.String"
        if (owner.nameAsString.javaLookupKey() in reserved || localString.javaLookupKey() in owners ||
            sourceOwnsQualifiedType(owners, "java.lang.String")) return null
        for (entry in unit.imports) {
            if (entry.name.identifier.javaLookupKey() in reserved && entry.nameAsString !in names) return null
        }
        fun stock(name: String): Boolean =
            !sourceOwnsQualifiedType(owners, name) && unit.imports.count { it.nameAsString == name } == 1
        if (!stock(registryObject) || !stock(location)) return null
        if (keyedObjects) {
            if (unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == "ForgeRegistries" }
                    ?.nameAsString != registry || sourceOwnsQualifiedType(owners, "$registry.Keys") ||
                sourceOwnsQualifiedType(owners, registryType) || sourceOwnsQualifiedType(owners, key) ||
                !unambiguousRoot(unit, text, owners, "ForgeRegistries", false) ||
                !unambiguousRoot(unit, text, owners, "RegistryObject", false) ||
                !keyedObjectFields(unit, owner, owners, calls)) return null
            return renameFactories(calls, file, text, keyed = true)
        }

        fun simple(type: Type, name: String): Boolean =
            type is ClassOrInterfaceType && type.scope.isEmpty && type.typeArguments.isEmpty &&
                type.nameAsString == name
        fun single(type: Type, name: String): Type? {
            if (type !is ClassOrInterfaceType || type.scope.isPresent || type.nameAsString != name) return null
            return type.typeArguments.orElse(null)?.singleOrNull()
        }
        for (call in calls) {
            if (call.arguments.size != 3 || call.typeArguments.isPresent) return null
            val result = call.parentNode.orElse(null) as? ReturnStmt ?: return null
            val body = result.parentNode.orElse(null) as? BlockStmt ?: return null
            val method = body.parentNode.orElse(null) as? MethodDeclaration ?: return null
            if (result.expression.orElse(null) !== call || body.statements.singleOrNull() !== result ||
                method.parentNode.orElse(null) !== owner || !method.isStatic ||
                method.receiverParameter.isPresent || method.thrownExceptions.isNotEmpty()) return null
            val variable = method.typeParameters.singleOrNull() ?: return null
            val payload = variable.nameAsString
            val output = single(method.type, "RegistryObject") ?: return null
            if (payload.javaLookupKey() in reserved || variable.typeBound.isNotEmpty() ||
                !simple(output, payload)) return null
            val parameters = method.parameters
            if (parameters.size != 3 || parameters.any { it.isVarArgs || it.nameAsString.javaLookupKey() in reserved } ||
                parameters.map { it.nameAsString.javaLookupKey() }.distinct().size != 3 ||
                !simple(parameters[0].type, "ResourceLocation") || !simple(parameters[2].type, "String")) return null
            for (i in 0..2) {
                val argument = call.arguments[i] as? NameExpr ?: return null
                if (argument.nameAsString != parameters[i].nameAsString) return null
            }
            if (!simple(parameters[1].type, "ResourceLocation")) {
                val wildcard = single(parameters[1].type, "ResourceKey") as? WildcardType ?: return null
                val bound = wildcard.extendedType.orElse(null) ?: return null
                val element = single(bound, "Registry") ?: return null
                if (wildcard.superType.isPresent || !simple(element, payload) ||
                    !stock(key) || !stock(registryType)) return null
            }
        }
        return renameFactories(calls, file, text)
    }

    /**
     * The required three-argument key overload takes the same registry key,
     * location and caller in both releases. No lookup, getter or key is synthesized.
     */
    private fun keyedObjectFields(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>, calls: List<MethodCallExpr>,
    ): Boolean {
        val declared = mutableSetOf<String>()
        val constants = mutableSetOf<String>()
        val referenced = mutableSetOf<String>()
        fun literal(arg: Expression): Boolean {
            if (arg is StringLiteralExpr) return true
            if (arg !is NameExpr || arg.nameAsString !in constants) return false
            referenced += arg.nameAsString
            return true
        }

        var count = 0
        for (member in owner.members) {
            val field = member as? FieldDeclaration ?: return false
            val slot = field.variables.singleOrNull() ?: return false
            val type = slot.type as? ClassOrInterfaceType ?: return false
            if (!field.isStatic || !field.isFinal || field.isVolatile || type.scope.isPresent ||
                !declared.add(slot.nameAsString.javaLookupKey())) return false
            val init = slot.initializer.orElse(null) ?: return false
            if (type.nameAsString == "String") {
                if (!field.isPrivate || type.typeArguments.isPresent || init !is StringLiteralExpr) return false
                constants += slot.nameAsString
                continue
            }
            if (type.nameAsString != "RegistryObject") return false
            val typeArg = type.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
            val call = init as? MethodCallExpr ?: return false
            if (calls.getOrNull(count) !== call || call.typeArguments.isPresent || call.arguments.size != 3 ||
                (call.nameAsString != "of" && call.nameAsString != "create")) return false
            val name = call.arguments[0] as? ObjectCreationExpr ?: return false
            if (name.scope.isPresent || name.anonymousClassBody.isPresent || name.typeArguments.isPresent ||
                name.type.scope.isPresent || name.type.nameAsString != "ResourceLocation" ||
                name.type.typeArguments.isPresent || name.arguments.size !in 1..2 ||
                !name.arguments.all { literal(it) } || !literal(call.arguments[2])) return false
            val key = call.arguments[1] as? FieldAccessExpr ?: return false
            if (!nativeKeys(key) || !keyedPayload(unit, owner, owners, key.nameAsString, typeArg)) return false
            count++
        }
        return count == calls.size && referenced == constants
    }

    private fun keyedPayload(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        key: String, type: ClassOrInterfaceType,
    ): Boolean {
        // Only stock keys consumed by the required RegistryObject and
        // DeferredRegister factories. Keep the exact native value type and
        // one unbounded wildcard only for parameterized payloads.
        val plain = when (key) {
            "ITEMS" -> "net.minecraft.world.item.Item"
            "BLOCKS" -> "net.minecraft.world.level.block.Block"
            "VILLAGER_PROFESSIONS" -> "net.minecraft.world.entity.npc.VillagerProfession"
            "FLUIDS" -> "net.minecraft.world.level.material.Fluid"
            "MOB_EFFECTS" -> "net.minecraft.world.effect.MobEffect"
            "POTIONS" -> "net.minecraft.world.item.alchemy.Potion"
            "ATTRIBUTES" -> "net.minecraft.world.entity.ai.attributes.Attribute"
            "SOUND_EVENTS" -> "net.minecraft.sounds.SoundEvent"
            "ENCHANTMENTS" -> "net.minecraft.world.item.enchantment.Enchantment"
            "POI_TYPES" -> "net.minecraft.world.entity.ai.village.poi.PoiType"
            "SCHEDULES" -> "net.minecraft.world.entity.schedule.Schedule"
            "ACTIVITIES" -> "net.minecraft.world.entity.schedule.Activity"
            else -> null
        }
        val payload = plain ?: when (key) {
            "ENTITY_TYPES" -> "net.minecraft.world.entity.EntityType"
            "BLOCK_ENTITY_TYPES" -> "net.minecraft.world.level.block.entity.BlockEntityType"
            "CONTAINER_TYPES" -> "net.minecraft.world.inventory.MenuType"
            "STAT_TYPES" -> "net.minecraft.stats.StatType"
            "PARTICLE_TYPES" -> "net.minecraft.core.particles.ParticleType"
            "RECIPE_SERIALIZERS" -> "net.minecraft.world.item.crafting.RecipeSerializer"
            "MEMORY_MODULE_TYPES" -> "net.minecraft.world.entity.ai.memory.MemoryModuleType"
            "SENSOR_TYPES" -> "net.minecraft.world.entity.ai.sensing.SensorType"
            else -> return false
        }
        val simple = payload.substringAfterLast('.')
        if (type.scope.isPresent || type.nameAsString != simple || sourceOwnsQualifiedType(owners, payload) ||
            owner.nameAsString.javaLookupKey() == simple ||
            unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == simple }?.nameAsString != payload)
            return false
        if (plain != null) return type.typeArguments.isEmpty
        val any = type.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return false
        return any.extendedType.isEmpty && any.superType.isEmpty
    }

    private fun renameFactories(
        calls: List<MethodCallExpr>, file: Path, text: String, keyed: Boolean = false,
    ): Pair<String, List<Change>>? {
        val lineStarts = mutableListOf(0)
        text.forEachIndexed { index, ch -> if (ch == '\n') lineStarts += index + 1 }
        val spans = mutableMapOf<Int, Change>()
        fun record(token: SimpleName, to: String, summary: String, id: String): Boolean {
            val start = token.begin.orElse(null) ?: return false
            val lineStart = lineStarts.getOrNull(start.line - 1) ?: return false
            val at = lineStart + start.column - 1
            if (at < lineStart || !text.startsWith(token.identifier, at) || at in spans) return false
            spans[at] = Change(file, start.line, summary, token.identifier, to, Confidence.HIGH, id)
            return true
        }
        for (call in calls) {
            if (call.nameAsString == "of" &&
                !record(call.name, "create", "Use the equivalent required RegistryObject factory", factoryRule))
                return null
            if (keyed) {
                val ref = call.arguments[1] as? FieldAccessExpr ?: return null
                val replacement = registerKeys[ref.nameAsString] ?: continue
                if (!record(ref.name, replacement, "Keep the required RegistryObject registry key", rule)) return null
            }
        }
        val rewritten = StringBuilder(text)
        for ((at, change) in spans.toSortedMap(reverseOrder()))
            rewritten.replace(at, at + change.before.length, change.after)
        return rewritten.toString() to spans.toSortedMap().values.toList()
    }

    /**
     * A single static import only supplies a value if a nearer declaration
     * does not win. Require one plain class (no inherited, local or anonymous
     * types), no competing declaration anywhere in the unit, and direct
     * expression-only slots. A mixed or incomplete group is left intact.
     */
    private fun importedValues(
        unit: CompilationUnit, selected: List<ImportDeclaration>, owners: Set<String>?, file: Path, text: String,
        star: ImportDeclaration?,
    ): Pair<String, List<Change>>? {
        if (owners == null || sourceOwnsQualifiedType(owners, registry) ||
            !checkedRoot(unit, text, owners, "net", true, star)) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return null

        if (star != null && (unit.imports.any { it !== star && it.isStatic } ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty())) return null
        val imports = selected.associateBy { it.name.identifier }
        if (imports.size != selected.size) return null
        val relevant = renames.keys + renames.values + "ForgeRegistries"
        // Import/package/annotation names are Name, not SimpleName. Reject
        // competing imports, destination spellings and mixed owner forms.
        for (part in unit.findAll(Name::class.java)) {
            if (part.identifier.javaLookupKey() !in relevant) continue
            if (part !== star?.name && selected.none { it.name === part || it.name.qualifier.orElse(null) === part }) return null
        }
        // An on-demand field group and a lookup method group have separate
        // ownership proofs. Neither is evidence for a mixed declaration.
        val deferred = if (star != null && owner.members.any { it is FieldDeclaration })
            deferredHandles(unit, owner, owners) ?: return null
        else null
        val uses = mutableListOf<SimpleName>()
        for (token in unit.findAll(SimpleName::class.java)) {
            if (token.identifier.javaLookupKey() !in relevant) continue
            val value = token.parentNode.orElse(null) as? NameExpr ?: return null
            if (star != null) {
                if (token.identifier !in renames) return null
                if (deferred != null) {
                    if (deferred.none { it === token }) return null
                } else {
                    val slot = value.parentNode.orElse(null) as? MethodCallExpr ?: return null
                    if (!directRegistryLookup(unit, owner, owners, slot, value, standalone = true)) return null
                }
                uses += token
                continue
            }
            if (token.identifier !in imports) return null
            val direct = when (val slot = value.parentNode.orElse(null)) {
                is ReturnStmt -> slot.expression.orElse(null) === value
                is VariableDeclarator -> slot.initializer.orElse(null) === value
                is MethodCallExpr -> slot.arguments.any { it === value } ||
                    directRegistryLookup(unit, owner, owners, slot, value)
                is ObjectCreationExpr -> directHolderArguments(unit, owner, slot, imports.keys)
                else -> false
            }
            if (!direct) return null
            uses += token
        }
        if (star == null) {
            if (uses.map { it.identifier }.toSet() != imports.keys) return null
        } else {
            // Every relevant token belongs to exactly one proved field slot
            // or one standalone lookup method.
            if (uses.isEmpty() || uses.size != (deferred?.size ?: owner.members.size)) return null
        }

        val sites: List<Pair<Node, String>> = selected.map { it.name to it.name.identifier } +
            uses.map { it to it.identifier }
        return renameTokens(sites, renames, file, text)
    }

    /**
     * Move one explicit stock entity registry in a guarded lookup. The branch,
     * ResourceLocation binding and not-found behavior remain exactly as written.
     */
    private fun importedGuardedEntityLookup(
        unit: CompilationUnit, selected: List<ImportDeclaration>, owners: Set<String>?, file: Path, text: String,
    ): Pair<String, List<Change>>? {
        if (owners == null || selected.singleOrNull()?.nameAsString != "$registry.ENTITIES") return null
        val imported = selected.single()
        val util = unit.imports.singleOrNull { it.isAsterisk && !it.isStatic && it.nameAsString == "java.util" }
        if (unit.imports.any { it.isAsterisk && it !== util } ||
            !checkedRoot(unit, text, owners, "net", true, util) ||
            listOf(registry, "net.minecraftforge.registries.RegistryManager", "net.minecraftforge.registries.ForgeRegistry",
                "net.minecraftforge.registries.IForgeRegistry", "net.minecraftforge.registries.IForgeRegistryEntry"
            ).any { sourceOwnsQualifiedType(owners, it) }) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            owner.typeParameters.isNotEmpty()) return null
        val related = setOf("ENTITIES", "ENTITY_TYPES", "ForgeRegistries")
        for (part in unit.findAll(Name::class.java)) {
            if (part.identifier.javaLookupKey() in related && part !== imported.name &&
                part !== imported.name.qualifier.orElse(null)) return null
        }
        val reads = unit.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() in related }
        if (reads.size != 2 || reads.any { it.identifier != "ENTITIES" }) return null
        val calls = reads.map { token ->
            val source = token.parentNode.orElse(null) as? NameExpr ?: return null
            val call = source.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.scope.orElse(null) !== source || call.typeArguments.isPresent) return null
            call
        }
        val test = calls.singleOrNull { it.nameAsString == "containsKey" } ?: return null
        val read = calls.singleOrNull { it.nameAsString == "getValue" } ?: return null
        val key = (test.arguments.singleOrNull() as? NameExpr)?.nameAsString ?: return null
        if ((read.arguments.singleOrNull() as? NameExpr)?.nameAsString != key) return null
        val ternary = test.parentNode.orElse(null) as? com.github.javaparser.ast.expr.ConditionalExpr ?: return null
        if (ternary.condition !== test) return null
        val ret = ternary.parentNode.orElse(null) as? ReturnStmt ?: return null
        val block = ret.parentNode.orElse(null) as? BlockStmt ?: return null
        if (ret.expression.orElse(null) !== ternary) return null
        val position = block.statements.indexOfFirst { it === ret }
        val local = (block.statements.getOrNull(position - 1) as? com.github.javaparser.ast.stmt.ExpressionStmt)
            ?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return null
        val slot = local.variables.singleOrNull() ?: return null
        if (slot.nameAsString != key || slot.initializer.isEmpty || slot.type.toString() != "ResourceLocation") return null

        fun stock(name: String): Boolean {
            val simple = name.substringAfterLast('.')
            return !sourceOwnsQualifiedType(owners, name) &&
                unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier.javaLookupKey() == simple }
                    ?.let { !it.isStatic && it.nameAsString == name } == true &&
                checkedRoot(unit, text, owners, simple, false, util)
        }
        if (!stock("net.minecraft.resources.ResourceLocation") || !stock("net.minecraft.world.entity.EntityType")) return null
        var enclosing: Node? = block
        while (enclosing != null && enclosing !is MethodDeclaration) {
            if (enclosing is TypeDeclaration<*> || enclosing is ObjectCreationExpr ||
                enclosing is com.github.javaparser.ast.expr.LambdaExpr) return null
            enclosing = enclosing.parentNode.orElse(null)
        }
        val method = enclosing as? MethodDeclaration ?: return null
        if (method.parentNode.orElse(null) !== owner || !method.isStatic || method.receiverParameter.isPresent ||
            method.typeParameters.isNotEmpty()) return null
        fun entityType(type: Type): Boolean {
            val named = type as? ClassOrInterfaceType ?: return false
            val wildcard = named.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return false
            return named.nameAsString == "EntityType" && named.scope.isEmpty &&
                wildcard.extendedType.isEmpty && wildcard.superType.isEmpty && wildcard.annotations.isEmpty()
        }

        if (ternary.thenExpr === read) {
            if (!ternary.elseExpr.isNullLiteralExpr || !entityType(method.type)) return null
        } else {
            val wrapped = ternary.thenExpr as? MethodCallExpr ?: return null
            val absent = ternary.elseExpr as? MethodCallExpr ?: return null
            val returned = method.type as? ClassOrInterfaceType ?: return null
            val payload = returned.typeArguments.orElse(null)?.singleOrNull() ?: return null
            if (returned.nameAsString != "Optional" || returned.scope.isPresent || !entityType(payload) ||
                (wrapped.scope.orElse(null) as? NameExpr)?.nameAsString != "Optional" ||
                (absent.scope.orElse(null) as? NameExpr)?.nameAsString != "Optional" ||
                wrapped.nameAsString != "ofNullable" || wrapped.arguments.singleOrNull() !== read ||
                absent.nameAsString != "empty" || absent.arguments.isNotEmpty() ||
                wrapped.typeArguments.isPresent || absent.typeArguments.isPresent) return null
            val optional = "java.util.Optional"
            if (!stock(optional)) {
                val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
                if (util == null || sourceOwnsQualifiedType(owners, optional) ||
                    pkg != null && sourceOwnsQualifiedType(owners, "$pkg.Optional") ||
                    unit.imports.any { !it.isAsterisk && it.name.identifier.javaLookupKey() == "Optional" } ||
                    !checkedRoot(unit, text, owners, "Optional", false, util)) return null
            }
        }

        return renameTokens(listOf(imported.name to "ENTITIES") + reads.map { it to "ENTITIES" }, renames, file, text)
    }

    /**
     * Keep getValue's native alias/default behavior in a typed local slot.
     * Only the explicit import and original registry receiver tokens move.
     */
    private fun importedEntityValueSlots(
        unit: CompilationUnit, selected: List<ImportDeclaration>, owners: Set<String>?, file: Path, text: String,
    ): Pair<String, List<Change>>? {
        if (owners == null || selected.singleOrNull()?.nameAsString != "$registry.ENTITIES") return null
        val imported = selected.single()
        val util = unit.imports.singleOrNull { it.isAsterisk && !it.isStatic && it.nameAsString == "java.util" }
        if (unit.imports.any { it.isAsterisk && it !== util } || !checkedRoot(unit, text, owners, "net", true, util) ||
            listOf(registry, "net.minecraftforge.registries.RegistryManager", "net.minecraftforge.registries.ForgeRegistry",
                "net.minecraftforge.registries.IForgeRegistry", "net.minecraftforge.registries.IForgeRegistryEntry"
            ).any { sourceOwnsQualifiedType(owners, it) }) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty() ||
            owner.typeParameters.isNotEmpty()) return null
        val related = setOf("ENTITIES", "ENTITY_TYPES", "ForgeRegistries")
        val stableImports = unit.imports.filter {
            it.isStatic && !it.isAsterisk && it.name.identifier in stablePayloads &&
                it.name.qualifier.orElse(null)?.asString() == registry
        }
        for (part in unit.findAll(Name::class.java)) {
            if (part.identifier.javaLookupKey() in related && part !== imported.name &&
                part !== imported.name.qualifier.orElse(null) &&
                stableImports.none { it.name.qualifier.orElse(null) === part }) return null
        }
        val reads = unit.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() in related }
        if (reads.isEmpty() || reads.any { it.identifier != "ENTITIES" }) return null
        fun stock(name: String): Boolean {
            val simple = name.substringAfterLast('.')
            return !sourceOwnsQualifiedType(owners, name) &&
                unit.imports.singleOrNull { !it.isAsterisk && it.name.identifier.javaLookupKey() == simple }
                    ?.let { !it.isStatic && it.nameAsString == name } == true &&
                checkedRoot(unit, text, owners, simple, false, util)
        }
        if (!stock("net.minecraft.resources.ResourceLocation") || !stock("net.minecraft.world.entity.EntityType"))
            return null
        fun typedEntity(type: Type): Boolean {
            val t = type as? ClassOrInterfaceType ?: return false
            val wildcard = t.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return false
            return t.nameAsString == "EntityType" && t.scope.isEmpty && t.annotations.isEmpty() &&
                wildcard.extendedType.isEmpty && wildcard.superType.isEmpty && wildcard.annotations.isEmpty()
        }
        for (token in reads) {
            val receiver = token.parentNode.orElse(null) as? NameExpr ?: return null
            val call = receiver.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.scope.orElse(null) !== receiver || call.typeArguments.isPresent ||
                call.nameAsString != "getValue") return null
            val input = call.arguments.singleOrNull() ?: return null
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
            if (method.parentNode.orElse(null) !== owner || method.typeParameters.isNotEmpty() ||
                method.receiverParameter.isPresent) return null
            var ancestor = call.parentNode.orElse(null)
            while (ancestor != null && ancestor !== method) {
                if (ancestor is com.github.javaparser.ast.expr.LambdaExpr ||
                    ancestor is ObjectCreationExpr || ancestor is TypeDeclaration<*>) return null
                ancestor = ancestor.parentNode.orElse(null)
            }
            val write = call.parentNode.orElse(null)
            if (write is VariableDeclarator) {
                if (write.initializer.orElse(null) !== call || !typedEntity(write.type)) return null
                val declared = write.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return null
                val stmt = declared.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return null
                if (declared.variables.singleOrNull() !== write || stmt.parentNode.orElse(null) !is BlockStmt) return null
                val resource = input as? NameExpr ?: return null
                val loop = stmt.findAncestor(com.github.javaparser.ast.stmt.ForEachStmt::class.java).orElse(null) ?: return null
                val variable = loop.variable.variables.singleOrNull() ?: return null
                val key = resource.nameAsString.javaLookupKey()
                if (variable.nameAsString != resource.nameAsString || variable.type.toString() != "ResourceLocation" ||
                    method.findAll(VariableDeclarator::class.java).count { it.nameAsString.javaLookupKey() == key } != 1 ||
                    method.parameters.any { it.nameAsString.javaLookupKey() == key } ||
                    method.findAll(TypePatternExpr::class.java).any { it.nameAsString.javaLookupKey() == key }) return null
                var inner: Node? = stmt
                while (inner != null && inner !== loop.body) inner = inner.parentNode.orElse(null)
                if (inner !== loop.body) return null
            } else {
                val assignment = write as? com.github.javaparser.ast.expr.AssignExpr ?: return null
                val lhs = (assignment.target as? NameExpr)?.nameAsString ?: return null
                val stmt = assignment.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return null
                if (assignment.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN ||
                    assignment.value !== call || stmt.expression !== assignment) return null
                val local = priorBranchLocal(stmt, method, lhs) ?: return null
                if (!typedEntity(local.type)) return null
                val ctor = input as? ObjectCreationExpr ?: return null
                if (ctor.scope.isPresent || ctor.anonymousClassBody.isPresent || ctor.typeArguments.isPresent ||
                    ctor.type.toString() != "ResourceLocation" || ctor.arguments.size !in 1..2) return null
                val arrays = ctor.arguments.map { arg ->
                    val index = arg as? com.github.javaparser.ast.expr.ArrayAccessExpr ?: return null
                    if (!index.index.isIntegerLiteralExpr) return null
                    (index.name as? NameExpr)?.nameAsString ?: return null
                }
                val array = arrays.distinct().singleOrNull() ?: return null
                val names = priorBranchLocal(stmt, method, array) ?: return null
                if (names.type.toString() != "String[]" ||
                    sourceOwnsQualifiedType(owners, "java.lang.String") ||
                    unit.imports.any { it.name.identifier.javaLookupKey() == "String" } ||
                    !checkedRoot(unit, text, owners, "String", true, util)) return null
            }
        }
        return renameTokens(listOf(imported.name to "ENTITIES") + reads.map { it to "ENTITIES" }, renames, file, text)
    }

    /** A plain block/if chain, not a field, capture, method argument or sibling declaration. */
    private fun priorBranchLocal(
        statement: com.github.javaparser.ast.stmt.Statement, method: MethodDeclaration, name: String,
    ): VariableDeclarator? {
        val key = name.javaLookupKey()
        if (method.findAll(VariableDeclarator::class.java).count { it.nameAsString.javaLookupKey() == key } != 1 ||
            method.parameters.any { it.nameAsString.javaLookupKey() == key } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString.javaLookupKey() == key }) return null
        var child: Node = statement
        while (true) {
            val parent = child.parentNode.orElse(null) ?: return null
            when (parent) {
                is BlockStmt -> {
                    val index = parent.statements.indexOfFirst { it === child }
                    if (index < 0) return null
                    val declarations = parent.statements.take(index).flatMap { before ->
                        val expr = (before as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
                            as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                        expr?.variables?.filter { it.nameAsString == name } ?: emptyList()
                    }
                    if (declarations.isNotEmpty()) return declarations.singleOrNull()
                }
                is com.github.javaparser.ast.stmt.IfStmt -> if (parent.thenStmt !== child &&
                    parent.elseStmt.orElse(null) !== child) return null
                else -> return null
            }
            child = parent
        }
    }

    private fun nativeKeys(read: FieldAccessExpr): Boolean {
        val keys = read.scope as? FieldAccessExpr ?: return false
        return keys.nameAsString == "Keys" && (keys.scope as? NameExpr)?.nameAsString == "ForgeRegistries" &&
            read.typeArguments.isEmpty && keys.typeArguments.isEmpty
    }

    /** Select only declaration tables. The complete signatures, owners and inputs
     * are validated together below; an arbitrary class using both names is not a table. */
    private fun mixedRegisterDeclarations(unit: CompilationUnit): Boolean {
        if (unit.imports.any { it.isStatic }) return false
        val imports = unit.imports.filterNot { it.isAsterisk }.map { it.nameAsString }
        if (registry !in imports || "net.minecraftforge.registries.DeferredRegister" !in imports) return false
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        var entities = false
        var catalogs = false
        for (member in owner.members) {
            val field = member as? FieldDeclaration ?: return false
            for (slot in field.variables) {
                val type = slot.type as? ClassOrInterfaceType ?: return false
                if (type.nameAsString == "String") continue
                if (type.nameAsString != "DeferredRegister") return false
                val call = slot.initializer.orElse(null) as? MethodCallExpr ?: continue
                if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != "DeferredRegister") continue
                val ref = call.arguments.firstOrNull() as? FieldAccessExpr ?: continue
                if ((ref.scope as? NameExpr)?.nameAsString != "ForgeRegistries") continue
                if (ref.nameAsString in renames) entities = true
                if (ref.nameAsString in registerFields) catalogs = true
            }
        }
        return entities && catalogs
    }

    /** An overloaded reverse index can use several distinct registry value types.
     * Select only direct reader groups here. Validate every sibling below before
     * allowing even the entity handles to move. */
    private fun mixedRegistryReaders(unit: CompilationUnit): Boolean {
        if (unit.imports.any { it.isStatic }) return false
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        var entities = false
        var catalogs = false
        if (owner.members.any { it !is MethodDeclaration }) return false
        for (field in owner.findAll(FieldAccessExpr::class.java)) {
            if ((field.scope as? NameExpr)?.nameAsString != "ForgeRegistries") continue
            val call = field.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (call.scope.orElse(null) !== field) continue
            if (field.nameAsString in renames) entities = true
            if (field.nameAsString in registerFields) catalogs = true
        }
        return entities && catalogs
    }

    /** Prove a complete field group of one kind: active handles or nested registry keys, never both. */
    private fun qualifiedFields(
        unit: CompilationUnit, owners: Set<String>?, file: Path, text: String, source: RegisterSource,
        java: Path, parser: JavaParser, ownerCounts: Map<String, Int>,
    ): Pair<String, List<Change>>? {
        if (owners == null || sourceOwnsQualifiedType(owners, "$registry.Keys") ||
            unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == "ForgeRegistries" }?.nameAsString != registry ||
            !unambiguousRoot(unit, text, owners, "net", true) ||
            !unambiguousRoot(unit, text, owners, "ForgeRegistries", false) ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty()) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.isInterface || owner.extendedTypes.isNotEmpty() || owner.implementedTypes.isNotEmpty()) return null
        if (source == RegisterSource.KEY && (sourceOwnsQualifiedType(owners, "net.minecraft.core.Registry") ||
                sourceOwnsQualifiedType(owners, "net.minecraft.resources.ResourceKey") ||
                sourceOwnsQualifiedType(owners, "net.minecraft.resources.ResourceLocation"))) return null
        val handles = if (source == RegisterSource.READER || source == RegisterSource.MIXED_READERS)
            catalogReaders(unit, owner, owners, source == RegisterSource.MIXED_READERS) ?: return null
        else deferredHandles(unit, owner, owners, source)
            ?: (if (source == RegisterSource.FIELD) menuRegistrar(unit, owner, owners, java, text, parser, ownerCounts) else null)
            ?: return null
        val moves = when (source) {
            RegisterSource.KEY -> registerKeys
            RegisterSource.MIXED_FIELDS, RegisterSource.MIXED_READERS -> mixedFields
            else -> registerFields
        }
        return renameTokens(handles.map { it to it.identifier }, moves, file, text)
    }

    /**
     * Keep mixed nested registration atomic, including the original namespace
     * expression and every lazy factory. The first-argument descriptor alone
     * selects create(IForgeRegistry, String) at both ends of this stock pair.
     */
    private fun nestedMenuAndBlockEntityRegisters(
        unit: CompilationUnit, owners: Set<String>, ownerCounts: Map<String, Int>,
        java: Path, file: Path, text: String, parser: JavaParser,
    ): Pair<String, List<Change>>? {
        val moves = mapOf("CONTAINERS" to "MENU_TYPES", "BLOCK_ENTITIES" to "BLOCK_ENTITY_TYPES")
        val site = unit.findAll(FieldAccessExpr::class.java).filter {
            (it.scope as? NameExpr)?.nameAsString == "ForgeRegistries" && it.nameAsString in moves
        }
        if (site.size != moves.size || site.map { it.nameAsString }.toSet() != moves.keys ||
            unit.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() in moves.values } ||
            moves.keys.any { name ->
                unit.findAll(SimpleName::class.java).count { it.identifier.javaLookupKey() == name } != 1
            }) return null
        val outer = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (outer.isInterface || outer.extendedTypes.isNotEmpty() || outer.implementedTypes.isNotEmpty()) return null
        val star = unit.imports.singleOrNull { it.isAsterisk && it.isStatic } ?: return null
        if (unit.imports.any { it.isAsterisk && it !== star }) return null
        val stockRoles = listOf(registry, registryObject, "net.minecraftforge.registries.DeferredRegister",
            "net.minecraft.world.inventory.MenuType", "net.minecraft.world.level.block.entity.BlockEntityType",
            "net.minecraftforge.common.extensions.IForgeMenuType", "net.minecraftforge.network.IContainerFactory")
        val roots = stockRoles.mapTo(mutableSetOf()) { it.substringAfterLast('.') }.apply {
            addAll(moves.keys)
            addAll(moves.values)
            site.mapNotNullTo(this) { use ->
                val call = use.parentNode.orElse(null) as? MethodCallExpr
                (call?.arguments?.getOrNull(1) as? NameExpr)?.nameAsString?.javaLookupKey()
            }
        }
        if (listOf("RegistryManager", "IForgeRegistry", "ForgeRegistry", "IForgeRegistryEntry").any {
                sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.$it")
            } || !constantEnumImport(star, java, parser, ownerCounts, roots)) return null
        for (fqn in stockRoles) {
            val root = fqn.substringAfterLast('.')
            if (sourceOwnsQualifiedType(owners, fqn) ||
                unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == root }
                    ?.nameAsString != fqn || !checkedRoot(unit, text, owners, root, false, star)) return null
        }

        val holders = mutableSetOf<ClassOrInterfaceDeclaration>()
        var namespace: String? = null
        for (use in site) {
            if (use.typeArguments.isPresent || hasUnprovedInheritedQualifier(use)) return null
            val create = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if ((create.scope.orElse(null) as? NameExpr)?.nameAsString != "DeferredRegister" ||
                create.nameAsString != "create" || create.typeArguments.isPresent ||
                create.arguments.size != 2 || create.arguments[0] !== use) return null
            val name = (create.arguments[1] as? NameExpr)?.nameAsString ?: return null
            if (!checkedRoot(unit, text, owners, name.javaLookupKey(), false, star, allowNamedImport = true))
                return null
            if (unit.imports.singleOrNull { it.isStatic && !it.isAsterisk && it.name.identifier == name } == null ||
                namespace != null && namespace != name) return null
            namespace = name
            val binding = create.parentNode.orElse(null) as? VariableDeclarator ?: return null
            if (binding.initializer.orElse(null) !== create) return null
            val field = binding.parentNode.orElse(null) as? FieldDeclaration ?: return null
            val type = if (use.nameAsString == "CONTAINERS") "MenuType" else "BlockEntityType"
            if (!field.isStatic || !field.isFinal || field.isVolatile || field.annotations.isNotEmpty() ||
                field.variables.size != 1 || binding.type.toString() != "DeferredRegister<$type<?>>") return null
            val holder = field.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
            if (!holder.isStatic || !holder.isFinal || holder.isInterface ||
                holder.parentNode.orElse(null) !== outer || holder.typeParameters.isNotEmpty() ||
                !holders.add(holder)) return null
            if (use.nameAsString == "CONTAINERS" && !nativeExtraMenuFactory(holder, binding.nameAsString)) return null
        }
        return renameTokens(site.map { it.name to it.nameAsString }, moves, file, text)
    }

    private fun nativeExtraMenuFactory(holder: ClassOrInterfaceDeclaration, registryField: String): Boolean {
        val method = holder.methods.singleOrNull() ?: return false
        val t = method.typeParameters.singleOrNull()?.nameAsString ?: return false
        val key = method.parameters.getOrNull(0) ?: return false
        val factory = method.parameters.getOrNull(1) ?: return false
        if (!method.isPrivate || !method.isStatic || method.isNative || method.receiverParameter.isPresent ||
            method.parameters.size != 2 || method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() } ||
            method.type.toString() != "RegistryObject<MenuType<$t>>" || key.type.toString() != "String" ||
            factory.type.toString() != "IContainerFactory<$t>" ||
            registryField in listOf(key.nameAsString, factory.nameAsString)) return false
        val ret = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return false
        val call = ret.expression.orElse(null) as? MethodCallExpr ?: return false
        if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != registryField ||
            call.nameAsString != "register" || call.typeArguments.isPresent || call.arguments.size != 2 ||
            (call.arguments[0] as? NameExpr)?.nameAsString != key.nameAsString) return false
        val lazyFactory = call.arguments[1] as? com.github.javaparser.ast.expr.LambdaExpr ?: return false
        val next = lazyFactory.expressionBody.orElse(null) as? MethodCallExpr ?: return false
        return lazyFactory.parameters.isEmpty() && (next.scope.orElse(null) as? NameExpr)?.nameAsString == "IForgeMenuType" &&
            next.nameAsString == "create" && !next.typeArguments.isPresent &&
            (next.arguments.singleOrNull() as? NameExpr)?.nameAsString == factory.nameAsString
    }

    private fun constantEnumImport(
        star: ImportDeclaration, java: Path, parser: JavaParser, ownerCounts: Map<String, Int>, roots: Set<String>,
    ): Boolean {
        val name = star.nameAsString.split('.')
        if (name.size < 3 || name.any { !Regex("[A-Za-z_$][A-Za-z0-9_$]*").matches(it) }) return false
        val owner = name.dropLast(1).joinToString(".")
        if (ownerCounts[owner.javaLookupKey()] != 1) return false
        val pkg = name.dropLast(2)
        var source = java
        for (part in pkg + (name[name.lastIndex - 1] + ".java")) {
            source = source.resolve(part)
            if (Files.isSymbolicLink(source)) return false
        }
        if (!Files.isRegularFile(source, NOFOLLOW_LINKS) || Files.size(source) > 65536) return false
        val raw = Files.readString(source)
        if (Regex("""\\u+[a-fA-F0-9]{4}""").containsMatchIn(raw)) return false
        val parsed = parser.parse(raw)
        if (!parsed.isSuccessful) return false
        val peer = parsed.result.orElse(null) ?: return false
        if (peer.packageDeclaration.orElse(null)?.nameAsString != pkg.joinToString(".") ||
            peer.imports.isNotEmpty()) return false
        val outer = peer.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!outer.isPublic || !outer.isFinal || outer.isInterface || outer.nameAsString != name[name.lastIndex - 1] ||
            outer.extendedTypes.isNotEmpty() || outer.implementedTypes.isNotEmpty()) return false
        val constants = outer.members.filterIsInstance<EnumDeclaration>()
            .singleOrNull { it.nameAsString == name.last() } ?: return false
        if (!constants.isPublic || constants.entries.isNotEmpty() || constants.implementedTypes.isNotEmpty() ||
            constants.members.isEmpty()) return false
        return constants.members.all { member ->
            val slot = member as? FieldDeclaration ?: return@all false
            val value = slot.variables.singleOrNull() ?: return@all false
            slot.isPublic && slot.isStatic && slot.isFinal && !slot.isVolatile && slot.annotations.isEmpty() &&
                value.nameAsString.javaLookupKey() !in roots && value.type.toString() == "String" &&
                value.initializer.orElse(null) is StringLiteralExpr
        }
    }

    /**
     * One stock menu registry argument in a typed registrar with a private
     * forwarding helper. Keep its namespace, generic factory and all callers.
     */
    private fun menuRegistrar(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        java: Path, text: String, parser: JavaParser, ownerCounts: Map<String, Int>,
    ): List<SimpleName>? {
        fun stock(name: String): Boolean {
            val simple = name.substringAfterLast('.')
            return !sourceOwnsQualifiedType(owners, name) &&
                unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == simple }?.nameAsString == name &&
                unambiguousRoot(unit, text, owners, simple, false)
        }
        val menu = "net.minecraft.world.inventory.MenuType"
        val abstractMenu = "net.minecraft.world.inventory.AbstractContainerMenu"
        val deferred = "net.minecraftforge.registries.DeferredRegister"
        if (!listOf(registry, registryObject, menu, abstractMenu, deferred).all(::stock) ||
            owner.typeParameters.isNotEmpty() || owner.members.size != owner.fields.size + 1) return null
        val method = owner.methods.singleOrNull() ?: return null
        if (!method.isPrivate || !method.isStatic || method.isNative || method.receiverParameter.isPresent ||
            method.thrownExceptions.isNotEmpty()) return null
        val tp = method.typeParameters.singleOrNull() ?: return null
        val variable = tp.nameAsString
        if (tp.annotations.isNotEmpty() || tp.typeBound.singleOrNull()?.toString() != "AbstractContainerMenu" ||
            method.type.toString() != "RegistryObject<MenuType<$variable>>" || method.parameters.size != 2 ||
            method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() }) return null
        val key = method.parameters[0]
        val factory = method.parameters[1]
        if (key.type.toString() != "String" || factory.type.toString() != "MenuType.MenuSupplier<$variable>" ||
            key.nameAsString == factory.nameAsString ||
            sourceOwnsQualifiedType(owners, "java.lang.String") ||
            unit.imports.any { it.name.identifier.javaLookupKey() == "String" } ||
            unit.packageDeclaration.orElse(null)?.nameAsString?.let { "$it.String".javaLookupKey() in owners } == true)
            return null

        val fields = owner.fields.map { field ->
            if (!field.isStatic || !field.isFinal || field.isVolatile || field.annotations.isNotEmpty()) return null
            field.variables.singleOrNull() ?: return null
        }
        if (fields.map { it.nameAsString.javaLookupKey() }.toSet().size != fields.size) return null
        val field = fields.firstOrNull() ?: return null
        if (field.type.toString() != "DeferredRegister<MenuType<?>>") return null
        val create = field.initializer.orElse(null) as? MethodCallExpr ?: return null
        if ((create.scope.orElse(null) as? NameExpr)?.nameAsString != "DeferredRegister" ||
            create.nameAsString != "create" || create.typeArguments.isPresent || create.arguments.size != 2) return null
        val old = create.arguments[0] as? FieldAccessExpr ?: return null
        if ((old.scope as? NameExpr)?.nameAsString != "ForgeRegistries" || old.nameAsString != "CONTAINERS" ||
            old.typeArguments.isPresent) return null
        if (unit.findAll(SimpleName::class.java).count { it.identifier.javaLookupKey() == "CONTAINERS" } != 1 ||
            unit.findAll(SimpleName::class.java).any { it.identifier.javaLookupKey() == "MENU_TYPES" }) return null
        val ns = create.arguments[1] as? FieldAccessExpr ?: return null
        if (ns.typeArguments.isPresent) return null
        val qualifier = (ns.scope as? NameExpr)?.nameAsString ?: return null
        if (!unambiguousRoot(unit, text, owners, qualifier.javaLookupKey(), false) ||
            !menuNamespace(unit, owners, java, qualifier, ns.nameAsString, parser, ownerCounts)) return null

        val returns = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
        val call = returns.expression.orElse(null) as? MethodCallExpr ?: return null
        if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != field.nameAsString ||
            key.nameAsString == field.nameAsString || factory.nameAsString == field.nameAsString ||
            call.nameAsString != "register" || call.typeArguments.isPresent || call.arguments.size != 2 ||
            (call.arguments[0] as? NameExpr)?.nameAsString != key.nameAsString) return null
        val lambda = call.arguments[1] as? com.github.javaparser.ast.expr.LambdaExpr ?: return null
        if (lambda.parameters.isNotEmpty()) return null
        val ctor = lambda.expressionBody.orElse(null) as? ObjectCreationExpr ?: return null
        if (ctor.scope.isPresent || ctor.anonymousClassBody.isPresent || ctor.typeArguments.isPresent ||
            ctor.type.toString() != "MenuType<>" ||
            (ctor.arguments.singleOrNull() as? NameExpr)?.nameAsString != factory.nameAsString) return null
        if (fields.size < 2) return null
        val ids = mutableSetOf<String>()
        for (slot in fields.drop(1)) {
            val wrapper = slot.type as? ClassOrInterfaceType ?: return null
            val payload = wrapper.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return null
            val item = payload.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return null
            if (wrapper.nameAsString != "RegistryObject" || payload.nameAsString != "MenuType" ||
                listOf(wrapper, payload, item).any { it.scope.isPresent || it.annotations.isNotEmpty() } ||
                item.typeArguments.isPresent) return null
            val initializer = slot.initializer.orElse(null) as? MethodCallExpr ?: return null
            if (initializer.scope.isPresent || initializer.typeArguments.isPresent ||
                initializer.nameAsString != method.nameAsString || initializer.arguments.size != 2) return null
            val id = initializer.arguments[0] as? StringLiteralExpr ?: return null
            if (!ids.add(id.asString())) return null
            val ref = initializer.arguments[1] as? com.github.javaparser.ast.expr.MethodReferenceExpr ?: return null
            if (ref.typeArguments.isPresent || ref.scope.toString() != item.nameAsString) return null
            if (ref.identifier == "new" && !menuConstructor(unit, text, owners, java, parser, ownerCounts, item.nameAsString))
                return null
        }
        return listOf(old.name)
    }

    /** The stock MenuSupplier accepts (int, Inventory) on both sides. Keep the
     * actual constructor reference unchanged; do not infer it from the simple class name. */
    private fun menuConstructor(unit: CompilationUnit, source: String, owners: Set<String>, java: Path,
        parser: JavaParser, ownerCounts: Map<String, Int>, type: String): Boolean {
        val inventory = "net.minecraft.world.entity.player.Inventory"
        if (!Regex("[A-Za-z_$][A-Za-z0-9_$]*").matches(type) ||
            sourceOwnsQualifiedType(owners, inventory) || !unambiguousRoot(unit, source, owners, type, false))
            return false
        val imports = unit.imports.filter { it.name.identifier.javaLookupKey() == type.javaLookupKey() }
        if (imports.size > 1 || imports.any { it.isStatic || it.isAsterisk }) return false
        val samePackage = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val qualified = imports.singleOrNull()?.nameAsString ?: "$samePackage.$type"
        if (ownerCounts[qualified.javaLookupKey()] != 1) return false
        val segments = qualified.split('.')
        if (segments.size < 2 || segments.last() != type ||
            segments.any { !Regex("[A-Za-z_$][A-Za-z0-9_$]*").matches(it) }) return false
        var path = java
        for (segment in segments.dropLast(1) + "$type.java") {
            path = path.resolve(segment)
            if (Files.isSymbolicLink(path)) return false
        }
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > 65536) return false
        val raw = Files.readString(path)
        val parsed = parser.parse(raw)
        if (!parsed.isSuccessful) return false
        val peer = parsed.result.orElse(null) ?: return false
        if (!ForgeJavaLexicalLayout.stableEscapeLayout(raw, peer) ||
            peer.packageDeclaration.orElse(null)?.nameAsString != segments.dropLast(1).joinToString(".") ||
            peer.imports.any { it.isAsterisk } ||
            peer.imports.singleOrNull { it.name.identifier.javaLookupKey() == "Inventory" }
                ?.let { !it.isStatic && it.nameAsString == inventory } != true ||
            !unambiguousRoot(peer, raw, owners, "Inventory", false)) return false
        val ctorOwner = peer.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!ctorOwner.isPublic || ctorOwner.isAbstract || ctorOwner.isInterface || ctorOwner.nameAsString != type ||
            ctorOwner.typeParameters.isNotEmpty() || ctorOwner.extendedTypes.size != 1 ||
            ctorOwner.constructors.any { c -> c.parameters.any { it.isVarArgs } }) return false
        val ctor = ctorOwner.constructors.singleOrNull { it.parameters.size == 2 } ?: return false
        if (!ctor.isPublic || ctor.typeParameters.isNotEmpty() || ctor.thrownExceptions.isNotEmpty() ||
            ctor.receiverParameter.isPresent || ctor.parameters.any { it.annotations.isNotEmpty() }) return false
        val first = ctor.parameters[0].type as? PrimitiveType ?: return false
        val second = ctor.parameters[1].type as? ClassOrInterfaceType ?: return false
        return first.toString() == "int" && first.annotations.isEmpty() && second.nameWithScope == "Inventory" &&
            second.typeArguments.isEmpty && second.annotations.isEmpty()
    }

    private fun menuNamespace(
        unit: CompilationUnit, owners: Set<String>, java: Path, qualifier: String, field: String, parser: JavaParser, ownerCounts: Map<String, Int>,
    ): Boolean {
        val imp = unit.imports.singleOrNull {
            !it.isStatic && !it.isAsterisk && it.name.identifier == qualifier
        } ?: return false
        val segments = imp.nameAsString.split('.')
        if (segments.size < 2 || segments.any { !Regex("[A-Za-z_$][A-Za-z0-9_$]*").matches(it) } ||
            ownerCounts[imp.nameAsString.javaLookupKey()] != 1) return false
        var path = java
        for (segment in segments.dropLast(1) + "$qualifier.java") {
            path = path.resolve(segment)
            if (Files.isSymbolicLink(path)) return false
        }
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > 65536) return false
        val raw = Files.readString(path)
        if (Regex("""\\u+[a-fA-F0-9]{4}""").containsMatchIn(raw)) return false
        val result = parser.parse(raw)
        if (!result.isSuccessful) return false
        val peer = result.result.orElse(null) ?: return false
        if (peer.packageDeclaration.orElse(null)?.nameAsString != segments.dropLast(1).joinToString(".") ||
            peer.imports.any { it.name.identifier.javaLookupKey() == "String" }) return false
        val declaration = peer.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (declaration.nameAsString != qualifier || !declaration.isPublic || declaration.isInterface ||
            declaration.extendedTypes.isNotEmpty() || declaration.implementedTypes.isNotEmpty() ||
            declaration.typeParameters.isNotEmpty() ||
            peer.findAll(TypeDeclaration::class.java).any { it.nameAsString.javaLookupKey() == "String" } ||
            sourceOwnsQualifiedType(owners, segments.dropLast(1).joinToString(".") + ".String")) return false
        val matches = declaration.fields.flatMap { f -> f.variables.filter { it.nameAsString == field }.map { f to it } }
        val (member, value) = matches.singleOrNull() ?: return false
        val literal = value.initializer.orElse(null) as? StringLiteralExpr ?: return false
        return member.isPublic && member.isStatic && member.isFinal && !member.isVolatile &&
            member.annotations.isEmpty() && value.type.toString() == "String" &&
            Regex("[a-z][a-z0-9_]{1,63}").matches(literal.asString())
    }

    /** The active names, default key and reverse owner map serve different reads.
     * Keep the exact operation and argument. Only the stock registry field moves. */
    private fun catalogReaders(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>, mixed: Boolean,
    ): List<SimpleName>? {
        if (sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.RegistryManager") ||
            sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.ForgeRegistry") ||
            sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.IForgeRegistryEntry")) return null
        val moves = if (mixed) mixedFields else registerFields
        val signatures = mutableSetOf<Pair<String, String?>>()
        val handles = mutableListOf<SimpleName>()
        for (member in owner.members) {
            val method = member as? MethodDeclaration ?: return null
            val returned = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
            val call = returned.expression.orElse(null) as? MethodCallExpr ?: return null
            val field = call.scope.orElse(null) as? FieldAccessExpr ?: return null
            val handle = field.nameAsString
            // An unchanged Item or Block reader needs the same proof whether or
            // not another overload happens to look up an entity.
            if (handle !in moves && handle !in stablePayloads) return null
            if ((field.scope as? NameExpr)?.nameAsString != "ForgeRegistries" ||
                field.typeArguments.isPresent || call.arguments.size > 1 ||
                !directRegistryLookup(unit, owner, owners, call, field, standalone = true)) return null
            // Each admitted parameter is now an explicitly imported, unshadowed
            // SDK class. Different type arguments alone do not separate overloads.
            val erased = if (method.parameters.isNotEmpty()) {
                val type = method.parameters.single().type as? ClassOrInterfaceType ?: return null
                type.nameAsString
            } else null
            if (!signatures.add(method.nameAsString.javaLookupKey() to erased)) return null
            if (handle !in stablePayloads) handles += field.name
        }
        return handles.takeIf { it.isNotEmpty() }
    }

    private fun renameTokens(
        sites: List<Pair<Node, String>>, moves: Map<String, String>, file: Path, text: String,
    ): Pair<String, List<Change>>? {
        val offsets = mutableListOf(0)
        text.forEachIndexed { index, ch -> if (ch == '\n') offsets += index + 1 }
        val spans = mutableMapOf<Int, Change>()
        for ((token, previous) in sites) {
            val end = token.end.orElse(null) ?: return null
            val line = offsets.getOrNull(end.line - 1) ?: return null
            val start = line + end.column - previous.length
            if (start < line || !text.startsWith(previous, start) || start in spans) return null
            spans[start] = Change(file, end.line, "Rename the handle for the same typed Forge registry",
                previous, moves.getValue(previous), Confidence.HIGH, rule)
        }
        val after = StringBuilder(text)
        for ((start, change) in spans.toSortedMap(reverseOrder())) {
            after.replace(start, start + change.before.length, change.after)
        }
        return after.toString() to spans.toSortedMap().values.toList()
    }

    /**
     * Rename only the original receiver. Presence, identifier and optional-key
     * lookups have distinct default/override behavior; do not derive one from another.
     */
    private fun directRegistryLookup(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        call: MethodCallExpr, receiver: Expression, standalone: Boolean = false,
    ): Boolean {
        if (call.scope.orElse(null) !== receiver || call.typeArguments.isPresent) return false
        val handle = when (receiver) {
            is NameExpr -> receiver.nameAsString
            is FieldAccessExpr -> receiver.nameAsString
            else -> return false
        }
        if (call.nameAsString == "getCodec") {
            if (standalone) return false
            // Retain the original static initializer, including its evaluation point.
            val slot = call.parentNode.orElse(null) as? VariableDeclarator ?: return false
            val field = slot.parentNode.orElse(null) as? FieldDeclaration ?: return false
            if (call.arguments.isNotEmpty() || slot.initializer.orElse(null) !== call ||
                field.variables.singleOrNull() !== slot || field.parentNode.orElse(null) !== owner ||
                !field.isStatic || !field.isFinal || field.annotations.isNotEmpty()) return false
            return registryResult(unit, owner, owners, slot.type, call.nameAsString, handle, null)
        }
        val returned = call.parentNode.orElse(null) as? ReturnStmt ?: return false
        val body = returned.parentNode.orElse(null) as? BlockStmt ?: return false
        val method = body.parentNode.orElse(null) as? MethodDeclaration ?: return false
        if (returned.expression.orElse(null) !== call || body.statements.singleOrNull() !== returned ||
            method.parentNode.orElse(null) !== owner) return false
        // On-demand imports and active catalog fields require a complete group of static readers.
        if (standalone && (!method.isStatic || method.receiverParameter.isPresent ||
            method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty())) return false

        if (call.arguments.isEmpty()) {
            if (standalone && receiver is FieldAccessExpr) {
                return method.parameters.isEmpty() && registryResult(unit, owner, owners, method.type,
                    call.nameAsString, handle, null, activeRead = true)
            }
            return directRegistryView(unit, owner, owners, method, call.nameAsString, handle, null)
        }
        val argument = call.arguments.singleOrNull() as? NameExpr ?: return false
        val parameter = method.parameters.singleOrNull() ?: return false
        val type = parameter.type as? ClassOrInterfaceType ?: return false
        if (parameter.isVarArgs || parameter.nameAsString != argument.nameAsString || type.scope.isPresent) return false
        if (standalone && receiver is FieldAccessExpr) {
            return registryResult(unit, owner, owners, method.type, call.nameAsString, handle, type, activeRead = true)
        }
        if (standalone && !registryResult(unit, owner, owners, method.type, call.nameAsString, handle, type)) return false
        if (call.nameAsString == "getHolder") {
            return directRegistryView(unit, owner, owners, method, call.nameAsString, handle, type)
        }
        val expected = when (call.nameAsString) {
            "getValue", "containsKey" -> {
                if (type.typeArguments.isPresent) return false
                "net.minecraft.resources.ResourceLocation"
            }
            "containsValue", "getKey", "getResourceKey" -> {
                // The registry's V bound changed. Require the stock value type of
                // this handle, not a raw type or a caller-selected type parameter.
                val wildcard = type.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return false
                if (wildcard.extendedType.isPresent || wildcard.superType.isPresent ||
                    wildcard.annotations.isNotEmpty() || type.annotations.isNotEmpty()) return false
                when (handle) {
                    "ENTITIES" -> "net.minecraft.world.entity.EntityType"
                    "BLOCK_ENTITIES" -> "net.minecraft.world.level.block.entity.BlockEntityType"
                    else -> return false
                }
            }
            else -> return false
        }
        val simple = expected.substringAfterLast('.')
        if (type.nameAsString != simple) return false
        val imported = unit.imports.singleOrNull {
            !it.isAsterisk && it.name.identifier.javaLookupKey() == simple
        } ?: return false
        return !imported.isStatic && imported.nameAsString == expected && !sourceOwnsQualifiedType(owners, expected) &&
            owner.nameAsString.javaLookupKey() != simple &&
            (owner.typeParameters + method.typeParameters).none { it.nameAsString.javaLookupKey() == simple }
    }

    /** Keep the native lookup or live view; never assemble one from another. */
    private fun directRegistryView(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        method: MethodDeclaration, operation: String, handle: String, input: ClassOrInterfaceType?,
    ): Boolean {
        if (input == null && method.parameters.isNotEmpty()) return false
        if (method.receiverParameter.isPresent || method.typeParameters.isNotEmpty()) return false
        return registryResult(unit, owner, owners, method.type, operation, handle, input)
    }

    /**
     * Only the registry argument moves. Keep the native factory, mod id and
     * static initialization order; do not infer a key from a class or supplier.
     * A value name can shadow the factory receiver even with a type import.
     */
    private fun deferredHandles(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        source: RegisterSource = RegisterSource.STATIC_IMPORT,
    ): List<SimpleName>? {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
        val localString = if (pkg.isEmpty()) "String" else "$pkg.String"
        if (owner.nameAsString.javaLookupKey() == "String" || localString.javaLookupKey() in owners ||
            sourceOwnsQualifiedType(owners, "java.lang.String") || unit.imports.any {
                it.name.identifier.javaLookupKey() == "String" && it.nameAsString != "java.lang.String"
            }) return null

        if (sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.RegistryManager") ||
            sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.ForgeRegistry") ||
            sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.IForgeRegistryEntry")) return null

        val declared = mutableSetOf<String>()
        val constants = mutableSetOf<String>()
        val referenced = mutableSetOf<String>()
        val handles = mutableListOf<SimpleName>()
        for (member in owner.members) {
            val field = member as? FieldDeclaration ?: return null
            val slot = field.variables.singleOrNull() ?: return null
            val type = slot.type as? ClassOrInterfaceType ?: return null
            val identifier = slot.nameAsString.javaLookupKey()
            if (!field.isStatic || !field.isFinal || field.isVolatile || !declared.add(identifier) ||
                identifier == "DeferredRegister" || type.scope.isPresent) return null
            val init = slot.initializer.orElse(null) ?: return null
            if (type.nameAsString == "String") {
                if (!field.isPrivate || type.typeArguments.isPresent || init !is StringLiteralExpr) return null
                constants += slot.nameAsString
                continue
            }
            val call = init as? MethodCallExpr ?: return null
            val factory = call.scope.orElse(null) as? NameExpr ?: return null
            if (factory.nameAsString != "DeferredRegister" || call.nameAsString != "create" ||
                call.typeArguments.isPresent || call.arguments.size != 2) return null
            val handle = if (source == RegisterSource.KEY) {
                // The overload is fixed by the stock key, including for every
                // unchanged sibling. Check its full generic argument below.
                val ref = call.arguments[0] as? FieldAccessExpr ?: return null
                if (!nativeKeys(ref)) return null
                ref.name
            } else if (source == RegisterSource.FIELD || source == RegisterSource.MIXED_FIELDS) {
                val ref = call.arguments[0] as? FieldAccessExpr ?: return null
                if ((ref.scope as? NameExpr)?.nameAsString != "ForgeRegistries") return null
                if (ref.typeArguments.isPresent) return null
                val moves = if (source == RegisterSource.MIXED_FIELDS) mixedFields else registerFields
                if (ref.nameAsString !in moves && ref.nameAsString !in stablePayloads) return null
                ref.name
            } else {
                val ref = call.arguments[0] as? NameExpr ?: return null
                if (ref.nameAsString !in renames) return null
                ref.name
            }
            val modId = call.arguments[1]
            if (modId is NameExpr) {
                if (modId.nameAsString !in constants) return null
                referenced += modId.nameAsString
            } else if (modId !is StringLiteralExpr) return null
            if (!registryResult(unit, owner, owners, type, call.nameAsString,
                    handle.identifier, null, deferredSource = source)) return null
            // Stable siblings participate in the proof but never receive an edit.
            if (source == RegisterSource.KEY && handle.identifier !in registerKeys) continue
            if ((source == RegisterSource.MIXED_FIELDS || source == RegisterSource.FIELD) &&
                handle.identifier in stablePayloads) continue
            handles += handle
        }
        return handles.takeIf { it.isNotEmpty() && referenced == constants }
    }

    private fun registryResult(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, owners: Set<String>,
        resultType: Type, operation: String, handle: String, input: ClassOrInterfaceType?,
        deferredSource: RegisterSource? = null, activeRead: Boolean = false,
    ): Boolean {
        if (owner.typeParameters.isNotEmpty()) return false
        if (activeRead && handle !in mixedFields && handle !in stablePayloads) return false
        if (sourceOwnsQualifiedType(owners, "net.minecraftforge.registries.IForgeRegistry")) return false
        fun stock(type: ClassOrInterfaceType, name: String): Boolean {
            val simple = name.substringAfterLast('.')
            if (type.scope.isPresent || type.annotations.isNotEmpty() || type.nameAsString != simple ||
                owner.nameAsString.javaLookupKey() == simple || sourceOwnsQualifiedType(owners, name)) return false
            val imported = unit.imports.singleOrNull {
                !it.isAsterisk && it.name.identifier.javaLookupKey() == simple
            } ?: return false
            return !imported.isStatic && imported.nameAsString == name
        }
        if (deferredSource == RegisterSource.KEY) {
            if (operation != "create" || activeRead || input != null) return false
            val wrapper = resultType as? ClassOrInterfaceType ?: return false
            val value = wrapper.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
            return stock(wrapper, "net.minecraftforge.registries.DeferredRegister") &&
                keyedPayload(unit, owner, owners, handle, value)
        }
        val deferredField = deferredSource != null
        val payload = when (handle) {
            "CONTAINERS" -> if (deferredField || activeRead) "net.minecraft.world.inventory.MenuType" else return false
            "PROFESSIONS" -> if (deferredField || activeRead) "net.minecraft.world.entity.npc.VillagerProfession" else return false
            "ENTITIES" -> "net.minecraft.world.entity.EntityType"
            "BLOCK_ENTITIES" -> "net.minecraft.world.level.block.entity.BlockEntityType"
            in stablePayloads -> if (deferredField || activeRead) stablePayloads.getValue(handle) else return false
            else -> return false
        }
        if (sourceOwnsQualifiedType(owners, payload)) return false
        fun value(type: ClassOrInterfaceType): Boolean {
            if (handle == "PROFESSIONS" || handle in stablePayloads)
                return type.typeArguments.isEmpty && stock(type, payload)
            val any = type.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return false
            return stock(type, payload) && any.annotations.isEmpty() &&
                any.extendedType.isEmpty && any.superType.isEmpty
        }
        fun wrapsValue(type: ClassOrInterfaceType, wrapper: String): Boolean {
            val wrapped = type.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
            return stock(type, wrapper) && value(wrapped)
        }
        if (activeRead) {
            // The registry's V bound changed. Fix both sides of the signature:
            // the key direction takes a location; the reverse takes this exact V.
            when (operation) {
                "getValue", "containsKey" -> if (input == null || input.typeArguments.isPresent ||
                    !stock(input, "net.minecraft.resources.ResourceLocation")) return false
                "containsValue", "getKey", "getResourceKey" -> if (input == null || !value(input)) return false
                // Each overload keeps its own argument and Optional; validate both below.
                "getHolder" -> if (input == null) return false
                // The caller must receive the native view, never a reconstructed snapshot.
                "getRegistryName", "getRegistryKey", "getDefaultKey", "isEmpty",
                "getKeys", "getValues", "getEntries" -> if (input != null) return false
                else -> return false
            }
        }
        // The other lookup paths prove their own input type at the call site.
        if (operation == "isEmpty" ||
            input != null && (operation == "containsKey" || operation == "containsValue")) {
            val result = resultType as? PrimitiveType ?: return false
            return result.annotations.isEmpty() && result.type == PrimitiveType.Primitive.BOOLEAN
        }
        val result = resultType as? ClassOrInterfaceType ?: return false
        if (deferredField) return operation == "create" && input == null &&
            wrapsValue(result, "net.minecraftforge.registries.DeferredRegister")
        if (operation == "getValue") return input != null && value(result)
        if (operation == "getRegistryName" || operation == "getDefaultKey" ||
            input != null && operation == "getKey") {
            return result.typeArguments.isEmpty && stock(result, "net.minecraft.resources.ResourceLocation")
        }
        val item = result.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
        return when (operation) {
            "getCodec" -> stock(result, "com.mojang.serialization.Codec") && value(item)
            // Do not rederive an override's key from getKey's nullable/defaulted result.
            "getResourceKey" -> input != null && stock(result, "java.util.Optional") &&
                wrapsValue(item, "net.minecraft.resources.ResourceKey")
            "getRegistryKey" -> stock(result, "net.minecraft.resources.ResourceKey") &&
                wrapsValue(item, "net.minecraft.core.Registry")
            // Name, typed key and value use different native lookup paths.
            // Preserve the precise overload and the Optional, including absence.
            "getHolder" -> {
                if (input == null || !stock(result, "java.util.Optional") ||
                    !wrapsValue(item, "net.minecraft.core.Holder")) return false
                (input.typeArguments.isEmpty && stock(input, "net.minecraft.resources.ResourceLocation")) ||
                    wrapsValue(input, "net.minecraft.resources.ResourceKey") || value(input)
            }
            "getKeys" -> stock(result, "java.util.Set") && stock(item, "net.minecraft.resources.ResourceLocation") &&
                item.typeArguments.isEmpty
            "getValues" -> stock(result, "java.util.Collection") && value(item)
            "getEntries" -> {
                if (!stock(result, "java.util.Set") || item.nameAsString != "Entry" ||
                    item.annotations.isNotEmpty() || sourceOwnsQualifiedType(owners, "java.util.Map.Entry")) return false
                val map = item.scope.orElse(null)
                if (map != null) {
                    if (map.typeArguments.isPresent || !stock(map, "java.util.Map")) return false
                } else if (!stock(item, "java.util.Map.Entry")) return false
                val pair = item.typeArguments.orElse(null) ?: return false
                if (pair.size != 2) return false
                val key = pair[0] as? ClassOrInterfaceType ?: return false
                val member = pair[1] as? ClassOrInterfaceType ?: return false
                val keyed = key.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
                stock(key, "net.minecraft.resources.ResourceKey") && value(keyed) && value(member)
            }
            else -> false
        }
    }

    /**
     * The original imported values are also arguments when a simple generic holder
     * returns a new instance of itself. Require a single unbounded, one-to-one
     * constructor: no overload choice, implicit receiver or mixed argument list.
     */
    private fun directHolderArguments(
        unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, call: ObjectCreationExpr, imports: Set<String>,
    ): Boolean {
        val returned = call.parentNode.orElse(null) as? ReturnStmt ?: return false
        if (returned.expression.orElse(null) !== call || call.scope.isPresent || call.anonymousClassBody.isPresent ||
            call.typeArguments.isPresent || call.type.scope.isPresent || !call.type.isUsingDiamondOperator ||
            call.type.nameAsString != owner.nameAsString || owner.isAbstract) return false

        val constructor = owner.constructors.singleOrNull() ?: return false
        val variables = owner.typeParameters
        if (constructor.nameAsString != owner.nameAsString || constructor.receiverParameter.isPresent ||
            variables.size != imports.size || call.arguments.size != imports.size ||
            constructor.parameters.size != imports.size || unit.findAll(TypeParameter::class.java).size != variables.size)
            return false

        val names = mutableSetOf(owner.nameAsString.javaLookupKey())
        val arguments = mutableSetOf<String>()
        for (i in variables.indices) {
            val variable = variables[i]
            val parameter = constructor.parameters[i]
            val type = parameter.type as? ClassOrInterfaceType ?: return false
            val argument = call.arguments[i] as? NameExpr ?: return false
            if (variable.typeBound.isNotEmpty() || !names.add(variable.nameAsString.javaLookupKey()) ||
                parameter.isVarArgs || type.scope.isPresent || type.typeArguments.isPresent ||
                type.nameAsString != variable.nameAsString ||
                argument.nameAsString !in imports || !arguments.add(argument.nameAsString)) return false
        }
        return true
    }

    /** Only name segments, never evaluated receivers, participate in a fully qualified type use. */
    private fun qualifiedName(expression: Expression): String? {
        var part = expression
        val segments = mutableListOf<String>()
        while (part is FieldAccessExpr) {
            if (part.typeArguments.isPresent || segments.size >= 4) return null
            segments.add(part.nameAsString)
            part = part.scope
        }
        if (part !is NameExpr) return null
        segments.add(part.nameAsString)
        return segments.asReversed().joinToString(".")
    }
}

/** JLS 3.8 compares identifiers after discarding ignorable code points, not after
 * case folding or Unicode normalization. Use this for shadow tests only. Never
 * change an input spelling, authorize an owner or locate a source span with it.
 */
internal fun String.javaLookupKey(): String {
    if (all { !Character.isSurrogate(it) && !Character.isIdentifierIgnorable(it) }) return this
    val source = this
    return buildString(length) {
        var offset = 0
        while (offset < source.length) {
            val cp = source.codePointAt(offset)
            if (!Character.isIdentifierIgnorable(cp)) appendCodePoint(cp)
            offset += Character.charCount(cp)
        }
    }
}

/** A source may declare a nested owner from an enclosing type with a package-like name. */
internal fun sourceOwnsQualifiedType(owners: Set<String>, name: String): Boolean {
    var prefix = name
    while (prefix.isNotEmpty()) {
        if (prefix in owners) return true
        prefix = prefix.substringBeforeLast('.', "")
    }
    return false
}

/** A spelled package prefix is not binding evidence if it can be a type or expression name. */
internal fun unambiguousRoot(unit: CompilationUnit, text: String, owners: Set<String>,
                             root: String, qualified: Boolean): Boolean =
    checkedRoot(unit, text, owners, root, qualified, null)

private fun checkedRoot(unit: CompilationUnit, text: String, owners: Set<String>,
                        root: String, qualified: Boolean, star: ImportDeclaration?,
                        allowNamedImport: Boolean = false): Boolean {
    if (Regex("""\\u+[a-fA-F0-9]{4}""").containsMatchIn(text)) return false
    if (unit.imports.any { (it.isAsterisk && it !== star && (qualified || it.isStatic)) ||
            (!it.isAsterisk && it.name.identifier.javaLookupKey() == root && (qualified || it.isStatic && !allowNamedImport)) }) return false
    if (qualified) {
        val namespace = unit.packageDeclaration.orElse(null)?.nameAsString
        val local = if (namespace == null) root else "$namespace.$root"
        if (local in owners || local.javaLookupKey() in owners) return false
    }
    return unit.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(VariableDeclarator::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(EnumConstantDeclaration::class.java).none { it.nameAsString.javaLookupKey() == root } &&
        unit.findAll(TypePatternExpr::class.java).none { it.nameAsString.javaLookupKey() == root }
}

/** An inherited value/type may shadow a qualified name used in expression position. */
internal fun hasUnprovedInheritedQualifier(site: Node): Boolean {
    var enclosing: Node? = site.parentNode.orElse(null)
    while (enclosing != null) {
        when (enclosing) {
            is ClassOrInterfaceDeclaration ->
                if (enclosing.extendedTypes.isNotEmpty() || enclosing.implementedTypes.isNotEmpty()) return true
            is EnumDeclaration -> if (enclosing.implementedTypes.isNotEmpty()) return true
            is RecordDeclaration -> if (enclosing.implementedTypes.isNotEmpty()) return true
            is ObjectCreationExpr -> if (enclosing.anonymousClassBody.isPresent) return true
            is EnumConstantDeclaration -> if (enclosing.classBody.isNotEmpty()) return true
        }
        enclosing = enclosing.parentNode.orElse(null)
    }
    return false
}
