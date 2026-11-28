package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import java.security.MessageDigest
import java.util.HexFormat

/** Create's combined vault inventory increments its version only when a legacy transfer changes its child. */
internal object Neo2612CreateVersionedInventory {
    private const val OWNER = "com.simibubi.create.foundation.blockEntity.behaviour.inventory.VersionedInventoryWrapper"
    // The verified 1.21.1 source declaration, excluding comments and line-ending differences.
    private const val SOURCE_SHAPE = "999ff9a11af243dd3b60259acb011f6f2e406d4328a82f72d98193a8605b2b87"
    private const val MODIFIABLE = "net.neoforged.neoforge.items.IItemHandlerModifiable"
    private const val STACK = "net.minecraft.world.item.ItemStack"

    fun plan(type: ClassOrInterfaceDeclaration, supportPackage: () -> String): (() -> Unit)? {
        if (type.fullyQualifiedName.orElse(null) != OWNER) return null
        val original = type.clone()
        original.removeComment()
        original.allContainedComments.forEach { it.remove() }
        val shape = original.toString().replace("\r\n", "\n")
        val sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(shape.toByteArray(Charsets.UTF_8)))
        require(sha256 == SOURCE_SHAPE && type.implementedTypes.single().resolve().asReferenceType().qualifiedName == MODIFIABLE &&
            type.getMethodsByName("setStackInSlot").single().getParameter(1).type.resolve().describe() == STACK) {
            "Create's versioned vault inventory changed its source data or transfer rules: ${type.nameAsString}"
        }
        val pkg = supportPackage()
        val bridge = "$pkg.LegacyItemHandler"
        val journal = "$pkg.LegacyInventoryVersion"
        return {
            type.addImplementedType(bridge)
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $journal modporterVersionJournal =
                    new $journal(() -> this.version, value -> this.version = value);
            """.trimIndent()))
            type.getMethodsByName("incrementVersion").single().body.orElseThrow().statements.addFirst(
                StaticJavaParser.parseStatement("this.modporterVersionJournal.beforeIncrement();"))
            for (name in listOf("insertItem", "extractItem", "setStackInSlot")) {
                val condition = if (name == "setStackInSlot") "$journal.active()" else "!simulate && $journal.active()"
                type.getMethodsByName(name).single().body.orElseThrow().statements.addFirst(
                    StaticJavaParser.parseStatement("if ($condition) $bridge.nativeOf(this.modporterNativeInventory());"))
            }
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private $bridge modporterNativeInventory() {
                    if (getClass() != VersionedInventoryWrapper.class || !(inventory instanceof $bridge)) {
                        throw new IllegalArgumentException("Versioned inventory has no verified native delegate");
                    }
                    return ($bridge) inventory;
                }
            """.trimIndent()))
            for (name in listOf("insert", "extract")) {
                type.addMember(StaticJavaParser.parseBodyDeclaration("""
                    @Override
                    public int $name(int index, net.neoforged.neoforge.transfer.item.ItemResource resource,
                                      int amount, net.neoforged.neoforge.transfer.transaction.TransactionContext transaction) {
                        int changed = this.modporterNativeInventory().$name(index, resource, amount, transaction);
                        if (changed != 0) this.incrementVersion();
                        return changed;
                    }
                """.trimIndent()))
            }
        }
    }
}
