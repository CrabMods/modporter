package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Source attribution for the complete input; target evidence only for the checked stock methods. */
internal class ForgeNamedResourceContracts(
    private val evidence: String,
    private val conflict: Boolean = false,
    private val categories: Boolean = false,
    private val original: String? = null,
    val publisher: ForgeNativeDataLifecycle? = null,
    private val drawables: Boolean = false,
    private val scriptData: Boolean = false,
    val registeredEntityNames: Boolean = false,
    private val catalysts: Boolean = false,
    private val liveLists: Boolean = false,
    private val itemLayout: String? = null
) : ProjectScopedPass {
    override val name = when {
        original != null -> "Original Forge named graph"
        categories -> "Named JEI and Forge member contracts"
        else -> "Named Forge resource and sound contracts"
    }
    override val order = -4
    private val keyRule = "forge-named-constant-resource-factory"
    private val soundRule = "forge-named-stock-sound-location"
    private val identityRule = "forge-named-jei-category-identity"
    private val markerRule = "forge-named-jei-retired-getter-marker"
    private val aliasRule = "forge-named-jei-category-ingredient-token"
    private val iconRule = "forge-stock-jei-fresh-stack-drawable"
    private val scriptRule = "forge-stock-script-compound-projection"
    private val entityRule = "forge-stock-active-entity-name"
    private val catalystRule = "forge-stock-jei-category-catalyst"
    private val liveRule = "forge-stock-jei-live-recipe-list"
    private val layoutRule = "forge-stock-jei-legacy-item-layout"
    override val registeredRuleIds = buildSet {
        if (itemLayout != null) add(layoutRule)
        if (liveLists) add(liveRule)
        if (catalysts) add(catalystRule)
        if (registeredEntityNames) add(entityRule)
        if (scriptData) add(scriptRule)
        if (drawables) add(iconRule)
        add(keyRule); add(soundRule)
        if (categories) addAll(listOf(identityRule, markerRule, aliasRule))
        publisher?.let { addAll(it.registeredRuleIds) }
    }
    private data class Site(val path: String, val sha: String, val source: String, val line: Int, val start: Int,
                            val end: Int, val text: String, val rule: String,
                            val token: TypedJeiIngredientAlias.Kind? = null)
    private data class Snapshot(
        val named: TypedNamedResourceCalls.Plan,
        val jei: NamedJeiClaims.Contract?,
        val publishers: TypedNativeInteraction.Bundle?,
        val icons: TypedJeiDrawable.Plan?,
        val scripts: TypedScriptCompound.Plan?,
        val entities: TypedRegisteredEntityName.Plan?,
        val catalyst: TypedJeiCatalyst.Plan?,
        val live: TypedJeiLiveRecipes.Plan?,
        val layout: TypedJeiItemLayout.Plan?
    )
    private data class Stage(val images: Map<String, HistoricJavaAttribution.Postimage>,
                             val tokens: Set<TypedJeiIngredientAlias.Position>,
                             val writes: List<AtomicOldSourceWrites.Pending>, val changes: List<Change>)

    private fun categorySites(contract: NamedJeiClaims.Contract): List<Site> = buildList {
        for (claim in contract.categories()) {
            for (span in claim.spans()) {
                val line = 1 + claim.before().substring(0, span.a()).count { it == '\n' }
                add(Site(claim.identity().path(), claim.sha(), claim.before(), line, span.a(), span.b(), span.text(),
                    if (span.a() == span.b()) identityRule else markerRule))
            }
        }
        for (a in contract.ingredients().edits()) {
            add(Site(a.file(), a.sha(), a.original(), a.line(), a.from(), a.to(), a.replacement(), aliasRule, a.kind()))
        }
    }
    private fun inspect(units: List<HistoricJavaAttribution.Unit>, catalog: Map<String, String>): Snapshot {
        val named = TypedNamedResourceCalls.inspect(units, catalog)
        val category = if (categories) NamedJeiClaims.inspect(units, false) else null
        val publisherPlans = publisher?.let {
            TypedNativeInteraction.Bundle.inspect(units, false, it.scheduling, it.interactions, it.notices)
        }
        val icons = if (drawables) {
            val owners = requireNotNull(category).categories().map { it.identity().owner() }.toSet()
            TypedJeiDrawable.inspect(units, owners, false)
        } else null
        val scripts = if (scriptData) TypedScriptCompound.inspect(units, false) else null
        val entities = if (registeredEntityNames) TypedRegisteredEntityName.inspect(units, false) else null
        val catalyst = if (catalysts)
            TypedJeiCatalyst.inspect(units, requireNotNull(category), requireNotNull(icons)) else null
        val live = if (liveLists) TypedJeiLiveRecipes.inspect(units, requireNotNull(catalyst)) else null
        val layout = if (itemLayout != null)
            TypedJeiItemLayout.inspect(units, requireNotNull(category), requireNotNull(live)) else null
        return Snapshot(named, category, publisherPlans, icons, scripts, entities, catalyst, live, layout)
    }

    private data class NoticePreview(
        val root: Path, val graph: String, val changes: List<Change>,
        val files: Map<Path, Pair<String, String>>
    )

    private var noticePreview: NoticePreview? = null

    internal fun chatPostimages(projectDir: Path, preceding: List<PassResult>): Map<Path, Pair<String, String>> {
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (noticePreview == null && Files.notExists(root, NOFOLLOW_LINKS)) return emptyMap()
        val planned = requireNotNull(noticePreview) { "Missing scoped notification preview" }
        val result = requireNotNull(preceding.singleOrNull { it.passName == name }) { "No unique notification plan" }
        require(planned.root == root && result.errorCount == 0 && result.changes == planned.changes &&
            result.changes.any { it.ruleId == ForgeNativeDataLifecycle.noticeRule } &&
            preceding.none { other -> other.hiddenRuleChanges.isNotEmpty() ||
                (other !== result && other.changes.any { projectDir.resolve(it.file).toAbsolutePath().normalize() in planned.files }) } &&
            freezeNamedJavaGraph(root) == planned.graph) { "Stale or conflicting notification preview" }
        return planned.files.toMap()
    }

    override fun finishProject(projectDir: Path) { noticePreview = null }
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun stage(root: Path, sites: List<Site>): Stage {
        val post = sortedMapOf<String, HistoricJavaAttribution.Postimage>()
        val expected = mutableSetOf<TypedJeiIngredientAlias.Position>()
        val changes = mutableListOf<Change>()
        val pending = sites.groupBy { it.path }.toSortedMap().map { (relative, input) ->
            val file = root.resolve(relative).normalize()
            require(file.startsWith(root) && root.relativize(file).toString() == relative)
            val edits = input.sortedBy { it.start }
            val first = edits.first()
            val before = first.source
            var cursor = 0
            val after = buildString {
                for (e in edits) {
                    require(before == e.source && first.sha == e.sha && e.start >= cursor &&
                        e.end in e.start..before.length && (e.end > e.start || e.rule == identityRule ||
                            e.rule == ForgeNativeDataLifecycle.providerRule))
                    append(before, cursor, e.start)
                    append(e.text)
                    if (e.token != null)
                        require(expected.add(TypedJeiIngredientAlias.Position(relative, length - 1, e.token)))
                    cursor = e.end
                }
                append(before, cursor, before.length)
            }
            post[relative] = HistoricJavaAttribution.Postimage(first.sha, after)
            for (e in edits) {
                val description = when (e.rule) {
                    layoutRule -> "Separate JEI item indexing from legacy display slots and preserve item roles"
                    liveRule -> "Capture the live list before the UID and bind it to the original payload class"
                    catalystRule -> "Keep the original fresh stack and bind its catalyst to the published category token"
                    entityRule -> "Capture the active entity type once and project its actual registration key without defaulting"
                    scriptRule -> "Keep the exported Zen IData name and direct compound alias on the target API"
                    iconRule -> "Choose the stock JEI item token after evaluating the original fresh stack once"
                    identityRule -> "Reproduce the original fresh JEI identity using the retained getters in order"
                    markerRule -> "Remove only the retired getter's resolved JDK Override annotation"
                    aliasRule -> "Keep the original JEI ingredient base type and overload selection"
                    soundRule -> "Read the common native sound location as a string"
                    keyRule -> "Construct a fresh key with the stock namespace and path factory"
                    else -> ForgeNativeDataLifecycle.describe(e.rule)
                }
                changes += Change(file, e.line, description, before.substring(e.start, e.end),
                    e.text, Confidence.HIGH, e.rule)
            }
            AtomicOldSourceWrites.Pending(root.relativize(file), before, after)
        }
        return Stage(post, expected, pending, changes)
    }

    private fun migrate(projectDir: Path, write: Boolean): PassResult {
        noticePreview = null
        val root = projectDir.resolve("src/main/java").toAbsolutePath().normalize()
        if (Files.notExists(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        return try {
            require(!conflict) { "Overlapping explicit source compiler profiles" }
            require(itemLayout == null || liveLists) { "A stock layout requires the live JEI publisher" }
            val runtime = itemLayout?.let(NamedResourceClasspath::itemRuntime)
            require(!liveLists || catalysts) { "A live list requires the attributed JEI publisher and catalyst" }
            require(!catalysts || drawables) { "A catalyst requires the attributed stock JEI publisher" }
            require(!drawables || (categories && original != null)) { "Stock drawable requires original JEI category attribution" }
            val cp = NamedResourceClasspath.admit(evidence)
            require(!registeredEntityNames || original != null) {
                "Active registry identity requires both historical SDKs"
            }
            require(!scriptData || (original != null && cp.hasCraftTweaker())) {
                "Script compound projection requires both CraftTweaker roles and the original named graph"
            }
            require(!categories || cp.hasJei()) { "Both full named roles and the paired publisher JEI releases are required" }
            require(publisher == null || (original != null && publisher.evidence == evidence))
            val source = original?.let { NamedResourceClasspath.admitOriginal(it, cp) }
            val bridgeJar = cp.old().first()
            val targetJar = cp.target().first()
            val catalog = if (source == null) StockSoundStringCatalog.intersectNamed(bridgeJar, targetJar)
                else StockSoundStringCatalog.intersectOriginal(source.first(), bridgeJar, targetJar)
            val graph = freezeNamedJavaGraph(root)
            val snapshot = HistoricJavaAttribution.compile(
                root, cp.old(), graph, true, "Named historical Java graph did not compile"
            ) { inspect(it, catalog) }
            if (source != null) {
                // Both compilers independently read the unchanged anchor. Comparing the complete
                // value plans includes source text, declaration owners, tokens and evaluation order.
                val first = HistoricJavaAttribution.compile(root, source, graph, true,
                    "Original Java graph did not compile on its own Forge release") { inspect(it, catalog) }
                require(first == snapshot) { "Original and intermediate SDKs resolved different rule plans" }
            }
            val named = snapshot.named.edits().map {
                Site(it.path(), it.sha(), it.source(), it.line(), it.start(), it.end(), it.replacement(),
                    if (it.sound()) soundRule else keyRule)
            }
            val category = snapshot.jei?.let(::categorySites).orEmpty()
            val publishers = snapshot.publishers
            val extra = publishers?.let { bundle ->
                requireNotNull(publisher).rulesFor(bundle).map { (edit, rule) ->
                    Site(edit.path(), edit.sha(), edit.original(), edit.line(),
                        edit.start(), edit.end(), edit.text(), rule)
                }
            }.orEmpty()
            val icons = snapshot.icons?.edits()?.map { edit ->
                Site(edit.file(), edit.sha(), edit.original(), edit.line(), edit.start(), edit.end(),
                    edit.replacement(), iconRule)
            }.orEmpty()
            val catalystSites = listOfNotNull(snapshot.catalyst?.edit()?.let { edit ->
                Site(edit.file(), edit.sha(), edit.original(), edit.line(), edit.start(), edit.end(),
                    edit.replacement(), catalystRule)
            })
            val liveSites = listOfNotNull(snapshot.live?.edit()?.let { edit ->
                Site(edit.file(), edit.sha(), edit.original(), edit.line(), edit.start(), edit.end(),
                    edit.replacement(), liveRule)
            })
            val members = named + category + icons + catalystSites + liveSites
            val scripts = snapshot.scripts?.edits()?.map { edit ->
                Site(edit.path(), edit.sha(), edit.original(), edit.line(), edit.start(), edit.end(), edit.text(), scriptRule)
            }.orEmpty()
            val entities = snapshot.entities?.edits()?.map { edit ->
                Site(edit.path(), edit.sha(), edit.original(), edit.line(), edit.start(), edit.end(), edit.text(), entityRule)
            }.orEmpty()
            val layouts = snapshot.layout?.edits()?.map { edit ->
                Site(edit.file(), edit.sha(), edit.original(), edit.line(), edit.start(), edit.end(),
                    edit.replacement(), layoutRule)
            }.orEmpty()
            val all = members + extra + scripts + entities + layouts
            if (all.isEmpty()) return PassResult(name, emptyList())
            val proposed = stage(root, all)
            val notes = mutableListOf<ReportNote>()
            val skipped = mutableListOf<String>()
            if (category.isNotEmpty()) {
                val prior = requireNotNull(snapshot.jei)
                // First compare every retained binding on a JEI-only overlay. Resource and sound
                // replacements have their own proof and must not hide a changed callback binding.
                val isolated = if (named.isEmpty() && icons.isEmpty() && extra.isEmpty() && scripts.isEmpty() && entities.isEmpty()) proposed else stage(root, category)
                val verified = HistoricJavaAttribution.compilePostimage(
                    root, cp.old(), graph, isolated.images, "The category bridge no longer compiles on the source SDK"
                ) { NamedJeiClaims.inspect(it, true) }
                NamedJeiClaims.verifyHistorical(prior, verified, isolated.tokens)
                if (source != null) {
                    val early = HistoricJavaAttribution.compilePostimage(root, source, graph, isolated.images,
                        "Isolated category members changed on the original SDK") { NamedJeiClaims.inspect(it, true) }
                    NamedJeiClaims.verifyHistorical(prior, early, isolated.tokens)
                    require(early == verified) { "Original category postimage differs on the intermediate SDK" }
                }
            }
            if (snapshot.icons != null) {
                // Keep the existing historical identity/call check untouched. A second, independent
                // overlay admits only the icon substitution, including its intended overload change.
                val draws = stage(root, category + icons)
                for (historical in listOf(requireNotNull(source), cp.old())) {
                    HistoricJavaAttribution.compilePostimage(root, historical, graph, draws.images,
                        "Typed icon did not compile on a historical SDK") { units ->
                        snapshot.icons.verify(units)
                        true
                    }
                }
                notes += ReportNote("Stock JEI drawable",
                    "Fresh ItemStack, direct stock helper publication and token only. Does not certify a layout, " +
                        "custom decorator, renderer exception path or full client.")
            }
            if (snapshot.catalyst != null) {
                // The typed varargs overload already exists on the historical JEI release.
                // Verify it there independently before checking the actual target overload.
                val typed = stage(root, category + icons + catalystSites + liveSites)
                for (historical in listOf(requireNotNull(source), cp.old())) {
                    HistoricJavaAttribution.compilePostimage(root, historical, graph, typed.images,
                        "Typed catalyst did not compile on a historical SDK") { units ->
                        requireNotNull(snapshot.icons).verify(units)
                        snapshot.catalyst.verify(units)
                        snapshot.live?.verify(units)
                        true
                    }
                }
                notes += ReportNote("Stock JEI catalyst",
                    "One nonempty registered stack, stock ingredient helpers, direct JEI callback, " +
                        "and the category's exact UID and payload. Not a proof of lookup, rendering, " +
                        "external callers, or invalid ingredient handling.")
            }
            if (snapshot.live != null) notes += ReportNote("Live JEI recipe list",
                "One direct ArrayList-backed publication. The original list is read once before the key, " +
                    "not copied or frozen. Only already valid non-null payloads with no concurrent or reentrant " +
                    "changes during registration. Not a proof of the layout, external writes, or script reload.")
            if (category.isNotEmpty() || publishers != null || scripts.isNotEmpty() || entities.isNotEmpty()) {
                val target = if (runtime == null) cp.target() else cp.target() + listOf(runtime)
                val diagnostics = NamedJeiTargetBindings.verifyTogether(target, snapshot.jei,
                    all.map { NamedJeiTargetBindings.Delta(it.path, it.start, it.end, it.text) },
                    proposed.images, proposed.tokens, publishers, snapshot.icons, snapshot.scripts, snapshot.entities,
                    snapshot.catalyst, snapshot.live, snapshot.layout)
                if (runtime != null) notes += ReportNote("Stock JEI item layout",
                    "Legacy item rows, ordered slots and explicit display output. Requires the pinned 0.1.0 " +
                        "shared JEI runtime on the target and stock JEI 11.81.0.1103. This is not full client verification.")
                if (entities.isNotEmpty()) notes += ReportNote("Active entity identity",
                    "Only non-null, registered EntityType values after registry freeze. Explicitly assigned names, " +
                        "replacement entries, unobserved external callers and null exception text are not covered. " +
                        "Target javac errors in the staged graph: " + diagnostics)
                if (scripts.isNotEmpty()) notes += ReportNote("Script compound member",
                    "Only non-null stock script data and a direct Tag cast are covered. The Java descriptor changes. " +
                        "Other target members, precompiled callers and script loading are not certified. " +
                        "Target javac errors in the staged graph: " + diagnostics)
                if (publishers?.notices() != null) notes += ReportNote("Server notification scope",
                    "Stock guarded Block.use only: preserve non-overlay system delivery, translation key evaluation, " +
                        "NIL sender evaluation and the fake-player no-op. No custom player or third-party listener proof.")
                if (publishers != null) notes += ReportNote("Stock publisher scope",
                    "Selected callback and provider units are fully bound. Other units have " +
                        diagnostics + " target errors. Stock publisher only.")
                if (category.isNotEmpty()) {
                    val prior = requireNotNull(snapshot.jei)
                    val title = "Typed JEI identity and ingredient members"
                    val boundary = if (runtime == null && prior.legacyLayouts().isNotEmpty())
                        "Legacy layout and ingredient callbacks remain unchanged and require separate migration. "
                        else ""
                    for (claim in prior.categories()) if (runtime == null && claim.identity().owner() in prior.legacyLayouts()) {
                        val subject = claim.identity().path() + ":" + claim.line()
                        skipped += subject + ": " + boundary + diagnostics + " target javac errors remain in the staged graph."
                    }
                    notes += ReportNote(title, boundary + "Full proposed target graph: " + diagnostics +
                        " javac errors at this stage. A member proof is not a completed category migration.")
                }
            }
            if (named.isNotEmpty()) {
                // The factory exists on the intermediate SDK, not necessarily on the original.
                // Target-only publisher edits must never enter either historical attribution.
                val intermediate = if (extra.isEmpty() && scripts.isEmpty() && entities.isEmpty() && layouts.isEmpty())
                    proposed else stage(root, members)
                val checked = HistoricJavaAttribution.compilePostimage(
                    root, cp.old(), graph, intermediate.images, "Named source postimage did not compile"
                ) { TypedNamedResourceCalls.inspect(it, catalog) }
                require(checked.edits().isEmpty() && snapshot.named.keys() == checked.keys()) {
                    "Cross-release factory binding changed"
                }
                if (source == null) notes += ReportNote("Cross-release member proof",
                    "The original and proposed Java graph bind to the historical SDK. Both named SDKs prove " +
                        "the replacement members. Unrelated APIs still require compilation on the target.")
            }
            if (source != null) notes += ReportNote("Historical named evidence",
                "Original 40.0.36 and intermediate 40.3.0 Java graphs independently bound the same plans. " +
                    "The intermediate member image is not a 40.0.36 build; publisher changes are target-only.")
            require(runtime == itemLayout?.let(NamedResourceClasspath::itemRuntime) &&
                cp == NamedResourceClasspath.admit(evidence) &&
                source == original?.let { NamedResourceClasspath.admitOriginal(it, cp) } &&
                freezeNamedJavaGraph(root) == graph) {
                "Named compiler inputs changed"
            }
            if (!write) {
                val messages = publishers?.notices()
                if (messages != null) {
                    val previews = messages.affected().associate { relative ->
                        val before = requireNotNull(messages.sources()[relative])
                        val image = requireNotNull(proposed.images[relative])
                        require(image.originalSha() == TypedDictionaryProof.textSha(before))
                        root.resolve(relative).normalize() to (before to image.source())
                    }
                    noticePreview = NoticePreview(root, graph, proposed.changes.toList(), previews)
                }
                return PassResult(name, proposed.changes, skipped = skipped, notes = notes,
                    acceptedMatches = proposed.changes.map { it.ruleId })
            }
            val result = AtomicOldSourceWrites.commit(root, proposed.writes, graph, true)
            val installed = proposed.changes.filter { root.relativize(it.file) in result.installed() }
            PassResult(name, installed, errors = result.failures(), skipped = skipped, notes = notes,
                acceptedMatches = installed.map { it.ruleId })
        } catch (ex: Exception) {
            PassResult(name, emptyList(), refusals = listOf(
                RuleRefusal(if (itemLayout != null) layoutRule else if (liveLists) liveRule else if (catalysts) catalystRule else if (registeredEntityNames) entityRule else if (scriptData) scriptRule else if (drawables) iconRule else if (categories) identityRule else keyRule, root, 1,
                    ex.message?.takeIf { it.isNotBlank() } ?: "Unproven named resource graph")
            ))
        }
    }
}

internal fun freezeNamedJavaGraph(root: Path): String {
    val src = root.parent.parent
    require(listOf("kotlin", "scala", "groovy").all { Files.notExists(root.parent.resolve(it), NOFOLLOW_LINKS) })
    val generated = src.resolve("generated")
    if (!Files.notExists(generated, NOFOLLOW_LINKS)) {
        require(Files.isDirectory(generated, NOFOLLOW_LINKS))
        val resources = generated.resolve("resources")
        Files.walk(generated).use { tree ->
            var count = 0
            tree.forEach { path ->
                require(++count <= 100_000) { "Generated resources exceed inspection bound" }
                require(!Files.isSymbolicLink(path) && (path == generated || path.startsWith(resources)))
                if (!Files.isDirectory(path, NOFOLLOW_LINKS)) {
                    require(path != resources && Files.isRegularFile(path, NOFOLLOW_LINKS))
                    val relative = resources.relativize(path)
                    require(relative == Path.of(".cache", "cache") ||
                        relative.nameCount >= 2 && relative.getName(0).toString() in setOf("assets", "data") &&
                        path.fileName.toString().substringAfterLast('.', "") in setOf("json", "mcmeta", "png", "ogg")) {
                        "Only generated resource data may accompany the named Java graph"
                    }
                }
            }
        }
    }
    Files.walk(root).use { paths ->
        require(paths.noneMatch { it.fileName.toString().substringAfterLast('.', "") in
            setOf("class", "kt", "scala", "groovy") }) { "Precompiled or mixed Java source tree" }
    }
    return HistoricJavaAttribution.freezeAnchored(root)
}
