"""Render the three independent test consumers, not a distributable runtime."""
from argparse import ArgumentParser
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OLD = "net.minecraftforge.fml.common.registry.LanguageRegistry.addName(b,value);"
BRIDGE = ('com.modporter.runtime.forge1122.labels.NativeLabels.addName('
          '"forge1122-native-language-labels/1", b, value);')
DIRECT = '''String key = b.getUnlocalizedName() + ".name";
        String text = key + "=" + value + "\\n";
        net.minecraft.util.text.translation.LanguageMap.inject(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));'''


def render(variant):
    old = variant == "old"
    source = (ROOT / "LoaderEntry.java.in").read_text(encoding="utf-8").rstrip()
    replacements = {
        "SERIALIZER": "IMetadataSerializer" if old else "MetadataSerializer",
        "ROCK_SLOT": "rock" if old else "ROCK",
        "ENV_CHECK": "" if old else 'if (FMLLaunchHandler.isDeobfuscatedEnvironment()) throw new AssertionError("named");',
        "OTHER_CODE": "de_DE" if old else "de_de",
        "LANG_CODE": "en_US" if old else "en_us",
        "TRANSLATOR": "net.minecraft.util.StatCollector" if old else "net.minecraft.util.text.translation.I18n",
        "PUT": {"old": OLD, "direct": DIRECT, "client": BRIDGE}[variant],
    }
    for key, value in replacements.items():
        if key not in source:
            raise ValueError(key)
        source = source.replace(key, value)
    return source.encode("utf-8")


if __name__ == "__main__":
    cli = ArgumentParser(description=__doc__)
    cli.add_argument("variant", choices=("old", "direct", "client"))
    cli.add_argument("output", type=Path)
    args = cli.parse_args()
    out = args.output
    out.mkdir(parents=True, exist_ok=False)
    (out / "LoaderEntry.java").write_bytes(render(args.variant))
    lang = out / "pack/assets/labels/lang"
    lang.mkdir(parents=True)
    (lang / ("en_US.lang" if args.variant == "old" else "en_us.lang")).write_bytes(
        b"tile.shared.name=pack wins\ntile.absent.name=only in pack\n")
    (lang / ("de_DE.lang" if args.variant == "old" else "de_de.lang")).write_bytes(
        b"tile.shared.name=lokal\n")
