package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.TokenRange
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.PlannedChangesAwarePass
import java.nio.file.Path

/** Retarget only a closed, type-proven native pack metadata registrar, not other PackOutput consumers. */
internal object Forge1192PackMetadata : Forge1192DatagenSourcePass, PlannedChangesAwarePass {
    override val name = "Forge 1.19.2 native pack metadata provider"
    override val order = 29
    private const val ID = "forge1192-native-pack-metadata"
    override val registeredRuleIds = setOf(ID)
    private const val writerName = "modporterWritePackMetadata1192"
    private const val modern = "net.minecraft.data.metadata.PackMetadataGenerator"
    private val owners = setOf(modern, "net.minecraft.SharedConstants", "net.minecraft.data.DataGenerator",
        "net.minecraft.data.PackOutput", "net.minecraft.network.chat.Component", "net.minecraft.server.packs.PackType",
        "net.minecraft.server.packs.metadata.pack.PackMetadataSection", "net.minecraftforge.data.event.GatherDataEvent", "java.util.Map")

    // In dry runs the previous owner has not yet written its constructor and
    // launcher edits. Replay verified plans only, then check the same remaining
    // readers as Apply. Never discount an output read simply by its spelling.
    override fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult {
        val raw = Forge1192DatagenSourcePass.readSources(projectDir)
        val earlier = listOf(Forge1192ModelProvidersDatagen, Forge1192SoundDefinitionsDatagen,
            Forge1192BuiltinTagsDatagen, Forge1192LootModifierDatagen).associate { it.name to it.order }
        val plans = precedingResults.filter { it.passName in earlier }
        if (plans.none { plan -> plan.changes.any { modern in raw[it.file].orEmpty() } })
            return stage(projectDir, raw) {}
        val phases = plans.map { earlier.getValue(it.passName) }
        val snapshot = if (phases == phases.sorted())
            Forge1192DatagenSourcePass.project(projectDir, raw, plans) else null
        if (snapshot == null)
            return PassResult(name, emptyList(), errors = listOf("Stale or overlapping native datagen plans before pack metadata"))
        return stage(projectDir, snapshot) {}
    }

    override fun stage(root: Path, content: Map<Path, String>, publish: (Map<Path, String>) -> kotlin.Unit): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val outputs = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        for ((file, source) in content) {
            if (modern !in source) continue
            fun reject(detail: String) = PassResult(name, emptyList(), errors = listOf("Unproved native pack metadata ($detail): $file"))
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return reject("Java parse")
            val unit = parsed.result.get()
            val inferred = unit.imports.none { it.nameAsString == "net.minecraft.data.PackOutput" }
            val generatorOwner = "net.minecraft.data.DataGenerator"
            val inferredGenerator = unit.imports.none { it.nameAsString == generatorOwner }
            val required = when {
                inferred && inferredGenerator -> owners - "net.minecraft.data.PackOutput" - generatorOwner
                inferredGenerator -> owners - generatorOwner
                inferred -> owners - "net.minecraft.data.PackOutput"
                else -> owners
            }
            if (required.any { owner -> unit.imports.count {
                    !it.isStatic && !it.isAsterisk && it.nameAsString == owner
                } != 1 }) return reject("known native types")
            val cls = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return reject("one owned class")
            if (cls.findAll(VariableDeclarator::class.java).any { it.nameAsString in setOf("net", "com", "java", "SharedConstants", "PackType", "Map", "Component") } ||
                cls.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString in setOf("net", "com", "java", "SharedConstants", "PackType", "Map", "Component") })
                return reject("native owners are shadowed")
            if (cls.methods.any { it.nameAsString == writerName }) return reject("metadata writer name is already owned")
            val method = cls.methods.singleOrNull { it.isStatic && it.parameters.singleOrNull()?.type?.asString() == "GatherDataEvent" }
                ?: return reject("one real Forge event handler")
            val top = method.body.orElse(null)?.statements ?: return reject("one method body")
            val declarations = method.findAll(VariableDeclarator::class.java)
            val event = method.parameters.single().nameAsString
            // The declaration stays exactly where it was. Without the SDK
            // import its type must come directly from the real event getter.
            val gen = declarations.singleOrNull {
                if (inferredGenerator) it.type.isVarType && it.initializer.orElse(null)?.toString() == "$event.getGenerator()"
                else it.type.asString() == "DataGenerator"
            } ?: return reject("owned DataGenerator")
            val output = declarations.singleOrNull {
                if (inferred) it.type.isVarType && it.initializer.orElse(null)?.toString() == "${gen.nameAsString}.getPackOutput()"
                else it.type.asString() == "PackOutput"
            } ?: return reject("owned PackOutput")
            // A var provider has the exact constructor type, not a factory
            // return type. Its input still has to be the one bound output.
            val constructor = "new PackMetadataGenerator(${output.nameAsString})"
            val meta = declarations.singleOrNull {
                it.type.asString() == "PackMetadataGenerator" ||
                    it.type.isVarType && it.initializer.orElse(null)?.toString() == constructor
            } ?: return reject("one metadata provider")
            val inferredProvider = meta.type.isVarType
            // A final local keeps its modifier. Require the same single-use,
            // closed proof as for an inferred provider, even with an explicit type.
            val finalProvider = (meta.parentNode.orElse(null) as? VariableDeclarationExpr)?.isFinal == true
            val bindingKind = if (finalProvider) "final" else "inferred"
            val sampled = sampledArgument(method.body.orElseThrow(), gen, output, event, source)
            val strictRegistration = inferred || inferredGenerator || inferredProvider || finalProvider || sampled != null
            if (strictRegistration && ("\\u" in source || source.any(Character::isIdentifierIgnorable)))
                return reject("literal Java identifiers for $bindingKind metadata")
            if (gen.initializer.orElse(null)?.toString() != "$event.getGenerator()" ||
                output.initializer.orElse(null)?.toString() != "${gen.nameAsString}.getPackOutput()" ||
                meta.initializer.orElse(null)?.toString() != constructor)
                return reject("exact handler sources")
            // Infer only from the bound native generator and a single-argument
            // constructor. A reference receiver may be a TypeExpr, not a NameExpr.
            val stable = if (strictRegistration) {
                val creation = meta.initializer.orElse(null) as? ObjectCreationExpr ?: return reject("native constructor")
                val use = creation.arguments.singleOrNull() as? NameExpr ?: return reject("direct output argument")
                val soleRead = if (inferred) Forge1192DatagenOutputBinding.onlyInferredReads(unit, output, listOf(use))
                    else Forge1192DatagenOutputBinding.onlyTagOutputReads(unit, output, listOf(use))
                if (creation.scope.isPresent || creation.typeArguments.isPresent || creation.anonymousClassBody.isPresent || !soleRead)
                    return reject("single-use $bindingKind metadata output")
                if (inferred) Forge1192DatagenOutputBinding.stableInferredLanguage(method, creation, gen, output)
                else if (inferredGenerator) Forge1192DatagenOutputBinding.stableMetadataFactory(method, creation, gen, output)
                else Forge1192DatagenOutputBinding.stable(method, creation, gen, output)
            } else Forge1192DatagenOutputBinding.stable(method, meta, gen, output)
            if (!stable)
                return Forge1192DatagenOutputBinding.refuse(name, ID, file, meta)
            val providerStatement = meta.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt ?: return reject("local declaration")
            // Java allows array dimensions after a declarator name. One matching
            // provider type does not mean the statement has only one initializer.
            if (!providerStatement.expression.isVariableDeclarationExpr ||
                providerStatement.expression.asVariableDeclarationExpr().variables.singleOrNull() !== meta)
                return reject("single metadata provider declarator")
            val providerType = if (inferredProvider) "var" else "PackMetadataGenerator"
            if (finalProvider && providerStatement.tokenRange.orElseThrow().toString() !=
                "final $providerType ${meta.nameAsString} = $constructor;")
                return reject("plain final metadata provider declaration")
            // In a terminal server block even construction is conditional. Replace only its
            // own statements: never hoist the provider or turn this into a boolean argument.
            val whole = (top.lastOrNull() as? IfStmt)?.takeIf { outer ->
                if (outer.elseStmt.isPresent || !outer.thenStmt.isBlockStmt) return@takeIf false
                val body = outer.thenStmt.asBlockStmt().statements
                body.size in 3..4 && body.first() === providerStatement
            }
            val stmt = whole?.thenStmt?.asBlockStmt()?.statements ?: top
            val index = stmt.indexOfFirst { it === providerStatement }
            if (index < 0 || stmt.size - index !in 3..4) return reject("metadata must be the last contiguous registration")
            val formats = if (stmt.size == index + 4) {
                (stmt[index + 1] as? ExpressionStmt)?.expression?.let {
                    if (it.isVariableDeclarationExpr) it.asVariableDeclarationExpr().variables.singleOrNull() else null
                } ?: return reject("pack format declaration")
            } else null
            val factory = "Map.of(PackType.SERVER_DATA, SharedConstants.getCurrentVersion().getPackVersion(PackType.SERVER_DATA))"
            val inferredOrInlineFormats = formats == null || formats.type.isVarType
            if (formats != null) {
                if ((!formats.type.isVarType && formats.type.asString().replace(" ", "") != "Map<PackType,Integer>") ||
                    formats.initializer.orElse(null)?.toString() != factory)
                    return reject("preserve exact independent client and server versions")
                // Infer the local type only from the native pair and the single JDK factory.
                if (formats.type.isVarType) {
                    val original = stmt[index + 1].tokenRange.orElseThrow().toString()
                    val expected = "var ${formats.nameAsString} = $factory;"
                    if (original != expected && original != "final $expected")
                        return reject("plain inferred metadata format map")
                }
            }
            if (inferredOrInlineFormats && ("\\u" in source || source.any(Character::isIdentifierIgnorable)))
                return reject(if (formats == null) "plain inline metadata format map" else "plain inferred metadata format map")
            val add = (stmt[stmt.lastIndex - 1] as? ExpressionStmt)?.expression as? MethodCallExpr
                ?: return reject("one metadata section add")
            if (add.nameAsString != "add" || add.scope.orElse(null)?.toString() != meta.nameAsString ||
               add.arguments.size != 2 || add.arguments[0].toString() != "PackMetadataSection.TYPE") return reject("one Forge pack section")
            val section = add.arguments[1] as? ObjectCreationExpr ?: return reject("native section creation")
            if (section.type.asString() != "PackMetadataSection" || section.arguments.size != 3 ||
                section.arguments[1].toString() != "SharedConstants.getCurrentVersion().getPackVersion(PackType.CLIENT_RESOURCES)" ||
                section.anonymousClassBody.isPresent) return reject("exact native section constructor")
            val mapArgument = section.arguments[2]
            if (formats == null) {
                // Only the direct third argument is in scope. An arbitrary map
                // expression may evaluate a user factory, helper or key selector.
                if (mapArgument !is MethodCallExpr || (mapArgument.scope.orElse(null) as? NameExpr)?.nameAsString != "Map" ||
                    mapArgument.toString() != factory || mapArgument.tokenRange.orElseThrow().toString() != factory)
                    return reject("inline native server format")
            } else if ((mapArgument as? NameExpr)?.nameAsString != formats.nameAsString)
                return reject("exact native section constructor")
            val desc = section.arguments[0] as? MethodCallExpr ?: return reject("literal component constructor")
            if (desc.nameAsString !in setOf("literal", "translatable") || desc.scope.orElse(null)?.toString() != "Component" ||
                desc.arguments.singleOrNull()?.isStringLiteralExpr != true) return reject("literal component constructor")
            val guard = whole ?: (stmt.last() as? IfStmt)
            // A block containing only the registration leaves metadata construction
            // outside the guard. Retain that entire block in place, including its call.
            val registrationBlock = if (whole == null) guard?.thenStmt as? BlockStmt else null
            val registration = when {
                registrationBlock != null -> registrationBlock.statements.singleOrNull()
                whole == null && guard != null -> guard.thenStmt
                else -> stmt.last()
            }
            val register = (registration as? ExpressionStmt)?.expression as? MethodCallExpr ?: return reject("one Forge registration")
            if (register.nameAsString != "addProvider" || register.scope.orElse(null)?.toString() != gen.nameAsString ||
                register.arguments.size != 2 || (register.arguments[1] as? NameExpr)?.nameAsString != meta.nameAsString)
                return reject("one Forge registration")
            val flag = register.arguments[0]
            // A selector argument does not guard construction. Keep the call even
            // when the selector is false, with the original invocation order.
            // The mixed factory proof fixes the generator before this point.
            // Keep plain calls for it and for an inferred provider; the exact
            // server guard below still determines when construction happens.
            val mixedFactory = inferredGenerator && !inferred
            if ((inferredProvider || finalProvider || mixedFactory || inferredOrInlineFormats || registrationBlock != null) && guard != null &&
                (section.scope.isPresent || section.typeArguments.isPresent ||
                    add.typeArguments.isPresent || desc.typeArguments.isPresent))
                return reject("plain guarded metadata writer")
            val strictCall = (strictRegistration || inferredOrInlineFormats) && guard == null
            val condition = flag === sampled || flag.isBooleanLiteralExpr || (flag as? MethodCallExpr)?.let {
                val scope = it.scope.orElse(null)
                val eventSelector = if (strictCall)
                    (scope as? NameExpr)?.nameAsString == event && !it.typeArguments.isPresent
                else scope?.toString() == event
                eventSelector && it.arguments.isEmpty() && it.nameAsString in setOf("includeClient", "includeServer")
            } == true
            if (strictCall && (!condition || register.typeArguments.isPresent))
                return reject("conditional $bindingKind metadata registration")
            if (!condition || unit.findAll(NameExpr::class.java).count { it.nameAsString == meta.nameAsString } != 2 ||
                formats != null && unit.findAll(NameExpr::class.java).count { it.nameAsString == formats.nameAsString } != 1)
                return reject("closed metadata owner and real Forge inclusion gate")
            val from = providerStatement.range.orElseThrow().begin.line
            val rewritten = if (registrationBlock == null) stmt else stmt.dropLast(1)
            val to = rewritten.last().range.orElseThrow().end.line
            val importLine = unit.imports.single { it.nameAsString == modern }.range.orElseThrow().begin.line
            val lines = source.split('\n')
            if (lines[importLine - 1].trim() != "import $modern;" || from <= importLine ||
                lines[from - 1].trimStart().substringBefore(' ').trim() != (if (finalProvider) "final" else providerType) ||
                lines[to - 1].trimEnd().lastOrNull() != ';')
                return reject("exact statement boundaries")
            if (guard == null && !strictRegistration) {
                // This route permits multi-line statements. Its line-based replacement
                // must cover only the AST span from the declaration to the final call.
                // Another statement before it or class members after it may share a line.
                val owned = TokenRange(providerStatement.tokenRange.orElseThrow().begin,
                    rewritten.last().tokenRange.orElseThrow().end)
                if (lines.subList(from - 1, to).joinToString("\n").trim() != owned.toString())
                    return reject("direct metadata statement boundaries")
            }
            val indent = lines[from - 1].takeWhile(Char::isWhitespace)
            val call = "${gen.nameAsString}.addProvider($flag, ${meta.nameAsString});"
            val isolated = (guard == null && !strictCall) ||
                rewritten.drop(index).withIndex().all { (offset, part) ->
                    val span = part.range.orElseThrow()
                    span.begin.line == from + offset && span.end.line == span.begin.line &&
                        lines[span.begin.line - 1].trim() == part.tokenRange.orElseThrow().toString()
                } && unit.allContainedComments.none { it.range.orElseThrow().begin.line in from..to }
            val finalLine = if (guard == null) {
                if (strictCall && (!isolated || lines[to - 1] != indent + call ||
                    section.scope.isPresent || section.typeArguments.isPresent ||
                    add.typeArguments.isPresent || desc.typeArguments.isPresent))
                    return reject("isolated $bindingKind metadata statements")
                if (!lines[to - 1].trimStart().startsWith("${gen.nameAsString}.addProvider("))
                    return reject("exact statement boundaries")
                call
            } else {
                // A false gate makes no call. Preserve its exact position relative to construction.
                val gate = guard.condition as? MethodCallExpr ?: return reject("direct server guard")
                if (guard.elseStmt.isPresent || gate.nameAsString != "includeServer" ||
                    (gate.scope.orElse(null) as? NameExpr)?.nameAsString != event ||
                    gate.arguments.isNotEmpty() || gate.typeArguments.isPresent || register.typeArguments.isPresent ||
                    !flag.isBooleanLiteralExpr || !flag.asBooleanLiteralExpr().value)
                    return reject("exact conditional Forge registration")
                if (registrationBlock != null) {
                    val span = guard.range.orElseThrow()
                    if (span.begin.line != to + 1 || span.end.line != to + 3 ||
                        lines[to] != indent + "if ($event.includeServer()) {" ||
                        lines[to + 1].trimStart() != call || lines[to + 2] != indent + "}")
                        return reject("isolated metadata registration block")
                } else if (lines[to - 1] != indent + (if (whole == null) "if ($event.includeServer()) $call" else call))
                    return reject("exact conditional Forge registration")
                if (whole != null) {
                    val span = whole.range.orElseThrow()
                    if (span.begin.line != from - 1 || span.end.line != to + 1 ||
                        lines[from - 2].trim() != "if ($event.includeServer()) {" || lines[to].trim() != "}" ||
                        whole.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).isNotEmpty() ||
                        section.scope.isPresent || section.typeArguments.isPresent ||
                        add.typeArguments.isPresent || desc.typeArguments.isPresent)
                        return reject("isolated terminal metadata block")
                }
                if (!isolated) return reject("isolated conditional metadata statements")
                if (gen.nameAsString in generatedBindings || !closedOwner(root, cls))
                    return reject("conditional metadata owners")
                if (registrationBlock == null) lines[to - 1].removePrefix(indent) else null
            }
            // This may be the last reader after another provider projected its
            // edits. Check the real event receiver before retiring the output.
            val receiver = register.scope.orElse(null) as? NameExpr ?: return reject("one Forge registration")
            if (inferredGenerator &&
                Forge1192DatagenOutputBinding.launcherLocal(unit, declarations, receiver, generatorOwner, true) !== gen)
                return reject("bound inferred metadata generator")
            if (Forge1192DatagenOutputBinding.referencesOutputGetter(root, method, receiver, importedGenerator = !inferredGenerator))
                return reject("unmigrated getPackOutput method reference")
            if (Forge1192DatagenOutputBinding.extraOutputInvocation(root, method, gen, output))
                return reject("unmigrated getPackOutput invocation")
            // Direct registrations can retain the author's name by moving only
            // the generated member. Require the same native owner proof first.
            if (guard == null && (strictCall || gen.nameAsString in generatedBindings) && !closedOwner(root, cls))
                return reject(if (strictCall) "direct $bindingKind metadata owners" else "direct metadata capture owners")
            // A name before a dot can be a value even with a matching type
            // import. A static field access can still read a volatile receiver;
            // Map.of can instead call a project object or a nested factory.
            // Check each owner we remove, including flow-scoped pattern names.
            fun mayHideReceiver(vararg removedNames: String): Boolean {
                fun matches(value: String) = value.filterNot(Character::isIdentifierIgnorable) in removedNames
                return unit.imports.any { it.isStatic && matches(it.name.identifier) } ||
                    cls.fields.any { field -> field.variables.any { matches(it.nameAsString) } } ||
                    cls.members.any { it is TypeDeclaration<*> && matches(it.nameAsString) } ||
                    cls.typeParameters.any { matches(it.nameAsString) } ||
                    matches(event) || declarations.any { matches(it.nameAsString) } ||
                    method.typeParameters.any { matches(it.nameAsString) } ||
                    method.findAll(TypeDeclaration::class.java).any { matches(it.nameAsString) } ||
                    method.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java).any { matches(it.nameAsString) }
            }
            // The literal call is kept, but it becomes an initializer of the
            // anonymous provider. Unlike the original expression, it cannot
            // capture a reassigned pattern variable as its receiver.
            val receiverName = (desc.scope.orElse(null) as? NameExpr)?.nameAsString
                ?: return reject("literal component receiver")
            fun descriptionName(value: String) =
                value.filterNot(Character::isIdentifierIgnorable) == receiverName
            val localDescription = method.findAll(TypePatternExpr::class.java).any { pattern ->
                if (!descriptionName(pattern.nameAsString)) return@any false
                // A nested block (including a sibling method or local class)
                // cannot introduce a name in the enclosing statement list.
                var enclosing = pattern.parentNode.orElse(null)
                // A positive instanceof arm without else has an unbound
                // false path, so this name ends with that arm.
                val direct = enclosing?.parentNode?.orElse(null)
                if (direct is IfStmt && direct.condition === enclosing && !direct.elseStmt.isPresent)
                    return@any false
                while (enclosing != null && enclosing !is BlockStmt) enclosing = enclosing.parentNode.orElse(null)
                enclosing === method.body.orElse(null)
            }
            if (localDescription && method.findAll(AssignExpr::class.java).any { write ->
                    var target = write.target
                    while (target.isEnclosedExpr) target = target.asEnclosedExpr().inner
                    target is NameExpr && descriptionName(target.nameAsString)
                }) return reject("mutable metadata description receiver")
            if (formats == null && mayHideReceiver("Component")) return reject("inline metadata description receiver")
            if (mayHideReceiver("PackMetadataSection")) return reject("metadata section receiver binding")
            if (mayHideReceiver("Map", "PackType", "SharedConstants")) return reject("metadata format receiver binding")
            // The package roots in the writer's two format expressions are
            // resolved as values first, including captured pattern variables.
            // java occurs only in type positions, not as an expression here.
            if (mayHideReceiver("net", "com")) return reject("metadata package receiver binding")
            val prefix = if (guard == null && !strictCall && gen.nameAsString !in generatedBindings)
                directWriterPrefix(root, cls) ?: return reject("metadata writer type binding")
            else ""
            val modifier = if (finalProvider) "final " else ""
            val bodyText = writer(gen.nameAsString, meta.nameAsString, finalLine, desc.toString(), prefix, inlineFormats = formats == null)
            val replacement = (modifier + bodyText).prependIndent(indent)
            val removed = linkedSetOf(importLine)
            // A standalone launcher has no remaining PackOutput.  A mixed launcher retains
            // the original declaration and import for the separate provider provenance gate.
            val outputTypes = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                .count { it.nameAsString == "PackOutput" }
            if (Forge1192DatagenOutputBinding.onlyPlainReads(unit, output.nameAsString, 1) &&
                outputTypes == (if (inferred) 0 else 1)) {
                val declaration = output.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
                    ?: return reject("exact unused output declaration")
                val declarationLine = declaration.range.orElseThrow().begin.line
                val outputImportLine = if (inferred) null else unit.imports.single {
                    it.nameAsString == "net.minecraft.data.PackOutput"
                }.range.orElseThrow().begin.line
                // The sole read and the event getter are already bound. A final
                // output is retired only as the same complete, isolated local.
                val text = declaration.toString()
                val plain = "var ${output.nameAsString} = ${gen.nameAsString}.getPackOutput();"
                if (declarationLine >= from || lines[declarationLine - 1].trim() != text ||
                    (inferred && text != plain && text != "final $plain") ||
                    (outputImportLine != null && lines[outputImportLine - 1].trim() != "import net.minecraft.data.PackOutput;"))
                    return reject("exact unused output statement boundaries")
                // Even a false gate originally followed the generator dereference.
                // Do not expose the selector or construction to a changed dispatch.
                Forge1192DatagenOutputBinding.outputConflict(root)?.let {
                    return reject("preserve generator dispatch: $it")
                }
                removed += declarationLine
                if (outputImportLine != null) removed += outputImportLine
            } else if (strictCall) return reject("single-use $bindingKind metadata output")
            else if (guard != null) return reject("single-use conditional metadata output")
            val close = cls.range.orElseThrow().end.line
            if (close <= to || lines[close-1].trim() != "}") return reject("exact class boundary")
            val helper = nativeWriter().prependIndent("    ")
            val result = (lines.take(from-1).filterIndexed { i, _ -> i+1 !in removed } + replacement.lines() +
                lines.subList(to, close-1) + listOf("") + helper.lines() + lines.drop(close-1)).joinToString("\n")
            if (result.contains("PackMetadataGenerator")) return reject("untranslated metadata owner")
            outputs[file] = result
            changes += Change(file, from, "Restore one native Forge pack metadata provider and its exact registration gate",
                "PackMetadataGenerator", "DataProvider.saveStable + native PackMetadataSection round trip", Confidence.HIGH, ID)
        }
        publish(outputs)
        return PassResult(name, changes)
    }

    // A primitive decision preceding the output read stays in its original
    // slot on either side of getGenerator(). It is the actual argument, not
    // a conditional registration: never resample it or skip the false call.
    private fun sampledArgument(
        body: BlockStmt, generator: VariableDeclarator, output: VariableDeclarator, event: String, source: String
    ): NameExpr? {
        val statements = body.statements
        val register = (statements.lastOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (register.nameAsString != "addProvider" || register.arguments.size != 2) return null
        val use = register.arguments[0] as? NameExpr ?: return null
        // Both inputs are subsequently checked by the normal stable binding
        // and dispatch proofs. Do not admit a later or nested observation.
        fun localStatement(local: VariableDeclarator) = local.parentNode.orElse(null)?.parentNode?.orElse(null)
        if (statements.size < 4 || statements[2] !== localStatement(output)) return null
        val initial = localStatement(generator) ?: return null
        val at = when {
            statements[0] === initial -> 1
            statements[1] === initial -> 0
            else -> return null
        }
        val statement = statements[at] as? ExpressionStmt ?: return null
        val declaration = statement.expression as? VariableDeclarationExpr ?: return null
        val sample = declaration.variables.singleOrNull() ?: return null
        if ((!sample.type.isVarType && sample.typeAsString != "boolean") ||
            sample.nameAsString != use.nameAsString || sample.nameAsString == event) return null
        val names = body.findAll(SimpleName::class.java).filter { it.identifier == sample.nameAsString }
        if (names.size != 2 || names.any { it !== sample.name && it !== use.name }) return null
        val gate = sample.initializer.orElse(null) as? MethodCallExpr ?: return null
        if ((gate.scope.orElse(null) as? NameExpr)?.nameAsString != event ||
            gate.nameAsString !in setOf("includeClient", "includeServer") ||
            gate.arguments.isNotEmpty() || gate.typeArguments.isPresent) return null
        val modifier = if (declaration.isFinal) "final " else ""
        val text = "$modifier${sample.typeAsString} ${sample.nameAsString} = $event.${gate.nameAsString}();"
        val line = statement.range.orElseThrow().begin.line
        if (statement.tokenRange.orElseThrow().toString() != text || source.lines()[line - 1].trim() != text)
            return null
        return use
    }

    private val generatedBindings = setOf("output", "dataFormat", "packDescription", "resourceFormat")

    private fun closedOwner(root: Path, cls: ClassOrInterfaceDeclaration): Boolean {
        if (cls.isInterface || cls.extendedTypes.isNotEmpty() || cls.implementedTypes.isNotEmpty()) return false
        val unit = cls.findCompilationUnit().orElse(null) ?: return false
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val reserved = owners.map { it.substringAfterLast('.') }.toSet() +
            setOf("net", "com", "java", "Integer", "String", "Override")
        if (unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in reserved && it.nameAsString !in owners } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in reserved }) return false
        val sdk = owners + setOf("net.minecraft.data.DataProvider", "net.minecraft.data.CachedOutput",
            "com.google.gson.JsonObject", "com.mojang.bridge.game.PackType", "$pkg.Integer", "$pkg.String", "$pkg.Override")
        return Forge1192DatagenOutputBinding.defaultLauncher(root) && Forge1192NativeOwnerCensus.conflict(root, sdk, closedJavaTree = true) == null
    }

    // The typed, unconditional route may have ordinary project types called
    // String or Override. The generated writer must still implement the JDK
    // signature. Do not treat a field in the value namespace as a type.
    private fun directWriterPrefix(root: Path, cls: ClassOrInterfaceDeclaration): String? {
        val unit = cls.findCompilationUnit().orElse(null) ?: return null
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        val roots = setOf("java", "net", "com")
        if (cls.isInterface || cls.extendedTypes.isNotEmpty() || cls.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isAsterisk || it.name.identifier in roots }) return null
        val types = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        if (types.any { it in roots }) return null
        val sdk = owners + setOf("java.lang.String", "java.lang.Override", "java.io.IOException",
            "java.util.function.Supplier", "java.nio.file.Path", "com.google.gson.JsonObject",
            "com.mojang.bridge.game.PackType", "net.minecraft.data.DataProvider", "net.minecraft.data.CachedOutput")
        if (Forge1192NativeOwnerCensus.conflict(root, sdk, closedJavaTree = true) != null) return null

        // An explicit java.lang import wins over a type in a sibling file,
        // but not over a member type. A package peer need not be public or
        // named like its file. Qualify both generated types, not user text.
        val implicit = mutableSetOf("String", "Override")
        if (types.any { it in implicit }) return "java.lang."
        for (entry in unit.imports) {
            val simple = entry.name.identifier
            if (simple != "String" && simple != "Override") continue
            if (entry.isStatic || entry.nameAsString != "java.lang.$simple") return "java.lang."
            implicit.remove(simple)
        }
        if (implicit.isEmpty()) return ""
        val peers = implicit.mapTo(linkedSetOf()) { "$pkg.$it" }
        return if (Forge1192NativeOwnerCensus.conflict(root, peers, closedJavaTree = true) == null) "" else "java.lang."
    }

    private fun writer(gen: String, name: String, registration: String?, description: String,
                       prefix: String, inlineFormats: Boolean): String {
        // The only enclosing local used inside run is gen. Generate fresh
        // symbols here, never by replacing text inside user expressions.
        fun fresh(base: String) = if (base == gen) base + "1192" else base
        val output = fresh("output")
        val dataFormat = fresh("dataFormat")
        val packDescription = fresh("packDescription")
        val resourceFormat = fresh("resourceFormat")
        // A local map reads the server version before constructing the section.
        // In the inline form it is the last argument, after description and client.
        val server = "private final int $dataFormat = net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(com.mojang.bridge.game.PackType.DATA);"
        val title = "private final net.minecraft.network.chat.Component $packDescription = $description;"
        val client = "private final int $resourceFormat = net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(com.mojang.bridge.game.PackType.RESOURCE);"
        val initializers = if (inlineFormats) listOf(title, client, server) else listOf(server, title, client)
        return """
            net.minecraft.data.DataProvider $name = new net.minecraft.data.DataProvider() {
                ${initializers[0]}
                ${initializers[1]}
                ${initializers[2]}

                @${prefix}Override public ${prefix}String getName() { return "Pack Metadata"; }

                @${prefix}Override public void run(net.minecraft.data.CachedOutput $output) throws java.io.IOException {
                    $writerName($output, () -> $gen.getOutputFolder().resolve("pack.mcmeta"), $packDescription, $resourceFormat, $dataFormat);
                }
            };
        """.trimIndent() + (registration?.let { "\n$it" } ?: "")
    }

    private fun nativeWriter(): String = """
        private static void $writerName(net.minecraft.data.CachedOutput output, java.util.function.Supplier<java.nio.file.Path> metadataFile,
                net.minecraft.network.chat.Component packDescription, int resourceFormat, int dataFormat) throws java.io.IOException {
        var pack = new com.google.gson.JsonObject();
        pack.add("description", net.minecraft.network.chat.Component.Serializer.toJsonTree(packDescription));
        pack.addProperty("pack_format", resourceFormat);
        pack.addProperty("forge:data_pack_format", dataFormat);
        var format = net.minecraft.server.packs.metadata.pack.PackMetadataSection.SERIALIZER.fromJson(pack);
        if (!net.minecraft.network.chat.Component.Serializer.toJsonTree(format.getDescription())
                .equals(net.minecraft.network.chat.Component.Serializer.toJsonTree(packDescription))
                || format.getPackFormat(net.minecraft.server.packs.PackType.CLIENT_RESOURCES) != resourceFormat
                || format.getPackFormat(net.minecraft.server.packs.PackType.SERVER_DATA) != dataFormat) {
            throw new java.io.IOException("Native Forge pack metadata did not round-trip");
        }
        var contents = new com.google.gson.JsonObject();
        contents.add(net.minecraft.server.packs.metadata.pack.PackMetadataSection.SERIALIZER.getMetadataSectionName(), pack);
        net.minecraft.data.DataProvider.saveStable(output, contents, metadataFile.get());
        }
    """.trimIndent()
}
