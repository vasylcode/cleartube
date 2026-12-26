package app.cleartube;

import java.util.List;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

final class FeedRefresh {
    interface Fetch { void refresh(FeedStore.Channel channel) throws Exception; }

    static boolean due(long now, long lastSuccess, boolean manual) {
        return manual || lastSuccess <= 0 || now < lastSuccess || now - lastSuccess >= 300_000L;
    }

    // Only the coordinator touches the ordered list. Each fetch gets a private replacement.
    static int run(List<FeedStore.Channel> channels, Fetch fetch, IntConsumer progress)
            throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            CompletionService<Runnable> results = new ExecutorCompletionService<>(pool);
            for (int i = 0; i < channels.size(); i++) {
                int slot = i;
                FeedStore.Channel old = channels.get(i);
                results.submit(() -> {
                    FeedStore.Channel fresh = new FeedStore.Channel();
                    fresh.id = old.id;
                    fresh.handle = old.handle;
                    fresh.name = old.name;
                    fetch.refresh(fresh);
                    NewVideos.merge(old, fresh);
                    return () -> channels.set(slot, fresh);
                });
            }
            int failures = 0;
            for (int done = 1; done <= channels.size(); done++) {
                try { results.take().get().run(); }
                catch (ExecutionException e) { failures++; } // Keep the cached channel.
                progress.accept(done);
            }
            return failures;
        } finally {
            pool.shutdownNow();
        }
    }
}
