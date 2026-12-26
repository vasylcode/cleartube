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
    private Button refresh, add, bell;
    private TextView badge, caughtUp;
    private GridView grid;
    private final PendingAdapter adapter = new PendingAdapter();
    private List<NewVideos.Item> pending = new ArrayList<>();
    private List<List<String>> cardLabels = new ArrayList<>();
    private boolean newOnly;
    private EditText input;
    private Button submit;
    private AlertDialog manager;
    private final List<List<View>> cards = new ArrayList<>();
    private Thumbnails thumbnails;
    private String selectedChannel = "";
    private int selectedVideo;
    private boolean loaded, refreshing, cacheFailed;
    private long lastRefresh;
    private boolean viewportChanged = true;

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
        newOnly = getPreferences(MODE_PRIVATE).getBoolean("newOnly", false);
        FrameLayout toggle = new FrameLayout(this);
        bell = icon(R.drawable.ic_new_videos, "New videos");
        toggle.addView(bell, new FrameLayout.LayoutParams(-1, -1));
        badge = label("", 10);
        badge.setGravity(Gravity.CENTER);
        badge.setTextColor(0xFF10291E);
        badge.setPadding(dp(4), 0, dp(4), 0);
        badge.setMinWidth(dp(17));
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(9));
        pill.setColor(0xFFA7E8CB);
        badge.setBackground(pill);
        toggle.addView(badge, new FrameLayout.LayoutParams(-2, dp(17), Gravity.TOP | Gravity.END));
        header.addView(toggle, iconLayout());
        updateBell();
        bell.setOnClickListener(v -> {
            newOnly = !newOnly;
            getPreferences(MODE_PRIVATE).edit().putBoolean("newOnly", newOnly).apply();
            updateBell();
            if (newOnly) {
                horizontal.removeAllViews();
                cards.clear();
                columns = null;
                showGrid(pending);
            } else {
                grid.setVisibility(View.GONE);
                caughtUp.setVisibility(View.GONE);
                grid.setAdapter(null);
                horizontal.setVisibility(View.VISIBLE);
                renderHome(cardLabels);
            }
            bell.requestFocus();
        });
        refresh = icon(R.drawable.ic_refresh, "Refresh all channels");
        refresh.setContentDescription("Refresh all channels");
        refresh.setOnClickListener(v -> refreshAll(true));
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
        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(16));
        grid.setVerticalSpacing(dp(12));
        grid.setPadding(dp(4), dp(14), dp(4), dp(8));
        grid.setVerticalScrollBarEnabled(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        grid.setOnItemClickListener((parent, view, position, id) -> openVideo(pending.get(position).video));
        grid.setRecyclerListener(view -> ((VideoCard) view).preview.visible(false));
        grid.setOnFocusChangeListener((v, focus) -> {
            if (grid.getSelectedView() != null) style(grid.getSelectedView(), focus);
        });
        grid.setOnKeyListener((v, key, event) -> key == KeyEvent.KEYCODE_DPAD_UP
                && event.getAction() == KeyEvent.ACTION_DOWN && grid.getSelectedItemPosition() < 3
                && bell.requestFocus());
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        caughtUp = label("You're all caught up.", 20);
        caughtUp.setGravity(Gravity.CENTER);
        root.addView(caughtUp, new LinearLayout.LayoutParams(-1, 0, 1));
        grid.setVisibility(View.GONE);
        caughtUp.setVisibility(View.GONE);
        View.OnKeyListener headerDown = (v, key, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN || key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
            if (newOnly) {
                if (!pending.isEmpty()) grid.requestFocus();
            } else focusColumn(selectedIndex(), selectedVideo);
            return true;
        };
        bell.setOnKeyListener(headerDown);
        refresh.setOnKeyListener(headerDown);
        add.setOnKeyListener(headerDown);
        FrameLayout screen = new FrameLayout(this);
        screen.addView(root, new FrameLayout.LayoutParams(-1, -1));
        ProgressBar startup = new ProgressBar(this);
        startup.setContentDescription("Loading videos");
        screen.addView(startup, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        setContentView(screen);
        root.getViewTreeObserver().addOnScrollChangedListener(() -> viewportChanged = true);
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> viewportChanged = true);
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (viewportChanged && columns != null) {
                viewportChanged = false;
                preparePreviews();
            }
            return true;
        });
        // Let the loading indicator draw before building the first set of cards.
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                worker.execute(() -> loadHome(screen, startup));
                return true;
            }
        });
    }

    private void loadHome(FrameLayout screen, ProgressBar startup) {
        try {
            data = store.load();
            lastRefresh = getPreferences(MODE_PRIVATE).getLong("lastRefresh", 0);
        } catch (Exception e) {
            cacheFailed = true;
            message("Cache could not be read. Restart after checking app storage; it has not been overwritten.");
        }
        publish();
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            screen.removeView(startup);
            loaded = true;
            refreshAll(false);
        });
    }

    @Override protected void onStart() {
        super.onStart();
        if (loaded) refreshAll(false);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("channel", selectedChannel);
        state.putInt("video", selectedVideo);
    }

    private void publish() {
        List<FeedStore.Channel> snapshot = new ArrayList<>(data);
        List<NewVideos.Item> items = NewVideos.collect(snapshot);
        java.time.Instant now = java.time.Instant.now();
        List<List<String>> labels = new ArrayList<>();
        for (FeedStore.Channel channel : snapshot) {
            List<String> rows = new ArrayList<>();
            for (FeedStore.Video video : channel.videos) {
                rows.add((video.views >= 0 ? VideoText.views(video.views) + "   " : "")
                        + VideoText.posted(video.published, now));
            }
            labels.add(rows);
        }
        runOnUiThread(() -> {
            if (isDestroyed()) return;
            List<FeedStore.Channel> previous = channels;
            channels = snapshot;
            cardLabels = labels;
            if (newOnly) showGrid(items);
            else {
                pending = items;
                if (!updateCards(previous, labels)) renderHome(labels);
            }
            updateBell();
            if (manager != null && manager.isShowing()) renderManager();
        });
    }

    private void updateBell() {
        int count = pending.size();
        badge.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        badge.setText(count > 99 ? "99+" : Integer.toString(count));
        bell.setSelected(newOnly);
        bell.setContentDescription("New videos, " + (newOnly ? "on" : "off") + ", " + count + " pending");
        style(bell, bell.hasFocus());
    }

    private void showGrid(List<NewVideos.Item> items) {
        boolean focused = grid.hasFocus();
        int index = grid.getSelectedItemPosition();
        if (index >= 0 && index < pending.size()) {
            String id = pending.get(index).video.id;
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).video.id.equals(id)) { index = i; break; }
            }
        }
        pending = items;
        horizontal.setVisibility(View.GONE);
        if (grid.getAdapter() == null) grid.setAdapter(adapter);
        else adapter.notifyDataSetChanged();
        grid.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        caughtUp.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        caughtUp.setText(cacheFailed ? "Local cache unavailable." : channels.isEmpty()
                ? "Add a channel with + to get started." : "You're all caught up.");
        if (items.isEmpty()) {
            if (focused || !loaded) bell.requestFocus();
        } else {
            grid.setSelection(Math.max(0, Math.min(index, items.size() - 1)));
            if (focused || !loaded) grid.requestFocus();
        }
    }

    private void openVideo(FeedStore.Video video) {
        startActivity(new Intent(this, PlayerActivity.class).putExtra("video", video.id));
        worker.execute(() -> {
            if (!NewVideos.opened(data, video.id)) return;
            List<NewVideos.Item> items = NewVideos.collect(data);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (newOnly) showGrid(items); else pending = items;
                updateBell();
            });
            try { store.save(data); }
            catch (Exception e) { message("Could not save new videos."); }
        });
    }

    private final class PendingAdapter extends BaseAdapter {
        @Override public int getCount() { return pending.size(); }
        @Override public NewVideos.Item getItem(int position) { return pending.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
            NewVideos.Item item = getItem(position);
            VideoCard card = recycled == null ? new VideoCard(true) : (VideoCard) recycled;
            FeedStore.Channel channel = channels.get(item.channel);
            String name = channel.name.isEmpty() ? channel.handle : channel.name;
            card.byline.setText(name);
            card.bind(item.video, cardLabels.get(item.channel).get(item.row));
            card.setContentDescription(name + ". " + item.video.title + ". " + card.metadata.getText());
            card.preview.visible(true);
            style(card, grid.hasFocus() && grid.getSelectedItemPosition() == position);
            return card;
        }
    }

    private void refreshAll(boolean manual) {
        if (!loaded || refreshing || cacheFailed || channels.isEmpty() || isDestroyed()
                || !FeedRefresh.due(System.currentTimeMillis(), lastRefresh, manual)) return;
        refreshing = true;
        refresh.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        progress.setIndeterminate(true);
        worker.execute(() -> {
            int total = data.size();
            try {
                int failures = FeedRefresh.run(data, store::refresh, done -> runOnUiThread(() -> {
                    progress.setIndeterminate(false);
                    progress.setMax(total);
                    progress.setProgress(done);
                }));
                if (failures < total) {
                    publish();
                    store.save(data);
                    long completed = System.currentTimeMillis();
                    getPreferences(MODE_PRIVATE).edit().putLong("lastRefresh", completed).apply();
                    runOnUiThread(() -> lastRefresh = completed);
                }
                if (failures > 0) message("Could not refresh " + failures + " channel(s). Cached videos were kept.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                message("Could not save feed cache: " + e.getMessage());
            } finally {
                runOnUiThread(() -> { refreshing = false; refresh.setEnabled(true); progress.setVisibility(View.INVISIBLE); });
            }
        });
    }

    // Load the viewport first, then one neighboring column and row in each direction.
    private void preparePreviews() {
        int left = horizontal.getScrollX(), right = left + horizontal.getWidth();
        List<Thumbnails.Preview> nearby = new ArrayList<>();
        for (int c = 0; c < cards.size(); c++) {
            LinearLayout column = (LinearLayout) columns.getChildAt(c);
            ScrollView scroll = (ScrollView) column.getChildAt(1);
            int top = scroll.getScrollY(), bottom = top + scroll.getHeight();
            boolean visible = column.getRight() > left && column.getLeft() < right;
            boolean adjacent = column.getRight() + column.getWidth() > left
                    && column.getLeft() - column.getWidth() < right;
            for (View view : cards.get(c)) {
                if (!(view instanceof VideoCard)) continue;
                Thumbnails.Preview preview = ((VideoCard) view).preview;
                if (visible && view.getBottom() > top && view.getTop() < bottom) preview.visible(true);
                else if (adjacent && view.getBottom() + view.getHeight() > top
                        && view.getTop() - view.getHeight() < bottom) nearby.add(preview);
                else preview.visible(false);
            }
        }
        for (Thumbnails.Preview preview : nearby) preview.visible(true);
    }

    // Keep scroll positions, focus and decoded previews when refreshing the same channels.
    private boolean updateCards(List<FeedStore.Channel> previous, List<List<String>> labels) {
        if (channels.isEmpty() || previous.size() != channels.size()) return false;
        for (int i = 0; i < channels.size(); i++) {
            FeedStore.Channel old = previous.get(i), fresh = channels.get(i);
            if (!old.id.equals(fresh.id) || old.videos.size() != fresh.videos.size()) return false;
        }
        for (int i = 0; i < channels.size(); i++) {
            FeedStore.Channel fresh = channels.get(i);
            if (!previous.get(i).name.equals(fresh.name)) {
                LinearLayout column = (LinearLayout) columns.getChildAt(i);
                ((TextView) column.getChildAt(0)).setText(fresh.name);
            }
            for (int row = 0; row < fresh.videos.size(); row++) {
                VideoCard card = (VideoCard) cards.get(i).get(row);
                card.bind(fresh.videos.get(row), labels.get(i).get(row));
            }
        }
        return true;
    }

    private final class VideoCard extends LinearLayout {
        private final Thumbnails.Preview preview = thumbnails.image(MainActivity.this);
        private final TextView title = label("", 16), metadata = label("", 12);
        private final TextView byline;
        private FeedStore.Video video;

        VideoCard(boolean inGrid) {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setFocusable(!inGrid);
            setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
            setPadding(dp(8), dp(8), dp(8), dp(10));
            addView(preview, new LayoutParams(-1, dp(154)));
            title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            addView(title, new LayoutParams(-1, dp(48)));
            byline = inGrid ? label("", 14) : null;
            if (inGrid) {
                byline.setSingleLine(true);
                byline.setEllipsize(android.text.TextUtils.TruncateAt.END);
                byline.setTypeface(null, Typeface.BOLD);
                addView(byline, new LayoutParams(-1, dp(22)));
            }
            metadata.setSingleLine(true);
            metadata.setEllipsize(android.text.TextUtils.TruncateAt.END);
            metadata.setCompoundDrawablePadding(dp(5));
            addView(metadata);
            if (!inGrid) setOnClickListener(v -> openVideo(video));
            style(this, false);
        }

        @Override public void setSelected(boolean selected) {
            super.setSelected(selected);
            if (byline != null) style(this, selected && grid.hasFocus());
        }

        void bind(FeedStore.Video next, String info) {
            FeedStore.Video old = video;
            video = next;
            if (old == null || !old.thumbnail.equals(next.thumbnail)) preview.bind(next.thumbnail);
            if (old == null || !old.title.equals(next.title)) title.setText(next.title);
            if (old == null || (old.views >= 0) != (next.views >= 0)) {
                metadata.setCompoundDrawablesWithIntrinsicBounds(next.views >= 0 ? R.drawable.ic_views : 0, 0, 0, 0);
                for (Drawable d : metadata.getCompoundDrawables()) if (d != null) d.setTint(metadata.getCurrentTextColor());
            }
            if (!info.contentEquals(metadata.getText())) metadata.setText(info);
            if (old == null || !old.title.equals(next.title) || old.views != next.views
                    || !old.published.equals(next.published)) {
                setContentDescription(next.title + (next.views >= 0 ? ". " + next.views + " views" : "")
                        + ". " + next.published.substring(0, 10));
            }
        }
    }

    private void renderHome(List<List<String>> labels) {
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
                empty.setOnClickListener(v -> refreshAll(true));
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
                    if (key == KeyEvent.KEYCODE_DPAD_UP) { bell.requestFocus(); return true; }
                    return key == KeyEvent.KEYCODE_DPAD_DOWN;
                });
            }
            for (int r = 0; r < channel.videos.size(); r++) {
                final int row = r;
                FeedStore.Video video = channel.videos.get(r);
                VideoCard card = new VideoCard(false);
                card.bind(video, labels.get(c).get(r));
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-1, -2);
                vp.setMargins(dp(3), dp(3), dp(3), dp(10));
                videos.addView(card, vp);
                list.add(card);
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
                        if (row == 0) bell.requestFocus(); else list.get(row - 1).requestFocus();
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
        LinearLayout rendered = columns;
        horizontal.post(() -> {
            if (columns != rendered) return;
            int index = selectedIndex();
            if (restore) focusColumn(index, selectedVideo);
            else horizontal.scrollTo(columns.getChildAt(index).getLeft(), 0);
        });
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
        if (b == bell && newOnly) {
            bg.setColor(focus ? 0xFF5DDDA6 : 0xFF205840);
            bg.setStroke(dp(2), focus ? Color.WHITE : 0xFFA7E8CB);
            if (!focus) color = 0xFFA7E8CB;
        }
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
