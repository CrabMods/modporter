"""Rebuild the compile-only stable-39 nested-name view. Not a runtime or distributable SDK."""
from argparse import ArgumentParser
from hashlib import sha256
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_STORED

SDK = 'c1f251be000c014ac05e18c0ca6cf1382281171186ffd76907844aa4197eb53c'
MAPPING = 'e2ddd3a7bb65618ad0de1d8fc0334527e5c346180300d94bfc7d3727b1976b42'
OWNER = 'net/minecraft/util/math/RayTraceResult'
BLOBS = (
    ('', '1a139764959175523c55f973603b33bf89e5d38c41f0b78235179d54c2fafa31'),
    ('$Type', 'b18835a859cee63cd914b4146b8442f54cddf540e8e31ad90123b45e7ac0596e'),
)
RESULT = '8eb4db4fb770399279234195fb91b2c6b3bbc6f21e8b8feb9127910671faa053'


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def nested_view(data, digest):
    # The complete class is pinned. Do not search/replace 'a': other constants share it.
    require(sha256(data).hexdigest() == digest, "Not an admitted stable-39 class")
    pos, count, pool = 10, int.from_bytes(data[8:10], 'big'), [None]
    while len(pool) < count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            size = int.from_bytes(data[pos:pos+2], 'big')
            pos += 2
            entry = data[pos:pos+size]
        else:
            size = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4,
                    12: 4, 15: 3, 16: 2, 18: 4}[tag]
            entry = int.from_bytes(data[pos:pos+size], 'big')
        pool.append((tag, entry))
        if tag in (5, 6):
            pool.append(None)
        pos += size

    def utf8(index):
        tag, value = pool[index]
        require(tag == 1, "Expected UTF8")
        return value

    def binary(index):
        tag, name = pool[index]
        require(tag == 7, "Expected Class")
        return utf8(name).decode('ascii')

    # Both pinned classes end in exactly one 10-byte InnerClasses body.
    attr, length, size, nested, outer, name, flags = (
        int.from_bytes(data[b:e], 'big') for b, e in
        [(-16,-14), (-14,-10), (-10,-8), (-8,-6), (-6,-4), (-4,-2), (-2,None)])
    require(utf8(attr) == b'InnerClasses' and (length, size, flags) == (10, 1, 0x4019)
            and (binary(nested), binary(outer), utf8(name)) == (OWNER + '$Type', OWNER, b'a'),
            "Unexpected member topology")

    # Append one constant, redirect only inner_name_index. Every prior index and Code stays.
    view = (data[:8] + (count + 1).to_bytes(2, 'big') + data[10:pos] + b'\x01\x00\x04Type'
            + data[pos:-4] + count.to_bytes(2, 'big') + data[-2:])
    original = view[:8] + data[8:10] + view[10:pos] + view[pos+7:-4] + data[-4:-2] + view[-2:]
    require(original == data, "Non-metadata bytes changed")
    return view


def generate(sdk, mapping):
    binary, names = sdk.read_bytes(), mapping.read_bytes()
    require(sha256(binary).hexdigest() == SDK and sha256(names).hexdigest() == MAPPING,
            "Expected Forge 14.23.5.2860 stable-39 client export and MCP config 1.12.2-20200226.224830")
    with ZipFile(BytesIO(names)) as config:
        rows = config.read("config/joined.tsrg").decode("ascii").splitlines()
        require(rows.count('bhc ' + OWNER) == 1 and rows.count('bhc$a ' + OWNER + '$Type') == 1,
                "Unverified nested name")
    result = BytesIO()
    with ZipFile(BytesIO(binary)) as source, ZipFile(result, 'w', compression=ZIP_STORED) as target:
        for suffix, digest in BLOBS:
            path = OWNER + suffix + '.class'
            info = ZipInfo(path, (1980, 1, 1, 0, 0, 0))
            info.create_system, info.external_attr = 3, 0o100444 << 16
            target.writestr(info, nested_view(source.read(path), digest))
    return result.getvalue()


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('sdk', type=Path)
    parser.add_argument('mapping', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    data = generate(args.sdk, args.mapping)
    require(sha256(data).hexdigest() == RESULT, "Unexpected archive bytes")
    with args.output.open('xb') as sink:
        sink.write(data)
    print(RESULT, args.output)


if __name__ == '__main__':
    main()
