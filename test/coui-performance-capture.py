#!/usr/bin/env python3
"""Offline MuMu performance capture; emits JSON and never reads/writes host files.

Only .perfprobe / .perfprobe.debug packages may be controlled. Raw gfxinfo
rows retain Android's column names. Trace capture is a separate explicit step.
"""
import argparse
import json
import re
import subprocess
import sys
import time
sys.stdout.reconfigure(encoding='utf-8')
import xml.etree.ElementTree as ET

P = argparse.ArgumentParser()
P.add_argument('--adb', required=True)
P.add_argument('--serial', default='127.0.0.1:16384')
P.add_argument('--package', choices=['io.github.lswlc33.zeehocoui.perfprobe', 'io.github.lswlc33.zeehocoui.perfprobe.debug'], default='io.github.lswlc33.zeehocoui.perfprobe')
P.add_argument('--mode', choices=['suite', 'groups', 'ui', 'trace-entry', 'trace-read'], default='suite')
P.add_argument('--rounds', type=int, default=5)
P.add_argument('--trace-pid', type=int, help='PID recorded during trace-entry; required after the app process changes')
a = P.parse_args()
if not 1 <= a.rounds <= 10:
    P.error('rounds must be in 1..10')
component = a.package + '/io.github.lswlc33.zeehowebnext.CouiMainActivity'

def adb(*args, timeout=30, allow=()):
    r = subprocess.run([a.adb, '-s', a.serial, *map(str, args)], capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=timeout)
    if r.returncode != 0 and r.returncode not in allow:
        raise RuntimeError(str(args) + ': exit=' + str(r.returncode) + ': ' + r.stderr + r.stdout)
    return r.stdout

def sh(*args, **kw):
    return adb('shell', *args, **kw)

def tap(x, y):
    sh('input', 'tap', x, y)

def ui():
    # MuMu Android 15 uiautomator exits 139 after successfully writing its XML.
    sh('uiautomator', 'dump', '--compressed', '/sdcard/coui-perf-ui.xml', timeout=20, allow=(139,))
    raw = adb('exec-out', 'cat', '/sdcard/coui-perf-ui.xml')
    tree = ET.fromstring(raw)
    packages = {n.get('package') for n in tree.iter('node') if n.get('package')}
    if a.package not in packages:
        raise RuntimeError('Isolated application is not foreground: ' + str(packages))
    return [{'text': n.get('text'), 'desc': n.get('content-desc'), 'bounds': n.get('bounds'), 'clickable': n.get('clickable'), 'enabled': n.get('enabled')} for n in tree.iter('node') if n.get('text') or n.get('content-desc')]

def require_home(nodes):
    if any(n['text'] == '进入应用' for n in nodes) or not any(n['text'] == '爱车' for n in nodes):
        raise RuntimeError('Home not ready: accept the isolated package welcome before capturing')

def display():
    raw = sh('dumpsys', 'display')
    return [x.strip() for x in raw.splitlines() if 'mActiveSfDisplayMode=' in x][:1]

def frame_stats(raw):
    blocks = raw.split('---PROFILEDATA---')
    rows = []
    for i in range(1, len(blocks), 2):
        lines = [x.strip() for x in blocks[i].splitlines() if x.strip()]
        if not lines:
            continue
        header = lines[0].rstrip(',').split(',')
        for line in lines[1:]:
            vals = line.rstrip(',').split(',')
            if len(vals) == len(header) and all(v.lstrip('-').isdigit() for v in vals):
                rows.append(dict(zip(header, map(int, vals))))
    return rows

def emit(name, raw, **extra):
    rows = frame_stats(raw)
    columns = ['Flags', 'IntendedVsync', 'Vsync', 'HandleInputStart', 'AnimationStart', 'PerformTraversalsStart', 'DrawStart', 'FrameDeadline', 'SyncQueued', 'SyncStart', 'IssueDrawCommandsStart', 'FrameCompleted', 'DequeueBufferDuration', 'QueueBufferDuration', 'GpuCompleted']
    summary = [x.strip() for x in raw.split('Pipeline=')[0].splitlines() if x.strip() and 'HISTOGRAM:' not in x]
    obj = {'scenario': name, 'package': a.package, 'hostTime': time.strftime('%Y-%m-%dT%H:%M:%S%z'), 'gfxSummary': summary, 'frameColumns': columns, 'frameRows': [[row.get(k, 0) for k in columns] for row in rows], **extra}
    print(json.dumps(obj, ensure_ascii=False), flush=True)

def launch():
    sh('am', 'force-stop', a.package)
    # Reset after stopping the old process so cold-launch framestats cannot inherit it.
    sh('dumpsys', 'gfxinfo', a.package, 'reset')
    return sh('am', 'start', '-W', '-n', component)

def measure(name, action, settle=1.3):
    sh('dumpsys', 'gfxinfo', a.package, 'reset')
    t = time.monotonic()
    action()
    time.sleep(settle)
    raw = sh('dumpsys', 'gfxinfo', a.package, 'framestats')
    emit(name, raw, hostElapsedMs=round((time.monotonic()-t)*1000, 2), display=display())

if a.mode == 'trace-read':
    raw = adb('exec-out', 'cat', '/sdcard/coui-perf-first-settings.atrace', timeout=25)
    # Print only bounded source data; analysis and durable storage are performed via OPS.
    print(json.dumps({'traceChars': len(raw), 'traceHead': raw.splitlines()[:12]}, ensure_ascii=False), flush=True)
    pid = str(a.trace_pid) if a.trace_pid else sh('pidof', a.package).strip().split()[0]
    stack = []
    spans = []
    events = 0
    for line in raw.splitlines():
        if 'tracing_mark_write:' not in line or not re.search(r'-' + pid + r'\s', line):
            continue
        before, payload = line.split('tracing_mark_write:', 1)
        stamp = re.search(r'(\d+\.\d+):\s*$', before)
        if not stamp:
            continue
        now = float(stamp.group(1))
        parts = payload.strip().split('|', 2)
        events += 1
        if parts[0] == 'B' and len(parts) == 3:
            stack.append((parts[2], now))
        elif parts[0] == 'E' and stack:
            name, start = stack.pop()
            spans.append({'name': name, 'startSeconds': start, 'durationMs': round((now-start)*1000, 4)})
    totals = {}
    for row in spans:
        item = totals.setdefault(row['name'], {'name': row['name'], 'count': 0, 'inclusiveTotalMs': 0, 'maxMs': 0})
        item['count'] += 1
        item['inclusiveTotalMs'] += row['durationMs']
        item['maxMs'] = max(item['maxMs'], row['durationMs'])
    print(json.dumps({'tracePid': pid, 'mainEvents': events, 'incompleteStack': len(stack), 'longestMainSpans': sorted(spans, key=lambda x: -x['durationMs'])[:50], 'aggregatedMainSpans': sorted(totals.values(), key=lambda x: -x['inclusiveTotalMs'])[:40]}, ensure_ascii=False), flush=True)
elif a.mode == 'ui':
    print(json.dumps({'ui': ui(), 'display': display()}, ensure_ascii=False))
elif a.mode == 'trace-entry':
    launch()
    time.sleep(2.0)
    before = ui()
    require_home(before)
    print(json.dumps({'beforeTrace': before, 'tracePid': sh('pidof', a.package).strip(), 'display': display()}, ensure_ascii=False), flush=True)
    sh('atrace', '--async_start', '-b', '32768', '-a', a.package, 'gfx', 'input', 'view', 'wm', 'am', 'res', 'dalvik', 'sched', 'freq', 'idle', 'binder_driver')
    try:
        measure('traced_first_settings', lambda: tap(320, 1198), 1.8)
    finally:
        sh('atrace', '--async_stop', '-o', '/sdcard/coui-perf-first-settings.atrace')
    print(json.dumps({'afterTrace': ui()}, ensure_ascii=False))
elif a.mode == 'groups':
    launch()
    time.sleep(2.0)
    require_home(ui())
    tap(320, 1198)
    time.sleep(1.3)
    print(json.dumps({'beforeGroups': ui(), 'display': display()}, ensure_ascii=False), flush=True)
    for run in range(1, a.rounds+1):
        measure('expand_group_' + str(run), lambda: tap(320, 340), 1.5)
        if run == 1:
            print(json.dumps({'expandedGroupUI': ui()}, ensure_ascii=False), flush=True)
        measure('scroll_group_' + str(run), lambda: sh('input', 'swipe', 320, 1000, 320, 430, 450), 1.0)
        sh('input', 'swipe', 320, 420, 320, 1100, 450)
        time.sleep(1.0)
        measure('collapse_group_' + str(run), lambda: tap(320, 340), 1.5)
    print(json.dumps({'afterGroups': ui(), 'meminfo': sh('dumpsys', 'meminfo', a.package)}, ensure_ascii=False), flush=True)
else:
    print(json.dumps({'environment': {'package': a.package, 'serial': a.serial, 'display': display(), 'android': sh('getprop', 'ro.build.version.release').strip(), 'sdk': sh('getprop', 'ro.build.version.sdk').strip(), 'abi': sh('getprop', 'ro.product.cpu.abi').strip(), 'animations': {k: sh('settings', 'get', 'global', k).strip() for k in ['window_animation_scale', 'transition_animation_scale', 'animator_duration_scale']}}}, ensure_ascii=False), flush=True)
    for run in range(1, a.rounds+1):
        start = launch()
        time.sleep(2.0)
        emit('cold_launch_' + str(run), sh('dumpsys', 'gfxinfo', a.package, 'framestats'), launch=start, display=display())
        if run == 1:
            require_home(ui())
        measure('first_settings_' + str(run), lambda: tap(320, 1198))
        if run == 1:
            print(json.dumps({'settingsUI': ui()}, ensure_ascii=False), flush=True)
        measure('return_home_' + str(run), lambda: tap(200, 1198))
        measure('repeat_settings_' + str(run), lambda: tap(320, 1198))
    print(json.dumps({'finalUI': ui(), 'meminfo': sh('dumpsys', 'meminfo', a.package), 'pid': sh('pidof', a.package).strip()}, ensure_ascii=False), flush=True)
