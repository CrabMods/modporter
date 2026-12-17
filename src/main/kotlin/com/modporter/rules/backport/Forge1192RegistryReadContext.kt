package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import java.nio.file.Path

/** Additional lexical owners for built-in registry reads. Never resolve
 * arbitrary parents or change the order of buffer/registry/argument reads.
 * Records supply their own fields but inherit no member types from Record.
 * The resource and recipe hierarchies are separately pinned SDK surfaces. */
internal object Forge1192RegistryReadContext {
    private const val PACK = "net.minecraft.server.packs.resources"
    private const val CRAFT = "net.minecraft.world.item.crafting"
    private const val LISTENER = "$PACK.SimpleJsonResourceReloadListener"
    private const val RECIPE = "$CRAFT.CraftingRecipe"
    private const val SERIALIZER = "$CRAFT.RecipeSerializer"
    private const val BUF = "net.minecraft.network.FriendlyByteBuf"
    private const val MOB = "net.minecraft.world.effect.MobEffect"
    private const val ITEM = "net.minecraft.world.item.Item"

    private const val GUI = "net.minecraft.client.gui"
    private const val SCREEN = "$GUI.screens.inventory.AbstractContainerScreen"
    private const val BLOCK_ITEM = "net.minecraft.world.item.BlockItem"
    private const val LOCATION = "net.minecraft.resources.ResourceLocation"

    // Concrete class and interface paths on both SDKs. The 1.19.2 listener
    // graph includes GuiComponent/Widget; 1.20.1 exposes TabOrderedElement
    // and Renderable. None declares a field or member type called net.
    private val screenFamilies = setOf(
        SCREEN, "$GUI.screens.Screen", "$GUI.screens.inventory.MenuAccess",
        "$GUI.components.events.AbstractContainerEventHandler", "$GUI.components.events.ContainerEventHandler",
        "$GUI.components.events.GuiEventListener", "$GUI.components.TabOrderedElement",
        "$GUI.components.Renderable", "$GUI.GuiComponent", "$GUI.components.Widget", "java.lang.Object",
        BLOCK_ITEM, "net.minecraft.world.level.block.Block", "net.minecraft.core.DefaultedRegistry", LOCATION,
    )

    private const val MENU = "net.minecraft.world.inventory.AbstractContainerMenu"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val BUILT_INS = "net.minecraft.core.registries.BuiltInRegistries"
    private val menuFamilies = setOf(
        MENU, STACK, ITEM, BLOCK_ITEM, "net.minecraft.world.level.block.Block", LOCATION,
        "net.minecraft.core.DefaultedRegistry", "java.lang.Object",
    )

    private val scopes = setOf(LISTENER, RECIPE, SERIALIZER, BUF)
    private val aliases = scopes.map { it.substringAfterLast('.') }.toSet()
    private val resourceFamilies = setOf(
        LISTENER, "$PACK.SimplePreparableReloadListener", "$PACK.PreparableReloadListener",
    )
    private val craftFamilies = setOf(
        RECIPE, SERIALIZER, "$CRAFT.Recipe", "net.minecraftforge.common.extensions.IForgeRecipeSerializer",
        BUF, "net.minecraftforge.common.extensions.IForgeFriendlyByteBuf", "net.minecraft.core.IdMap",
        "net.minecraft.core.DefaultedRegistry", ITEM,
    )
    private val recordFamilies = setOf("java.lang.Record", "java.lang.Object")

    // The only extra on-demand packages considered are the pinned JDK and
    // Gson packages, checked to have none of the admitted lexical names.
    private fun nativeType(unit: CompilationUnit, type: ClassOrInterfaceType, owner: String): Boolean {
        val brief = owner.substringAfterLast('.')
        if (type.nameWithScope != brief) return false
        val exact = unit.imports.filter { !it.isAsterisk && it.name.identifier == brief }
        if (exact.isNotEmpty()) return exact.size == 1 && !exact.single().isStatic && exact.single().nameAsString == owner
        val pkg = owner.substringBeforeLast('.')
        if (pkg != PACK && pkg != CRAFT) return false
        val stars = unit.imports.filter { it.isAsterisk }
        return stars.count { it.nameAsString == pkg } == 1 &&
            stars.all { !it.isStatic && it.nameAsString in setOf(pkg, "java.util", "com.google.gson") }
    }

    private fun registryQuery(call: MethodCallExpr, field: FieldAccessExpr): Boolean =
        call.scope.orElse(null) === field && call.arguments.size == 1 &&
            !call.arguments[0].isNullLiteralExpr && call.nameAsString in setOf("get", "containsKey")

    private fun bufferCall(
        unit: CompilationUnit, method: MethodDeclaration, call: MethodCallExpr, field: FieldAccessExpr,
    ): Boolean {
        val arity = when (call.nameAsString) {
            "readById" -> 1
            "writeId" -> 2
            else -> return false
        }
        if (call.arguments.size != arity || call.arguments.first() !== field) return false
        val arg = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val param = method.parameters.singleOrNull { it.nameAsString == arg } ?: return false
        if (param.isVarArgs || method.findAll(Parameter::class.java).any { it !== param && it.nameAsString == arg } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == arg } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == arg }) return false
        val declared = param.type as? ClassOrInterfaceType ?: return false
        return !declared.typeArguments.isPresent && nativeType(unit, declared, BUF)
    }

    private fun concrete(type: ClassOrInterfaceDeclaration): Boolean =
        !type.isInterface && type.typeParameters.isEmpty()

    private fun codecOwners(
        unit: CompilationUnit, inner: ClassOrInterfaceDeclaration, outer: ClassOrInterfaceDeclaration,
    ): Boolean {
        if (!concrete(inner) || !inner.isStatic || inner.extendedTypes.isNotEmpty() ||
            !concrete(outer) || outer.extendedTypes.isNotEmpty() || outer.parentNode.orElse(null) !== unit) return false
        val codec = inner.implementedTypes.singleOrNull() ?: return false
        val result = codec.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return false
        val recipe = outer.implementedTypes.singleOrNull() ?: return false
        return result.nameWithScope == outer.nameAsString && !result.typeArguments.isPresent &&
            nativeType(unit, codec, SERIALIZER) && !recipe.typeArguments.isPresent &&
            nativeType(unit, recipe, RECIPE)
    }

    /** Keep the precise registry read, including its position before the
     * (possibly virtual) getBlock invocation. No conversion of the getter,
     * no substitute lookup and no assumption that its result is non-null. */
    private fun screenKey(unit: CompilationUnit, field: FieldAccessExpr): Set<String>? {
        if (field.nameAsString != "BLOCK" ||
            field.scope.tokenRange.orElse(null)?.toString() != "net.minecraft.core.registries.BuiltInRegistries" ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier == "net" } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.scope.orElse(null) !== field || call.nameAsString != "getKey" || call.typeArguments.isPresent)
            return null
        val getter = call.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (getter.nameAsString != "getBlock" || getter.typeArguments.isPresent || getter.arguments.isNotEmpty())
            return null
        val item = (getter.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (method.isStatic || method.typeParameters.isNotEmpty() || !concrete(host) ||
            host.parentNode.orElse(null) !== unit || host.implementedTypes.isNotEmpty()) return null
        val base = host.extendedTypes.singleOrNull() ?: return null
        val menu = base.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: return null
        if (menu.typeArguments.isPresent || base.annotations.isNotEmpty() ||
            base.nameWithScope != SCREEN && !nativeType(unit, base, SCREEN)) return null

        val names = setOf("net", "AbstractContainerScreen", "ResourceLocation", "BlockItem")
        if (item in names || unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == "net" } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == "net" } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString == "net" }) return null

        fun exact(type: Type, owner: String): Boolean {
            val id = type as? ClassOrInterfaceType ?: return false
            return id.annotations.isEmpty() && id.typeArguments.isEmpty &&
                (id.nameWithScope == owner || nativeType(unit, id, owner))
        }
        val statement = when (val result = call.parentNode.orElse(null)) {
            is ReturnStmt -> {
                if (!exact(method.type, LOCATION)) return null
                result
            }
            is VariableDeclarator -> {
                if (result.initializer.orElse(null) !== call ||
                    !result.type.isVarType && !exact(result.type, LOCATION)) return null
                val declaration = result.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                if (declaration.variables.singleOrNull() !== result) return null
                declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
            }
            else -> return null
        }
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        val body = method.body.orElse(null) ?: return null
        if (method.findAll(VariableDeclarator::class.java).any { it.nameAsString == item }) return null
        val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == item }
        val patterns = method.findAll(TypePatternExpr::class.java).filter { it.nameAsString == item }
        if (block === body) {
            val parameter = parameters.singleOrNull() ?: return null
            if (parameter.parentNode.orElse(null) !== method || parameter.isVarArgs ||
                !exact(parameter.type, BLOCK_ITEM) || patterns.isNotEmpty()) return null
        } else {
            // Require the exact positive binding, not merely a pattern
            // elsewhere in this method or on one branch of an expression.
            val test = block.parentNode.orElse(null) as? IfStmt ?: return null
            if (test.parentNode.orElse(null) !== body || test.thenStmt !== block || parameters.isNotEmpty()) return null
            val match = test.condition as? InstanceOfExpr ?: return null
            val pattern = match.pattern.orElse(null) as? TypePatternExpr ?: return null
            if (pattern !== patterns.singleOrNull() || !exact(pattern.type, BLOCK_ITEM)) return null
        }
        return screenFamilies
    }

    // Both SDK menu bases extend Object directly. Neither base contributes
    // a BuiltInRegistries or Registry member. Other bases and extra
    // interfaces can capture the new short name and must stay open.
    private fun menuKey(unit: CompilationUnit, field: FieldAccessExpr): Set<String>? {
        if ((field.scope as? NameExpr)?.nameAsString != "BuiltInRegistries" ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in setOf("Registry", "net") } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        val direct = unit.imports.singleOrNull { it.name.identifier == "BuiltInRegistries" } ?: return null
        val spelling = direct.tokenRange.orElse(null)?.toString() ?: return null
        if (direct.nameAsString != BUILT_INS || direct.comment.isPresent ||
            "/*" in spelling || "//" in spelling) return null

        val method = field.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val body = method.body.orElse(null) ?: return null
        val host = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (method.isStatic || method.typeParameters.isNotEmpty() || !concrete(host) ||
            host.parentNode.orElse(null) !== unit || host.implementedTypes.isNotEmpty()) return null
        fun exact(type: Type, owner: String): Boolean {
            val id = type as? ClassOrInterfaceType ?: return false
            return id.annotations.isEmpty() && id.typeArguments.isEmpty &&
                (id.nameWithScope == owner || nativeType(unit, id, owner))
        }
        val base = host.extendedTypes.singleOrNull() ?: return null
        if (!exact(base, MENU)) return null
        val names = setOf("net", "AbstractContainerMenu", "ItemStack", "BlockItem", "ResourceLocation")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in names }) return null

        // Match the precise checkcast and both virtual calls. Leave them
        // where they are: neither a successful cast nor a pure getter is assumed.
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.scope.orElse(null) !== field || call.nameAsString != "getKey" || call.typeArguments.isPresent)
            return null
        val block = call.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (block.nameAsString != "getBlock" || block.arguments.isNotEmpty() || block.typeArguments.isPresent)
            return null
        val enclosed = block.scope.orElse(null) as? EnclosedExpr ?: return null
        val cast = enclosed.inner as? CastExpr ?: return null
        if (!exact(cast.type, BLOCK_ITEM)) return null
        val getter = cast.expression as? MethodCallExpr ?: return null
        if (getter.nameAsString != "getItem" || getter.arguments.isNotEmpty() || getter.typeArguments.isPresent)
            return null
        val stack = (getter.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        if (stack in names || method.findAll(TypePatternExpr::class.java).any { it.nameAsString == stack })
            return null

        val statement = when (val result = call.parentNode.orElse(null)) {
            is ReturnStmt -> {
                if (!exact(method.type, LOCATION)) return null
                result
            }
            is VariableDeclarator -> {
                if (result.initializer.orElse(null) !== call ||
                    !result.type.isVarType && !exact(result.type, LOCATION)) return null
                val decl = result.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                if (decl.variables.singleOrNull() !== result) return null
                decl.parentNode.orElse(null) as? ExpressionStmt ?: return null
            }
            is MethodCallExpr -> {
                if (result.scope.orElse(null) !== call || result.nameAsString != "equals" ||
                    result.arguments.size != 1 || result.typeArguments.isPresent) return null
                val condition = result.parentNode.orElse(null) as? BinaryExpr ?: return null
                if (condition.right !== result || condition.operator != BinaryExpr.Operator.AND) return null
                val guard = condition.parentNode.orElse(null) as? IfStmt ?: return null
                if (guard.condition !== condition) return null
                guard
            }
            else -> return null
        }
        if (statement.parentNode.orElse(null) !== body) return null
        val parameters = method.findAll(Parameter::class.java).filter { it.nameAsString == stack }
        val locals = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString == stack }
        if (locals.isEmpty()) {
            val arg = parameters.singleOrNull() ?: return null
            if (arg.parentNode.orElse(null) !== method || arg.isVarArgs || !exact(arg.type, STACK)) return null
        } else {
            val local = locals.singleOrNull() ?: return null
            if (parameters.isNotEmpty() || local.initializer.isEmpty || !exact(local.type, STACK)) return null
            val decl = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
            if (decl.variables.singleOrNull() !== local) return null
            val init = decl.parentNode.orElse(null) as? ExpressionStmt ?: return null
            val index = body.statements.indexOfFirst { it === init }
            if (index < 0 || index >= body.statements.indexOfFirst { it === statement }) return null
        }
        return menuFamilies
    }

    // Unqualified project record names must be unique even after the move.
    // Reserve both official SDKs' top-level names in the four packages below,
    // java.lang (JDK 17), and inherited menu fields. In particular Wearable
    // is an extra possible binding on 1.19.2. No class loading or resolution
    // against the process class path is appropriate for project sources.
    private val menuCollisions = """
        AbstractMethodError AbstractStringBuilder Appendable ApplicationShutdownHooks ArithmeticException
        ArrayIndexOutOfBoundsException ArrayStoreException AssertionError AssertionStatusDirectives
        AutoCloseable Boolean BootstrapMethodError Byte CharSequence Character CharacterData CharacterData00
        CharacterData01 CharacterData02 CharacterData03 CharacterData0E CharacterDataLatin1
        CharacterDataPrivateUse CharacterDataUndefined CharacterName Class ClassCastException
        ClassCircularityError ClassFormatError ClassLoader ClassNotFoundException ClassValue
        CloneNotSupportedException Cloneable Comparable Compiler CompoundEnumeration ConditionalSpecialCasing
        Deprecated Double Enum EnumConstantNotPresentException Error Exception ExceptionInInitializerError
        FdLibm Float FunctionalInterface IllegalAccessError IllegalAccessException IllegalArgumentException
        IllegalCallerException IllegalMonitorStateException IllegalStateException IllegalThreadStateException
        IncompatibleClassChangeError IndexOutOfBoundsException InheritableThreadLocal InstantiationError
        InstantiationException Integer InternalError InterruptedException Iterable LayerInstantiationException
        LinkageError LiveStackFrame LiveStackFrameInfo Long Math Module ModuleLayer NamedPackage
        NegativeArraySizeException NoClassDefFoundError NoSuchFieldError NoSuchFieldException NoSuchMethodError
        NoSuchMethodException NullPointerException Number NumberFormatException Object OutOfMemoryError Override
        Package Process ProcessBuilder ProcessEnvironment ProcessHandle ProcessHandleImpl ProcessImpl
        PublicMethods Readable Record ReflectiveOperationException Runnable Runtime RuntimeException
        RuntimePermission SafeVarargs SecurityException SecurityManager Short Shutdown StackFrameInfo
        StackOverflowError StackStreamFactory StackTraceElement StackWalker StrictMath String StringBuffer
        StringBuilder StringCoding StringConcatHelper StringIndexOutOfBoundsException StringLatin1 StringUTF16
        SuppressWarnings System Terminator Thread ThreadDeath ThreadGroup ThreadLocal Throwable
        TypeNotPresentException UnknownError UnsatisfiedLinkError UnsupportedClassVersionError
        UnsupportedOperationException VerifyError VersionProps VirtualMachineError Void WeakPairMap BossEvent
        Clearable CompoundContainer Container ContainerHelper ContainerListener Containers Difficulty
        DifficultyInstance InteractionHand InteractionResult InteractionResultHolder LockCode MenuProvider
        Nameable RandomSequence RandomSequences SimpleContainer SimpleMenuProvider WorldlyContainer
        WorldlyContainerHolder Abilities ChatVisiblity Inventory Player PlayerModelPart ProfileKeyPair
        ProfilePublicKey StackedContents AbstractContainerMenu AbstractFurnaceMenu AnvilMenu BeaconMenu
        BlastFurnaceMenu BrewingStandMenu CartographyTableMenu ChestMenu ClickAction ClickType ContainerData
        ContainerLevelAccess ContainerSynchronizer CraftingContainer CraftingMenu DataSlot DispenserMenu
        EnchantmentMenu FurnaceFuelSlot FurnaceMenu FurnaceResultSlot GrindstoneMenu HopperMenu
        HorseInventoryMenu InventoryMenu ItemCombinerMenu ItemCombinerMenuSlotDefinition LecternMenu LoomMenu
        MenuConstructor MenuType MerchantContainer MerchantMenu MerchantResultSlot PlayerEnderChestContainer
        RecipeBookMenu RecipeBookType RecipeHolder ResultContainer ResultSlot ShulkerBoxMenu ShulkerBoxSlot
        SimpleContainerData Slot SmithingMenu SmokerMenu StackedContentsCompatible StonecutterMenu
        TransientCraftingContainer AdventureModeCheck AirItem ArmorItem ArmorMaterial ArmorMaterials
        ArmorStandItem ArrowItem AxeItem BannerItem BannerPatternItem BedItem BlockItem BoatItem BoneMealItem
        BookItem BottleItem BowItem BowlFoodItem BrushItem BucketItem BundleItem ChorusFruitItem CompassItem
        ComplexItem CreativeModeTab CreativeModeTabs CrossbowItem DebugStickItem DiggerItem DiscFragmentItem
        DispensibleContainerItem DoubleHighBlockItem DyeColor DyeItem DyeableArmorItem DyeableHorseArmorItem
        DyeableLeatherItem EggItem ElytraItem EmptyMapItem EnchantedBookItem EnchantedGoldenAppleItem
        EndCrystalItem EnderEyeItem EnderpearlItem Equipable ExperienceBottleItem FireChargeItem
        FireworkRocketItem FireworkStarItem FishingRodItem FlintAndSteelItem FoodOnAStickItem
        GameMasterBlockItem GlowInkSacItem HangingEntityItem HangingSignItem HoeItem HoneyBottleItem
        HoneycombItem HorseArmorItem InkSacItem Instrument InstrumentItem Instruments Item ItemCooldowns
        ItemDisplayContext ItemFrameItem ItemNameBlockItem ItemStack ItemStackLinkedSet ItemUtils Items
        KnowledgeBookItem LeadItem LingeringPotionItem MapItem MilkBucketItem MinecartItem MobBucketItem
        NameTagItem PickaxeItem PlaceOnWaterBlockItem PlayerHeadItem PotionItem ProjectileWeaponItem Rarity
        RecordItem SaddleItem ScaffoldingBlockItem ServerItemCooldowns ShearsItem ShieldItem ShovelItem
        SignApplicator SignItem SimpleFoiledItem SmithingTemplateItem SnowballItem SolidBucketItem SpawnEggItem
        SpectralArrowItem SplashPotionItem SpyglassItem StandingAndWallBlockItem SuspiciousStewItem SwordItem
        ThrowablePotionItem Tier TieredItem Tiers TippedArrowItem TooltipFlag TridentItem UseAnim Vanishable
        Wearable WritableBookItem WrittenBookItem CARRIED_SLOT_SIZE LOGGER QUICKCRAFT_HEADER_CONTINUE
        QUICKCRAFT_HEADER_END QUICKCRAFT_HEADER_START QUICKCRAFT_TYPE_CHARITABLE QUICKCRAFT_TYPE_CLONE
        QUICKCRAFT_TYPE_GREEDY SLOT_CLICKED_OUTSIDE carried containerId containerListeners dataSlots lastSlots
        menuType quickcraftSlots quickcraftStatus quickcraftType remoteCarried remoteDataSlots remoteSlots slots
        stateId suppressRemoteUpdates synchronizer
    """.split(' ', '\n').toSet()

    private val inventoryStars = setOf(
        "net.minecraft.world", "net.minecraft.world.item", "net.minecraft.world.inventory",
        "net.minecraft.world.entity.player",
    )
    private val inventoryNames = setOf(
        "Registry", "BuiltInRegistries", "net", "AbstractContainerMenu", "Container",
        "SimpleContainer", "ItemStack", "BlockItem", "ResourceLocation",
    )

    private fun plainType(type: Type, name: String): Boolean =
        type is ClassOrInterfaceType && type.nameWithScope == name &&
            type.annotations.isEmpty() && type.typeArguments.isEmpty

    private fun CompilationUnit.declaresAny(names: Set<String>): Boolean =
        findAll(TypeDeclaration::class.java).any { it.nameAsString in names } ||
            findAll(TypeParameter::class.java).any { it.nameAsString in names } ||
            findAll(VariableDeclarator::class.java).any { it.nameAsString in names } ||
            findAll(Parameter::class.java).any { it.nameAsString in names } ||
            findAll(TypePatternExpr::class.java).any { it.nameAsString in names }

    // Only a direct public sibling record can give an inferred local its
    // ResourceLocation accessor. Reject imports of nested types as packages,
    // including across other source roots, and reject duplicate definitions.
    private fun menuRecord(
        source: Path, graph: Map<Path, String>, home: String, sibling: String,
    ): RecordDeclaration? {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val selectors = inventoryStars + sibling + home
        val packageMembers = mutableSetOf<String>()
        var candidate: RecordDeclaration? = null
        for ((path, text) in graph) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) return null
            val peer = parsed.result.orElse(null) ?: return null
            val pkg = peer.packageDeclaration.orElse(null)?.nameAsString ?: ""
            for (type in peer.types) {
                val name = type.nameAsString
                val full = if (pkg.isEmpty()) name else "$pkg.$name"
                if (selectors.any { it == full || it.startsWith("$full.") }) return null
                if (pkg !in selectors) continue
                if (pkg in inventoryStars || name in inventoryNames || !packageMembers.add(name)) return null
                if (pkg != sibling || type !is RecordDeclaration || !type.isPublic ||
                    type.parameters.none { plainType(it.type, "ResourceLocation") }) continue
                if (candidate != null || name in menuCollisions || peer.types.size != 1 ||
                    path != source.resolve(sibling.replace('.', '/')).resolve("$name.java") ||
                    "\\u" in text || type.typeParameters.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
                    type.members.any { it is ConstructorDeclaration } ||
                    peer.imports.any { it.isStatic || it.isAsterisk || it.name.identifier == name } ||
                    peer.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" } ||
                    peer.declaresAny(setOf("ItemStack", "ResourceLocation", "net"))) return null
                for (owner in listOf(STACK, LOCATION)) {
                    val direct = peer.imports.singleOrNull { it.name.identifier == owner.substringAfterLast('.') }
                    if (direct?.nameAsString != owner) return null
                }
                candidate = type
            }
        }
        return candidate
    }

    private const val ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
    private const val FLUID_STACK = "net.minecraftforge.fluids.FluidStack"
    private val vesselFamilies = setOf(
        ENTITY, FLUID_STACK, LOCATION, BUILT_INS, "net.minecraft.core.Registry", "net.minecraft.core.DefaultedRegistry",
        "net.minecraft.world.level.material.Fluid", "net.minecraft.world.level.material.Fluids", "java.lang.Object",
        "net.minecraftforge.common.extensions.IForgeBlockEntity", "net.minecraftforge.common.util.INBTSerializable",
        "net.minecraftforge.common.capabilities.CapabilityProvider", "net.minecraftforge.common.capabilities.ICapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilityProviderImpl", "net.minecraftforge.common.capabilities.ICapabilitySerializable",
    )
    private val vesselNames = setOf("net", "Registry", "BuiltInRegistries", "BlockEntity", "FluidStack", "ResourceLocation")
    private val vesselStars = setOf("net.minecraft.core", "java.util")

    private fun CompilationUnit.importsExactly(owner: String): Boolean = imports.singleOrNull {
        !it.isAsterisk && it.name.identifier == owner.substringAfterLast('.')
    }?.let { !it.isStatic && it.nameAsString == owner } == true

    // A single, direct, same-package interface is allowed only if it introduces
    // methods, never fields, member types, or another inheritance edge. On-demand
    // imports in its unrelated method bodies cannot override its explicit stack import.
    private fun carrier(
        graph: Map<Path, String>, source: Path, home: String, role: String?, reads: Set<String>,
    ): Boolean {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val selectors = vesselStars + home
        val names = mutableSetOf<String>()
        for ((path, text) in graph) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) return false
            val unit = parsed.result.orElse(null) ?: return false
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
            for (peer in unit.types) {
                val name = peer.nameAsString
                val full = if (pkg.isEmpty()) name else "$pkg.$name"
                if (selectors.any { it == full || it.startsWith("$full.") }) return false
                if (pkg in vesselStars) return false
                if (pkg != home) continue
                if (name in vesselNames || !names.add(name)) return false
                if (name != role) continue
                val type = peer as? ClassOrInterfaceDeclaration ?: return false
                if (!type.isInterface || !type.isPublic || type.typeParameters.isNotEmpty() ||
                    type.extendedTypes.isNotEmpty() || type.members.any { it !is MethodDeclaration } ||
                    unit.types.size != 1 || path != source.resolve(home.replace('.', '/')).resolve("$role.java") ||
                    "\\u" in text || unit.imports.any { it.isStatic || !it.isAsterisk && it.name.identifier == role } ||
                    !unit.importsExactly(FLUID_STACK) || unit.declaresAny(vesselNames) ||
                    unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return false
                for (read in reads) {
                    val contract = type.methods.singleOrNull { it.nameAsString == read } ?: return false
                    if (contract.body.isPresent || contract.isPrivate || !stackGetter(contract)) return false
                }
            }
        }
        return role == null || role in names
    }

    private fun stackGetter(method: MethodDeclaration): Boolean =
        !method.isStatic && method.parameters.isEmpty() && method.typeParameters.isEmpty() &&
            plainType(method.type, "FluidStack")

    // Preserve receiver + stack getter + getFluid() + key lookup in place and
    // in that order. In particular, neither memoize the stack nor inline EMPTY.
    private fun fluidSite(host: ClassOrInterfaceDeclaration, field: FieldAccessExpr): String? {
        val key = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (key.scope.orElse(null) !== field || key.nameAsString != "getKey" || key.typeArguments.isPresent)
            return null
        val fluid = key.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (fluid.nameAsString != "getFluid" || fluid.arguments.isNotEmpty() || fluid.typeArguments.isPresent)
            return null
        val read = fluid.scope.orElse(null) as? MethodCallExpr ?: return null
        if (read.arguments.isNotEmpty() || read.typeArguments.isPresent) return null
        val receiver = read.scope.orElse(null)
        if (receiver != null && (!receiver.isThisExpr || receiver.asThisExpr().typeName.isPresent)) return null
        val getter = host.methods.singleOrNull { it.nameAsString == read.nameAsString } ?: return null
        if (!stackGetter(getter) || !getter.isPublic || getter.body.isEmpty) return null
        val method = key.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (method.parentNode.orElse(null) !== host || method.isStatic || method.typeParameters.isNotEmpty())
            return null
        val body = method.body.orElse(null) ?: return null
        when (val result = key.parentNode.orElse(null)) {
            is ReturnStmt -> if (result.parentNode.orElse(null) !== body || !plainType(method.type, "ResourceLocation"))
                return null
            is VariableDeclarator -> {
                if (result.initializer.orElse(null) !== key ||
                    !result.type.isVarType && !plainType(result.type, "ResourceLocation")) return null
                val group = result.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                val statement = group.parentNode.orElse(null) as? ExpressionStmt ?: return null
                if (group.variables.size != 1 || statement.parentNode.orElse(null) !== body) return null
            }
            else -> return null
        }
        return read.nameAsString
    }

    fun fluidKey(
        unit: CompilationUnit, fields: List<FieldAccessExpr>, file: Path, source: Path, graph: Map<Path, String>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val base = host.extendedTypes.singleOrNull() ?: return null
        val home = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        if (!concrete(host) || !host.isPublic || !host.isFinal || !plainType(base, "BlockEntity") || '.' !in home ||
            file != source.resolve(home.replace('.', '/')).resolve(host.nameAsString + ".java") ||
            host.implementedTypes.size > 1 || fields.isEmpty() || unit.declaresAny(vesselNames) ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" } ||
            fields.any { it.nameAsString != "FLUID" || (it.scope as? NameExpr)?.nameAsString != "BuiltInRegistries" })
            return null
        val role = host.implementedTypes.singleOrNull()?.let {
            if (!plainType(it, it.nameAsString) || it.nameAsString in vesselNames) return null
            it.nameAsString
        }
        if (listOf(BUILT_INS, ENTITY, FLUID_STACK, LOCATION).any { !unit.importsExactly(it) } ||
            unit.imports.any { it.isStatic || if (it.isAsterisk) it.nameAsString !in vesselStars
                else it.name.identifier in setOf("Registry", "net", role) }) return null
        val direct = unit.imports.single { it.nameAsString == BUILT_INS }
        val spelling = direct.tokenRange.orElse(null)?.toString() ?: return null
        if (direct.comment.isPresent || "/*" in spelling || "//" in spelling) return null
        val reads = fields.map { fluidSite(host, it) ?: return null }.toSet()
        return if (carrier(graph, source, home, role, reads)) vesselFamilies else null
    }

    // A nested source set may hide an imported name, but cannot supply a
    // declaration or receive edits. Inspect packages, not just filenames.
    private fun isolatedHome(
        unit: CompilationUnit, file: Path, source: Path, graph: Map<Path, String>, reserved: Set<String>,
    ): Boolean {
        val owner = unit.types.singleOrNull() ?: return false
        val home = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        if ('.' !in home || file != source.resolve(home.replace('.', '/')).resolve(owner.nameAsString + ".java") ||
            unit.declaresAny(reserved) || unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" })
            return false
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val seen = mutableSetOf<String>()
        for (text in graph.values) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful) return false
            val peer = parsed.result.orElse(null) ?: return false
            val pkg = peer.packageDeclaration.orElse(null)?.nameAsString ?: ""
            for (type in peer.types) {
                val name = type.nameAsString
                val full = if (pkg.isEmpty()) name else "$pkg.$name"
                if (home == full || home.startsWith("$full.")) return false
                if (pkg == home && (name in reserved || !seen.add(name))) return false
            }
        }
        return owner.nameAsString in seen
    }

    // A sibling build can disprove a type spelling; it cannot supply
    // one. Reuse the exact per-site checks and bind every read in this
    // declaration to that same owner before accepting a nested witness.
    fun blockView(
        unit: CompilationUnit, fields: List<FieldAccessExpr>, file: Path, source: Path, graph: Map<Path, String>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!host.isPublic || !concrete(host) || fields.isEmpty() || fields.any { it.nameAsString != "BLOCK" })
            return null
        val names = setOf(
            "BuiltInRegistries", "Registry", "net", "AbstractContainerMenu", "AbstractContainerScreen",
            "ResourceLocation", "ItemStack", "BlockItem",
        )
        if (!isolatedHome(unit, file, source, graph, names)) return null
        val families = prove(unit, fields.first()) ?: return null
        for (field in fields.drop(1)) if (prove(unit, field) != families) return null
        return families
    }

    // Rebinding the owner of a nested-project read must not depend on the
    // type of a project-defined producer. Both ITEM declarations constrain
    // getId and getKey to the same Item and their results to int and
    // ResourceLocation respectively. Keep the argument expression intact.
    // For a holder the element type *does* change: expose only tags(), not
    // the holder or its Optional, to any subsequent overload selection.
    fun itemViews(
        unit: CompilationUnit, fields: List<FieldAccessExpr>, file: Path, source: Path, graph: Map<Path, String>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val reserved = setOf("net", "Registry", "BuiltInRegistries", "Item", "ItemStack", "ResourceLocation")
        if (fields.isEmpty() || !host.isPublic || !concrete(host) ||
            host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in setOf("net", "Registry") } ||
            !unit.importsExactly(BUILT_INS) || unit.findAll(SimpleName::class.java).any {
                it.identifier.any(Character::isIdentifierIgnorable)
            } || !isolatedHome(unit, file, source, graph, reserved)) return null
        val owner = unit.imports.single { it.nameAsString == BUILT_INS }
        val printed = owner.tokenRange.orElse(null)?.toString() ?: return null
        if (owner.comment.isPresent || "/*" in printed || "//" in printed) return null
        for (field in fields) {
            if (field.nameAsString != "ITEM" || (field.scope as? NameExpr)?.nameAsString != "BuiltInRegistries")
                return null
            val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.scope.orElse(null) !== field || call.typeArguments.isPresent || call.arguments.size != 1) return null
            when (call.nameAsString) {
                "getKey" -> {
                    val local = call.parentNode.orElse(null) as? VariableDeclarator ?: return null
                    val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                    val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
                    if (local.initializer.orElse(null) !== call || !plainType(local.type, "ResourceLocation") ||
                        !unit.importsExactly(LOCATION) || declaration.variables.singleOrNull() !== local ||
                        !itemArgument(unit, host, statement, call.arguments.single())) return null
                }
                "getId" -> {
                    val lookup = call.parentNode.orElse(null) as? MethodCallExpr ?: return null
                    if (lookup.nameAsString != "getHolder" || lookup.arguments.singleOrNull() !== call ||
                        fields.none { lookup.scope.orElse(null) === it }) return null
                }
                "getHolder" -> {
                    val id = call.arguments.single() as? MethodCallExpr ?: return null
                    if (id.nameAsString != "getId" || fields.none { id.scope.orElse(null) === it }) return null
                    val accept = nextCall(call) ?: return null
                    val statement = accept.parentNode.orElse(null) as? ExpressionStmt ?: return null
                    if (accept.nameAsString != "ifPresent" || !projectedCallback(accept) ||
                        !onlyTags(accept) || !itemArgument(unit, host, statement, id.arguments.singleOrNull())) return null
                }
                else -> return null
            }
        }
        return setOf(
            ITEM, STACK, LOCATION, "java.lang.Object", "net.minecraft.core.DefaultedRegistry",
            "net.minecraft.core.Holder", "net.minecraft.tags.TagKey", "java.util.Optional",
            "java.util.stream.Stream", "java.util.function.Consumer",
        )
    }

    private fun onlyTags(accept: MethodCallExpr): Boolean {
        val lambda = accept.arguments.singleOrNull() as? LambdaExpr ?: return false
        val holder = lambda.parameters.singleOrNull() ?: return false
        val use = (lambda.body as? ExpressionStmt)?.expression as? MethodCallExpr ?: return false
        if (use.nameAsString != "forEach" || use.typeArguments.isPresent ||
            use.arguments.singleOrNull() !is LambdaExpr) return false
        val tags = use.scope.orElse(null) as? MethodCallExpr ?: return false
        return tags.nameAsString == "tags" && tags.typeArguments.isEmpty && tags.arguments.isEmpty() &&
            (tags.scope.orElse(null) as? NameExpr)?.nameAsString == holder.nameAsString &&
            use.findAll(SimpleName::class.java).count { it.identifier == holder.nameAsString } == 1
    }

    private fun itemArgument(
        unit: CompilationUnit, host: ClassOrInterfaceDeclaration, statement: ExpressionStmt, argument: Expression?,
    ): Boolean {
        val method = statement.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val body = method.body.orElse(null) ?: return false
        if (method.parentNode.orElse(null) !== host || method.typeParameters.isNotEmpty()) return false
        val getter = argument as? MethodCallExpr
        val name = if (getter == null) (argument as? NameExpr)?.nameAsString else {
            if (getter.nameAsString != "getItem" || getter.typeArguments.isPresent || getter.arguments.isNotEmpty())
                return false
            (getter.scope.orElse(null) as? NameExpr)?.nameAsString
        } ?: return false
        val parameter = method.findAll(Parameter::class.java).singleOrNull { it.nameAsString == name } ?: return false
        if (parameter.isVarArgs || parameter.annotations.isNotEmpty() ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return false
        val block = statement.parentNode.orElse(null)
        if (block === body) {
            val expected = if (getter == null) ITEM else STACK
            return method.parameters.any { it === parameter } && unit.importsExactly(expected) &&
                plainType(parameter.type, expected.substringAfterLast('.'))
        }
        // A direct, inferred argument can be relayed without resolving its
        // supplier. Do not infer members on it or extend this to captures.
        if (getter != null || !parameter.type.isUnknownType) return false
        val lambda = parameter.parentNode.orElse(null) as? LambdaExpr ?: return false
        if (lambda.parameters.singleOrNull() !== parameter ||
            !(lambda.body === statement || block is BlockStmt && lambda.body === block)) return false
        val invoke = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val top = invoke.parentNode.orElse(null) as? ExpressionStmt ?: return false
        return invoke.arguments.singleOrNull() === lambda && top.parentNode.orElse(null) === body
    }

    // A tag constructor may accompany other reads in a nested graph only
    // when both its native factory and its content type are determined in
    // the main unit. Neither a sibling project nor a bare field name is a
    // source of values: an imported namespace must have one true main owner.
    fun contentTags(
        file: Path, source: Path, graph: Map<Path, String>, count: Int,
        biomeFields: Boolean = false,
    ): Set<String>? {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val unit = parseTagUnit(parser, graph[file] ?: return null) ?: return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val tag = "net.minecraft.tags.TagKey"
        val keys = "net.minecraft.core.registries.Registries"
        val block = "net.minecraft.world.level.block.Block"
        val names = setOf("net", "Registry", "Registries", "String", "ResourceLocation", "TagKey") +
            if (biomeFields) setOf("Biome") else setOf("Block", "Item")
        if (!unit.importsExactly(keys) || !unit.importsExactly(tag) || !unit.importsExactly(LOCATION) ||
            unit.imports.any { it.name.identifier in setOf("Registry", "net") } ||
            !isolatedHome(unit, file, source, graph, names)) return null
        val fields = unit.findAll(FieldAccessExpr::class.java).filter {
            (it.scope as? NameExpr)?.nameAsString == "Registries"
        }
        if (count != fields.size || fields.isEmpty()) return null
        val owners = linkedSetOf("java.lang.Object", "java.lang.String", LOCATION, "net.minecraft.resources.ResourceKey")
        if (biomeFields) owners.add(tag)
        for (field in fields) {
            val expected = if (biomeFields) {
                if (field.nameAsString != "BIOME") return null
                "net.minecraft.world.level.biome.Biome"
            } else when (field.nameAsString) {
                "ITEM" -> ITEM
                "BLOCK" -> block
                else -> return null
            }
            val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if ((call.scope.orElse(null) as? NameExpr)?.nameAsString != "TagKey" || call.nameAsString != "create" ||
                call.typeArguments.isPresent || call.arguments.size != 2 || call.arguments.first() !== field ||
                !unit.importsExactly(expected)) return null

            val site = call.parentNode.orElse(null)
            if (biomeFields && site !is VariableDeclarator) return null
            val method: MethodDeclaration?
            val type: Type
            when (site) {
                is ReturnStmt -> {
                    val body = site.parentNode.orElse(null) as? BlockStmt ?: return null
                    method = body.parentNode.orElse(null) as? MethodDeclaration ?: return null
                    if (method.parentNode.orElse(null) !== owner || !method.isStatic ||
                        method.typeParameters.isNotEmpty() || body.statements.singleOrNull() !== site) return null
                    type = method.type
                }
                is VariableDeclarator -> {
                    val member = site.parentNode.orElse(null) as? FieldDeclaration ?: return null
                    if (member.parentNode.orElse(null) !== owner || !member.isStatic || !member.isFinal ||
                        member.variables.singleOrNull() !== site || site.initializer.orElse(null) !== call) return null
                    method = null
                    type = site.type
                }
                else -> return null
            }
            val result = type as? ClassOrInterfaceType ?: return null
            val entry = result.typeArguments.orElse(null)?.singleOrNull() ?: return null
            if (result.nameWithScope != "TagKey" || result.annotations.isNotEmpty() ||
                !plainType(entry, expected.substringAfterLast('.'))) return null

            fun parameter(value: Expression, simple: String): Boolean {
                val name = (value as? NameExpr)?.nameAsString ?: return false
                val param = method?.parameters?.singleOrNull { it.nameAsString == name } ?: return false
                return param.annotations.isEmpty() && !param.isVarArgs && plainType(param.type, simple)
            }
            val value = call.arguments.last()
            if (!parameter(value, "ResourceLocation")) {
                val constructed = value as? ObjectCreationExpr ?: return null
                if (constructed.scope.isPresent || constructed.anonymousClassBody.isPresent ||
                    constructed.typeArguments.isPresent || !plainType(constructed.type, "ResourceLocation")) return null
                val args = constructed.arguments
                if (args.size !in 1..2 || biomeFields && args.size != 2) return null
                if (args.size == 2) {
                    val namespace = args.first()
                    if (!validNamespace(namespace)) {
                        val key = namespace as? FieldAccessExpr ?: return null
                        val simple = (key.scope as? NameExpr)?.nameAsString ?: return null
                        val imported = unit.imports.singleOrNull { it.name.identifier == simple } ?: return null
                        if (!isolatedHome(unit, file, source, graph, names + simple) ||
                            !mainNamespace(parser, imported.nameAsString, key.nameAsString, source, graph)) return null
                    }
                }
                val path = args.last()
                if (!parameter(path, "String") && !(path.isStringLiteralExpr &&
                        path.asStringLiteralExpr().value.matches(Regex("[a-z0-9_./-]+")))) return null
            }
            owners.add(expected)
        }
        return owners
    }

    private fun parseTagUnit(parser: JavaParser, text: String): CompilationUnit? {
        if ("\\u" in text) return null
        val parsed = parser.parse(text)
        if (!parsed.isSuccessful) return null
        val unit = parsed.result.orElse(null) ?: return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!owner.isPublic || !concrete(owner) || owner.extendedTypes.isNotEmpty() ||
            owner.implementedTypes.isNotEmpty() || unit.imports.any { it.isStatic || it.isAsterisk ||
                it.name.identifier == "String" && it.nameAsString != "java.lang.String"
            } || unit.findAll(SimpleName::class.java).any { it.identifier.any(Character::isIdentifierIgnorable) })
            return null
        return unit
    }

    // In particular, the two-String constructor does not treat an empty
    // namespace identically on the two versions. Keep this domain nonempty.
    private fun validNamespace(value: Expression?): Boolean =
        value != null && value.isStringLiteralExpr && value.asStringLiteralExpr().value.matches(Regex("[a-z0-9_.-]+"))

    private fun mainNamespace(
        parser: JavaParser, identity: String, key: String, source: Path, graph: Map<Path, String>,
    ): Boolean = namespaceLiteral(parser, identity, key, source, graph) != null

    private fun namespaceLiteral(
        parser: JavaParser, identity: String, key: String, source: Path, graph: Map<Path, String>,
    ): String? {
        val file = source.resolve(identity.replace('.', '/') + ".java")
        val unit = parseTagUnit(parser, graph[file] ?: return null) ?: return null
        if (!isolatedHome(unit, file, source, graph, setOf("String"))) return null
        val type = unit.types.single()
        val slot = type.fields.singleOrNull { member -> member.variables.any { it.nameAsString == key } } ?: return null
        val decl = slot.variables.singleOrNull() ?: return null
        if (!slot.isPublic || !slot.isStatic || !slot.isFinal || !plainType(decl.type, "String") ||
            !validNamespace(decl.initializer.orElse(null))) return null
        return decl.initializer.get().asStringLiteralExpr().value
    }

    // The register holder itself publishes a String literal. Everything in
    // its initializer is checked by the holder planner; here prove that a
    // sibling source cannot own String or the short holder qualifier.
    fun localDeferredNamespace(
        unit: CompilationUnit, file: Path, source: Path, graph: Map<Path, String>,
    ): Boolean = isolatedHome(unit, file, source, graph, setOf("String"))

    // A simple Type.FIELD on an explicitly imported class is inlined only
    // for a constant variable. A getter, mutable field or runtime initializer
    // would instead run project code during registry bootstrap.
    fun deferredNamespace(
        unit: CompilationUnit, file: Path, source: Path, graph: Map<Path, String>, owner: String, key: String,
    ): String? {
        val imported = unit.imports.singleOrNull {
            !it.isStatic && !it.isAsterisk && it.name.identifier == owner
        } ?: return null
        if (!isolatedHome(unit, file, source, graph, setOf(owner))) return null
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val literal = namespaceLiteral(parser, imported.nameAsString, key, source, graph) ?: return null
        return imported.nameAsString.takeIf { literal.matches(Regex("[a-z][a-z0-9_.-]*")) }
    }

    fun unusedTypeOwner(
        unit: CompilationUnit, file: Path, source: Path, graph: Map<Path, String>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!concrete(host) || !host.isPublic || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isStatic } || !unit.importsExactly(BUILT_INS) ||
            !isolatedHome(unit, file, source, graph, setOf("net", "Registry", "BuiltInRegistries"))) return null
        return setOf(BUILT_INS, "net.minecraft.core.Registry", "java.lang.Object")
    }

    // getOptional(ResourceLocation) is a raw lookup, not a lookup of the
    // default block. Keep the call, descriptor and Optional unchanged.
    fun optionalBlock(
        unit: CompilationUnit, fields: List<FieldAccessExpr>, file: Path, source: Path, graph: Map<Path, String>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? RecordDeclaration ?: return null
        val reserved = setOf("net", "Registry", "BuiltInRegistries", "ResourceLocation", "Optional", "Block")
        if (!host.isPublic || host.typeParameters.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            fields.isEmpty() || unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in setOf("net", "Registry") } ||
            !unit.importsExactly(BUILT_INS) || !unit.importsExactly(LOCATION) ||
            !isolatedHome(unit, file, source, graph, reserved)) return null
        val direct = unit.imports.single { it.nameAsString == BUILT_INS }
        val spelling = direct.tokenRange.orElse(null)?.toString() ?: return null
        if (direct.comment.isPresent || "/*" in spelling || "//" in spelling) return null
        val block = "net.minecraft.world.level.block.Block"
        val optional = "java.util.Optional"
        fun typed(result: Type): Boolean {
            val raw = result as? ClassOrInterfaceType ?: return false
            val element = raw.typeArguments.orElse(null)?.singleOrNull() ?: return false
            return raw.nameWithScope == "Optional" && raw.annotations.isEmpty() && plainType(element, "Block") &&
                unit.importsExactly(optional) && unit.importsExactly(block)
        }
        for (field in fields) {
            if (field.nameAsString != "BLOCK" || (field.scope as? NameExpr)?.nameAsString != "BuiltInRegistries")
                return null
            val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.scope.orElse(null) !== field || call.nameAsString != "getOptional" || call.typeArguments.isPresent)
                return null
            val argument = call.arguments.singleOrNull() as? NameExpr ?: return null
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
            val body = method.body.orElse(null) ?: return null
            val key = method.parameters.singleOrNull() ?: return null
            if (method.parentNode.orElse(null) !== host || !method.isStatic || method.typeParameters.isNotEmpty() ||
                key.isVarArgs || !plainType(key.type, "ResourceLocation") || argument.nameAsString != key.nameAsString ||
                method.findAll(VariableDeclarator::class.java).any { it.nameAsString == key.nameAsString } ||
                method.findAll(TypePatternExpr::class.java).any { it.nameAsString == key.nameAsString }) return null
            when (val result = call.parentNode.orElse(null)) {
                is ReturnStmt -> if (result.parentNode.orElse(null) !== body || !typed(method.type)) return null
                is VariableDeclarator -> {
                    if (result.initializer.orElse(null) !== call || !result.type.isVarType && !typed(result.type))
                        return null
                    val group = result.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                    val statement = group.parentNode.orElse(null) as? ExpressionStmt ?: return null
                    if (group.variables.size != 1 || statement.parentNode.orElse(null) !== body) return null
                }
                else -> return null
            }
        }
        return recordFamilies + setOf(BUILT_INS, "net.minecraft.core.Registry", "net.minecraft.core.DefaultedRegistry",
            LOCATION, optional, block)
    }

    fun inventory(
        unit: CompilationUnit, fields: List<FieldAccessExpr>, file: Path, source: Path, graph: Map<Path, String>,
    ): Set<String>? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val base = host.extendedTypes.singleOrNull() ?: return null
        if (!concrete(host) || !plainType(base, "AbstractContainerMenu") ||
            host.implementedTypes.isNotEmpty() || fields.isEmpty() ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" } ||
            fields.any { it.nameAsString != "BLOCK" || (it.scope as? NameExpr)?.nameAsString != "BuiltInRegistries" })
            return null
        val home = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        if ('.' !in home || file != source.resolve(home.replace('.', '/')).resolve(host.nameAsString + ".java"))
            return null
        val imports = unit.imports
        val direct = imports.singleOrNull { !it.isAsterisk && it.name.identifier == "BuiltInRegistries" } ?: return null
        val spelling = direct.tokenRange.orElse(null)?.toString() ?: return null
        if (direct.nameAsString != BUILT_INS || direct.comment.isPresent ||
            "/*" in spelling || "//" in spelling || imports.any { it.isStatic }) return null
        val stars = imports.filter { it.isAsterisk }.map { it.nameAsString }
        val sibling = stars.singleOrNull { it !in inventoryStars } ?: return null
        if (sibling == home || sibling.substringBeforeLast('.') != home.substringBeforeLast('.') ||
            stars.size != stars.toSet().size || !stars.containsAll(inventoryStars - "net.minecraft.world.entity.player"))
            return null
        val card = menuRecord(source, graph, home, sibling) ?: return null
        val names = inventoryNames + card.nameAsString
        if (unit.declaresAny(names) || imports.any { !it.isAsterisk && it !== direct && it.name.identifier in names })
            return null
        val key = card.parameters.singleOrNull { !it.isVarArgs && plainType(it.type, "ResourceLocation") } ?: return null
        if (card.methods.any { it.nameAsString == key.nameAsString }) return null
        val bag = host.fields.singleOrNull {
            it.isPrivate && it.isFinal && !it.isStatic &&
                it.variables.singleOrNull()?.let { v -> plainType(v.type, "Container") } == true
        }?.variables?.singleOrNull() ?: return null
        val create = bag.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        if (!plainType(create.type, "SimpleContainer") || create.scope.isPresent || create.typeArguments.isPresent ||
            create.arguments.singleOrNull() !is IntegerLiteralExpr) return null
        for (field in fields) {
            if (!inventorySite(host, bag, card, key, field)) return null
        }
        return menuFamilies + recordFamilies + setOf(
            "net.minecraft.world.Container", "net.minecraft.world.SimpleContainer",
            "net.minecraft.world.level.ItemLike", "net.minecraft.core.Registry",
        )
    }

    private fun inventorySite(
        host: ClassOrInterfaceDeclaration, bag: VariableDeclarator, card: RecordDeclaration, key: Parameter,
        field: FieldAccessExpr,
    ): Boolean {
        val method = field.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.parentNode.orElse(null) !== host || method.isStatic || method.typeParameters.isNotEmpty())
            return false
        val body = method.body.orElse(null) ?: return false
        var statement: Node = field
        while (statement.parentNode.orElse(null) !is BlockStmt) {
            statement = statement.parentNode.orElse(null) ?: return false
        }
        val block = statement.parentNode.orElse(null) as? BlockStmt ?: return false
        if (block !== body) {
            val guard = block.parentNode.orElse(null) as? IfStmt ?: return false
            if (guard.thenStmt !== block || guard.parentNode.orElse(null) !== body) return false
        }

        val variables = method.findAll(VariableDeclarator::class.java)
        fun hidden(name: String) = method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }
        if (hidden(bag.nameAsString) || variables.any { it.nameAsString == bag.nameAsString }) return false
        fun local(name: String, before: Node = statement): VariableDeclarator? {
            val variable = variables.singleOrNull { it.nameAsString == name } ?: return null
            if (!variable.type.isVarType || hidden(name)) return null
            val decl = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
            if (decl.variables.singleOrNull() !== variable) return null
            val init = decl.parentNode.orElse(null) as? ExpressionStmt ?: return null
            val index = block.statements.indexOfFirst { it === init }
            val limit = block.statements.indexOfFirst { it === before }
            return variable.takeIf { index >= 0 && index < limit }
        }
        fun called(call: MethodCallExpr, name: String, arity: Int) =
            call.nameAsString == name && call.arguments.size == arity && call.typeArguments.isEmpty
        fun slot(node: Node?): Boolean {
            val call = node as? MethodCallExpr ?: return false
            return called(call, "getItem", 1) && call.arguments[0] is IntegerLiteralExpr &&
                (call.scope.orElse(null) as? NameExpr)?.nameAsString == bag.nameAsString
        }
        fun stack(node: Node?): Boolean {
            val name = (node as? NameExpr)?.nameAsString ?: return false
            return slot(local(name)?.initializer?.orElse(null))
        }
        fun fromRecord(node: Node?): Boolean {
            val name = (node as? NameExpr)?.nameAsString ?: return false
            val value = local(name) ?: return false
            val read = value.initializer.orElse(null) as? MethodCallExpr ?: return false
            if (read.typeArguments.isPresent ||
                (read.scope.orElse(null) as? NameExpr)?.nameAsString != card.nameAsString) return false
            val factory = card.methods.singleOrNull { it.nameAsString == read.nameAsString } ?: return false
            val param = factory.parameters.singleOrNull() ?: return false
            if (!factory.isStatic || !factory.isPublic || factory.typeParameters.isNotEmpty() ||
                !plainType(factory.type, card.nameAsString) || !plainType(param.type, "ItemStack") || param.isVarArgs)
                return false
            val argument = read.arguments.singleOrNull() ?: return false
            if (slot(argument)) return true
            if (argument !is NameExpr) return false
            val init = value.parentNode.orElse(null)?.parentNode?.orElse(null) ?: return false
            return slot(local(argument.nameAsString, init)?.initializer?.orElse(null))
        }

        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.scope.orElse(null) !== field || call.typeArguments.isPresent) return false
        val arg = call.arguments.singleOrNull() as? MethodCallExpr ?: return false
        if (call.nameAsString == "getKey") {
            // This is the original eager argument, not a copy or a lookup
            // hoisted outside the condition that allowed the checkcast.
            if (!called(arg, "getBlock", 0)) return false
            val cast = (arg.scope.orElse(null) as? EnclosedExpr)?.inner as? CastExpr ?: return false
            val getter = cast.expression as? MethodCallExpr ?: return false
            if (!plainType(cast.type, "BlockItem") || !called(getter, "getItem", 0) ||
                !stack(getter.scope.orElse(null))) return false
            val create = call.parentNode.orElse(null) as? ObjectCreationExpr ?: return false
            if (create.typeArguments.isPresent || create.scope.isPresent || create.anonymousClassBody.isPresent ||
                !plainType(create.type, card.nameAsString) || create.arguments.size != card.parameters.size ||
                create.arguments.indexOfFirst { it === call } != card.parameters.indexOfFirst { it === key })
                return false
            val write = create.parentNode.orElse(null) as? AssignExpr ?: return false
            val guard = statement as? IfStmt ?: return false
            return write.operator == AssignExpr.Operator.ASSIGN && write.value === create && fromRecord(write.target) &&
                (guard.thenStmt as? ExpressionStmt)?.expression === write
        }

        // The ResourceLocation overload keeps the default-entry contract;
        // a ResourceKey, Optional or direct Forge map lookup is not equivalent.
        if (call.nameAsString != "get" || !called(arg, key.nameAsString, 0)) return false
        val record = arg.scope.orElse(null) as? NameExpr ?: return false
        if (!fromRecord(record)) return false
        val asItem = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (asItem.scope.orElse(null) !== call || !called(asItem, "asItem", 0)) return false
        val use = asItem.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (use.typeArguments.isPresent || use.arguments.lastOrNull() !== asItem) return false
        fun nullCheck(node: Node, operator: BinaryExpr.Operator): Boolean {
            val condition = node as? BinaryExpr ?: return false
            return condition.operator == operator && condition.right.isNullLiteralExpr &&
                (condition.left as? NameExpr)?.nameAsString == record.nameAsString
        }
        return when (val parent = use.parentNode.orElse(null)) {
            is ConditionalExpr -> {
                if (parent.elseExpr !== use || !nullCheck(parent.condition, BinaryExpr.Operator.EQUALS)) return false
                val count = parent.parentNode.orElse(null) as? VariableDeclarator ?: return false
                val decl = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return false
                count.initializer.orElse(null) === parent && decl.variables.singleOrNull() === count
            }
            is BinaryExpr -> called(use, "is", 1) && stack(use.scope.orElse(null)) &&
                parent.operator == BinaryExpr.Operator.AND && parent.right === use &&
                nullCheck(parent.left, BinaryExpr.Operator.NOT_EQUALS) && (statement as? IfStmt)?.condition === parent
            else -> false
        }
    }

    // Registry#getHolder and #getRandom now return Optional<Holder<T>>,
    // not Optional<Holder.Reference<T>>. getHolderOrThrow changes in the
    // same way. A successful compile need not preserve overload selection.
    private val holderLookups = setOf("getHolder", "getRandom", "getHolderOrThrow")

    private fun outer(node: Expression): Expression {
        var current = node
        while (true) current = current.parentNode.orElse(null) as? EnclosedExpr ?: return current
    }

    private fun nextCall(node: Expression): MethodCallExpr? {
        val receiver = outer(node)
        val call = receiver.parentNode.orElse(null) as? MethodCallExpr ?: return null
        return call.takeIf { it.scope.orElse(null) === receiver && it.typeArguments.isEmpty }
    }

    // These two projections have identical result types on both owners.
    // Never cast the holder or infer that a project callback is type-blind.
    private fun projection(node: Expression): Boolean {
        val call = nextCall(node) ?: return false
        return call.arguments.isEmpty() && (call.nameAsString == "tags" || call.nameAsString == "value")
    }

    private fun projectedCallback(call: MethodCallExpr): Boolean {
        val consumer = call.arguments.singleOrNull() as? LambdaExpr ?: return false
        val arg = consumer.parameters.singleOrNull() ?: return false
        if (!arg.type.isUnknownType || arg.isVarArgs || arg.annotations.isNotEmpty()) return false
        val uses = consumer.body.findAll(SimpleName::class.java).filter { it.identifier == arg.nameAsString }
        return uses.isNotEmpty() && uses.all {
            val ref = it.parentNode.orElse(null) as? NameExpr
            ref != null && projection(ref)
        }
    }

    private fun discarded(call: MethodCallExpr, fields: List<FieldAccessExpr>): Boolean {
        val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: return false
        // An expression lambda is also represented by ExpressionStmt. Its
        // result is discarded only for a proven void callback such as
        // registry.getResourceKey(value).ifPresent(key -> ...).
        val lambda = stmt.parentNode.orElse(null) as? LambdaExpr ?: return true
        val accept = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val optional = accept.scope.orElse(null) as? MethodCallExpr ?: return false
        return accept.nameAsString == "ifPresent" && accept.typeArguments.isEmpty &&
            accept.arguments.singleOrNull() === lambda && optional.nameAsString == "getResourceKey" &&
            optional.arguments.size == 1 && optional.typeArguments.isEmpty &&
            fields.any { optional.scope.orElse(null) === it }
    }

    private fun stableResult(call: MethodCallExpr, fields: List<FieldAccessExpr>): Boolean {
        if (call.arguments.size != 1 || call.typeArguments.isPresent) return false
        if (discarded(call, fields)) return true
        if (call.nameAsString == "getHolderOrThrow") return projection(call)
        val use = nextCall(call) ?: return false
        return when (use.nameAsString) {
            "isPresent", "isEmpty" -> use.arguments.isEmpty()
            "ifPresent" -> projectedCallback(use)
            "get", "orElseThrow" -> use.arguments.isEmpty() && projection(use)
            else -> false
        }
    }

    // Track possible carriers within this unit. Aliases, wrappers and
    // conditional receivers are reasons to stop, never additional proof.
    // A same-spelled method on a separate project receiver is not a read.
    fun holderConflict(unit: CompilationUnit, fields: List<FieldAccessExpr>, imported: Boolean): Node? {
        val calls = unit.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString.filterNot(Character::isIdentifierIgnorable) in holderLookups
        }
        val refs = unit.findAll(MethodReferenceExpr::class.java).filter {
            it.identifier.filterNot(Character::isIdentifierIgnorable) in holderLookups
        }
        if (calls.isEmpty() && refs.isEmpty()) return null
        // JavaParser also represents the *value* receiver of FIELD::method
        // as a TypeExpr. A qualified spelling may have no import and no
        // FieldAccessExpr anywhere in the file.
        for (ref in refs) {
            val parsed = (ref.scope as? TypeExpr)?.type as? ClassOrInterfaceType ?: continue
            val owner = parsed.scope.orElse(null)?.nameWithScope ?: continue
            if (owner == BUILT_INS || imported && owner == "BuiltInRegistries") return ref
        }
        if (fields.isEmpty()) return null
        if (unit.findAll(SimpleName::class.java).any { it.identifier.any(Character::isIdentifierIgnorable) })
            return fields.firstOrNull()
        val aliases = mutableMapOf<String, FieldAccessExpr>()
        fun carrier(expr: Expression): FieldAccessExpr? = when (expr) {
            is NameExpr -> aliases[expr.nameAsString]
            is TypeExpr -> (expr.type as? ClassOrInterfaceType)?.let { aliases[it.nameAsString] }
            is FieldAccessExpr -> fields.firstOrNull { it === expr } ?: aliases[expr.nameAsString]
            is EnclosedExpr -> carrier(expr.inner)
            is CastExpr -> carrier(expr.expression)
            is ConditionalExpr -> carrier(expr.thenExpr) ?: carrier(expr.elseExpr)
            is AssignExpr -> carrier(expr.value)
            is MethodCallExpr -> expr.arguments.firstNotNullOfOrNull { carrier(it) }
            else -> null
        }
        val definitions = unit.findAll(VariableDeclarator::class.java).mapNotNull { variable ->
            variable.initializer.orElse(null)?.let { variable.nameAsString to it }
        } + unit.findAll(AssignExpr::class.java).mapNotNull { assignment ->
            when (val target = assignment.target) {
                is NameExpr -> target.nameAsString
                is FieldAccessExpr -> target.nameAsString
                else -> null
            }?.let { it to assignment.value }
        }
        do {
            val previous = aliases.size
            for ((name, value) in definitions) {
                if (name !in aliases) aliases[name] = carrier(value) ?: continue
            }
        } while (aliases.size != previous)
        for (ref in refs) carrier(ref.scope)?.let { return it }
        for (call in calls) {
            val receiver = call.scope.orElse(null) ?: continue
            val field = carrier(receiver) ?: continue
            if (outer(field) !== receiver || !stableResult(call, fields)) return field
        }
        return null
    }

    fun prove(unit: CompilationUnit, field: FieldAccessExpr): Set<String>? {
        if (field.nameAsString == "BLOCK") {
            return if (field.scope is NameExpr) menuKey(unit, field) else screenKey(unit, field)
        }
        if ((field.scope as? NameExpr)?.nameAsString != "BuiltInRegistries" ||
            unit.imports.any { it.isStatic } || unit.findAll(TypeParameter::class.java).any { it.nameAsString in aliases } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        val call = field.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.typeArguments.isPresent || unit.findAll(ClassOrInterfaceDeclaration::class.java).any {
                it.nameAsString in aliases
            }) return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        // No non-method lexical regions or anonymous boundaries.
        var site: Node? = call
        while (site != null && site !== method) {
            if (site is TypeDeclaration<*> || site is ObjectCreationExpr && site.anonymousClassBody.isPresent) return null
            site = site.parentNode.orElse(null)
        }
        val direct = method.parentNode.orElse(null)
        return when (field.nameAsString) {
            "MOB_EFFECT" -> {
                if (!registryQuery(call, field)) return null
                var at = direct
                var record = false
                while (at is RecordDeclaration) {
                    if (at.implementedTypes.isNotEmpty()) return null
                    record = true
                    at = at.parentNode.orElse(null)
                }
                if (at === unit && record) return recordFamilies + MOB
                val listener = at as? ClassOrInterfaceDeclaration ?: return null
                if (!concrete(listener) || listener.parentNode.orElse(null) !== unit ||
                    listener.implementedTypes.isNotEmpty()) return null
                val base = listener.extendedTypes.singleOrNull() ?: return null
                if (base.typeArguments.isPresent || !nativeType(unit, base, LISTENER)) return null
                resourceFamilies + MOB + if (record) recordFamilies else emptySet()
            }
            "ITEM" -> {
                val serializer = direct as? ClassOrInterfaceDeclaration ?: return null
                val recipe = serializer.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
                if (!codecOwners(unit, serializer, recipe)) return null
                if (!registryQuery(call, field) && !bufferCall(unit, method, call, field)) return null
                craftFamilies
            }
            else -> null
        }
    }

    fun conflict(graph: Map<Path, String>, owners: Set<String>): String? {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setPreprocessUnicodeEscapes(true))
        val names = (scopes + "java.lang.AutoCloseable").intersect(owners).map { it.substringAfterLast('.') }.toSet()
        for ((path, source) in graph) {
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return "Unparsed registry peer at $path"
            val unit = parsed.result.get()
            if (Forge1192WorldRegistryKeys.WORLD_DATA in owners && Forge1192WorldRegistryKeys.liveConflict(unit))
                return "Unverified world registry dispatch at $path"
            val clash = unit.findAll(TypeDeclaration::class.java).firstOrNull { it.nameAsString in names }
            if (clash != null) return "A project declaration may replace ${clash.nameAsString} at $path"
            if (BUF in owners && unit.findAll(MethodDeclaration::class.java).any {
                    it.nameAsString in setOf("readById", "writeId")
                }) return "Unresolved registry id dispatch at $path"
        }
        return null
    }
}
