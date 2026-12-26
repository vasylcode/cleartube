package app.cleartube;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class FeedRefreshTest {
    @Test public void automaticCooldownCanBeOverridden() {
        long last = 1_000_000;
        assertTrue(FeedRefresh.due(last, 0, false));
        assertFalse(FeedRefresh.due(last + 299999, last, false));
        assertTrue(FeedRefresh.due(last + 300000, last, false));
        assertTrue(FeedRefresh.due(last + 1, last, true));
        assertTrue(FeedRefresh.due(last - 1, last, false));
    }

    @Test(timeout = 10000) public void concurrentRefreshPreservesOrderAndFailedChannel() throws Exception {
        List<FeedStore.Channel> channels = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            FeedStore.Channel c = new FeedStore.Channel();
            c.id = "channel" + i;
            c.name = "cached";
            channels.add(c);
        }
        FeedStore.Channel failed = channels.get(4);
        AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
        CountDownLatch tenStarted = new CountDownLatch(10), laterFinished = new CountDownLatch(1);
        List<Integer> progress = new ArrayList<>();
        int errors = FeedRefresh.run(channels, c -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                tenStarted.countDown();
                assertTrue(tenStarted.await(3, TimeUnit.SECONDS));
                if (c.id.equals("channel0")) assertTrue(laterFinished.await(3, TimeUnit.SECONDS));
                c.name = "updated " + c.id;
                if (c.id.equals("channel4")) throw new java.io.IOException();
            } finally { active.decrementAndGet(); }
        }, done -> {
            if (done == 1) laterFinished.countDown();
            progress.add(done);
        });
        assertEquals(10, peak.get());
        assertEquals(1, errors);
        assertSame(failed, channels.get(4));
        assertEquals(23, progress.size());
        for (int i = 0; i < channels.size(); i++) {
            assertEquals(i + 1, progress.get(i).intValue());
            assertEquals(i == 4 ? "cached" : "updated channel" + i, channels.get(i).name);
        }
    }
}
