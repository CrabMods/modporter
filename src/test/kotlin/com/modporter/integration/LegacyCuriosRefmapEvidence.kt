package com.modporter.integration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

internal object LegacyUpstreamRefmapEvidence {
    private data class Pin(
        val jarName: String, val bytes: Long, val sha: String, val refmap: String, val configs: Set<String>,
        val requireAllCommon: Boolean = false,
        val deferredOnTitle: Set<String> = emptySet()
    )

    private val pins = listOf(
        Pin("ponder-neoforge-1.0.87+mc1.21.1.jar", 822408L,
            "d6b7fdf94359f73dc1fee730eded898d51b3bf0d626710753253becd8e4e6bef", "ponder.refmap.json",
            setOf("ponder-common.mixins.json"), requireAllCommon = true,
            deferredOnTitle = setOf("accessor.BiomeManagerAccessor", "client.accessor.ClientPacketListenerAccessor")),
        Pin("journeymap-121d84332dba0910.jar", 3546019L,
            "121d84332dba09100ea8c654a8c5b75bdf1257639d00aca1210c5dc31f36cb38", "journeymap-refmap.json",
            setOf("journeymap.mixins.json"), requireAllCommon = true,
            deferredOnTitle = setOf("server.ChunkMapAccessor", "client.ClientPacketListenerMixin", "client.WorldSelectionListMixin")),
        Pin("curios-neoforge-9.2.3+1.21.1.jar", 389806L,
            "c8e5e3be32863682e1084c9ee616978ab9e6aa66bd872873a79f2e668889fd40", "curios.refmap.json",
            setOf("curios.mixins.json", "curios.neoforge.mixins.json")),
        Pin("CraftTweaker-neoforge-1.21.1-21.0.38.jar", 3465718L,
            "4c4a95ca706e1aec41145b2db32737f2aebf1fdedefda0b35b651cad3fa4abaf", "crafttweaker.refmap.json",
            setOf("crafttweaker.mixins.json", "crafttweaker.neoforge.mixins.json")),
        Pin("nitrogen_internals-1.21.1-1.1.25-neoforge.jar", 998123L,
            "00cf0e032076f1220c4a8c760a392e12aacb52e4d8e779b9aaf63cd561b40341", "nitrogen_internals.refmap.json",
            setOf("nitrogen_internals.mixins.json")),
        Pin("cumulus_menus-1.21.1-2.0.8-neoforge.jar", 466695L,
            "944c7f6b5ac4223181f4fc3c24d9353bf75239175962270871a32f493f8423ae", "cumulus_menus.refmap.json",
            setOf("cumulus_menus.mixins.json", "cumulus_menus.neoforge.mixins.json"))
    )
    private val warning = Regex(
        """^\[[^\]]+] \[main/WARN] \[mixin/]: Reference map '([a-z_.-]+)' for ([a-z_.-]+) could not be read\. If this is a development environment you can ignore this message$"""
    )
    private val mixing = Regex("""\[mixin/]: Mixing ([a-zA-Z0-9_.$]+) from ([a-z_.-]+) into """)
    private val launch = Regex("""^\[[^\]]+] \[main/INFO] \[cp\.mo\.mo\.Launcher/MODLAUNCHER]: ModLauncher running: args \[--launchTarget, forge(client|server)dev,""")

    fun configName(line: String): String? {
        val (map, config) = warning.matchEntire(line)?.destructured ?: return null
        return config.takeIf { pins.any { it.refmap == map && config in it.configs } }
    }

    internal data class Config(val packageName: String, val active: Set<String>, val count: Int, val hasPlugin: Boolean,
                               val common: Set<String> = emptySet())

    internal fun allCommonApplied(entry: Config, observed: List<String>) =
        !entry.hasPlugin && entry.common.isNotEmpty() && observed.containsAll(entry.common) &&
            observed.all { it in entry.active }

    internal fun titleApplications(entry: Config, observed: List<String>, deferred: Set<String>, serverProven: Boolean) =
        serverProven && !entry.hasPlugin && entry.common.any { it in observed } &&
            observed.any { it !in entry.common } && observed.all { it in entry.active } &&
            deferred.isNotEmpty() && deferred.all { it in entry.active } && observed.containsAll(entry.active - deferred)

    /** Some jars declare the same client classes in a shared and a loader config.
     * Mixin applies a class once. Only credit a second declaration when all its
     * active classes are proven in this exact jar, package and physical side. */
    internal fun duplicateApplications(
        config: String, entries: Map<String, Config>, applications: Map<String, List<String>>
    ): Boolean {
        val entry = entries[config] ?: return false
        if (entry.active.isEmpty() || entry.hasPlugin || entry.packageName.isBlank()) return false
        return entry.active.all { name ->
            entries.any { (other, candidate) ->
                other != config && candidate.packageName == entry.packageName && !candidate.hasPlugin &&
                    name in candidate.active && name in applications[other].orEmpty()
            }
        }
    }

    /** An absent map belongs to the exact loaded dependency only if its own config
     * declares the omission and the log confirms how that config was used. */
    fun verifiedConfigs(lines: List<String>, roots: List<Path>, titleServerLog: Path? = null): Map<String, String> {
        val side = lines.mapNotNull { launch.find(it)?.groupValues?.get(1) }.singleOrNull() ?: return emptyMap()
        // A menu-only client does not load the world or a server chunk map.
        // The matching dedicated run must still prove every common class.
        val serverProof: Map<String, String> by lazy {
            if (titleServerLog == null || side != "client" || !Files.isRegularFile(titleServerLog)) emptyMap()
            else {
                val server = (StrictUtf8RuntimeLog.decode(titleServerLog) as? StrictUtf8RuntimeLog.DecodeResult.Success)
                    ?.text?.lines().orEmpty()
                if (server.mapNotNull { launch.find(it)?.groupValues?.get(1) }.singleOrNull() == "server" &&
                    server.any { "[minecraft/DedicatedServer]: Done (" in it }) verifiedConfigs(server, roots)
                else emptyMap()
            }
        }
        val applications = lines.mapNotNull { mixing.find(it) }.groupBy({ it.groupValues[2] }, { it.groupValues[1] })
        val verified = mutableMapOf<String, String>()
        for (pin in pins) {
            val jars = lines.filter { "[ne.ne.fm.lo.mo.ModFile/LOADING]: Loading mod file " in it && "${pin.jarName} with languages " in it }
                .map { it.substringAfter("Loading mod file ").substringBefore(" with languages ") }.distinct()
            val jar = runCatching { Path.of(jars.single()) }.getOrNull() ?: continue
            if (!jar.isAbsolute || jar.fileName.toString() != pin.jarName || !Files.isRegularFile(jar) ||
                Files.size(jar) != pin.bytes || LegacyBenchmarkReceiptCache.hash(jar) != pin.sha) continue
            ZipFile(jar.toFile()).use { zip ->
                if (zip.getEntry(pin.refmap) != null) return@use
                val entries = mutableMapOf<String, Config>()
                for (config in pin.configs) {
                    if (roots.any { root -> listOf("src/main/resources", "src/generated/resources").any {
                            Files.exists(root.resolve(it).resolve(config)) || Files.exists(root.resolve(it).resolve(pin.refmap))
                        } }) continue
                    val entry = zip.getEntry(config) ?: continue
                    val json = zip.getInputStream(entry).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                    if (json["refmap"]?.jsonPrimitive?.content != pin.refmap) continue
                    val declared = listOf("mixins", "client", "server").associateWith { name ->
                        json[name]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
                    }
                    val pkg = json["package"]?.jsonPrimitive?.content ?: continue
                    val active = (declared.getValue("mixins") + declared.getValue(side)).toSet()
                    entries[config] = Config(pkg, active, declared.values.sumOf { it.size }, "plugin" in json,
                        declared.getValue("mixins").toSet())
                }
                fun wasPrepared(config: String, entry: Config) =
                    lines.any { it.endsWith("[mixin/]: Selecting config $config") } &&
                        lines.any { it.endsWith("[mixin/]: Preparing $config (${entry.count})") }
                val prepared = entries.filter { (name, entry) -> wasPrepared(name, entry) }
                for ((config, entry) in entries) {
                    val detail = when {
                        pin.requireAllCommon -> {
                            if (config !in prepared) continue
                            val observed = applications[config].orEmpty()
                            if (allCommonApplied(entry, observed)) "all ${entry.common.size} common mixins applied on $side"
                            else if (titleApplications(entry, observed, pin.deferredOnTitle, config in serverProof)) {
                                "title applied ${observed.distinct().size} of ${entry.active.size} classes, " +
                                    "all common classes verified on server ${LegacyBenchmarkReceiptCache.hash(requireNotNull(titleServerLog))}"
                            } else continue
                        }
                        applications[config].orEmpty().any { it in entry.active } -> "mixin application recorded"
                        applications[config].isNullOrEmpty() && duplicateApplications(config, prepared, applications) ->
                            "all ${entry.active.size} duplicate classes applied through a sibling config on $side"
                        entry.active.isEmpty() && !entry.hasPlugin && applications[config].isNullOrEmpty() && config in prepared ->
                            "no mixins declared for $side"
                        else -> continue
                    }
                    verified[config] = "pinned upstream refmap omission (${pin.jarName}, $config, $detail)"
                }
            }
        }
        return verified
    }
}
