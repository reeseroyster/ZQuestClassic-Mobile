package org.zquestclassic.android;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.liballeg.android.PlayerActivity;
import org.liballeg.android.Theme8;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Lets the user select a .qst or a .zip containing a quest. */
public final class MainActivity extends Activity {
    private static final int REQUEST_QUEST = 1;
    private static final int REQUEST_FOLDER = 2;
    private static final int REQUEST_EXPORT = 3;
    private static final int REQUEST_IMPORT = 4;
    private static final long MAX_QUEST_BYTES = 1024L * 1024L * 1024L;

    private final ExecutorService importer = Executors.newSingleThreadExecutor();
    private Button chooseButton;
    private View welcomeOverlay;
    private ProgressBar progress;
    private TextView status;

    private LinearLayout content;
    private QuestShelf shelf;
    private Uri folderUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        showLibraryScreen();

        String storedUri = getSharedPreferences("zquestclassic", MODE_PRIVATE).getString("folder-uri", null);
        if (storedUri != null) {
            try {
                folderUri = Uri.parse(storedUri);
            } catch (Exception e) {
                folderUri = null;
            }
        }

        Uri incoming = getIntent() == null ? null : getIntent().getData();
        if (incoming != null) {
            importQuest(incoming);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A quest-switch from the in-game cog menu wrote selected-quest.txt and a
        // companion marker before the game shut down; boot that quest immediately
        // instead of pausing on the list. Marker is a file because the library and
        // the game run in separate processes (SharedPreferences would be stale).
        if (new java.io.File(getFilesDir(), "pending-quest.txt").exists()) {
            new java.io.File(getFilesDir(), "pending-quest.txt").delete();
            try { copyResourcesIfNeeded(); } catch (Exception ignored) { }
            startActivity(new Intent(this, PlayerActivity.class));
            return;
        }
        refreshLibrary();
    }

    private void showLibraryScreen() {
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Theme8.INK);
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });

        TextView title = new TextView(this);
        title.setText("ZQUEST CLASSIC");
        title.setTextSize(20);
        title.setTextColor(getColor(R.color.shelf_green));
        title.setTypeface(Theme8.font(this));
        title.setGravity(Gravity.CENTER);
        title.setPadding(dp(16), dp(18), dp(16), dp(10));
        content.addView(title, new LinearLayout.LayoutParams(-1, -2));

        shelf = new QuestShelf(this, Theme8.font(this), this::playQuest, this::confirmRemove);
        content.addView(shelf, new LinearLayout.LayoutParams(-1, 0, 1f));

        // "Import file" is intentionally not shown; the field stays assigned so the
        // external open-with import path (importQuest) can keep toggling it safely.
        chooseButton = new Button(this);

        progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(-2, -2);
        progressParams.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(progress, progressParams);

        // Imports and exports report here. It takes no room until there is something to say.
        status = new TextView(this) {
            @Override public void setText(CharSequence text, BufferType type) {
                super.setText(text, type);
                setVisibility(android.text.TextUtils.isEmpty(text) ? View.GONE : View.VISIBLE);
            }
        };
        status.setText("");
        status.setGravity(Gravity.CENTER);
        Theme8.text(status, 10, Theme8.GOLD);
        status.setPadding(dp(16), dp(6), dp(16), dp(6));
        content.addView(status, new LinearLayout.LayoutParams(-1, -2));

        // ZC's own title screen is where save slots, save names and per-quest saves
        // live; the library otherwise boots straight into one pinned quest. A marker
        // of "-" tells the engine not to pin a quest, so it shows the title.
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(dp(12), 0, dp(12), dp(12));
        addShelfAction(actions, "ADD", this::openDocumentPicker);
        addShelfAction(actions, "LOAD", this::showLoadGame);
        addShelfAction(actions, "TITLE", () -> launch("-", "Could not open title screen: "));
        addShelfAction(actions, "MORE", this::showLibraryOptions);
        content.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        // The first-run welcome is drawn on top until at least one quest is added.
        FrameLayout root = new FrameLayout(this);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        welcomeOverlay = buildWelcome();
        root.addView(welcomeOverlay, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        // If the user already picked a quest folder, auto-import any quests that
        // were added to it since the last time ("drop a game in, play it").
        importNewQuestsFromSavedFolder();
    }

    private void addShelfAction(LinearLayout row, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(11);
        button.setSingleLine(true);
        button.setTypeface(Theme8.font(this));
        button.setTextColor(getColor(R.color.shelf_cream));
        button.setBackgroundResource(R.drawable.shelf_button);
        button.setStateListAnimator(null);
        button.setPadding(0, 0, 0, 0);
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(50), 1f);
        lp.setMargins(dp(5), 0, dp(5), 0);
        row.addView(button, lp);
    }

    /** Removes a quest and its music from the app. Saves stay, so adding it again picks up where it was. */
    private void confirmRemove(QuestShelf.Item item) {
        Theme8.show(new AlertDialog.Builder(this).setTitle("Remove " + item.title + "?")
            .setMessage("Your saves stay on this phone. You can add the quest again later.")
            .setNegativeButton("Keep", null)
            .setPositiveButton("Remove", (d, w) -> removeQuest(item)));
    }

    private void removeQuest(QuestShelf.Item item) {
        File quests = new File(getFilesDir(), "quests"), top = item.file;
        while (top.getParentFile() != null && !top.getParentFile().equals(quests)) top = top.getParentFile();
        if (top.getParentFile() == null) return;              // not inside our library: leave it alone
        if (countQuests(top) > 1) top = item.file;            // the folder holds other quests too
        java.util.Set<String> removed = removedQuests();
        removed.add(item.title.toLowerCase(Locale.ROOT));
        removed.add(stripQstSuffix(top.getName()).toLowerCase(Locale.ROOT));
        setRemovedQuests(removed);
        deleteTree(top);
        new File(new File(getFilesDir(), "covers"), item.title + ".png").delete();
        refreshLibrary();
    }

    private static int countQuests(File f) {
        File[] kids = f.listFiles();
        if (kids == null) return f.getName().toLowerCase(Locale.ROOT).endsWith(".qst") ? 1 : 0;
        int n = 0;
        for (File k : kids) n += countQuests(k);
        return n;
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    /** Quests the player removed; the folder sync must not bring them back by itself. */
    private java.util.Set<String> removedQuests() {
        return new java.util.HashSet<>(getSharedPreferences("zquestclassic", MODE_PRIVATE).getStringSet("removed-quests", new java.util.HashSet<>()));
    }

    private void setRemovedQuests(java.util.Set<String> names) {
        getSharedPreferences("zquestclassic", MODE_PRIVATE).edit().putStringSet("removed-quests", names).apply();
    }

    private void playQuest(File quest) { launch(quest.getAbsolutePath(), "Could not start quest: "); }

    private boolean launching;

    private void launch(String questLine, String failure) {
        if (launching) return;
        launching = true;
        if (!resourceMarker().isFile()) {           // first game only: unpacks about 150 MB
            progress.setVisibility(View.VISIBLE);
            status.setText("Getting ready. This happens once.");
        }
        importer.execute(() -> {
            try {
                copyResourcesIfNeeded();
                try (FileOutputStream output = new FileOutputStream(new File(getFilesDir(), "selected-quest.txt"))) {
                    output.write((questLine + "\n").getBytes(StandardCharsets.UTF_8));
                }
                runOnUiThread(() -> { launchDone(); startActivity(new Intent(this, PlayerActivity.class)); });
            } catch (Exception e) {
                runOnUiThread(() -> { launchDone(); Theme8.toast(this, failure + e.getMessage(), true); });
            }
        });
    }

    private void launchDone() {
        launching = false;
        progress.setVisibility(View.GONE);
        status.setText("");
    }

    private String lastPlayed() {
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.FileReader(new File(getFilesDir(), "selected-quest.txt")))) {
            return in.readLine();
        } catch (java.io.IOException none) {
            return null;
        }
    }

    private void refreshLibrary() {
        if (content == null) return;

        List<QuestShelf.Item> shelfItems = new ArrayList<>();
        File covers = new File(getFilesDir(), "covers");

        // Quests already copied into app storage. A directly imported .qst sits
        // in quests/ as a file; an imported .zip is extracted into a directory
        // next to it, so both shapes have to be handled.
        File questsDir = new File(getFilesDir(), "quests");
        File[] children = questsDir.isDirectory() ? questsDir.listFiles() : null;
        if (children != null) {
            // The packaged resources are copied into files/ as well, and they
            // include example stubs that are not playable quests. Only offer
            // what was actually imported.
            java.util.Set<String> bundled = bundledQuestEntries();
            java.util.List<File> rows = new java.util.ArrayList<>();
            for (File child : children) {
                if (bundled.contains(child.getName())) continue;
                if (child.isFile() && child.getName().toLowerCase(Locale.ROOT).endsWith(".qst")) {
                    rows.add(child);
                } else if (child.isDirectory()) {
                    File qstFile = findFirstQst(child);
                    if (qstFile != null) rows.add(qstFile);
                }
            }
            java.util.Collections.sort(rows, java.util.Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
            for (File qstFile : rows) {
                String name = stripQstSuffix(qstFile.getName());
                shelfItems.add(new QuestShelf.Item(name, qstFile, new File(covers, name + ".png"),
                        new File(new File(getFilesDir(), "saves"), "standalone-" + name + ".sav")));
            }
        }

        // First-run / empty library: show the full-screen welcome so adding quests
        // is the obvious first step. Once quests exist, hide it.
        shelf.setItems(shelfItems, lastPlayed());
        if (shelfItems.isEmpty()) showWelcome(); else { hideWelcome(); shelf.requestFocus(); }

    }

    private void showWelcome() { if (welcomeOverlay != null) welcomeOverlay.setVisibility(View.VISIBLE); }
    private void hideWelcome() { if (welcomeOverlay != null) welcomeOverlay.setVisibility(View.GONE); }

    /** First run: says what the app needs and how to add it. Scrolls on short screens. */
    private View buildWelcome() {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setGravity(Gravity.CENTER);
        w.setPadding(dp(24), dp(20), dp(24), dp(20));

        android.widget.ImageView logo = new android.widget.ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        w.addView(logo, new LinearLayout.LayoutParams(dp(84), dp(84)));
        welcomeText(w, "ZQUEST CLASSIC", 20, Theme8.GREEN, 14);
        welcomeText(w, "Add a quest to start playing.", 12, Theme8.CREAM, 16);
        welcomeText(w, "Quests are .qst or .zip files. You can find free ones at purezc.net.", 9, Theme8.DIM, 12);

        LinearLayout first = new LinearLayout(this), second = new LinearLayout(this);
        addShelfAction(first, "ADD QUESTS", this::openDocumentPicker);
        addShelfAction(second, "USE A FOLDER", this::openFolderPicker);
        int width = Math.min(dp(340), getResources().getDisplayMetrics().widthPixels - dp(48));
        LinearLayout.LayoutParams firstP = new LinearLayout.LayoutParams(width, -2);
        firstP.topMargin = dp(22);
        w.addView(first, firstP);
        LinearLayout.LayoutParams secondP = new LinearLayout.LayoutParams(width, -2);
        secondP.topMargin = dp(10);
        w.addView(second, secondP);

        TextView later = welcomeText(w, "LATER", 10, Theme8.DIM, 8);
        later.setPadding(dp(20), dp(16), dp(20), dp(16));
        later.setFocusable(true);
        later.setOnClickListener(view -> hideWelcome());

        android.widget.ScrollView page = new android.widget.ScrollView(this);
        page.setBackgroundColor(Theme8.INK);
        page.setFillViewport(true);
        page.addView(w, new FrameLayout.LayoutParams(-1, -2));
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        return page;
    }

    private TextView welcomeText(LinearLayout parent, String text, float sp, int color, int top) {
        TextView t = new TextView(this);
        Theme8.text(t, sp, color);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setLineSpacing(0, 1.6f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(top);
        parent.addView(t, lp);
        return t;
    }

    /** Top-level entry names that ship inside the APK's resources/quests folder. */
    private java.util.Set<String> bundledQuestEntries() {
        java.util.Set<String> names = new java.util.HashSet<>();
        try {
            String[] children = getAssets().list("quests");
            if (children != null) Collections.addAll(names, children);
        } catch (Exception noAssets) {
            // Without the asset list nothing is filtered out; the same behaviour
            // as an install that somehow lost them.
        }
        return names;
    }

    private static String stripQstSuffix(String name) {
        return name.replaceFirst("(?i)\\.qst$", "");
    }

    private File findFirstQst(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return null;
        java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File file : files) {
            if (file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".qst")) {
                return file;
            }
        }
        for (File file : files) {
            if (file.isDirectory() && !file.getName().startsWith(".")) {
                File nested = findFirstQst(file);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private void openFolderPicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        // NO EXTRA_INITIAL_URI: providing one makes DocumentsUI on this line show the
        // target folder as "Can't use this folder" + empty (a blocked grant state),
        // whether we point at top-level Download or at the quests subfolder. Let the
        // stock browser open at its root list so the user can navigate to Download /
        // Quests and select it normally (Android then allows the subfolder grant).
        startActivityForResult(picker, REQUEST_FOLDER);
    }

    // ---- Save-state export / import via the SAE tree ----
    // Copies the real ZC .sav files (files/saves) and the per-quest save states
    // (files/savestates/<quest>/slotN.sav) into a user-picked folder, and back.

    private static final String DCMIME_DIR = DocumentsContract.Document.MIME_TYPE_DIR;

    private void openSaveTreePicker(int req) {
        // Same rationale as openFolderPicker: no target uri, let the picker open at
        // its root so the user can choose a flash drive / Downloads folder cleanly.
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), req);
    }

    // ---- Library "Load game": pick a save state, boot straight into it. ----
    // Scoped strictly per quest: each slot is stored under its quest's key, so
    // choosing a slot always loads into THAT quest (never into whatever is
    // currently pinned).

    private void showLibraryOptions() {
        final QuestShelf.Item quest = shelf.selected();
        List<String> items = new ArrayList<>(java.util.Arrays.asList("Add quest", "Select folder", "Export saves", "Import saves"));
        if (quest != null) items.add("Remove " + quest.title);
        Theme8.show(new AlertDialog.Builder(this).setTitle("Options")
            .setItems(items.toArray(new String[0]), (d, w) -> {
                if (w == 0) openDocumentPicker();
                else if (w == 1) openFolderPicker();
                else if (w == 2) openSaveTreePicker(REQUEST_EXPORT);
                else if (w == 3) openSaveTreePicker(REQUEST_IMPORT);
                else if (w == 4) confirmRemove(quest);
            }));
    }

    private void showLoadGame() {
        java.io.File statesRoot = new java.io.File(getFilesDir(), "savestates");
        java.io.File[] questDirs = statesRoot.listFiles(File::isDirectory);
        List<String> labels = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        List<File> files = new ArrayList<>();
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("h:mm a", java.util.Locale.US);
        if (questDirs != null) for (java.io.File qd : questDirs) {
            File[] slots = qd.listFiles((d, n) -> n.endsWith(".sav"));
            if (slots == null) continue;
            for (File s : slots) {
                keys.add(qd.getName());
                files.add(s);
                String slotNo = s.getName().replaceFirst("slot", "").replaceFirst("\\.sav$", "");
                labels.add(qd.getName() + ", slot " + slotNo
                        + " (" + fmt.format(new java.util.Date(s.lastModified())) + ")");
            }
        }
        if (labels.isEmpty()) {
            Theme8.toast(this, "No save states yet. Make one in a game: Game > Saves > Save State.", true);
            return;
        }
        String[] items = labels.toArray(new String[0]);
        Theme8.show(new AlertDialog.Builder(this).setTitle("Load game")
            .setItems(items, (d, w) -> launchSaveState(keys.get(w), files.get(w))));
    }

    private void launchSaveState(String questKey, File slotFile) {
        try {
            // 1) Stage this slot as the quest's live full-world state (.state) —
            //    the file quick-load actually reads.
            File quickDir = new File(getFilesDir(), "quick");
            if (!quickDir.exists()) quickDir.mkdirs();
            copyStream(slotFile, new File(quickDir, questKey + ".state"));
            // 2) Find and pin the matching quest.
            File quest = findQuestFile(questKey);
            if (quest == null) {
                Theme8.toast(this, "Quest file for \"" + questKey + "\" not found", true);
                return;
            }
            File marker = new File(getFilesDir(), "selected-quest.txt");
            try (FileOutputStream o = new FileOutputStream(marker)) {
                o.write(quest.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            }
            // 3) Engine marker: on boot, load this saved state on the first frame.
            copyResourcesIfNeeded();
            new File(getFilesDir(), "pending-quickload.txt").createNewFile();
            startActivity(new Intent(this, PlayerActivity.class));
        } catch (Exception e) {
            Theme8.toast(this, "Couldn't load: " + e.getMessage(), true);
        }
    }

    private void copyStream(File from, File to) throws java.io.IOException {
        try (FileInputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** Finds the .qst whose filename (minus .qst) equals key, anywhere under files/quests. */
    private File findQuestFile(String key) {
        java.util.ArrayDeque<File> stack = new java.util.ArrayDeque<>();
        stack.push(new File(getFilesDir(), "quests"));
        while (!stack.isEmpty()) {
            File d = stack.pop();
            File[] kids = d.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k.isDirectory()) stack.push(k);
                else if (k.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".qst")) {
                    String base = k.getName();
                    base = base.substring(0, base.length() - 4);
                    if (base.equals(key)) return k;
                }
            }
        }
        return null;
    }

    /** One child of <dirId> in <tree>; {documentId, displayName, mime}. */
    private List<String[]> treeChildren(ContentResolver cr, Uri tree, String dirId) {
        List<String[]> out = new ArrayList<>();
        Uri q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId);
        try (Cursor c = cr.query(q, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                out.add(new String[]{ c.getString(0), c.getString(1), c.getString(2), c.isNull(3) ? "0" : c.getString(3) });
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Returns the document Uri of the named directory inside <dirId>, or null. */
    private Uri findTreeDir(ContentResolver cr, Uri tree, String dirId, String name) {
        for (String[] child : treeChildren(cr, tree, dirId)) {
            if (name.equals(child[1]) && DCMIME_DIR.equals(child[2]))
                return DocumentsContract.buildDocumentUriUsingTree(tree, child[0]);
        }
        return null;
    }

    /** The document Uri of <name> inside <dirId>, creating the directory if needed. */
    private Uri ensureTreeDir(ContentResolver cr, Uri tree, String dirId, String name) throws Exception {
        Uri exist = findTreeDir(cr, tree, dirId, name);
        if (exist != null) return exist;
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, dirId);
        Uri created = DocumentsContract.createDocument(cr, parent, DCMIME_DIR, name);
        if (created == null) throw new java.io.IOException("create folder " + name);
        return created;
    }

    /** Writes a local File into the tree as <name> inside <dirId>, replacing it. */
    private void putFileToTree(ContentResolver cr, Uri tree, String dirId, String name, File src) throws Exception {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, dirId);
        // createDocument never replaces: a second backup used to become "name (1)", which
        // import then ignored in favor of the old one.
        Uri doc = null;
        for (String[] c : treeChildren(cr, tree, dirId))
            if (name.equals(c[1])) doc = DocumentsContract.buildDocumentUriUsingTree(tree, c[0]);
        if (doc == null) doc = DocumentsContract.createDocument(cr, parent, "application/octet-stream", name);
        if (doc == null) throw new java.io.IOException("create file " + name);
        try (InputStream in = new FileInputStream(src);
             OutputStream out = cr.openOutputStream(doc, "wt")) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private void exportSaves(Uri tree) {
        status.setText("Exporting saves...");
        importer.execute(() -> {
            int count = 0;
            try {
                ContentResolver cr = getContentResolver();
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                Uri top = ensureTreeDir(cr, tree, rootId, "ZQuest-Saves");
                String topId = DocumentsContract.getDocumentId(top);

                File savesLocal = new File(getFilesDir(), "saves");
                Uri savesDoc = ensureTreeDir(cr, tree, topId, "saves");
                String savesId = DocumentsContract.getDocumentId(savesDoc);
                File[] savFiles = savesLocal.listFiles((d, n) -> n.endsWith(".sav") || "order.txt".equals(n));
                if (savFiles != null) for (File f : savFiles) { putFileToTree(cr, tree, savesId, f.getName(), f); count++; }

                File statesLocal = new File(getFilesDir(), "savestates");
                Uri statesDoc = ensureTreeDir(cr, tree, topId, "savestates");
                String statesId = DocumentsContract.getDocumentId(statesDoc);
                File[] questDirs = statesLocal.listFiles(File::isDirectory);
                if (questDirs != null) for (File qd : questDirs) {
                    Uri qdDoc = ensureTreeDir(cr, tree, statesId, qd.getName());
                    String qdId = DocumentsContract.getDocumentId(qdDoc);
                    File[] slots = qd.listFiles((d, n) -> n.endsWith(".sav"));
                    if (slots != null) for (File s : slots) { putFileToTree(cr, tree, qdId, s.getName(), s); count++; }
                }
                final int done = count;
                runOnUiThread(() -> {
                    status.setText("");
                    Theme8.toast(this, "Exported " + done + " save(s) to ZQuest-Saves", true);
                });
            } catch (Exception e) {
                runOnUiThread(() -> { status.setText(""); Theme8.toast(this, "Export failed: " + e.getMessage(), true); });
            }
        });
    }

    // Select folder = import every quest stored in the picked folder (recursively).
    private void importFolder(Uri tree) {
        setRemovedQuests(new java.util.HashSet<>());      // picking the folder again asks for all of it
        status.setText("Importing quests from folder...");
        importer.execute(() -> {
            final int[] count = {0};
            String err = null;
            try {
                count[0] = walkAndImport(getContentResolver(), tree, DocumentsContract.getTreeDocumentId(tree));
            } catch (Exception e) { err = e.getMessage(); }
            final String ferr = err;
            runOnUiThread(() -> {
                status.setText("");
                if (ferr != null) Theme8.toast(this, "Import failed: " + ferr, true);
                else Theme8.toast(this, "Imported " + count[0] + " quest(s) from folder.", true);
                refreshLibrary();
            });
        });
    }

    private static final String[] MUSIC_EXTENSIONS = {
        ".it", ".mod", ".mp3", ".ogg", ".s3m", ".spc", ".gym", ".nsf", ".gbs", ".vgm", ".xm", ".mid", ".midi"
    };

    private static boolean isMusicFileName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : MUSIC_EXTENSIONS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    /** Preserves exact characters needed by zcmusic filename matching, rejecting path traversal. */
    private static String safeRawFileName(String name) {
        if (name == null) return null;
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.equals(".") || trimmed.equals("..")
                || trimmed.contains("/") || trimmed.contains("\\")) {
            return null;
        }
        return trimmed;
    }

    /** Queries document size in bytes for a SAF document Uri, or -1 if unavailable. */
    private long queryDocumentSize(ContentResolver cr, Uri doc) {
        try (Cursor c = cr.query(doc, new String[]{ OpenableColumns.SIZE }, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) { }
        return -1;
    }

    /** Copies a SAF document to dst unless dst already exists with the same non-zero size. Returns true if copied. */
    private boolean copySafFileIfNeeded(ContentResolver cr, Uri doc, File dst) throws Exception {
        long srcSize = queryDocumentSize(cr, doc);
        if (dst.isFile() && dst.length() > 0 && (srcSize < 0 || dst.length() == srcSize)) {
            return false;
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IllegalStateException("cannot create dir " + parent.getName());
        }
        try (InputStream in = cr.openInputStream(doc)) {
            if (in == null) throw new IllegalStateException("cannot open " + dst.getName());
            copyWhole(in, dst);
        }
        return true;
    }

    /** Returns true if a SAF directory contains music files and no .qst/.zip files. */
    private boolean isMusicOnlyTreeDir(ContentResolver cr, Uri tree, String dirId) {
        boolean hasMusic = false;
        for (String[] c : treeChildren(cr, tree, dirId)) {
            if (DCMIME_DIR.equals(c[2])) continue;
            String n = c[1] == null ? "" : c[1].toLowerCase(Locale.ROOT);
            if (n.endsWith(".qst") || n.endsWith(".zip")) return false;
            if (isMusicFileName(n)) hasMusic = true;
        }
        return hasMusic;
    }

    /** Copies all music files (and nested folders) from a SAF directory into dstDir. Returns count copied. */
    private int copyMusicTreeDir(ContentResolver cr, Uri tree, String srcDirId, File dstDir) throws Exception {
        int copied = 0;
        for (String[] c : treeChildren(cr, tree, srcDirId)) {
            String raw = safeRawFileName(c[1]);
            if (raw == null || raw.startsWith(".")) continue;
            if (DCMIME_DIR.equals(c[2])) {
                copied += copyMusicTreeDir(cr, tree, c[0], new File(dstDir, raw));
            } else if (isMusicFileName(raw)) {
                Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, c[0]);
                if (copySafFileIfNeeded(cr, doc, new File(dstDir, raw))) copied++;
            }
        }
        return copied;
    }

    /**
     * Collects sibling music files and music subdirectories (music/, <qst>_music/, or
     * any subfolder holding music files and no quests) next to a .qst in a SAF folder.
     */
    private void collectSiblingMusic(ContentResolver cr, Uri tree, String qstName,
            List<String[]> siblings, List<String[]> outMusicFiles, List<String[]> outMusicDirs) {
        String qstMusicDir = (qstName + "_music").toLowerCase(Locale.ROOT);
        for (String[] sib : siblings) {
            if (sib[1] == null) continue;
            String lower = sib[1].toLowerCase(Locale.ROOT);
            if (DCMIME_DIR.equals(sib[2])) {
                if (lower.startsWith(".")) continue;
                if (lower.equals("music") || lower.equals(qstMusicDir) || isMusicOnlyTreeDir(cr, tree, sib[0])) {
                    outMusicDirs.add(sib);
                }
            } else if (isMusicFileName(lower)) {
                outMusicFiles.add(sib);
            }
        }
    }

    /**
     * Imports a .qst from a SAF folder along with any sibling music files or music
     * subfolders. If the quest was previously imported as a bare files/quests/<name>.qst
     * without its music, migrates it into files/quests/<stem>/ so saves stay intact
     * (saves are keyed by quest stem) and external music is found.
     * Returns true if the quest or any music file was newly copied.
     */
    private boolean importFolderQstWithMusic(ContentResolver cr, Uri tree, String qstDocId,
            String qstName, List<String[]> siblings, boolean onlySyncMusicIfPresent) throws Exception {
        List<String[]> musicFiles = new ArrayList<>();
        List<String[]> musicDirs = new ArrayList<>();
        collectSiblingMusic(cr, tree, qstName, siblings, musicFiles, musicDirs);
        boolean hasMusic = !musicFiles.isEmpty() || !musicDirs.isEmpty();

        Uri qstUri = DocumentsContract.buildDocumentUriUsingTree(tree, qstDocId);
        if (!hasMusic) {
            if (onlySyncMusicIfPresent) return false;
            copyQuestIntoLibrary(qstUri);
            return true;
        }

        copyResourcesIfNeeded();
        File quests = new File(getFilesDir(), "quests");
        if (!quests.isDirectory() && !quests.mkdirs()) throw new IllegalStateException("cannot create quests dir");

        String safeQst = safeBaseName(qstName);
        String stemDirName = safeFileComponent(stripQstSuffix(safeQst));
        File questDir = new File(quests, stemDirName);
        if (!questDir.isDirectory() && !questDir.mkdirs()) {
            throw new IllegalStateException("cannot create quest dir " + stemDirName);
        }

        boolean changed = false;
        File dstQst = new File(questDir, safeQst);
        if (copySafFileIfNeeded(cr, qstUri, dstQst)) changed = true;

        // Migrate any earlier flat import (files/quests/<name>.qst) so the library
        // does not show a duplicate entry without music.
        File legacyFlat = new File(quests, safeQst);
        if (legacyFlat.isFile() && dstQst.isFile()) {
            legacyFlat.delete();
            changed = true;
        }

        for (String[] mf : musicFiles) {
            String raw = safeRawFileName(mf[1]);
            if (raw == null) continue;
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, mf[0]);
            if (copySafFileIfNeeded(cr, doc, new File(questDir, raw))) changed = true;
        }
        for (String[] md : musicDirs) {
            String raw = safeRawFileName(md[1]);
            if (raw == null) continue;
            if (copyMusicTreeDir(cr, tree, md[0], new File(questDir, raw)) > 0) changed = true;
        }
        return changed;
    }

    /** Recursively imports every .qst/.zip (plus sibling music) under a SAF tree directory; returns how many succeeded. */
    private int walkAndImport(ContentResolver cr, Uri tree, String dirId) {
        int n = 0;
        List<String[]> children = treeChildren(cr, tree, dirId);
        java.util.Set<String> musicDirIds = new java.util.HashSet<>();
        for (String[] child : children) {
            if (DCMIME_DIR.equals(child[2])) continue;
            String base = child[1] == null ? "" : child[1].trim();
            String lower = base.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".qst")) {
                List<String[]> mf = new ArrayList<>();
                List<String[]> md = new ArrayList<>();
                collectSiblingMusic(cr, tree, base, children, mf, md);
                for (String[] d : md) musicDirIds.add(d[0]);
                try { importFolderQstWithMusic(cr, tree, child[0], base, children, false); n++; } catch (Exception ignored) { }
            } else if (lower.endsWith(".zip")) {
                Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, child[0]);
                try { copyQuestIntoLibrary(doc); n++; } catch (Exception ignored) { }
            }
        }
        for (String[] child : children) {
            if (DCMIME_DIR.equals(child[2]) && !musicDirIds.contains(child[0])) {
                n += walkAndImport(cr, tree, child[0]);
            }
        }
        return n;
    }

    // On launch, rescan the saved quest folder and import anything added since —
    // "drop a quest in the folder, reopen the app, it's there to play."
    private void importNewQuestsFromSavedFolder() {
        String saved = getSharedPreferences("zquestclassic", MODE_PRIVATE).getString("folder-uri", null);
        if (saved == null) return;
        final Uri tree = Uri.parse(saved);
        boolean granted = false;
        for (android.content.UriPermission p : getContentResolver().getPersistedUriPermissions()) {
            if (p.isReadPermission() && saved.equals(p.getUri().toString())) { granted = true; break; }
        }
        if (!granted) return;
        final java.util.Set<String> present = existingQuestNames();
        importer.execute(() -> {
            try {
                final int added = walkAndImportNew(getContentResolver(), tree, DocumentsContract.getTreeDocumentId(tree), present);
                if (added > 0) runOnUiThread(() -> {
                    Theme8.toast(this, "Synced " + added + " quest(s) from your folder.", true);
                    refreshLibrary();
                });
            } catch (Exception ignored) { }
        });
    }

    /** Names currently in the library (quest file basenames, lowercased) — used to skip re-imports. */
    private java.util.Set<String> existingQuestNames() {
        java.util.Set<String> names = new java.util.HashSet<>();
        File questsDir = new File(getFilesDir(), "quests");
        File[] children = questsDir.isDirectory() ? questsDir.listFiles() : null;
        if (children != null) for (File c : children) names.add(c.getName().toLowerCase(Locale.ROOT));
        return names;
    }

    private java.util.Set<String> importedSources() {
        return new java.util.HashSet<>(getSharedPreferences("zquestclassic", MODE_PRIVATE)
                .getStringSet("imported-sources", new java.util.HashSet<>()));
    }

    private void rememberSources(java.util.Set<String> sources) {
        getSharedPreferences("zquestclassic", MODE_PRIVATE)
                .edit().putStringSet("imported-sources", sources).apply();
    }

    /** Like walkAndImport, but skips quests already in the library unless they have unsynced sibling music. */
    private int walkAndImportNew(ContentResolver cr, Uri tree, String dirId, java.util.Set<String> present) {
        java.util.Set<String> imported = importedSources();
        int n = 0;
        List<String[]> children = treeChildren(cr, tree, dirId);
        java.util.Set<String> musicDirIds = new java.util.HashSet<>();
        for (String[] child : children) {
            if (DCMIME_DIR.equals(child[2])) continue;
            String base = child[1] == null ? "" : child[1].trim();
            String lower = base.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".qst") || lower.endsWith(".zip")) {
                String stem = lower.substring(0, lower.length() - 4);
                if (removedQuests().contains(stem)) continue;
                boolean alreadyThere = present.contains(lower) || present.contains(stem) || imported.contains(lower);
                if (lower.endsWith(".qst")) {
                    List<String[]> mf = new ArrayList<>();
                    List<String[]> md = new ArrayList<>();
                    collectSiblingMusic(cr, tree, base, children, mf, md);
                    for (String[] d : md) musicDirIds.add(d[0]);
                    if (alreadyThere) {
                        getSharedPreferences("zquestclassic", MODE_PRIVATE)
                                .edit().putString("src-of:" + base, base).apply();
                        // Even when the .qst was already imported, sync any sibling
                        // music files / music/ subfolder (also migrates flat imports).
                        if (!mf.isEmpty() || !md.isEmpty()) {
                            try {
                                if (importFolderQstWithMusic(cr, tree, child[0], base, children, true)) {
                                    present.add(stem);
                                    n++;
                                }
                            } catch (Exception ignored) { }
                        }
                        continue;
                    }
                    try {
                        importFolderQstWithMusic(cr, tree, child[0], base, children, false);
                        present.add(lower);
                        present.add(stem);
                        imported.add(lower);
                        n++;
                    } catch (Exception ignored) { }
                    rememberSources(imported);
                } else {
                    if (alreadyThere) continue;
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, child[0]);
                    try {
                        copyQuestIntoLibrary(doc);
                        present.add(lower);
                        imported.add(lower);
                        n++;
                    } catch (Exception ignored) { }
                    rememberSources(imported);
                }
            }
        }
        for (String[] child : children) {
            if (DCMIME_DIR.equals(child[2]) && !musicDirIds.contains(child[0])) {
                n += walkAndImportNew(cr, tree, child[0], present);
            }
        }
        return n;
    }


    /** Copies or extracts one quest into files/quests/ (no launch, no UI). Returns the quest file. */
    private File copyQuestIntoLibrary(Uri uri) throws Exception {
        String name = displayName(uri);
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("no name");
        String lowerName = name.toLowerCase(Locale.ROOT);
        copyResourcesIfNeeded();
        File quests = new File(getFilesDir(), "quests");
        if (!quests.isDirectory() && !quests.mkdirs()) throw new IllegalStateException("cannot create quests dir");
        if (lowerName.endsWith(".qst")) {
            File selectedQuest = new File(quests, safeBaseName(name));
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IllegalStateException("cannot open file");
                copyWhole(input, selectedQuest);
            }
            return selectedQuest;
        }
        if (lowerName.endsWith(".zip")) return importQuestArchive(uri, quests, name);
        throw new IllegalArgumentException("not a quest file");
    }

    private void confirmImportSaves(Uri tree) {
        Theme8.show(new AlertDialog.Builder(this).setTitle("Import saves?")
            .setMessage("Saves in the backup replace the ones on this phone for the same quests.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Import", (d, w) -> importSaves(tree)));
    }

    /** Save files in a backup folder by real name. Older versions wrote repeats as "x.sav (1)"; the newest wins. */
    private java.util.Map<String, String[]> backupFiles(ContentResolver cr, Uri tree, String dirId) {
        java.util.Map<String, String[]> newest = new java.util.TreeMap<>();
        for (String[] f : treeChildren(cr, tree, dirId)) {
            String name = safeRawFileName(f[1]);
            if (name == null || DCMIME_DIR.equals(f[2])) continue;
            name = name.replaceFirst("\\.sav \\(\\d+\\)$", ".sav").replaceFirst(" \\(\\d+\\)\\.sav$", ".sav");
            if (!name.endsWith(".sav") && !name.equals("order.txt")) continue;
            String[] have = newest.get(name);
            if (have == null || Long.parseLong(f[3]) > Long.parseLong(have[3])) newest.put(name, f);
        }
        return newest;
    }

    private int restoreFiles(ContentResolver cr, Uri tree, String dirId, File into) throws Exception {
        java.util.Map<String, String[]> files = backupFiles(cr, tree, dirId);
        if (!files.isEmpty() && !into.isDirectory() && !into.mkdirs()) throw new java.io.IOException("Could not create " + into.getName());
        for (java.util.Map.Entry<String, String[]> f : files.entrySet()) {
            try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, f.getValue()[0]))) {
                if (in == null) throw new java.io.IOException("Could not read " + f.getKey());
                copyWhole(in, new File(into, f.getKey()));
            }
        }
        return files.size();
    }

    private void importSaves(Uri tree) {
        status.setText("Importing saves...");
        importer.execute(() -> {
            String message;
            try {
                ContentResolver cr = getContentResolver();
                String base = DocumentsContract.getTreeDocumentId(tree);
                // Accept the picked folder directly, or a "ZQuest-Saves" subfolder.
                Uri inner = findTreeDir(cr, tree, base, "ZQuest-Saves");
                if (inner != null) base = DocumentsContract.getDocumentId(inner);
                int count = 0;
                Uri states = findTreeDir(cr, tree, base, "savestates");
                if (states != null) for (String[] quest : treeChildren(cr, tree, DocumentsContract.getDocumentId(states))) {
                    String name = safeRawFileName(quest[1]);
                    if (name != null && DCMIME_DIR.equals(quest[2]))
                        count += restoreFiles(cr, tree, quest[0], new File(new File(getFilesDir(), "savestates"), name));
                }
                Uri saves = findTreeDir(cr, tree, base, "saves");
                if (saves != null) count += restoreFiles(cr, tree, DocumentsContract.getDocumentId(saves), new File(getFilesDir(), "saves"));
                message = count == 0 ? "No saves found in that folder." : "Imported " + count + (count == 1 ? " save." : " saves.");
            } catch (Exception e) {
                message = "Import failed: " + e.getMessage();
            }
            final String result = message;
            runOnUiThread(() -> { status.setText(""); Theme8.toast(this, result, true); refreshLibrary(); });
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_QUEST && resultCode == RESULT_OK && data != null && data.getData() != null) {
            if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                // Multiple quests picked together: import them all into the library
                // without auto-launching the game (so you can add everything up front).
                status.setText("Importing quests...");
                final android.net.Uri[] uris = new android.net.Uri[data.getClipData().getItemCount()];
                for (int i = 0; i < uris.length; i++) uris[i] = data.getClipData().getItemAt(i).getUri();
                importer.execute(() -> {
                    int ok = 0;
                    for (android.net.Uri u : uris) {
                        try { copyQuestIntoLibrary(u); ok++; } catch (Exception ignored) { }
                    }
                    final int n = ok;
                    runOnUiThread(() -> {
                        status.setText("");
                        Theme8.toast(this, "Added " + n + " quest" + (n == 1 ? "" : "s") + ".", true);
                        refreshLibrary();
                    });
                });
            } else {
                importQuest(data.getData());
            }
        } else if (requestCode == REQUEST_EXPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            exportSaves(data.getData());
        } else if (requestCode == REQUEST_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            confirmImportSaves(data.getData());
        } else if (requestCode == REQUEST_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException e) {
                // Ignore
            }
            // Remember this folder: from now on the app rescans it on launch and
            // imports any quests dropped in, so "put a quest here, play it" stays true.
            getSharedPreferences("zquestclassic", MODE_PRIVATE).edit().putString("folder-uri", uri.toString()).apply();
            importFolder(uri);
        }
    }

    private void openDocumentPicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        // Allow selecting several quests at once. Android blocks *folder* access
        // under Downloads, so bulk import must use multi-file selection instead
        // (works anywhere, including Downloads).
        picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(picker, REQUEST_QUEST);
    }

    private void importQuest(Uri uri) {
        chooseButton.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        status.setText("Importing quest...");

        importer.execute(() -> {
            try {
                String name = displayName(uri);
                if (name == null || name.isEmpty()) {
                    throw new IllegalArgumentException("That file has no usable name.");
                }
                String lowerName = name.toLowerCase(Locale.ROOT);
                copyResourcesIfNeeded();
                File quests = new File(getFilesDir(), "quests");
                if (!quests.isDirectory() && !quests.mkdirs()) {
                    throw new IllegalStateException("Could not create the quest folder.");
                }

                File selectedQuest;
                if (lowerName.endsWith(".qst")) {
                    selectedQuest = new File(quests, safeBaseName(name));
                    try (InputStream input = getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new IllegalStateException("Could not open the selected file.");
                        copyWhole(input, selectedQuest);
                    }
                } else if (lowerName.endsWith(".zip")) {
                    selectedQuest = importQuestArchive(uri, quests, name);
                } else {
                    throw new IllegalArgumentException("Select a .qst file or a .zip containing a .qst file.");
                }

                File marker = new File(getFilesDir(), "selected-quest.txt");
                try (FileOutputStream output = new FileOutputStream(marker)) {
                    output.write(selectedQuest.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
                    output.write('\n');
                }

                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    chooseButton.setEnabled(true);
                    status.setText("");
                    startActivity(new Intent(this, PlayerActivity.class));
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    chooseButton.setEnabled(true);
                    status.setText(error.getMessage() == null ? "Could not import this quest." : error.getMessage());
                    Theme8.toast(this, status.getText(), true);
                });
            }
        });
    }

    private File importQuestArchive(Uri uri, File destination, String archiveName) throws Exception {
        String folderName = safeFileComponent(archiveName.replaceFirst("(?i)\\.zip$", ""));
        File questFolder = new File(destination, folderName);

        // Re-importing the same archive should just reopen it. Without this the
        // library fills up with "name (2)", "name (3)" copies every time the
        // same quest is tapped.
        File reused = reuseExistingImport(destination, folderName, uri, archiveName);
        if (reused != null) return reused;

        for (int suffix = 2; questFolder.exists(); suffix++) {
            questFolder = new File(destination, folderName + " (" + suffix + ")");
        }
        if (!questFolder.mkdirs()) throw new IllegalStateException("Could not create the quest folder.");

        boolean complete = false;
        try (InputStream source = getContentResolver().openInputStream(uri)) {
            if (source == null) throw new IllegalStateException("Could not open the selected ZIP file.");
            try (ZipInputStream zip = new ZipInputStream(source)) {
                File selectedQuest = null;
                long totalBytes = 0;
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    File output = resolveArchiveEntry(questFolder, entry.getName());
                    if (entry.isDirectory()) {
                        if (!output.isDirectory() && !output.mkdirs()) {
                            throw new IllegalStateException("Could not create a folder from the quest archive.");
                        }
                    } else {
                        File parent = output.getParentFile();
                        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                            throw new IllegalStateException("Could not create a folder from the quest archive.");
                        }
                        totalBytes += copyLimited(zip, new FileOutputStream(output), MAX_QUEST_BYTES - totalBytes);
                        if (selectedQuest == null && output.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".qst")) {
                            selectedQuest = output;
                        }
                    }
                    zip.closeEntry();
                }
                if (selectedQuest != null) {
                    writeImportMarker(questFolder, uri, archiveName);
                    complete = true;
                    return selectedQuest;
                }
            }
        } finally {
            if (!complete) deleteTree(questFolder);   // no broken leftovers on the shelf
        }
        throw new IllegalArgumentException("The ZIP archive does not contain a .qst quest file.");
    }

    private static final String IMPORT_MARKER = ".import-source";

    /**
     * Returns the already-imported quest when this folder came from the same
     * archive, or null when the caller should import it afresh. Folders without
     * a marker came from an older build, so they are left alone.
     */
    private File reuseExistingImport(File destination, String folderName, Uri uri, String archiveName) {
        String expected = describeSource(uri, archiveName);
        // Check the base folder and every numbered copy, so re-importing still
        // finds the match when an earlier build already made the first copy.
        for (int suffix = 1; suffix < 1000; suffix++) {
            File folder = suffix == 1
                    ? new File(destination, folderName)
                    : new File(destination, folderName + " (" + suffix + ")");
            File marker = new File(folder, IMPORT_MARKER);
            if (!folder.isDirectory() || !marker.isFile()) continue;
            try (InputStream input = new FileInputStream(marker)) {
                if (!expected.equals(readAll(input).trim())) continue;
            } catch (Exception unreadable) {
                continue;
            }
            File quest = findFirstQst(folder);
            if (quest != null && quest.isFile()) return quest;
        }
        return null;
    }

    /** InputStream.readAllBytes() needs API 33; this works on every supported release. */
    private static String readAll(InputStream input) throws java.io.IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int read;
        while ((read = input.read(chunk)) != -1) buffer.write(chunk, 0, read);
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private void writeImportMarker(File questFolder, Uri uri, String archiveName) throws Exception {
        try (FileOutputStream output = new FileOutputStream(new File(questFolder, IMPORT_MARKER))) {
            output.write(describeSource(uri, archiveName).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Identifies the source archive well enough to tell two downloads apart. */
    private String describeSource(Uri uri, String archiveName) {
        long size = -1;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) size = cursor.getLong(index);
            }
        } catch (Exception ignored) {
            // A missing size only makes the match slightly weaker.
        }
        return archiveName + "|" + size;
    }

    private File resourceMarker() { return new File(getFilesDir(), ".resources-installed-v5"); }

    private synchronized void copyResourcesIfNeeded() throws Exception {
        // Bumped to v5 so existing installs extract timidity/FluidR3_GM.sf2 for
        // the TinySoundFont MIDI synthesizer.
        File marker = resourceMarker();
        if (marker.isFile()) return;

        copyAssetTree("", getFilesDir());
        if (!marker.createNewFile() && !marker.isFile()) {
            throw new IllegalStateException("Could not finish installing game resources.");
        }
    }

    private void copyAssetTree(String assetPath, File destination) throws Exception {
        String[] children = getAssets().list(assetPath);
        if (children != null && children.length > 0) {
            if (!destination.isDirectory() && !destination.mkdirs()) {
                throw new IllegalStateException("Could not create the game resources folder.");
            }
            for (String child : children) {
                String childPath = assetPath.isEmpty() ? child : assetPath + "/" + child;
                copyAssetTree(childPath, new File(destination, child));
            }
            return;
        }

        File parent = destination.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IllegalStateException("Could not create a resources folder.");
        }
        try (InputStream input = getAssets().open(assetPath)) {
            copyLimited(input, new FileOutputStream(destination));
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        }
        String path = uri.getLastPathSegment();
        return path == null ? "quest.qst" : path;
    }

    private static String safeBaseName(String name) {
        String base = safeFileComponent(name);
        if (!base.toLowerCase(java.util.Locale.ROOT).endsWith(".qst")) base += ".qst";
        return base;
    }

    private static String safeFileComponent(String name) {
        String base = new File(name).getName().replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        if (base.isEmpty() || base.equals(".") || base.equals("..")) return "quest";
        return base;
    }

    /** Writes beside the target and swaps it in, so an interrupted copy never leaves half a file. */
    private static void copyWhole(InputStream input, File target) throws Exception {
        File part = new File(target.getPath() + ".part");
        try {
            copyLimited(input, new FileOutputStream(part));
            if (!part.renameTo(target)) throw new java.io.IOException("Could not write " + target.getName());
        } finally {
            part.delete();                          // does nothing after a successful swap
        }
    }

    private static void copyLimited(InputStream input, OutputStream output) throws Exception {
        copyLimited(input, output, MAX_QUEST_BYTES);
    }

    private static File resolveArchiveEntry(File root, String entryName) throws Exception {
        String normalizedName = entryName.replace('\\', '/');
        if (normalizedName.startsWith("/") || normalizedName.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("The ZIP archive contains an unsafe path.");
        }
        if (normalizedName.isEmpty() || normalizedName.equals(".") || normalizedName.equals("./")) return root;
        File output = new File(root, normalizedName);
        String rootPath = root.getCanonicalPath() + File.separator;
        String outputPath = output.getCanonicalPath();
        if (!outputPath.startsWith(rootPath)) {
            throw new IllegalArgumentException("The ZIP archive contains an unsafe path.");
        }
        return output;
    }

    private static long copyLimited(InputStream input, OutputStream output, long maxBytes) throws Exception {
        try (OutputStream destination = output) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > maxBytes) throw new IllegalArgumentException("The quest archive is too large (1 GiB limit).");
                destination.write(buffer, 0, count);
            }
            return total;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        importer.shutdownNow();
        super.onDestroy();
    }

}