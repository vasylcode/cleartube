package app.cleartube;

import java.time.Instant;
import java.util.*;

final class NewVideos {
    // A first successful feed establishes a baseline, even if it was empty.
    static void merge(FeedStore.Channel old, FeedStore.Channel fresh) {
        fresh.hasBaseline = true;
        if (!old.hasBaseline && old.videos.isEmpty()) return;
        Set<String> previous = new HashSet<>();
        for (FeedStore.Video v : old.videos) previous.add(v.id);
        for (FeedStore.Video v : fresh.videos) {
            if (!previous.contains(v.id) || old.pending.contains(v.id)) fresh.pending.add(v.id);
        }
    }

    static boolean opened(List<FeedStore.Channel> channels, String id) {
        boolean changed = false;
        for (FeedStore.Channel channel : channels) changed |= channel.pending.remove(id);
        return changed;
    }

    static final class Item {
        final int channel, row;
        final FeedStore.Video video;
        final Instant published;

        Item(int channel, int row, FeedStore.Video video) {
            this.channel = channel;
            this.row = row;
            this.video = video;
            published = Instant.parse(video.published);
        }
    }

    static List<Item> collect(List<FeedStore.Channel> channels) {
        List<Item> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int c = 0; c < channels.size(); c++) {
            FeedStore.Channel channel = channels.get(c);
            for (int r = 0; r < channel.videos.size(); r++) {
                FeedStore.Video v = channel.videos.get(r);
                if (channel.pending.contains(v.id) && seen.add(v.id)) items.add(new Item(c, r, v));
            }
        }
        items.sort((a, b) -> b.published.compareTo(a.published));
        return items;
    }
}
