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

/** A new target registration unit from compiler-issued old and current target source edges. */
internal class Forge1122TileRegistrySourceStage(private val input:Path, private val output:Path, private val withTick:Boolean=false, private val withFactory:Boolean=false):ProjectScopedPass {
    override val name="Forge legacy tile/block registry graph source stage"
    override val order=0
    override val migratesBuildRoot=true
    override fun analyze(projectDir:Path)=stage(projectDir,false)
    override fun apply(projectDir:Path)=stage(projectDir,true)
    override fun finishProject(projectDir:Path)=Unit

    private data class Sources(val files:Map<Path,ByteArray>,val units:Map<String,String>)

    private fun stage(projectDir:Path,write:Boolean):PassResult=try {
        val root=projectDir.toRealPath()
        require(input.isAbsolute&&input.toRealPath()==input&&Files.isRegularFile(input,NOFOLLOW_LINKS)
            &&!input.startsWith(root)&&!root.startsWith(input.parent)) { "Select a separate, canonical legacy source list." }
        val control=input.parent
        require(output.isAbsolute&&output.normalize()==output&&output.parent.toRealPath()==output.parent&&
            !output.startsWith(root)&&!output.startsWith(control)&&!Files.exists(output,NOFOLLOW_LINKS)) { "Output must be a new external directory." }
        val sourceRoot=root.resolve("src/main/java")
        val targetRoot=control.resolve("target")
        require(sourceRoot.toRealPath()==sourceRoot&&targetRoot.toRealPath()==targetRoot&&
            Files.isDirectory(sourceRoot,NOFOLLOW_LINKS)&&Files.isDirectory(targetRoot,NOFOLLOW_LINKS))
        val manifest=input
        require(manifest.toRealPath()==manifest&&Files.isRegularFile(manifest,NOFOLLOW_LINKS)&&Files.size(manifest)<=4096)
        val manifestBytes=Files.readAllBytes(manifest)
        val selections=manifestBytes.decodeToString(throwOnInvalidSequence=true).split('\n').filter{it.isNotEmpty()}
        require(selections.distinct().size==selections.size&&selections.all{RELATIVE.matches(it)}) {
            "Legacy compiler list contains an invalid relative Java source path."
        }
        val oldUnits=snapshot(selections.map(sourceRoot::resolve))
        val newUnits=snapshot(Files.walk(targetRoot).use{ it.filter { f->Files.isRegularFile(f,NOFOLLOW_LINKS)&&
            f.fileName.toString().endsWith(".java") }.sorted().limit(17).toList() })
        val old=path(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=path(Forge1122TileTickForwardingStage.TARGET_ENV)
        val gameLib=path(Forge1122TileTickForwardingStage.LIBRARIES_ENV)
        val eventBus=path(Forge1122TileTickForwardingStage.EVENTBUS_ENV)
        val stable=System.getenv(STABLE_ENV)?.let(Path::of)
        val pins=mapOf(old to OLD,target to TARGET,gameLib to LIBRARIES,eventBus to BUS) +
            (stable?.let{mapOf(it to STABLE_SHA)} ?: emptyMap())
        require(pins.size==(if(stable==null)4 else 5)) { "Compiler roles must be distinct pinned inputs." }
        fun verify(){
            pins.forEach(::pin)
            require(control.toRealPath()==control&&manifest.toRealPath()==manifest&&Files.readAllBytes(manifest).contentEquals(manifestBytes)) {
                "Compiler selections changed while being inspected."
            }
            (oldUnits.files+newUnits.files).forEach{ (p,b)->require(p.toRealPath()==p&&Files.readAllBytes(p).contentEquals(b)) {
                "A selected Java source changed while being inspected." } }
            listOf(sourceRoot,targetRoot).forEach{ src -> Forge1122NativeOwnerSourceGuard.check(src,mapOf(
                "net.minecraft.block" to setOf("Block","BlockContainer","ITileEntityProvider"),
                "net.minecraft.tileentity" to setOf("TileEntity","TileEntityType"),
                "net.minecraftforge.fml" to setOf("RegistryObject"),
                "net.minecraftforge.fml.common.registry" to setOf("GameRegistry"),
                "net.minecraftforge.registries" to setOf("DeferredRegister","ForgeRegistries","IForgeRegistryEntry"),
                "net.minecraftforge.fml.javafmlmod" to setOf("FMLJavaModLoadingContext")))
                if(withFactory)Forge1122NativeOwnerSourceGuard.check(src,mapOf(
                    "net.minecraft.block" to setOf("BlockState"),
                    "net.minecraft.world" to setOf("IBlockReader"),
                    "net.minecraftforge.common.extensions" to setOf("IForgeBlock")))
                if(withTick)Forge1122NativeOwnerSourceGuard.check(src,mapOf(
                    "net.minecraft.util" to setOf("ITickable"),
                    "net.minecraft.tileentity" to setOf("ITickableTileEntity")))
            }
        }
        verify()
        val oldGraph=NativeLegacyTileRegistrationGraph.compile(listOfNotNull(stable,old),oldUnits.units,withTick,withFactory)
        val graph=oldGraph.graph()
        val generated=NativeTargetTileRegistrationSource.generate(listOf(target,gameLib,eventBus),newUnits.units,graph,oldGraph.tick(),withFactory)
        val file=output.resolve("src/main/java").resolve(generated.relative())
        val digest=sha(generated.source().toByteArray(Charsets.UTF_8))
        val tick=generated.tick()
        val actor=tick?.let{output.resolve("src/main/java").resolve(it.relative())}
        val actorDigest=tick?.let{sha(it.text().toByteArray(Charsets.UTF_8))}
        val factory=generated.factory()
        val block=factory?.let{output.resolve("src/main/java").resolve(it.relative())}
        val blockDigest=factory?.let{sha(it.text().toByteArray(Charsets.UTF_8))}
        if(write){
            verify()
            val writes=ConfigBootstrapOwnedWrites()
            try {
                writes.createDirectory(output)
                val ownedDirectories=mutableSetOf(output)
                fun put(path:Path,contents:String){
                    var dir=output
                    for(segment in output.relativize(path.parent)){
                        dir=dir.resolve(segment);if(ownedDirectories.add(dir))writes.createDirectory(dir)
                    }
                    writes.createText(path,contents)
                }
                put(file,generated.source())
                if(tick!=null){
                    require(actor!!.parent==file.parent&&actor!=file)
                    put(actor,tick.text())
                }
                if(factory!=null){
                    require(block!=null&&block!=actor&&block!=file)
                    put(block,factory.text())
                }
                writes.createText(output.resolve("TILE-REGISTRY-SOURCE.tsv"),
                    "TILE_REGISTRY_SOURCE_V1\nsource_proof\tDUAL_JAVAC\nlegacy_tile\t${graph.tile()}\nlegacy_block\t${graph.block()}\n"+
                    "legacy_block_holder\t${graph.holder()}.${graph.holderField()}\nblock_key\t${graph.blockId()}\ntile_key\t${graph.tileId()}\n"+
                    "target_block_holder\t${generated.targetBlockHolder()}\noutput_sha256\t$digest\n"+
                    (actorDigest?.let{"tick_forwarder_sha256\t$it\n"} ?: "")+
                    (blockDigest?.let{"block_factory_source_sha256\t$it\n"} ?: "")+
                    "target_bind_installation_and_runtime_registry\tHELD\nworld_block_to_tile_factory\tHELD\n")
            }catch(error:Exception){writes.rollback(error);throw error}
        }
        PassResult(name,listOf(Change(file,1,"Emitted native TileEntityType deferred registration source","Compiler-issued old owner graph",digest,Confidence.HIGH,RULE))+
            (actor?.let{listOf(Change(it,1,"Emitted native tick forwarder beside the exact registration companion","Retained public update()",actorDigest!!,Confidence.HIGH,RULE))}?:emptyList())+
            (block?.let{listOf(Change(it,1,"Emitted the native block-to-tile factory hook","Legacy compiler-issued fresh allocation",blockDigest!!,Confidence.HIGH,RULE))}?:emptyList()),
            notes=listOf(ReportNote("Tile registry source","Bind hook installation, native registry timing and the target block's world factory remain unverified. No existing source was modified.")))
    }catch(error:Exception){PassResult(name,emptyList(),errors=listOf(error.message ?: error.javaClass.simpleName))}

    private fun snapshot(paths:List<Path>):Sources{
        require(paths.size in 3..16&&paths.map{it.fileName}.distinct().size==paths.size)
        val bytes=paths.associateWith{ p->require(p.toRealPath()==p&&Files.isRegularFile(p,NOFOLLOW_LINKS)&&Files.size(p) in 1..262144);Files.readAllBytes(p)}
        return Sources(bytes,bytes.entries.associate{(p,b)->
            val text=b.decodeToString(throwOnInvalidSequence=true)
            require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(text)) { "Escaped Java ownership witnesses remain held." }
            p.fileName.toString() to text
        })
    }
    private fun path(env:String)=Path.of(requireNotNull(System.getenv(env)){"Exact compiler artifact required: $env"})
    private fun pin(path:Path,expected:String){
        require(path.isAbsolute&&path.toRealPath()==path&&Files.isRegularFile(path,NOFOLLOW_LINKS))
        val h=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use{input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;if(n>0)h.update(b,0,n)}}
        require(HexFormat.of().formatHex(h.digest())==expected) { "Unexpected exact native registry compiler artifact." }
        JarFile(path.toFile()).use { require(it.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH)==null) }
    }
    private fun sha(data:ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))
    companion object {
        private val RELATIVE=Regex("""(?:[A-Za-z_][A-Za-z0-9_]*/)*[A-Za-z_][A-Za-z0-9_]*\.java""")
        private const val RULE="forge1122-1165.native-tile-registry-source"
        const val STABLE_ENV="MODPORTER_FORGE1122_TILE_REGISTRY_STABLE39_BLOCK"
        // Derive from the exact old SDK Block.class with official MCP stable 39 func_149663_c.
        private const val STABLE_SHA="5995e6838d59298f6d78945496b116e32a8c63a1acb850fd8e280e2524be9727"
        private const val OLD="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val TARGET="895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5"
        private const val LIBRARIES="58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6"
        private const val BUS="8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e"
    }
}
