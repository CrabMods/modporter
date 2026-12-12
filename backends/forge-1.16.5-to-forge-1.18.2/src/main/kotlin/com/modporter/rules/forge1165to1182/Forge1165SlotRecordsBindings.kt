package com.modporter.rules.forge1165to1182

import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind
import javax.lang.model.type.TypeMirror
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/**
 * A closed, rebuild-only value domain: plain instance data, positional EnumSets,
 * comma-split factories that translate any malformed input to null. The holder
 * identity and actual method/field roles are rebound, not inferred from names.
 */
internal object Forge1165SlotRecordsBindings {
    data class Binding(val output: Map<Path, String>, val roles: Map<Path, List<String>>)
    private data class Edit(val from: Int, val to: Int, val text: String)
    private const val oldId = "net.minecraft.util.ResourceLocation"
    private const val newId = "net.minecraft.resources.ResourceLocation"
    private const val oldSlot = "net.minecraft.inventory.EquipmentSlotType"
    private const val newSlot = "net.minecraft.world.entity.EquipmentSlot"
    private const val decimal = "__mpParseInt8"
    private val order = listOf("MAINHAND", "OFFHAND", "FEET", "LEGS", "CHEST", "HEAD")
    private val integers = setOf("int", "float", "double", "boolean")
    private val allowedImports = setOf("java.util.Set", "java.util.EnumSet", "javax.annotation.Nullable")
    private val reserved = setOf("java", "net", "Integer", "Math", "Float", "Double", "Boolean", "Exception",
        "String", "Object", "Nullable", "NumberFormatException", "EnumSet", "Set", "EquipmentSlotType",
        "EquipmentSlot", "ResourceLocation", decimal)

    // Integer.parseInt examines UTF-16 code units using the host JDK's Unicode
    // digit table. These two new decimal blocks first became digits after JDK 8.
    // Only a catch(Exception) returning null may consume the synthetic exception.
    private val helper = """
        private static int __mpParseInt8(java.lang.String value) {
            if (value != null) {
                for (int i = 0; i < value.length(); i++) {
                    char c = value.charAt(i);
                    if ((c >= 0x0DE6 && c <= 0x0DEF) || (c >= 0xA9F0 && c <= 0xA9F9)) {
                        throw new java.lang.NumberFormatException();
                    }
                }
            }
            return java.lang.Integer.parseInt(value);
        }
    """.trimIndent().prependIndent("    ").trimStart()

    fun bind(java: Path, sources: Map<Path, String>, cp: List<Path>, old: Boolean): Binding? {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, cp)
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList())
            val index = sources.keys.associateBy { it.toUri() }
            val args = listOf("-proc:none", "-implicit:none", "--release", if (old) "8" else "17")
            val files = sources.map { (path, body) ->
                object : SimpleJavaFileObject(path.toUri(), JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignoreEncodingErrors: Boolean) = body
                }
            }
            val task = compiler.getTask(null, fm, diagnostics, args, null, files) as JavacTask
            val units = task.parse().toList()
            require(units.size == sources.size && units.map { it.sourceFile.toUri() }.toSet() == index.keys)
            if (old && units.all { u -> u.imports.any { it.qualifiedIdentifier.toString() == newId } }) return null
            task.analyze()
            require(diagnostics.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) {
                "Every slot record must resolve from the same source cohort and native side"
            }
            val trees = Trees.instance(task)
            return bindAnalyzed(java, sources, units, task, trees, old)
        }
    }

    /** A caller with a broader graph must not bind records in isolation:
     * package shadows and peer references must resolve in that very task. */
    internal fun bindAnalyzed(
        java: Path, sources: Map<Path, String>, units: List<CompilationUnitTree>,
        task: JavacTask, trees: Trees, old: Boolean,
    ): Binding {
        val index = sources.keys.associateBy { it.toUri() }
        val authored = units.associateWith { unit ->
            val type = unit.typeDecls.single() as ClassTree
            val name = type.simpleName.toString()
            val pkg = requireNotNull(unit.packageName).toString()
            require(pkg.substringBefore('.') !in setOf("java", "javax", "net", "sun", "jdk") && !pkg.startsWith("com.sun.") && pkg != "com.sun" &&
                name !in reserved && unit.packageAnnotations.isEmpty() &&
                java.resolve(pkg.replace('.', '/')).resolve(name + ".java") == index[unit.sourceFile.toUri()])
            trees.getElement(TreePath(TreePath(unit), type)) as TypeElement
        }
        require(authored.values.map { it.enclosingElement }.toSet().size == 1)
        val all = authored.values.toSet()
        val roles = linkedMapOf<Path, List<String>>()
        val output = linkedMapOf<Path, String>()
        for (unit in units) {
            val file = index.getValue(unit.sourceFile.toUri())
            val scan = Reader(task, trees, old, unit, sources.getValue(file), authored.getValue(unit), all)
            output[file] = try {
                scan.read()
            } catch (failure: RuntimeException) {
                throw IllegalArgumentException("Unsupported record roles in " + java.relativize(file) +
                    ": require a closed ID factory, owned slots and a null-only failure path", failure)
            }
            roles[file] = scan.roles
        }
        val observed = roles.values.flatten()
        require("slot-set" in observed && "enum-loop" in observed && "factory" in observed &&
            "resource" in observed && "use-set" in observed && "owned-slots" in observed) {
            "Expected slot membership, a native ordered EnumSet and a closed identifier factory"
        }
        return Binding(output, roles)
    }

    private class Reader(
        val task: JavacTask, val trees: Trees, val old: Boolean, val unit: CompilationUnitTree,
        val text: String, val self: TypeElement, val authored: Set<TypeElement>,
    ) : TreePathScanner<Unit, Unit>() {
        val roles = mutableListOf<String>()
        private val edits = mutableListOf<Edit>()
        private val id = if (old) oldId else newId
        private val slot = if (old) oldSlot else newSlot
        private val slotType = requireNotNull(task.elements.getTypeElement(slot))
        private val idType = requireNotNull(task.elements.getTypeElement(id))
        private val set = "java.util.Set<" + slot + ">"
        private val pos = trees.sourcePositions
        private var mode = ""
        private var decimalUses = 0
        private var hasHelper = false
        private var factories = 0
        private var sourceIds = 0
        private var divisions = 0
        private var masks = 0
        private var loops = 0
        private var additions = 0
        private var slotUses = 0
        private var reads = 0
        private var parsed: VariableElement? = null
        private var tokens: Element? = null
        private var returnedSet: Element? = null
        private var parsedId: Element? = null
        private var parsedSlots: Element? = null

        private fun start(t: Tree) = pos.getStartPosition(unit, t).toInt()
        private fun end(t: Tree) = pos.getEndPosition(unit, t).toInt()
        private fun symbol() = requireNotNull(trees.getElement(currentPath))
        private fun type(t: TypeMirror) = t.toString().replace(oldSlot, newSlot).replace(oldId, newId)
        private fun name(e: Element) = type(e.asType())
        private fun owner(e: Element) = (e.enclosingElement as TypeElement).qualifiedName.toString()
        private fun span(t: Tree, from: String, to: String) {
            require(text.substring(start(t), end(t)) == from) { "Nonliteral slot record token" }
            if (from != to) edits.add(Edit(start(t), end(t), to))
        }
        private fun literal(t: Tree) = (t as? LiteralTree)?.value
        private fun exactNull(t: Tree?) = t?.kind == Tree.Kind.NULL_LITERAL
        private fun typeOf(t: Tree) = trees.getTypeMirror(TreePath(currentPath, t)).toString()
        private fun direct(t: Tree) = requireNotNull(trees.getElement(TreePath(currentPath, t)))

        fun read(): String {
            require(slotType.kind == ElementKind.ENUM && idType.kind == ElementKind.CLASS &&
                trees.getPath(slotType) == null && trees.getPath(idType) == null &&
                slotType.enclosedElements.filter { it.kind == ElementKind.ENUM_CONSTANT }
                    .map { it.simpleName.toString() } == order)
            val imports = mutableSetOf<String>()
            for (imp in unit.imports) {
                val key = imp.qualifiedIdentifier.toString()
                require(!imp.isStatic && imports.add(key) && (key == id || key == slot || key in allowedImports))
                if (key == id || key == slot) span(imp.qualifiedIdentifier, key, if (key == id) newId else newSlot)
            }
            require(id in imports)
            val model = unit.typeDecls.single() as ClassTree
            require(model.kind == Tree.Kind.CLASS && model.implementsClause.isEmpty() &&
                model.typeParameters.isEmpty() && model.permitsClause.isEmpty() &&
                Modifier.PUBLIC in self.modifiers && self.modifiers.all {
                    it == Modifier.PUBLIC || it == Modifier.ABSTRACT || it == Modifier.FINAL
                } && model.modifiers.annotations.isEmpty())
            val parent = task.types.asElement(self.superclass)
            require(parent in authored || parent == task.elements.getTypeElement("java.lang.Object"))
            val root = TreePath(TreePath(unit), model)
            roles.add("type:" + name(self) + ":" + type(self.superclass))
            for (member in model.members) {
                require(member is MethodTree || member is VariableTree)
                scan(TreePath(root, member), Unit)
            }
            require((slot in imports) == (slotUses > 0) && sourceIds == factories && factories <= 1 &&
                (Modifier.ABSTRACT in self.modifiers || factories == 1))
            require(!hasHelper || decimalUses > 0)
            if (decimalUses > 0) {
                if (old) {
                    val at = end(model) - 1
                    require(at >= 0 && text[at] == '}')
                    val eol = if ("\r\n" in text) "\r\n" else "\n"
                    edits.add(Edit(at, at, eol + "    " + helper.replace("\n", eol) + eol))
                } else require(hasHelper) { "Missing source-JDK decimal guard" }
            }
            val ordered = edits.distinct().sortedByDescending { it.from }
            require(ordered.zipWithNext().all { (x, y) -> y.to <= x.from })
            return ordered.fold(text) { value, e -> value.replaceRange(e.from, e.to, e.text) }
        }

        override fun visitMethod(node: MethodTree, arg: Unit) {
            val e = symbol() as ExecutableElement
            val args = e.parameters.map { it.asType().toString() }
            val out = e.returnType.toString()
            val body = requireNotNull(node.body)
            val key = e.simpleName.toString()
            if (key == decimal) {
                require(!old && !hasHelper && text.substring(start(node), end(node)).replace("\r\n", "\n") == helper &&
                    e.modifiers == setOf(Modifier.PRIVATE, Modifier.STATIC) &&
                    args == listOf("java.lang.String") && out == "int") { "Noncanonical decimal guard" }
                hasHelper = true
                return
            }
            require(mode.isEmpty() && e.typeParameters.isEmpty() && node.throws.isEmpty() && !e.isVarArgs &&
                e.modifiers.all { it in setOf(Modifier.PUBLIC, Modifier.PROTECTED, Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL) })
            val static = Modifier.STATIC in e.modifiers
            mode = when {
                e.kind == ElementKind.CONSTRUCTOR -> {
                    require(args.firstOrNull() == id && args.drop(1).all { it == set || it in integers } &&
                        body.statements.all { it is ExpressionStatementTree })
                    "init"
                }
                static && out == self.qualifiedName.toString() && args == listOf("java.lang.String") -> {
                    val guard = body.statements.single() as TryTree
                    val caught = guard.catches.single()
                    val last = guard.block.statements.last() as ReturnTree
                    require(guard.finallyBlock == null && guard.resources.isEmpty() && last.expression is NewClassTree &&
                        exactNull((caught.block.statements.single() as ReturnTree).expression))
                    parsed = e.parameters.single()
                    factories++
                    roles.add("factory")
                    "factory"
                }
                static && out == set && args == listOf("java.lang.String[]", "int") -> {
                    require(masks == 0 && body.statements.last() is ReturnTree)
                    roles.add("slot-set")
                    "slots"
                }
                !static && out == "boolean" && args == listOf(slot) -> {
                    require(reads == 0 && body.statements.single() is ReturnTree)
                    "membership"
                }
                else -> error("Unmodeled configuration consumer: " + key)
            }
            roles.add("method:" + key + ":" + name(e))
            super.visitMethod(node, arg)
            when (mode) {
                "factory" -> require(divisions == 1 && sourceIds == 1)
                "slots" -> require(loops == 2 && masks == 1 && additions == 1 && returnedSet != null)
                "membership" -> require(reads == 1)
            }
            mode = ""
        }

        override fun visitVariable(node: VariableTree, arg: Unit) {
            val v = symbol() as VariableElement
            val actual = v.asType().toString()
            require(v.simpleName.toString() !in reserved)
            when (v.kind) {
                ElementKind.FIELD -> {
                    require(v.modifiers == setOf(Modifier.PUBLIC, Modifier.FINAL) && node.initializer == null &&
                        (actual in integers || actual == id || actual == set))
                    roles.add("field:" + v.simpleName + ":" + name(v))
                }
                ElementKind.EXCEPTION_PARAMETER -> require(mode == "factory" && actual == "java.lang.Exception")
                ElementKind.LOCAL_VARIABLE, ElementKind.PARAMETER -> require(actual in integers || actual == id ||
                    actual == slot || actual == set || actual == "java.lang.String[]" || actual == "java.lang.String")
                else -> error("Unexpected configuration binding")
            }
            super.visitVariable(node, arg)
        }

        override fun visitAnnotation(node: AnnotationTree, arg: Unit) {
            require(node.arguments.isEmpty() &&
                direct(node.annotationType) == task.elements.getTypeElement("javax.annotation.Nullable"))
            super.visitAnnotation(node, arg)
        }

        override fun visitNewClass(node: NewClassTree, arg: Unit) {
            val called = symbol() as ExecutableElement
            require(mode == "factory" && node.classBody == null && node.enclosingExpression == null &&
                node.typeArguments.isEmpty() && node.identifier is IdentifierTree)
            when (called.enclosingElement) {
                idType -> {
                    require(called.parameters.map { it.asType().toString() } == listOf("java.lang.String"))
                    token(node.arguments.single())
                    val local = currentPath.parentPath
                    require((local.leaf as? VariableTree)?.initializer === node && parsedId == null)
                    parsedId = requireNotNull(trees.getElement(local))
                    sourceIds++
                    roles.add("resource")
                }
                self -> {
                    require(currentPath.parentPath.leaf is ReturnTree && parsedId != null &&
                        direct(node.arguments.first()) == parsedId)
                    val second = node.arguments.getOrNull(1)
                    if (parsedSlots != null) require(second != null && direct(second) == parsedSlots)
                    else require(called.parameters.none { it.asType().toString() == set })
                    roles.add("create:" + name(called))
                }
                else -> error("Unmodeled value allocation")
            }
            super.visitNewClass(node, arg)
        }

        private fun token(arg: ExpressionTree) {
            val at = arg as ArrayAccessTree
            val literal = literal(at.index)
            require(mode == "factory" && literal is Int && literal in 0..4096 && at.expression is IdentifierTree &&
                tokens != null && trees.getElement(TreePath(TreePath(currentPath, at), at.expression)) == tokens)
        }

        override fun visitMethodInvocation(node: MethodInvocationTree, arg: Unit) {
            val call = symbol() as ExecutableElement
            val select = node.methodSelect
            val key = call.simpleName.toString()
            val site = currentPath.parentPath
            val receiver = (select as? MemberSelectTree)?.expression
            val receiverElement = receiver?.let { trees.getElement(TreePath(TreePath(currentPath, select), it)) }
            val owner = owner(call)
            val arity = call.parameters.size
            require(!call.isVarArgs && node.typeArguments.isEmpty() && node.arguments.size == arity)
            fun staticReceiver() = require(receiver is IdentifierTree && receiverElement == call.enclosingElement &&
                Modifier.STATIC in call.modifiers)
            val sourceInt = old && owner == "java.lang.Integer" && key == "parseInt"
            val targetInt = !old && call.enclosingElement == self && key == decimal
            if (sourceInt || targetInt) {
                require(call.parameters.map { it.asType().toString() } == listOf("java.lang.String") &&
                    call.returnType.kind == TypeKind.INT && site.leaf is VariableTree)
                token(node.arguments.single())
                if (old) {
                    staticReceiver()
                    span(select, "Integer.parseInt", decimal)
                } else require(select is IdentifierTree)
                // A normalized role is shared only by the stock JDK call and the
                // exact generated helper above, not any other integer parser.
                roles.add("decimal8")
                decimalUses++
            } else {
                when {
                    key == "<init>" -> require(mode == "init" && select.toString() == "super" &&
                        (owner == "java.lang.Object" || call.enclosingElement in authored))
                    owner == "java.lang.Math" && key == "max" -> {
                        staticReceiver()
                        require(mode == "init" && call.parameters.map { it.asType().toString() } == listOf("int", "int"))
                    }
                    owner == "java.lang.String" && key == "split" -> {
                        require(mode == "factory" && parsed != null && receiverElement == parsed &&
                            literal(node.arguments.single()) == "," && site.leaf is VariableTree &&
                            (site.leaf as VariableTree).initializer === node)
                        tokens = requireNotNull(trees.getElement(site))
                        divisions++
                    }
                    owner == "java.lang.String" && key == "trim" -> require(mode == "factory" && arity == 0)
                    (owner == "java.lang.Float" && key == "parseFloat") ||
                    (owner == "java.lang.Double" && key == "parseDouble") ||
                    (owner == "java.lang.Boolean" && key == "parseBoolean") -> {
                        staticReceiver()
                        if (mode == "factory") token(node.arguments.single())
                        else require(mode == "slots" && owner == "java.lang.Boolean" && arity == 1)
                    }
                    call.enclosingElement == slotType && key == "values" -> {
                        staticReceiver()
                        val where = site.leaf
                        require(mode == "slots" && arity == 0 &&
                            (where is ArrayAccessTree && where.expression === node ||
                                where is MemberSelectTree && where.identifier.contentEquals("length")))
                        roles.add("enum-loop")
                        loops++
                    }
                    owner == "java.util.EnumSet" && key == "noneOf" -> {
                        staticReceiver()
                        val cls = node.arguments.single() as MemberSelectTree
                        require(mode == "slots" && cls.identifier.contentEquals("class") &&
                            trees.getElement(TreePath(TreePath(currentPath, cls), cls.expression)) == slotType &&
                            (site.leaf as? VariableTree)?.initializer === node)
                        returnedSet = requireNotNull(trees.getElement(site))
                        masks++
                    }
                    owner == "java.util.EnumSet" && key in setOf("of", "copyOf") -> {
                        staticReceiver()
                        require(mode == "init" && arity == 1)
                        if (key == "of") require(direct(node.arguments.single()).kind == ElementKind.ENUM_CONSTANT)
                    }
                    owner == "java.util.Set" && key == "add" -> {
                        require(mode == "slots" && arity == 1 && receiverElement == returnedSet && returnedSet != null &&
                            typeOf(node.arguments.single()) == slot)
                        additions++
                    }
                    owner == "java.util.Set" && key == "contains" -> {
                        require(mode == "membership" && arity == 1 && typeOf(node.arguments.single()) == slot &&
                            receiverElement?.enclosingElement == self && receiverElement.asType().toString() == set)
                        reads++
                    }
                    call.enclosingElement in authored -> {
                        require(mode == "factory" && select is IdentifierTree && Modifier.STATIC in call.modifiers &&
                            call.returnType.toString() == set && call.parameters.map { it.asType().toString() } ==
                                listOf("java.lang.String[]", "int") &&
                            direct(node.arguments.first()) == tokens && literal(node.arguments.last()) is Int)
                        require((site.leaf as? VariableTree)?.initializer === node && parsedSlots == null && tokens != null)
                        parsedSlots = requireNotNull(trees.getElement(site))
                        roles.add("use-set")
                    }
                    else -> error("Unmodeled record call: " + owner + "." + key)
                }
                roles.add("call:" + name(call.enclosingElement) + ":" + key + ":" + name(call))
            }
            // The sanctioned receiver is consumed here. Traverse only arguments
            // of the one rewritten JDK call to match its target helper exactly.
            if (sourceInt || targetInt) node.arguments.forEach { scan(it, arg) }
            else super.visitMethodInvocation(node, arg)
        }

        override fun visitAssignment(node: AssignmentTree, arg: Unit) {
            if (node.variable is ArrayAccessTree) {
                val element = node.variable as ArrayAccessTree
                require(mode == "factory" && tokens != null &&
                    trees.getElement(TreePath(TreePath(currentPath, element), element.expression)) == tokens &&
                    (node.expression as? MethodInvocationTree)?.let { direct(it).simpleName.contentEquals("trim") } == true)
            } else {
                val assigned = direct(node.variable)
                require(mode == "init" && assigned.kind == ElementKind.FIELD && assigned.enclosingElement == self)
                if (assigned.asType().toString() == set) {
                    val call = direct(node.expression as MethodInvocationTree) as ExecutableElement
                    require(owner(call) == "java.util.EnumSet" && call.simpleName.toString() in setOf("copyOf", "of"))
                    roles.add("owned-slots")
                }
            }
            super.visitAssignment(node, arg)
        }

        override fun visitMemberSelect(node: MemberSelectTree, arg: Unit) {
            val key = node.identifier.toString()
            val parent = currentPath.parentPath.leaf
            when {
                parent is MethodInvocationTree && parent.methodSelect === node -> Unit
                key == "length" -> require(trees.getTypeMirror(TreePath(currentPath, node.expression)).kind == TypeKind.ARRAY)
                key == "class" -> require(parent is MethodInvocationTree && parent.arguments.singleOrNull() === node &&
                    direct(node.expression) == slotType && mode == "slots")
                else -> {
                    val member = symbol()
                    require((member.kind == ElementKind.FIELD && member.enclosingElement in authored &&
                        node.expression.toString() == "this") ||
                        (member.kind == ElementKind.ENUM_CONSTANT && member.enclosingElement == slotType &&
                            direct(node.expression) == slotType))
                    roles.add("member:" + name(member.enclosingElement) + ":" + key)
                }
            }
            super.visitMemberSelect(node, arg)
        }

        override fun visitIdentifier(node: IdentifierTree, arg: Unit) {
            val member = symbol()
            if (member is TypeElement) {
                val key = member.qualifiedName.toString()
                require(member in authored || member == slotType || member == idType || key in allowedImports ||
                    key in setOf("java.lang.String", "java.lang.Math", "java.lang.Boolean", "java.lang.Float",
                        "java.lang.Double", "java.lang.Exception", "java.lang.Object"))
                if (member == slotType) {
                    span(node, slotType.simpleName.toString(), "EquipmentSlot")
                    slotUses++
                }
            } else {
                require(member.kind in setOf(ElementKind.FIELD, ElementKind.LOCAL_VARIABLE,
                    ElementKind.PARAMETER, ElementKind.METHOD, ElementKind.CONSTRUCTOR))
                if (member.kind == ElementKind.FIELD) require(member.enclosingElement in authored)
            }
            super.visitIdentifier(node, arg)
        }

        override fun visitBinary(node: BinaryTree, arg: Unit) {
            require(typeOf(node.leftOperand) == "int" && typeOf(node.rightOperand) == "int")
            super.visitBinary(node, arg)
        }

        override fun visitReturn(node: ReturnTree, arg: Unit) {
            if (mode == "slots") require(returnedSet != null && direct(node.expression) == returnedSet)
            super.visitReturn(node, arg)
        }

        override fun scan(tree: Tree?, arg: Unit) {
            if (tree == null) return
            when (tree.kind) {
                Tree.Kind.MODIFIERS, Tree.Kind.ANNOTATION, Tree.Kind.BLOCK,
                Tree.Kind.METHOD, Tree.Kind.VARIABLE, Tree.Kind.RETURN, Tree.Kind.TRY, Tree.Kind.CATCH,
                Tree.Kind.EXPRESSION_STATEMENT, Tree.Kind.METHOD_INVOCATION, Tree.Kind.NEW_CLASS,
                Tree.Kind.FOR_LOOP, Tree.Kind.IF, Tree.Kind.PARENTHESIZED, Tree.Kind.ASSIGNMENT,
                Tree.Kind.LESS_THAN, Tree.Kind.PLUS, Tree.Kind.POSTFIX_INCREMENT, Tree.Kind.PREFIX_INCREMENT,
                Tree.Kind.PRIMITIVE_TYPE, Tree.Kind.PARAMETERIZED_TYPE, Tree.Kind.ARRAY_TYPE, Tree.Kind.ARRAY_ACCESS,
                Tree.Kind.IDENTIFIER, Tree.Kind.MEMBER_SELECT, Tree.Kind.INT_LITERAL, Tree.Kind.STRING_LITERAL,
                Tree.Kind.FLOAT_LITERAL, Tree.Kind.DOUBLE_LITERAL, Tree.Kind.BOOLEAN_LITERAL, Tree.Kind.NULL_LITERAL -> Unit
                else -> error("Outside stock slot record grammar: " + tree.kind)
            }
            super.scan(tree, arg)
        }
    }
}
