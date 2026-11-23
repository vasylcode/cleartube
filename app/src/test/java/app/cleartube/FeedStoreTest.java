package app.cleartube;

import org.junit.Test;
import org.kxml2.io.KXmlParser;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.*;

public class FeedStoreTest {
    private static final String ID = "UCabcdefghijklmnopqrstuv";
    private static final String OTHER = "UC1234567890123456789012";
    private static final String OPEN = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<feed xmlns=\"http://www.w3.org/2005/Atom\""
            + " xmlns:yt=\"http://www.youtube.com/xml/schemas/2015\""
            + " xmlns:media=\"http://search.yahoo.com/mrss/\">";

    @Test public void realNamespacesAndEscapedTitles() throws Exception {
        FeedStore.Channel channel = channel();
        parse(channel, feed("<entry><id>yt:video:abcdefghijk</id>"
                + "<yt:videoId>abcdefghijk</yt:videoId><yt:channelId>" + ID + "</yt:channelId>"
                + "<title>Fish &amp; Chips &lt;live&gt; &quot;now&quot;</title>"
                + "<published>2026-01-02T03:04:05+00:00</published>"
                + "<media:group><media:title>Not the title</media:title></media:group></entry>"));
        assertEquals("Channel & friends", channel.name);
        assertEquals(1, channel.videos.size());
        assertEquals("abcdefghijk", channel.videos.get(0).id);
        assertEquals("Fish & Chips <live> \"now\"", channel.videos.get(0).title);
        assertEquals("2026-01-02T03:04:05+00:00", channel.videos.get(0).published);
    }

    @Test public void feedUrlUsesLongVideoPlaylistWithoutUcPrefix() {
        assertEquals("https://www.youtube.com/feeds/videos.xml?playlist_id=UULFabcdefghijklmnopqrstuv", FeedStore.feedUrl(ID));
        assertThrows(IllegalArgumentException.class, () -> FeedStore.feedUrl("UCshort"));
        assertThrows(IllegalArgumentException.class, () -> FeedStore.feedUrl(null));
    }

    @Test public void playlistFeedUsesChannelAuthorRatherThanGenericTitle() throws Exception {
        FeedStore.Channel channel = channel();
        parse(channel, playlistFeed(entry(1).replace("</entry>", "<author><name>Wrong entry author</name></author></entry>")));
        assertEquals("Channel & friends", channel.name);
        assertEquals(1, channel.videos.size());
        parse(channel, playlistFeed(""));
        assertEquals("Channel & friends", channel.name);
        assertTrue(channel.videos.isEmpty());
    }

    @Test public void invalidPlaylistMetadataDoesNotReplaceCache() {
        String valid = playlistFeed(entry(1));
        assertRejectedUnchanged(valid.replace("UULF" + ID.substring(2), "UULF" + OTHER.substring(2)));
        assertRejectedUnchanged(valid.replace("UULF", "UUSH"));
        assertRejectedUnchanged(valid.replace("<author><name>Channel &amp; friends</name></author>", ""));
        assertRejectedUnchanged(valid.replace("Channel &amp; friends", " "));
        assertRejectedUnchanged(valid.replace("<title>Videos</title>",
                "<title>Videos</title><yt:playlistId>UULF" + OTHER.substring(2) + "</yt:playlistId>"));
        assertRejectedUnchanged(valid.replace("<yt:channelId>" + ID, "<yt:channelId>" + OTHER));
    }

    @Test public void sortsNewestFirstDeduplicatesAndKeepsFifteen() throws Exception {
        StringBuilder entries = new StringBuilder();
        for (int day = 1; day <= 18; day++) entries.append(entry(day));
        entries.append(entry(18));
        FeedStore.Channel channel = channel();
        parse(channel, feed(entries.toString()));
        assertEquals(15, channel.videos.size());
        for (int i = 0; i < 15; i++) {
            assertEquals(videoId(18 - i), channel.videos.get(i).id);
        }
    }

    @Test public void rssMetadataUsesMediaGroupAndCommunityDepths() throws Exception {
        FeedStore.Channel channel = channel();
        String metadata = "<media:thumbnail url='https://evil.example/outside.jpg'/>"
                + "<media:group><media:thumbnail url='http://i.ytimg.com/vi/" + videoId(1) + "/hqdefault.jpg'/>"
                + "<media:statistics views='999'/>"
                + "<media:community><media:statistics views='12345678901'/></media:community>"
                + "<media:statistics views='888'/></media:group>"
                + "<group xmlns='urn:wrong'><thumbnail url='https://evil.example/wrong.jpg'/></group>"
                + "<media:community><media:statistics views='777'/></media:community>";
        parse(channel, feed(entry(1).replace("</entry>", metadata + "</entry>")));
        FeedStore.Video video = channel.videos.get(0);
        assertEquals(12345678901L, video.views);
        assertEquals("https://i.ytimg.com/vi/" + video.id + "/hqdefault.jpg", video.thumbnail);
    }

    @Test public void malformedOptionalMetadataDoesNotInvalidateFeed() throws Exception {
        for (String url : new String[] {"", "https://ytimg.com.evil.example/x", "https://evilytimg.com/x",
                "https://i.ytimg.com@evil.example/x", "https://user@i.ytimg.com/x",
                "https://i.ytimg.com:443/x", "file:///x", "//i.ytimg.com/x"}) {
            FeedStore.Channel channel = channel();
            parse(channel, feed(entry(1).replace("</entry>", "<media:group><media:thumbnail url='" + url
                    + "'/><media:community><media:statistics views='9223372036854775808'/>"
                    + "</media:community></media:group></entry>")));
            assertEquals(-1, channel.videos.get(0).views);
            assertEquals("https://i.ytimg.com/vi/" + videoId(1) + "/hqdefault.jpg",
                    channel.videos.get(0).thumbnail);
        }
    }

    @Test public void versionOneCacheReadsShippedFieldsAndRoundTripsNewMetadata() throws Exception {
        String legacy = "{\"version\":1,\"channels\":[{\"id\":\"" + ID + "\",\"videos\":[{"
                + "\"id\":\"abcdefghijk\",\"title\":\"Legacy\",\"published\":\"2026-01-01T00:00:00Z\"}]}]}";
        List<FeedStore.Channel> channels = FeedStore.decodeCache(legacy.getBytes(StandardCharsets.UTF_8));
        FeedStore.Video video = channels.get(0).videos.get(0);
        assertEquals(-1, video.views);
        assertEquals("https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg", video.thumbnail);
        video.views = 9876543210L;
        video.thumbnail = "https://i1.ytimg.com/vi/abcdefghijk/mqdefault.jpg";
        byte[] bytes = FeedStore.encodeCache(channels);
        assertEquals(1, new JSONObject(new String(bytes, StandardCharsets.UTF_8)).getInt("version"));
        FeedStore.Video loaded = FeedStore.decodeCache(bytes).get(0).videos.get(0);
        assertEquals(video.views, loaded.views);
        assertEquals(video.thumbnail, loaded.thumbnail);
    }

    @Test public void feedLevelChannelIdMayOmitUcPrefix() throws Exception {
        FeedStore.Channel channel = channel();
        parse(channel, feed(entry(1)).replace("<yt:channelId>" + ID + "</yt:channelId>",
                "<yt:channelId>" + ID.substring(2) + "</yt:channelId>"));
        assertEquals(1, channel.videos.size());
        assertRejectedUnchanged(feed(entry(1)).replace("<yt:channelId>" + ID + "</yt:channelId>",
                "<yt:channelId>" + OTHER.substring(2) + "</yt:channelId>"));
    }

    @Test public void emptyValidFeedReplacesPreviousVideos() throws Exception {
        FeedStore.Channel channel = channel();
        channel.videos.add(new FeedStore.Video());
        parse(channel, feed(""));
        assertEquals("Channel & friends", channel.name);
        assertTrue(channel.videos.isEmpty());
    }

    @Test public void mismatchedAndConflictingChannelIdsDoNotMutate() {
        assertRejectedUnchanged(feed(entry(1)).replace(ID, OTHER));
        assertRejectedUnchanged(feed("<yt:channelId>" + OTHER + "</yt:channelId>" + entry(1)));
    }

    @Test public void malformedAndIncompleteFeedsDoNotMutate() {
        String valid = feed(entry(1));
        String[] invalid = {
                "", "<html><title>Consent</title></html>",
                "<feed><title>Wrong namespace</title></feed>",
                valid.replace("</feed>", ""),
                valid.replace("<title>Channel &amp; friends</title>", ""),
                valid.replace("<title>Channel &amp; friends</title>", "<title> </title>"),
                valid.replace("<yt:channelId>" + ID + "</yt:channelId>", ""),
                valid.replace("<yt:videoId>" + videoId(1) + "</yt:videoId>", ""),
                valid.replace(videoId(1), "invalid"),
                valid.replace("2026-01-01T00:00:00Z", "not-a-date"),
                feed(entry(1) + entry(2).replace("<title>Video 2</title>", "")),
                valid.replace("Video 1", "&undefined;"),
                valid + "<extra/>"
        };
        for (String xml : invalid) assertRejectedUnchanged(xml);
    }

    @Test public void rejectsDtdIncludingUnusedAndExternalEntitiesWithoutMutation() {
        String body = feed(entry(1)).replace("<?xml version=\"1.0\" encoding=\"UTF-8\"?>", "");
        assertRejectedUnchanged("<!DOCTYPE feed>" + body);
        assertRejectedUnchanged("<!DOCTYPE feed [<!ENTITY unused 'value'>]>" + body);
        assertRejectedUnchanged("<!DOCTYPE feed [<!ENTITY secret SYSTEM 'file:///not-read'>]>"
                + body.replace("Video 1", "&secret;"));
        assertRejectedUnchanged("<!DOCTYPE feed SYSTEM 'https://invalid.example/not-fetched'>" + body);
    }

    @Test public void normalizesHandlesAndAllowedYoutubeUrls() {
        String[][] cases = {
                {"  @Some.Handle  ", "@Some.Handle"},
                {ID, "channel/" + ID},
                {"https://www.youtube.com/@Some.Handle/videos?view=0#top", "@Some.Handle"},
                {"youtube.com/@Some.Handle/", "@Some.Handle"},
                {"http://M.YOUTUBE.COM/@Some.Handle/about", "@Some.Handle"},
                {"https://music.youtube.com/channel/" + ID + "/streams", "channel/" + ID},
                {"https://youtube.com/@caf%C3%A9", "@caf\u00e9"}
        };
        for (String[] pair : cases) assertEquals(pair[1], FeedStore.channelTarget(pair[0]));
    }

    @Test public void rejectsUntrustedHostsAndInvalidTargets() {
        String[] invalid = {null, "", "@", "@two words", "@bad/handle", "@bad%20handle",
                "@bad\\handle", "@bad?query", "@bad#fragment", "@bad@handle", "@bad\nhandle",
                "https://youtube.com.evil.example/@name", "https://evilyoutube.com/@name",
                "https://youtube.com@evil.example/@name", "https://user@youtube.com/@name",
                "https://youtube.com:443/@name", "ftp://youtube.com/@name",
                "https://youtu.be/abcdefghijk", "https://youtube.com/watch?v=abcdefghijk",
                "https://youtube.com/channel/UCshort", "https://youtube.com/@name/videos/extra",
                "https://youtube.com/@bad%2Fhandle", "https://youtube.com/"};
        for (String input : invalid) {
            assertThrows(String.valueOf(input), IllegalArgumentException.class,
                    () -> FeedStore.channelTarget(input));
        }
    }

    @Test public void directIdsAndChannelUrlsNeedNoHtmlAndRefreshSuppliesTitle() throws Exception {
        for (String input : new String[] {ID, "https://www.youtube.com/channel/" + ID}) {
            FeedStore.Channel channel = FeedStore.parseChannel(FeedStore.channelTarget(input), null);
            assertEquals(ID, channel.id);
            assertEquals(ID, channel.name);
            assertEquals("", channel.handle);
            assertTrue(channel.videos.isEmpty());
            parse(channel, feed(""));
            assertEquals("Channel & friends", channel.name);
        }
    }

    @Test public void authoritativeMetadataIgnoresUnrelatedIdsAndDecodesJsonEscapes() throws Exception {
        String html = "<script>var ytInitialData = {\"contents\":{\"channelId\":\"" + OTHER
                + "\",\"externalId\":\"" + OTHER + "\"},\"metadata\":{\"channelMetadataRenderer\":{"
                + "\"externalId\":\"" + ID + "\",\"channelUrl\":\"https:\\/\\/www.youtube.com\\/channel\\/" + ID
                + "\",\"title\":\"A \\\"quoted\\\" } \\u0026 \\u00e9 \\\\ title\","
                + "\"vanityChannelUrl\":\"https://www.youtube.com/@Official\"}}};</script>";
        FeedStore.Channel channel = FeedStore.parseChannel("@requested", html);
        assertEquals(ID, channel.id);
        assertEquals("@Official", channel.handle);
        assertEquals("A \"quoted\" } & \u00e9 \\ title", channel.name);
    }

    @Test public void unrelatedIdsAndConsentPagesCannotResolveChannel() {
        for (String html : new String[] {"<html>Consent</html>",
                "<script>var ytInitialData={\"contents\":{\"externalId\":\"" + ID + "\"}};</script>",
                "<link rel='canonical' href='https://evil.example/channel/" + ID + "'>"}) {
            assertThrows(IOException.class, () -> FeedStore.parseChannel("@requested", html));
        }
    }

    @Test public void canonicalLinkFallbackSurvivesMalformedInitialData() throws Exception {
        FeedStore.Channel channel = FeedStore.parseChannel("@requested",
                "<script>var ytInitialData = {broken};</script>"
                        + "<LINK HREF='/channel/" + ID + "?a=1&amp;b=2' REL='alternate canonical'>");
        assertEquals(ID, channel.id);
        assertEquals("@requested", channel.name);
    }

    @Test public void microformatCanonicalFallbackUsesWindowAssignment() throws Exception {
        FeedStore.Channel channel = FeedStore.parseChannel("@requested",
                "<script>window [ 'ytInitialData' ] = {\"microformat\":{\"microformatDataRenderer\":{"
                        + "\"urlCanonical\":\"https://youtube.com/channel/" + ID
                        + "\",\"title\":\"Fallback title\"}}};</script>");
        assertEquals(ID, channel.id);
        assertEquals("Fallback title", channel.name);
    }

    @Test public void conflictingOrInvalidAuthoritativeIdsAreRejected() {
        String metadata = "<script>var ytInitialData={\"metadata\":{\"channelMetadataRenderer\":{"
                + "\"externalId\":\"" + ID + "\"}}};</script>";
        assertThrows(IOException.class, () -> FeedStore.parseChannel("@requested", metadata
                + "<link rel='canonical' href='/channel/" + OTHER + "'>"));
        assertThrows(IOException.class, () -> FeedStore.parseChannel("@requested",
                metadata.replace(ID, "invalid")));
    }

    private static FeedStore.Channel channel() {
        FeedStore.Channel channel = new FeedStore.Channel();
        channel.id = ID;
        channel.handle = "@original";
        channel.name = "Original name";
        return channel;
    }

    private static void parse(FeedStore.Channel channel, String xml) throws Exception {
        FeedStore.parseFeed(channel, xml.getBytes(StandardCharsets.UTF_8), new KXmlParser());
    }

    private static void assertRejectedUnchanged(String xml) {
        FeedStore.Channel channel = channel();
        FeedStore.Video previous = new FeedStore.Video();
        previous.id = "abcdefghijk";
        previous.title = "Original video";
        previous.published = "2025-01-01T00:00:00Z";
        channel.videos.add(previous);
        List<FeedStore.Video> original = channel.videos;
        List<FeedStore.Video> contents = new ArrayList<>(original);
        assertThrows("Expected invalid feed to fail: " + xml, Exception.class, () -> parse(channel, xml));
        assertEquals(ID, channel.id);
        assertEquals("@original", channel.handle);
        assertEquals("Original name", channel.name);
        assertSame(original, channel.videos);
        assertEquals(contents, channel.videos);
        assertEquals("Original video", previous.title);
        assertEquals("2025-01-01T00:00:00Z", previous.published);
    }

    private static String feed(String entries) {
        return OPEN + "<title>Channel &amp; friends</title><yt:channelId>" + ID
                + "</yt:channelId>" + entries + "</feed>";
    }

    private static String playlistFeed(String entries) {
        return OPEN + "<title>Videos</title><yt:playlistId>UULF" + ID.substring(2)
                + "</yt:playlistId><yt:channelId>" + ID + "</yt:channelId>"
                + "<author><name>Channel &amp; friends</name></author>" + entries + "</feed>";
    }

    private static String videoId(int day) {
        return String.format(Locale.ROOT, "v%010d", day);
    }

    private static String entry(int day) {
        return "<entry><yt:videoId>" + videoId(day) + "</yt:videoId><title>Video " + day
                + "</title><published>2026-01-" + String.format(Locale.ROOT, "%02d", day)
                + "T00:00:00Z</published></entry>";
    }
}
