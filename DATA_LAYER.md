# ClearTube Data Layer

Source: `app/src/main/java/app/cleartube/FeedStore.java`, package `app.cleartube`.
Requires Android API 26 or newer; uses only Android and Java platform APIs.
The application manifest must declare `android.permission.INTERNET`.

## API

```java
FeedStore(Context context)
List<FeedStore.Channel> load()
void save(List<FeedStore.Channel> channels) throws Exception
FeedStore.Channel resolve(String input) throws Exception
void refresh(FeedStore.Channel channel) throws Exception
```

- `Channel` has public `String id, handle, name` and an initialized public `List<Video> videos`.
- `Video` has public `String id, title, published`. Publication timestamps are ISO-8601 instants.
- Call every operation off the main thread. Use one store instance and serialize access to mutable channel objects in the caller.
- `load()` returns an empty list when no cache exists. Corrupt or unreadable data throws `IllegalStateException`; it is not silently replaced.
- `save()` writes versioned JSON to internal storage, `cleartube-feeds.json`, using `AtomicFile`. IDs and video timestamps are validated before writing.
- `resolve()` accepts a UC channel ID, an @handle, or a YouTube `/channel/UC...` or `/@handle` URL, including common channel tabs. It fetches channel metadata without an API key. It does not fetch videos or save the result.
- Resolution reads channel-level initial-data metadata and canonical links, decoding JSON escapes through `JSONObject`. Related-channel and video IDs are not searched. Conflicting channel identities fail rather than selecting an arbitrary ID.
- `refresh()` fetches the Atom RSS feed and changes only `name` and `videos` after the entire response validates. It deduplicates video IDs, sorts newest first, and keeps at most 15. An empty valid feed clears the video list. Failures leave the channel unchanged.
- Persistence is explicit: call `save()` after successful changes. Refresh does not write the cache automatically.

## Limits

HTTPS only for network requests, YouTube-host-only redirects (at most five),
15-second connect timeout, 20-second read timeout, and a 6 MiB response/cache limit.
RSS namespace processing is enabled; unsupported entity-disabling features are
ignored, but DTD declarations and unresolved entities are explicitly rejected.

YouTube can change its unauthenticated metadata, block requests, or return consent
pages. These conditions fail with exceptions rather than guessing an identity.
The implementation has not been compiled or exercised on Android in this staging
environment; no Java compiler was available on PATH. No dependencies were installed
and nothing was deployed.
