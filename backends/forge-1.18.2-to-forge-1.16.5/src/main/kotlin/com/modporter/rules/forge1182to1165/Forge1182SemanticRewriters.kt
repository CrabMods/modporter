package com.modporter.rules.forge1182to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.types.ResolvedReferenceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

/**
 * Modular, SDK-verified semantic backport rewriters for Forge 1.18.2 (JDK 17 Mojang)
 * -> Forge 1.16.5 (JDK 8 MCP/SRG). Zero mod-name hardcoding, zero silent soft-degrades.
 */
internal object Forge1182SemanticRewriters {
    const val RULE_LOGGING = "forge1182-1165.api.logging-log4j2"
    const val RULE_CONSTANTS = "forge1182-1165.api.block-nbt-constants"
    const val RULE_BLOCK_ENTITY = "forge1182-1165.api.block-entity-backport"
    const val RULE_COMMON_IDIOMS = "forge1182-1165.api.common-backport-idioms"
    const val RULE_JAVA8_STDLIB = "forge1182-1165.java8.stdlib-downlevel"

    private val BLOCK_FLAG_RENAMES = mapOf(
        "UPDATE_NEIGHBORS" to "NOTIFY_NEIGHBORS",
        "UPDATE_CLIENTS" to "BLOCK_UPDATE",
        "UPDATE_INVISIBLE" to "NO_RERENDER",
        "UPDATE_IMMEDIATE" to "RERENDER_MAIN_THREAD",
        "UPDATE_KNOWN_SHAPE" to "UPDATE_NEIGHBORS",
        "UPDATE_SUPPRESS_DROPS" to "NO_NEIGHBOR_DROPS",
        "UPDATE_MOVE_BY_PISTON" to "IS_MOVING",
        "UPDATE_ALL" to "DEFAULT",
        "UPDATE_ALL_IMMEDIATE" to "DEFAULT_AND_RERENDER",
    )

    private val NBT_TAG_CONSTANTS = setOf(
        "TAG_END", "TAG_BYTE", "TAG_SHORT", "TAG_INT", "TAG_LONG",
        "TAG_FLOAT", "TAG_DOUBLE", "TAG_BYTE_ARRAY", "TAG_STRING",
        "TAG_LIST", "TAG_COMPOUND", "TAG_INT_ARRAY", "TAG_LONG_ARRAY",
        "TAG_ANY_NUMERIC",
    )

    private val LOGGING_IMP_RENAMES = mapOf(
        "com.mojang.logging.LogUtils" to "org.apache.logging.log4j.LogManager",
        "org.slf4j.Logger" to "org.apache.logging.log4j.Logger",
        "org.slf4j.LoggerFactory" to "org.apache.logging.log4j.LogManager",
    )

    /**
     * Phase 0 helper: identifies BlockEntity subclasses whose `(BlockPos, BlockState)` constructor
     * only forwards `pos` and `state` to `super(type, pos, state)`, so they can be losslessly
     * rewritten to 0-arg 1.16.5 `TileEntity` constructors.
     */
    fun findZeroArgBlockEntityCandidates(
        units: List<CompilationUnit>,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
    ): Set<String> {
        val candidates = LinkedHashSet<String>()
        for (cu in units) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = typeFqn(cu, cls)
                if ("net.minecraft.world.level.block.entity.BlockEntity" !in ancestorsOf(fqn)) continue
                for (ctor in cls.constructors) {
                    if (isSimplePosStateBlockEntityCtor(ctor)) {
                        candidates += fqn
                        break
                    }
                }
            }
        }
        return candidates
    }

    internal fun isSimplePosStateBlockEntityCtor(ctor: ConstructorDeclaration): Boolean {
        if (ctor.parameters.size != 2) return false
        val p0Type = ctor.parameters[0].typeAsString.substringAfterLast('.')
        val p1Type = ctor.parameters[1].typeAsString.substringAfterLast('.')
        if (p0Type != "BlockPos" || p1Type != "BlockState") return false
        val p0Name = ctor.parameters[0].nameAsString
        val p1Name = ctor.parameters[1].nameAsString
        val stmts = ctor.body.statements
        val firstSuper = stmts.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return false
        if (firstSuper.isThis || firstSuper.arguments.size != 3) return false
        if (firstSuper.arguments[1].toString() != p0Name || firstSuper.arguments[2].toString() != p1Name) return false
        // Ensure pos and state are NOT referenced anywhere else in the constructor body
        for (i in 1 until stmts.size) {
            val usedNames = stmts[i].findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
            if (p0Name in usedNames || p1Name in usedNames) return false
        }
        return true
    }

    /**
     * Runs semantic rewrites BEFORE import/type mutation (while 1.18.2 AST & symbol solver are intact).
     * Returns newly required 1.16.5 imports to be added after the main import rewrite step.
     */
    fun applyPreImportRewrites(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        zeroArgBlockEntities: Set<String>,
        resolveOwner: (Expression) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ): Set<String> {
        val neededImports = LinkedHashSet<String>()

        rewriteLoggingCalls(cu, rel, simpleToOldFqn, changes)
        rewriteBlockAndNbtConstants(cu, rel, simpleToOldFqn, targetIndex, resolveOwner, neededImports, changes)
        rewriteCommonIdioms(cu, rel, simpleToOldFqn, sourceIndex, targetIndex, resolveOwner, changes, errors)
        rewriteBlockEntityMembers(cu, rel, simpleToOldFqn, targetIndex, ancestorsOf, typeFqn, zeroArgBlockEntities, neededImports, changes, errors)
        rewriteJava8StdlibCalls(cu, rel, simpleToOldFqn, neededImports, changes)

        return neededImports
    }

    /**
     * Rewrites SLF4J / LogUtils imports to Log4j2 (called during import phase).
     */
    fun rewriteLoggingImport(fqn: String): String? = LOGGING_IMP_RENAMES[fqn]

    private fun rewriteLoggingCalls(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        changes: MutableList<Change>,
    ) {
        val hasLogUtils = simpleToOldFqn["LogUtils"] == "com.mojang.logging.LogUtils"
        val hasLoggerFactory = simpleToOldFqn["LoggerFactory"] == "org.slf4j.LoggerFactory"
        if (!hasLogUtils && !hasLoggerFactory) return
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            val scope = mc.scope.orElse(null) as? NameExpr ?: continue
            if (mc.nameAsString != "getLogger") continue
            val isLogUtils = hasLogUtils && scope.nameAsString == "LogUtils"
            val isLoggerFactory = hasLoggerFactory && scope.nameAsString == "LoggerFactory"
            if (isLogUtils || isLoggerFactory) {
                val line = mc.begin.map { it.line }.orElse(1)
                val oldScope = scope.nameAsString
                scope.setName("LogManager")
                changes += Change(
                    rel,
                    line,
                    "Backport $oldScope.getLogger() to Log4j2 LogManager.getLogger()",
                    "$oldScope.getLogger",
                    "LogManager.getLogger",
                    Confidence.HIGH,
                    RULE_LOGGING,
                )
            }
        }
    }

    private fun rewriteBlockAndNbtConstants(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        val hasConstantsBlockFlags = targetIndex.has("net.minecraftforge.common.util.Constants\$BlockFlags")
        val hasConstantsNbt = targetIndex.has("net.minecraftforge.common.util.Constants\$NBT")

        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            val fieldName = fa.nameAsString
            val line = fa.begin.map { it.line }.orElse(1)
            val owner = resolveOwner(fa.scope)
            val scopeSimple = (fa.scope as? NameExpr)?.nameAsString

            if (hasConstantsBlockFlags && fieldName in BLOCK_FLAG_RENAMES) {
                val isBlock = owner == "net.minecraft.world.level.block.Block" ||
                    (scopeSimple == "Block" && simpleToOldFqn["Block"] == "net.minecraft.world.level.block.Block")
                if (isBlock) {
                    val mapped = BLOCK_FLAG_RENAMES.getValue(fieldName)
                    if (targetIndex.findField("net.minecraftforge.common.util.Constants\$BlockFlags", mapped) != null) {
                        fa.replace(StaticJavaParser.parseExpression("Constants.BlockFlags.$mapped"))
                        neededImports += "net.minecraftforge.common.util.Constants"
                        changes += Change(
                            rel,
                            line,
                            "Backport Block.$fieldName to Constants.BlockFlags.$mapped",
                            "Block.$fieldName",
                            "Constants.BlockFlags.$mapped",
                            Confidence.HIGH,
                            RULE_CONSTANTS,
                        )
                        continue
                    }
                }
            }

            if (hasConstantsNbt && fieldName in NBT_TAG_CONSTANTS) {
                val isTag = owner == "net.minecraft.nbt.Tag" ||
                    (scopeSimple == "Tag" && simpleToOldFqn["Tag"] == "net.minecraft.nbt.Tag")
                if (isTag && targetIndex.findField("net.minecraftforge.common.util.Constants\$NBT", fieldName) != null) {
                    fa.replace(StaticJavaParser.parseExpression("Constants.NBT.$fieldName"))
                    neededImports += "net.minecraftforge.common.util.Constants"
                    changes += Change(
                        rel,
                        line,
                        "Backport Tag.$fieldName to Constants.NBT.$fieldName",
                        "Tag.$fieldName",
                        "Constants.NBT.$fieldName",
                        Confidence.HIGH,
                        RULE_CONSTANTS,
                    )
                }
            }
        }
    }

    private fun rewriteCommonIdioms(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        sourceIndex: Forge1182BackportSdkIndex,
        targetIndex: Forge1182BackportSdkIndex,
        resolveOwner: (Expression) -> String?,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        // Util.NIL_UUID -> Util.DUMMY_UUID
        if (targetIndex.findField("net.minecraft.util.Util", "DUMMY_UUID") != null) {
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa.nameAsString != "NIL_UUID") continue
                val owner = resolveOwner(fa.scope)
                val isUtil = owner == "net.minecraft.Util" ||
                    ((fa.scope as? NameExpr)?.nameAsString == "Util" && simpleToOldFqn["Util"] == "net.minecraft.Util")
                if (isUtil) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    fa.setName("DUMMY_UUID")
                    changes += Change(rel, line, "Backport Util.NIL_UUID to Util.DUMMY_UUID", "NIL_UUID", "DUMMY_UUID", Confidence.HIGH, RULE_COMMON_IDIOMS)
                }
            }
        }

        // Entity#getLevel() -> Entity#getEntityWorld()
        if (targetIndex.findMethodByArity("net.minecraft.entity.Entity", "getEntityWorld", 0).isNotEmpty()) {
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "getLevel" || mc.arguments.isNotEmpty()) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope) ?: continue
                if (owner == "net.minecraft.world.entity.Entity" || sourceIndex.isSubtype(owner, "net.minecraft.world.entity.Entity")) {
                    val line = mc.begin.map { it.line }.orElse(1)
                    mc.setName("getEntityWorld")
                    changes += Change(rel, line, "Backport Entity#getLevel() to Entity#getEntityWorld()", "getLevel", "getEntityWorld", Confidence.HIGH, RULE_COMMON_IDIOMS)
                }
            }
        }

        // ClientboundBlockEntityDataPacket.create(be) -> new SUpdateTileEntityPacket(be.getPos(), -1, be.getUpdateTag())
        if (targetIndex.has("net.minecraft.network.play.server.SUpdateTileEntityPacket")) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "create" || mc.arguments.size != 1) continue
                val scope = mc.scope.orElse(null) ?: continue
                val owner = resolveOwner(scope)
                val isPacket = owner == "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket" ||
                    ((scope as? NameExpr)?.nameAsString == "ClientboundBlockEntityDataPacket" &&
                        simpleToOldFqn["ClientboundBlockEntityDataPacket"] == "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket")
                if (!isPacket) continue
                val line = mc.begin.map { it.line }.orElse(1)
                val arg = mc.arguments[0]
                if (arg !is ThisExpr && arg !is NameExpr) {
                    errors += "$rel:$line: [EVALUATION_ORDER_UNSAFE] ClientboundBlockEntityDataPacket.create(${arg}) cannot be safely expanded without evaluating argument twice"
                    continue
                }
                val recv = arg.toString()
                val replacement = StaticJavaParser.parseExpression<Expression>(
                    "new SUpdateTileEntityPacket($recv.getPos(), -1, $recv.getUpdateTag())",
                )
                mc.replace(replacement)
                changes += Change(
                    rel,
                    line,
                    "Backport ClientboundBlockEntityDataPacket.create($recv) to SUpdateTileEntityPacket",
                    "ClientboundBlockEntityDataPacket.create($recv)",
                    "new SUpdateTileEntityPacket($recv.getPos(), -1, $recv.getUpdateTag())",
                    Confidence.HIGH,
                    RULE_BLOCK_ENTITY,
                )
            }
        }
    }

    private fun rewriteBlockEntityMembers(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        zeroArgBlockEntities: Set<String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val hasTileEntity = targetIndex.has("net.minecraft.tileentity.TileEntity")
        if (!hasTileEntity) return

        // Rewrite `new MyBE(pos, state)` -> `new MyBE()` for BlockEntities converted to 0-arg constructors
        if (zeroArgBlockEntities.isNotEmpty()) {
            val simpleToZeroArg = zeroArgBlockEntities.associateBy { it.substringAfterLast('.').substringAfterLast('$') }
            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                if (oce.arguments.size != 2) continue
                val simple = oce.type.nameAsString
                val fqn = runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: simpleToOldFqn[simple]
                    ?: simpleToZeroArg[simple]?.takeIf {
                        val pkg = cu.packageDeclaration.map { p -> p.nameAsString }.orElse("")
                        it == "$pkg.$simple"
                    }
                if (fqn != null && fqn in zeroArgBlockEntities) {
                    val line = oce.begin.map { it.line }.orElse(1)
                    oce.arguments.clear()
                    changes += Change(rel, line, "Backport new $simple(pos, state) to 0-arg TileEntity constructor new $simple()", "new $simple(pos, state)", "new $simple()", Confidence.HIGH, RULE_BLOCK_ENTITY)
                }
            }
        }

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(cu, cls)
            val ancs = ancestorsOf(fqn)

            if ("net.minecraft.world.level.block.entity.BlockEntity" in ancs) {
                for (ctor in cls.constructors) {
                    val firstStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.size == 3) {
                        val line = firstStmt.begin.map { it.line }.orElse(1)
                        val canDropParams = fqn in zeroArgBlockEntities && isSimplePosStateBlockEntityCtor(ctor)
                        val typeArg = firstStmt.arguments[0].clone()
                        firstStmt.arguments.clear()
                        firstStmt.arguments.add(typeArg)
                        if (canDropParams) {
                            ctor.parameters.clear()
                            changes += Change(rel, line, "Backport BlockEntity(BlockPos, BlockState) constructor and super(type, pos, state) to 1.16.5 TileEntity()", "super(type, pos, state)", "super(type)", Confidence.HIGH, RULE_BLOCK_ENTITY)
                        } else {
                            changes += Change(rel, line, "Backport super(type, pos, state) to 1.16.5 TileEntity super(type)", "super(type, pos, state)", "super(type)", Confidence.HIGH, RULE_BLOCK_ENTITY)
                        }
                    }
                }

                for (md in cls.methods) {
                    val line = md.begin.map { it.line }.orElse(1)
                    // protected void saveAdditional(CompoundTag tag) -> public CompoundNBT write(CompoundNBT tag)
                    if (md.nameAsString == "saveAdditional" && md.parameters.size == 1 && md.type.isVoidType) {
                        val tagParam = md.parameters[0].nameAsString
                        md.setName("write")
                        if ("CompoundTag" in simpleToOldFqn) {
                            md.setType(ClassOrInterfaceType(null, "CompoundTag"))
                        } else {
                            md.setType(ClassOrInterfaceType(null, "CompoundNBT"))
                            neededImports += "net.minecraft.nbt.CompoundNBT"
                        }
                        md.removeModifier(Modifier.Keyword.PROTECTED)
                        if (!md.isPublic) md.addModifier(Modifier.Keyword.PUBLIC)
                        md.body.ifPresent { body ->
                            for (mc in body.findAll(MethodCallExpr::class.java)) {
                                if (mc.nameAsString == "saveAdditional" && mc.scope.orElse(null) is SuperExpr && mc.arguments.size == 1) {
                                    mc.setName("write")
                                }
                            }
                            if (body.statements.lastOrNull() !is ReturnStmt) {
                                body.addStatement(ReturnStmt(NameExpr(tagParam)))
                            }
                        }
                        changes += Change(rel, line, "Backport BlockEntity#saveAdditional(CompoundTag) to TileEntity#write(CompoundNBT)", "saveAdditional", "write", Confidence.HIGH, RULE_BLOCK_ENTITY)
                    }

                    // public void load(CompoundTag tag) -> public void read(BlockState state, CompoundNBT tag)
                    if (md.nameAsString == "load" && md.parameters.size == 1 && md.type.isVoidType) {
                        val pType = md.parameters[0].typeAsString.substringAfterLast('.')
                        if (pType == "CompoundTag" || pType == "CompoundNBT") {
                            md.setName("read")
                            val stateParamName = if (md.parameters[0].nameAsString == "state") "mpBlockState" else "state"
                            val existingParam = md.parameters[0].clone()
                            md.parameters.clear()
                            md.parameters.add(Parameter(ClassOrInterfaceType(null, "BlockState"), stateParamName))
                            md.parameters.add(existingParam)
                            neededImports += "net.minecraft.block.BlockState"
                            md.body.ifPresent { body ->
                                for (mc in body.findAll(MethodCallExpr::class.java)) {
                                    if (mc.nameAsString == "load" && mc.scope.orElse(null) is SuperExpr && mc.arguments.size == 1) {
                                        mc.setName("read")
                                        val arg0 = mc.arguments[0].clone()
                                        mc.arguments.clear()
                                        mc.arguments.add(NameExpr(stateParamName))
                                        mc.arguments.add(arg0)
                                    }
                                }
                            }
                            changes += Change(rel, line, "Backport BlockEntity#load(CompoundTag) to TileEntity#read(BlockState, CompoundNBT)", "load", "read", Confidence.HIGH, RULE_BLOCK_ENTITY)
                        }
                    }
                }
            }

            // EntityBlock / BaseEntityBlock: newBlockEntity(BlockPos pos, BlockState state) -> createNewTileEntity(IBlockReader worldIn)
            val isEntityBlock = "net.minecraft.world.level.block.EntityBlock" in ancs ||
                "net.minecraft.world.level.block.BaseEntityBlock" in ancs
            if (isEntityBlock && targetIndex.has("net.minecraft.world.IBlockReader")) {
                for (md in cls.methods) {
                    if (md.nameAsString != "newBlockEntity" || md.parameters.size != 2) continue
                    val p0 = md.parameters[0].nameAsString
                    val p1 = md.parameters[1].nameAsString
                    val line = md.begin.map { it.line }.orElse(1)
                    val bodyNames = md.body.map { b -> b.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() }.orElse(emptySet())
                    if (p0 in bodyNames || p1 in bodyNames) {
                        errors += "$rel:$line: [NON_LOSSLESS_FEATURE] EntityBlock#newBlockEntity uses BlockPos/BlockState directly in body; cannot losslessly map to 1.16.5 ITileEntityProvider#createNewTileEntity(IBlockReader)"
                        continue
                    }
                    md.setName("createNewTileEntity")
                    md.parameters.clear()
                    md.parameters.add(Parameter(ClassOrInterfaceType(null, "IBlockReader"), "worldIn"))
                    neededImports += "net.minecraft.world.IBlockReader"
                    changes += Change(rel, line, "Backport EntityBlock#newBlockEntity(BlockPos, BlockState) to ITileEntityProvider#createNewTileEntity(IBlockReader)", "newBlockEntity", "createNewTileEntity", Confidence.HIGH, RULE_BLOCK_ENTITY)
                }
            }
        }
    }

    private fun rewriteJava8StdlibCalls(
        cu: CompilationUnit,
        rel: Path,
        simpleToOldFqn: Map<String, String>,
        neededImports: MutableSet<String>,
        changes: MutableList<Change>,
    ) {
        for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
            val line = mc.begin.map { it.line }.orElse(1)
            val scope = mc.scope.orElse(null) ?: continue
            val name = mc.nameAsString

            // Java 16 Stream#toList() -> Collections.unmodifiableList(stream.collect(Collectors.toList()))
            if (name == "toList" && mc.arguments.isEmpty()) {
                val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()
                if (scopeType is ResolvedReferenceType && scopeType.qualifiedName == "java.util.stream.Stream") {
                    val replacement = StaticJavaParser.parseExpression<Expression>(
                        "Collections.unmodifiableList(${scope}.collect(Collectors.toList()))",
                    )
                    mc.replace(replacement)
                    neededImports += "java.util.Collections"
                    neededImports += "java.util.stream.Collectors"
                    changes += Change(rel, line, "Downlevel Java 16 Stream#toList() to Java 8 Collections.unmodifiableList(collect(Collectors.toList()))", ".toList()", "Collections.unmodifiableList(...collect(Collectors.toList()))", Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }

            // Java 11 String#isBlank() -> str.trim().isEmpty()
            if (name == "isBlank" && mc.arguments.isEmpty()) {
                val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()
                if (scopeType is ResolvedReferenceType && scopeType.qualifiedName == "java.lang.String") {
                    val replacement = StaticJavaParser.parseExpression<Expression>("(${scope}).trim().isEmpty()")
                    mc.replace(replacement)
                    changes += Change(rel, line, "Downlevel Java 11 String#isBlank() to Java 8 trim().isEmpty()", ".isBlank()", ".trim().isEmpty()", Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }

            // Java 11 Optional#isEmpty() -> !opt.isPresent()
            if (name == "isEmpty" && mc.arguments.isEmpty()) {
                val scopeType = runCatching { scope.calculateResolvedType() }.getOrNull()
                if (scopeType is ResolvedReferenceType && scopeType.qualifiedName == "java.util.Optional") {
                    val presentCall = MethodCallExpr(scope.clone(), "isPresent")
                    mc.replace(UnaryExpr(presentCall, UnaryExpr.Operator.LOGICAL_COMPLEMENT))
                    changes += Change(rel, line, "Downlevel Java 11 Optional#isEmpty() to Java 8 !isPresent()", ".isEmpty()", "!.isPresent()", Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }

            // Java 9 List.of(...) / Set.of(...)
            if (name == "of" && scope is NameExpr) {
                val scopeFqn = simpleToOldFqn[scope.nameAsString]
                if (scope.nameAsString == "List" && (scopeFqn == null || scopeFqn == "java.util.List")) {
                    val args = mc.arguments
                    val exprStr = when (args.size) {
                        0 -> "Collections.emptyList()"
                        1 -> "Collections.singletonList(${args[0]})"
                        else -> "Collections.unmodifiableList(Arrays.asList(${args.joinToString(", ")}))"
                    }
                    mc.replace(StaticJavaParser.parseExpression<Expression>(exprStr))
                    neededImports += "java.util.Collections"
                    if (args.size > 1) neededImports += "java.util.Arrays"
                    changes += Change(rel, line, "Downlevel Java 9 List.of(...) to Java 8 unmodifiable list", "List.of(...)", exprStr, Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
                if (scope.nameAsString == "Set" && (scopeFqn == null || scopeFqn == "java.util.Set")) {
                    val args = mc.arguments
                    val exprStr = when (args.size) {
                        0 -> "Collections.emptySet()"
                        1 -> "Collections.singleton(${args[0]})"
                        else -> "Collections.unmodifiableSet(new HashSet<>(Arrays.asList(${args.joinToString(", ")})))"
                    }
                    mc.replace(StaticJavaParser.parseExpression<Expression>(exprStr))
                    neededImports += "java.util.Collections"
                    if (args.size > 1) {
                        neededImports += "java.util.Arrays"
                        neededImports += "java.util.HashSet"
                    }
                    changes += Change(rel, line, "Downlevel Java 9 Set.of(...) to Java 8 unmodifiable set", "Set.of(...)", exprStr, Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
                if (scope.nameAsString == "Path" && scopeFqn == "java.nio.file.Path") {
                    val exprStr = "Paths.get(${mc.arguments.joinToString(", ")})"
                    mc.replace(StaticJavaParser.parseExpression<Expression>(exprStr))
                    neededImports += "java.nio.file.Paths"
                    changes += Change(rel, line, "Downlevel Java 11 Path.of(...) to Java 8 Paths.get(...)", "Path.of(...)", exprStr, Confidence.HIGH, RULE_JAVA8_STDLIB)
                    continue
                }
            }
        }
    }
}
