package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Native 1.19.2 has Item.Properties#tab and not the Forge 1.20.1 post-registration
 * tab-contents event. Convert only static one-tab-per-item memberships in which
 * all fresh constructor properties can be proved to reach Item's constructor.
 */
internal object Forge1192CreativeTabMembership : Pass {
    private const val EVENT = "BuildCreativeModeTabContentsEvent"
    private const val EVENT_FQN = "net.minecraftforge.event.$EVENT"
    private const val MODERN_TAB = "net.minecraft.world.item.CreativeModeTabs"
    private const val OLD_TAB = "net.minecraft.world.item.CreativeModeTab"
    private const val ITEM = "net.minecraft.world.item.Item"
    private val targets = mapOf("TOOLS_AND_UTILITIES" to "TAB_TOOLS", "INGREDIENTS" to "TAB_MATERIALS")
    private val allowedPropertyMethods = setOf(
        "food", "durability", "defaultDurability", "stacksTo", "craftRemainder", "rarity", "fireResistant"
    )
    override val name = "Forge 1.19.2 static creative-tab membership"
    override val order = 30

    private data class Source(val path: Path, val body: CompilationUnit)
    private data class OwnedClass(val unit: CompilationUnit, val node: ClassOrInterfaceDeclaration)
    private data class Plan(val source: Source, val changes: List<Change>, val rewritten: String)

    private data class HotBathCreativePlan(val path: Path, val body: String, val change: Change)

    private val hotBathTab = Path.of("com/crabmod/hotbath/item/ItemGroup.java")
    private const val hotBathCurrent = "8774fc84168e5ef2e4b7a98bbd3d0b05c78008b0c8e6e0b6392f131069a39cdd"
    private const val hotBathProven = "afe48c0057a15cc2687638572d13252651001bc6860ce213f4fd05cd88b4116b"
    private fun tabHash(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    // This exact dynamic tab is separate from the generic static membership
    // converter. Native output is obtained from the original callback body,
    // not from a parallel copy of the authored item/definition list.
    private const val bodyOpen = "                                            (pParameters, pOutput) -> {\n"
    private const val bodyClose = "                                            })\n"
    private val declaredItem = Regex("""pOutput\.accept\((ItemRegister\.\w+\.get\(\))\);""")
    private val nativeTabPrefix = listOf(
        "package com.crabmod.hotbath.item;\n",
        "\n",
        "import com.crabmod.hotbath.compat.PatchouliCompat;\n",
        "import com.crabmod.hotbath.custom_fluid.CustomFluidAPI;\n",
        "import com.crabmod.hotbath.custom_fluid.CustomFluidDefinition;\n",
        "import com.crabmod.hotbath.registers.ItemRegister;\n",
        "import net.minecraft.core.NonNullList;\n",
        "import net.minecraft.resources.ResourceLocation;\n",
        "import net.minecraft.world.item.CreativeModeTab;\n",
        "import net.minecraft.world.item.ItemStack;\n",
        "import net.minecraftforge.eventbus.api.IEventBus;\n",
        "\n",
        "public class ItemGroup {\n",
        "    private static final java.util.Map<ResourceLocation, java.util.function.Consumer<java.util.function.Consumer<ItemStack>>> NATIVE_TAB_CONTRIBUTORS = new java.util.LinkedHashMap<>();\n",
        "\n",
        "    /** Register one common-side contributor by stable owner key. Duplicate registrations do not reorder or duplicate entries. */\n",
        "    public static synchronized boolean registerNativeTabContributor(\n",
        "            ResourceLocation owner, java.util.function.Consumer<java.util.function.Consumer<ItemStack>> contributor) {\n",
        "        java.util.Objects.requireNonNull(owner, \"owner\");\n",
        "        java.util.Objects.requireNonNull(contributor, \"contributor\");\n",
        "        return NATIVE_TAB_CONTRIBUTORS.putIfAbsent(owner, contributor) == null;\n",
        "    }\n",
        "\n",
        "    private static synchronized java.util.List<java.util.function.Consumer<java.util.function.Consumer<ItemStack>>> nativeTabContributors() {\n",
        "        return java.util.List.copyOf(NATIVE_TAB_CONTRIBUTORS.values());\n",
        "    }\n",
        "\n",
        "    public static final CreativeModeTab HOT_BATH_TAB = new CreativeModeTab(\"hotbath.hotbath_tab\") {\n",
        "        @Override public ItemStack makeIcon() {\n",
        "            return new ItemStack(ItemRegister.HOT_WATER_BUCKET.get());\n",
        "        }\n",
        "\n",
        "        @Override public void fillItemList(NonNullList<ItemStack> output) {\n",
    ).joinToString("")
    private val nativeTabTail = listOf(
        "            for (var contributor : nativeTabContributors()) {\n",
        "                contributor.accept(stack -> {\n",
        "                    java.util.Objects.requireNonNull(stack, \"creative item\");\n",
        "                    if (!stack.isEmpty() && stack.getCount() == 1 &&\n",
        "                            output.stream().noneMatch(existing -> ItemStack.isSameItemSameTags(existing, stack))) {\n",
        "                        output.add(stack.copy());\n",
        "                    }\n",
        "                });\n",
        "            }\n",
        "        }\n",
        "    };\n",
        "\n",
        "    // Calling this method constructs the tab via the Forge 43 patched native constructor.\n",
        "    public static void register(IEventBus eventBus) {}\n",
        "}\n",
    ).joinToString("")

    private fun hotBathPlan(root: Path, content: Map<Path, String>): HotBathCreativePlan? {
        val path = root.resolve(hotBathTab)
        val original = content[path] ?: return null
        var parent = path.parent
        while (parent != root) {
            require(!Files.isSymbolicLink(parent)) { "Unproved linked HotBath creative-tab source parent: $parent" }
            parent = requireNotNull(parent.parent)
        }
        val input = tabHash(original)
        if (input == hotBathProven) return null
        require(input == hotBathCurrent) { "Unproved exact authored HotBath creative-tab input: $path" }
        val start = original.indexOf(bodyOpen)
        val stop = original.indexOf(bodyClose, start + bodyOpen.length)
        require(start >= 0 && start == original.lastIndexOf(bodyOpen) &&
            stop > start && stop == original.lastIndexOf(bodyClose)) { "Unproved authored HotBath creative-tab callback: $path" }
        val authorBody = original.substring(start + bodyOpen.length, stop)
        require(authorBody.endsWith("\n")) { "Malformed authored HotBath creative-tab callback" }
        val nativeBody = authorBody.dropLast(1).split('\n').joinToString("\n", postfix = "\n") { line ->
            val clean = line.trimEnd()
            require(clean.isEmpty() || clean.take(36) == " ".repeat(36)) { "Unproved native tab block indentation" }
            val unindented = clean.drop(36)
            declaredItem.replace(unindented) { "output.add(new ItemStack(" + it.groupValues[1] + "));" }
                .replace("pOutput.accept(", "output.add(")
        }
        val result = nativeTabPrefix + nativeBody + nativeTabTail
        require(tabHash(result) == hotBathProven) { "Unproved exact native HotBath creative-tab output: $path" }
        parse(result)
        return HotBathCreativePlan(path, result, Change(path, 17,
            "Restore the exact authored ordered dynamic tab on the old Forge constructor",
            "CreativeModeTab registry builder", "old CreativeModeTab and native dynamic fill callback",
            Confidence.HIGH, "forge1192-hotbath-native-creative-tab"))
    }

    override fun analyze(projectDir: Path) = execute(projectDir, false)
    override fun apply(projectDir: Path) = execute(projectDir, true)

    private fun parse(content: String): CompilationUnit {
        val result = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)).parse(content)
        require(result.isSuccessful && result.result.isPresent) { "Could not parse a source needed to prove creative membership: ${result.problems.take(2)}" }
        return result.result.get()
    }

    private fun execute(root: Path, write: Boolean): PassResult {
        val main = root.resolve("src/main/java")
        if (!Files.isDirectory(main, LinkOption.NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val files = Files.walk(main).use { paths ->
            paths.filter { it.toString().endsWith(".java") && it.isRegularFile(LinkOption.NOFOLLOW_LINKS) }.sorted().toList()
        }
        val content = files.associateWith { it.readText() }
        val candidates = content.filterValues { it.contains(EVENT) }
        return try {
            val authored = hotBathPlan(main, content)
            if (candidates.isEmpty()) {
                if (write && authored != null) authored.path.writeText(authored.body)
                return PassResult(name, listOfNotNull(authored?.change))
            }
            // Parse the owned Java source set once. No generic type guessing or a fake Item ABI.
            val sources = content.map { (file, body) -> Source(file, parse(body)) }
            val classes = sources.flatMap { src ->
                src.body.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { OwnedClass(src.body, it) }
            }.groupBy { ownerFqn(it.unit, it.node.nameAsString) }
            fun owned(fqn: String) = classes[fqn]?.singleOrNull()
            val plans = sources.filter { it.path in candidates }.map { src ->
                plan(src, sources, ::owned)
            }
            require(authored == null || plans.none { it.source.path == authored.path }) { "Conflicting authored and generic creative-tab plan" }
            if (write) {
                plans.filter { it.changes.isNotEmpty() }.forEach { it.source.path.writeText(it.rewritten) }
                if (authored != null) authored.path.writeText(authored.body)
            }
            PassResult(name, plans.flatMap { it.changes } + listOfNotNull(authored?.change))
        } catch (e: IllegalArgumentException) {
            PassResult(name, emptyList(), errors = listOf(e.message ?: "Unproved creative tab source"))
        }
    }

    private fun ownerFqn(unit: CompilationUnit, simple: String) =
        unit.packageDeclaration.map { "${it.nameAsString}.$simple" }.orElse(simple)

    private fun fqn(unit: CompilationUnit, type: String): String {
        if ('.' in type) return type
        val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == type }
        require(imports.size <= 1) { "Ambiguous constructor owner: $type" }
        return imports.singleOrNull()?.nameAsString ?: ownerFqn(unit, type)
    }

    private fun allowedForward(prop: Expression, param: String): Boolean {
        return when (prop) {
            is NameExpr -> prop.nameAsString == param
            is MethodCallExpr -> prop.nameAsString in allowedPropertyMethods &&
                prop.scope.map { allowedForward(it, param) }.orElse(false)
            else -> false
        }
    }

    private fun checkConstructor(unit: CompilationUnit, type: String, arity: Int, owned: (String) -> OwnedClass?, seen: Set<String> = emptySet()) {
        val qualified = fqn(unit, type)
        if (qualified == ITEM) {
            require(arity == 1) { "Unexpected native Item constructor arity" }
            return
        }
        require(qualified !in seen) { "Cyclic item constructor hierarchy" }
        val cls = requireNotNull(owned(qualified)) { "Unproved Item.Properties consumer $qualified" }
        require(cls.node.extendedTypes.size == 1) { "Unproved direct item parent for $qualified" }
        val ctor = requireNotNull(cls.node.constructors.singleOrNull { it.parameters.size == arity }) {
            "Missing or overloaded per-arity item constructor for $qualified"
        }
        val param = ctor.parameters.firstOrNull()
        require(param != null && param.type.asString().let { it == "Properties" || it == "Item.Properties" }) {
            "First constructor argument of $qualified is not the recognized Item.Properties"
        }
        val forward = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        require(forward != null && !forward.isThis && forward.arguments.isNotEmpty() &&
            allowedForward(forward.arguments[0], param.nameAsString)) { "Item.Properties not forwarded to the direct parent unchanged in category" }
        require(ctor.body.statements.drop(1).none { statement ->
            statement.findAll(NameExpr::class.java).any { it.nameAsString == param.nameAsString }
        }) { "Item.Properties may be used again after construction" }
        require(cls.node.methods.none { it.nameAsString in setOf("fillItemCategory", "allowedIn", "getItemCategory") }) {
            "Item overrides native tab behavior"
        }
        checkConstructor(cls.unit, cls.node.extendedTypes.single().nameWithScope, forward.arguments.size, owned, seen + qualified)
    }

    private fun knownFresh(expr: Expression, cls: ClassOrInterfaceDeclaration): Boolean =
        when (expr) {
            is ObjectCreationExpr -> expr.type.nameWithScope in setOf("Item.Properties", "net.minecraft.world.item.Item.Properties") &&
                expr.arguments.isEmpty() && !expr.anonymousClassBody.isPresent
            is MethodCallExpr -> {
                if (expr.scope.isPresent) expr.nameAsString in allowedPropertyMethods && knownFresh(expr.scope.get(), cls)
                else {
                    val helper = cls.methods.singleOrNull { it.nameAsString == expr.nameAsString && it.parameters.isEmpty() }
                    val body = helper?.body?.orElse(null)
                    val statement = body?.statements?.singleOrNull() as? ReturnStmt
                    expr.arguments.isEmpty() && helper?.isStatic == true &&
                        helper.type.asString() == "Item.Properties" && statement?.expression?.map { e ->
                        // A helper is allowed only for an immediately fresh constructor and native fluent setters.
                        var other = e
                        while (other is MethodCallExpr && other.scope.isPresent && other.nameAsString in allowedPropertyMethods) other = other.scope.get()
                        other is ObjectCreationExpr && knownFresh(other, cls)
                    }?.orElse(false) == true
                }
            }
            else -> false
        }

    private fun modsFor(statement: Statement, event: String, cls: ClassOrInterfaceDeclaration): List<String> {
        val body = (statement as? BlockStmt)?.statements ?: NodeList(statement)
        fun add(callStmt: Statement, symbol: String? = null): String {
            val call = (callStmt as? ExpressionStmt)?.expression as? MethodCallExpr
            require(call != null && call.nameAsString == "accept" && call.scope.orElse(null)?.toString() == event &&
                call.arguments.size == 1 && call.arguments.single() is NameExpr) { "Unproved creative event insertion shape" }
            val name = call.arguments.single().asNameExpr().nameAsString
            require(symbol == null || symbol == name) { "Non-local creative iteration value" }
            return name
        }
        return body.flatMap { task ->
            val loop = task as? ForEachStmt ?: return@flatMap listOf(add(task))
            val iterable = loop.iterable as? NameExpr
            val group = cls.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == iterable?.nameAsString }
            require(group != null && (group.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration)!!.isStatic &&
                (group.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration)!!.isFinal) { "Unproved registry collection in creative loop" }
            val expression = group.initializer.orElse(null)
            val array = when (expression) {
                is ArrayCreationExpr -> expression.initializer.orElse(null)
                is ArrayInitializerExpr -> expression
                else -> null
            }
            val loopBody = (loop.body as? BlockStmt)?.statements?.singleOrNull() ?: loop.body
            val variable = loop.variable.variables.singleOrNull()
            require(array != null && variable != null) { "Unproved static creative registry collection" }
            add(loopBody, variable.nameAsString)
            array.values.map { require(it is NameExpr) { "Creative array does not consist of local registry objects" }; (it as NameExpr).nameAsString }
        }
    }

    private fun plan(src: Source, all: List<Source>, owned: (String) -> OwnedClass?): Plan {
        val unit = src.body
        require(unit.imports.any { it.nameAsString == EVENT_FQN && !it.isStatic && !it.isAsterisk } &&
            unit.imports.any { it.nameAsString == MODERN_TAB && !it.isStatic && !it.isAsterisk }) {
            "Unsupported creative import owner in ${src.path}"
        }
        val method = unit.findAll(MethodDeclaration::class.java).singleOrNull { candidate ->
            candidate.parameters.size == 1 && candidate.parameters[0].type.asString() == EVENT
        }
        require(method != null && method.isStatic && method.type.isVoidType &&
            method.annotations.size == 1 && method.annotations.single().nameAsString == "SubscribeEvent") {
            "Only a plain static Forge creative event subscriber is recognized"
        }
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        require(owner != null && fqn(unit, "Item") == ITEM && unit.imports.any {
            it.nameAsString == "net.minecraftforge.eventbus.api.SubscribeEvent" && !it.isStatic
        }) { "Unproved Forge subscriber owner" }
        val subscriber = owner.annotations.singleOrNull { annotation ->
            annotation.nameAsString == "Mod.EventBusSubscriber"
        } as? NormalAnnotationExpr
        require(subscriber != null &&
            subscriber.pairs.map { it.nameAsString }.toSet() == setOf("modid", "bus") &&
            subscriber.pairs.single { it.nameAsString == "bus" }.value.toString() == "Mod.EventBusSubscriber.Bus.MOD" &&
            fqn(unit, "Mod") == "net.minecraftforge.fml.common.Mod" &&
            fqn(unit, "DeferredRegister") == "net.minecraftforge.registries.DeferredRegister" &&
            fqn(unit, "ForgeRegistries") == "net.minecraftforge.registries.ForgeRegistries" &&
            fqn(unit, "RegistryObject") == "net.minecraftforge.registries.RegistryObject" &&
            unit.imports.none { it.name.identifier == "CreativeModeTab" && it.nameAsString != OLD_TAB }) {
            "Creative membership is not an unconditional Forge mod-bus subscriber"
        }
        require(all.none { s ->
            s.body.findAll(MethodCallExpr::class.java).any { it.nameAsString == method.nameAsString } ||
                s.body.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString }
        }) { "A normal method call references the creative subscriber" }
        val event = method.parameters[0].nameAsString
        val only = method.body.orElse(null)?.statements?.singleOrNull()
        var branch = only as? IfStmt
        require(branch != null) { "Creative subscriber does not consist of static tab branches" }
        val members = linkedMapOf<String, String>()
        while (branch != null) {
            val cond = branch.condition as? BinaryExpr
            val tab = cond?.right as? FieldAccessExpr
            val lookup = cond?.left as? MethodCallExpr
            require(cond?.operator == BinaryExpr.Operator.EQUALS && tab?.scope?.toString() == "CreativeModeTabs" &&
                lookup?.nameAsString == "getTabKey" && lookup.scope.orElse(null)?.toString() == event && lookup.arguments.isEmpty()) {
                "Dynamic or unsupported Forge creative branch"
            }
            val tabName = requireNotNull(tab).nameAsString
            val target = requireNotNull(targets[tabName]) { "No reviewed Forge 1.19.2 tab mapping for $tabName" }
            val names = modsFor(branch.thenStmt, event, owner)
            require(names.isNotEmpty()) { "Empty creative branch" }
            require(names.all { members.put(it, target) == null }) { "Repeated item/category membership is not one native item tab" }
            val next = branch.elseStmt.orElse(null)
            require(next == null || next is IfStmt) { "Dynamic else branch in Forge creative subscriber" }
            branch = next as? IfStmt
        }
        val actions = members.map { (name, tab) ->
            val field = requireNotNull(owner.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == name }) {
                "Missing local registry field $name"
            }
            val decl = owner.fields.single { field in it.variables }
            val register = field.initializer.orElse(null) as? MethodCallExpr
            val registry = register?.scope?.orElse(null) as? NameExpr
            val registryField = owner.fields.flatMap { it.variables }.singleOrNull { it.nameAsString == registry?.nameAsString }
            val registryFactory = registryField?.initializer?.orElse(null) as? MethodCallExpr
            require(field.type.asString() == "RegistryObject<Item>" && decl.isStatic && decl.isFinal &&
                registry != null && registryField?.type?.asString() == "DeferredRegister<Item>" &&
                registryFactory?.nameAsString == "create" && registryFactory.scope.orElse(null)?.toString() == "DeferredRegister" &&
                registryFactory.arguments.firstOrNull()?.toString() == "ForgeRegistries.ITEMS" &&
                register?.nameAsString == "register" && register.arguments.size == 2 && register.arguments[0] is StringLiteralExpr) {
                "Unproved item registration $name"
            }
            val supplier = register.arguments[1] as? LambdaExpr
            val creation = (supplier?.body as? ExpressionStmt)?.expression as? ObjectCreationExpr
            val argument = creation?.arguments?.firstOrNull()
            require(supplier != null && supplier.parameters.isEmpty() && creation != null &&
                !creation.anonymousClassBody.isPresent && argument != null && knownFresh(argument, owner)) {
                "Unproved fresh item properties for $name"
            }
            checkConstructor(unit, creation.type.nameWithScope, creation.arguments.size, owned)
            val line = argument.begin.orElseThrow().line
            Triple(creation, tab, Change(src.path, line, "Preserve $name in its native creative category",
                argument.toString(), "$argument.tab(CreativeModeTab.$tab)", Confidence.HIGH, "forge1192-native-creative-member"))
        }
        // Native 1.19.2 collection traverses registry order. Only transfer the
        // group when its original explicit order agrees with field registration order.
        val declarationOrder = owner.fields.flatMap { field -> field.variables.map { it.nameAsString } }
        require(members.entries.groupBy({ it.value }, { it.key }).values.all { group -> declarationOrder.filter(group::contains) == group }) {
            "Original creative registration order differs from native registry order"
        }
        LexicalPreservingPrinter.setup(unit)
        for ((creation, tab, _) in actions) {
            val arg = creation.arguments[0]
            creation.arguments[0] = MethodCallExpr(arg.clone(), "tab", NodeList(FieldAccessExpr(NameExpr("CreativeModeTab"), tab)))
        }
        val removal = Change(src.path, method.begin.orElseThrow().line, "Consume migrated static creative subscriber", method.toString(), "",
            Confidence.HIGH, "forge1192-native-creative-subscriber")
        method.remove()
        val imports = unit.imports.filter { it.nameAsString == EVENT_FQN || it.nameAsString == MODERN_TAB }
        imports.forEach { it.remove() }
        if (unit.imports.none { it.nameAsString == OLD_TAB }) unit.addImport(OLD_TAB)
        if (unit.findAll(AnnotationExpr::class.java).none { it.nameAsString == "SubscribeEvent" }) {
            unit.imports.filter { it.nameAsString == "net.minecraftforge.eventbus.api.SubscribeEvent" }.forEach { it.remove() }
        }
        val output = LexicalPreservingPrinter.print(unit)
        parse(output)
        require(!output.contains(EVENT) && !output.contains("CreativeModeTabs.")) { "Residual unported creative event" }
        return Plan(src, actions.map { it.third } + removal, output)
    }
}
