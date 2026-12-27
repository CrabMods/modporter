package com.modporter.core.pipeline

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class GradleDslPluginPinsTest {
    private val catalog = "gradle/libs.versions.toml"
    private val request = "plugins { id 'example.tool' }"

    private fun pin(sources: Map<String, String>) = GradleDslPluginPins.pin(sources, "example.tool", "2.0-rc.1")

    private fun refused(sources: Map<String, String>, reason: String = "") {
        val before = sources.toMap()
        val error = assertFailsWith<IllegalArgumentException>(sources.toString()) { pin(sources) }
        assertTrue(error.message.orEmpty().contains(reason), error.message)
        assertEquals(before, sources, "Refusal must leave all sources byte-identical")
    }

    @Test
    fun `pin a managed default once across mixed dialect nested includes and preserve all trivia`() {
        val settings = """
            pluginManagement {
                plugins { id("example.tool") /* keep */ .version("1.2") }
                repositories { maven { url = uri("https://repo.invalid/1.2") } }
                resolutionStrategy {
                    eachPlugin {
                        if (requested.id.id == "unrelated") { useModule("other:plugin:1.2") }
                    }
                }
            }
            rootProject.name = "example"
            include(":core", ":platform:mod",)
        """.trimIndent().replace("\n", "\r\n")
        val inputs = linkedMapOf(
            "settings.gradle.kts" to settings,
            "build.gradle" to "plugins { id 'example.tool' version '1.2' apply false }",
            "core/build.gradle" to request,
            "platform/mod/build.gradle.kts" to "plugins { id(\"example.tool\") }"
        )
        val before = inputs.toMap()
        val updated = pin(inputs)
        assertEquals(before, inputs)
        assertEquals(before + mapOf(
            "settings.gradle.kts" to settings.replaceFirst("1.2", "2.0-rc.1"),
            "build.gradle" to "plugins { id 'example.tool' version '2.0-rc.1' apply false }"
        ), updated)
        assertEquals(updated, pin(updated))
    }

    @Test
    fun `insert missing versions before apply without touching comments strings or nested blocks`() {
        val decoys = """
            // plugins { id 'example.tool' version '0' }
            def fake = '''plugins { id 'example.tool' }'''
            def regex = /plugins { id 'example.tool'/
            subprojects { plugins { id 'example.tool' } }
        """.trimIndent()
        val settings = "pluginManagement { plugins { id 'example.tool' /*comment*/ apply false } }"
        val scripts = mapOf("settings.gradle" to settings, "build.gradle" to "$request\n$decoys")
        assertEquals(scripts + ("settings.gradle" to settings.replace(" /*", " version '2.0-rc.1' /*")), pin(scripts))
        val kts = """plugins { `id`("example.tool").apply(false) }"""
        assertEquals(kts.replace(".apply", ".version(\"2.0-rc.1\").apply"),
            pin(mapOf("build.gradle.kts" to kts))["build.gradle.kts"])
        assertEquals("plugins { id 'example.tool' version '2.0-rc.1' }", pin(mapOf("build.gradle" to request))["build.gradle"])
    }

    @Test
    fun `one exactly guarded useVersion is a pin owner with implicit or explicit receiver`() {
        for ((path, body) in mapOf(
            "settings.gradle" to "d -> if (d.requested.id.id == 'example.tool') { d.useVersion '1.2' }",
            "settings.gradle.kts" to """if (requested.id.id == "example.tool") { useVersion("1.2") }"""
        )) {
            val settings = "pluginManagement { resolutionStrategy { eachPlugin { $body } } }"
            val scripts = mapOf(path to settings, "build.gradle" to request)
            assertEquals(scripts + (path to settings.replace("1.2", "2.0-rc.1")), pin(scripts))
        }
    }

    @Test
    fun `refuse dynamic broad duplicate module and competing version overrides`() {
        val guard = "if (requested.id.id == 'example.tool')"
        val single = "$guard { useVersion('1') }"
        for (body in listOf(
            "useVersion('1')", "$guard { useModule('x:y:1') }", "$guard { useVersion(dynamic) }",
            "$guard { useVersion('1'); useVersion('2') }", "$single; $single",
            "if (requested.id.id.startsWith('example')) { useVersion('1') }",
            "if (requested.id.id == key) { useVersion('1') }",
            "$guard { useVersion('1') }; else { useVersion('2') }"
        )) {
            refused(mapOf("build.gradle" to request,
                "settings.gradle" to "pluginManagement { resolutionStrategy { eachPlugin { $body } } }"))
        }
        refused(mapOf("build.gradle" to request, "settings.gradle" to
            "pluginManagement { plugins { id 'example.tool' version '1' }; resolutionStrategy { eachPlugin { $single } } }"),
            "Ambiguous default")
    }

    @Test
    fun `catalog pins follow normalized accessors inline versions and exact refs without rewriting aliases`() {
        val build = "plugins { alias(libs.plugins.my.tool) apply false }"
        for (entry in listOf(
            "my-tool = { id = 'example.tool', version.ref = 'build-v' }",
            "my_tool = { version = \"1.2\", id = 'example.tool' }",
            "my-tool = 'example.tool:1.2'"
        )) {
            val versions = if ("version.ref" in entry) "[versions]\nbuild-v = \"1.2\" # tracked\n" else ""
            val toml = ("$versions[plugins]\n$entry # untouched 1.2\nother = 'elsewhere:1.2'\n" +
                "[libraries]\nlib = { module = 'a:b', version = '1.2' }\n[bundles]\nall = ['lib']\n").replace("\n", "\r\n")
            val sources = mapOf(catalog to toml, "build.gradle.kts" to build)
            assertEquals(sources + (catalog to toml.replaceFirst("1.2", "2.0-rc.1")), pin(sources))
        }
    }

    @Test
    fun `repeated uses of the same catalog span produce one atomic edit`() {
        val toml = "[versions]\ntool-ver = '1.0'\n[plugins]\nmy-tool = { id='example.tool', version.ref='tool-ver' }"
        val sources = mapOf(
            "settings.gradle" to "include ':one', 'two'",
            "one/build.gradle" to "plugins { alias(libs.plugins.my.tool) }",
            "two/build.gradle.kts" to """plugins { id("example.tool").version(libs.versions.tool.ver.get()) }""",
            catalog to toml
        )
        assertEquals(sources + (catalog to toml.replace("1.0", "2.0-rc.1")), pin(sources))
    }

    @Test
    fun `missing conflicting shared or malformed catalog owners fail closed`() {
        val build = "plugins { alias(libs.plugins.my.tool) }"
        val plugin = "my-tool = { id = 'example.tool', version.ref = 'v' }"
        val valid = "[versions]\nv = '1'\n[plugins]\n$plugin"
        refused(mapOf("build.gradle" to build), "Missing")
        for (toml in listOf(
            "[plugins]\n$plugin", "[plugins]\nother = 'example.tool:1'",
            "$valid\nmy_tool = 'other:1'", "$valid\n[plugins]\nother = 'other:1'",
            "$valid\nother = { id='other', version.ref='v' }",
            "$valid\n[libraries]\nlib = { module='a:b', version.ref='v' }",
            valid.replace("version.ref", "version='1', version.ref"),
            valid.replace("{ id", ", id"), valid.replace("id =", ", id ="),
            valid.replace(" }", ", }"), valid.replace(", version", " version"),
            valid.replace("id =", "id='other', id ="), valid.dropLast(1), "$valid trailing",
            valid.replace("v = '1'", "v = '1'\nv = '2'"), valid.replace("v = '1'", "v = computed()")
        )) refused(mapOf("build.gradle" to build, catalog to toml))
        refused(mapOf("build.gradle" to "plugins { alias(libs.plugins.my.tool) version '9' }", catalog to valid))
    }

    @Test
    fun `unrelated consumers and indirect override scopes cannot hide a second owner`() {
        val managed = "plugins { id 'example.tool' version '1' }"
        for (nested in listOf(
            "if (flag) { resolutionStrategy { eachPlugin { useVersion('2') } } }",
            "resolutionStrategy.eachPlugin { useVersion('2') }",
            "if (flag) { plugins { id 'example.tool' version '2' } }"
        )) {
            refused(mapOf("settings.gradle" to "pluginManagement { $managed; $nested }", "build.gradle" to request))
        }
        for (computed in listOf("id('example.' + 'tool')", "id 'example.' + suffix")) {
            refused(mapOf("build.gradle" to "plugins { id 'example.tool'; $computed }"))
        }
        val toml = "[versions]\nv = '1'\n[plugins]\ntool = { id='example.tool', version.ref='v' }"
        refused(mapOf(catalog to toml, "build.gradle" to
            "plugins { alias(libs.plugins.tool) }\nother = libs.versions.v.get()"), "Shared catalog version")
        refused(mapOf(catalog to toml, "build.gradle" to
            "plugins { alias(libs.plugins.tool); id 'other' version libs.versions.v.get() }"), "Shared catalog version")
    }

    @Test
    fun `catalog updates refuse template and chained readers but leave literal decoys intact`() {
        val toml = "[versions]\nv = '1'\n[plugins]\ntool = { id='example.tool', version.ref='v' }"
        val build = "plugins { alias(libs.plugins.tool) }\n"
        for (read in listOf(
            "\"\${libs.versions.v.get()}\"", "\"\$libs.versions.v\"",
            "\"\${items.collect { \"\${libs.versions.v.get()}\" }}\"",
            "libs.versions.v.orNull", "project.libs.versions.v.get()"
        )) {
            refused(mapOf(catalog to toml, "build.gradle" to "${build}def other = $read"), "Shared catalog version")
        }
        val decoys = "def literal = 'libs.versions.v.get()'\n// libs.versions.v.get()\n" +
            "def message = \"\${format('libs.versions.v')}\""
        val scripts = mapOf(catalog to toml, "build.gradle" to build + decoys)
        assertEquals(scripts + (catalog to toml.replace("'1'", "'2.0-rc.1'")), pin(scripts))
    }

    @Test
    fun `runtime properties remain symbolic and cannot be overwritten by a pin`() {
        for (expr in listOf("providers.gradleProperty('ver').get()", "findProperty('ver')", "ext.ver",
            "extra['ver']", "\"${'$'}{ver}\"", "'1' + suffix", "libs.versions.missing.get()")) {
            refused(mapOf("build.gradle" to "ext { ver = '1' }\nplugins { id 'example.tool' version $expr }"))
        }
    }

    @Test
    fun `a late parse error or ambiguity returns no changes to an earlier valid request`() {
        val valid = "plugins { id 'example.tool' version '1.2' }"
        val inputs = linkedMapOf("settings.gradle" to "include ':a', ':b'", "a/build.gradle" to valid)
        for (bad in listOf(
            "$valid\nbroken([)]", "$valid\n/*", "$valid\nif (true) {", "$valid\n$valid",
            "plugins { id 'example.tool' version '1.2' version '2' }", "plugins { id 'example.tool' version '1.3' }",
            "plugins { id 'example.tool'; id 'example.tool' }", "plugins { id(dynamicId) }",
            "plugins { id 'example.tool' version '1.2' apply maybe }", request
        )) {
            inputs["b/build.gradle"] = bad
            refused(inputs)
        }
        inputs["b/build.gradle"] = valid
        assertEquals(2, pin(inputs).values.count { "2.0-rc.1" in it })
    }

    @Test
    fun `reject ambiguous settings layouts unsupported paths and unsafe requested versions`() {
        for (settings in listOf("include ':app', 'app'", "include(dynamic)", "include ':missing'",
            "include '../app'", "include ':..:app'", "if (flag) { include ':app' }",
            "project(':app').projectDir = file('elsewhere')", "includeBuild('other')",
            "pluginManagement {}; pluginManagement {}")) {
            refused(mapOf("build.gradle" to request, "settings.gradle" to settings))
        }
        refused(mapOf("settings.gradle" to "", "settings.gradle.kts" to "", "build.gradle" to request))
        refused(mapOf("build.gradle" to request, "build.gradle.kts" to ""))
        refused(mapOf("build.gradle" to request, "nested/build.gradle" to request))
        refused(mapOf("build.gradle" to "plugins { id 'not.the.target' }"))
        for (version in listOf("", "1.+", "latest.release", "1' apply false", "${'$'}{dynamic}", "x\n}")) {
            assertFailsWith<IllegalArgumentException> {
                GradleDslPluginPins.pin(mapOf("build.gradle" to request), "example.tool", version)
            }
        }
    }
}
