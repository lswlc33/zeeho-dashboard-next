package io.github.lswlc33.zeehowebnext;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 纯 Java 的删帖证据判定；不保存 token/正文，不靠列表首项或发布返回值猜 ID。 */
final class SocialPosts {
    static final long WINDOW_SLACK_MS = 2000;
    static final int LOOKUP_ATTEMPTS = 5;
    static final int LOOKUP_GAP_MS = 1000;
    private static final DateTimeFormatter SQL_DATE = new DateTimeFormatterBuilder()
        .appendPattern("uuuu-MM-dd HH:mm:ss")
        .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 6, true).optionalEnd()
        .toFormatter(java.util.Locale.US).withResolverStyle(ResolverStyle.STRICT);

    static final class Post {
        final String id, uid, content, created;
        Post(String id, String uid, String content, String created) {
            this.id = id; this.uid = uid; this.content = content; this.created = created;
        }
    }

    static final class Match {
        final String id;
        final boolean unsafe;
        Match(String id, boolean unsafe) { this.id = id; this.unsafe = unsafe; }
    }

    private SocialPosts() {}

    static String safeId(Object value) {
        if (!(value instanceof String) && !(value instanceof Number)) return "";
        if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            if (!Double.isFinite(number) || number <= 0 || number != Math.rint(number)
                || number > 9007199254740991d) return "";
        }
        String id = String.valueOf(value);
        return id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}") && !id.matches("0+")
            && !"true".equalsIgnoreCase(id) && !"false".equalsIgnoreCase(id)
            && !"null".equalsIgnoreCase(id) && !"undefined".equalsIgnoreCase(id) ? id : "";
    }

    static long epoch(String sqlDate) {
        if (sqlDate == null) return -1;
        try {
            // 服务端 SQL 字符串是北京时间，不能套用手机时区；微秒按 epoch 毫秒截断。
            return LocalDateTime.parse(sqlDate, SQL_DATE).toInstant(ZoneOffset.ofHours(8)).toEpochMilli();
        } catch (RuntimeException badDate) { return -1; }
    }

    static Set<String> baseline(List<Post> posts) {
        if (posts == null) return null;
        Set<String> ids = new HashSet<>();
        for (Post post : posts) {
            if (post == null || safeId(post.id).isEmpty()) return null;
            ids.add(post.id);
        }
        return ids;
    }

    static Match match(Set<String> before, List<Post> after, String uid, String content,
                       long startedAt, long endedAt) {
        if (before == null || after == null || uid == null || uid.isEmpty()
            || content == null || endedAt < startedAt) return new Match("", true);
        Set<String> candidates = new HashSet<>();
        for (Post post : after) {
            if (post == null || safeId(post.id).isEmpty()) return new Match("", true);
            if (before.contains(post.id)) continue;
            long at = epoch(post.created);
            // 新行的字段若未知，不能证明它不属于当前候选；宁可保留，也不能误删旧/并发动态。
            if (at < 0 || post.uid == null || post.content == null) return new Match("", true);
            if (uid.equals(post.uid) && content.equals(post.content)
                && at >= startedAt - WINDOW_SLACK_MS && at <= endedAt + WINDOW_SLACK_MS)
                candidates.add(post.id);
        }
        if (candidates.size() > 1) return new Match("", true);
        return new Match(candidates.isEmpty() ? "" : candidates.iterator().next(), false);
    }
}
