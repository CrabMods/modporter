"""Reproduce the isolated LibX 7.0.6 dependency build for the Botania runtime profile."""
import argparse
from hashlib import sha1, sha256
import json
import os
from pathlib import Path
import subprocess
import base64
from zipfile import ZipFile

SOURCE = "https://github.com/ModdingX/LibX/blob/f6c16a307b3879b38894a4b712ea3d851ccb00ea/src/main/java/org/moddingx/libx/datapack/DatapackHelper.java"
BLOB = "de152c8d63ed988af47237c9bf6ad3700e101169"
JAR = "9f94bf7c2da1b0422a090c895bedb393bf2a635a7681d02cef147f91cebcbfd3"
CLASS = "org/moddingx/libx/datapack/DatapackHelper.class"
OLD = 'packSection.addProperty("pack_format", LibXPack.PACK_CONFIG.get(packType).version());'
NEW = """// ModPorter local dependency port: encode current major and minor for the requested pack type.
            var current = net.minecraft.SharedConstants.getCurrentVersion().packVersion(packType);
            com.google.gson.JsonArray version = new com.google.gson.JsonArray();
            version.add(current.major());
            version.add(current.minor());
            packSection.add("min_format", version);
            packSection.add("max_format", version.deepCopy());"""


def port(source):
    if sha1(b"blob " + str(len(source)).encode() + b"\0" + source).hexdigest() != BLOB:
        raise ValueError("Unexpected LibX source revision")
    text = source.decode("utf-8")
    if text.count(OLD) != 1:
        raise ValueError("Expected one dynamic pack version declaration")
    return text.replace(OLD, NEW).encode("utf-8")


def compile_helper(source, run, files):
    """Use the supplied validation JDK's compiler in memory without touching the candidate tree."""
    def encoded(data):
        value = base64.b64encode(data).decode("ascii")
        chunks = ",".join('"' + value[i:i + 8000] + '"' for i in range(0, len(value), 8000))
        return f'new String(Base64.getDecoder().decode(String.join("",{chunks})),java.nio.charset.StandardCharsets.UTF_8)'

    script = """
import javax.tools.*;
import java.io.*;
import java.net.URI;
import java.util.*;
class Source extends SimpleJavaFileObject {
    String text;
    Source(String text) {
        super(URI.create("string:///org/moddingx/libx/datapack/DatapackHelper.java"), JavaFileObject.Kind.SOURCE);
        this.text = text;
    }
    public CharSequence getCharContent(boolean ignore) { return text; }
}
class Binary extends SimpleJavaFileObject {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    Binary() { super(URI.create("string:///DatapackHelper.class"), JavaFileObject.Kind.CLASS); }
    public OutputStream openOutputStream() { return body; }
}
class MemoryFiles extends ForwardingJavaFileManager<JavaFileManager> {
    Binary result;
    MemoryFiles(JavaCompiler compiler) { super(compiler.getStandardFileManager(null, null, null)); }
    public JavaFileObject getJavaFileForOutput(Location l, String name, JavaFileObject.Kind k, FileObject file) {
        if (!name.equals("org.moddingx.libx.datapack.DatapackHelper") || result != null) throw new IllegalStateException(name);
        return result = new Binary();
    }
}
var compiler = ToolProvider.getSystemJavaCompiler();
var manager = new MemoryFiles(compiler);
var source = """ + encoded(source) + """;
var classpath = """ + encoded(os.pathsep.join(files).encode()) + """;
var args = List.of("-g", "-proc:none", "-classpath", classpath);
if (compiler.getTask(null,manager,null,args,null,List.of(new Source(source))).call()) {
    System.out.println("CLASS=" + Base64.getEncoder().encodeToString(manager.result.body.toByteArray()));
}
/exit
"""
    jshell = Path(run["java"]).with_name("jshell.exe" if os.name == "nt" else "jshell")
    result = subprocess.run([jshell, "-J-XX:ActiveProcessorCount=2", "--execution", "local", "-"],
                            input=script.encode(), stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            timeout=90, check=True)
    outputs = [line[6:] for line in result.stdout.splitlines() if line.startswith(b"CLASS=")]
    if len(outputs) != 1:
        raise ValueError(result.stdout.decode(errors="replace")[:1200])
    return base64.b64decode(outputs[0], validate=True)


def build(source, jar, runtime, output, receipt):
    before = source.read_bytes()
    after = port(before)
    if sha256(jar.read_bytes()).hexdigest() != JAR:
        raise ValueError("Expected unmodified LibX 26.1.2-7.0.6")
    if output.exists() or receipt.exists() or output == receipt:
        raise FileExistsError("Use fresh output paths")
    run = json.loads(runtime.read_text(encoding="utf-8-sig"))["runs"]["runValidationServer"]
    files = [name for name in run["files"] if name.endswith(".jar")]
    if not any(jar.samefile(path) for path in files):
        raise ValueError("Missing original LibX in the validation classpath")
    with ZipFile(jar) as original:
        upstream = original.read(CLASS)
        if compile_helper(before, run, files) != upstream:
            raise ValueError("Unmodified LibX source did not reproduce the original class")
        fixed = compile_helper(after, run, files)
        if fixed == upstream or any(key not in fixed for key in (b"min_format", b"max_format")):
            raise ValueError("Missing native pack format in rebuilt helper")
        with ZipFile(output, "x") as out:
            for entry in original.infolist():
                out.writestr(entry, fixed if entry.filename == CLASS else original.read(entry))
    with ZipFile(jar) as original, ZipFile(output) as out:
        if (original.namelist() != out.namelist() or out.read(CLASS) != fixed or
                [k for k in original.namelist() if original.read(k) != out.read(k)] != [CLASS]):
            raise ValueError("LibX archive content changed beyond its dynamic pack metadata helper")
    evidence = dict(source=SOURCE, blob=BLOB, originalJar=JAR, upstreamClassReproduced=True,
                    oldClass=sha256(upstream).hexdigest(), changedClass=sha256(fixed).hexdigest(),
                    changeFrom=OLD, changeTo=NEW, sha256=sha256(output.read_bytes()).hexdigest())
    with receipt.open("x", encoding="utf-8") as stream:
        json.dump(evidence, stream, indent=2)
    print(evidence["sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("source", "jar", "runtime", "output", "receipt"):
        parser.add_argument("--" + arg, type=Path, required=True)
    build(**vars(parser.parse_args()))
