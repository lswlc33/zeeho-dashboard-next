#!/usr/bin/env python3
"""Isolated offline A-B-B-A APK comparison; stdout only, no host file IO."""
import argparse
import json
import re
import time
import subprocess
import sys
sys.stdout.reconfigure(encoding='utf-8')
p = argparse.ArgumentParser()
p.add_argument('--adb', required=True)
p.add_argument('--aapt', required=True, help='aapt verifies both APKs are the offline isolated package before install')
p.add_argument('--serial', default='127.0.0.1:16384')
p.add_argument('--baseline-apk', required=True)
p.add_argument('--optimized-apk', required=True)
p.add_argument('--rounds', type=int, default=3)
a = p.parse_args()
if not 1 <= a.rounds <= 10:
    p.error('rounds must be in 1..10')
package = 'io.github.lswlc33.zeehocoui.perfprobe'
for apk in dict.fromkeys([a.baseline_apk, a.optimized_apk]):
    checked = subprocess.run([a.aapt, 'dump', 'badging', apk], capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=30)
    if checked.returncode or ("package: name='" + package + "'") not in checked.stdout or "uses-permission: name='android.permission.INTERNET'" in checked.stdout:
        raise RuntimeError('Refusing APK: expected the verified offline perfprobe package')
def adb(*args):
    r = subprocess.run([a.adb, '-s', a.serial, *args], capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=45)
    if r.returncode:
        raise RuntimeError(str(args) + ': ' + r.stdout + r.stderr)
    return r.stdout
for block, apk in [('A1', a.baseline_apk), ('B1', a.optimized_apk), ('B2', a.optimized_apk), ('A2', a.baseline_apk)]:
    adb('shell', 'am', 'force-stop', package)
    installed = adb('install', '-r', apk)
    if 'Success' not in installed:
        raise RuntimeError('Install did not confirm Success: ' + installed)
    print(json.dumps({'kind':'ab_block', 'block':block, 'build':'baseline' if block.startswith('A') else 'optimized', 'install':'Success'}, ensure_ascii=False), flush=True)
    adb('shell', 'am', 'start', '-W', '-n', package + '/io.github.lswlc33.zeehowebnext.CouiMainActivity')
    time.sleep(2)
    def probe():
        checked = subprocess.run([sys.executable, 'test/coui-performance-capture.py', '--adb', a.adb, '--serial', a.serial, '--package', package, '--mode', 'ui'], capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=35)
        if checked.returncode:
            raise RuntimeError('UI preflight failed: ' + checked.stderr)
        return json.loads(checked.stdout)['ui']
    nodes = probe()
    welcome = next((node for node in nodes if node['text'] == '进入应用'), None)
    if welcome:
        bounds = list(map(int, re.findall(r'\d+', welcome['bounds'])))
        if len(bounds) != 4:
            raise RuntimeError('Invalid isolated welcome bounds')
        adb('shell', 'input', 'tap', str((bounds[0]+bounds[2])//2), str((bounds[1]+bounds[3])//2))
        time.sleep(1)
        nodes = probe()
    if not any(node['text'] == '爱车' for node in nodes):
        raise RuntimeError('Isolated home not ready before timing')
    print(json.dumps({'kind':'ab_preflight', 'block':block, 'homeReady':True, 'welcomeAccepted':bool(welcome)}), flush=True)
    r = subprocess.run([sys.executable, 'test/coui-performance-capture.py', '--adb', a.adb, '--serial', a.serial, '--package', package, '--mode', 'suite', '--rounds', str(a.rounds)], capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=150)
    for line in r.stdout.splitlines():
        if line.strip():
            record = json.loads(line)
            record['abBlock'] = block
            print(json.dumps(record, ensure_ascii=False), flush=True)
    if r.returncode:
        raise RuntimeError('Capture failed in ' + block + ': ' + r.stderr)
print(json.dumps({'kind':'ab_complete', 'blocks':4, 'roundsPerBlock':a.rounds}), flush=True)
