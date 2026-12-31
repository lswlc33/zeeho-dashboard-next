package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Looper;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * 本 App 安装实例自己的感应钥匙 phoneid；不读取官方 App 或系统设备标识。
 * 同一 App 的所有车辆共用一个 ID，否则每次换车会悄悄增加一把手机钥匙。
 * 文件是严格 ASCII 的 "1\n<16 个小写十六进制字符>\n"，不随备份迁移；Manifest 已禁止备份。
 * 卸载重装或清除应用数据会丢失 ID，覆盖升级不会；卸载前应通过授权流程解除车端旧手机钥匙。
 * 不提供 forget/reset，损坏或未完成写入也不能当成首次安装，以免留下无法管理的车端孤儿钥匙。
 */
final class InductiveKeyIdentity {
    // 只串行这一个小文件的读写；调用方须先释放业务全局锁，再交给 managerIO 等后台队列。
    private static final Object LOCK = new Object();
    private static final String FILE_NAME = "inductive-key-identity.v1";
    private static final String HEX = "0123456789abcdef";
    private static final int RECORD_BYTES = 19, MAX_FILE_BYTES = 128;

    private InductiveKeyIdentity() { }

    /** 仅后台 IO 调用；成功落盘才交付 ID，调用方日志只能记录 idAvailable，不记录原文。 */
    static String getOrCreate(Context c) throws Exception {
        if (c == null) throw new IOException("inductive_key_identity_context_missing");
        Looper main = Looper.getMainLooper();
        if (main != null && Looper.myLooper() == main) {
            throw new IOException("inductive_key_identity_background_required");
        }
        synchronized (LOCK) {
            File directory = privateDirectory(c);
            File file = new File(directory, FILE_NAME);
            File temporary = new File(directory, FILE_NAME + ".new");
            StructStat existing = statIfPresent(file);
            // 完整旧文件始终是唯一权威；不能因旁边留有临时件而改写或换号。
            if (existing != null) return read(file, existing);
            if (statIfPresent(temporary) != null) {
                throw new IOException("inductive_key_identity_incomplete");
            }
            return create(directory, file, temporary);
        }
    }

    private static File privateDirectory(Context c) throws IOException {
        try {
            Context app = c.getApplicationContext();
            if (app == null) app = c;
            // 不另开设备保护存储的身份副本，确保整个 App 只有一份 phoneid。
            if (app.isDeviceProtectedStorage()) throw new IOException();
            File data = app.getDataDir();
            File directory = app.getNoBackupFilesDir();
            if (data == null || directory == null) throw new IOException();
            File dataRoot = data.getCanonicalFile();
            File root = directory.getCanonicalFile();
            // 只接受 App 私有根下的 no_backup；不创建替代目录，也不跟随目录末端的符号链接。
            if (!root.equals(new File(dataRoot, "no_backup"))) throw new IOException();
            checkDirectory(Os.lstat(directory.getAbsolutePath()));
            checkDirectory(Os.lstat(dataRoot.getPath()));
            checkDirectory(Os.lstat(root.getPath()));
            return root;
        } catch (Exception unavailable) {
            throw new IOException("inductive_key_identity_directory_unavailable");
        }
    }

    private static void checkDirectory(StructStat stat) throws IOException {
        // Android 私有目录可能保留组权限和 others 的遍历位；不能允许其他 UID 读目录或写目录。
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != Process.myUid()
                || (stat.st_mode & 0006) != 0) throw new IOException();
    }

    private static StructStat statIfPresent(File file) throws IOException {
        try {
            // exists() 会把断链或部分 IO 错误当成缺文件；只有明确 ENOENT 才允许首次生成。
            return Os.lstat(file.getPath());
        } catch (ErrnoException failure) {
            if (failure.errno == OsConstants.ENOENT) return null;
            throw new IOException("inductive_key_identity_unavailable");
        } catch (Exception failure) {
            throw new IOException("inductive_key_identity_unavailable");
        }
    }

    private static void checkRecord(StructStat stat) throws IOException {
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid != Process.myUid()
                || (stat.st_mode & 0077) != 0 || stat.st_size <= 0
                || stat.st_size >= MAX_FILE_BYTES || stat.st_size != RECORD_BYTES) throw corrupt();
    }

    private static String read(File file, StructStat existing) throws IOException {
        FileDescriptor in = null;
        byte[] record = new byte[RECORD_BYTES];
        byte[] extra = new byte[1];
        try {
            checkRecord(existing);
            // 不跟随文件符号链接；即使校验后文件被换成管道，也不能在后台队列无限等待。
            in = Os.open(file.getPath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW
                | OsConstants.O_CLOEXEC | OsConstants.O_NONBLOCK, 0);
            checkRecord(Os.fstat(in));
            for (int offset = 0; offset < record.length;) {
                int count = Os.read(in, record, offset, record.length - offset);
                if (count <= 0) throw corrupt();
                offset += count;
            }
            if (Os.read(in, extra, 0, 1) != 0) throw corrupt();
            // 不用宽松解码、trim 或大小写归一化：BOM、CRLF、尾随内容和非 ASCII 都是损坏。
            for (byte value : record) if ((value & 255) > 127) throw corrupt();
            if (record[0] != '1' || record[1] != '\n' || record[18] != '\n') throw corrupt();
            for (int i = 2; i < 18; i++) {
                int value = record[i];
                if (!((value >= '0' && value <= '9') || (value >= 'a' && value <= 'f'))) throw corrupt();
            }
            Os.close(in);
            in = null;
            return new String(record, 2, 16, StandardCharsets.US_ASCII);
        } catch (Exception failure) {
            // 不附原始异常或文件内容；所有旧文件失败均保留原件，绝不降级到重新生成。
            throw corrupt();
        } finally {
            closeQuietly(in);
            Arrays.fill(record, (byte) 0);
            Arrays.fill(extra, (byte) 0);
        }
    }

    private static String create(File directory, File file, File temporary) throws IOException {
        FileDescriptor parent = null, out = null;
        byte[] random = new byte[8];
        byte[] record = new byte[RECORD_BYTES];
        try {
            // O_DIRECTORY 不属于 minSdk 的公开常量；用 fstat 确认目录，NONBLOCK 防被换成管道。
            parent = Os.open(directory.getPath(), OsConstants.O_RDONLY | OsConstants.O_NONBLOCK
                | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0);
            checkDirectory(Os.fstat(parent));
            // 独占创建临时件，不能截断上一次尝试；0600 不依赖进程 umask 保证文件私有。
            out = Os.open(temporary.getPath(), OsConstants.O_WRONLY | OsConstants.O_CREAT
                | OsConstants.O_EXCL | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0600);
            // 先持久化「已经开始」的标记；随机生成失败也留下 .new，后续不能悄悄换号。
            Os.fsync(parent);
            if (statIfPresent(file) != null) throw new IOException();
            new SecureRandom().nextBytes(random);
            record[0] = '1';
            record[1] = '\n';
            record[18] = '\n';
            for (int i = 0; i < random.length; i++) {
                int value = random[i] & 255;
                record[2 + i * 2] = (byte) HEX.charAt(value >>> 4);
                record[3 + i * 2] = (byte) HEX.charAt(value & 15);
            }
            for (int offset = 0; offset < record.length;) {
                int count = Os.write(out, record, offset, record.length - offset);
                if (count <= 0) throw new IOException();
                offset += count;
            }
            Os.fsync(out);
            Os.close(out);
            out = null;
            // 只在首次缺文件时写入；即使出现并发创建，也不得用 rename 覆盖已经落盘的旧 ID。
            if (statIfPresent(file) != null) throw new IOException();
            Os.rename(temporary.getPath(), file.getPath());
            // 同目录原子转正后再同步目录项，成功回执不能早于身份文件的持久化。
            Os.fsync(parent);
            return new String(record, 2, 16, StandardCharsets.US_ASCII);
        } catch (Exception failure) {
            // 不删除或自动转正临时件；rename 失败保留原状，转正后 fsync 失败也不回滚成新身份。
            throw new IOException("inductive_key_identity_write_failed");
        } finally {
            closeQuietly(out);
            closeQuietly(parent);
            Arrays.fill(random, (byte) 0);
            Arrays.fill(record, (byte) 0);
        }
    }

    private static IOException corrupt() { return new IOException("inductive_key_identity_corrupt"); }

    private static void closeQuietly(FileDescriptor descriptor) {
        if (descriptor != null) try { Os.close(descriptor); } catch (Exception ignored) { }
    }
}
