package app.cleartube;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Blocking data access. Call all methods on a background thread. */
public final class FeedStore {
    private static final int MAX_BYTES = 6 * 1024 * 1024;
    private static final String ATOM = "http://www.w3.org/2005/Atom";
    private static final String YT = "http://www.youtube.com/xml/schemas/2015";
    private static final String MEDIA = "http://search.yahoo.com/mrss/";
    private static final Pattern CHANNEL_ID = Pattern.compile("UC[A-Za-z0-9_-]{22}");
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern INITIAL_DATA = Pattern.compile(
            "(?:\\bytInitialData\\s*=|window\\s*\\[\\s*[\"']ytInitialData[\"']\\s*\\]\\s*=)\\s*");
    private static final Pattern LINK = Pattern.compile("<link\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "([A-Za-z_:][-A-Za-z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    private final AtomicFile cache;

    public static class Channel {
        public String id, handle, name;
        public List<Video> videos = new ArrayList<>();
        boolean hasBaseline;
        final Set<String> pending = new HashSet<>();
    }

    public static class Video {
        public String id, title, published;
        public long views = -1;
        public String thumbnail = "";
    }

    public FeedStore(Context context) {
        cache = new AtomicFile(new File(context.getFilesDir(), "cleartube-feeds.json"));
    }

    /** Missing cache means no subscriptions; corrupt/unreadable cache is not silently discarded. */
    public synchronized List<Channel> load() {
        try {
            byte[] bytes;
            try (InputStream in = cache.openRead()) {
                bytes = readBounded(in);
            } catch (FileNotFoundException e) {
                if (!cache.getBaseFile().exists()) return new ArrayList<>();
                throw e;
            }
            return decodeCache(bytes);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to load ClearTube feed cache", e);
        }
    }

    static List<Channel> decodeCache(byte[] bytes) throws Exception {
        JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        if (root.getInt("version") != 1) throw new IOException("Unsupported feed cache version");
        JSONArray items = root.getJSONArray("channels");
        List<Channel> result = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            Channel channel = new Channel();
            channel.id = item.getString("id");
            requireChannelId(channel.id);
            channel.handle = item.optString("handle", "");
            channel.name = item.optString("name", "");
            JSONArray videos = item.getJSONArray("videos");
            for (int j = 0; j < videos.length(); j++) {
                JSONObject entry = videos.getJSONObject(j);
                Video video = new Video();
                video.id = entry.getString("id");
                video.title = entry.getString("title");
                video.published = entry.getString("published");
                requireVideo(video);
                video.views = nonnegative(entry.optString("views", ""), -1);
                video.thumbnail = thumbnail(entry.optString("thumbnail", ""), video.id);
                if (entry.optBoolean("pending")) channel.pending.add(video.id);
                channel.videos.add(video);
            }
            channel.hasBaseline = item.optBoolean("hasBaseline", !channel.videos.isEmpty());
            result.add(channel);
        }
        return result;
    }

    static byte[] encodeCache(List<Channel> channels) throws Exception {
        if (channels == null) throw new IllegalArgumentException("Channels must not be null");
        JSONArray items = new JSONArray();
        for (Channel channel : channels) {
            if (channel == null) throw new IllegalArgumentException("Channel must not be null");
            requireChannelId(channel.id);
            if (channel.videos == null) throw new IllegalArgumentException("Videos must not be null");
            JSONObject item = new JSONObject();
            item.put("id", channel.id);
            item.put("handle", text(channel.handle));
            item.put("name", text(channel.name));
            item.put("hasBaseline", channel.hasBaseline || !channel.videos.isEmpty());
            JSONArray videos = new JSONArray();
            for (Video video : channel.videos) {
                requireVideo(video);
                JSONObject entry = new JSONObject();
                entry.put("id", video.id);
                entry.put("title", text(video.title));
                entry.put("published", video.published);
                entry.put("views", video.views);
                entry.put("thumbnail", thumbnail(video.thumbnail, video.id));
                if (channel.pending.contains(video.id)) entry.put("pending", true);
                videos.put(entry);
            }
            item.put("videos", videos);
            items.put(item);
        }
        byte[] bytes = new JSONObject().put("version", 1).put("channels", items)
                .toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Feed cache exceeds 6 MiB");
        return bytes;
    }

    public synchronized void save(List<Channel> channels) throws Exception {
        byte[] bytes = encodeCache(channels);
        FileOutputStream out = null;
        try {
            out = cache.startWrite();
            out.write(bytes);
            out.flush();
            out.getFD().sync();
            cache.finishWrite(out);
        } catch (Exception e) {
            if (out != null) cache.failWrite(out);
            throw e;
        }
    }

    public Channel resolve(String input) throws Exception {
        String target = channelTarget(input);
        return parseChannel(target, target.startsWith("channel/") ? ""
                : new String(fetch("https://www.youtube.com/" + target), StandardCharsets.UTF_8));
    }

    static Channel parseChannel(String target, String html) throws Exception {
        if (target.startsWith("channel/")) {
            String id = target.substring(8);
            requireChannelId(id);
            Channel result = new Channel();
            result.id = id;
            result.handle = "";
            result.name = id;
            return result;
        }
        String id = null;
        String name = "";
        String handle = target.startsWith("@") ? target : "";

        // Only channel-level metadata is authoritative; video/related-channel IDs are not.
        Matcher data = INITIAL_DATA.matcher(html);
        while (data.find()) {
            JSONObject root;
            try {
                root = jsonObjectAt(html, data.end());
            } catch (Exception ignored) {
                continue;
            }
            JSONObject metadata = root.optJSONObject("metadata");
            JSONObject channel = metadata == null ? null : metadata.optJSONObject("channelMetadataRenderer");
            if (channel != null) {
                id = mergeId(id, channel.optString("externalId", ""));
                id = mergeId(id, canonicalId(channel.optString("channelUrl", "")));
                name = channel.optString("title", "");
                String vanity = channel.optString("vanityChannelUrl", "");
                if (!vanity.isEmpty()) {
                    try {
                        String candidate = channelTarget(vanity);
                        if (candidate.startsWith("@")) handle = candidate;
                    } catch (IllegalArgumentException ignored) {
                        // Optional vanity metadata is not needed to identify the channel.
                    }
                }
            }
            JSONObject microformat = root.optJSONObject("microformat");
            JSONObject renderer = microformat == null ? null : microformat.optJSONObject("microformatDataRenderer");
            if (renderer != null) {
                id = mergeId(id, canonicalId(renderer.optString("urlCanonical", "")));
                if (name.isEmpty()) name = renderer.optString("title", "");
            }
        }
        Matcher links = LINK.matcher(html);
        while (links.find()) {
            String rel = "", href = "";
            Matcher attributes = ATTRIBUTE.matcher(links.group());
            while (attributes.find()) {
                String value = htmlText(attributes.group(2) != null ? attributes.group(2) : attributes.group(3));
                if ("rel".equalsIgnoreCase(attributes.group(1))) rel = value;
                if ("href".equalsIgnoreCase(attributes.group(1))) href = value;
            }
            if (rel.toLowerCase(Locale.ROOT).matches("(?:.*\\s)?canonical(?:\\s.*)?")) {
                id = mergeId(id, canonicalId(href));
            }
        }
        if (id == null) throw new IOException("YouTube did not return channel identity metadata (unavailable channel or consent page)");
        Channel result = new Channel();
        result.id = id;
        result.handle = handle;
        result.name = name.isEmpty() ? (handle.isEmpty() ? id : handle) : name;
        return result;
    }

    /** Does not change the supplied channel unless the entire RSS response is valid. */
    public void refresh(Channel channel) throws Exception {
        if (channel == null) throw new IllegalArgumentException("Channel must not be null");
        String requestedId = channel.id;
        requireChannelId(requestedId);
        byte[] bytes = fetch(feedUrl(requestedId));
        parseFeed(channel, bytes, Xml.newPullParser());
    }

    static String feedUrl(String channelId) {
        requireChannelId(channelId);
        return "https://www.youtube.com/feeds/videos.xml?playlist_id=UULF" + channelId.substring(2);
    }

    static void parseFeed(Channel channel, byte[] bytes, XmlPullParser parser) throws Exception {
        if (channel == null) throw new IllegalArgumentException("Channel must not be null");
        String requestedId = channel.id;
        requireChannelId(requestedId);
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        disableFeature(parser, "http://xmlpull.org/v1/doc/features.html#process-docdecl");
        disableFeature(parser, "http://xml.org/sax/features/external-general-entities");
        disableFeature(parser, "http://xml.org/sax/features/external-parameter-entities");
        parser.setInput(new ByteArrayInputStream(bytes), null);
        List<Video> videos = new ArrayList<>();
        String name = null, feedId = null, playlistId = null, authorName = null;
        Video current = null;
        boolean mediaGroup = false, mediaCommunity = false;
        boolean feed = false, ended = false, feedAuthor = false;
        int event;
        while ((event = parser.nextToken()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.DOCDECL || event == XmlPullParser.ENTITY_REF && parser.getText() == null) {
                throw new IOException("RSS contains a forbidden DTD or unresolved entity");
            }
            if (event == XmlPullParser.START_TAG) {
                int depth = parser.getDepth();
                String tag = parser.getName(), ns = parser.getNamespace();
                if (depth == 1) {
                    if (!"feed".equals(tag) || !ATOM.equals(ns)) throw new IOException("Response is not a YouTube Atom feed");
                    feed = true;
                } else if (depth == 2 && ATOM.equals(ns) && "title".equals(tag)) {
                    name = parser.nextText().trim();
                } else if (depth == 2 && ATOM.equals(ns) && "author".equals(tag)) {
                    feedAuthor = true;
                } else if (depth == 3 && feedAuthor && ATOM.equals(ns) && "name".equals(tag)) {
                    authorName = parser.nextText().trim();
                } else if (depth == 2 && YT.equals(ns) && "playlistId".equals(tag)) {
                    String value = parser.nextText().trim();
                    if (playlistId != null && !playlistId.equals(value)) throw new IOException("RSS has conflicting playlist IDs");
                    playlistId = value;
                } else if (depth == 2 && YT.equals(ns) && "channelId".equals(tag)) {
                    String value = parser.nextText().trim();
                    // Feed-level IDs can omit UC even though entry-level IDs include it.
                    if (value.matches("[A-Za-z0-9_-]{22}")) value = "UC" + value;
                    if (feedId != null && !feedId.equals(value)) throw new IOException("RSS has conflicting channel IDs");
                    feedId = value;
                } else if (depth == 2 && ATOM.equals(ns) && "entry".equals(tag)) {
                    current = new Video();
                    mediaGroup = false;
                    mediaCommunity = false;
                } else if (depth == 3 && current != null) {
                    if (YT.equals(ns) && "videoId".equals(tag)) current.id = parser.nextText().trim();
                    if (ATOM.equals(ns) && "title".equals(tag)) current.title = parser.nextText();
                    if (ATOM.equals(ns) && "published".equals(tag)) current.published = parser.nextText().trim();
                    if (MEDIA.equals(ns) && "group".equals(tag)) mediaGroup = true;
                } else if (current != null && mediaGroup && MEDIA.equals(ns)) {
                    if (depth == 4 && "thumbnail".equals(tag)) {
                        current.thumbnail = thumbnail(parser.getAttributeValue(null, "url"), "");
                    } else if (depth == 4 && "community".equals(tag)) {
                        mediaCommunity = true;
                    } else if (depth == 5 && mediaCommunity && "statistics".equals(tag)) {
                        current.views = nonnegative(parser.getAttributeValue(null, "views"), -1);
                    }
                }
            } else if (event == XmlPullParser.END_TAG) {
                if (parser.getDepth() == 2 && ATOM.equals(parser.getNamespace()) && "author".equals(parser.getName())) feedAuthor = false;
                if (MEDIA.equals(parser.getNamespace())) {
                    if (parser.getDepth() == 3 && "group".equals(parser.getName())) mediaGroup = false;
                    if (parser.getDepth() == 4 && "community".equals(parser.getName())) mediaCommunity = false;
                }
                if (parser.getDepth() == 2 && ATOM.equals(parser.getNamespace()) && "entry".equals(parser.getName())) {
                    requireVideo(current);
                    boolean duplicate = false;
                    for (Video video : videos) if (video.id.equals(current.id)) duplicate = true;
                    if (!duplicate) videos.add(current);
                    current = null;
                }
                if (parser.getDepth() == 1) ended = true;
            }
        }
        if (!feed || !ended || name == null || name.isEmpty() || !requestedId.equals(feedId)) {
            throw new IOException("RSS is incomplete or belongs to a different channel");
        }
        if (playlistId != null) {
            if (!("UULF" + requestedId.substring(2)).equals(playlistId)
                    || authorName == null || authorName.isEmpty()) {
                throw new IOException("RSS is incomplete or belongs to a different long-video playlist");
            }
            // Playlist titles are generic ("Videos"); the feed author is the channel name.
            name = authorName;
        }
        videos.sort((a, b) -> Instant.parse(b.published).compareTo(Instant.parse(a.published)));
        if (videos.size() > 15) videos = new ArrayList<>(videos.subList(0, 15));
        for (Video video : videos) {
            video.thumbnail = thumbnail(video.thumbnail, video.id);
        }
        channel.name = name;
        channel.videos = videos;
        channel.hasBaseline = true;
    }

    static String channelTarget(String input) {
        String value = input == null ? "" : input.trim();
        if (CHANNEL_ID.matcher(value).matches()) return "channel/" + value;
        if (value.startsWith("@")) {
            String handle = value.substring(1);
            if (handle.isEmpty() || handle.length() > 100 || handle.codePoints().anyMatch(
                    c -> Character.isWhitespace(c) || Character.isISOControl(c) || "/?#@%\\".indexOf(c) >= 0)) {
                throw new IllegalArgumentException("Invalid YouTube handle");
            }
            return "@" + handle;
        }
        try {
            if (!value.contains("://")) value = "https://" + value;
            URI uri = new URI(value);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || !youtubeHost(uri.getHost()) || uri.getRawUserInfo() != null || uri.getPort() != -1) {
                throw new IllegalArgumentException("Expected a YouTube channel URL");
            }
            String path = uri.getPath();
            String[] parts = path.split("/", -1);
            if (parts.length < 2) throw new IllegalArgumentException("Missing YouTube channel path");
            int used;
            String target;
            if ("channel".equals(parts[1]) && parts.length >= 3) {
                requireChannelId(parts[2]);
                target = "channel/" + parts[2];
                used = 3;
            } else if (parts[1].startsWith("@")) {
                target = channelTarget(parts[1]);
                used = 2;
            } else {
                throw new IllegalArgumentException("Use an @handle or /channel/UC... URL");
            }
            if (parts.length > used && !(parts.length == used + 1 &&
                    parts[used].matches("|featured|videos|shorts|streams|playlists|community|about|podcasts"))) {
                throw new IllegalArgumentException("Invalid YouTube channel URL path");
            }
            return target;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid YouTube channel URL", e);
        }
    }

    private static String canonicalId(String url) {
        if (url.isEmpty()) return "";
        try {
            String target = channelTarget(url.startsWith("/channel/") ? "https://www.youtube.com" + url : url);
            return target.startsWith("channel/") ? target.substring(8) : "";
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    private static String mergeId(String existing, String candidate) throws IOException {
        if (candidate.isEmpty()) return existing;
        if (!CHANNEL_ID.matcher(candidate).matches()) throw new IOException("Invalid channel identity metadata");
        if (existing != null && !existing.equals(candidate)) throw new IOException("Conflicting YouTube channel identity metadata");
        return candidate;
    }

    // Extract a JSON object without mistaking braces in JSON strings for delimiters.
    private static JSONObject jsonObjectAt(String source, int start) throws Exception {
        if (start >= source.length() || source.charAt(start) != '{') throw new IOException("Missing initial data");
        int depth = 0;
        boolean string = false, escaped = false;
        for (int i = start; i < source.length(); i++) {
            char c = source.charAt(i);
            if (string) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') string = false;
            } else if (c == '"') string = true;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return new JSONObject(source.substring(start, i + 1));
        }
        throw new IOException("Truncated YouTube initial data");
    }

    private static byte[] fetch(String address) throws Exception {
        URI uri = new URI(address);
        // Encode Unicode handles without changing already-escaped URL delimiters.
        if (uri.getRawPath().startsWith("/@")) {
            String handle = uri.getPath().substring(2);
            uri = new URI("https://www.youtube.com/@" + URLEncoder.encode(handle, "UTF-8").replace("+", "%20"));
        }
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !youtubeHost(uri.getHost())
                    || uri.getRawUserInfo() != null || uri.getPort() != -1) {
                throw new IOException("Refusing non-YouTube or non-HTTPS redirect");
            }
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 ClearTube/1.0");
            // Reject optional consent rather than being redirected to an interactive consent page.
            connection.setRequestProperty("Cookie", "SOCS=CAI");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Accept-Language", "en-US,en;q=0.8");
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || redirects == 5) throw new IOException("Invalid or excessive YouTube redirects");
                    uri = uri.resolve(location);
                    continue;
                }
                if (status != 200) throw new IOException("YouTube returned HTTP " + status
                        + (status == 404 ? " (channel not found)" : status == 429 ? " (rate limited; try later)" : ""));
                if (connection.getContentLengthLong() > MAX_BYTES) throw new IOException("YouTube response exceeds 6 MiB");
                try (InputStream in = connection.getInputStream()) {
                    return readBounded(in);
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Too many YouTube redirects");
    }

    private static byte[] readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (out.size() > MAX_BYTES - count) throw new IOException("Input exceeds 6 MiB");
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    private static boolean youtubeHost(String host) {
        return host != null && (host.equalsIgnoreCase("youtube.com") || host.equalsIgnoreCase("www.youtube.com")
                || host.equalsIgnoreCase("m.youtube.com") || host.equalsIgnoreCase("music.youtube.com"));
    }

    private static long nonnegative(String value, long fallback) {
        if (value == null || !value.matches("[0-9]{1,19}")) return fallback;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String thumbnail(String value, String id) {
        try {
            URI uri = new URI(value == null ? "" : value);
            String host = uri.getHost();
            if (host != null && (host.equalsIgnoreCase("ytimg.com")
                    || host.toLowerCase(Locale.ROOT).endsWith(".ytimg.com"))
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getRawUserInfo() == null && uri.getPort() == -1 && uri.getRawFragment() == null) {
                return "https" + uri.toASCIIString().substring(uri.getScheme().length());
            }
        } catch (Exception ignored) {
            // Missing or untrusted optional metadata uses the standard YouTube thumbnail.
        }
        return id != null && VIDEO_ID.matcher(id).matches()
                ? "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg" : "";
    }

    private static void disableFeature(XmlPullParser parser, String feature) {
        try {
            parser.setFeature(feature, false);
        } catch (Exception ignored) {
            // Android parsers vary; DOCDECL is also rejected explicitly before any entries are read.
        }
    }

    private static void requireChannelId(String id) {
        if (id == null || !CHANNEL_ID.matcher(id).matches()) throw new IllegalArgumentException("Invalid YouTube channel ID");
    }

    private static void requireVideo(Video video) {
        if (video == null || video.id == null || !VIDEO_ID.matcher(video.id).matches()
                || video.title == null || video.published == null) {
            throw new IllegalArgumentException("Invalid YouTube video metadata");
        }
        try {
            Instant.parse(video.published);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid video publication timestamp", e);
        }
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static String htmlText(String value) {
        return value.replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }
}
