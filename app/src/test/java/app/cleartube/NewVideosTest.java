package app.cleartube;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class NewVideosTest {
    private static FeedStore.Channel feed(int... days) {
        FeedStore.Channel channel = new FeedStore.Channel();
        channel.id = "UCabcdefghijklmnopqrstuv";
        for (int day : days) {
            FeedStore.Video v = new FeedStore.Video();
            v.id = "abcdefghij" + day;
            v.title = "Upload " + day;
            v.published = "2026-01-0" + day + "T00:00:00Z";
            channel.videos.add(v);
        }
        return channel;
    }

    @Test public void firstFetchEstablishesBaselineEvenWhenEmpty() {
        FeedStore.Channel first = feed(2, 1);
        NewVideos.merge(feed(), first);
        assertTrue(first.pending.isEmpty());
        FeedStore.Channel empty = feed();
        NewVideos.merge(feed(), empty);
        NewVideos.merge(empty, first);
        assertEquals(2, first.pending.size());
    }

    @Test public void pendingSurvivesRestartAndOpenedVideosStayInRegularFeed() throws Exception {
        FeedStore.Channel fresh = feed(3, 2, 1);
        NewVideos.merge(feed(1), fresh);
        List<FeedStore.Channel> saved = FeedStore.decodeCache(FeedStore.encodeCache(Arrays.asList(fresh)));
        assertEquals(2, NewVideos.collect(saved).size());
        assertTrue(NewVideos.opened(saved, "abcdefghij3"));
        assertFalse(NewVideos.opened(saved, "abcdefghij3"));
        assertEquals(3, saved.get(0).videos.size());
        saved = FeedStore.decodeCache(FeedStore.encodeCache(saved));
        FeedStore.Channel next = feed(4, 3, 2);
        NewVideos.merge(saved.get(0), next);
        assertEquals(2, next.pending.size());
        assertTrue(next.pending.contains("abcdefghij2"));
        assertTrue(next.pending.contains("abcdefghij4"));
        FeedStore.Channel expired = feed(4, 3);
        NewVideos.merge(next, expired);
        assertEquals(1, expired.pending.size());
    }

    @Test public void gridIsNewestFirstWithOriginalChannelAndRowAfterFailures() throws Exception {
        FeedStore.Channel first = feed(3, 1);
        NewVideos.merge(feed(1), first);
        FeedStore.Channel second = feed(2);
        second.id = "UC1234567890123456789012";
        List<FeedStore.Channel> channels = Arrays.asList(first, second);
        int failures = FeedRefresh.run(channels, c -> {
            if (c.id.equals(first.id)) throw new java.io.IOException();
            c.videos = feed(5, 4, 2).videos;
        }, n -> {});
        assertEquals(1, failures);
        List<NewVideos.Item> items = NewVideos.collect(channels);
        assertEquals(3, items.size());
        assertEquals("abcdefghij5", items.get(0).video.id);
        assertEquals(1, items.get(1).channel);
        assertEquals(1, items.get(1).row);
        assertEquals("abcdefghij3", items.get(2).video.id);
        assertEquals(0, items.get(2).channel);
        assertEquals(1, NewVideos.collect(Arrays.asList(first)).size());
    }
}
