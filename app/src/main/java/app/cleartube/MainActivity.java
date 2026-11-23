package app.cleartube;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    // Worker owns data; the UI receives snapshots and never changes channel objects.
    private List<FeedStore.Channel> data = new ArrayList<>(), channels = new ArrayList<>();
    private FeedStore store;
    private LinearLayout root, columns, managerRows;
    private HorizontalScrollView horizontal;
    private ProgressBar progress;
    private Button refresh, add;
    private EditText input;
    private Button submit;
    private AlertDialog manager;
    private final List<List<View>> cards = new ArrayList<>();
    private Thumbnails thumbnails;
    private String selectedChannel = "";
    private int selectedVideo;
    private boolean loaded, refreshing, cacheFailed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new FeedStore(this);
        thumbnails = new Thumbnails(this);
        if (state != null) {
            selectedChannel = state.getString("channel", "");
            selectedVideo = state.getInt("video", 0);
        }
        root = vertical();
        root.setPadding(dp(28), dp(12), dp(28), dp(12));
        root.setBackgroundColor(Color.rgb(16, 21, 19));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label("cleartube", 26);
        title.setPadding(dp(8), 0, 0, 0);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(56), 1));
        refresh = icon(R.drawable.ic_refresh, "Refresh all channels");
        refresh.setContentDescription("Refresh all channels");
        refresh.setOnClickListener(v -> refreshAll());
        header.addView(refresh, iconLayout());
        add = icon(R.drawable.ic_add, "Add and manage channels");
        add.setContentDescription("Add and manage channels");
        add.setOnClickListener(v -> openManager());
        header.addView(add, iconLayout());
        root.addView(header);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
        horizontal = new HorizontalScrollView(this);
        horizontal.setHorizontalScrollBarEnabled(false);
        horizontal.setSmoothScrollingEnabled(true);
        horizontal.setFocusable(false);
        root.addView(horizontal, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        worker.execute(() -> {
            try { data = store.load(); }
            catch (Exception e) { cacheFailed = true; message("Cache could not be read. Restart after checking app storage; it has not been overwritten."); }
            publish();
            runOnUiThread(() -> { loaded = true; refreshAll(); });
        });
    }

    @Override protected void onStart() {
        super.onStart();
        if (loaded) refreshAll();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("channel", selectedChannel);
        state.putInt("video", selectedVideo);
    }

    private void publish() {
        List<FeedStore.Channel> snapshot = new ArrayList<>(data);
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            channels = snapshot;
            renderHome();
            if (manager != null && manager.isShowing()) renderManager();
        });
    }

    private void refreshAll() {
        if (!loaded || refreshing || cacheFailed) return;
        refreshing = true;
        refresh.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        worker.execute(() -> {
            int failures = 0;
            int total = data.size();
            for (int i = 0; i < total; i++) {
                FeedStore.Channel old = data.get(i);
                FeedStore.Channel fresh = new FeedStore.Channel();
                fresh.id = old.id; fresh.handle = old.handle; fresh.name = old.name;
                try { store.refresh(fresh); data.set(i, fresh); }
                catch (Exception e) { failures++; }
                int done = i + 1;
                runOnUiThread(() -> { progress.setIndeterminate(false); progress.setMax(total); progress.setProgress(done); });
            }
            try { if (total > 0) store.save(data); }
            catch (Exception e) { message("Could not save feed cache: " + e.getMessage()); }
            publish();
            if (failures > 0) message("Could not refresh " + failures + " channel(s). Cached videos were kept.");
            runOnUiThread(() -> { refreshing = false; refresh.setEnabled(true); progress.setVisibility(View.INVISIBLE); });
        });
    }

    private void renderHome() {
        boolean hadCardFocus = false;
        for (List<View> list : cards) for (View b : list) if (b.hasFocus()) hadCardFocus = true;
        horizontal.removeAllViews();
        cards.clear();
        columns = new LinearLayout(this);
        columns.setPadding(0, dp(18), 0, 0);
        horizontal.addView(columns, new HorizontalScrollView.LayoutParams(-2, -1));
        if (channels.isEmpty()) {
            columns.addView(label(cacheFailed ? "Local cache unavailable." : "Add a channel with + to get started.", 20));
            add.requestFocus();
            return;
        }
        for (int c = 0; c < channels.size(); c++) {
            final int ci = c;
            FeedStore.Channel channel = channels.get(c);
            LinearLayout column = vertical();
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(300), -1);
            cp.setMargins(0, 0, dp(20), 0);
            columns.addView(column, cp);
            TextView name = label(channel.name.isEmpty() ? channel.handle : channel.name, 20);
            name.setMaxLines(2);
            name.setPadding(dp(8), 0, 0, 0);
            name.setTypeface(null, Typeface.BOLD);
            column.addView(name, new LinearLayout.LayoutParams(-1, dp(58)));
            ScrollView scroll = new ScrollView(this);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setFocusable(false);
            column.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            LinearLayout videos = vertical();
            scroll.addView(videos);
            List<View> list = new ArrayList<>();
            cards.add(list);
            if (channel.videos.isEmpty()) {
                Button empty = button("No cached videos. Try Refresh.");
                videos.addView(empty, new LinearLayout.LayoutParams(-1, dp(100)));
                list.add(empty);
                empty.setOnClickListener(v -> refreshAll());
                empty.setOnFocusChangeListener((v, focused) -> {
                    style(empty, focused);
                    if (focused) { selectedChannel = channel.id; selectedVideo = 0; }
                });
                empty.setOnKeyListener((v, key, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        int target = ci + (key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                        if (target >= 0 && target < cards.size()) focusColumn(target, 0);
                        return true;
                    }
                    if (key == KeyEvent.KEYCODE_DPAD_UP) { refresh.requestFocus(); return true; }
                    return key == KeyEvent.KEYCODE_DPAD_DOWN;
                });
            }
            for (int r = 0; r < channel.videos.size(); r++) {
                final int row = r;
                FeedStore.Video video = channel.videos.get(r);
                LinearLayout card = vertical();
                card.setId(View.generateViewId());
                card.setFocusable(true); card.setClickable(true);
                card.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                card.setPadding(dp(8), dp(8), dp(8), dp(10));
                card.addView(thumbnails.image(this, video.thumbnail), new LinearLayout.LayoutParams(-1, dp(154)));
                TextView videoTitle = label(video.title, 16);
                videoTitle.setMaxLines(2); videoTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
                card.addView(videoTitle, new LinearLayout.LayoutParams(-1, dp(48)));
                String posted = VideoText.posted(video.published, java.time.Instant.now());
                TextView metadata = label((video.views >= 0 ? VideoText.views(video.views) + "   " : "") + posted, 12);
                metadata.setSingleLine(true);
                metadata.setEllipsize(android.text.TextUtils.TruncateAt.END);
                if (video.views >= 0) {
                    metadata.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_views, 0, 0, 0);
                    metadata.setCompoundDrawablePadding(dp(5));
                }
                card.addView(metadata);
                card.setContentDescription(video.title + (video.views >= 0 ? ". " + video.views + " views" : "") + ". " + posted);
                style(card, false);
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-1, -2);
                vp.setMargins(dp(3), dp(3), dp(3), dp(10));
                videos.addView(card, vp);
                list.add(card);
                card.setOnClickListener(v -> startActivity(new Intent(this, PlayerActivity.class).putExtra("video", video.id)));
                card.setOnFocusChangeListener((v, focused) -> {
                    style(card, focused);
                    if (focused) {
                        selectedChannel = channel.id; selectedVideo = row;
                        card.post(() -> card.requestRectangleOnScreen(new Rect(0, 0, card.getWidth(), card.getHeight()), false));
                    }
                });
                card.setOnKeyListener((v, key, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        int target = ci + (key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                        if (target >= 0 && target < cards.size()) focusColumn(target, row);
                        return true;
                    }
                    if (key == KeyEvent.KEYCODE_DPAD_UP) {
                        if (row == 0) refresh.requestFocus(); else list.get(row - 1).requestFocus();
                        return true;
                    }
                    if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (row + 1 < list.size()) list.get(row + 1).requestFocus();
                        return true;
                    }
                    return false;
                });
            }
        }
        final boolean restore = hadCardFocus || getCurrentFocus() == null;
        horizontal.post(() -> {
            int index = selectedIndex();
            if (restore) focusColumn(index, selectedVideo);
            else horizontal.scrollTo(columns.getChildAt(index).getLeft(), 0);
        });
        View.OnKeyListener headerDown = (v, key, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && key == KeyEvent.KEYCODE_DPAD_DOWN) {
                focusColumn(selectedIndex(), selectedVideo); return true;
            }
            return false;
        };
        refresh.setOnKeyListener(headerDown);
        add.setOnKeyListener(headerDown);
    }

    private int selectedIndex() {
        for (int i = 0; i < channels.size(); i++) if (channels.get(i).id.equals(selectedChannel)) return i;
        return 0;
    }

    private void focusColumn(int column, int row) {
        if (column >= cards.size()) return;
        List<View> list = cards.get(column);
        if (!list.isEmpty()) list.get(Math.min(row, list.size() - 1)).requestFocus();
        else {
            selectedChannel = channels.get(column).id;
            horizontal.smoothScrollTo(columns.getChildAt(column).getLeft(), 0);
        }
    }

    private void openManager() {
        if (!loaded || cacheFailed) { message("Channel storage is not ready."); return; }
        LinearLayout body = vertical();
        body.setPadding(dp(20), dp(10), dp(20), dp(10));
        LinearLayout search = new LinearLayout(this);
        input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("@handle or channel URL");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        search.addView(input, new LinearLayout.LayoutParams(0, dp(56), 1));
        submit = button("Add");
        submit.setOnClickListener(v -> addChannel());
        input.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_DONE || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                addChannel(); return true;
            }
            return false;
        });
        search.addView(submit);
        body.addView(search);
        ScrollView scroll = new ScrollView(this);
        managerRows = vertical();
        scroll.addView(managerRows);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, dp(250)));
        manager = new AlertDialog.Builder(this).setTitle("Channels").setView(body).setPositiveButton("Close", null).create();
        manager.setOnDismissListener(d -> { manager = null; add.requestFocus(); });
        renderManager();
        manager.show();
        manager.getWindow().setLayout(dp(740), -2);
    }

    private void renderManager() {
        View focused = managerRows.findFocus();
        Object focusTag = focused == null ? null : focused.getTag();
        managerRows.removeAllViews();
        for (int i = 0; i < channels.size(); i++) {
            FeedStore.Channel channel = channels.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = label(channel.name.isEmpty() ? channel.handle : channel.name, 16);
            name.setMaxLines(2);
            row.addView(name, new LinearLayout.LayoutParams(0, dp(60), 1));
            Button up = icon(R.drawable.ic_up, "Move channel up"), down = icon(R.drawable.ic_down, "Move channel down"), delete = icon(R.drawable.ic_delete, "Delete channel");
            delete.setTag(R.id.destructive, true);
            style(delete, false);
            up.setTag(channel.id + ":up"); down.setTag(channel.id + ":down"); delete.setTag(channel.id + ":delete");
            up.setContentDescription("Move " + channel.name + " left");
            down.setContentDescription("Move " + channel.name + " right");
            up.setEnabled(i > 0); down.setEnabled(i < channels.size() - 1);
            up.setOnClickListener(v -> changeChannel(channel.id, -1));
            down.setOnClickListener(v -> changeChannel(channel.id, 1));
            delete.setOnClickListener(v -> new AlertDialog.Builder(this).setMessage("Remove " + channel.name + "?")
                    .setNegativeButton("Cancel", null).setPositiveButton("Remove", (d, w) -> changeChannel(channel.id, 0)).show());
            row.addView(up, iconLayout()); row.addView(down, iconLayout()); row.addView(delete, iconLayout());
            managerRows.addView(row);
        }
        if (focusTag != null) {
            View target = managerRows.findViewWithTag(focusTag);
            if (target != null && target.isEnabled()) target.requestFocus();
            else input.requestFocus();
        }
    }

    private void changeChannel(String id, int direction) {
        worker.execute(() -> {
            List<FeedStore.Channel> next = new ArrayList<>(data);
            for (int i = 0; i < next.size(); i++) if (next.get(i).id.equals(id)) {
                if (direction == 0) next.remove(i);
                else if (i + direction >= 0 && i + direction < next.size()) java.util.Collections.swap(next, i, i + direction);
                break;
            }
            try { store.save(next); data = next; publish(); }
            catch (Exception e) { message("Could not save channels: " + e.getMessage()); }
        });
    }

    private void addChannel() {
        if (!submit.isEnabled()) return;
        String text = input.getText().toString().trim();
        if (text.isEmpty()) return;
        submit.setEnabled(false);
        worker.execute(() -> {
            try {
                FeedStore.Channel channel = store.resolve(text);
                for (FeedStore.Channel existing : data) if (existing.id.equals(channel.id)) throw new IllegalArgumentException("Channel already added");
                try { store.refresh(channel); }
                catch (Exception e) { message("Channel found; feed unavailable for now. Try Refresh later."); }
                List<FeedStore.Channel> next = new ArrayList<>(data);
                next.add(channel);
                store.save(next); data = next; publish();
                runOnUiThread(() -> { if (input != null) input.setText(""); });
            } catch (Exception e) { message("Could not add channel: " + e.getMessage()); }
            finally { runOnUiThread(() -> { if (submit != null) submit.setEnabled(true); }); }
        });
    }

    private void message(String text) { runOnUiThread(() -> { if (!isDestroyed()) Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }); }
    private LinearLayout vertical() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private TextView label(String text, int size) { TextView v = new TextView(this); v.setText(text); v.setTextSize(size); v.setTextColor(Color.rgb(228, 237, 231)); v.setGravity(Gravity.CENTER_VERTICAL); return v; }
    private Button button(String text) {
        Button b = new Button(this); b.setId(View.generateViewId()); b.setText(text); b.setTextSize(16); b.setAllCaps(false);
        b.setPadding(dp(14), dp(8), dp(14), dp(8)); b.setMinHeight(dp(48)); style(b, false);
        b.setOnFocusChangeListener((v, focus) -> style(b, focus)); return b;
    }
    private Button icon(int drawable, String description) {
        Button b = button(""); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setCompoundDrawablesWithIntrinsicBounds(drawable, 0, 0, 0);
        b.setContentDescription(description); return b;
    }
    private LinearLayout.LayoutParams iconLayout() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(48), dp(48));
        p.setMargins(dp(8), 0, 0, 0); return p;
    }
    private void style(View b, boolean focus) {
        GradientDrawable bg = new GradientDrawable(); bg.setCornerRadius(dp(10));
        boolean danger = Boolean.TRUE.equals(b.getTag(R.id.destructive));
        bg.setColor(danger ? (focus ? 0xFFF0AAAA : 0xFF4B2929) : focus ? Color.rgb(167, 232, 203) : Color.rgb(31, 40, 35));
        int color = focus ? Color.rgb(10, 29, 20) : Color.rgb(228, 237, 231);
        if (b instanceof TextView) {
            TextView text = (TextView) b; text.setTextColor(color);
            for (Drawable d : text.getCompoundDrawables()) if (d != null) d.setTint(color);
        }
        if (b instanceof LinearLayout) {
            LinearLayout group = (LinearLayout) b;
            for (int i = 0; i < group.getChildCount(); i++) if (group.getChildAt(i) instanceof TextView) {
                TextView text = (TextView) group.getChildAt(i); text.setTextColor(color);
                for (Drawable d : text.getCompoundDrawables()) if (d != null) d.setTint(color);
            }
        }
        b.setBackground(bg); b.setAlpha(b.isEnabled() ? 1f : .45f);
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    @Override protected void onDestroy() { worker.shutdown(); thumbnails.close(); super.onDestroy(); }
}
