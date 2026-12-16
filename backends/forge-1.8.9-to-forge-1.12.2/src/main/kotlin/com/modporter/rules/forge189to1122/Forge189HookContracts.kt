package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.file.Files
import java.nio.file.Path

/** Bind emitted static invocations to author declarations before migrating ASM selectors. */
internal class Forge189HookContracts : ProjectScopedPass {
    override val name = "Forge 1.12.2 model and hand callback contracts"
    override val order = 121
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private data class Source(val file: Path, val cu: CompilationUnit) {
        val pkg = cu.packageDeclaration.get().nameAsString
        val methods get() = cu.types.flatMap { it.methods }
        fun contains(value: String) = cu.findAll(StringLiteralExpr::class.java).any { it.asString() == value }
        fun mapping(srg: String): AssignExpr? = cu.findAll(AssignExpr::class.java).singleOrNull {
            val call = it.value as? MethodCallExpr
            call?.arguments?.firstOrNull()?.toString() == "\"$srg\""
        }
        fun body() = methods.singleOrNull {
            it.typeAsString == "boolean" && it.parameters.size == 1 && it.parameters[0].typeAsString == "List<MethodNode>"
        }
        fun condition(srg: String): IfStmt? {
            val field = mapping(srg)?.target?.toString()?.removePrefix("this.") ?: return null
            return body()?.findAll(IfStmt::class.java)?.singleOrNull { branch ->
                branch.condition.findAll(NameExpr::class.java).any { it.nameAsString == field }
            }
        }
    }

    private fun run(project: Path, apply: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val writes = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val access = sortedSetOf<String>()
        val errors = mutableListOf<String>()
        val texts = Forge189JavaLayout.javaFiles(project).associateWith { Files.readString(it) }
        val parsed = mutableMapOf<Path, Source>()
        fun read(file: Path): Source? {
            if (file in parsed) return parsed[file]
            val cu = parser.parse(texts.getValue(file)).result.orElse(null) ?: return null
            if (!cu.packageDeclaration.isPresent) return null
            return Source(file, cu).also { parsed[file] = it }
        }
        fun write(path: Path, text: String, rule: String) {
            if (!parser.parse(text).isSuccessful) {
                errors += "Cannot reparse " + project.relativize(path) + " after $rule"
                return
            }
            writes[path] = text
            changes += Change(project.relativize(path), 1, name, "", path.fileName.toString(), Confidence.HIGH, rule)
        }
        for ((file, text) in texts) {
            if ("ModelLoader\$VanillaModelWrapper" !in text) continue
            val unit = read(file) ?: continue
            if (model(unit)) {
                access += "public net.minecraftforge.client.model.ModelLoader\$VanillaModelWrapper"
                access += "public net.minecraftforge.client.model.ModelLoader\$VanillaModelWrapper model"
                write(file, unit.cu.toString(), "forge189-1122-static-model-wrapper")
            }
        }
        val asm = texts.filterValues { "org.objectweb.asm" in it && "MethodNode" in it }
            .keys.mapNotNull { read(it) }
        for ((pkg, files) in asm.groupBy { it.pkg }) {
            val targets = files.mapNotNull { source ->
                source.cu.findAll(ExplicitConstructorInvocationStmt::class.java)
                    .mapNotNull { (it.arguments.firstOrNull() as? StringLiteralExpr)?.asString() }
                    .singleOrNull { it.startsWith("net.minecraft.") }?.let { it to source }
            }.groupBy({ it.first }, { it.second }).mapNotNull { (k, v) -> v.singleOrNull()?.let { k to it } }.toMap()
            val player = targets["net.minecraft.entity.player.EntityPlayer"] ?: continue
            if (!player.contains("func_71036_o") || !player.contains("func_70998_m") || !player.contains("func_70062_b")) continue
            val bindings = mutableMapOf<String, String>()
            val constants = files.flatMap { unit ->
                unit.cu.types.flatMap { it.fields }.filter { it.isStatic && it.isFinal }.flatMap { it.variables }
            }.mapNotNull { v -> (v.initializer.orElse(null) as? StringLiteralExpr)?.let { v.nameAsString to it.asString() } }
                .groupBy({ it.first }, { it.second })
            val sources = texts.keys.groupBy { it.fileName.toString().removeSuffix(".java") }
            fun bind(symbol: String, from: List<Source>, result: String, vararg params: String) {
                val calls = from.flatMap { u ->
                    u.cu.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "MethodInsnNode" }.map { it.arguments } +
                        u.cu.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "visitMethodInsn" }.map { it.arguments }
                }
                val matches = mutableSetOf<String>()
                for (args in calls) {
                    if (args.size < 4 || args[0].toString().substringAfterLast('.') != "INVOKESTATIC") continue
                    val owner = when (val arg = args[1]) {
                        is NameExpr -> constants[arg.nameAsString]?.distinct()?.singleOrNull()
                        is StringLiteralExpr -> arg.asString()
                        else -> null
                    }?.replace('/', '.') ?: continue
                    val method = (args[2] as? StringLiteralExpr)?.asString() ?: continue
                    val file = sources[owner.substringAfterLast('.')]?.singleOrNull {
                        read(it)?.pkg == owner.substringBeforeLast('.')
                    } ?: continue
                    if (read(file)?.methods?.any { m ->
                            m.isPublic && m.isStatic && m.nameAsString == method &&
                                m.typeAsString.substringAfterLast('.') == result &&
                                m.parameters.map { it.typeAsString.substringAfterLast('.') } == params.toList()
                        } == true) matches += "$owner.$method"
                }
                matches.singleOrNull()?.let { bindings[symbol] = it }
            }
            val render = targets["net.minecraft.client.renderer.RenderItem"]
            val remote = targets["net.minecraft.client.entity.EntityOtherPlayerMP"]
            bind("WRITE", files.filter { it.cu.types.any { t -> t.isClassOrInterfaceDeclaration &&
                t.asClassOrInterfaceDeclaration().implementedTypes.any { i -> i.nameAsString == "IClassTransformer" } } },
                "void", "EntityPlayer", "ItemStack")
            bind("TICK", listOf(player), "ItemStack", "EntityPlayer", "ItemStack")
            bind("FINISH", listOf(player), "ItemStack", "EntityPlayer", "ItemStack", "int", "ItemStack", "int")
            bind("INTERACT", listOf(player), "boolean", "EntityPlayer", "Entity")
            bind("MODEL", listOfNotNull(render), "IBakedModel", "ItemStack", "EntityLivingBase")
            bind("REMOTE", listOfNotNull(remote), "boolean", "EntityOtherPlayerMP", "boolean")
            if (!bindings.keys.containsAll(listOf("WRITE", "TICK", "FINISH", "INTERACT"))) {
                errors += "Unresolved inventory transformer callbacks in $pkg: " + bindings.keys
                continue
            }
            val callbackOwner = bindings.getValue("WRITE").substringBeforeLast('.')
            val ownerPackage = callbackOwner.substringBeforeLast('.')
            val ownerFile = sources.getValue(callbackOwner.substringAfterLast('.')).single { read(it)?.pkg == ownerPackage }
            val runtimePkg = "$ownerPackage.modporter1122"
            fun emit(dir: Path, type: String) {
                val path = dir.resolve("$type.java")
                val resource = "/routes/forge189to1122/$type.jtxt"
                var content = requireNotNull(javaClass.getResourceAsStream(resource)).bufferedReader().use { it.readText() }
                    .replace("@PKG@", runtimePkg).replace("@ASM@", pkg).replace("@OWNER@", runtimePkg.replace('.', '/'))
                for ((symbol, value) in bindings) content = content.replace("@$symbol@", value)
                if (Files.exists(path) && Files.readString(path) != content) {
                    errors += "Existing incompatible helper " + project.relativize(path)
                } else write(path, content, "forge189-1122-hand-dispatch")
            }
            val dir = ownerFile.parent.resolve("modporter1122")
            emit(dir, "LegacyHandDispatch")
            emit(player.file.parent, "LegacyHandTargets")
            if (render != null || remote != null) {
                if (!bindings.keys.containsAll(listOf("MODEL", "REMOTE"))) {
                    errors += "Unresolved model or client update callback in $pkg"
                    continue
                }
                emit(dir, "LegacyModelDispatch")
            }
            access += "public net.minecraft.entity.EntityLivingBase func_184606_a_(Lnet/minecraft/item/ItemStack;)V"
            access += "public net.minecraft.entity.EntityLivingBase func_184584_a(Lnet/minecraft/item/ItemStack;I)V"
            try {
                for ((owner, source) in targets) {
                    if (lower(owner, source)) write(source.file, source.cu.toString(), "forge189-1122-hand-hooks")
                }
            } catch (e: IllegalArgumentException) {
                errors += "Unsupported transformer contract in $pkg: " + e.message
            }
        }
        if (apply && errors.isEmpty()) {
            writes.forEach { (file, text) -> Files.createDirectories(file.parent); Files.writeString(file, text) }
            if (access.isNotEmpty()) {
                val root = Forge189JavaLayout.resourceRoots(project).firstOrNull() ?: project.resolve("src/main/resources")
                val at = root.resolve("META-INF/modporter_at.cfg")
                Files.createDirectories(at.parent)
                val old = if (Files.isRegularFile(at)) Files.readAllLines(at) else emptyList()
                Files.writeString(at, (old + access).distinct().joinToString("\n", postfix = "\n"))
                Forge189To1122TypedApiPass().wireAccessTransformerInBuild(project.resolve("build.gradle"),
                    project.relativize(at).toString().replace('\\', '/'))
            }
        }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors)
    }

    private fun model(unit: Source): Boolean {
        val wrap = unit.methods.singleOrNull { m ->
            m.typeAsString == "IBakedModel" && m.parameters.map { it.typeAsString } == listOf("ModelBlock", "ResourceLocation") &&
                m.findAll(StringLiteralExpr::class.java).any { it.asString() == "net.minecraftforge.client.model.ModelLoader\$VanillaModelWrapper" } &&
                m.findAll(MethodCallExpr::class.java).any { call ->
                    call.arguments.map { it.toString() } == listOf("ModelLoader.class", "ResourceLocation.class", "ModelBlock.class", "ModelBlockAnimation.class")
                }
        } ?: return false
        val loader = wrap.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "newInstance" && it.arguments.size == 4 && it.arguments[1].isNullLiteralExpr
        }?.arguments?.get(0) as? NameExpr ?: return false
        if (unit.cu.types.flatMap { it.fields }.flatMap { it.variables }.none {
                it.nameAsString == loader.nameAsString && it.typeAsString == "ModelLoader"
            }) return false
        val model = wrap.parameters[0].nameAsString
        val loc = wrap.parameters[1].nameAsString
        wrap.setBody(StaticJavaParser.parseBlock("""
            {
                String path = $loc.getResourcePath();
                if (path.startsWith("models/")) path = path.substring(7);
                ResourceLocation animation = new ResourceLocation($loc.getResourceDomain(), "armatures/" + path + ".json");
                IModel wrapper = $loader.new VanillaModelWrapper($loc, $model, false,
                    net.minecraftforge.client.model.animation.ModelBlockAnimation.loadVanillaAnimation(
                        net.minecraft.client.Minecraft.getMinecraft().getResourceManager(), animation));
                return wrapper.bake(net.minecraft.client.renderer.block.model.ModelRotation.X0_Y0,
                    net.minecraftforge.client.model.Attributes.DEFAULT_BAKED_FORMAT,
                    tex -> net.minecraft.client.Minecraft.getMinecraft().getTextureMapBlocks().getAtlasSprite(tex.toString()));
            }
        """))
        for (m in unit.methods) {
            if (m.typeAsString != "ModelBlock" || m.parameters.map { it.typeAsString } != listOf("IModel")) continue
            if (m.findAll(ClassExpr::class.java).none { it.typeAsString == "ModelBlock" }) continue
            val obj = m.parameters[0].nameAsString
            m.setBody(StaticJavaParser.parseBlock("""
                {
                    return $obj instanceof ModelLoader.VanillaModelWrapper
                        ? ((ModelLoader.VanillaModelWrapper) $obj).model : null;
                }
            """))
        }
        unit.cu.imports.filter { it.nameAsString.substringAfterLast('.') in setOf("Field", "Constructor") &&
            unit.cu.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                .none { type -> type.nameAsString == it.nameAsString.substringAfterLast('.') }
        }.forEach { it.remove() }
        return true
    }

    private fun lower(owner: String, unit: Source): Boolean {
        fun method(name: String) = requireNotNull(unit.body()) { "No method list for $name" }
        fun conditional(srg: String) = requireNotNull(unit.condition(srg)) { "No selector branch for $srg" }
        fun methodVar(branch: IfStmt) = requireNotNull(
            branch.findAncestor(ForEachStmt::class.java).orElse(null)?.variable?.variables?.firstOrNull()?.nameAsString
        ) { "Missing MethodNode iteration" }
        fun counter(handler: MethodDeclaration): String {
            val predicate = handler.findAll(ReturnStmt::class.java).mapNotNull {
                it.expression.orElse(null) as? BinaryExpr
            }.singleOrNull { it.operator == BinaryExpr.Operator.EQUALS && it.left.isNameExpr && it.right.isIntegerLiteralExpr }
            return requireNotNull(predicate) { "Expected a counted patch postcondition" }.left.toString()
        }
        fun direct(old: String, next: String, dev: String, desc: String, hook: String) {
            val ctor = requireNotNull(unit.cu.findAll(ExplicitConstructorInvocationStmt::class.java)
                .singleOrNull { it.arguments.size == 3 && it.arguments[1].toString() == "\"$old\"" }) { "Unknown selector for $owner" }
            val target = requireNotNull(unit.methods.singleOrNull { m ->
                m.type.isVoidType && m.parameters.size == 1 && m.parameters[0].typeAsString == "MethodNode"
            }) { "Missing ASM body for $owner" }
            val key = target.parameters[0].nameAsString
            ctor.setArgument(1, StringLiteralExpr(next))
            ctor.setArgument(2, StaticJavaParser.parseExpression("new String[]{\"$dev\", \"$desc\"}"))
            target.setBody(StaticJavaParser.parseBlock("""
                { if (!LegacyHandTargets.$hook($key)) throw new IllegalStateException("Missing $owner.$dev hand operation"); }
            """))
        }
        fun install(srg: String, finish: Boolean, parent: String) {
            val handler = method(srg)
            val list = handler.parameters[0].nameAsString
            val count = counter(handler)
            val field = requireNotNull(unit.mapping(srg)).target.toString()
            val branch = conditional(srg)
            val replacement = branch.elseStmt.orElse(null)
            if (replacement != null) branch.replace(replacement.clone()) else {
                val outer = branch.parentNode.orElse(null)
                if (outer is IfStmt && outer.elseStmt.orElse(null) === branch) outer.removeElseStmt()
                else branch.remove()
            }
            val block = handler.body.get()
            val at = block.statements.indexOfLast { it is ReturnStmt }
            require(at >= 0)
            block.addStatement(at, StaticJavaParser.parseStatement(
                "if (LegacyHandTargets.install($list, $finish, \"$parent\", $field)) $count++;"
            ))
        }
        fun rename(old: String, next: String, dev: String) {
            val call = requireNotNull(unit.mapping(old)).value.asMethodCallExpr()
            require(call.arguments.size == 2 && call.arguments[1].isStringLiteralExpr)
            call.setArgument(0, StringLiteralExpr(next))
            call.setArgument(1, StringLiteralExpr(dev))
        }
        val ep = "Lnet/minecraft/entity/player/EntityPlayer;"
        val item = "Lnet/minecraft/item/ItemStack;"
        val world = "Lnet/minecraft/world/World;"
        val hand = "Lnet/minecraft/util/EnumHand;"
        val action = "Lnet/minecraft/util/EnumActionResult;"
        when (owner) {
            "net.minecraft.client.renderer.RenderItem" ->
                direct("func_175049_a", "func_184392_a", "renderItem",
                    "(" + item + "Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/renderer/block/model/ItemCameraTransforms\$TransformType;Z)V", "render")
            "net.minecraft.client.multiplayer.PlayerControllerMP" ->
                direct("func_78769_a", "func_187101_a", "processRightClick", "($ep$world$hand)$action", "store")
            "net.minecraft.server.management.PlayerInteractionManager" ->
                direct("func_73085_a", "func_187250_a", "processRightClick", "($ep$world$item$hand)$action", "store")
            "net.minecraft.entity.player.EntityPlayer", "net.minecraft.client.entity.EntityOtherPlayerMP" -> {
                val local = owner.endsWith(".EntityPlayer")
                val count = counter(method(owner))
                val tick = conditional("func_70071_h_")
                val variable = methodVar(tick)
                val call = if (local) "tick" else "remoteTick"
                tick.setThenStmt(StaticJavaParser.parseBlock("{ if (LegacyHandTargets.$call($variable)) $count++; }"))
                if (local) {
                    val interact = conditional("func_70998_m")
                    interact.setCondition(StaticJavaParser.parseExpression("LegacyHandTargets.interaction($variable)"))
                    interact.setThenStmt(StaticJavaParser.parseBlock("{ $count++; }"))
                    rename("func_70998_m", "func_190775_a", "interactOn")
                    install("func_71036_o", true, "net/minecraft/entity/EntityLivingBase")
                }
                val slot = requireNotNull(unit.mapping("func_70062_b"))
                install("func_70062_b", false, if (local) "net/minecraft/entity/EntityLivingBase" else "net/minecraft/client/entity/AbstractClientPlayer")
                val selector = slot.value.asMethodCallExpr()
                selector.setArgument(0, StringLiteralExpr("func_184201_a"))
                selector.setArgument(1, StringLiteralExpr("setItemStackToSlot"))
            }
            "net.minecraft.client.network.NetHandlerPlayClient" -> {
                val held = conditional("func_147257_a")
                val variable = methodVar(held)
                val callback = requireNotNull(held.thenStmt.findAll(ObjectCreationExpr::class.java).singleOrNull {
                    it.type.nameAsString == "MethodInsnNode" && it.arguments.size >= 4 &&
                        it.arguments[0].toString().endsWith("INVOKESTATIC") && it.arguments[3].toString() == "\"(I)Z\""
                }) { "Expected one selected-slot predicate" }
                val args = callback.arguments
                val expression = "LegacyHandTargets.hotbar($variable, " + args[1] + ", " + args[2] + ")"
                val count = counter(method(owner))
                held.setThenStmt(StaticJavaParser.parseBlock("{ if ($expression) $count++; }"))
            }
            "net.minecraft.network.NetHandlerPlayServer" -> {
                val use = conditional("func_147346_a")
                val called = use.thenStmt.findAll(MethodCallExpr::class.java).singleOrNull {
                    it.arguments.size == 1 && it.arguments[0].toString() == methodVar(use)
                } ?: throw IllegalArgumentException("No use handler")
                val operation = requireNotNull(unit.methods.singleOrNull {
                    it.nameAsString == called.nameAsString && it.typeAsString == "boolean" &&
                        it.parameters.size == 1 && it.parameters[0].typeAsString == "MethodNode"
                })
                val key = operation.parameters[0].nameAsString
                operation.setBody(StaticJavaParser.parseBlock("{ return LegacyHandTargets.useBlock($key); }"))
                rename("func_147346_a", "func_184337_a", "processTryUseItemOnBlock")
            }
            else -> return false
        }
        return true
    }
}
