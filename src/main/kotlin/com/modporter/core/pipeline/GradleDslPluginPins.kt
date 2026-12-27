package com.modporter.core.pipeline

import com.modporter.core.pipeline.GradleDslReference.Kind

/**
 * Pure, opt-in pinning of a caller-selected ID in a closed set of build inputs. No filesystem,
 * Gradle evaluation, route defaults or loader policy. Paths use the default Gradle layout.
 */
object GradleDslPluginPins {
    private val ID = Regex("""[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*""")
    private val VERSION = Regex("""[A-Za-z0-9][A-Za-z0-9._-]*""")
    private val PROJECT = Regex(""":?[A-Za-z0-9_.-]+(?::[A-Za-z0-9_.-]+)*""")

    /** Return a new snapshot only after every script, owner, edit and resulting pin has been checked. */
    fun pin(sources: Map<String, String>, pluginId: String, version: String): Map<String, String> {
        require(ID.matches(pluginId)) { "Invalid plugin ID '$pluginId'" }
        require(VERSION.matches(version) && !version.startsWith("latest.")) { "Expected a concrete plugin version" }
        val snapshot = sources.toMap()
        val edits = Plan(snapshot, pluginId, version).edits()
        val result = snapshot.mapValues { (path, text) ->
            GradleDslParser.applyEdits(text, edits[path].orEmpty())
        }
        require(Plan(result, pluginId, version).edits().isEmpty()) { "Pin did not converge for $pluginId" }
        return result
    }

    private data class Site(val path: String, val span: GradleDslSpan, val current: String?, val insertion: String = "")
    private data class Script(val path: String, val doc: GradleDslDocument) {
        fun input(statement: GradleDslStatement) = GradleDslInput(statement.tokens, doc.dialect)
        fun fail(message: String, offset: Int): Nothing = throw IllegalArgumentException("$path@$offset: $message")

        // Template expressions are deliberately absent from the script's block and name indexes.
        // Check them separately before changing the value behind a shared catalog accessor.
        fun checkVersionReads(key: String, allowed: Set<Pair<String, Int>>) {
            fun checkScope(scope: GradleDslDocument, base: Int) {
                for (read in scope.allQualifiedNames) {
                    val offset = base + read.startOffset
                    if (".libs.versions.$key." in ".${read.name}." && (path to offset) !in allowed) {
                        fail("Shared catalog version libs.versions.$key", offset)
                    }
                }
                for (token in scope.tokens) for (span in token.interpolations) {
                    val raw = span.slice(scope.source)
                    if ("libs" !in raw) continue
                    val braced = raw.startsWith("${'$'}{")
                    val body = if (braced) raw.substring(2, raw.length - 1) else raw.substring(1)
                    checkScope(GradleDslParser.parse(body, doc.dialect).requireBalanced(),
                        base + span.startOffset + if (braced) 2 else 1)
                }
            }
            checkScope(doc, 0)
        }

        fun block(statements: List<GradleDslStatement>, name: String): GradleDslBlock? {
            val candidates = statements.filter { it.tokens.firstOrNull()?.text == name }
            if (candidates.isEmpty()) return null
            val s = candidates.singleOrNull() ?: fail("Duplicate $name block", candidates.last().startOffset)
            if (s.tokens.size != 1 || s.trailingBlock == null || s.trailingBlock.closureParameters.isNotEmpty()) {
                fail("Ambiguous $name block", s.startOffset)
            }
            return s.trailingBlock
        }
    }

    private class Plan(sources: Map<String, String>, val id: String, val version: String) {
        private val catalog = sources[GradleDslCatalog.PATH]?.let(::GradleDslCatalog)
        private val scripts = sources.filterKeys { it != GradleDslCatalog.PATH }.map { (path, source) ->
            val doc = GradleDslParser.parse(source, GradleDslDialect.fromFileName(path))
            require(doc.isBalanced) { "$path: ${doc.diagnostics}" }
            Script(path, doc)
        }
        private val requests = mutableListOf<Site>()
        private val versionReads = mutableSetOf<Pair<String, Int>>()
        private var default: Site? = null
        private var resolution: Site? = null

        fun edits(): Map<String, List<GradleDslTextEdit>> {
            val settings = scripts.filter { it.path == "settings.gradle" || it.path == "settings.gradle.kts" }
            require(settings.size <= 1) { "Ambiguous settings scripts" }
            val directories = mutableSetOf("")
            settings.singleOrNull()?.let { script ->
                readSettings(script, directories)
                readRequests(script, script.doc.topLevelStatements, managed = false)
            }
            val seen = mutableSetOf<String>()
            for (script in scripts - settings.toSet()) {
                val dir = script.path.substringBeforeLast('/', "")
                require(dir in directories && script.path in buildPaths(dir) && seen.add(dir)) {
                    "Unowned or duplicate build script ${script.path}"
                }
                require(script.block(script.doc.topLevelStatements, "pluginManagement") == null) {
                    "pluginManagement outside settings in ${script.path}"
                }
                readRequests(script, script.doc.topLevelStatements, managed = false)
            }
            require(seen.containsAll(directories - "")) { "Missing included build scripts for ${directories - seen}" }
            require(default == null || resolution == null) { "Ambiguous default and resolutionStrategy for $id" }
            val owner = default ?: resolution
            require(requests.isNotEmpty() || owner != null) { "No plugin request for $id" }
            val sites = (requests + listOfNotNull(owner)).distinct()
            require(sites.mapNotNull { it.current }.distinct().size <= 1) { "Conflicting versions for $id at $sites" }
            val explicit = sites.filter { it.current != null }
            val targets = when {
                owner != null -> explicit + owner
                requests.size == 1 -> requests
                else -> {
                    require(explicit.size == sites.size) { "Ambiguous unversioned requests for $id" }
                    explicit
                }
            }
            val changes = targets.distinct().filter { it.current != version }
            for (site in changes.filter { it.path == GradleDslCatalog.PATH }) {
                val key = catalog().versionAccessor(site.span) ?: continue // Inline plugin versions have no shared key.
                for (script in scripts) script.checkVersionReads(key, versionReads)
            }
            return changes.groupBy({ it.path }) {
                GradleDslTextEdit(it.span.startOffset, it.span.endOffset, if (it.current == null) it.insertion else version)
            }
        }

        private fun buildPaths(dir: String): Set<String> {
            val prefix = if (dir.isEmpty()) "" else "$dir/"
            return setOf("${prefix}build.gradle", "${prefix}build.gradle.kts")
        }

        private fun readSettings(script: Script, directories: MutableSet<String>) {
            val doc = script.doc
            for (s in doc.allStatements) {
                // A conditional, qualified or detached override cannot be attributed to a single request.
                for (name in listOf("pluginManagement", "resolutionStrategy", "eachPlugin")) {
                    if (s.tokens.none { it.text == name }) continue
                    val owner = when (name) {
                        "pluginManagement" -> emptyList()
                        "resolutionStrategy" -> listOf("pluginManagement")
                        else -> listOf("pluginManagement", "resolutionStrategy")
                    }
                    if (s.ownerChain != owner || s.tokens.size != 1 || s.trailingBlock == null) {
                        script.fail("Unproven $name scope", s.startOffset)
                    }
                }
                if ("pluginManagement" in s.ownerChain && s.tokens.firstOrNull()?.text == "plugins" &&
                    s.ownerChain != listOf("pluginManagement")) {
                    script.fail("Conditional managed plugins", s.startOffset)
                }
                if (s.tokens.any { it.text in setOf("includeBuild", "includeFlat", "projectDir", "buildFileName",
                        "versionCatalogs", "defaultLibrariesExtensionName") }) {
                    script.fail("Unsupported project or catalog layout", s.startOffset)
                }
                if (s.tokens.none { it.text == "include" }) continue
                require(s.ownerChain.isEmpty() && s.trailingBlock == null) { "Conditional include in ${script.path}" }
                val input = script.input(s)
                input.expect("include")
                val paren = input.take("(")
                require(paren || doc.dialect == GradleDslDialect.GROOVY) { "Kotlin include requires parentheses" }
                do {
                    val name = input.literal()
                    val segments = name.removePrefix(":").split(':')
                    require(PROJECT.matches(name) && segments.none { it == "." || it == ".." } &&
                        directories.add(segments.joinToString("/"))) { "Duplicate or invalid include '$name'" }
                } while (input.take(",") && !(paren && input.next == ")"))
                if (paren) input.expect(")")
                input.requireEnd()
            }
            val management = script.block(doc.topLevelStatements, "pluginManagement") ?: return
            readRequests(script, management.statements, managed = true)
            val strategy = script.block(management.statements, "resolutionStrategy") ?: return
            for (s in strategy.statements) readStrategy(script, s)
        }

        private fun readStrategy(script: Script, s: GradleDslStatement) {
            val each = s.trailingBlock
            require(s.tokens.map { it.text } == listOf("eachPlugin") && each != null && each.closureParameters.size <= 1) {
                "Unsupported resolutionStrategy at ${script.path}@${s.startOffset}"
            }
            val receiver = each.closureParameters.singleOrNull()
            for (guard in each.statements) {
                val condition = script.input(guard)
                condition.expect("if")
                condition.expect("(")
                if (receiver != null) {
                    condition.expect(receiver)
                    condition.expect(".")
                }
                for (token in listOf("requested", ".", "id", ".", "id", "==")) condition.expect(token)
                val guardedId = condition.literal()
                condition.expect(")")
                condition.requireEnd()
                val body = requireNotNull(guard.trailingBlock) { "Missing guard body at ${guard.startOffset}" }
                if (guardedId != id) continue
                val call = body.statements.singleOrNull() ?: script.fail("Ambiguous override for $id", guard.startOffset)
                require(call.trailingBlock == null && resolution == null) { "Duplicate or dynamic override for $id" }
                val input = script.input(call)
                if (receiver != null) {
                    input.expect(receiver)
                    input.expect(".")
                }
                input.expect("useVersion")
                val paren = input.take("(")
                require(paren || input.dialect == GradleDslDialect.GROOVY) { "Expected useVersion(...)" }
                resolution = versionSite(script, input.reference())
                if (paren) input.expect(")")
                input.requireEnd()
            }
        }

        private fun readRequests(script: Script, statements: List<GradleDslStatement>, managed: Boolean) {
            val plugins = script.block(statements, "plugins") ?: return
            var found = false
            for (s in plugins.statements) {
                val input = script.input(s)
                val alias = input.take("alias")
                if (!alias && !input.take("id") && !input.take("`id`")) {
                    script.fail("Unsupported plugin request", s.startOffset)
                }
                val paren = input.take("(")
                require(paren || input.dialect == GradleDslDialect.GROOVY) { "Expected parenthesized plugin request" }
                val reference = input.reference()
                val requested = if (alias) {
                    require(reference.kind == Kind.CATALOG_PLUGIN) { "Expected libs.plugins accessor" }
                    catalog().pluginId(reference.key)
                } else {
                    require(reference.kind == Kind.LITERAL) { "Dynamic plugin ID at ${s.startOffset}" }
                    reference.key
                }
                if (paren) input.expect(")")
                require(ID.matches(requested) && (input.next == null || input.next in setOf(".", "version", "apply"))) {
                    "Unproven plugin ID in ${script.path}@${s.startOffset}"
                }
                if (requested != id) continue
                require(!found && s.trailingBlock == null) { "Duplicate or ambiguous $id in ${script.path}" }
                found = true
                val at = input.end
                val insertion = if (paren) ".version(\"$version\")" else " version '$version'"
                var site = if (alias) catalogSite(catalog().pluginVersion(reference.key)) else null
                var applied = false
                while (input.next != null) {
                    val chained = input.take(".")
                    val clause = requireNotNull(input.next)
                    require(clause == "apply" || clause == "version") { "Unknown plugin clause '$clause' at ${input.offset}" }
                    input.expect(clause)
                    val wrapped = input.take("(")
                    require(!chained || wrapped) { "Missing parentheses after .$clause" }
                    if (clause == "version") {
                        require(site == null && !applied) { "Duplicate, alias or misplaced version for $id" }
                        site = versionSite(script, input.reference())
                    } else {
                        require(!applied && (input.take("true") || input.take("false"))) { "Ambiguous apply for $id" }
                        applied = true
                    }
                    if (wrapped) input.expect(")")
                }
                val request = site ?: Site(script.path, GradleDslSpan(at, at), null, insertion)
                if (managed) default = request else requests += request
            }
        }

        private fun catalog() = requireNotNull(catalog) { "Missing ${GradleDslCatalog.PATH}" }

        private fun catalogSite(value: GradleDslCatalog.Value) = Site(GradleDslCatalog.PATH, value.span, value.text)

        private fun versionSite(script: Script, ref: GradleDslReference): Site = when (ref.kind) {
            Kind.LITERAL -> {
                val raw = ref.span.slice(script.doc.source)
                val width = (raw.length - ref.key.length) / 2
                require(width in listOf(1, 3) && raw.drop(width).dropLast(width) == ref.key) { "Escaped version for $id" }
                Site(script.path, GradleDslSpan(ref.span.startOffset + width, ref.span.endOffset - width), ref.key)
            }
            Kind.CATALOG_VERSION -> {
                versionReads += script.path to ref.span.startOffset
                catalogSite(catalog().version(ref.key, id))
            }
            else -> script.fail("Unproven ${ref.kind} version '${ref.key}' for $id", ref.span.startOffset)
        }
    }
}
