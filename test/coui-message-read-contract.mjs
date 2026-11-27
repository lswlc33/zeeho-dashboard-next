// Focused offline JVM regression: compile actual message storage/session/model code; no Gradle or real account data.
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const top = readFileSync(path.join(source, 'CouiCommonTopBar.kt'), 'utf8').replace(/\r\n/g, '\n');
const sheet = top.slice(top.indexOf('internal fun CouiTopBarMessageSheet('), top.indexOf('private fun VehicleMessageDialog('));
const wrapper = readFileSync(path.join(source, 'CouiDialogs.kt'), 'utf8');
assert.match(sheet, /startAction = \{\s*TextButton\([\s\S]*?cms_read_all/);
assert.match(sheet, /endAction = \{[\s\S]*?IconButton\([\s\S]*?COUIIcons.Refresh/);
assert.match(sheet, /onDismiss = \{\s*if \(isCurrent\(\)\) \{\s*if \(detailShown\) detailShown = false\s*else \{\s*session.close\([\s\S]*?onDismiss\(\)/);
assert.match(sheet, /DisposableEffect\(session\)\s*\{\s*onDispose \{ session.close/);
assert.match(sheet, /remember\(repository, identity, show\) \{ CouiMessageReadSession/);
assert.match(sheet, /if \(session.accept\(loaded,[^\n]+\)\) reply = loaded.obj\(\)/);
assert.match(sheet, /isCurrent = ::isCurrent/g);
assert.doesNotMatch(sheet, /msg_read_all/);
assert.match(sheet, /state\.obj\("msg_list"\)/);
assert.match(wrapper, /onDismissRequest = onDismiss/);
assert.match(wrapper, /dismissOnClickOutside = true/);
assert.match(wrapper, /draggable = true/);
for (const locale of ['values', 'values-en']) {
    const xml = readFileSync(path.join(root, 'app-shell/webnext/src/main/res', locale, 'strings_coui_message_sheet.xml'), 'utf8');
    assert.match(xml, /<string name="cms_read_all">[^<]+<\/string>/);
}
function block(text, marker) {
    const start = text.indexOf(marker);
    assert.ok(start >= 0, 'Missing production callback: ' + marker);
    const open = text.indexOf('{', start);
    let depth = 1;
    for (let i = open + 1; i < text.length; i++) {
        if (text[i] === '{') depth++;
        if (text[i] === '}' && --depth === 0) return text.slice(open, i + 1);
    }
    throw Error('Unclosed production callback: ' + marker);
}
const scratch = mkdtempSync(path.join(tmpdir(), 'coui-message-read-'));
let prepared;
function execute(command, args) {
    const result = spawnSync(command, args, { cwd: root, encoding: 'utf8', timeout: 120000, maxBuffer: 4 * 1024 * 1024 });
    if (result.error) throw result.error;
    assert.equal(result.status, 0, result.stdout + result.stderr);
    if (result.stdout) process.stdout.write(result.stdout);
}
function put(name, text) {
    const file = path.join(prepared.temp, name);
    mkdirSync(path.dirname(file), { recursive: true }); writeFileSync(file, text); return file;
}
try {
    const manifest = path.join(scratch, 'commands.json');
    execute(process.execPath, [path.join(root, 'test/coui-account-name-contract.mjs'), '--prepare', manifest]);
    prepared = JSON.parse(readFileSync(manifest, 'utf8'));
    const { commands } = prepared;
    put('android/content/Context.java', `package android.content;
import java.util.*;
public class Context {
    private final SharedPreferences prefs;
    public Context(SharedPreferences prefs) { this.prefs=prefs; }
    public SharedPreferences getSharedPreferences(String name,int mode) { if(!name.equals("coui_message_reads")) throw new AssertionError(name); return prefs; }
    public static class MemoryPreferences implements SharedPreferences {
        final Map<String,Set<String>> data=new HashMap<>();
        final Set<OnSharedPreferenceChangeListener> listeners=new HashSet<>();
        public Set<String> getStringSet(String key,Set<String> fallback) { return new LinkedHashSet<>(data.getOrDefault(key,fallback)); }
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){listeners.add(l);}
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){listeners.remove(l);}
        public Editor edit() { return new Editor() {
            String key; Set<String> value;
            public Editor putStringSet(String k,Set<String> v){key=k;value=new LinkedHashSet<>(v);return this;}
            public void apply(){data.put(key,value);for(OnSharedPreferenceChangeListener l:new ArrayList<>(listeners))l.onSharedPreferenceChanged(MemoryPreferences.this,key);}
        }; }
    }
}`);
    const prefs = put('android/content/SharedPreferences.java', `package android.content;
import java.util.Set;
public interface SharedPreferences {
    Set<String> getStringSet(String key,Set<String> fallback);
    void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener);
    void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener);
    Editor edit();
    interface Editor { Editor putStringSet(String key,Set<String> value); void apply(); }
    interface OnSharedPreferenceChangeListener { void onSharedPreferenceChanged(SharedPreferences prefs,String key); }
}`);
    const compose = put('MessageComposeBoundary.kt', `package androidx.compose.runtime
import kotlin.reflect.KProperty
@Target(AnnotationTarget.FUNCTION,AnnotationTarget.TYPE) annotation class Composable
class MutableState<T>(var value:T)
operator fun <T> MutableState<T>.getValue(owner:Any?,p:KProperty<*>)=value
operator fun <T> MutableState<T>.setValue(owner:Any?,p:KProperty<*>,v:T){value=v}
fun <T> mutableStateOf(v:T)=MutableState(v)
object ComposeProbe {
 var cursor=0
 val remembered=mutableMapOf<Int,Pair<List<Any?>,Any?>>()
 fun begin(){cursor=0}
 fun clear(){remembered.clear();cursor=0}
}
@Suppress("UNCHECKED_CAST")
fun <T> remember(vararg keys:Any?,calculation:()->T):T {
 val index=ComposeProbe.cursor++
 val old=ComposeProbe.remembered[index]
 if(old!=null&&old.first==keys.toList())return old.second as T
 return calculation().also{ComposeProbe.remembered[index]=keys.toList() to it}
}
class DisposableEffectScope {fun onDispose(block:()->Unit){}}
fun DisposableEffect(vararg keys:Any?,effect:DisposableEffectScope.()->Unit){DisposableEffectScope().effect()}
`);
    const context = put('MessageContextBoundary.kt', `package androidx.compose.ui.platform
import android.content.Context
object LocalContext { lateinit var current:Context }
`);
    // Execute actual callback bodies with only Compose/Repository host boundaries replaced.
    const callbacks = put('MessageSheetCallbacks.kt', `package io.github.lswlc33.zeehowebnext
internal class MessageSheetCallbackProbe(initial:CouiState) {
    class State(var value:CouiState)
    class Repository(val state:State)
    val repository=Repository(State(initial))
    val identity=initial.messageReadIdentity()
    val session=CouiMessageReadSession(identity)
    var show=true
    var detailShown=false
    var dismissals=0
    val marked=linkedSetOf<String>()
    val markRead:(String)->Unit={marked+=it}
    ${sheet.match(/    fun isCurrent\(\) = [^\n]+/)[0]}
    fun onDismiss(){dismissals++}
    fun dismiss() ${block(sheet, 'onDismiss = {')}
    fun dispose() ${block(sheet, 'onDispose {')}
}
`);
    execute(commands[0].command, [...commands[0].args, prefs]);
    const args = commands[1].args;
    const end = args.indexOf('-d') + 2;
    execute(commands[1].command, [...args.slice(0, end), path.join(source, 'CouiModels.kt'),
        path.join(source, 'CouiMessageRead.kt'), compose, context, callbacks, path.join(root, 'test/CouiMessageReadContract.kt')]);
    const run = commands[2];
    execute(run.command, [...run.args.slice(0, run.args.indexOf('io.github.lswlc33.zeehowebnext.CouiAccountNameContractKt')),
        'io.github.lswlc33.zeehowebnext.CouiMessageReadContractKt']);
    console.log('PASS message sheet wiring: left action, refresh, detail/back separation, dismissal/disposal, current success-only replies, bilingual strings');
} finally {
    if (prepared) rmSync(prepared.temp, { recursive: true, force: true });
    rmSync(scratch, { recursive: true, force: true });
}
