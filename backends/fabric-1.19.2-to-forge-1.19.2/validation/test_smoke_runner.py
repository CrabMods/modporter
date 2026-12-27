"""Synthetic class files exercise the packaged smoke reader without a JVM."""

from io import BytesIO
import struct
import unittest
import zipfile

from smoke_runner import check_entrypoints


def u2(value):
    return struct.pack(">H", value)


def class_bytes(owner, role=None, mod_id="sample", side="CLIENT", bus="MOD", location="class", unrelated=False):
    pool = []

    def constant(data):
        pool.append(data)
        return u2(len(pool))

    def utf(text):
        data = text.encode()
        return constant(b"\x01" + u2(len(data)) + data)

    def enum(name, value):
        return b"e" + utf("Lnet/minecraftforge/" + name + ";") + utf(value)

    this = constant(b"\x07" + utf(owner))
    parent = constant(b"\x07" + utf("java/lang/Object"))
    fields = methods = attributes = u2(0)
    annotations = []
    if unrelated:
        nested = utf("Lnet/minecraftforge/fml/common/Mod;") + u2(1) + utf("value") + b"s" + utf(mod_id)
        annotations.append(
            utf("Lpkg/Info;") + u2(3)
            + utf("enabled") + b"Z" + constant(b"\x03" + struct.pack(">I", 1))
            + utf("type") + b"c" + utf("Ljava/lang/String;")
            + utf("nested") + b"[" + u2(1) + b"@" + nested
        )
    if role:
        if role == "mod":
            annotation = utf("Lnet/minecraftforge/fml/common/Mod;") + u2(1) + utf("value") + b"s" + utf(mod_id)
        else:
            annotation = (
                utf("Lnet/minecraftforge/fml/common/Mod$EventBusSubscriber;") + u2(3)
                + utf("bus") + enum("fml/common/Mod$EventBusSubscriber$Bus", bus)
                + utf("modid") + b"s" + utf(mod_id)
                + utf("value") + b"[" + u2(1) + enum("api/distmarker/Dist", side)
            )
        annotations.append(annotation)
    if annotations:
        body = u2(len(annotations)) + b"".join(annotations)
        name = "RuntimeInvisibleAnnotations" if location == "invisible" else "RuntimeVisibleAnnotations"
        attribute = utf(name) + struct.pack(">I", len(body)) + body
        if location in ("class", "invisible"):
            attributes = u2(1) + attribute
        elif location == "method":
            methods = u2(1) + u2(0x0101) + utf("example") + utf("()V") + u2(1) + attribute
        # For "pool" keep all strings as decoys without an annotation.
    return (struct.pack(">IHHH", 0xCAFEBABE, 0, 61, len(pool) + 1) + b"".join(pool)
            + u2(0x0021) + this + parent + u2(0) + fields + methods + attributes)


class PackagedEntrypointsTest(unittest.TestCase):
    def check(self, *, mod=None, client=None, descriptor="sample", original=None, truncate=False, extra=None):
        fabric = {"id": "sample", "entrypoints": {"main": ["pkg.Start"], "client": ["pkg.ui.Hooks"]}}
        jar = BytesIO()
        with zipfile.ZipFile(jar, "w") as built:
            built.writestr("pkg/Start.class", class_bytes("pkg/Start", original))
            built.writestr("pkg/StartForgeEntrypoint.class", class_bytes("pkg/StartForgeEntrypoint", "mod", **(mod or {})))
            hooks = class_bytes("pkg/ui/Hooks", "client", **(client or {}))
            built.writestr("pkg/ui/Hooks.class", hooks[:-1] if truncate else hooks)
            if extra is not None:
                built.writestr("pkg/Extra.class", extra)
        with zipfile.ZipFile(jar) as built:
            check_entrypoints(built, fabric, descriptor)

    def test_descriptor_matches_runtime_class_annotations(self):
        self.check()

    def test_only_the_generated_bridge_may_own_mod(self):
        for mod_id in ("sample", "other"):
            with self.subTest(mod_id=mod_id), self.assertRaisesRegex(ValueError, "@Mod owner pkg/Extra"):
                self.check(extra=class_bytes("pkg/Extra", "mod", mod_id, unrelated=True))
        with self.assertRaisesRegex(ValueError, "runtime-visible"):
            self.check(extra=class_bytes("pkg/Extra", "mod", location="invisible"))

    def test_unrelated_annotations_and_non_class_decoys_do_not_count(self):
        self.check(mod={"unrelated": True}, extra=class_bytes("pkg/Extra", unrelated=True))
        for location in ("pool", "method"):
            self.check(extra=class_bytes("pkg/Extra", "mod", location=location))

    def test_malformed_or_misnamed_extra_class_fails(self):
        with self.assertRaisesRegex(ValueError, "Truncated"):
            self.check(extra=class_bytes("pkg/Extra", unrelated=True)[:-1])
        with self.assertRaisesRegex(ValueError, "identity"):
            self.check(extra=class_bytes("pkg/Other"))

    def test_missing_or_misplaced_annotations_do_not_count(self):
        for role in ("mod", "client"):
            for location in ("pool", "method", "invisible"):
                with self.subTest(role=role, location=location), self.assertRaisesRegex(ValueError, "annotations"):
                    self.check(**{role: {"location": location}})

    def test_wrong_id_side_bus_or_extra_mod_fails(self):
        for options in ({"mod": {"mod_id": "unexpected"}}, {"client": {"mod_id": "unexpected"}},
                        {"client": {"side": "DEDICATED_SERVER"}}, {"client": {"bus": "FORGE"}},
                        {"descriptor": "unexpected"}, {"original": "mod"}):
            with self.subTest(options=options), self.assertRaises(ValueError):
                self.check(**options)

    def test_truncated_attribute_fails(self):
        with self.assertRaisesRegex(ValueError, "Truncated"):
            self.check(truncate=True)


if __name__ == "__main__":
    unittest.main()
