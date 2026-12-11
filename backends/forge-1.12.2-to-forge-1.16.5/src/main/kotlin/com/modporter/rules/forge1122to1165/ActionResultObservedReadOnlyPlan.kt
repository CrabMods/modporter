package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.platforms.Gradle214NativeProjectArchiveObserver.CompilerPlan
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/**
 * Internal consumer of current normal Gradle compiler hooks; intentionally no file/JSON API.
 * The authorized launcher must supply phases only from the corresponding successful native callbacks,
 * and retain its verified build/source-control seal until this read-only proof returns.
 */
internal object ActionResultObservedReadOnlyPlan {
    data class CurrentPhase(
        val route: PlatformCoordinate,
        val root: Path,
        val sdk: Path,
        val compiler: CompilerPlan,
        val recheckAuthorizedLaunch: () -> Unit,
    )
    data class Candidate(val module: String,val sourceSet: String,val relativePath: String,
        val originalSha256: String,val postimage: String,val calls: Int)
    private data class PhaseInput(val units: Map<String,String>,val classpath: List<Path>,val digests: Map<Path,String>)

    fun plan(old: CurrentPhase,target: CurrentPhase,relativePath: String): Candidate {
        require(old.route==PlatformCoordinate("forge","1.12.2") && target.route==PlatformCoordinate("forge","1.16.5"))
        require(old.root!=target.root && old.compiler.link.module==target.compiler.link.module &&
            old.compiler.link.sourceSet=="main" && target.compiler.link.sourceSet=="main")
        ActionResultNativeAbi.provePair(old.sdk,target.sdk)
        val before=capture(old)
        val after=capture(target)
        require(before.units.keys==after.units.keys &&
            before.units.filterKeys {it!=relativePath}==after.units.filterKeys {it!=relativePath}) {
            "Only one observed source postimage may differ"
        }
        val input=before.units.getValue(relativePath)
        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(input))
        val parser=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val unit=parser.parse(input).also {require(it.isSuccessful)}.result.orElseThrow()
        require(unit.findAll(StringLiteralExpr::class.java).none {
            it.asString() in setOf("newResult","EnumActionResult","net.minecraft.util.EnumActionResult","ActionResultType")
        })
        val edits=requireNotNull(ActionResultFactoryTokenPlan.forDirectReturns(unit,{true},{true})) {
            "Unproved ActionResult source shape"
        }
        val postimage=EntityPositionTokenEdits.apply(input,emptyList(),
            edits.edits.map {Forge1122NativePlayerPositionAlias.Rename(it.range,it.old,it.replacement)})
        require(after.units.getValue(relativePath)==postimage) {
            "Current target JavaCompile source was not the exact planned postimage"
        }
        val affected=setOf(relativePath)
        val scopedBefore=ActionResultJavacPair.checkObservedGraph(before.classpath,before.units,affected,true)
        val scopedAfter=ActionResultJavacPair.checkObservedGraph(after.classpath,after.units,affected,false)
        require(scopedBefore==scopedAfter && scopedBefore.getValue(relativePath).size==edits.calls) {
            "Native generic return, enum or operand binding differs across actual compiler plans"
        }
        for ((phase,snapshot) in listOf(old to before,target to after)) {
            phase.recheckAuthorizedLaunch()
            require(snapshot.digests.all {(file,digest)->hash(file)==digest}) {
                "Actual compiler input changed after attribution"
            }
        }
        return Candidate(old.compiler.link.module,old.compiler.link.sourceSet,relativePath,
            sha(input.toByteArray(Charsets.UTF_8)),postimage,edits.calls)
    }

    private fun capture(phase: CurrentPhase): PhaseInput {
        phase.recheckAuthorizedLaunch()
        val root=phase.root
        require(root.isAbsolute && root.toRealPath()==root)
        require(phase.compiler.arguments==listOf("1.8","1.8","UTF-8","-proc:none"))
        val source=phase.compiler.sourceSha256
        require(source.isNotEmpty())
        val units=source.entries.sortedBy {it.key}.associate { (path,digest)->
            require(path.startsWith(root) && physical(path) && path.fileName.toString().endsWith(".java"))
            val bytes=Files.newInputStream(path,NOFOLLOW_LINKS).use {it.readBytes()}
            require(sha(bytes)==digest)
            root.relativize(path).toString().replace(path.fileSystem.separator,"/") to
                bytes.decodeToString(throwOnInvalidSequence=true)
        }
        val cp=phase.compiler.classpath.orderedFiles
        val external=phase.compiler.classpath.approvedExternalSha256
        val edgeFiles=phase.compiler.link.archives.associate { edge ->
            val path=root.resolve(edge.edge.relativeOutput).normalize()
            require(path.startsWith(root) && physical(path) && Files.size(path)==edge.byteCount)
            path to edge.sha256
        }
        require(edgeFiles.size==phase.compiler.link.archives.size && edgeFiles.keys.intersect(external.keys).isEmpty())
        require(phase.sdk in external && phase.sdk in cp && cp.size==cp.distinct().size &&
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
                if(file!=phase.sdk) require(!owner.startsWith("net/minecraft/") &&
                    !owner.startsWith("net/minecraftforge/")) {"An observed dependency shadows native ownership"}
            }
        }
        return PhaseInput(units,cp,source+cpHashes)
    }
    private fun physical(path: Path)= path.isAbsolute && Files.isRegularFile(path,NOFOLLOW_LINKS) && path.toRealPath()==path
    private fun hash(path: Path): String {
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
    private fun sha(bytes: ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
}

