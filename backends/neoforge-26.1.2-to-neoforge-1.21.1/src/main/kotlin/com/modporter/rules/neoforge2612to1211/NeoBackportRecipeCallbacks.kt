package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.TypeParameter

/**
 * NeoForge .126 and .230 IRecipeOutputExtension attach conditions in the same
 * order. Only the incoming ID carrier differs. In this narrow anonymous
 * adapter, both callbacks read the supplied key and then forward a captured
 * name instead. Keep the original overloads and unsupported root hook, but
 * bind Override to the native ID signatures. Do not intern a synthetic key on
 * callback entry: that would read Registries too early and twice.
 */
internal object NeoBackportRecipeCallbacks {
    const val SECTION = "backport-recipe-callbacks"
    const val POLICY = "Bind both anonymous conditional RecipeOutput callbacks to native IDs; keep key overloads, " +
        "condition order and throwing root member. Valid IDs only; no external reflection, runtime or DataGen approval."
    private const val OUT = "net.minecraft.data.recipes.RecipeOutput"
    private const val RECIPE = "net.minecraft.world.item.crafting.Recipe"
    private const val ID = "net.minecraft.resources.Identifier"
    private const val KEY = "net.minecraft.resources.ResourceKey"
    private const val REGISTRY = "net.minecraft.core.registries.Registries.RECIPE"
    private const val ADV = "net.minecraft.advancements.Advancement"
    private const val HOLDER = ADV + "Holder"
    private const val FORGE = "net.neoforged.neoforge.common."
    private const val COND = FORGE + "conditions.ICondition"
    private val required = setOf(OUT,RECIPE,ID,ADV,HOLDER,COND,
        "java.util.ArrayList","java.util.List","java.util.function.Consumer")
    private val names = required.map { it.substringAfterLast('.') }.toSet() +
        setOf("net","java","Override","String","UnsupportedOperationException","ResourceLocation")

    private fun shadows(n: SimpleName) = n.identifier in names && when (n.parentNode.orElse(null)) {
        is Parameter, is VariableDeclarator, is TypeDeclaration<*>, is TypeParameter,
        is EnumConstantDeclaration, is TypePatternExpr -> true
        else -> false
    }

    fun edits(source: String, unit: CompilationUnit, starts: List<Int>,
              keys: List<NeoBackportItemPredicateOwner.Edit>, destination: List<NeoBackportItemPredicateOwner.Edit>,
              project: Collection<CompilationUnit>): List<NeoBackportItemPredicateOwner.Edit> {
        // The two preceding rules have already established closed Java source
        // ownership. Tie each token to this particular anonymous implementor.
        if (keys.size != 2 || destination.size != 1 || "includeRootAdvancement" !in source ||
            unit.imports.size != required.size || unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.imports.map { it.nameAsString }.toSet() != required) return emptyList()
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return emptyList()
        if (unit.findAll(SimpleName::class.java).any(::shadows) || project.any { u ->
                val p = u.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
                p == "net.neoforged" || p.startsWith("net.neoforged.") ||
                    p == pkg && u.types.any { it.nameAsString in names } ||
                    u.findAll(MethodCallExpr::class.java).any { it.nameAsString == "includeRootAdvancement" } ||
                    u.findAll(MethodReferenceExpr::class.java).any { it.identifier == "includeRootAdvancement" }
            }) return emptyList()
        return try {
            bind(source, unit, starts, keys, destination.single())
        } catch (_: NoSuchElementException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        } catch (_: IllegalStateException) {
            emptyList()
        } catch (_: IndexOutOfBoundsException) {
            emptyList()
        }
    }

    private fun bind(source: String, unit: CompilationUnit, starts: List<Int>,
                     keys: List<NeoBackportItemPredicateOwner.Edit>, destination: NeoBackportItemPredicateOwner.Edit):
            List<NeoBackportItemPredicateOwner.Edit> {
        val type = unit.types.single().asClassOrInterfaceDeclaration()
        require(type.isPublic && type.isFinal && type.annotations.isEmpty() && !type.isInterface &&
            type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty() &&
            unit.findAll(TypeDeclaration::class.java).size == 2 && unit.findAll(TypeParameter::class.java).isEmpty() &&
            unit.findAll(ObjectCreationExpr::class.java).count { it.anonymousClassBody.isPresent } == 1)
        val builder = type.members.filterIsInstance<ClassOrInterfaceDeclaration>().single()
        require(builder.isPublic && builder.isStatic && builder.isFinal && builder.annotations.isEmpty() &&
            builder.implementedTypes.isEmpty() && builder.extendedTypes.isEmpty())
        val method = builder.methods.single { m ->
            m.parameters.map { it.typeAsString } == listOf("RecipeOutput","Identifier")
        }
        val (output,id) = method.parameters.map { it.nameAsString }
        val statements = method.body.orElseThrow().statements
        fun variable(i: Int) = statements[i].asExpressionStmt().expression.asVariableDeclarationExpr().variables.single()
        val outer = variable(0).nameAsString
        val named = variable(1).nameAsString
        val inner = variable(1).initializer.orElseThrow().asObjectCreationExpr()
        val members = inner.anonymousClassBody.orElseThrow().map { it.asMethodDeclaration() }
        require(members.size == 5)
        val (a,b,forward,_,hook) = members
        val conditions = builder.fields.single { it.variables.single().typeAsString == "List<ICondition>" }
            .variables.single().nameAsString
        val consumers = builder.fields.single { it.variables.single().typeAsString == "List<Consumer<RecipeOutput>>" }
            .variables.single().nameAsString
        val advancementId = builder.fields.single { it.variables.single().typeAsString == "Identifier" }
            .variables.single().nameAsString
        val (key,recipe,adv) = a.parameters.map { it.nameAsString }
        val extra = b.parameters.last().nameAsString
        fun local(m: MethodDeclaration,i: Int) = m.body.orElseThrow().statements[i].asExpressionStmt()
            .expression.asVariableDeclarationExpr().variables.single().nameAsString
        val used = local(a,0)
        val target = local(b,1)
        val next = local(forward,0)
        val consume = statements.last().asForEachStmt().variable.variables.single().nameAsString
        val fn = forward.nameAsString
        val message = hook.body.orElseThrow().statements.single().asThrowStmt().expression.asObjectCreationExpr()
            .arguments.single().asStringLiteralExpr()
        val all = listOf(output,id,outer,named,conditions,consumers,advancementId,key,recipe,adv,extra,used,target,
            next,consume,fn,method.nameAsString)
        require(all.all { Regex("[a-zA-Z_][a-zA-Z0-9_]*").matches(it) && it !in names } &&
            all.dropLast(3).distinct().size == all.size-3 && fn !in setOf("accept","advancement","includeRootAdvancement"))
        val prefix = "$KEY<$RECIPE<?>> $key, Recipe<?> $recipe, AdvancementHolder $adv"
        val shape = """
            public void ${method.nameAsString}(RecipeOutput $output, Identifier $id) {
                RecipeOutput $outer = $output.withConditions($conditions.toArray(ICondition[]::new));
                RecipeOutput $named = new RecipeOutput() {
                    @Override public void accept($prefix) {
                        $ID $used = $key.identifier();
                        $fn($outer, $recipe, $adv);
                    }
                    @Override public void accept($prefix, ICondition... $extra) {
                        $ID $used = $key.identifier();
                        RecipeOutput $target = $extra.length == 0 ? $outer : $outer.withConditions($extra);
                        $fn($target, $recipe, $adv);
                    }
                    private void $fn(RecipeOutput $target, Recipe<?> $recipe, AdvancementHolder $adv) {
                        AdvancementHolder $next = $adv;
                        if ($advancementId != null && $adv != null) {
                            $next = new AdvancementHolder($advancementId, $adv.value());
                        }
                        $target.accept($KEY.create($REGISTRY, $id), $recipe, $next);
                    }
                    @Override public Advancement.Builder advancement() {
                        return $outer.advancement();
                    }
                    @Override public void includeRootAdvancement() {
                        throw new UnsupportedOperationException($message);
                    }
                };
                for (Consumer<RecipeOutput> $consume : $consumers) {
                    $consume.accept($named);
                }
            }
        """.trimIndent()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val expected = parser.parseMethodDeclaration(shape)
        require(expected.isSuccessful && expected.result.orElseThrow() == method)
        fun start(node: Node) = node.begin.orElseThrow().let { starts[it.line - 1] + it.column - 1 }
        fun annotation(m: MethodDeclaration, replacement: String): NeoBackportItemPredicateOwner.Edit {
            val annotation = m.annotations.single()
            require(annotation.tokenRange.orElseThrow().toString() == "@Override")
            return NeoBackportItemPredicateOwner.Edit(start(annotation), "@Override", replacement)
        }
        val finalCall = forward.body.orElseThrow().statements.last().asExpressionStmt()
            .expression.asMethodCallExpr().getArgument(0).asMethodCallExpr()
        val end = finalCall.end.orElseThrow()
        require(destination == NeoBackportItemPredicateOwner.Edit(starts[end.line - 1] + end.column - 1, ")", ").location()"))
        val eol = if ("\r\n" in source && '\n' !in source.replace("\r\n", "")) "\r\n" else "\n"
        val pad = " ".repeat(16)
        val edits = listOf(a,b).map { entry ->
            val read = entry.body.orElseThrow().statements.first().asExpressionStmt().expression
                .asVariableDeclarationExpr().variables.single().initializer.orElseThrow().asMethodCallExpr()
            require(NeoBackportItemPredicateOwner.Edit(start(read.name), "identifier", "location") in keys)
            val tail = if (entry === b) ", ICondition... $extra" else ""
            val signature = "ResourceLocation $key, Recipe<?> $recipe, AdvancementHolder $adv$tail"
            val body = buildString {
                append("@Override public void accept($signature) {")
                append("$eol$pad    java.util.Objects.requireNonNull($key);")
                if (entry === b) {
                    append("$eol$pad    RecipeOutput $target = $extra.length == 0 ? $outer : $outer.withConditions($extra);")
                    append("$eol$pad    $fn($target, $recipe, $adv);")
                } else {
                    append("$eol$pad    $fn($outer, $recipe, $adv);")
                }
                append("$eol$pad}")
            }
            annotation(entry, body)
        }
        return edits + annotation(hook, "")
    }
}
