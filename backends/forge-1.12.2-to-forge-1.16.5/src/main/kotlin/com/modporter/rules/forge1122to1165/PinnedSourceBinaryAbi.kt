package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/**
 * Extra source-side compile ABIs taken from a verified build inventory. Symbol resolution only:
 * these archives are not executed, copied to output, or accepted as target/runtime dependencies.
 * The launcher must export only the authenticated inventory; this TSV is not authorization on its own
 * and is not discovered in an input project. Manifest references and transitive resolution are not pins.
 */
internal class PinnedSourceBinaryAbi private constructor(val jar: Path, private val expected: String) {
    fun verify() {
        require(Files.isRegularFile(jar, NOFOLLOW_LINKS) && jar.toRealPath() == jar) {
            "Source compile ABI is not a canonical regular JAR"
        }
        val md = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(jar, NOFOLLOW_LINKS).use {
            val b=ByteArray(65536)
            while (true) {
                val n=it.read(b)
                if (n<0) break
                if (n>0) md.update(b,0,n)
            }
        }
        require(HexFormat.of().formatHex(md.digest()) == expected) { "Pinned source compile ABI bytes changed: $jar" }
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_SOURCE_BINARY_ABIS"

        /** SHA-256 and absolute JAR path, one TAB-separated pin per line from the authorized launcher. */
        fun read(argument: String?): List<PinnedSourceBinaryAbi> {
            if (argument == null) return emptyList()
            val manifest=Path.of(argument)
            require(manifest.isAbsolute && Files.isRegularFile(manifest, NOFOLLOW_LINKS) &&
                manifest.toRealPath() == manifest && Files.size(manifest) <= 65536L) {
                "Invalid pinned source compile ABI manifest"
            }
            val lines=Files.readAllLines(manifest).filter { it.isNotBlank() && !it.startsWith("#") }
            require(lines.isNotEmpty() && lines.size <= 64) { "Expected one to 64 original compile ABI pins" }
            val entries=lines.map { line ->
                val cols=line.split('\t')
                require(cols.size==2 && cols[0].matches(Regex("[0-9a-f]{64}"))) {
                    "Expected SHA-256<TAB>absolute source compile ABI JAR"
                }
                val jar=Path.of(cols[1])
                require(jar.isAbsolute && jar.fileName.toString().endsWith(".jar"))
                PinnedSourceBinaryAbi(jar,cols[0])
            }
            require(entries.map { it.jar }.distinct().size == entries.size) { "Duplicate source compile ABI pin" }
            val ownerArchives = mutableMapOf<String, Path>()
            val versioned = Regex("^META-INF/versions/[0-9]+/")
            entries.forEach { pin ->
                pin.verify()
                JarFile(pin.jar.toFile()).use { jar ->
                    require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH) == null) {
                        "Source compile ABI must not add unpinned manifest Class-Path entries: ${pin.jar}"
                    }
                    val classEntries = mutableSetOf<String>()
                    jar.stream().filter { !it.isDirectory && it.name.endsWith(".class") }.forEach { entry ->
                        val owner = entry.name.replaceFirst(versioned, "")
                        require(!owner.startsWith("net/minecraft/") && !owner.startsWith("net/minecraftforge/")) {
                            "A source compile dependency cannot add or shadow native Minecraft owners: ${pin.jar}"
                        }
                        require(classEntries.add(entry.name)) { "Duplicate class entry: ${entry.name} in ${pin.jar}" }
                        // A modular JAR's descriptor is not an owner resolved by the source solver.
                        if (owner != "module-info.class") {
                            val previous = ownerArchives.putIfAbsent(owner, pin.jar)
                            require(previous == null || previous == pin.jar) {
                                "Duplicate source compile class owner $owner in $previous and ${pin.jar}"
                            }
                        }
                    }
                }
            }
            return entries
        }
    }
}
