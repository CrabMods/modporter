package com.modporter.rules.forge189to1122

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.dependencies.PinnedPortCandidate
import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Use the old virtual NBT policy only behind an exact versioned shared runtime. */
internal object ForgeTypedLegacyNbtRuntime {
    const val profile = "forge1122-typed-shared-legacy-nbt-v1"
    const val mixedProfile = "forge1122-typed-shared-legacy-nbt-on-hurt-v1"
    const val onV115Profile = "forge1122-typed-shared-legacy-nbt-on-v115-v1"
    const val abi = "forge1122-legacy-nbt-predicate/1"
    private const val oldPin="0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
    private const val targetPin="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
    private const val stock="net.minecraft.nbt.NBTUtil"
    private const val runtime="com.modporter.runtime.forge1122.legacy.LegacyNbtPredicate"
    private const val base="net.minecraft.nbt.NBTBase"
    internal enum class Capability(
        val selector: String,val token: String,val version: String,
        val namespace: String,val slot: String,val bootstrap: String
    ) {
        NBT(profile,abi,"1.5.0",runtime,stock,"requirePredicate"),
        NBT_ON_V115(onV115Profile,abi,"1.15.0",runtime,stock,"requirePredicate"),
        NBT_ON_HURT(mixedProfile,abi,"1.6.0",runtime,stock,"requirePredicate"),
        HURT(ForgeTypedLegacyHurtRuntime.profile,ForgeTypedLegacyHurtRuntime.abi,"1.6.0",
            ForgeTypedLegacyHurtRuntime.runtime,ForgeTypedLegacyHurtRuntime.stock,"requireHurtAmount"),
        WORLD_EVENT(ForgeTypedLegacyWorldEventRuntime.profile,ForgeTypedLegacyWorldEventRuntime.abi,"1.7.0",
            ForgeTypedLegacyWorldEventRuntime.runtime,ForgeTypedLegacyWorldEventRuntime.stock,"requireWorldEventSlot"),
        PLAYER_CLONE_ON_V112(ForgeTypedLegacyPlayerCloneRuntime.onV112Profile,ForgeTypedLegacyPlayerCloneRuntime.abi,"1.12.0",
            ForgeTypedLegacyPlayerCloneRuntime.runtime,ForgeTypedLegacyPlayerCloneRuntime.stock,"requirePlayerCloneSlot"),
        LIVING_ATTACK_ON_V112(ForgeTypedLegacyLivingAttackRuntime.onV112Profile,ForgeTypedLegacyLivingAttackRuntime.abi,"1.12.0",
            ForgeTypedLegacyLivingAttackRuntime.runtime,ForgeTypedLegacyLivingAttackRuntime.stock,"requireLivingAttackSlots"),
        STACK_ITEM_TAG_COMPARISON(ForgeTypedLegacyStackItemTagRuntime.profile,ForgeTypedLegacyStackItemTagRuntime.abi,"1.15.0",
            ForgeTypedLegacyStackItemTagRuntime.runtime,ForgeTypedLegacyStackItemTagRuntime.stack,"requireStackItemTagComparison"),
        STACK_TAG_EQUALITY_ON_V115(ForgeTypedLegacyStackTagEqualityRuntime.onV115Profile,ForgeTypedLegacyStackTagEqualityRuntime.abi,"1.15.0",
            ForgeTypedLegacyStackTagEqualityRuntime.runtime,ForgeTypedLegacyStackTagEqualityRuntime.stack,"requireStackTagEquality"),
        STACK_TAG_EQUALITY(ForgeTypedLegacyStackTagEqualityRuntime.profile,ForgeTypedLegacyStackTagEqualityRuntime.abi,"1.14.0",
            ForgeTypedLegacyStackTagEqualityRuntime.runtime,ForgeTypedLegacyStackTagEqualityRuntime.stack,"requireStackTagEquality"),
        ENCHANTMENT_LEVEL_ON_V115(ForgeTypedLegacyEnchantmentRuntime.onV115Profile,ForgeTypedLegacyEnchantmentRuntime.abi,"1.15.0",
            ForgeTypedLegacyEnchantmentRuntime.runtime,ForgeTypedLegacyEnchantmentRuntime.stack,"requireEnchantmentLevel"),
        ENCHANTMENT_LEVEL(ForgeTypedLegacyEnchantmentRuntime.profile,ForgeTypedLegacyEnchantmentRuntime.abi,"1.13.0",
            ForgeTypedLegacyEnchantmentRuntime.runtime,ForgeTypedLegacyEnchantmentRuntime.stack,"requireEnchantmentLevel"),
        LIVING_DROPS(ForgeTypedLegacyLivingDropsRuntime.profile,ForgeTypedLegacyLivingDropsRuntime.abi,"1.12.0",
            ForgeTypedLegacyLivingDropsRuntime.runtime,ForgeTypedLegacyLivingDropsRuntime.stock,"requireLivingDropsSlot"),
        LIVING_ATTACK(ForgeTypedLegacyLivingAttackRuntime.profile,ForgeTypedLegacyLivingAttackRuntime.abi,"1.11.0",
            ForgeTypedLegacyLivingAttackRuntime.runtime,ForgeTypedLegacyLivingAttackRuntime.stock,"requireLivingAttackSlots"),
        PLAYER_CLONE_ON_V111(ForgeTypedLegacyPlayerCloneRuntime.coinstallProfile,ForgeTypedLegacyPlayerCloneRuntime.abi,"1.11.0",
            ForgeTypedLegacyPlayerCloneRuntime.runtime,ForgeTypedLegacyPlayerCloneRuntime.stock,"requirePlayerCloneSlot"),
        PLAYER_CLONE(ForgeTypedLegacyPlayerCloneRuntime.profile,ForgeTypedLegacyPlayerCloneRuntime.abi,"1.10.0",
            ForgeTypedLegacyPlayerCloneRuntime.runtime,ForgeTypedLegacyPlayerCloneRuntime.stock,"requirePlayerCloneSlot"),
        PLAYER_EVENT(ForgeTypedLegacyPlayerEventRuntime.profile,ForgeTypedLegacyPlayerEventRuntime.abi,"1.9.0",
            ForgeTypedLegacyPlayerEventRuntime.runtime,ForgeTypedLegacyPlayerEventRuntime.stock,"requirePlayerEventSlot"),
        ENTITY_EVENT(ForgeTypedLegacyEntityEventRuntime.profile,ForgeTypedLegacyEntityEventRuntime.abi,"1.8.0",
            ForgeTypedLegacyEntityEventRuntime.runtime,ForgeTypedLegacyEntityEventRuntime.stock,"requireEntityEventSlots"),
        NBT_ON_V18("forge1122-typed-shared-legacy-nbt-on-v18-v1",abi,"1.8.0",runtime,stock,"requirePredicate"),
        HURT_ON_V18("forge1122-typed-shared-legacy-hurt-on-v18-v1",ForgeTypedLegacyHurtRuntime.abi,"1.8.0",
            ForgeTypedLegacyHurtRuntime.runtime,ForgeTypedLegacyHurtRuntime.stock,"requireHurtAmount"),
        WORLD_EVENT_ON_V18("forge1122-typed-shared-legacy-world-event-on-v18-v1",ForgeTypedLegacyWorldEventRuntime.abi,"1.8.0",
            ForgeTypedLegacyWorldEventRuntime.runtime,ForgeTypedLegacyWorldEventRuntime.stock,"requireWorldEventSlot"),
        NATIVE_EVENTS(ForgeNativeEventSlots.profile, ForgeNativeEventSlots.token, ForgeNativeEventSlots.version,
            ForgeNativeEventSlots.runtime, ForgeTypedLegacyHurtRuntime.stock, "requireNativeEventSlots"),
        NATIVE_EVENT_STACK(ForgeNativeEventSlots.stackProfile, ForgeNativeEventSlots.stackToken,
            ForgeNativeEventSlots.stackVersion, ForgeNativeEventSlots.stackRuntime,
            ForgeTypedLegacyStackItemTagRuntime.stack, "requireStackItemTagComparison");

        val nativeSlots: Boolean get() = this == NATIVE_EVENTS || this == NATIVE_EVENT_STACK

        val requiresV112Cohabitation: Boolean
            get() = this == PLAYER_CLONE_ON_V112 || this == LIVING_ATTACK_ON_V112

        val requiresV18Cohabitation: Boolean
            get() = this == NBT_ON_V18 || this == HURT_ON_V18 || this == WORLD_EVENT_ON_V18

        fun descriptor(method: String): Pair<List<String>,String>? = when(this) {
            NATIVE_EVENTS -> null // helper signatures are bound by the selected event role
            NBT, NBT_ON_HURT, NBT_ON_V18, NBT_ON_V115 -> if(method=="matches") listOf("java.lang.String",base,base,"boolean") to "boolean" else null
            WORLD_EVENT, WORLD_EVENT_ON_V18 -> if(method=="read") listOf("java.lang.String",slot) to ForgeTypedLegacyWorldEventRuntime.world else null
            STACK_ITEM_TAG_COMPARISON, NATIVE_EVENT_STACK -> if(method in setOf("sameItem","sameTags")) listOf("java.lang.String",slot,slot) to "boolean" else null
            STACK_TAG_EQUALITY, STACK_TAG_EQUALITY_ON_V115 -> if(method=="same") listOf("java.lang.String",slot,slot) to "boolean" else null
            ENCHANTMENT_LEVEL, ENCHANTMENT_LEVEL_ON_V115 -> if(method=="read") listOf("java.lang.String","int",slot) to "int" else null
            LIVING_DROPS -> if(method=="read") listOf("java.lang.String",slot) to ForgeTypedLegacyLivingDropsRuntime.listType else null
            LIVING_ATTACK, LIVING_ATTACK_ON_V112 -> when(method) {
                "source" -> listOf("java.lang.String",slot) to ForgeTypedLegacyLivingAttackRuntime.damageSource
                "amount" -> listOf("java.lang.String",slot) to "float"
                else -> null
            }
            PLAYER_CLONE, PLAYER_CLONE_ON_V111, PLAYER_CLONE_ON_V112 -> if(method=="player" || method=="original")
                listOf("java.lang.String",ForgeTypedLegacyPlayerCloneRuntime.clone) to ForgeTypedLegacyPlayerCloneRuntime.player else null
            PLAYER_EVENT -> if(method=="player") listOf("java.lang.String",slot) to ForgeTypedLegacyPlayerEventRuntime.player else null
            ENTITY_EVENT -> when(method) {
                "entity" -> listOf("java.lang.String",slot) to ForgeTypedLegacyEntityEventRuntime.entity
                "living" -> listOf("java.lang.String",ForgeTypedLegacyEntityEventRuntime.livingOwner) to
                    ForgeTypedLegacyEntityEventRuntime.living
                else -> null
            }
            HURT, HURT_ON_V18 -> when(method) {
                "read" -> listOf("java.lang.String",slot) to "float"
                "assign" -> listOf("java.lang.String",slot,"float") to "float"
                else -> null
            }
        }
    }
    internal data class Edit(val offset: Int,val change: Change,val counts: Boolean=true)
    internal data class Planned(val edits: Map<Path,List<Edit>>,val inputs: Inputs,val artifact: PinnedPortCandidate,
        val capability: Capability=Capability.NBT)

    fun requirePhysicalTopology(project: Path): List<Path> {
        val root=project.toAbsolutePath().normalize()
        require(root==root.toRealPath() && Files.isDirectory(root.resolve("java"),NOFOLLOW_LINKS)) {
            "Expected a physical flat author java source root"
        }
        val all=Files.walk(root).use { it.limit(513).toList() }
        require(all.size<=512 && all.none(Files::isSymbolicLink)) { "Unbounded or symlinked authorship topology" }
        val files=all.filter { Files.isRegularFile(it,NOFOLLOW_LINKS) }
        val author=files.filter { it.fileName.toString().endsWith(".java") }
        val disallowed=setOf(".kt",".kts",".scala",".groovy",".sbt",".clj",".class",".jar",".gradle")
        require(author.size in 1..32 && author.all { it.startsWith(root.resolve("java")) } &&
            files.none { p -> disallowed.any { p.fileName.toString().endsWith(it,ignoreCase=true) } } &&
            all.none { Files.isDirectory(it,NOFOLLOW_LINKS) && it.fileName.toString() in setOf(".git",".gradle","build","target") }) {
            "Unproven authored build topology, extra Java root or foreign JVM input"
        }
        require(author.all { Files.size(it)<=1_048_576L } && author.sumOf(Files::size)<=2_097_152L) { "Authored NBT source cohort exceeds bounded proof" }
        return author.sorted()
    }

    class Inputs(private val manifest: Path,private val capability: Capability=Capability.NBT) {
        private val rows=readSelector()
        val old=Path.of(rows[1])
        val target=Path.of(rows[2])
        private fun readSelector(): List<String> {
            physical(manifest)
            val bytes=Files.newInputStream(manifest,READ,NOFOLLOW_LINKS).use { it.readNBytes(16385) }
            require(bytes.size<=16384) { "Too large legacy NBT route manifest" }
            val rows=bytes.toString(Charsets.UTF_8).removeSuffix("\n").split('\n')
            require(rows.size==3 && rows[0]==capability.selector) { "Expected legacy NBT selector and two exact absolute compiler paths" }
            return rows
        }
        fun verify() {
            require(readSelector()==rows) { "Legacy NBT route selection changed" }
            val sdk = if (capability.nativeSlots) ForgeNativeEventSlots.clientSdk else targetPin
            for((path,hash) in listOf(old to oldPin,target to sdk)) {
                physical(path)
                val d=MessageDigest.getInstance("SHA-256")
                Files.newInputStream(path,READ,NOFOLLOW_LINKS).use {
                    val buf=ByteArray(65536)
                    while(true){val n=it.read(buf);if(n<0)break;d.update(buf,0,n)}
                }
                require(HexFormat.of().formatHex(d.digest())==hash) { "Legacy NBT compiler SDK pin mismatch" }
                JarFile(path.toFile(),false).use { require(it.manifest?.mainAttributes?.getValue("Class-Path")==null &&
                    it.manifest?.mainAttributes?.getValue("Multi-Release")==null &&
                    it.getJarEntry(capability.slot.replace('.','/')+".class")!=null) { "Unqualified legacy NBT compiler authority" } }
            }
        }
        private fun physical(path: Path) {
            require(path.isAbsolute && path==path.normalize() && path==path.toRealPath() &&
                Files.isRegularFile(path,NOFOLLOW_LINKS)) { "Legacy NBT compiler input is not a physical regular file" }
        }
    }

    fun requireCopiedRuntime(file: Path, artifact: PinnedPortCandidate) {
        require(Files.isRegularFile(file,NOFOLLOW_LINKS)) { "Shared NBT runtime copy is not a physical file" }
        val digest=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file,READ,NOFOLLOW_LINKS).use {
            val data=ByteArray(65536)
            while(true) {
                val n=it.read(data)
                if(n<0)break
                digest.update(data,0,n)
            }
        }
        require(HexFormat.of().formatHex(digest.digest())==artifact.entry.sha256) { "Staged shared NBT runtime digest changed" }
    }

    private val planner=ForgeTypedRegistryFieldPlanner(TypedRegistryFieldSchema(stock,"",emptyList()))
    fun plan(sources: Map<Path,String>, inputPath: Path, artifact: PinnedPortCandidate,
             capability: Capability=Capability.NBT): Planned {
        require(capability==Capability.NBT || capability==Capability.NBT_ON_HURT || capability==Capability.NBT_ON_V18 || capability==Capability.NBT_ON_V115)
        val inputs=Inputs(inputPath.toAbsolutePath().normalize(),capability)
        inputs.verify()
        val edits=planner.analyze(sources,listOf(inputs.old),"old") { graph ->
            graph.associate { scope -> scope.file to oldEdits(scope,sources.getValue(scope.file)) }
        }.filterValues { it.isNotEmpty() }
        return Planned(edits,inputs,artifact,capability)
    }

    private fun oldEdits(scope: ForgeTypedRegistryFieldPlanner.Scope,text: String): List<Edit> = with(scope) {
        require("\\u" !in text) { "Unicode escape outside exact legacy NBT source scope" }
        val edits=mutableListOf<Edit>()
        fun bound(p: TreePath,q: String): Boolean {
            val e=trees.getElement(p)
            return e is TypeElement && e.qualifiedName.contentEquals(q) && trees.getPath(e)==null
        }
        fun pos(node: Tree)=trees.sourcePositions.getStartPosition(unit,node).toInt()
        fun end(node: Tree)=trees.sourcePositions.getEndPosition(unit,node).toInt()
        fun line(node: Tree)=unit.lineMap.getLineNumber(pos(node).toLong()).toInt()
        fun reject(node: Tree,msg: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(node),msg)
        fun isLegacy(p: TreePath): Boolean {
            val e=trees.getElement(p) as? ExecutableElement ?: return false
            val owner=e.enclosingElement as? TypeElement ?: return false
            return owner.qualifiedName.contentEquals(stock) && trees.getPath(owner)==null &&
                e.simpleName.contentEquals("func_181123_a") && e.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) &&
                e.typeParameters.isEmpty() && !e.isVarArgs && e.returnType.toString()=="boolean" &&
                e.parameters.map { it.asType().toString() }==listOf(base,base,"boolean")
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitImport(t: ImportTree,u: Unit?) {
                if(t.isStatic && t.qualifiedIdentifier.toString() in setOf("$stock.*","$stock.func_181123_a"))
                    reject(t,"Native NBT static import outside the explicitly qualified runtime call")
                super.visitImport(t,u)
            }
            override fun visitMemberReference(t: MemberReferenceTree,u: Unit?) {
                if(isLegacy(currentPath)) reject(t,"Open NBT comparator reference cannot be rebound to a versioned call")
                super.visitMemberReference(t,u)
            }
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                val p=currentPath
                val sp=TreePath(p,t.methodSelect)
                if(isLegacy(sp)) {
                    val name=t.methodSelect as? MemberSelectTree ?: reject(t,"Missing explicit stock NBT qualifier")
                    if(!bound(TreePath(sp,name.expression),stock) || t.typeArguments.isNotEmpty() || t.arguments.size!=3)
                        reject(t,"Missing explicit stock NBT qualifier or exact legacy parameter list")
                    val a=pos(name)
                    val b=end(name)
                    if(a<0 || b !in (a+1)..text.length || text.substring(a,b) !in setOf("NBTUtil.func_181123_a","$stock.func_181123_a"))
                        reject(t,"No canonical original NBT selector before arguments")
                    val arg=pos(t.arguments.first())
                    if(arg !in (b+1)..text.length || !Regex("[ \\t]*\\([ \\t\\r\\n]*").matches(text.substring(b,arg)))
                        reject(t,"No canonical original argument opening")
                    val open=text.indexOf('(',b)
                    val prior=text.substring(a,open+1)
                    val replacement="$runtime.matches(\"$abi\", "
                    edits+=Edit(a,Change(file,line(t),"Preserve old NBT matching and virtual list dispatch through the pinned shared runtime",
                        prior,replacement,Confidence.HIGH,profile))
                }
                super.visitMethodInvocation(t,u)
            }
        }.scan(unit,null)
        return edits
    }

    fun verifyStaged(plan: Planned, staged: Map<Path,String>) {
        plan.inputs.verify()
        plan.artifact.verify()
        val cap=plan.capability
        val eventSlots = cap.nativeSlots
        val expectedSlots = if (eventSlots) {
            ForgeNativeEventSlots.verify(plan.artifact, cap)
            plan.edits.flatMap { (file, edits) -> edits.filter { it.counts }.map {
                file to it.change.after.substringBefore('(')
            } }.toMutableList()
        } else null
        val expected=plan.edits.values.sumOf { edits -> edits.count(Edit::counts) }
        var calls=0
        var bootstrap=0
        planner.analyze(staged,listOf(plan.inputs.target,plan.artifact.artifact),"target") { graph ->
            graph.forEach { scope ->
                object : TreePathScanner<Unit,Unit>() {
                    override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                        val e=scope.trees.getElement(currentPath) as? ExecutableElement
                        val type=e?.enclosingElement as? TypeElement
                        val method=e?.simpleName?.toString()
                        val owner = type?.qualifiedName?.toString()
                        val role = if (eventSlots) ForgeNativeEventSlots.role(owner, cap)
                                   else cap.takeIf { owner == it.namespace }
                        val expectedSignature = if (role != null && method != null) role.descriptor(method) else null
                        if (type != null && role != null && expectedSignature != null) {
                            require(scope.trees.getPath(type)==null && e.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) &&
                                e.parameters.map { it.asType().toString() }==expectedSignature.first &&
                                e.returnType.toString()==expectedSignature.second &&
                                (t.arguments.firstOrNull() as? LiteralTree)?.value==role.token &&
                                (expectedSlots == null || expectedSlots.remove(scope.file to "$owner.$method"))) {
                                "Staged NBT runtime call is not the audited version capability and descriptor"
                            }
                            calls++
                        } else if(type?.qualifiedName?.contentEquals(cap.namespace)==true && e.simpleName.contentEquals(cap.bootstrap)) {
                            require(scope.trees.getPath(type)==null && e.modifiers==setOf(Modifier.PUBLIC,Modifier.STATIC) &&
                                e.parameters.map { it.asType().toString() }==listOf("java.lang.String") &&
                                e.returnType.toString()=="java.lang.Object" &&
                                (t.arguments.singleOrNull() as? LiteralTree)?.value==cap.token) {
                                "Staged NBT bootstrap does not assert the exact audited capability"
                            }
                            val ancestors=generateSequence(currentPath.parentPath) { it.parentPath }
                            val callbackPath=ancestors.firstOrNull { it.leaf is MethodTree }
                                ?: error("Missing native legacy NBT event wrapper")
                            val callback=scope.trees.getElement(callbackPath) as? ExecutableElement
                                ?: error("Missing typed native legacy NBT event method")
                            val host=callback.enclosingElement as? TypeElement
                                ?: error("Missing typed native legacy NBT host shape")
                            fun annotation(el: Element,name: String): AnnotationMirror? =
                                el.annotationMirrors.singleOrNull { mirror ->
                                    val symbol=mirror.annotationType.asElement() as? TypeElement
                                    symbol?.qualifiedName?.contentEquals(name)==true &&
                                        scope.trees.getPath(symbol)==null
                                }
                            val nativeMod=annotation(host,"net.minecraftforge.fml.common.Mod")
                            val event=annotation(callback,"net.minecraftforge.fml.common.Mod.EventHandler")
                            val eventType=(callback.parameters.singleOrNull()?.asType() as? DeclaredType)?.asElement()
                            val method=callbackPath.leaf as MethodTree
                            val first=method.body?.statements?.firstOrNull() as? TryTree
                            val matchedDependency=nativeMod?.elementValues?.entries?.singleOrNull {
                                it.key.simpleName.contentEquals("dependencies")
                            }?.value?.value as? String
                            require(event!=null && eventType is TypeElement &&
                                eventType.qualifiedName.contentEquals("net.minecraftforge.fml.common.event.FMLPreInitializationEvent") &&
                                scope.trees.getPath(eventType)==null && first!=null &&
                                generateSequence(currentPath.parentPath) { it.parentPath }.any { it.leaf===first } &&
                                matchedDependency?.split(';')?.count { it=="required-after:modporter_legacy_runtime_1122@[${cap.version}]" }==1
                            ) { "Legacy NBT bootstrap did not bind the exact native preInit event and pinned dependency" }
                            bootstrap++
                        }
                        super.visitMethodInvocation(t,u)
                    }
                }.scan(scope.unit,null)
            }
        }
        require(expectedSlots.isNullOrEmpty()) { "Native slot calls were not rebound to their exact helpers" }
        require(bootstrap==1) { "Expected a single exact native NBT capability bootstrap" }
        require(calls==expected) { "Runtime source contains missing or unexpected NBT capability calls" }
    }
}
