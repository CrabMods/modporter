package com.modporter.rules.fabric1165to1171

/** Literal .properties inputs only. Groovy syntax is owned by the shared DSL parser. */
internal class Fabric1165Properties(private val plan: Fabric1165Plan) {
    private val old = plan.sdk.old
    private val new = plan.sdk.new
    private val seen = mutableSetOf<String>()
    private val properties = linkedMapOf<String, String>()

    fun dependencies(): Map<String, String> {
        val props = "gradle.properties"
        val edited = propertyFile(props) { key, value ->
            require(properties.put(key, value) == null)
            when (key) {
                "minecraft_version" -> checked(key, value, "1.16.5", "1.17.1")
                "yarn_mappings" -> checked(key, value, old.yarn, new.yarn)
                "loader_version" -> checked(key, value, old.loader, new.loader)
                "fabric_version" -> checked(key, value, requireNotNull(old.api), requireNotNull(new.api))
                "org.gradle.jvmargs" -> {
                    require(value.matches(Regex("""-Xmx\d+[GgMm](?: -Dfile.encoding=UTF-8)?""")))
                    value
                }
                "org.gradle.parallel", "org.gradle.caching" -> {
                    require(value in setOf("true", "false"))
                    value
                }
                "archives_base_name", "mod_version", "maven_group" -> {
                    require(value.matches(Regex("""[\w.+-]+""")))
                    value
                }
                else -> error("Unreviewed Gradle property $key")
            }
        }
        plan.edit(props, edited, "Retarget locked Minecraft, Yarn and Fabric dependencies")
        return properties
    }

    private fun checked(key: String, actual: String, source: String, target: String): String {
        require(actual == source) { "$key disagrees with the locked source ($source)" }
        return target
    }

    fun wrapper() {
        val file = "gradle/wrapper/gradle-wrapper.properties"
        if (file !in plan.files) {
            require("gradle/wrapper/gradle-wrapper.jar" !in plan.files) { "Incomplete Gradle wrapper" }
            return
        }
        val hash = "31c55713e40233a8303827ceb42ca48a47267a0ad4bab9177123121e71524c26"
        val text = propertyFile(file) { key, value ->
            when (key) {
                "distributionUrl" -> {
                    once(key)
                    require(value.matches(Regex("""https\\?://services\.gradle\.org/distributions/gradle-\d+(?:\.\d+){1,2}-(?:bin|all)\.zip""")))
                    "https\\://services.gradle.org/distributions/gradle-8.10.2-bin.zip"
                }
                "distributionSha256Sum" -> {
                    once(key)
                    require(value.matches(Regex("[a-fA-F0-9]{64}")))
                    hash
                }
                "distributionBase", "zipStoreBase" -> checked(key, value, "GRADLE_USER_HOME", value)
                "distributionPath", "zipStorePath" -> checked(key, value, "wrapper/dists", value)
                "networkTimeout" -> { require(value.toInt() > 0); value }
                "validateDistributionUrl" -> checked(key, value, "true", value)
                else -> error("Unknown wrapper property $key")
            }
        }
        require("distributionUrl" in seen) { "Missing Gradle distribution" }
        val suffix = if ("distributionSha256Sum" in seen) "" else "\ndistributionSha256Sum=$hash\n"
        plan.edit(file, text + suffix, "Pin the Loom-compatible Gradle 8.10.2 distribution")
    }

    private fun propertyFile(file: String, transform: (String, String) -> String): String {
        val keys = mutableSetOf<String>()
        return Regex("""[^\r\n]+""").replace(plan.read(file)) { row ->
            val trimmed = row.value.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) return@replace row.value
            val match = requireNotNull(Regex("""(\s*([\w.]+)\s*=\s*)(\S(?:.*\S)?)(\s*)""").matchEntire(row.value)) {
                "Expected a literal key=value in $file"
            }
            val (prefix, key, value, suffix) = match.destructured
            require(keys.add(key) && !value.endsWith("\\")) { "Repeated or continued $key in $file" }
            prefix + transform(key, value) + suffix
        }
    }

    private fun once(key: String) {
        require(seen.add(key)) { "Repeated or conflicting $key" }
    }
}
