package com.modporter.rules.forge1122to1165

import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Generates a reusable target-only guard, not a mod declaration, legacy importer or GUI.
 * A caller supplies an already approved owner/entry point and actual binding construction.
 * Generating this Java unit does not make any existing project eligible for rewrite.
 */
internal object Forge1165ConfigOwnerBootstrapSource {
    data class Source(val relativePath: String, val body: String, val targetAbiSha256: String)
    private const val PIN_42 = "e30870c45e9b14e46cd38b4e1c2c0898d1079a4cb4a08046881fd946458c49b9"

    fun generate(abi: Path): Source {
        require(abi.isAbsolute && Files.isRegularFile(abi, NOFOLLOW_LINKS) && abi.toRealPath() == abi) {
            "Expected a canonical target Forge runtime ABI JAR"
        }
        val hash=sha(abi)
        require(hash==PIN_42) { "Native target owner lifecycle ABI is not proved for this SDK" }
        val solver=CombinedTypeSolver(JarTypeSolver(abi),ReflectionTypeSolver())
        fun method(owner: String, name: String, type: String, static: Boolean) =
            solver.solveType(owner).declaredMethods.any { it.name==name && it.isStatic==static &&
                it.numberOfParams==0 && it.returnType.describe()==type }
        val context="net.minecraftforge.fml.ModLoadingContext"
        val container="net.minecraftforge.fml.ModContainer"
        val stage="net.minecraftforge.fml.ModLoadingStage"
        require(method(context,"get",context,true) &&
            method(context,"getActiveContainer",container,false) &&
            method(container,"getModId","java.lang.String",false) &&
            method(container,"getCurrentState",stage,false) &&
            solver.solveType(stage).asEnum().enumConstants.any { it.name=="CONSTRUCT" }) {
            "Exact native FML construction and holder signatures not observed"
        }
        require(sha(abi)==hash) { "Target Forge runtime ABI changed during owner source generation" }
        return Source("com/modporter/compat/forge1165/config/OwnedConfigStartup.java",
            """
            package com.modporter.compat.forge1165.config;

            import java.util.HashSet;
            import java.util.Objects;
            import java.util.Set;
            import java.util.WeakHashMap;
            import java.util.function.Function;
            import net.minecraftforge.fml.ModContainer;
            import net.minecraftforge.fml.ModLoadingContext;
            import net.minecraftforge.fml.ModLoadingStage;

            public final class OwnedConfigStartup {
                private static final WeakHashMap<ModContainer, Set<String>> ACTIVE = new WeakHashMap<>();

                private OwnedConfigStartup() {}

                public static <T> T initialize(String expectedOwner, String configId,
                        Function<ModContainer, T> initializeOwned) {
                    if (expectedOwner == null || expectedOwner.isEmpty() || configId == null || configId.isEmpty())
                        throw new IllegalArgumentException("An exact config owner and config id are required");
                    ModLoadingContext context = ModLoadingContext.get();
                    ModContainer owner = context.getActiveContainer();
                    if (!expectedOwner.equals(owner.getModId()) ||
                            owner.getCurrentState() != ModLoadingStage.CONSTRUCT || context.extension() == null)
                        throw new IllegalStateException("Config binding is outside its native owner construction");

                    synchronized (ACTIVE) {
                        Set<String> ids = ACTIVE.computeIfAbsent(owner, ignored -> new HashSet<>());
                        if (!ids.add(configId))
                            throw new IllegalStateException("Duplicate runtime config owner and id");
                    }
                    try {
                        return Objects.requireNonNull(initializeOwned.apply(owner), "Config binding did not produce a holder");
                    } catch (RuntimeException | Error failure) {
                        synchronized (ACTIVE) {
                            Set<String> ids = ACTIVE.get(owner);
                            if (ids != null) {
                                ids.remove(configId);
                                if (ids.isEmpty()) ACTIVE.remove(owner);
                            }
                        }
                        throw failure;
                    }
                }
            }
            """.trimIndent()+"\n",hash)
    }

    private fun sha(path: Path): String {
        val md=MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path,NOFOLLOW_LINKS).use { stream ->
            val buf=ByteArray(65536)
            while (true) {
                val count=stream.read(buf)
                if (count<0) break
                if (count>0) md.update(buf,0,count)
            }
        }
        return HexFormat.of().formatHex(md.digest())
    }
}
