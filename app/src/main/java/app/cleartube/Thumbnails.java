package app.cleartube;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class Thumbnails {
    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final LruCache<String, Bitmap> memory = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private final File directory;
    private volatile boolean closed;

    Thumbnails(Context context) {
        directory = new File(context.getCacheDir(), "thumbnails");
        worker.execute(() -> { directory.mkdirs(); trim(); });
    }

    ImageView image(Context context, String url) { return new Preview(context, url); }

    private final class Preview extends ImageView {
        private final String url;
        private boolean requested;
        Preview(Context context, String url) {
            super(context); this.url = url;
            setScaleType(ScaleType.CENTER_CROP);
            setBackgroundColor(0xFF18211C);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            // Clipped-offscreen cards do not start downloads until they are drawn.
            if (requested || closed || url.isEmpty()) return;
            requested = true;
            Bitmap cached = memory.get(url);
            if (cached != null) { setImageBitmap(cached); return; }
            worker.execute(() -> {
                Bitmap bitmap = load(url);
                if (bitmap != null && !closed) {
                    memory.put(url, bitmap);
                    post(() -> { if (!closed) setImageBitmap(bitmap); });
                }
            });
        }
    }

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

    void close() { closed = true; worker.shutdownNow(); memory.evictAll(); }
}
