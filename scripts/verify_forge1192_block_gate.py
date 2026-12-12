"""Additional placement invariant checks. This does not replace either main world contract."""
import hashlib
import json
import math
from pathlib import Path
import re

import verify_dimension_gate as dimensions
import verify_world_content as content

require = content.require
SESSION = re.compile(r'\[ModPorterPlacement\] (SESSION|END|ABORT) (.+)$')


def strict_object(pairs):
    out = {}
    for key, val in pairs:
        require(key not in out, 'Duplicate JSON key in placement evidence: ' + key)
        out[key] = val
    return out


def binding(path, expected):
    start, end = None, None
    started = False
    closed = False
    for raw in path.read_text(encoding='utf-8-sig', errors='strict').splitlines():
        line = content.ANSI.sub('', raw).rstrip()
        if '[ModPorterPlacement]' in line:
            marker = SESSION.search(line)
            require(marker, 'Unknown or aborted placement marker')
            action, payload = marker.groups()
            if action == 'SESSION':
                require(start is None, 'Repeated client launch')
                start = json.loads(payload, object_pairs_hook=strict_object)
                require(start == expected, 'Launch nonce, runtime, observer, or candidate not bound')
            else:
                require(action == 'END' and closed and end is None and payload == expected['nonce'],
                        'Unpaired or unsuccessful observer exit')
                end = payload
        if '[ModPorterContent]' in line or '[ModPorterDimensions]' in line:
            require(start is not None and end is None, 'Unbound world gate')
            if '[ModPorterDimensions] PASS ' in line:
                require(started and not closed, 'Unordered dimension/readback markers')
                closed = True
            if '[ModPorterContent] BEGIN ' in line:
                require(not started, 'Repeated content gate')
                started = True
            if '[ModPorterContent] OK ' in line:
                json.loads(line.split('[ModPorterContent] OK ', 1)[1].split(' ', 1)[1],
                           object_pairs_hook=strict_object)
        if start is not None and end is None:
            require(not content.ERROR.search(line), 'Error while observing a placement')
    require(started and closed and end is not None, 'Incomplete integrated placement')


def vec3(position):
    return (isinstance(position,list) and len(position) == 3 and
            all(type(x) in (int,float) and math.isfinite(x) for x in position))


def intact(sample, field, expected):
    require(type(sample.get(field)) is int and sample[field] == expected,
            f'Unexpected {field}, expected {expected}')


def check_block(item, obs, player):
    client = obs.get('client')
    require(isinstance(client,dict) and client == obs.get('server') and client.get('block') == item ==
            obs.get('placed') and obs.get('clientLoaded') is True, 'No matching block on the two peers')
    state = client.get('state')
    base = 'Block{' + item + '}'
    require(isinstance(state,str) and state == obs.get('placedState') and
            (state == base or (state.startswith(base + '[') and state.endswith(']'))), 'State/event mismatch')
    tile = client.get('blockEntity')
    require(tile == '' or isinstance(tile, str) and content.ID.fullmatch(tile), 'Unidentified block entity')
    pos = client.get('position')
    require(vec3(pos) and all(type(x) is int for x in pos), 'Missing block position')
    support = [pos[0], pos[1]-1, pos[2]]
    hits = []
    for side in ('client','server'):
        click = obs.get(side+'Click')
        require(isinstance(click,dict) and click.get('player') == player and click.get('item') == item and
                click.get('support') == support and click.get('face') == 'UP', 'Unbound or wrong target')
        intact(click, 'count', 1)
        intact(obs, side+'Events', 1)
        intact(obs, side+'After', 0)
        ray = click.get('hit')
        require(vec3(ray) and abs(ray[1]-pos[1]) < 1e-4 and
                math.dist(ray,[pos[0]+0.5, pos[1], pos[2]+0.5]) < 0.1, 'Missing normal top ray')
        hits.append(ray)
    require(math.dist(*hits) < 1e-4, 'Client and server interacted at different points')
    intact(obs, 'placementEvents', 1)
    for name, minimum in [('serverTicks',10),('clientTicks',5),('clientStableTicks',5)]:
        require(type(obs.get(name)) is int and obs[name] >= minimum, 'Too short: '+name)
    require(obs['clientStableTicks'] <= obs['clientTicks'], 'Not enough ticks for stable readback')


def verify(console, latest, expected, source, candidate, manifest):
    """Require two separate logs, exact source inventory and fresh observer/instance binding."""
    candidate=Path(candidate)
    require(not candidate.is_symlink(), 'Candidate must be an installed regular file')
    with candidate.open('rb') as file:
        require(hashlib.file_digest(file,'sha256').hexdigest() == manifest['candidateSha256'],
                'Observed candidate does not match the manifest')
    require(expected.get('mode')=='client' and
            all(re.fullmatch('[0-9a-f]{64}',expected.get(k,'')) for k in ('observer','modules','installed')),
            'Missing client, observer, mod set, or JDK')
    paths = [Path(console), Path(latest)]
    require(not paths[0].samefile(paths[1]) and all(not p.is_symlink() for p in paths) and
            paths[0].read_bytes() != paths[1].read_bytes(), 'Duplicated log submitted for both channels')
    require(expected['target'] == manifest['targetModId'] and
            re.fullmatch('[0-9a-f]{32}',expected['nonce']) and expected['world'] == 'mp-'+expected['nonce'] and
            expected['loader'] == 'forge-43.5.0' and expected['sha256'] == manifest['candidateSha256'] and
            expected['observer'] == manifest['observerSha256'], 'Inconsistent trial binding')
    for path in paths:
        binding(path,expected)
    result = dimensions.verify(paths, [source,candidate], manifest=manifest, namespace=expected['target'])
    observations = result['worldContent']
    inventory = observations['inventory']
    require(inventory['BLOCK'] and not inventory['ITEM'] and not inventory['MOB'] and
            not result['runtime']['dimensions'], 'Not a block-only session')
    for item in inventory['BLOCK']:
        check_block(item, observations['observations']['BLOCK/'+item], observations['player'])
    return result
