package app.cleartube;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class ShareTest {
    private static final String ID = "aB_cD-12345";

    @Test public void extractsOnlyVideoId() {
        for (String url : new String[] {
                "https://www.youtube.com/watch?t=60&v=" + ID + "&list=test",
                "https://youtu.be/" + ID + "?si=abc",
                "https://m.youtube.com/shorts/" + ID + "#test",
                "http://youtube.com/live/" + ID + "?feature=share"})
            assertEquals(ID, ShareServer.videoId(url));
        for (String url : new String[] {
                "https://youtube.com.evil.com/watch?v=" + ID, "https://youtube.com@evil.com/watch?v=" + ID,
                "https://evil.com@youtu.be/" + ID, "file://youtu.be/" + ID, "https://youtu.be/" + ID + "/test",
                "https://youtube.com/watch?v=" + ID + "&v=" + ID, "https://youtube.com/watch?v=abc",
                "https://youtu.be/%ZZ", "https://youtube.com/channel/" + ID, ID})
            assertNull(url, ShareServer.videoId(url));
    }

    @Test public void independentScannerReadsFullAddress() throws Exception {
        try (ShareServer server = session(5000)) {
            for (String url : new String[]{server.url(), "http://192.168.255.254:65535/23456789abcdefghjkmn"}) {
                ShareQr qr = new ShareQr(url);
                int width = (ShareQr.SIZE + 2 * ShareQr.BORDER) * 6;
                int[] pixels = new int[width * width];
                java.util.Arrays.fill(pixels, 0xffffff);
                for (int i = 0; i < pixels.length; i++) {
                    int x = i % width / 6 - ShareQr.BORDER, y = i / width / 6 - ShareQr.BORDER;
                    if (x >= 0 && y >= 0 && x < ShareQr.SIZE && y < ShareQr.SIZE && qr.dark(x, y)) pixels[i] = 0;
                }
                RGBLuminanceSource image = new RGBLuminanceSource(width, width, pixels);
                assertEquals(url, new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText());
            }
        }
    }

    @Test public void tokenRequiredAndOnlyValidPostConsumesSession() throws Exception {
        try (ShareServer server = session(5000)) {
            FutureTask<String> result = start(server);
            String url = server.url();
            String link = "https://youtu.be/" + ID + "?a=1&b=2";
            assertEquals(404, request(url + "wrong", link));
            assertEquals(200, request(url, null));
            assertEquals(400, request(url, "https://example.com/" + ID));
            assertEquals(200, request(url, link));
            assertEquals(ID, result.get(2, TimeUnit.SECONDS));
            assertClosed(url);
        }
    }

    @Test public void idleSessionCloses() throws Exception {
        try (ShareServer server = session(100)) {
            String url = server.url();
            assertNull(start(server).get(2, TimeUnit.SECONDS));
            assertClosed(url);
        }
    }

    @Test public void cancelInterruptsPartialRequest() throws Exception {
        try (ShareServer server = session(5000)) {
            FutureTask<String> result = start(server);
            String url = server.url();
            assertEquals(200, request(url, null));
            try (Socket socket = new Socket("127.0.0.1", URI.create(url).getPort())) {
                socket.getOutputStream().write('G');
                server.close();
                try { result.get(1, TimeUnit.SECONDS); }
                catch (java.util.concurrent.ExecutionException e) { assertTrue(e.getCause() instanceof IOException); }
                assertClosed(url);
            }
        }
    }

    private static ShareServer session(int millis) throws IOException {
        return new ShareServer(InetAddress.getByName("127.0.0.1"), System::currentTimeMillis, millis);
    }

    private static FutureTask<String> start(ShareServer server) {
        FutureTask<String> task = new FutureTask<>(() -> server.serve(message -> {}));
        new Thread(task).start();
        return task;
    }

    private static int request(String url, String video) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(1000);
        connection.setReadTimeout(3000);
        try {
            if (video != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                try (java.io.OutputStream out = connection.getOutputStream()) {
                    out.write(("url=" + URLEncoder.encode(video, "UTF-8")).getBytes(StandardCharsets.US_ASCII));
                }
            }
            return connection.getResponseCode();
        } finally { connection.disconnect(); }
    }

    private static void assertClosed(String url) {
        assertThrows(IOException.class, () -> request(url, null));
    }
}
