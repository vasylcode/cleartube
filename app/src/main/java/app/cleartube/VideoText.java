package app.cleartube;

import java.time.Instant;
import java.util.Locale;

final class VideoText {
    static String views(long count) {
        if (count < 0) return "";
        double value = count / (count >= 1_000_000_000 ? 1_000_000_000d : count >= 1_000_000 ? 1_000_000d : 1000d);
        String suffix = count >= 1_000_000_000 ? "B" : count >= 1_000_000 ? "M" : "k";
        return String.format(Locale.US, value < 10 ? "%.1f" : "%.0f", value).replaceAll("\\.0$", "") + suffix;
    }

    static String posted(String timestamp, Instant now) {
        try {
            long seconds = Math.max(0, now.getEpochSecond() - Instant.parse(timestamp).getEpochSecond());
            long count;
            String unit;
            if (seconds < 60) return timestamp.substring(0, 10) + " | just now";
            if (seconds < 3600) { count = seconds / 60; unit = "minute"; }
            else if (seconds < 86400) { count = seconds / 3600; unit = "hour"; }
            else if (seconds < 30L * 86400) { count = seconds / 86400; unit = "day"; }
            else if (seconds < 365L * 86400) { count = seconds / (30L * 86400); unit = "month"; }
            else { count = seconds / (365L * 86400); unit = "year"; }
            return timestamp.substring(0, 10) + " | " + count + " " + unit + (count == 1 ? "" : "s") + " ago";
        } catch (Exception e) { return timestamp; }
    }
}
