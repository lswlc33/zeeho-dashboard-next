package io.github.lswlc33.zeehowebnext;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Local, credential-bearing transfer format. Never log payloads or exception input. */
final class FullMigrationArchive {
    static int entryLimit(String path)throws IOException {if(path.equals("manifest.json"))return 1024*1024;String category=category(path);return path.startsWith("rides-v1/")||category.equals("diagnostics")?64*1024*1024:MAX_FILE;}
    /** Capture only pre-existing stages at process startup; later tasks cannot enter this set. */
    static File[] staleStages(File cache){File[] files=cache.listFiles(f->f.getName().matches("(?:full-export(?:-web)?|coui-migration)-[0-9a-f-]{36}"));return files==null?new File[0]:files;}
    static boolean clearStages(File[] stages){boolean ok=true;for(File f:stages)ok=clearStage(f)&&ok;return ok;}
    private static boolean clearStage(File f){boolean ok=true;if(f.isDirectory()&&!java.nio.file.Files.isSymbolicLink(f.toPath())){File[] files=f.listFiles();if(files==null)return false;for(File child:files)ok=clearStage(child)&&ok;}return (f.delete()||!f.exists())&&ok;}
    static final int VERSION = 1, MAX_FILE = 8 * 1024 * 1024, MAX_TOTAL = 256 * 1024 * 1024, MAX_ENTRIES = 2048;
    static final String SOURCE = "io.github.lswlc33.zeehowebnext", FORMAT = "zeeho-full-migration";
    static final Set<String> PREFS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "webnext_native", "webnext", "market_routes", "zeeho_cast", "zeeho_cast_learned",
        "inductive_diagnostics", "webnext_pending_events_v1", "webnext_keepalive", "root_supervisor",
        "native_boot_health", "release_trust_v1", "WebViewChromiumPrefs")));
    static boolean preferenceName(String name) { return PREFS.contains(name) || name.matches("vin_[0-9]+"); }
    private FullMigrationArchive() { }
    static final class FileBundle {
        final JSONObject manifest; final LinkedHashMap<String,File> entries;
        FileBundle(JSONObject m,LinkedHashMap<String,File> e){manifest=m;entries=e;}
    }
    static String sha(File file)throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[8192];
        try(InputStream in=new FileInputStream(file)){for(int n;(n=in.read(buffer))!=-1;)digest.update(buffer,0,n);}
        StringBuilder out=new StringBuilder();for(byte b:digest.digest())out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
    static void encodeFiles(LinkedHashMap<String,File> entries,File output,int rebind)throws Exception {
        JSONArray inventory=new JSONArray();long total=0;
        for(Map.Entry<String,File> entry:entries.entrySet()){
            File f=entry.getValue();if(!f.isFile()||java.nio.file.Files.isSymbolicLink(f.toPath())||f.length()>entryLimit(entry.getKey())||(total+=f.length())>MAX_TOTAL||inventory.length()>=MAX_ENTRIES-1)throw limit();
            inventory.put(new JSONObject().put("path",entry.getKey()).put("category",category(entry.getKey())).put("bytes",f.length()).put("sha256",sha(f)));
        }
        JSONObject m=new JSONObject().put("format",FORMAT).put("version",VERSION).put("sourcePackage",SOURCE).put("createdAt",System.currentTimeMillis()).put("rebindRequired",rebind).put("entries",inventory);
        try(FileOutputStream file=new FileOutputStream(output);ZipOutputStream zip=new ZipOutputStream(file)){
            // Avoid rejecting our own highly repetitive valid logs under the decoder ratio bound.
            zip.setLevel(Deflater.NO_COMPRESSION);write(zip,"manifest.json",m.toString().getBytes(StandardCharsets.UTF_8));byte[] buffer=new byte[8192];
            for(Map.Entry<String,File> entry:entries.entrySet()){
                ZipEntry e=new ZipEntry(entry.getKey());e.setTime(0);zip.putNextEntry(e);
                try(InputStream in=new FileInputStream(entry.getValue())){for(int n;(n=in.read(buffer))!=-1;)zip.write(buffer,0,n);}zip.closeEntry();
            }zip.finish();file.getFD().sync();
        }
        if(output.length()>MAX_TOTAL)throw limit();
    }
    static FileBundle decodeFiles(InputStream input,File stage)throws Exception {
        File archive=new File(stage,".source.zip");long copied=0;byte[] buffer=new byte[8192];
        try(FileOutputStream out=new FileOutputStream(archive)){
            for(int n;(n=input.read(buffer))!=-1;){if((copied+=n)>MAX_TOTAL)throw limit();out.write(buffer,0,n);}out.getFD().sync();
        }
        Map<String,long[]> declared=central(archive);LinkedHashMap<String,File> entries=new LinkedHashMap<>();long total=0;
        try(ZipFile zip=new ZipFile(archive)){
            Enumeration<? extends ZipEntry> all=zip.entries();
            while(all.hasMoreElements()){
                ZipEntry e=all.nextElement();String name=e.getName();long[] metadata=declared.get(name);
                if(metadata==null||e.isDirectory()||entries.containsKey(name))throw invalid();
                File file=new File(stage,name);if(!file.getCanonicalPath().startsWith(stage.getCanonicalPath()+File.separator))throw invalid();
                if(!file.getParentFile().isDirectory()&&!file.getParentFile().mkdirs())throw invalid();
                long size=0;
                try(InputStream in=zip.getInputStream(e);FileOutputStream out=new FileOutputStream(file)){
                    for(int n;(n=in.read(buffer))!=-1;){if((size+=n)>entryLimit(name)||(total+=n)>MAX_TOTAL)throw limit();out.write(buffer,0,n);}out.getFD().sync();
                }
                if(size!=metadata[0])throw invalid();entries.put(name,file);
            }
        }
        if(entries.size()!=declared.size()||!entries.containsKey("manifest.json"))throw invalid();
        JSONObject manifest;try(InputStream in=new FileInputStream(entries.remove("manifest.json"))){manifest=object(read(in,1024*1024),1024*1024);}
        requireKeys(manifest,"format","version","sourcePackage","createdAt","rebindRequired","entries");
        if(!FORMAT.equals(manifest.optString("format"))||manifest.optInt("version")!=VERSION||!SOURCE.equals(manifest.optString("sourcePackage"))
            ||!(manifest.opt("createdAt") instanceof Number)||manifest.optLong("createdAt")<0||manifest.optInt("rebindRequired",-1)<0)throw invalid();
        JSONArray rows=manifest.getJSONArray("entries");Set<String> seen=new HashSet<>();if(rows.length()!=entries.size())throw invalid();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);requireKeys(row,"path","category","bytes","sha256");String name=row.getString("path");File f=entries.get(name);
            if(!seen.add(name)||f==null||!category(name).equals(row.getString("category"))||!(row.opt("bytes") instanceof Number)||row.getLong("bytes")!=f.length()
                ||!row.getString("sha256").matches("[0-9a-f]{64}")||!row.getString("sha256").equals(sha(f)))throw invalid();
        }
        if(!seen.containsAll(Arrays.asList("panel.json","preferences.json","inductive.json","ride-scopes.json","web-data.json")))throw invalid();
        if(!archive.delete())throw invalid();new File(stage,"manifest.json").delete();return new FileBundle(manifest,entries);
    }
    private static Map<String,long[]> central(File archive)throws Exception {
        try(RandomAccessFile file=new RandomAccessFile(archive,"r")){
            int n=(int)Math.min(65557,file.length());byte[] tail=new byte[n];file.seek(file.length()-n);file.readFully(tail);int end=-1;
            for(int p=n-22;p>=0;p--)if(u32(tail,p)==0x06054b50L&&p+22+u16(tail,p+20)==n){end=p;break;}
            if(end<0||u16(tail,end+4)!=0||u16(tail,end+6)!=0||u16(tail,end+8)!=u16(tail,end+10))throw invalid();
            int count=u16(tail,end+10);long size=u32(tail,end+12),start=u32(tail,end+16),endOffset=file.length()-n+end;
            if(count<6||count>MAX_ENTRIES||size>1024*1024||start+size!=endOffset)throw invalid();
            byte[] central=new byte[(int)size];file.seek(start);file.readFully(central);
            Map<String,long[]> result=new LinkedHashMap<>();List<long[]> spans=new ArrayList<>();int p=0;long total=0;
            for(int i=0;i<count;i++){
                if(p+46>central.length||u32(central,p)!=0x02014b50L)throw invalid();
                int flags=u16(central,p+8),method=u16(central,p+10),nameLength=u16(central,p+28),extra=u16(central,p+30),comment=u16(central,p+32);
                long compressed=u32(central,p+20),plain=u32(central,p+24),attrs=u32(central,p+38),offset=u32(central,p+42);
                if(p+46+nameLength+extra+comment>central.length||nameLength==0||(flags&~0x808)!=0||(method!=0&&method!=8)||u16(central,p+34)!=0
                    ||(attrs>>>16&0xf000)==0xa000||(attrs>>>16&0xf000)==0x4000||plain>64L*1024*1024||compressed>MAX_TOTAL||plain>Math.max(1024,compressed*200)||(total+=plain)>MAX_TOTAL||offset>=start)throw limit();
                String name=utf8(Arrays.copyOfRange(central,p+46,p+46+nameLength));if(!name.equals("manifest.json"))category(name);
                if(result.put(name,new long[]{plain,compressed})!=null)throw invalid();
                byte[] local=new byte[30];file.seek(offset);file.readFully(local);int localExtra=u16(local,28);
                if(u32(local,0)!=0x04034b50L||u16(local,6)!=flags||u16(local,8)!=method||u16(local,26)!=nameLength||offset+30+nameLength+localExtra+compressed>start)throw invalid();
                byte[] localName=new byte[nameLength];file.readFully(localName);if(!name.equals(utf8(localName)))throw invalid();
                spans.add(new long[]{offset,offset+30+nameLength+localExtra+compressed});p+=46+nameLength+extra+comment;
            }
            if(p!=central.length)throw invalid();spans.sort(Comparator.comparingLong(a->a[0]));long last=0;
            for(long[] span:spans){if(span[0]<last)throw invalid();last=span[1];}return result;
        }
    }
    static String category(String name) throws IOException {
        if (name.equals("panel.json")) return "panel";
        if (name.equals("preferences.json")) return "preferences";
        if (name.equals("inductive.json")) return "inductive";
        if (name.equals("ride-scopes.json")) return "rides";
        if (name.equals("web-data.json") || name.matches("web-assets/blob-[0-9]{6}-part-[0-9]{6}[.]bin")) return "materials";
        if (name.matches("battery/hist-[0-9a-f]{16}[.]bin")) return "battery";
        if (name.matches("charge-history/(charge-[0-9a-f]{64}[.]json|floor[.]json)") || name.equals("charge_log.json")) return "charge";
        if (name.matches("rides-v1/[0-9a-f]{64}/[0-9a-f-]{36}[.]jsonl")) return "rides";
        if (name.matches("widget_car_custom_[0-9a-f]+[.]png")) return "widgets";
        if (name.matches("(app-log/journal[.]json|notify/notify_log[.]json|diagnostics/requests[.]json|capture-diag[.]log|bt-debug/frames-[0-9-]+[.]jsonl|inductive-key/journal-[0-9]+[.]jsonl|inductive-diagnostics/(run-[0-9a-f-]{36}[.]jsonl|exports/[0-9a-f-]{36}[.]json))")) return "diagnostics";
        throw invalid();
    }
    private static void write(ZipOutputStream zip,String name,byte[] bytes)throws IOException {
        ZipEntry e=new ZipEntry(name); e.setTime(0);zip.putNextEntry(e);zip.write(bytes);zip.closeEntry();
    }
    private static int u16(byte[]a,int p)throws IOException {if(p<0||p+2>a.length)throw invalid();return(a[p]&255)|((a[p+1]&255)<<8);}
    private static long u32(byte[]a,int p)throws IOException{return(u16(a,p)&65535L)|((u16(a,p+2)&65535L)<<16);}
    static byte[] read(InputStream in,int limit)throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];
        for(int n;(n=in.read(b))!=-1;){if(out.size()>limit-n)throw limit();out.write(b,0,n);}return out.toByteArray();
    }
    static JSONObject object(byte[] bytes,int limit)throws Exception {
        String s=utf8(bytes);AccountBackupCodec.parseStrict(s,limit,400_000);return new JSONObject(s);
    }
    static JSONArray array(byte[] bytes)throws Exception {String s=utf8(bytes);AccountBackupCodec.parseStrict(s,MAX_FILE,400_000);return new JSONArray(s);}
    static String utf8(byte[] bytes)throws IOException {try{return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();}catch(Exception e){throw invalid();}}
    static String sha(byte[] bytes)throws Exception {StringBuilder s=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
    static void requireKeys(JSONObject o,String...keys)throws IOException {Set<String>s=new HashSet<>(Arrays.asList(keys));if(o.length()!=s.size())throw invalid();for(Iterator<String>i=o.keys();i.hasNext();)if(!s.contains(i.next()))throw invalid();}
    static String scopeHash(String...parts)throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        for(String s:parts){byte[] b=s.getBytes(StandardCharsets.UTF_8);digest.update(ByteBuffer.allocate(4).putInt(b.length).array());digest.update(b);}
        StringBuilder out=new StringBuilder();for(byte b:digest.digest())out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
    }
    static IOException invalid(){return new IOException("MIGRATION_ARCHIVE_INVALID");}
    static IOException limit(){return new IOException("MIGRATION_ARCHIVE_LIMIT");}
}
