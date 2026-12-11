package com.modporter.rules.backport

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.core.provenance.VerifiedJavaNativeSpans
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact
import com.modporter.core.provenance.VerifiedJavaNativeSpans.Probe
import com.modporter.routes.ReviewedRouteRuleScope
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Pure source rewrite after paired, closed authentic compiler scopes. No runtime installed or evidence imported. */
internal class ReviewedForge1192LootRegistryKeys private constructor(
    private val source: Path,
    private val nativeSource: Map<String,String>,
    private val staged: Path,
    private val nativeStaged: Map<String,String>,
    private val edits: List<Edit>,
    private val profile: Profile,
) : ReviewedRouteRuleScope {
    private data class Edit(val file: String, val before: String, val projected: String, val line: Int)

    override val name = "Reviewed native ${profile.label}"
    override val order = Int.MIN_VALUE
    override val migratesBuildRoot = true
    override val registeredRuleIds = setOf(profile.ruleId)
    private var applied = false
    private fun verifyInputs() {
        require(inventory(source)==nativeSource && inventory(staged)==nativeStaged) {
            "Reviewed original or staged native ${profile.label} scope Java graph changed"
        }
    }
    private fun accepted(p: Path): PassResult {
        val match = RuleExecution()
        val changes = edits.map { e ->
            val file = p.resolve(e.file)
            match.match(profile.ruleId,file,e.line).accept()
            Change(file,e.line,"Resolve the same native ${profile.label}",
                e.before,e.projected,Confidence.HIGH,profile.ruleId)
        }
        return match.recordIn(PassResult(name,changes,notes=listOf(
            ReportNote("Native ${profile.label}", if (profile.usesResourceFactory) "Preserves the native ResourceKey.create overload and original identifier expression. No bootstrap, placement, codec or noise conversion."
                else "Preserves DeferredRegister overload, namespace expression and suppliers. No lifecycle or codec conversion.")
        )))
    }
    override fun analyze(projectDir: Path): PassResult {
        require(physical(projectDir)==source) { "Reviewed native ${profile.label} scope analysis requires the original source" }
        verifyInputs()
        return accepted(source)
    }
    override fun apply(projectDir: Path): PassResult {
        val dest=physical(projectDir)
        require(dest!=source&&dest!=staged&&!dest.startsWith(source)&&!dest.startsWith(staged)&&
          !source.startsWith(dest)&&!staged.startsWith(dest)&&inventory(dest)==nativeSource) {
            "Reviewed native ${profile.label} scope requires a fresh matching copied output workspace"
        }
        verifyInputs()
        val replacements=linkedMapOf<Path,Path>()
        try {
            // Stage every file before changing the copied output. Each rename
            // is atomic on its own; there is no directory-level I/O transaction.
            for (e in edits) {
                val out=dest.resolve(e.file)
                val temp=Files.createTempFile(out.parent,".modporter-loot-registry-keys-",".tmp")
                replacements[out]=temp
                Files.write(temp,e.projected.toByteArray(UTF_8))
            }
            for ((out,temp) in replacements) Files.move(temp,out,ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { replacements.values.forEach(Files::deleteIfExists) }
        applied=true
        return accepted(dest)
    }
    override fun finishProject(projectDir: Path) = Unit
    override fun verifyFinalOutput(projectDir: Path) {
        val targetEnv=ReviewedForge1192DimensionKey.TARGET_ENVELOPE.mapValues {
            ReviewedForge1192DimensionKey.sha(it.value.toByteArray(UTF_8))
        }
        require(applied && inventory(physical(projectDir))==nativeStaged+targetEnv) {
            "Later pipeline changes do not match the reviewed native ${profile.label} scope workspace"
        }
        verifyInputs()
    }

    private enum class Profile(
        val header: String, val ruleId: String, val label: String,
        val originalRolePin: String, val kind: Forge1192ReviewedLootRegistryKeys.Kind,
    ) {
        LOOT("profile\tPUBLISHER_1201_TO_FORGE_435_LOOT_REGISTRY_KEYS",
            "forge1192-reviewed-loot-registry-keys", "loot serializer registry key",
            "3621b4ebe6db5e5d46c50e2d96236a851e3e4ee6e1c08e5c21e19e1c43f086f8",
            Forge1192ReviewedLootRegistryKeys.Kind.LOOT),
        EVENT_ATTRIBUTE("profile\tPUBLISHER_1201_TO_FORGE_435_EVENT_ATTRIBUTE_REGISTRY_KEYS",
            "forge1192-reviewed-event-attribute-registry-keys", "game event or attribute registry key",
            "0b10ca2ff1d87c4a7f2c011ed733b8f7dbd8b9fd7ece78eb520f9a2989a7dc4c",
            Forge1192ReviewedLootRegistryKeys.Kind.EVENT_ATTRIBUTE),
        STRUCTURE("profile\tPUBLISHER_1201_TO_FORGE_435_STRUCTURE_REGISTRY_KEYS",
            "forge1192-reviewed-structure-registry-keys", "structure factory registry key",
            "44a19d4c0386b0d8af5111770b3418fb251800eb4cb4be900a4c5c685b3365f9",
            Forge1192ReviewedLootRegistryKeys.Kind.STRUCTURE),
        FEATURE_RESOURCE("profile\tPUBLISHER_1201_TO_FORGE_435_FEATURE_RESOURCE_KEYS",
            "forge1192-reviewed-feature-resource-keys", "configured or placed feature resource key",
            "265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646",
            Forge1192ReviewedLootRegistryKeys.Kind.FEATURE_RESOURCE),
        NOISE_RESOURCE("profile\tPUBLISHER_1201_TO_FORGE_435_NOISE_RESOURCE_KEYS",
            "forge1192-reviewed-noise-resource-keys", "worldgen noise or density resource key",
            "97f3f19ef48d6cc4739fae27cb58ec7897629391f4c433cb7e08cf3ab5861ab1",
            Forge1192ReviewedLootRegistryKeys.Kind.NOISE_RESOURCE),
        STRUCTURE_RESOURCE("profile\tPUBLISHER_1201_TO_FORGE_435_STRUCTURE_RESOURCE_KEYS",
            "forge1192-reviewed-structure-resource-keys", "structure or structure set resource key",
            "320cadb6b981179b9d216abd8ab49608e29ae3df50f05a8a5b7408ef6f6d142e",
            Forge1192ReviewedLootRegistryKeys.Kind.STRUCTURE_RESOURCE),
        DIMENSION_RESOURCE("profile\tPUBLISHER_1201_TO_FORGE_435_DIMENSION_RESOURCE_COHORT",
            "forge1192-reviewed-dimension-resource-cohort", "dimension type, level or level-stem resource key",
            "c9267aa716d9855207a00344b9a6c510b57c44e53d9e5ec588e5cc392bf4eb98",
            Forge1192ReviewedLootRegistryKeys.Kind.DIMENSION_RESOURCE);
        val usesResourceFactory get() = this == FEATURE_RESOURCE || this == NOISE_RESOURCE || this == STRUCTURE_RESOURCE || this == DIMENSION_RESOURCE
        companion object {
            fun identify(header: String?) = entries.singleOrNull { it.header==header }
        }
    }
    companion object {
        private const val MODERN = "265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646"
        private const val MODERN_DFU = "6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef"
        private const val LEGACY_DFU = "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d"
        private const val LEGACY = "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"
        private const val ROOT = "src/main/java"
        private val HASH = Regex("[a-f0-9]{64}")
        private fun physical(p: Path) = ReviewedForge1192DimensionKey.physical(p)
        private fun inventory(p: Path) = ReviewedForge1192DimensionKey.readClosedProject(p)
            .mapValues { ReviewedForge1192DimensionKey.sha(it.value) }

        private fun bounded(p: Path, src: Path, limit: Long): Path = physical(p).also { x ->
            require(!x.startsWith(src) && Files.isRegularFile(x, NOFOLLOW_LINKS) && Files.size(x) in 1..limit) {
                "Expected a physical independent compiler input"
            }
        }

        fun selects(p: Path, src: Path): Boolean = Files.newBufferedReader(bounded(p,physical(src),16384),UTF_8)
            .use { Profile.identify(it.readLine()) != null }

        fun load(p: Path, src: Path): ReviewedForge1192LootRegistryKeys {
            val source = physical(src)
            val lines = Files.readAllLines(bounded(p,source,16384),UTF_8)
            require(lines.size in 7..23) { "Incomplete native registry key proof manifest" }
            val profile = requireNotNull(Profile.identify(lines.firstOrNull())) { "Unreviewed native registry key role profile" }
            val verifiedSource = linkedMapOf<String,String>()
            val external = linkedMapOf<String,Path>()
            for (row in lines.drop(1)) {
                val parts = row.split('\t')
                when (parts.first()) {
                    "file" -> require(parts.size == 3 && HASH.matches(parts[1]) &&
                        verifiedSource.putIfAbsent(parts[2],parts[1]) == null) { "Invalid or duplicate source snapshot" }
                    "staged", "modern-classpath", "target-classpath" -> require(parts.size == 2 &&
                        external.putIfAbsent(parts[0],Path.of(parts[1])) == null) { "Invalid or duplicate role manifest" }
                    else -> throw IllegalArgumentException("Unreviewed native ${profile.label} manifest record")
                }
            }
            val staged = physical(requireNotNull(external["staged"]))
            require(!source.startsWith(staged) && !staged.startsWith(source)) { "Expected an independent pre-staged compiler tree" }
            val srcFiles = ReviewedForge1192DimensionKey.readClosedProject(source)
            val targetFiles = ReviewedForge1192DimensionKey.readClosedProject(staged)
            require(srcFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) } == verifiedSource &&
                srcFiles.keys==targetFiles.keys) { "Unreviewed original or staged loot serializer registry key graph change" }
            require(ReviewedForge1192DimensionKey.SOURCE_ENVELOPE.all { (path,text) ->
                srcFiles[path]?.contentEquals(text.toByteArray(UTF_8)) == true
            }) { "Unreviewed compiler source roots/build envelope" }
            fun libs(key: String, digest: String): List<Artifact> {
                val list = Files.readAllLines(bounded(requireNotNull(external[key]),source,262144),UTF_8).map {
                    val f=it.split('\t')
                    require(f.size==2 && HASH.matches(f[0])) { "Invalid pinned Java artifact record" }
                    val artifact=bounded(Path.of(f[1]),source,268435456)
                    require(!artifact.startsWith(staged)) { "Compiler dependency aliases the staged project" }
                    Artifact(artifact,f[0])
                }
                require(list.size in 1..256 && list[0].sha256()==digest) { "Wrong verified native ${profile.label} SDK" }
                return list
            }
            val modernCp = libs("modern-classpath", MODERN)
            val targetCp = libs("target-classpath", LEGACY)
            val selections=srcFiles.filter { (f,bytes)->!bytes.contentEquals(targetFiles.getValue(f)) }.toSortedMap()
            require(selections.size in 1..8) { "Expected one to eight staged pure Java edits in the reviewed native ${profile.label} scope graph" }
            val edits=mutableListOf<Edit>()
            val plans=selections.map { (file,bytes) ->
                require(file.startsWith("$ROOT/")&&file.endsWith(".java")) { "Loot serializer registry key proof cannot change the build envelope" }
                val before=bytes.toString(UTF_8)
                val plan=Forge1192ReviewedLootRegistryKeys.analyze(file,before,profile.kind).orElseThrow {
                    IllegalArgumentException("Expected an exact direct native ${profile.label} " +
                        if (profile.usesResourceFactory) "ResourceKey.create site" else "DeferredRegister site")
                }
                val projected=plan.forTargetCompilerOnly()
                require(targetFiles.getValue(file).contentEquals(projected.toByteArray(UTF_8))) {
                    "Staged native ${profile.label} scope bytes differ from the closed plan"
                }
                edits += Edit(file,before,projected,1+before.take(plan.originalProbes().first().begin()).count { it=='\n' })
                plan
            }
            fun prove(root: Path, cp: List<Artifact>, sites: List<Probe>, legacy: Boolean): VerifiedJavaNativeSpans.Result {
                val dfu=if(legacy) LEGACY_DFU else MODERN_DFU
                val sdk=cp[0].sha256()
                val roles=if(legacy) sdk else profile.originalRolePin
                require(cp.count { it.sha256()==dfu }==1 && cp.count { it.sha256()==roles }==1) {
                    "Missing exact native ${profile.label} roles or DFU compiler authority"
                }
                return VerifiedJavaNativeSpans.prove(root,listOf(root.resolve(ROOT)),cp,
                    Forge1192ReviewedLootRegistryKeys.owners(sdk,roles,!legacy,profile.kind),sites)
            }
            val a=prove(source,modernCp,plans.flatMap { it.originalProbes() },false)
            val b=prove(staged,targetCp,plans.flatMap { it.targetProbes() },true)
            require(Forge1192ReviewedLootRegistryKeys.certifiesCohort(plans,a,true) &&
                Forge1192ReviewedLootRegistryKeys.certifiesCohort(plans,b,false)) {
                "Unproved or cross-role native ${profile.label}"
            }
            val stagedHashes=targetFiles.mapValues { ReviewedForge1192DimensionKey.sha(it.value) }
            require(inventory(source)==verifiedSource && inventory(staged)==stagedHashes) {
                "Original or staged loot serializer registry key graph drifted during paired compile"
            }
            return ReviewedForge1192LootRegistryKeys(source,verifiedSource,staged,stagedHashes,edits.toList(),profile)
        }
    }
}
