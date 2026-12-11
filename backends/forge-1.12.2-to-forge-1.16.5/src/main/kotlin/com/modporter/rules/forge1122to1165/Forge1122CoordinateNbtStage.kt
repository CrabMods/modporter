package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.expr.MethodCallExpr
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

/** An explicit three-key coordinate specialization inside the existing compound pass. */
internal class Forge1122CoordinateNbtStage(
    private val sourceSetting: String?,
    private val targetSetting: String,
    private val guavaSetting: String?,
    private val extraRootSetting: String?,
    private val sourceRoot: Path,
) {
    data class Plan(val file: Path, val before: ByteArray, val after: String, val borrowed: Boolean = false)
    private data class Pins(val source: Path,val target: Path,val guava: Path, val extraRoots: List<PinnedSourceRoots>)
    private val pins by lazy {
        val original = Path.of(requireNotNull(sourceSetting) { "exact original Forge ABI required" })
        val target = Path.of(targetSetting)
        val guava = Path.of(requireNotNull(guavaSetting) { "exact NBT coordinate profile Guava ABI required" })
        Pins(original,target,guava,PinnedSourceRoots.read(extraRootSetting)).also(::verify)
    }

    fun plan(file: Path, before: ByteArray, raw: String): Plan {
        require(file.toRealPath() == file && Files.isRegularFile(file, NOFOLLOW_LINKS))
        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)) { "escaped native coordinate tokens are held" }
        val p=pins
        val old=NbtPositionJavacPair.inspect(listOf(p.source,p.guava),file.fileName.toString(),raw,true)
        val edits=old.edits().sortedByDescending { it.start() }
        require(edits.isNotEmpty())
        var ceiling=raw.length
        val out=StringBuilder(raw)
        for (edit in edits) {
            require(edit.end()<=ceiling && raw.substring(edit.start(),edit.end())==edit.original())
            out.replace(edit.start(),edit.end(),edit.replacement())
            ceiling=edit.start()
        }
        val after=out.toString()
        val target=NbtPositionJavacPair.inspect(listOf(p.target,p.guava),file.fileName.toString(),after,false)
        require(old.surrounding()==target.surrounding() && old.sites()==target.sites()) {
            "target consumer binding changed outside the closed native coordinate operations"
        }
        return Plan(file,before,after)
    }

    fun planBorrowed(file: Path,before: ByteArray,raw: String): Plan {
        require(file.toRealPath()==file && Files.isRegularFile(file,NOFOLLOW_LINKS))
        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)) {"Escaped borrowed coordinate tokens are held"}
        val p=pins
        guardBorrowed(p)
        val legacy=BorrowedCoordinateNbtJavacPair.inspect(listOf(p.source,p.guava),file.fileName.toString(),raw,true)
        val patch=legacy.edits().sortedByDescending { it.start() }
        require(patch.isNotEmpty())
        var ceiling=raw.length
        val out=StringBuilder(raw)
        for(edit in patch) {
            require(edit.end()<=ceiling && raw.substring(edit.start(),edit.end())==edit.original())
            out.replace(edit.start(),edit.end(),edit.replacement())
            ceiling=edit.start()
        }
        val body=out.toString()
        val target=BorrowedCoordinateNbtJavacPair.inspect(listOf(p.target,p.guava),file.fileName.toString(),body,false)
        require(legacy.sites()==target.sites() && legacy.unchanged()==target.unchanged()) {
            "Borrowed coordinate caller type, operand or boundary changed"
        }
        return Plan(file,before,body,true)
    }

    private fun guardBorrowed(p: Pins) {
        val owners=mapOf("net.minecraft.item" to setOf("ItemStack"),
            "net.minecraftforge.common.util" to setOf("Constants"))
        Forge1122NativeOwnerSourceGuard.check(sourceRoot,owners)
        p.extraRoots.forEach { it.verify();Forge1122NativeOwnerSourceGuard.check(it.root,owners) }
    }

    fun install(plan: Plan) {
        verify(pins)
        if(plan.borrowed)guardBorrowed(pins)
        val file=plan.file
        fun unchanged()=file.toRealPath()==file && Files.readAllBytes(file).contentEquals(plan.before)
        require(unchanged()) { "original NBT coordinate source changed" }
        val temp=Files.createTempFile(file.parent,".modporter-nbt-coordinate-",".stage")
        try {
            Files.writeString(temp,plan.after,UTF_8)
            Files.setPosixFilePermissions(temp,Files.getPosixFilePermissions(file,NOFOLLOW_LINKS))
            require(unchanged()) { "original NBT coordinate source changed before install" }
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
            "net.minecraft.nbt" to setOf("NBTUtil","NBTTagCompound","CompoundNBT","NBTBase","INBT"),
            "net.minecraft.util.math" to setOf("BlockPos")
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
        require(HexFormat.of().formatHex(md.digest())==digest) { "unexpected NBT coordinate profile ABI bytes" }
        JarFile(path.toFile()).use {jar -> require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null)}
    }

    companion object {
        const val RULE="forge1122-1165.closed-native-nbt-position"
        const val BORROWED_RULE="forge1122-1165.borrowed-stack-coordinate-read"
        const val BORROWED_TARGET_ENV="MODPORTER_FORGE1122_NBT_STACK_POS_TARGET_ABI"
        const val BORROWED_GUAVA_ENV="MODPORTER_FORGE1122_NBT_STACK_POS_GUAVA_ABI"
        const val TARGET_ENV="MODPORTER_FORGE1122_NBTPOS_TARGET_ABI"
        const val GUAVA_ENV="MODPORTER_FORGE1122_NBTPOS_GUAVA_ABI"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        private const val GUAVA_SHA="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"

        // Discovery only. Typed original and target compilation prove authority; lexical
        // suspicion routes through HOLD rather than the older unpaired compound-name rewrite.
        fun candidateBorrowed(raw:String):Boolean {
            if(Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw))return true
            val coordinate=setOf("getPosFromTag","createPosTag")
            val attached=setOf("getTagCompound","setTagCompound","getOrCreateTag")
            if(coordinate.none {it in raw} || attached.none {it in raw})return false
            val unit=runCatching { StaticJavaParser.parse(raw) }.getOrNull() ?: return true
            val calls=unit.findAll(MethodCallExpr::class.java).map {it.nameAsString}.toSet() +
                unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).map {it.identifier}
            return calls.any {it in coordinate} && calls.any {it in attached}
        }

        fun candidate(raw:String):Boolean {
            if (Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)) return true
            val names=setOf("getPosFromTag","createPosTag")
            if(names.none {it in raw}) return false
            val unit=runCatching { StaticJavaParser.parse(raw) }.getOrNull() ?: return true
            return unit.imports.any {i -> i.isStatic && i.nameAsString.startsWith(NbtPositionJavacPair.UTILITY+".") &&
                (i.isAsterisk || i.nameAsString.substringAfterLast('.') in names) } ||
                unit.findAll(MethodCallExpr::class.java).any {it.nameAsString in names} ||
                unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {it.identifier in names}
        }
    }
}
