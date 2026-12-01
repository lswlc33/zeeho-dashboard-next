package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Durable category/scope tombstones; independent of UI epochs and monitor leases. */
final class HistoryClear {
    private static final Object LOCK = new Object();
    private static final Map<String, Properties> roots = new HashMap<>();
    static final class Mark {
        final String key; final long clearedAt;
        Mark(String key, long at) { this.key=key; clearedAt=at; }
    }
    private static File file(Context c) { return new File(c.getFilesDir(), "battery-clear.properties"); }
    private static Properties state(Context c) throws IOException {
        String root=file(c).getAbsolutePath(); Properties p=roots.get(root);
        if(p==null) {
            p=new Properties(); File f=file(c);
            if(Files.isSymbolicLink(f.toPath())) throw new IOException("unsafe_clear_path");
            if(f.exists()) try(InputStream in=new FileInputStream(f)) { p.load(in); }
            roots.put(root,p);
        }
        return p;
    }
    private static long at(Properties p,String key) {
        return Math.max(Long.parseLong(p.getProperty("*","0")),Long.parseLong(p.getProperty(key,"0")));
    }
    static Mark capture(Context c,String key,long requestAt,long sampleAt) {
        synchronized(LOCK) { try {
            long at=at(state(c),key);
            if(at>0 && (requestAt<=at || sampleAt<=at)) return null;
            return new Mark(key,at);
        } catch(Exception unavailable) { return null; } }
    }
    static boolean commit(Context c,Mark mark,Runnable action) {
        if(mark==null)return false;
        synchronized(LOCK) { try {
            if(at(state(c),mark.key)!=mark.clearedAt)return false;
            action.run(); return true;
        } catch(Exception unavailable) { return false; } }
    }
    static void advance(Context c,String key) throws IOException {
        synchronized(LOCK) {
            Properties old=state(c), next=new Properties(); next.putAll(old);
            long now=Math.max(System.currentTimeMillis(),at(old,key==null?"*":key)+1);
            next.setProperty(key==null?"*":key,Long.toString(now));
            File target=file(c); File staged=Files.createTempFile(c.getFilesDir().toPath(),"history-clear-",".new").toFile();
            try {
                try(FileOutputStream out=new FileOutputStream(staged)) { next.store(out,"History clear watermarks");out.getFD().sync(); }
                Files.move(staged.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                roots.put(target.getAbsolutePath(),next);
            } finally { staged.delete(); }
        }
    }
    static boolean after(Context c,String key,long time) { return capture(c,key,time,time)!=null; }

    // ChargeLog serializes clears and ledger publication with HISTORY_IO. The cache is
    // loaded outside identity locks; immutable snapshots make admission a memory-only read.
    private static final Map<File, Properties> chargeRoots = new java.util.concurrent.ConcurrentHashMap<>();
    private static File chargeFile(Context c) { return new File(c.getFilesDir(), "charge-clear.properties"); }

    static void prepareCharge(Context c) {
        File f = chargeFile(c);
        if (chargeRoots.containsKey(f)) return;
        try {
            if (Files.isSymbolicLink(f.toPath())) throw new IOException("unsafe_charge_clear_path");
            Properties p = new Properties();
            if (f.exists()) try (InputStream in = new FileInputStream(f)) { p.load(in); }
            chargeRoots.putIfAbsent(f, p);
        } catch (Exception unavailable) { /* No readable state: admission fails closed. */ }
    }

    static long chargeWatermark(Context c, String key) {
        Properties p = chargeRoots.get(chargeFile(c));
        if (p == null) return -1;
        try { return at(p, key); }
        catch (NumberFormatException invalid) { return -1; }
    }

    static Mark captureCharge(Context c, String key, long requestAt, long sampleAt) {
        long clearedAt = chargeWatermark(c, key);
        if (clearedAt < 0 || (clearedAt > 0 && (requestAt <= clearedAt || sampleAt <= clearedAt))) return null;
        return new Mark(key, clearedAt);
    }

    static boolean chargeCurrent(Context c, Mark mark) {
        return mark != null && chargeWatermark(c, mark.key) == mark.clearedAt;
    }

    static void advanceCharge(Context c, String key) throws IOException {
        prepareCharge(c);
        File target = chargeFile(c);
        Properties old = chargeRoots.get(target), next = new Properties();
        String scope = key == null ? "*" : key;
        long previous = chargeWatermark(c, scope);
        if (old == null || previous < 0) throw new IOException("invalid_charge_clear");
        next.putAll(old);
        next.setProperty(scope, Long.toString(Math.max(System.currentTimeMillis(), previous + 1)));
        File staged = Files.createTempFile(c.getFilesDir().toPath(), "charge-clear-", ".new").toFile();
        try {
            try (FileOutputStream out = new FileOutputStream(staged)) {
                next.store(out, "Charge history clear watermarks");
                out.getFD().sync();
            }
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            chargeRoots.put(target, next);
        } finally { staged.delete(); }
    }
}
