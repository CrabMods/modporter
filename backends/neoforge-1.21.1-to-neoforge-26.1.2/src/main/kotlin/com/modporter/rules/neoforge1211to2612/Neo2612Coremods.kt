package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

/**
 * JavaScript coremods (`META-INF/coremods.json`).
 *
 * NeoForge 21.1.230 loaded them through FML 4.0.42 CoreModScriptLoader (each script of the mod file's coremods.json, by
 * ModFileParser#getCoreMods) into net.neoforged:coremods 7.0.3 (sha256 d24c0d3e31af23cac36a0f9f98654b875f678b27ddccd8b28d331c1878a6de4a)
 * and modlauncher 11.0.5 applied the transformers. NeoForge 26.1.2.126 ships no coremod engine and FML 11 reads no
 * coremods.json, so every coremod needs a decision. The decision comes from what the coremod did on 1.21.1, never from
 * its text: [Neo2612CoremodPass] runs the input's coremods through the real engine of the input's own resolved 1.21.1
 * runtime closure, in a separate JVM (CoremodProbe.java, a single-file source program), against the real 1.21.1 class
 * bytes, and records for every transformer target what the transform does:
 *
 * - The coremod failed to initialize, the target class or member is absent (coremods 7.0.3 CoreMod#buildCore passes
 *   method and field names through ASMAPI#mapMethod/mapField, which return their argument: a target named by an SRG
 *   name never matched the Mojang-named 1.21.1 runtime), or the transformed class is byte-identical: 1.21.1 ran no
 *   transformation, so the port drops it, with the proof as a report note.
 * - A recognized delta shape is translated into a generated mixin with the same effect (below).
 * - Anything else fails closed, naming the coremod.
 *
 * Recognized shape (static value hook after an argument load): in one method without exception handlers the transform
 * inserts exactly one `INVOKESTATIC P.h(T)T` of a project class directly after a load of an argument slot of type T and
 * changes nothing else (no other instruction, try/catch block, local or member), and after that load the method never
 * touches the slot again (no later load, store or increment, and no jump back to or before it). The mixin is a Mixin
 * `@ModifyVariable` at that LOAD (by slot and load ordinal, `argsOnly`): it stores `P.h(value)` into the slot just before
 * the same load, so the load yields the hook's result, as the inserted call made it, and since nothing reads the slot
 * afterwards nothing else can observe the store. (A MixinExtras `@WrapOperation` of a following field write is not used:
 * its operation writes the field outside the constructor, which the JVM refuses for a final field.) The resources pass
 * ([Neo2612ResourcesPass]) confirms on the port's resolved 26.1.2 runtime closure that the method exists, has no exception
 * handler, has the same real instructions (labels, lines and frames aside) up to that load and the same single use of the
 * slot, before it emits the mixin.
 *
 * coremods.json and the scripts (and any additional file a script loaded) are removed only when every coremod of that
 * resource root is handled.
 */
class Neo2612Coremods {
    /** A recognized static value hook after an argument load (see the class comment). */
    data class ValueHook(val coremod: String, val owner: String, val method: String, val descriptor: String, val static: Boolean,
        val slot: Int, val valueDescriptor: String, val ordinal: Int, val hookOwner: String, val hook: String,
        val prefix: List<String>, val classSha256: String)

    data class Plan(val notes: List<ReportNote>, val hooks: List<ValueHook>, val removals: List<Path>)

    private val plans = linkedMapOf<Path, Plan>()
    private fun key(project: Path) = project.toAbsolutePath().normalize()

    fun plan(project: Path): Plan? = plans[key(project)]
    fun record(project: Path, plan: Plan) { plans[key(project)] = plan }
    fun reset(project: Path) { plans.remove(key(project)) }

    companion object {
        const val SECTION = "JavaScript coremods"

        /** Main resource roots whose coremods.json FML 4 read (ModFileParser#getCoreMods: META-INF/coremods.json of the mod file). */
        fun roots(project: Path): List<Path> = listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources"))
            .filter { it.resolve("META-INF/coremods.json").isRegularFile() }

        fun declared(project: Path) = roots(project).isNotEmpty()

        private val CLIENT_PACKAGES = listOf("net/minecraft/client/", "com/mojang/blaze3d/", "com/mojang/realmsclient/", "net/minecraft/realms/")

        /** A JVM field descriptor as Java source (`J` -> `long`, `Lpkg/Outer$Inner;` -> `pkg.Outer.Inner`). */
        fun sourceType(descriptor: String): String? = when (descriptor) {
            "Z" -> "boolean"; "B" -> "byte"; "C" -> "char"; "S" -> "short"; "I" -> "int"; "J" -> "long"; "F" -> "float"; "D" -> "double"
            else -> when {
                descriptor.startsWith("[") -> sourceType(descriptor.substring(1))?.let { "$it[]" }
                descriptor.startsWith("L") && descriptor.endsWith(";") -> descriptor.substring(1, descriptor.length - 1).replace('/', '.').replace('$', '.')
                else -> null
            }
        }

        /** The real instructions (no labels, line numbers or frames) of a normalized instruction list. */
        fun real(instructions: List<String>) = instructions.filter { !it.startsWith("LABEL ") && !it.startsWith("LINE ") && !it.startsWith("FRAME ") }

        private val LOAD = Regex("""([ILFDA])LOAD (\d+)""")
        private val LABEL = Regex("""LABEL (L\d+)""")

        /** The argument slots of a method (`this` first unless static) with their descriptors; wide values take two slots. */
        fun argumentSlots(descriptor: String, static: Boolean): Map<Int, String> {
            val slots = linkedMapOf<Int, String>()
            var slot = if (static) 0 else 1
            var index = descriptor.indexOf('(') + 1
            while (descriptor[index] != ')') {
                var end = index
                while (descriptor[end] == '[') end++
                end = if (descriptor[end] == 'L') descriptor.indexOf(';', end) + 1 else end + 1
                val argument = descriptor.substring(index, end)
                slots[slot] = argument
                slot += if (argument == "J" || argument == "D") 2 else 1
                index = end
            }
            return slots
        }

        private fun loadOpcode(descriptor: String) = when (descriptor) {
            "J" -> 'L'; "F" -> 'F'; "D" -> 'D'; "I", "Z", "B", "C", "S" -> 'I'; else -> 'A'
        }

        /**
         * Whether the load at [load] is the method's last touch of [slot]: no later instruction loads, stores, increments or
         * returns through it, and no later jump or switch names a label at or before the load (labels are numbered in
         * instruction order, so such a label is one of the first labels).
         */
        fun lastUse(instructions: List<String>, load: Int, slot: Int): Boolean {
            val touch = Regex("""^([ILFDA](LOAD|STORE) $slot|IINC $slot|RET $slot)(\s|$)""")
            val early = instructions.subList(0, load + 1).mapNotNull { LABEL.matchEntire(it)?.groupValues?.get(1)?.removePrefix("L")?.toInt() }.maxOrNull() ?: -1
            return instructions.drop(load + 1).none { line ->
                if (touch.containsMatchIn(line)) return@none true
                if (line.startsWith("LABEL ") || line.startsWith("LINE ") || line.startsWith("FRAME ")) return@none false
                // Jump and switch operands: `L<n>` labels and the bracketed label numbers of a switch.
                val labels = Regex("""\bL(\d+)\b""").findAll(line).map { it.groupValues[1].toInt() } +
                    Regex("""\[([0-9, ]*)]""").findAll(line).flatMap { group -> group.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() } }
                labels.any { it <= early }
            }
        }

        /**
         * The recognized delta of one METHOD target, or the reason it is not recognized. [projectClass] tells whether an
         * internal name is a project source class.
         */
        fun recognize(coremod: String, target: JsonObject, projectClass: (String) -> Boolean): Result<ValueHook> = runCatching {
            val before = target.getValue("before").jsonArray.map { it.jsonPrimitive.content }
            val after = target.getValue("after").jsonArray.map { it.jsonPrimitive.content }
            require(!target.getValue("shapeChanged").jsonPrimitive.boolean && !target.getValue("otherMembersChanged").jsonPrimitive.boolean) {
                "the transform changes more than one method's instructions (try/catch blocks, locals or other members)"
            }
            require(target.getValue("tryCatchBlocks").jsonPrimitive.int == 0) { "the method has exception handlers" }
            var prefix = 0
            while (prefix < before.size && prefix < after.size && before[prefix] == after[prefix]) prefix++
            var suffix = 0
            while (suffix < before.size - prefix && suffix < after.size - prefix && before[before.size - 1 - suffix] == after[after.size - 1 - suffix]) suffix++
            val removed = before.subList(prefix, before.size - suffix)
            val inserted = after.subList(prefix, after.size - suffix)
            require(removed.isEmpty() && inserted.size == 1) { "the transform does not insert exactly one instruction (removed ${removed.size}, inserted ${inserted.size})" }
            val call = Regex("""INVOKESTATIC ([\w/$]+)\.([\w$]+)\(([^()]+)\)(.+)""").matchEntire(inserted.single())
                ?: throw IllegalArgumentException("the inserted instruction is not a static call: ${inserted.single()}")
            val (hookOwner, hook, parameter, result) = call.destructured
            require(parameter == result && sourceType(parameter) != null) { "the inserted call ${inserted.single()} does not map one value to a value of the same type" }
            require(projectClass(hookOwner)) { "the inserted call's owner $hookOwner is not a project source class" }
            val loadIndex = prefix - 1
            val load = before.getOrNull(loadIndex)?.let { LOAD.matchEntire(it) }
                ?: throw IllegalArgumentException("the inserted call does not directly follow a local variable load: ${before.getOrNull(loadIndex)}")
            val slot = load.groupValues[2].toInt()
            val static = target.getValue("access").jsonPrimitive.int and 0x0008 != 0
            val descriptor = target.getValue("desc").jsonPrimitive.content
            val argument = argumentSlots(descriptor, static)[slot]
            require(argument == parameter && loadOpcode(parameter) == load.groupValues[1].single()) {
                "the loaded slot $slot is not an argument of the hook's type $parameter (${argument ?: "not an argument"})"
            }
            require(lastUse(before, loadIndex, slot)) { "the method uses slot $slot again after the hooked load" }
            ValueHook(coremod, target.getValue("class").jsonPrimitive.content, target.getValue("member").jsonPrimitive.content, descriptor, static,
                slot, parameter, before.subList(0, loadIndex).count { it == before[loadIndex] }, hookOwner, hook,
                real(before.subList(0, loadIndex + 1)), target.getValue("classSha256").jsonPrimitive.content)
        }

        fun side(owner: String) = if (CLIENT_PACKAGES.any(owner::startsWith)) Neo2612GeneratedMixins.Side.CLIENT else Neo2612GeneratedMixins.Side.COMMON

        fun mixinName(hook: ValueHook) = "LegacyCoremod" + hook.coremod.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
            .joinToString("") { it.replaceFirstChar(Char::uppercaseChar) } + "Mixin"

        /** The generated `@ModifyVariable` mixin of a value hook. */
        fun mixinSource(hook: ValueHook): String {
            val valueType = requireNotNull(sourceType(hook.valueDescriptor))
            val hookOwner = hook.hookOwner.replace('/', '.').replace('$', '.')
            return requireNotNull(Neo2612Coremods::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyCoremodValueHookMixin.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@NAME@", mixinName(hook))
                .replace("@COREMOD@", hook.coremod)
                .replace("@TARGET_CLASS@", hook.owner.replace('/', '.'))
                .replace("@METHOD@", hook.method + hook.descriptor)
                .replace("@ORDINAL@", hook.ordinal.toString())
                .replace("@INDEX@", hook.slot.toString())
                .replace("@STATIC@", if (hook.static) "static " else "")
                .replace("@VALUE_TYPE@", valueType)
                .replace("@HOOK@", "$hookOwner.${hook.hook}")
        }

        /** Java [release]'s home, as [Neo2612TargetRuntime] finds it. */
        fun javaHome(release: Int) = Neo2612TargetRuntime.javaHome(release)

        /**
         * Runs a probe program from the backend resources on [javaHome] with [classpath] (passed in a launcher argument
         * file: a resolved closure exceeds the Windows command line); returns its JSON output.
         */
        fun runProbe(stage: Path, program: String, javaHome: Path, classpath: List<Path>, arguments: List<String>): JsonObject {
            stage.createDirectories()
            val source = stage.resolve("$program.java")
            source.writeBytes(requireNotNull(Neo2612Coremods::class.java.getResourceAsStream("/rules/neoforge1211to2612/$program.java.txt")).use { it.readBytes() })
            val output = stage.resolve("$program-output.json")
            output.deleteIfExists()
            val log = stage.resolve("$program.log")
            // Java launcher argument files: a quoted argument treats a backslash as an escape.
            val options = stage.resolve("$program.options")
            options.writeText("-cp \"" + classpath.joinToString(java.io.File.pathSeparator) { it.toAbsolutePath().toString().replace("\\", "\\\\") } + "\"\n")
            val executable = javaHome.resolve("bin").resolve(if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java")
            val command = listOf(executable.toString(), "-Xmx512m", "-Duser.language=en", "@$options", source.toString(), output.toString()) + arguments
            val process = ProcessBuilder(command).directory(stage.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start()
            if (!process.waitFor(600, TimeUnit.SECONDS)) {
                process.descendants().forEach { it.destroy() }
                process.destroy()
                error("$program timed out; see $log")
            }
            require(process.exitValue() == 0 && output.exists()) { "$program failed (exit ${process.exitValue()}); see $log" }
            return Json.parseToJsonElement(output.readText()).jsonObject
        }
    }
}

/**
 * The 1.21.1 half of [Neo2612Coremods]: proves what each coremod did on the input's resolved 1.21.1 runtime closure and
 * plans the port's decision. It runs right after the build pass (it needs only the 1.21.1 closure) and removes the
 * coremod resources when every coremod is handled.
 */
class Neo2612CoremodPass(
    private val coremods: Neo2612Coremods,
    private val modules: () -> List<ResolvedSourceModule>,
    private val artifacts: () -> List<Path>
) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 JavaScript coremods"
    override val order = 0
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun process(project: Path, write: Boolean): PassResult {
        coremods.reset(project)
        val roots = Neo2612Coremods.roots(project)
        if (roots.isEmpty()) return PassResult(name, emptyList())
        return try {
            val runtime = modules().filter { it.configuration == "runtimeClasspath" }
            val engine = runtime.firstOrNull { it.group == "net.neoforged" && it.module == "coremods" }
                ?: throw IllegalArgumentException("The resolved 1.21.1 runtime closure has no net.neoforged:coremods engine to prove the coremods against")
            val classpath = runtime.map { it.file }.distinct()
            val classSources = (artifacts() + classpath).map { it.toAbsolutePath().normalize() }.distinct()
            val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) { "Coremod proofs need a literal mod id" }
            val notes = mutableListOf<ReportNote>()
            val hooks = mutableListOf<Neo2612Coremods.ValueHook>()
            val removals = mutableListOf<Path>()
            val changes = mutableListOf<Change>()
            val failures = mutableListOf<String>()
            for (root in roots) {
                val manifest = root.resolve("META-INF/coremods.json")
                val declared = Json.parseToJsonElement(manifest.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
                val stage = project.resolve(".modporter/coremods/${project.relativize(root).toString().replace('\\', '_').replace('/', '_')}")
                stage.createDirectories()
                stage.resolve("classes.txt").writeText(classSources.joinToString("\n") + "\n")
                stage.resolve("roots.txt").writeText(root.toAbsolutePath().normalize().toString() + "\n")
                val probe = Neo2612Coremods.runProbe(stage, "CoremodProbe", Neo2612Coremods.javaHome(21), classpath,
                    listOf(modId, stage.resolve("classes.txt").toString(), stage.resolve("roots.txt").toString()) + declared.flatMap { listOf(it.key, it.value) })
                require(probe.getValue("schema").jsonPrimitive.content == "modporter.coremod-probe.v1")
                val handled = mutableListOf<String>()
                val additional = mutableSetOf<String>()
                for (entry in probe.getValue("coremods").jsonArray.map { it.jsonObject }) {
                    val coremod = entry.getValue("name").jsonPrimitive.content
                    val script = entry.getValue("path").jsonPrimitive.content
                    val evidence = "coremods ${engine.version} (${engine.file.fileName}) on the 1.21.1 runtime closure; script $script sha256 " +
                        entry.getValue("scriptSha256").jsonPrimitive.content.take(16)
                    entry.getValue("additionalFiles").jsonArray.forEach { additional += it.jsonPrimitive.content }
                    if (!entry.getValue("initialized").jsonPrimitive.boolean) {
                        // CoreModScriptingEngine#initialize logged the error and CoreMod#buildTransformers returned no transformer.
                        notes += ReportNote(Neo2612Coremods.SECTION, "`$coremod` dropped: it failed to initialize on 1.21.1 " +
                            "(${entry.getValue("error").jsonPrimitive.content}), so FML 4 registered no transformer ($evidence)")
                        handled += coremod
                        continue
                    }
                    val proofs = mutableListOf<String>()
                    var refused: String? = null
                    val coremodHooks = mutableListOf<Neo2612Coremods.ValueHook>()
                    for (transformer in entry.getValue("transformers").jsonArray.map { it.jsonObject }) {
                        val type = transformer.getValue("targetType").jsonPrimitive.content
                        for (target in transformer.getValue("targets").jsonArray.map { it.jsonObject }) {
                            val member = "${target.getValue("class").jsonPrimitive.content}" +
                                target.getValue("member").jsonPrimitive.content.takeIf { it.isNotEmpty() }?.let { "#$it${target.getValue("desc").jsonPrimitive.content}" }.orEmpty()
                            val classProof = target["classSource"]?.jsonPrimitive?.content?.let { " in ${it.substringAfterLast('\\').substringAfterLast('/')}" +
                                " (class sha256 ${target.getValue("classSha256").jsonPrimitive.content.take(16)})" }.orEmpty()
                            when (val status = target.getValue("status").jsonPrimitive.content) {
                                "absent-class" -> proofs += "$type $member: no such class in the 1.21.1 closure"
                                "absent-member" -> proofs += "$type $member: no such member$classProof"
                                "identity" -> proofs += "$type $member: the transformed class is byte-identical$classProof"
                                "delta" -> {
                                    val recognized = if (type == "METHOD") Neo2612Coremods.recognize(coremod, target) { owner ->
                                        project.resolve("src/main/java/${owner.substringBefore('$')}.java").isRegularFile()
                                    } else Result.failure(IllegalArgumentException("a $type transform has no recognized translation"))
                                    recognized.onSuccess { hook ->
                                        coremodHooks += hook
                                        proofs += "$type $member: inserts ${hook.hookOwner}.${hook.hook} after load ${hook.ordinal} of argument slot ${hook.slot}, " +
                                            "the slot's last use$classProof, translated into a generated @ModifyVariable mixin"
                                    }.onFailure { refused = "$type $member changes 1.21.1 bytecode$classProof and ${it.message}" }
                                }
                                else -> refused = "$type $member could not be probed: ${target["error"]?.jsonPrimitive?.content ?: status}"
                            }
                        }
                    }
                    if (refused != null) {
                        failures += "JavaScript coremod `$coremod` ($script) has no exact 26.1.2 transport: $refused"
                        continue
                    }
                    handled += coremod
                    hooks += coremodHooks
                    notes += ReportNote(Neo2612Coremods.SECTION, "`$coremod` " + (if (coremodHooks.isEmpty()) "dropped: its transform is the identity on 1.21.1" else "translated") +
                        " ($evidence): " + proofs.joinToString("; ").ifEmpty { "it registered no transformer" })
                }
                if (failures.isNotEmpty()) continue
                // Every coremod of this root is handled: its declarations go with the 26.1.2 port.
                val files = listOf(manifest) + declared.values.map { root.resolve(it) } + additional.map { root.resolve(it) }
                for (file in files.map { it.toAbsolutePath().normalize() }.distinct()) {
                    require(file.startsWith(root.toAbsolutePath().normalize()) && file.isRegularFile()) { "Coremod resource $file is not a file of $root" }
                    removals.add(file) // a Path is also an Iterable<Path>: add it whole
                    changes += Change(file, 1, "Remove a 1.21.1 JavaScript coremod resource; every coremod of ${project.relativize(manifest)} is dropped " +
                        "with a 1.21.1 identity proof or translated into a generated mixin", file.readText(), "", Confidence.HIGH, "neo2612-coremods")
                }
            }
            if (failures.isNotEmpty()) return PassResult(name, emptyList(), failures, notes = notes.map { ReportNote(it.section, "(not applied: this pass failed) " + it.text) })
            coremods.record(project, Neo2612Coremods.Plan(notes, hooks, removals))
            if (write) {
                removals.forEach { it.deleteIfExists() }
                // Script directories the removal emptied (META-INF/asm) would otherwise be packaged as empty entries.
                for (root in roots.map { it.toAbsolutePath().normalize() }) for (file in removals.filter { it.startsWith(root) }) {
                    var directory = file.parent
                    while (directory != null && directory != root && directory != root.resolve("META-INF") && directory.isDirectory() &&
                        java.nio.file.Files.list(directory).use { it.findAny().isEmpty }) {
                        directory.deleteExisting()
                        directory = directory.parent
                    }
                }
            }
            PassResult(name, changes, notes = notes)
        } catch (failure: Exception) {
            PassResult(name, emptyList(), errors = listOf("Cannot prove JavaScript coremods: ${failure.message}"))
        }
    }
}
