package com.modporter.rules.legacy

import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * A raw byte write on the old packet class collides with the new PacketBuffer's
 * length-prefixed write. Only rewrite immutable, locally constructed Scala receivers
 * and only when both libraries prove the change to the fluent API.
 */
internal object LegacyScalaPackets {
    private const val OWNER = "codechicken.lib.packet.PacketCustom"
    private const val RESULT = "Lcodechicken/lib/packet/PacketCustom;"
    private val ownerImport = Regex("""(?m)^\s*import\s+codechicken\.lib\.packet\.PacketCustom\s*;?[ \t]*$""")
    private val constructed = Regex("""(?m)^[ \t]*val[ \t]+([A-Za-z_]\w*)[ \t]*=[ \t]*new[ \t]+PacketCustom[ \t]*\(""")
    private val call = Regex("""(?m)^[ \t]*([A-Za-z_]\w*)[ \t]*\.[ \t]*(writeByteArray)[ \t]*\(""")
    private val conflictingType = Regex("""\b(?:class|type|trait|object)\s+PacketCustom\b""")

    private fun packetLibrary(libraries: List<Path>) =
        libraries.map { LegacySdkIndex.of(it) }.singleOrNull { it.has(OWNER) }

    fun plan(project: Path, inputs: List<Path>, targets: List<Path>): Map<Path,String> {
        val build = project.resolve("build.gradle")
        val roots = Forge1710To189JavaLayout.scalaRoots(project, if (Files.exists(build)) Files.readString(build) else "")
        val sources = roots.flatMap { root ->
            Files.walk(root).use { tree ->
                tree.filter { it.fileName.toString().endsWith(".scala") && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                    .sorted().toList()
            }
        }.distinct()
        if (sources.isEmpty()) return emptyMap()
        val old = packetLibrary(inputs) ?: return emptyMap()
        val target = packetLibrary(targets) ?: return emptyMap()
        if (old.declaredMethods(OWNER).none { it.name == "writeByteArray" && it.desc == "([B)$RESULT" } ||
            target.declaredMethods(OWNER).none { it.name == "writeArray" && it.desc == "([B)$RESULT" }) return emptyMap()
        return sources.mapNotNull { path ->
            val text = Files.readString(path)
            val result = rewrite(text)
            if (result == text) null else path to result
        }.toMap()
    }

    private fun endOfCall(code: String, start: Int): Int? {
        if (code.getOrNull(start) != '(') return null
        var level = 0
        for (i in start until code.length) {
            if (code[i] == '(') level++
            if (code[i] == ')' && --level == 0) return i + 1
        }
        return null
    }

    fun rewrite(text: String): String {
        val code = SourceMask.mask(text)
        if (!ownerImport.containsMatchIn(code) || conflictingType.containsMatchIn(code)) return text
        val positions = sortedSetOf<Int>()
        for (decl in constructed.findAll(code)) {
            val name = decl.groupValues[1]
            var end = endOfCall(code,decl.range.last) ?: continue
            // Only chain calls whose return type remains PacketCustom on both sides.
            while (true) {
                val next = Regex("""\s*\.(?:compress|writeInt|writeShort|writeByte)\s*\(""").matchAt(code,end) ?: break
                end = endOfCall(code,next.range.last) ?: break
            }
            if (code.substring(end).substringBefore('\n').trim().isNotEmpty()) continue
            val shadow = Regex("""\b(?:val|var|def)\s+$name\b|\b$name\s*(?::|=>|<-)|\b$name\s*=(?!=)""")
            var depth = 0
            var limit = code.length
            for (i in end until code.length) {
                if (code[i] == '{') depth++
                if (code[i] == '}' && --depth < 0) { limit = i; break }
            }
            for (site in call.findAll(code,end)) {
                if (site.range.first >= limit) break
                if (site.groupValues[1] != name) continue
                if (shadow.containsMatchIn(code.substring(end,site.range.first))) break
                positions += site.groups[2]!!.range.first
            }
        }
        return positions.reversed().fold(text) { output, index ->
            output.replaceRange(index,index+"writeByteArray".length,"writeArray")
        }
    }
}
