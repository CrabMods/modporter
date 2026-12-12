"""Optional real-SDK checks for list projection, including non-fixture Java classes.

No Gradle, network, project bytecode execution or game initialization.
"""
import argparse
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fabric.qualified_h1 import Compiler, MAX_PROFILE, checked_bytes
from fabric.route import Refused, json_object, render_json, require, scan, tree_digest
from fabric.yarn_list import stage


CASE = """package different;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.widget.EntryListWidget;
abstract class Pane extends EntryListWidget<Pane.Row> {
    abstract static class Row extends EntryListWidget.Entry<Row> {}
    public Pane(MinecraftClient game, int columns, int page, int startY, int stopY, int pitch) {
        super(game, columns, page, startY, stopY, pitch);
    }
    @Override
    protected int getScrollbarPositionX() { return left + width - 6; }
    int sum(int top) { return top + this.top + bottom + right; }
    Object identity() { return new Identifier("not:game"); }
    int ignored() { return 4; }
    static class Nested {
        int right = 11;
        int local() { return right; }
    }
    record Identifier(String name) {}
    String note = "this.left + right"; // top bottom
}
"""


QUADS = """
    @Override
    protected void renderList(net.minecraft.client.gui.DrawContext frame, int ax, int ay, float f) {
        Tessellator painter = Tessellator.getInstance();
        BufferBuilder buf = painter.getBuffer();
        org.joml.Matrix4f transform = frame.getMatrices().peek().getPositionMatrix();
        if (ax != ay) {
            buf.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION);
            buf.vertex(transform, ax, ay, 0.0F).next();
            buf.vertex(transform, ax + 9, ay, 0.0F).next();
            buf.vertex(transform, ax + 9, ay + 2, 0.0F).next();
            buf.vertex(transform, ax, ay + 2, 0.0F).next();
            painter.draw();
        }
        buf.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
        buf.vertex(ax, ay, 0.0D).color(9, 8, 7, 0).next();
        buf.vertex(ax + 1, ay, 0.0D).color(9, 8, 7, 128).next();
        buf.vertex(ax + 1, ay + 2, 0.0D).color(9, 8, 7, 255).next();
        buf.vertex(ax, ay + 2, 0.0D).color(9, 8, 7, 0).next();
        painter.draw();
        buf.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_TEXTURE_COLOR);
        buf.vertex(this.left, ay, 0.0D).texture(this.left/32.0F, ay/32.0F).color(32, 32, 32, 255).next();
        buf.vertex(this.right, ay, 0.0D).texture(this.right/32.0F, ay/32.0F).color(32, 32, 32, 255).next();
        buf.vertex(this.right, ax, 0.0D).texture(this.right/32.0F, ax/32.0F).color(32, 32, 32, 255).next();
        buf.vertex(this.left, ax, 0.0D).texture(this.left/32.0F, ax/32.0F).color(32, 32, 32, 255).next();
        painter.draw();
    }
"""
DRAW = CASE.replace("package different;", "package different;\nimport net.minecraft.client.render.*;")
DRAW = DRAW.replace("    int ignored()", QUADS + "    int ignored()")


def check(work, profile, pin, source):
    docs = json_object(checked_bytes(profile, pin, source, MAX_PROFILE), "test profile")["inputs"]

    def files(role):
        rows = docs[role]
        return [work/(v["sha256"]+".jar") for v in (rows if isinstance(rows, list) else [rows])]

    old, new = files("old_api")[0], files("new_api")[0]
    old_cp = Compiler.path([old, *files("access_libraries")])
    new_cp = Compiler.path([new, *files("libraries")])
    # Reuse the exact tools and validated API snapshots from the private pass.
    runner = object.__new__(Compiler)
    import os
    runner.bin = Path(os.environ["JAVA_HOME"]).resolve(strict=True) / "bin"
    runner.work = work
    runner.cp = Compiler.path([work / "tools", *files("tools")])
    root = work / "samples"
    java = "different/Pane.java"
    holder = root / java
    holder.parent.mkdir(parents=True)
    manifest = work / "cases"
    manifest.write_text(java+"\n", encoding="utf-8")

    def invoke(number, contents):
        holder.write_text(contents, encoding="utf-8")
        draft = work / f"probe-{number}"
        raw = runner.rule("ListProjection", root, manifest, old, new, old_cp, new_cp, draft)
        return json_object(raw.encode(), "cases"), (draft/java).read_text(encoding="utf-8")

    proof, text = invoke(0, CASE)
    require(not proof["targetErrors"], "adversarial client failed target binding")
    require("super(game, columns, stopY - startY, startY, pitch)" in text
            and "return top + super.getY() + super.getBottom() + super.getRight();" in text
            and 'new Identifier("not:game")' in text and "return right;" in text
            and '"this.left + right"; // top bottom' in text and text.count("super.mouseScrolled(") == 1
            and text.count("this.getScrollbarPositionX()") == 1, "changed unrelated or missing widget logic")
    cases = [
        ("return 4;", "return ++top;", "geometry write"),
        ("return 4;", "return (this.right) += 1;", "geometry write"),
        ("return 4;", "return height;", "legacy full height"),
        ("return 4;", "this.updateSize(100, 90, 20, 50); return 4;", "unprojected legacy"),
        ("int ignored()", "int getY()", "widget method collision"),
        ("int ignored()", "public int getWidth()", "nontrivial widget getter"),
        ("columns, page, startY, stopY, pitch);", "columns, ++page, startY, stopY, pitch);",
         "nontrivial list argument"),
        ("columns, page, startY, stopY, pitch);", "columns, page, /* retain */ startY, stopY, pitch);",
         "decorated constructor"),
        ("// top bottom", "// top \\u0062ottom", "unicode escapes unsupported"),
        ("int ignored()", "public int getScrollbarX()", "widget method collision"),
    ]
    for index, (before, after, expected) in enumerate(cases, 1):
        require(CASE.count(before) == 1, "invalid control")
        try:
            invoke(index, CASE.replace(before, after))
        except Refused as error:
            require(expected in str(error), f"wrong refusal {index}: {error}")
            continue
        raise AssertionError(f"accepted negative control {index}")
    index = len(cases)+1
    proof, text = invoke(index, DRAW)
    require(not proof["targetErrors"] and "BufferBuilder buf;" in text and ".getBuffer()" not in text
            and text.count("buf = painter.begin(VertexFormat.DrawMode.QUADS, VertexFormats.") == 3
            and text.count("net.minecraft.client.render.BufferRenderer.drawWithGlobalProgram(buf.end());") == 3
            and ".next()" not in text and text.count(".vertex(") == 12 and text.count(".texture(") == 4
            and text.count(".color(") == 8 and text.count("0.0F)") == 12
            and "buf.vertex(super.getX(), ax, 0.0F).texture(super.getX()/32.0F, ax/32.0F)" in text,
            "broken local quad transaction")
    rules = [site["rule"] for site in proof["sites"]]
    for layout in ("POSITION", "POSITION_COLOR", "POSITION_TEXTURE_COLOR"):
        require(rules.count("quad.begin."+layout) == rules.count("quad.draw."+layout) == 1
                and rules.count("quad.finish."+layout) == 4, "missing batch witness")
    held = DRAW.replace("    int ignored()", """    public void consume(BufferBuilder b, Tessellator t) {}
    int ignored()""").replace("        if (ax != ay)", "        this.consume(buf, painter);\n        if (ax != ay)")
    index += 1
    proof, text = invoke(index, held)
    require(proof["targetErrors"] and not any(r["rule"].startswith("quad.") for r in proof["sites"])
            and "this.consume(buf, painter)" in text and text.count(".next()") == 12
            and any("escapes through a callback" in str(r) for r in proof["review"]), "partial callback rewrite")
    mutations = [
        ("VertexFormats.POSITION);", "VertexFormats.POSITION_TEXTURE);", "unreviewed vertex layout"),
        ("transform = frame.getMatrices().peek().getPositionMatrix()", "transform = new org.joml.Matrix4f()",
         "non-native matrix source"),
        ("if (ax != ay)", "Tessellator.getInstance().getBuffer(); if (ax != ay)", "unaccounted singleton access"),
        ("org.joml.Matrix4f transform =", "frame = null; org.joml.Matrix4f transform =", "reassigned drawing context"),
        ("if (ax != ay)", "transform.identity(); if (ax != ay)", "matrix escapes"),
        ("if (ax != ay)", "Runnable r = () -> buf.end(); if (ax != ay)", "builder or tessellator escapes"),
        ("if (ax != ay)", "class Later { void run() { painter.draw(); } } if (ax != ay)",
         "builder or tessellator escapes"),
        ("transform, ax, ay, 0.0F", "transform, ax++, ay, 0.0F", "matrix vertex"),
        ("buf.vertex(transform, ax, ay, 0.0F).next();", "", "not a complete set of quads"),
        ("buf.vertex(transform, ax, ay, 0.0F).next();", "if (ay > 5) return;", "statement splits a batch"),
        ("color(9, 8, 7, 128)", "color(9, 8, 7, 256)", "RGBA expected"),
        ("buf.vertex(ax, ay, 0.0D)", "buf.vertex(ax, ay, 0.25D)", "integer XY and zero depth"),
        ("buf.vertex(ax, ay, 0.0D)", "buf.vertex(ax, ay, 0.0D) /* important */", "not an ordinary vertex"),
        ("buf.vertex(ax, ay, 0.0D)", "painter.getBuffer().vertex(ax, ay, 0.0D)", "unaccounted singleton access"),
        ("texture(this.right/32.0F, ax/32.0F)", "texture(next(), ax/32.0F)", "UV expected"),
    ]
    for index, (before, after, expected) in enumerate(mutations, index+1):
        require(DRAW.count(before) == 1, "invalid batch control")
        sample = DRAW.replace(before, after).replace("    int ignored()", "    float next() { return 0; }\n    int ignored()")
        try:
            invoke(index, sample)
        except Refused as error:
            require(expected in str(error), f"wrong batch refusal {index}: {error}")
            continue
        raise AssertionError(f"accepted unsafe quad mutation {index}")
    return {"positive": 2, "held": 1, "negative": len(cases) + len(mutations)}


def main():
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    cli.add_argument("--src", type=Path, required=True)
    cli.add_argument("--lock", type=Path, required=True)
    cli.add_argument("--profile", type=Path, required=True)
    cli.add_argument("--trusted-profile-sha256", required=True)
    args = cli.parse_args()
    with TemporaryDirectory(prefix="fabric-list-controls-") as tmp:
        folder = Path(tmp).resolve()
        original = scan(args.src)
        staged, report = stage(args.src, args.lock, args.profile, args.trusted_profile_sha256, folder)
        require(report["intermediate_tree_sha256"] == tree_digest(staged)
                and report["status"] == "INTERMEDIATE_ONLY" and report["handoff"] == "NOT_ADMITTED"
                and report["artifact_build"] == report["linux_candidate"] == report["linux_headless"] == "NOT_RUN",
                "promotion or draft mismatch")
        controls = check(folder, args.profile, args.trusted_profile_sha256, args.src.resolve())
        require(original == scan(args.src), "source was modified")
        sys.stdout.buffer.write(render_json({"checks": controls, "report": report}))


if __name__ == "__main__":
    main()
