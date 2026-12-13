"""Builder and parser unit tests only: synthetic inputs, not a game log or native acceptance."""
import hashlib
import io
from pathlib import Path
import sys
import tempfile
import unittest
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import forge43_item_build as builder
import forge43_item_probe as gate


class ObserverBuildTest(unittest.TestCase):
    def test_sdk_profiles_are_exact_and_not_owner_supplied(self):
        self.assertEqual({
            "original": "aae677760e3fcce6ea730299b9846f0dbf8301d981c8bbe87f4680d5e159fa4d",
            "fg6-43.5-1ce7a1cb": "1ce7a1cbd0e6ec314fb38b11d009a794d252ed65949d4295e7adc66af52a4884",
        }, builder.SDK_PROFILES)
        self.assertEqual(builder.SDK, builder.SDK_PROFILES["original"])
        for profile in ("", "auto", builder.SDK, builder.SDK_PROFILES["fg6-43.5-1ce7a1cb"]):
            with self.subTest(profile=profile), self.assertRaisesRegex(ValueError, "Unknown Forge"):
                builder.classpath(None, profile)

    def test_owner_hashes_do_not_authorize_another_sdk(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            lock = root / "sdk.tsv"
            lines = []
            for i in range(101):
                entry = root / (str(i) + ".jar")
                payload = f"unit only {i}".encode()
                entry.write_bytes(payload)
                lines.append(f"{hashlib.sha256(payload).hexdigest()}\t{entry.name}\n")
            lock.write_bytes("".join(lines).encode())
            with self.assertRaisesRegex(ValueError, "Wrong Forge"):
                builder.classpath(lock)
            for profile in builder.SDK_PROFILES:
                with self.subTest(profile=profile), self.assertRaisesRegex(ValueError, "Wrong Forge"):
                    builder.classpath(lock, profile)
            entry.write_bytes(b"changed")
            for profile in builder.SDK_PROFILES:
                with self.subTest(profile=profile), self.assertRaisesRegex(ValueError, "SDK changed"):
                    builder.classpath(lock, profile)


class InputLines:
    def __init__(self, lines):
        self.lines = lines

    def open(self, **_options):
        return io.StringIO("".join(f"UNIT ONLY [Item43] {line}\n" for line in self.lines))


class ItemProtocolTest(unittest.TestCase):
    def setUp(self):
        nonce = "ab" * 16
        self.bound = dict(nonce=nonce, sha256="a"*64, observer="b"*64, planSha256="c"*64, manual=False, modules="d"*64, installed="e"*64)
        self.who = who = str(uuid.UUID(int=1))
        self.plan = {"expectations": {"test:tool": {"placed": 2, "charge": 2},
                                     "test:other": {"placed": 0, "charge": 0}}}
        self.coverage = {"player": who, "observations": {}}
        self.lines = [f'START {nonce} {self.bound["sha256"]} {who} queued 7 147 -8 '
                      f'{self.bound["planSha256"]} {self.bound["observer"]} {self.bound["modules"]} {self.bound["installed"]}']
        tick = 14
        for index, key in enumerate(self.plan["expectations"]):
            drop = str(uuid.UUID(int=2+index))
            self.coverage["observations"]["ITEM/" + key] = {"uuid": drop, "serverTicks": 10}
            self.lines += [f"ISSUE {nonce} {key} DROP MISS - 0/0/0",
                           f"INPUT {nonce} {key} DROP queued", f"GROUND {nonce} {key} {drop} {index+10} 10 8"]
            for action, callback in gate.CALLBACK.items():
                hit = action.split("_")[1].replace("AIR", "MISS")
                victim = "-" if hit != "ENTITY" else str(uuid.UUID(int=tick))
                old = "0/3/0" if action == "USE_BLOCK" else "0/0/0"
                state = "2/1/2" if index == 0 and action == "USE_BLOCK" else old
                prefix = f"{nonce} {key} {action}"
                self.lines.extend([f"ISSUE {prefix} {hit} {victim} {old}",
                                   f"INPUT {prefix} queued",
                                   f"SERVER {prefix} {callback} {old} {state} {tick} {tick+5} {who} {victim}",
                                   f"CLIENT {prefix} {callback} {state} {tick+5} {who}"])
                tick += 6
        self.lines.append(f'END {nonce} {who} 2')

    def parse(self, lines):
        return gate.actions(InputLines(lines), self.bound, self.plan, self.coverage)

    def test_shape_and_every_omitted_or_repeated_step(self):
        self.assertEqual(len(self.lines), len(self.parse(self.lines)))
        for i in range(len(self.lines)):
            for replacement in [[], [self.lines[i], self.lines[i]]]:
                with self.subTest(i=i, size=len(replacement)), self.assertRaises(ValueError):
                    self.parse(self.lines[:i] + replacement + self.lines[i+1:])

    def test_reject_foreign_or_stale_state(self):
        def changed(pred, old, new):
            result = list(self.lines)
            i = next(i for i, line in enumerate(result) if pred(line))
            result[i] = result[i].replace(old, new)
            self.assertNotEqual(result[i], self.lines[i])
            return result
        for lines in [
            changed(lambda s: s.startswith("START"), "queued", "manual"),
            changed(lambda s: s.startswith("INPUT"), "queued", "keyboard"),
            changed(lambda s: s.startswith("GROUND"), " 10 8", " 9 8"),
            changed(lambda s: s.startswith("ISSUE") and "ATTACK_BLOCK" in s, " BLOCK ", " MISS "),
            changed(lambda s: s.startswith("CLIENT") and "USE_BLOCK" in s, "2/1/2", "0/3/0"),
            changed(lambda s: s.startswith("SERVER") and "USE_BLOCK" in s, "2/1/2", "2/3/2"),
            changed(lambda s: s.startswith("SERVER") and "USE_ENTITY" in s, "EntityInteract", "RightClickItem"),
            changed(lambda s: s.startswith("SERVER") and "USE_AIR" in s, self.who, str(uuid.UUID(int=200))),
            changed(lambda s: s.startswith("END"), " 2", " 1"),
        ]:
            with self.subTest(lines=lines[-1]), self.assertRaises(ValueError):
                self.parse(lines)

    def test_manual_control_must_bind_every_physical_key_or_mouse_input(self):
        self.bound["manual"] = True
        with self.assertRaises(ValueError):
            self.parse(self.lines)
        rows = [s.replace("queued", "manual" if s.startswith("START ") else
                          ("keyboard" if " DROP " in s else "mouse")) for s in self.lines]
        self.assertEqual(len(rows), len(self.parse(rows)))
        for i, line in enumerate(rows):
            if line.startswith("INPUT "):
                with self.subTest(i=i), self.assertRaises(ValueError):
                    self.parse([*rows[:i], self.lines[i], *rows[i+1:]])

    def test_no_native_trace_is_not_success(self):
        with self.assertRaises(ValueError):
            self.parse([])


if __name__ == "__main__":
    unittest.main()
