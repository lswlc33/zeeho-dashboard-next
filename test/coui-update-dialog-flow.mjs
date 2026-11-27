// Offline real Kotlin state + production Java updater/coordinator; no Gradle or network.
// Extends the shared Android boundary fixture in a temporary file without editing it.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const temp=mkdtempSync(path.join(tmpdir(),'coui-update-flow-'));
const dialogs=readFileSync(path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSystemDialogs.kt'),'utf8');
const state=dialogs.slice(dialogs.indexOf('internal class CouiUpdateDialogsState'),dialogs.indexOf('internal val LocalCouiUpdateDialogs'));
assert.ok(state.includes('fun confirm('),'missing production confirmation stage');
let runner=readFileSync(path.join(root,'test/run-coui-runtime-regressions.mjs'),'utf8');
function replace(before,after) { assert.ok(runner.includes(before),'fixture anchor missing: '+before); runner=runner.replace(before,after); }
replace("import jsonStubs from './CouiMigrationJsonStubs.mjs';",'import jsonStubs from '+JSON.stringify(new URL('./CouiMigrationJsonStubs.mjs',import.meta.url).href)+';');
replace("const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');",'const root = '+JSON.stringify(root)+';');
replace('    private DialogInterface.OnDismissListener dismiss;','    public DialogInterface.OnClickListener positive, selection; public boolean single;\n    private DialogInterface.OnDismissListener dismiss;');
replace('        public Builder(Activity activity) {}','        private final AlertDialog dialog=new AlertDialog();\n        public Builder(Activity activity) {}');
replace('public Builder setPositiveButton(int label,DialogInterface.OnClickListener listener) { return this; }','public Builder setPositiveButton(int label,DialogInterface.OnClickListener listener) { dialog.positive=listener; return this; }');
// The lead may also add this API to the shared boundary; replace it if already present.
const single='public Builder setSingleChoiceItems(String[] items,int selected,DialogInterface.OnClickListener listener) { dialog.single=true; dialog.selection=listener; return this; }';
if(/public Builder setSingleChoiceItems[^\n]+/.test(runner)) runner=runner.replace(/public Builder setSingleChoiceItems[^\n]+/,single);
else replace('        public AlertDialog create()','        '+single+'\n        public AlertDialog create()');
replace('public AlertDialog create() { return new AlertDialog(); }','public AlertDialog create() { return dialog; }');
replace('public class ClipboardManager { public void setPrimaryClip(ClipData data) {} }','public class ClipboardManager { public static int copies; public void setPrimaryClip(ClipData data) { copies++; } }');
replace('    static void updateTests() throws Exception {',"    static void updateTests() throws Exception {\n        test(\"updates/fallback notes then single-choice; copy only\",()->{\n            resetUpdates(); Activity host=recoveryHost(); update(\"latestMetadata\",metadata(2));\n            Method action=UpdateChecker.class.getDeclaredMethod(\"latestAction\",Activity.class,boolean.class,String.class); action.setAccessible(true);\n            action.invoke(null,host,false,null);\n            AlertDialog notes=(AlertDialog)update(\"dialogWindow\");\n            check(notes!=null&&!notes.single&&!UpdateChecker.downloadInProgress(),\"notes first, no download\");\n            notes.positive.onClick(notes,1);\n            AlertDialog picker=(AlertDialog)update(\"dialogWindow\");\n            check(picker!=notes&&picker.single&&DialogCoordinator.showing(\"update-source\"),\"atomic single-choice transfer\");\n            check(!UpdateChecker.downloadInProgress(),\"picker does not download\"); dismiss();\n            int copies=android.content.ClipboardManager.copies; action.invoke(null,host,true,null);\n            picker=(AlertDialog)update(\"dialogWindow\"); check(picker.single,\"copy picker\");\n            picker.selection.onClick(picker,0);\n            check(android.content.ClipboardManager.copies==copies+1&&!UpdateChecker.downloadInProgress(),\"copy only\");\n            check(!DialogCoordinator.busy(),\"copy releases slot\");\n        });\n");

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
try {
  const file=path.join(temp,'runner.mjs'); writeFileSync(file,runner);
  const result=spawnSync(process.execPath,[file,'--group','updates'],{encoding:'utf8',timeout:90_000,maxBuffer:3*1024*1024});
  process.stdout.write(result.stdout||''); process.stderr.write(result.stderr||'');
  if(result.error)throw result.error;
  assert.equal(result.status,0,'production update flow regression failed');
} finally { rmSync(temp,{recursive:true,force:true}); }
