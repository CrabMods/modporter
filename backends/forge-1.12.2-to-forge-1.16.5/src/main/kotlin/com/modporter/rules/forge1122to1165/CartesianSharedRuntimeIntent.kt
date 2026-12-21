package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Recognizes the initial small single-project dependency declaration. It never runs a Gradle
 * build or claims loader installation. Complex build graphs require a trusted native observer.
 */
internal object CartesianSharedRuntimeIntent {
    const val RUNTIME_ENV="MODPORTER_FORGE1122_CARTESIAN_SHARED_ABI"
    const val MOD_ID="modporter_legacy1122_compat"
    private fun plainGradle(runtimeEnv:String)=Regex(
        """\s*apply\s+plugin:\s*'net\.minecraftforge\.gradle\.forge'\s*""" +
            """minecraft\s*\{\s*version\s*=\s*"1\.12\.2-14\.23\.(?:4|5)\.\d+"\s*\}\s*""" +
            """dependencies\s*\{\s*compileOnly\s+files\(System\.getenv\("${Regex.escape(runtimeEnv)}"\)\)\s*\}\s*"""
    )
    private val keyValue=Regex("""([A-Za-z][A-Za-z0-9]*)\s*=\s*(.+)""")
    private val projectId=Regex("""[a-z][a-z0-9_]{1,63}""")
    private val quoted=Regex(""""([^"\\\r\n]*)"""")

    internal data class Intent(val build:Path,val manifest:Path,val buildBytes:ByteArray,val manifestBytes:ByteArray) {
        fun unchanged()=build.toRealPath()==build && manifest.toRealPath()==manifest &&
            Files.readAllBytes(build).contentEquals(buildBytes) && Files.readAllBytes(manifest).contentEquals(manifestBytes)
    }

    fun inspect(root:Path,runtime:Path):Intent =
        inspectExternal(root,runtime,RUNTIME_ENV,MOD_ID,"1.0.0")

    internal fun inspectExternal(root:Path,runtime:Path,runtimeEnv:String,modId:String,version:String):Intent {
        require(Regex("[A-Z][A-Z0-9_]*").matches(runtimeEnv) && projectId.matches(modId) &&
            Regex("[0-9]+[.][0-9]+[.][0-9]+").matches(version))
        require(!runtime.startsWith(root)) {"shared compatibility artifact must remain outside each migrated project"}
        require(!Files.exists(root.resolve("settings.gradle"),NOFOLLOW_LINKS) &&
            !Files.exists(root.resolve("settings.gradle.kts"),NOFOLLOW_LINKS) &&
            !Files.exists(root.resolve("build.gradle.kts"),NOFOLLOW_LINKS)) {
            "unobserved multi-module or non-plain build dependency"
        }
        fun fixed(path:Path):ByteArray {
            require(Files.isRegularFile(path,NOFOLLOW_LINKS) && path.toRealPath()==path && Files.size(path)<65536L) {
                "missing ordinary compile-only/shared mod declaration: ${path.fileName}"
            }
            return Files.readAllBytes(path)
        }
        val build=root.resolve("build.gradle")
        val descriptor=root.resolve("src/main/resources/META-INF/mods.toml")
        val buildBytes=fixed(build)
        val manifestBytes=fixed(descriptor)
        require(plainGradle(runtimeEnv).matches(buildBytes.decodeToString(throwOnInvalidSequence=true))) {
            "the plain project must declare verified shared compatibility as external compileOnly, not bundling it"
        }
        val sections=linkedMapOf<String,MutableMap<String,String>>("" to mutableMapOf())
        var active=""
        for(line in manifestBytes.decodeToString(throwOnInvalidSequence=true).lineSequence()) {
            val text=line.trim()
            if(text.isEmpty() || text.startsWith("#"))continue
            if(text.startsWith("[[") && text.endsWith("]]")) {
                active=text.substring(2,text.length-2)
                require(active=="mods" || active.startsWith("dependencies.") && projectId.matches(active.removePrefix("dependencies.")))
                require(sections.put(active,mutableMapOf())==null)
            } else {
                val valLine=keyValue.matchEntire(text) ?: error("unproved mods.toml metadata layout")
                val (key,value)=valLine.destructured
                require(value=="true" || value=="false" || quoted.matches(value))
                require(sections.getValue(active).put(key,value)==null)
            }
        }
        val app=sections.getValue("mods")
        val id=quoted.matchEntire(app["modId"].orEmpty())?.groupValues?.get(1)
        require(id!=null && id!=modId && projectId.matches(id)) {"missing unrelated consuming mod id"}
        val general=sections.getValue("")
        require(general["modLoader"]=="\"javafml\"" && general["loaderVersion"]=="\"[36,37)\"")
        require(sections.keys==setOf("","mods","dependencies.$id"))
        require(sections["dependencies.$id"]==mapOf(
            "modId" to "\"$modId\"",
            "mandatory" to "true",
            "versionRange" to "\"[$version]\"",
            "ordering" to "\"AFTER\"",
            "side" to "\"BOTH\""
        )) {"missing explicit shared-runtime identity/version dependency"}
        return Intent(build,descriptor,buildBytes,manifestBytes)
    }
}
