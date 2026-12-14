package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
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

/** General provider closure. Built-in approvals are empty until separately certified native runtime bytes exist. */
internal object Forge1192ProviderClosurePass : PlannedChangesAwarePass {
    override val name="Forge 1.19.2 verified recipe-provider closure"
    override val order=30
    const val BUNDLE="MODPORTER_FORGE1192_PROVIDER_CLOSURE_BUNDLE"
    const val BUNDLE_SHA="MODPORTER_FORGE1192_PROVIDER_CLOSURE_SHA256"
    const val OLD_JAR="MODPORTER_FORGE1192_DATAGEN_RUNTIME_JAR"
    const val OLD_SHA="MODPORTER_FORGE1192_DATAGEN_RUNTIME_SHA256"
    private const val ID="forge1192-verified-provider-closure"
    override val registeredRuleIds = setOf(ID)
    private const val DIR=".modporter/forge1192-provider-closure"
    // Same group/artifact as 1.0.0, so independent consumer products negotiate one shared identity.
    private const val ART="forge1192-categorized-datagen-runtime"
    private const val GROUP="org.modporter.compat"
    private const val SCRIPT="$DIR/jarjar.gradle"
    /** All pins are reviewed together. Operator environment variables cannot add an approval. */
    private data class Approval(val runtime:String,val version:String,val source:String,val adapter:String,val targetDependency:String,val dependencyProjectPath:String,
        val preservedOwner:String,val generatedOwner:String,val requiredRuntimeClasses:Set<String>,val namedSmithingReady:Boolean)
    private val approvals=emptyMap<String,Approval>()

    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun analyze(projectDir:Path,precedingResults:List<PassResult>)=run(projectDir,false,precedingResults)
    override fun apply(projectDir:Path)=run(projectDir,true)
    fun requested(path:String?,digest:String?)=!path.isNullOrBlank() || !digest.isNullOrBlank()
    private fun run(root0:Path,write:Boolean,prior:List<PassResult> = emptyList()):PassResult {
        val path=System.getenv(BUNDLE);val digest=System.getenv(BUNDLE_SHA)
        if(!requested(path,digest))return PassResult(name,emptyList())
        return runCatching {
            require(!path.isNullOrBlank() && digest?.matches(Regex("[0-9a-f]{64}"))==true) { "Set both $BUNDLE and $BUNDLE_SHA." }
            require(!requested(System.getenv(OLD_JAR),System.getenv(OLD_SHA))) { "Do not combine provider closure and categorized-only runtime in one product." }
            val proof=approvals[digest]?:error("No audited expanded provider runtime is approved for the supplied bundle; no provider source changes.")
            val root=root0.toAbsolutePath().normalize()
            val bundle=Path.of(path).toAbsolutePath().normalize()
            require(!bundle.startsWith(root))
            val files=readBundle(bundle,digest)
            require(proof.version != "1.0.0") { "The accepted categorized-only artifact version is immutable." }
            require(proof.version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
            val runtime=need(files,"runtime.jar",proof.runtime)
            val dep=need(files,"dependency.jar",proof.targetDependency)
            val dependencyInProject=root.resolve(proof.dependencyProjectPath).normalize()
            noLinks(root,dependencyInProject)
            require(Files.isRegularFile(dependencyInProject,NOFOLLOW_LINKS)&& Files.size(dependencyInProject)==dep.size.toLong() &&
                hex(Files.readAllBytes(dependencyInProject))==proof.targetDependency) { "Approved target dependency must be present at its bound project path." }
            val src=need(files,"upstream-provider.java",proof.source).decodeToString()
            val adapter=need(files,"generated-provider.java",proof.adapter).decodeToString()
            inspectRuntime(proof,runtime)
            require(proof.preservedOwner.replace('.','/')+".class" !in entryNames(dep)) { "The target dependency already owns this provider." }
            val ast=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
            fun owner(s:String):String {
                val u=ast.parse(s).takeIf{it.isSuccessful}?.result?.orElse(null)?:error("Invalid verified Java source.")
                val name=u.types.singleOrNull()?.nameAsString?:error("Expected only one verified owner.")
                return u.packageDeclaration.orElseThrow().nameAsString+"."+name
            }
            require(owner(src)==proof.preservedOwner && owner(adapter)==proof.generatedOwner) { "Incorrect source lineage." }
            val java=root.resolve("src/main/java")
            noLinks(root,java)
            require(Files.isDirectory(java,NOFOLLOW_LINKS)){"No native Java source root."}
            val javaFiles=Files.walk(java,64).use { it.filter{p->Files.isRegularFile(p,NOFOLLOW_LINKS)&&p.toString().endsWith(".java")}.sorted().toList() }
            require(javaFiles.size in 1..10000)
            val input=linkedMapOf<String,String>()
            val paths=linkedMapOf<String,Path>()
            for(p in javaFiles){
                noLinks(root,p);require(Files.size(p)<=1048576)
                val f=java.relativize(p).toString().replace('\\','/').removeSuffix(".java").replace('/','.')
                paths[f]=p;input[f]=Files.readString(p)
            }
            val ancestry=Forge1192ProviderGraph.identify(input,setOf(proof.preservedOwner),proof.preservedOwner,inherited,wildNative)
                ?:error("No closed, unambiguous native recipe-provider ancestry was found.")
            require(ancestry.shadowed.isEmpty()){"An authored ancestry overrides a native helper; no edits made."}
            require(proof.generatedOwner !in input && proof.preservedOwner !in input)
            val owned=Forge1192ProviderGraph.relocate(adapter,proof.generatedOwner,ancestry,input.keys)
                ?:error("Cannot bind the dependency template to an isolated authored package.")
            val generatedPath=java.resolve(owned.owner.replace('.','/')+".java")
            noLinks(root,generatedPath);require(!Files.exists(generatedPath,NOFOLLOW_LINKS))
            val exposed=providerClosure(input,ancestry.descendants,ast)
            require(exposed.containsAll(ancestry.descendants))
            val changed=linkedMapOf<Path,ByteArray>()
            val changes=mutableListOf<Change>()
            val notes=mutableListOf<ReportNote>()
            fun queue(path:Path,old:String,revised:String,detail:String) {
                if(old==revised)return
                noLinks(root,path);require(path !in changed)
                changed[path]=revised.toByteArray();changes+=Change(path,1,detail,old,revised,Confidence.HIGH,ID)
            }
            for(f in exposed.sorted()){
                val newest=Forge1192RecipeProviderClosure.rewrite(input.getValue(f),Forge1192RecipeProviderClosure.Evidence(
                    proof.preservedOwner,owned.owner,ancestry.descendants,inherited.keys,wildNative+input.keys.map{it.substringBeforeLast('.')},proof.runtime,proof.namedSmithingReady
                ))?:error("Unresolved recipe-provider ABI in $f; changed nothing.")
                queue(paths.getValue(f),input.getValue(f),newest.java,"Keep authored provider, recipe categories, native factory and advancement contracts")
            }
            val leaves=ancestry.descendants.filter { f->ancestry.resolved.values.none { it.base==f } }.toSet()
            val allEdges=linkedSetOf<String>()
            for((f,original) in input){
                var modified=original
                for(leaf in leaves.sorted()){
                    val next=Forge1192VerifiedDatagenLauncherEdge.rewrite(modified,leaf,input.keys)?:continue
                    require(allEdges.add(leaf)){"More than one unambiguous GatherData owner for $leaf."}
                    modified=next
                }
                if(modified!=original)queue(paths.getValue(f),original,modified,"Keep native GatherData side and bind the verified recipe producer to DataGenerator")
            }
            require(allEdges==leaves){"Not every leaf has one proved GatherData launcher edge."}
            queue(generatedPath,"",owned.source,"Bind the certified dependency source adapter to a unique authored package")
            val build=listOf(root.resolve("build.gradle"),root.resolve("build.gradle.kts"))
                .singleOrNull{Files.isRegularFile(it,NOFOLLOW_LINKS)}?:error("Require one ForgeGradle module owner.")
            noLinks(root,build)
            val buildText=prior.asSequence().flatMap{it.changes.asSequence()}.lastOrNull {
                it.ruleId=="forge1192-historical-validated-file"&&it.file.toAbsolutePath().normalize()==build
            }?.after?:Files.readString(build)
            require(Regex("""\b(?:id\s*\(?\s*|plugin\s*[:=]\s*)['"]net\.minecraftforge\.gradle['"]""").containsMatchIn(buildText))
            require("forge1192-categorized-datagen/jarjar.gradle" !in buildText && SCRIPT !in buildText)
            val version=proof.version
            val stash=root.resolve("$DIR/maven/"+GROUP.replace('.','/')+"/$ART/$version")
            val runtimeFile=stash.resolve("$ART-$version.jar")
            val marker=stash.resolve("$ART-$version.pom")
            val gradle=root.resolve(SCRIPT)
            for(p in listOf(runtimeFile,marker,gradle)){noLinks(root,p);require(!Files.exists(p,NOFOLLOW_LINKS))}
            changed[runtimeFile]=runtime;changes+=Change(runtimeFile,1,"Stage reviewed shared provider runtime", "",proof.runtime,Confidence.HIGH,ID)
            queue(marker,"","<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><modelVersion>4.0.0</modelVersion><groupId>$GROUP</groupId><artifactId>$ART</artifactId><version>$version</version></project>\n","Pin exact ForgeGradle runtime artifact")
            queue(gradle,"",gradleText(version,proof.runtime),"Install ForgeGradle compile/data/JarJar owner with exact nested digest")
            val line=if(build.toString().endsWith(".kts"))"apply(from = \"$SCRIPT\")" else "apply from: '$SCRIPT'"
            queue(build,buildText,buildText.trimEnd()+"\n\n"+line+"\n","Bind the verified shared runtime to the unique native ForgeGradle module")
            notes+=ReportNote("Recipe-provider closure","Verified provider descendants="+ancestry.descendants.size+", converted source units="+exposed.size+", GatherData edges="+allEdges.size)
            if(write){
                val original=changed.keys.associateWith{if(Files.exists(it,NOFOLLOW_LINKS))Files.readAllBytes(it) else null}
                val acquired=mutableListOf<Path>()
                try{
                    for((p,t) in changed){put(p,t);acquired.add(p)}
                }catch(failure:Exception){
                    for(p in acquired.asReversed())runCatching{val bytes=original[p];if(bytes==null)Files.deleteIfExists(p)else put(p,bytes)}
                    throw failure
                }
            }
            PassResult(name,changes,notes=notes)
        }.getOrElse{PassResult(name,emptyList(),errors=listOf("Recipe-provider closure activation: "+it.message))}
    }
    private val inherited=mapOf("buttonBuilder" to 2,"doorBuilder" to 2,"trapdoorBuilder" to 2,"slabBuilder" to 3,
         "pressurePlateBuilder" to 3,"stairBuilder" to 2,"planksFromLogs" to 4,"slab" to 4,"wall" to 4,"twoByTwoPacker" to 4,
         "woodFromLogs" to 3,"woodenBoat" to 3)
    private val wildNative=setOf("net.minecraft.data.recipes","net.minecraft.world.level.block")
    private fun providerClosure(input:Map<String,String>,roots:Set<String>,ast:JavaParser):Set<String> {
        val out=roots.toMutableSet()
        for((key,value) in input) {
            if(!value.contains("RecipeCategory")||key in out)continue
            val u=ast.parse(value).takeIf{it.isSuccessful}?.result?.orElse(null)?:error("Unparseable category class.")
            val exact=u.imports.any{!it.isStatic&&!it.isAsterisk&&it.nameAsString=="net.minecraft.data.recipes.RecipeCategory"}
            if(!exact)continue
            val simple=key.substringAfterLast('.')
            val pkg=key.substringBeforeLast('.')
            val related=roots.any{p->
                val r=ast.parse(input.getValue(p)).result.orElseThrow()
                r.imports.any{!it.isStatic&&((!it.isAsterisk&&it.nameAsString==key)||(it.isAsterisk&&it.nameAsString==pkg))} &&
                    r.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).any{it.scope.orElse(null)?.toString()==simple}
            }
            require(related){"Category type occurs outside the proved recipe producer closure: $key."}
            out+=key
        }
        return out
    }
    private fun noLinks(root:Path,p:Path){
        require(p.startsWith(root));var x:Path?=p
        while(x!=null&&x.startsWith(root)){require(!Files.isSymbolicLink(x)){"Symlink in reviewed source path $x"};x=x.parent}
    }
    private fun readBundle(p:Path,h:String):Map<String,ByteArray>{
        require(Files.isRegularFile(p,NOFOLLOW_LINKS)&&Files.size(p) in 1..4194304)
        val bytes=Files.readAllBytes(p);require(hex(bytes)==h){"Incorrect provider-bundle digest."}
        val names=setOf("runtime.jar","dependency.jar","upstream-provider.java","generated-provider.java")
        val all=linkedMapOf<String,ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z->
            while(true){val row=z.nextEntry?:break;require(row.name in names&&row.name !in all&&!row.isDirectory)
                val content=z.readNBytes(4194305);require(content.size<=4194304);all[row.name]=content
            }
        }
        require(all.keys==names)
        return all
    }
    private fun entryNames(bytes:ByteArray):Set<String>{
        val all=linkedSetOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use{z->
            while(true){val row=z.nextEntry?:break;require(all.size<15000&&all.add(row.name)&&!row.name.startsWith('/')&&".." !in row.name.split('/'))}
        }
        require(all.isNotEmpty())
        return all
    }
    private fun need(f:Map<String,ByteArray>,n:String,h:String)=f.getValue(n).also{require(hex(it)==h){"Incorrect $n digest."}}
    private fun hex(v:ByteArray)=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(v))
    private fun inspectRuntime(p:Approval,b:ByteArray) {
        val names=entryNames(b)
        require(names.containsAll(p.requiredRuntimeClasses) && names.none{it.endsWith(".class")&&!it.startsWith("org/modporter/runtime/forge1192/")})
        val jar=java.util.jar.JarInputStream(ByteArrayInputStream(b))
        jar.use{require(it.manifest?.mainAttributes?.getValue("Implementation-Version")==p.version && it.manifest?.mainAttributes?.getValue("FMLModType")=="MOD")}
    }
    private fun put(p:Path,b:ByteArray) {
        Files.createDirectories(p.parent)
        val t=Files.createTempFile(p.parent,"forge-provider-",".pending")
        try{Files.write(t,b);Files.move(t,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
        finally{Files.deleteIfExists(t)}
    }
    private fun gradleText(version:String,digest:String)="""
       // Verified shared recipe provider runtime. ForgeGradle canonical exact nested version.
       import java.security.MessageDigest
       import java.util.zip.ZipFile
       import groovy.json.JsonSlurper
       def grp='$GROUP'; def art='$ART'; def ver='$version'; def wanted='$digest'
       def repo=project.file('$DIR/maven')
       def sha={ byte[] data -> MessageDigest.getInstance('SHA-256').digest(data).encodeHex().toString() }
       def file=new File(repo,grp.replace('.','/')+'/'+art+'/'+ver+'/'+art+'-'+ver+'.jar')
       if(!plugins.hasPlugin('net.minecraftforge.gradle')||!file.isFile()||sha(file.bytes)!=wanted)
           throw new GradleException('Invalid verified provider closure runtime')
       repositories { exclusiveContent {
           forRepository { maven { name='ModPorterProviderClosure'; url=repo.toURI() } }
           filter { includeVersion(grp,art,ver) }
       } }
       ['jarJar','compileOnly','runtimeOnly'].each { config ->
           if(configurations.getByName(config).allDependencies.any { it.group==grp && it.name==art })
               throw new GradleException('Conflicting provider closure dependency: '+config)
       }
       def coord=grp+':'+art+':'+ver
       dependencies { compileOnly fg.deobf(coord); runtimeOnly fg.deobf(coord) }
       def dep=dependencies.add('jarJar',fg.deobf(coord)) { transitive=false }
       def jj=extensions.getByName('jarJar')
       jj.enable(); jj.ranged(dep,'['+ver+']'); jj.pin(dep,ver)
       def checkNested={ File outer ->
          new ZipFile(outer).withCloseable { z ->
             def metas=Collections.list(z.entries()).findAll { it.name=='META-INF/jarjar/metadata.json' }
             if(metas.size()!=1)throw new GradleException('Wrong provider runtime JarJar metadata')
             def rows=z.getInputStream(metas[0]).withCloseable { new JsonSlurper().parse(it) }.jars.findAll {
                 it.identifier.group==grp && it.identifier.artifact==art
             }
             if(rows.size()!=1 || rows[0].version.artifactVersion!=ver || rows[0].isObfuscated!=true ||
                  !(rows[0].version.range in ['['+ver+']','['+ver+','+ver+']']))
                 throw new GradleException('Wrong provider runtime JarJar coordinate')
             def members=Collections.list(z.entries()).findAll { it.name==rows[0].path }
             if(members.size()!=1 || !rows[0].path.startsWith('META-INF/jarjar/') ||
                  z.getInputStream(members[0]).withCloseable { sha(it.bytes) }!=wanted)
                 throw new GradleException('Wrong provider runtime JarJar bytes')
          }
       }
       tasks.named('jarJar').configure { task -> doLast { checkNested(task.archiveFile.get().asFile) } }
       tasks.matching { it.name=='reobfJarJar' }.configureEach {
           doLast { checkNested(tasks.named('jarJar').get().archiveFile.get().asFile) }
       }
    """.trimIndent()+"\n"
}
