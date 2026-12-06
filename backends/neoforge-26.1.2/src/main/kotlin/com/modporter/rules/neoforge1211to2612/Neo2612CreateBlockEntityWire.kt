package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/**
 * The verified Create source snapshot opens these three Registrate menus with their block entity as the MenuProvider
 * and that same instance's sendToMenu callback. The callback writes the block position, then getUpdateTag. Each menu's
 * RegistryFriendlyByteBuf constructor forwards to MenuBase, whose createOnClient reads those two fields in order and
 * checks the block entity type before handing the tag to readClient. The tag writer starts with a fresh compound.
 *
 * Contraption.addBlock captures the update tag by local position. A persisted contraption keeps the update tag in UpdateTag
 * separately from the full save in Data. The spawn packet writes the same position's update tag as Data; a full-save
 * fallback is marked Legacy. ClientContraption pairs the decoded Data with the flag for that position and dispatches
 * Legacy data to loadStatic. A block-state update copies the same position's NBT; older contraption saves are loaded on
 * the server before sending the spawn packet. Capturing a multiblock rewrites its Controller position in the update tag.
 *
 * Bind the full production Java source while using that proof: a changed registration, sender, factory, override or
 * new caller can invalidate the transport even if the receiving readNbt call is identical.
 */
internal class Neo2612CreateBlockEntityWire {
    private val snapshot = Neo2612CreateSourceSnapshot()

    fun sender(project: Path, read: MethodCallExpr): String? {
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (method.nameAsString != "createOnClient" || method.parameters.size != 1) return null
        val menu = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val sender = SENDERS[menu.fullyQualifiedName.orElse(null)] ?: return null
        return sender.takeIf { snapshot.matches(project) }
    }

    /** The saved full block-entity tag follows the Legacy branch. The other branch calls the update hook. */
    fun contraptionUpdate(project: Path, read: MethodCallExpr): Boolean {
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.nameAsString != "readBlockEntity" || method.parameters.size != 3 || read.nameAsString != "handleUpdateTag") return false
        val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return type.fullyQualifiedName.orElse(null) == "$CREATE.contraptions.render.ClientContraption" && snapshot.matches(project)
    }

    /** SyncedBlockEntity#getUpdatePacket creates an update packet from this entity's getUpdateTag. */
    fun updatePacketCallback(project: Path, method: MethodDeclaration): Boolean {
        if (method.nameAsString != "onDataPacket" || method.parameters.size != 3) return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return owner.fullyQualifiedName.orElse(null) == SYNCED_BLOCK_ENTITY && snapshot.matches(project)
    }

    /** The audited actor registration and the block entity type registration refer to the same block. */
    fun movementHolder(project: Path, access: FieldAccessExpr): String? {
        if (access.nameAsString != "blockEntityData") return null
        val actor = access.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
        val holder = ACTOR_HOLDERS[actor] ?: return null
        if (!snapshot.matches(project)) return null
        val field = runCatching { access.resolve() }.getOrNull() ?: return null
        return holder.takeIf { field.isField && field.asField().declaringType().qualifiedName == "$CREATE.contraptions.behaviour.MovementContext" }
    }

    /** The built-in deployer, funnel and roller callers use the Filter from the captured block entity. */
    fun movementFilter(project: Path, access: NameExpr): Boolean {
        if (access.nameAsString != "blockEntityData") return false
        val read = access.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (method.nameAsString != "getFilterFromBE" || owner.fullyQualifiedName.orElse(null) != MOVEMENT_CONTEXT ||
            read.nameAsString != "getCompound" || read.scope.orElse(null) !== access ||
            read.arguments.singleOrNull()?.toString() != "\"Filter\"" || !snapshot.matches(project)) return false
        val field = runCatching { access.resolve() }.getOrNull() ?: return false
        return field.isField && field.asField().declaringType().qualifiedName == MOVEMENT_CONTEXT
    }

    /** The pinned brass tunnel's factory returns the plain filter it receives for each side. */
    fun plainSidedFilterRead(project: Path, call: MethodCallExpr): Boolean {
        if (call.nameAsString != "read" || call.arguments.size != 3) return false
        val entry = call.scope.orElse(null) as? MethodCallExpr ?: return false
        val filters = entry.scope.orElse(null) as? NameExpr ?: return false
        if (entry.nameAsString != "get" || entry.arguments.size != 1 || filters.nameAsString != "sidedFilters") return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (method.nameAsString != "read" || owner.fullyQualifiedName.orElse(null) != SIDED_FILTER || !snapshot.matches(project)) return false
        val field = runCatching { filters.resolve() }.getOrNull() ?: return false
        return field.isField && field.asField().declaringType().qualifiedName == SIDED_FILTER
    }

    /** BasinMovementBehaviour reads each key of its local two-entry inventory map. */
    fun basinInventoryKeys(project: Path, access: MethodCallExpr): List<String> {
        val scope = access.scope.orElse(null) as? FieldAccessExpr ?: return emptyList()
        if (movementHolder(project, scope) != "$CREATE.processing.basin.BasinBlockEntity") return emptyList()
        val method = access.findAncestor(MethodDeclaration::class.java).orElse(null)
        if (method?.nameAsString != "getOrReadInventory" || access.nameAsString != "getCompound") return emptyList()
        return listOf("InputItems", "OutputItems")
    }

    /** Both pinned Catnip Lang#asId versions lowercase with Locale.ROOT. PanelSlot has four named entries. */
    fun factoryPanelKeys(project: Path, access: MethodCallExpr): List<String> {
        if (access.nameAsString != "getCompound" || access.arguments.singleOrNull()?.toString() != "CreateLang.asId(slot.name())") return emptyList()
        val method = access.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return emptyList()
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (method.nameAsString != "read" || owner.fullyQualifiedName.orElse(null) != "$CREATE.logistics.factoryBoard.FactoryPanelBehaviour" ||
            access.scope.orElse(null).toString() != method.parameters.firstOrNull()?.nameAsString || !snapshot.matches(project)) {
            return emptyList()
        }
        return listOf("top_left", "top_right", "bottom_left", "bottom_right")
    }

    /** This actor writes its fake player's HeldItem under MovementContext's separate actor data compound. */
    fun deployerExtraData(project: Path, access: FieldAccessExpr): Boolean {
        if (access.nameAsString != "data") return false
        val owner = access.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner != "$CREATE.kinetics.deployer.DeployerMovementBehaviour" || !snapshot.matches(project)) return false
        val field = runCatching { access.resolve() }.getOrNull() ?: return false
        return field.isField && field.asField().declaringType().qualifiedName == "$CREATE.contraptions.behaviour.MovementContext"
    }

    companion object {
        private const val CREATE = "com.simibubi.create.content"
        private const val MOVEMENT_CONTEXT = "$CREATE.contraptions.behaviour.MovementContext"
        const val SIDED_FILTER = "com.simibubi.create.foundation.blockEntity.behaviour.filtering.SidedFilteringBehaviour"
        const val SYNCED_BLOCK_ENTITY = "com.simibubi.create.foundation.blockEntity.SyncedBlockEntity"
        private val SENDERS = listOf("equipment.toolbox.Toolbox", "schematics.cannon.Schematicannon", "schematics.table.SchematicTable")
            .associate { "$CREATE.${it}Menu" to "$CREATE.${it}BlockEntity" }
        private val ACTOR_HOLDERS = mapOf(
            "$CREATE.contraptions.actors.contraptionControls.ContraptionControlsMovement" to "$CREATE.contraptions.actors.contraptionControls.ContraptionControlsBlockEntity",
            "$CREATE.contraptions.actors.roller.RollerMovementBehaviour" to "$CREATE.contraptions.actors.roller.RollerBlockEntity",
            "$CREATE.kinetics.deployer.DeployerMovementBehaviour" to "$CREATE.kinetics.deployer.DeployerBlockEntity",
            "$CREATE.kinetics.deployer.DeployerMovingInteraction" to "$CREATE.kinetics.deployer.DeployerBlockEntity",
            "$CREATE.processing.basin.BasinMovementBehaviour" to "$CREATE.processing.basin.BasinBlockEntity"
        )
    }
}
