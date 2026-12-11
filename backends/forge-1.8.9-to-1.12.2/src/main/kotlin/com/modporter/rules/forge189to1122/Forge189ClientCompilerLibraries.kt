package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

/** Explicit compiler-only role pins from Mojang's 1.8.9 and 1.12.2 Linux client manifests. */
internal object Forge189ClientCompilerLibraries {
    private data class Role(val name: String, val length: Long, val sha256: String, val selfIndex: Boolean = false)
    private val lwjgl = Role("lwjgl-2.9.4-nightly-20150209.jar", 1047168,
        "833e721817f70d1445eec13d8ce5a86e12af70efac5014356302e2bbc68b3fe2")
    private val old = listOf(
        Role("log4j-api-2.0-beta9.jar", 108161, "eb0ca9bdd938f80711152a758d6bc331a8b0d769199d457294dc67ed03f73498"),
        Role("netty-all-4.0.23.Final.jar", 1779991, "50510e9c9874b539b98ef931fe7eeeb002f6b5b1976ea37669b9493426294561", true),
        lwjgl
    )
    private val target = listOf(
        Role("log4j-api-2.8.1.jar", 228859, "1205ab764b1326f7d96d99baa4a4e12614599bf3d735790947748ee116511fa2"),
        Role("netty-all-4.1.9.Final.jar", 3511093, "fd5ad66cdd0a496d281b26c699f4511da7c3f95083659ebb7bae22dab876581a", true),
        lwjgl
    )
    const val roleCount = 3
    const val version = "forge189-1122-linux-client-compile-support-v1"

    fun verify(oldSdk:Path,targetSdk:Path,oldInputs:List<Path>,targetInputs:List<Path>): Pair<List<Path>,List<Path>> {
        require(oldInputs.size == roleCount && targetInputs.size == roleCount) {
            "Client compiler support needs exactly three ordered libraries for each side"
        }
        val left = verifySide(oldSdk, "old", old, oldInputs)
        val right = verifySide(targetSdk, "target", target, targetInputs)
        return left to right
    }

    private fun verifySide(sdk:Path, side:String, roles:List<Role>, inputs:List<Path>):List<Path> {
        val classes = mutableSetOf<String>()
        JarFile(sdk.toFile(), false).use { file ->
            file.stream().filter { it.name.endsWith(".class") }.forEach {
                require(classes.add(it.name)) { "Named $side SDK has a duplicate class entry" }
            }
        }
        for ((role, library) in roles.zip(inputs)) {
            require(library.isAbsolute && library.normalize() == library && library.toRealPath() == library &&
                Files.isRegularFile(library, NOFOLLOW_LINKS) && library.fileName.toString() == role.name) {
                "Expected canonical physical $side compiler library ${role.name}"
            }
            require(Files.size(library) == role.length && digest(library) == role.sha256) {
                "$side compiler library pin mismatch: ${role.name}"
            }
            JarFile(library.toFile(), false).use { file ->
                val attr = file.manifest?.mainAttributes
                require(attr?.getValue("Class-Path") == null && attr?.getValue("Multi-Release") == null) {
                    "Alternate class loading in $side compiler library ${role.name}"
                }
                val index = file.getJarEntry("META-INF/INDEX.LIST")
                if (role.selfIndex && index != null) {
                    val indexBytes = file.getInputStream(index).use { it.readNBytes(262145) }
                    require(indexBytes.size <= 262144) { "Unbounded compiler library jar index" }
                    val text = indexBytes.toString(Charsets.US_ASCII).replace("\r\n","\n").trimEnd()
                    val sections = text.split(Regex("\\n\\n+"))
                    require(sections.size == 2 && sections[0] == "JarIndex-Version: 1.0" &&
                        sections[1].substringBefore('\n') == role.name) {
                        "$side Netty index references a location other than its exact self archive"
                    }
                } else require(index == null) { "Unexpected jar index in $side compiler library ${role.name}" }
                file.stream().forEach { entry ->
                    require(!entry.name.startsWith("META-INF/versions/",ignoreCase=true)) {
                        "Version overlay in $side compiler library ${role.name}"
                    }
                    if (entry.name.endsWith(".class")) {
                        require(!entry.name.startsWith("net/minecraft/") && !entry.name.startsWith("net/minecraftforge/") &&
                            !entry.name.startsWith("java/") && !entry.name.startsWith("javax/") && classes.add(entry.name)) {
                            "$side compiler library contains a stock or duplicate class entry: ${entry.name}"
                        }
                    }
                }
            }
        }
        return listOf(sdk) + inputs
    }

    private fun digest(path:Path):String {
        val hash = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                hash.update(buffer,0,n)
            }
        }
        return HexFormat.of().formatHex(hash.digest())
    }
}
