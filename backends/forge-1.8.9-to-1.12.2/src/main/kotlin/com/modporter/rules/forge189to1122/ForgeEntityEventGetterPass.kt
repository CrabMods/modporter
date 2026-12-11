package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Lexical Forge subscriber field moves, with explicit holds for known unsafe virtual getter aliases. */
internal class ForgeEntityEventGetterPass : Pass {
    override val name = "Forge entity event field access"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = run(projectDir, false)
    override fun apply(projectDir: Path): PassResult = run(projectDir, true)

    private data class Source(val file: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun exactOffset(range: Range, name: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != name.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(name, it) }
        }
    }
    private data class Getter(val name: String, val descriptor: String)
    private data class Edit(val offset: Int, val change: Change)

    private fun run(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { p ->
                    Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                        project.relativize(p).none { it.toString() in ignored }
                }.sorted().forEach { p ->
                    val text = Files.readString(p)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(p, text, unit)
                    else skipped += "Unparsed Java prevents safe Forge event type binding: $p"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)
        val packageNames = sources.groupBy { it.pkg }.mapValues { (_, files) ->
            files.flatMap { f -> f.unit.types.map { it.nameAsString } }.toSet()
        }
        val declared = sources.flatMap { source ->
            source.unit.findAll(TypeDeclaration::class.java).map { declaration ->
                val hierarchy = generateSequence<Node>(declaration) { it.parentNode.orElse(null) }
                    .filterIsInstance<TypeDeclaration<*>>().toList().asReversed()
                (listOf(source.pkg).filter { it.isNotEmpty() } + hierarchy.map { it.nameAsString }).joinToString(".")
            }
        }.toSet()
        if (declared.any { it in events || it == subscribe }) return PassResult(name, emptyList(),
            skipped = listOf("Project defines a competing native Forge event or subscriber annotation"))
        val getterConflicts = projectGetterConflicts(sources)
        val refused = mutableListOf<RuleRefusal>()
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val shadowed = packageNames.getValue(source.pkg) +
                unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
                unit.findAll(TypeParameter::class.java).map { it.nameAsString }
            val edits = mutableListOf<Edit>()
            for (field in unit.findAll(FieldAccessExpr::class.java)) {
                if (field.nameAsString !in movedFields) continue
                val eventRef = field.scope as? NameExpr ?: continue
                val method = field.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                val parent = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
                if (parent.parentNode.orElse(null) !== unit || method.parameters.size != 1 ||
                    field.findAncestor(TypeDeclaration::class.java).orElse(null) !== parent) continue
                if (generateSequence<Node>(field.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) continue
                val parameter = method.parameters.single()
                if (eventRef.nameAsString != parameter.nameAsString || parameter.isVarArgs ||
                    !parameter.type.isClassOrInterfaceType) continue
                if (method.annotations.none {
                    resolve(it.nameAsString, unit, shadowed, setOf(subscribe)) == subscribe
                }) continue
                if (method.findAll(VariableDeclarator::class.java).any { it.nameAsString == parameter.nameAsString } ||
                    method.findAll(Parameter::class.java).any { it !== parameter && it.nameAsString == parameter.nameAsString } ||
                    writtenParameter(method, parameter.nameAsString)) continue
                val type = parameter.type.asClassOrInterfaceType()
                if (type.typeArguments.isPresent) continue
                val fq = resolve(type.nameWithScope, unit, shadowed, events.keys) ?: continue
                val get = events.getValue(fq)[field.nameAsString] ?: continue
                // A Clone subclass provided by another mod can override either new getter.
                if (fq == cloneEvent && field.nameAsString in cloneNonVirtualReads) {
                    val line = field.begin.map { it.line }.orElse(0)
                    skipped += "Legacy Clone." + field.nameAsString + " at ${source.file}:$line requires a non-virtual field read; " +
                        "select ${ForgeTypedLegacyPlayerCloneRuntime.profile} with its verified runtime"
                    continue
                }
                // An externally defined subtype can return a different list from the target getter.
                if (fq == livingDropsEvent && field.nameAsString == "drops" && !isWrite(field)) {
                    val line = field.begin.map { it.line }.orElse(0)
                    skipped += "Legacy LivingDropsEvent.drops at ${source.file}:$line requires the original non-virtual list read; " +
                        "select ${ForgeTypedLegacyLivingDropsRuntime.profile} with its verified runtime"
                    continue
                }
                if (get.name in getterConflicts) {
                    skipped += "Project event subtype already defines ${get.name}(); kept original field access in ${source.file}"
                    continue
                }
                if (isWrite(field)) {
                    skipped += "Not a read of legacy Forge event field in ${source.file}:${field.begin.map { it.line }.orElse(0)}"
                    continue
                }
                val range = field.name.range.orElse(null) ?: continue
                val old = field.nameAsString
                val offset = source.exactOffset(range, old) ?: continue
                if (fq == joinEvent && old in joinFields) {
                    refused += RuleRefusal("forge189-entity-event-getter", source.file, range.begin.line,
                        "Legacy EntityJoinWorldEvent.$old is a non-virtual field read; " +
                            "target ${get.name}() may dispatch to an external subtype")
                    continue
                }
                edits += Edit(offset, Change(source.file, range.begin.line,
                    "Read exact Forge event parameter $fq through direct getter ()${get.descriptor}",
                    old, "${get.name}()", Confidence.HIGH, "forge189-entity-event-getter"))
            }
            if (write && edits.isNotEmpty()) {
                try {
                    var next = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        next = next.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.file, next)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.file}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped, refusals = refused)
    }

    private fun writtenParameter(method: MethodDeclaration, parameter: String): Boolean =
        method.findAll(NameExpr::class.java).any { it.nameAsString == parameter && isWrite(it) }

    private fun isWrite(node: Node): Boolean {
        var expr = node
        var parent = expr.parentNode.orElse(null)
        while (parent is EnclosedExpr) {
            expr = parent
            parent = expr.parentNode.orElse(null)
        }
        return (parent is AssignExpr && parent.target === expr) ||
            (parent is UnaryExpr && parent.operator in increments)
    }

    private fun projectGetterConflicts(sources: List<Source>): Set<String> {
        val locals = sources.flatMap { source ->
            source.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
                .map { source to it }
        }.groupBy { (source, type) ->
            listOf(source.pkg, type.nameAsString).filter { it.isNotEmpty() }.joinToString(".")
        }
        val symbols = events.keys + locals.keys
        fun inherited(source: Source, type: ClassOrInterfaceDeclaration,
                      seen: MutableSet<ClassOrInterfaceDeclaration>): Set<String> {
            if (!seen.add(type)) return emptySet()
            val names = type.extendedTypes.flatMap { edge ->
                val spelling = edge.nameWithScope
                val exact = resolve(spelling, source.unit, emptySet(), symbols)
                val samePackage = listOf(source.pkg, spelling).filter { it.isNotEmpty() }.joinToString(".")
                val fq = exact ?: samePackage.takeIf { it in locals }
                when {
                    fq == null -> emptyList()
                    fq in events -> events.getValue(fq).values.map { it.name }
                    else -> locals[fq].orEmpty().flatMap { (s, d) -> inherited(s, d, seen) }
                }
            }.toSet()
            seen.remove(type)
            return names
        }
        return sources.flatMap { source ->
            source.unit.findAll(ClassOrInterfaceDeclaration::class.java).flatMap { type ->
                val nativeNames = inherited(source, type, mutableSetOf())
                type.methods.filter { it.parameters.isEmpty() && it.nameAsString in nativeNames }
                    .map { it.nameAsString }
            }
        }.toSet()
    }

    private fun resolve(name: String, unit: CompilationUnit, shadowed: Set<String>, supported: Set<String>): String? {
        val first = name.substringBefore('.')
        if (first in shadowed) return null
        if (name in supported) return name
        val matching = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == first }
        if (matching.size != 1) return null
        val candidate = matching.single().nameAsString + name.removePrefix(first)
        return candidate.takeIf { it in supported }
    }

    private companion object {
        const val prefix = "net.minecraftforge.event.entity."
        const val cloneEvent = prefix + "player.PlayerEvent.Clone"
        const val livingDropsEvent = prefix + "living.LivingDropsEvent"
        val cloneNonVirtualReads = setOf("original", "entityPlayer")
        const val subscribe = "net.minecraftforge.fml.common.eventhandler.SubscribeEvent"
        val ignored = setOf(".git", ".gradle", "build")
        val increments = setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
        const val joinEvent = "net.minecraftforge.event.entity.EntityJoinWorldEvent"
        val joinFields = setOf("world", "entity")
        val entity = mapOf("entity" to Getter("getEntity", "Lnet/minecraft/entity/Entity;"))
        val living = entity + ("entityLiving" to Getter("getEntityLiving", "Lnet/minecraft/entity/EntityLivingBase;"))
        val playerField = Getter("getEntityPlayer", "Lnet/minecraft/entity/player/EntityPlayer;")
        val player = living + ("entityPlayer" to playerField)
        val drops = living + ("drops" to Getter("getDrops", "Ljava/util/List;"))
        val item = entity + ("entityItem" to Getter("getEntityItem", "Lnet/minecraft/entity/item/EntityItem;"))
        // Both old and target inheritance were checked for each listed receiver. No suffix/leaf heuristics.
        val events = mapOf(
            "EntityEvent" to entity,
            "EntityEvent.EntityConstructing" to entity,
            "EntityJoinWorldEvent" to (entity + ("world" to Getter("getWorld", "Lnet/minecraft/world/World;"))),
            "EntityTravelToDimensionEvent" to entity,
            "living.LivingEvent" to living,
            "living.LivingEvent.LivingUpdateEvent" to living,
            "living.LivingEvent.LivingJumpEvent" to living,
            "living.LivingAttackEvent" to living,
            "living.LivingHurtEvent" to living,
            "living.LivingDeathEvent" to living,
            "living.LivingSetAttackTargetEvent" to living,
            "living.LivingDropsEvent" to drops,
            "player.PlayerEvent" to player,
            "player.PlayerEvent.Clone" to (player + mapOf(
                "original" to Getter("getOriginal", "Lnet/minecraft/entity/player/EntityPlayer;"),
                "wasDeath" to Getter("isWasDeath", "Z")
            )),
            "player.PlayerDropsEvent" to (drops + ("entityPlayer" to playerField)),
            "player.ArrowLooseEvent" to player,
            "player.ArrowNockEvent" to player,
            "item.ItemEvent" to item,
            "item.ItemTossEvent" to (item + ("player" to Getter("getPlayer", "Lnet/minecraft/entity/player/EntityPlayer;")))
        ).mapKeys { prefix + it.key }
        val movedFields = events.values.flatMap { it.keys }.toSet()
    }
}
