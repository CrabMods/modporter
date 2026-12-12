"""Optional integration test with a caller's exact source profile, approvals and real CLI.

No dispatch, AP, Gradle, archive promotion or game launch. Exercise both the
embedded producer and pinned Java scanner. Do not infer Linux acceptance.
"""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
from fabric.route import scan, tree_digest, render_json
from fabric.yarn_h1 import stage, approval_map, TOOLTIP, FOOD, DEBUG, ATLAS


def check(value, error):
    if not value:
        raise RuntimeError(error)



def adversarial(folder, work, profile, pin, positions):
    """Different package and names; ambiguous project behavior must not turn into a match."""
    from fabric.qualified_h1 import Compiler
    supplied = json.loads(profile.read_bytes())["inputs"]

    def inputs(role):
        items = supplied[role]
        return [folder / (f["sha256"] + ".jar") for f in (items if isinstance(items, list) else [items])]

    old = inputs("old_api")[0]
    new = inputs("new_api")[0]
    code = Compiler.path([folder / "tools", *inputs("tools")])
    old_cp = Compiler.path([old, *inputs("access_libraries")])
    new_cp = Compiler.path([new, *inputs("libraries")])
    base = work / "contrast"
    base.mkdir()
    holder = base / "j/demo/Library.java"
    holder.parent.mkdir(parents=True)
    local = holder.parent / "Unrelated.java"
    local.write_text('''package demo;
final class Unrelated {
    record Identifier(String name) {}
    final Identifier r = new Identifier("sample:local");
}
''', encoding="utf-8")
    units = work / "pairs"
    units.write_text("j/demo/Library.java\nj/demo/Unrelated.java\n", encoding="utf-8")
    empty = work / "clients"
    empty.write_bytes(b"")

    def scanner(tag, new_api=new, failure=None):
        dest = work / tag
        home = Path(os.environ["JAVA_HOME"]).resolve(strict=True) / "bin"
        cmd = [str(home / ("java.exe" if os.name == "nt" else "java")),
               "-XX:ActiveProcessorCount=2", "-Xmx640m", "-cp", code, "YarnPass",
               str(base), str(units), str(old), str(new_api), old_cp, new_cp, str(dest), str(empty), pin]
        env = {"PATH": str(home), "LANG": "C.UTF-8"}
        if "SystemRoot" in os.environ:
            env["SystemRoot"] = os.environ["SystemRoot"]
        process = subprocess.run(cmd, cwd=folder, capture_output=True, text=True, env=env, timeout=60)
        if failure:
            check(process.returncode != 0 and failure in process.stderr, failure + ": " + process.stderr)
        else:
            check(process.returncode == 0, process.stderr)
            return json.loads(process.stdout), dest

    holder.write_text('''package demo;
import net.minecraft.util.Identifier;
public final class Library {
    static final String literal = "new Identifier";
    // new Identifier("sample:untouched")
    static final Identifier a = new Identifier("sample:block/copper");
    static final Identifier b = new net.minecraft.util.Identifier("material", "items/alloy");
    static final Identifier c = Identifier.of("ns", "items/alloy");
    static Identifier d(String s) { return new Identifier(s); }
    static Identifier e() { return new Identifier("Invalid!"); }
    static Identifier f() { return new /*keep*/ Identifier("sample:silver"); }
    static Identifier g() { return Identifier.of("sample!", "test"); }
}
''', encoding="utf-8")
    result, written = scanner("generic")
    check(len(result["sites"]) == 3 and len(result["held"]) == 4, "wrong number of matches")
    check((written / local.relative_to(base)).read_bytes() == local.read_bytes(), "changed unrelated class")
    want = holder.read_text().replace('new Identifier("sample:block/copper")',
                                      'Identifier.of("sample:block/copper")')
    want = want.replace("new net.minecraft.util.Identifier(", "net.minecraft.util.Identifier.of(")
    want = want.replace('Identifier.of("ns",', 'Identifier.tryParse("ns",')
    check((written / holder.relative_to(base)).read_text() == want, "unexpected rewrite")
    holder.write_text('''package demo;
import net.minecraft.util.Identifier;
public final class Library {
    static final class Other { Identifier of(String value) { return null; } }
    static final Other Identifier = new Other();
    static final Identifier a = new Identifier("sample:block/copper");
}
''', encoding="utf-8")
    scanner("shadow", failure="target binding failed")

    # A syntactically sound API that no longer tests the exact hide component
    # cannot establish the accepted control flow. Do not modify original inputs.
    from zipfile import ZipFile
    altered = work / "changed.jar"
    with ZipFile(new) as original, ZipFile(altered, "x") as changed:
        for n in ("util/Identifier", "item/tooltip/TooltipData", "item/tooltip/TooltipType",
                  "client/gui/tooltip/TooltipComponent", "text/PlainTextContent", "text/Text", "item/ItemStack"):
            name = "net/minecraft/" + n + ".class"
            data = original.read(name)
            if n == "item/ItemStack":
                check(b"HIDE_TOOLTIP" in data, "missing real control")
                data = data.replace(b"HIDE_TOOLTIP", b"HIDE_TOOLTIX")
            changed.writestr(name, data)
    scanner("altered", new_api=altered, failure="unreviewed game body")

    if (folder / "hud-1.20.1.jar").exists():
        # Never choose by project ID or caller spellings. Exercise a small,
        # independently attributed, mixed exact + palette subset on the real
        # old and new APIs. A changed extent or escape must hold the whole set.
        from fabric.yarn_h1 import RULES, TEMPLATE
        sample = '''package demo;
import net.minecraft.util.Identifier;
import net.minecraft.client.gui.DrawContext;
public final class Library {
    private static final Identifier A = new Identifier("minecraft:textures/gui/icons.png");
    private static final Identifier B = new Identifier("demo", "textures/gui/icons.png");
    static void icon(DrawContext out, int x, int y, boolean high) {
        int u = 16;
        if (high) u += 9;
        out.drawTexture(A, x, y, u, 27, 9, 9);
        out.drawTexture(B, x, y, u, 27, 9, 9);
    }
}
'''
        owners = work / "hud-controls"
        owners.write_text("demo\ndemo.mix\nother_mod\nbadc0de12345\nj\nj\n", encoding="utf-8")
        compiler = Compiler.__new__(Compiler)
        compiler.bin = Path(os.environ["JAVA_HOME"]).resolve(strict=True) / "bin"
        compiler.cp, compiler.work = code, folder

        def project(tag, src, reason=None, api=new):
            holder.write_text(src, encoding="utf-8")
            result, draft = scanner("hud-" + tag)
            check(len(result["atlasCandidates"]) == 1, tag + ": ambiguous constructor")
            target = work / ("project-" + tag)
            args = ("AtlasPass", base, draft, target, units, units, old, api, old_cp, new_cp, pin, owners,
                    folder / "hud-1.20.1.jar", folder / "hud-1.21.1.jar", RULES / TEMPLATE)
            impact = json.loads(compiler.rule(*args))
            check(not target.exists(), "dry HUD approval created an output")
            if reason is not None:
                check(reason in impact.get("held", ""), tag + " did not hold: " + str(impact))
                return
            doc = json.loads(impact["intent"])
            check(doc["rule"] == ATLAS and doc["field"] == "demo.Library#A" and len(doc["sites"]) == 1
                  and doc["variants"] == 1 and [(r["u"], r["v"], r["changedPixels"]) for r in doc["cells"]]
                  == [(16, 27, 0), (25, 27, 21)], "incorrect finite HUD scope")
            review = work / "small-hud.intent"
            review.write_bytes(impact["intent"].encode())
            approved = json.loads(compiler.rule(*args, review, sha256(review.read_bytes()).hexdigest()))
            check(approved == impact and not approved["targetErrors"], "incorrect target HUD graph")
            edited = (target / holder.relative_to(base)).read_text(encoding="utf-8")
            helper = approved["helper"]
            check(edited.count(helper + ".draw(out, A, x, y, u, 27, 9, 9);") == 1 and
                  edited.count("out.drawTexture(B, x, y, u, 27, 9, 9);") == 1, "unrelated texture edit")

        project("fresh", sample)
        project("unknown", sample.replace("u += 9", "u += x"), "dynamic coordinate")
        project("partial", sample.replace("u, 27, 9, 9", "u, 27, 8, 9"), "non-cell draw extent")
        project("alias", sample.replace("int u =", "Identifier extra=A; int u ="), "not a standalone draw")
        project("unmapped", sample.replace("u += 9", "u += 1"), "unqualified food U")
        project("postfix", sample.replace("u += 9", "(u)++"), "unknown coordinate write")
        project("parens", sample.replace("u += 9", "(u) = x"), "unknown coordinate write")
        project("secondary-loop", sample.replace("if (high)", "while (high)"), "loop-carried")
        project("incomplete-api", sample, "missing verified GUI owner", api=altered)

    # A different package, channel, and naming scheme backed by the exact
    # game + Fabric declarations, not source stubs or a fixture dispatch.
    source = '''package demo;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.packet.s2c.play.CustomPayloadS2CPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
public class Library {
    public static final Identifier KEY = new Identifier("demo","level");
    private static CustomPayloadS2CPacket pack(Identifier topic,float level) {
        PacketByteBuf out = new PacketByteBuf(Unpooled.buffer());
        out.writeFloat(level);
        return new CustomPayloadS2CPacket(topic,out);
    }
    public static void update(ServerPlayerEntity p, float level) {
        p.networkHandler.sendPacket(pack(KEY,level));
    }
}
'''
    receiver = '''package demo;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
final class Unrelated {
    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(Library.KEY, (mc, network, buf, responder) -> {
            float sampled = buf.readFloat();
            mc.execute(() -> {
                mc.player.getHungerManager().setSaturationLevel(sampled);
            });
        });
    }
}
'''
    initializer = '''package demo;
public class Start implements net.fabricmc.api.ClientModInitializer {
    @Override public void onInitializeClient() { Unrelated.register(); }
}
'''
    start = holder.parent / "Start.java"
    start.write_text(initializer, encoding="utf-8")
    units.write_text(units.read_text() + "j/demo/Start.java\n", encoding="utf-8")
    holder.write_text(source, encoding="utf-8")
    local.write_text(receiver, encoding="utf-8")
    previous = scanner("first-network")[1]

    def network(tag, expected=None):
        from fabric.qualified_h1 import Compiler
        compiler = Compiler.__new__(Compiler)
        compiler.bin = Path(os.environ["JAVA_HOME"]).resolve(strict=True) / "bin"
        compiler.cp, compiler.work = code, folder
        dest = work / tag
        result = json.loads(compiler.rule("PayloadPass", base, previous, dest, units,
                                          old, new, old_cp, new_cp, "demo.Start"))
        if expected:
            check(expected in result.get("held", ""), str(result))
            check(not list(dest.rglob("*.java")), "partial family written")
        else:
            check("held" not in result and not result["targetErrors"], str(result))
            check([p["id"] for p in result["channels"]] == ["demo:level"], "wrong packet identity")
            check(result["handlers"][0]["setter"].endswith("#setSaturationLevel(float)"), "wrong setter")
            src = (dest / "j/demo/Library.java").read_text(encoding="utf-8")
            listener = (dest / "j/demo/Unrelated.java").read_text(encoding="utf-8")
            main = (dest / result["mainPath"]).read_text(encoding="utf-8")
            check("sendPacket(pack(new " in src and "canSend" not in src, "changed send conditions")
            check("mc.player.getHungerManager().setSaturationLevel(sampled);" in listener
                  and ".execute(" not in listener and ".client();" in listener,
                  "duplicated schedule or changed callback")
            check("new Id<>(demo.Library.KEY)" in main and "PayloadTypeRegistry.playS2C().register" in main
                  and "net.minecraft.client." not in main, "incorrect common handler")

    network("independent-wire")
    start.write_text(initializer.replace("Unrelated.register();", "if (test()) Unrelated.register();")
                     .replace("@Override", "boolean test() {return true;} @Override"), encoding="utf-8")
    network("conditional", "directly from client initializer")
    start.write_text(initializer, encoding="utf-8")
    local.write_text(receiver.replace("buf.readFloat()", "buf.readInt()"), encoding="utf-8")
    network("changed-wire", "single scheduled float receiver")
    local.write_text(receiver.replace("mc.execute", "buf.readInt(); mc.execute"), encoding="utf-8")
    network("extra-read", "single scheduled float receiver")
    local.write_text(receiver, encoding="utf-8")
    holder.write_text(source.replace("public class Library {", "public class Library { static { ping(); }"
                                     " private static void ping() {}"), encoding="utf-8")
    network("side-effect", "class initializer")
    holder.write_text(source.replace("pack(KEY,level)", "pack(KEY,level + 1)"), encoding="utf-8")
    network("computed", "effectful argument")
    holder.write_text(source.replace("public static void update(",
                                     "static final Object EXTRA = pack(KEY,0); public static void update("),
                      encoding="utf-8")
    network("extra-call", "unmatched factory")

    if not positions:
        return
    # A fresh class, field names, package and callback. The external renderer is
    # read from the sealed profile, not from a sample-specific production rule.
    proof = positions[0]
    owner, method = proof["owner"], proof["method"]
    import re
    check(re.fullmatch(r"[a-zA-Z0-9_.$]+", owner) and re.fullmatch(r"[a-zA-Z_$][a-zA-Z0-9_$]*", method),
          "invalid witness")
    units.write_text("j/demo/Library.java\nj/demo/Unrelated.java\n", encoding="utf-8")
    local.write_text('''package demo;
abstract class Mark implements net.minecraft.text.StringVisitable { Detail row; }
abstract class Detail implements net.minecraft.client.item.TooltipData,
        net.minecraft.client.gui.tooltip.TooltipComponent {}
''', encoding="utf-8")
    fresh = '''package demo;
import java.util.List;
import com.mojang.datafixers.util.Either;
import net.minecraft.client.item.TooltipData;
import net.minecraft.text.StringVisitable;
import org.spongepowered.asm.mixin.injection.*;
@org.spongepowered.asm.mixin.Mixin(RENDERER.class)
public class Library {
    @Inject(at = @At("HEAD"), method = "ENTRY", require = 0)
    private void adjust(net.minecraft.client.gui.DrawContext ctx,
             List<Either<StringVisitable, TooltipData>> rows, int px, int py,
             net.minecraft.client.font.TextRenderer f, net.minecraft.item.ItemStack it,
             org.spongepowered.asm.mixin.injection.callback.CallbackInfo flow) {
        for (int k=0; k<rows.size(); ++k) {
            var pair=rows.get(k);
            var part=pair.left();
            if (part.isEmpty()) continue;
            var tag=part.get();
            if (tag instanceof Mark) {
                var payload=((Mark)tag).row;
                rows.set(k,Either.right(payload));
            }
        }
    }
}
'''.replace("RENDERER", owner).replace("ENTRY", method)
    anchor = holder.relative_to(base)
    flag = "?demo.Library\n"
    for name, config, value in (
            ("unregistered", "", fresh),
            ("side-effect", flag, fresh.replace("var pair=", "System.out.print(k); var pair=")),
            ("other-index", flag, fresh.replace("rows.set(k,", "rows.set(0,")),
            ("wrong-at", flag, fresh.replace('"HEAD"', '"TAIL"')),
            ("positive", flag, fresh)):
        holder.write_text(value, encoding="utf-8")
        empty.write_text(config, encoding="utf-8")
        result, dest = scanner("positioned-" + name)
        output = (dest / anchor).read_text(encoding="utf-8")
        if name == "positive":
            check(len(result["positioners"]) == 1 and not result["held"] and not result["targetErrors"]
                  and output.count("rows.set(k,Either.right(payload));") == 2
                  and output.count("require = 0") == 2 and "modporter$positioned$adjust(" in output,
                  "missing independently attributed overload")
        else:
            check(not result["positioners"] and any("positioned tooltip:" in s["reason"] for s in result["held"])
                  and output.count("@Inject(") == 1 and "modporter$positioned" not in output,
                  name + " changed callback scope")
    # Change individual ASM dataflow facts, without touching the private inputs.
    home = Path(os.environ["JAVA_HOME"]).resolve(strict=True) / "bin"
    controls = work / "positioned-controls"
    controls.mkdir()
    subprocess.run([str(home / "javac"), "-proc:none", "-cp", code,
                    "-d", str(controls), str(SCRIPTS / "fabric_tests/PositionedControls.java")],
                   check=True, timeout=25, cwd=folder)
    verified = subprocess.run([str(home / "java"), "-XX:ActiveProcessorCount=2", "-Xmx384m",
                               "-cp", code + os.pathsep + str(controls), "PositionedControls",
                               str(old), str(new), owner, method, proof["dispatch"]],
                              check=True, timeout=45, text=True, capture_output=True, cwd=folder)
    check(verified.stdout.count("held ") == 7 and "positioned-controls-ok" in verified.stdout,
          "missing negative control")


def native():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classpath", required=True)
    for k in ("src", "lock", "profile", "intent"):
        parser.add_argument("--" + k, type=Path, required=True)
    for k in ("profile", "intent"):
        parser.add_argument("--trusted-" + k + "-sha256", required=True)
    args = parser.parse_args()
    check(all(Path(p).is_absolute() and Path(p).is_file() for p in args.classpath.split(os.pathsep)),
          "use explicit CLI JARs")
    check(all(p == p.resolve(strict=True) for p in (args.src, args.lock, args.profile, args.intent)),
          "use canonical input paths")
    before = tree_digest(scan(args.src))
    proof = args.intent.read_bytes()
    check(sha256(proof).hexdigest() == args.trusted_intent_sha256, "intent changed")
    with TemporaryDirectory() as temp:
        work = Path(temp).resolve()
        out = work / "forbidden-output"
        cmd = ["java", "-XX:ActiveProcessorCount=2", "-Xmx384m", "-cp", args.classpath,
               "com.modporter.cli.MainKt", "port", "--experimental", "--src", str(args.src),
               "--from", "fabric@1.20.1", "--to", "fabric@1.21.1", "--fabric-sdk-lock", str(args.lock),
               "--fabric-h1-profile", str(args.profile), "--trusted-fabric-h1-profile-sha256",
               args.trusted_profile_sha256]
        approval = ["--fabric-h1-intent", str(args.intent), "--trusted-fabric-h1-intent-sha256",
                    args.trusted_intent_sha256]

        def invoke(options, failure=None):
            proc = subprocess.run(cmd + options, cwd=work, capture_output=True, text=True, timeout=480)
            check(not out.exists(), "partial output escaped")
            if failure:
                check(proc.returncode != 0 and failure in proc.stderr, failure + ": " + proc.stderr)
            else:
                check(proc.returncode == 0, proc.stderr)
                return json.loads(proc.stdout)

        invoke(approval + ["--out", str(out)], "not a completed source port")
        dry = invoke(["--dry-run"])
        basis = json.loads(proof)["basis_sha256"]
        supplied = approval_map(proof, basis)
        check(dry["status"] == "REVIEW_REQUIRED" and dry["applied_intent_sha256"] is None
              and TOOLTIP in supplied and all(not s["applied"] for s in dry["review"])
              and {s["rule"]: s["review_document_utf8"].encode() for s in dry["review"]} == supplied,
              "not the exact reviewed rule sites")
        changed = work / "wrong-intent.json"
        record = json.loads(supplied[TOOLTIP])
        record["skip_only"] = "list.isEmpty()"
        changed.write_text(json.dumps(record) + "\n", encoding="utf-8")
        bad = ["--dry-run", approval[0], str(changed), approval[2], sha256(changed.read_bytes()).hexdigest()]
        invoke(bad, "stale or ambiguous tooltip impact")
        if len(supplied) > 1:
            # Re-hashing an edited, correctly serialized secondary approval
            # must not authorize a wider change. Test each policy in isolation.
            for rule, diagnostic in ((FOOD, "stale or ambiguous food impact"),
                                     (DEBUG, "stale or ambiguous debug impact"),
                                     (ATLAS, "stale or ambiguous HUD atlas impact")):
                if rule in supplied:
                    copied = json.loads(supplied[rule])
                    copied["unreviewed"] = True
                    changed.write_bytes(render_json(copied))
                    bad[-1] = sha256(changed.read_bytes()).hexdigest()
                    invoke(bad, diagnostic)
            changed.write_bytes(supplied[TOOLTIP])
            bad[-1] = sha256(changed.read_bytes()).hexdigest()
            subset = invoke(bad)
            check(subset["status"] == "REVIEW_REQUIRED"
                  and [row["rule"] for row in subset["review"] if row["applied"]] == [TOOLTIP],
                  "one approval leaked to other rules")
            for role in ("food", "debug", "hud_atlas"):
                check(subset[role]["status"] in {"NOT_APPLICABLE", "HELD", "REVIEW_REQUIRED"},
                      "scope not held")
        applied = invoke(["--dry-run", *approval])
        folder = work / "standalone"
        folder.mkdir()
        staged, external = stage(args.src, args.lock, args.profile, args.trusted_profile_sha256, folder,
                                 args.intent, args.trusted_intent_sha256)
        check(external == applied, "embedded and standalone passes differ")
        check(applied["status"] == "INTERMEDIATE_ONLY" and applied["handoff"] == "NOT_ADMITTED"
              and all(applied[k] == "NOT_RUN" for k in ("artifact_build", "linux_candidate", "linux_headless")),
              "draft promoted")
        check(applied["applied_intent_sha256"] == args.trusted_intent_sha256
              and tree_digest(staged) == applied["intermediate_tree_sha256"]
              and tree_digest(scan(args.src)) == before == applied["source_tree_sha256"],
              "unexpected staged output or modified input")
        edited = record["site"]["path"]
        check(staged[edited].contents != scan(args.src)[edited].contents, "no matching approved edit")
        report = {k: applied[k] for k in ("source_tree_sha256", "intermediate_tree_sha256", "rules_sha256",
                                         "applied_intent_sha256", "source_java_files", "handoff")}
        report.update({k: len(applied[k]) for k in ("bindings", "changes", "held_sites",
                                                    "target_javac_errors_without_processors")})

        if "gradle_projection" in applied:
            gradle = applied["gradle_projection"]
            check(gradle["status"] == "DECLARATIONS_PROJECTED" and gradle["archive"] == "NOT_BUILT"
                  and gradle["task_graph"] == "NOT_VERIFIED" and gradle["actual_variants"] == "NOT_RESOLVED",
                  "source projection promoted")
            from fabric.route import BUILD, PROPERTIES, WRAPPER, properties
            original = scan(args.src)
            check({row["path"] for row in applied["changes"]} >= {BUILD, WRAPPER, PROPERTIES}
                  and properties(staged)["minecraft_version"] == "1.21.1"
                  and gradle["dependency_roles"] == dry["gradle_projection"]["dependency_roles"],
                  "unwitnessed or authorization-dependent Gradle edit")
            for name, entry in original.items():
                if name.endswith(("pack.mcmeta", "gradle-wrapper.jar", "settings.gradle")):
                    check(entry == staged[name], "unexpected build or pack metadata mutation")
            report["build_edits"] = [BUILD, PROPERTIES, WRAPPER]
            report["mod_dependency_roles"] = len(gradle["dependency_roles"])
            report["gradle_graph"] = gradle["task_graph"]

        wire = applied["play_s2c"]
        if wire["status"] == "ATTRIBUTED":
            meta = wire["resource"]
            prior = json.loads(scan(args.src)[meta].contents)
            updated = json.loads(staged[meta].contents)
            expected = prior["entrypoints"] | {"main": [wire["mainClass"]]}
            if ATLAS in supplied:
                expected["client"] = expected["client"] + [applied["hud_atlas"]["helper"]]
            check(updated == prior | {"entrypoints": expected}, "unrelated metadata changed")
            check(wire["mainPath"] not in scan(args.src), "overwrote existing source")
            check(len(wire["channels"]) == len(wire["handlers"]) > 0, "unpaired channel")
            check({c["field"] for c in wire["channels"]} == {h["field"] for h in wire["handlers"]},
                  "unexpected handler field")
            report["play_s2c_channels"] = len(wire["channels"])
            report["play_s2c_sites"] = len(wire["sites"])
        if FOOD in supplied:
            scope = json.loads(supplied[FOOD])
            check(applied["food"]["status"] == "ATTRIBUTED" and scope["sites"] == applied["food"]["sites"],
                  "unmatched food review")
            report["food_sites"] = len(scope["sites"])
        if DEBUG in supplied:
            debug = applied["debug"]
            scope = json.loads(supplied[DEBUG])
            config = debug["resource"]
            prior = json.loads(scan(args.src)[config].contents)
            expected = prior["client"] + [debug["mixin"].rsplit(".", 1)[1]]
            if ATLAS in supplied and applied["hud_atlas"]["config"] == config:
                expected.append(applied["hud_atlas"]["mixin"].rsplit(".", 1)[1])
            check(debug["status"] == "ATTRIBUTED" and json.loads(staged[config].contents)
                  == prior | {"client": expected}, "wrong Mixin list")
            check(scan(args.src)[scope["source_hook"]["path"]] == staged[scope["source_hook"]["path"]]
                  and b"shouldShowDebugHud()" not in staged[scope["source_read"]["path"]].contents,
                  "changed existing callback or conflated F3 with layer visibility")
            report["debug_accessor"] = debug["mixin"]
        if ATLAS in supplied:
            gui = applied["hud_atlas"]
            scope = json.loads(supplied[ATLAS])
            check(gui["status"] == "ATTRIBUTED" and scope["sites"] == gui["sites"]
                  and gui["helper"] == scope["client_entrypoint"]
                  and gui["mixin"] + "#" + gui["getter"] + "()" == scope["client_accessor"],
                  "unmatched HUD review")
            check(gui["resource"] not in scan(args.src) and json.loads(staged[gui["resource"]].contents)
                  == {"sources": [{"type": scope["gui_source"]}]}, "unexpected atlas declaration")
            expected = {q["u"] + 256*q["v"] for q in scope["cells"]}
            check(expected == {key for site in gui["sites"] for key in site["cells"]},
                  "incomplete or extra HUD coverage")
            accessor = gui["mixin"].rsplit(".", 1)[1]
            check(json.loads(staged[gui["config"]].contents)["client"][-1] == accessor,
                  "missing mandatory client accessor")
            report["hud_sites"], report["hud_cells"] = len(gui["sites"]), len(expected)
            report["hud_variants"] = scope["variants"]
        positions = applied["positioned_tooltips"]
        for row in positions:
            sites = [s for s in applied["bindings"] if s["path"] == row["path"]
                     and s["rule"].startswith("yarn.tooltip-positioner-split.")]
            check(len(sites) == 2 and {s["rule"].rsplit(".", 1)[-1] for s in sites} == {"default", "explicit"}
                  and len({s["after"] for s in sites}) == 2, "partial or overlapping overload projection")
        report["positioned_pairs"] = len(positions)
        adversarial(folder, work, args.profile, args.trusted_profile_sha256, positions)
        print(json.dumps(report, indent=2, sort_keys=True))


if __name__ == "__main__":
    native()
