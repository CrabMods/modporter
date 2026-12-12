"""Real SDK binding controls for the private, opt-in Yarn UI projection.

No project code, build plugins, annotation processors or game classes are executed.
"""
import argparse
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fabric.qualified_h1 import Compiler, MAX_PROFILE, checked_bytes
from fabric.route import Refused, digest, json_object, render_json, require, scan, tree_digest
from fabric.yarn_ui import EXTRA, JAVA_ROOT, stage, support
from fabric_port import write_tree


def quad(left, top, right, bottom):
    return "\n".join(f"            buffer.vertex({x}, {y}, 0.0D).color(1, 2, 3, 255).next();"
                     for x, y in ((left, top), (left, bottom), (right, bottom), (right, top)))


PANE = """package another;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.client.gui.widget.EntryListWidget;
import net.minecraft.client.render.*;
import net.minecraft.util.Identifier;
abstract class Chip extends net.minecraft.client.gui.widget.ButtonWidget {
    Chip(net.minecraft.text.Text text, PressAction press) {
        super(0, 0, 20, 20, text, press, DEFAULT_NARRATION_SUPPLIER);
    }
    @Override public void render(DrawContext c, int x, int y, float f) {
        super.render(c, x, y, f);
        paint(c);
    }
    abstract void paint(DrawContext c);
}
abstract class Area extends EntryListWidget<Area.Line> {
    abstract static class Line extends EntryListWidget.Entry<Line> {}
    public Area(MinecraftClient c, int columns, int page, int start, int stop, int pitch) {
        super(c, columns, page, start, stop, pitch);
    }
    @Override
    protected int getScrollbarPositionX() { return left + width - 6; }
    @Override
    public void appendNarrations(NarrationMessageBuilder writer) { describe(writer); }
    abstract void describe(NarrationMessageBuilder writer);
    @Override
    public void render(DrawContext c, int x, int y, float delta) {
        Tessellator owner = Tessellator.getInstance();
        BufferBuilder buffer = owner.getBuffer();
        buffer.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
@CALLER@
        owner.draw();
        this.stripe(buffer, owner);
    }
    public void stripe(BufferBuilder buffer, Tessellator owner) {
        int a = this.getScrollbarPositionX();
        int b = a + 4;
        int count = this.getMaxScroll();
        if (count > 0) {
            int base = 7;
            buffer.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
@QUADS@
            owner.draw();
        }
    }
    private static final Identifier IMAGE = new Identifier("realms", "textures/gui/realms/trial_icon.png");
    static void marker(DrawContext context, boolean flip) {
        int row = 0;
        if (flip) row = 8;
        context.drawTexture(IMAGE, 3, 4, 0f, row, 8, 8, 8, 16);
    }
}
""".replace("@CALLER@", quad("x", "y", "x + 1", "y + 1")).replace(
    "@QUADS@", "\n".join(quad("a", str(n), "b", "base + " + str(n)) for n in range(3)))


def check(work, profile, trusted, source):
    doc = json_object(checked_bytes(profile, trusted, source, MAX_PROFILE), "SDK")["inputs"]

    def files(role):
        rows = doc[role]
        return [work/(v["sha256"]+".jar") for v in (rows if isinstance(rows, list) else [rows])]

    old, new = files("old_api")[0], files("new_api")[0]
    overlay = work / "access"
    before = Compiler.path([old, *files("access_libraries")])
    after = Compiler.path([overlay, new, *files("libraries"), work / (EXTRA+".jar")])
    runner = object.__new__(Compiler)
    runner.bin = Path(os.environ["JAVA_HOME"]).resolve(strict=True) / "bin"
    runner.work = work
    runner.cp = Compiler.path([work / "tools", *files("tools")])
    root, path = work / "control", JAVA_ROOT + "another/Area.java"
    java = root / path
    java.parent.mkdir(parents=True)
    paths = work / "paths"
    paths.write_text(path+"\n")
    mixins, helpers = "another.mix", "another.support"
    additions = support({}, mixins, helpers)
    corpus, names = work / "candidate", work / "list"
    write_tree(corpus, additions)
    names.write_text("".join(n + "\n" for n in sorted(additions)))

    def invoke(n, code):
        java.write_text(code, encoding="utf-8")
        out = work / f"result-{n}"
        proof = runner.rule("WidgetProjection", root, paths, old, new, before, after, out,
                            overlay, corpus, names, mixins, helpers)
        return json_object(proof.encode(), "control"), (out / path).read_text(encoding="utf-8")

    result, rendered = invoke(0, PANE)
    require(result["bindings"]["targetErrors"] == []
            and result["features"] == ["custom-list", "trial"]
            and result["support"] == ["PorterAllocatorAccess", "PorterBuilderAccess", "PorterDraw",
                                      "PorterGuard", "PorterTessellatorAccess"], "wide or incomplete helper set")
    guard = "another.support.PorterGuard.requireEnded(buffer, owner);"
    require(rendered.count(guard) == 1 and rendered.index("if (count > 0)") < rendered.index(guard)
            < rendered.index("int base") and rendered.count("buffer = owner.begin(") == 2
            and "this.stripe(buffer, owner);" in rendered and "public void stripe(" in rendered
            and "appendClickableNarrations" in rendered and "another.support.PorterDraw.trial(" in rendered,
            "lost conditional, public method, UV or narration binding")
    cases = [
        ("if (count > 0)", "if (count >= 0)", "positive-scroll guard"),
        ("this.stripe(buffer, owner);", "if (x > 0) { this.stripe(buffer, owner); }", "missing terminal draw"),
        ("this.stripe(buffer, owner);", "this.stripe(buffer, owner); this.stripe(buffer, owner);", "ambiguous escaped"),
        ("public void stripe(", "private void stripe(", "unreviewed callback"),
        ("int base = 7;", "int base = 7; String s = buffer.toString();", "escaped or split scrollbar"),
        ("int row = 0;", "int row = 4;", "trial icon"),
        ("if (flip) row = 8;", "if (flip) row += 8;", "compound UV assignment"),
        ("if (flip) row = 8;", "if (flip) row = 16;", "icon writes"),
        ("0f, row, 8, 8, 8, 16", "0f, row, 8, 8, 8, 8", "trial icon"),
        ("0f, row, 8, 8, 8, 16", "8f, row, 8, 8, 8, 16", "texture origin"),
    ]
    for i, (needle, change, message) in enumerate(cases, 1):
        require(PANE.count(needle) == 1, "invalid mutation control")
        try:
            invoke(i, PANE.replace(needle, change))
        except Refused as bad:
            require(message in str(bad), f"unrelated failure for mutation {i}: {bad}")
            continue
        raise AssertionError(f"accepted mutation {i}")
    return {"positive": 1, "negative": len(cases)}


def main():
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    cli.add_argument("--src", type=Path, required=True)
    cli.add_argument("--lock", type=Path, required=True)
    cli.add_argument("--profile", type=Path, required=True)
    cli.add_argument("--trusted-profile-sha256", required=True)
    cli.add_argument("--intent", type=Path, required=True)
    cli.add_argument("--trusted-intent-sha256", required=True)
    args = cli.parse_args()
    with TemporaryDirectory(prefix="fabric-ui-controls-") as tmp:
        work = Path(tmp).resolve()
        original = scan(args.src)
        staged, report = stage(args.src, args.lock, args.profile, args.trusted_profile_sha256, work,
                               args.intent, args.trusted_intent_sha256)
        intent = json_object(report["review_document_utf8"].encode(), "intent")
        require(report["intermediate_tree_sha256"] == tree_digest(staged)
                and report["status"] == "INTERMEDIATE_ONLY" and report["handoff"] == "NOT_ADMITTED"
                and report["artifact_build"] == report["linux_candidate"] == report["linux_headless"] == "NOT_RUN"
                and original.keys() <= staged.keys()
                and {k: digest(v.contents) for k, v in staged.items() if v != original.get(k)}
                == {r["path"]: r["after"] for r in intent["changes"]}, "promotion or draft mismatch")
        controls = check(work, args.profile, args.trusted_profile_sha256, args.src.resolve())
        require(original == scan(args.src), "source was modified")
        sys.stdout.buffer.write(render_json({"checks": controls, "report": report}))


if __name__ == "__main__":
    main()
