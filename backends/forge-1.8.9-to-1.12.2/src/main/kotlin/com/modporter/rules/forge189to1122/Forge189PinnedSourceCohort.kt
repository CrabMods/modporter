package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.jar.JarFile

/** Shared, physical Java graph and client compiler-only roles. No implicit path resolution. */
internal object Forge189PinnedSourceCohort {
    private const val oldSdk="0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
    private const val targetSdk="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
    private const val guavaOld="8c36a80ea613d0b6b8040a17cf837c5bbe3677bc1b06a058a6c174fdb787ebbc"
    private const val guavaTarget="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"

    fun compilerPair(lines: List<String>, profile: String): Pair<List<Path>, List<Path>> {
        require(lines.size == 12 && lines[0] == profile && lines[3] == Forge189ClientCompilerLibraries.version) {
            "Expected the typed profile, two named SDKs, six compiler roles and two Guava pins"
        }
        val p=lines.take(12).drop(1).mapIndexedNotNull { i,s -> if(i==2) null else Path.of(s) }
        val old=pin(p[0],oldSdk)
        val target=pin(p[1],targetSdk)
        val cps=Forge189ClientCompilerLibraries.verify(old,target,p.subList(2,5),p.subList(5,8))
        return (cps.first + listOf(pin(p[8],guavaOld))) to (cps.second + listOf(pin(p[9],guavaTarget)))
    }

    fun inventory(root: Path): Pair<Map<Path,String>,Map<Path,String>> {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Nonphysical project" }
        val units = linkedMapOf<Path,String>()
        val controls = linkedMapOf<Path,String>()
        var size = 0L
        Files.walk(root).use { files ->
            files.sorted().forEach { p ->
                require(!Files.isSymbolicLink(p)) { "Nonphysical source or repository link" }
                if (!Files.isRegularFile(p, NOFOLLOW_LINKS)) return@forEach
                val name = p.fileName.toString().lowercase(java.util.Locale.ROOT)
                val rel = root.relativize(p).joinToString("/")
                if (rel in ForgeObservedJavaInventory.controlNames) {
                    require(Files.size(p) <= 1048576) { "Build input too large for bounded comparison" }
                    controls[p] = ForgeObservedJavaInventory.sha256(Files.readAllBytes(p))
                } else {
                    require(name !in setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
                        "pom.xml") && !name.endsWith(".kt") && !name.endsWith(".scala") && !name.endsWith(".groovy")) {
                        "Alternate JVM/build source topology is outside the physical Java cohort"
                    }
                    if (name.endsWith(".java")) {
                        require(p.startsWith(root.resolve("src/main/java")) && units.size < 256) { "Alternate or oversized Java topology" }
                        size += Files.size(p)
                        require(size <= 4194304) { "Java cohort exceeds byte limit" }
                        units[p] = Forge189SourcePreimage.capture(p).text
                    }
                }
            }
        }
        require(!Files.exists(root.resolve("buildSrc"),NOFOLLOW_LINKS)) { "Alternate Gradle build source topology" }
        return units to controls
    }

    fun pin(p:Path,sha:String):Path {
        require(p.isAbsolute && p.normalize()==p && p.toRealPath()==p && Files.isRegularFile(p,NOFOLLOW_LINKS) &&
            Files.size(p) <= 40000000) { "Noncanonical compiler input" }
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        Files.newInputStream(p,NOFOLLOW_LINKS).use { stream ->
            val b=ByteArray(65536)
            while(true) {
                val n=stream.read(b)
                if (n<0) break
                digest.update(b,0,n)
            }
        }
        require(java.util.HexFormat.of().formatHex(digest.digest())==sha) { "Pinned math compiler input digest mismatch" }
        JarFile(p.toFile(),false).use { j ->
            val attrs=j.manifest?.mainAttributes
            require(attrs?.getValue("Class-Path")==null && attrs?.getValue("Multi-Release")==null &&
                j.getJarEntry("META-INF/INDEX.LIST")==null) { "Implicit compiler classpath is unsupported" }
        }
        return p
    }
}
