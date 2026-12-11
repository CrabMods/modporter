package com.modporter.rules.forge1122to1165

import com.modporter.platforms.Gradle214NativeProjectArchiveObserver
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/** Shared read-only snapshot for in-process, current native JavaCompile plans. */
internal object ObservedJavaCompileSnapshot {
    data class PhaseInput(val units: Map<String,String>,val classpath: List<Path>,val digests: Map<Path,String>)

    fun capture(root: Path,sdk: Path?,compiler: Gradle214NativeProjectArchiveObserver.CompilerPlan,
        recheckAuthorizedLaunch: () -> Unit): PhaseInput {
        recheckAuthorizedLaunch()
        require(root.isAbsolute && root.toRealPath()==root)
        require(compiler.arguments==listOf("1.8","1.8","UTF-8","-proc:none"))
        val source=compiler.sourceSha256
        require(source.isNotEmpty())
        val units=source.entries.sortedBy {it.key}.associate { (path,digest)->
            require(path.startsWith(root) && physical(path) && path.fileName.toString().endsWith(".java"))
            val bytes=Files.newInputStream(path,NOFOLLOW_LINKS).use {it.readBytes()}
            require(sha(bytes)==digest)
            root.relativize(path).toString().replace(path.fileSystem.separator,"/") to
                bytes.decodeToString(throwOnInvalidSequence=true)
        }
        val cp=compiler.classpath.orderedFiles
        val external=compiler.classpath.approvedExternalSha256
        val edgeFiles=compiler.link.archives.associate { edge ->
            val path=root.resolve(edge.edge.relativeOutput).normalize()
            require(path.startsWith(root) && physical(path) && Files.size(path)==edge.byteCount)
            path to edge.sha256
        }
        require(edgeFiles.size==compiler.link.archives.size && edgeFiles.keys.intersect(external.keys).isEmpty())
        require((sdk==null || sdk in external && sdk in cp) && cp.size==cp.distinct().size &&
            cp.toSet()==external.keys+edgeFiles.keys)
        val cpHashes=external+edgeFiles
        require(cpHashes.all {(path,digest)->hash(path)==digest})
        val seen=mutableSetOf<String>()
        for (file in cp) JarFile(file.toFile()).use {jar->
            val manifest=jar.manifest?.mainAttributes
            require(manifest?.getValue(Attributes.Name.CLASS_PATH)==null &&
                !manifest?.getValue("Multi-Release").equals("true",ignoreCase=true))
            jar.stream().filter { !it.isDirectory && it.name.endsWith(".class") }.forEach {entry->
                val owner=entry.name
                require(!owner.startsWith("META-INF/versions/") && seen.add(owner))
                if(file!=sdk) require(!owner.startsWith("net/minecraft/") &&
                    !owner.startsWith("net/minecraftforge/")) {"An observed dependency shadows native ownership"}
            }
        }
        return PhaseInput(units,cp,source+cpHashes)
    }
    private fun physical(path: Path)= path.isAbsolute && Files.isRegularFile(path,NOFOLLOW_LINKS) && path.toRealPath()==path
    fun hash(path: Path): String {
        require(physical(path))
        val digest=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use {stream->
            val b=ByteArray(65536)
            while(true) {
                val n=stream.read(b)
                if(n<0) break
                digest.update(b,0,n)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
    fun sha(bytes: ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
