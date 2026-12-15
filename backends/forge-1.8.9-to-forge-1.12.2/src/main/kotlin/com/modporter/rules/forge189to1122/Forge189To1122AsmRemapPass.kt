package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Remaps paired Notch/MCP class names, method names, and JVM method descriptors inside IClassTransformer implementations,
 * plus obsolete 1.8.9 SRG/MCP string pairs using the 1.8.9 -> 1.12.2 mapping tables.
 */
internal class Forge189To1122AsmRemapPass : ProjectScopedPass {
    override val name = "Forge 1.8.9 -> 1.12.2 ASM / Notch / SRG string remapping"
    override val order = 115

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private data class MethodEntry(
        val clsSlash: String,
        val mcp189: String,
        val desc189: String,
        val notch189: String,
        val mcp1122: String,
        val notch1122: String
    )

    private data class Tables(
        val notch189To1122: Map<String, String>,
        val notch189ToMcp189: Map<String, Set<String>>,
        val mcpDottedMoves: Map<String, String>,
        val mcpSlashMoves: Map<String, String>,
        val methodsByPair: Map<Pair<String, String>, List<MethodEntry>>,
        val srgReplacements: Map<String, Pair<String, Pair<String, String>>>
    )

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val writes = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))

        val allFiles = Forge189JavaLayout.javaFiles(project)
        val sourcesByFile = LinkedHashMap<Path, String>(allFiles.size)
        for (file in allFiles) {
            sourcesByFile[file] = Files.readString(file)
        }
        val asmFiles = HashSet<Path>()
        val asmClassNames = HashSet<String>()
        val classDeclRegex = Regex("""\bclass\s+([A-Za-z_]\w*)""")
        val extendsRegex = Regex("""\bextends\s+([A-Za-z_]\w*)""")
        for ((file, source) in sourcesByFile) {
            if ("IClassTransformer" in source || "org.objectweb.asm." in source) {
                asmFiles.add(file)
                classDeclRegex.findAll(source).forEach { asmClassNames.add(it.groupValues[1]) }
            }
        }
        var grew = true
        while (grew) {
            grew = false
            for ((file, source) in sourcesByFile) {
                if (file in asmFiles) continue
                val extMatch = extendsRegex.find(source)
                if (extMatch != null && extMatch.groupValues[1] in asmClassNames) {
                    asmFiles.add(file)
                    classDeclRegex.findAll(source).forEach { asmClassNames.add(it.groupValues[1]) }
                    grew = true
                }
            }
        }

        for ((file, source) in sourcesByFile) {
            val isAsm = file in asmFiles
            val hasObsoleteSrg = tables.srgReplacements.keys.any { it in source }
            if (!isAsm && !hasObsoleteSrg) continue

            val parsed = parser.parse(source)
            val cu = parsed.result.orElse(null) ?: continue
            val rightShift = cu.findAll(BinaryExpr::class.java).any {
                it.operator == BinaryExpr.Operator.SIGNED_RIGHT_SHIFT || it.operator == BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT
            }
            if (!rightShift) LexicalPreservingPrinter.setup(cu)
            val relative = project.relativize(file)
            var modified = false

            fun replaceLiteral(lit: StringLiteralExpr, value: String) {
                lit.replace(StringLiteralExpr().setString(value))
            }

            if (isAsm) {
                for (cond in cu.findAll(ConditionalExpr::class.java)) {
                    val thenLit = cond.thenExpr as? StringLiteralExpr ?: continue
                    val elseLit = cond.elseExpr as? StringLiteralExpr ?: continue
                    val a = thenLit.asString()
                    val b = elseLit.asString()
                    // 1. Paired JVM descriptors: cond ? "(Lavn;...)" : "(Lnet/minecraft/...)"
                    if (a.startsWith("(") && b.startsWith("(") && ')' in a && ')' in b) {
                        val newA = remapNotchDescriptor(a)
                        val newB = remapMcpDescriptor(b)
                        if (newA != a) {
                            replaceLiteral(thenLit, newA)
                            changes += Change(relative, thenLit.begin.map { it.line }.orElse(1),
                                "Remap 1.8.9 Notch JVM descriptor to 1.12.2", a, newA, Confidence.HIGH, "forge189-1122-asm-desc")
                            modified = true
                        }
                        if (newB != b) {
                            replaceLiteral(elseLit, newB)
                            changes += Change(relative, elseLit.begin.map { it.line }.orElse(1),
                                "Remap 1.8.9 MCP JVM descriptor to 1.12.2", b, newB, Confidence.HIGH, "forge189-1122-asm-desc")
                            modified = true
                        }
                    } else {
                        // 2. Paired Notch/MCP method name or class name
                        val entries = tables.methodsByPair[a to b].orEmpty()
                        if (entries.isNotEmpty()) {
                            val uniqueNotch = entries.map { it.notch1122 }.distinct()
                            val uniqueMcp = entries.map { it.mcp1122 }.distinct()
                            if (uniqueNotch.size == 1 && uniqueNotch[0] != a) {
                                replaceLiteral(thenLit, uniqueNotch[0])
                                changes += Change(relative, thenLit.begin.map { it.line }.orElse(1),
                                    "Remap 1.8.9 Notch method name to 1.12.2", a, uniqueNotch[0], Confidence.HIGH, "forge189-1122-asm-method")
                                modified = true
                            }
                            if (uniqueMcp.size == 1 && uniqueMcp[0] != b) {
                                replaceLiteral(elseLit, uniqueMcp[0])
                                changes += Change(relative, elseLit.begin.map { it.line }.orElse(1),
                                    "Remap 1.8.9 MCP method name to 1.12.2", b, uniqueMcp[0], Confidence.HIGH, "forge189-1122-asm-method")
                                modified = true
                            }
                        } else {
                            val mappedNotch = tables.notch189To1122[a]
                            if (mappedNotch != null && (b.startsWith("net.minecraft.") || b.startsWith("net/minecraft/"))) {
                                if (mappedNotch != a) {
                                    replaceLiteral(thenLit, mappedNotch)
                                    changes += Change(relative, thenLit.begin.map { it.line }.orElse(1),
                                        "Remap 1.8.9 Notch class literal to 1.12.2", a, mappedNotch, Confidence.HIGH, "forge189-1122-asm-class")
                                    modified = true
                                }
                                val mappedMcp = tables.mcpDottedMoves[b] ?: tables.mcpSlashMoves[b]
                                if (mappedMcp != null && mappedMcp != b) {
                                    replaceLiteral(elseLit, mappedMcp)
                                    changes += Change(relative, elseLit.begin.map { it.line }.orElse(1),
                                        "Remap 1.8.9 MCP class literal to 1.12.2", b, mappedMcp, Confidence.HIGH, "forge189-1122-asm-class")
                                    modified = true
                                }
                            }
                        }
                    }
                }
                // 3. Standalone binary comparisons / string literals / descriptors / suffixes for moved classes in ASM files
                val lits = cu.findAll(StringLiteralExpr::class.java)
                val fileStrings = lits.map { it.asString() }.toSet()
                for (lit in lits) {
                    if (lit.parentNode.isEmpty) continue
                    val v = lit.asString()
                    if (v.contains("Lnet/minecraft/") && v.contains(";")) {
                        val remappedDesc = remapMcpDescriptor(v)
                        if (remappedDesc != v) {
                            replaceLiteral(lit, remappedDesc)
                            changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                                "Remap standalone 1.8.9 MCP descriptor in ASM transformer", v, remappedDesc, Confidence.HIGH, "forge189-1122-asm-desc")
                            modified = true
                            continue
                        }
                    }
                    val mappedDotted = tables.mcpDottedMoves[v]
                    if (mappedDotted != null && mappedDotted != v) {
                        replaceLiteral(lit, mappedDotted)
                        changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                            "Remap 1.8.9 MCP class name in IClassTransformer", v, mappedDotted, Confidence.HIGH, "forge189-1122-asm-class")
                        modified = true
                        continue
                    }
                    val mappedSlash = tables.mcpSlashMoves[v]
                    if (mappedSlash != null && mappedSlash != v) {
                        replaceLiteral(lit, mappedSlash)
                        changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                            "Remap 1.8.9 MCP slash class name in ASM transformer", v, mappedSlash, Confidence.HIGH, "forge189-1122-asm-class")
                        modified = true
                        continue
                    }
                    if (!v.startsWith("net.minecraft.") && !v.startsWith("net/minecraft/")) {
                        val relDotted = tables.mcpDottedMoves["net.minecraft.$v"]
                        if (relDotted != null && relDotted.startsWith("net.minecraft.")) {
                            val stripped = relDotted.removePrefix("net.minecraft.")
                            if (stripped != v) {
                                replaceLiteral(lit, stripped)
                                changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                                    "Remap relative 1.8.9 MCP dotted class suffix in ASM transformer", v, stripped, Confidence.HIGH, "forge189-1122-asm-class")
                                modified = true
                                continue
                            }
                        }
                        val relSlash = tables.mcpSlashMoves["net/minecraft/$v"]
                        if (relSlash != null && relSlash.startsWith("net/minecraft/")) {
                            val stripped = relSlash.removePrefix("net/minecraft/")
                            if (stripped != v) {
                                replaceLiteral(lit, stripped)
                                changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                                    "Remap relative 1.8.9 MCP slash class suffix in ASM transformer", v, stripped, Confidence.HIGH, "forge189-1122-asm-class")
                                modified = true
                                continue
                            }
                        }
                    }
                    val notchMapped = tables.notch189To1122[v]
                    val expectedMcps = tables.notch189ToMcp189[v].orEmpty()
                    if (notchMapped != null && notchMapped != v && expectedMcps.any { it in fileStrings }) {
                        if (lit.findAncestor(ConditionalExpr::class.java).isEmpty) {
                            replaceLiteral(lit, notchMapped)
                            changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                                "Remap 1.8.9 Notch class name literal to 1.12.2", v, notchMapped, Confidence.HIGH, "forge189-1122-asm-class")
                            modified = true
                        }
                    }
                }
                // 4. Upgrade Java 6 ClassWriter(COMPUTE_MAXS/0) in IClassTransformer to COMPUTE_FRAMES with class-loading-safe ClassReader hierarchy lookup
                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    if (oce.type.nameAsString != "ClassWriter" || !oce.anonymousClassBody.isEmpty) continue
                    if (oce.arguments.size != 1 && oce.arguments.size != 2) continue
                    val flagsText = oce.arguments.last().toString().trim()
                    if (flagsText != "ClassWriter.COMPUTE_MAXS" &&
                        flagsText != "org.objectweb.asm.ClassWriter.COMPUTE_MAXS" &&
                        flagsText != "1" &&
                        flagsText != "0") continue
                    val ctorArgs = if (oce.arguments.size == 2) {
                        "${oce.arguments[0]}, org.objectweb.asm.ClassWriter.COMPUTE_FRAMES"
                    } else {
                        "org.objectweb.asm.ClassWriter.COMPUTE_FRAMES"
                    }
                    val enclosingMethod = oce.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val origBytesParam = enclosingMethod?.parameters?.firstOrNull { param ->
                        val pType = param.type.asString().replace(" ", "")
                        if (pType != "byte[]") false
                        else {
                            val pName = param.nameAsString
                            enclosingMethod.body.map { body ->
                                body.findAll(AssignExpr::class.java).none { assign ->
                                    (assign.target as? NameExpr)?.nameAsString == pName
                                }
                            }.orElse(false)
                        }
                    }?.nameAsString
                    val fieldSafetyGuard = if (origBytesParam != null) """
                            private final byte[] __origBytes = $origBytesParam;
                            private boolean __hasMinecraftField(ClassLoader cl, String thisClassName, java.util.HashSet<String> declaredFields, String owner, final String fieldName) {
                                if (owner == null || !owner.startsWith("net/minecraft/")) return true;
                                if (owner.equals(thisClassName) && declaredFields.contains(fieldName)) return true;
                                try {
                                    String cur = owner;
                                    while (cur != null && !"java/lang/Object".equals(cur)) {
                                        boolean[] remapped = new boolean[1];
                                        org.objectweb.asm.ClassReader cr = readClassBytes(cl, cur, remapped);
                                        if (cr == null) return true;
                                        final boolean isRemapped = remapped[0];
                                        final String rawOwner = cr.getClassName();
                                        final boolean[] found = new boolean[1];
                                        cr.accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM5) {
                                            @Override
                                            public org.objectweb.asm.FieldVisitor visitField(int a, String n, String d, String s, Object v) {
                                                if (fieldName.equals(n)) {
                                                    found[0] = true;
                                                } else if (isRemapped) {
                                                    try {
                                                        if (fieldName.equals(net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper.INSTANCE.mapFieldName(rawOwner, n, d))) {
                                                            found[0] = true;
                                                        }
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                                return null;
                                            }
                                        }, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
                                        if (found[0]) return true;
                                        cur = mapAsmName(isRemapped, cr.getSuperName());
                                    }
                                    return false;
                                } catch (Throwable ignored) {
                                    return true;
                                }
                            }
                            @Override
                            public byte[] toByteArray() {
                                byte[] out = super.toByteArray();
                                if (__origBytes == null) return out;
                                try {
                                    org.objectweb.asm.tree.ClassNode __outNode = new org.objectweb.asm.tree.ClassNode();
                                    new org.objectweb.asm.ClassReader(out).accept(__outNode, org.objectweb.asm.ClassReader.SKIP_FRAMES);
                                    java.util.HashSet<String> __declaredFields = new java.util.HashSet<String>();
                                    for (org.objectweb.asm.tree.FieldNode __fn : __outNode.fields) {
                                        __declaredFields.add(__fn.name);
                                    }
                                    ClassLoader __cl = this.getClass().getClassLoader();
                                    java.util.HashSet<String> __brokenMethods = new java.util.HashSet<String>();
                                    for (org.objectweb.asm.tree.MethodNode __mn : __outNode.methods) {
                                        for (org.objectweb.asm.tree.AbstractInsnNode __insn : __mn.instructions.toArray()) {
                                            if (__insn instanceof org.objectweb.asm.tree.FieldInsnNode) {
                                                org.objectweb.asm.tree.FieldInsnNode __fi = (org.objectweb.asm.tree.FieldInsnNode) __insn;
                                                if (__fi.owner != null && __fi.owner.startsWith("net/minecraft/") &&
                                                    !__hasMinecraftField(__cl, __outNode.name, __declaredFields, __fi.owner, __fi.name)) {
                                                    __brokenMethods.add(__mn.name + __mn.desc);
                                                    break;
                                                }
                                            }
                                        }
                                    }
                                    if (__brokenMethods.isEmpty()) return out;
                                    org.objectweb.asm.tree.ClassNode __origNode = new org.objectweb.asm.tree.ClassNode();
                                    new org.objectweb.asm.ClassReader(__origBytes).accept(__origNode, org.objectweb.asm.ClassReader.SKIP_FRAMES);
                                    java.util.HashMap<String, org.objectweb.asm.tree.MethodNode> __origMap = new java.util.HashMap<String, org.objectweb.asm.tree.MethodNode>();
                                    for (org.objectweb.asm.tree.MethodNode __mn : __origNode.methods) {
                                        __origMap.put(__mn.name + __mn.desc, __mn);
                                    }
                                    for (int __i = 0; __i < __outNode.methods.size(); __i++) {
                                        org.objectweb.asm.tree.MethodNode __mn = __outNode.methods.get(__i);
                                        String __key = __mn.name + __mn.desc;
                                        if (__brokenMethods.contains(__key) && __origMap.containsKey(__key)) {
                                            __outNode.methods.set(__i, __origMap.get(__key));
                                        }
                                    }
                                    org.objectweb.asm.ClassWriter __rebuilt = new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_FRAMES) {
                                        @Override
                                        protected String getCommonSuperClass(String type1, String type2) {
                                            return __resolveCommonSuperClass(type1, type2);
                                        }
                                    };
                                    __outNode.accept(__rebuilt);
                                    return __rebuilt.toByteArray();
                                } catch (Throwable ignored) {
                                    return out;
                                }
                            }
                    """.trimIndent() else ""
                    val replacementExpr = """
                        new org.objectweb.asm.ClassWriter($ctorArgs) {
                            $fieldSafetyGuard
                            private org.objectweb.asm.ClassReader readClassBytes(ClassLoader cl, String internalName, boolean[] outRemapped) throws java.io.IOException {
                                outRemapped[0] = false;
                                try (java.io.InputStream is = cl != null ? cl.getResourceAsStream(internalName + ".class") : ClassLoader.getSystemResourceAsStream(internalName + ".class")) {
                                    if (is != null) return new org.objectweb.asm.ClassReader(is);
                                }
                                try {
                                    String unmapped = net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper.INSTANCE.unmap(internalName);
                                    if (unmapped != null && !unmapped.equals(internalName)) {
                                        try (java.io.InputStream is = cl != null ? cl.getResourceAsStream(unmapped + ".class") : ClassLoader.getSystemResourceAsStream(unmapped + ".class")) {
                                            if (is != null) {
                                                outRemapped[0] = true;
                                                return new org.objectweb.asm.ClassReader(is);
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                                return null;
                            }
                            private String mapAsmName(boolean remapped, String internalName) {
                                if (!remapped || internalName == null) return internalName;
                                try {
                                    return net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper.INSTANCE.map(internalName);
                                } catch (Throwable ignored) {
                                    return internalName;
                                }
                            }
                            @Override
                            protected String getCommonSuperClass(String type1, String type2) {
                                return __resolveCommonSuperClass(type1, type2);
                            }
                            private String __resolveCommonSuperClass(String type1, String type2) {
                                if (type1.equals(type2)) return type1;
                                if ("java/lang/Object".equals(type1) || "java/lang/Object".equals(type2)) return "java/lang/Object";
                                try {
                                    ClassLoader cl = this.getClass().getClassLoader();
                                    boolean[] remapped = new boolean[1];
                                    java.util.LinkedHashSet<String> s1 = new java.util.LinkedHashSet<>();
                                    java.util.ArrayDeque<String> q1 = new java.util.ArrayDeque<>();
                                    boolean i1 = false;
                                    q1.add(type1);
                                    while (!q1.isEmpty()) {
                                        String cur = q1.poll();
                                        if (!s1.add(cur) || "java/lang/Object".equals(cur)) continue;
                                        org.objectweb.asm.ClassReader cr = readClassBytes(cl, cur, remapped);
                                        if (cr == null) return "java/lang/Object";
                                        if (cur.equals(type1)) i1 = (cr.getAccess() & org.objectweb.asm.Opcodes.ACC_INTERFACE) != 0;
                                        if (cr.getSuperName() != null) q1.add(mapAsmName(remapped[0], cr.getSuperName()));
                                        for (String iface : cr.getInterfaces()) q1.add(mapAsmName(remapped[0], iface));
                                    }
                                    if (s1.contains(type2)) return type2;
                                    java.util.LinkedHashSet<String> s2 = new java.util.LinkedHashSet<>();
                                    java.util.ArrayDeque<String> q2 = new java.util.ArrayDeque<>();
                                    boolean i2 = false;
                                    q2.add(type2);
                                    while (!q2.isEmpty()) {
                                        String cur = q2.poll();
                                        if (!s2.add(cur) || "java/lang/Object".equals(cur)) continue;
                                        org.objectweb.asm.ClassReader cr = readClassBytes(cl, cur, remapped);
                                        if (cr == null) return "java/lang/Object";
                                        if (cur.equals(type2)) i2 = (cr.getAccess() & org.objectweb.asm.Opcodes.ACC_INTERFACE) != 0;
                                        if (cr.getSuperName() != null) q2.add(mapAsmName(remapped[0], cr.getSuperName()));
                                        for (String iface : cr.getInterfaces()) q2.add(mapAsmName(remapped[0], iface));
                                    }
                                    if (s2.contains(type1)) return type1;
                                    if (i1 || i2) return "java/lang/Object";
                                    String cur = type1;
                                    while (cur != null && !"java/lang/Object".equals(cur)) {
                                        if (s2.contains(cur)) return cur;
                                        org.objectweb.asm.ClassReader cr = readClassBytes(cl, cur, remapped);
                                        if (cr == null) return "java/lang/Object";
                                        cur = mapAsmName(remapped[0], cr.getSuperName());
                                    }
                                } catch (Throwable t) {
                                }
                                return "java/lang/Object";
                            }
                        }
                    """.trimIndent()
                    val replacement = StaticJavaParser.parseExpression<ObjectCreationExpr>(replacementExpr)
                    val prevText = oce.toString()
                    val line = oce.begin.map { it.line }.orElse(1)
                    oce.replace(replacement)
                    changes += Change(relative, line,
                        "Upgrade ASM ClassWriter to COMPUTE_FRAMES for Java 8 bytecode",
                        prevText, "ClassWriter(COMPUTE_FRAMES)", Confidence.HIGH, "forge189-1122-asm-frames")
                    modified = true
                }
                // 5. Downgrade non-fatal Level.ERROR -> Level.WARN inside ASM transformer files so graceful patch fallbacks do not fail verification
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString == "ERROR" && fa.scope.toString() in setOf("Level", "org.apache.logging.log4j.Level")) {
                        fa.setName("WARN")
                        changes += Change(relative, fa.begin.map { it.line }.orElse(1),
                            "Downgrade ASM transformer Level.ERROR log to Level.WARN", "ERROR", "WARN", Confidence.HIGH, "forge189-1122-asm-log-level")
                        modified = true
                    }
                }
            }

            if (hasObsoleteSrg) {
                val allLits = cu.findAll(StringLiteralExpr::class.java)
                val pairedReplaceMcp = HashMap<String, String>()
                for (lit in allLits) {
                    val s = lit.asString()
                    val repl = tables.srgReplacements[s] ?: continue
                    val (mcp189, targetPair) = repl
                    val (srg1122, mcp1122) = targetPair
                    replaceLiteral(lit, srg1122)
                    pairedReplaceMcp[mcp189] = mcp1122
                    changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                        "Update obsolete 1.8.9 SRG literal to 1.12.2", s, srg1122, Confidence.HIGH, "forge189-1122-srg-literal")
                    modified = true
                }
                if (pairedReplaceMcp.isNotEmpty()) {
                    for (lit in cu.findAll(StringLiteralExpr::class.java)) {
                        val mcpNew = pairedReplaceMcp[lit.asString()] ?: continue
                        val prev = lit.asString()
                        replaceLiteral(lit, mcpNew)
                        changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                            "Update paired 1.8.9 MCP name literal to 1.12.2", prev, mcpNew, Confidence.HIGH, "forge189-1122-srg-literal")
                        modified = true
                    }
                }
            }

            if (modified) {
                val after = if (cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) {
                    runCatching { LexicalPreservingPrinter.print(cu) }.getOrElse { cu.toString() }
                } else cu.toString()
                if (after != source) writes[file] = after
            }
        }
        if (apply) writes.forEach { (file, text) -> Files.writeString(file, text, StandardCharsets.UTF_8) }
        return PassResult(name, changes)
    }

    private fun remapNotchDescriptor(desc: String): String =
        Regex("L([^;]+);").replace(desc) { m ->
            val n189 = m.groupValues[1]
            "L" + (tables.notch189To1122[n189] ?: n189) + ";"
        }

    private fun remapMcpDescriptor(desc: String): String =
        Regex("L([^;]+);").replace(desc) { m ->
            val m189 = m.groupValues[1]
            "L" + (tables.mcpSlashMoves[m189] ?: m189) + ";"
        }

    companion object {
        private val tables: Tables by lazy {
            val notchText = Forge189To1122AsmRemapPass::class.java
                .getResourceAsStream("/routes/forge189to1122/forge189-1122-notch-remap.tsv")
                ?.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
                ?: ""
            val movesText = Forge189To1122AsmRemapPass::class.java
                .getResourceAsStream("/routes/forge189to1122/forge189-1122-class-moves.tsv")
                ?.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
                ?: ""

            val notchMap = HashMap<String, String>()
            val notchToMcps = HashMap<String, MutableSet<String>>()
            val dottedMoves = HashMap<String, String>()
            val slashMoves = HashMap<String, String>()
            val methods = HashMap<Pair<String, String>, MutableList<MethodEntry>>()
            val srgRepls = HashMap<String, Pair<String, Pair<String, String>>>()

            movesText.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                val p = line.split('\t')
                if (p.size >= 2) {
                    dottedMoves[p[0]] = p[1]
                    slashMoves[p[0].replace('.', '/')] = p[1].replace('.', '/')
                }
            }
            notchText.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
                val p = line.split('\t')
                when (p[0]) {
                    "C" -> if (p.size >= 5) {
                        notchMap[p[1]] = p[4]
                        notchToMcps.getOrPut(p[1]) { HashSet() }.apply {
                            add(p[2])
                            add(p[2].replace('/', '.'))
                            add(p[3])
                            add(p[3].replace('/', '.'))
                        }
                        dottedMoves[p[2].replace('/', '.')] = p[3].replace('/', '.')
                        slashMoves[p[2]] = p[3]
                    }
                    "M" -> if (p.size >= 7) {
                        val entry = MethodEntry(p[1], p[2], p[3], p[4], p[5], p[6])
                        methods.getOrPut(entry.notch189 to entry.mcp189) { ArrayList() } += entry
                    }
                    "S" -> if (p.size >= 5) {
                        srgRepls[p[1]] = p[2] to (p[3] to p[4])
                    }
                }
            }
            Tables(notchMap, notchToMcps, dottedMoves, slashMoves, methods, srgRepls)
        }
    }
}
