package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

/** Restores the old native difficulty contract only when the shared runtime is a proven dependency. */
internal class ForgeBlockPosNativeDifficultyPass(private val sharedRuntime: PinnedPortCandidate?, private val typedRuntimeInputs: Path? = null,
    private val typedCapability: ForgeTypedLegacyNbtRuntime.Capability? =
        if (typedRuntimeInputs == null) null else if (sharedRuntime?.entry?.coordinate == Forge189LegacyRuntimePin.hurtCoordinate)
            ForgeTypedLegacyNbtRuntime.Capability.HURT else ForgeTypedLegacyNbtRuntime.Capability.NBT) : Pass {
    private val profile = sharedRuntime?.entry?.coordinate?.let(Forge189LegacyRuntimePin::profileFor)
    private val optRule = typedCapability?.selector ?: ForgeTypedLegacyNbtRuntime.profile
    override val name = if (typedCapability == ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENTS)
        "Forge native non-virtual event slots (shared 2.0.0)"
        else if (typedCapability == ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENT_STACK)
            "Forge native event slots and raw ItemStack comparison (shared 2.1.0)"
        else if (typedCapability == ForgeTypedLegacyNbtRuntime.Capability.STACK_ITEM_TAG_COMPARISON) "Forge shared legacy raw ItemStack item/tag comparison"
        else if (typedCapability in setOf(ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY, ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY_ON_V115)) "Forge shared legacy stack tag equality"
        else if (typedCapability in setOf(ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL, ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL_ON_V115)) "Forge shared legacy enchantment level"
        else if (typedCapability == ForgeTypedLegacyNbtRuntime.Capability.LIVING_DROPS) "Forge shared legacy living drops list"
        else if (typedCapability in setOf(ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK, ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK_ON_V112)) "Forge shared legacy living attack slots"
        else if (typedCapability in setOf(ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE, ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V111, ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V112)) "Forge shared legacy player clone slots"
        else if (typedCapability == ForgeTypedLegacyNbtRuntime.Capability.PLAYER_EVENT) "Forge shared legacy player event slot"
        else if (typedCapability == ForgeTypedLegacyNbtRuntime.Capability.ENTITY_EVENT) "Forge shared legacy entity event slots"
        else if (typedCapability in setOf(ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT, ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT_ON_V18)) "Forge shared legacy world event slot"
        else if (typedCapability in setOf(ForgeTypedLegacyNbtRuntime.Capability.HURT, ForgeTypedLegacyNbtRuntime.Capability.HURT_ON_V18)) "Forge shared legacy hurt amount slot"
        else if (typedRuntimeInputs != null) "Forge shared legacy virtual NBT comparison"
        else if (profile?.ranged == true) "Forge shared native legacy runtime compatibility"
        else "Forge shared native world difficulty compatibility"
    override val order = 2
    override val registeredRuleIds = if (typedRuntimeInputs == null) emptySet() else setOf(optRule)
    override fun analyze(projectDir: Path): PassResult = process(projectDir, false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit,
                              val preimage: Forge189SourcePreimage.Snapshot? = null) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class TypeScope(val source: Source, val type: ClassOrInterfaceDeclaration)
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            if (typedRuntimeInputs != null) ForgeTypedLegacyNbtRuntime.requirePhysicalTopology(project)
            Files.walk(project).use { stream ->
                stream.filter { path ->
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && path.fileName.toString().endsWith(".java") &&
                        project.relativize(path).none { it.toString() in ignored }
                }.sorted().forEach { path ->
                    val preimage = if (profile?.blockRead == true || typedRuntimeInputs != null) Forge189SourcePreimage.capture(path) else null
                    val text = preimage?.text ?: Files.readString(path)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(path, text, unit, preimage)
                    else skipped += "Unparsed Java prevents safe BlockPos difficulty owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val cohort = linkedMapOf<Source, MutableList<Edit>>()
        val nbtPlan = if(typedRuntimeInputs == null) null else try {
            if (typedCapability == ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_HURT)
                Forge189LegacyRuntimePin.verifyMixedNbt(requireNotNull(sharedRuntime))
            val cap=requireNotNull(typedCapability)
            val runtime=requireNotNull(sharedRuntime)
            if (cap == ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V111) Forge189LegacyRuntimePin.verifyCloneOnV111(runtime)
            if (cap.requiresV112Cohabitation) Forge189LegacyRuntimePin.verifyV112Cohabitation(runtime)
            if (cap.requiresV18Cohabitation) Forge189LegacyRuntimePin.verifyV18Cohabitation(runtime)
            if (cap == ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_V115) Forge189LegacyRuntimePin.verifyNbtOnV115(runtime)
            if (cap == ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL_ON_V115)
                Forge189LegacyRuntimePin.verifyEnchantmentOnV115(runtime)
            val snapshot=sources.associate { it.path to it.text }
            when(cap) {
                ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENTS, ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENT_STACK ->
                    ForgeNativeEventSlots.plan(snapshot,typedRuntimeInputs,runtime,cap)
                ForgeTypedLegacyNbtRuntime.Capability.STACK_ITEM_TAG_COMPARISON ->
                    ForgeTypedLegacyStackItemTagRuntime.plan(snapshot,typedRuntimeInputs,runtime)
                ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY, ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY_ON_V115 ->
                    ForgeTypedLegacyStackTagEqualityRuntime.plan(snapshot,typedRuntimeInputs,runtime,cap)
                ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL, ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL_ON_V115 ->
                    ForgeTypedLegacyEnchantmentRuntime.plan(snapshot,typedRuntimeInputs,runtime,cap)
                ForgeTypedLegacyNbtRuntime.Capability.LIVING_DROPS ->
                    ForgeTypedLegacyLivingDropsRuntime.plan(snapshot,typedRuntimeInputs,runtime)
                ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK, ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK_ON_V112 ->
                    ForgeTypedLegacyLivingAttackRuntime.plan(snapshot,typedRuntimeInputs,runtime,cap)
                ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE, ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V111, ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V112 ->
                    ForgeTypedLegacyPlayerCloneRuntime.plan(snapshot,typedRuntimeInputs,runtime,cap)
                ForgeTypedLegacyNbtRuntime.Capability.PLAYER_EVENT ->
                    ForgeTypedLegacyPlayerEventRuntime.plan(snapshot,typedRuntimeInputs,runtime)
                ForgeTypedLegacyNbtRuntime.Capability.ENTITY_EVENT ->
                    ForgeTypedLegacyEntityEventRuntime.plan(snapshot,typedRuntimeInputs,runtime)
                ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT, ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT_ON_V18 ->
                    ForgeTypedLegacyWorldEventRuntime.plan(snapshot,typedRuntimeInputs,runtime,cap)
                ForgeTypedLegacyNbtRuntime.Capability.HURT, ForgeTypedLegacyNbtRuntime.Capability.HURT_ON_V18 ->
                    ForgeTypedLegacyHurtRuntime.plan(snapshot,typedRuntimeInputs,runtime,cap)
                else -> ForgeTypedLegacyNbtRuntime.plan(snapshot,typedRuntimeInputs,runtime,cap)
            }
        } catch (held: ForgeTypedRegistryFieldPlanner.HeldField) {
            val decisions=RuleExecution()
            decisions.match(optRule,held.file,held.line).refuse(requireNotNull(held.message))
            return decisions.recordIn(PassResult(name,emptyList()))
        } catch (failure: Exception) {
            return PassResult(name,emptyList(),errors=listOf(failure.message ?: "Legacy NBT proof not established"))
        }
        if(nbtPlan != null) {
            sources.forEach { src -> nbtPlan.edits[src.path]?.forEach { item ->
                val change = if (typedCapability?.requiresV18Cohabitation == true ||
                    typedCapability == ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_V115)
                    item.change.copy(ruleId=optRule) else item.change
                cohort.getOrPut(src) { mutableListOf() }.add(Edit(item.offset,change))
            } }
        } else {
        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        if (sources.any { s -> s.unit.types.any {
                qualify(s.pkg, it.nameAsString) in nativeTypes
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing BlockPos difficulty owner"))
        if (sources.any { source ->
                source.unit.findAll(MethodDeclaration::class.java).any { it.nameAsString in observedCallbacks } ||
                source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in protectedNames } ||
                source.unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString in protectedNames }
            }) return PassResult(name, emptyList())
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner ||
                unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier in protectedNames) }) continue
            val names = unit.findAll(SimpleName::class.java)
            val oldUse = names.filter { it.identifier == ownerSimple }.singleOrNull() ?: continue
            val type = oldUse.parentNode.orElse(null) as? ClassOrInterfaceType ?: continue
            val made = type.parentNode.orElse(null) as? ObjectCreationExpr ?: continue
            val worldCall = made.parentNode.orElse(null) as? MethodCallExpr ?: continue
            val method = made.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val declaring = made.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                ?: continue
            if (type.scope.isPresent || type.typeArguments.isPresent || type.annotations.isNotEmpty() ||
                made.type !== type || made.scope.isPresent || made.typeArguments.isPresent ||
                made.anonymousClassBody.isPresent || made.arguments.size != 1 ||
                worldCall.arguments.size != 1 || worldCall.arguments[0] !== made ||
                worldCall.typeArguments.isPresent || worldCall.nameAsString != "getDifficultyForLocation" ||
                declaring.parentNode.orElse(null) !== unit || method.parentNode.orElse(null) !== declaring ||
                !lexicallyDirect(made, method) || !safeHierarchy(TypeScope(source, declaring), classes, mutableSetOf()) ||
                !Forge189TypedCallbackScope.bindsNativeFormal(unit, method, made.arguments[0], nativePlayer) ||
                !Forge189TypedCallbackScope.bindsNativeFormal(unit, method, worldCall.scope.orElse(null), nativeWorld)) continue

            val scope = worldCall.scope.orElse(null) as? NameExpr ?: continue
            val range = imports.single().name.range.orElse(null) ?: continue
            val offset = source.offset(range, owner) ?: continue
            val prefixRange = scope.range.orElse(null) ?: continue
            val nameRange = worldCall.name.range.orElse(null) ?: continue
            val scopeOffset = source.offset(prefixRange, scope.nameAsString) ?: continue
            val nameOffset = source.offset(nameRange, worldCall.nameAsString) ?: continue
            if (nameOffset <= scopeOffset || prefixRange.begin.line != nameRange.end.line) continue
            val opening = source.text.indexOf('(', nameOffset + worldCall.nameAsString.length)
            if (opening <= nameOffset) continue
            val head = source.text.substring(scopeOffset, opening + 1)
            val expectedHead = Regex(Regex.escape(scope.nameAsString) + """[ \t]*\.[ \t]*getDifficultyForLocation[ \t]*\(""")
            if (!expectedHead.matches(head)) continue  // No comment or token relocation.
            if (sharedRuntime == null) {
                skipped += "${source.path}:${prefixRange.begin.line}: legacy XYZ and non-touching difficulty " +
                    "lookup require the verified shared Forge 1.12.2 runtime"
                continue
            }
            val edits = listOf(
                Edit(offset, Change(source.path, range.begin.line,
                    "Relocate the original fresh native BlockPos", owner, target, Confidence.HIGH, rule)),
                Edit(scopeOffset, Change(source.path, prefixRange.begin.line,
                    "Route exact typed legacy difficulty call through the shared verified compatibility runtime",
                    head, "$compatOwner.at(\"${Forge189LegacyRuntimePin.abi}\", ${scope.nameAsString}, ", Confidence.HIGH, rule))
            )
            cohort.getOrPut(source) { mutableListOf() }.addAll(edits)
        }
        if (profile?.ranged == true) {
            val ranged = ForgeLegacyRangedTaskClosurePass(true).plan(project)
            if (ranged.result.errors.isNotEmpty() || ranged.result.skipped.isNotEmpty()) {
                return PassResult(name, emptyList(), ranged.result.errors, ranged.result.skipped)
            }
            val sourceByPath = sources.associateBy { it.path }
            for ((file, offset, change) in ranged.edits) {
                val source = sourceByPath[file]
                    ?: return PassResult(name, emptyList(), errors = listOf("Untracked authored ranged cohort file"))
                cohort.getOrPut(source) { mutableListOf() }.add(Edit(offset, change))
            }
        }
        if (profile?.melee == true) {
            val melee = ForgeLegacyMeleeTaskClosurePass(true).plan(project)
            if (melee.result.errors.isNotEmpty() || melee.result.skipped.isNotEmpty()) {
                return PassResult(name, emptyList(), melee.result.errors, melee.result.skipped)
            }
            val sourceByPath = sources.associateBy { it.path }
            for ((file, offset, change) in melee.edits) {
                val source = sourceByPath[file]
                    ?: return PassResult(name, emptyList(), errors = listOf("Untracked authored melee cohort file"))
                cohort.getOrPut(source) { mutableListOf() }.add(Edit(offset, change))
            }
        }
        if (profile?.blockRead == true) {
            val blockRead = ForgeLegacyWorldBlockReadClosurePass(true).plan(project)
            if (blockRead.result.errors.isNotEmpty() || blockRead.result.skipped.isNotEmpty()) {
                return PassResult(name, emptyList(), blockRead.result.errors, blockRead.result.skipped)
            }
            val sourceByPath = sources.associateBy { it.path }
            for ((file, offset, change) in blockRead.edits) {
                val source = sourceByPath[file]
                    ?: return PassResult(name, emptyList(), errors = listOf("Untracked authored block-read cohort file"))
                cohort.getOrPut(source) { mutableListOf() }.add(Edit(offset, change))
            }
        }
        if (profile?.ray == true) {
            val ray = ForgeLegacyWorldRayClosurePass(true).plan(project)
            if (ray.result.errors.isNotEmpty() || ray.result.skipped.isNotEmpty()) {
                return PassResult(name, emptyList(), ray.result.errors, ray.result.skipped)
            }
            val sourceByPath = sources.associateBy { it.path }
            for ((file, offset, change) in ray.edits) {
                val source = sourceByPath[file]
                    ?: return PassResult(name, emptyList(), errors = listOf("Untracked authored ray cohort file"))
                cohort.getOrPut(source) { mutableListOf() }.add(Edit(offset, change))
            }
        }
        }
        if (cohort.isEmpty()) return PassResult(name, emptyList(), errors, skipped)
        val pin = sharedRuntime ?: return PassResult(name, emptyList(), errors, skipped)
        val selected = profile ?: return PassResult(name, emptyList(), errors =
            listOf("No verified shared runtime compatibility profile"))
        val modFiles = sources.filter { s -> s.unit.types.any { type ->
            type.annotations.any { it.nameAsString == "Mod" || it.nameAsString == "net.minecraftforge.fml.common.Mod" }
        } }
        val bootstrapSource = modFiles.singleOrNull()
            ?: return PassResult(name, emptyList(), skipped = listOf("Exactly one authenticated native @Mod bootstrap required"))
        val scaffoldRule = if (nbtPlan == null) rule else optRule
        val bootstrapEdits = Forge189LegacyRuntimeBootstrap.plan(bootstrapSource.unit, bootstrapSource.text,
            when(typedCapability) {
                ForgeTypedLegacyNbtRuntime.Capability.STACK_TAG_EQUALITY_ON_V115 -> selected.copy(stackItemTagComparison=false)
                ForgeTypedLegacyNbtRuntime.Capability.ENCHANTMENT_LEVEL_ON_V115 ->
                    selected.copy(stackItemTagComparison=false, stackTagEquality=false)
                ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V112 -> selected.copy(playerClone=true,livingDrops=false)
                ForgeTypedLegacyNbtRuntime.Capability.LIVING_ATTACK_ON_V112 -> selected.copy(livingAttack=true,livingDrops=false)
                ForgeTypedLegacyNbtRuntime.Capability.PLAYER_CLONE_ON_V111 -> selected.copy(playerClone=true,livingAttack=false)
                ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_V115 -> selected.copy(nbt=true,
                    stackItemTagComparison=false,stackTagEquality=false,enchantmentLevel=false,livingDrops=false)
                ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_HURT -> selected.copy(nbt=true,hurt=false)
                ForgeTypedLegacyNbtRuntime.Capability.NBT_ON_V18 -> selected.copy(nbt=true,entityEvent=false)
                ForgeTypedLegacyNbtRuntime.Capability.HURT_ON_V18 -> selected.copy(hurt=true,entityEvent=false)
                ForgeTypedLegacyNbtRuntime.Capability.WORLD_EVENT_ON_V18 -> selected.copy(worldEvent=true,entityEvent=false)
                else -> selected
            })
            ?: return PassResult(name, emptyList(), skipped = listOf("No exact native preInit entrypoint/runtime dependency edit"))
        cohort.getOrPut(bootstrapSource) { mutableListOf() }.addAll(bootstrapEdits.map {
            val line = bootstrapSource.starts.indexOfLast { start -> start <= it.offset } + 1
            Edit(it.offset, Change(bootstrapSource.path, line, "Declare native pinned dependency and verify runtime ABI before mod preInit",
                it.before, it.after, Confidence.HIGH, scaffoldRule))
        })
        if(nbtPlan != null && cohort.size!=1)
            return PassResult(name,emptyList(),errors=listOf("Legacy NBT runtime activates only when the calls and native bootstrap occupy one guarded Java unit"))
        if (sources.any { !it.path.normalize().startsWith(project.resolve("java").normalize()) } ||
            !Forge189LegacyRuntimeLayout.accepts(project, sources.map { it.unit }))
            return PassResult(name, emptyList(), skipped =
                listOf("No verified target build configuration or eligible closed author java/resources layout"))
        val gradle = project.resolve("build.gradle")
        val runtimeFolder = project.resolve("modporter-runtime")
        val runtimeFile = runtimeFolder.resolve(selected.artifactName)
        if (Files.exists(gradle, NOFOLLOW_LINKS) || Files.exists(runtimeFolder, NOFOLLOW_LINKS))
            return PassResult(name, emptyList(), skipped = listOf("Existing target build or runtime folder requires explicit build dependency review"))
        val emitted = Forge189LegacyRuntimeLayout.gradle(selected)
        val changes = cohort.values.flatten().map { it.change } + listOf(
            Change(gradle, 1, "Emit pinned Forge2859 JDK8 target build with native ContainedDeps packaging",
                "", emitted, Confidence.HIGH, scaffoldRule),
            Change(runtimeFile, 1, "Stage exact shared runtime bytes once for canonical native dependency",
                "", pin.entry.sha256, Confidence.HIGH, scaffoldRule))
        if (!write && nbtPlan==null) return PassResult(name, changes, errors, skipped)
        // No source edit happens until every complete target file and parser result is known.
        val outputs = mutableMapOf<Path, String>()
        for ((source, items) in cohort) {
            var result = source.text
            var top = result.length
            for ((offset, change) in items.sortedByDescending { it.offset }) {
                if (offset < 0 || offset + change.before.length > top || !source.text.startsWith(change.before, offset))
                    return PassResult(name, emptyList(), errors = listOf("Overlapping runtime migration edits in ${source.path}"))
                result = result.replaceRange(offset, offset + change.before.length, change.after)
                top = offset
            }
            if (!parser.parse(result).isSuccessful)
                return PassResult(name, emptyList(), errors = listOf("Runtime migration target did not parse: ${source.path}"))
            outputs[source.path] = result
        }
        fun nbtResult(): PassResult {
            val result=PassResult(name,changes,errors,skipped)
            if(nbtPlan==null) return result
            val decisions=RuleExecution()
            nbtPlan.edits.forEach { (file,edits) ->
                edits.filter { it.counts }.forEach { decisions.match(optRule,file,it.change.line).accept() }
            }
            return decisions.recordIn(result)
        }
        if(nbtPlan!=null) try {
            val after=sources.associate { it.path to (outputs[it.path] ?: it.text) }
            ForgeTypedLegacyNbtRuntime.verifyStaged(nbtPlan,after)
            val now=ForgeTypedLegacyNbtRuntime.requirePhysicalTopology(project)
            require(now==sources.map { it.path.toAbsolutePath().normalize() }.sorted()) { "Legacy NBT source cohort changed" }
            for(source in sources) {
                val known=requireNotNull(source.preimage)
                val current=Forge189SourcePreimage.capture(source.path)
                require(current.key==known.key && current.parentKey==known.parentKey && current.bytes.contentEquals(known.bytes)) {
                    "Legacy NBT source changed before write: ${source.path}"
                }
            }
        } catch(failure: Exception) {
            return PassResult(name,emptyList(),errors=listOf(failure.message ?: "Target legacy NBT binding not established"))
        }
        if(!write) return nbtResult()
        val writtenSources = mutableListOf<Source>()
        var gradleCreated = false
        var runtimeCreated = false
        try {
            Files.createDirectory(runtimeFolder)
            runtimeCreated = true
            Files.copy(pin.artifact, runtimeFile)
            if(nbtPlan!=null) ForgeTypedLegacyNbtRuntime.requireCopiedRuntime(runtimeFile,pin)
            Files.writeString(gradle, emitted, CREATE_NEW)
            gradleCreated = true
            for ((source, _) in cohort) {
                if (selected.blockRead || nbtPlan != null) {
                    Forge189SourcePreimage.replace(requireNotNull(source.preimage), outputs.getValue(source.path))
                    writtenSources += source
                } else {
                    writtenSources += source
                    Files.writeString(source.path, outputs.getValue(source.path))
                }
            }
        } catch (failure: Exception) {
            writtenSources.forEach { source ->
                try {
                    if (selected.blockRead || nbtPlan != null) {
                        val current=outputs.getValue(source.path)
                        val expected=requireNotNull(source.preimage).copy(bytes=current.toByteArray(Charsets.UTF_8),text=current)
                        Forge189SourcePreimage.replace(expected,source.text)
                    } else Files.writeString(source.path,source.text)
                }
                catch (restore: Exception) { errors += "Could not restore ${source.path}: ${restore.message}" }
            }
            try {
                if (gradleCreated) Files.deleteIfExists(gradle)
                if (runtimeCreated) {
                    Files.deleteIfExists(runtimeFile)
                    Files.deleteIfExists(runtimeFolder)
                }
            } catch (restore: Exception) {
                errors += "Could not fully roll back staged runtime: ${restore.message}"
            }
            errors += "Runtime migration not completed: ${failure.message}"
            return PassResult(name, emptyList(), errors, skipped)
        }
        return nbtResult()
    }

    private fun lexicallyDirect(node: Node, method: MethodDeclaration): Boolean =
        generateSequence<Node>(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .takeWhile { it !== method }
            .none { it is TypeDeclaration<*> || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) ||
                it is com.github.javaparser.ast.expr.LambdaExpr }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier in protectedNames && it.parentNode.orElse(null) !is ClassOrInterfaceType &&
                it.parentNode.orElse(null) !is NameExpr
        }

    private fun safeHierarchy(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(fq)) return false
        val result = !hasCompetingName(scope.type) && (scope.type.extendedTypes + scope.type.implementedTypes).all { parent ->
            val resolved = boundParent(scope.source, parent, classes) ?: return@all false
            val local = classes[resolved]
            if (local != null) local.size == 1 && safeHierarchy(local.single(), classes, chain)
            else resolved in knownPlatformRoots
        }
        chain.remove(fq)
        return result
    }

    private fun boundParent(source: Source, type: ClassOrInterfaceType, classes: Map<String, List<TypeScope>>): String? {
        val name = type.nameWithScope
        if (name.contains('.')) {
            val first = name.substringBefore('.')
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first } ||
                source.unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == first } ||
                qualify(source.pkg, first) in classes ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == first }) return null
            return name.takeIf { it in classes || it in knownPlatformRoots }
        }
        if (source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == name && it.parentNode.orElse(null) !== source.unit
            }) return null
        val imports = source.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == name }
        if (imports.size == 1) return imports.single().nameAsString
        if (imports.isNotEmpty()) return null
        if (source.unit.imports.any { it.isAsterisk && !it.isStatic }) return null
        val local = qualify(source.pkg, name)
        return when {
            local in classes -> local
            name == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun qualify(pkg: String, simple: String) = if (pkg.isEmpty()) simple else "$pkg.$simple"

    private companion object {
        const val compatOwner = "com.modporter.runtime.forge1122.legacy.LegacyWorldDifficulty"
        const val owner = "net.minecraft.util.BlockPos"
        const val target = "net.minecraft.util.math.BlockPos"
        const val ownerSimple = "BlockPos"
        const val nativeWorld = "net.minecraft.world.World"
        const val nativePlayer = "net.minecraft.entity.player.EntityPlayer"
        const val rule = "forge189-blockpos-world-difficulty"
        val nativeTypes = setOf(owner, target, nativeWorld, nativePlayer)
        val protectedNames = setOf(ownerSimple, "World", "EntityPlayer")
        val observedCallbacks = setOf("getDifficultyForLocation", "isBlockLoaded", "getCurrentMoonPhaseFactor",
            "getChunkFromBlockCoords", "getInhabitedTime")
        val ignored = setOf(".git", ".gradle", "build")
        val knownPlatformRoots = setOf("java.lang.Object")
    }
}
