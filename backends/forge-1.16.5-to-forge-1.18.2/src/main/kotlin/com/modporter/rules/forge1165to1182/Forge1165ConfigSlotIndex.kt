package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/**
 * The registry lookup is a consumer, not a namespace alias. Resolve every piece
 * of the source graph in the SAME javac context on each physical side. Mapping
 * the manager on its own would silently change the first usable key when the
 * source and target digit alphabets differ.
 */
internal object Forge1165ConfigSlotIndex {
    const val profile = "forge-native-java-config-slot-index-v1"

    // Genuine patched .31 physical class overlays (official member names), not
    // the joined SDK. The datafixer, NightConfig and Dist APIs are versioned.
    val archives = listOf(
        "d1452e1966df694a645a7d32fe0f18f99c16a7972193d40c667c8c928ba41d66", // client-classes.jar
        "d6a92c2089d27391ae059e56906f178064246955baef4becdd90a169d9196ca2", // server-named.jar
        "eb9a1d21baa1c1e97813be474d66f27e1da908c177e8aeb831290a357fe35bba", // forge-1.18.2-40.3.0_mapped_official_1.18.2.jar
        "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7", // jsr305-3.0.2.jar
        "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480", // guava-21.0.jar
        "8ac96fc686512d777fca85e144f196cd7cfe0c0aec23127229497d1a38ff651c", // commons-lang3-3.5.jar
        "14e9554e9c48abfe7449e4451e597bfc0d85074fc6c80a377488c067c313fd7c", // core-3.6.3.jar
        "58fcc65cf4bde25a70073e574a15cff790df176920dd219291d5649f24417316", // datafixerupper-4.0.26.jar
        "46d9d0b4a42ab220a2baa25807bc7a076c2cb51594fa6c013c595f43b92956b3", // mergetool-1.0.9-api.jar
        "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9", // guava-31.0.1-jre.jar
        "d919d904486c037f8d193412da0c92e22a9fa24230b9d67a57855c5c31c7e94e", // commons-lang3-3.12.0.jar
        "1bc71c67b54ba9c8e5030b3ddaef7dee16ae43fee6850368f76b0cffef819700", // core-3.6.4.jar
        "fef342ed9e0bc30de8bd900559e719eac3585ee10c2961a4ebf19fc49a83054f", // datafixerupper-4.1.27.jar
        "a98901a786a5cf7bba1645aeca51f4ae6cc05525332178baeba72babcd76e499", // mergetool-1.1.3-api.jar
        "153b749d275030f791f6293120f58c7ac24daf58f216cb31a4a52da335600b69", // fmlcore-1.18.2-40.3.0.jar
    ).map { setOf(it) }

    private const val config = "net.minecraftforge.common.ForgeConfigSpec"
    private const val oldId = "net.minecraft.util.ResourceLocation"
    private const val newId = "net.minecraft.resources.ResourceLocation"
    private const val oldStack = "net.minecraft.item.ItemStack"
    private const val newStack = "net.minecraft.world.item.ItemStack"
    private const val oldEntity = "net.minecraft.entity.Entity"
    private const val newEntity = "net.minecraft.world.entity.Entity"

    private data class Binding(val output: Map<Path, String>, val roles: Map<Path, List<String>>,
                               val pickaxes: Set<String> = emptySet(),
                               val clientOverride: Pair<Path, IntRange>? = null)
    fun plan(java: Path, sources: Map<Path, String>, paths: List<Path>, loadout: Boolean = false,
             playerModel: Boolean = false, providerView: Boolean = false,
             equippedState: Boolean = false, descriptor: Forge1165ConfigPackage? = null,
             marker: Path? = null, producer: Forge1165AnnotationOwner? = null,
             registryId: String? = null, waterAttachment: Boolean = false,
             toolKeys: MutableSet<String>? = null, armor: Boolean = false,
             energy: Boolean = false, inventory: Boolean = false,
             features: Boolean = false, biomes: Boolean = false): Map<Path, String> {
        require(!biomes || features && sources.size in 7..80)
        require(!features || !inventory && !energy && !armor && !waterAttachment && !loadout && !playerModel &&
            producer != null && registryId != null && descriptor == null && sources.size in 5..80)
        require(!inventory || !energy && registryId != null && !armor && !waterAttachment && sources.size == 3)
        require(!energy || registryId != null && !armor && !waterAttachment && sources.size in 4..5)
        require(!armor || registryId != null && !waterAttachment && sources.size == 3)
        require((toolKeys != null) == (biomes || waterAttachment && registryId != null))
        require(toolKeys == null || toolKeys.isEmpty())
        require(!waterAttachment || descriptor == null && !loadout && !playerModel)
        require(producer == null || descriptor != null || registryId != null)
        require(registryId == null || producer != null && descriptor == null && !loadout && !playerModel)
        val complete = descriptor != null || registryId != null || waterAttachment || features
        require(descriptor == null || equippedState && marker != null)
        require((!providerView || playerModel) && (!equippedState || providerView))
        val bus = if (complete) 3 else if (playerModel) Forge1165PlayerStateBindings.archiveSuffix.size else 0
        require(paths.size == archives.size + bus && sources.size in (if (playerModel || complete) 1 else 4)..80)
        val old = listOf(paths[3]) + paths.subList(4, 9) + (if (playerModel || complete) listOf(paths[15]) else emptyList())
        val next = listOf(paths[2], paths[3]) + paths.subList(9, 15) + (if (complete) paths.subList(16, 18)
            else if (playerModel) listOf(paths[16]) else emptyList())
        val client = bind(java, sources, listOf(paths[0]) + old, true, loadout, playerModel, providerView, equippedState, descriptor, marker, producer, registryId, waterAttachment, armor, energy, inventory, features, biomes)
        if (client != null) {
            require((client.clientOverride != null) == armor)
            val server = bind(java, sources, listOf(paths[1]) + old, true, loadout, playerModel, providerView,
                equippedState, descriptor, marker, producer, registryId, waterAttachment, armor, energy, inventory, features, biomes, client.clientOverride)
            require(client.copy(clientOverride = null) == server) {
                "Client/server config index bindings disagree"
            }
        }
        if (descriptor != null) require(descriptor.original == (client != null)) {
            "Java roles and pack metadata must start in the same generation"
        }
        val generated = client?.output ?: sources
        val target = requireNotNull(bind(java, generated, next, false, loadout, playerModel, providerView, equippedState, descriptor, marker, producer, registryId, waterAttachment, armor, energy, inventory, features, biomes))
        require(target.output == generated && (client == null ||
            client.roles == target.roles && client.pickaxes == target.pickaxes)) {
            "Target does not preserve the complete typed configuration index contract"
        }
        toolKeys?.addAll(target.pickaxes)
        return generated
    }

    private fun bind(java: Path, sources: Map<Path, String>, cp: List<Path>, old: Boolean, loadout: Boolean,
                     playerModel: Boolean, providerView: Boolean, equippedState: Boolean,
                     descriptor: Forge1165ConfigPackage?, marker: Path?, producer: Forge1165AnnotationOwner?,
                     registryId: String?, waterAttachment: Boolean, armor: Boolean, energy: Boolean, inventory: Boolean,
                     features: Boolean, biomes: Boolean, clientOverride: Pair<Path, IntRange>? = null): Binding? {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, cp)
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val lookup = sources.keys.associateBy { it.toUri() }
            fun file(unit: CompilationUnitTree) = lookup.getValue(unit.sourceFile.toUri())
            val input = sources.map { (p, body) ->
                require("\\u" !in body)
                // On the legacy server only, the native interface has no name getter.
                // Recheck the complete source, masking just the SOURCE-retained
                // annotation previously proved on that getter by client javac.
                val text = if (clientOverride?.first == p) {
                    val span = clientOverride.second
                    require(armor && old && body.substring(span) == "@Override")
                    body.replaceRange(span, " ".repeat(span.count()))
                } else body
                object : SimpleJavaFileObject(p.toUri(), JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignoreEncodingErrors: Boolean) = text
                }
            }
            val args = listOf("-proc:none", "-implicit:none", "--release", if (old) "8" else "17")
            val files = if (old && producer != null) producer.compiler(fm) else fm
            val task = compiler.getTask(null, files, diagnostics, args, null, input) as JavacTask
            val units = task.parse().toList()
            require(units.size == sources.size && units.map { file(it) }.toSet() == sources.keys)
            val imports = units.associateWith { u ->
                u.imports.map { i -> require(!i.isStatic); i.qualifiedIdentifier.toString() }.toSet().also {
                    require(it.size == u.imports.size && it.none { key -> key.endsWith(".*") })
                }
            }
            if (old && imports.values.any { names ->
                    features && Forge1165ConfiguredFeatures.api in names ||
                        armor && Forge1165ArmorMaterials.api in names ||
                        waterAttachment && Forge1165WaterAttachment.targetInterface in names ||
                        registryId != null && Forge1165DeferredSound.sound in names ||
                        newStack in names || providerView && Forge1165CapabilityViews.newDirection in names ||
                        playerModel && names.any { it in Forge1165PlayerStateBindings.aliases.values }
                }) return null
            task.analyze()
            require(diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) {
                if (features) "All configured feature roles must bind on one physical API"
                else if (inventory) "The complete inventory graph must bind against one physical API"
                else if (energy) "The complete energy storage graph must bind against one physical API"
                else if (armor) "The complete armor material set must bind against one physical API"
                else if (waterAttachment) "The complete attachment set must bind against one physical block API"
                else if (registryId != null) "The complete registrar set must bind against one physical sound API"
                else "The entire configuration producer and index must bind against one physical API"
            }
            val trees = Trees.instance(task)
            val types = units.associateWith { u ->
                val c = u.typeDecls.single() as ClassTree
                val pkg = requireNotNull(u.packageName).toString()
                require((playerModel || (c.kind == Tree.Kind.CLASS || energy && c.kind == Tree.Kind.INTERFACE) &&
                    (c.modifiers.annotations.isEmpty() || biomes && c.modifiers.annotations.size == 1 &&
                        Forge1165BiomeFeatures.event in imports.getValue(u))) &&
                    u.packageAnnotations.isEmpty() && pkg.substringBefore('.') !in forbidden &&
                    file(u) == java.resolve(pkg.replace('.', '/')).resolve(c.simpleName.toString() + ".java"))
                trees.getElement(TreePath(TreePath(u), c)) as TypeElement
            }
            require(types.values.toSet().size == units.size)
            if (features) {
                val graph = Forge1165ConfiguredFeatures(task, trees, old, requireNotNull(producer),
                    requireNotNull(registryId))
                val plans = graph.bind(types, sources, ::file, biomes)
                require(plans.keys == sources.keys && diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR })
                return Binding(plans.mapValues { it.value.first }, plans.mapValues { it.value.second }, graph.pickaxes)
            }
            if (energy || inventory) {
                val plans = Forge1165EnergyCells(task, trees, old, requireNotNull(producer),
                    requireNotNull(registryId), inventory).bind(types, sources, ::file)
                require(plans.keys == sources.keys && diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR })
                return Binding(plans.mapValues { it.value.first }, plans.mapValues { it.value.second })
            }
            if (armor) {
                val plans = Forge1165ArmorMaterials(task, trees, old, requireNotNull(producer),
                    requireNotNull(registryId), clientOverride != null).bind(types, sources, ::file)
                require(diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR })
                return Binding(plans.outputs, plans.roles, clientOverride = plans.clientOverride)
            }
            if (waterAttachment && registryId != null) {
                require(units.size == 2) { "One block registrar and one complete attachment type are required" }
                val registryUnit = units.single { "net.minecraftforge.registries.DeferredRegister" in imports.getValue(it) }
                val attachmentUnit = units.single { it !== registryUnit }
                val local = types.getValue(attachmentUnit)
                val attachment = Forge1165WaterAttachment(task, trees, old, attachmentUnit, local)
                val registrar = Forge1165DeferredRegistrar(task, trees, old, registryUnit, types.getValue(registryUnit),
                    requireNotNull(producer), registryId, mutableSetOf(), local)
                val a = file(attachmentUnit)
                val b = file(registryUnit)
                val plans = mapOf(a to attachment.bind(sources.getValue(a)), b to registrar.bind(sources.getValue(b)))
                require(plans.keys == sources.keys && diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR })
                return Binding(plans.mapValues { it.value.first }, plans.mapValues { it.value.second }, registrar.pickaxes)
            }
            if (registryId != null || waterAttachment) {
                val keys = mutableSetOf<String>()
                val result = units.associate { u ->
                    val key = file(u)
                    val source = sources.getValue(key)
                    key to if (waterAttachment) {
                        Forge1165WaterAttachment(task, trees, old, u, types.getValue(u)).bind(source)
                    } else {
                        Forge1165DeferredRegistrar(task, trees, old, u, types.getValue(u),
                            requireNotNull(producer), requireNotNull(registryId), keys).bind(source)
                    }
                }
                require(result.keys == sources.keys && diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR })
                return Binding(result.mapValues { it.value.first }, result.mapValues { it.value.second })
            }
            val id = if (old) oldId else newId
            val stack = if (old) oldStack else newStack
            val entity = if (old) oldEntity else newEntity
            fun simple(entry: CompilationUnitTree) {
                val c = entry.typeDecls.single() as ClassTree
                require(c.kind == Tree.Kind.CLASS && c.modifiers.annotations.isEmpty())
            }
            val subscriber = if (producer != null) units.single {
                Forge1165BreakSpeed.subscribe in imports.getValue(it)
            } else null
            val levels = if (equippedState) units.filter { unit ->
                val helper = if (old) Forge1165EquippedState.oldHelper else Forge1165EquippedState.newHelper
                unit !== subscriber && helper in imports.getValue(unit) && stack in imports.getValue(unit)
            } else emptyList()
            require(!equippedState || levels.isNotEmpty()) { "A typed equipped level reader must be present" }

            fun playerTypes(entries: List<CompilationUnitTree>, sink: MutableMap<Path, String>,
                            proofs: MutableMap<Path, List<String>>, definitions: Forge1165ConfigSlotDefinitions? = null) {
                require(levels.all { it in entries && definitions != null })
                val passive = entries.filter { entry ->
                    val c = entry.typeDecls.single() as ClassTree
                    c.kind == Tree.Kind.CLASS && c.extendsClause == null && c.implementsClause.isEmpty()
                }
                require(passive.size <= 1)
                for (entry in passive) {
                    simple(entry)
                    val type = types.getValue(entry)
                    require(imports.getValue(entry).isEmpty())
                    leaf(entry, type, trees)
                    proofs[file(entry)] = listOf("boolean-leaf:" + type.qualifiedName)
                }
                val views = if (providerView) entries.filter {
                    Forge1165CapabilityViews.provider in imports.getValue(it)
                } else emptyList()
                if (providerView && !equippedState) require(views.isNotEmpty()) { "No typed provider in the current graph" }
                for (unit in views) {
                    val key = file(unit)
                    val shell = Forge1165CapabilityViews(task, trees, unit, types.getValue(unit), old)
                    val (text, tags) = shell.bind(sources.getValue(key))
                    proofs[key] = tags
                    sink[key] = text
                }
                val models = entries.filter { it !in passive && it !in views }
                require(levels.all { it in models })
                if (providerView && models.isEmpty()) {
                    require(passive.isEmpty())
                    return
                }
                val player = if (old) Forge1165ConfigSlotLoadout.oldPlayer else Forge1165ConfigSlotLoadout.newPlayer
                require(models.any { player in imports.getValue(it) })
                val all = models.map { types.getValue(it) }.toSet()
                for (unit in models) {
                    val key = file(unit)
                    val model = Forge1165PlayerStateBindings(task, trees, unit, types.getValue(unit), all, old,
                        if (unit in levels) requireNotNull(definitions) else null)
                    val (text, tags) = model.bind(sources.getValue(key))
                    proofs[key] = tags
                    sink[key] = text
                }
            }
            if (playerModel && imports.values.none { stack in it }) {
                val all = sources.toMutableMap()
                val seen = mutableMapOf<Path, List<String>>()
                playerTypes(units, all, seen)
                require(seen.keys == sources.keys && diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR })
                return Binding(all, seen)
            }
            val hook = if (descriptor != null) units.single {
                it !== subscriber && Forge1165StatePackage.annotation in imports.getValue(it)
            } else null
            val consumer = if (loadout) {
                val player = if (old) Forge1165ConfigSlotLoadout.oldPlayer else Forge1165ConfigSlotLoadout.newPlayer
                val readers = units.filter { it !== subscriber && it !in levels && player in imports.getValue(it) && stack in imports.getValue(it) }
                if (equippedState && readers.isEmpty()) null else readers.single()
            } else null
            val manager = units.single { it !== subscriber && it !== consumer && it !in levels && stack in imports.getValue(it) }
            val definitions = units.single { config in imports.getValue(it) }
            require(manager != definitions && id !in imports.getValue(definitions))
            val configOwner = types.getValue(definitions)
            val index = types.getValue(manager)
            val required = setOf(id, stack, entity, "java.util.HashMap", "java.util.Map", "javax.annotation.Nullable")
            val expected = if (index.enclosingElement == configOwner.enclosingElement) required
                           else required + configOwner.qualifiedName.toString()
            require(imports.getValue(manager) == expected)
            val cohort = units.filter { it != manager && id in imports.getValue(it) }
            require(cohort.isNotEmpty() && cohort.all { types.getValue(it).enclosingElement == index.enclosingElement })
            val extra = units.filter { it !== subscriber && it !== hook && it !== consumer && it !== definitions && it !== manager && it !in cohort }
            if (playerModel) {
                units.filter { it !in extra && it !== hook && it !== subscriber }.forEach { simple(it) }
            } else require(extra.size <= 1)
            val records = Forge1165SlotRecordsBindings.bindAnalyzed(java, sources, cohort, task, trees, old)
            val out = sources.toMutableMap()
            val roles = records.roles.toMutableMap()
            out.putAll(records.output)
            val declarationPath = file(definitions)
            val text = sources.getValue(declarationPath)
            val declarations = Forge1165ConfigSlotDefinitions(task, trees, old, definitions, configOwner, loadout)
            val stock = declarations.bind(text, producer != null)
            roles[declarationPath] = listOf(requireNotNull(stock.role)) + declarations.roles
            val edits = stock.edits.sortedByDescending { it.start }
            require(edits.zipWithNext().all { (a, b) -> b.end <= a.start })
            out[declarationPath] = edits.fold(text) { body, e -> body.replaceRange(e.start, e.end, e.replacement) }

            if (playerModel) playerTypes(extra, out, roles, declarations) else for (u in extra) {
                require(imports.getValue(u).isEmpty())
                val c = types.getValue(u)
                leaf(u, c, trees)
                roles[file(u)] = listOf("boolean-leaf:" + c.qualifiedName)
            }

            val reader = Forge1165ConfigSlotLookups(task, trees, manager, index, cohort.map { types.getValue(it) }.toSet(),
                declarations, id, stack, entity)
            roles[file(manager)] = reader.bind()
            val changed = mapOf(oldId to newId, oldStack to newStack, oldEntity to newEntity)
            val path = file(manager)
            val code = sources.getValue(path)
            var result = code
            if (old) for (imp in manager.imports.asReversed()) {
                val name = imp.qualifiedIdentifier
                val replacement = changed[name.toString()] ?: continue
                val start = trees.sourcePositions.getStartPosition(manager, name).toInt()
                val end = trees.sourcePositions.getEndPosition(manager, name).toInt()
                require(code.substring(start, end) == name.toString())
                result = result.replaceRange(start, end, replacement)
            }
            out[path] = result
            if (consumer != null) {
                require(consumer !== manager && consumer !== definitions && consumer !in cohort)
                val load = Forge1165ConfigSlotLoadout(task, trees, consumer, types.getValue(consumer), index,
                    cohort.map { types.getValue(it) }.toSet(), declarations, old)
                val source = file(consumer)
                val (generated, reads) = load.bind(sources.getValue(source))
                roles[source] = reads
                out[source] = generated
            }
            if (subscriber != null) {
                val speed = Forge1165BreakSpeed(task, trees, subscriber, types.getValue(subscriber),
                    declarations, types.getValue(requireNotNull(consumer)), requireNotNull(producer),
                    requireNotNull(descriptor).owner, old)
                val key = file(subscriber)
                val (generated, contracts) = speed.bind(sources.getValue(key))
                declarations.finishSubscriber()
                out[key] = generated
                require(roles.put(key, contracts) == null)
            }
            if (hook != null) {
                val plain = extra.singleOrNull {
                    val c = it.typeDecls.single() as ClassTree
                    c.kind == Tree.Kind.CLASS && c.extendsClause == null && c.implementsClause.isEmpty()
                }
                val bound = Forge1165StatePackage(task, trees, old, hook, types.getValue(hook), configOwner,
                    index, plain?.let { types.getValue(it) })
                val key = file(hook)
                val (rendered, contracts) = bound.bind(requireNotNull(marker), key, sources.getValue(key),
                    requireNotNull(descriptor).owner, units, definitions, requireNotNull(stock.role))
                out[key] = rendered
                require(roles.put(key, contracts) == null)
            }
            require(roles.keys == sources.keys && diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR })
            return Binding(out, roles)
        }
    }

    // Optional passive flags can accompany a closed source root. No method,
    // initializer block, callback, path or owner name is inferred from the mod.
    private fun leaf(u: CompilationUnitTree, type: TypeElement, trees: Trees) {
        val c = u.typeDecls.single() as ClassTree
        require(c.typeParameters.isEmpty() && c.implementsClause.isEmpty() && c.extendsClause == null &&
            type.modifiers.all { it == Modifier.PUBLIC || it == Modifier.FINAL } && c.members.size > 1)
        for (n in c.members) when (n) {
            is VariableTree -> require(n.type.toString() == "boolean" && (n.initializer as? LiteralTree)?.value is Boolean &&
                n.modifiers.annotations.isEmpty() && n.modifiers.flags == setOf(Modifier.PUBLIC, Modifier.STATIC))
            is MethodTree -> require(n.returnType == null && trees.sourcePositions.getEndPosition(u, n) == -1L)
            else -> error("Unclassified configuration companion")
        }
    }

    private val forbidden = setOf("java", "javax", "net", "sun", "jdk", "org.w3c", "org.xml")
}
