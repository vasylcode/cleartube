package app.cleartube;

import java.lang.reflect.Method;
import org.kxml2.io.KXmlParser;

/** Opt-in network check, separate from the offline regression suite. */
public final class LiveSmoke {
    public static void main(String[] args) throws Exception {
        String html = new String(get("https://www.youtube.com/@Google"), java.nio.charset.StandardCharsets.UTF_8);
        FeedStore.Channel channel = FeedStore.parseChannel("@Google", html);
        if (!"UCK8sQmJBp8GCxrOtXWBpyEA".equals(channel.id)) throw new AssertionError("Wrong channel: " + channel.id);
        FeedStore.parseFeed(channel, get(FeedStore.feedUrl(channel.id)), new KXmlParser());
        if (!"Google".equals(channel.name)) throw new AssertionError("Playlist title replaced channel name: " + channel.name);
        if (channel.videos.isEmpty() || channel.videos.size() > 15) throw new AssertionError("Unexpected video count");
        for (FeedStore.Video video : channel.videos) {
            if (video.views < 0) throw new AssertionError("Missing RSS views: " + video.id);
            if (!video.thumbnail.startsWith("https://") || !video.thumbnail.contains(".ytimg.com/")) {
                throw new AssertionError("Invalid RSS thumbnail: " + video.thumbnail);
            }
        }
        System.out.println("Live handle + long-video playlist RSS passed: " + channel.name + ", " + channel.videos.size() + " videos");
    }

    private static byte[] get(String url) throws Exception {
        Method fetch = FeedStore.class.getDeclaredMethod("fetch", String.class);
        fetch.setAccessible(true);
        return (byte[]) fetch.invoke(null, url);
    }
}
