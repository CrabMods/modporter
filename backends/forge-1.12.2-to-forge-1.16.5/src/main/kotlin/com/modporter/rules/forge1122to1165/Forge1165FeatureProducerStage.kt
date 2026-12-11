package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Emits an exact owner/role feature declaration receipt and a client-side registration seam. */
internal class Forge1165FeatureProducerStage(
    private val targetAbi: Path, private val output: Path,
    private val sourceAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val guavaAbi: String? = System.getenv("MODPORTER_FORGE1122_GUI_GUAVA_ABI"),
) : ProjectScopedPass {
    override val name = "Source-bound feature producer capsule staging"
    override val order = 0
    override val migratesBuildRoot = true
    override fun analyze(projectDir: Path) = execute(projectDir,false)
    override fun apply(projectDir: Path) = execute(projectDir,true)
    override fun finishProject(projectDir: Path) = Unit

    private fun execute(projectDir: Path, produce: Boolean): PassResult = try {
        val root=projectDir.toRealPath()
        val out=output
        require(out.isAbsolute && out.normalize()==out && out.parent.toRealPath()==out.parent &&
            !out.startsWith(root) && !Files.exists(out,NOFOLLOW_LINKS)) {
            "Feature capsule requires a new external output directory"
        }
        val target=Forge1165ConfigOwnerBootstrapSource.generate(targetAbi)
        val old= requireNotNull(sourceAbi) { "Expected original Forge source ABI" }
        val support=Path.of(requireNotNull(guavaAbi) { "Expected original Guava source ABI" })
        val proved=requireNotNull(Forge1122FeatureProducerSource(root,old,support).observe()) {
            "No unambiguous source-owned original feature producer was proved"
        }
        val owner=token(proved.owner)
        val rows=proved.rows.joinToString(",\n") { r ->
            """        new Row("${token(r.category)}","${token(r.id)}",${r.enabled},${r.configurable})"""
        }
        val unit=out.resolve("com/modporter/compat/forge1165/config/OwnedFeatureCapsule.java")
        val text="""
        package com.modporter.compat.forge1165.config;

        import java.util.Arrays;
        import java.util.Collections;
        import java.util.List;

        public final class OwnedFeatureCapsule {
            private OwnedFeatureCapsule() {}
            public static final String OWNER = "$owner";
            public static final class Row {
                public final String category;
                public final String name;
                public final boolean enabledByDefault;
                public final boolean configurable;
                private Row(String category,String name,boolean enabledByDefault,boolean configurable) {
                    this.category=category; this.name=name;
                    this.enabledByDefault=enabledByDefault; this.configurable=configurable;
                }
            }
            // Source declaration order only. It is not the old JVM UI traversal order.
            public static final List<Row> DECLARED = Collections.unmodifiableList(Arrays.asList(
        $rows
            ));

            public static final class ClientOnly {
                private ClientOnly() {}
                public interface Panel {
                    net.minecraft.client.gui.screen.Screen open(net.minecraft.client.gui.screen.Screen parent, List<Row> declared);
                }
                public static void register(Panel selectedPanel) {
                    net.minecraftforge.fml.ModLoadingContext context=net.minecraftforge.fml.ModLoadingContext.get();
                    net.minecraftforge.fml.ModContainer owner=context.getActiveContainer();
                    if (net.minecraftforge.fml.loading.FMLEnvironment.dist!=net.minecraftforge.api.distmarker.Dist.CLIENT ||
                            owner==null || !OWNER.equals(owner.getModId()) || context.extension()==null ||
                            owner.getCurrentState()!=net.minecraftforge.fml.ModLoadingStage.CONSTRUCT)
                        throw new IllegalStateException("Feature factory registration outside exact client owner construction");
                    if (owner.getCustomExtension(net.minecraftforge.fml.ExtensionPoint.CONFIGGUIFACTORY).isPresent())
                        throw new IllegalStateException("Existing native factory must not be overwritten");
                    java.util.Objects.requireNonNull(selectedPanel);
                    context.registerExtensionPoint(net.minecraftforge.fml.ExtensionPoint.CONFIGGUIFACTORY,
                        () -> (client,parent) -> selectedPanel.open(parent,DECLARED));
                }
            }
        }
        """.trimIndent()+"\n"
        val hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
        val receipt=buildString {
            append("FEATURE_PRODUCER_CAPSULE_V1\nowner\t$owner\nfactory_source_sha256\t$hash\n")
            append("target_forge_runtime_abi_sha256\t${target.targetAbiSha256}\n")
            append("original_gui_order\tHELD\noriginal_full_gui_binding\tHELD\noriginal_custom_callbacks\tHELD\n")
            for ((path,hash) in proved.sources.toSortedMap()) {
                require(path.none { it=='\n' || it=='\r' || it=='\t' })
                append("legacy_source\t$path\t$hash\n")
            }
            for (row in proved.rows) append("declared_row\t${row.category}\t${row.id}\t${row.enabled}\t${row.configurable}\n")
        }
        if (produce) {
            val writes=ConfigBootstrapOwnedWrites()
            try {
                writes.createDirectory(out)
                var parent=out
                for (component in out.relativize(unit.parent)) {
                    parent=parent.resolve(component)
                    writes.createDirectory(parent)
                }
                writes.createText(unit,text)
                writes.createText(out.resolve("FEATURE-PRODUCER.tsv"),receipt)
            } catch (failure: Exception) {
                writes.rollback(failure)
                throw failure
            }
        }
        PassResult(name,listOf(Change(unit,1,"Typed feature registration capsule","",
            "SHA-256 $hash",Confidence.HIGH,"forge1122-1165.feature-producer")),
            notes=listOf(ReportNote("Feature producer", "${proved.rows.size} exact source declarations for $owner; " +
                "original_gui_order=HELD; original_full_gui_binding=HELD; original_custom_callbacks=HELD.")))
    } catch (failure: Exception) {
        PassResult(name,emptyList(),errors=listOf(failure.message ?: failure.javaClass.simpleName))
    }

    private fun token(value: String): String = value.also {
        require(it.matches(Regex("[a-zA-Z0-9_.-]+"))) { "Unrepresentable feature source string" }
    }
}
