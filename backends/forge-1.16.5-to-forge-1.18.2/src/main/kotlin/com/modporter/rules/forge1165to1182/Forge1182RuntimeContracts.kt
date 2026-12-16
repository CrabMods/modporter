package com.modporter.rules.forge1165to1182

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path

/** Normalize Forge data, configuration and Brigadier wire contracts after type migration. */
internal class Forge1182RuntimeContracts : ProjectScopedPass {
    override val name = "Forge 1.18.2 resource and command contracts"
    override val order = 41
    override val registeredRuleIds = setOf("forge1182.loot-modifier-type", "forge1182.empty-config-comment",
        "forge1182.brigadier-string", "forge1182.config-map-rebuild")
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun stringParsers(cu: CompilationUnit): Set<String> {
        if (cu.imports.none { it.nameAsString in setOf("com.mojang.brigadier.arguments.ArgumentType",
                "com.mojang.brigadier.arguments") } || cu.imports.none { it.nameAsString == "net.minecraft.commands.Commands" }) {
            return emptySet()
        }
        return cu.findAll(ClassOrInterfaceDeclaration::class.java).mapNotNull { cls ->
            if (!cls.isPrivate || !cls.isStatic ||
                cls.implementedTypes.none { it.asString() == "ArgumentType<String>" }) return@mapNotNull null
            val method = cls.getMethodsByName("parse").singleOrNull() ?: return@mapNotNull null
            val param = method.parameters.singleOrNull() ?: return@mapNotNull null
            if (param.typeAsString != "StringReader" || method.typeAsString != "String") return@mapNotNull null
            val stmt = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return@mapNotNull null
            val invoke = stmt.expression.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            if (invoke.nameAsString != "readString" || invoke.arguments.isNotEmpty() ||
                invoke.scope.orElse(null)?.toString() != param.nameAsString ||
                cls.getMethodsByName("listSuggestions").none { it.parameters.size == 2 }) return@mapNotNull null
            cls.nameAsString
        }.toSet()
    }

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val writes = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        fun record(file: Path, rule: String, detail: String) {
            changes += Change(project.relativize(file), 1, name, "", detail, Confidence.HIGH, rule)
        }
        val files = Forge1165JavaLayout.javaFiles(project)
        val registered = mutableSetOf<String>()
        val declaredIds = mutableSetOf<String>()
        for (file in files) {
            val text = Forge1165JavaLayout.readUtf8(file)
            val modifier = "GlobalLootModifierSerializer" in text
            if (!modifier && "ArgumentType<String>" !in text && !("ForgeConfigSpec" in text && ".comment(" in text)) continue
            val cu = parser.parse(text).result.orElse(null) ?: continue
            val rules = linkedSetOf<String>()
            val args = stringParsers(cu)
            val config = cu.imports.any { it.nameAsString == "net.minecraftforge.common.ForgeConfigSpec" }
            val loot = modifier && cu.imports.any { it.nameAsString == "net.minecraftforge.common.loot.GlobalLootModifierSerializer" }
            for (method in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)) {
                if (!loot || method.parameters.none { "Register<GlobalLootModifierSerializer" in it.typeAsString }) continue
                for (call in method.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "setRegistryName" || call.arguments.size != 1 ||
                        call.scope.orElse(null) !is ObjectCreationExpr) continue
                    val id = call.arguments[0] as? ObjectCreationExpr ?: continue
                    if (id.type.nameAsString != "ResourceLocation") continue
                    val suffix = (id.arguments.lastOrNull() as? StringLiteralExpr)?.asString() ?: continue
                    if (id.arguments.size == 1 && ':' in suffix) registered += suffix
                    if (id.arguments.size != 2) continue
                    when (val ns = id.arguments[0]) {
                        is StringLiteralExpr -> registered += ns.asString() + ":" + suffix
                        else -> declaredIds += ns.toString() + ":" + suffix
                    }
                }
            }
            if (args.isNotEmpty()) {
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "argument" || call.arguments.size != 2 ||
                        call.scope.orElse(null)?.toString() != "Commands") continue
                    val ctor = call.arguments[1] as? ObjectCreationExpr ?: continue
                    if (ctor.type.asString() !in args || ctor.anonymousClassBody.isPresent) continue
                    // Only the parser crosses the network. The original object still supplies
                    // server-side completions, including constructor-specific suggestions.
                    val replaced = call.clone()
                    replaced.setArgument(1, parser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                        "com.mojang.brigadier.arguments.StringArgumentType.string()").result.get())
                    val suppliers = parser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                        "$ctor::listSuggestions").result.orElse(null) ?: continue
                    if (call.replace(MethodCallExpr(replaced, "suggests").addArgument(suppliers))) rules += "forge1182.brigadier-string"
                }
            }
            if (config) {
                for (call in cu.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "comment" || call.arguments.size != 1 ||
                        (call.arguments[0] as? StringLiteralExpr)?.asString()?.isBlank() != true) continue
                    val scope = call.scope.orElse(null) ?: continue
                    val owner = call.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: continue
                    if (owner.parameters.none { it.typeAsString == "ForgeConfigSpec.Builder" && it.nameAsString == scope.toString() }) continue
                    if (call.replace(scope.clone())) rules += "forge1182.empty-config-comment"
                }
            }
            if (rules.isNotEmpty()) {
                val updated = cu.toString()
                if (!parser.parse(updated).isSuccessful) errors += "Changed Java failed to parse: " + project.relativize(file)
                writes[file] = updated
                rules.forEach { record(file, it, it) }
            }
        }
        // A config reload and a lifecycle listener can rebuild the same tables
        // on different threads. Serialize the entire clear/populate transaction.
        val reloads = mutableSetOf<Pair<String, String>>()
        for (file in files) {
            val text = Forge1165JavaLayout.readUtf8(file)
            if ("net.minecraftforge.fml.event.config.ModConfigEvent" !in text) continue
            val cu = parser.parse(text).result.orElse(null) ?: continue
            val imports = cu.imports.filter { !it.isAsterisk && !it.isStatic }
                .associate { it.name.identifier to it.nameAsString }
            for (method in cu.types.flatMap { it.methods }) {
                if (method.parameters.singleOrNull()?.typeAsString?.substringAfterLast('.') != "ModConfigEvent") continue
                for (call in method.findAll(MethodCallExpr::class.java)) {
                    val owner = call.scope.orElse(null)?.toString() ?: continue
                    if (call.arguments.isNotEmpty() || owner !in imports || call.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt) continue
                    reloads += imports.getValue(owner) to call.nameAsString
                }
            }
        }
        if (reloads.isNotEmpty()) for (file in files) {
            val simple = file.fileName.toString().removeSuffix(".java")
            if (reloads.none { it.first.substringAfterLast('.') == simple }) continue
            val cu = parser.parse(writes[file] ?: Forge1165JavaLayout.readUtf8(file)).result.orElse(null) ?: continue
            val pkg = cu.packageDeclaration.orElse(null)?.nameAsString ?: continue
            val cls = cu.getClassByName(simple).orElse(null) ?: continue
            val tables = cls.fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }
                .filter { v -> (v.initializer.orElse(null) as? ObjectCreationExpr)?.type?.nameAsString == "HashMap" }
                .mapTo(mutableSetOf()) { it.nameAsString }
            for (method in cls.methods) {
                if (("$pkg.$simple" to method.nameAsString) !in reloads || !method.type.isVoidType ||
                    !method.isStatic || method.isSynchronized || method.parameters.isNotEmpty()) continue
                val uses = method.findAll(MethodCallExpr::class.java).groupBy { it.scope.orElse(null)?.toString() }
                if (tables.none { table ->
                    val names = uses[table].orEmpty().map { it.nameAsString }
                    "clear" in names && "computeIfAbsent" in names
                }) continue
                method.setSynchronized(true)
                writes[file] = cu.toString()
                record(file, "forge1182.config-map-rebuild", method.nameAsString)
            }
        }
        if (declaredIds.isNotEmpty()) {
            for (file in files) {
                val pending = declaredIds.filter { it.substringBefore(':').substringBeforeLast('.') == file.fileName.toString().removeSuffix(".java") }
                if (pending.isEmpty()) continue
                val cu = parser.parse(Forge1165JavaLayout.readUtf8(file)).result.orElse(null) ?: continue
                for (field in cu.types.flatMap { it.fields }.filter { it.isStatic && it.isFinal }.flatMap { it.variables }) {
                    val domain = (field.initializer.orElse(null) as? StringLiteralExpr)?.asString() ?: continue
                    pending.filter { it.substringBefore(':').substringAfterLast('.') == field.nameAsString }
                        .forEach { registered += domain + ":" + it.substringAfter(':') }
                }
            }
        }
        for (root in Forge1165JavaLayout.resourceRoots(project)) {
            val index = root.resolve("data/forge/loot_modifiers/global_loot_modifiers.json")
            if (!Files.isRegularFile(index)) continue
            val list = runCatching { Json.parseToJsonElement(Files.readString(index)).jsonObject["entries"]?.jsonArray }.getOrNull() ?: continue
            for (entry in list) {
                val id = (entry as? JsonPrimitive)?.content ?: continue
                if (id !in registered || !id.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")) || ".." in id) continue
                val p = root.resolve("data/" + id.substringBefore(':') + "/loot_modifiers/" + id.substringAfter(':') + ".json")
                if (!Files.isRegularFile(p) || !p.toRealPath().startsWith(root.toRealPath())) continue
                val doc = Json.parseToJsonElement(Files.readString(p)).jsonObject
                if ("type" in doc || doc["conditions"] !is JsonArray) continue
                val conditions = doc.getValue("conditions").jsonArray.map { value ->
                    val cond = value as? JsonObject ?: return@map value
                    val pred = cond["predicate"] as? JsonObject ?: return@map value
                    val item = pred["item"] as? JsonPrimitive ?: return@map value
                    if (cond["condition"] != JsonPrimitive("minecraft:match_tool") || "items" in pred || !item.isString) return@map value
                    JsonObject(cond + ("predicate" to JsonObject((pred - "item") + ("items" to JsonArray(listOf(item))))))
                }
                writes[p] = JsonObject(doc + ("type" to JsonPrimitive(id)) + ("conditions" to JsonArray(conditions))).toString() + "\n"
                record(p, "forge1182.loot-modifier-type", id)
            }
        }
        if (apply && errors.isEmpty()) writes.forEach { (p, data) -> Files.writeString(p, data) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors, registeredRuleIds = registeredRuleIds)
    }
}
