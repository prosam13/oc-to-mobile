package com.spz.octomobile.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;

import com.spz.octomobile.R;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Свой файловый браузер для выбора рабочей папки.
 *
 * Работает на {@link File} через legacy-доступ к внешнему хранилищу
 * (targetSdk 28), без SAF и без внешних зависимостей.
 *
 * Контракт с вызывающим экраном:
 * вход — {@link #EXTRA_START_PATH} (String), {@link #EXTRA_TITLE} (String);
 * успех — {@link #EXTRA_PICKED_PATH} (String), {@link #EXTRA_CAN_WRITE} (boolean);
 * отмена — {@link Activity#RESULT_CANCELED}.
 */
public class FolderPickerActivity extends Activity {

    public static final String EXTRA_START_PATH = "start_path";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_PICKED_PATH = "picked_path";
    public static final String EXTRA_CAN_WRITE = "can_write";

    private static final String STATE_DIR = "picker_dir";
    private static final String DEFAULT_START_PATH = "/storage/emulated/0";

    private static final Comparator<File> BY_NAME = new Comparator<File>() {
        @Override
        public int compare(File left, File right) {
            return left.getName().compareToIgnoreCase(right.getName());
        }
    };

    private TextView titleView;
    private TextView pathView;
    private TextView countView;
    private ImageButton upButton;
    private ListView listView;
    private View emptyState;
    private View errorState;

    private FolderAdapter adapter;
    private File currentDir;
    private final List<File> folders = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_folder_picker);

        titleView = findViewById(R.id.picker_title);
        pathView = findViewById(R.id.path);
        countView = findViewById(R.id.count);
        upButton = findViewById(R.id.up);
        listView = findViewById(R.id.list);
        emptyState = findViewById(R.id.empty_state);
        errorState = findViewById(R.id.error_state);

        applyTitle(getIntent().getStringExtra(EXTRA_TITLE));

        adapter = new FolderAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                open(position);
            }
        });
        listView.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(android.widget.AdapterView<?> parent, View view,
                                           int position, long id) {
                if (position < 0 || position >= folders.size()) {
                    return false;
                }
                pick(folders.get(position));
                return true;
            }
        });

        upButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goUp();
            }
        });

        findViewById(R.id.pick).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (currentDir != null) {
                    pick(currentDir);
                }
            }
        });

        findViewById(R.id.cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancel();
            }
        });

        findViewById(R.id.request_access).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancel();
            }
        });

        navigateTo(restoredDir(savedInstanceState, startDir(getIntent())));
    }

    // ------------------------------------------------------------------ навигация

    private void open(int position) {
        if (position < 0 || position >= folders.size()) {
            return;
        }
        File target = folders.get(position);
        if (target.isDirectory()) {
            navigateTo(target);
        }
    }

    private void goUp() {
        if (currentDir == null) {
            return;
        }
        File parent = currentDir.getParentFile();
        if (parent != null) {
            navigateTo(parent);
        }
    }

    private void navigateTo(File dir) {
        currentDir = dir;
        folders.clear();

        boolean denied = true;
        if (dir != null && dir.isDirectory()) {
            File[] found = null;
            try {
                found = dir.listFiles();
            } catch (SecurityException ignored) {
                found = null;
            }
            if (found != null) {
                denied = false;
                for (File child : found) {
                    String name = child.getName();
                    if (!name.startsWith(".") && child.isDirectory()) {
                        folders.add(child);
                    }
                }
                Collections.sort(folders, BY_NAME);
            }
        }

        adapter.notifyDataSetChanged();
        renderHeader(denied);
        renderStates(denied);
    }

    private void renderHeader(boolean denied) {
        String path = currentDir != null ? currentDir.getAbsolutePath() : DEFAULT_START_PATH;
        pathView.setText(path);
        countView.setText(denied
                ? com.spz.octomobile.UiText.get(this, "folder.unreadable")
                : com.spz.octomobile.UiText.get(this, "folder.count", folders.size()));

        boolean canGoUp = currentDir != null && currentDir.getParentFile() != null;
        upButton.setEnabled(canGoUp);
        upButton.setAlpha(canGoUp ? 1f : 0.25f);
    }

    private void renderStates(boolean denied) {
        errorState.setVisibility(denied ? View.VISIBLE : View.GONE);
        emptyState.setVisibility(!denied && folders.isEmpty() ? View.VISIBLE : View.GONE);
        listView.setVisibility(denied ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------------ вход / выход

    private void pick(File dir) {
        setResult(RESULT_OK, new Intent()
                .putExtra(EXTRA_PICKED_PATH, dir.getAbsolutePath())
                .putExtra(EXTRA_CAN_WRITE, dir.canWrite()));
        finish();
    }

    private void cancel() {
        setResult(RESULT_CANCELED);
        finish();
    }

    @Override
    public void onBackPressed() {
        if (currentDir != null) {
            File parent = currentDir.getParentFile();
            if (parent != null) {
                navigateTo(parent);
                return;
            }
        }
        cancel();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (currentDir != null) {
            outState.putString(STATE_DIR, currentDir.getAbsolutePath());
        }
    }

    // ------------------------------------------------------------------ стартовое состояние

    private void applyTitle(String title) {
        if (title == null || title.trim().length() == 0) {
            titleView.setVisibility(View.GONE);
            return;
        }
        titleView.setText(title.trim());
        titleView.setVisibility(View.VISIBLE);
    }

    private static File startDir(Intent intent) {
        String raw = intent != null ? intent.getStringExtra(EXTRA_START_PATH) : null;
        return existingDir(raw, null);
    }

    private static File restoredDir(Bundle state, File fallback) {
        if (state == null) {
            return fallback;
        }
        return existingDir(state.getString(STATE_DIR), fallback);
    }

    private static File existingDir(String raw, File fallback) {
        if (raw != null && raw.trim().length() > 0) {
            File candidate = new File(raw.trim());
            if (candidate.isDirectory()) {
                return candidate;
            }
        }
        if (fallback != null) {
            return fallback;
        }
        File external = Environment.getExternalStorageDirectory();
        if (external != null && external.isDirectory()) {
            return external;
        }
        return new File("/");
    }

    // ------------------------------------------------------------------ адаптер

    private class FolderAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return folders.size();
        }

        @Override
        public File getItem(int position) {
            return folders.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(FolderPickerActivity.this)
                        .inflate(R.layout.item_folder, parent, false);
            }
            TextView name = row.findViewById(R.id.folder_name);
            name.setText(getItem(position).getName());
            return row;
        }
    }
}
