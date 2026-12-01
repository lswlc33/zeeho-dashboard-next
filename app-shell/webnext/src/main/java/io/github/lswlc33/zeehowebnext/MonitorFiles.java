package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Serialization/fsync happen before this short, revocation-serialized atomic publication. */
final class MonitorFiles {
    private MonitorFiles() { }
    static boolean publish(Context c, MonitorIdentity.VehicleTicket ticket, File staged, File target) {
        return publish(c, ticket, null, staged, target);
    }
    static boolean publish(Context c, MonitorIdentity.VehicleTicket ticket, HistoryClear.Mark mark, File staged, File target) {
        final boolean[] moved = {false};
        Runnable publish = () -> {
            Runnable move = () -> {
                try {
                    Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    moved[0] = true;
                } catch (Exception ignored) { }
            };
            if (mark == null) move.run(); else HistoryClear.commit(c, mark, move);
        };
        if (ticket == null) publish.run(); else MonitorIdentity.commitHistory(c, ticket, publish);
        if (!moved[0]) staged.delete();
        return moved[0];
    }
}
