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

internal class Forge1165ConfigPostStage(
    private val targetAbi: Path, private val output: Path,
    private val sourceAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val guava: String? = System.getenv("MODPORTER_FORGE1122_GUI_GUAVA_ABI"),
) : ProjectScopedPass {
    override val name = "Forge owner-scoped Post config persistence staging"
    override val order = 0
    override val migratesBuildRoot = true
    override fun analyze(projectDir: Path) = execute(projectDir,false)
    override fun apply(projectDir: Path) = execute(projectDir,true)
    override fun finishProject(projectDir: Path) = Unit

    private fun execute(projectDir: Path, produce: Boolean): PassResult = try {
        val root = projectDir.toRealPath()
        val out = output
        require(out.isAbsolute && out.normalize() == out && out.parent.toRealPath() == out.parent &&
            !out.startsWith(root) && !Files.exists(out,NOFOLLOW_LINKS)) {
            "Post config stage requires a new external output directory"
        }
        val target = Forge1165ConfigOwnerBootstrapSource.generate(targetAbi)
        val legacy = requireNotNull(sourceAbi) { "Expected exact legacy Forge source ABI" }
        val binary = Path.of(requireNotNull(guava) { "Expected exact legacy Guava 21 source ABI" })
        val flow = requireNotNull(Forge1122LegacyPreInitConfigFlow(legacy).observe(root).singleOrNull()) {
            "No single exact native legacy config owner"
        }
        requireNotNull(flow.onSave) { "Original On callback does not match the proved persistence contract" }
        val evidence = requireNotNull(Forge1122NativeConfigStorageSource(legacy,binary,root).observe(flow)) {
            "Original owner-scoped ordered Post callback was not proved"
        }
        val owner=evidence.owner
        require(owner.matches(Regex("[a-z][a-z0-9_]{0,63}"))) { "Unsupported source owner literal" }
        val generated = javaSource(owner)
        val relative = "com/modporter/compat/forge1165/config/OwnedConfigPost.java"
        val unit=out.resolve(relative)
        val digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(generated.toByteArray(Charsets.UTF_8)))
        if (produce) {
            val writes=ConfigBootstrapOwnedWrites()
            try {
                writes.createDirectory(out)
                var parent=out
                for (component in out.relativize(unit.parent)) {
                    parent=parent.resolve(component)
                    writes.createDirectory(parent)
                }
                writes.createText(unit,generated)
                writes.createText(out.resolve("CONFIG-POST.tsv"), "OWNER_CONFIG_POST_SOURCE_V1\nowner\t$owner\n" +
                    "owner_source_sha256\t${evidence.ownerSha}\nlegacy_post_source_sha256\t${evidence.storageSha}\n" +
                    "legacy_on_source_sha256\t${requireNotNull(flow.onSave).sha256}\n" +
                    "target_forge_runtime_abi_sha256\t${target.targetAbiSha256}\ngenerated_source_sha256\t$digest\n" +
                    "full_source_writers\tHELD\npartial_io_dirty_parity\tHELD\nconcurrent_uncooperative_path_writers\tHELD\n")
            } catch (e: Exception) {
                writes.rollback(e)
                throw e
            }
        }
        PassResult(name,listOf(Change(unit,1,"Source-proved owner-scoped ordered Post config holder","",
            "SHA-256 $digest",Confidence.HIGH,"forge1122-1165.config-post-receiver")),
            notes=listOf(ReportNote("Post config receiver","full_source_writers=HELD; partial_io_dirty_parity=HELD; concurrent_uncooperative_path_writers=HELD. " +
                "Target binds only explicit selected scalar writers; full GUI, author registry and storage import are separate.")))
    } catch (e: Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message ?: e.javaClass.simpleName))
    }

    private fun javaSource(owner: String) = """
        package com.modporter.compat.forge1165.config;
        
        import com.electronwill.nightconfig.core.CommentedConfig;
        import com.electronwill.nightconfig.core.UnmodifiableCommentedConfig;
        import com.electronwill.nightconfig.core.io.WritingException;
        import com.electronwill.nightconfig.toml.TomlFormat;
        import java.io.BufferedWriter;
        import java.io.ByteArrayInputStream;
        import java.io.ByteArrayOutputStream;
        import java.io.InputStreamReader;
        import java.io.Writer;
        import java.nio.channels.FileChannel;
        import java.io.IOException;
        import java.io.Reader;
        import java.nio.file.Files;
        import java.nio.file.LinkOption;
        import java.nio.file.Path;
        import java.nio.file.StandardOpenOption;
        import java.nio.file.StandardCopyOption;
        import java.nio.file.attribute.*;
        import java.util.Arrays;
        import java.util.Set;
        import java.util.ArrayList;
        import java.util.Collections;
        import java.util.LinkedHashMap;
        import java.util.List;
        import java.util.Map;
        import java.util.Objects;
        import net.minecraftforge.fml.ModContainer;
        import net.minecraftforge.fml.ModLoadingContext;
        import net.minecraftforge.fml.ModLoadingStage;
        import org.apache.logging.log4j.LogManager;
        import org.apache.logging.log4j.Logger;
        
        /** Captures exact selected scalar keys; it never exposes the mutable complete config. */
        public final class OwnedConfigPost {
            private static final Logger LOG = LogManager.getLogger();
            private final ModContainer owner;
            private final List<Holder> registered = new ArrayList<>();
        
            public OwnedConfigPost(ModContainer owner) {
                this.owner = Objects.requireNonNull(owner);
                checkOwner();
            }
        
            private void checkOwner() {
                ModLoadingContext ctx = ModLoadingContext.get();
                if (ctx.getActiveContainer() != owner || ctx.extension() == null ||
                        owner.getCurrentState() != ModLoadingStage.CONSTRUCT || !"${owner}".equals(owner.getModId()))
                    throw new IllegalStateException("Post config registry outside exact native owner construction");
            }
        
            public Holder registerImported(Path imported, Map<List<String>,Class<?>> exactScalarKeys) throws IOException {
                checkOwner();
                Holder holder = new Holder(imported, exactScalarKeys);
                registered.add(holder);
                return holder;
            }
        
            // The original handler accepts any configId (including null) and scopes by mod ID only.
            public void onPost(String modId, String legacyConfigId) {
                if (!"${owner}".equals(modId)) return;
                onPost(modId,legacyConfigId,NATIVE_IO);
            }
        
            // Package-private deterministic fixture hooks; public calls always use the native writer.
            void onPost(String modId,String legacyConfigId,AtomicIo io) {
                if (!"${owner}".equals(modId)) return;
                for (Holder holder : registered) holder.save(io);
            }

            public enum State { CLEAN, DIRTY }

            static final long MAX_BYTES = 8L * 1024L * 1024L;
            interface AtomicIo {
                default Writer wrap(BufferedWriter writer) throws IOException { return writer; }
                default void beforeRecheck(Path target) throws IOException {}
                default void move(Path temp, Path target) throws IOException {
                    Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                }
            }
            private static final AtomicIo NATIVE_IO = new AtomicIo() {};

            private static final class Evidence {
                final Object key;
                final java.nio.file.attribute.FileTime modified;
                final java.nio.file.attribute.UserPrincipal owner;
                final java.nio.file.attribute.GroupPrincipal group;
                final Set<PosixFilePermission> permissions;
                final byte[] bytes;
                Evidence(PosixFileAttributes a, byte[] bytes) {
                    key=a.fileKey(); modified=a.lastModifiedTime(); owner=a.owner(); group=a.group();
                    permissions=a.permissions(); this.bytes=bytes;
                }
                boolean same(Evidence other) {
                    return key.equals(other.key) && modified.equals(other.modified) && owner.equals(other.owner) &&
                        group.equals(other.group) && permissions.equals(other.permissions) && Arrays.equals(bytes,other.bytes);
                }
            }

            private static Object parentKey(Path target) throws IOException {
                Path parent=target.getParent();
                if (parent==null || !parent.toRealPath().equals(parent)) throw new IOException("Imported config parent is not canonical");
                BasicFileAttributes a=Files.readAttributes(parent,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if (!a.isDirectory() || a.fileKey()==null) throw new IOException("Unproved config parent identity");
                return a.fileKey();
            }

            private static boolean sameFileMetadata(PosixFileAttributes a, PosixFileAttributes b) {
                return b.isRegularFile() && a.fileKey().equals(b.fileKey()) && a.size()==b.size() &&
                    a.lastModifiedTime().equals(b.lastModifiedTime()) && a.owner().equals(b.owner()) &&
                    a.group().equals(b.group()) && a.permissions().equals(b.permissions());
            }

            private static Evidence capture(Path path, Object parent) throws IOException {
                if (!parent.equals(parentKey(path))) throw new IOException("Config parent identity changed");
                if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || !path.toRealPath().equals(path))
                    throw new IOException("Config file is not an existing canonical regular file");
                if (Files.getFileAttributeView(path,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS)==null)
                    throw new IOException("Config file permissions are not verifiable on this provider");
                PosixFileAttributes a=Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if (!a.isRegularFile() || a.fileKey()==null || a.size()>MAX_BYTES)
                    throw new IOException("Config file identity or bounded size is unproved");
                java.nio.file.attribute.UserDefinedFileAttributeView attributes=
                    Files.getFileAttributeView(path,java.nio.file.attribute.UserDefinedFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
                java.nio.file.attribute.AclFileAttributeView acl=
                    Files.getFileAttributeView(path,java.nio.file.attribute.AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
                if (attributes!=null && !attributes.list().isEmpty() || acl!=null && !acl.getAcl().isEmpty())
                    throw new IOException("Config file has unproved extended permissions");
                try {
                    Object links=Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS);
                    if (!(links instanceof Number) || ((Number)links).longValue()!=1L)
                        throw new IOException("Imported config has multiple filesystem links");
                } catch (UnsupportedOperationException | IllegalArgumentException unsupported) {
                    throw new IOException("Config link count is not verifiable on this provider",unsupported);
                }
                byte[] bytes;
                try (java.io.InputStream in=Files.newInputStream(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
                     ByteArrayOutputStream output=new ByteArrayOutputStream()) {
                    byte[] block=new byte[8192];
                    for (int n; (n=in.read(block))!=-1; ) {
                        if (output.size()+n>MAX_BYTES) throw new IOException("Config exceeded the verified bounded size");
                        output.write(block,0,n);
                    }
                    bytes=output.toByteArray();
                }
                if (a.size()!=bytes.length || !sameFileMetadata(a,Files.readAttributes(path,PosixFileAttributes.class,LinkOption.NOFOLLOW_LINKS)) ||
                    !parent.equals(parentKey(path))) throw new IOException("Config changed during verification");
                return new Evidence(a,bytes);
            }

            private static CommentedConfig parse(Evidence source) throws IOException {
                try (Reader reader=new InputStreamReader(new ByteArrayInputStream(source.bytes),
                    java.nio.charset.StandardCharsets.UTF_8.newDecoder())) {
                    return TomlFormat.instance().createParser().parse(reader);
                }
            }

            private static boolean sameValue(Object a,Object b) {
                if (a instanceof UnmodifiableCommentedConfig && b instanceof UnmodifiableCommentedConfig) {
                    UnmodifiableCommentedConfig ac=(UnmodifiableCommentedConfig)a, bc=(UnmodifiableCommentedConfig)b;
                    if (!ac.commentMap().equals(bc.commentMap()) || !ac.valueMap().keySet().equals(bc.valueMap().keySet())) return false;
                    for (String key: ac.valueMap().keySet()) if (!sameValue(ac.valueMap().get(key),bc.valueMap().get(key))) return false;
                    return true;
                }
                if (a instanceof List && b instanceof List) {
                    List<?> al=(List<?>)a,bl=(List<?>)b;
                    if (al.size()!=bl.size()) return false;
                    for (int i=0;i<al.size();i++) if (!sameValue(al.get(i),bl.get(i))) return false;
                    return true;
                }
                return a==null ? b==null : b!=null && a.getClass()==b.getClass() && a.equals(b);
            }

            private static Object fileKey(Path path) throws IOException {
                BasicFileAttributes attrs=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isRegularFile() || attrs.fileKey()==null) throw new IOException("Unproved owned file identity");
                return attrs.fileKey();
            }

            private static void deleteOwned(Path temp,Object key,Object parent) throws IOException {
                if (temp!=null && key!=null && parent.equals(parentKey(temp)) &&
                    Files.exists(temp,LinkOption.NOFOLLOW_LINKS) && key.equals(fileKey(temp))) {
                    Files.delete(temp);
                }
            }
        
            public static final class Holder {
                private final Path imported;
                private final Map<List<String>,Class<?>> keys = new LinkedHashMap<>();
                private CommentedConfig storage;
                private State state;
                private final Object parent;
                private Evidence accepted;
        
                private Holder(Path imported, Map<List<String>,Class<?>> selected) throws IOException {
                    if (imported == null || !imported.isAbsolute() || selected == null || selected.isEmpty())
                        throw new IllegalArgumentException("Existing canonical imported TOML and exact scalar selectors required");
                    this.imported = imported;
                    this.parent = parentKey(imported);
                    for (Map.Entry<List<String>,Class<?>> entry : selected.entrySet()) {
                        List<String> key = immutableKey(entry.getKey());
                        Class<?> type = entry.getValue();
                        if (type != Boolean.class && type != Integer.class || keys.put(key,type) != null)
                            throw new IllegalArgumentException("Unknown or duplicate scalar key");
                    }
                    reload();
                }
        
                static List<String> immutableKey(List<String> key) {
                    if (key == null || key.isEmpty() || key.stream().anyMatch(k -> k == null || k.isEmpty()))
                        throw new IllegalArgumentException("Invalid config key");
                    return Collections.unmodifiableList(new ArrayList<>(key));
                }
        
                public synchronized State getState() { return state; }
        
                public synchronized Object read(List<String> key) {
                    if (!keys.containsKey(key)) throw new IllegalArgumentException("Unbound scalar config key");
                    return storage.get(key);
                }
        
                /** Legacy Property setter marks dirty even when the assigned value is equal. */
                public synchronized void write(List<String> key, Object value) {
                    if (value == null || keys.get(key) != value.getClass())
                        throw new IllegalArgumentException("Wrong scalar config key or type");
                    storage.set(key,value);
                    state = State.DIRTY;
                }
        
                public synchronized void reload() throws IOException {
                    Evidence actual=capture(imported,parent);
                    CommentedConfig next=parse(actual);
                    for (Map.Entry<List<String>,Class<?>> e : keys.entrySet()) {
                        Object value=next.get(e.getKey());
                        if (value==null || value.getClass()!=e.getValue())
                            throw new IllegalArgumentException("Missing or mismatched original scalar config key");
                    }
                    storage=next; accepted=actual; state=State.CLEAN;
                }

                private synchronized void save(AtomicIo io) {
                    if (state!=State.DIRTY) return;
                    Path temp=null;
                    Object tempKey=null;
                    boolean committed=false;
                    try {
                        if (!accepted.same(capture(imported,parent)) || !Files.isWritable(imported))
                            throw new IOException("Imported config no longer matches the original verified input");
                        temp=Files.createTempFile(imported.getParent(),".modporter-post-",".toml");
                        tempKey=fileKey(temp);
                        if (!parent.equals(parentKey(temp))) throw new IOException("Stage parent was replaced");
                        try (BufferedWriter raw=Files.newBufferedWriter(temp,java.nio.charset.StandardCharsets.UTF_8,
                                StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                             Writer wrapped=io.wrap(raw)) {
                            TomlFormat.instance().createWriter().write(storage,wrapped);
                        }
                        try (FileChannel channel=FileChannel.open(temp,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                            channel.force(true);
                        }
                        if (!tempKey.equals(fileKey(temp))) throw new IOException("Owned stage temp was replaced");
                        Files.setPosixFilePermissions(temp,accepted.permissions);
                        Evidence staged=capture(temp,parent);
                        if (!tempKey.equals(staged.key) || !staged.owner.equals(accepted.owner) || !staged.group.equals(accepted.group))
                            throw new IOException("Staged config identity or ownership changed");
                        try {
                            if (!sameValue(storage,parse(staged))) throw new IOException("Staged config changed a value, type, key or comment");
                        } catch (com.electronwill.nightconfig.core.io.ParsingException failure) {
                            throw new IOException("Cannot re-parse complete staged native TOML",failure);
                        }
                        io.beforeRecheck(imported);
                        if (!staged.same(capture(temp,parent)) || !accepted.same(capture(imported,parent)))
                            throw new IOException("Imported config or owned stage changed before replacement");
                        // Same directory and cooperative owner. Never fall back to non-atomic replacement.
                        io.move(temp,imported);
                        committed=true;
                        accepted=staged;
                        state=State.CLEAN;
                    } catch (WritingException failure) {
                        if (!(failure.getCause() instanceof IOException)) throw failure;
                        LOG.error("Config staged write failed; original is unchanged: {}.", imported, failure.getCause());
                    } catch (IOException failure) {
                        LOG.error("Config staged commit refused: {}.", imported, failure);
                    } finally {
                        if (!committed) try {
                            deleteOwned(temp,tempKey,parent);
                        } catch (IOException failure) {
                            LOG.error("Unable to remove only the verified owned staging temporary for {}.", imported,failure);
                        }
                    }
                }
            }
        }
    """.trimIndent()+"\n"
}
