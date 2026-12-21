package com.modporter.rules.forge1122to1165

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream

/** Outside-project launcher authorization for exact compile-time symbols, not an artifact dependency. */
internal class NativeRegistryCompanionProjection private constructor(
    val scope:NativeRegistryCompilerCompanions.Scope,
    private val projection:Path?,
    private val snapshots:Map<Path,String>,
):AutoCloseable {
    fun classpath(stock:List<Path>)=if(projection==null)stock else stock+listOf(projection)
    fun verifyUnchanged()=snapshots.forEach { (path,wanted) ->
        require(canonical(path) && sha(path)==wanted) {"Registry compiler companion bytes changed"}
    }
    override fun close(){if(projection!=null)Files.deleteIfExists(projection)}

    companion object {
        const val ENV="MODPORTER_FORGE1122_EVENT_INJECTED_REGISTRY_COMPANIONS"
        private val name=Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
        private val field=Regex("[A-Za-z_$][A-Za-z0-9_$]*")
        private val staticImport=Regex("(?m)^\\h*import\\h+static\\h+([A-Za-z_$][A-Za-z0-9_$.]*)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\h*;")
        private fun canonical(path:Path)=path.isAbsolute&&Files.isRegularFile(path,NOFOLLOW_LINKS)&&path.toRealPath()==path
        private fun sha(path:Path):String {
            val md=MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path,NOFOLLOW_LINKS).use { input ->
                val buffer=ByteArray(65536)
                while(true){val n=input.read(buffer);if(n<0)break;if(n>0)md.update(buffer,0,n)}
            }
            return HexFormat.of().formatHex(md.digest())
        }

        fun open(setting:String?, project:Path, root:Path, file:Path, raw:String):NativeRegistryCompanionProjection {
            if(setting==null)return NativeRegistryCompanionProjection(NativeRegistryCompilerCompanions.Scope.empty(),null,emptyMap())
            val manifest=Path.of(setting)
            require(canonical(manifest)&&!manifest.startsWith(project)&&Files.size(manifest)<=8192)
            val snapshots=linkedMapOf(manifest to sha(manifest))
            val owners=linkedMapOf<String,String>()
            val exactClasses=linkedMapOf<String,ByteArray>()
            val lines=Files.readAllLines(manifest).filter { it.isNotBlank()&&!it.startsWith("#") }
            require(lines.size<=8)
            for(line in lines){
                val parts=line.split('\t')
                require(parts.size==4&&parts[0].matches(Regex("[0-9a-f]{64}"))&&name.matches(parts[2])&&field.matches(parts[3]))
                val archive=Path.of(parts[1]);val owner=parts[2]
                require(canonical(archive)&&!archive.startsWith(project)&&Files.size(archive)<=64L*1024*1024)
                require(!owner.startsWith("net.minecraft.")&&!owner.startsWith("net.minecraftforge.")&&!owner.startsWith("java."))
                require(!owners.contains(owner))
                val expected=snapshots.putIfAbsent(archive,parts[0])
                require(if(expected==null)sha(archive)==parts[0] else expected==parts[0])
                val relative=owner.replace('.','/')
                require(!Files.exists(root.resolve("$relative.java"),NOFOLLOW_LINKS)) {"A source declaration cannot be replaced by an older compiler constant pin"}
                JarFile(archive.toFile()).use{ jar ->
                    val pinned=jar.stream().filter{!it.isDirectory&&it.name=="$relative.class"}.toList()
                    require(pinned.size==1&&pinned[0].size in 1..256L*1024)
                    exactClasses["$relative.class"]=jar.getInputStream(pinned[0]).use{it.readNBytes(256*1024+1)}
                    require(exactClasses.getValue("$relative.class").size.toLong()==pinned[0].size)
                }
                owners[owner]=parts[3]
            }
            val sources=linkedMapOf<String,String>()
            for (match in staticImport.findAll(raw)) {
                val owner=match.groupValues[1]
                if(!name.matches(owner)||owner in owners)continue
                val path=root.resolve(owner.replace('.','/')+".java")
                if(!Files.exists(path,NOFOLLOW_LINKS)||path==file)continue
                require(canonical(path)&&path.startsWith(root)&&Files.size(path)<=8192&&sources.size<8)
                val content=Files.readString(path)
                require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(content)&&!content.any{Character.isIdentifierIgnorable(it)})
                snapshots[path]=sha(path)
                sources[owner]=content
            }
            val scope=NativeRegistryCompilerCompanions.Scope(sources.toMap(),owners.toMap())
            if(exactClasses.isEmpty())return NativeRegistryCompanionProjection(scope,null,snapshots.toMap())
            val projection=Files.createTempFile("modporter-compiler-constant-", ".jar")
            try {
                val jar=ByteArrayOutputStream()
                JarOutputStream(jar).use { out ->
                    for((path,bytes) in exactClasses){
                        val entry=JarEntry(path);entry.time=0L;out.putNextEntry(entry)
                        out.write(bytes);out.closeEntry()
                    }
                }
                Files.write(projection,jar.toByteArray())
                return NativeRegistryCompanionProjection(scope,projection,snapshots.toMap()).also{it.verifyUnchanged()}
            } catch (e:Exception) {
                Files.deleteIfExists(projection);throw e
            }
        }
    }
}
