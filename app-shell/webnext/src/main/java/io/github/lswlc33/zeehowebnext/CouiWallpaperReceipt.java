package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.Intent;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 仅 WallpaperWire 返回真实 VERIFIED 后签发；Intent 仅携带一次性随机票据。 */
final class CouiWallpaperReceipt {
    private static final String EXTRA = "coui_wallpaper_verified_receipt";
    private static final Map<String, Receipt> pending = new HashMap<>();
    private static Receipt using;
    private static final class Receipt {
        final NativeStore.Session session;
        final String wallpaperId;
        Receipt(NativeStore.Session session, String wallpaperId) { this.session = session; this.wallpaperId = wallpaperId; }
    }
    static Intent verified(Context context, NativeStore.Session session, String wallpaperId) {
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.sameVehicle(context, session) || NativeStore.receiptState(session) != 1) return null;
            synchronized (CouiWallpaperReceipt.class) {
                Receipt receipt = new Receipt(session, wallpaperId);
                using = wallpaperId.isEmpty() ? null : receipt;
                if (pending.size() >= 32) pending.clear();
                String key = UUID.randomUUID().toString();
                pending.put(key, receipt);
                return new Intent().putExtra(EXTRA, key);
            }
        }
    }
    static synchronized boolean consume(Intent data, NativeStore.Session session, String wallpaperId) {
        Receipt receipt = data == null ? null : pending.remove(data.getStringExtra(EXTRA));
        return receipt != null && same(receipt.session, session) && receipt.wallpaperId.equals(wallpaperId)
            && NativeStore.receiptState(session) == 1;
    }
    static synchronized String using(NativeStore.Session session) {
        return using != null && same(using.session, session) && NativeStore.receiptState(session) == 1
            ? using.wallpaperId : null;
    }
    /** 云列表确认同一作品后撤销临时覆盖；以后的列表变更直接采用服务端状态。 */
    static synchronized void reconcile(NativeStore.Session session, java.util.Set<String> cloudUsing) {
        if (using != null && same(using.session, session) && cloudUsing.contains(using.wallpaperId)) using = null;
    }
    static synchronized void clear(NativeStore.Session session) { if (using != null && same(using.session, session)) using = null; }
    static synchronized void deleted(NativeStore.Session session, String wallpaperId) {
        if (using != null && same(using.session, session) && using.wallpaperId.equals(wallpaperId)) using = null;
    }
    private static boolean same(NativeStore.Session a, NativeStore.Session b) {
        return a != null && b != null && a.epoch == b.epoch && a.vehicleEpoch == b.vehicleEpoch && a.accountId.equals(b.accountId)
            && a.token.equals(b.token) && a.uid.equals(b.uid) && a.vin.equals(b.vin) && a.vehicleAccountId.equals(b.vehicleAccountId)
            && a.vehicleToken.equals(b.vehicleToken) && a.vehicleUid.equals(b.vehicleUid);
    }
}
