package com.modporter.rules.forge1122to1165

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.FieldInfo
import javassist.bytecode.MethodInfo
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.zip.ZipFile

/**
 * Shared, authenticated paired SDK context for a single --sdk-lock migration run.
 * Holds bytecode indices, JavaParser type solvers (without reflection), and vanilla asset paths.
 */
internal class Forge1122SdkContext(
    val sdkPair: SdkPair,
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
) {
    val allVerifiedCandidates: List<com.modporter.dependencies.PinnedPortCandidate> =
        portCandidates.verifyFor(PlatformCoordinate("forge", "1.16.5"))
    val candidateJars: List<Path> = allVerifiedCandidates.map { it.artifact }
    private var projectBound = false
    private var activeCompileJars: List<Path> = candidateJars
    private var activeRuntimeJars: List<Path> = candidateJars
    private var cachedBoundBridgePackages: Map<String, String>? = null
    private var cachedRuntimeModIds: Set<String>? = null
    private var boundImportedFqns: Set<String> = emptySet()
    private val recordedLegacyCoreModIds = java.util.concurrent.ConcurrentHashMap<Path, Set<String>>()

    fun recordLegacyCoreModIds(modDir: Path, ids: Set<String>) {
        if (ids.isNotEmpty()) {
            recordedLegacyCoreModIds[modDir.toAbsolutePath().normalize()] = ids
        }
    }

    fun legacyCoreModIdsFor(modDir: Path): Set<String> =
        recordedLegacyCoreModIds[modDir.toAbsolutePath().normalize()].orEmpty()

    val activeRuntimeModIds: Set<String>
        get() {
            cachedRuntimeModIds?.let { return it }
            val jarsToScan = if (projectBound) activeRuntimeJars else emptyList()
            val ids = LinkedHashSet<String>()
            val modIdRegex = Regex("""modId\s*=\s*"([^"]+)"""")
            for (jar in jarsToScan) {
                runCatching {
                    ZipFile(jar.toFile()).use { zip ->
                        val entry = zip.getEntry("META-INF/mods.toml") ?: return@use
                        val toml = zip.getInputStream(entry).bufferedReader(UTF_8).use { it.readText() }
                        for (m in modIdRegex.findAll(toml)) {
                            val id = m.groupValues[1].trim()
                            if (id.isNotEmpty()) {
                                ids += id
                                ids += id.lowercase()
                            }
                        }
                    }
                }
            }
            cachedRuntimeModIds = ids
            return ids
        }

    private fun isSelfCandidate(
        candidate: com.modporter.dependencies.PinnedPortCandidate,
        metadata: Forge1122ModMetadata,
    ): Boolean = Forge1122To1165GradleBuildPass.candidateOwnedByProject(candidate, metadata)

    fun bindProject(modDir: Path, metadata: Forge1122ModMetadata) {
        val buildFile = modDir.resolve("build.gradle")
        val buildText = if (java.nio.file.Files.isRegularFile(buildFile)) buildFile.toFile().readText(UTF_8) else ""
        val externalCandidates = allVerifiedCandidates.filterNot { isSelfCandidate(it, metadata) }
        if ("net.minecraftforge.gradle" in buildText) {
            activeRuntimeJars = externalCandidates
                .filter { "implementation fg.deobf('${it.entry.coordinate}')" in buildText }
                .map { it.artifact }
            activeCompileJars = externalCandidates
                .filter { "fg.deobf('${it.entry.coordinate}')" in buildText }
                .map { it.artifact }
        } else {
            val matched = Forge1122To1165GradleBuildPass.selectMatchingPortCandidates(externalCandidates, metadata, buildText)
            val relocations = metadata.packageRelocations
            val relocated = if (relocations.isEmpty()) emptyList() else matched.filter { c ->
                relocations.any { (fromPkg, _) ->
                    val cleanFrom = fromPkg.trimEnd('.')
                    c.entry.packagePrefixes.any { pref ->
                        val cleanPref = pref.trimEnd('.')
                        cleanPref == cleanFrom || cleanPref.startsWith("$cleanFrom.")
                    }
                }
            }
            activeCompileJars = matched.map { it.artifact }
            activeRuntimeJars = matched.filterNot { it in relocated }.map { it.artifact }
        }
        projectBound = true
        boundImportedFqns = metadata.importedFqns
        cachedBoundBridgePackages = null
        cachedRuntimeModIds = null
    }

    val sourceJars: List<Path> get() = (listOf(sdkPair.source) + sdkPair.sourceClasspath + activeCompileJars).distinct()
    val targetJars: List<Path> get() = (listOf(sdkPair.target) + sdkPair.targetClasspath + activeCompileJars).distinct()

    val targetIndex: Forge1122SdkIndex by lazy { Forge1122SdkIndex.load(targetJars) }
    val sourceIndex: Forge1122SdkIndex by lazy {
        Forge1122SdkIndex.load(sourceJars).also { it.fallbackIndex = targetIndex }
    }

    val sourceAssets: Set<String> by lazy { indexAssets(sourceJars) }
    val targetAssets: Set<String> by lazy { indexAssets(targetJars) }

    val catalogBridgePackages: Map<String, String>
        get() {
            cachedBoundBridgePackages?.let { return it }
            val jarsToScan = if (projectBound) activeRuntimeJars else emptyList()
            val map = LinkedHashMap<String, String>()
            for (jar in jarsToScan) {
                ZipFile(jar.toFile()).use { zip ->
                    val bridgeCandidates = LinkedHashMap<String, String>()
                    val allEntries = zip.entries().asSequence().toList()
                    for (entry in allEntries) {
                        val name = entry.name
                        if (!name.endsWith(".class") || '$' in name) continue
                        val simple = name.substringAfterLast('/').removeSuffix(".class")
                        if (simple.startsWith("ModporterLegacy")) {
                            val pkg = name.substringBeforeLast('/', "").replace('/', '.')
                            if (pkg.isNotEmpty() && ".repackage." !in pkg) {
                                bridgeCandidates.putIfAbsent(simple, pkg)
                            }
                        }
                    }
                    if (bridgeCandidates.isEmpty()) return@use
                    val exposedSimples = HashSet<String>()
                    fun checkTypeRef(ref: String?) {
                        if (ref.isNullOrEmpty()) return
                        for ((simple, pkg) in bridgeCandidates) {
                            if (simple in exposedSimples) continue
                            val dottedPrefix = "$pkg.$simple"
                            val descPrefix = "L${pkg.replace('.', '/')}/$simple"
                            if (ref == dottedPrefix ||
                                ref.startsWith("$dottedPrefix$") ||
                                "$descPrefix;" in ref ||
                                "$descPrefix$" in ref
                            ) {
                                exposedSimples += simple
                            }
                        }
                    }
                    for (entry in allEntries) {
                        if (exposedSimples.size == bridgeCandidates.size) break
                        val name = entry.name
                        if (entry.isDirectory || !name.endsWith(".class") || name == "module-info.class" || name.startsWith("META-INF/")) continue
                        val baseSimple = name.substringAfterLast('/').removeSuffix(".class").substringBefore('$')
                        if (baseSimple == "package-info" || baseSimple.startsWith("ModporterLegacy")) continue
                        val cf = runCatching {
                            DataInputStream(zip.getInputStream(entry).buffered()).use { ClassFile(it) }
                        }.getOrNull() ?: continue
                        if (cf.accessFlags and AccessFlag.PUBLIC == 0) continue
                        if (projectBound && boundImportedFqns.isNotEmpty()) {
                            val clsLower = name.removeSuffix(".class").replace('/', '.').substringBefore('$').lowercase()
                            val isImported = boundImportedFqns.any { imp -> clsLower == imp || clsLower.startsWith("$imp.") || imp.startsWith("$clsLower.") }
                            if (!isImported) continue
                        }
                        checkTypeRef(cf.superclass)
                        cf.interfaces?.forEach(::checkTypeRef)
                        checkTypeRef((cf.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature)
                        for (rawField in cf.fields) {
                            val fi = rawField as? FieldInfo ?: continue
                            if (fi.accessFlags and AccessFlag.PRIVATE != 0) continue
                            checkTypeRef(fi.descriptor)
                            checkTypeRef((fi.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature)
                        }
                        for (rawMethod in cf.methods) {
                            val mi = rawMethod as? MethodInfo ?: continue
                            if (mi.accessFlags and AccessFlag.PRIVATE != 0) continue
                            checkTypeRef(mi.descriptor)
                            checkTypeRef((mi.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature)
                        }
                    }
                    for ((simple, pkg) in bridgeCandidates) {
                        if (simple in exposedSimples) {
                            map.putIfAbsent(simple, pkg)
                        }
                    }
                }
            }
            cachedBoundBridgePackages = map
            return map
        }

    fun bridgePackage(bridgeSimpleName: String, fallback: String): String =
        catalogBridgePackages[bridgeSimpleName] ?: fallback

    fun isProvidedByCatalog(bridgeSimpleName: String): Boolean =
        bridgeSimpleName in catalogBridgePackages

    fun createSourceSolver(sourceRoots: List<Path>): CombinedTypeSolver {
        val solver = CombinedTypeSolver()
        for (jar in (listOf(sdkPair.source) + sdkPair.sourceClasspath + activeCompileJars).distinct()) {
            solver.add(JarTypeSolver(jar))
        }
        val config = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        for (root in sourceRoots) {
            solver.add(JavaParserTypeSolver(root, config))
        }
        solver.add(JdkClassFileTypeSolver())
        return solver
    }

    private fun indexAssets(jars: List<Path>): Set<String> {
        val assets = HashSet<String>(4096)
        for (jar in jars) {
            ZipFile(jar.toFile()).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (name.startsWith("assets/") || name.startsWith("data/")) {
                        assets.add(name)
                    }
                }
            }
        }
        return assets
    }
}
