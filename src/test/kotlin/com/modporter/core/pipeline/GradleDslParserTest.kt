package com.modporter.core.pipeline

import com.modporter.platforms.SourceMask
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class GradleDslParserTest {

    @Test
    fun `lexes Groovy and Kotlin DSL comments strings escapes GString nested braces backticks and preserves SourceMask parity`() {
        val tq = "\"\"\""
        val groovy = """
            // line comment with { 'unclosed' "quotes" }
            /* block comment with } and plugins { id 'fake' } */
            def single = 'escaped \' quote \\ end'
            def tripleSingle = '''
                plugins { id 'fabric-loom' version '0.11.0' }
                escaped \' still inside
            '''
            def tripleDouble = $tq
                neoForge { version = '26.2.0' }
                escaped \" quote and ${'$'}{items.collect { it.name }.join(',')}
            $tq
            def nestedInterp = "a-${'$'}{map['k'] ?: "inner-${'$'}{x}"}-z-${'$'}project.version"
            def escapedDollar = "cost=\${'$'}10"
        """.trimIndent()

        val groovyDoc = GradleDslParser.parse(groovy, GradleDslDialect.GROOVY).requireBalanced()
        assertTrue(groovyDoc.topLevelBlocks.isEmpty(), "Comments and strings must never create blocks")
        assertEquals(5, groovyDoc.topLevelStatements.size)
        assertTrue(groovyDoc.topLevelStatements.all { it.statementKind == GradleDslStatementKind.VARIABLE_DECLARATION })

        val strings = groovyDoc.tokens.filter { it.kind == GradleDslTokenKind.STRING }
        assertEquals(5, strings.size)
        assertEquals("escaped ' quote \\ end", strings[0].unquotedLiteralOrNull(GradleDslDialect.GROOVY))
        assertFalse(strings[0].hasInterpolation)
        assertFalse(strings[1].hasInterpolation)
        assertTrue(strings[2].hasInterpolation)
        assertNull(strings[2].unquotedLiteralOrNull(GradleDslDialect.GROOVY))
        assertTrue(strings[3].hasInterpolation)
        assertEquals(2, strings[3].interpolations.size)
        assertNull(strings[3].unquotedLiteralOrNull(GradleDslDialect.GROOVY))
        assertFalse(strings[4].hasInterpolation)
        assertEquals("cost=\$10", strings[4].unquotedLiteralOrNull(GradleDslDialect.GROOVY))

        val masked = GradleDslParser.maskCode(groovy, GradleDslDialect.GROOVY)
        assertEquals(groovy.length, masked.length)
        assertEquals(groovy.count { it == '\n' }, masked.count { it == '\n' })
        assertFalse("fabric-loom" in masked)
        assertFalse("neoForge" in masked)

        // Kotlin DSL: nested block comments, raw triple-quoted string with trailing backslash/quotes, backtick identifiers.
        val kts = """
            /* outer /* inner block comment with { */ still inside outer comment */
            val rawWinPath = ${tq}C:\mods\test\$tq
            val extraQuotes = ${tq}hello"$tq
            val `custom id` = "ok"
            plugins {
                `id`("fabric-loom") version "1.0.1"
            }
        """.trimIndent()

        val ktsDoc = GradleDslParser.parse(kts, GradleDslDialect.KOTLIN).requireBalanced()
        assertEquals(1, ktsDoc.topLevelBlocks.size)
        assertEquals(listOf("plugins"), ktsDoc.topLevelBlocks.single().ownerChain)
        val ktsStrings = ktsDoc.tokens.filter { it.kind == GradleDslTokenKind.STRING }
        assertEquals("""C:\mods\test\""", ktsStrings[0].unquotedLiteralOrNull(GradleDslDialect.KOTLIN))
        assertEquals("hello\"", ktsStrings[1].unquotedLiteralOrNull(GradleDslDialect.KOTLIN))
        val backtickIdents = ktsDoc.tokens.filter { it.kind == GradleDslTokenKind.IDENTIFIER && it.text.startsWith("`") }
        assertEquals(listOf("`custom id`", "`id`"), backtickIdents.map { it.text })
        assertEquals(GradleDslDialect.KOTLIN, GradleDslDialect.fromFileName("build.gradle.kts"))
        assertEquals(GradleDslDialect.GROOVY, GradleDslDialect.fromFileName("build.gradle"))

        // Existing SourceMask contract remains intact alongside GradleDslParser.maskCode.
        val sampleBuild = """
            // net.minecraftforge.gradle
            plugins {
                id 'fabric-loom' version '1.0.1' apply false
                id 'net.neoforged.moddev' version '2.0.0'
            }
        """.trimIndent()
        val applied = SourceMask.appliedBuildCode(sampleBuild)
        assertFalse("fabric-loom" in applied)
        assertTrue("net.neoforged.moddev" in applied)
        assertFalse("net.minecraftforge.gradle" in SourceMask.mask(sampleBuild))
    }

    @Test
    fun `isolates plugins and pluginManagement blocks from def assignments comments triple-quoted strings and apply false forms`() {
        val tq = "\"\"\""
        val groovy = """
            // id 'fabric-loom' version '0.11.0'
            /* id 'fabric-loom' version '0.11.0' */
            def message = id 'fabric-loom' version '0.12.1'
            def fakeBlock = '''
                plugins {
                    id 'fabric-loom' version '0.11.0'
                }
            '''
            def fakeBlock2 = $tq
                plugins {
                    id 'fabric-loom' version '0.11.0'
                }
            $tq
            pluginManagement {
                plugins {
                    id 'fabric-loom' version '1.0.1' apply false
                }
                repositories {
                    gradlePluginPortal()
                    maven { url = 'https://maven.fabricmc.net/' }
                }
            }
            plugins {
                id 'fabric-loom' version '1.0.1'
                id 'com.example.unapplied' version '2.0.0' apply false
                id('com.example.map', version: '3.0.0', apply: false)
            }
        """.trimIndent()

        val doc = GradleDslParser.parse(groovy, GradleDslDialect.GROOVY).requireBalanced()

        // Top-level `def message = id ...` is a VARIABLE_DECLARATION, never a plugins id call.
        assertEquals(1, doc.blocks("plugins").size)
        assertEquals(1, doc.blocks("pluginManagement", "plugins").size)
        assertEquals(1, doc.blocks("pluginManagement", "repositories").size)

        val topPluginCalls = doc.calls(ownerChain = listOf("plugins"), target = "id")
        assertEquals(3, topPluginCalls.size)

        val loomCall = topPluginCalls[0]
        assertEquals("'1.0.1'", loomCall.clauseValueSpan("version")?.slice(groovy))
        assertFalse(loomCall.hasClause(groovy, "apply", "false"))

        val unappliedCall = topPluginCalls[1]
        assertEquals("'2.0.0'", unappliedCall.clauseValueSpan("version")?.slice(groovy))
        assertTrue(unappliedCall.hasClause(groovy, "apply", "false"))

        val mapUnappliedCall = topPluginCalls[2]
        assertEquals("'3.0.0'", mapUnappliedCall.clauseValueSpan("version")?.slice(groovy))
        assertTrue(mapUnappliedCall.hasClause(groovy, "apply", "false"))

        val pmPluginCall = doc.calls(ownerChain = listOf("pluginManagement", "plugins"), target = "id").single()
        assertTrue(pmPluginCall.hasClause(groovy, "apply", "false"))

        // Kotlin DSL chained `.version(...)` and `.apply(false)` across multiple lines.
        val kts = """
            plugins {
                id("fabric-loom")
                    .version("1.0.1")
                id("com.example.other")
                    .version("2.0.0")
                    .apply(false)
            }
        """.trimIndent()
        val ktsDoc = GradleDslParser.parse(kts, GradleDslDialect.KOTLIN).requireBalanced()
        val ktsCalls = ktsDoc.calls(ownerChain = listOf("plugins"), target = "id")
        assertEquals(2, ktsCalls.size)
        assertEquals("\"1.0.1\"", ktsCalls[0].clauseValueSpan("version")?.slice(kts))
        assertFalse(ktsCalls[0].hasClause(kts, "apply", "false"))
        assertEquals("\"2.0.0\"", ktsCalls[1].clauseValueSpan("version")?.slice(kts))
        assertTrue(ktsCalls[1].hasClause(kts, "apply", "false"))
    }

    @Test
    fun `distinguishes neoForge depth-1 version from top-level ext nested runs client and println strings`() {
        val groovy = """
            version = '26.2.7'
            ext.other_version = '26.2.9'
            println("version = '26.2.1'")
            neoForge {
                version = '26.2.0.95'
                runs {
                    client {
                        version = '26.2.3'
                    }
                }
            }
        """.trimIndent()

        val doc = GradleDslParser.parse(groovy, GradleDslDialect.GROOVY).requireBalanced()

        val neoDepth1 = doc.assignments(ownerChain = listOf("neoForge"), target = "version")
        assertEquals(1, neoDepth1.size)
        assertEquals(1, neoDepth1.single().depth)
        val neoValSpan = assertNotNull(neoDepth1.single().assignmentValueSpan)
        assertEquals("'26.2.0.95'", neoValSpan.slice(groovy))

        val topVersion = doc.assignments(ownerChain = emptyList(), target = "version")
        assertEquals(1, topVersion.size)
        assertEquals("'26.2.7'", topVersion.single().assignmentValueSpan?.slice(groovy))

        val extOther = doc.assignments(ownerChain = emptyList(), target = "ext.other_version")
        assertEquals(1, extOther.size)
        assertEquals("'26.2.9'", extOther.single().assignmentValueSpan?.slice(groovy))

        val nestedClientVersion = doc.assignments(ownerChain = listOf("neoForge", "runs", "client"), target = "version")
        assertEquals(1, nestedClientVersion.size)
        assertEquals(3, nestedClientVersion.single().depth)
        assertEquals("'26.2.3'", nestedClientVersion.single().assignmentValueSpan?.slice(groovy))

        // println("version = '26.2.1'") is a CALL, never an ASSIGNMENT.
        assertEquals(3, doc.assignments(target = "version").size)
        assertEquals(1, doc.calls(ownerChain = emptyList(), target = "println").size)

        // Targeted span edit updates ONLY neoForge { version = ... } leaving every other version intact.
        val updated = GradleDslParser.applyEdits(
            groovy,
            listOf(GradleDslTextEdit(neoValSpan.startOffset, neoValSpan.endOffset, "'26.2.0.99'"))
        )
        assertTrue("version = '26.2.7'" in updated)
        assertTrue("ext.other_version = '26.2.9'" in updated)
        assertTrue("println(\"version = '26.2.1'\")" in updated)
        assertTrue("version = '26.2.0.99'" in updated)
        assertTrue("version = '26.2.3'" in updated)
        assertFalse("'26.2.0.95'" in updated)
    }

    @Test
    fun `separates ext classifier from archive task classifiers across Groovy and Kotlin DSL`() {
        val groovy = """
            ext {
                classifier = 'server'
            }
            jar {
                classifier = 'sources'
            }
            tasks.named('devJar') {
                classifier = 'dev'
            }
            tasks.withType(Jar).configureEach {
                classifier = 'universal'
            }
        """.trimIndent()

        val doc = GradleDslParser.parse(groovy, GradleDslDialect.GROOVY).requireBalanced()
        val extAssign = doc.assignments(ownerChain = listOf("ext"), target = "classifier").single()
        val jarAssign = doc.assignments(ownerChain = listOf("jar"), target = "classifier").single()
        val namedAssign = doc.assignments(ownerChain = listOf("tasks.named"), target = "classifier").single()
        val withTypeAssign = doc.assignments(ownerChain = listOf("tasks.withType"), target = "classifier").single()

        assertEquals("'server'", extAssign.assignmentValueSpan?.slice(groovy))
        assertEquals("'sources'", jarAssign.assignmentValueSpan?.slice(groovy))
        assertEquals("'dev'", namedAssign.assignmentValueSpan?.slice(groovy))
        assertEquals("'universal'", withTypeAssign.assignmentValueSpan?.slice(groovy))
        assertEquals("tasks.named('devJar')", doc.blocks("tasks.named").single().qualifiedHeader)
        assertEquals("tasks.withType(Jar).configureEach", doc.blocks("tasks.withType").single().qualifiedHeader)

        // Rewriting only non-ext classifier targets preserves ext { classifier = 'server' } untouched.
        val edits = doc.assignments(target = "classifier")
            .filter { it.ownerChain != listOf("ext") }
            .map { stmt ->
                val targetSpan = assertNotNull(stmt.assignmentTargetSpan)
                GradleDslTextEdit(targetSpan.startOffset, targetSpan.endOffset, "archiveClassifier")
            }
        val edited = GradleDslParser.applyEdits(groovy, edits)
        assertTrue("ext {\n    classifier = 'server'\n}" in edited)
        assertTrue("jar {\n    archiveClassifier = 'sources'\n}" in edited)
        assertTrue("tasks.named('devJar') {\n    archiveClassifier = 'dev'\n}" in edited)
        assertTrue("tasks.withType(Jar).configureEach {\n    archiveClassifier = 'universal'\n}" in edited)
    }

    @Test
    fun `distinguishes buildscript project subprojects pluginManagement and dependencyResolutionManagement repositories and qualified modes`() {
        val buildGradle = """
            buildscript {
                repositories {
                    mavenCentral()
                }
                dependencies {
                    classpath 'net.minecraftforge.gradle:ForgeGradle:5.1.+'
                }
            }
            repositories {
                jcenter()
            }
            subprojects {
                repositories {
                    maven {
                        url = 'https://maven.example.com/releases'
                    }
                }
            }
        """.trimIndent()

        val buildDoc = GradleDslParser.parse(buildGradle, GradleDslDialect.GROOVY).requireBalanced()
        val bsRepos = buildDoc.blocks("buildscript", "repositories").single()
        val projRepos = buildDoc.blocks("repositories").single()
        val subRepos = buildDoc.blocks("subprojects", "repositories").single()

        assertEquals(listOf("mavenCentral"), bsRepos.statements.map { it.callTarget })
        assertEquals(listOf("jcenter"), projRepos.statements.map { it.callTarget })
        assertEquals(listOf("maven"), subRepos.childBlocks.map { it.name })
        assertEquals(listOf("buildscript", "dependencies"), buildDoc.blocks("buildscript", "dependencies").single().ownerChain)
        assertTrue(buildDoc.blocks("dependencies").isEmpty())

        // Settings script with RepositoriesMode.FAIL_ON_PROJECT_REPOS & RulesMode.FAIL_ON_PROJECT_RULES + decoys.
        val settingsKts = """
            // RepositoriesMode.FAIL_ON_PROJECT_REPOS
            val decoy = "RulesMode.FAIL_ON_PROJECT_RULES"
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                rulesMode.set(RulesMode.FAIL_ON_PROJECT_RULES)
                repositories {
                    mavenCentral()
                }
            }
        """.trimIndent()

        val settingsDoc = GradleDslParser.parse(settingsKts, GradleDslDialect.KOTLIN).requireBalanced()
        assertEquals(1, settingsDoc.blocks("pluginManagement", "repositories").size)
        assertEquals(1, settingsDoc.blocks("dependencyResolutionManagement", "repositories").size)

        val repoModes = settingsDoc.qualifiedNames(
            ownerChain = listOf("dependencyResolutionManagement"),
            name = "RepositoriesMode.FAIL_ON_PROJECT_REPOS"
        )
        assertEquals(1, repoModes.size)
        assertEquals("RepositoriesMode.FAIL_ON_PROJECT_REPOS", repoModes.single().span.slice(settingsKts))

        val rulesModes = settingsDoc.qualifiedNames(
            ownerChain = listOf("dependencyResolutionManagement"),
            name = "RulesMode.FAIL_ON_PROJECT_RULES"
        )
        assertEquals(1, rulesModes.size)
        assertEquals("RulesMode.FAIL_ON_PROJECT_RULES", rulesModes.single().span.slice(settingsKts))

        // Decoys in comments and strings must NEVER appear in allQualifiedNames.
        assertEquals(1, settingsDoc.qualifiedNames(name = "RepositoriesMode.FAIL_ON_PROJECT_REPOS").size)
        assertEquals(1, settingsDoc.qualifiedNames(name = "RulesMode.FAIL_ON_PROJECT_RULES").size)
    }

    @Test
    fun `splits complex dependencies statements including fg_deobf map notation variables closures semicolons and nested GStrings`() {
        val groovy = """
            dependencies {
                implementation(fg.deobf('com.example:mod:1.2.3'))
                runtimeOnly(group: 'a', name: 'b', version: '1.0')
                runtimeOnly group: 'c', name: 'd', version: '2.0'
                implementation extraMod
                compileOnly(
                    group: 'org.multi',
                    name: 'line-dep',
                    version: '3.0'
                )
                modImplementation "net.fabricmc:fabric-loader:${'$'}{versions['loader'] ?: "0.15.${'$'}{patch}"}"
                implementation('com.example:lib:1.0') {
                    exclude group: 'org.old', module: 'legacy'
                    transitive = false
                }
                api 'x:y:1.0'; testImplementation 'u:v:2.0'
            }
        """.trimIndent()

        val doc = GradleDslParser.parse(groovy, GradleDslDialect.GROOVY).requireBalanced()
        val depStmts = doc.statementsIn("dependencies")
        assertEquals(9, depStmts.size, "Expected 9 dependency statements: ${depStmts.map { it.rawText }}")

        // 1. implementation(fg.deobf('...'))
        assertEquals(GradleDslStatementKind.CALL, depStmts[0].statementKind)
        assertEquals("implementation", depStmts[0].callTarget)
        assertEquals("fg.deobf('com.example:mod:1.2.3')", depStmts[0].callArgumentsSpan?.slice(groovy))
        assertTrue(depStmts[0].qualifiedNames.any { it.name == "fg.deobf" })

        // 2. Parenthesized map notation
        assertEquals("runtimeOnly", depStmts[1].callTarget)
        assertEquals(mapOf("group" to "a", "name" to "b", "version" to "1.0"),
            depStmts[1].mapEntries.associate { it.key to it.valueLiteralOrNull })

        // 3. Unparenthesized map notation
        assertEquals("runtimeOnly", depStmts[2].callTarget)
        assertEquals(mapOf("group" to "c", "name" to "d", "version" to "2.0"),
            depStmts[2].mapEntries.associate { it.key to it.valueLiteralOrNull })

        // 4. Variable expression
        assertEquals("implementation", depStmts[3].callTarget)
        assertEquals("extraMod", depStmts[3].callArgumentsSpan?.slice(groovy))

        // 5. Multiline map notation
        assertEquals("compileOnly", depStmts[4].callTarget)
        assertEquals(mapOf("group" to "org.multi", "name" to "line-dep", "version" to "3.0"),
            depStmts[4].mapEntries.associate { it.key to it.valueLiteralOrNull })

        // 6. Interpolated GString with nested braces & quotes
        assertEquals("modImplementation", depStmts[5].callTarget)
        val gstringTok = depStmts[5].tokens.single { it.kind == GradleDslTokenKind.STRING }
        assertTrue(gstringTok.hasInterpolation)
        assertNull(gstringTok.unquotedLiteralOrNull(GradleDslDialect.GROOVY))

        // 7. Nested closure stays bound to single CALL_WITH_BLOCK statement
        assertEquals(GradleDslStatementKind.CALL_WITH_BLOCK, depStmts[6].statementKind)
        assertEquals("implementation", depStmts[6].callTarget)
        val innerBlock = assertNotNull(depStmts[6].trailingBlock)
        assertEquals(listOf("dependencies", "implementation"), innerBlock.ownerChain)
        assertEquals(2, innerBlock.statements.size)
        assertEquals("exclude", innerBlock.statements[0].callTarget)
        assertEquals(GradleDslStatementKind.ASSIGNMENT, innerBlock.statements[1].statementKind)
        assertEquals("transitive", innerBlock.statements[1].assignmentTarget)

        // 8 & 9. Semicolon-separated entries
        assertEquals("api", depStmts[7].callTarget)
        assertEquals("testImplementation", depStmts[8].callTarget)

        // Kotlin DSL named-argument notation `runtimeOnly(group = "a", name = "b", version = "1.0")`.
        val ktsDeps = """
            dependencies {
                runtimeOnly(group = "a", name = "b", version = "1.0")
            }
        """.trimIndent()
        val ktsDepStmt = GradleDslParser.parse(ktsDeps, GradleDslDialect.KOTLIN).requireBalanced()
            .statementsIn("dependencies").single()
        assertEquals("runtimeOnly", ktsDepStmt.callTarget)
        assertEquals(
            mapOf("group" to "a", "name" to "b", "version" to "1.0"),
            ktsDepStmt.mapEntries.associate { it.key to it.valueLiteralOrNull }
        )
    }

    @Test
    fun `rejects overlapping or out-of-bounds TextEdits and reports unbalanced or unterminated DSL fail-closed`() {
        // Disjoint edits applied cleanly regardless of list order.
        val src = "alpha beta gamma"
        val applied = GradleDslParser.applyEdits(
            src,
            listOf(
                GradleDslTextEdit(11, 16, "GAMMA"),
                GradleDslTextEdit(0, 5, "ALPHA")
            )
        )
        assertEquals("ALPHA beta GAMMA", applied)

        // Overlapping edits rejected loudly.
        assertFailsWith<IllegalArgumentException> {
            GradleDslParser.applyEdits(
                src,
                listOf(
                    GradleDslTextEdit(0, 6, "X"),
                    GradleDslTextEdit(5, 10, "Y")
                )
            )
        }
        // Out-of-bounds edit rejected loudly.
        assertFailsWith<IllegalArgumentException> {
            GradleDslParser.applyEdits(src, listOf(GradleDslTextEdit(0, src.length + 1, "X")))
        }

        // Unbalanced / unterminated scripts fail closed with exact diagnostic kinds.
        val unclosedBlock = GradleDslParser.parse("plugins {\n    id 'a'\n")
        assertFalse(unclosedBlock.isBalanced)
        assertTrue(unclosedBlock.diagnostics.any { it.kind == GradleDslDiagnosticKind.UNCLOSED_BLOCK })
        assertFailsWith<IllegalArgumentException> { unclosedBlock.requireBalanced() }

        val extraClose = GradleDslParser.parse("plugins { id 'a' }\n}")
        assertFalse(extraClose.isBalanced)
        assertTrue(extraClose.diagnostics.any { it.kind == GradleDslDiagnosticKind.UNMATCHED_CLOSING_BRACE })

        val untermStr = GradleDslParser.parse("version = '1.0\n")
        assertFalse(untermStr.isBalanced)
        assertTrue(untermStr.diagnostics.any { it.kind == GradleDslDiagnosticKind.UNTERMINATED_STRING })

        val untermComment = GradleDslParser.parse("/* unclosed comment")
        assertFalse(untermComment.isBalanced)
        assertTrue(untermComment.diagnostics.any { it.kind == GradleDslDiagnosticKind.UNTERMINATED_COMMENT })

        val untermInterp = GradleDslParser.parse("def s = \"\${unclosed")
        assertFalse(untermInterp.isBalanced)
        assertTrue(untermInterp.diagnostics.any { it.kind == GradleDslDiagnosticKind.UNTERMINATED_INTERPOLATION })

        val ktsNestedUnterm = GradleDslParser.parse("/* outer /* inner */ still unclosed", GradleDslDialect.KOTLIN)
        assertFalse(ktsNestedUnterm.isBalanced)
        assertTrue(ktsNestedUnterm.diagnostics.any { it.kind == GradleDslDiagnosticKind.UNTERMINATED_COMMENT })
    }
}
