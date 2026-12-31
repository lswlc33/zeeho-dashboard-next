// Offline synthetic Android boundaries; no real account, provider, device, or network.
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const activity = readFileSync(path.join(source, 'CouiMainActivity.kt'), 'utf8');
const settings = readFileSync(path.join(source, 'CouiAppSettings.kt'), 'utf8');
assert.match(settings, /R\.string\.cu_export\)[\s\S]*confirmExport = true[\s\S]*AppLogExport\.export\(context\)/);
assert.match(activity, /override fun onActivityResult\(requestCode: Int, resultCode: Int, data: Intent\?\)[\s\S]*AppLogExport\.onActivityResult\(requestCode, resultCode, data\)/,
  'The real COUI launcher must forward legacy SAF results');
const fixtures = {
  'android/net/Uri.java': 'package android.net; public final class Uri { private final String value; private Uri(String value){this.value=value;} public static Uri parse(String value){return new Uri(value);} public String getScheme(){return java.net.URI.create(value).getScheme();} public String toString(){return value;} }',
  'android/content/ContentValues.java': 'package android.content; public final class ContentValues extends java.util.HashMap<String,Object> { public void put(String key,String value){super.put(key,value);} public void put(String key,Integer value){super.put(key,value);} }',
  'android/content/ContentResolver.java': 'package android.content; import android.net.Uri; import java.io.*; public class ContentResolver { public final java.util.List<String> events=new java.util.ArrayList<>(); public final ByteArrayOutputStream bytes=new ByteArrayOutputStream(); public boolean failClose, failPublish; public Uri insert(Uri uri,ContentValues values){events.add("insert"); if(!Integer.valueOf(1).equals(values.get("pending")))throw new AssertionError("not pending"); return Uri.parse("content://synthetic/log");} public OutputStream openOutputStream(Uri uri,String mode){events.add("open"); return new FilterOutputStream(bytes){public void close()throws IOException{events.add("close"); if(failClose)throw new IOException("synthetic close failure"); super.close();}};} public int update(Uri uri,ContentValues values,String where,String[] args){events.add("publish"); return failPublish?0:1;} public int delete(Uri uri,String where,String[] args){events.add("delete");return 1;} }',
  'android/content/Context.java': 'package android.content; public class Context { public final ContentResolver resolver=new ContentResolver(); public Context getApplicationContext(){return this;} public ContentResolver getContentResolver(){return resolver;} }',
  'android/content/Intent.java': 'package android.content; import android.net.Uri; public class Intent { public static final String ACTION_CREATE_DOCUMENT="create",CATEGORY_OPENABLE="open",EXTRA_TITLE="title"; private Uri data; public Intent(){} public Intent(String action){} public Intent addCategory(String value){return this;} public Intent setType(String value){return this;} public Intent putExtra(String key,Object value){return this;} public Intent setData(Uri value){data=value;return this;} public Uri getData(){return data;} }',
  'android/app/Activity.java': 'package android.app; import android.content.*; public class Activity extends Context { public static final int RESULT_OK=-1, RESULT_CANCELED=0; public java.util.function.IntConsumer result; public void runOnUiThread(Runnable task){task.run();} public void startActivityForResult(Intent intent,int request){if(result==null)throw new IllegalStateException("synthetic picker unavailable");result.accept(request);} }',
  'android/os/Build.java': 'package android.os; public final class Build { public static final class VERSION { public static int SDK_INT=29; } }',
  'android/os/Environment.java': 'package android.os; public final class Environment { public static final String DIRECTORY_DOWNLOADS="Download"; }',
  'android/provider/MediaStore.java': 'package android.provider; import android.net.Uri; public final class MediaStore { public static final class MediaColumns { public static final String DISPLAY_NAME="name",MIME_TYPE="mime",RELATIVE_PATH="path",IS_PENDING="pending"; } public static final class Downloads { public static final Uri EXTERNAL_CONTENT_URI=Uri.parse("content://synthetic/downloads"); } }',
  'android/provider/DocumentsContract.java': 'package android.provider; import android.net.Uri; import android.content.ContentResolver; public final class DocumentsContract { public static final String EXTRA_INITIAL_URI="initial"; public static String getDocumentId(Uri uri){return "primary:Download/synthetic.txt";} public static boolean deleteDocument(ContentResolver resolver,Uri uri){return resolver.delete(uri,null,null)==1;} }',
  'org/json/JSONObject.java': 'package org.json; public final class JSONObject { private final java.util.Map<String,Object> fields=new java.util.LinkedHashMap<>(); public JSONObject put(String key,Object value){fields.put(key,value);return this;} public String toString(){StringBuilder out=new StringBuilder("{"); for(java.util.Map.Entry<String,Object> item:fields.entrySet()){if(out.length()>1)out.append(",");out.append((char)34).append(item.getKey()).append((char)34).append(":");Object value=item.getValue();if(value instanceof String)out.append((char)34).append(value).append((char)34);else out.append(value);}return out.append("}").toString();} }',
  'io/github/lswlc33/zeehowebnext/AppLog.java': 'package io.github.lswlc33.zeehowebnext; import android.content.Context; public final class AppLog { public static final String TEXT="synthetic redacted diagnostic metadata"; public static String exportText(Context context){return TEXT;} public static String sanitize(String text){return text;} }',
  'io/github/lswlc33/zeehowebnext/MeterSampleLog.java': 'package io.github.lswlc33.zeehowebnext; final class MeterSampleLog { static void validate(String text) { throw new AssertionError("Unexpected meter sample export"); } }',
};
const temp = mkdtempSync(path.join(tmpdir(), 'coui-log-export-'));
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const inputs = [];
  for (const [name, text] of Object.entries(fixtures)) {
    const file = path.join(temp, name); mkdirSync(path.dirname(file), { recursive: true }); writeFileSync(file, text); inputs.push(file);
  }
  const executable = name => process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', name + (process.platform === 'win32' ? '.exe' : '')) : name;
  const commands = [
    [executable('javac'), ['-encoding', 'UTF-8', '-d', classes, ...inputs, path.join(source, 'AppLogExport.java'), path.join(root, 'test/CouiLogExportContract.java')]],
    [executable('java'), ['-Dfile.encoding=UTF-8', '-cp', classes, 'io.github.lswlc33.zeehowebnext.CouiLogExportContract']],
  ];
  for (const [command, args] of commands) {
    const result = spawnSync(command, args, { encoding: 'utf8', timeout: 60000, maxBuffer: 1024 * 1024 });
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Production log exporter contract failed');
  }
  console.log('COUI launcher SAF forwarding source contract PASS');
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep)); rmSync(temp, { recursive: true, force: true });
}
