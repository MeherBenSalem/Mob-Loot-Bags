#!/usr/bin/env python3
"""Checks the optional mod support in a real game: a dev server and a QA client, with an accessory mod and a Loot Beams
mod downloaded from Modrinth. Used by .github/workflows/compat-check.yml; needs Xvfb on $DISPLAY.

  python3 tools/qa/compat.py --mc 26.3 --loader fabric --slots trinkets-updated --beams yet-another-loot-beams-mod

Checks: the Fortune Talisman may go into its slot, the slot exists, and wearing it changes `/lootbags odds`; the client
hands dropped bags to the Loot Beams mod. Then it photographs one bag of every kind at night, for a person to look at.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from client import PLAYER, Session  # noqa: E402
from rcon import wait_for  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
LOGS = Path(os.environ.get('QA_LOGS', '/tmp/mlb-qa'))
API = 'https://api.modrinth.com/v2'
FABRIC_API = 'P7dR8mSH'  # already in the dev runs
TALISMAN = 'mob_loot_bags:fortune_talisman'
BAGS = ['commonlootbag', 'uncommonlootbag', 'rarelootbag', 'epiclootbag', 'legendarylootbag', 'mythiclootbag',
        'cursed_lootbag', 'timed_loot_bag', 'locked_lootbags', 'summoning_lootbags']
FAILURES = []


def check(name, ok, detail=''):
    print(('PASS ' if ok else 'FAIL ') + name + (f'  [{detail[:400]}]' if detail else ''), flush=True)
    if not ok:
        FAILURES.append(name)


def get(path):
    request = urllib.request.Request(API + path, headers={'User-Agent': 'mod-compat-check'})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def resolve(project, mc, loader, found):
    """Newest version of `project` for this target, and its required dependencies, into found[project id]."""
    query = urllib.parse.urlencode({'loaders': json.dumps([loader]), 'game_versions': json.dumps([mc])})
    versions = get(f'/project/{project}/version?{query}')
    if not versions:
        sys.exit(f'{project} has no {loader} version for Minecraft {mc}')
    version = versions[0]
    if version['project_id'] in found:
        return
    found[version['project_id']] = version
    print(f"  {project}: {version['version_number']}", flush=True)
    for dependency in version['dependencies']:
        needed = dependency['project_id']
        if dependency['dependency_type'] == 'required' and needed and needed != FABRIC_API and needed not in found:
            resolve(needed, mc, loader, found)


def install(versions, run):
    mods = run / 'mods'
    mods.mkdir(parents=True, exist_ok=True)
    for version in versions.values():
        file = next((f for f in version['files'] if f['primary']), version['files'][0])
        request = urllib.request.Request(file['url'], headers={'User-Agent': 'mod-compat-check'})
        with urllib.request.urlopen(request, timeout=120) as response:
            (mods / file['filename']).write_bytes(response.read())


def start(kind, mc, loader, versions, run):
    """Fabric (which remaps them itself) and NeoForge read the mods from mods/; Forge takes them through Gradle."""
    env = dict(os.environ)
    if loader == 'forge':
        env['QA_GRADLE_ARGS'] = '-PqaMods=' + ','.join(f"{p}:{v['id']}" for p, v in versions.items())
    else:
        install(versions, run)
    subprocess.run([str(ROOT / 'tools/qa/devrun.sh'), f'start-{kind}', mc, loader], env=env, check=True)


def read(path):
    return path.read_text(errors='replace') if path.exists() else ''


def tail(name, lines=60):
    path = LOGS / name
    if path.exists():
        print(f'----- last lines of {name} -----')
        print('\n'.join(path.read_text(errors='replace').splitlines()[-lines:]), flush=True)


def wait_until(test, seconds):
    end = time.time() + seconds
    while time.time() < end:
        if test():
            return True
        time.sleep(3)
    return False


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--mc', required=True)
    ap.add_argument('--loader', required=True)
    ap.add_argument('--slots', required=True, help='Modrinth slug: curios, trinkets or trinkets-updated')
    ap.add_argument('--beams', required=True, help='Modrinth slug of a Loot Beams mod, plus any mod it needs but does not declare: a,b')
    args = ap.parse_args()
    LOGS.mkdir(parents=True, exist_ok=True)
    runs = ROOT / args.mc / args.loader / 'runs'
    server, client = runs / 'server', runs / 'client'
    server.mkdir(parents=True, exist_ok=True)
    client.mkdir(parents=True, exist_ok=True)

    print('Mods:', flush=True)
    slots, both = {}, {}
    resolve(args.slots, args.mc, args.loader, slots)
    both.update(slots)
    for project in args.beams.split(','):
        resolve(project, args.mc, args.loader, both)

    (server / 'eula.txt').write_text('eula=true\n')
    (server / 'server.properties').write_text(
        'enable-rcon=true\nrcon.password=qa\nrcon.port=25575\nonline-mode=false\nwhite-list=false\nlevel-type=minecraft\\:flat\n'
        'view-distance=5\nspawn-protection=0\ndifficulty=easy\nenforce-secure-profile=false\nmax-tick-time=-1\n')
    # Forge 47's dev server can't load the class it announces itself to the LAN with.
    (server / 'defaultconfigs').mkdir(exist_ok=True)
    (server / 'defaultconfigs/forge-server.toml').write_text('[server]\nadvertiseDedicatedServerToLan = false\n')
    # NeoForge stops at a warning screen when any mod has a notice (Curios on 26.x does), so the client would never join.
    (client / 'config').mkdir(exist_ok=True)
    (client / 'config/neoforge-client.toml').write_text(
        'showLoadWarnings = false\n[client]\nshowLoadWarnings = false\n')
    (client / 'options.txt').write_text(
        'onboardAccessibility:false\nskipMultiplayerWarning:true\njoinedFirstServer:true\ntutorialStep:none\n'
        'pauseOnLostFocus:false\nguiScale:2\nrenderDistance:5\nnarrator:0\nsoundCategory_master:0.0\nmaxFps:60\n')
    server_log, client_log = LOGS / f'{args.loader}-server.log', LOGS / f'{args.loader}-client.log'
    crashed = lambda log: 'BUILD FAILED' in read(log)

    start('server', args.mc, args.loader, slots, server)
    if not wait_until(lambda: crashed(server_log) or 'RCON running' in read(server_log), 900) or crashed(server_log):
        tail(f'{args.loader}-server.log', 150)
        sys.exit('The server did not start')
    rcon = wait_for(25575)
    start('client', args.mc, args.loader, both, client)
    if not wait_until(lambda: crashed(client_log) or PLAYER in rcon.command('list'), 900) or crashed(client_log):
        tail(f'{args.loader}-client.log', 200)
        sys.exit('The client did not join')
    s = Session(display=os.environ['DISPLAY'])
    c = s.cmd
    time.sleep(10)

    # A dark platform in the sky.
    for command in ('gamerule doMobSpawning false', 'gamerule spawn_mobs false', 'gamerule doDaylightCycle false', 'gamerule advance_time false', 'time set 18000', 'weather clear',
                    f'gamemode creative {PLAYER}', f'clear {PLAYER}', f'tp {PLAYER} 0.5 100 0.5'):
        c(command)
    time.sleep(3)
    c('fill -12 99 -4 12 99 14 minecraft:black_concrete', f'tp {PLAYER} 0.5 100 0.5')
    time.sleep(2)

    # The talisman's slot.
    c('scoreboard objectives add odds dummy')

    def odds():
        """The command's result is the drop chance in whole percent, whoever its text is sent to."""
        text = c(f'execute store result score zombie odds as {PLAYER} run lootbags odds minecraft:zombie')
        score = c('scoreboard players get zombie odds')
        number = re.search(r'has (-?\d+)', score)
        return int(number.group(1)) if number else f'{text} / {score}'

    if args.slots == 'curios':
        tag, equip = 'curios:charm', [f'curios replace charm 0 {PLAYER} with {TALISMAN}']
        unequip = f'curios replace charm 0 {PLAYER} with minecraft:air'
    elif args.slots == 'trinkets':
        tag, equip = 'trinkets:chest/necklace', [f'execute as {PLAYER} run trinkets set chest necklace 0 {TALISMAN}']
        unequip = f'execute as {PLAYER} run trinkets set chest necklace 0 minecraft:air'
    else:
        tag, equip = 'trinkets:chest/necklace', [f'trinkets {PLAYER} {ns}chest/necklace set 0 {TALISMAN}' for ns in ('', 'trinkets:')]
        unequip = f'trinkets {PLAYER} chest/necklace set 0 minecraft:air'
    before = odds()
    c(f'give {PLAYER} {TALISMAN}')
    carried = odds()
    out = c(f'clear {PLAYER} #{tag} 0')
    check(f'the talisman is in #{tag}', re.search(r'\b1\b', out) is not None, out)
    c(f'clear {PLAYER}')
    check('odds without it', odds() == before, str(before))
    for command in equip:
        out = c(command)
        time.sleep(2)
        worn = odds()
        if worn != before:
            break
    check('wearing it raises the odds like carrying it', isinstance(before, int) and worn == carried > before,
          f'without: {before}% | carried: {carried}% | worn: {worn}% | command: {out}')
    c(f'give {PLAYER} {TALISMAN}')
    check('worn and carried does not stack', odds() == carried, f'{odds()}%')
    c(f'clear {PLAYER}', unequip)
    time.sleep(1)
    check('taking it off ends it', odds() == before, f'{odds()}%')

    # The beams.
    text = read(client_log)
    line = re.search(r'.*(Loot Beams.*(found|not supported)).*', text)
    check('the client uses the Loot Beams mod', line is not None and 'found' in line.group(0), line.group(0) if line else 'nothing logged')
    count = 'Count:1b' if args.mc == '1.20.1' else 'count:1'
    for i, bag in enumerate(BAGS):
        c(f'summon minecraft:item {-9 + 2 * i}.0 100 9.5 {{Item:{{id:"mob_loot_bags:{bag}",{count}}},PickupDelay:32767,Age:-32768}}')
    s.tp(0.0, 100, -1.5, facing=(0.0, 101.0, 9.5))
    s.hud(False)
    time.sleep(20)
    # The software renderer is slow; give the beams time to fade in.
    shot = s.shot(LOGS / 'beams.png')
    # The game's own screenshot, where Xvfb shows a black window.
    s.key('F2')
    time.sleep(8)
    own = sorted((client / 'screenshots').glob('*.png'))
    if own:
        shot = own[-1]
    subprocess.run(['convert', str(shot), '-resize', '1280x', '-quality', '82', str(LOGS / 'beams.jpg')], check=True)
    text = read(client_log)
    check('no Mob Loot Bags warning on the client', 'Loot Beams is not supported' not in text)
    check('the client is still online', PLAYER in c('list'))
    errors = [l for l in text.splitlines() if 'moblootbags' in l and ('Exception' in l or 'at ' in l)]
    check('no Mob Loot Bags errors on the client', not errors, '\n'.join(errors[:5]))
    print('----- BEGIN beams.jpg -----')
    print(base64.encodebytes((LOGS / 'beams.jpg').read_bytes()).decode(), end='')
    print('----- END beams.jpg -----', flush=True)
    if FAILURES:
        tail(f'{args.loader}-server.log')
        tail(f'{args.loader}-client.log')
        sys.exit(f'{len(FAILURES)} check(s) failed: {FAILURES}')
    print('All compatibility checks passed')


if __name__ == '__main__':
    try:
        main()
    except OSError:
        # The server went away: its log says why.
        for log in sorted(LOGS.glob('*.log')):
            tail(log.name, 150)
        raise
