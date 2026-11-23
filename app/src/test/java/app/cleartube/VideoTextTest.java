package app.cleartube;

import org.junit.Test;
import java.time.Instant;
import static org.junit.Assert.*;

public class VideoTextTest {
    @Test public void compactViewsUseKAsSmallestUnit() {
        assertEquals("", VideoText.views(-1));
        assertEquals("0k", VideoText.views(0));
        assertEquals("0.5k", VideoText.views(500));
        assertEquals("227k", VideoText.views(227000));
        assertEquals("1.5M", VideoText.views(1500000));
        assertEquals("1.5B", VideoText.views(1500000000));
    }
    @Test public void dateIncludesRelativeAgeAndClampsFuture() {
        Instant now = Instant.parse("2026-11-23T12:00:00Z");
        assertEquals("2026-11-22 | 1 day ago", VideoText.posted("2026-11-22T12:00:00Z", now));
        assertEquals("2026-11-23 | 2 hours ago", VideoText.posted("2026-11-23T10:00:00Z", now));
        assertEquals("2026-11-24 | just now", VideoText.posted("2026-11-24T12:00:00Z", now));
        assertEquals("bad", VideoText.posted("bad", now));
    }
}
