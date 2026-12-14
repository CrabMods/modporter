package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PlannedChangesAwarePass
import com.modporter.core.pipeline.ReportNote
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Manifest
import java.util.zip.ZipInputStream

/** No runtime references are emitted without explicit operator opt-in and a verified canonical dependency. */
internal object Forge1192CategorizedDatagen : PlannedChangesAwarePass {
    override val name="Forge 1.19.2 categorized recipe datagen"
    override val order=31 // before custom recipes (32) and base providers (33)
    private const val ID="forge1192-categorized-recipe-datagen"
    override val registeredRuleIds = setOf(ID)
    private const val DIR=".modporter/forge1192-categorized-datagen"
    private const val SCRIPT="$DIR/jarjar.gradle"
    private const val GROUP="org.modporter.compat"
    private const val ART="forge1192-categorized-datagen-runtime"
    private const val VERSION="1.0.0"
    // Immutable one version/one byte sequence across independent consumer modules.
    private const val CANDIDATE_SHA="896f20a47b1f665ccc2b703323e9aca2ae047f53bf6cdc30975c6618a6403a67"
    private const val JAR_ENV="MODPORTER_FORGE1192_DATAGEN_RUNTIME_JAR"
    private const val SHA_ENV="MODPORTER_FORGE1192_DATAGEN_RUNTIME_SHA256"
    private const val MOD="modporter_datagen_runtime_1192"
    private const val CONFIG="$MOD.mixins.json"
    private const val REFMAP="$MOD.refmap.json"
    private val wildcards=setOf("net.minecraft.data.recipes","net.minecraft.world.level.block")
    private val reserved=setOf("ShapedRecipeBuilder.java","ShapelessRecipeBuilder.java",
        "SimpleCookingRecipeBuilder.java","RecipeCategory.java","CategorizedCrafting.java","CategorizedCooking.java")
    private val javaRuntime=Regex("""\b(?:CategorizedCrafting|CategorizedCooking)\s*\.\s*(?:shaped|shapeless|smelting|blasting|smoking|campfireCooking)\s*\(""")
    private val forge=Regex("""\b(?:id\s*\(?\s*|plugin\s*[:=]\s*)['"]net\.minecraftforge\.gradle['"]""")
    private data class Pending(val path:Path,val bytes:ByteArray)

    override fun analyze(projectDir:Path)=plan(projectDir,false,emptyList(),System.getenv(JAR_ENV),System.getenv(SHA_ENV))
    override fun analyze(projectDir:Path,precedingResults:List<PassResult>)=
        plan(projectDir,false,precedingResults,System.getenv(JAR_ENV),System.getenv(SHA_ENV))
    override fun apply(projectDir:Path)=plan(projectDir,true,emptyList(),System.getenv(JAR_ENV),System.getenv(SHA_ENV))
    internal fun reviewed(root:Path,write:Boolean,jar:String?,hash:String?)=plan(root,write,emptyList(),jar,hash)

    private fun plan(root0:Path,write:Boolean,prior:List<PassResult>,jarPath:String?,digest:String?):PassResult {
        if(Forge1192ProviderClosurePass.requested(System.getenv(Forge1192ProviderClosurePass.BUNDLE),System.getenv(Forge1192ProviderClosurePass.BUNDLE_SHA)))return PassResult(name,emptyList())
        if(jarPath.isNullOrBlank()&&digest.isNullOrBlank())return PassResult(name,emptyList())
        return runCatching {
            require(!jarPath.isNullOrBlank()&&digest?.matches(Regex("[0-9a-f]{64}"))==true){"Set both $JAR_ENV and $SHA_ENV."}
            val sha=checkNotNull(digest)
            require(sha==CANDIDATE_SHA){"A different runtime byte sequence requires its own reviewed version."}
            val root=root0.toAbsolutePath().normalize()
            val java=root.resolve("src/main/java")
            checkTree(root,java)
            if(!Files.isDirectory(java,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            val units=Files.walk(java,64).use { it.filter { f->Files.isRegularFile(f,NOFOLLOW_LINKS)&&f.fileName.toString().endsWith(".java") }.sorted().toList() }
            require(units.none { it.fileName.toString() in reserved }){"An authored file shadows the native recipe or shared runtime owner."}
            val changed=mutableListOf<Pending>();val changes=mutableListOf<Change>();val notes=mutableListOf<ReportNote>()
            val pairInputs = linkedMapOf<Path, String>()
            var usesRuntime=false
            for(f in units){
                checkTree(root,f)
                val before=Files.readString(f)
                if (units.size == 2) pairInputs[f] = before
                val crafted=Forge1192CategorizedCraftingRule.rewrite(before,wildcards)
                val intermediate=crafted?.java?:before
                val cooked=Forge1192CategorizedCookingRule.rewrite(intermediate,wildcards)
                val after=cooked?.java?:intermediate
                usesRuntime=usesRuntime||javaRuntime.containsMatchIn(after)
                if(after==before)continue
                changed+=Pending(f,after.toByteArray())
                val sizes=listOf(crafted?.shaped?:0,crafted?.shapeless?:0,cooked?.count?:0)
                notes+=ReportNote("Categorized recipe datagen","Keep authored (shaped, shapeless, cooking) categories and advancement folders: "+sizes+" in "+root.relativize(f))
                changes+=Change(f,1,"Keep authored (shaped, shapeless, cooking) categories and advancement folders: "+sizes,before,after,Confidence.HIGH,ID)
            }
            if(!usesRuntime)return PassResult(name,emptyList())
            // The factory, callback and registration are a single planned graph. No
            // staging or source writes occur here; the exact runtime gate still follows.
            val candidate = changes.singleOrNull()
            if (pairInputs.size == 2 && candidate != null) {
                val other = pairInputs.entries.single { it.key != candidate.file }
                if (Forge1192ShapedProviderHandoff.candidate(candidate.before, other.value)) {
                    val pair = requireNotNull(Forge1192ShapedProviderHandoff.plan(java, pairInputs)) {
                        "HOLD: cannot close the categorized provider and its server launcher."
                    }
                    require(pair.provider == candidate.file && pair.factory == candidate.after)
                    val leaf = pair.output.getValue(candidate.file)
                    val edge = pair.output.getValue(other.key)
                    changed[0] = Pending(candidate.file, leaf.toByteArray())
                    changed += Pending(other.key, edge.toByteArray())
                    changes[0] = candidate.copy(after = leaf,
                        description = candidate.description + "; retain the native recipe callback and output root")
                    changes += Change(other.key, 1, "Keep the authored server gate and captured recipe output root",
                        other.value, edge, Confidence.HIGH, ID)
                }
            }
            val jar=Path.of(checkNotNull(jarPath))
            require(Files.isRegularFile(jar,NOFOLLOW_LINKS)&&Files.size(jar) in 1..524288){"Missing or oversized canonical datagen artifact."}
            val blob=Files.readAllBytes(jar)
            require(hex(blob)==sha){"Unexpected canonical Forge datagen runtime digest."}
            inspect(blob)
            val build=listOf(root.resolve("build.gradle"),root.resolve("build.gradle.kts"))
                .onEach{checkTree(root,it)}.singleOrNull { Files.isRegularFile(it,NOFOLLOW_LINKS) }
                ?:error("Require a single native ForgeGradle module owner.")
            val old=prior.asSequence().flatMap { it.changes.asSequence() }.lastOrNull {
                it.ruleId=="forge1192-historical-validated-file" && it.file.toAbsolutePath().normalize()==build
            }?.after ?: Files.readString(build)
            require(forge.containsMatchIn(old)){"Require active native ForgeGradle before installing categorized datagen."}
            val include=if(build.toString().endsWith(".kts"))"apply(from = \"$SCRIPT\")" else "apply from: '$SCRIPT'"
            val next=if(SCRIPT !in old)old.trimEnd()+"\n\n"+include+"\n" else {
                require(old.lineSequence().count { it.trim()==include }==1&&Regex(Regex.escape(SCRIPT)).findAll(old).count()==1)
                old
            }
            val maven=root.resolve(DIR+"/maven/"+GROUP.replace('.','/')+"/"+ART+"/"+VERSION)
            val artifacts=listOf(Pending(maven.resolve("$ART-$VERSION.jar"),blob),
                Pending(maven.resolve("$ART-$VERSION.pom"),pom().toByteArray()),Pending(root.resolve(SCRIPT),gradle(sha).toByteArray()))
            val created=artifacts.filter { row->
                checkTree(root,row.path)
                if(Files.exists(row.path,NOFOLLOW_LINKS)) {
                    require(Files.isRegularFile(row.path,NOFOLLOW_LINKS)&&Files.size(row.path)==row.bytes.size.toLong()&&Files.readAllBytes(row.path).contentEquals(row.bytes)) {
                        "Existing categorized datagen input differs: "+row.path
                    };false
                }else {
                    changes+=Change(row.path,1,"Stage audited native Forge categorized datagen input","",
                        if(row.path.toString().endsWith(".jar"))sha else row.bytes.decodeToString(),Confidence.HIGH,ID);true
                }
            }
            notes+=ReportNote("Categorized recipe datagen","Bind canonical runtime to compile, data launch and native Forge JarJar; SHA256 "+sha)
            if(next!=old)changes+=Change(build,1,"Bind canonical runtime to compile, data launch and native Forge JarJar",old,next,Confidence.HIGH,ID)
            if(write){
                if (pairInputs.size == 2 && changed.size == 2)
                    require(pairInputs.all { (path, before) -> Files.isRegularFile(path, NOFOLLOW_LINKS) &&
                        Files.readString(path) == before }) { "Categorized datagen inputs changed before publication." }
                created.forEach { put(it) }
                if(next!=old)put(Pending(build,next.toByteArray()))
                changed.forEach { put(it) }
            }
            PassResult(name,changes,notes=notes)
        }.getOrElse { PassResult(name,emptyList(),errors=listOf("Categorized datagen activation: "+it.message)) }
    }

    /** Dry-run projection only. Recheck the installed artifact and source graph, never
     *  infer authority from an import, caller-authored report, or a supplied digest. */
    internal fun consumedPair(root: Path, raw: Map<Path, String>, prior: List<PassResult>): Boolean {
        if (raw.size != 2) return false
        val planned = prior.singleOrNull { it.passName == name } ?: return false
        if (planned.errorCount != 0) return false
        val inputs = raw.mapKeys { it.key.toAbsolutePath().normalize() }
        val units = planned.changes.filter { it.ruleId == ID && it.file in inputs }
        if (units.size != 2 || units.any { it.before != inputs[it.file] }) return false
        val pair = Forge1192ShapedProviderHandoff.plan(root.toAbsolutePath().normalize().resolve("src/main/java"), inputs)
            ?: return false
        if (units.associate { it.file to it.after } != pair.output) return false
        val checked = analyze(root, prior.takeWhile { it !== planned })
        return checked.errorCount == 0 && checked.changes == planned.changes
    }

    private fun checkTree(root:Path,path:Path){
        require(path.startsWith(root));var q:Path?=path
        while(q!=null&&q.startsWith(root)) {
            require(!Files.isSymbolicLink(q)){"Categorized datagen path is a symlink: "+q};q=q.parent
        }
    }
    private fun put(item:Pending){
        Files.createDirectories(item.path.parent)
        val tmp=Files.createTempFile(item.path.parent,"categorized-datagen-",".part")
        try{Files.write(tmp,item.bytes);Files.move(tmp,item.path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)}
        finally{Files.deleteIfExists(tmp)}
    }
    private fun hex(data:ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))
    private fun inspect(blob:ByteArray){
        val paths=mutableSetOf<String>();val selected=mutableMapOf<String,ByteArray>();var total=0
        ZipInputStream(ByteArrayInputStream(blob)).use { zip->
            while(true){
                val e=zip.nextEntry?:break
                require(paths.add(e.name)&&paths.size<=160&&!e.name.startsWith('/')&&"\\" !in e.name&&".." !in e.name.split('/'))
                val bytes=zip.readNBytes(262145);require(bytes.size<=262144);total+=bytes.size;require(total<=1048576)
                if(e.name.endsWith(".class"))require(bytes.size>=4&&bytes.copyOfRange(0,4).contentEquals(byteArrayOf(0xca.toByte(),0xfe.toByte(),0xba.toByte(),0xbe.toByte())))
                if(e.name in setOf("META-INF/MANIFEST.MF","META-INF/mods.toml",CONFIG,REFMAP))selected[e.name]=bytes
            }
        }
        val mf=Manifest(ByteArrayInputStream(requireNotNull(selected["META-INF/MANIFEST.MF"])))
        require(mf.mainAttributes.getValue("Implementation-Version")==VERSION&&mf.mainAttributes.getValue("FMLModType")=="MOD"&&mf.mainAttributes.getValue("MixinConfigs")==CONFIG)
        val toml=requireNotNull(selected["META-INF/mods.toml"]).decodeToString()
        require(toml.contains("modId=\"$MOD\"")&&toml.contains("version=\"$VERSION\""))
        val config=requireNotNull(selected[CONFIG]).decodeToString()
        require(REFMAP in config&&"CategorizedCraftingFolderMixin" in config&&"CategorizedCookingMixin" in config)
        val refs=requireNotNull(selected[REFMAP]).decodeToString()
        require("m_126140_" in refs&&"m_40783_" in refs)
        val prefix="org/modporter/runtime/forge1192/"
        require(paths.containsAll(listOf("data/CategorizedDatagenRuntime.class","data/CategorizedCrafting.class","data/CategorizedCooking.class",
            "mixin/data/CategorizedCraftingFolderMixin.class","mixin/data/CategorizedCookingMixin.class").map { prefix+it }))
        require(paths.none { it.endsWith(".class")&&!it.startsWith(prefix) }){"Foreign or fixture Java class in the release."}
    }
    private fun pom()="<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion>"+
        "<groupId>$GROUP</groupId><artifactId>$ART</artifactId><version>$VERSION</version></project>\n"

    private fun gradle(digest:String)="""
        // Generated by ModPorter. Native Forge compile, data run, and canonical nested dependency.
        import java.security.MessageDigest
        import java.util.zip.ZipFile
        import groovy.json.JsonSlurper
        import org.gradle.api.GradleException
        def grp='$GROUP'; def art='$ART'; def ver='$VERSION'; def wanted='$digest'
        def repo=project.file('$DIR/maven')
        def sha={ byte[] data -> MessageDigest.getInstance('SHA-256').digest(data).encodeHex().toString() }
        def file=new File(repo,grp.replace('.','/')+'/'+art+'/'+ver+'/'+art+'-'+ver+'.jar')
        if(!plugins.hasPlugin('net.minecraftforge.gradle')||!file.isFile()||sha(file.bytes)!=wanted)
            throw new GradleException('Invalid reviewed Forge categorized datagen dependency')
        repositories {
            exclusiveContent {
                forRepository { maven { name='ModPorterCategorizedDatagen'; url=repo.toURI() } }
                // Do not claim the distinct _mapped_official version reserved for ForgeGradle's bundled repository.
                filter { includeVersion(grp,art,ver) }
            }
        }
        ['jarJar','compileOnly','runtimeOnly'].each { config ->
            if(configurations.getByName(config).allDependencies.any { it.group==grp && it.name==art })
                throw new GradleException('Conflicting authored categorized datagen dependency: '+config)
        }
        def coord=grp+':'+art+':'+ver
        dependencies { compileOnly fg.deobf(coord); runtimeOnly fg.deobf(coord) }
        // Native FG uses the mapped dependency to mark isObfuscated, while pin(ver) resolves
        // its embedded bytes against the exact original (not the remapped compile/dev jar).
        def dep=dependencies.add('jarJar',fg.deobf(coord)) { transitive=false }
        def jj=extensions.getByName('jarJar')
        jj.enable(); jj.ranged(dep,'['+ver+']'); jj.pin(dep,ver)
        def verifyPinned={ File outer ->
            new ZipFile(outer).withCloseable { z ->
                def meta=Collections.list(z.entries()).findAll { it.name=='META-INF/jarjar/metadata.json' }
                if(meta.size()!=1)throw new GradleException('Expected one native JarJar metadata entry')
                def rows=z.getInputStream(meta[0]).withCloseable { new JsonSlurper().parse(it) }.jars.findAll {
                    it.identifier.group==grp && it.identifier.artifact==art
                }
                if(rows.size()!=1 || rows[0].version.artifactVersion!=ver || rows[0].isObfuscated != true ||
                    !(rows[0].version.range in ['['+ver+']','['+ver+','+ver+']']))
                    throw new GradleException('Wrong categorized datagen runtime coordinate')
                def members=Collections.list(z.entries()).findAll { it.name==rows[0].path }
                if(members.size()!=1 || !rows[0].path.startsWith('META-INF/jarjar/') ||
                    z.getInputStream(members[0]).withCloseable { sha(it.bytes) }!=wanted)
                    throw new GradleException('Wrong nested categorized datagen bytes')
            }
        }
        tasks.named('jarJar').configure { task -> doLast { verifyPinned(task.archiveFile.get().asFile) } }
        tasks.matching { it.name=='reobfJarJar' }.configureEach {
            doLast { verifyPinned(tasks.named('jarJar').get().archiveFile.get().asFile) }
        }
    """.trimIndent()+"\n"
}
