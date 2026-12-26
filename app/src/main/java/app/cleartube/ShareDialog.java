package app.cleartube;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.*;
import android.net.*;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.LinkedHashSet;
import java.util.function.Consumer;

final class ShareDialog extends Dialog {
    private final Activity activity;
    private final Consumer<String> play;
    private final TextView status, address;
    private final FrameLayout preview;
    private volatile ShareServer server;
    private volatile boolean stopped;

    ShareDialog(Activity activity, Consumer<String> play) {
        super(activity);
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        this.activity = activity;
        this.play = play;
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        body.setPadding(dp(20), dp(12), dp(20), dp(8));
        text(body, "Play from phone", 22).setTypeface(null, Typeface.BOLD);
        text(body, "On the same network, scan or open this address:", 16);
        preview = new FrameLayout(activity);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(222), dp(222));
        size.setMargins(0, dp(8), 0, dp(8));
        body.addView(preview, size);
        address = text(body, "", 18);
        address.setTypeface(Typeface.MONOSPACE);
        address.setTextColor(0xffa7e8cb);
        status = text(body, "Starting sharing…", 16);
        text(body, "Use http://, not https://. Guest Wi-Fi or a VPN may block access.", 14);
        Button cancel = new Button(activity);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(v -> dismiss());
        body.addView(cancel);
        setContentView(body);
        getWindow().setLayout(dp(720), -2);
    }

    private int dp(int n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }

    private TextView text(LinearLayout parent, String content, int size) {
        TextView view = new TextView(activity);
        view.setText(content);
        view.setTextSize(size);
        view.setGravity(Gravity.CENTER);
        view.setTextColor(0xffe4ede7);
        parent.addView(view);
        return view;
    }

    @Override protected void onStart() {
        super.onStart();
        new Thread(this::listen, "ClearTube share").start();
    }

    @Override protected void onStop() {
        stopped = true;
        ShareServer current = server;
        if (current != null) current.close();
        super.onStop();
    }

    private void ui(Runnable action) {
        activity.runOnUiThread(() -> { if (!stopped && isShowing()) action.run(); });
    }

    private void listen() {
        try {
            InetAddress ip = localAddress();
            if (ip == null) {
                error("No Wi-Fi or Ethernet IPv4 address. Check TV network settings and reopen Share.");
                return;
            }
            try (ShareServer session = new ShareServer(ip, SystemClock::elapsedRealtime, 300_000)) {
                server = session;
                if (stopped) return;
                String url = session.url();
                ShareQr qr = new ShareQr(url);
                ui(() -> {
                    address.setText(url);
                    preview.addView(qrView(qr));
                    status.setText("Waiting for phone. Sharing expires after 5 minutes of inactivity.");
                });
                String id = session.serve(message -> ui(() -> status.setText(message)));
                ui(() -> {
                    dismiss();
                    if (id != null) play.accept(id);
                    else Toast.makeText(activity, "Sharing expired. Reopen Share to try again.", Toast.LENGTH_LONG).show();
                });
            }
        } catch (SecurityException denied) {
            error("TV denied network access. Check ClearTube’s network permissions.");
        } catch (IOException e) {
            error("Sharing failed. Check the TV connection and reopen Share. " + e.getMessage());
        } catch (IllegalArgumentException e) {
            error("Could not generate the sharing code: " + e.getMessage());
        }
    }

    private void error(String message) {
        ui(() -> {
            preview.setVisibility(View.GONE);
            address.setVisibility(View.GONE);
            status.setText(message);
        });
    }

    // One snapshot per popup. Prefer the default network, skipping VPN/virtual interfaces.
    @SuppressWarnings("deprecation")
    private InetAddress localAddress() {
        ConnectivityManager manager = activity.getSystemService(ConnectivityManager.class);
        LinkedHashSet<Network> networks = new LinkedHashSet<>();
        networks.add(manager.getActiveNetwork());
        java.util.Collections.addAll(networks, manager.getAllNetworks());
        for (Network network : networks) {
            if (network == null) continue;
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
            LinkProperties properties = manager.getLinkProperties(network);
            if (properties == null) continue;
            for (LinkAddress link : properties.getLinkAddresses()) {
                InetAddress ip = link.getAddress();
                if (ip instanceof Inet4Address && !ip.isLoopbackAddress() && !ip.isLinkLocalAddress()
                        && !ip.isAnyLocalAddress() && !ip.isMulticastAddress()) return ip;
            }
        }
        return null;
    }

    private View qrView(ShareQr qr) {
        return new View(activity) {
            final Paint ink = new Paint();
            @Override protected void onDraw(Canvas canvas) {
                canvas.drawColor(Color.WHITE);
                int step = Math.min(getWidth(), getHeight()) / (ShareQr.SIZE + 2 * ShareQr.BORDER);
                int left = (getWidth() - ShareQr.SIZE * step) / 2;
                int top = (getHeight() - ShareQr.SIZE * step) / 2;
                for (int y = 0; y < ShareQr.SIZE; y++) for (int x = 0; x < ShareQr.SIZE; x++) {
                    if (!qr.dark(x, y)) continue;
                    int px = left + x * step, py = top + y * step;
                    canvas.drawRect(px, py, px + step, py + step, ink);
                }
            }
        };
    }
}
