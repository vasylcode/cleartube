package app.cleartube;

import android.app.Activity;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import org.json.JSONObject;

public final class PlayerActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView web;
    private FrameLayout frame, customView;
    private LinearLayout controls;
    private ImageButton play;
    private Button enterFullscreen, rewind, forward;
    private SeekBar timeline;
    private TextView time;
    private Cursor cursor;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private String videoId;
    private Runnable unregisterBack;
    private boolean immersive, resumed, destroyed, tracking, revealTouch, pageFailed;
    private int revealKey = -1;
    private int generation, request, appliedRequest;
    private double duration;
    private final Runnable hideControls = () -> {
        if (controls != null && !tracking) {
            controls.setVisibility(View.INVISIBLE);
            web.requestFocus();
        }
    };
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!resumed || destroyed || !immersive) return;
            evaluate("read", 0);
            handler.postDelayed(this, 500);
        }
    };

    // No Java object is exposed to the page. Every evaluation also checks location in JS,
    // since a redirect can race the Java-side URL check.
    private static final String PLAYER_SCRIPT = """
        const v = document.querySelector('video'), p = document.getElementById('movie_player');
        let s = window.__cleartubeNativePlayer;
        if (mode) {
            if (!s) s = window.__cleartubeNativePlayer = {videos: new Map(), style: document.createElement('style')};
            if (!s.style.isConnected) (document.head || document.documentElement).appendChild(s.style);
            s.style.textContent = '.ytp-chrome-top,.ytp-chrome-bottom,.ytp-large-play-button,.ytp-pause-overlay{display:none!important}' +
                (theater ? 'html,body{margin:0!important;overflow:hidden!important;background:#000!important}' +
                '#movie_player{position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important;z-index:2147483646!important}' +
                'video{position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important;object-fit:contain!important;background:#000!important;z-index:2147483646!important}' : '');
            if (v) {
                if (!s.videos.has(v)) s.videos.set(v, v.controls);
                v.controls = false;
            }
        } else if (s) {
            s.style.remove();
            s.videos.forEach((controls, video) => { video.controls = controls; });
            delete window.__cleartubeNativePlayer;
        }
        let available = !!v || !!(p && typeof p.getPlayerState === 'function');
        if (!available) return {available:false};
        let d = v ? v.duration : p.getDuration();
        if (action === 'toggle') {
            if (v) {
                if (v.paused || v.ended) { const promise = v.play(); if (promise) promise.catch(() => {}); }
                else v.pause();
            } else if (p.getPlayerState() === 1) p.pauseVideo(); else p.playVideo();
        }
        if ((action === 'seek' || action === 'skip') && Number.isFinite(d) && d > 0) {
            const current = v ? v.currentTime : p.getCurrentTime();
            let target = Math.max(0, Math.min(d, action === 'seek' ? amount : current + amount));
            if (v && v.seekable.length) {
                let best = v.seekable.start(0), distance = Infinity;
                for (let i = 0; i < v.seekable.length; i++) {
                    const candidate = Math.max(v.seekable.start(i), Math.min(v.seekable.end(i), target));
                    if (Math.abs(candidate - target) < distance) { best = candidate; distance = Math.abs(candidate - target); }
                }
                v.currentTime = best;
            } else if (p && typeof p.seekTo === 'function') p.seekTo(target, true);
        }
        return {available:true, paused:v ? v.paused || v.ended : p.getPlayerState() !== 1,
            position:v ? v.currentTime : p.getCurrentTime(), duration:Number.isFinite(d) ? d : 0,
            seekable:Number.isFinite(d) && d > 0 && (v ? v.seekable.length > 0 : typeof p.seekTo === 'function')};
        """;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        videoId = getIntent().getStringExtra("video");
        if (videoId == null || !videoId.matches("[A-Za-z0-9_-]{11}")) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        setContentView(frame);
        if (Build.VERSION.SDK_INT >= 33) unregisterBack = Api33.registerBack(this);
        try { web = new WebView(this); }
        catch (RuntimeException e) {
            TextView error = new TextView(this);
            error.setText("Android System WebView is missing or disabled. Press Back to return home.");
            error.setTextColor(Color.WHITE);
            frame.addView(error);
            return;
        }
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportMultipleWindows(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        frame.addView(web, new FrameLayout.LayoutParams(-1, -1));
        enterFullscreen = new Button(this);
        enterFullscreen.setText("Fullscreen");
        enterFullscreen.setTextSize(12);
        enterFullscreen.setTextColor(Color.WHITE);
        enterFullscreen.setAllCaps(false);
        enterFullscreen.setContentDescription("Enter fullscreen");
        enterFullscreen.setBackgroundColor(0xCC202020);
        enterFullscreen.setEnabled(false);
        enterFullscreen.setOnClickListener(v -> openFullscreen());
        FrameLayout.LayoutParams entry = new FrameLayout.LayoutParams(-2, dp(48), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        entry.setMargins(dp(12), dp(12), dp(12), dp(12));
        frame.addView(enterFullscreen, entry);
        buildControls();
        cursor = new Cursor();
        frame.addView(cursor, new FrameLayout.LayoutParams(-1, -1));
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !"https".equalsIgnoreCase(request.getUrl().getScheme());
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                if (destroyed) return;
                pageFailed = false;
                generation++;
                handler.removeCallbacks(poll);
                if (immersive) closeFullscreen();
                enterFullscreen.setEnabled(false);
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (destroyed) return;
                enterFullscreen.setEnabled(!pageFailed && trustedPage(view.getUrl()));
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) pageError("Cannot load video page: " + error.getDescription());
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (request.isForMainFrame()) pageError("Cannot load video page (HTTP " + response.getStatusCode() + ").");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (destroyed || pageFailed || customView != null || !trustedPage(web.getUrl())) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = new FrameLayout(PlayerActivity.this);
                customView.setBackgroundColor(Color.BLACK);
                customView.addView(view, new FrameLayout.LayoutParams(-1, -1));
                frame.addView(customView, new FrameLayout.LayoutParams(-1, -1));
                fullscreenCallback = callback;
                controls.bringToFront();
                if (!immersive) openFullscreen(); else evaluate("read", 0);
            }
            @Override public void onHideCustomView() { closeFullscreen(); }
        });
        frame.post(() -> {
            if (destroyed) return;
            cursor.x = frame.getWidth() / 2f;
            cursor.y = frame.getHeight() / 2f;
            cursor.snap();
        });
        web.requestFocus();
        web.loadUrl("https://www.yout-ube.com/watch?v=" + videoId);
    }

    private void pageError(String message) {
        if (destroyed || pageFailed) return;
        pageFailed = true;
        generation++;
        closeFullscreen();
        enterFullscreen.setEnabled(false);
        Toast.makeText(this, message + " Press Back to return home.", Toast.LENGTH_LONG).show();
    }

    private void buildControls() {
        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(16), dp(8), dp(16), dp(8));
        controls.setBackgroundColor(0xE6202020);
        controls.setVisibility(View.INVISIBLE);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        rewind = new Button(this);
        rewind.setText("-10 s");
        rewind.setContentDescription("Seek back ten seconds");
        rewind.setOnClickListener(v -> command("skip", -10));
        row.addView(rewind);
        play = new ImageButton(this);
        play.setFocusableInTouchMode(true);
        play.setImageResource(android.R.drawable.ic_media_pause);
        play.setContentDescription("Pause or play");
        play.setOnClickListener(v -> command("toggle", 0));
        row.addView(play, new LinearLayout.LayoutParams(dp(64), dp(48)));
        forward = new Button(this);
        forward.setText("+10 s");
        forward.setContentDescription("Seek forward ten seconds");
        forward.setOnClickListener(v -> command("skip", 10));
        row.addView(forward);
        controls.addView(row);
        time = new TextView(this);
        time.setTextColor(Color.WHITE);
        time.setGravity(Gravity.CENTER);
        controls.addView(time);
        timeline = new SeekBar(this);
        timeline.setMax(1000);
        timeline.setContentDescription("Playback position");
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && duration > 0) command("seek", duration * progress / 1000);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { tracking = true; showControls(false); }
            @Override public void onStopTrackingTouch(SeekBar bar) { tracking = false; showControls(false); }
        });
        controls.addView(timeline, new LinearLayout.LayoutParams(-1, dp(40)));
        frame.addView(controls, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setUnavailable();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private boolean trustedPage(String url) {
        if (url == null) return false;
        Uri uri = Uri.parse(url);
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) return false;
        if (!("youtube.com".equals(host) || "www.youtube.com".equals(host) || "m.youtube.com".equals(host)
                || "youtube-nocookie.com".equals(host) || "www.youtube-nocookie.com".equals(host))) return false;
        return ("/embed/" + videoId).equals(uri.getPath())
                || ("/watch".equals(uri.getPath()) && videoId.equals(uri.getQueryParameter("v")));
    }

    private void evaluate(String action, double amount) {
        if (destroyed || web == null || !resumed) return;
        String page = web.getUrl();
        if (!trustedPage(page)) {
            if (immersive) setUnavailable();
            return;
        }
        int epoch = generation, sequence = ++request;
        boolean mode = immersive;
        String script = "(() => {try {if(location.href!==" + JSONObject.quote(page)
                + ") return null; const mode=" + mode + ", theater=" + (mode && customView == null)
                + ", action=" + JSONObject.quote(action) + ", amount=" + amount + ";"
                + PLAYER_SCRIPT + "} catch(e) {return {available:false};}})()";
        web.evaluateJavascript(script, result -> {
            if (destroyed || !resumed || epoch != generation || mode != immersive
                    || web == null || !page.equals(web.getUrl())) return;
            if (mode && sequence >= appliedRequest) {
                appliedRequest = sequence;
                try {
                    JSONObject state = new JSONObject(result);
                    if (!state.optBoolean("available")) setUnavailable();
                    else {
                        boolean paused = state.optBoolean("paused", true);
                        play.setImageResource(paused ? android.R.drawable.ic_media_play : android.R.drawable.ic_media_pause);
                        play.setContentDescription(paused ? "Play" : "Pause");
                        duration = Math.max(0, state.optDouble("duration", 0));
                        double position = Math.max(0, state.optDouble("position", 0));
                        boolean seekable = state.optBoolean("seekable") && duration > 0;
                        timeline.setEnabled(seekable);
                        rewind.setEnabled(seekable);
                        forward.setEnabled(seekable);
                        if (!tracking) timeline.setProgress(duration > 0 ? (int) (1000 * position / duration) : 0);
                        timeline.setKeyProgressIncrement(duration > 0 ? Math.max(1, (int) (10000 / duration)) : 1);
                        time.setText(formatTime(position) + " / " + (duration > 0 ? formatTime(duration) : "Live / unknown duration"));
                    }
                } catch (Exception e) { setUnavailable(); }
            }
        });
    }

    private String formatTime(double seconds) {
        long total = (long) seconds;
        return total >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
                : String.format(java.util.Locale.US, "%d:%02d", total / 60, total % 60);
    }

    private void setUnavailable() {
        duration = 0;
        timeline.setEnabled(false);
        rewind.setEnabled(false);
        forward.setEnabled(false);
        time.setText("Waiting for video. Press Back to exit fullscreen.");
    }

    private void command(String action, double amount) {
        showControls(false);
        evaluate(action, amount);
    }

    @SuppressWarnings("deprecation")
    private void openFullscreen() {
        if (immersive || destroyed || pageFailed || web == null || !trustedPage(web.getUrl())) return;
        immersive = true;
        generation++;
        cursor.snap();
        cursor.setVisibility(View.GONE);
        enterFullscreen.setVisibility(View.GONE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        setUnavailable();
        showControls(true);
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    private void showControls(boolean focusPlay) {
        if (!immersive || destroyed) return;
        boolean wasHidden = controls.getVisibility() != View.VISIBLE;
        controls.setVisibility(View.VISIBLE);
        if (focusPlay || wasHidden) play.requestFocus();
        handler.removeCallbacks(hideControls);
        if (resumed && !tracking) handler.postDelayed(hideControls, 4000);
    }

    @SuppressWarnings("deprecation")
    private void closeFullscreen() {
        if (!immersive && customView == null) return;
        immersive = false;
        generation++;
        tracking = false;
        revealKey = -1;
        revealTouch = false;
        handler.removeCallbacks(poll);
        handler.removeCallbacks(hideControls);
        if (!destroyed) evaluate("read", 0);
        if (customView != null) {
            frame.removeView(customView);
            customView = null;
        }
        WebChromeClient.CustomViewCallback callback = fullscreenCallback;
        fullscreenCallback = null;
        controls.setVisibility(View.INVISIBLE);
        cursor.setVisibility(View.VISIBLE);
        enterFullscreen.setVisibility(View.VISIBLE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (callback != null) callback.onCustomViewHidden();
        if (!destroyed) web.requestFocus();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (web == null || destroyed) return super.dispatchKeyEvent(event);
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && event.getRepeatCount() == 0;
        boolean ok = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean arrow = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT
                || key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN;
        if (key == KeyEvent.KEYCODE_MENU || key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (first) {
                if (!immersive) openFullscreen();
                else if (key == KeyEvent.KEYCODE_MENU) closeFullscreen();
                else command("toggle", 0);
            }
            return true;
        }
        if (immersive) {
            if (key == revealKey) {
                if (event.getAction() == KeyEvent.ACTION_UP) revealKey = -1;
                return true;
            }
            if (ok || arrow) {
                // Consume the entire reveal gesture, so its key-up cannot click Play.
                if (controls.getVisibility() != View.VISIBLE) {
                    if (down) { revealKey = key; showControls(true); }
                    return true;
                }
                if (down) showControls(false);
                if (ok && event.getRepeatCount() > 0) return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (ok || arrow) {
            if (down) {
                int step = dp(event.getRepeatCount() > 5 ? 24 : 12);
                if (key == KeyEvent.KEYCODE_DPAD_LEFT) cursor.x -= step;
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) cursor.x += step;
                if (key == KeyEvent.KEYCODE_DPAD_UP) {
                    if (cursor.y <= step) web.scrollBy(0, -step * 4); else cursor.y -= step;
                }
                if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (cursor.y >= frame.getHeight() - step) web.scrollBy(0, step * 4); else cursor.y += step;
                }
                cursor.x = Math.max(dp(4), Math.min(frame.getWidth() - dp(4), cursor.x));
                cursor.y = Math.max(dp(4), Math.min(frame.getHeight() - dp(4), cursor.y));
                if (arrow) cursor.animateMove();
                if (ok && first) {
                    cursor.snap();
                    long now = SystemClock.uptimeMillis();
                    MotionEvent press = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, cursor.x, cursor.y, 0);
                    MotionEvent release = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, cursor.x, cursor.y, 0);
                    // Root dispatch lets the same pointer hit native overlays and web content.
                    frame.dispatchTouchEvent(press);
                    frame.dispatchTouchEvent(release);
                    press.recycle();
                    release.recycle();
                }
                cursor.invalidate();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (revealTouch) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) revealTouch = false;
            return true;
        }
        if (immersive && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (controls.getVisibility() != View.VISIBLE || event.getY() < controls.getTop()) {
                revealTouch = true;
                showControls(true);
                return true;
            }
            showControls(false);
        }
        return super.dispatchTouchEvent(event);
    }

    @SuppressWarnings("deprecation") @Override public void onBackPressed() {
        if (immersive) closeFullscreen(); else finish();
    }

    @Override protected void onPause() {
        resumed = false;
        revealKey = -1;
        revealTouch = false;
        tracking = false;
        generation++;
        handler.removeCallbacksAndMessages(null);
        if (cursor != null) cursor.snap();
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (web != null) {
            web.onResume();
            if (immersive) { showControls(true); handler.post(poll); }
            else evaluate("read", 0);
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        generation++;
        if (unregisterBack != null) { unregisterBack.run(); unregisterBack = null; }
        handler.removeCallbacksAndMessages(null);
        closeFullscreen();
        if (web != null) {
            web.stopLoading();
            frame.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    // Keep API-33 types out of the activity's fields and method signatures on API 26-32.
    @android.annotation.TargetApi(33)
    private static final class Api33 {
        static Runnable registerBack(PlayerActivity activity) {
            OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
            OnBackInvokedCallback callback = activity::onBackPressed;
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            return () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
    }

    private final class Cursor extends View {
        float x, y;
        private float drawnX, drawnY;
        private ValueAnimator movement;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Cursor() { super(PlayerActivity.this); setFocusable(false); setClickable(false); setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); }
        void animateMove() {
            if (movement != null) movement.cancel();
            float startX = drawnX, startY = drawnY, endX = x, endY = y;
            movement = ValueAnimator.ofFloat(0, 1);
            movement.setDuration(90);
            movement.setInterpolator(new android.view.animation.LinearInterpolator());
            movement.addUpdateListener(animation -> {
                float fraction = (float) animation.getAnimatedValue();
                drawnX = startX + (endX - startX) * fraction;
                drawnY = startY + (endY - startY) * fraction;
                invalidate();
            });
            movement.start();
        }
        void snap() {
            if (movement != null) { movement.cancel(); movement = null; }
            drawnX = x; drawnY = y; invalidate();
        }
        @Override protected void onDetachedFromWindow() {
            snap();
            super.onDetachedFromWindow();
        }
        @Override protected void onDraw(Canvas canvas) {
            paint.setColor(Color.BLACK); canvas.drawCircle(drawnX, drawnY, dp(11), paint);
            paint.setColor(Color.WHITE); canvas.drawCircle(drawnX, drawnY, dp(8), paint);
            paint.setColor(Color.rgb(10, 80, 50)); canvas.drawCircle(drawnX, drawnY, dp(3), paint);
        }
    }
}
