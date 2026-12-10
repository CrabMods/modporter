package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Restore the verified HotBath provider against the exact old Create native hook. */
internal object Forge1192HotBathCreatePipe : Pass {
    override val name = "Forge 1.19.2 verified HotBath Create open pipe"
    override val order = 46

    private val sourcePath = Path.of("src/main/java/com/crabmod/hotbath/compat/CreateIntegration.java")
    private const val sourcePin = "ab401480f48c6da22eac960511a7ae84ce533d88765409e5a420765b029d4fa0"
    private const val outputPin = "1b465957b8c063e3068b34b5e9648c1655ebf437546b5291f9801f8bba85c6c3"

    // Simibubi's original publisher file pins: 6.0.8 (MC 1.20.1) and
    // 0.5.1.i (MC 1.19.2). Do not activate the intentionally disabled runtime.
    internal const val fromCreate = "curse.maven:create-328085:7178761"
    internal const val toCreate = "curse.maven:create-328085:5797604"
    private val stanzaHeader = "    // Create - Disabled runtime: Flywheel causes AbstractClientPlayer early loading"
    private fun stanza(pin: String) =
        "$stanzaHeader\n    compileOnly fg.deobf(\"$pin\")\n    // runtimeOnly fg.deobf(\"$pin\")"

    private fun digest(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private fun String.countExact(needle: String): Int {
        var found = indexOf(needle)
        var count = 0
        while (found != -1) {
            count++
            found = indexOf(needle, found + needle.length)
        }
        return count
    }

    /** The old project block, not every usage of a vendor ID in a Gradle script. */
    internal fun retargetCreatePin(before: String): String? =
        before.takeIf {
            it.countExact(stanza(fromCreate)) == 1 && it.countExact(fromCreate) == 2 && toCreate !in it
        }?.replace(stanza(fromCreate), stanza(toCreate))

    private fun hasExactTargetPin(before: String): Boolean =
        before.countExact(stanza(toCreate)) == 1 && before.countExact(toCreate) == 2 && fromCreate !in before

    private val rewrites = listOf(
        "import com.simibubi.create.api.effect.OpenPipeEffectHandler;\n" to "import com.simibubi.create.content.fluids.OpenEndedPipe;\n",
        "    private static void registerPipeEffect(Fluid sourceFluid, Fluid flowingFluid, OpenPipeEffectHandler handler) {\n        OpenPipeEffectHandler.REGISTRY.register(sourceFluid, handler);\n        OpenPipeEffectHandler.REGISTRY.register(flowingFluid, handler);\n" to listOf(
            "    @FunctionalInterface",
            "    private interface PipeEffect {",
            "        void apply(Level level, AABB area, FluidStack fluid);",
            "    }",
            "",
            "    private static void registerPipeEffect(Fluid sourceFluid, Fluid flowingFluid, PipeEffect handler) {",
            "        // 0.5.1i exposes the real fill-time dispatcher through the pipe's native effect list.",
            "        // The exact source/flowing fluid identities remain the key; no world-time condition.",
            "        OpenEndedPipe.registerEffectHandler(new OpenEndedPipe.IEffectHandler() {",
            "            @Override",
            "            public boolean canApplyEffects(OpenEndedPipe pipe, FluidStack stack) {",
            "                return stack.getFluid() == sourceFluid || stack.getFluid() == flowingFluid;",
            "            }",
            "",
            "            @Override",
            "            public void applyEffects(OpenEndedPipe pipe, FluidStack stack) {",
            "                handler.apply(pipe.getWorld(), pipe.getAOE(), stack);",
            "            }",
            "        });",
        ).joinToString("\n", postfix = "\n"),
        "    private static class BuiltinPipeEffect implements OpenPipeEffectHandler {\n" to "    private static class BuiltinPipeEffect implements PipeEffect {\n",
        "    private static class DynamicCustomFluidPipeEffect implements OpenPipeEffectHandler {\n" to "    private static class DynamicCustomFluidPipeEffect implements PipeEffect {\n",
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val java = projectDir.resolve(sourcePath)
        if (!Files.exists(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val build = projectDir.resolve("build.gradle")
        fun fail(detail: String) = PassResult(name, emptyList(), errors = listOf(
            "Unproved HotBath Create 0.5.1.i provider/pin: $detail"
        ))
        var path = projectDir
        for (part in sourcePath) {
            path = path.resolve(part)
            if (Files.isSymbolicLink(path)) return fail("linked path $path")
        }
        if (!Files.isRegularFile(java, NOFOLLOW_LINKS) || !Files.isRegularFile(build, NOFOLLOW_LINKS)) {
            return fail("expected regular provider and build.gradle files")
        }
        val before = Files.readString(java)
        val originalBuild = Files.readString(build)
        val originalHash = digest(before)
        if (originalHash == outputPin && hasExactTargetPin(originalBuild)) return PassResult(name, emptyList())
        if (originalHash != sourcePin) return fail("provider bytes differ from the audited author input")
        val newBuild = retargetCreatePin(originalBuild) ?: return fail("unexpected optional Create dependency configuration")
        var adapted = before
        for ((original, replacement) in rewrites) {
            if (adapted.countExact(original) != 1) return fail("provider block changed after source-pin verification")
            adapted = adapted.replace(original, replacement)
        }
        if (digest(adapted) != outputPin || !hasExactTargetPin(newBuild)) return fail("audited output postcondition not reproduced")
        val providerLine = before.lineSequence().indexOfFirst { it.contains("private static void registerPipeEffect") } + 1
        val buildLine = originalBuild.lineSequence().indexOfFirst { it.contains("compileOnly") && it.contains(fromCreate) } + 1
        val changes = listOf(
            Change(java, providerLine, "Bind the audited pipe provider to real Create 0.5.1.i",
                "OpenPipeEffectHandler by fluid", "OpenEndedPipe.IEffectHandler with exact source/flowing identity", Confidence.HIGH,
                "forge1192-hotbath-create-open-pipe"),
            Change(build, buildLine, "Pin the verified old Create release without enabling runtime",
                fromCreate, toCreate, Confidence.HIGH, "forge1192-hotbath-create-open-pipe"),
        )
        if (write) {
            Files.writeString(java, adapted)
            Files.writeString(build, newBuild)
        }
        return PassResult(name, changes)
    }
}
