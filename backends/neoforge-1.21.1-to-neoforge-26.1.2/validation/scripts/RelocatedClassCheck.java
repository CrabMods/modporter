import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attribute;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeAnnotation;
import java.lang.classfile.attribute.AnnotationDefaultAttribute;
import java.lang.classfile.attribute.BootstrapMethodsAttribute;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.attribute.DeprecatedAttribute;
import java.lang.classfile.attribute.EnclosingMethodAttribute;
import java.lang.classfile.attribute.ExceptionsAttribute;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.InnerClassesAttribute;
import java.lang.classfile.attribute.MethodParameterInfo;
import java.lang.classfile.attribute.MethodParametersAttribute;
import java.lang.classfile.attribute.NestHostAttribute;
import java.lang.classfile.attribute.NestMembersAttribute;
import java.lang.classfile.attribute.PermittedSubclassesAttribute;
import java.lang.classfile.attribute.RecordAttribute;
import java.lang.classfile.attribute.RecordComponentInfo;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeInvisibleParameterAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeInvisibleTypeAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleParameterAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleTypeAnnotationsAttribute;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.classfile.attribute.SourceDebugExtensionAttribute;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.classfile.attribute.StackMapFrameInfo;
import java.lang.classfile.attribute.StackMapTableAttribute;
import java.lang.classfile.attribute.SyntheticAttribute;
import java.lang.classfile.attribute.UnknownAttribute;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.constantpool.MethodTypeEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.constantpool.IntegerEntry;
import java.lang.classfile.constantpool.FloatEntry;
import java.lang.classfile.constantpool.LongEntry;
import java.lang.classfile.constantpool.DoubleEntry;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.CharacterRange;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.DiscontinuedInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LineNumber;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LocalVariable;
import java.lang.classfile.instruction.LocalVariableType;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.NopInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Proves that class entries of a Shadow archive are their recorded input classes with only the declared package
 * relocations applied (JDK 25 java.lang.classfile).
 *
 * Shadow rewrites a class through ASM when a relocation touches it, so its bytes (constant pool order, stack map
 * frame encoding) differ from the input even though the class is the same. Both classes are rendered into a
 * canonical text that resolves every constant-pool reference to its value, numbers labels by position and expands
 * stack map frames; the archive class must render exactly like the input class once every occurrence of a declared
 * shaded prefix ("com/example/shaded/" and "com.example.shaded.") is mapped back to its original prefix. Any other
 * difference, an attribute kind this check does not render, or a class the shaded prefix already occurs in, fails.
 *
 * Work file (tab separated, UTF-8): "R\t<pattern>\t<shadedPattern>" per relocation (dotted package prefixes), then
 * "C\t<archive>\t<archive entry>\t<input dir or jar>\t<input entry>" per class.
 * Usage: java RelocatedClassCheck.java --work <work.tsv> --output <report.json>
 * Exit 0: every class is equivalent; 2: some class is not; 1: error.
 */
public final class RelocatedClassCheck {
    private record Relocation(String pattern, String shaded) {
    }

    private final List<Relocation> relocations = new ArrayList<>();
    private final Map<Path, ZipFile> openJars = new HashMap<>();

    public static void main(String[] args) throws Exception {
        Path work = null;
        Path output = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--work" -> work = Path.of(args[++i]);
                case "--output" -> output = Path.of(args[++i]);
                default -> throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }
        if (work == null || output == null) {
            throw new IllegalArgumentException("Usage: --work <work.tsv> --output <report.json>");
        }
        System.exit(new RelocatedClassCheck().run(work, output));
    }

    private int run(Path work, Path output) throws IOException {
        List<String[]> classes = new ArrayList<>();
        for (String line : Files.readAllLines(work, StandardCharsets.UTF_8)) {
            if (line.isEmpty()) {
                continue;
            }
            String[] fields = line.split("\t", -1);
            if (fields[0].equals("R") && fields.length == 3) {
                if (!fields[1].matches("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*")
                        || !fields[2].matches("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*")) {
                    throw new IllegalArgumentException("Relocation is not a plain package prefix: " + line);
                }
                relocations.add(new Relocation(fields[1], fields[2]));
            } else if (fields[0].equals("C") && fields.length == 5) {
                classes.add(fields);
            } else {
                throw new IllegalArgumentException("Malformed work line: " + line);
            }
        }
        StringBuilder json = new StringBuilder("{\n  \"schema\": \"modporter.relocated-class-check.v1\",\n  \"relocations\": [");
        for (int i = 0; i < relocations.size(); i++) {
            json.append(i == 0 ? "" : ", ").append("{\"pattern\": ").append(quote(relocations.get(i).pattern()))
                    .append(", \"shadedPattern\": ").append(quote(relocations.get(i).shaded())).append('}');
        }
        json.append("],\n  \"entries\": [");
        int failures = 0;
        try {
            for (int i = 0; i < classes.size(); i++) {
                String[] c = classes.get(i);
                byte[] archived = read(Path.of(c[1]), c[2]);
                byte[] input = read(Path.of(c[3]), c[4]);
                String difference = compare(input, archived);
                if (difference != null) {
                    failures++;
                }
                json.append(i == 0 ? "\n" : ",\n").append("    {\"entry\": ").append(quote(c[2]))
                        .append(", \"input\": ").append(quote(c[3])).append(", \"inputEntry\": ").append(quote(c[4]))
                        .append(", \"equivalent\": ").append(difference == null);
                if (difference != null) {
                    json.append(", \"difference\": ").append(quote(difference));
                }
                json.append('}');
            }
        } finally {
            for (ZipFile jar : openJars.values()) {
                jar.close();
            }
        }
        json.append(classes.isEmpty() ? "" : "\n  ").append("],\n  \"checked\": ").append(classes.size())
                .append(",\n  \"failed\": ").append(failures).append(",\n  \"passed\": ").append(failures == 0).append("\n}\n");
        Files.writeString(output, json.toString(), StandardCharsets.UTF_8);
        return failures == 0 ? 0 : 2;
    }

    private byte[] read(Path source, String entry) throws IOException {
        if (Files.isDirectory(source)) {
            return Files.readAllBytes(source.resolve(entry));
        }
        ZipFile jar = openJars.get(source);
        if (jar == null) {
            jar = new ZipFile(source.toFile());
            openJars.put(source, jar);
        }
        ZipEntry zipEntry = jar.getEntry(entry);
        if (zipEntry == null) {
            throw new IOException("Missing entry " + entry + " in " + source);
        }
        try (InputStream stream = jar.getInputStream(zipEntry)) {
            return stream.readAllBytes();
        }
    }

    /** Null when equivalent, else the first differing canonical line (or why the class cannot be compared). */
    String compare(byte[] input, byte[] archived) {
        String expected = render(input);
        String actual = render(archived);
        for (Relocation relocation : relocations) {
            String shadedPath = relocation.shaded().replace('.', '/') + "/";
            String shadedDotted = relocation.shaded() + ".";
            if (expected.contains(shadedPath) || expected.contains(shadedDotted)) {
                return "input class already names the shaded prefix " + relocation.shaded();
            }
            actual = actual.replace(shadedPath, relocation.pattern().replace('.', '/') + "/")
                    .replace(shadedDotted, relocation.pattern() + ".");
        }
        if (expected.contains("UNRENDERED ") || actual.contains("UNRENDERED ")) {
            return "not rendered: " + unrendered(expected.contains("UNRENDERED ") ? expected : actual);
        }
        if (expected.equals(actual)) {
            return null;
        }
        String[] a = expected.split("\n", -1);
        String[] b = actual.split("\n", -1);
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            if (!a[i].equals(b[i])) {
                return "line " + (i + 1) + ": input <" + a[i] + "> archive <" + b[i] + ">";
            }
        }
        return "length: input " + a.length + " lines, archive " + b.length + " lines";
    }

    private static String unrendered(String text) {
        int start = text.indexOf("UNRENDERED ");
        int end = text.indexOf('\n', start);
        return text.substring(start, end < 0 ? text.length() : end);
    }

    // --- canonical rendering ------------------------------------------------------------------------------------

    static String render(byte[] bytes) {
        ClassModel model = ClassFile.of().parse(bytes);
        StringBuilder out = new StringBuilder();
        line(out, "class " + model.majorVersion() + "." + model.minorVersion() + " flags=" + model.flags().flagsMask()
                + " this=" + model.thisClass().asInternalName()
                + " super=" + model.superclass().map(ClassEntry::asInternalName).orElse("-"));
        for (ClassEntry face : model.interfaces()) {
            line(out, "implements " + face.asInternalName());
        }
        attributes(out, "class", model.attributes(), null);
        for (FieldModel field : model.fields()) {
            line(out, "field " + field.flags().flagsMask() + " " + field.fieldName().stringValue() + " " + field.fieldType().stringValue());
            attributes(out, "field", field.attributes(), null);
        }
        for (MethodModel method : model.methods()) {
            line(out, "method " + method.flags().flagsMask() + " " + method.methodName().stringValue() + method.methodType().stringValue());
            attributes(out, "method", method.attributes(), null);
        }
        return out.toString();
    }

    private static void line(StringBuilder out, String text) {
        out.append('\n').append(text);
    }

    private static void attributes(StringBuilder out, String owner, List<Attribute<?>> attributes, Map<Label, Integer> labels) {
        // Attribute order carries no meaning and Shadow's ASM writer emits its own; each attribute renders as one
        // chunk and the chunks are ordered by attribute name (stable for repeated names).
        List<Map.Entry<String, String>> chunks = new ArrayList<>();
        for (Attribute<?> attribute : attributes) {
            String name = attribute.attributeName().stringValue();
            StringBuilder chunk = new StringBuilder();
            switch (attribute) {
                case SourceFileAttribute a -> line(chunk, owner + ".SourceFile " + a.sourceFile().stringValue());
                case SignatureAttribute a -> line(chunk, owner + ".Signature " + a.signature().stringValue());
                case DeprecatedAttribute a -> line(chunk, owner + ".Deprecated");
                case SyntheticAttribute a -> line(chunk, owner + ".Synthetic");
                case SourceDebugExtensionAttribute a -> line(chunk, owner + ".SourceDebugExtension " + HexFormat.of().formatHex(a.contents()));
                case InnerClassesAttribute a -> {
                    for (InnerClassInfo info : a.classes()) {
                        line(chunk, owner + ".InnerClass " + info.innerClass().asInternalName() + " outer="
                                + info.outerClass().map(ClassEntry::asInternalName).orElse("-") + " name="
                                + info.innerName().map(n -> n.stringValue()).orElse("-") + " flags=" + info.flagsMask());
                    }
                }
                case EnclosingMethodAttribute a -> line(chunk, owner + ".EnclosingMethod " + a.enclosingClass().asInternalName() + " "
                        + a.enclosingMethodName().map(n -> n.stringValue()).orElse("-")
                        + a.enclosingMethodType().map(n -> n.stringValue()).orElse(""));
                case NestHostAttribute a -> line(chunk, owner + ".NestHost " + a.nestHost().asInternalName());
                case NestMembersAttribute a -> {
                    for (ClassEntry member : a.nestMembers()) {
                        line(chunk, owner + ".NestMember " + member.asInternalName());
                    }
                }
                case PermittedSubclassesAttribute a -> {
                    for (ClassEntry member : a.permittedSubclasses()) {
                        line(chunk, owner + ".PermittedSubclass " + member.asInternalName());
                    }
                }
                case RecordAttribute a -> {
                    for (RecordComponentInfo component : a.components()) {
                        line(chunk, owner + ".RecordComponent " + component.name().stringValue() + " " + component.descriptor().stringValue());
                        attributes(chunk, "component", component.attributes(), null);
                    }
                }
                case ConstantValueAttribute a -> line(chunk, owner + ".ConstantValue " + constant(a.constant()));
                case ExceptionsAttribute a -> {
                    for (ClassEntry exception : a.exceptions()) {
                        line(chunk, owner + ".Throws " + exception.asInternalName());
                    }
                }
                case MethodParametersAttribute a -> {
                    for (MethodParameterInfo parameter : a.parameters()) {
                        line(chunk, owner + ".Parameter " + parameter.name().map(n -> n.stringValue()).orElse("-") + " " + parameter.flagsMask());
                    }
                }
                case AnnotationDefaultAttribute a -> line(chunk, owner + ".AnnotationDefault " + value(a.defaultValue()));
                case RuntimeVisibleAnnotationsAttribute a -> annotations(chunk, owner + ".VisibleAnnotation", a.annotations());
                case RuntimeInvisibleAnnotationsAttribute a -> annotations(chunk, owner + ".InvisibleAnnotation", a.annotations());
                case RuntimeVisibleParameterAnnotationsAttribute a -> {
                    for (int i = 0; i < a.parameterAnnotations().size(); i++) {
                        annotations(chunk, owner + ".VisibleParameterAnnotation#" + i, a.parameterAnnotations().get(i));
                    }
                }
                case RuntimeInvisibleParameterAnnotationsAttribute a -> {
                    for (int i = 0; i < a.parameterAnnotations().size(); i++) {
                        annotations(chunk, owner + ".InvisibleParameterAnnotation#" + i, a.parameterAnnotations().get(i));
                    }
                }
                case RuntimeVisibleTypeAnnotationsAttribute a -> typeAnnotations(chunk, owner + ".VisibleTypeAnnotation", a.annotations(), labels);
                case RuntimeInvisibleTypeAnnotationsAttribute a -> typeAnnotations(chunk, owner + ".InvisibleTypeAnnotation", a.annotations(), labels);
                // Each bootstrap method renders where an invokedynamic or dynamic constant uses it; the table's
                // order and unused entries carry no meaning.
                case BootstrapMethodsAttribute a -> {
                }
                case CodeAttribute a -> code(chunk, a);
                case UnknownAttribute a -> line(chunk, owner + ".Unknown " + name + " " + HexFormat.of().formatHex(a.contents()));
                default -> line(chunk, "UNRENDERED " + owner + "." + name);
            }
            chunks.add(Map.entry(name, chunk.toString()));
        }
        chunks.sort(Map.Entry.comparingByKey());
        for (Map.Entry<String, String> chunk : chunks) {
            out.append(chunk.getValue());
        }
    }

    private static void annotations(StringBuilder out, String prefix, List<Annotation> annotations) {
        for (Annotation annotation : annotations) {
            line(out, prefix + " " + annotation(annotation));
        }
    }

    private static String annotation(Annotation annotation) {
        StringBuilder text = new StringBuilder("@").append(annotation.className().stringValue()).append('(');
        for (AnnotationElement element : annotation.elements()) {
            text.append(element.name().stringValue()).append('=').append(value(element.value())).append(';');
        }
        return text.append(')').toString();
    }

    private static String value(AnnotationValue value) {
        return value.tag() + ":" + switch (value) {
            case AnnotationValue.OfConstant c -> String.valueOf(c.resolvedValue());
            case AnnotationValue.OfClass c -> c.className().stringValue();
            case AnnotationValue.OfEnum e -> e.className().stringValue() + "." + e.constantName().stringValue();
            case AnnotationValue.OfAnnotation a -> annotation(a.annotation());
            case AnnotationValue.OfArray a -> {
                StringBuilder text = new StringBuilder("[");
                for (AnnotationValue element : a.values()) {
                    text.append(value(element)).append(',');
                }
                yield text.append(']').toString();
            }
        };
    }

    private static void typeAnnotations(StringBuilder out, String prefix, List<TypeAnnotation> annotations, Map<Label, Integer> labels) {
        for (TypeAnnotation annotation : annotations) {
            StringBuilder path = new StringBuilder();
            for (TypeAnnotation.TypePathComponent component : annotation.targetPath()) {
                path.append(component.typePathKind()).append(':').append(component.typeArgumentIndex()).append('/');
            }
            line(out, prefix + " " + target(annotation.targetInfo(), labels) + " path=" + path + " " + annotation(annotation.annotation()));
        }
    }

    private static String target(TypeAnnotation.TargetInfo info, Map<Label, Integer> labels) {
        String kind = info.targetType().name();
        return kind + switch (info) {
            case TypeAnnotation.TypeParameterTarget t -> " " + t.typeParameterIndex();
            case TypeAnnotation.SupertypeTarget t -> " " + t.supertypeIndex();
            case TypeAnnotation.TypeParameterBoundTarget t -> " " + t.typeParameterIndex() + " " + t.boundIndex();
            case TypeAnnotation.EmptyTarget t -> "";
            case TypeAnnotation.FormalParameterTarget t -> " " + t.formalParameterIndex();
            case TypeAnnotation.ThrowsTarget t -> " " + t.throwsTargetIndex();
            case TypeAnnotation.CatchTarget t -> " " + t.exceptionTableIndex();
            case TypeAnnotation.LocalVarTarget t -> {
                StringBuilder text = new StringBuilder();
                for (TypeAnnotation.LocalVarTargetInfo entry : t.table()) {
                    text.append(' ').append(label(labels, entry.startLabel())).append('-').append(label(labels, entry.endLabel()))
                            .append('@').append(entry.index());
                }
                yield text.toString();
            }
            case TypeAnnotation.OffsetTarget t -> " " + label(labels, t.target());
            case TypeAnnotation.TypeArgumentTarget t -> " " + label(labels, t.target()) + " " + t.typeArgumentIndex();
        };
    }

    private static String label(Map<Label, Integer> labels, Label label) {
        if (labels == null) {
            return "UNBOUND";
        }
        Integer index = labels.get(label);
        return index == null ? "UNBOUND" : "L" + index;
    }

    private static void code(StringBuilder out, CodeAttribute code) {
        Map<Label, Integer> labels = new IdentityHashMap<>();
        List<CodeElement> elements = code.elementList();
        for (CodeElement element : elements) {
            if (element instanceof LabelTarget target) {
                labels.putIfAbsent(target.label(), labels.size());
            }
        }
        line(out, "code maxStack=" + code.maxStack() + " maxLocals=" + code.maxLocals());
        List<Attribute<?>> codeAttributes = new ArrayList<>();
        List<StackMapTableAttribute> frames = new ArrayList<>();
        for (CodeElement element : elements) {
            switch (element) {
                case LabelTarget t -> line(out, "  " + label(labels, t.label()) + ":");
                case LineNumber n -> line(out, "  line " + n.line());
                case ExceptionCatch c -> line(out, "  try " + label(labels, c.tryStart()) + "-" + label(labels, c.tryEnd()) + " handler "
                        + label(labels, c.handler()) + " " + c.catchType().map(ClassEntry::asInternalName).orElse("*"));
                case LocalVariable v -> line(out, "  local " + v.slot() + " " + v.name().stringValue() + " " + v.type().stringValue()
                        + " " + label(labels, v.startScope()) + "-" + label(labels, v.endScope()));
                case LocalVariableType v -> line(out, "  localType " + v.slot() + " " + v.name().stringValue() + " " + v.signature().stringValue()
                        + " " + label(labels, v.startScope()) + "-" + label(labels, v.endScope()));
                case CharacterRange r -> line(out, "  characterRange " + label(labels, r.startScope()) + "-" + label(labels, r.endScope())
                        + " " + r.characterRangeStart() + " " + r.characterRangeEnd() + " " + r.flags());
                case StackMapTableAttribute s -> frames.add(s);
                case Instruction i -> line(out, "  " + instruction(i, labels));
                case Attribute<?> a -> codeAttributes.add(a);
                default -> line(out, "UNRENDERED code element " + element.getClass().getSimpleName());
            }
        }
        // Frames are compared expanded (the API decodes every frame to its full locals and stack), so the frame
        // encoding Shadow's ASM writer chose does not matter; they render after the instructions, as attributes do.
        for (StackMapTableAttribute table : frames) {
            for (StackMapFrameInfo frame : table.entries()) {
                line(out, "  frame " + label(labels, frame.target()) + " locals=" + types(frame.locals(), labels)
                        + " stack=" + types(frame.stack(), labels));
            }
        }
        attributes(out, "code", codeAttributes, labels);
    }

    private static String types(List<StackMapFrameInfo.VerificationTypeInfo> types, Map<Label, Integer> labels) {
        StringBuilder text = new StringBuilder("[");
        for (StackMapFrameInfo.VerificationTypeInfo type : types) {
            text.append(switch (type) {
                case StackMapFrameInfo.SimpleVerificationTypeInfo s -> s.name();
                case StackMapFrameInfo.ObjectVerificationTypeInfo o -> "L" + o.className().asInternalName();
                case StackMapFrameInfo.UninitializedVerificationTypeInfo u -> "new@" + label(labels, u.newTarget());
            }).append(',');
        }
        return text.append(']').toString();
    }

    private static String opcode(Opcode opcode) {
        // Encoding variants with the same meaning: Shadow's ASM writer picks LDC/LDC_W and GOTO/GOTO_W by offsets.
        return switch (opcode) {
            case LDC_W -> "LDC";
            case GOTO_W -> "GOTO";
            case JSR_W -> "JSR";
            default -> opcode.name();
        };
    }

    private static String instruction(Instruction instruction, Map<Label, Integer> labels) {
        return switch (instruction) {
            case LoadInstruction i -> "load " + i.typeKind() + " " + i.slot();
            case StoreInstruction i -> "store " + i.typeKind() + " " + i.slot();
            case IncrementInstruction i -> "iinc " + i.slot() + " " + i.constant();
            case ConstantInstruction i -> "const " + opcodeFamily(i.opcode()) + " " + constantValue(i);
            case FieldInstruction i -> opcode(i.opcode()) + " " + i.owner().asInternalName() + "." + i.name().stringValue() + ":" + i.type().stringValue();
            case InvokeInstruction i -> opcode(i.opcode()) + " " + i.owner().asInternalName() + "." + i.name().stringValue()
                    + i.type().stringValue() + (i.isInterface() ? " interface" : "") + (i.opcode() == Opcode.INVOKEINTERFACE ? " count=" + i.count() : "");
            case InvokeDynamicInstruction i -> "INVOKEDYNAMIC " + i.name().stringValue() + i.type().stringValue() + " bsm="
                    + methodHandle(i.invokedynamic().bootstrap().bootstrapMethod()) + " args=" + loadables(i.invokedynamic().bootstrap().arguments());
            case TypeCheckInstruction i -> opcode(i.opcode()) + " " + i.type().asInternalName();
            case NewObjectInstruction i -> "NEW " + i.className().asInternalName();
            case NewReferenceArrayInstruction i -> "ANEWARRAY " + i.componentType().asInternalName();
            case NewPrimitiveArrayInstruction i -> "NEWARRAY " + i.typeKind();
            case NewMultiArrayInstruction i -> "MULTIANEWARRAY " + i.arrayType().asInternalName() + " " + i.dimensions();
            case BranchInstruction i -> opcode(i.opcode()) + " " + label(labels, i.target());
            case LookupSwitchInstruction i -> "LOOKUPSWITCH default=" + label(labels, i.defaultTarget()) + cases(i.cases(), labels);
            case TableSwitchInstruction i -> "TABLESWITCH " + i.lowValue() + ".." + i.highValue() + " default="
                    + label(labels, i.defaultTarget()) + cases(i.cases(), labels);
            case DiscontinuedInstruction.JsrInstruction i -> "JSR " + label(labels, i.target());
            case DiscontinuedInstruction.RetInstruction i -> "RET " + i.slot();
            case OperatorInstruction i -> opcode(i.opcode());
            case ConvertInstruction i -> opcode(i.opcode());
            case StackInstruction i -> opcode(i.opcode());
            case ReturnInstruction i -> opcode(i.opcode());
            case ArrayLoadInstruction i -> opcode(i.opcode());
            case ArrayStoreInstruction i -> opcode(i.opcode());
            case MonitorInstruction i -> opcode(i.opcode());
            case ThrowInstruction i -> opcode(i.opcode());
            case NopInstruction i -> opcode(i.opcode());
            default -> "UNRENDERED instruction " + instruction.opcode();
        };
    }

    private static String opcodeFamily(Opcode opcode) {
        return switch (opcode) {
            case LDC, LDC_W, LDC2_W -> "LDC";
            default -> opcode.name();
        };
    }

    private static String constantValue(ConstantInstruction instruction) {
        if (instruction instanceof ConstantInstruction.LoadConstantInstruction load) {
            return constant(load.constantEntry());
        }
        return String.valueOf(instruction.constantValue());
    }

    private static String cases(List<SwitchCase> cases, Map<Label, Integer> labels) {
        StringBuilder text = new StringBuilder();
        for (SwitchCase entry : cases) {
            text.append(' ').append(entry.caseValue()).append("->").append(label(labels, entry.target()));
        }
        return text.toString();
    }

    private static String loadables(List<LoadableConstantEntry> entries) {
        StringBuilder text = new StringBuilder("[");
        for (LoadableConstantEntry entry : entries) {
            text.append(constant(entry)).append(',');
        }
        return text.append(']').toString();
    }

    private static String methodHandle(MethodHandleEntry handle) {
        MemberRefEntry reference = handle.reference();
        return "handle" + handle.kind() + "(" + reference.owner().asInternalName() + "." + reference.name().stringValue()
                + reference.type().stringValue() + " " + reference.tag() + ")";
    }

    private static String constant(PoolEntry entry) {
        return switch (entry) {
            case StringEntry s -> "String " + quote(s.stringValue());
            case IntegerEntry i -> "int " + i.intValue();
            case FloatEntry f -> "float " + Float.floatToRawIntBits(f.floatValue());
            case LongEntry l -> "long " + l.longValue();
            case DoubleEntry d -> "double " + Double.doubleToRawLongBits(d.doubleValue());
            case ClassEntry c -> "Class " + c.asInternalName();
            case MethodTypeEntry m -> "MethodType " + m.descriptor().stringValue();
            case MethodHandleEntry h -> methodHandle(h);
            case ConstantDynamicEntry d -> "Dynamic " + d.name().stringValue() + ":" + d.type().stringValue() + " bsm="
                    + methodHandle(d.bootstrap().bootstrapMethod()) + " args=" + loadables(d.bootstrap().arguments());
            default -> "UNRENDERED constant " + entry.tag();
        };
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || c > 0x7e) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
