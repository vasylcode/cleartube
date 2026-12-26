package app.cleartube;

import android.content.Context;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;

final class Thumbnails {
    private final ExecutorService worker = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> pending = new HashSet<>();
    private final Set<String> wanted = ConcurrentHashMap.newKeySet();
    private final Map<String, Bitmap> ready = new HashMap<>();
    private final Set<Preview> active = new HashSet<>();
    private final LruCache<String, Bitmap> memory = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private final File directory;
    private volatile boolean closed;

    Thumbnails(Context context) {
        directory = new File(context.getCacheDir(), "thumbnails");
        worker.execute(() -> { directory.mkdirs(); trim(); });
    }

    Preview image(Context context) { return new Preview(context); }

    // Draw into fixed bounds: a new bitmap never requests layout of the whole grid.
    final class Preview extends View {
        private String url = "";
        private Bitmap bitmap;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect source = new Rect(), destination = new Rect();
        Preview(Context context) {
            super(context);
            setBackgroundColor(0xFF18211C);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void bind(String address) {
            if (active.contains(this)) release();
            url = address;
            bitmap = null;
            if (active.contains(this)) request(this);
            invalidate();
        }
        void visible(boolean visible) {
            if (visible) {
                if (active.add(this)) request(this);
            } else if (active.remove(this)) {
                release();
                bitmap = null;
                invalidate();
            }
        }
        private void release() {
            for (Preview other : active) if (other != this && other.url.equals(url)) return;
            wanted.remove(url);
        }
        @Override protected void onDetachedFromWindow() {
            visible(false);
            super.onDetachedFromWindow();
        }
        @Override protected void onDraw(Canvas canvas) {
            if (bitmap == null || getWidth() == 0 || getHeight() == 0) return;
            int w = bitmap.getWidth(), h = bitmap.getHeight();
            int dx = Math.max(0, (w - h * getWidth() / getHeight()) / 2);
            int dy = Math.max(0, (h - w * getHeight() / getWidth()) / 2);
            source.set(dx, dy, w - dx, h - dy);
            destination.set(0, 0, getWidth(), getHeight());
            canvas.drawBitmap(bitmap, source, destination, paint);
        }
    }

    private void request(Preview preview) {
        String url = preview.url;
        if (closed || url.isEmpty()) return;
        wanted.add(url);
        preview.bitmap = memory.get(url);
        if (preview.bitmap != null) { preview.invalidate(); return; }
        if (ready.containsKey(url) || !pending.add(url)) return;
        worker.execute(() -> {
            boolean skipped = !wanted.contains(url);
            Bitmap bitmap = skipped ? null : load(url);
            if (bitmap != null) bitmap.prepareToDraw();
            if (!closed) main.post(() -> {
                if (closed) return;
                pending.remove(url);
                if (skipped && wanted.contains(url)) {
                    for (Preview current : active) if (current.url.equals(url)) request(current);
                }
                if (bitmap != null) {
                    if (ready.isEmpty()) main.postDelayed(flush, 160);
                    ready.put(url, bitmap);
                }
                if (pending.isEmpty() || ready.size() >= 8) {
                    main.removeCallbacks(flush);
                    flush.run();
                }
            });
        });
    }

    // Present completed previews together, with a short deadline for slow connections.
    private final Runnable flush = () -> {
        for (Map.Entry<String, Bitmap> entry : ready.entrySet()) memory.put(entry.getKey(), entry.getValue());
        for (Preview preview : active) {
            Bitmap image = ready.get(preview.url);
            if (image != null) {
                preview.bitmap = image;
                preview.invalidate();
            }
        }
        ready.clear();
    };

    private Bitmap load(String address) {
        try {
            URI uri = URI.create(address);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null || !host.endsWith(".ytimg.com")
                    || uri.getUserInfo() != null || uri.getPort() != -1) return null;
            String key = java.util.UUID.nameUUIDFromBytes(address.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            File file = new File(directory, key);
            byte[] bytes;
            if (file.isFile() && System.currentTimeMillis() - file.lastModified() < 7L * 86400000) bytes = Files.readAllBytes(file.toPath());
            else {
                HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
                connection.setConnectTimeout(5000); connection.setReadTimeout(5000);
                connection.setInstanceFollowRedirects(false);
                try {
                    if (connection.getResponseCode() != 200 || connection.getContentLengthLong() > 1024 * 1024) return null;
                    try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[8192]; int n;
                        while ((n = in.read(buffer)) != -1) { if (out.size() + n > 1024 * 1024) return null; out.write(buffer, 0, n); }
                        bytes = out.toByteArray();
                    }
                } finally { connection.disconnect(); }
                if (!directory.isDirectory()) directory.mkdirs();
                File temp = new File(directory, key + "." + Thread.currentThread().getId() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(temp)) { out.write(bytes); }
                temp.renameTo(file); trim();
            }
            BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            int sample = 1;
            while (options.outWidth / sample > 640 || options.outHeight / sample > 480) sample *= 2;
            options.inSampleSize = sample; options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (Exception e) { return null; }
    }

    private synchronized void trim() {
        File[] files = directory.listFiles();
        if (files == null || files.length <= 150) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - 150; i++) files[i].delete();
    }

    void close() {
        closed = true;
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        active.clear();
        wanted.clear();
        ready.clear();
        memory.evictAll();
    }
}
