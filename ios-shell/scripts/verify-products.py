#!/usr/bin/env python3
"""Inspect only real Xcode products; never synthesize metadata or binaries."""
import json
import plistlib
import subprocess
import sys
from pathlib import Path

app, products, settings_file, signing, sdk = map(str, sys.argv[1:])
require_sdk = {'iphoneos': 'IOS', 'iphonesimulator': 'IOSSIMULATOR'}[sdk]
app, products = Path(app), Path(products)
group = 'group.io.github.lswlc33.zeehocoui.ios'
keychain_suffix = 'io.github.lswlc33.zeehocoui.widgets'
legacy_private_keychain_suffix = 'io.github.lswlc33.zeehocoui.private'

def require(condition, message):
    if not condition:
        raise SystemExit('error: ' + message)

def run(*args):
    return subprocess.check_output(args, text=True).strip()

def plist(file):
    require(file.is_file(), 'Missing plist: ' + str(file))
    with file.open('rb') as stream:
        return plistlib.load(stream)

def extension_binary(bundle, expected_id):
    info = plist(bundle / 'Info.plist')
    require(info['CFBundleIdentifier'] == expected_id, 'Unexpected extension bundle identity')
    name = info['CFBundleExecutable']
    require(Path(name).name == name, 'Extension executable must be a bundle filename')
    executable = bundle / name
    require(executable.is_file() and executable.stat().st_size > 0, 'Missing extension executable: ' + str(executable))
    require('Mach-O' in run('/usr/bin/file', '-b', str(executable)), 'Expected a Mach-O extension executable')
    require(run('xcrun', 'lipo', '-archs', str(executable)) == 'arm64', 'Expected arm64 extension product')
    build_version = run('xcrun', 'vtool', '-show-build', str(executable))
    require(any(line.split() == ['platform', require_sdk] for line in build_version.splitlines()), 'Extension Mach-O platform does not match selected SDK')
    return info

def binary(bundle, expected_id):
    info = plist(bundle / 'Info.plist')
    require(info['CFBundleIdentifier'] == expected_id, 'Unexpected bundle identity')
    name = info['CFBundleExecutable']
    require(Path(name).name == name, 'Executable must be a bundle filename')
    executable = bundle / name
    require(executable.is_file() and executable.stat().st_size > 0, 'Missing real executable: ' + str(executable))
    require('Mach-O' in run('/usr/bin/file', '-b', str(executable)), 'Expected a Mach-O executable')
    require(run('xcrun', 'lipo', '-archs', str(executable)) == 'arm64', 'Expected arm64 product')
    build_version = run('xcrun', 'vtool', '-show-build', str(executable))
    require(any(line.split() == ['platform', require_sdk] for line in build_version.splitlines()), 'Mach-O platform does not match selected SDK')
    privacy = plist(bundle / 'PrivacyInfo.xcprivacy')
    require(privacy['NSPrivacyTracking'] is False, 'Tracking must remain disabled')
    require(any(item['NSPrivacyAccessedAPIType'] == 'NSPrivacyAccessedAPICategoryUserDefaults' and '1C8F.1' in item['NSPrivacyAccessedAPITypeReasons'] for item in privacy['NSPrivacyAccessedAPITypes']), 'Missing shared UserDefaults privacy reason')
    return info

settings = {item['target']: item['buildSettings'] for item in json.loads(Path(settings_file).read_text())}
for target, minimum, entitlements in [('ZeehoCouiApp', '15.0', 'Entitlements/App.entitlements'), ('ZeehoCouiWidgets', '15.4', 'Entitlements/Widgets.entitlements'), ('BroadcastUpload', '15.0', 'BroadcastUpload/BroadcastUpload.entitlements')]:
    value = settings[target]
    require(value['IPHONEOS_DEPLOYMENT_TARGET'] == minimum, 'Unexpected deployment target: ' + target)
    require(value['CODE_SIGN_ENTITLEMENTS'] == entitlements, 'Missing scoped signing entitlements: ' + target)
    require(value['CODE_SIGN_STYLE'] == 'Automatic', 'Expected local automatic signing configuration')
    require(value['ARCHS'] == 'arm64', 'Expected arm64 build settings')
    if signing == 'configured':
        require(bool(value.get('DEVELOPMENT_TEAM')), 'Configured signing requires a local development team')
        require(value.get('CODE_SIGNING_ALLOWED') == 'YES', 'Configured signing was disabled')
    else:
        require(value.get('CODE_SIGNING_ALLOWED') == 'NO', 'Unsigned build unexpectedly allowed signing')
require(settings['ZeehoCouiWidgets']['APPLICATION_EXTENSION_API_ONLY'] == 'YES', 'Extension safety must be enabled')
shared_settings = settings['ZeehoSystemShared']
require(shared_settings['MACH_O_TYPE'] == 'staticlib' and shared_settings['DEFINES_MODULE'] == 'YES', 'Shared module must be a static framework')
require(shared_settings['IPHONEOS_DEPLOYMENT_TARGET'] == '15.0', 'Shared framework must remain available to iOS 15 host')

host = binary(app, 'io.github.lswlc33.zeehocoui.ios')
# The legacy iOS CarPlay receiver was intentionally removed. The current app target
# does not package CarPlay sources or third-party CarPlay resources, so do not require
# stale license files in the host bundle. A future CarPlay module must add its own
# resource phase and license verification together.
extension = app / 'PlugIns' / 'ZeehoCouiWidgets.appex'
widget = binary(extension, 'io.github.lswlc33.zeehocoui.ios.widgets')
require(widget['NSExtension']['NSExtensionPointIdentifier'] == 'com.apple.widgetkit-extension', 'Expected WidgetKit extension point')
broadcast_extension = app / 'PlugIns' / 'BroadcastUpload.appex'
broadcast = extension_binary(broadcast_extension, 'io.github.lswlc33.zeehocoui.ios.broadcast')
require(broadcast['NSExtension']['NSExtensionPointIdentifier'] == 'com.apple.broadcast-services-upload', 'Expected Broadcast Upload extension point')
require(broadcast['NSExtension']['NSExtensionPrincipalClass'].endswith('.SampleHandler'), 'Expected Broadcast Upload SampleHandler principal class')
require(host.get('NSSupportsLiveActivities') is True, 'Host must declare Live Activities support')
require(float(host['MinimumOSVersion']) == 15.0 and float(widget['MinimumOSVersion']) == 15.4, 'Unexpected packaged availability')
for field in ['CFBundleShortVersionString', 'CFBundleVersion']:
    require(host[field] == widget[field], 'Host/extension version mismatch')
metadata = extension / 'Metadata.appintents' / 'extract.actionsdata'
require(metadata.is_file() and metadata.stat().st_size > 0, 'Xcode AppIntents processor did not produce nonempty extension metadata')
shared = products / 'ZeehoSystemShared.framework'
require((shared / 'ZeehoSystemShared').is_file(), 'Missing shared framework archive')
require(bool(run('xcrun', 'ar', '-t', str(shared / 'ZeehoSystemShared'))), 'Shared framework archive is empty')
triple = 'arm64-apple-ios-simulator' if sdk == 'iphonesimulator' else 'arm64-apple-ios'
require((shared / 'Modules' / 'ZeehoSystemShared.swiftmodule' / (triple + '.swiftmodule')).is_file(), 'Missing compiled shared Swift module for selected SDK')
require(not (app / 'Frameworks' / 'ZeehoSystemShared.framework').exists(), 'Static shared framework must not be embedded')
require(not (extension / 'Frameworks' / 'ZeehoSystemShared.framework').exists(), 'Static shared framework must not be embedded in extension')
for bundle in [app, extension]:
    info = plist(bundle / 'Info.plist')
    access = info.get('ZeehoWidgetKeychainAccessGroup', '')
    require(access.endswith(keychain_suffix) and '$(' not in access, 'Keychain access group was not expanded by Xcode')
    legacy_private_access = info.get('ZeehoLegacyPrivateKeychainAccessGroup', '')
    if bundle == app:
        require(legacy_private_access.endswith(legacy_private_keychain_suffix) and '$(' not in legacy_private_access, 'Host legacy private Keychain group was not expanded by Xcode')
        require('ZeehoPrivateKeychainAccessGroup' not in info, 'Host must not use the obsolete active private Keychain key')
    else:
        require('ZeehoLegacyPrivateKeychainAccessGroup' not in info, 'Widget must not receive host legacy private Keychain group')
        require('ZeehoPrivateKeychainAccessGroup' not in info, 'Widget must not receive host private Keychain group')
    if signing == 'configured':
        subprocess.run(['codesign', '--verify', '--strict', str(bundle)], check=True)
        result = subprocess.run(['codesign', '--display', '--entitlements', ':-', str(bundle)], check=True, stdout=subprocess.PIPE)
        entitlement = plistlib.loads(result.stdout)
        require(entitlement.get('com.apple.security.application-groups') == [group], 'Signed App Group mismatch')
        groups = entitlement.get('keychain-access-groups', [])
        require(access in groups, 'Signed Widget Keychain group mismatch')
        require(all(not item.endswith(legacy_private_keychain_suffix) for item in groups), 'Signed products must not grant the obsolete active private Keychain group')
print('Verified real arm64 Host/Widget binaries, extension plist/privacy, native AppIntents metadata, static Swift module and signing settings; the host manifest uses its implicit default Keychain group and legacy custom groups are migration-only.')
print('Signatures verified.' if signing == 'configured' else 'Unsigned build: provisioning, signed entitlements and installation remain unverified.')
