package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Curios 15's CurioArgumentType.parse resolves the slot through CuriosSlotTypes. Functions parse
 * while reload listeners are still preparing their data, before custom slots are visible.
 * A function macro defers that same Brigadier command until the slot can be resolved.
 */
internal object Neo2612CuriosFunctions {
    private val legacy = Regex(
        """([ \t]*)execute unless data entity (@[sp]) ForgeCaps\."curios:inventory"\.Curios\[\{Identifier:"([a-z0-9_]+)"\}\]\.StacksHandler\.Stacks\.Items\[0\] run curios replace \3 0 \2 with ([^\r\n]+)"""
    )
    private val resourceNamespace = Regex("[a-z0-9_.-]+")
    private val functionPath = Regex("[a-z0-9_./-]+")

    fun migrate(root: Path, read: (Path) -> String, update: (Path, String) -> Unit): List<ReportNote> {
        val data = root.resolve("data")
        if (!data.isDirectory()) return emptyList()
        val notes = mutableListOf<ReportNote>()
        for (namespace in data.listDirectoryEntries().filter { it.isDirectory() && resourceNamespace.matches(it.name) }.sorted()) {
            val functions = namespace.resolve("function")
            if (!functions.isDirectory()) continue
            val files = Files.walk(functions).use { files ->
                files.filter { it.isRegularFile() && it.extension == "mcfunction" }.sorted().toList()
            }
            for (file in files) {
                val source = read(file)
                val normalized = source.replace("\r\n", "\n")
                val id = functions.relativize(file).invariantSeparatorsPathString.removeSuffix(".mcfunction")
                val lines = normalized.split('\n').toMutableList()
                for ((index, line) in lines.withIndex()) {
                    val match = legacy.matchEntire(line) ?: continue
                    val (indent, selector, slot, stack) = match.destructured
                    require(functionPath.matches(id) && !stack.endsWith("\\")) {
                        "Curios equip command is not a single named function line: $file:${index + 1}"
                    }
                    val helper = "modporter/curios/$id/${index + 1}"
                    val helperFile = functions.resolve("$helper.mcfunction")
                    val macro = "${'$'}curios replace ${'$'}(slot) 0 $selector with $stack\n"
                    require(!helperFile.exists() || read(helperFile) == macro) {
                        "Curios command macro conflicts with an existing function: $helperFile"
                    }
                    // CurioInventory serializes named entries under Curios. NeoForge saves them as an attachment.
                    val slotPath = "\"neoforge:attachments\".\"curios:inventory\".Curios[].\"$slot\".Stacks"
                    lines[index] = "${indent}execute if data entity $selector $slotPath unless data entity " +
                        "$selector $slotPath.Items[{Slot:0b}] run function ${namespace.name}:$helper {slot:\"$slot\"}"
                    update(helperFile, macro)
                    notes += ReportNote("Curios slot commands", "${namespace.name}:$id:${index + 1} checks the saved slot and resolves its Curios type on invocation")
                }
                val output = lines.joinToString("\n")
                if (output != normalized) update(file, if ("\r\n" in source) output.replace("\n", "\r\n") else output)
            }
        }
        return notes
    }
}
