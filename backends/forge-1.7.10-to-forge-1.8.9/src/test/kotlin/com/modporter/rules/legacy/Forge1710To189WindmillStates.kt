package com.modporter.rules.legacy

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Preserve the RF Windmills legacy metadata nibble; this is a case-specific, fail-closed rule. */
internal object Forge1710To189WindmillStates {
    private const val base = "com.piepenguin.rfwindmill"
    private const val state = "net.minecraft.block.state.IBlockState"
    private const val pos = "net.minecraft.util.BlockPos"
    data class Edit(val line: Int, val before: String, val after: String)
    data class Result(val source: String, val edits: List<Edit>)
    val classes = mapOf(
        "WindmillBlock" to "$base.blocks",
        "RotorBlock" to "$base.blocks",
        "TileEntityRotorBlock" to "$base.tileentities"
    )

    fun rewrite(source: String, owner: String): Result {
        val ownerPackage = classes[owner] ?: error("Unknown RF state owner $owner")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Cannot parse RF Windmills Java 8 state source" }
        val unit = parsed.result.orElseThrow()
        val clazz = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration
        require(unit.packageDeclaration.orElse(null)?.nameAsString == ownerPackage &&
            clazz?.nameAsString == owner) { "RF Windmills state declaration changed: $owner" }
        val c = checkNotNull(clazz)
        val calls = c.findAll(MethodCallExpr::class.java)
        val metadata = calls.filter { it.nameAsString == "setBlockMetadataWithNotify" }
        val legacy = c.getMethodsByName("damageDropped").singleOrNull()
        if (owner == "TileEntityRotorBlock" && metadata.isEmpty() ||
            owner != "TileEntityRotorBlock" && legacy?.parameters?.singleOrNull()?.typeAsString == state &&
                c.getMethodsByName("getStateFromMeta").size == 1 && metadata.isEmpty()
        ) return Result(source, emptyList())

        fun compact(s: String) = s.replace(Regex("\\s+"), "")
        fun same(node: Node, expected: String) = compact(node.toString()) == compact(expected)
        fun site(call: MethodCallExpr, scope: String, args: List<String>) =
            call.scope.map { same(it, scope) }.orElse(false) &&
                call.arguments.map { compact(it.toString()) } == args.map(::compact)

        val edits = mutableListOf<Edit>()
        LexicalPreservingPrinter.setup(unit)
        fun replace(node: Node, replacement: Node, summary: String = replacement.toString()) {
            edits += Edit(node.range.orElseThrow().begin.line, node.toString(), summary)
            check(node.replace(replacement)) { "Failed modifying exact RF state node" }
        }
        fun expression(text: String): Expression = parser.parseExpression<Expression>(text).result.orElseThrow()
        fun declaration(text: String): BodyDeclaration<*> =
            parser.parseBodyDeclaration<BodyDeclaration<*>>(text).result.orElseThrow()

        when (owner) {
            "TileEntityRotorBlock" -> {
                val write = metadata.singleOrNull()?.takeIf {
                    site(it, "worldObj", listOf("getPos().getX()", "getPos().getY()", "getPos().getZ()",
                        "(type << 2) + (getBlockMetadata() & 3)", "2"))
                } ?: throw IllegalArgumentException("Unrecognized rotor tier update")
                replace(write, expression("worldObj.setBlockState(getPos(), worldObj.getBlockState(getPos()).getBlock()" +
                    ".getStateFromMeta((type << 2) + (getBlockMetadata() & 3)), 2)"))
            }
            else -> {
                val rotor = owner == "RotorBlock"
                val max = if (rotor) 15 else 3
                val label = if (rotor) "packed" else "tier"
                require(c.getMethodsByName("getStateFromMeta").isEmpty() &&
                    c.getMethodsByName("getMetaFromState").isEmpty() &&
                    c.getMethodsByName("createBlockState").isEmpty() &&
                    c.getFieldByName("RF_METADATA").isEmpty
                ) { "Existing block-state mapping conflicts: $owner" }
                require(legacy?.parameters?.singleOrNull()?.typeAsString == "int" &&
                    legacy.parameters.single().nameAsString == "pMeta" &&
                    legacy.body.map { same(it, "{return pMeta;}") }.orElse(false)) {
                    "Unrecognized damage metadata mapping: $owner"
                }
                val modern = "@Override public int damageDropped($state state) { return getMetaFromState(state); }"
                replace(checkNotNull(legacy), declaration(modern))
                val members = listOf(
                    "public static final net.minecraft.block.properties.PropertyInteger RF_METADATA = " +
                        "net.minecraft.block.properties.PropertyInteger.create(\"$label\", 0, $max);",
                    "@Override protected net.minecraft.block.state.BlockState createBlockState() { " +
                        "return new net.minecraft.block.state.BlockState(this, RF_METADATA); }",
                    "@Override public $state getStateFromMeta(int meta) { " +
                        "return getDefaultState().withProperty(RF_METADATA, meta & $max); }",
                    "@Override public int getMetaFromState($state state) { return state.getValue(RF_METADATA); }"
                )
                for (member in members) {
                    c.members.add(declaration(member))
                    edits += Edit(c.range.orElseThrow().begin.line, "", member)
                }
                // The unmodified Block constructor initializes the default state to its first allowed
                // value; PropertyInteger's allowed-value order is not a compatibility assumption.
                val constructor = c.constructors.singleOrNull() ?: throw IllegalArgumentException("Constructor changed")
                val registration = constructor.body.statements.indexOfFirst {
                    it.isExpressionStmt && it.asExpressionStmt().expression.let { e ->
                        e is MethodCallExpr && e.nameAsString == "registerBlock" &&
                            e.scope.map { n -> same(n, "GameRegistry") }.orElse(false)
                    }
                }
                require(registration >= 0) { "No original pre-registration initialization point" }
                val init = "setDefaultState(blockState.getBaseState().withProperty(RF_METADATA, 0));"
                constructor.body.statements.add(registration, parser.parseStatement(init).result.orElseThrow())
                edits += Edit(constructor.range.orElseThrow().begin.line, "", init)
                if (rotor) {
                    require(metadata.isEmpty()) { "Unexpected rotor state write scope" }
                    val old = c.getMethodsByName("renderAsNormalBlock").singleOrNull()
                    require(old?.parameters?.isEmpty() == true && old.body.map { same(it, "{return false;}") }.orElse(false)) {
                        "Unrecognized legacy rotor render shape"
                    }
                    replace(checkNotNull(old), declaration("@Override public boolean isFullCube() { return false; }"))
                } else {
                    val has = c.getMethodsByName("hasTileEntity").singleOrNull()
                    require(has?.parameters?.singleOrNull()?.typeAsString == "int" &&
                        has.body.map { same(it, "{return true;}") }.orElse(false)) { "Tile declaration changed" }
                    replace(checkNotNull(has), declaration("@Override public boolean hasTileEntity($state state) { return true; }"))
                    val create = calls.filter { it.nameAsString == "setBlock" }.singleOrNull()?.takeIf {
                        site(it, "pWorld", listOf("dx", "dy", "dz", "ModBlocks.rotorBlock1"))
                    } ?: throw IllegalArgumentException("Unrecognized rotor placement")
                    val write = metadata.singleOrNull()?.takeIf {
                        site(it, "pWorld", listOf("dx", "dy", "dz", "Util.directionToInt(fDirection)", "2"))
                    } ?: throw IllegalArgumentException("Unrecognized rotor direction update")
                    require(create.parentNode.orElseThrow().parentNode.orElse(null) ===
                        write.parentNode.orElseThrow().parentNode.orElse(null)) { "Rotor update moved out of placement block" }
                    val where = "new $pos(dx, dy, dz)"
                    replace(create, expression("pWorld.setBlockState($where, ModBlocks.rotorBlock1.getDefaultState(), 3)"))
                    replace(write, expression("pWorld.setBlockState($where, pWorld.getBlockState($where).getBlock()" +
                        ".getStateFromMeta(Util.directionToInt(fDirection)), 2)"))
                }
            }
        }
        val output = LexicalPreservingPrinter.print(unit)
        require(parser.parse(output).isSuccessful) { "Generated RF block states did not reparse" }
        return Result(output, edits)
    }
}
