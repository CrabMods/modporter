package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

/** Delivers one already-registered target source unit plus its original authored update callback. */
internal class Forge1122TileTickForwardingStage(
    private val candidate: Path,
    private val output: Path,
    private val oldAbi: String?=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String?=System.getenv(TARGET_ENV),
    private val targetLibraries: String?=System.getenv(LIBRARIES_ENV),
): ProjectScopedPass {
    override val name="Forge tile tick forwarding source stage"
    override val order=0
    override val migratesBuildRoot=true
    override fun analyze(projectDir:Path)=stage(projectDir,false)
    override fun apply(projectDir:Path)=stage(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private fun stage(projectDir:Path,write:Boolean):PassResult=try {
        val root=projectDir.toRealPath()
        val sourceRoot=root.resolve("src/main/java")
        require(sourceRoot.toRealPath()==sourceRoot && Files.isDirectory(sourceRoot,NOFOLLOW_LINKS))
        require(candidate.isAbsolute && candidate.toRealPath()==candidate && Files.isRegularFile(candidate,NOFOLLOW_LINKS)
            && !candidate.startsWith(root) && !candidate.startsWith(output)) { "Use a separate explicit target Java source candidate." }
        require(output.isAbsolute && output.normalize()==output && output.parent.toRealPath()==output.parent &&
            !output.startsWith(root) && !Files.exists(output,NOFOLLOW_LINKS)) { "Use a new external stage output directory." }
        val leaf=candidate.fileName.toString()
        require(leaf.matches(Regex("[A-Za-z_][A-Za-z0-9_]*\\.java"))) { "Expected one standalone Java source unit." }
        val targetBytes=Files.readAllBytes(candidate)
        val text=targetBytes.decodeToString(throwOnInvalidSequence=true)
        val allPackages=PACKAGE.findAll(text).toList()
        require(allPackages.size<=1 && !Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(text)) { "Unstable target source spelling." }
        val pkg=allPackages.singleOrNull()?.groupValues?.get(1)
        val within=(pkg?.replace('.','/')?.plus("/") ?: "")+leaf
        val source=sourceRoot.resolve(within)
        require(source.toRealPath()==source && Files.isRegularFile(source,NOFOLLOW_LINKS)) { "Original author unit not found at the same package-relative source path." }
        val oldBytes=Files.readAllBytes(source)
        val oldText=oldBytes.decodeToString(throwOnInvalidSequence=true)
        require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(oldText)) { "Unstable original source spelling." }
        val old=Path.of(requireNotNull(oldAbi) {"Exact old ABI is required."})
        val target=Path.of(requireNotNull(targetAbi) {"Exact target ABI is required."})
        val libraries=Path.of(requireNotNull(targetLibraries) {"Exact target compiler support is required."})
        val eventBus=System.getenv(EVENTBUS_ENV)?.let(Path::of)
        fun verify() {
            pin(old,OLD_SHA);pin(target,TARGET_SHA);pin(libraries,LIBRARIES_SHA)
            eventBus?.let{pin(it,EVENTBUS_SHA)}
            Forge1122NativeOwnerSourceGuard.check(sourceRoot,mapOf(
                "net.minecraft.tileentity" to setOf("TileEntity","TileEntityType","ITickableTileEntity"),
                "net.minecraft.util" to setOf("ITickable","ResourceLocation"),
                "net.minecraft.util.registry" to setOf("Registry"),
                "net.minecraftforge.fml.common.registry" to setOf("GameRegistry"),
                "net.minecraftforge.registries" to setOf("DeferredRegister","ForgeRegistries"),
                "net.minecraftforge.fml" to setOf("RegistryObject"),
                "net.minecraftforge.fml.javafmlmod" to setOf("FMLJavaModLoadingContext")))
            require(source.toRealPath()==source && candidate.toRealPath()==candidate
                && Files.readAllBytes(source).contentEquals(oldBytes) && Files.readAllBytes(candidate).contentEquals(targetBytes)) {
                "A source witness changed while the stage was selected."
            }
        }
        verify()
        val plan=NativeTileTickForwardingJavacPair.plan(listOf(old),listOfNotNull(target,libraries,eventBus),leaf,oldText,text)
        require(plan.registryForm()!="forge-deferred" || eventBus!=null) { "Exact target native event bus ABI is required for deferred registration." }
        require(plan.owner()==(pkg?.plus(".") ?: "")+leaf.removeSuffix(".java")) { "Target nominal owner differs from the paired path." }
        val destination=output.resolve("src/main/java").resolve(within)
        val checksum=sha(plan.output().toByteArray(Charsets.UTF_8))
        if(write){
            verify()
            val writes=ConfigBootstrapOwnedWrites()
            try {
                writes.createDirectory(output)
                var path=output
                for(segment in output.relativize(destination.parent)){
                    path=path.resolve(segment)
                    writes.createDirectory(path)
                }
                writes.createText(destination,plan.output())
                writes.createText(output.resolve("TILE-TICK-FORWARDING.tsv"),
                    "TILE_TICK_FORWARDING_V1\nowner\t${plan.owner()}\nregistry_id\t${plan.key()}\nregistry_shape\t${plan.registryForm()}\n"+
                    "original_sha256\t${sha(oldBytes)}\ntarget_input_sha256\t${sha(targetBytes)}\noutput_sha256\t$checksum\n"+
                    "source_proof\tDUAL_JAVAC\nruntime_registration_and_world_tick\tHELD\n")
            }catch(error:Exception){
                writes.rollback(error)
                throw error
            }
        }
        PassResult(name,listOf(Change(destination,1,"Forward native tick() to the original public update()",
            "Matched original callback and target registry constructor",checksum,Confidence.HIGH,RULE)),
            notes=listOf(ReportNote("Tile tick forwarding", "Source bridge only. The supplied target block and registry setup remain unchanged; native registration and world scheduling have not been validated.")))
    } catch(error:Exception){ PassResult(name,emptyList(),errors=listOf(error.message ?: error.javaClass.simpleName)) }

    private fun pin(path:Path,expected:String) {
        require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS))
        val digest=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use { input ->
            val buf=ByteArray(65536)
            while(true){val n=input.read(buf);if(n<0)break;if(n>0)digest.update(buf,0,n)}
        }
        require(HexFormat.of().formatHex(digest.digest())==expected) { "Unexpected tick forwarding compiler ABI composition." }
        JarFile(path.toFile()).use { require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null) }
    }
    private fun sha(data:ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))

    companion object {
        const val RULE="forge1122-1165.native-tile-tick-forwarding"
        const val TARGET_ENV="MODPORTER_FORGE1122_TILE_TICK_TARGET_ABI"
        const val EVENTBUS_ENV="MODPORTER_FORGE1122_TILE_TICK_TARGET_EVENTBUS"
        private const val EVENTBUS_SHA="8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e"
        const val LIBRARIES_ENV="MODPORTER_FORGE1122_TILE_TICK_TARGET_LIBRARIES"
        private val PACKAGE=Regex("""(?m)^\s*package\s+([A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*)\s*;""")
        private const val OLD_SHA="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET_SHA="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        // Minecraft 1.16.5 vanilla publisher server contains the exact DataFixer/serialization classes
        // used to attribute the pinned target Registry descriptor. Never used as the named game API.
        private const val LIBRARIES_SHA="58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6"
    }
}
