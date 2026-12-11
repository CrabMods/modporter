#!/usr/bin/env bash
set -euo pipefail
[ "$#" -eq 3 ] || { echo 'usage: bash build-runtime.sh JAVA8_JAVAC FORGE_36_2_42_UNIVERSAL OFFICIAL_1_16_5_SERVER' >&2; exit 64; }
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd -P)
javac=$(realpath -- "$1"); forge=$(realpath -- "$2"); server=$(realpath -- "$3")
printf '%s  %s\n' e30870c45e9b14e46cd38b4e1c2c0898d1079a4cb4a08046881fd946458c49b9 "$forge" \
  58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6 "$server" | sha256sum -c >&2
dest="$PWD/modporter_legacy1122_wire-1.0.0.jar"
[ ! -e "$dest" ] && [ ! -L "$dest" ] || exit 65
work=$(mktemp -d); trap 'rm -rf -- "$work"' EXIT
mkdir -p -- "$work/classes" "$work/metadata/META-INF"
cp -- "$here/src/main/resources/META-INF/mods.toml" "$work/metadata/META-INF/mods.toml"
printf 'Manifest-Version: 1.0\r\n\r\n' > "$work/metadata/META-INF/MANIFEST.MF"
source="$here/src/main/java/com/modporter/compat/forge1122/wire"
"$javac" -source 8 -target 8 -g:none -proc:none -encoding UTF-8 -cp "$forge:$server" -d "$work/classes" "$source/LegacyUtf8.java" "$source/WireCompatibilityMod.java"
python3 - "$work" <<'PY'
import pathlib,sys,zipfile
p=pathlib.Path(sys.argv[1])
with zipfile.ZipFile(p/"runtime.jar","x",compression=zipfile.ZIP_STORED) as z:
    for root in (p/"metadata",p/"classes"):
        for entry in sorted(root.rglob("*")):
            if entry.is_file():
                b=zipfile.ZipInfo(entry.relative_to(root).as_posix(),(1980,1,1,0,0,0))
                b.create_system=3
                b.external_attr=0o100644<<16
                b.compress_type=zipfile.ZIP_STORED
                z.writestr(b,entry.read_bytes())
PY
printf '%s  %s\n' 4cdd96e221bb6d499998808e70c5f52dbad394e47988b2a29b109642c8cdf1a5 "$work/runtime.jar" | sha256sum -c >&2
( set -C;cat -- "$work/runtime.jar" > "$dest" )
printf '%s\n' "$dest"
