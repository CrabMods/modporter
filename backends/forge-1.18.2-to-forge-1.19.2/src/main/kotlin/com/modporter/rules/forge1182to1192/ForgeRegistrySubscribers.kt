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
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.ThisExpr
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

/** Restores the old per-registry dispatch filter for observers that don't use the old event object. */
internal class ForgeRegistrySubscribers : Pass {
    private var output = ProjectCopy.PortOutput()

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput) = also { it.output = files }

    override val name = "Forge typed registry notification subscribers"
    override val order = 17
    private val old = "net.minecraftforge.event.RegistryEvent"
    private val next = "net.minecraftforge.registries.RegisterEvent"
    private val keys = "net.minecraftforge.registries.ForgeRegistries.Keys"
    // The historical registry payload, not the old registry field's spelling, selects the new key.
    // A concrete or raw MenuType does not describe the registry of all menu types.
    private val modBusObservers = mapOf(
        "SoundEvent" to ("net.minecraft.sounds.SoundEvent" to "SOUND_EVENTS"),
        "MenuType<?>" to ("net.minecraft.world.inventory.MenuType" to "MENU_TYPES"),
        "VillagerProfession" to ("net.minecraft.world.entity.npc.VillagerProfession" to "VILLAGER_PROFESSIONS"),
    )
    // These are notifications, not registry consumers. Match the target's
    // RegisterEvent key predicate without assuming reference identity.
    private val valueKeyObservers = mapOf(
        "Potion" to ("net.minecraft.world.item.alchemy.Potion" to "POTIONS"),
        "Attribute" to ("net.minecraft.world.entity.ai.attributes.Attribute" to "ATTRIBUTES"),
        "ParticleType<?>" to ("net.minecraft.core.particles.ParticleType" to "PARTICLE_TYPES"),
    )
    private val nativeTypes = mapOf(
        "RecipeSerializer<?>" to ("net.minecraft.world.item.crafting.RecipeSerializer" to "RECIPE_SERIALIZERS"),
        "Item" to ("net.minecraft.world.item.Item" to "ITEMS"),
        "Block" to ("net.minecraft.world.level.block.Block" to "BLOCKS"),
        "EntityType<?>" to ("net.minecraft.world.entity.EntityType" to "ENTITY_TYPES"),
        "BlockEntityType<?>" to ("net.minecraft.world.level.block.entity.BlockEntityType" to "BLOCK_ENTITY_TYPES"),
        "MobEffect" to ("net.minecraft.world.effect.MobEffect" to "MOB_EFFECTS"),
    )
    private class Refusal(val note: String? = null) : IllegalArgumentException(note)
    private fun requireShape(ok: Boolean) { if (!ok) throw Refusal() }
    private data class Edit(val start: Int, val end: Int, val value: String)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val ownerParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val sourceFiles = Files.walk(java).use { files ->
            files.filter { it.fileName.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .sorted().toList()
        }
        val callbackUses = mutableSetOf<String>()
        val nullCalls = mutableMapOf<String, MutableSet<String?>>()
        val observerOwners = lazy {
            sourceOwnersWithCallbackUses(project, java, null, callbackUses) { unit ->
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.arguments.singleOrNull()?.isNullLiteralExpr != true) continue
                    nullCalls.getOrPut(call.nameAsString.javaLookupKey()) { mutableSetOf() }.add(plainThisOwner(call))
                }
            }?.mapTo(mutableSetOf()) { it.javaLookupKey() }
        }
        val authoredOwner by lazy {
            sourceFiles.any { file ->
                val declarationSource = Files.readString(file)
                // A native-looking type name may also be written with a Java Unicode escape.
                if ("RegistryEvent" !in declarationSource && "\\u" !in declarationSource) return@any false
                val unit = ownerParser.parse(declarationSource).result.orElse(null) ?: return@any false
                unit.packageDeclaration.orElse(null)?.nameAsString == "net.minecraftforge.event" &&
                    unit.types.any { it.nameAsString == "RegistryEvent" }
            }
        }
        for (file in sourceFiles) {
            val text = Files.readString(file)
            if (old !in text || "RegistryEvent.Register" !in text) continue
            try {
                val (edits, receipts) = plan(text, file, parser, observerOwners, callbackUses, nullCalls)
                if (edits.isNotEmpty() && (authoredOwner || observerOwners.value?.contains(old) == true))
                    throw Refusal("authored source declares the historical Forge registry event owner")
                if (edits.isNotEmpty() && observerOwners.value?.contains(next) == true)
                    throw Refusal("authored source declares the target Forge registry event owner")
                if (edits.isNotEmpty() &&
                    observerOwners.value?.contains("net.minecraftforge.registries.ForgeRegistries") == true)
                    throw Refusal("authored source declares the Forge registry key owner")
                if (edits.isNotEmpty()) {
                    val owners = observerOwners.value ?: throw Refusal("registry subscription owner census unavailable")
                    if (listOf("net.minecraftforge.eventbus.api.SubscribeEvent", "net.minecraftforge.eventbus.api.Event",
                            "net.minecraftforge.eventbus.api.GenericEvent", "net.minecraftforge.eventbus.api.IGenericEvent",
                            "net.minecraftforge.fml.event.IModBusEvent").any { sourceOwnsQualifiedType(owners, it) })
                        throw Refusal("unproved stock registry subscription owner")
                }
                if (apply && edits.isNotEmpty()) output.writeString(file, edits.sortedByDescending(Edit::start).fold(text) {
                    source, edit -> source.replaceRange(edit.start, edit.end, edit.value)
                })
                changes.addAll(receipts)
            } catch (failure: Refusal) {
                skipped += "${project.relativize(file)}: ${failure.note ?: "unchanged unsupported Forge registry callback"}"
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }

    // RegisterEvent can be cancelable under the target EventBus transformer.
    // The key filter runs inside the method, after dispatch, so it cannot recover
    // a missed notification. Keep only an existing unconditional subscription.
    private fun requireDelivery(method: MethodDeclaration, name: String) {
        val annotation = method.annotations.singleOrNull() ?: throw Refusal()
        requireShape(annotation.nameAsString == name)
        val flag = (annotation as? NormalAnnotationExpr)?.pairs?.singleOrNull()
        if (flag == null || flag.nameAsString != "receiveCanceled" ||
            !flag.value.isBooleanLiteralExpr || flag.value.toString() != "true")
            throw Refusal("unverified canceled-event delivery for RegistryEvent.Register; subscribers unchanged")
    }

    // The notification-only pass must not claim registrations or rewrite registry fields.
    // Require a stock MOD-bus listener and an unambiguous generated key selector.
    private fun checkModBusObserver(
        unit: CompilationUnit, text: String, method: MethodDeclaration, payload: String, owners: Set<String>?
    ) {
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: throw Refusal()
        requireShape(owner.isTopLevelType && !owner.isInterface && method.isStatic &&
            owner.methods.count { it.nameAsString.javaLookupKey() == method.nameAsString.javaLookupKey() } == 1)
        val subscriber = owner.annotations.singleOrNull { it.nameAsString == "Mod.EventBusSubscriber" }
            as? NormalAnnotationExpr ?: throw Refusal()
        val bus = subscriber.pairs.singleOrNull { it.nameAsString == "bus" }
        requireShape(bus?.value?.toString() == "Mod.EventBusSubscriber.Bus.MOD")
        val mod = "net.minecraftforge.fml.common.Mod"
        val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
        if (owners == null || listOf(old, next, keys, payload, mod, subscribe).any { sourceOwnsQualifiedType(owners, it) } ||
            nativeTypes.values.any { sourceOwnsQualifiedType(owners, it.first) } ||
            !unambiguousRoot(unit, text, owners, "net", true) || !unambiguousRoot(unit, text, owners, "Mod", false))
            throw Refusal("unproved stock registry notification owner: $payload")
        val declared = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString.javaLookupKey() }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString.javaLookupKey() }
        for (qualified in listOf(old, payload, mod, subscribe)) {
            val name = qualified.substringAfterLast('.')
            if (qualified == subscribe && method.annotations.singleOrNull()?.nameAsString == subscribe) {
                requireShape(unit.imports.none { it.isAsterisk || it.name.identifier.javaLookupKey() == name })
            } else {
                val imported = unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == name }
                requireShape(imported != null && !imported.isStatic && !imported.isAsterisk && imported.nameAsString == qualified)
            }
            requireShape(name !in declared)
        }
        // Dropping the old import must not strand an otherwise equivalent spelling.
        requireShape(unit.findAll(SimpleName::class.java).none {
            it.identifier != "RegistryEvent" && it.identifier.javaLookupKey() == "RegistryEvent"
        })
        val event = method.parameters.single().nameAsString.javaLookupKey()
        val registryAccess = setOf(event, "ForgeRegistries", "getForgeRegistry", "getRegistry", "register", "registerAll") +
            unit.imports.filter { it.isStatic && it.nameAsString.javaLookupKey().startsWith("net.minecraftforge.registries.") }
                .map { it.name.identifier.javaLookupKey() }
        requireShape(method.body.orElseThrow().findAll(SimpleName::class.java).none {
            it.identifier.javaLookupKey() in registryAccess
        })
    }

    // Only an unqualified this in a class without inherited lookup lets us
    // discard a call on a differently named receiver. Null means unknown.
    private fun plainThisOwner(call: MethodCallExpr): String? {
        val receiver = call.scope.orElse(null) as? ThisExpr ?: return null
        if (receiver.typeName.isPresent || hasUnprovedInheritedQualifier(call)) return null
        var node: Node? = call.parentNode.orElse(null)
        while (node != null && node !is TypeDeclaration<*>) node = node.parentNode.orElse(null)
        return (node as? TypeDeclaration<*>)?.nameAsString?.javaLookupKey()
    }

    private fun plan(
        text: String, file: Path, parser: JavaParser, observerOwners: Lazy<Set<String>?>,
        callbackUses: Set<String>, nullCalls: Map<String, Set<String?>>
    ): Pair<List<Edit>, List<Change>> {
        requireShape(!Regex("\\r(?!\\n)").containsMatchIn(text))
        val parsed = parser.parse(text)
        requireShape(parsed.isSuccessful)
        val unit = parsed.result.orElseThrow()
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
        val oldImport = imports["RegistryEvent"]?.singleOrNull()?.takeIf { it.nameAsString == old }
            ?: return emptyList<Edit>() to emptyList()
        val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        fun importsNative(simple: String, qualified: String) =
            simple !in typeNames && imports[simple]?.singleOrNull()?.nameAsString == qualified
        val methods = unit.findAll(MethodDeclaration::class.java)
        val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
        val importedListener = importsNative("SubscribeEvent", subscribe)
        if (importedListener) requireShape(
            unit.imports.count { it.name.identifier.javaLookupKey() == "SubscribeEvent" } == 1 &&
                typeNames.none { it.javaLookupKey() == "SubscribeEvent" })
        // The qualified form is only a single annotation on a stock sound notification.
        // It still goes through the MOD bus, namespace and source-owner checks.
        val qualifiedListener = if (importedListener) null else methods.singleOrNull { method ->
            method.annotations.any { it.name.identifier.javaLookupKey() == "SubscribeEvent" }
        }?.takeIf { method ->
            method.annotations.singleOrNull()?.nameAsString == subscribe
        }
        requireShape("RegistryEvent" !in typeNames && "net" !in typeNames &&
            (importedListener || qualifiedListener != null) &&
            unit.findAll(VariableDeclarator::class.java).none { it.nameAsString == "net" } &&
            unit.findAll(Parameter::class.java).none { it.nameAsString == "net" })

        fun lineStart(p: Position): Int {
            var start = 0
            repeat(p.line - 1) { start = text.indexOf('\n', start) + 1 }
            return start
        }
        fun offset(p: Position) = lineStart(p) + p.column - 1
        fun edit(node: Node, value: String): Edit {
            val range = node.range.orElseThrow()
            val start = offset(range.begin)
            val end = offset(range.end) + 1
            val before = text.substring(start, end)
            requireShape("/*" !in before && "//" !in before)
            return Edit(start, end, value)
        }
        val modifications = mutableListOf(edit(oldImport, ""))
        val changes = mutableListOf<Change>()
        for (method in methods) {
            val param = method.parameters.singleOrNull() ?: continue
            val type = param.type as? ClassOrInterfaceType ?: continue
            if (type.nameWithScope != "RegistryEvent.Register") continue
            val event = param.nameAsString
            val getRegistryType = type.typeArguments.orElse(null)?.singleOrNull()?.asString() ?: throw Refusal()
            // The separate atomic loot codec pass owns this removed registry shape.
            if (getRegistryType == "GlobalLootModifierSerializer<?>") continue
            val valueKeyObserver = valueKeyObservers[getRegistryType]
            val observer = valueKeyObserver ?: modBusObservers[getRegistryType]
            val (qualified, key) = observer ?: nativeTypes[getRegistryType] ?: throw Refusal()
            requireShape(importsNative(qualified.substringAfterLast('.'), qualified))
            requireShape(method.isPublic && !method.isSynchronized && method.type.isVoidType && !param.isVarArgs)
            if (importedListener) requireShape(method.annotations.any { it.nameAsString == "SubscribeEvent" })
            else requireShape(method === qualifiedListener && getRegistryType == "SoundEvent" && observer != null)
            if (hasUnprovedInheritedQualifier(method))
                throw Refusal("unproved inherited namespace for generated Forge registry selector")
            requireDelivery(method, if (importedListener) "SubscribeEvent" else subscribe)
            val body = method.body.orElse(null) ?: throw Refusal()
            requireShape(body.findAll(NameExpr::class.java).none { it.nameAsString == event })
            if (observer != null) checkModBusObserver(unit, text, method, qualified, observerOwners.value)
            else {
                val owners = observerOwners.value ?: throw Refusal("registry subscription owner census unavailable")
                if (sourceOwnsQualifiedType(owners, qualified) || !unambiguousRoot(unit, text, owners, "net", true))
                    throw Refusal("unproved registry subscription payload or generated selector")
            }
            // A separate addGenericListener still needs a GenericEvent parameter.
            // The generated key test inside the method cannot repair its caller.
            if (method.nameAsString.javaLookupKey() in callbackUses)
                throw Refusal("additional callback use is not proved safe for RegistryEvent.Register; subscribers unchanged")
            // Register<T> used to be a GenericEvent<T>. The new event is
            // not. A null argument may therefore lose its most specific
            // overload before the guard inside the new method can even run.
            val name = method.nameAsString.javaLookupKey()
            val callers = nullCalls[name]
            if (observer == null && callers != null) {
                val owner = method.parentNode.orElse(null) as? TypeDeclaration<*> ?: throw Refusal()
                if ((null in callers || owner.nameAsString.javaLookupKey() in callers) && methods.any { other ->
                        other !== method && other.parentNode.orElse(null) === owner &&
                            other.nameAsString.javaLookupKey() == name &&
                            other.parameters.singleOrNull()?.let { it.isVarArgs || !it.type.isPrimitiveType } == true
                    })
                    throw Refusal("unproved overload selection for a direct null registry call; subscribers unchanged")
            }
            val opening = body.begin.orElseThrow()
            val at = offset(opening) + 1
            requireShape(text.getOrNull(at - 1) == '{')
            val first = body.statements.firstOrNull()?.begin?.orElse(null)
            val separator = if (first != null && first.line > opening.line) {
                val lineIndent = text.substring(lineStart(first), offset(first))
                requireShape(lineIndent.all { it == ' ' || it == '\t' })
                (if ("\r\n" in text) "\r\n" else "\n") + lineIndent
            } else " "
            modifications += edit(type, next)
            // Forge supplies a real event; a direct Java null must still reach the event-unused old body.
            val otherRegistry = if (valueKeyObserver == null) "$event.getRegistryKey() != $keys.$key"
                else "!$event.getRegistryKey().equals($keys.$key)"
            modifications += Edit(at, at, "${separator}if ($event != null && $otherRegistry) return;")
            changes += Change(file, type.begin.orElseThrow().line, "Keep registry-specific dispatch before the old body",
                type.asString(), "$next with $key filter", Confidence.MEDIUM, "forge-filtered-registry-subscriber")
        }
        if (changes.isEmpty()) {
            requireShape(importedListener)
            return emptyList<Edit>() to emptyList()
        }
        requireShape(unit.findAll(SimpleName::class.java).filter { it.identifier == "RegistryEvent" }.all { token ->
            val pos = offset(token.begin.orElseThrow())
            modifications.any { pos in it.start until it.end }
        })
        return modifications to changes
    }
}
