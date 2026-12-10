package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr

/** Structural provenance rules for block-entity menu packets, contraption actors, and filter saves. */
internal class Neo2612LegacyBlockEntityWire {
    fun sender(read: MethodCallExpr): String? {
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (method.nameAsString != "createOnClient" || method.parameters.size != 1) return null
        val menu = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val fqn = menu.fullyQualifiedName.orElse(null) ?: return null
        if (!fqn.endsWith("Menu")) return null
        return fqn.removeSuffix("Menu") + "BlockEntity"
    }

    /** The saved full block-entity tag follows the legacy branch; the other branch calls the update hook. */
    fun contraptionUpdate(read: MethodCallExpr): Boolean {
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.nameAsString != "readBlockEntity" || method.parameters.size != 3 || read.nameAsString != "handleUpdateTag") return false
        val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return type.nameAsString == "ClientContraption"
    }

    /** Project synced block entities that create update packets from their getUpdateTag. */
    fun updatePacketCallback(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "onDataPacket" || method.parameters.size != 3) return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return owner.getMethodsByName("getUpdateTag").any { it.parameters.size == 1 } &&
            owner.getMethodsByName("getUpdatePacket").any { it.parameters.isEmpty() }
    }

    /** Maps a contraption actor's `context.blockEntityData` read back to its paired block entity class name. */
    fun movementHolder(access: FieldAccessExpr): String? {
        if (access.nameAsString != "blockEntityData") return null
        val actor = access.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: return null
        val field = runCatching { access.resolve() }.getOrNull() ?: return null
        if (!field.isField || field.asField().declaringType().name != "MovementContext") return null
        return when {
            actor.endsWith("MovementBehaviour") -> actor.removeSuffix("MovementBehaviour") + "BlockEntity"
            actor.endsWith("MovingInteraction") -> actor.removeSuffix("MovingInteraction") + "BlockEntity"
            actor.endsWith("Movement") -> actor.removeSuffix("Movement") + "BlockEntity"
            else -> null
        }
    }

    /** Contraption actor filter reads from captured block-entity data. */
    fun movementFilter(access: NameExpr): Boolean {
        if (access.nameAsString != "blockEntityData") return false
        val read = access.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val method = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (method.nameAsString != "getFilterFromBE" || owner.nameAsString != "MovementContext" ||
            read.nameAsString != "getCompound" || read.scope.orElse(null) !== access ||
            read.arguments.singleOrNull()?.toString() != "\"Filter\"") return false
        val field = runCatching { access.resolve() }.getOrNull() ?: return false
        return field.isField && field.asField().declaringType().name == "MovementContext"
    }

    /** Sided filter reader delegating plain filters per side. */
    fun plainSidedFilterRead(receiver: String, call: MethodCallExpr): Boolean {
        if (call.nameAsString != "read" || call.arguments.size != 3) return false
        val entry = call.scope.orElse(null) as? MethodCallExpr ?: return false
        val filters = entry.scope.orElse(null) as? NameExpr ?: return false
        if (entry.nameAsString != "get" || entry.arguments.size != 1 || filters.nameAsString != "sidedFilters") return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (method.nameAsString != "read" || owner.fullyQualifiedName.orElse(null) != receiver) return false
        val field = runCatching { filters.resolve() }.getOrNull() ?: return false
        return field.isField && field.asField().declaringType().qualifiedName == receiver
    }

    /** Basin actor inventory reads each key of its local two-entry inventory map. */
    fun basinInventoryKeys(access: MethodCallExpr): List<String> {
        val scope = access.scope.orElse(null) as? FieldAccessExpr ?: return emptyList()
        if (movementHolder(scope)?.endsWith(".BasinBlockEntity") != true) return emptyList()
        val method = access.findAncestor(MethodDeclaration::class.java).orElse(null)
        if (method?.nameAsString != "getOrReadInventory" || access.nameAsString != "getCompound") return emptyList()
        return listOf("InputItems", "OutputItems")
    }

    /** Panel slot reads keyed by lowercased enum slot name (`asId(slot.name())`). */
    fun factoryPanelKeys(access: MethodCallExpr): List<String> {
        val arg = access.arguments.singleOrNull() as? MethodCallExpr ?: return emptyList()
        if (access.nameAsString != "getCompound" || arg.nameAsString != "asId" ||
            arg.arguments.singleOrNull()?.toString() != "slot.name()") return emptyList()
        val method = access.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return emptyList()
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (method.nameAsString != "read" || owner.nameAsString != "FactoryPanelBehaviour" ||
            access.scope.orElse(null)?.toString() != method.parameters.firstOrNull()?.nameAsString) {
            return emptyList()
        }
        return listOf("top_left", "top_right", "bottom_left", "bottom_right")
    }

    /** Movement actor reading its own extra data compound (`context.data`). */
    fun actorExtraData(access: FieldAccessExpr): Boolean {
        if (access.nameAsString != "data") return false
        val owner = access.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        if (!owner.nameAsString.endsWith("MovementBehaviour")) return false
        val field = runCatching { access.resolve() }.getOrNull() ?: return false
        return field.isField && field.asField().declaringType().name == "MovementContext"
    }
}
