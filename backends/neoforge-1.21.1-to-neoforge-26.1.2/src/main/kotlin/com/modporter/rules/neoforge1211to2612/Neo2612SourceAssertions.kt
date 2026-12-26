package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.TryStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.SourceMask
import java.nio.file.Path
import kotlin.io.path.readText

/** Source-based JUnit contracts must follow the same API moves as their subject.
 * Only translate an exact positive probe of a uniquely identified source file.
 * Neither the assertion nor its inputs, expected arguments or task selection change. */
internal object Neo2612SourceAssertions {
    private val prefilterMarkers = listOf(
        "src/main/java", "readSource", "readJava", "read(", "source(", "Files.readString", "\"overrides\"",
        "timeoutTicks = ", "batch = ", "build/moddev/artifacts/"
    )
    private val modDevNeoForgeSourcesJar = Regex("""build/moddev/artifacts/neoforge-21\.1\.[^/\\]+-sources\.jar$""")
    private val modDevJarFileNameOnly = Regex("""^neoforge-21\.1\.[^/\\]+-sources\.jar$""")
    private val vanillaJavaEntry = Regex("""^net/minecraft/.+\.java$""")
    private data class ModDevJarRef(val lit: StringLiteralExpr, val fullPathLiteral: Boolean)
    private val bridge = Regex("""com\.modporter\.generated\.[\w$]+\.v2612\.client\.model\.LegacyRenderTypes\.translucentCullBlockSheet\(\)""")
    private val upperConst = Regex("""[A-Z][A-Z0-9_]*""")
    private val genSegment = Regex("""[\w$]+""")

    private data class Tok(val text: String, val start: Int, val end: Int, val isIdent: Boolean)

    private sealed interface PatTok {
        data class Literal(val text: String, val isIdent: Boolean) : PatTok
        data object GenPkg : PatTok
        data object EnumConst : PatTok
        data object StringLit : PatTok
        data object BalancedArgs : PatTok
    }

    fun plan(project: Path, parser: JavaParser, inputs: Map<Path, Pair<String, CompilationUnit>>,
             updates: MutableMap<Path, String>, changes: MutableList<Change>,
             targetLoaderVersion: String = "26.1.2.126") {
        val root = project.toAbsolutePath().normalize()
        val main = root.resolve("src/main/java")
        for (test in Neo2612SourceSets.javaFiles(root.resolve("src/test/java"))) {
            val text = updates[test] ?: test.readText()
            if ("org.junit.jupiter" !in text || prefilterMarkers.none(text::contains)) continue
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) continue
            val unit = parsed.result.orElseThrow()
            val offsets = mutableListOf(0)
            text.forEachIndexed { i, c -> if (c == '\n') offsets.add(i + 1) }
            val replacements = sortedMapOf<Int, Pair<Int, String>>()

            fun edit(node: Node, after: String, description: String) {
                val range = node.range.orElse(null) ?: return
                val start = offsets[range.begin.line - 1] + range.begin.column - 1
                val end = offsets[range.end.line - 1] + range.end.column
                val before = text.substring(start, end)
                val matchesNode = if (node is StringLiteralExpr) {
                    before.startsWith("\"") && before.endsWith("\"") && !before.startsWith("\"\"\"")
                } else {
                    before == node.toString()
                }
                if (!matchesNode || replacements.any { (s, e) -> start < e.first && end > s } || before == after) return
                replacements[start] = end to after
                changes += Change(test, range.begin.line, description, before, after, Confidence.MEDIUM, "neo2612-source-assertion")
            }

            fun editRaw(start: Int, end: Int, line: Int, after: String, description: String) {
                if (start < 0 || end < start || end > text.length) return
                val before = text.substring(start, end)
                if (before == after || replacements.any { (s, e) -> start < e.first && end > s }) return
                replacements[start] = end to after
                changes += Change(test, line, description, before, after, Confidence.MEDIUM, "neo2612-source-assertion")
            }

            fun rawSlice(node: Node): Triple<Int, Int, String>? {
                val range = node.range.orElse(null) ?: return null
                val start = offsets[range.begin.line - 1] + range.begin.column - 1
                val end = offsets[range.end.line - 1] + range.end.column
                if (start < 0 || end < start || end > text.length) return null
                return Triple(start, end, text.substring(start, end))
            }

            val mainTokenCache = HashMap<Path, List<Tok>>()
            val mainMaskedCache = HashMap<Path, String>()

            fun maskedOf(textContent: String, key: Path? = null): String {
                if (key == null) return SourceMask.mask(textContent, literals = false)
                return mainMaskedCache.getOrPut(key) {
                    SourceMask.mask(textContent, literals = false)
                }
            }

            fun targetTokensOf(key: Path, rawAfter: String): List<Tok> =
                mainTokenCache.getOrPut(key) { lexJava(rawAfter) }

            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val hasTests = cls.methods.any { it.getAnnotationByName("Test").isPresent }
                if (!hasTests) continue
                val fields = cls.fields.flatMap { it.variables }
                val methodsBySig = cls.methods.associateBy { it.nameAsString to it.parameters.size }
                val isSingleTopLevel = unit.types.size == 1 && cls === unit.types.single()
                val classAppends = mutableListOf<String>()
                var modelReaderQueued = false
                var vanillaHelperNeeded = false

                for (method in cls.methods) {
                    val locals = method.findAll(VariableDeclarator::class.java)
                    if (isSingleTopLevel && method.getAnnotationByName("Test").isPresent &&
                        !modelReaderQueued && "modporterReadModelWithOverrides" !in text && "\"overrides\"" in text) {
                        val call = itemDefinitionReader(method, locals, fields)
                        val end = cls.end.orElse(null)
                        if (call != null && end != null) {
                            val offset = offsets[end.line - 1] + end.column - 1
                            if (text[offset] == '}' && call.toString() in text) {
                                edit(call, call.clone().setName("modporterReadModelWithOverrides").toString(),
                                    "Read the target custom model data dispatch for the existing override assertions")
                                classAppends += modelReader
                                modelReaderQueued = true
                            }
                        }
                    }

                    val reassigned = method.findAll(AssignExpr::class.java)
                        .mapNotNull { (it.target as? NameExpr)?.nameAsString }
                        .toSet()

                    fun tryEditLiteral(literal: StringLiteralExpr, sources: List<Path>, pattern: Boolean) {
                        if (sources.isEmpty()) return
                        val rawValue = literal.asString()
                        val translations = mutableListOf<String>()
                        var anyUpdated = false
                        for (source in sources) {
                            if (!source.startsWith(main) || source.normalize() != source) return
                            val original = inputs[source]?.first ?: return
                            val updated = updates[source]
                            if (updated != null) anyUpdated = true
                            val after = updated ?: original
                            val translated = translate(
                                rawValue,
                                original,
                                after,
                                pattern,
                                { rawAfter -> targetTokensOf(source, rawAfter) },
                                { raw, k -> maskedOf(raw, k) },
                                source
                            ) ?: return
                            translations += translated
                        }
                        if (!anyUpdated || translations.distinct().size != 1) return
                        val translation = translations.first()
                        val firstRel = root.relativize(sources.first())
                        val note = if (sources.size == 1) "Follow the migrated API in a source assertion for $firstRel"
                        else "Follow the migrated API in a source assertion for ${sources.size} source files (including $firstRel)"
                        edit(literal, StringLiteralExpr().setString(translation).toString(), note)
                    }

                    fun markVanillaJarUsed(jarRef: ModDevJarRef) {
                        val targetLiteral = if (jarRef.fullPathLiteral) {
                            "build/moddev/artifacts/minecraft-patched-$targetLoaderVersion-sources.jar"
                        } else {
                            "minecraft-patched-$targetLoaderVersion-sources.jar"
                        }
                        edit(
                            jarRef.lit,
                            StringLiteralExpr().setString(targetLiteral).toString(),
                            "Point the ModDevGradle source-JAR contract test at the 26.1.2 patched Minecraft sources archive"
                        )
                    }

                    fun visitStatement(
                        stmt: Statement,
                        srcVars: Map<String, List<Path>>,
                        strVars: Map<String, List<String>>,
                        pathVars: Map<String, List<String>>,
                        litVars: Map<String, StringLiteralExpr>,
                        jarVars: Map<String, ModDevJarRef>,
                        entryVars: Set<String>,
                        streamVars: Set<String>,
                        vanillaVars: Set<String>
                    ) {
                        fun resolvePaths(expr: Expression?): List<Path> =
                            resolveSourcePaths(expr, srcVars, strVars, pathVars, fields, methodsBySig, root, main, inputs, emptyMap())

                        fun isVanillaSourceExpr(expr: Expression?, curVanilla: Set<String> = vanillaVars): Boolean = when (expr) {
                            is NameExpr -> expr.nameAsString in curVanilla && expr.nameAsString !in reassigned
                            is EnclosedExpr -> isVanillaSourceExpr(expr.inner, curVanilla)
                            is MethodCallExpr -> expr.nameAsString in setOf("substring", "trim", "strip", "stripIndent") &&
                                isVanillaSourceExpr(expr.scope.orElse(null), curVanilla)
                            else -> false
                        }

                        fun isStringLikeExpr(expr: Expression, curStr: Map<String, List<String>> = strVars): Boolean = when (expr) {
                            is StringLiteralExpr, is TextBlockLiteralExpr -> true
                            is EnclosedExpr -> isStringLikeExpr(expr.inner, curStr)
                            is BinaryExpr -> expr.operator == BinaryExpr.Operator.PLUS &&
                                (isStringLikeExpr(expr.left, curStr) || isStringLikeExpr(expr.right, curStr))
                            is NameExpr -> expr.nameAsString in curStr ||
                                finalFieldInitializer(expr.nameAsString, fields)?.let {
                                    evalStringList(it, emptyMap(), fields, emptyMap()).isNotEmpty()
                                } == true
                            else -> false
                        }

                        fun confirmVanillaEntry(
                            expr: Expression?,
                            curJar: Map<String, ModDevJarRef> = jarVars,
                            curStr: Map<String, List<String>> = strVars
                        ): Boolean {
                            val call = expr?.unwrapExpr() as? MethodCallExpr ?: return false
                            if (call.nameAsString !in setOf("getEntry", "getJarEntry") || call.arguments.size != 1) return false
                            val jarName = (call.scope.orElse(null)?.unwrapExpr() as? NameExpr)?.nameAsString ?: return false
                            if (jarName in reassigned) return false
                            val jarRef = curJar[jarName] ?: return false
                            val entries = evalStringList(call.getArgument(0), curStr, fields, emptyMap())
                            if (entries.isEmpty() || entries.any { !vanillaJavaEntry.matches(it) }) return false
                            markVanillaJarUsed(jarRef)
                            return true
                        }

                        fun isVanillaStreamExpr(
                            expr: Expression?,
                            curJar: Map<String, ModDevJarRef> = jarVars,
                            curEntry: Set<String> = entryVars,
                            curStream: Set<String> = streamVars,
                            curStr: Map<String, List<String>> = strVars
                        ): Boolean {
                            val unwrapped = expr?.unwrapExpr() ?: return false
                            if (unwrapped is NameExpr) return unwrapped.nameAsString in curStream && unwrapped.nameAsString !in reassigned
                            if (unwrapped !is MethodCallExpr || unwrapped.nameAsString != "getInputStream" || unwrapped.arguments.size != 1) return false
                            val jarName = (unwrapped.scope.orElse(null)?.unwrapExpr() as? NameExpr)?.nameAsString ?: return false
                            if (jarName in reassigned) return false
                            val jarRef = curJar[jarName] ?: return false
                            val arg0 = unwrapped.getArgument(0).unwrapExpr()
                            val ok = (arg0 is NameExpr && arg0.nameAsString in curEntry && arg0.nameAsString !in reassigned) ||
                                confirmVanillaEntry(arg0, curJar, curStr)
                            if (ok) markVanillaJarUsed(jarRef)
                            return ok
                        }

                        fun isVanillaSourceRead(
                            expr: Expression?,
                            curJar: Map<String, ModDevJarRef> = jarVars,
                            curEntry: Set<String> = entryVars,
                            curStream: Set<String> = streamVars,
                            curStr: Map<String, List<String>> = strVars
                        ): Boolean {
                            val unwrapped = expr?.unwrapExpr() ?: return false
                            if (unwrapped is ObjectCreationExpr && unwrapped.type.nameAsString == "String" && unwrapped.arguments.size in 1..2) {
                                val bytesCall = unwrapped.getArgument(0).unwrapExpr() as? MethodCallExpr ?: return false
                                if (bytesCall.nameAsString == "readAllBytes" && bytesCall.arguments.isEmpty() &&
                                    isVanillaStreamExpr(bytesCall.scope.orElse(null), curJar, curEntry, curStream, curStr)) {
                                    return true
                                }
                            }
                            if (unwrapped is MethodCallExpr) {
                                val scopeStr = unwrapped.scope.orElse(null)?.toString()
                                if ((scopeStr == "IOUtils" || scopeStr == "org.apache.commons.io.IOUtils") &&
                                    unwrapped.nameAsString == "toString" && unwrapped.arguments.size in 1..2 &&
                                    isVanillaStreamExpr(unwrapped.getArgument(0), curJar, curEntry, curStream, curStr)) {
                                    return true
                                }
                                if (unwrapped.nameAsString == "collect" && unwrapped.arguments.size == 1) {
                                    val linesCall = unwrapped.scope.orElse(null)?.unwrapExpr() as? MethodCallExpr
                                    val readerExpr = linesCall?.takeIf { it.nameAsString == "lines" && it.arguments.isEmpty() }
                                        ?.scope?.orElse(null)?.unwrapExpr() as? ObjectCreationExpr
                                    val isrExpr = readerExpr?.takeIf { it.type.nameAsString == "BufferedReader" && it.arguments.size == 1 }
                                        ?.getArgument(0)?.unwrapExpr() as? ObjectCreationExpr
                                    if (isrExpr != null && isrExpr.type.nameAsString == "InputStreamReader" &&
                                        isrExpr.arguments.size in 1..2 &&
                                        isVanillaStreamExpr(isrExpr.getArgument(0), curJar, curEntry, curStream, curStr)) {
                                        return true
                                    }
                                }
                            }
                            return false
                        }

                        fun scanExpression(node: Node) {
                            for (call in node.findAll(MethodCallExpr::class.java)) {
                                confirmVanillaEntry(call)
                                if (call.nameAsString == "assertContains" && call.arguments.size == 2) {
                                    val replacement = gameRegistration(call, locals, root, parser, inputs, updates) ?: continue
                                    edit(call, replacement, "Check the converted GameTest environments and exact test registrations")
                                    continue
                                }
                                if (call.nameAsString == "assertTrue" && call.arguments.isNotEmpty()) {
                                    val arg0 = call.getArgument(0) as? MethodCallExpr ?: continue
                                    val regexPair = regexProbe(arg0, fields, unit)
                                    if (regexPair != null) {
                                        val (varName, lit) = regexPair
                                        if (varName !in reassigned) {
                                            tryEditLiteral(lit, srcVars[varName].orEmpty(), true)
                                        }
                                        continue
                                    }
                                    continue
                                }
                                if (call.nameAsString == "contains" && call.arguments.size == 1 && isInsidePositiveAssertTrue(call)) {
                                    val scopeExpr = call.scope.orElse(null) ?: continue
                                    if (scopeExpr is NameExpr && scopeExpr.nameAsString in reassigned) continue
                                    val arg0 = call.getArgument(0)
                                    if (isVanillaSourceExpr(scopeExpr) && isStringLikeExpr(arg0)) {
                                        val callSpan = rawSlice(call) ?: continue
                                        val scopeRaw = rawSlice(scopeExpr)?.third ?: continue
                                        val arg0Raw = rawSlice(arg0)?.third ?: continue
                                        val line = call.range.orElse(null)?.begin?.line ?: continue
                                        editRaw(
                                            callSpan.first,
                                            callSpan.second,
                                            line,
                                            "(modporterIndexOfVanillaSnippet($scopeRaw, $arg0Raw, 0) >= 0)",
                                            "Check vanilla source snippet with alpha-equivalent local identifiers"
                                        )
                                        vanillaHelperNeeded = true
                                        continue
                                    }
                                    val lit = arg0 as? StringLiteralExpr ?: continue
                                    tryEditLiteral(lit, resolvePaths(scopeExpr), false)
                                    continue
                                }
                                if ((call.nameAsString == "indexOf" || call.nameAsString == "lastIndexOf") && call.arguments.size in 1..2) {
                                    val scopeExpr = call.scope.orElse(null) ?: continue
                                    if (scopeExpr is NameExpr && scopeExpr.nameAsString in reassigned) continue
                                    if (isNegativeProbe(call)) continue
                                    val arg0 = call.getArgument(0)
                                    if (call.nameAsString == "indexOf" && isVanillaSourceExpr(scopeExpr) && isStringLikeExpr(arg0)) {
                                        val callSpan = rawSlice(call) ?: continue
                                        val scopeRaw = rawSlice(scopeExpr)?.third ?: continue
                                        val arg0Raw = rawSlice(arg0)?.third ?: continue
                                        val fromRaw = if (call.arguments.size == 2) {
                                            rawSlice(call.getArgument(1))?.third ?: continue
                                        } else "0"
                                        val line = call.range.orElse(null)?.begin?.line ?: continue
                                        editRaw(
                                            callSpan.first,
                                            callSpan.second,
                                            line,
                                            "modporterIndexOfVanillaSnippet($scopeRaw, $arg0Raw, $fromRaw)",
                                            "Locate vanilla source snippet with alpha-equivalent local identifiers"
                                        )
                                        vanillaHelperNeeded = true
                                        continue
                                    }
                                    val lit = arg0 as? StringLiteralExpr ?: continue
                                    tryEditLiteral(lit, resolvePaths(scopeExpr), false)
                                    continue
                                }
                                val decl = methodsBySig[call.nameAsString to call.arguments.size]
                                    ?: methodsBySig.entries.singleOrNull { (k, m) ->
                                        k.first == call.nameAsString && m.parameters.lastOrNull()?.isVarArgs == true &&
                                            call.arguments.size >= m.parameters.size - 1
                                    }?.value
                                if (decl != null && !decl.getAnnotationByName("Test").isPresent && !call.scope.isPresent) {
                                    if (isOrderedAssertionHelper(decl) && call.arguments.size >= 2) {
                                        val arg0 = call.getArgument(0)
                                        if (arg0 is NameExpr && arg0.nameAsString in reassigned) continue
                                        val resolved = resolvePaths(arg0)
                                        if (resolved.isNotEmpty() && !isInsideAssertFalse(call)) {
                                            for (i in 1 until call.arguments.size) {
                                                val arg = call.getArgument(i)
                                                when (arg) {
                                                    is StringLiteralExpr -> tryEditLiteral(arg, resolved, false)
                                                    is ArrayCreationExpr -> arg.initializer.ifPresent { init ->
                                                        init.values.filterIsInstance<StringLiteralExpr>()
                                                            .forEach { tryEditLiteral(it, resolved, false) }
                                                    }
                                                }
                                            }
                                        }
                                    } else if (isSectionHelper(decl) && call.arguments.size == 3) {
                                        val arg0 = call.getArgument(0)
                                        if (arg0 is NameExpr && arg0.nameAsString in reassigned) continue
                                        val resolved = resolvePaths(arg0)
                                        if (resolved.isNotEmpty() && !isInsideAssertFalse(call)) {
                                            (call.getArgument(1) as? StringLiteralExpr)?.let { tryEditLiteral(it, resolved, false) }
                                            (call.getArgument(2) as? StringLiteralExpr)?.let { tryEditLiteral(it, resolved, false) }
                                        }
                                    }
                                }
                            }
                        }

                        fun trackVarDecl(
                            v: VariableDeclarator,
                            curSrc: MutableMap<String, List<Path>>,
                            curStr: MutableMap<String, List<String>>,
                            curPath: MutableMap<String, List<String>>,
                            curLit: MutableMap<String, StringLiteralExpr>,
                            curJar: MutableMap<String, ModDevJarRef>,
                            curEntry: MutableSet<String>,
                            curStream: MutableSet<String>,
                            curVanilla: MutableSet<String>
                        ) {
                            val vName = v.nameAsString
                            if (vName in reassigned) return
                            val init = v.initializer.orElse(null) ?: return
                            directPathLiteral(init)?.let { curLit[vName] = it }
                            val jarRef = resolveModDevJarRef(init, curStr, curPath, fields, curLit)
                            if (jarRef != null) {
                                curJar[vName] = jarRef
                                return
                            }
                            if (confirmVanillaEntry(init, curJar, curStr)) {
                                curEntry += vName
                                return
                            }
                            if (isVanillaStreamExpr(init, curJar, curEntry, curStream, curStr)) {
                                curStream += vName
                                return
                            }
                            if (isVanillaSourceRead(init, curJar, curEntry, curStream, curStr) || isVanillaSourceExpr(init, curVanilla)) {
                                curVanilla += vName
                                return
                            }
                            val resolved = resolveSourcePaths(init, curSrc, curStr, curPath, fields, methodsBySig, root, main, inputs, emptyMap())
                            if (resolved.isNotEmpty()) {
                                curSrc[vName] = resolved
                            } else {
                                val pathVals = evalPathStrings(init, curStr, curPath, fields, emptyMap())
                                if (pathVals.isNotEmpty()) {
                                    curPath[vName] = pathVals
                                } else {
                                    val strVals = evalStringList(init, curStr, fields, emptyMap())
                                    if (strVals.isNotEmpty()) curStr[vName] = strVals
                                }
                            }
                        }

                        when (stmt) {
                            is BlockStmt -> {
                                val curSrc = srcVars.toMutableMap()
                                val curStr = strVars.toMutableMap()
                                val curPath = pathVars.toMutableMap()
                                val curLit = litVars.toMutableMap()
                                val curJar = jarVars.toMutableMap()
                                val curEntry = entryVars.toMutableSet()
                                val curStream = streamVars.toMutableSet()
                                val curVanilla = vanillaVars.toMutableSet()
                                for (child in stmt.statements) {
                                    visitStatement(child, curSrc, curStr, curPath, curLit, curJar, curEntry, curStream, curVanilla)
                                    for (v in child.findAll(VariableDeclarator::class.java)) {
                                        if (v.ancestorStatement() !== child) continue
                                        trackVarDecl(v, curSrc, curStr, curPath, curLit, curJar, curEntry, curStream, curVanilla)
                                    }
                                }
                            }
                            is TryStmt -> {
                                val curSrc = srcVars.toMutableMap()
                                val curStr = strVars.toMutableMap()
                                val curPath = pathVars.toMutableMap()
                                val curLit = litVars.toMutableMap()
                                val curJar = jarVars.toMutableMap()
                                val curEntry = entryVars.toMutableSet()
                                val curStream = streamVars.toMutableSet()
                                val curVanilla = vanillaVars.toMutableSet()
                                for (res in stmt.resources) {
                                    scanExpression(res)
                                    for (v in res.findAll(VariableDeclarator::class.java)) {
                                        val vde = v.parentNode.orElse(null)
                                        if (vde === res || vde?.parentNode?.orElse(null) === stmt) {
                                            trackVarDecl(v, curSrc, curStr, curPath, curLit, curJar, curEntry, curStream, curVanilla)
                                        }
                                    }
                                }
                                visitStatement(stmt.tryBlock, curSrc, curStr, curPath, curLit, curJar, curEntry, curStream, curVanilla)
                                stmt.catchClauses.forEach { visitStatement(it.body, srcVars, strVars, pathVars, litVars, jarVars, entryVars, streamVars, vanillaVars) }
                                stmt.finallyBlock.ifPresent { visitStatement(it, srcVars, strVars, pathVars, litVars, jarVars, entryVars, streamVars, vanillaVars) }
                            }
                            is ForEachStmt -> {
                                scanExpression(stmt.iterable)
                                val values = evalStringList(stmt.iterable, strVars, fields, emptyMap())
                                val nextStr = if (values.isNotEmpty()) {
                                    strVars + (stmt.variableDeclarator.nameAsString to values)
                                } else {
                                    strVars
                                }
                                visitStatement(stmt.body, srcVars, nextStr, pathVars, litVars, jarVars, entryVars, streamVars, vanillaVars)
                            }
                            else -> {
                                val directChildStmts = stmt.childNodes.filterIsInstance<Statement>()
                                if (directChildStmts.isEmpty()) {
                                    scanExpression(stmt)
                                } else {
                                    stmt.childNodes.forEach { child ->
                                        when (child) {
                                            is Statement -> visitStatement(child, srcVars, strVars, pathVars, litVars, jarVars, entryVars, streamVars, vanillaVars)
                                            else -> scanExpression(child)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    method.body.ifPresent { body ->
                        visitStatement(body, emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptySet(), emptySet(), emptySet())
                    }
                }
                if (vanillaHelperNeeded && "modporterIndexOfVanillaSnippet" !in text) {
                    classAppends += vanillaSnippetHelper
                }
                val clsEnd = cls.end.orElse(null)
                if (classAppends.isNotEmpty() && clsEnd != null) {
                    val offset = offsets[clsEnd.line - 1] + clsEnd.column - 1
                    if (offset in text.indices && text[offset] == '}' && offset !in replacements) {
                        replacements[offset] = offset to classAppends.joinToString("")
                    }
                }
            }

            if (replacements.isNotEmpty()) {
                val out = StringBuilder(text)
                replacements.entries.reversed().forEach { (start, edit) -> out.replace(start, edit.first, edit.second) }
                updates[test] = out.toString()
            }
        }
    }

    private fun Node.ancestorStatement(): Statement? =
        generateSequence(parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .filterIsInstance<Statement>()
            .firstOrNull()

    private fun isInsideAssertFalse(node: Node): Boolean =
        generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .any { it is MethodCallExpr && it.nameAsString == "assertFalse" }

    private fun isInsidePositiveAssertTrue(node: MethodCallExpr): Boolean {
        if (isInsideAssertFalse(node)) return false
        var child: Node = node
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is UnaryExpr && cur.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) return false
            if (cur is MethodCallExpr) {
                return cur.nameAsString == "assertTrue" && cur.arguments.isNotEmpty() && cur.getArgument(0) === child
            }
            if (cur is Statement) return false
            child = cur
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isNegativeProbe(call: MethodCallExpr): Boolean {
        if (isInsideAssertFalse(call)) return true
        val parent = call.parentNode.orElse(null)
        if (parent is MethodCallExpr && parent.nameAsString == "assertEquals" && parent.arguments.size == 2) {
            val other = when {
                parent.getArgument(0) === call -> parent.getArgument(1)
                parent.getArgument(1) === call -> parent.getArgument(0)
                else -> null
            }
            val otherInt = when (other) {
                is IntegerLiteralExpr -> other.value.toIntOrNull()
                is UnaryExpr -> if (other.operator == UnaryExpr.Operator.MINUS) {
                    (other.expression as? IntegerLiteralExpr)?.value?.toIntOrNull()?.let { -it }
                } else null
                else -> null
            }
            if (otherInt == -1) return true
        }
        val bin = parent as? BinaryExpr ?: return false
        val op = bin.operator
        val other = if (bin.left === call) bin.right else bin.left
        val num = when (other) {
            is IntegerLiteralExpr -> other.value.toIntOrNull()
            is UnaryExpr -> if (other.operator == UnaryExpr.Operator.MINUS) {
                (other.expression as? IntegerLiteralExpr)?.value?.toIntOrNull()?.let { -it }
            } else null
            else -> null
        } ?: return false
        return when {
            bin.left === call ->
                (op == BinaryExpr.Operator.EQUALS && num == -1) ||
                    (op == BinaryExpr.Operator.LESS && num == 0) ||
                    (op == BinaryExpr.Operator.LESS_EQUALS && num == -1)
            else ->
                (op == BinaryExpr.Operator.EQUALS && num == -1) ||
                    (op == BinaryExpr.Operator.GREATER && num == 0) ||
                    (op == BinaryExpr.Operator.GREATER_EQUALS && num == -1)
        }
    }

    private fun isOrderedAssertionHelper(decl: MethodDeclaration): Boolean {
        if (decl.parameters.size != 2) return false
        if (decl.getParameter(0).typeAsString != "String") return false
        val p1 = decl.getParameter(1)
        if (!p1.isVarArgs && p1.typeAsString != "String[]") return false
        val body = decl.body.orElse(null) ?: return false
        val p0Name = decl.getParameter(0).nameAsString
        val hasIndexOf = body.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "indexOf" && (it.scope.orElse(null) as? NameExpr)?.nameAsString == p0Name
        }
        val hasAssertTrue = body.findAll(MethodCallExpr::class.java).any { it.nameAsString == "assertTrue" }
        return hasIndexOf && hasAssertTrue
    }

    private fun isSectionHelper(decl: MethodDeclaration): Boolean {
        if (decl.parameters.size != 3) return false
        if (decl.parameters.any { it.typeAsString != "String" }) return false
        val body = decl.body.orElse(null) ?: return false
        val p0Name = decl.getParameter(0).nameAsString
        val p1Name = decl.getParameter(1).nameAsString
        val p2Name = decl.getParameter(2).nameAsString
        val calls = body.findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString == "indexOf" && (it.scope.orElse(null) as? NameExpr)?.nameAsString == p0Name }
        return calls.any { it.arguments.isNotEmpty() && it.getArgument(0).toString() == p1Name } &&
            calls.any { it.arguments.isNotEmpty() && it.getArgument(0).toString() == p2Name }
    }

    private fun isReadHelper(decl: MethodDeclaration): Expression? {
        if (decl.typeAsString != "String" || decl.parameters.size !in 0..1) return null
        if (decl.parameters.size == 1 && decl.getParameter(0).typeAsString != "String") return null
        val body = decl.body.orElse(null) ?: return null
        val ret = body.findAll(ReturnStmt::class.java).singleOrNull()?.expression?.orElse(null) ?: return null
        return extractFilesReadStringPathExpr(ret)
    }

    private fun extractFilesReadStringPathExpr(expr: Expression): Expression? {
        val call = expr as? MethodCallExpr ?: return null
        if (call.nameAsString != "readString" || call.arguments.size !in 1..2) return null
        val scopeStr = call.scope.orElse(null)?.toString() ?: return null
        if (scopeStr != "Files" && scopeStr != "java.nio.file.Files") return null
        return call.getArgument(0)
    }

    private fun resolveSourcePaths(
        expr: Expression?,
        srcVars: Map<String, List<Path>>,
        strVars: Map<String, List<String>>,
        pathVars: Map<String, List<String>>,
        fields: List<VariableDeclarator>,
        methodsBySig: Map<Pair<String, Int>, MethodDeclaration>,
        root: Path,
        main: Path,
        inputs: Map<Path, Pair<String, CompilationUnit>>,
        paramSubst: Map<String, List<String>>
    ): List<Path> {
        if (expr == null) return emptyList()
        val unwrapped = if (expr is ArrayAccessExpr) expr.name else expr
        if (unwrapped is NameExpr) {
            return srcVars[unwrapped.nameAsString].orEmpty()
        }
        if (unwrapped is MethodCallExpr) {
            // Derived slice helpers: str.substring(...), str.split(...)
            if (unwrapped.nameAsString in setOf("substring", "split", "trim", "strip")) {
                return resolveSourcePaths(
                    unwrapped.scope.orElse(null), srcVars, strVars, pathVars, fields, methodsBySig, root, main, inputs, paramSubst
                )
            }
            // Binary slice section(src, ...)
            if (!unwrapped.scope.isPresent) {
                val decl = methodsBySig[unwrapped.nameAsString to unwrapped.arguments.size]
                if (decl != null && isSectionHelper(decl)) {
                    return resolveSourcePaths(
                        unwrapped.getArgument(0), srcVars, strVars, pathVars, fields, methodsBySig, root, main, inputs, paramSubst
                    )
                }
                // Test-class file reader helper (0-arg or 1-arg)
                if (decl != null) {
                    val pathExpr = isReadHelper(decl)
                    if (pathExpr != null) {
                        val subst = if (decl.parameters.size == 1) {
                            val vals = evalStringList(unwrapped.getArgument(0), strVars, fields, paramSubst)
                            if (vals.isEmpty()) return emptyList()
                            mapOf(decl.getParameter(0).nameAsString to vals)
                        } else emptyMap()
                        return resolvePathExprToMainFiles(pathExpr, strVars, pathVars, fields, root, main, inputs, subst)
                    }
                }
            }
            // Files.readString(pathExpr [, charset])
            val readPathExpr = extractFilesReadStringPathExpr(unwrapped)
            if (readPathExpr != null) {
                return resolvePathExprToMainFiles(readPathExpr, strVars, pathVars, fields, root, main, inputs, paramSubst)
            }
            // Legacy external helpers readSource / readJava / read
            if (unwrapped.nameAsString in setOf("readSource", "readJava", "read") && unwrapped.arguments.size == 1) {
                val arg = unwrapped.getArgument(0)
                val candidates = if (arg is NameExpr) {
                    val fieldInit = finalFieldInitializer(arg.nameAsString, fields)
                    if (fieldInit != null) {
                        evalPathStrings(fieldInit, strVars, pathVars, fields, paramSubst)
                    } else {
                        evalStringList(arg, strVars, fields, paramSubst)
                    }
                } else {
                    evalStringList(arg, strVars, fields, paramSubst)
                }
                return mapRelPathsToMainFiles(candidates, root, main, inputs)
            }
        }
        return emptyList()
    }

    private fun resolvePathExprToMainFiles(
        pathExpr: Expression,
        strVars: Map<String, List<String>>,
        pathVars: Map<String, List<String>>,
        fields: List<VariableDeclarator>,
        root: Path,
        main: Path,
        inputs: Map<Path, Pair<String, CompilationUnit>>,
        paramSubst: Map<String, List<String>>
    ): List<Path> = mapRelPathsToMainFiles(evalPathStrings(pathExpr, strVars, pathVars, fields, paramSubst), root, main, inputs)

    private fun mapRelPathsToMainFiles(
        relPaths: List<String>,
        root: Path,
        main: Path,
        inputs: Map<Path, Pair<String, CompilationUnit>>
    ): List<Path> {
        if (relPaths.isEmpty()) return emptyList()
        val out = linkedSetOf<Path>()
        for (raw in relPaths) {
            val norm = raw.replace('\\', '/').trimStart('/')
            if (!norm.endsWith(".java") || !norm.matches(Regex("""[\w/$]+\.java"""))) return emptyList()
            val resolved = if (norm.startsWith("src/main/java/")) {
                root.resolve(norm).normalize()
            } else {
                inputs.keys.singleOrNull { it.startsWith(main) && it.endsWith(norm) } ?: return emptyList()
            }
            if (!resolved.startsWith(main) || resolved !in inputs) return emptyList()
            out.add(resolved)
        }
        return out.toList()
    }

    private fun finalFieldInitializer(name: String, fields: List<VariableDeclarator>): Expression? =
        fields.singleOrNull {
            it.nameAsString == name && it.parentNode.orElse(null).let { f -> f is FieldDeclaration && f.isFinal }
        }?.initializer?.orElse(null)

    private fun evalPathStrings(
        expr: Expression,
        strVars: Map<String, List<String>>,
        pathVars: Map<String, List<String>>,
        fields: List<VariableDeclarator>,
        paramSubst: Map<String, List<String>>
    ): List<String> {
        if (expr is NameExpr) {
            pathVars[expr.nameAsString]?.let { return it }
            val fieldInit = finalFieldInitializer(expr.nameAsString, fields) ?: return emptyList()
            return evalPathStrings(fieldInit, strVars, pathVars, fields, paramSubst)
        }
        if (expr !is MethodCallExpr) return emptyList()
        val scopeStr = expr.scope.orElse(null)?.toString()
        if ((scopeStr == "Path" || scopeStr == "Paths" || scopeStr == "java.nio.file.Path" || scopeStr == "java.nio.file.Paths") &&
            expr.nameAsString in setOf("of", "get") && expr.arguments.isNotEmpty()) {
            val argLists = expr.arguments.map { evalStringList(it, strVars, fields, paramSubst) }
            if (argLists.any { it.isEmpty() }) return emptyList()
            return combinePathParts(argLists)
        }
        if (expr.nameAsString == "toAbsolutePath" && expr.arguments.isEmpty()) {
            val sc = expr.scope.orElse(null) ?: return emptyList()
            return evalPathStrings(sc, strVars, pathVars, fields, paramSubst)
        }
        if (expr.nameAsString == "resolve" && expr.arguments.size == 1) {
            val sc = expr.scope.orElse(null) ?: return emptyList()
            val baseList = evalPathStrings(sc, strVars, pathVars, fields, paramSubst)
            if (baseList.isEmpty()) return emptyList()
            val argList = evalStringList(expr.getArgument(0), strVars, fields, paramSubst)
            if (argList.isEmpty()) return emptyList()
            return combinePathParts(listOf(baseList, argList))
        }
        return emptyList()
    }

    private fun combinePathParts(parts: List<List<String>>): List<String> {
        var acc = listOf("")
        for (part in parts) {
            val next = mutableListOf<String>()
            for (prefix in acc) for (seg in part) {
                val p = prefix.trimEnd('/')
                val s = seg.trimStart('/')
                next += when {
                    p.isEmpty() -> s
                    s.isEmpty() -> p
                    else -> "$p/$s"
                }
            }
            acc = next
            if (acc.size > 64) return emptyList()
        }
        return acc
    }

    private fun evalStringList(
        expr: Expression,
        strVars: Map<String, List<String>>,
        fields: List<VariableDeclarator>,
        paramSubst: Map<String, List<String>>
    ): List<String> = when (expr) {
        is StringLiteralExpr -> listOf(expr.asString())
        is EnclosedExpr -> evalStringList(expr.inner, strVars, fields, paramSubst)
        is NameExpr -> {
            paramSubst[expr.nameAsString]
                ?: strVars[expr.nameAsString]
                ?: finalFieldInitializer(expr.nameAsString, fields)?.let { evalStringList(it, strVars, fields, paramSubst) }
                ?: emptyList()
        }
        is BinaryExpr -> if (expr.operator == BinaryExpr.Operator.PLUS) {
            val l = evalStringList(expr.left, strVars, fields, paramSubst)
            val r = evalStringList(expr.right, strVars, fields, paramSubst)
            if (l.isEmpty() || r.isEmpty() || l.size * r.size > 64) emptyList()
            else l.flatMap { lv -> r.map { rv -> lv + rv } }
        } else emptyList()
        is ArrayCreationExpr -> {
            val init = expr.initializer.orElse(null)
            if (init != null && init.values.all { it is StringLiteralExpr }) {
                init.values.map { (it as StringLiteralExpr).asString() }
            } else emptyList()
        }
        is ArrayInitializerExpr -> {
            if (expr.values.all { it is StringLiteralExpr }) expr.values.map { (it as StringLiteralExpr).asString() }
            else emptyList()
        }
        is MethodCallExpr -> {
            val scopeStr = expr.scope.orElse(null)?.toString()
            if (expr.nameAsString == "of" && (scopeStr == "List" || scopeStr == "java.util.List" || scopeStr == "Set" || scopeStr == "java.util.Set") &&
                expr.arguments.isNotEmpty() && expr.arguments.all { it is StringLiteralExpr }) {
                expr.arguments.map { (it as StringLiteralExpr).asString() }
            } else emptyList()
        }
        else -> emptyList()
    }

    /** A source test for @GameTest attributes now reads the registrar. Derive the timeout, batch,
     * structure and method from the original annotation, and bind the environment variable by id. */
    private fun gameRegistration(assertion: MethodCallExpr, locals: List<VariableDeclarator>, root: Path,
                                 parser: JavaParser, inputs: Map<Path, Pair<String, CompilationUnit>>,
                                 updates: Map<Path, String>): String? {
        val expected = (assertion.getArgument(1) as? StringLiteralExpr)?.asString() ?: return null
        if (!expected.startsWith("timeoutTicks = ") && !expected.startsWith("batch = ")) return null
        val variable = assertion.getArgument(0) as? NameExpr ?: return null
        val reader = locals.singleOrNull { it.nameAsString == variable.nameAsString }?.initializer?.orElse(null) as? MethodCallExpr ?: return null
        if (reader.nameAsString != "read" || reader.arguments.size != 1 || reader.scope.isPresent ||
            assertion.scope.isPresent || assertion.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt) return null
        val subject = subjectFromRead(reader.getArgument(0)) ?: return null
        if (!subject.startsWith("src/main/java/")) return null
        val before = inputs[root.resolve(subject)]?.first ?: return null
        if (expected !in before || "import net.minecraft.gametest.framework.GameTest;" !in before) return null
        val unit = parser.parse(before).result.orElse(null) ?: return null
        val registrar = updates.keys.singleOrNull { it.startsWith(root.resolve("src/main/java/com/modporter/generated")) &&
            it.endsWith("v2612/gametest/LegacyGameTests.java") } ?: return null
        val target = updates.getValue(registrar)
        val id = Neo2612ModMetadata.modIdOrNull(root) ?: return null
        val read = reader.clone().setArgument(0, StringLiteralExpr(root.relativize(registrar).toString().replace('\\', '/')))
        val checks = linkedSetOf<String>()
        for (annotation in unit.findAll(NormalAnnotationExpr::class.java)) {
            if (annotation.nameAsString != "GameTest" || annotation.pairs.none { it.toString() == expected }) continue
            val method = annotation.parentNode.orElse(null) as? MethodDeclaration ?: return null
            val fields = (method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)?.fields ?: return null
            fun constant(name: String): Expression? {
                val value = annotation.pairs.singleOrNull { it.nameAsString == name }?.value ?: return null
                if (value !is NameExpr) return value
                return fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }
                    .singleOrNull { it.nameAsString == value.nameAsString }?.initializer?.orElse(null)
            }
            val template = (constant("template") as? StringLiteralExpr)?.asString() ?: return null
            val batch = (constant("batch") as? StringLiteralExpr)?.asString() ?: return null
            val ticks = (constant("timeoutTicks") as? IntegerLiteralExpr)?.value?.replace("_", "")?.toIntOrNull() ?: return null
            val registration = "event.registerEnvironment(net.minecraft.resources.Identifier.parse(\"$id:$batch\"));"
            val binding = Regex("""\b(batch\d+) =\s+""" + Regex.escape(registration)).findAll(target).singleOrNull() ?: return null
            val environment = binding.groupValues[1]
            val row = "test(event, \"$id:${method.nameAsString}\", $environment, \"$id:$template\", $ticks,"
            if (row !in SourceMask.mask(target, literals = false)) return null
            checks += binding.value.replace("\r\n", "\n")
            checks += row
        }
        if (checks.isEmpty()) return null
        return checks.joinToString(";\n        ") { "assertContains($read, ${StringLiteralExpr().setString(it)})" }
    }

    /** Keep the test's independent expected IDs, counts and models. Decode the actual
     * range dispatch into the predicate shape its existing loop consumes. */
    private fun itemDefinitionReader(method: MethodDeclaration, locals: List<VariableDeclarator>,
                                     fields: List<VariableDeclarator>): MethodCallExpr? {
        val body = method.toString()
        if (".get(\"custom_model_data\").getAsInt()" !in body || "\"predicate\"" !in body ||
            "\"model\"" !in body || "\"overrides\"" !in body) return null
        val array = method.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "array" && it.arguments.size == 3 && it.getArgument(1).toString() == "\"overrides\""
        } ?: return null
        val variable = array.getArgument(0) as? NameExpr ?: return null
        if (method.findAll(NameExpr::class.java).count { it.nameAsString == variable.nameAsString } != 1) return null
        val read = locals.singleOrNull { it.nameAsString == variable.nameAsString && it.typeAsString == "JsonObject" }
            ?.initializer?.orElse(null) as? MethodCallExpr ?: return null
        if (read.nameAsString != "readObject" || read.scope.isPresent || read.arguments.size != 1) return null
        val resolve = read.getArgument(0) as? MethodCallExpr ?: return null
        if (resolve.nameAsString != "resolve" || resolve.arguments.size != 1) return null
        val directory = resolve.scope.orElse(null) as? NameExpr ?: return null
        val path = fields.singleOrNull { it.nameAsString == directory.nameAsString && it.typeAsString == "Path" }
            ?.initializer?.orElse(null)?.toString() ?: return null
        if (!path.endsWith(".resolve(\"models\").resolve(\"item\")") || ".resolve(\"assets\")" !in path) return null
        return read
    }

    private fun Expression.unwrapExpr(): Expression = when (this) {
        is EnclosedExpr -> inner.unwrapExpr()
        is CastExpr -> expression.unwrapExpr()
        else -> this
    }

    private fun directPathLiteral(expr: Expression?): StringLiteralExpr? {
        val unwrapped = expr?.unwrapExpr() ?: return null
        return when (unwrapped) {
            is StringLiteralExpr -> unwrapped
            is ObjectCreationExpr -> if (unwrapped.type.nameAsString == "File" && unwrapped.arguments.size == 1) {
                directPathLiteral(unwrapped.getArgument(0))
            } else null
            is MethodCallExpr -> when {
                unwrapped.nameAsString == "toFile" && unwrapped.arguments.isEmpty() ->
                    directPathLiteral(unwrapped.scope.orElse(null))
                unwrapped.nameAsString in setOf("of", "get") &&
                    unwrapped.scope.orElse(null)?.toString() in setOf("Path", "Paths", "java.nio.file.Path", "java.nio.file.Paths") &&
                    unwrapped.arguments.size == 1 -> directPathLiteral(unwrapped.getArgument(0))
                unwrapped.nameAsString == "resolve" && unwrapped.arguments.size == 1 ->
                    directPathLiteral(unwrapped.getArgument(0))
                else -> null
            }
            else -> null
        }
    }

    private fun modDevJarRefForLiteral(lit: StringLiteralExpr?): ModDevJarRef? = when {
        lit == null -> null
        modDevNeoForgeSourcesJar.matches(lit.asString().replace('\\', '/')) -> ModDevJarRef(lit, fullPathLiteral = true)
        modDevJarFileNameOnly.matches(lit.asString()) -> ModDevJarRef(lit, fullPathLiteral = false)
        else -> null
    }

    private fun resolveModDevJarRef(
        init: Expression,
        strVars: Map<String, List<String>>,
        pathVars: Map<String, List<String>>,
        fields: List<VariableDeclarator>,
        litVars: Map<String, StringLiteralExpr>
    ): ModDevJarRef? {
        val creation = init.unwrapExpr() as? ObjectCreationExpr ?: return null
        if (creation.type.nameAsString !in setOf("ZipFile", "JarFile") || creation.arguments.size !in 1..2) return null
        val arg0 = creation.getArgument(0).unwrapExpr()
        val rawPathExpr = when {
            arg0 is MethodCallExpr && arg0.nameAsString == "toFile" && arg0.arguments.isEmpty() ->
                arg0.scope.orElse(null)?.unwrapExpr() ?: return null
            arg0 is ObjectCreationExpr && arg0.type.nameAsString == "File" && arg0.arguments.size == 1 ->
                arg0.getArgument(0).unwrapExpr()
            else -> arg0
        }
        val candidates = evalPathStrings(rawPathExpr, strVars, pathVars, fields, emptyMap())
            .ifEmpty { evalStringList(rawPathExpr, strVars, fields, emptyMap()) }
        if (candidates.isEmpty() || candidates.any { !modDevNeoForgeSourcesJar.matches(it.replace('\\', '/')) }) {
            return null
        }
        if (rawPathExpr is StringLiteralExpr && modDevNeoForgeSourcesJar.matches(rawPathExpr.asString().replace('\\', '/'))) {
            return ModDevJarRef(rawPathExpr, fullPathLiteral = true)
        }
        if (rawPathExpr is MethodCallExpr && rawPathExpr.nameAsString == "resolve" && rawPathExpr.arguments.size == 1) {
            val arg = rawPathExpr.getArgument(0).unwrapExpr()
            val lit = (arg as? StringLiteralExpr) ?: (arg as? NameExpr)?.let {
                litVars[it.nameAsString] ?: finalFieldInitializer(it.nameAsString, fields)?.let(::directPathLiteral)
            }
            return modDevJarRefForLiteral(lit)
        }
        if (rawPathExpr is MethodCallExpr && rawPathExpr.nameAsString in setOf("of", "get") &&
            rawPathExpr.scope.orElse(null)?.toString() in setOf("Path", "Paths", "java.nio.file.Path", "java.nio.file.Paths") &&
            rawPathExpr.arguments.isNotEmpty()
        ) {
            val last = rawPathExpr.arguments.lastOrNull() as? StringLiteralExpr
            return modDevJarRefForLiteral(last)
        }
        if (rawPathExpr is NameExpr) {
            val lit = litVars[rawPathExpr.nameAsString]
                ?: finalFieldInitializer(rawPathExpr.nameAsString, fields)?.let(::directPathLiteral)
            return modDevJarRefForLiteral(lit)
        }
        return null
    }

    private val vanillaSnippetHelper = """
        |
        |    private static final java.util.Set<String> MODPORTER_JAVA_KEYWORDS = java.util.Set.of(
        |            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
        |            "class", "const", "continue", "default", "do", "double", "else", "enum",
        |            "extends", "false", "final", "finally", "float", "for", "goto", "if",
        |            "implements", "import", "instanceof", "int", "interface", "long", "native",
        |            "new", "null", "package", "private", "protected", "public", "record",
        |            "return", "short", "static", "strictfp", "super", "switch", "synchronized",
        |            "this", "throw", "throws", "transient", "true", "try", "var", "void",
        |            "volatile", "while", "yield"
        |    );
        |
        |    private static int modporterIndexOfVanillaSnippet(String source, String needle, int fromIndex) {
        |        if (source == null || needle == null || fromIndex < 0 || fromIndex > source.length()) {
        |            return -1;
        |        }
        |        int exact = source.indexOf(needle, fromIndex);
        |        if (exact >= 0) {
        |            return exact;
        |        }
        |        java.util.List<String> nTokens = new java.util.ArrayList<>();
        |        modporterLexVanillaTokens(needle, nTokens, null);
        |        if (nTokens.size() < 2) {
        |            return -1;
        |        }
        |        boolean hasIdent = false;
        |        for (String tok : nTokens) {
        |            if (Character.isJavaIdentifierStart(tok.charAt(0))) {
        |                hasIdent = true;
        |                break;
        |            }
        |        }
        |        if (!hasIdent) {
        |            return -1;
        |        }
        |        java.util.List<String> sTokens = new java.util.ArrayList<>();
        |        java.util.List<Integer> sStarts = new java.util.ArrayList<>();
        |        modporterLexVanillaTokens(source, sTokens, sStarts);
        |        int limit = sTokens.size() - nTokens.size();
        |        for (int i = 0; i <= limit; i++) {
        |            if (sStarts.get(i) < fromIndex) {
        |                continue;
        |            }
        |            java.util.Map<String, String> nToS = new java.util.HashMap<>();
        |            java.util.Map<String, String> sToN = new java.util.HashMap<>();
        |            boolean matched = true;
        |            for (int j = 0; j < nTokens.size(); j++) {
        |                String nt = nTokens.get(j);
        |                String st = sTokens.get(i + j);
        |                if (modporterIsLocalSlot(nTokens, j) && modporterIsLocalSlot(sTokens, i + j)) {
        |                    String mappedS = nToS.get(nt);
        |                    String mappedN = sToN.get(st);
        |                    if ((mappedS != null && !mappedS.equals(st)) || (mappedN != null && !mappedN.equals(nt))) {
        |                        matched = false;
        |                        break;
        |                    }
        |                    nToS.put(nt, st);
        |                    sToN.put(st, nt);
        |                } else if (!nt.equals(st)) {
        |                    matched = false;
        |                    break;
        |                }
        |            }
        |            if (matched) {
        |                return sStarts.get(i);
        |            }
        |        }
        |        return -1;
        |    }
        |
        |    private static boolean modporterIsLocalSlot(java.util.List<String> tokens, int index) {
        |        String tok = tokens.get(index);
        |        char first = tok.charAt(0);
        |        if (!Character.isJavaIdentifierStart(first) || !Character.isLowerCase(first) || MODPORTER_JAVA_KEYWORDS.contains(tok)) {
        |            return false;
        |        }
        |        if (index > 0) {
        |            String prev = tokens.get(index - 1);
        |            if (".".equals(prev) || "@".equals(prev) || (":".equals(prev) && index > 1 && ":".equals(tokens.get(index - 2)))) {
        |                return false;
        |            }
        |        }
        |        if (index + 1 < tokens.size() && "(".equals(tokens.get(index + 1))) {
        |            return false;
        |        }
        |        return true;
        |    }
        |
        |    private static void modporterLexVanillaTokens(String raw, java.util.List<String> tokens, java.util.List<Integer> starts) {
        |        int i = 0;
        |        int n = raw.length();
        |        while (i < n) {
        |            char ch = raw.charAt(i);
        |            if (Character.isWhitespace(ch)) {
        |                i++;
        |            } else if (ch == '/' && i + 1 < n && raw.charAt(i + 1) == '/') {
        |                i += 2;
        |                while (i < n && raw.charAt(i) != '\n') {
        |                    i++;
        |                }
        |            } else if (ch == '/' && i + 1 < n && raw.charAt(i + 1) == '*') {
        |                i += 2;
        |                while (i + 1 < n && !(raw.charAt(i) == '*' && raw.charAt(i + 1) == '/')) {
        |                    i++;
        |                }
        |                i = Math.min(i + 2, n);
        |            } else if (ch == '"' || ch == '\'') {
        |                int start = i;
        |                i++;
        |                while (i < n) {
        |                    char c = raw.charAt(i);
        |                    if (c == '\\') {
        |                        i = Math.min(i + 2, n);
        |                    } else if (c == ch) {
        |                        i++;
        |                        break;
        |                    } else {
        |                        i++;
        |                    }
        |                }
        |                tokens.add(raw.substring(start, i));
        |                if (starts != null) {
        |                    starts.add(start);
        |                }
        |            } else if (Character.isJavaIdentifierStart(ch)) {
        |                int start = i;
        |                i++;
        |                while (i < n && Character.isJavaIdentifierPart(raw.charAt(i))) {
        |                    i++;
        |                }
        |                tokens.add(raw.substring(start, i));
        |                if (starts != null) {
        |                    starts.add(start);
        |                }
        |            } else if (Character.isDigit(ch)) {
        |                int start = i;
        |                i++;
        |                while (i < n && (Character.isLetterOrDigit(raw.charAt(i)) || raw.charAt(i) == '_')) {
        |                    i++;
        |                }
        |                tokens.add(raw.substring(start, i));
        |                if (starts != null) {
        |                    starts.add(start);
        |                }
        |            } else {
        |                tokens.add(raw.substring(i, i + 1));
        |                if (starts != null) {
        |                    starts.add(i);
        |                }
        |                i++;
        |            }
        |        }
        |    }
        |
    """.trimMargin()

    private val modelReader = """
        |    private static JsonObject modporterReadModelWithOverrides(Path path) throws java.io.IOException {
        |        JsonObject base = readObject(path);
        |        Path namespace = path.getParent().getParent().getParent();
        |        String name = path.getFileName().toString().replaceFirst("\\.json$", "");
        |        String id = namespace.getFileName() + ":" + name;
        |        JsonObject model = readObject(namespace.resolve("items").resolve(path.getFileName())).getAsJsonObject("model");
        |        if (model.get("type").getAsString().equals(namespace.getFileName() + ":modporter_legacy_registered_item")) {
        |            if (!id.equals(model.get("item").getAsString())) throw new AssertionError("Wrong item for " + id);
        |            model = model.getAsJsonObject("model");
        |        }
        |        if (!"minecraft:range_dispatch".equals(model.get("type").getAsString())
        |                || !"minecraft:custom_model_data".equals(model.get("property").getAsString())
        |                || (model.has("index") && model.get("index").getAsBigDecimal().intValueExact() != 0)
        |                || (model.has("scale") && model.get("scale").getAsDouble() != 1.0)) {
        |            throw new AssertionError("Unexpected custom model selector for " + id);
        |        }
        |        JsonArray overrides = new JsonArray();
        |        Integer previous = null;
        |        for (com.google.gson.JsonElement element : model.getAsJsonArray("entries")) {
        |            JsonObject entry = element.getAsJsonObject();
        |            int threshold = entry.get("threshold").getAsBigDecimal().intValueExact();
        |            if (previous != null && previous >= threshold) throw new AssertionError("Unordered thresholds for " + id);
        |            previous = threshold;
        |            JsonObject leaf = entry.getAsJsonObject("model");
        |            if (!"minecraft:model".equals(leaf.get("type").getAsString())) throw new AssertionError("Wrong leaf for " + id);
        |            JsonObject predicate = new JsonObject();
        |            predicate.addProperty("custom_model_data", threshold);
        |            JsonObject row = new JsonObject();
        |            row.add("predicate", predicate);
        |            row.add("model", leaf.get("model"));
        |            overrides.add(row);
        |        }
        |        base.add("overrides", overrides);
        |        return base;
        |    }
        |
    """.trimMargin()

    private fun subjectFromRead(argument: Expression): String? =
        (argument as? StringLiteralExpr)?.asString()?.takeIf {
            it.endsWith(".java") && it.matches(Regex("""[\w/$]+\.java"""))
        }

    private fun regexProbe(check: MethodCallExpr, fields: List<VariableDeclarator>, unit: CompilationUnit): Pair<String, StringLiteralExpr>? {
        if (check.nameAsString != "find" || check.arguments.isNotEmpty()) return null
        val match = check.scope.orElse(null) as? MethodCallExpr ?: return null
        if (match.nameAsString != "matcher" || match.arguments.size != 1) return null
        val local = match.getArgument(0) as? NameExpr ?: return null
        val pattern = match.scope.orElse(null) as? NameExpr ?: return null
        if (unit.findAll(NameExpr::class.java).count { it.nameAsString == pattern.nameAsString } != 1) return null
        val compile = fields.singleOrNull { it.nameAsString == pattern.nameAsString }?.initializer?.orElse(null) as? MethodCallExpr ?: return null
        if (compile.scope.orElse(null).toString() != "Pattern" || compile.nameAsString != "compile" || compile.arguments.size != 1) return null
        return local.nameAsString to (compile.getArgument(0) as? StringLiteralExpr ?: return null)
    }

    private fun translate(
        value: String,
        before: String,
        after: String,
        pattern: Boolean,
        targetTokensProvider: (String) -> List<Tok>,
        maskedProvider: (String, Path?) -> String,
        sourceKey: Path
    ): String? {
        if (pattern) {
            if (value != """Sheets\.translucentCullBlockSheet\(\)""" ||
                "import net.minecraft.client.renderer.Sheets;" !in before ||
                "Sheets.translucentCullBlockSheet()" !in SourceMask.mask(before, literals = false)) return null
            val actual = bridge.find(SourceMask.mask(after, literals = false))?.value ?: return null
            return Regex.escape(actual)
        }
        val maskedBefore = SourceMask.mask(before, literals = false)
        val maskedAfter = maskedProvider(after, sourceKey)
        if (value.isBlank() || value !in maskedBefore) return null
        if (value in maskedAfter) return value

        // Preserve exact dedicated translations first.
        val exact = when {
            value == "LightTexture.FULL_BRIGHT" && "import net.minecraft.client.renderer.LightTexture;" in before ->
                "net.minecraft.util.LightCoordsUtil.FULL_BRIGHT"
            value.matches(Regex("""\w+\.renderItem\(.+\)""")) && "import net.minecraft.client.gui.GuiGraphics;" in before ->
                value.replaceFirst(".renderItem(", ".item(")
            value.matches(Regex("""\w+\.getLong\(\w+\)""")) && "import net.minecraft.nbt.CompoundTag;" in before ->
                value.dropLast(1).replace(".getLong(", ".getLongOr(") + ", 0L)"
            value.matches(Regex("""new CustomModelData\(\w+\.\w+\(\)\)""")) && "import net.minecraft.world.item.component.CustomModelData;" in before ->
                Neo2612ExactCustomModelData.construction(value.removePrefix("new CustomModelData(").dropLast(1))
            value.matches(Regex("""CycleButton\.builder\(\w+::\w+\)""")) && "import net.minecraft.client.gui.components.CycleButton;" in before -> {
                val chain = Regex(Regex.escape(value) + """(?:\s*\.\w+\([^()]*\))*?\s*\.withInitialValue\((\w+)\)""")
                val initial = chain.findAll(maskedBefore).singleOrNull()?.groupValues?.get(1) ?: return null
                value.dropLast(1) + ", $initial)"
            }
            else -> null
        }
        if (exact != null && exact in maskedAfter && value !in maskedAfter) return exact

        val rawTokens = lexJava(value)
        if (rawTokens.none { it.isIdent }) return null
        val targetTokens = targetTokensProvider(after)

        // Step A: exact token-sequence match modulo canonical whitespace/linebreaks.
        val exactPat = rawTokens.map { PatTok.Literal(it.text, it.isIdent) }
        findUniqueTokenSpan(exactPat, after, targetTokens)?.let { return it }

        // Step B: composable generic 1.21.1 -> 26.1.2 API-move rewrites, verified uniquely in after.
        val rewrittenPat = rewriteApiPattern(rawTokens, before, maskedAfter)
        if (rewrittenPat != exactPat) {
            findUniqueTokenSpan(rewrittenPat, after, targetTokens)?.let { return it }
        }
        return null
    }

    private fun lexJava(raw: String): List<Tok> {
        val out = mutableListOf<Tok>()
        var i = 0
        val n = raw.length
        while (i < n) {
            val ch = raw[i]
            when {
                ch.isWhitespace() -> i++
                ch == '/' && i + 1 < n && raw[i + 1] == '/' -> {
                    i += 2
                    while (i < n && raw[i] != '\n') i++
                }
                ch == '/' && i + 1 < n && raw[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(raw[i] == '*' && raw[i + 1] == '/')) i++
                    i = (i + 2).coerceAtMost(n)
                }
                ch == '"' || ch == '\'' -> {
                    val start = i
                    i++
                    while (i < n) {
                        val c = raw[i]
                        if (c == '\\') {
                            i = (i + 2).coerceAtMost(n)
                        } else if (c == ch) {
                            i++
                            break
                        } else {
                            i++
                        }
                    }
                    out += Tok(raw.substring(start, i), start, i, isIdent = true)
                }
                isJavaIdentPart(ch) -> {
                    val start = i
                    i++
                    while (i < n && isJavaIdentPart(raw[i])) i++
                    out += Tok(raw.substring(start, i), start, i, isIdent = true)
                }
                else -> {
                    out += Tok(raw.substring(i, i + 1), i, i + 1, isIdent = false)
                    i++
                }
            }
        }
        return out
    }

    private fun isJavaIdentPart(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'

    private fun findUniqueTokenSpan(pattern: List<PatTok>, rawAfter: String, target: List<Tok>): String? {
        if (pattern.isEmpty() || pattern.none { it is PatTok.Literal && it.isIdent }) return null
        val distinct = linkedSetOf<String>()
        for (start in target.indices) {
            val endTok = matchAt(target, start, pattern)
            if (endTok > start) {
                distinct += rawAfter.substring(target[start].start, target[endTok - 1].end)
                if (distinct.size > 1) return null
            }
        }
        return distinct.singleOrNull()
    }

    private fun matchAt(target: List<Tok>, start: Int, pattern: List<PatTok>): Int {
        var ti = start
        val tn = target.size
        for (pat in pattern) {
            if (ti >= tn) return -1
            when (pat) {
                is PatTok.Literal -> {
                    if (target[ti].text != pat.text) return -1
                    ti++
                }
                PatTok.EnumConst -> {
                    if (!upperConst.matches(target[ti].text)) return -1
                    ti++
                }
                PatTok.StringLit -> {
                    if (!target[ti].text.startsWith("\"")) return -1
                    ti++
                }
                PatTok.GenPkg -> {
                    // com . modporter . generated . <modId> . v2612
                    if (ti + 8 >= tn) return -1
                    if (target[ti].text != "com" || target[ti + 1].text != "." ||
                        target[ti + 2].text != "modporter" || target[ti + 3].text != "." ||
                        target[ti + 4].text != "generated" || target[ti + 5].text != "." ||
                        !genSegment.matches(target[ti + 6].text) ||
                        target[ti + 7].text != "." || target[ti + 8].text != "v2612") return -1
                    ti += 9
                }
                PatTok.BalancedArgs -> {
                    if (target[ti].text != "(") return -1
                    var depth = 0
                    while (ti < tn) {
                        val t = target[ti].text
                        if (t == "(") depth++
                        else if (t == ")") {
                            depth--
                            if (depth == 0) {
                                ti++
                                break
                            }
                        }
                        ti++
                    }
                    if (depth != 0) return -1
                }
            }
        }
        return ti
    }

    private fun rewriteApiPattern(rawTokens: List<Tok>, before: String, maskedAfter: String): List<PatTok> {
        val genDot = listOf<PatTok>(PatTok.GenPkg, PatTok.Literal(".", false))
        fun lits(vararg texts: String): List<PatTok> = texts.map {
            PatTok.Literal(it, it.isNotEmpty() && isJavaIdentPart(it[0]))
        }

        // Convert Tok list -> PatTok list, applying composable generic 1.21.1 -> 26.1.2 rules.
        var cur: List<PatTok> = rawTokens.map { PatTok.Literal(it.text, it.isIdent) }

        fun PatTok.isLit(text: String): Boolean = this is PatTok.Literal && this.text == text

        fun extractReceiverPrefix(list: List<PatTok>, dotIndex: Int): Int? {
            if (dotIndex <= 0) return null
            var i = dotIndex - 1
            while (i >= 0) {
                val t = list[i]
                when {
                    t.isLit(")") -> {
                        var depth = 1
                        i--
                        while (i >= 0 && depth > 0) {
                            if (list[i].isLit(")")) depth++
                            else if (list[i].isLit("(")) depth--
                            i--
                        }
                        if (depth != 0 || i < 0 || list[i] !is PatTok.Literal) return null
                        i--
                    }
                    t is PatTok.Literal && t.isIdent && !t.text.startsWith("\"") && !t.text.startsWith("'") -> {
                        i--
                    }
                    else -> return i + 1
                }
                if (i >= 0 && list[i].isLit(".")) {
                    i--
                    continue
                }
                return i + 1
            }
            return 0
        }

        fun splitBinaryArgsAt(list: List<PatTok>, openParen: Int): Triple<List<PatTok>, List<PatTok>, Int>? {
            var depth = 1
            var comma = -1
            var i = openParen + 1
            while (i < list.size) {
                val p = list[i]
                if (p.isLit("(") || p.isLit("[") || p.isLit("{")) depth++
                else if (p.isLit(")") || p.isLit("]") || p.isLit("}")) {
                    depth--
                    if (depth == 0) {
                        if (comma < 0) return null
                        return Triple(list.subList(openParen + 1, comma), list.subList(comma + 1, i), i + 1)
                    }
                } else if (depth == 1 && p.isLit(",")) {
                    if (comma >= 0) return null
                    comma = i
                }
                i++
            }
            return null
        }

        fun findClosingParen(list: List<PatTok>, openParen: Int): Pair<List<PatTok>, Int>? {
            var depth = 1
            var i = openParen + 1
            while (i < list.size) {
                val p = list[i]
                if (p.isLit("(") || p.isLit("[") || p.isLit("{")) depth++
                else if (p.isLit(")") || p.isLit("]") || p.isLit("}")) {
                    depth--
                    if (depth == 0) return list.subList(openParen + 1, i) to (i + 1)
                }
                i++
            }
            return null
        }

        // 1. ResourceLocation -> Identifier
        if ("import net.minecraft.resources.ResourceLocation;" in before && "Identifier" in maskedAfter) {
            cur = cur.map { if (it.isLit("ResourceLocation")) PatTok.Literal("Identifier", true) else it }
        }

        // 2. ClientboundSetCarriedItemPacket -> ClientboundSetHeldSlotPacket
        if ("ClientboundSetHeldSlotPacket" in maskedAfter) {
            cur = cur.map { if (it.isLit("ClientboundSetCarriedItemPacket")) PatTok.Literal("ClientboundSetHeldSlotPacket", true) else it }
        }

        // 3. registry(Registries.<X>) -> lookup(Registries.<X>)
        if ("lookup(Registries." in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 4 < cur.size && cur[i].isLit("registry") && cur[i + 1].isLit("(") &&
                    cur[i + 2].isLit("Registries") && cur[i + 3].isLit(".")) {
                    out += PatTok.Literal("lookup", true)
                    i++
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 4. NativeImage::getPixelsRGBA -> NativeImage::getPixelsABGR and .getPixelsRGBA() -> .getPixelsABGR()
        if ("NativeImage" in before && "getPixelsABGR" in maskedAfter) {
            cur = cur.map { if (it.isLit("getPixelsRGBA")) PatTok.Literal("getPixelsABGR", true) else it }
        }

        // 5. MissingTextureAtlasSprite.getTexture() -> __GEN__.client.LegacyTextures.missingTexture()
        if ("MissingTextureAtlasSprite" in before && "LegacyTextures.missingTexture()" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 4 < cur.size && cur[i].isLit("MissingTextureAtlasSprite") && cur[i + 1].isLit(".") &&
                    cur[i + 2].isLit("getTexture") && cur[i + 3].isLit("(") && cur[i + 4].isLit(")")) {
                    out += genDot + lits("client", ".", "LegacyTextures", ".", "missingTexture", "(", ")")
                    i += 5
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 6. <mgr>.getTexture(<a1>, <a2>) -> __GEN__.client.LegacyTextures.getTexture(<mgr>, <a1>, <a2>)
        if ("TextureManager" in before && "LegacyTextures.getTexture(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("getTexture") && cur[i + 2].isLit("(")) {
                    val split = splitBinaryArgsAt(cur, i + 2)
                    val recvStart = extractReceiverPrefix(out, out.size)
                    if (split != null && recvStart != null) {
                        val recv = out.subList(recvStart, out.size).toList()
                        repeat(out.size - recvStart) { out.removeAt(out.lastIndex) }
                        out += genDot + lits("client", ".", "LegacyTextures", ".", "getTexture", "(") +
                            recv + lits(",") + split.first + lits(",") + split.second + lits(")")
                        i = split.third
                        continue
                    }
                }
                out += cur[i++]
            }
            cur = out
        }

        // 7. RenderSystem.<m>( -> __GEN__.client.LegacyRenderSystem.<m>(
        if ("RenderSystem" in before && "LegacyRenderSystem." in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 3 < cur.size && cur[i].isLit("RenderSystem") && cur[i + 1].isLit(".") &&
                    cur[i + 2] is PatTok.Literal && cur[i + 3].isLit("(")) {
                    val mName = (cur[i + 2] as PatTok.Literal).text
                    if ("LegacyRenderSystem.$mName(" in maskedAfter) {
                        out += genDot + lits("client", ".", "LegacyRenderSystem", ".", mName, "(")
                        i += 4
                        continue
                    }
                }
                out += cur[i++]
            }
            cur = out
        }

        // 8. Screenshot.takeScreenshot -> __GEN__.client.LegacyClientImages.takeScreenshot
        if ("Screenshot" in before && "LegacyClientImages.takeScreenshot" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 8 < cur.size && cur[i].isLit("net") && cur[i + 1].isLit(".") &&
                    cur[i + 2].isLit("minecraft") && cur[i + 3].isLit(".") &&
                    cur[i + 4].isLit("client") && cur[i + 5].isLit(".") &&
                    cur[i + 6].isLit("Screenshot") && cur[i + 7].isLit(".") && cur[i + 8].isLit("takeScreenshot")) {
                    out += genDot + lits("client", ".", "LegacyClientImages", ".", "takeScreenshot")
                    i += 9
                } else if (i + 2 < cur.size && cur[i].isLit("Screenshot") && cur[i + 1].isLit(".") && cur[i + 2].isLit("takeScreenshot")) {
                    out += genDot + lits("client", ".", "LegacyClientImages", ".", "takeScreenshot")
                    i += 3
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 9. <imgVar>.asByteArray() -> __GEN__.client.LegacyTextures.asPngByteArray(<imgVar>)
        if (("NativeImage" in before || "Screenshot" in before) && "LegacyTextures.asPngByteArray(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 3 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("asByteArray") &&
                    cur[i + 2].isLit("(") && cur[i + 3].isLit(")")) {
                    val recvStart = extractReceiverPrefix(out, out.size)
                    if (recvStart != null) {
                        val recv = out.subList(recvStart, out.size).toList()
                        repeat(out.size - recvStart) { out.removeAt(out.lastIndex) }
                        out += genDot + lits("client", ".", "LegacyTextures", ".", "asPngByteArray", "(") + recv + lits(")")
                        i += 4
                        continue
                    }
                }
                out += cur[i++]
            }
            cur = out
        }

        // 10. .getTags() -> .entityTags()
        if ("net.minecraft.world.entity." in before && ".entityTags()" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 3 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("getTags") &&
                    cur[i + 2].isLit("(") && cur[i + 3].isLit(")")) {
                    out += lits(".", "entityTags", "(", ")")
                    i += 4
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 11. .hurt( -> .hurtOrSimulate(
        if ("net.minecraft.world.entity." in before && ".hurtOrSimulate(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("hurt") && cur[i + 2].isLit("(")) {
                    out += lits(".", "hurtOrSimulate", "(")
                    i += 3
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 12. .isClientSide (field) -> .isClientSide()
        if (".isClientSide()" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 1 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("isClientSide") &&
                    (i + 2 >= cur.size || !cur[i + 2].isLit("("))) {
                    out += lits(".", "isClientSide", "(", ")")
                    i += 2
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 13. .flush() -> .nextStratum()
        if ("GuiGraphics" in before && ".nextStratum()" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 3 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("flush") &&
                    cur[i + 2].isLit("(") && cur[i + 3].isLit(")")) {
                    out += lits(".", "nextStratum", "(", ")")
                    i += 4
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 14. .create(<arg>) -> .create(<arg>, net.minecraft.world.entity.EntitySpawnReason.__ENUM_CONST__)
        if ("EntitySpawnReason." in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("create") && cur[i + 2].isLit("(")) {
                    val closed = findClosingParen(cur, i + 2)
                    if (closed != null && closed.first.isNotEmpty()) {
                        var depth = 0
                        val hasTopLevelComma = closed.first.any { p ->
                            if (p.isLit("(") || p.isLit("[") || p.isLit("{")) { depth++; false }
                            else if (p.isLit(")") || p.isLit("]") || p.isLit("}")) { depth--; false }
                            else depth == 0 && p.isLit(",")
                        }
                        if (!hasTopLevelComma) {
                            out += lits(".", "create", "(") + closed.first +
                                lits(",", "net", ".", "minecraft", ".", "world", ".", "entity", ".", "EntitySpawnReason", ".") +
                                listOf(PatTok.EnumConst) + lits(")")
                            i = closed.second
                            continue
                        }
                    }
                }
                out += cur[i++]
            }
            cur = out
        }

        // 15. .startRiding(<a1>, <a2>) -> .startRiding(<a1>, <a2>, true)
        if (".startRiding(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("startRiding") && cur[i + 2].isLit("(")) {
                    val split = splitBinaryArgsAt(cur, i + 2)
                    if (split != null) {
                        out += lits(".", "startRiding", "(") + split.first + lits(",") + split.second + lits(",", "true", ")")
                        i = split.third
                        continue
                    }
                }
                out += cur[i++]
            }
            cur = out
        }

        // 16. new Item.Properties() -> new Item.Properties().setId(__BALANCED_ARGS__)
        if ("new Item.Properties().setId(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 5 < cur.size && cur[i].isLit("new") && cur[i + 1].isLit("Item") && cur[i + 2].isLit(".") &&
                    cur[i + 3].isLit("Properties") && cur[i + 4].isLit("(") && cur[i + 5].isLit(")")) {
                    out += lits("new", "Item", ".", "Properties", "(", ")", ".", "setId") + listOf(PatTok.BalancedArgs)
                    i += 6
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 17. getDepthFar() -> getGameRenderState().levelRenderState.cameraRenderState.depthFar
        if (".depthFar" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit("getDepthFar") && cur[i + 1].isLit("(") && cur[i + 2].isLit(")")) {
                    out += lits("getGameRenderState", "(", ")", ".", "levelRenderState", ".", "cameraRenderState", ".", "depthFar")
                    i += 3
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 18. .getFrustum() -> .getLevelRenderState().cameraRenderState.cullFrustum
        if (".cullFrustum" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 3 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("getFrustum") &&
                    cur[i + 2].isLit("(") && cur[i + 3].isLit(")")) {
                    out += lits(".", "getLevelRenderState", "(", ")", ".", "cameraRenderState", ".", "cullFrustum")
                    i += 4
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 19. <input>.shiftKeyDown = <rhs> -> __GEN__.client.LegacyClientInput.setShift(<input>, <rhs>)
        if ("LegacyClientInput.setShift(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit(".") && cur[i + 1].isLit("shiftKeyDown") && cur[i + 2].isLit("=")) {
                    val recvStart = extractReceiverPrefix(out, out.size)
                    val rhs = cur.subList(i + 3, cur.size)
                    if (recvStart != null && rhs.isNotEmpty()) {
                        val recv = out.subList(recvStart, out.size).toList()
                        repeat(out.size - recvStart) { out.removeAt(out.lastIndex) }
                        out += genDot + lits("client", ".", "LegacyClientInput", ".", "setShift", "(") +
                            recv + lits(",") + rhs + lits(")")
                        i = cur.size
                        continue
                    }
                }
                out += cur[i++]
            }
            cur = out
        }

        // 20. <keyCode>, "<keyCat>" -> <keyCode>, __GEN__.client.LegacyClientUiCompat.keyCategory(__STRING_LIT__, "<keyCat>")
        if ("LegacyClientUiCompat.keyCategory(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                val p = cur[i]
                if (i > 0 && cur[i - 1].isLit(",") && p is PatTok.Literal && p.text.startsWith("\"") &&
                    "LegacyClientUiCompat.keyCategory(" in maskedAfter && p.text in maskedAfter) {
                    out += genDot + lits("client", ".", "LegacyClientUiCompat", ".", "keyCategory", "(") +
                        listOf(PatTok.StringLit) + lits(",") + listOf(p) + lits(")")
                    i++
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 21. @Invoker("m") -> @org.spongepowered.asm.mixin.gen.Invoker("m")
        if ("@org.spongepowered.asm.mixin.gen.Invoker(" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit("@") && cur[i + 1].isLit("Invoker") && cur[i + 2].isLit("(")) {
                    out += lits("@", "org", ".", "spongepowered", ".", "asm", ".", "mixin", ".", "gen", ".", "Invoker", "(")
                    i += 3
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        // 22. FMLEnvironment.dist -> FMLEnvironment.getDist()
        if ("FMLEnvironment" in before && "FMLEnvironment.getDist()" in maskedAfter) {
            val out = mutableListOf<PatTok>()
            var i = 0
            while (i < cur.size) {
                if (i + 2 < cur.size && cur[i].isLit("FMLEnvironment") && cur[i + 1].isLit(".") &&
                    cur[i + 2].isLit("dist") && (i + 3 >= cur.size || !cur[i + 3].isLit("("))) {
                    out += lits("FMLEnvironment", ".", "getDist", "(", ")")
                    i += 3
                } else {
                    out += cur[i++]
                }
            }
            cur = out
        }

        return cur
    }
}
