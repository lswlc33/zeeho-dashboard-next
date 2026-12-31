// Offline production UpdateChecker Java + synthetic Android/HTTP/shared-policy boundaries.
// The common policy is tested separately by its owner; this contract tests Android routing and safety.
import assert from 'node:assert/strict';
import {readFileSync, writeFileSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const read=name=>readFileSync(path.join(source,name),'utf8');
const updater=read('UpdateChecker.java'), host=read('AndroidProfileHostPort.kt');
const build=readFileSync(path.join(root,'app-shell/webnext/build.gradle.kts'),'utf8');
assert.match(build,/environmentVariable\("GITHUB_ACTIONS"\)\.orNull == "true" &&\s*providers\.environmentVariable\("RELEASE_CHANNEL"\)\.orNull == "prerelease"/);
for(const name of ['UPDATE_CHANNEL','CI_RUN_ID','CI_RUN_ATTEMPT','CI_COMMIT'])assert.ok(build.includes('"'+name+'"'));
for(const name of ['GITHUB_RUN_ID','GITHUB_RUN_ATTEMPT','GITHUB_SHA'])assert.ok(build.includes('environmentVariable("'+name+'")'));
assert.match(build,/UPDATE_CHANNEL", javaString\(if \(ciUpdates\) "ci" else "repository"\)/);
assert.match(host,/ciChannel = UpdateChecker\.isCiChannel\(\)/);
assert.match(host,/releasePage = answer\.optString\("releasePage"\)/);
assert.match(host,/override suspend fun openUpdateRelease\(\): Boolean/);
assert.match(host,/withContext\(Dispatchers\.Main\.immediate\)/);
assert.match(host,/checkedReleaseEpoch != RemoteSources\.lineEpoch\(\)/);
assert.match(host,/host\.startActivity\(Intent\(Intent\.ACTION_VIEW, Uri\.parse\(page\)\)\)/);
assert.match(read('CouiUpdateCard.kt'),/if \(!ciChannel\) item \{ ArrowPreference/);
assert.match(read('CouiSystemDialogs.kt'),/if \(UpdateChecker\.isCiChannel\(\)\) \{\s*dispose\(\)\s*startFromSelectedSource\(candidate\.metadata\)/);
assert.match(updater,/newDecoder\(\)/);
assert.match(updater,/getPackageArchiveInfo\(apk\.getAbsolutePath\(\), flags\)/);
assert.match(updater,/sameSigners\(/);
assert.match(updater,/UpdateProvider\.validatePinned\(activity, token\.apk, token\.installUri\)/);
let runner=readFileSync(path.join(root,'test/run-coui-runtime-regressions.mjs'),'utf8');
function replace(a,b){assert.ok(runner.includes(a),'fixture anchor missing: '+a);runner=runner.replace(a,b);}
replace("import jsonStubs from './CouiMigrationJsonStubs.mjs';",'import jsonStubs from '+JSON.stringify(new URL('./CouiMigrationJsonStubs.mjs',import.meta.url).href)+';');
replace("import { applyCiUpdateStubs } from './CiUpdateTestStubs.mjs';",'import { applyCiUpdateStubs } from '+JSON.stringify(new URL('./CiUpdateTestStubs.mjs',import.meta.url).href)+';');
replace("const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');",'const root = '+JSON.stringify(root)+';');
replace('class BuildConfig { static final boolean DEBUG=true; static final String APPLICATION_ID="io.github.lswlc33.zeehocoui"; }',
'class BuildConfig { static final boolean DEBUG=true; static final String APPLICATION_ID="io.github.lswlc33.zeehocoui", VERSION_NAME="fixture"; static String UPDATE_CHANNEL="repository"; static long CI_RUN_ID=100; static int CI_RUN_ATTEMPT=1; }');
replace('    public String getPackageName() { return "io.github.lswlc33.zeehocoui"; }',
'    public static String packageName="io.github.lswlc33.zeehocoui"; public String getPackageName() { return packageName; }');
replace('    public int versionCode=1; public String versionName="0.1.0",packageName="io.github.lswlc33.zeehocoui";',
'    public int versionCode=1; public String versionName="0.1.0",packageName="io.github.lswlc33.zeehocoui"; public Signature[] signatures={new Signature("current")}; public SigningInfo signingInfo=new SigningInfo();');
replace('    public PackageInfo getPackageArchiveInfo(String name,int flags) { throw new AssertionError("不读取真实 APK"); }',
'    public static final int GET_SIGNING_CERTIFICATES=1,GET_SIGNATURES=2; public static PackageInfo archive; public PackageInfo getPackageArchiveInfo(String name,int flags) { return archive; }');
replace('    static java.net.HttpURLConnection open(java.net.URL url,String alias) { throw new AssertionError("offline regression forbids HTTP"); }',
String.raw`    static final List<URL> urls=new java.util.concurrent.CopyOnWriteArrayList<>();
    static final Queue<Reply> replies=new java.util.concurrent.ConcurrentLinkedQueue<>();
    static int disconnected; static boolean cancelRead,epochRead; static long advertised=-1;
    record Reply(byte[] body,int status) {}
    static void reset(){urls.clear();replies.clear();disconnected=0;cancelRead=false;epochRead=false;advertised=-1;}
    static void body(String body){replies.add(new Reply(body.getBytes(java.nio.charset.StandardCharsets.UTF_8),200));}
    static java.net.HttpURLConnection open(java.net.URL url,String alias) throws IOException {
        if(!url.toString().startsWith("https://api.github.com/repos/lswlc33/zeeho-dashboard-next/releases?per_page=100&page="))
            throw new AssertionError("CI metadata must use fixed API");
        urls.add(url); Reply reply=replies.poll(); if(reply==null)throw new AssertionError("unexpected page");
        return new HttpURLConnection(url){
            public void connect(){} public boolean usingProxy(){return false;} public void disconnect(){disconnected++;}
            public int getResponseCode(){if(getInstanceFollowRedirects())throw new AssertionError("API redirects enabled");return reply.status();}
            public long getContentLengthLong(){return advertised;}
            public InputStream getInputStream(){return new ByteArrayInputStream(reply.body()){
                public synchronized int read(byte[] b,int off,int len){
                    int count=super.read(b,off,len); if(cancelRead)Thread.currentThread().interrupt();
                    if(epochRead){epochRead=false;RemoteSources.epoch++;} return count;
                }
            };}
        };
    }`);
replace('public class ClipboardManager { public void setPrimaryClip(ClipData data) {} }',
'public class ClipboardManager { public static int copies; public void setPrimaryClip(ClipData data) { copies++; } }');
const extraStubs={
'android/content/pm/Signature.java':String.raw`package android.content.pm; public class Signature { final String value; public Signature(String v){value=v;} public boolean equals(Object o){return o instanceof Signature && value.equals(((Signature)o).value);} public int hashCode(){return value.hashCode();} }`,
'android/content/pm/SigningInfo.java':String.raw`package android.content.pm; public class SigningInfo { public Signature[] signers={new Signature("current")}; public Signature[] getApkContentsSigners(){return signers;} }`,
'io/github/lswlc33/zeehocoui/updates/CiUpdatePlatform.java':'package io.github.lswlc33.zeehocoui.updates; public enum CiUpdatePlatform { ANDROID, IOS }',
'io/github/lswlc33/zeehocoui/updates/CiReleaseCandidate.java':String.raw`package io.github.lswlc33.zeehocoui.updates;
public class CiReleaseCandidate {
    final long code,run,size; final int attempt; final String hash,name;
    public CiReleaseCandidate(long c,long r,int a,long s,String h,String n){code=c;run=r;attempt=a;size=s;hash=h;name=n;}
    public long getVersionCode(){return code;} public long getRunId(){return run;} public int getRunAttempt(){return attempt;}
    public long getSizeBytes(){return size;} public String getSha256(){return hash;} public String getVersionName(){return name;}
    public String getNotes(){return "fixture notes";} public String getCommit(){return "a".repeat(40);}
    public String getAssetName(){return "fixture.apk";}
    public String getAssetUrl(){return "https://github.com/lswlc33/zeeho-dashboard-next/releases/download/android-prerelease-v1-build"+code+"-aaaaaaa-"+run+"-"+attempt+"/fixture.apk";}
    public String getReleaseUrl(){return "https://github.com/lswlc33/zeeho-dashboard-next/releases/tag/android-prerelease-v1-build"+code+"-aaaaaaa-"+run+"-"+attempt;}
}`,
'io/github/lswlc33/zeehocoui/updates/CiReleasePolicy.java':String.raw`package io.github.lswlc33.zeehocoui.updates;
import org.json.*;
/** Synthetic seam: strict real release parsing is covered by common policy tests, not duplicated here. */
public final class CiReleasePolicy {
    public static final CiReleasePolicy INSTANCE=new CiReleasePolicy();
    public static final String API_URL="https://api.github.com/repos/lswlc33/zeeho-dashboard-next/releases";
    public CiReleaseCandidate select(String body,CiUpdatePlatform platform){
        if(platform!=CiUpdatePlatform.ANDROID)throw new AssertionError("wrong platform");
        JSONArray rows=new JSONArray(body); CiReleaseCandidate best=null;
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i); if(row==null||!row.optString("platform").equals("android"))continue;
            CiReleaseCandidate c=new CiReleaseCandidate(row.optLong("code"),row.optLong("run"),row.optInt("attempt"),
                row.optLong("size"),row.optString("sha256"),row.optString("name"));
            if(best==null||isNewer(c,best.getVersionCode(),best.getRunId(),best.getRunAttempt()))best=c;
        } return best;
    }
    public boolean isNewer(CiReleaseCandidate c,long code,long run,int attempt){return c.getVersionCode()>code||c.getVersionCode()==code&&(c.getRunId()>run||c.getRunId()==run&&c.getRunAttempt()>attempt);}
}`,
};
const tests=String.raw`
    static String ciPage(long code,long run,int attempt,int count) {
        org.json.JSONArray rows=new org.json.JSONArray();
        rows.put(new JSONObject().put("platform","android").put("code",code).put("name","0.1.0")
            .put("run",run).put("attempt",attempt).put("size",3).put("sha256","0".repeat(64)));
        for(int i=1;i<count;i++)rows.put(new JSONObject()); return rows.toString();
    }
    static JSONObject ciQuery(Activity host,String... pages) throws Exception {
        NetworkHttp.reset();for(String page:pages)NetworkHttp.body(page);
        return new JSONObject(worker(()->UpdateChecker.queryProfileCard(host)));
    }
    static UpdateChecker.Metadata ciMetadata(Context host) throws Exception {
        Class<?> type=Class.forName(UpdateChecker.class.getName()+"$RequestToken");
        var constructor=type.getDeclaredConstructor(Context.class);constructor.setAccessible(true);Object token=constructor.newInstance(host);
        var method=UpdateChecker.class.getDeclaredMethod("fetchMetadata",type,String.class);method.setAccessible(true);
        try {return (UpdateChecker.Metadata)method.invoke(null,token,null);}catch(java.lang.reflect.InvocationTargetException failure){throw (Exception)failure.getCause();}
    }
    static void ciTests() throws Exception {
        BuildConfig.UPDATE_CHANNEL="ci";
        Activity host=new Activity();
        test("CI fixed API and same-code newer run",()->{
            JSONObject result=ciQuery(host,ciPage(1,101,1,1));
            check(result.optBoolean("ok")&&result.optBoolean("hasUpdate"),"same code newer run must update");
            check(result.optBoolean("ciChannel")&&result.optString("releasePage").contains("-101-1"),"selected release link");
            check(NetworkHttp.urls.size()==1&&NetworkHttp.disconnected==1,"fixed page fetched and disconnected");
            check(update("latestMetadata")==null,"profile query never publishes installable metadata");
            check(!UpdateChecker.setPreferredApkSource(host,"cf")&&UpdateChecker.preferredApkSource(host).equals("ci"),"CI source immutable");
            check(new JSONObject(UpdateChecker.sourcesJson(host)).getJSONArray("sources").length()==0,"no CI mirror choices");
        });
        test("CI maximum tuple across pages",()->{
            JSONObject result=ciQuery(host,ciPage(1,500,2,100),ciPage(1,700,3,1));
            check(result.optString("releasePage").endsWith("-700-3"),"later page candidate wins");
            check(NetworkHttp.urls.size()==2,"100 rows fetch next page");
            result=ciQuery(host,ciPage(2,1,1,100),ciPage(1,900,9,1));
            check(result.optLong("latestCode")==2,"versionCode precedes run order");
        });
        test("CI current run attempt and lower version boundaries",()->{
            check(!ciQuery(host,ciPage(1,100,1,1)).optBoolean("hasUpdate"),"same run not newer");
            check(ciQuery(host,ciPage(1,100,2,1)).optBoolean("hasUpdate"),"rerun attempt updates");
            check(!ciQuery(host,ciPage(1,99,99,1)).optBoolean("hasUpdate"),"older run rejected");
        });
        test("CI bounded ten pages",()->{
            String[] pages=new String[10];for(int i=0;i<10;i++)pages[i]=ciPage(1,101+i,1,100);
            JSONObject result=ciQuery(host,pages);
            check(result.optString("releasePage").endsWith("-110-1")&&NetworkHttp.urls.size()==10,"bounded maximum selected");
        });
        test("CI empty unrelated malformed and failed envelopes",()->{
            JSONObject empty=ciQuery(host,"[]");check(empty.optBoolean("ok")&&!empty.optBoolean("hasUpdate"),"empty valid no update");
            JSONObject ios=ciQuery(host,"[{\"platform\":\"ios\",\"code\":99}]");check(ios.optBoolean("ok")&&!ios.optBoolean("hasUpdate"),"no iOS candidate");
            check(!ciQuery(host,"{}").optBoolean("ok"),"malformed envelope reports failure");
            check(!ciQuery(host,ciPage(1,101,1,100),"{}").optBoolean("ok"),"malformed later page cannot publish earlier candidate");
            check(!ciQuery(host,ciPage(1,101,1,101)).optBoolean("ok"),"over 100 records rejected");
            NetworkHttp.reset();NetworkHttp.replies.add(new NetworkHttp.Reply("[]".getBytes(),302));
            check(!new JSONObject(worker(()->UpdateChecker.queryProfileCard(host))).optBoolean("ok"),"HTTP redirect is failure");
        });
        test("CI byte limit and cancellation during read",()->{
            NetworkHttp.reset();NetworkHttp.body(" ".repeat(2*1024*1024+1));
            check(!new JSONObject(worker(()->UpdateChecker.queryProfileCard(host))).optBoolean("ok"),"stream byte limit enforced");
            NetworkHttp.reset();NetworkHttp.body("[]");NetworkHttp.advertised=2*1024*1024+1;
            check(!new JSONObject(worker(()->UpdateChecker.queryProfileCard(host))).optBoolean("ok"),"declared byte limit enforced");
            NetworkHttp.reset();NetworkHttp.body(ciPage(1,101,1,1));NetworkHttp.cancelRead=true;
            check(!new JSONObject(worker(()->UpdateChecker.queryProfileCard(host))).optBoolean("ok"),"interrupted page read fails");
            NetworkHttp.reset();NetworkHttp.body(ciPage(1,101,1,1));NetworkHttp.epochRead=true;
            check(!new JSONObject(worker(()->UpdateChecker.queryProfileCard(host))).optBoolean("ok"),"late line epoch rejected");
        });
        test("CI release redirect host guard",()->{
            String asset="https://github.com/lswlc33/zeeho-dashboard-next/releases/download/tag/app.apk";
            String cdn="https://release-assets.githubusercontent.com/github-production-release-asset-123/fixture?token=public-fixture";
            check(UpdateChecker.ciRedirectTarget(asset,cdn).equals(cdn),"GitHub asset CDN redirect allowed");
            String modern="https://release-assets.githubusercontent.com/github-production-release-asset/123/fixture?token=public-fixture";
            check(UpdateChecker.ciRedirectTarget(asset,modern).equals(modern),"current GitHub asset path allowed");
            for(String target:new String[]{"https://ghfast.top/app.apk","http://release-assets.githubusercontent.com/github-production-release-asset-1/a","https://github.com/other/repo/releases/download/a/b.apk","https://user@release-assets.githubusercontent.com/github-production-release-asset-1/a","https://release-assets.githubusercontent.com/github-production-release-asset-1/../escape"}){
                boolean rejected=false;try{UpdateChecker.ciRedirectTarget(asset,target);}catch(java.io.IOException expected){rejected=true;}check(rejected,"untrusted redirect rejected");
            }
        });
        test("CI package signature bytes and hash are checked before install",()->{
            NetworkHttp.reset();NetworkHttp.body(ciPage(1,101,1,1));UpdateChecker.Metadata metadata=ciMetadata(host);
            check(UpdateChecker.composeUpdateAvailable(host,metadata),"native same-code candidate available");
            check(UpdateChecker.hasUpdateSource(metadata,"ci")&&!UpdateChecker.hasUpdateSource(metadata,"cf"),"only selected CI asset source");
            android.content.Context.packageName="io.github.lswlc33.zeehocoui.test";
            check(!UpdateChecker.composeUpdateAvailable(host,metadata),"test package cannot install production CI package");
            JSONObject checkOnly=ciQuery(host,ciPage(1,101,1,1));check(checkOnly.optBoolean("hasUpdate")&&!checkOnly.optBoolean("samePackage"),"test package can check official metadata");
            android.content.Context.packageName="io.github.lswlc33.zeehocoui";
            java.io.File file=java.io.File.createTempFile("ci-apk-fixture-",".apk");
            try{
                java.nio.file.Files.write(file.toPath(),new byte[]{1,2,3});
                var verify=UpdateChecker.class.getDeclaredMethod("verify",Activity.class,java.io.File.class,UpdateChecker.Metadata.class);verify.setAccessible(true);
                android.content.pm.PackageManager.archive=new android.content.pm.PackageInfo();
                metadata.sha256="039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81";
                check(verify.invoke(null,host,file,metadata)==null,"same code newer run passes only verified bytes and signer");
                android.content.pm.PackageManager.archive.packageName="other.package";check(verify.invoke(null,host,file,metadata)!=null,"wrong package rejected");
                android.content.pm.PackageManager.archive.packageName=host.getPackageName();
                android.content.pm.PackageManager.archive.signingInfo.signers=new android.content.pm.Signature[]{new android.content.pm.Signature("other")};
                check(verify.invoke(null,host,file,metadata)!=null,"wrong signature rejected");
                android.content.pm.PackageManager.archive.signingInfo.signers=new android.content.pm.Signature[]{new android.content.pm.Signature("current")};
                metadata.bytes=2;check(verify.invoke(null,host,file,metadata)!=null,"wrong size rejected");metadata.bytes=3;
                metadata.sha256="0".repeat(64);check(verify.invoke(null,host,file,metadata)!=null,"wrong SHA rejected");
            }finally{file.delete();android.content.pm.PackageManager.archive=null;}
        });
        BuildConfig.UPDATE_CHANNEL="repository";
        test("repository manifest route remains unchanged",()->{
            RemoteSources.manifest="{\"versionCode\":2,\"versionName\":\"0.1.2\",\"packageName\":\"io.github.lswlc33.zeehocoui\"}";
            NetworkHttp.reset(); JSONObject result=new JSONObject(worker(()->UpdateChecker.queryProfileCard(host)));
            check(result.optBoolean("ok")&&result.optBoolean("hasUpdate")&&!result.optBoolean("ciChannel"),"ordinary build uses manifest");
            check(NetworkHttp.urls.isEmpty()&&UpdateChecker.preferredApkSource(host).equals("cf"),"ordinary build retains default source");
        });
    }
`;
replace('    static void updateTests() throws Exception {',tests+'\n    static void updateTests() throws Exception {');
replace('if(group.equals("all")||group.equals("updates"))updateTests();','if(group.equals("all")||group.equals("updates")){updateTests();ciTests();}');
replace('  for (const [name, text] of Object.entries(stubs)) put(name, text);',
'  for (const [name, text] of Object.entries(stubs)) put(name, text);\n  for (const [name, text] of Object.entries('+JSON.stringify(extraStubs)+')) put(name, text);');
const temp=mkdtempSync(path.join(tmpdir(),'coui-ci-android-'));
try{
    const file=path.join(temp,'runner.mjs');writeFileSync(file,runner);
    const result=spawnSync(process.execPath,[file,'--group','updates'],{encoding:'utf8',timeout:90000,maxBuffer:2*1024*1024});
    if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);
    if(result.error)throw result.error;assert.equal(result.status,0,'production Android CI update contract failed');
}finally{rmSync(temp,{recursive:true,force:true});}
console.log('PASS: Android CI build gate/profile/native source controls; production Java routing, pagination, byte limits, cancellation and APK safety; no network, Gradle, ADB or installation');
