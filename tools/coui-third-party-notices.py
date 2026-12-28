# 只使用 Python 3 标准库；不构建、不签名、不更改依赖或版本。
import argparse
import concurrent.futures
import hashlib
import io
import json
import os
from pathlib import Path
import re
import struct
import sys
import subprocess
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_OUT = ROOT / 'app-shell/webnext/src/main/assets/third-party-notices'
DEFAULT_REVIEW = ROOT / 'tools/coui-third-party-notices-review.json'
FIRST_PARTY = 'io.github.lswlc33:zeeho-native-shared:1.0.0'
SCHEMA = 1


def sha(data):
    return hashlib.sha256(data).hexdigest()


def dump(value):
    return (json.dumps(value, ensure_ascii=False, indent=2, sort_keys=True) + '\n').encode('utf-8')


def load(file):
    return json.loads(Path(file).read_text('utf-8-sig'))


def write(file, data):
    file = Path(file)
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_bytes(data)


def blob(out, data, folder='texts', suffix='.txt'):
    name = f'{folder}/{sha(data)}{suffix}'
    write(out / name, data)
    return {'file': name, 'sha256': sha(data), 'bytes': len(data)}


def read_blob(out, ref):
    name = ref['file']
    if not re.fullmatch(r'(?:texts/[a-f0-9]{64}\.txt|poms/[a-f0-9]{64}\.xml)', name):
        raise ValueError('证据路径无效：' + name)
    data = (out / name).read_bytes()
    if sha(data) != ref['sha256'] or len(data) != ref['bytes']:
        raise ValueError('证据哈希或长度不匹配：' + name)
    return data


def download(url):
    if not url.startswith('https://'):
        raise ValueError('仅允许 HTTPS 上游证据：' + url)
    # 使用入口 Node 的系统 TLS 栈，避免本机 Python 与 Google Maven 的 TLS 兼容问题。
    helper = os.environ.get('COUI_NOTICES_FETCH_HELPER')
    if not helper:
        raise ValueError('网络取证须通过 Node 入口运行')
    result = subprocess.run([os.environ.get('COUI_NOTICES_NODE', 'node'), helper, '--fetch-evidence-url', url],
                            capture_output=True, timeout=70, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    if result.returncode:
        raise ValueError('无法获取上游材料 ' + url + ': ' + result.stderr.decode('utf-8', 'replace')[:500])
    return result.stdout


def coordinate(row):
    fields = [row.get(k) for k in ('group', 'name', 'version')]
    if any(not isinstance(v, str) or not re.fullmatch(r'[A-Za-z0-9_.+\-]+', v) for v in fields):
        raise ValueError('runtime 坐标无效')
    return ':'.join(fields)


def identity(row):
    return (coordinate(row), row['artifact'], row.get('classifier') or '', row['type'])


def read_runtime(file):
    rows = load(file)
    if not isinstance(rows, list) or not rows:
        raise ValueError('runtime 输入必须是非空 resolvedArtifacts 数组')
    unique = {}
    for row in rows:
        key = identity(row)
        if row['type'] not in ('aar', 'jar') or not isinstance(row['artifact'], str):
            raise ValueError('未支持的 runtime artifact：' + str(key))
        source = Path(row['file']).resolve(strict=True)
        if key[0] == FIRST_PARTY:
            # 不能仅凭自己命名空间排除第三方组件。
            if not source.is_relative_to((ROOT / 'native-shared/build').resolve()):
                raise ValueError('第一方模块来源不在本项目 native-shared/build 内')
        normalized = {'coordinate': key[0], 'artifact': key[1], 'classifier': key[2] or None,
                      'type': key[3], 'filename': source.name, 'sha256': sha(source.read_bytes())}
        if key in unique and unique[key][0] != normalized:
            raise ValueError('同一 artifact identity 存在不同内容：' + str(key))
        unique[key] = (normalized, source)
    return len(rows), [unique[k] for k in sorted(unique)]


def embedded_texts(data, prefix='', depth=0):
    result = []
    if depth > 2:
        raise ValueError('内嵌归档层级超限')
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        if len(set(archive.namelist())) != len(archive.namelist()):
            raise ValueError('归档含重复条目')
        for item in sorted(archive.infolist(), key=lambda i: i.filename):
            name = item.filename
            if item.is_dir():
                continue
            if re.search(r'(?:^|/)(?:[^/]*licen[cs]e[^/]*|notice[^/]*|copying[^/]*|copyright[^/]*)$', name, re.I) and not name.endswith('.class'):
                if item.file_size > 4 * 1024 * 1024:
                    raise ValueError('许可文本超限：' + name)
                body = archive.read(item)
                body.decode('utf-8-sig')  # 二进制/未知编码不能静默当成完整许可。
                result.append((prefix + name, body))
            elif name.endswith('.jar'):
                result.extend(embedded_texts(archive.read(item), prefix + name + '!/', depth + 1))
    return result


def parse_pom(data):
    if b'<!DOCTYPE' in data.upper() or b'<!ENTITY' in data.upper():
        raise ValueError('POM 含不支持的实体声明')
    root = ET.fromstring(data)
    for element in root.iter():
        element.tag = element.tag.split('}')[-1]
    if root.tag != 'project':
        raise ValueError('POM 根节点不是 project')
    def text(element, name):
        return (element.findtext(name) or '').strip()
    licenses = [{k: text(e, k) for k in ('name', 'url', 'distribution', 'comments')}
                for e in root.findall('licenses/license')]
    parent = root.find('parent')
    parent_gav = ':'.join(text(parent, k) for k in ('groupId', 'artifactId', 'version')) if parent is not None else None
    pom_gav = ':'.join((text(root, 'groupId') or text(root, 'parent/groupId'), text(root, 'artifactId'), text(root, 'version') or text(root, 'parent/version')))
    return {'pomCoordinate': pom_gav, 'declaredLicenses': licenses, 'upstream': text(root, 'url'),
            'scm': text(root, 'scm/url'), 'name': text(root, 'name'), 'parent': parent_gav}


def pom_chain(gav, out, cache, seen=()):
    if gav in seen or len(seen) > 8:
        raise ValueError('POM parent 循环/层级超限：' + gav)
    g, a, v = gav.split(':')
    if any(not re.fullmatch(r'[A-Za-z0-9_.+\-]+', s) for s in (g, a, v)):
        raise ValueError('POM parent 坐标未解析：' + gav)
    base = 'https://dl.google.com/dl/android/maven2/' if g.startswith('androidx.') else 'https://repo.maven.apache.org/maven2/'
    url = base + g.replace('.', '/') + '/' + a + '/' + v + '/' + a + '-' + v + '.pom'
    candidates = sorted((cache / g / a / v).glob('*/' + a + '-' + v + '.pom'))
    if candidates:
        bodies = [p.read_bytes() for p in candidates]
        if len({sha(b) for b in bodies}) != 1:
            raise ValueError('同坐标 POM 缓存有不同内容：' + gav)
        data, origin = bodies[0], 'gradle-cache'
    else:
        data, origin = download(url), 'official-maven-download'
    info = parse_pom(data)
    if info['pomCoordinate'] != gav:
        raise ValueError('POM 坐标与请求不同：' + gav)
    evidence = {'coordinate': gav, 'url': url, 'retrievedFrom': origin,
                **blob(out, data, 'poms', '.xml'), **info}
    # 完整保留继承来源，而不是根据缺失字段默认许可证。
    chain = [evidence]
    if not info['declaredLicenses'] and info['parent']:
        chain.extend(pom_chain(info['parent'], out, cache, (*seen, gav)))
    return chain


def collect(runtime, out):
    count, unique = read_runtime(runtime)
    cache = Path(os.environ.get('GRADLE_USER_HOME', str(Path.home() / '.gradle'))) / 'caches/modules-2/files-2.1'
    grouped = {}
    for artifact, source in unique:
        gav = artifact['coordinate']
        component = grouped.setdefault(gav, {'coordinate': gav, 'kind': 'first-party' if gav == FIRST_PARTY else 'third-party',
                                            'artifacts': [], 'pomChain': [], 'errors': []})
        artifact['embeddedNotices'] = [{'entry': name, **blob(out, data)} for name, data in embedded_texts(source.read_bytes())]
        component['artifacts'].append(artifact)
    def resolve(component):
        if component['kind'] == 'third-party':
            try:
                component['pomChain'] = pom_chain(component['coordinate'], out, cache)
                component['pomLicenses'] = next((p['declaredLicenses'] for p in component['pomChain'] if p['declaredLicenses']), [])
                if not component['pomLicenses']:
                    component['errors'].append('POM/parent 没有许可证声明，需人工追溯')
            except Exception as error:
                component['errors'].append(str(error))
        return component
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        components = list(pool.map(resolve, grouped.values()))
    inventory = {'schema': SCHEMA, 'configuration': ':webnext:releaseRuntimeClasspath',
                 'scope': 'Resolved runtime artifacts (including transitive artifacts); not a build-tool/platform/Sources SBOM or R8 reachability claim.',
                 'rawRows': count, 'uniqueArtifacts': len(unique), 'duplicateRows': count - len(unique),
                 'components': components, 'status': 'unreviewed', 'documents': {}, 'unresolved': ['尚未应用逐坐标证据复核']}
    write(out / 'inventory.json', dump(inventory))
    print(json.dumps({'rawRows': count, 'uniqueArtifacts': len(unique), 'components': len(components),
                      'pomErrors': {c['coordinate']: c['errors'] for c in components if c['errors']}}, ensure_ascii=False, indent=2))
    return inventory


def base_evidence(out, inventory):
    if inventory.get('schema') != SCHEMA or inventory.get('configuration') != ':webnext:releaseRuntimeClasspath':
        raise ValueError('inventory schema/configuration 无效')
    if not inventory.get('components') or inventory['uniqueArtifacts'] <= 0:
        raise ValueError('不能使用空清单')
    coords = [c['coordinate'] for c in inventory['components']]
    arts = [a for c in inventory['components'] for a in c['artifacts']]
    keys = [(a['coordinate'], a['artifact'], a['classifier'], a['type']) for a in arts]
    if len(coords) != len(set(coords)) or len(keys) != len(set(keys)) or len(arts) != inventory['uniqueArtifacts'] or inventory['rawRows'] != len(arts) + inventory['duplicateRows']:
        raise ValueError('清单存在重复/计数不一致')
    for c in inventory['components']:
        if c['kind'] not in ('first-party', 'third-party') or (c['coordinate'] == FIRST_PARTY) != (c['kind'] == 'first-party'):
            raise ValueError('第一方/第三方分类无效')
        if any(a['coordinate'] != c['coordinate'] for a in c['artifacts']):
            raise ValueError('Artifact 归属不一致')
        if c['kind'] == 'first-party' and c['coordinate'] != FIRST_PARTY:
            raise ValueError('未经授权的第一方排除')
        for p in c['pomChain']:
            parsed = parse_pom(read_blob(out, p))
            if any(parsed[k] != p[k] for k in parsed):
                raise ValueError('POM 解析字段与保留原文不一致：' + c['coordinate'])
        for a in c['artifacts']:
            for notice in a['embeddedNotices']:
                read_blob(out, notice)


def web_assets(out):
    """Pinned browser assets are reviewed separately from resolved Maven artifacts."""
    manifest = load(out / 'vehicle-viewer-assets.json')
    expected = {
        'vehicle-viewer/model-viewer-umd.min.js': '4.0.0',
        'vehicle-viewer/draco/1.5.6/draco_decoder.js': '1.5.6',
        'vehicle-viewer/draco/1.5.6/draco_wasm_wrapper.js': '1.5.6',
        'vehicle-viewer/draco/1.5.6/draco_decoder.wasm': '1.5.6',
        'vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.js': '2021-04-15-ba1c3e4',
        'vehicle-viewer/basis/2021-04-15-ba1c3e4/basis_transcoder.wasm': '2021-04-15-ba1c3e4',
        'vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js': '0.18.1',
    }
    if manifest.get('schema') != 1 or manifest.get('runtimeVersion') != '4.0.0':
        raise ValueError('浏览器资源清单 schema/version 无效')
    resources = manifest.get('resources', [])
    if len(resources) != len(expected) or {r['path'] for r in resources} != set(expected):
        raise ValueError('浏览器运行时资产集合不一致')
    documents = manifest.get('documents', [])
    doc_paths = {d['path'] for d in documents}
    actual_docs = {'third-party-notices/' + p.relative_to(out).as_posix()
                   for p in (out / 'vehicle-viewer').rglob('*') if p.is_file()}
    if len(documents) != 14 or len(doc_paths) != len(documents) or doc_paths != actual_docs:
        raise ValueError('浏览器许可材料集合不一致')
    for ref in resources + documents:
        name = ref['path']
        pattern = r'vehicle-viewer/[A-Za-z0-9_./-]+' if ref in resources else r'third-party-notices/vehicle-viewer/[A-Za-z0-9_.-]+\.txt'
        if not re.fullmatch(pattern, name) or '..' in name.split('/') or not ref['sourceUrl'].startswith('https://'):
            raise ValueError('浏览器资源证据路径/来源无效：' + name)
        source = DEFAULT_OUT.parent / name if ref in resources else out / name.removeprefix('third-party-notices/')
        body = source.read_bytes()
        if len(body) != ref['bytes'] or sha(body) != ref['sha256']:
            raise ValueError('浏览器资源哈希或长度不匹配：' + name)
        if ref in resources:
            mime = 'application/wasm' if name.endswith('.wasm') else 'application/javascript'
            if ref['version'] != expected[name] or ref['mimeType'] != mime:
                raise ValueError('浏览器资源版本/MIME 无效：' + name)
        else:
            body.decode('utf-8-sig')
    components = manifest.get('components', [])
    if len(components) != 13 or len({c['id'] for c in components}) != 13:
        raise ValueError('浏览器组件清单不完整/重复')
    referenced = set()
    for component in components:
        if not component.get('version') or not component.get('licenseExpression') or not component['upstream'].startswith('https://'):
            raise ValueError('浏览器组件缺少版本/许可/上游证据')
        refs = set(component.get('documentPaths', []))
        if not refs or not refs <= doc_paths:
            raise ValueError('浏览器组件缺少原始许可材料：' + component['id'])
        referenced.update(refs)
    if referenced != doc_paths:
        raise ValueError('浏览器许可材料缺少组件归属')
    return manifest


def web_notices(out):
    manifest = web_assets(out)
    lines = ['=' * 78, '本地浏览器运行时 / Vendored browser runtime', '',
             '此附录记录独立于 Maven 的固定资源；不计入上方 releaseRuntimeClasspath 数量。',
             'vehicle-viewer-assets.json 保留资源及原始许可文本的版本、来源、长度与 SHA-256。', '']
    for component in manifest['components']:
        lines += [component['id'] + '@' + component['version'],
                  '  许可表达式：' + component['licenseExpression'],
                  '  上游：' + component['upstream'], '  范围说明：' + component['scope'],
                  '  许可材料：' + ', '.join(component['documentPaths']), '']
    for ref in manifest['resources']:
        lines += ['资源：' + ref['path'], '  版本：' + ref['version'] + '；SHA-256 ' + ref['sha256'],
                  '  来源：' + ref['sourceUrl'] + ('!/' + ref['archiveEntry'] if 'archiveEntry' in ref else ''), '']
    for ref in manifest['documents']:
        lines += ['=' * 78, '完整保留文本：' + ref['path'],
                  '证据来源：' + ref['sourceUrl'] + ('!/' + ref['archiveEntry'] if 'archiveEntry' in ref else ''),
                  'SHA-256：' + ref['sha256'], '-' * 78,
                  (out / ref['path'].removeprefix('third-party-notices/')).read_text('utf-8-sig'), '']
    return lines


def render(inventory, out):
    lines = ['几何面板 / Third-party notices', '',
             '范围：:webnext:releaseRuntimeClasspath 的全部 resolved runtime artifacts（含传递依赖）。',
             f"导出 {inventory['rawRows']} 行；去重后 {inventory['uniqueArtifacts']} 个 artifact。",
             '本清单不包含构建工具、Android 系统本身，也不宣称每个类都通过 R8 保留。',
             'POM 仅作为声明证据；下方同时保留上游许可证、NOTICE、版权信息及归档内已有文本。',
             '本项目 native-shared 为第一方模块；此处不授予该模块开源许可。',
             '资料可从 APK assets/third-party-notices/ 离线读取；inventory.json 可复查逐项来源及 SHA-256。',
             '状态：' + inventory['status'], '']
    all_texts = {}
    for c in inventory['components']:
        lines += [c['coordinate'], '  属性：' + c['kind']]
        for a in c['artifacts']:
            lines.append(f"  Artifact：{a['filename']}；SHA-256 {a['sha256']}")
        if c['kind'] == 'third-party':
            r = c.get('review', {})
            lines += ['  复核许可表达式：' + r.get('licenseExpression', 'UNRESOLVED'),
                      '  上游：' + r.get('upstream', 'UNRESOLVED')]
            if r.get('note'):
                lines.append('  范围说明：' + r['note'])
            for p in c['pomChain']:
                lines += ['  POM：' + p['url'] + '；SHA-256 ' + p['sha256'],
                          '    原声明：' + json.dumps(p['declaredLicenses'], ensure_ascii=False)]
            refs = [inventory['documents'][i] for i in r.get('documentIds', [])]
            refs += [n for a in c['artifacts'] for n in a['embeddedNotices']]
            for ref in refs:
                where = ref.get('url', 'artifact!/' + ref.get('entry', ''))
                lines.append('  文本：' + ref['file'] + '；来源 ' + where)
                if ref.get('role') in ('scope-evidence', 'source-code'):
                    continue
                all_texts.setdefault(ref['file'], {'ref': ref, 'users': set(), 'sources': set()})
                all_texts[ref['file']]['users'].add(c['coordinate'])
                all_texts[ref['file']]['sources'].add(where)
        lines.append('')
    for name in sorted(all_texts):
        entry = all_texts[name]
        lines += ['=' * 78, '完整保留文本：' + name,
                  '适用组件：' + ', '.join(sorted(entry['users'])),
                  '证据来源：' + ', '.join(sorted(entry['sources'])), '-' * 78,
                  read_blob(out, entry['ref']).decode('utf-8-sig'), '']
    lines += web_notices(out)
    if inventory['unresolved']:
        lines += ['尚未解析（阻断发布）：', *inventory['unresolved'], '']
    return ('\n'.join(lines) + '\n').encode('utf-8')


def apply_review(inventory, out, review, fetch=False):
    base_evidence(out, inventory)
    issues = []
    documents = {}
    for doc_id, source in review['documents'].items():
        ref = {'file': 'texts/' + source['sha256'] + '.txt', 'sha256': source['sha256'], 'bytes': source['bytes'],
               'url': source['url'], 'role': source['role']}
        try:
            if not (out / ref['file']).exists() and fetch:
                body = download(source['url'])
                if sha(body) != source['sha256']:
                    raise ValueError('上游许可证哈希已变化：' + source['url'])
                blob(out, body)
            read_blob(out, ref)
            documents[doc_id] = ref
        except Exception as error:
            issues.append(doc_id + ': ' + str(error))
    for c in inventory['components']:
        c.pop('review', None)
        if c['kind'] == 'first-party':
            continue
        approved = review['components'].get(c['coordinate'])
        issues.extend(c['coordinate'] + ': ' + e for e in c['errors'])
        if not approved:
            issues.append(c['coordinate'] + ': 未逐坐标复核')
            continue
        if sorted(a['sha256'] for a in c['artifacts']) != sorted(approved['artifactSha256s']):
            issues.append(c['coordinate'] + ': artifact 内容与复核记录不同')
        if [p['sha256'] for p in c['pomChain']] != approved['pomSha256s'] or c.get('pomLicenses') != approved['pomLicenses']:
            issues.append(c['coordinate'] + ': POM 原文/许可证与复核记录不同')
        if not approved['licenseExpression'] or not approved['upstream'] or (not approved['documentIds'] and not any(a['embeddedNotices'] for a in c['artifacts'])):
            issues.append(c['coordinate'] + ': 复核缺少许可文本/上游')
        if any(i not in documents for i in approved['documentIds']):
            issues.append(c['coordinate'] + ': 缺少完整许可证/NOTICE 文本')
            continue
        c['review'] = approved
    inventory['documents'] = documents
    inventory['reviewSha256'] = sha(dump(review))
    inventory['status'] = 'complete' if not issues else 'blocked'
    inventory['unresolved'] = sorted(set(issues))
    return inventory


def verify_runtime(runtime, inventory, out):
    count, unique = read_runtime(runtime)
    actual = [a for c in inventory['components'] for a in c['artifacts']]
    expected = [a for a, _ in unique]
    strip = lambda a: {k: v for k, v in a.items() if k != 'embeddedNotices'}
    order = lambda a: (a['coordinate'], a['artifact'], a['classifier'] or '', a['type'])
    if count != inventory['rawRows'] or sorted(map(strip, actual), key=order) != sorted(expected, key=order):
        raise ValueError('当前 runtime artifact 清单/哈希与 notices 不一致，必须重新生成/复核')
    # 二进制中的已有文本也必须全部保留，防止只保留部分许可文件。
    lookup = {order(a): a for a in actual}
    for a, source in unique:
        notices = embedded_texts(source.read_bytes())
        expected_notices = [{'entry': n, 'sha256': sha(b)} for n, b in notices]
        saved = [{'entry': n['entry'], 'sha256': n['sha256']} for n in lookup[order(a)]['embeddedNotices']]
        if expected_notices != saved:
            raise ValueError('归档已有许可文本不完整：' + a['coordinate'])
        if a['coordinate'] == 'com.squareup.okhttp3:okhttp-android:5.5.1':
            verify_psl(source, inventory, out)


def verify_psl(archive, inventory, out):
    # PSL 源码与被打包数据严格一致；不拿最新版列表冒充实际分发源文件。
    doc = inventory['documents'].get('okhttp-PSL-SOURCE')
    if not doc:
        raise ValueError('缺少 Public Suffix List 原始源文件')
    data = (out / doc['file']).read_text('utf-8')
    rules = [s.strip() for s in data.splitlines() if s.strip() and not s.startswith('//')]
    normal = b'\n'.join(sorted(s.encode('utf-8') for s in rules if not s.startswith('!'))) + b'\n'
    exceptions = b'\n'.join(sorted(s[1:].encode('utf-8') for s in rules if s.startswith('!'))) + b'\n'
    compiled = struct.pack('>I', len(normal)) + normal + struct.pack('>I', len(exceptions)) + exceptions
    with zipfile.ZipFile(archive) as z:
        if z.read('assets/PublicSuffixDatabase.list') != compiled:
            raise ValueError('PSL 源文件与实际分发数据不一致')


def verify_no_local_paths(out):
    forbidden = re.compile(r'(?i)(?:(?<![a-z0-9])[a-z]:[\\/]|file://|/(?:Users|home)/[^/\s]+/)')
    for file in out.rglob('*'):
        if file.is_file():
            text = file.read_text('utf-8-sig')
            if '\ufffd' in text:
                raise ValueError('许可资产含 U+FFFD：' + file.name)
            if forbidden.search(text):
                raise ValueError('许可资产含本机绝对路径：' + file.name)


def verify_apk(apk, out):
    prefix = 'assets/third-party-notices/'
    # 与 app-shell/webnext/build.gradle.kts 的 ignoreAssetsPattern 保持一致：
    # 源目录保留完整审计材料，APK 仅打包其中供用户阅读的许可文本与清单。
    files = {}
    for file in out.rglob('*'):
        if not file.is_file():
            continue
        rel = file.relative_to(out)
        if rel.name == 'inventory.json' or any(part in ('poms', 'texts') for part in rel.parts[:-1]):
            continue
        files[rel.as_posix()] = file
    browser = web_assets(out)
    excluded_browser_names = {'draco_decoder.js', 'basis_transcoder.js', 'basis_transcoder.wasm'}
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError('APK 含重复条目')
        packed = {n[len(prefix):] for n in names if n.startswith(prefix) and not n.endswith('/')}
        if set(files) != packed:
            raise ValueError('APK notices 资产集合不一致（缺失/陈旧）；需重新构建')
        for name, file in files.items():
            if archive.read(prefix + name) != file.read_bytes():
                raise ValueError('APK 中许可材料字节不同：' + name)
        browser_prefix = 'assets/vehicle-viewer/'
        packed_browser = {n for n in names if n.startswith(browser_prefix) and not n.endswith('/')}
        expected_browser = {
            'assets/' + r['path']
            for r in browser['resources']
            if Path(r['path']).name not in excluded_browser_names
        }
        if packed_browser != expected_browser:
            raise ValueError('APK 浏览器运行时资产集合不一致（缺失/陈旧）；需重新构建')
        for ref in browser['resources']:
            if Path(ref['path']).name in excluded_browser_names:
                continue
            body = archive.read('assets/' + ref['path'])
            if len(body) != ref['bytes'] or sha(body) != ref['sha256']:
                raise ValueError('APK 浏览器资源哈希或长度不匹配：' + ref['path'])

def main():
    parser = argparse.ArgumentParser(description='第三方许可材料：collect 取证；generate 应用已复核清单；check 离线核对并可验证最终 APK。')
    parser.add_argument('action', choices=('collect', 'generate', 'check'))
    parser.add_argument('--runtime', type=Path, help='主代理独立导出的 releaseRuntimeClasspath resolvedArtifacts JSON')
    parser.add_argument('--out', type=Path, default=DEFAULT_OUT)
    parser.add_argument('--review', type=Path, default=DEFAULT_REVIEW)
    parser.add_argument('--apk', type=Path)
    args = parser.parse_args()
    out = args.out.resolve()
    if args.action == 'collect':
        if not args.runtime:
            parser.error('collect 必须指定 --runtime')
        inv = collect(args.runtime, out)
        write(out / 'THIRD-PARTY-NOTICES.txt', render(inv, out))
        return 1 if any(c['errors'] for c in inv['components']) else 0
    inventory = load(out / 'inventory.json')
    original = dump(inventory)
    expected = apply_review(inventory, out, load(args.review), fetch=args.action == 'generate')
    rendered = render(expected, out)
    if args.action == 'generate':
        write(out / 'inventory.json', dump(expected))
        write(out / 'THIRD-PARTY-NOTICES.txt', rendered)
    else:
        if original != dump(expected) or (out / 'THIRD-PARTY-NOTICES.txt').read_bytes() != rendered:
            raise ValueError('资产不等于当前证据及复核结果；需 generate')
    if args.runtime:
        verify_runtime(args.runtime, expected, out)
    verify_no_local_paths(out)
    if args.apk:
        verify_apk(args.apk, out)
    print(json.dumps({'status': expected['status'], 'rawRows': expected['rawRows'],
                      'uniqueArtifacts': expected['uniqueArtifacts'],
                      'thirdPartyComponents': sum(c['kind'] == 'third-party' for c in expected['components']),
                      'firstPartyComponents': sum(c['kind'] == 'first-party' for c in expected['components']),
                      'runtimeVerified': bool(args.runtime), 'apkVerified': bool(args.apk),
                      'vendoredBrowserResources': 7,
                      'unresolved': expected['unresolved']}, ensure_ascii=False, indent=2))
    return 0 if expected['status'] == 'complete' else 1


if __name__ == '__main__':
    try:
        sys.exit(main())
    except Exception as error:
        print('第三方许可检查失败：' + str(error), file=sys.stderr)
        sys.exit(1)
