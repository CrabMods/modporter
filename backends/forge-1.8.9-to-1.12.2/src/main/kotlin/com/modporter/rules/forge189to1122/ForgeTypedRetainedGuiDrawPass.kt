package com.modporter.rules.forge189to1122

import java.nio.file.Path

internal class ForgeTypedRetainedGuiDrawPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(inputs, ForgeTypedGuiButtonPositionPass.buttonPositions, profile,
        clientPin, explicitPlanner = ForgeTypedRetainedGuiDraw::prepare) {
    internal companion object {
        const val profile = "forge1122-typed-retained-gui-draw-v1"
    }
}
