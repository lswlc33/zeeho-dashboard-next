// Shared Java boundary additions required by the Android CI updater.
const ciStubs = {
  "android/content/pm/Signature.java": String.raw`package android.content.pm; public class Signature {
    private final String value; public Signature(String value) { this.value=value; }
    @Override public boolean equals(Object other) { return other instanceof Signature && value.equals(((Signature)other).value); }
    @Override public int hashCode() { return value.hashCode(); }
}
`,
  "android/content/pm/SigningInfo.java": String.raw`package android.content.pm;
public class SigningInfo {
    public Signature[] signers={new Signature("current")};
    public Signature[] getApkContentsSigners() { return signers; }
}
`,
  "io/github/lswlc33/zeehocoui/updates/CiUpdatePlatform.java": String.raw`package io.github.lswlc33.zeehocoui.updates;
public enum CiUpdatePlatform { ANDROID, IOS }
`,
  "io/github/lswlc33/zeehocoui/updates/CiReleaseCandidate.java": String.raw`package io.github.lswlc33.zeehocoui.updates;
public class CiReleaseCandidate {
    private final long code, run, size; private final int attempt;
    private final String hash, name, notes, assetUrl, releaseUrl;
    public CiReleaseCandidate(long code,long run,int attempt,long size,String hash,String name) {
        this.code=code; this.run=run; this.attempt=attempt; this.size=size; this.hash=hash; this.name=name;
        this.notes="fixture notes";
        this.assetUrl="https://github.com/lswlc33/zeeho-dashboard-next/releases/download/fixture/app.apk";
        this.releaseUrl="https://github.com/lswlc33/zeeho-dashboard-next/releases/tag/fixture";
    }
    public long getVersionCode() { return code; }
    public String getVersionName() { return name; }
    public long getRunId() { return run; }
    public int getRunAttempt() { return attempt; }
    public String getCommit() { return "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"; }
    public String getAssetName() { return "fixture.apk"; }
    public String getAssetUrl() { return assetUrl; }
    public String getReleaseUrl() { return releaseUrl; }
    public String getSha256() { return hash; }
    public long getSizeBytes() { return size; }
    public String getNotes() { return notes; }
}
`,
  "io/github/lswlc33/zeehocoui/updates/CiReleasePolicy.java": String.raw`package io.github.lswlc33.zeehocoui.updates;
public final class CiReleasePolicy {
    public static final CiReleasePolicy INSTANCE=new CiReleasePolicy();
    public static final String API_URL="https://api.github.com/repos/lswlc33/zeeho-dashboard-next/releases";
    public CiReleaseCandidate select(String body,CiUpdatePlatform platform) {
        throw new IllegalStateException("CI policy boundary is not exercised by repository tests");
    }
    public boolean isNewer(CiReleaseCandidate candidate,long code,long run,int attempt) {
        return candidate.getVersionCode()>code || candidate.getVersionCode()==code &&
            (candidate.getRunId()>run || candidate.getRunId()==run && candidate.getRunAttempt()>attempt);
    }
}
`
};

function applyCiUpdateStubs(stubs) {
  const boundaryPath="io/github/lswlc33/zeehowebnext/Boundaries.java";
  const oldBuild='class BuildConfig { static final boolean DEBUG=true; static final String APPLICATION_ID="io.github.lswlc33.zeehocoui"; }';
  const newBuild='class BuildConfig { static final boolean DEBUG=true; static final String APPLICATION_ID="io.github.lswlc33.zeehocoui", VERSION_NAME="fixture"; static String UPDATE_CHANNEL="repository", CI_COMMIT=""; static long CI_RUN_ID=100; static int CI_RUN_ATTEMPT=1; }';
  const boundary=stubs[boundaryPath];
  if(typeof boundary!=="string") throw new Error("CI fixture BuildConfig anchor missing");
  if(boundary.includes(oldBuild)) stubs[boundaryPath]=boundary.replace(oldBuild,newBuild);
  const packageInfoPath="android/content/pm/PackageInfo.java";
  const packageInfo=stubs[packageInfoPath];
  if(typeof packageInfo!=="string" || !packageInfo.includes("public class PackageInfo {")) throw new Error("CI fixture PackageInfo anchor missing");
  if(!packageInfo.includes("signatures")) stubs[packageInfoPath]=packageInfo.replace("public class PackageInfo {",
     "public class PackageInfo { public Signature[] signatures={new Signature(\"current\")}; public SigningInfo signingInfo=new SigningInfo();");
  const packageManagerPath="android/content/pm/PackageManager.java";
  const packageManager=stubs[packageManagerPath];
  if(typeof packageManager!=="string" || !packageManager.includes("public class PackageManager {")) throw new Error("CI fixture PackageManager anchor missing");
  if(!packageManager.includes("GET_SIGNING_CERTIFICATES")) stubs[packageManagerPath]=packageManager
    .replace("public class PackageManager {",
      "public class PackageManager { public static final int GET_SIGNING_CERTIFICATES=1,GET_SIGNATURES=2; public static PackageInfo archive;")
    .replace("public PackageInfo getPackageArchiveInfo(String name,int flags) { throw new AssertionError(\"不读取真实 APK\"); }",
      "public PackageInfo getPackageArchiveInfo(String name,int flags) { return archive; }");
  // The dedicated CI wrapper supplies richer HTTP and policy stubs after this loop.
  const dedicated=boundary.includes("static final List<URL> urls=new java.util.concurrent.CopyOnWriteArrayList<>");
  if(!dedicated) for(const [name,text] of Object.entries(ciStubs)) stubs[name]=text;
  return stubs;
}

export { applyCiUpdateStubs };
export default ciStubs;
