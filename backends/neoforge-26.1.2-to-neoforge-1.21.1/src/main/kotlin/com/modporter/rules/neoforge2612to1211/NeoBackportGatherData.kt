package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Native, single-mod --all developer runs only. .126 constructs Client only for the
 * requested mod. .230 sends GatherDataEvent even to unselected mods and merely
 * omits those generators in runAll. Guard before any provider or helper construction;
 * do not split providers into guessed server/client groups or replay their factories.
 * The entry descriptor changes. A consumer outside this closed FML host, an external
 * classpath or reflective binding is not evidence of the required ownership.
 */
internal object NeoBackportGatherData {
    private const val NAME = "Backport native client DataGen callback and selected-mod dispatch"
    private const val EVENT = "net.neoforged.neoforge.data.event.GatherDataEvent"
    private const val FROM = "$EVENT.Client"
    private const val MOD = "net.neoforged.fml.common.Mod"
    private const val BUS = "net.neoforged.bus.api.IEventBus"
    private const val CONTAINER = "net.neoforged.fml.ModContainer"
    private const val LIMIT = 1_048_576L
    private val binding = setOf("Mod", "ModContainer", "IEventBus", "Client", "GatherDataEvent", "DataGenerator", "String", "net")
    private val typed = Regex("""\bGatherDataEvent\b""")

    fun propose(root: Path, metadata: PassResult, java: PassResult, build: PassResult): PassResult {
        val empty = PassResult(NAME, emptyList())
        val src = root.resolve("src")
        val base = src.resolve("main/java")
        if (!Files.isDirectory(base, NOFOLLOW_LINKS) || listOf(src, base.parent).any(Files::isSymbolicLink)) return empty
        return try {
            // Keep unrelated projects on their original route, including projects with
            // unrelated extra resources. Never traverse or claim another source set.
            val native = Files.walk(base).use { paths ->
                paths.filter { it.fileName.toString().endsWith(".java") && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                    .limit(4096).anyMatch { file ->
                        Files.size(file) <= LIMIT && Files.readString(file).let { FROM in it && FROM in SourceMask.mask(it) }
                    }
            }
            if (!native) return empty
            val paths = Files.walk(src).use { it.limit(65537).toList() }
            require(paths.size <= 65536 && paths.none(Files::isSymbolicLink)) { "Unbounded or linked source tree" }
            val files = paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
            val javaPaths = files.filter { it.fileName.toString().endsWith(".java") }
            require(javaPaths.size <= 4096 && javaPaths.sumOf { Files.size(it) } <= 32 * LIMIT) { "Unbounded DataGen source set" }
            val sources = javaPaths.associateWith {
                require(Files.size(it) <= LIMIT) { "Unbounded Java source" }
                Files.readString(it)
            }
            val candidates = sources.filterValues { "GatherDataEvent" in it && typed.containsMatchIn(SourceMask.mask(it)) }
            val callback = requireNotNull(candidates.keys.singleOrNull()) { "Expected one native DataGen callback unit" }
            require(sources.keys.all { it.startsWith(base) } && files.none {
                it.fileName.toString().substringAfterLast('.') in setOf("kt", "kts", "groovy", "scala", "class", "jar")
            }) { "Additional source sets or bytecode need DataGen ownership evidence" }
            val owner = requireNotNull(metadata.notes.singleOrNull()?.takeIf {
                it.section == "backport-javafml-owner" && it.text.matches(Regex("[a-z][a-z0-9_]{1,63}"))
            }?.text) { "No unique metadata owner for DataGen" }
            require(metadata.errors.isEmpty() && build.errors.isEmpty()) { "Unbound metadata or build" }
            val external = runDeclaration(root, owner, build)
            val edits = java.changes.associateBy { it.file }
            require(edits.size == java.changes.size && callback !in edits &&
                edits.all { (file, e) -> e.before == sources[file] && e.confidence == Confidence.HIGH }) {
                "Stale or competing DataGen source plan"
            }
            val parser = JavaParser(ParserConfiguration().setTabSize(1)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
            fun parse(source: String): CompilationUnit {
                require("\\u" !in source) { "Escaped Java identifiers need independent binding" }
                val r = parser.parse(source)
                require(r.isSuccessful) { "Unparsed DataGen ownership input" }
                return r.result.orElseThrow()
            }
            val units = sources.mapValues { (p, raw) ->
                val value = edits[p]?.after ?: raw
                require(p == callback || !typed.containsMatchIn(SourceMask.mask(value))) { "Additional DataGen consumer" }
                parse(value)
            }
            val unit = units.getValue(callback)
            val before = sources.getValue(callback)
            val (method, parameter) = listener(unit)
            val entry = registration(base, units, callback, owner, method)
            val after = rewrite(unit, before, parameter)
            parse(after)
            val inspect = external || metadata.skipped.isNotEmpty() || build.skipped.isNotEmpty() ||
                metadata.changes.none { it.file == src.resolve("main/resources/META-INF/neoforge.mods.toml") } ||
                files.any { it.fileName.toString().endsWith(".mixins.json") ||
                    it.fileName.toString() == "accesstransformer.cfg" || "META-INF/services/" in it.invariantSeparatorsPathString } ||
                units.values.any { u -> u.imports.any { it.isStatic && it.isAsterisk } } ||
                java.errors.isNotEmpty() || java.skipped.isNotEmpty() || units.values.any { u ->
                    u.imports.any { it.nameAsString.startsWith("java.lang.reflect.") || it.nameAsString.startsWith("java.lang.invoke.") } ||
                        u.findAll(MethodCallExpr::class.java).any { it.nameAsString in reflections }
                }
            val pending = if (inspect) listOf(root.relativize(callback).invariantSeparatorsPathString +
                ": DataGen proposal only; verify external classpath, entrypoint and callback consumers") else emptyList()
            val change = Change(callback, 1, "$entry --mod $owner --all: guard native client and selected mod before callback",
                before, after, if (inspect) Confidence.MEDIUM else Confidence.HIGH, "backport-native-client-datagen")
            PassResult(NAME, listOf(change), skipped = pending)
        } catch (e: Exception) {
            empty.copy(errors = listOf("DataGen: " + (e.message ?: "unbound callback")))
        }
    }

    private val reflections = setOf("getMethod", "getMethods", "getDeclaredMethod", "getDeclaredMethods", "forName",
        "loadClass", "findStatic", "findVirtual", "getConstructor", "getDeclaredConstructor", "unreflect", "newInstance")

    private fun declaration(unit: CompilationUnit): ClassOrInterfaceDeclaration {
        val cls = unit.types.single() as? ClassOrInterfaceDeclaration ?: error("Expected one ordinary class")
        require(!cls.isInterface && cls.isPublic && !cls.isAbstract && cls.typeParameters.isEmpty() &&
            cls.extendedTypes.isEmpty() && cls.implementedTypes.isEmpty() &&
            unit.imports.none { it.isAsterisk || it.isStatic } && unit.findAll(TypeParameter::class.java).isEmpty()) {
            "Ambiguous DataGen class or imports"
        }
        return cls
    }

    private fun imported(unit: CompilationUnit, name: String) =
        unit.imports.singleOrNull { it.name.identifier == name.substringAfterLast('.') }?.nameAsString == name

    private fun listener(unit: CompilationUnit): Pair<String, String> {
        val cls = declaration(unit)
        require(imported(unit, FROM) && imported(unit, "net.minecraft.data.DataGenerator") &&
            unit.imports.none { it.name.identifier == "GatherDataEvent" } &&
            cls.annotations.isEmpty() && cls.members.size == 1 && cls.methods.size == 1) {
            "DataGen requires a dedicated Client holder with no extra initialization"
        }
        val method = cls.methods.single()
        val param = method.parameters.single()
        require(method.isStatic && method.isPublic && method.type.isVoidType && method.annotations.isEmpty() &&
            method.nameAsString !in setOf("getGenerator", "getResourceManager", "getLookupProvider", "addProvider") &&
            method.modifiers.size == 2 && method.thrownExceptions.isEmpty() && !param.isVarArgs &&
            param.typeAsString == "Client" && param.annotations.isEmpty() &&
            unit.findAll(SimpleName::class.java).count { it.identifier == "Client" } == 1) {
            "Not a single static native Client listener"
        }
        val body = method.body.orElseThrow()
        val p = param.nameAsString
        val local = body.statements.first().asExpressionStmt().expression.asVariableDeclarationExpr().variables.single()
        require(p !in binding && local.nameAsString !in binding && body.findAll(VariableDeclarator::class.java)
            .none { it.nameAsString == "net" } &&
            local.typeAsString == "DataGenerator" && local.initializer.orElseThrow().toString() == "$p.getGenerator()") {
            "Expected direct native generator lookup"
        }
        var adds = 0
        for (ref in body.findAll(NameExpr::class.java)) {
            val n = ref.nameAsString
            if (n != p && n != local.nameAsString) continue
            val call = ref.parentNode.orElse(null) as? MethodCallExpr
            require(call != null && call.scope.orElse(null) === ref && !call.typeArguments.isPresent)
            if (n == p) require(when (call.nameAsString) {
                "getGenerator", "getLookupProvider" -> call.arguments.isEmpty()
                "getResourceManager" -> call.arguments.singleOrNull()?.toString() == "net.minecraft.server.packs.PackType.CLIENT_RESOURCES"
                else -> false
            }) { "DataGen event escapes its native accessors" }
            else if (call.nameAsString == "addProvider") {
                require(call.arguments.size == 2 && call.arguments.first().toString() == "true" &&
                    call.parentNode.orElse(null) is ExpressionStmt) { "Provider flags require an independent mode proof" }
                adds++
            } else require(call.nameAsString == "getPackOutput" && call.arguments.isEmpty())
        }
        require(adds > 0 && body.findAll(MethodReferenceExpr::class.java).isEmpty() &&
            body.findAll(LambdaExpr::class.java).isEmpty() && body.findAll(TypeDeclaration::class.java).isEmpty() &&
            body.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }) {
            "Deferred DataGen event observation is not supported"
        }
        return method.nameAsString to p
    }

    private fun registration(base: Path, units: Map<Path, CompilationUnit>, file: Path, owner: String, method: String): String {
        val holder = declaration(units.getValue(file))
        val target = holder.fullyQualifiedName.orElseThrow()
        require(file == base.resolve(target.replace('.', '/') + ".java")) { "Noncanonical callback class path" }
        val refs = units.values.flatMap { u -> u.findAll(MethodReferenceExpr::class.java).filter { it.identifier == method } }
        val ref = requireNotNull(refs.singleOrNull()) { "DataGen requires exactly one registration" }
        require(ref.scope.toString() == target && !ref.typeArguments.isPresent) { "DataGen requires an explicit callback owner" }
        val u = ref.findCompilationUnit().orElseThrow()
        val cls = declaration(u)
        val entry = cls.fullyQualifiedName.orElseThrow()
        require(units[base.resolve(entry.replace('.', '/') + ".java")] === u && u !== units[file] &&
            imported(u, MOD) && imported(u, BUS) && imported(u, CONTAINER) &&
            cls.annotations.singleOrNull()?.nameAsString == "Mod" &&
            NeoBackportLoadedDist.ownerId(cls.annotations.single(), cls) == owner) { "Unbound DataGen FML registration owner" }
        val ctor = cls.constructors.single()
        val busTypes = ctor.parameters.map { it.typeAsString }
        require(ctor.isPublic && ctor.parameters.none { it.isVarArgs || it.annotations.isNotEmpty() } &&
            (busTypes == listOf("IEventBus", "ModContainer") || busTypes == listOf("ModContainer"))) {
            "Unbound DataGen bus injection"
        }
        val reg = ref.parentNode.orElse(null) as? MethodCallExpr
        require(reg != null && reg.nameAsString == "addListener" && reg.arguments.singleOrNull() === ref &&
            reg.typeArguments.isEmpty && reg.parentNode.orElse(null) is ExpressionStmt &&
            reg.parentNode.orElseThrow().parentNode.orElse(null) === ctor.body) { "Not an immediate constructor listener" }
        val container = ctor.parameters.last().nameAsString
        val bus = if (busTypes.size == 2) ctor.parameters.first().nameAsString else {
            val local = ctor.body.statements.first().asExpressionStmt().expression.asVariableDeclarationExpr().variables.single()
            require(local.typeAsString == "IEventBus" && local.initializer.orElseThrow().toString() == "$container.getEventBus()") {
                "Unbound DataGen container bus"
            }
            local.nameAsString
        }
        fun direct(expr: Expression): String? = when (expr) {
            is NameExpr -> expr.nameAsString
            is EnclosedExpr -> direct(expr.inner)
            else -> null
        }
        require(reg.scope.orElseThrow().asNameExpr().nameAsString == bus &&
            ctor.findAll(AssignExpr::class.java).none { direct(it.target) in setOf(bus, container) }) {
            "DataGen bus ownership is not stable"
        }
        val first = target.substringBefore('.')
        require(first != bus && first != container && u.imports.none { it.name.identifier == first } &&
            u.findAll(VariableDeclarator::class.java).none { it.nameAsString == first }) { "Shadowed callback package" }
        require(cls.nameAsString !in binding && holder.nameAsString !in binding && first !in binding - "net") {
            "DataGen native type or package collision"
        }
        val names = binding + setOf(cls.nameAsString, holder.nameAsString, first)
        var entries = 0
        for (other in units.values) {
            val pkg = other.packageDeclaration.orElseThrow().nameAsString
            require(!pkg.startsWith("net.neoforged.") && !pkg.startsWith("net.minecraft.") && pkg != "net.neoforged" &&
                pkg != "net.minecraft" && other.findAll(TypeDeclaration::class.java).none { it !== cls && it !== holder &&
                    it.nameAsString in names } && other.findAll(ClassOrInterfaceDeclaration::class.java).none { d ->
                    d.extendedTypes.any { it.nameAsString == cls.nameAsString || it.nameAsString == holder.nameAsString }
                }) { "Shadowed DataGen owner, event or entrypoint" }
            entries += other.findAll(AnnotationExpr::class.java).count { it.name.identifier == "Mod" }
            require(other.findAll(ObjectCreationExpr::class.java).none { it.type.nameAsString == cls.nameAsString } &&
                other.findAll(MethodReferenceExpr::class.java).none {
                    it.identifier == "new" && it.scope.toString().substringAfterLast('.') == cls.nameAsString
                } && other.findAll(MethodCallExpr::class.java).none { it.nameAsString == method } &&
                other.findAll(StringLiteralExpr::class.java).none { it.asString() in setOf(method, target) } &&
                other.imports.none { it.isStatic && it.nameAsString.startsWith(target) }) { "Additional DataGen consumer or FML owner" }
        }
        require(entries == 1) { "Multiple DataGen entrypoints" }
        return entry
    }

    private fun rewrite(u: CompilationUnit, src: String, p: String): String {
        val method = declaration(u).methods.single()
        val body = method.body.orElseThrow()
        val lines = listOf(0) + src.indices.filter { src[it] == '\n' }.map { it + 1 }
        fun start(n: Node) = n.begin.orElseThrow().let { lines[it.line - 1] + it.column - 1 }
        val at = start(body)
        val import = start(u.imports.single { it.nameAsString == FROM }.name)
        val type = start(method.parameters.single().type)
        require(src.startsWith(FROM, import) && src.startsWith("Client", type) && src[at] == '{' &&
            import < type && type < at && '\r' !in src.replace("\r\n", "")) { "Noncanonical DataGen token positions" }
        val eol = if ("\r\n" in src) "\r\n" else "\n"
        val indent = src.substring(lines[body.statements.first().begin.orElseThrow().line - 1], start(body.statements.first()))
            .takeIf { it.isBlank() } ?: "    "
        val guard = "if (!$p.includeClient() || !$p.getMods().contains($p.getModContainer().getModId())) return;"
        return StringBuilder(src).insert(at + 1, eol + indent + guard)
            .replace(type, type + "Client".length, "GatherDataEvent")
            .replace(import, import + FROM.length, EVENT).toString()
    }

    // Certify the declared stock run on both sides of the build edit, never execute Groovy here.
    private fun runDeclaration(root: Path, owner: String, build: PassResult): Boolean {
        require(!Files.exists(root.resolve("build.gradle.kts"), NOFOLLOW_LINKS)) { "Ambiguous DataGen build root" }
        fun change(name: String): Change {
            val path = root.resolve(name)
            val edit = build.changes.single { it.file == path }
            require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) <= LIMIT &&
                Files.readString(path) == edit.before) { "Stale DataGen declaration: $name" }
            return edit
        }
        val props = change("gradle.properties")
        for (text in listOf(props.before, props.after)) {
            require('\\' !in text && text.lineSequence().map { it.trim() }.filter { it.startsWith("mod_id") }.singleOrNull() ==
                "mod_id=$owner") { "DataGen --mod does not bind to the metadata owner" }
        }
        val script = change("build.gradle")
        require(script.ruleId.startsWith("backport-neoforge-build-pins") && props.ruleId == "backport-neoforge-build-pins") {
            "Not the native H1 build transaction"
        }
        require("JavaLanguageVersion.of(25)" in SourceMask.mask(script.before) &&
            "JavaLanguageVersion.of(21)" in SourceMask.mask(script.after)) { "Unbound target toolchain" }
        verifyRun(script.before, "clientData")
        verifyRun(script.after, "data")
        return props.before.lineSequence().any { line ->
                val raw = line.trim()
                raw.isNotBlank() && !raw.startsWith("#") && !raw.startsWith("!") &&
                    raw.substringBefore('=').trim() !in setOf("minecraft_version", "neo_forge_version", "mod_id")
            } || !closedBuild(script.before, "clientData", "2.0.148", "25") ||
            !closedBuild(script.after, "data", "2.0.140", "21") ||
            listOf("settings.gradle", "settings.gradle.kts", "buildSrc", "build-logic").any {
                Files.exists(root.resolve(it), NOFOLLOW_LINKS)
            }
    }

    // Unknown plugins, settings, extra classpath edges and executable actions are
    // retained in the proposal, not certified by a substring search for "--all".
    private const val ARGS = "programArguments.addAll '--mod', project.mod_id, '--all', '--output', " +
        "file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/main/resources/').getAbsolutePath()"
    private const val PROJECT = "\"\${project.mod_id}\" {"

    private fun closedBuild(script: String, runner: String, plugin: String, jdk: String): Boolean {
        val commands = SourceMask.mask(script, literals = false).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return commands == listOf(
            "plugins {", "id(\"net.neoforged.moddev\") version \"$plugin\"", "}",
            "java.toolchain.languageVersion = JavaLanguageVersion.of($jdk)",
            "neoForge {",
                "version = project.neo_forge_version",
                "runs {", "data {", "$runner()", ARGS, "}", "}",
                "mods {", PROJECT, "sourceSet(sourceSets.main)", "}", "}",
            "}"
        )
    }

    private fun verifyRun(script: String, runner: String) {
        val syntax = SourceMask.mask(script)
        val values = SourceMask.mask(script, literals = false)
        require('/' !in syntax && '\\' !in syntax && '\r' !in syntax.replace("\r\n", "") &&
            !Regex("""\b(?:apply|buildscript|includeBuild|allprojects|subprojects|JavaExec|runData|args|serverData|srcDirs|compileJava|sourceDirectories)\b|sourceSets\s*\.\s*main\s*\.\s*java\b|\bmod_id\s*=""")
                .containsMatchIn(syntax)) { "Custom DataGen execution or Java source roots" }
        val declarations = Regex("""\b(?:neoForge|runs|clientData|data|programArguments)\b""").findAll(syntax).map { it.value }.toList()
        require(declarations == listOf("neoForge", "runs", "data", runner, "programArguments")) { "Additional or ambiguous DataGen run" }
        val code = syntax.lines()
        val text = values.lines()
        val stack = mutableListOf<String>()
        require(Regex("""\bmods\b""").findAll(syntax).count() == 1 &&
            Regex("""\bversion\s*=\s*project\.neo_forge_version\b""").findAll(syntax).count() == 1 &&
            Regex("""\bsourceSet\s*\(""").findAll(syntax).count() == 1) { "Nonstandard DataGen host" }
        var version = false
        var main = false
        var prev = ""
        var seen = false
        for ((i, raw) in code.withIndex()) {
            val line = raw.trim()
            if (line == "version = project.neo_forge_version") {
                require(stack == listOf("neoForge {") && text[i].trim() == line) { "Unbound native DataGen version" }
                version = true
            }
            if (line == "neoForge {" || line == "runs {" || line == "data {" || line == "mods {") {
                require(text[i].trim() == line && (prev == "}" || prev == "version = project.neo_forge_version" ||
                    prev == "println" || prev == "java.toolchain.languageVersion = JavaLanguageVersion.of(25)" ||
                    prev == "java.toolchain.languageVersion = JavaLanguageVersion.of(21)" || line == "data {" && prev == "runs {")) {
                    "Conditional or dynamic DataGen declaration"
                }
            }
            if (line == "mods {") {
                require(stack == listOf("neoForge {") && i + 4 < code.size &&
                    text[i + 1].trim() == PROJECT &&
                    text[i + 2].trim() == "sourceSet(sourceSets.main)" &&
                    text[i + 3].trim() == "}" && text[i + 4].trim() == "}") { "DataGen needs one source-bound mod" }
                main = true
            }
            if (line == "data {") {
                require(stack == listOf("neoForge {", "runs {") && i + 3 < code.size &&
                    code[i + 1].trim() == "$runner()" && text[i + 1].trim() == "$runner()" &&
                    code[i + 2].trim().startsWith("programArguments.addAll ") && code[i + 3].trim() == "}" &&
                    text[i + 2].trim() == ARGS) {
                    "DataGen requires the direct selected-mod --all run"
                }
                seen = true
            }
            if (line.isNotEmpty()) prev = line
            for (c in line) when (c) {
                '{' -> stack.add(line)
                '}' -> stack.removeLast()
            }
        }
        require(seen && main && version && stack.isEmpty()) { "Unbound DataGen execution" }
    }
}
