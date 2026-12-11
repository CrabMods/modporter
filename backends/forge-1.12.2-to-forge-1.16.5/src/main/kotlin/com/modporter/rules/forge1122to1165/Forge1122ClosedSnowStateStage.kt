package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.expr.FieldAccessExpr
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/** An explicit stock-state specialization inside the existing StateProperties pass. */
internal class Forge1122ClosedSnowStateStage(
    private val sourceSetting: String?,
    private val targetSetting: String,
    private val guavaSetting: String?,
    private val extraRootSetting: String?,
    private val sourceRoot: Path,
) {
    data class Plan(val file: Path, val before: ByteArray, val after: String)
    private data class Pins(val source: Path,val target: Path,val guava: Path, val extraRoots: List<PinnedSourceRoots>)
    private val pins by lazy {
        val original = Path.of(requireNotNull(sourceSetting) { "exact original Forge ABI required" })
        val target = Path.of(targetSetting)
        val guava = Path.of(requireNotNull(guavaSetting) { "exact Snow profile Guava ABI required" })
        Pins(original,target,guava,PinnedSourceRoots.read(extraRootSetting)).also(::verify)
    }

    fun plan(file: Path, before: ByteArray, raw: String): Plan {
        require(file.toRealPath() == file && Files.isRegularFile(file, NOFOLLOW_LINKS))
        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)) { "escaped native state tokens are held" }
        val p=pins
        val old=SnowStateJavacPair.inspect(listOf(p.source,p.guava),file.fileName.toString(),raw,true)
        val edits=old.edits().sortedByDescending { it.start() }
        require(edits.isNotEmpty())
        var ceiling=raw.length
        val out=StringBuilder(raw)
        for (edit in edits) {
            require(edit.end()<=ceiling && raw.substring(edit.start(),edit.end())==edit.expected())
            out.replace(edit.start(),edit.end(),edit.replacement())
            ceiling=edit.start()
        }
        val after=out.toString()
        val target=SnowStateJavacPair.inspect(listOf(p.target,p.guava),file.fileName.toString(),after,false)
        require(old.unchangedCalls()==target.unchangedCalls() && old.nativeSites()==target.nativeSites()) {
            "target consumer binding changed outside the closed stock state operations"
        }
        return Plan(file,before,after)
    }

    fun install(plan: Plan) {
        verify(pins)
        val file=plan.file
        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(plan.before)
        require(unchanged()) { "original Snow state source changed" }
        val temp=Files.createTempFile(file.parent,".modporter-snow-state-",".stage")
        try {
            Files.writeString(temp,plan.after,UTF_8)
            Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
            require(unchanged()) { "original Snow state source changed before install" }
            Files.move(temp,file,ATOMIC_MOVE,REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun verify(p: Pins) {
        require(p.source.isAbsolute && p.source.toRealPath()==p.source && Files.isRegularFile(p.source,NOFOLLOW_LINKS))
        require(Forge1122StatePropertiesPass.verifyAbi(p.source.toString())==p.source)
        JarFile(p.source.toFile()).use {jar -> require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
        pin(p.target,TARGET_SHA)
        pin(p.guava,GUAVA_SHA)
        val occupants=mapOf(
            "net.minecraft.block" to setOf("Block","Blocks","BlockSnow","SnowBlock","BlockState"),
            "net.minecraft.init" to setOf("Blocks"),
            "net.minecraft.block.state" to setOf("IBlockState"),
            "net.minecraft.block.properties" to setOf("PropertyInteger","IProperty"),
            "net.minecraft.state" to setOf("StateHolder","IntegerProperty","Property")
        )
        Forge1122NativeOwnerSourceGuard.check(sourceRoot,occupants)
        p.extraRoots.forEach { it.verify();Forge1122NativeOwnerSourceGuard.check(it.root,occupants) }
    }

    private fun pin(path: Path,digest:String) {
        require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS))
        val md=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use { input ->
            val buf=ByteArray(65536)
            while(true) { val n=input.read(buf); if(n<0)break; if(n>0) md.update(buf,0,n) }
        }
        require(HexFormat.of().formatHex(md.digest())==digest) { "unexpected Snow profile ABI bytes" }
        JarFile(path.toFile()).use {jar -> require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.closed-stock-snow-state"
        const val TARGET_ENV="MODPORTER_FORGE1122_SNOW_TARGET_ABI"
        const val GUAVA_ENV="MODPORTER_FORGE1122_SNOW_GUAVA_ABI"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        private const val GUAVA_SHA="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"

        // Discovery only. Typed original and target compilation prove authority; lexical
        // suspicion routes through HOLD rather than the older unpaired state-name rewrite.
        fun candidate(raw:String):Boolean {
            if (Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)) return true
            if ("BlockSnow" !in raw && "SNOW_LAYER" !in raw) return false
            val unit=runCatching { StaticJavaParser.parse(raw) }.getOrNull() ?: return true
            return unit.imports.any { it.nameAsString==SnowStateJavacPair.OLD_KEY_OWNER ||
                it.nameAsString.startsWith("${SnowStateJavacPair.OLD_KEY_OWNER}.") } ||
                unit.findAll(FieldAccessExpr::class.java).any {
                    (it.nameAsString=="SNOW_LAYER" && it.scope.toString().substringAfterLast('.')=="Blocks") ||
                    (it.nameAsString=="LAYERS" && it.scope.toString().substringAfterLast('.')=="BlockSnow")
                }
        }
    }
}
