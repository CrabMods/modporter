package com.modporter.rules.forge1122to189

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1122to189.Forge1122BackportNameResolution.RefusalCategory
import java.nio.file.Path

/**
 * Project-wide SDK-verified rewriters for Forge 1.12.2 `@Config` / `ConfigManager.sync`
 * and `@Mod.EventBusSubscriber` -> Forge 1.8.9 `net.minecraftforge.common.config.Configuration`
 * and `MinecraftForge.EVENT_BUS.register(...)` bridges.
 *
 * Strictly fail-closed on unsupported `@Config` shapes (non-INSTANCE type, unsupported field
 * types like Map/Enum/List, missing initializers, ambiguous @Mod classes) and unsupported
 * `@Mod.EventBusSubscriber` shapes (non-static @SubscribeEvent methods, RegistryEvent /
 * ModelRegistryEvent listeners, unknown sides, inaccessible host classes).
 */
internal object Forge1122AnnotationAndConfigRewriter {
    const val RULE_ANNOTATION_CONFIG = "forge1122-189.config.annotation-config"
    const val RULE_EVENT_BUS_SUBSCRIBER = "forge1122-189.fml.event-bus-subscriber"

    val REGISTERED_RULE_IDS = setOf(
        RULE_ANNOTATION_CONFIG,
        RULE_EVENT_BUS_SUBSCRIBER,
    )

    private data class ModEntry(
        val file: Path,
        val relFile: Path,
        val cu: CompilationUnit,
        val cls: ClassOrInterfaceDeclaration,
        val pkg: String,
    )

    private data class LoweredConfig(
        val classFqn: String,
        val customName: String?,
        val relFile: Path,
    )

    private data class LoweredSubscriber(
        val bridgeFqn: String,
        val sideGuard: String?, // null = BOTH, "CLIENT", "SERVER"
        val relFile: Path,
    )

    private data class ConfigFieldBinding(
        val targetExpr: String,
        val javaType: String,
        val defaultExpr: String,
        val propName: String,
        val category: String,
        val comment: String,
        val minInt: String?,
        val maxInt: String?,
        val minDouble: String?,
        val maxDouble: String?,
    )

    data class Output(
        val dirtyFiles: Set<Path>,
        val changes: List<Change>,
        val refusals: List<RuleRefusal>,
    )

    private val SUPPORTED_CONFIG_TYPES = setOf(
        "boolean", "int", "float", "double", "String", "java.lang.String",
        "String[]", "java.lang.String[]", "int[]", "double[]", "boolean[]",
    )

    private val CONFIG_FIELD_ANN_SIMPLE_NAMES = setOf(
        "Name", "Comment", "RangeInt", "RangeDouble", "LangKey",
        "RequiresMcRestart", "RequiresWorldRestart", "SlidingOption", "Ignore",
    )

    fun rewriteProject(
        project: Path,
        parsedUnits: Map<Path, Pair<String, CompilationUnit>>,
        sdkContext: Forge1122BackportSdkContext,
    ): Output {
        val targetIndex = sdkContext.targetIndex ?: return Output(emptySet(), emptyList(), emptyList())
        val dirtyFiles = linkedSetOf<Path>()
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()

        val modEntries = findModEntries(project, parsedUnits)
        val loweredConfigs = mutableListOf<LoweredConfig>()
        val loweredSubscribers = mutableListOf<LoweredSubscriber>()

        val hasConfigSdk = targetIndex.has("net.minecraftforge.common.config.Configuration") &&
            targetIndex.publicMethod("net.minecraftforge.common.config.Configuration", "save", "()") != null &&
            targetIndex.publicMethod("net.minecraftforge.common.config.Configuration", "load", "()") != null
        val hasEventBusSdk = targetIndex.publicField("net.minecraftforge.common.MinecraftForge", "EVENT_BUS") != null &&
            targetIndex.publicMethod("net.minecraftforge.fml.common.eventhandler.EventBus", "register", "(Ljava/lang/Object;)") != null

        // 1. Lower `@Config` annotated classes
        if (hasConfigSdk) {
            for ((file, pair) in parsedUnits) {
                val cu = pair.second
                val relFile = project.relativize(file)
                if (lowerConfigClassesInUnit(relFile, cu, modEntries, loweredConfigs, changes, refusals)) {
                    dirtyFiles.add(file)
                }
            }
        }

        // 2. Rewrite `ConfigManager.sync(modid, Config.Type.INSTANCE)` calls across all CUs
        for ((file, pair) in parsedUnits) {
            val cu = pair.second
            val relFile = project.relativize(file)
            if (rewriteConfigManagerSync(relFile, cu, loweredConfigs, changes, refusals)) {
                dirtyFiles.add(file)
            }
        }

        // 3. Lower `@Mod.EventBusSubscriber` classes
        if (hasEventBusSdk) {
            for ((file, pair) in parsedUnits) {
                val cu = pair.second
                val relFile = project.relativize(file)
                if (lowerEventBusSubscribersInUnit(relFile, cu, modEntries, loweredSubscribers, changes, refusals)) {
                    dirtyFiles.add(file)
                }
            }
        }

        // 4. Inject config init (first) and EventBus bridge registration (second) into the unique @Mod's preInit
        if ((loweredConfigs.isNotEmpty() || loweredSubscribers.isNotEmpty()) && refusals.isEmpty()) {
            val mod = modEntries.singleOrNull()
            if (mod != null) {
                injectIntoPreInit(mod, loweredConfigs, loweredSubscribers, changes)
                dirtyFiles.add(mod.file)
            }
        }

        return Output(dirtyFiles, changes, refusals)
    }

    private fun findModEntries(
        project: Path,
        parsedUnits: Map<Path, Pair<String, CompilationUnit>>,
    ): List<ModEntry> {
        val out = mutableListOf<ModEntry>()
        for ((file, pair) in parsedUnits) {
            val cu = pair.second
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (cls.isInterface || cls.isAbstract) continue
                val hasModAnn = cls.annotations.any { isModAnnotation(it, cu) }
                if (hasModAnn) {
                    out += ModEntry(file, project.relativize(file), cu, cls, pkg)
                }
            }
        }
        return out
    }

    private fun isModAnnotation(ann: AnnotationExpr, cu: CompilationUnit): Boolean {
        val name = ann.nameAsString
        if (name == "net.minecraftforge.fml.common.Mod") return true
        if (name != "Mod") return false
        return cu.imports.any {
            !it.isStatic && (it.nameAsString == "net.minecraftforge.fml.common.Mod" ||
                (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common"))
        }
    }

    private fun isConfigAnnotation(ann: AnnotationExpr, cu: CompilationUnit): Boolean {
        val name = ann.nameAsString
        if (name == "net.minecraftforge.common.config.Config") return true
        if (name != "Config") return false
        return cu.imports.any {
            !it.isStatic && (it.nameAsString == "net.minecraftforge.common.config.Config" ||
                (it.isAsterisk && it.nameAsString == "net.minecraftforge.common.config"))
        }
    }

    private fun isConfigNestedAnnotation(ann: AnnotationExpr, cu: CompilationUnit): String? {
        val name = ann.nameAsString
        if (name.startsWith("net.minecraftforge.common.config.Config.")) {
            return name.removePrefix("net.minecraftforge.common.config.Config.")
        }
        if (name.startsWith("Config.")) {
            val simple = name.removePrefix("Config.")
            val hasConfigImp = cu.imports.any {
                !it.isStatic && (it.nameAsString == "net.minecraftforge.common.config.Config" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.common.config"))
            }
            if (hasConfigImp && simple in CONFIG_FIELD_ANN_SIMPLE_NAMES) return simple
        }
        if (name in CONFIG_FIELD_ANN_SIMPLE_NAMES) {
            val imported = cu.imports.any {
                !it.isStatic && (it.nameAsString == "net.minecraftforge.common.config.Config.$name" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.common.config.Config"))
            }
            if (imported) return name
        }
        return null
    }

    private fun isEventBusSubscriberAnnotation(ann: AnnotationExpr, cu: CompilationUnit): Boolean {
        val name = ann.nameAsString
        if (name == "net.minecraftforge.fml.common.Mod.EventBusSubscriber") return true
        if (name == "Mod.EventBusSubscriber") {
            return cu.imports.any {
                !it.isStatic && (it.nameAsString == "net.minecraftforge.fml.common.Mod" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common"))
            }
        }
        if (name == "EventBusSubscriber") {
            return cu.imports.any {
                !it.isStatic && (it.nameAsString == "net.minecraftforge.fml.common.Mod.EventBusSubscriber" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common.Mod"))
            }
        }
        return false
    }

    private fun lowerConfigClassesInUnit(
        relFile: Path,
        cu: CompilationUnit,
        modEntries: List<ModEntry>,
        loweredConfigs: MutableList<LoweredConfig>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        var modified = false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val configAnn = cls.annotations.firstOrNull { isConfigAnnotation(it, cu) } ?: continue
            val line = configAnn.begin.map { it.line }.orElse(1)

            if (modEntries.size != 1) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                    RefusalCategory.AMBIGUOUS_TARGET,
                    "Lowering @Config requires exactly one @Mod class in the project (found ${modEntries.size})",
                )
                continue
            }
            val mod = modEntries.single()
            if (!cls.isTopLevelType || !cls.isPublic || cls.isInterface || cls.isAbstract || (pkg.isEmpty() && mod.pkg.isNotEmpty())) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Only top-level public concrete @Config classes accessible from @Mod can be lowered losslessly to Forge 1.8.9 Configuration",
                )
                continue
            }

            var rootCategory = "general"
            var customName: String? = null
            var unsupportedAnn = false
            when (configAnn) {
                is NormalAnnotationExpr -> {
                    for (pair in configAnn.pairs) {
                        when (pair.nameAsString) {
                            "modid" -> Unit
                            "type" -> {
                                val t = pair.value.toString().trim()
                                if (t != "Config.Type.INSTANCE" && t != "Type.INSTANCE" &&
                                    t != "net.minecraftforge.common.config.Config.Type.INSTANCE"
                                ) {
                                    unsupportedAnn = true
                                    refusals += Forge1122BackportNameResolution.refusal(
                                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                                        RefusalCategory.NON_LOSSLESS_FEATURE,
                                        "Unsupported @Config(type = $t); only Config.Type.INSTANCE is supported",
                                    )
                                }
                            }
                            "category" -> {
                                val lit = pair.value as? StringLiteralExpr
                                if (lit == null) {
                                    unsupportedAnn = true
                                    refusals += Forge1122BackportNameResolution.refusal(
                                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                                        RefusalCategory.NON_LOSSLESS_FEATURE,
                                        "Non-literal @Config(category = ${pair.value}) cannot be lowered statically",
                                    )
                                } else {
                                    rootCategory = lit.asString()
                                }
                            }
                            "name" -> {
                                val lit = pair.value as? StringLiteralExpr
                                if (lit == null) {
                                    unsupportedAnn = true
                                    refusals += Forge1122BackportNameResolution.refusal(
                                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                                        RefusalCategory.NON_LOSSLESS_FEATURE,
                                        "Non-literal @Config(name = ${pair.value}) cannot be lowered statically",
                                    )
                                } else {
                                    customName = lit.asString()
                                }
                            }
                            else -> {
                                unsupportedAnn = true
                                refusals += Forge1122BackportNameResolution.refusal(
                                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                                    RefusalCategory.NON_LOSSLESS_FEATURE,
                                    "Unsupported @Config attribute '${pair.nameAsString}'",
                                )
                            }
                        }
                    }
                }
                else -> {
                    unsupportedAnn = true
                    refusals += Forge1122BackportNameResolution.refusal(
                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Unsupported @Config annotation form '${configAnn}'",
                    )
                }
            }
            if (unsupportedAnn) continue

            // Collect nested static category classes declared inside this @Config class
            val nestedClasses = cls.members.filterIsInstance<ClassOrInterfaceDeclaration>()
                .filter { it.isStatic && !it.isInterface && !it.isAbstract }
                .associateBy { it.nameAsString }

            val bindings = mutableListOf<ConfigFieldBinding>()
            val annsToRemove = mutableListOf<AnnotationExpr>()
            var fieldError = false

            // Also strip class-level `@Config.*` annotations (e.g. `@Config.LangKey`, `@Config.Comment`) on cls and nested category classes
            for (ann in cls.annotations) {
                if (isConfigNestedAnnotation(ann, cu) != null) annsToRemove += ann
            }

            for (fd in cls.fields) {
                if (!fd.isStatic || !fd.isPublic) continue
                val fieldAnns = fd.annotations.mapNotNull { ann -> isConfigNestedAnnotation(ann, cu)?.let { ann to it } }
                if (fieldAnns.any { it.second == "Ignore" }) {
                    annsToRemove += fieldAnns.map { it.first }
                    continue
                }
                val typeStr = fd.elementType.asString().replace(" ", "")

                // Check nested sub-category object (e.g. `public static final ServerConfig server = new ServerConfig();`)
                val nestedCls = nestedClasses[typeStr]
                if (nestedCls != null && fd.variables.size == 1 && fd.variables[0].initializer.orElse(null) is ObjectCreationExpr) {
                    val v = fd.variables[0]
                    val subName = extractConfigName(fieldAnns) ?: v.nameAsString
                    val subCat = if (rootCategory.isEmpty()) subName.lowercase() else "$rootCategory.${subName.lowercase()}"
                    annsToRemove += fieldAnns.map { it.first }
                    for (ann in nestedCls.annotations) {
                        if (isConfigNestedAnnotation(ann, cu) != null) annsToRemove += ann
                    }
                    for (subFd in nestedCls.fields) {
                        if (subFd.isStatic || !subFd.isPublic) continue
                        val subAnns = subFd.annotations.mapNotNull { ann -> isConfigNestedAnnotation(ann, cu)?.let { ann to it } }
                        if (subAnns.any { it.second == "Ignore" }) {
                            annsToRemove += subAnns.map { it.first }
                            continue
                        }
                        if (subFd.isFinal) {
                            fieldError = true
                            refusals += Forge1122BackportNameResolution.refusal(
                                Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile,
                                subFd.begin.map { it.line }.orElse(line),
                                RefusalCategory.NON_LOSSLESS_FEATURE,
                                "Nested @Config field '${subFd.variables.firstOrNull()?.nameAsString}' is final and cannot be bound",
                            )
                            continue
                        }
                        if (!extractBinding(subFd, "${v.nameAsString}.", subCat, subAnns, relFile, bindings, refusals)) {
                            fieldError = true
                        } else {
                            annsToRemove += subAnns.map { it.first }
                        }
                    }
                    continue
                }

                // Only skip static final primitive/String/Logger constants (e.g. MODID); refuse final Map / external sub-category objects!
                if (fd.isFinal) {
                    val baseType = typeStr.substringBefore('<')
                    val allowedConst = baseType in setOf(
                        "boolean", "byte", "short", "int", "long", "float", "double", "char",
                        "String", "java.lang.String", "Logger", "org.apache.logging.log4j.Logger",
                    )
                    if (fieldAnns.isNotEmpty() || !allowedConst) {
                        fieldError = true
                        refusals += Forge1122BackportNameResolution.refusal(
                            Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile,
                            fd.begin.map { it.line }.orElse(line),
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Final field '${fd.variables.firstOrNull()?.nameAsString}' of type '$typeStr' in @Config class cannot be lowered losslessly",
                        )
                    }
                    continue
                }

                val topCat = if (rootCategory.isEmpty()) "general" else rootCategory
                if (!extractBinding(fd, "", topCat, fieldAnns, relFile, bindings, refusals)) {
                    fieldError = true
                } else {
                    annsToRemove += fieldAnns.map { it.first }
                }
            }

            if (fieldError) continue
            if (bindings.isEmpty()) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "@Config class '${cls.nameAsString}' declares no supported public static config fields",
                )
                continue
            }

            // Emit Forge 1.8.9 `net.minecraftforge.common.config.Configuration` backing fields & init/sync methods!
            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    "private static net.minecraftforge.common.config.Configuration modporterConfig;"
                )
            )
            val syncStmts = mutableListOf<String>()
            syncStmts += "if (modporterConfig == null) return;"
            for ((idx, b) in bindings.withIndex()) {
                val defField = "modporterDefault_$idx"
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        "private static final ${b.javaType} $defField = ${b.defaultExpr};"
                    )
                )
                val pname = javaStringLiteral(b.propName)
                val cat = javaStringLiteral(b.category)
                val comm = javaStringLiteral(b.comment)
                val readExpr = when (b.javaType) {
                    "boolean" -> "modporterConfig.getBoolean($pname, $cat, $defField, $comm)"
                    "int" -> {
                        val minV = b.minInt ?: "Integer.MIN_VALUE"
                        val maxV = b.maxInt ?: "Integer.MAX_VALUE"
                        "modporterConfig.getInt($pname, $cat, $defField, $minV, $maxV, $comm)"
                    }
                    "float" -> {
                        val minV = b.minDouble?.let { "(float) ($it)" } ?: "-Float.MAX_VALUE"
                        val maxV = b.maxDouble?.let { "(float) ($it)" } ?: "Float.MAX_VALUE"
                        "modporterConfig.getFloat($pname, $cat, $defField, $minV, $maxV, $comm)"
                    }
                    "double" -> {
                        val minV = b.minDouble ?: "-Double.MAX_VALUE"
                        val maxV = b.maxDouble ?: "Double.MAX_VALUE"
                        "modporterConfig.get($cat, $pname, $defField, $comm, $minV, $maxV).getDouble($defField)"
                    }
                    "String", "java.lang.String" -> "modporterConfig.getString($pname, $cat, $defField, $comm)"
                    "String[]", "java.lang.String[]" -> "modporterConfig.getStringList($pname, $cat, $defField, $comm)"
                    "int[]" -> "modporterConfig.get($cat, $pname, $defField, $comm).getIntList()"
                    "double[]" -> "modporterConfig.get($cat, $pname, $defField, $comm).getDoubleList()"
                    "boolean[]" -> "modporterConfig.get($cat, $pname, $defField, $comm).getBooleanList()"
                    else -> error("Unreachable config type: ${b.javaType}")
                }
                syncStmts += "${b.targetExpr} = $readExpr;"
            }
            syncStmts += "if (modporterConfig.hasChanged()) { modporterConfig.save(); }"

            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    """public static void modporterInitConfig(java.io.File file) {
                        |    modporterConfig = new net.minecraftforge.common.config.Configuration(file);
                        |    modporterConfig.load();
                        |    modporterSyncConfig();
                        |}""".trimMargin()
                )
            )
            cls.addMember(
                StaticJavaParser.parseBodyDeclaration(
                    "public static void modporterSyncConfig() {\n    ${syncStmts.joinToString("\n    ")}\n}"
                )
            )

            // Remove @Config and @Config.* annotations
            configAnn.remove()
            for (ann in annsToRemove) ann.remove()
            cleanupConfigImports(cu)

            val fqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
            loweredConfigs += LoweredConfig(fqn, customName, relFile)
            changes += Change(
                relFile, line,
                "Lower @Config class ${cls.nameAsString} (${bindings.size} field(s)) to Forge 1.8.9 Configuration",
                "@Config", "modporterInitConfig/modporterSyncConfig", Confidence.HIGH, RULE_ANNOTATION_CONFIG,
            )
            modified = true
        }
        return modified
    }

    private fun extractBinding(
        fd: FieldDeclaration,
        targetPrefix: String,
        category: String,
        fieldAnns: List<Pair<AnnotationExpr, String>>,
        relFile: Path,
        bindings: MutableList<ConfigFieldBinding>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        val line = fd.begin.map { it.line }.orElse(1)
        val typeStr = fd.elementType.asString().replace(" ", "")
        if (typeStr !in SUPPORTED_CONFIG_TYPES) {
            refusals += Forge1122BackportNameResolution.refusal(
                Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                RefusalCategory.NON_LOSSLESS_FEATURE,
                "Unsupported @Config field type '$typeStr' has no lossless automatic Forge 1.8.9 Configuration binding",
            )
            return false
        }
        val customPropName = extractConfigName(fieldAnns)
        val comment = extractConfigComment(fieldAnns)
        val (minInt, maxInt) = extractRange(fieldAnns, "RangeInt")
        val (minDouble, maxDouble) = extractRange(fieldAnns, "RangeDouble")

        for (v in fd.variables) {
            val init = v.initializer.orElse(null)
            if (init == null) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "@Config field '${v.nameAsString}' has no explicit default initializer expression",
                )
                return false
            }
            val defaultExpr = if (typeStr.endsWith("[]") && init is ArrayInitializerExpr) {
                "new $typeStr $init"
            } else {
                init.toString()
            }
            bindings += ConfigFieldBinding(
                targetExpr = "$targetPrefix${v.nameAsString}",
                javaType = typeStr,
                defaultExpr = defaultExpr,
                propName = customPropName ?: v.nameAsString,
                category = category,
                comment = comment,
                minInt = minInt,
                maxInt = maxInt,
                minDouble = minDouble,
                maxDouble = maxDouble,
            )
        }
        return true
    }

    private fun extractConfigName(anns: List<Pair<AnnotationExpr, String>>): String? {
        val ann = anns.firstOrNull { it.second == "Name" }?.first ?: return null
        return when (ann) {
            is SingleMemberAnnotationExpr -> (ann.memberValue as? StringLiteralExpr)?.asString()
            is NormalAnnotationExpr -> (ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.asString()
            else -> null
        }
    }

    private fun extractConfigComment(anns: List<Pair<AnnotationExpr, String>>): String {
        val ann = anns.firstOrNull { it.second == "Comment" }?.first ?: return ""
        val expr = when (ann) {
            is SingleMemberAnnotationExpr -> ann.memberValue
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return ""
        return when (expr) {
            is StringLiteralExpr -> expr.asString()
            is ArrayInitializerExpr -> expr.values.mapNotNull { (it as? StringLiteralExpr)?.asString() }.joinToString("\n")
            else -> ""
        }
    }

    private fun extractRange(anns: List<Pair<AnnotationExpr, String>>, kind: String): Pair<String?, String?> {
        val ann = anns.firstOrNull { it.second == kind }?.first as? NormalAnnotationExpr ?: return null to null
        val minVal = ann.pairs.firstOrNull { it.nameAsString == "min" }?.value?.toString()
        val maxVal = ann.pairs.firstOrNull { it.nameAsString == "max" }?.value?.toString()
        return minVal to maxVal
    }

    private fun rewriteConfigManagerSync(
        relFile: Path,
        cu: CompilationUnit,
        loweredConfigs: List<LoweredConfig>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        var modified = false
        val importsConfigManager = cu.imports.any {
            !it.isStatic && (it.nameAsString == "net.minecraftforge.common.config.ConfigManager" ||
                (it.isAsterisk && it.nameAsString == "net.minecraftforge.common.config"))
        }

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString != "sync") continue
            val scopeStr = call.scope.map { it.toString() }.orElse("")
            val isConfigMgr = scopeStr == "net.minecraftforge.common.config.ConfigManager" ||
                (scopeStr == "ConfigManager" && importsConfigManager)
            if (!isConfigMgr) continue

            val line = call.begin.map { it.line }.orElse(1)
            val parent = call.parentNode.orElse(null)
            if (call.arguments.size != 2 || parent !is ExpressionStmt) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "ConfigManager.sync call outside statement context or with unsupported signature cannot be lowered",
                )
                continue
            }
            val typeArg = call.getArgument(1).toString().trim()
            if (typeArg != "Config.Type.INSTANCE" && typeArg != "Type.INSTANCE" &&
                typeArg != "net.minecraftforge.common.config.Config.Type.INSTANCE"
            ) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "ConfigManager.sync with type '$typeArg' is unsupported (only Config.Type.INSTANCE is supported)",
                )
                continue
            }
            if (loweredConfigs.isEmpty()) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_CONFIG_ANNOTATION, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "ConfigManager.sync found, but no lowered @Config class exists in the project",
                )
                continue
            }
            val before = parent.toString()
            val replacement: Statement = if (loweredConfigs.size == 1) {
                StaticJavaParser.parseStatement("${loweredConfigs.single().classFqn}.modporterSyncConfig();")
            } else {
                val block = BlockStmt()
                for (cfg in loweredConfigs) {
                    block.addStatement(StaticJavaParser.parseStatement("${cfg.classFqn}.modporterSyncConfig();"))
                }
                block
            }
            parent.replace(replacement)
            changes += Change(
                relFile, line,
                "Rewrite ConfigManager.sync(..., Config.Type.INSTANCE) to Forge 1.8.9 Configuration sync",
                before, replacement.toString(), Confidence.HIGH, RULE_ANNOTATION_CONFIG,
            )
            modified = true
        }

        if (modified) {
            cleanupConfigImports(cu)
        } else if (loweredConfigs.isNotEmpty()) {
            val codeWithoutImports = cu.types.joinToString("\n") { it.toString() }
            if (!Regex("""\bConfigManager\b""").containsMatchIn(codeWithoutImports)) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && imp.nameAsString == "net.minecraftforge.common.config.ConfigManager") {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.remove()
                        changes += Change(
                            relFile, line,
                            "Remove unused net.minecraftforge.common.config.ConfigManager import after @Config lowering",
                            "import net.minecraftforge.common.config.ConfigManager;", "", Confidence.HIGH, RULE_ANNOTATION_CONFIG,
                        )
                        modified = true
                    }
                }
            }
        }
        return modified
    }

    private fun cleanupConfigImports(cu: CompilationUnit) {
        val codeWithoutImports = cu.types.joinToString("\n") { it.toString() }
        for (imp in cu.imports.toList()) {
            if (imp.isStatic) continue
            val name = imp.nameAsString
            if (name == "net.minecraftforge.common.config.Config" || name.startsWith("net.minecraftforge.common.config.Config.")) {
                val simple = name.substringAfterLast('.')
                if (imp.isAsterisk || !Regex("""\b${Regex.escape(simple)}\b""").containsMatchIn(codeWithoutImports)) {
                    imp.remove()
                }
            } else if (name == "net.minecraftforge.common.config.ConfigManager") {
                if (!Regex("""\bConfigManager\b""").containsMatchIn(codeWithoutImports)) {
                    imp.remove()
                }
            }
        }
    }

    private fun lowerEventBusSubscribersInUnit(
        relFile: Path,
        cu: CompilationUnit,
        modEntries: List<ModEntry>,
        loweredSubscribers: MutableList<LoweredSubscriber>,
        changes: MutableList<Change>,
        refusals: MutableList<RuleRefusal>,
    ): Boolean {
        var modified = false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val usedBridgeNames = hashSetOf<String>()

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            val subAnn = cls.annotations.firstOrNull { isEventBusSubscriberAnnotation(it, cu) } ?: continue
            val line = subAnn.begin.map { it.line }.orElse(1)

            if (modEntries.size != 1) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                    RefusalCategory.AMBIGUOUS_TARGET,
                    "Lowering @Mod.EventBusSubscriber requires exactly one @Mod class in the project (found ${modEntries.size})",
                )
                continue
            }
            val mod = modEntries.single()

            // Parse optional `value` (Side.CLIENT / Side.SERVER / BOTH) and refuse unknown params
            val (sideOk, parsedSideGuard) = parseEventBusSubscriberSide(subAnn, relFile, line, refusals)
            if (!sideOk) continue

            // Locate outermost enclosing class (`hostCls`) in this CU and check `@SideOnly` along the enclosing chain
            var hostCls = cls
            var sideOnlyGuard: String? = extractSideOnlyGuard(cls)
            while (hostCls.parentNode.orElse(null) is ClassOrInterfaceDeclaration) {
                hostCls = hostCls.parentNode.get() as ClassOrInterfaceDeclaration
                val encSide = extractSideOnlyGuard(hostCls)
                if (encSide != null) {
                    if (sideOnlyGuard != null && sideOnlyGuard != encSide) {
                        refusals += Forge1122BackportNameResolution.refusal(
                            Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Conflicting @SideOnly annotations ($sideOnlyGuard vs $encSide) on @Mod.EventBusSubscriber class '${cls.nameAsString}'",
                        )
                        sideOnlyGuard = "CONFLICT"
                        break
                    }
                    sideOnlyGuard = encSide
                }
            }
            if (sideOnlyGuard == "CONFLICT") continue
            if (parsedSideGuard != null && sideOnlyGuard != null && parsedSideGuard != sideOnlyGuard) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "Contradictory @SideOnly($sideOnlyGuard) and @Mod.EventBusSubscriber($parsedSideGuard) on '${cls.nameAsString}'",
                )
                continue
            }
            val sideGuard = parsedSideGuard ?: sideOnlyGuard

            val accessibleFromMod = ((pkg.isNotEmpty() && hostCls.isPublic) || pkg == mod.pkg)
            if (!accessibleFromMod || hostCls.isInterface) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                    RefusalCategory.SHADOWED_OWNER,
                    "@Mod.EventBusSubscriber host class '${hostCls.nameAsString}' is not accessible from @Mod class '${mod.cls.nameAsString}'",
                )
                continue
            }

            val subMethods = cls.methods.filter { m ->
                m.annotations.any { it.nameAsString == "SubscribeEvent" || it.nameAsString == "net.minecraftforge.fml.common.eventhandler.SubscribeEvent" }
            }
            if (subMethods.isEmpty()) {
                refusals += Forge1122BackportNameResolution.refusal(
                    Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                    RefusalCategory.NON_LOSSLESS_FEATURE,
                    "@Mod.EventBusSubscriber class '${cls.nameAsString}' has no direct @SubscribeEvent methods",
                )
                continue
            }

            var methodErr = false
            for (m in subMethods) {
                val mLine = m.begin.map { it.line }.orElse(line)
                if (!m.isStatic) {
                    methodErr = true
                    refusals += Forge1122BackportNameResolution.refusal(
                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, mLine,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Non-static @SubscribeEvent method '${m.nameAsString}' inside @Mod.EventBusSubscriber cannot be lowered losslessly",
                    )
                    continue
                }
                if (m.parameters.size != 1 || m.type.asString() != "void" || m.thrownExceptions.isNotEmpty()) {
                    methodErr = true
                    refusals += Forge1122BackportNameResolution.refusal(
                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, mLine,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "@SubscribeEvent method '${m.nameAsString}' must be void with 1 parameter and no checked throws",
                    )
                    continue
                }
                val pType = m.getParameter(0).type.asString()
                if ("RegistryEvent" in pType || "ModelRegistryEvent" in pType) {
                    methodErr = true
                    refusals += Forge1122BackportNameResolution.refusal(
                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, mLine,
                        RefusalCategory.UNSUPPORTED_LOADER_API,
                        "1.12.2 registry event subscriber '${m.nameAsString}($pType)' does not exist in Forge 1.8.9",
                    )
                }
            }
            if (methodErr) continue

            // Build public static final bridge class inside `hostCls` (JLS §6.6.1 allows calling private inner static methods!)
            var bridgeName = "ModPorterEventBridge_${cls.nameAsString}"
            var suffix = 1
            while (!usedBridgeNames.add(bridgeName) || hostCls.members.filterIsInstance<ClassOrInterfaceDeclaration>().any { it.nameAsString == bridgeName }) {
                bridgeName = "ModPorterEventBridge_${cls.nameAsString}_${suffix++}"
            }

            // Compute qualifier from inside `hostCls` to `cls`
            val qualifierParts = mutableListOf<String>()
            var cur: Node = cls
            while (cur is ClassOrInterfaceDeclaration) {
                qualifierParts.add(0, cur.nameAsString)
                if (cur === hostCls) break
                cur = cur.parentNode.orElse(null) ?: break
            }
            val targetQualifier = qualifierParts.joinToString(".")

            val bridgeClass = ClassOrInterfaceDeclaration(
                Modifier.createModifierList(Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC, Modifier.Keyword.FINAL),
                false,
                bridgeName,
            )
            for (m in subMethods) {
                val origAnn = m.annotations.first {
                    it.nameAsString == "SubscribeEvent" || it.nameAsString == "net.minecraftforge.fml.common.eventhandler.SubscribeEvent"
                }
                val bridgeMethod = MethodDeclaration()
                bridgeMethod.setModifiers(Modifier.Keyword.PUBLIC)
                bridgeMethod.setType("void")
                bridgeMethod.setName(m.nameAsString)
                bridgeMethod.addAnnotation(origAnn.clone())
                val param = m.getParameter(0)
                bridgeMethod.addParameter(param.type.clone(), "event")
                val body = BlockStmt()
                body.addStatement(StaticJavaParser.parseStatement("$targetQualifier.${m.nameAsString}(event);"))
                bridgeMethod.setBody(body)
                bridgeClass.addMember(bridgeMethod)
                origAnn.remove()
            }
            hostCls.addMember(bridgeClass)
            subAnn.remove()

            // Remove unused `Mod.EventBusSubscriber` import if no longer referenced in the CU
            val codeWithoutImports = cu.types.joinToString("\n") { it.toString() }
            for (imp in cu.imports.toList()) {
                if (!imp.isStatic && imp.nameAsString == "net.minecraftforge.fml.common.Mod.EventBusSubscriber" &&
                    !Regex("""\bEventBusSubscriber\b""").containsMatchIn(codeWithoutImports)
                ) {
                    imp.remove()
                }
            }

            val hostFqn = if (pkg.isEmpty()) hostCls.nameAsString else "$pkg.${hostCls.nameAsString}"
            loweredSubscribers += LoweredSubscriber("$hostFqn.$bridgeName", sideGuard, relFile)
            changes += Change(
                relFile, line,
                "Lower @Mod.EventBusSubscriber on ${cls.nameAsString} (${subMethods.size} handler(s)) to Forge 1.8.9 EventBus bridge $hostFqn.$bridgeName",
                "@Mod.EventBusSubscriber", "MinecraftForge.EVENT_BUS.register(new $hostFqn.$bridgeName())",
                Confidence.HIGH, RULE_EVENT_BUS_SUBSCRIBER,
            )
            modified = true
        }
        return modified
    }

    private fun parseEventBusSubscriberSide(
        ann: AnnotationExpr,
        relFile: Path,
        line: Int,
        refusals: MutableList<RuleRefusal>,
    ): Pair<Boolean, String?> {
        if (ann is MarkerAnnotationExpr) return true to null
        val valueExpr: Expression? = when (ann) {
            is SingleMemberAnnotationExpr -> ann.memberValue
            is NormalAnnotationExpr -> {
                for (pair in ann.pairs) {
                    if (pair.nameAsString != "modid" && pair.nameAsString != "value") {
                        refusals += Forge1122BackportNameResolution.refusal(
                            Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                            RefusalCategory.NON_LOSSLESS_FEATURE,
                            "Unsupported @Mod.EventBusSubscriber parameter '${pair.nameAsString}'",
                        )
                        return false to null
                    }
                }
                ann.pairs.firstOrNull { it.nameAsString == "value" }?.value
            }
            else -> null
        }
        if (valueExpr == null) return true to null

        val rawSides = when (valueExpr) {
            is ArrayInitializerExpr -> valueExpr.values.map { it.toString().trim() }
            else -> listOf(valueExpr.toString().trim())
        }
        val parsed = linkedSetOf<String>()
        for (s in rawSides) {
            when (s) {
                "Side.CLIENT", "net.minecraftforge.fml.relauncher.Side.CLIENT" -> parsed += "CLIENT"
                "Side.SERVER", "net.minecraftforge.fml.relauncher.Side.SERVER" -> parsed += "SERVER"
                else -> {
                    refusals += Forge1122BackportNameResolution.refusal(
                        Forge1122GameplayAndFmlRewriters.RULE_REFUSE_REGISTRY_EVENT, relFile, line,
                        RefusalCategory.NON_LOSSLESS_FEATURE,
                        "Unsupported @Mod.EventBusSubscriber side expression '$s'",
                    )
                    return false to null
                }
            }
        }
        return when {
            parsed.isEmpty() || parsed.size == 2 -> true to null
            else -> true to parsed.single()
        }
    }

    private fun extractSideOnlyGuard(cls: ClassOrInterfaceDeclaration): String? {
        val ann = cls.annotations.firstOrNull {
            it.nameAsString == "SideOnly" || it.nameAsString == "net.minecraftforge.fml.relauncher.SideOnly"
        } ?: return null
        val expr = when (ann) {
            is SingleMemberAnnotationExpr -> ann.memberValue
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return null
        return when (expr.toString().trim()) {
            "Side.CLIENT", "net.minecraftforge.fml.relauncher.Side.CLIENT" -> "CLIENT"
            "Side.SERVER", "net.minecraftforge.fml.relauncher.Side.SERVER" -> "SERVER"
            else -> null
        }
    }

    private fun injectIntoPreInit(
        mod: ModEntry,
        configs: List<LoweredConfig>,
        subscribers: List<LoweredSubscriber>,
        changes: MutableList<Change>,
    ) {
        val existingPreInit = mod.cls.methods.firstOrNull { m ->
            m.parameters.size == 1 &&
                m.annotations.any {
                    it.nameAsString == "EventHandler" || it.nameAsString == "Mod.EventHandler" ||
                        it.nameAsString == "net.minecraftforge.fml.common.Mod.EventHandler"
                } &&
                (m.getParameter(0).type.asString() == "FMLPreInitializationEvent" ||
                    m.getParameter(0).type.asString() == "net.minecraftforge.fml.common.event.FMLPreInitializationEvent")
        }

        val preInitMethod: MethodDeclaration
        val eventParamName: String
        if (existingPreInit != null && existingPreInit.body.isPresent) {
            preInitMethod = existingPreInit
            eventParamName = existingPreInit.getParameter(0).nameAsString
        } else {
            val synthesized = MethodDeclaration()
            synthesized.setModifiers(Modifier.Keyword.PUBLIC)
            synthesized.setType("void")
            synthesized.setName("modporterPreInit")
            synthesized.addAnnotation(StaticJavaParser.parseAnnotation("@net.minecraftforge.fml.common.Mod.EventHandler"))
            synthesized.addParameter(
                StaticJavaParser.parseType("net.minecraftforge.fml.common.event.FMLPreInitializationEvent"),
                "event",
            )
            synthesized.setBody(BlockStmt())
            mod.cls.addMember(synthesized)
            preInitMethod = synthesized
            eventParamName = "event"
        }

        val body = preInitMethod.body.get()
        val line = preInitMethod.begin.map { it.line }.orElse(1)
        val prependStmts = mutableListOf<Statement>()

        // 1. Initialize lowered @Config classes BEFORE any mod preInit logic or event handlers
        for (cfg in configs) {
            val fileExpr = if (cfg.customName != null) {
                val cfgName = if (cfg.customName.endsWith(".cfg")) cfg.customName else "${cfg.customName}.cfg"
                "new java.io.File($eventParamName.getModConfigurationDirectory(), ${javaStringLiteral(cfgName)})"
            } else {
                "$eventParamName.getSuggestedConfigurationFile()"
            }
            val stmt = StaticJavaParser.parseStatement("${cfg.classFqn}.modporterInitConfig($fileExpr);")
            prependStmts += stmt
            changes += Change(
                mod.relFile, line,
                "Initialize lowered @Config class ${cfg.classFqn} in FMLPreInitializationEvent",
                "", stmt.toString(), Confidence.HIGH, RULE_ANNOTATION_CONFIG,
            )
        }

        // 2. Register lowered @Mod.EventBusSubscriber bridges on MinecraftForge.EVENT_BUS
        for (sub in subscribers) {
            val regStmt = "net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(new ${sub.bridgeFqn}());"
            val stmt = if (sub.sideGuard != null) {
                StaticJavaParser.parseStatement(
                    "if ($eventParamName.getSide() == net.minecraftforge.fml.relauncher.Side.${sub.sideGuard}) { $regStmt }"
                )
            } else {
                StaticJavaParser.parseStatement(regStmt)
            }
            prependStmts += stmt
            changes += Change(
                mod.relFile, line,
                "Register EventBus bridge ${sub.bridgeFqn} in FMLPreInitializationEvent",
                "", stmt.toString(), Confidence.HIGH, RULE_EVENT_BUS_SUBSCRIBER,
            )
        }

        for ((idx, stmt) in prependStmts.withIndex()) {
            body.addStatement(idx, stmt)
        }
    }

    private fun javaStringLiteral(raw: String): String {
        val sb = StringBuilder(raw.length + 2)
        sb.append('"')
        for (ch in raw) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
