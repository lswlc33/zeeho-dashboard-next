// Offline real Kotlin state + production Java updater/coordinator; no Gradle or network.
// Extends the shared Android boundary fixture in a temporary file without editing it.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const sourceDir=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const source=name=>readFileSync(path.join(sourceDir,name),'utf8');
const dialogs=source('CouiSystemDialogs.kt');
const state=dialogs.slice(dialogs.indexOf('internal class CouiUpdateDialogsState'),dialogs.indexOf('internal val LocalCouiUpdateDialogs'));
assert.ok(state.includes('fun confirm('),'missing production confirmation stage');
const notesUi=dialogs.split('private fun CouiUpdateNotesDialog(')[1].split('@Composable')[0];
assert.equal((notesUi.match(/DialogButtonBarAction\(/g)||[]).length,2);
assert.match(notesUi,/negative = DialogButtonBarAction\(stringResource\(android\.R\.string\.cancel\), onClick = onDismiss\)/);
assert.match(notesUi,/positive = DialogButtonBarAction\(stringResource\(R\.string\.update_action_download\), recommended = true, onClick = onDownload\)/);
const pickerUi=dialogs.split('val selectedIndex = entries.indexOfFirst')[1].split('CouiDownloadDialog(')[0];
assert.match(pickerUi,/onSelect = .*updates\.selectSource/);
assert.match(pickerUi,/negative = DialogButtonBarAction\(stringResource\(R\.string\.update_action_copy\)[\s\S]*?updates\.actOnSource\(selected, copy = true\)/);
assert.match(pickerUi,/positive = DialogButtonBarAction\(stringResource\(R\.string\.update_action_download\),[\s\S]*?updates\.actOnSource\(selected, copy = false\)/);
const card=source('CouiUpdateCard.kt');
assert.doesNotMatch(card,/updateDialogs\?\.choose\(metadata\)|CouiUpdateNotesDialog/);
const inlineNotes=card.slice(card.indexOf('if (visibleNotes != null)'));
assert.match(inlineNotes,/R\.string\.cuu_notes/);
assert.match(inlineNotes,/visibleNotes\.ifBlank/);
assert.match(card,/visibleNotes = if \(cardDownloading\) retainedMetadata\?\.notes/,'active download always owns its displayed notes');
assert.match(inlineNotes,/R\.string\.update_no_notes/);
assert.match(card,/answer\?\.optBoolean\("ok"\) == true\) answer\.optString\("notes"\) else retainedMetadata\?\.notes/);
assert.ok(card.indexOf('R.string.cuu_notes')>card.indexOf('LoadingButton('),'release notes follow the full-width action');
assert.doesNotMatch(inlineNotes,/available|hasUpdate/,'latest-version results also expose their notes');
assert.equal((card.match(/CouiUpdateLineDialog\(/g)||[]).length,1,'My page has only its concrete route selector');
assert.doesNotMatch(card,/cuu_source_hint|cuu_idle|LinearProgressIndicator/,'removed descriptions and separate progress stay absent');
assert.match(card,/UpdateChecker\.preferredApkSource\(context\)/);
assert.match(card,/UpdateChecker\.setPreferredApkSource\(context, selected\)/);
assert.match(card,/updateDialogs\?\.startFromSelectedSource\(candidate\)/,'My and home use the same captured metadata and saved route');
assert.match(card,/CouiUpdateDownloadActions\(cardProgress, onCancel = \{ updateDialogs\?\.cancel\(\) \}\)/);
assert.match(card,/onClick = \{ action\(\) \}, modifier = Modifier\.fillMaxWidth\(\)/);
assert.match(card,/text = stringResource\(if \(available && !checkOnly\) R\.string\.cuu_download else R\.string\.cuu_check\)/);
const actions=source('CouiUpdateDownloadActions.kt');
assert.match(actions,/InstallLoadProgress\(/);
assert.match(actions,/state = InstallLoadState\.Loading, progress = fraction/);
assert.match(actions,/style = InstallLoadStyle\.Large/);
assert.match(actions,/Modifier\.fillMaxWidth\(\)\.heightIn\(min = 48\.dp\)/);
assert.match(actions,/progress\.isFinite\(\) && progress >= 0f/);
assert.match(actions,/progress\.coerceIn\(0f, 1f\)/);
assert.match(actions,/cuu_downloading_percent, \(fraction \* 100\)\.toInt\(\)/);
assert.match(actions,/else stringResource\(R\.string\.cuu_busy\)/);
assert.match(actions,/ProgressBarRangeInfo\.Indeterminate/);
assert.match(actions,/onClick = onCancel, modifier = Modifier\.fillMaxWidth\(\),[\s\S]*?colors = ButtonDefaults\.buttonColors\(\)/);
assert.ok(actions.indexOf('InstallLoadProgress(')<actions.indexOf('onClick = onCancel'),'secondary full-width cancellation follows progress');
const updater = source('UpdateChecker.java');
assert.match(updater,/getString\("apk_source", "cf"\)/,'Cloudflare remains the persisted default route');
assert.match(updater,/for \(int i = 0; i < RemoteSources\.apkSourceCount\(\); i\+\+\) items\.put/,'system picker exposes all APK sources');
assert.match(updater,/int preferred = RemoteSources\.apkSourceIndex\(token\.sourceId\)/,'stable downloads prefer the selected source');
assert.match(updater,/downloadBytes\(activity, sourceUrl, part, token, pd, scope, sourceId\)/,'each fallback keeps its source redirect policy');
assert.match(updater,/All APK sources failed/,'all stable source failures remain a single error');
assert.match(state,/startFromCard\(metadata, UpdateChecker\.preferredApkSource\(host\)\)/);
const remoteSources=source('RemoteSources.java');
assert.match(remoteSources,/APK_SOURCES = \{\s*CF_SOURCE, OFFICIAL\[3\], OFFICIAL\[0\], OFFICIAL\[1\], OFFICIAL\[2\], OFFICIAL\[4\]/,'Cloudflare, official Git file/page, then mirrors');
const home=source('CouiStartupUpdateTip.kt');
assert.match(home,/updates\?\.startFromSelectedSource\(candidate\)/);
assert.doesNotMatch(home,/\.choose\(|CouiUpdateNotesDialog|CouiUpdateLineDialog|composeDownloadProgress|composeDownloadFailure/,'home never opens extra update pickers or races the sole progress/error reader');
assert.match(home,/updates\?\.cardMetadata/);
assert.match(home,/CouiUpdateDownloadActions\(progress, onCancel = onCancel\)/);
assert.match(source('ShellBridge.java'),/UpdateChecker\.downloadLatest\(/);
assert.match(source('RecoveryActivity.java'),/UpdateChecker\.checkNative\(/);
let runner=readFileSync(path.join(root,'test/run-coui-runtime-regressions.mjs'),'utf8');
function replace(before,after) { assert.ok(runner.includes(before),'fixture anchor missing: '+before); runner=runner.replace(before,after); }
replace("import jsonStubs from './CouiMigrationJsonStubs.mjs';",'import jsonStubs from '+JSON.stringify(new URL('./CouiMigrationJsonStubs.mjs',import.meta.url).href)+';');
replace("import { applyCiUpdateStubs } from './CiUpdateTestStubs.mjs';",'import { applyCiUpdateStubs } from '+JSON.stringify(new URL('./CiUpdateTestStubs.mjs',import.meta.url).href)+';');
replace("const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');",'const root = '+JSON.stringify(root)+';');
replace('    private DialogInterface.OnDismissListener dismiss;',String.raw
`    public DialogInterface.OnClickListener positive, negative, selection;
    public int positiveLabel, negativeLabel, selectedIndex;
    public void click(int which) {
        if (!showing || !getButton(which).enabled) return;
        var listener=which==BUTTON_POSITIVE?positive:negative;
        if(listener!=null) listener.onClick(this,which);
        dismiss();
    }
    private DialogInterface.OnDismissListener dismiss;`);
replace('    public void dismiss() { if (showing) { showing=false; if(dismiss!=null) dismiss.onDismiss(this); } }',String.raw`
    public static boolean deferDismissCallback;
    public void dismiss() {
        if (!showing) return;
        showing=false;
        if(dismiss==null) return;
        if(deferDismissCallback) new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> dismiss.onDismiss(this));
        else dismiss.onDismiss(this);
    }`);
replace('        public Builder(Activity activity) {}','        private final AlertDialog dialog=new AlertDialog();\n        public Builder(Activity activity) {}');
for (const slot of ['Positive','Negative']) {
  const prop=slot.toLowerCase();
  replace('public Builder set'+slot+'Button(int label,DialogInterface.OnClickListener listener) { return this; }',
    'public Builder set'+slot+'Button(int label,DialogInterface.OnClickListener listener) { dialog.'+prop+'=listener; dialog.'+prop+'Label=label; return this; }');
}
replace('public Builder setSingleChoiceItems(String[] items,int selected,DialogInterface.OnClickListener listener) { return this; }',
  'public Builder setSingleChoiceItems(String[] items,int selected,DialogInterface.OnClickListener listener) { dialog.selectedIndex=selected; dialog.selection=listener; return this; }');
replace('public AlertDialog create() { return new AlertDialog(); }','public AlertDialog create() { return dialog; }');
replace('public static ClipData newPlainText(String label,String text) { return new ClipData(); }',
  'public String text; public static ClipData newPlainText(String label,String text) { var data=new ClipData(); data.text=text; return data; }');
replace('public class ClipboardManager { public void setPrimaryClip(ClipData data) {} }',
  'public class ClipboardManager { public static int copies; public static String lastText; public void setPrimaryClip(ClipData data) { copies++; lastText=data.text; } }');
replace('static int count(String line) { return 1; } static String sourceId(String line,int index) { return line; }',
  'static int count(String line) { return 2; } static String sourceId(String line,int index) { return index==0?"origin":"ghfast"; }');
replace('static String sourceUrl(String line,int index,String root,String relative) { return root+relative; }',
  'static String sourceUrl(String line,int index,String root,String relative) { return "https://fixture.invalid/"+sourceId(line,index)+"/"+relative; }');
replace('static String sourceName(String line,int index) { return line; }',
  'static String sourceName(String line,int index) { return sourceId(line,index); }');
replace('throw new AssertionError("不得准备下载目录");','throw new IllegalStateException("offline fixture: stop before cache or network I/O");');
replace('    static void updateTests() throws Exception {',String.raw`
    static AlertDialog updateWindow() throws Exception { return (AlertDialog)update("dialogWindow"); }
    static final int POS=android.content.DialogInterface.BUTTON_POSITIVE, NEG=android.content.DialogInterface.BUTTON_NEGATIVE;
    static void requireDownloadButton(AlertDialog dialog) {
        check(dialog.positiveLabel==R.string.update_action_download &&
            dialog.getButton(POS).typefaceStyle==android.graphics.Typeface.BOLD,"right recommended Download");
    }
    static void updateTests() throws Exception {
        test("updates/compatibility entry and recovery use notes then single choice",()->{
            resetUpdates(); Activity host=recoveryHost();
            var metadata=metadata(2); update("latestMetadata",metadata);
            UpdateChecker.downloadLatest(host);
            AlertDialog notes=updateWindow(); requireDownloadButton(notes);
            check(notes.negativeLabel==android.R.string.cancel&&notes.selection==null,"notes contain only Cancel and Download");
            UpdateChecker.downloadLatest(host);
            check(updateWindow()==notes&&!UpdateChecker.downloadInProgress(),"repeat cannot re-enter");
            notes.click(NEG); check(updateWindow()==null&&!DialogCoordinator.busy(),"Cancel closes notes");
            notes.positive.onClick(notes,POS); check(updateWindow()==null,"stale notes cannot transition");
            pending(metadata); wake();
            notes=updateWindow(); requireDownloadButton(notes);
            notes.click(POS); AlertDialog picker=updateWindow(); requireDownloadButton(picker);
            check(picker!=notes&&picker.negativeLabel==R.string.update_action_copy&&picker.selection!=null&&picker.selectedIndex==-1
                &&DialogCoordinator.showing("update-source"),"notes Download atomically opens single choice with Copy/Download");
            int copies=android.content.ClipboardManager.copies;
            check(!picker.getButton(NEG).enabled&&!picker.getButton(POS).enabled,"buttons disabled before selection");
            picker.negative.onClick(picker,NEG); picker.positive.onClick(picker,POS);
            check(android.content.ClipboardManager.copies==copies&&!UpdateChecker.downloadInProgress(),"no action before choice");
            picker.selection.onClick(picker,0); picker.selection.onClick(picker,1);
            check(picker.getButton(NEG).enabled&&picker.getButton(POS).enabled&&updateWindow()==picker&&
                android.content.ClipboardManager.copies==copies&&!UpdateChecker.downloadInProgress(),"row changes selection only");
            AlertDialog.deferDismissCallback=true; picker.click(NEG);
            check(android.content.ClipboardManager.copies==copies+1&&
                android.content.ClipboardManager.lastText.endsWith("/ghfast/app/zhbnext.apk"),"Copy targets last chosen source");
            picker.negative.onClick(picker,NEG);
            check(android.content.ClipboardManager.copies==copies+1&&!UpdateChecker.downloadInProgress()&&!DialogCoordinator.busy(),"copy consumes ticket before onDismiss");
            AlertDialog.deferDismissCallback=false; Handler.drain();
        });
        test("updates/recovery Back, stale source, download identity and retry",()->{
            resetUpdates(); Activity host=recoveryHost(); update("latestMetadata",metadata(2));
            int copies=android.content.ClipboardManager.copies;
            UpdateChecker.downloadLatest(host); updateWindow().click(POS);
            AlertDialog picker=updateWindow(); picker.selection.onClick(picker,1);
            AlertDialog.deferDismissCallback=true; picker.dismiss();
            picker.positive.onClick(picker,POS); check(!UpdateChecker.downloadInProgress(),"Back blocks a queued Download before onDismiss");
            AlertDialog.deferDismissCallback=false; Handler.drain();
            check(!DialogCoordinator.busy(),"Back releases the ticket");
            UpdateChecker.downloadLatest(host); updateWindow().click(POS);
            picker=updateWindow(); picker.selection.onClick(picker,1); RemoteSources.epoch++;
            picker.negative.onClick(picker,NEG);
            check(android.content.ClipboardManager.copies==copies,"changed line cannot copy from old choice"); picker.dismiss();
            update("latestMetadata",metadata(2)); UpdateChecker.downloadLatest(host); updateWindow().click(POS);
            picker=updateWindow(); picker.selection.onClick(picker,1); picker.click(POS);
            Object token=update("activeDownload");
            check(token!=null&&DialogCoordinator.showing("update-download"),"Download atomically enters progress");
            check(get(token.getClass(),token,"sourceId").equals("ghfast")&&
                  ((String)get(token.getClass(),token,"url")).endsWith("/ghfast/app/zhbnext.apk"),"Download targets selected source");
            picker.positive.onClick(picker,POS); UpdateChecker.downloadLatest(host);
            check(update("activeDownload")==token&&android.content.ClipboardManager.copies==copies,"duplicate Download has no effect");
            Thread worker=(Thread)get(token.getClass().getSuperclass(),token,"thread");
            worker.join(3000); check(!worker.isAlive(),"offline worker stops before I/O"); Handler.drain();
            check(DialogCoordinator.showing("update-error"),"failed source opens retry");
            updateWindow().click(POS); picker=updateWindow();
            check(picker.selection!=null&&picker.selectedIndex==-1&&!picker.getButton(POS).enabled,"retry opens a fresh picker"); dismiss();
        });
`);

const boundary='package androidx.compose.runtime\nimport kotlin.reflect.KProperty\nclass MutableState<T>(var value:T)\nfun <T> mutableStateOf(value:T)=MutableState(value)\noperator fun <T> MutableState<T>.getValue(owner:Any?,property:KProperty<*>):T=value\noperator fun <T> MutableState<T>.setValue(owner:Any?,property:KProperty<*>,next:T) { value=next }\n';
const injected = [
  "  const kotlinCache=path.join(process.env.GRADLE_USER_HOME || path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');",
  "  function cached(group,module,preferred) {",
  "    const dir=path.join(kotlinCache,group,module); const versions=readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}));",
  "    const version=preferred && versions.includes(preferred)?preferred:versions[0];",
  "    for(const hash of readdirSync(path.join(dir,version))) { const file=path.join(dir,version,hash,module+'-'+version+'.jar'); if(existsSync(file))return file; }",
  "    throw Error('missing cached dependency '+module);",
  "  }",
  "  const stdlib=cached('org.jetbrains.kotlin','kotlin-stdlib','2.1.0');",
  "  const compilerCp=[cached('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.1.0'),stdlib,cached('org.jetbrains.kotlin','kotlin-script-runtime','2.1.0'),cached('org.jetbrains.kotlin','kotlin-reflect','1.6.10'),cached('org.jetbrains.intellij.deps','trove4j'),cached('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm'),cached('org.jetbrains','annotations')];",
  "  const boundary=path.join(temp,'ComposeStateBoundary.kt'), state=path.join(temp,'ProductionUpdateState.kt'), tests=path.join(temp,'UpdateStateTests.kt');",
  '  writeFileSync(boundary,'+JSON.stringify(boundary)+');',
  '  writeFileSync(state,'+JSON.stringify('package io.github.lswlc33.zeehowebnext\nimport android.app.Activity\nimport androidx.compose.runtime.*\n'+state)+');',
  '  writeFileSync(tests,readFileSync('+JSON.stringify(path.join(root,'test/coui-update-dialog-state.kt'))+'));',
  "  run(java,['-cp',compilerCp.join(path.delimiter),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',[classes,stdlib].join(path.delimiter),'-d',classes,boundary,state,tests]);",
  "  run(java,['-cp',[classes,stdlib,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.UpdateStateTestsKt']);",
].join('\n');
const anchor="  run(java, ['-Dfile.encoding=UTF-8'";
replace(anchor,injected+'\n'+anchor);
const temp=mkdtempSync(path.join(tmpdir(),'coui-update-flow-'));
try {
  const file=path.join(temp,'runner.mjs'); writeFileSync(file,runner);
  const result=spawnSync(process.execPath,[file,'--group','updates'],{encoding:'utf8',timeout:90_000,maxBuffer:3*1024*1024});
  process.stdout.write(result.stdout||''); process.stderr.write(result.stderr||'');
  if(result.error)throw result.error;
  assert.equal(result.status,0,'production update flow regression failed');
} finally { rmSync(temp,{recursive:true,force:true}); }
