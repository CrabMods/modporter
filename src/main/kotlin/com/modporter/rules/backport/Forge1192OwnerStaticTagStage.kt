package com.modporter.rules.backport

import java.nio.file.Path

/** Non-publishing deployment entry; no normal CLI registration or signing. */
object Forge1192OwnerStaticTagStage {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 4) { "Usage: Forge1192OwnerStaticTagStage UNSIGNED_MANIFEST SOURCE OWNER_CONF NEW_PRIVATE_OUTPUT" }
        ReviewedForge1192StaticTags.exportUnsigned(Path.of(args[0]),Path.of(args[1]),Path.of(args[2]),Path.of(args[3]))
    }
}
