package org.liballeg.android;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/** Allegro's Android surface with lightweight touch controls layered over it. */
public final class PlayerActivity extends AllegroActivity {
    private final Map<View, Integer> heldControls = new HashMap<>();
    private View controlsOverlay;
    /** The cog menu (scrim + pages) lives in its own overlay ABOVE the pad, so it
     *  always draws over the pad and survives a rotation pad rebuild. */
    private FrameLayout menuOverlay;
    /** Pad rebuild baseline: the decor size the controls were last laid out for.
     *  A layout-change to a different size (i.e. a completed rotation) triggers
     *  rebuildControls; set at the end of addTouchControls. */
    private int padBuiltW = -1, padBuiltH = -1;
    private View gamePad;
    private FrameLayout gamePadContainer;
    private LinearLayout centerRow;
    private StickView stick;
    private boolean menuHeld = false;
    private boolean returningToLibrary = false;
    private View settingsPanel;
    private View settingsSubPanel;
    private View engineMenuPanel;
    private final java.util.ArrayList<View> enginePages = new java.util.ArrayList<>();
    private View menuScrim;
    private float padScale = 0.65f;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingMouseRelease;
    private EditText charInput;
    private boolean forwardingChars = false;
    private boolean textCapture = false;
    private boolean syntheticKey = false;

    /** Asks the running game to unwind and shut down, as the in-game Quit does. */
    private native void nativeRequestQuit();

    /** Holds an Allegro keycode down/up for the on-screen stick. */
    private native void nativeSetGameKey(int keycode, boolean down);

    /** Presses/releases a ZC engine button (btnUp..btnEx4) via the active control scheme. */
    private native void nativeSetGameButton(int btn, boolean down);

    /** Feeds the engine's second stick (0=up,1=down,2=left,3=right). */
    private native void nativeSetGameAxis(int axis, boolean down);

    /** Emits a real key event, which is what ZC's menus and dialogs read. */
    private native void nativeSendGameKeyEvent(int keycode, boolean down);

    /** Feeds ZC's mouse-driven GUI (menus, dialogs) with a pointer position and click. */
    private native void nativeSetGameMouse(int x, int y, boolean down);
    private native void nativeSaveGame();
    private native void nativeLoadGame();
    private native void nativeQuickSave();
    private native void nativeQuickLoad();
    private native String nativeCurrentQuestKey();
    private native void nativeMenuAction(int id);
    private native int nativeGameBottomPx();
    private native int nativeGameTopPx();
    private native void nativeSetPaused(boolean pause);
    private native void nativeSetBackground(boolean background);
    private native void nativeConfigOp(int op);
    private native int nativeGetToggle(int id);
    private native int nativeGetGameKey(int btnId);
    private native void nativeBindGameKey(int btnId, int keycode);
    private native String nativeGetGameKeyName(int btnId);
    private native int nativeVolumeGet(int which);
    private native void nativeVolumeSet(int which, int value);
    private native int nativePanGet();
    private native void nativePanSet(int value);
    private native String nativeQuestInfo();

    /** Types one character into the engine, as a real keyboard would. */
    private native void nativeSendGameChar(int ch);

    static {
        loadAllegroLibrary("allegro");
        loadAllegroLibrary("allegro_primitives");
        loadAllegroLibrary("allegro_image");
        loadAllegroLibrary("allegro_font");
        loadAllegroLibrary("allegro_audio");
        loadAllegroLibrary("allegro_acodec");
        loadAllegroLibrary("allegro_memfile");
        loadAllegroLibrary("allegro_dialog");
        // Allegro opens the player with dlopen() from native code, which does not
        // register the library with the runtime's native method lookup. Loading
        // it here as well lets Java call into zplayer (the quit request).
        System.loadLibrary("zplayer");
    }

    private static void loadAllegroLibrary(String name) {
        try {
            System.loadLibrary(name + "-debug");
        } catch (UnsatisfiedLinkError debugBuildNotFound) {
            try {
                System.loadLibrary(name);
            } catch (UnsatisfiedLinkError releaseBuildNotFound) {
                releaseBuildNotFound.addSuppressed(debugBuildNotFound);
                Log.e("ZQuestClassic", "Could not load Allegro library " + name, releaseBuildNotFound);
                throw releaseBuildNotFound;
            }
        }
    }

    public PlayerActivity() {
        super("libzplayer.so");
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setKeepScreenOn(true);
        // On rotation the window resizes asynchronously and reading the display
        // metrics inside onConfigurationChanged gives a STALE size, which is what
        // used to leave L/the stick "stuck" mid-rotation. Rebuild the pad from a
        // layout-change instead: that fires only once the window has actually
        // settled at the new size, and it also re-centers an open cog menu page.
        getWindow().getDecorView().addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int w = r - l, h = b - t;
            if (w == padBuiltW && h == padBuiltH) return;
            padBuiltW = w; padBuiltH = h;
            v.post(() -> {
                rebuildControls();
                for (View p : enginePages)
                    if (p != null && p.getVisibility() == View.VISIBLE) centerEnginePage(p);
            });
        });
    }

    // Allegro creates/replaces its SurfaceView asynchronously after onCreate.
    // This package-level override runs after that replacement, so the controls
    // stay on top of the native game surface.
    @Override
    void createSurface() {
        super.createSurface();
        addTouchControls();
    }

    // The Activity is NOT recreated on rotation (configChanges in the manifest),
    // so the on-screen controls must be re-laid-out for the new orientation here —
    // otherwise the pad stays in the old orientation's positions (cut off,
    // smushed at the bottom, wrong order). Rebuild on the next layout pass so the
    // rotated insets/size are current.
    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // The pad rebuild + menu re-center are driven by the layout-change listener
        // in onCreate, which runs only after the window settles at the rotated size
        // (reading the size here is too early and used to strand L/the stick).
    }

    private void addTouchControls() {
        ViewGroup decor = (ViewGroup) getWindow().getDecorView();
        padViews.clear();          // rebuilds replace every button view
        heldEngine.clear();
        engineViews.clear();
        if (controlsOverlay != null && controlsOverlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) controlsOverlay.getParent()).removeView(controlsOverlay);
        }
        FrameLayout controls = new FrameLayout(this);
        controls.setFocusable(false);
        // Keep every control clear of the display cutout, rounded corners and the
        // gesture bar on real phones (Waydroid has none, so this only shows up on
        // hardware): the gear, the pad and the face buttons all inset off the edges.
        int[] si = safeInsets();
        controls.setPadding(Math.max(si[0], dp(12)), Math.max(si[1], dp(12)),
                            Math.max(si[2], dp(14)), Math.max(si[3], dp(20)));
        boolean portrait = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT;

        // Anything the stick and the buttons do not claim becomes a pointer event
        // for ZC's own mouse-driven menus and dialogs. ViewGroup only consults this
        // listener for touches no child consumed, so the controls keep priority.
        // The release is deferred: the menu samples the button once per frame, and a
        // tap shorter than a frame would otherwise never be seen as a click.
        controls.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_MOVE:
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        // A 0.7 s hold flips the controls (see holdToggle). Any real
                        // tap releases well before that, so taps stay taps.
                        mainHandler.removeCallbacks(holdToggle);
                        mainHandler.postDelayed(holdToggle, 700);
                    }
                    cancelPendingMouseRelease();
                    nativeSetGameMouse((int) event.getX(), (int) event.getY(), true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_CANCEL: {
                    mainHandler.removeCallbacks(holdToggle);
                    final int x = (int) event.getX();
                    final int y = (int) event.getY();
                    cancelPendingMouseRelease();
                    pendingMouseRelease = () -> {
                        pendingMouseRelease = null;
                        nativeSetGameMouse(x, y, false);
                    };
                    mainHandler.postDelayed(pendingMouseRelease, 90);
                    return true;
                }
                default:
                    return false;
            }
        });

        // Settings card: one gear opens a menu holding every action that used to
        // sit on the top bar, so screen real estate goes to the game itself.
        padScale = padPercent() / 100f;

        // The cog menu (gear opens it) and its scrim are built in ensureMenuOverlay()
        // and added in a separate overlay ABOVE the pad — so the menu always draws
        // on top of the pad and survives a rotation pad rebuild.

        // Soft-keyboard sink. It stays invisible and always empty: every character the
        // IME commits is forwarded to the engine and then wiped, so text only ever
        // appears in the game's own fields, never in the overlay.
        charInput = new EditText(this);
        charInput.setAlpha(0f);
        charInput.setSingleLine(true);
        charInput.setBackground(null);
        charInput.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        charInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (forwardingChars || s.length() == 0) return;
                forwardingChars = true;
                for (int i = 0; i < s.length(); i++) nativeSendGameChar(s.charAt(i));
                s.clear();
                forwardingChars = false;
            }
        });
        charInput.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DEL) {
                nativeSendGameChar(8);
                return true;
            }
            return false;
        });
        controls.addView(charInput, new FrameLayout.LayoutParams(dp(2), dp(2), Gravity.TOP | Gravity.START));

        // ZC draws its own menu into the top-left corner of the screen, so the
        // gear and menu sit top-right to stay clear of the menu and of the game
        // HUD, which lives inside the scaled 640x480 viewport in the middle.

        // Gamepad Container
        FrameLayout gamePadContainer = new FrameLayout(this);
        gamePadContainer.setFocusable(false);
        this.gamePadContainer = gamePadContainer;

        // Thumbstick instead of a button cross. ZC only reads four directions,
        // so the stick resolves an angle into the digital directions the engine
        // already understands; the whole lower-left box is the touch target and
        // the stick re-centres under the thumb, which is what makes it feel
        // forgiving compared to hitting four small buttons.
        // Shoulders and config pinned just below the game screen, on the black:
        // L up-left of the deck, config dead-centre, R up-right. Primary A/B, the
        // stick and Map/Start all live in the lower deck.
        padPortrait = portrait;
        padTopInset = si[1];
        // Fallback before the native render reports the true game bottom;
        // placeShoulderRow() corrects the row to sit just below the game.
        int ph_ = getResources().getDisplayMetrics().heightPixels;
        int pw_ = getResources().getDisplayMetrics().widthPixels;
        int gameBottom = portrait ? (int) (ph_ * 0.08f + pw_ * 0.75f) : dp(120);
        int deckTop = Math.max(0, gameBottom + dp(8) - padTopInset);

        lBtn = makePadControl(4, "L", sc(78));
        FrameLayout.LayoutParams lTop = new FrameLayout.LayoutParams(sc(78), sc(78), Gravity.TOP | Gravity.START);
        rBtn = makePadControl(5, "R", sc(78));
        FrameLayout.LayoutParams rTop = new FrameLayout.LayoutParams(sc(78), sc(78), Gravity.TOP | Gravity.END);
        int l2Size = sc(64);
        l2Btn = makePadControl(6, "L2", l2Size);
        FrameLayout.LayoutParams l2Top = new FrameLayout.LayoutParams(l2Size, l2Size, Gravity.TOP | Gravity.START);
        r2Btn = makePadControl(7, "R2", l2Size);
        FrameLayout.LayoutParams r2Top = new FrameLayout.LayoutParams(l2Size, l2Size, Gravity.TOP | Gravity.END);

        // No standby gear: it was what a player who hid the pad saw parked at the
        // bottom of the screen. Hiding the pad now hides every overlay, and holding
        // the screen brings the controls back (see dispatchTouchEvent).

        // Movement stick, plus the Nintendo-style A/B/X/Y diamond.
        stick = new StickView();
        int faceSize = sc(90);
        int diamondSize = (int) (faceSize * 3.06f);          // square buttons just clear each other at the corners
        facePad = new FrameLayout(this);
        facePad.addView(makePadControl(2, "X", faceSize),
                new FrameLayout.LayoutParams(faceSize, faceSize, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        facePad.addView(makePadControl(3, "Y", faceSize),
                new FrameLayout.LayoutParams(faceSize, faceSize, Gravity.CENTER_VERTICAL | Gravity.START));
        facePad.addView(makePadControl(0, "A", faceSize),
                new FrameLayout.LayoutParams(faceSize, faceSize, Gravity.CENTER_VERTICAL | Gravity.END));
        facePad.addView(makePadControl(1, "B", faceSize),
                new FrameLayout.LayoutParams(faceSize, faceSize, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        facePad.setLayoutParams(new FrameLayout.LayoutParams(diamondSize, diamondSize));

        // Map/Start (and the gear too) live in one centered row.
        centerRow = new LinearLayout(this);
        centerRow.setFocusable(false);
        centerRow.setGravity(Gravity.CENTER);   // keep all three buttons on one vertical line
        centerRow.addView(makePadControl(9, "Map", sc(70)));
        centerRow.addView(makePadControl(8, "Start", sc(70)));

        FrameLayout.LayoutParams stickParams;
        FrameLayout.LayoutParams faceParams;
        FrameLayout.LayoutParams centerParams;

        if (portrait) {
            // Portrait layout: L/L2/R/R2 below the game on the black deck; stick + A/B/X/Y
            // raised and dead-level; the Map/Start/cog trio dead-centre in the deck.
            lTop.setMargins(dp(10), deckTop, 0, 0);
            rTop.setMargins(0, deckTop, dp(10), 0);
            l2Top.setMargins(dp(10) + sc(78) + dp(8), deckTop, 0, 0);
            r2Top.setMargins(0, deckTop, dp(10) + sc(78) + dp(8), 0);
            stickParams = new FrameLayout.LayoutParams(sc(260), sc(260), Gravity.START | Gravity.BOTTOM);
            stickParams.setMargins(sc(6), 0, 0, sc(341));
            faceParams = new FrameLayout.LayoutParams(diamondSize, diamondSize, Gravity.END | Gravity.BOTTOM);
            faceParams.setMargins(0, 0, dp(22), dp(253));
            centerRow.addView(makeCogButton(sc(70)));   // same Map/Start/cog trio as landscape
            centerParams = new FrameLayout.LayoutParams(-2, sc(70) + dp(20), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            centerParams.setMargins(0, 0, 0, dp(14));
        } else {
            // Symmetric LANDSCAPE layout, positioned from the native-rendered game
            // top/bottom (placeLandscapeDeck) so it centres on ANY screen: L/R raised
            // into the top black band, stick + A/B/X/Y vertically centred on mirrored
            // sides, Map/Start/cog dead-centre in the bottom black band.
            lTop.setMargins(dp(10), dp(10), 0, 0);
            rTop.setMargins(0, dp(10), dp(10), 0);
            l2Top.setMargins(dp(10) + sc(78) + dp(8), dp(10), 0, 0);
            r2Top.setMargins(0, dp(10), dp(10) + sc(78) + dp(8), 0);
            stickParams = new FrameLayout.LayoutParams(sc(260), sc(260), Gravity.CENTER_VERTICAL | Gravity.START);
            stickParams.setMargins(sc(6), 0, 0, 0);
            faceParams = new FrameLayout.LayoutParams(diamondSize, diamondSize, Gravity.CENTER_VERTICAL | Gravity.END);
            faceParams.setMargins(0, 0, dp(22), 0);
            centerRow.addView(makeCogButton(sc(70)));   // the gear is the right arm of the trio
            // Game fills the screen in landscape, so the trio clusters bottom-right.
            centerParams = new FrameLayout.LayoutParams(-2, sc(70) + dp(20), Gravity.END | Gravity.BOTTOM);
            centerParams.setMargins(0, 0, dp(20), dp(8));
        }

        gamePadContainer.addView(stick, stickParams);
        gamePadContainer.addView(lBtn, lTop);
        gamePadContainer.addView(rBtn, rTop);
        gamePadContainer.addView(l2Btn, l2Top);
        gamePadContainer.addView(r2Btn, r2Top);
        gamePadContainer.addView(facePad, faceParams);
        gamePadContainer.addView(centerRow, centerParams);

        gamePad = gamePadContainer;
        
        // Restore visibility state
        boolean isVisible = getSharedPreferences("zquestclassic", MODE_PRIVATE).getBoolean("controls-visible", true);
        gamePad.setVisibility(isVisible ? View.VISIBLE : View.GONE);

        controls.addView(gamePad, new ViewGroup.LayoutParams(-1, -1));

        // Keep nudging the shoulder row down onto the black until the native
        // render reports the real game bottom (it fills in shortly after launch).
        // Landscape parallels that: L/R and the trio track the native game bounds.
        for (int i = 1; i <= 12; i++) gamePad.postDelayed(
                padPortrait ? this::placeShoulderRow : this::placeLandscapeDeck, i * 250L);

        controlsOverlay = controls;

        // Record the decor size this pad was laid out for so the onCreate
        // layout-change listener doesn't rebuild on the very first layout pass.
        android.graphics.Point real = new android.graphics.Point();
        getWindowManager().getDefaultDisplay().getRealSize(real);
        padBuiltW = real.x; padBuiltH = real.y;
        decor.addView(controlsOverlay, new ViewGroup.LayoutParams(-1, -1));

        // Add the menu overlay ABOVE the pad so the cog always draws on top and is
        // not torn down when rebuildControls() recreates the pad on rotation.
        ensureMenuOverlay(decor);

        // Publish real control geometry once laid out. Coordinates measured off
        // screenshots go stale as soon as a pill or row is added, which turns automated
        // taps into silent misses; reading them from logcat is exact.
        controls.post(() -> logControlRects(controls, 0));
    }

    /** Builds (once) the cog-menu overlay and keeps it ABOVE the pad overlay. The
     *  scrim + menu pages live here so they always draw on top of the pad (bug fix)
     *  and are NOT torn down when rebuildControls() recreates the pad on rotation —
     *  an open menu survives and is re-centered for the new orientation. */
    private void ensureMenuOverlay(ViewGroup decor) {
        if (menuOverlay != null) {
            if (menuOverlay.getParent() instanceof ViewGroup)
                ((ViewGroup) menuOverlay.getParent()).removeView(menuOverlay);
            decor.addView(menuOverlay, new FrameLayout.LayoutParams(-1, -1));
            return;
        }
        FrameLayout ov = new FrameLayout(this);
        ov.setFocusable(false);
        menuOverlay = ov;

        // Legacy gear details card (kept for the older Settings sub-panel path).
        LinearLayout settingsPanelLayout = new LinearLayout(this);
        settingsPanelLayout.setOrientation(LinearLayout.VERTICAL);
        settingsPanelLayout.setFocusable(false);
        settingsPanelLayout.setVisibility(View.GONE);
        settingsPanelLayout.setBackground(cardBackground(false));
        settingsPanelLayout.addView(makeSettingsRow("Home", this::returnToLibrary));
        settingsPanelLayout.addView(makeSettingsRow("Save", this::saveGameNow));
        settingsPanelLayout.addView(makeSettingsRow("Load", this::loadGameNow));
        settingsPanelLayout.addView(makeSettingsRow("Menu", () -> showEngineMenu(true)));
        settingsPanelLayout.addView(makeSettingsRow("Quick Save", this::quickSaveNow));
        settingsPanelLayout.addView(makeSettingsRow("Quick Load", this::quickLoadNow));
        settingsPanelLayout.addView(makeSettingsRow("Pad", this::toggleGamePad));
        settingsPanelLayout.addView(makeSettingsRow("Settings", () -> showSettingsGrid(true)));
        settingsPanelLayout.addView(makeSettingsRow("Pause", () -> tapScancode(49)));   // KEY_F3
        settingsPanelLayout.addView(makeSettingsRow("Step", () -> tapScancode(50)));    // KEY_F4
        settingsPanelLayout.addView(makeSettingsRow("Keyboard", this::toggleTextCapture));
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(dp(240), -2, Gravity.TOP | Gravity.END);
        panelParams.setMargins(0, dp(8 + 46 + 6), dp(8), 0);
        ov.addView(settingsPanelLayout, panelParams);
        settingsPanel = settingsPanelLayout;

        LinearLayout settingsSub = new LinearLayout(this);
        settingsSub.setOrientation(LinearLayout.VERTICAL);
        settingsSub.setFocusable(false);
        settingsSub.setVisibility(View.GONE);
        settingsSub.setBackground(cardBackground(false));
        settingsSub.addView(makeSettingsRow("< Back", () -> showSettingsGrid(false)));
        settingsSub.addView(makePadSizeRow());
        FrameLayout.LayoutParams subParams = new FrameLayout.LayoutParams(dp(240), -2, Gravity.TOP | Gravity.END);
        subParams.setMargins(0, dp(8 + 46 + 6), dp(8), 0);
        ov.addView(settingsSub, subParams);
        settingsSubPanel = settingsSub;

        // Tapping outside the open menu closes it; transparent, clickable, no dim.
        menuScrim = new View(this);
        menuScrim.setVisibility(View.GONE);
        menuScrim.setBackgroundColor(0x00000000);
        menuScrim.setClickable(true);
        menuScrim.setOnClickListener(v -> dismissCogMenu());
        ov.addView(menuScrim, new FrameLayout.LayoutParams(-1, -1));

        // Native replacement for the desktop ESC menu (page 0). buildEnginePage(0)
        // attaches it to menuOverlay (which is set to ov) so it lands on top of the scrim.
        engineMenuPanel = buildEnginePage(0);

        decor.addView(menuOverlay, new FrameLayout.LayoutParams(-1, -1));
    }

    private void logControlRects(View view, int depth) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            if (text.getText() != null && text.getText().length() > 0) {
                int[] pos = new int[2];
                view.getLocationOnScreen(pos);
                Log.i("ZQCTL", text.getText() + " " + pos[0] + "," + pos[1]
                        + " " + view.getWidth() + "x" + view.getHeight()
                        + " center=" + (pos[0] + view.getWidth() / 2) + "," + (pos[1] + view.getHeight() / 2));
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) logControlRects(group.getChildAt(i), depth + 1);
        }
    }

    /** Writes progress to the current slot via the engine, then confirms. */
    private void saveGameNow() {
        try {
            nativeSaveGame();
            Theme8.toast(this, "Saving...", false);
        } catch (UnsatisfiedLinkError noSave) {
            // Library not linked yet (before the game loop starts); non-fatal.
            Theme8.toast(this, "Not in a game yet", false);
        }
    }

    /** Returns to the save-slot selection so a saved game can be continued. */
    private void loadGameNow() {
        try {
            nativeLoadGame();
            Theme8.toast(this, "Opening save slots...", false);
        } catch (UnsatisfiedLinkError noLoad) {
            Theme8.toast(this, "Not in a game yet", false);
        }
    }

    /** Quick-save: one hidden state, auto-overwritten, apart from the named slots. */
    private void quickSaveNow() {
        writeQuickState(() -> Theme8.toast(this, "Quick saved", false));
    }

    /**
     * Asks the engine for a snapshot and runs done once it is really on disk. The engine
     * only answers between frames, so the menu (which pauses the game) has to close first.
     * It swaps the file in whole, so a new timestamp means a complete file.
     */
    private void writeQuickState(Runnable done) {
        final java.io.File state = quickState();
        dismissCogMenu();
        // Push the old timestamp back so "changed" is unmistakable on coarse clocks.
        if (state.isFile()) state.setLastModified(state.lastModified() - 5000);
        final long marked = state.lastModified();
        try { nativeQuickSave(); }
        catch (UnsatisfiedLinkError noGame) { Theme8.toast(this, "Not in a game yet", false); return; }
        final long giveUp = android.os.SystemClock.uptimeMillis() + 6000;
        mainHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (state.isFile() && state.lastModified() != marked) { done.run(); return; }
                if (android.os.SystemClock.uptimeMillis() < giveUp) { mainHandler.postDelayed(this, 80); return; }
                Theme8.toast(PlayerActivity.this, "Couldn't save. Try again once you can move.", true);
            }
        }, 80);
    }

    private java.io.File quickState() {
        return new java.io.File(new java.io.File(getFilesDir(), "quick"), questKey() + ".state");
    }

    /** Quick-load: restores the last quick save. */
    private void quickLoadNow() {
        try {
            nativeQuickLoad();
            Theme8.toast(this, "Quick load...", false);
        } catch (UnsatisfiedLinkError noQ) {
            Theme8.toast(this, "Not in a game yet", false);
        }
    }

    // --- Regular save states: up to 3 portable ZC .sav slots per quest ---
    // Each slot is a plain copy of the engine's standalone save file, so a slot
    // can be copied to a desktop ZC save folder and played there untouched.

    private String questKey() {
        try { String k = nativeCurrentQuestKey(); return (k == null || k.isEmpty()) ? "default" : k; }
        catch (UnsatisfiedLinkError e) { return "default"; }
    }
    /** The engine's live standalone save for the current quest. */
    private java.io.File standaloneSave() {
        return new java.io.File(new java.io.File(getFilesDir(), "saves"), "standalone-" + questKey() + ".sav");
    }
    private java.io.File stateDir() {
        java.io.File d = new java.io.File(getFilesDir(), "savestates" + java.io.File.separator + questKey());
        if (!d.exists()) d.mkdirs();
        return d;
    }
    private java.io.File stateSlotFile(int slot) { return new java.io.File(stateDir(), "slot" + (slot + 1) + ".sav"); }

    /** Saves the exact moment (hero, enemies, screen) into one of the 3 slots. */
    private void saveStateNow(int slot) {
        final java.io.File dst = stateSlotFile(slot);
        writeQuickState(() -> {
            try {
                // Copy beside the slot, then swap, so a failure can't damage the old save.
                java.io.File tmp = new java.io.File(dst.getPath() + ".tmp");
                copyFile(quickState(), tmp);
                if (!tmp.renameTo(dst)) throw new java.io.IOException("rename");
                Theme8.toast(this, "Saved to slot " + (slot + 1), false);
            } catch (java.io.IOException io) {
                Theme8.toast(this, "Couldn't save slot " + (slot + 1), false);
            }
        });
    }

    /** Restore a full-world save state slot, then jump straight back into the game. */
    private void loadStateNow(int slot) {
        final java.io.File src = stateSlotFile(slot);
        final java.io.File dst = new java.io.File(new java.io.File(getFilesDir(), "quick"), questKey() + ".state");
        try {
            if (!src.exists()) { Theme8.toast(this, "Slot " + (slot + 1) + " is empty", false); return; }
            copyFile(src, dst);
            dismissCogMenu();
            nativeQuickLoad();
            Theme8.toast(this, "Restored slot " + (slot + 1), false);
        } catch (java.io.IOException io) {
            Theme8.toast(this, "Couldn't load slot " + (slot + 1), false);
        } catch (UnsatisfiedLinkError e) {
            Theme8.toast(this, "Not in a game yet", false);
        }
    }

    private void pickSaveSlot(boolean saving) {
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("h:mm a", java.util.Locale.US);
        String[] items = new String[3];
        for (int i = 0; i < 3; i++) {
            java.io.File f = stateSlotFile(i);
            boolean has = f.exists() && f.length() > 0;
            String when = has ? " (" + fmt.format(new java.util.Date(f.lastModified())) + ")" : "";
            items[i] = (saving ? "Save to slot " : "Restore slot ") + (i + 1)
                    + (has ? " *" : " (empty)") + when;
        }
        Theme8.show(new AlertDialog.Builder(this).setTitle(saving ? "Save State" : "Load State")
            .setItems(items, (d, w) -> { d.dismiss(); if (saving) saveStateNow(w); else loadStateNow(w); }));
    }

    private void toggleGamePad() {
        boolean show = !controlsShown();
        setControlsVisible(show);
        if (!show) {
            Theme8.toast(this, "Controls hidden. Press and hold the screen to bring them back", true);
        }
    }

    private boolean controlsShown() {
        return getSharedPreferences("zquestclassic", MODE_PRIVATE)
                .getBoolean("controls-visible", true);
    }

    /** Owns the persisted pref, so every path (row, gesture, launch) agrees. */
    private void setControlsVisible(boolean visible) {
        getSharedPreferences("zquestclassic", MODE_PRIVATE)
                .edit()
                .putBoolean("controls-visible", visible)
                .apply();
        if (gamePad != null) gamePad.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** Hold anywhere the pad itself does not claim -> flip the controls. Buttons and
     *  the stick consume their own touches, so holding B or the stick never trips it;
     *  only a hold on the open game area (or on the bare screen once hidden) does. */
    private final Runnable holdToggle = () -> {
        if (menuOpen()) return;
        boolean show = !controlsShown();
        setControlsVisible(show);
        Theme8.toast(this, show ? "Controls shown"
                : "Controls hidden. Hold the screen to bring them back", false);
    };

    private boolean menuOpen() {
        return menuScrim != null && menuScrim.getVisibility() == View.VISIBLE;
    }

    // The library runs in its own process, so the game can shut its own process
    // down when it stops without taking the library with it. Asking the game to
    // stop and letting it finish itself are two separate steps: the native loop
    // has to unwind and shut Allegro down before the Activity may be destroyed.
    private void returnToLibrary() {
        if (returningToLibrary) return;
        saveCover();
        returningToLibrary = true;
        releaseStick();
        nativeSetGameMouse(0, 0, false);
        for (View view : new java.util.ArrayList<>(heldEngine.keySet())) releaseEngineControl(view);
        releaseMenuKey();
        nativeRequestQuit();
    }

    private void releaseMenuKey() {
        if (menuHeld) {
            menuHeld = false;
            sendKey(KeyEvent.KEYCODE_ESCAPE, KeyEvent.ACTION_UP);
        }
    }

    /** Small pad button that holds a compat-layer scancode while pressed. */
    private TextView makeHeldScancode(String label, int scancode, int size) {
        TextView button = new TextView(this);
        button.setText(label);
        Theme8.text(button, 9, Theme8.CREAM);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(false);
        button.setBackground(background(false));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
        params.setMargins(sc(11), sc(11), sc(11), sc(11));
        button.setLayoutParams(params);

        button.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.setBackground(background(true));
                nativeSetGameKey(scancode, true);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.setBackground(background(false));
                nativeSetGameKey(scancode, false);
                return true;
            }
            return true;
        });
        return button;
    }

    /** Presses and releases a compat scancode, spaced so the game sees the edge. */
    private void tapScancode(int scancode) {
        nativeSendGameKeyEvent(scancode, true);
        mainHandler.postDelayed(() -> nativeSendGameKeyEvent(scancode, false), 90);
    }

    /** Round gear button that opens the engine menu, styled like the other pad
     *  buttons (My Boy keeps its fast-forward/config in the L-R top row). */
    private TextView makeCogButton(int size) {
        TextView b = new TextView(this);
        b.setText("\u2699");
        b.setTextColor(Theme8.GOLD);
        b.setTextSize(20);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(false);
        b.setBackground(background(false));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(size, size);
        p.setMargins(sc(11), sc(11), sc(11), sc(11));
        b.setLayoutParams(p);
        b.setOnTouchListener((view, event) -> {
            int a = event.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) view.setBackground(background(true));
            if (a == MotionEvent.ACTION_UP) {
                view.setBackground(background(false));
                toggleCog();
            }
            if (a == MotionEvent.ACTION_CANCEL) view.setBackground(background(false));
            return true;
        });
        return b;
    }

    /** Landscape: re-position L/R and the Map/Start/cog trio from the native-rendered
     *  game top/bottom so they land in the top and bottom black bands, dead-centre on
     *  ANY screen (no hardcoded pixel values). Runs after layout like placeShoulderRow. */
    private void placeLandscapeDeck() {
        if (padPortrait || gamePadContainer == null) return;
        int gb = nativeGameBottomPx();
        int gt = nativeGameTopPx();
        if (gb <= 0 || gt <= 0) return;            // not rendered yet; a later retry repositions
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int frameTop = gamePadContainer.getTop();

        // L/R up into the top black band, vertically centred on it.
        int lh = lBtn != null ? lBtn.getHeight() : 0;
        if (lh > 0) {
            int top = Math.max(dp(6), gt / 2 - frameTop - lh / 2);
            FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) lBtn.getLayoutParams();
            l.topMargin = top; lBtn.setLayoutParams(l);
            FrameLayout.LayoutParams r = (FrameLayout.LayoutParams) rBtn.getLayoutParams();
            r.topMargin = top; rBtn.setLayoutParams(r);
            if (l2Btn != null) {
                int l2Top = top + (sc(78) - sc(64)) / 2;
                FrameLayout.LayoutParams l2 = (FrameLayout.LayoutParams) l2Btn.getLayoutParams();
                l2.topMargin = l2Top; l2Btn.setLayoutParams(l2);
                FrameLayout.LayoutParams r2 = (FrameLayout.LayoutParams) r2Btn.getLayoutParams();
                r2.topMargin = l2Top; r2Btn.setLayoutParams(r2);
            }
        }

        // Map/Start/cog stay where the layout put them (centred bottom in portrait,
        // bottom-right in landscape) — the game fills the screen, so no band math.
    }

    /** Moves the L/L2/R/R2 row to sit just below the actual scaled game (reported
     *  natively in pixels), so it lands on the black deck on any screen. */
    private void placeShoulderRow() {
        if (!padPortrait || lBtn == null) return;
        int gb = nativeGameBottomPx();
        if (gb <= 0) return;                       // game not rendered yet; a later retry repositions
        int top = Math.max(0, gb + dp(20) - padTopInset);
        FrameLayout.LayoutParams l = (FrameLayout.LayoutParams) lBtn.getLayoutParams();
        l.topMargin = top; lBtn.setLayoutParams(l);
        // The gear now lives only in the centre trio, inside the pad.
        FrameLayout.LayoutParams r = (FrameLayout.LayoutParams) rBtn.getLayoutParams();
        r.topMargin = top; rBtn.setLayoutParams(r);
        if (l2Btn != null) {
            int l2Top = top + (sc(78) - sc(64)) / 2;
            FrameLayout.LayoutParams l2 = (FrameLayout.LayoutParams) l2Btn.getLayoutParams();
            l2.topMargin = l2Top; l2Btn.setLayoutParams(l2);
            FrameLayout.LayoutParams r2 = (FrameLayout.LayoutParams) r2Btn.getLayoutParams();
            r2.topMargin = l2Top; r2Btn.setLayoutParams(r2);
        }
        if (stick != null && centerRow != null && gamePadContainer != null
                && centerRow.getTop() > 0 && stick.getHeight() > 0) {
            int midY = (Math.max(0, gb - padTopInset) + centerRow.getTop()) / 2;
            int bottomMargin = gamePadContainer.getHeight() - midY - stick.getHeight() / 2;
            if (bottomMargin > 0) {
                FrameLayout.LayoutParams sp = (FrameLayout.LayoutParams) stick.getLayoutParams();
                if (Math.abs(sp.bottomMargin - bottomMargin) > 2) {
                    sp.bottomMargin = bottomMargin;
                    stick.setLayoutParams(sp);
                }
            }
        }
        if (facePad != null && stick != null && stick.getHeight() > 0 && facePad.getHeight() > 0) {
            int delta = (stick.getTop() + stick.getBottom()) / 2 - (facePad.getTop() + facePad.getBottom()) / 2;
            FrameLayout.LayoutParams fp = (FrameLayout.LayoutParams) facePad.getLayoutParams();
            int nextBottom = fp.bottomMargin - delta;
            if (Math.abs(delta) > 2 && nextBottom > 0) {
                fp.bottomMargin = nextBottom;
                facePad.setLayoutParams(fp);
            }
        }
    }

    private TextView makePadControl(final int padSlot, String label, int size) {
        TextView button = new TextView(this);
        button.setText(label);
        Theme8.text(button, 14, padLabelColor(label));
        // Size with the pad, so long labels still fit when it is shrunk.
        button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * (label.length() > 3 ? .165f : label.length() > 2 ? .22f : label.length() > 1 ? .28f : .32f));
        button.setIncludeFontPadding(false);
        button.setSingleLine(true);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(false);
        button.setBackground(background(false));
        button.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                if (!heldEngine.containsKey(view)) {
                    int btn = padBinding(padActiveProfile(), padSlot);
                    heldEngine.put(view, btn);
                    nativeSetGameButton(btn, true);
                    view.setBackground(background(true));
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_UP) {
                mainHandler.postDelayed(() -> releaseEngineControl(view), TAP_RELEASE_MS);
                return true;
            }
            return true;
        });

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
        params.setMargins(sc(11), sc(11), sc(11), sc(11));
        button.setLayoutParams(params);
        engineViews.put(padBinding(padActiveProfile(), padSlot), button);
        return button;
    }

    private static int padLabelColor(String label) {
        switch (label) {
            case "A": return Theme8.GREEN;
            case "B": return 0xFFFF8B6B;
            case "X": return 0xFF7FB8FF;
            case "Y": return Theme8.GOLD;
            default: return Theme8.CREAM;
        }
    }

    private void releaseEngineControl(View view) {
        Integer btn = heldEngine.remove(view);
        if (btn != null) {
            nativeSetGameButton(btn, false);
            view.setBackground(background(false));
        }
    }

    /** Pad buttons: see-through until pressed, so the game stays visible behind them. */
    private android.graphics.drawable.Drawable background(boolean pressed) {
        return Theme8.box(pressed ? 0xE65A9A2B : 0x8C161D17, pressed ? Theme8.GREEN : 0xD9FFF3D6, Math.max(2, dp(2)), 3);
    }

    private void sendKey(int keyCode, int action) {
        long now = System.currentTimeMillis();
        syntheticKey = true;
        try {
            dispatchKeyEvent(new KeyEvent(now, now, action, keyCode, 0));
        } finally {
            syntheticKey = false;
        }
    }

    /** ABC toggles typing mode: printable keys then go to the engine as characters. */
    private void toggleTextCapture() {
        textCapture = !textCapture;
        Log.i("ZQCTL", "textCapture=" + textCapture);
    }

    /**
     * In typing mode printable keys are sent to the engine as characters. The game
     * surface never accepts an input connection here, so a soft keyboard has nowhere
     * to commit; this is the emulator approach instead.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (!syntheticKey && handleGamepadKey(event)) return true;
        // Back (button or edge swipe) steps through the menu. Leaving a game is Home or
        // Quit, so a stray swipe near the stick can't throw away progress.
        if (!syntheticKey && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                if (!anyEnginePageVisible()) openCogMenu();
                else if (currentPage == 0) dismissCogMenu();
                else showEnginePage(backPage(currentPage));
            }
            return true;
        }
        if (textCapture && !syntheticKey && event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_DEL) {
                nativeSendGameChar(8);
                return true;
            }
            if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                nativeSendGameChar(13);
                return true;
            }
            int ch = event.getUnicodeChar();
            if (ch >= 32 && ch < 127) {
                nativeSendGameChar(ch);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // --------------------------------------------------------------- gamepad
    // Both physical gamepads and the on-screen touch pad map directly to ZC's
    // engine button indices (btnUp=0..btnEx4=13) with three saved profiles each.

    private static final int BTN_UP = 0, BTN_DOWN = 1, BTN_LEFT = 2, BTN_RIGHT = 3;
    private static final int BTN_A = 4, BTN_B = 5, BTN_S = 6, BTN_L = 7, BTN_R = 8, BTN_P = 9;
    private static final int BTN_EX1 = 10, BTN_EX2 = 11, BTN_EX3 = 12, BTN_EX4 = 13;

    private static final int CTRL_PROFILE_COUNT = 3;
    private static final long HOLD_MS = 300L;
    private static final long TAP_RELEASE_MS = 250L;

    private static final int[] CTRL_ACTIONS = {
            BTN_UP, BTN_DOWN, BTN_LEFT, BTN_RIGHT,
            BTN_A, BTN_B, BTN_S, BTN_L, BTN_R, BTN_P,
            BTN_EX1, BTN_EX2, BTN_EX3, BTN_EX4
    };
    private static final String[] CTRL_ACTION_NAMES = {
            "Up", "Down", "Left", "Right",
            "A", "B", "Start", "L", "R", "Map (Select)",
            "X (Ex1)", "Y (Ex2)", "Ex3 (L2)", "Ex4 (R2)"
    };
    private static final int[] CTRL_PAD_BUTTONS = {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR
    };
    private static final String[] CTRL_PAD_LABELS = {
            "A", "B", "X", "Y",
            "L1 (LB)", "R1 (RB)", "L2 (LT)", "R2 (RT)",
            "Start", "Select", "L3 (stick click)", "R3 (stick click)"
    };
    private static final String[] PAD_IDS = {
            "a", "b", "x", "y", "l", "r", "l2", "r2", "start", "map"
    };
    private static final String[] PAD_LABELS = {
            "A", "B", "X", "Y", "L", "R", "L2 (Ex3)", "R2 (Ex4)", "Start", "Map"
    };
    private static final int[] PAD_DEFAULT = {
            BTN_A, BTN_B, BTN_EX1, BTN_EX2, BTN_L, BTN_R, BTN_EX3, BTN_EX4, BTN_S, BTN_P
    };

    /** Directions currently held, so a key-up and an axis-at-rest cannot fight. */
    private final java.util.HashSet<Integer> gamepadDirs = new java.util.HashSet<>();
    /** Trigger axes currently held (KEYCODE_BUTTON_L2 / R2). */
    private final java.util.HashSet<Integer> gamepadTriggers = new java.util.HashSet<>();

    /** On-screen button per pad keycode (legacy) and per engine button index. */
    private final Map<Integer, TextView> padViews = new HashMap<>();
    private final Map<View, Integer> heldEngine = new HashMap<>();
    private final Map<Integer, TextView> engineViews = new HashMap<>();

    private android.content.SharedPreferences ctrlPrefs() {
        return getSharedPreferences("zquestclassic", MODE_PRIVATE);
    }

    private int ctrlActiveProfile() {
        return ctrlPrefs().getInt("ctrl-active", 0);
    }

    private String ctrlProfileName(int p) {
        String custom = ctrlPrefs().getString("ctrl-p" + p + ".name", null);
        if (custom != null && !custom.isEmpty()) return custom;
        return p == 0 ? "Default" : ("Profile " + (p + 1));
    }

    private static int ctrlDefaultBinding(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A: return BTN_A;
            case KeyEvent.KEYCODE_BUTTON_B: return BTN_B;
            case KeyEvent.KEYCODE_BUTTON_X: return BTN_EX1;
            case KeyEvent.KEYCODE_BUTTON_Y: return BTN_EX2;
            case KeyEvent.KEYCODE_BUTTON_L1: return BTN_L;
            case KeyEvent.KEYCODE_BUTTON_R1: return BTN_R;
            case KeyEvent.KEYCODE_BUTTON_L2: return BTN_EX3;
            case KeyEvent.KEYCODE_BUTTON_R2: return BTN_EX4;
            case KeyEvent.KEYCODE_BUTTON_START: return BTN_S;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return BTN_P;
            default: return -1;
        }
    }

    private int ctrlBinding(int profile, int keyCode) {
        return ctrlPrefs().getInt("ctrl-p" + profile + ".b" + keyCode, ctrlDefaultBinding(keyCode));
    }

    private void ctrlBind(int profile, int keyCode, int action) {
        ctrlPrefs().edit().putInt("ctrl-p" + profile + ".b" + keyCode, action).apply();
    }

    private String ctrlActionName(int action) {
        for (int i = 0; i < CTRL_ACTIONS.length; i++) {
            if (CTRL_ACTIONS[i] == action) return CTRL_ACTION_NAMES[i];
        }
        return "None";
    }

    private int padActiveProfile() {
        return ctrlPrefs().getInt("pad-active", 0);
    }

    private String padProfileName(int p) {
        String custom = ctrlPrefs().getString("pad-p" + p + ".name", null);
        if (custom != null && !custom.isEmpty()) return custom;
        return p == 0 ? "Default" : ("Profile " + (p + 1));
    }

    private int padBinding(int profile, int slot) {
        return ctrlPrefs().getInt("pad-p" + profile + "." + PAD_IDS[slot], PAD_DEFAULT[slot]);
    }

    private void padBind(int profile, int slot, int action) {
        ctrlPrefs().edit().putInt("pad-p" + profile + "." + PAD_IDS[slot], action).apply();
    }

    /** Mirrors controller input onto the visible pad: press/release a button glyph. */
    private void setPadVisual(int keyCode, boolean down) {
        TextView v = padViews.get(keyCode);
        if (v != null) v.setBackground(background(down));
    }

    private void ctrlApply(int keyCode, boolean down) {
        int btn = ctrlBinding(ctrlActiveProfile(), keyCode);
        if (btn < 0) return;
        nativeSetGameButton(btn, down);
        TextView v = engineViews.get(btn);
        if (v != null) v.setBackground(background(down));
    }

    /** Hardware d-pad -> engine direction scancode (Allegro KEY_UP/DOWN/LEFT/RIGHT). */
    private int gamepadDirScancode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return 84;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 85;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 82;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 83;
            default: return -1;
        }
    }

    private void setGamepadDir(int scancode, boolean down) {
        if (down == gamepadDirs.contains(scancode)) return;
        if (down) gamepadDirs.add(scancode);
        else gamepadDirs.remove(scancode);
        nativeSetGameKey(scancode, down);
    }

    /** True when the event was a controller input we consumed. */
    private boolean handleGamepadKey(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_MULTIPLE) return false;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT || code == KeyEvent.KEYCODE_BUTTON_START) {
            chordKey(code, down);
            return true;
        }
        if (cogMenuOpen) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_BUTTON_L1:
                    if (down) navMove(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_BUTTON_R1:
                    if (down) navMove(1);
                    return true;
                case KeyEvent.KEYCODE_BUTTON_A:
                    if (down) navActivate();
                    return true;
                case KeyEvent.KEYCODE_BUTTON_B:
                    if (down) menuBack();
                    return true;
                default:
                    break;
            }
        }
        if (ctrlBinding(ctrlActiveProfile(), code) >= 0) {
            ctrlApply(code, down);
            return true;
        }
        int dir = gamepadDirScancode(code);
        if (dir >= 0) {
            setGamepadDir(dir, down);
            return true;
        }
        return false;
    }

    /** Left stick, right stick, triggers and d-pad hat -> engine state. */
    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        int src = event.getSource();
        boolean pad = (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || src == InputDevice.SOURCE_GAMEPAD;
        if (!syntheticKey && pad && event.getAction() == MotionEvent.ACTION_MOVE) {
            float x = event.getAxisValue(MotionEvent.AXIS_X);
            float y = event.getAxisValue(MotionEvent.AXIS_Y);
            if (cogMenuOpen) {
                float hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
                boolean up = y < -0.5f || hy < -0.5f;
                boolean dn = y > 0.5f || hy > 0.5f;
                if (up && !stickNavUp) navMove(-1);
                if (dn && !stickNavDown) navMove(1);
                stickNavUp = up;
                stickNavDown = dn;
                return true;
            }
            float hx = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
            setGamepadDir(84, y < -0.5f || hy < -0.5f);
            setGamepadDir(85, y > 0.5f || hy > 0.5f);
            setGamepadDir(82, x < -0.5f || hx < -0.5f);
            setGamepadDir(83, x > 0.5f || hx > 0.5f);
            if (ctrlPrefs().getBoolean("ctrl-rs", true)) {
                float rx = event.getAxisValue(MotionEvent.AXIS_Z);
                float ry = event.getAxisValue(MotionEvent.AXIS_RZ);
                nativeSetGameAxis(0, ry < -0.5f);
                nativeSetGameAxis(1, ry > 0.5f);
                nativeSetGameAxis(2, rx < -0.5f);
                nativeSetGameAxis(3, rx > 0.5f);
            }
            float l2 = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
                    event.getAxisValue(MotionEvent.AXIS_BRAKE));
            float r2 = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
                    event.getAxisValue(MotionEvent.AXIS_GAS));
            ctrlTriggerAxis(KeyEvent.KEYCODE_BUTTON_L2, l2 > 0.5f);
            ctrlTriggerAxis(KeyEvent.KEYCODE_BUTTON_R2, r2 > 0.5f);
            // Move the on-screen knob too, so the pad reflects the real stick.
            if (stick != null && controlsShown()) stick.setFromAxes(x, y);
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private void ctrlTriggerAxis(int keyCode, boolean down) {
        if (down == gamepadTriggers.contains(keyCode)) return;
        if (down) gamepadTriggers.add(keyCode);
        else gamepadTriggers.remove(keyCode);
        ctrlApply(keyCode, down);
    }

    /** Android keycode -> the compat layer's scancode for the same key. */
    private int compatScancode(int androidKeyCode) {
        switch (androidKeyCode) {
            case KeyEvent.KEYCODE_Q: return 17;      // L
            case KeyEvent.KEYCODE_W: return 23;      // R
            case KeyEvent.KEYCODE_X: return 24;      // B
            case KeyEvent.KEYCODE_Z: return 26;      // A
            case KeyEvent.KEYCODE_SPACE: return 75;   // Map
            case KeyEvent.KEYCODE_ENTER: return 67;   // Start
            default: return -1;
        }
    }

    private void releaseControl(View view) {
        Integer keyCode = heldControls.remove(view);
        if (keyCode != null) {
            sendKey(keyCode, KeyEvent.ACTION_UP);
            int compat = compatScancode(keyCode);
            if (compat >= 0) nativeSetGameKey(compat, false);
            view.setBackground(background(false));
        }
    }

    /**
     * Floating 8-way thumbstick. Holds the D-pad key codes the engine already
     * consumes, so nothing on the native side changes: an angle inside the
     * deadzone releases everything, and outside it presses one direction, or
     * two when the angle lands in a diagonal window.
     */
    private final class StickView extends View {
        private static final float DEADZONE = 0.16f;      // fraction of travel
        private static final float DIAGONAL = 0.383f;     // sin(22.5 deg)

        private final int[] keyCodes = {
                84, 85, 82, 83};   // Allegro KEY_UP/DOWN/LEFT/RIGHT, per the control scheme
        private final boolean[] held = new boolean[4];

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();

        private float centreX, centreY;   // current origin; moves when floating
        private float knobX, knobY;       // knob offset from the origin
        private int activePointer = -1;

        StickView() {
            super(PlayerActivity.this);
            setFocusable(false);
            setLayerType(LAYER_TYPE_SOFTWARE, null);   // no hardware layer for a 60fps overlay

            fillPaint.setAntiAlias(false);
            fillPaint.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC));
            knobPaint.setAntiAlias(false);
        }

        /** Thumb movement on the stick is never the system's back swipe. */
        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (android.os.Build.VERSION.SDK_INT >= 29)
                setSystemGestureExclusionRects(java.util.Collections.singletonList(new android.graphics.Rect(0, 0, r - l, b - t)));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            bounds.set(0, 0, w, h);
            centreX = w / 2f;
            centreY = h / 2f;
            knobX = 0;
            knobY = 0;
        }

        private float radius() {
            return Math.min(bounds.width(), bounds.height()) / 2f - dp(8);
        }

        private float travel() {
            return radius() * 0.66f;
        }

        private float cell() { return Math.max(2, dp(2)); }

        /** A circle built from square rows; replaces what is under it, so layers never stack up. */
        private void pixelDisc(Canvas canvas, float cx, float cy, float r, int color) {
            fillPaint.setColor(color);
            float c = cell();
            int rows = Math.round(r / c);
            for (int i = -rows; i < rows; i++) {
                double y = (i + .5) / rows;
                float half = Math.round(Math.sqrt(1 - y * y) * rows) * c;
                canvas.drawRect(cx - half, cy + i * c, cx + half, cy + (i + 1) * c, fillPaint);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float r = radius();
            pixelDisc(canvas, centreX, centreY, r, 0xD9FFF3D6);
            pixelDisc(canvas, centreX, centreY, r - cell(), 0x8C161D17);
            // Four arrows, so it reads as a D-pad.
            float c = cell(), far = r * .80f;
            for (int i = 0; i < 3; i++) {
                float half = c * (i + .5f), d = far - i * c;
                knobPaint.setColor(Theme8.DIM);
                canvas.drawRect(centreX - half, centreY - d, centreX + half, centreY - d + c, knobPaint);
                canvas.drawRect(centreX - half, centreY + d - c, centreX + half, centreY + d, knobPaint);
                canvas.drawRect(centreX - d, centreY - half, centreX - d + c, centreY + half, knobPaint);
                canvas.drawRect(centreX + d - c, centreY - half, centreX + d, centreY + half, knobPaint);
            }
            pixelDisc(canvas, centreX + knobX, centreY + knobY, r * 0.36f, 0xFF4E8A24);
            pixelDisc(canvas, centreX + knobX, centreY + knobY, r * 0.36f - cell(), Theme8.GREEN);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    activePointer = event.getPointerId(0);
                    // Fixed ring: the stick base stays where it is and only the
                    // knob follows the finger, so the whole thing never jumps.
                    update(event.getX(), event.getY());
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int index = event.findPointerIndex(activePointer);
                    if (index < 0) return true;
                    update(event.getX(index), event.getY(index));
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    int index = event.findPointerIndex(activePointer);
                    if (index >= 0 && (event.getActionMasked() == MotionEvent.ACTION_UP
                            || event.getActionMasked() == MotionEvent.ACTION_CANCEL)) {
                        reset();
                    }
                    return true;
                }
                default:
                    return true;
            }
        }

        private void reset() {
            activePointer = -1;
            knobX = 0;
            knobY = 0;
            for (int i = 0; i < held.length; i++) setDirection(i, false);
            centreX = getWidth() / 2f;
            centreY = getHeight() / 2f;
            invalidate();
        }

        /** Controller stick position (-1..1 axes); ignored while a finger owns it.
         *  Visual only — the directions are already driven by the pad bridge. */
        void setFromAxes(float ax, float ay) {
            if (activePointer >= 0) return;
            float t = travel();
            float mag = (float) Math.hypot(ax, ay);
            if (mag > 1f) {
                ax /= mag;
                ay /= mag;
            }
            knobX = ax * t;
            knobY = ay * t;
            invalidate();
        }

        private void update(float x, float y) {
            float r = radius();
            float dx = x - centreX;
            float dy = y - centreY;
            float distance = (float) Math.hypot(dx, dy);
            float magnitude = distance / r;

            if (magnitude > 1f) {           // clamp the knob to the rim
                dx = dx / distance * r;
                dy = dy / distance * r;
                magnitude = 1f;
            }
            float t = travel();
            if (distance > t) {
                dx = dx / distance * t;
                dy = dy / distance * t;
            }
            knobX = dx;
            knobY = dy;

            if (magnitude < DEADZONE || distance == 0f) {
                for (int i = 0; i < held.length; i++) setDirection(i, false);
            } else {
                float ux = dx / distance;
                float uy = dy / distance;
                setDirection(0, uy < -DIAGONAL);   // up
                setDirection(1, uy > DIAGONAL);    // down
                setDirection(2, ux < -DIAGONAL);   // left
                setDirection(3, ux > DIAGONAL);    // right
            }
            invalidate();
        }

        private void setDirection(int index, boolean pressed) {
            if (held[index] == pressed) return;
            held[index] = pressed;
            nativeSetGameKey(keyCodes[index], pressed);
            nativeSendGameKeyEvent(keyCodes[index], pressed);
        }
    }

    /** Releases every direction the stick is holding without waiting for touch-up. */
    private void releaseStick() {
        if (stick != null) stick.reset();
    }

    /** Drops a queued mouse release, so a new press takes effect immediately. */
    private void cancelPendingMouseRelease() {
        if (pendingMouseRelease != null) {
            mainHandler.removeCallbacks(pendingMouseRelease);
            pendingMouseRelease = null;
        }
    }

    /** Raises the soft keyboard so typed characters reach the engine's text fields. */
    private void openKeyboard() {
        if (charInput == null) return;
        charInput.requestFocus();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.showSoftInput(charInput, InputMethodManager.SHOW_IMPLICIT);
    }

    /** Lowers the soft keyboard again. */
    private void closeKeyboard() {
        if (charInput == null) return;
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(charInput.getWindowToken(), 0);
    }

    /** Converts a design dp to a screen value, scaled by the pad-size setting. */
    private int sc(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density * padScale);
    }

    private android.graphics.drawable.Drawable cardBackground(boolean pressed) {
        return Theme8.box(pressed ? Theme8.EDGE : Theme8.PANEL, Theme8.EDGE, dp(3), 1);
    }

    private View makeSettingsRow(String label, Runnable action) {
        return makeSettingsRow(label, action, -1, false);
    }

    private View makeSettingsNote(String note) {
        TextView t = new TextView(this);
        t.setText(note);
        Theme8.text(t, 8, Theme8.DIM);
        t.setLineSpacing(0, 1.5f);
        t.setPadding(dp(20), dp(2), dp(20), dp(10));
        t.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    /** Section label for the settings sheet (small, gray, uppercase). */
    private View makeSettingsHeader(String title) {
        TextView h = new TextView(this);
        h.setText(title.toUpperCase());
        Theme8.text(h, 12, Theme8.GOLD);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(20), dp(16), dp(20), dp(8));
        h.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(40)));
        return h;
    }

    private View makeSettingsRow(String label, Runnable action, int widthDp) {
        return makeSettingsRow(label, action, widthDp, false);
    }

    /** drill=true rows open another menu page and show a "›" affordance;
     *  plain rows are terminal actions and stay clean. */
    private View makeSettingsRow(CharSequence label, Runnable action, int widthDp, boolean drill) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(false);
        row.setClickable(true);
        row.setPadding(dp(20), 0, drill ? dp(12) : dp(20), 0);
        row.setMinimumHeight(dp(54));

        TextView title = new TextView(this);
        title.setText(label);
        Theme8.text(title, 11, Theme8.CREAM);
        title.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(title, new LinearLayout.LayoutParams(0, dp(54), 1f));

        if (drill) {
            TextView chev = new TextView(this);
            chev.setText(">");
            Theme8.text(chev, 11, Theme8.GREEN);
            chev.setGravity(Gravity.CENTER);
            row.addView(chev, new LinearLayout.LayoutParams(dp(24), dp(54)));
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                widthDp > 0 ? dp(widthDp) : ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        row.setLayoutParams(lp);

        row.setOnTouchListener((view, event) -> {
            int a = event.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) view.setBackground(touchHighlight(true));
            if (a == MotionEvent.ACTION_UP) {
                view.setBackground(touchHighlight(false));
                if (action != null) action.run();
            }
            if (a == MotionEvent.ACTION_CANCEL) view.setBackground(touchHighlight(false));
            return true;
        });
        row.setOnClickListener(view -> { if (action != null) action.run(); });
        return row;
    }

    /** Flat row highlight for the settings sheet (no per-row pill/card). */
    private GradientDrawable touchHighlight(boolean pressed) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setCornerRadius(0);
        shape.setColor(pressed ? 0x558FE04B : 0);
        return shape;
    }

    /** Opaque sheet with a pixel border behind the whole settings list. */
    private android.graphics.drawable.Drawable panelBackground() {
        return Theme8.box(0xF7161D17, Theme8.GREEN, dp(3), 2);
    }

    /** Tallest a sheet may get; shorter pages shrink to fit their rows. */
    private int panelHeightPx() {
        int screenH = getResources().getDisplayMetrics().heightPixels;
        return Math.max(dp(220), Math.min(dp(520), (int) (screenH * 0.84f)));
    }

    /** The biggest pad, in percent, whose stick and buttons don't run into each other on this screen. */
    private int maxPadPercent() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        int[] si = safeInsets();
        float w = (m.widthPixels - Math.max(si[0], dp(12)) - Math.max(si[2], dp(14))) / m.density;
        float h = (m.heightPixels - Math.max(si[1], dp(12)) - Math.max(si[3], dp(20))) / m.density;
        // Unscaled sizes from addTouchControls(): stick 260 + 6, diamond 276, shoulders 78, center row 70.
        float fit = (w - 30) / (266 + 276);
        if (w < h) fit = Math.min(fit, (h - (m.heightPixels * .08f + m.widthPixels * .75f) / m.density - 16) / (341 + 260 + 78));
        else fit = Math.min(fit, (h - 56) / (276 + 2 * 78));
        return Math.max(45, Math.min(150, (int) (fit * 100)));
    }

    /** The chosen size, held to what fits. The choice itself is kept for the other orientation. */
    private int padPercent() {
        return Math.min(maxPadPercent(), getSharedPreferences("zquestclassic", MODE_PRIVATE).getInt("pad-scale", 65));
    }

    private LinearLayout makePadSizeRow() {
        int percent = padPercent();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), 0, dp(16), 0);
        row.setMinimumHeight(dp(54));
        TextView label = new TextView(this);
        label.setText("Pad size");
        Theme8.text(label, 11, Theme8.CREAM);
        label.setPadding(0, 0, dp(8), 0);
        row.addView(label);
        TextView val = new TextView(this);
        val.setText(percent + "%");
        Theme8.text(val, 9, Theme8.GOLD);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(48));
        val.setPadding(dp(4), 0, dp(8), 0);
        row.addView(val);
        SeekBar sb = new SeekBar(this);
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme8.GREEN));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme8.GREEN));
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Theme8.DIM));
        sb.setMax(maxPadPercent() - 40);                 // from 40% up to what fits
        sb.setProgress(percent - 40);
        LinearLayout.LayoutParams slp =
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(sb, slp);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean f) {
                val.setText((p + 40) + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) {
                int np = s.getProgress() + 40;
                getSharedPreferences("zquestclassic", MODE_PRIVATE)
                    .edit().putInt("pad-scale", np).apply();
                rebuildControls();
            }
        });
        toggleRenders.add(() -> {                        // the limit differs once the phone is turned
            sb.setMax(maxPadPercent() - 40);
            sb.setProgress(padPercent() - 40);
        });
        return row;
    }

    private LinearLayout makeVolumeRow(String label, int which) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), 0, dp(16), 0);
        row.setMinimumHeight(dp(54));
        TextView lbl = new TextView(this);
        lbl.setText(label);
        Theme8.text(lbl, 11, Theme8.CREAM);
        lbl.setPadding(0, 0, dp(8), 0);
        row.addView(lbl);
        TextView val = new TextView(this);
        val.setText(nativeVolumeGet(which) + "");
        Theme8.text(val, 9, Theme8.GOLD);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(48));
        val.setPadding(dp(4), 0, dp(8), 0);
        row.addView(val);
        SeekBar sb = new SeekBar(this);
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme8.GREEN));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme8.GREEN));
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Theme8.DIM));
        sb.setMax(255);
        sb.setProgress(nativeVolumeGet(which));
        LinearLayout.LayoutParams slp =
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(sb, slp);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean f) {
                val.setText(p + "");
                nativeVolumeSet(which, Math.max(0, Math.min(255, p)));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        return row;
    }

    private void pickPan() {
        String[] opts = {"Mono", "1/2", "3/4", "Full"};
        final int cur = nativePanGet();
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle("Pan")
            .setSingleChoiceItems(opts, (cur >= 0 && cur < 4) ? cur : 0, (d, w) -> { nativePanSet(w); d.dismiss(); refreshEnginePage(9); })
            .setNegativeButton("Cancel", null));
    }

    private void changePadScale(int delta) {
        int cur = getSharedPreferences("zquestclassic", MODE_PRIVATE).getInt("pad-scale", 65);
        int next = Math.max(40, Math.min(150, cur + delta));
        getSharedPreferences("zquestclassic", MODE_PRIVATE).edit().putInt("pad-scale", next).apply();
        rebuildControls();
    }

    private void toggleSettings() {
        if (settingsPanel == null) return;
        boolean anyVisible = settingsPanel.getVisibility() == View.VISIBLE
                || (settingsSubPanel != null && settingsSubPanel.getVisibility() == View.VISIBLE)
                || anyEnginePageVisible();
        settingsPanel.setVisibility(anyVisible ? View.GONE : View.VISIBLE);
        if (settingsSubPanel != null) settingsSubPanel.setVisibility(View.GONE);
        hideEnginePages();
    }

    /** Swaps the gear menu between the main page and the Settings page. */
    private void showSettingsGrid(boolean settings) {
        if (settingsPanel == null || settingsSubPanel == null) return;
        settingsPanel.setVisibility(settings ? View.GONE : View.VISIBLE);
        settingsSubPanel.setVisibility(settings ? View.VISIBLE : View.GONE);
        hideEnginePages();
    }

    /** Swaps the gear menu between the main page and the native engine menu. */
    private void showEngineMenu(boolean show) {
        if (settingsPanel == null) return;
        hideEnginePages();
        settingsPanel.setVisibility(show ? View.GONE : View.VISIBLE);
        if (settingsSubPanel != null) settingsSubPanel.setVisibility(View.GONE);
        if (show) showEnginePage(0);
    }

    private boolean anyEnginePageVisible() {
        for (View v : enginePages) if (v != null && v.getVisibility() == View.VISIBLE) return true;
        return false;
    }

    private void hideEnginePages() {
        for (View v : enginePages) if (v != null) v.setVisibility(View.GONE);
        if (menuScrim != null) menuScrim.setVisibility(View.GONE);
    }

    /** Shows the info of the currently loaded quest in an AlertDialog. */
    private void showQuestInfo() {
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle("Quest Info")
            .setMessage(nativeQuestInfo())
            .setNegativeButton("Close", null));
    }

    /** Which menu page the "‹ Back" row of page n should return to (its parent). */
    private int backPage(int n) {
        switch (n) {
            case 8: return 1;          // Load Quest -> Game
            case 9: case 10: return 2; // Sound / Controls -> Settings
            case 11: return 3;         // Configs -> Misc
            case 13: return 1;         // Saves -> Game
            case 14: case 16: return 10; // Gamepad / On-screen pad -> Controls
            case 15: return 14;        // Gamepad Buttons -> Gamepad
            default: return 0;         // Home
        }
    }

    /** Shows one native engine-menu page (0 = top, 1..16 = submenus). */
    private void showEnginePage(int n) {
        hideEnginePages();
        if (settingsPanel != null) settingsPanel.setVisibility(View.GONE);
        if (settingsSubPanel != null) settingsSubPanel.setVisibility(View.GONE);
        if (enginePages.size() <= n || enginePages.get(n) == null) buildEnginePage(n);
        View pv = enginePages.get(n);
        currentPage = n;
        pv.setVisibility(View.VISIBLE);
        centerEnginePage(pv);
        if (menuScrim != null) menuScrim.setVisibility(View.VISIBLE);
        rebuildNavRows(pv);
    }

    /** Forces the modal sheet to the exact centre of its parent (the CENTER
     *  gravity mis-places it ~80px right on some layouts). */
    private void centerEnginePage(View pv) {
        pv.post(() -> {
            ViewGroup parent = (ViewGroup) pv.getParent();
            if (parent == null) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pv.getLayoutParams();
            int pl = parent.getPaddingLeft();
            int pt = parent.getPaddingTop();
            // Pages are kept between openings, so fit them to the screen as it is now:
            // a sheet built upright would otherwise run off a sideways screen.
            int width = Math.min(dp(330), parent.getWidth() - dp(24));
            pv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int height = Math.min(pv.getMeasuredHeight(), Math.max(dp(220), Math.min(dp(520), (int) (parent.getHeight() * .84f))));
            lp.width = width;
            lp.height = height;
            lp.gravity = Gravity.NO_GRAVITY;
            lp.leftMargin = Math.max(0, (parent.getWidth()  - width)  / 2 - pl);
            lp.topMargin  = Math.max(0, (parent.getHeight() - height) / 2 - pt);
            lp.rightMargin = 0;
            lp.bottomMargin = 0;
            pv.setLayoutParams(lp);
        });
    }

    /** The engine writes snapshots inside the app, where nobody can see them. Move them to the gallery. */
    private void takeSnapshot() {
        final java.io.File dir = new java.io.File(getFilesDir(), "snapshots");
        final java.util.Set<String> before = new java.util.HashSet<>();
        String[] had = dir.list();
        if (had != null) before.addAll(java.util.Arrays.asList(had));
        nativeMenuAction(6);
        mainHandler.postDelayed(() -> new Thread(() -> {
            String message = "Couldn't take a snapshot";
            String[] now = dir.list();
            if (now != null) for (String name : now) {
                if (before.contains(name)) continue;
                java.io.File shot = new java.io.File(dir, name);
                try { message = shareSnapshot(shot); shot.delete(); }
                catch (Exception e) { Log.e("ZQuestClassic", "snapshot", e); }
            }
            final String result = message;
            mainHandler.post(() -> showToast(result));
        }, "snapshot").start(), 700);
    }

    private String shareSnapshot(java.io.File shot) throws java.io.IOException {
        String name = questKey() + " " + new java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(new java.util.Date()) + ".png";
        if (android.os.Build.VERSION.SDK_INT < 29) {          // older Android would need a storage permission
            java.io.File dir = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);
            if (dir == null) throw new java.io.IOException("no storage");
            copyFile(shot, new java.io.File(dir, name));
            return "Snapshot saved in " + dir.getPath();
        }
        android.content.ContentValues v = new android.content.ContentValues();
        v.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
        v.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png");
        v.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ZQuest Classic");
        android.net.Uri uri = getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new java.io.IOException("no gallery");
        try (java.io.InputStream in = new java.io.FileInputStream(shot);
             java.io.OutputStream o = getContentResolver().openOutputStream(uri)) {
            if (o == null) throw new java.io.IOException("no gallery");
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
        }
        return "Snapshot saved to your gallery";
    }

    /** A Setting toggle: runs the engine action but keeps the cog menu OPEN so
     *  several can be flipped at once (the user taps the cog/outside to close). */
    private void eRow(LinearLayout l, String label, int id) {
        l.addView(makeSettingsRow(label, () -> nativeMenuAction(id)));
    }

    /** Every switch on the built pages. One can flip another, and quests can change them too. */
    private final java.util.List<Runnable> toggleRenders = new java.util.ArrayList<>();
    private void renderToggles() { for (Runnable render : toggleRenders) render.run(); }

    /** Throws away the built menu pages so they show the current settings when next opened. */
    private void dropPages() {
        for (int i = 0; i < enginePages.size(); i++) {
            View page = enginePages.get(i);
            if (page == null) continue;
            if (page.getParent() == menuOverlay) menuOverlay.removeView(page);
            enginePages.set(i, null);
        }
        toggleRenders.clear();
    }

    /**
     * Toggle row showing live ON / OFF and flipping the label IN PLACE — not by
     * rebuilding the page, which hid the sheet for a frame (the "flashes the first
     * screen" glitch). The engine flips settings asynchronously, so the label re-reads
     * its real value a beat after the tap.
     */
    private void addToggleRow(LinearLayout l, String label, int id) {
        final TextView state = new TextView(this);
        final Runnable render = () -> {
            boolean on = nativeGetToggle(id) != 0;
            state.setText(on ? "ON" : "OFF");
            state.setTextColor(on ? Theme8.GREEN : Theme8.DIM);
        };
        l.addView(buildToggledRow(label, () -> {
            nativeMenuAction(id);
            mainHandler.postDelayed(this::renderToggles, 120);
        }, state));
        toggleRenders.add(render);
        render.run();
    }

    /** Show/Hide Pad row — readout shows whether the on-screen pad is SHOWn or HIDden,
     *  updated in place when toggled. */
    private void addPadToggleRow(LinearLayout l) {
        final TextView state = new TextView(this);
        final Runnable render = () -> {
            boolean shown = getSharedPreferences("zquestclassic", MODE_PRIVATE)
                    .getBoolean("controls-visible", true);
            state.setText(shown ? "ON" : "OFF");
            state.setTextColor(shown ? Theme8.GREEN : Theme8.DIM);
        };
        l.addView(buildToggledRow("Touch Pad", () -> {
            toggleGamePad();
            render.run();   // the pref cache updates synchronously
        }, state));
        render.run();
    }

    /** A settings row with a right-aligned ON/OFF-style state readout. */
    private LinearLayout buildToggledRow(String label, Runnable onTap, TextView state) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(false);
        row.setClickable(true);
        row.setPadding(dp(20), 0, dp(20), 0);
        row.setMinimumHeight(dp(54));
        TextView title = new TextView(this);
        title.setText(label);
        Theme8.text(title, 11, Theme8.CREAM);
        title.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(title, new LinearLayout.LayoutParams(0, dp(54), 1f));
        state.setTypeface(Theme8.font(this));
        state.setTextSize(10);
        state.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        state.setMaxWidth(dp(130));                          // room for font names
        state.setMaxLines(2);
        state.setLineSpacing(0, 1.3f);
        state.setEllipsize(android.text.TextUtils.TruncateAt.END);
        state.setPadding(dp(8), 0, 0, 0);
        row.addView(state, new LinearLayout.LayoutParams(-2, dp(54)));
        row.setOnClickListener(v -> onTap.run());
        row.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(54)));
        return row;
    }

    /** Small bottom toast, e.g. to confirm a Screenshot/Quick-Save landed (the engine
     *  itself pops its own error dialog if the operation actually failed). */
    private void showToast(String msg) {
        Theme8.toast(this, msg, false);
    }

    // ---- Config slots: three named snapshots of the live config (zc.cfg). One slot is
    // ---- "active" (the config currently loaded); loading a slot switches active to it
    // ---- and the page relabels it "Active". Restore Defaults on the active slot resets
    // ---- the current config to factory defaults; on a saved slot it clears that snapshot. ----
    private java.io.File cfgFile() { return new java.io.File(getFilesDir(), "zc.cfg"); }
    private static final int NUM_CONFIG_SLOTS = 3;
    private int mActiveSlot = -1;

    private void copyFile(java.io.File from, java.io.File to) throws java.io.IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(from);
             java.io.OutputStream out = new java.io.FileOutputStream(to)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private java.io.File configsDir() {
        java.io.File d = new java.io.File(getFilesDir(), "configs");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    private java.io.File slotFile(int slot) { return new java.io.File(configsDir(), "slot" + (slot + 1) + ".cfg"); }
    private java.io.File namesFile() { return new java.io.File(configsDir(), "names.txt"); }
    private java.io.File activeFile() { return new java.io.File(configsDir(), "active.txt"); }

    private int activeSlot() {
        if (mActiveSlot < 0) {
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(activeFile()))) {
                mActiveSlot = Integer.parseInt(r.readLine().trim());
            } catch (Exception e) { mActiveSlot = 0; }
            if (mActiveSlot < 0 || mActiveSlot >= NUM_CONFIG_SLOTS) mActiveSlot = 0;
        }
        return mActiveSlot;
    }
    private void setActiveSlot(int slot) {
        mActiveSlot = slot;
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(activeFile())) {
            o.write((slot + "\n").getBytes("UTF-8"));
        } catch (java.io.IOException ignored) { }
    }

    private String[] readConfigNames() {
        String[] out = { "config1", "config2", "config3" };
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(namesFile()))) {
            String line; int i = 0;
            while ((line = r.readLine()) != null && i < NUM_CONFIG_SLOTS) { out[i] = line.trim(); i++; }
        } catch (java.io.IOException ignored) { }
        return out;
    }
    private void writeConfigNames(String[] names) throws java.io.IOException {
        StringBuilder sb = new StringBuilder();
        for (String n : names) sb.append(n).append('\n');
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(namesFile())) {
            o.write(sb.toString().getBytes("UTF-8"));
        }
    }
    private boolean slotHasContent(int slot) {
        java.io.File f = slotFile(slot);
        return f.exists() && f.length() > 0;
    }

    private void saveToSlot(int slot) {
        nativeConfigOp(0);   // flush the current settings into zc.cfg first
        try {
            copyFile(cfgFile(), slotFile(slot));
            showToast("Saved \"" + readConfigNames()[slot] + "\"");
        } catch (java.io.IOException e) {
            showToast("Couldn't save config");
        }
    }
    private void loadFromSlot(int slot) {
        if (!slotHasContent(slot)) { showToast("Slot empty"); return; }
        try {
            copyFile(slotFile(slot), cfgFile());
            nativeMenuAction(41);   // reload the settings from the slot, live
            mainHandler.postDelayed(() -> { dropPages(); showEnginePage(11); }, 200);
            setActiveSlot(slot); // this slot is now the active config
            showToast("Loaded \"" + readConfigNames()[slot] + "\"");
        } catch (java.io.IOException e) {
            showToast("Couldn't load config");
        }
    }
    private void renameSlot(int slot, String newName) {
        if (newName == null || newName.isEmpty()) return;
        String[] names = readConfigNames();
        names[slot] = newName;
        try {
            writeConfigNames(names);
            showToast("Renamed to " + newName);
        } catch (java.io.IOException e) {
            showToast("Couldn't rename");
        }
    }
    private void resetSlot(int slot) {
        java.io.File f = slotFile(slot);
        if (f.exists()) f.delete();   // clear this saved snapshot back to empty
        refreshConfigs();
        showToast("Restored \"" + readConfigNames()[slot] + "\" to defaults");
    }
    private void configAction(int slot) {
        String base = readConfigNames()[slot];
        boolean isActive = (slot == activeSlot());
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle((isActive ? "* " : "") + base)
            .setItems(new String[] {
                "Save to \"" + base + "\"",
                "Load \"" + base + "\"",
                "Rename \"" + base + "\"",
                "Restore Defaults",
                "Cancel"
            }, (d, w) -> {
                if (w == 0) { saveToSlot(slot); refreshConfigs(); }
                else if (w == 1) { loadFromSlot(slot); refreshConfigs(); }
                else if (w == 2) renameDialog(slot);
                else if (w == 3) { if (isActive) resetConfig(); else resetSlot(slot); }
            }));
    }
    private void renameDialog(int slot) {
        EditText et = new EditText(this);
        et.setText(readConfigNames()[slot]);
        Theme8.text(et, 11, Theme8.CREAM);
        et.setSingleLine(true);
        android.widget.FrameLayout.LayoutParams etSize = new FrameLayout.LayoutParams(-1, -2);
        etSize.setMargins(dp(20), dp(8), dp(20), 0);
        FrameLayout etBox = new FrameLayout(this);
        etBox.addView(et, etSize);
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle("Rename config")
            .setView(etBox)
            .setPositiveButton("OK", (d, w) -> {
                renameSlot(slot, et.getText().toString().trim());
                refreshConfigs();
            })
            .setNegativeButton("Cancel", null));
    }
    private void refreshConfigs() {
        if (enginePages != null && enginePages.size() > 11) {
            View old = enginePages.get(11);
            enginePages.set(11, null);
            if (old != null && menuOverlay != null && old.getParent() == menuOverlay)
                menuOverlay.removeView(old);   // drop the stale page so the rebuild adds only one
        }
        showEnginePage(11);
    }

    private void resetConfig() {
        try {
            writeConfig("");   // empty config file => the engine falls back to its built-in defaults
            nativeMenuAction(42);
            mainHandler.postDelayed(() -> { dropPages(); showEnginePage(11); }, 200);
            showToast("Defaults restored");
        } catch (java.io.IOException e) {
            showToast("Couldn't reset config");
        }
    }

    private void writeConfig(String content) throws java.io.IOException {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(cfgFile())) {
            out.write(content.getBytes("UTF-8"));
        }
    }

    /** Builds a scrollable cog page mirroring a desktop ESC submenu. */
    private View buildEnginePage(int n) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setFocusable(false);
        if (n != 0) l.addView(makeSettingsRow("< Back", () -> showEnginePage(backPage(n))));
        switch (n) {
            case 0:
                l.addView(makeSettingsHeader("ZQuest Classic"));
                l.addView(makeSettingsRow("Home", () -> { dismissCogMenu(); returnToLibrary(); }));
                l.addView(makeSettingsRow("Game", () -> showEnginePage(1), -1, true));
                l.addView(makeSettingsRow("Settings", () -> showEnginePage(2), -1, true));
                l.addView(makeSettingsRow("Misc", () -> showEnginePage(3), -1, true));
                l.addView(makeSettingsRow("Cheats", () -> showEnginePage(4), -1, true));
                break;
            case 1:
                l.addView(makeSettingsHeader("Game"));
                l.addView(makeSettingsRow("Saves", () -> showEnginePage(13), -1, true));
                l.addView(makeSettingsRow("Load Quest", () -> showEnginePage(8), -1, true));
                confirmRow(l, "End Game", "End Game", "End the current game?", 2);
                confirmRow(l, "Reset", "Reset", "Reset the game system?", 3);
                confirmRow(l, "Quit", "Quit", "Quit ZQuest Classic?", 4);
                break;
            case 13:
                // All save/load actions live under a single "Saves" row to keep Game clean.
                l.addView(makeSettingsHeader("Saves"));
                l.addView(makeSettingsRow("Save Game", () -> { saveGameNow(); dismissCogMenu(); }));
                l.addView(makeSettingsRow("Load Game", () -> { loadGameNow(); dismissCogMenu(); }));
                l.addView(makeSettingsRow("Save State", () -> { pickSaveSlot(true); }));
                l.addView(makeSettingsRow("Load State", () -> { pickSaveSlot(false); }));
                l.addView(makeSettingsRow("Quick Save", () -> { quickSaveNow(); dismissCogMenu(); }));
                l.addView(makeSettingsRow("Quick Load", () -> { quickLoadNow(); dismissCogMenu(); }));
                break;
            case 2:
                l.addView(makeSettingsHeader("Settings"));
                l.addView(makeSettingsRow("Controls", () -> showEnginePage(10), -1, true));
                l.addView(makeSettingsRow("Sound", () -> showEnginePage(9), -1, true));
                addToggleRow(l, "Show FPS", 9);
                addToggleRow(l, "Cap FPS", 10); addToggleRow(l, "Show Time", 11); 
                addToggleRow(l, "Heart Beep", 12); addToggleRow(l, "Trans. Layers", 13); addToggleRow(l, "Up+A+B Quit", 14);
                addToggleRow(l, "Save Indicator", 16);
                addToggleRow(l, "Reduce Flashing", 28);
                addPadToggleRow(l);
                l.addView(makePadSizeRow());
                break;
            case 3:
                l.addView(makeSettingsHeader("Misc"));
                l.addView(makeSettingsRow("Snapshot", this::takeSnapshot));
                l.addView(makeSettingsRow("Configs", () -> showEnginePage(11), -1, true));
                l.addView(makeSettingsRow("Quest Info", () -> showQuestInfo())); addToggleRow(l, "Stretch Game Area", 25);
                addToggleRow(l, "Lock Integer Scale", 27);
                break;
            case 4:
                l.addView(makeSettingsHeader("Cheats"));
                addToggleRow(l, "Invincible", 18);
                addToggleRow(l, "Walk Thru Walls", 19);
                eRow(l, "Kill All Enemies", 20);
                eRow(l, "Refill Life", 21); eRow(l, "Refill Magic", 22);
                break;
            case 9:
                l.addView(makeSettingsHeader("Sound"));
                l.addView(makeVolumeRow("MIDI music", 0));
                l.addView(makeVolumeRow("SFX", 1));
                l.addView(makeVolumeRow("Music files", 2));
                l.addView(makeSettingsRow("Pan", this::pickPan));
                l.addView(makeSettingsNote("MIDI music is built into a quest. Music files are the songs that come beside it."));
                break;
            case 8:
                l.addView(makeSettingsHeader("Load Quest"));
                for (java.io.File q : discoverQuests()) {
                    java.io.File fq = q;
                    l.addView(makeSettingsRow(stripQstSuffix(q.getName()), () -> switchToQuest(fq)));
                }
                if (discoverQuests().isEmpty())
                    l.addView(makeSettingsRow("No quests on this device yet", () -> {}));
                break;
            case 10:
                l.addView(makeSettingsHeader("Controls"));
                l.addView(makeSettingsNote("Two places to set buttons up, both with the same three profiles."));
                l.addView(makeSettingsRow("Gamepad", () -> showEnginePage(14), -1, true));
                l.addView(makeSettingsRow("On-screen pad", () -> showEnginePage(16), -1, true));
                break;
            case 14: {
                l.addView(makeSettingsHeader("Gamepad"));
                int active = ctrlActiveProfile();
                for (int i = 0; i < CTRL_PROFILE_COUNT; i++) {
                    final int p = i;
                    String name = ctrlProfileName(i);
                    if (i == active) name = "* " + name;
                    l.addView(makeSettingsRow(name, () -> {
                        ctrlPrefs().edit().putInt("ctrl-active", p).apply();
                        refreshEnginePage(14);
                    }));
                }
                l.addView(makeSettingsRow("Buttons", () -> showEnginePage(15), -1, true));
                l.addView(ctrlRightStickRow());
                break;
            }
            case 15: {
                int active = ctrlActiveProfile();
                l.addView(makeSettingsHeader("Gamepad: " + ctrlProfileName(active)));
                for (int i = 0; i < CTRL_PAD_BUTTONS.length; i++) {
                    l.addView(ctrlBindRow(active, CTRL_PAD_BUTTONS[i], CTRL_PAD_LABELS[i]));
                }
                l.addView(makeSettingsNote("Tapping a button picks the game action it sends. D-pad and left stick move; the right stick is the engine's second stick."));
                break;
            }
            case 16: {
                l.addView(makeSettingsHeader("On-screen pad"));
                int active = padActiveProfile();
                for (int i = 0; i < CTRL_PROFILE_COUNT; i++) {
                    final int p = i;
                    String name = padProfileName(i);
                    if (i == active) name = "* " + name;
                    l.addView(makeSettingsRow(name, () -> {
                        ctrlPrefs().edit().putInt("pad-active", p).apply();
                        addTouchControls();
                        refreshEnginePage(16);
                    }));
                }
                l.addView(makeSettingsHeader("Buttons"));
                for (int i = 0; i < PAD_LABELS.length; i++) {
                    l.addView(padBindRow(active, i, PAD_LABELS[i]));
                }
                l.addView(makeSettingsNote("What each touch button sends. The stick and d-pad always move."));
                break;
            }
            case 11:
                l.addView(makeSettingsHeader("Configs"));
                String[] cfgNames = readConfigNames();
                int act = activeSlot();
                for (int i = 0; i < NUM_CONFIG_SLOTS; i++) {
                    final int slot = i;
                    boolean isAct = (i == act);
                    String lbl = (isAct ? "* " : "") + cfgNames[slot]
                               + (isAct ? "" : (slotHasContent(slot) ? "" : "  (empty)"));
                    l.addView(makeSettingsRow(lbl, () -> configAction(slot), -1, true));
                }
                break;
        }
        android.widget.ScrollView s = new android.widget.ScrollView(this);
        s.setFocusable(false);
        s.setVisibility(View.GONE);
        s.setBackground(panelBackground());
        s.setPadding(dp(6), dp(6), dp(6), dp(6));
        s.setElevation(0f);
        s.setVerticalScrollBarEnabled(false);
        s.setHorizontalScrollBarEnabled(false);
        s.addView(l);
        View old = (n < enginePages.size()) ? enginePages.get(n) : null;
        while (enginePages.size() <= n) enginePages.add(null);
        enginePages.set(n, s);
        if (menuOverlay != null) {
            // Drop any stale copy of this page first: rebuilds (config saves /
            // renames call refreshConfigs, which clears the entry and re-shows)
            // would otherwise stack duplicate menu views on top of each other.
            if (old != null && old.getParent() == menuOverlay) menuOverlay.removeView(old);
            int width = Math.min(dp(330), getResources().getDisplayMetrics().widthPixels - dp(24));
            s.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(width, Math.min(s.getMeasuredHeight(), panelHeightPx()), Gravity.CENTER);
            menuOverlay.addView(s, p);
        }
        return s;
    }

    /** One Control Schemes key-binding row: label + currently bound key
     *  name on the right; tapping it opens the key picker. */
    private View remapRow(final int btn, final String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(false);
        row.setClickable(true);
        row.setPadding(dp(20), 0, dp(12), 0);
        row.setMinimumHeight(dp(54));
        TextView title = new TextView(this);
        title.setText(label);
        Theme8.text(title, 11, Theme8.CREAM);
        title.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(title, new LinearLayout.LayoutParams(0, dp(54), 1f));
        TextView sub = new TextView(this);
        String kn = nativeGetGameKeyName(btn);
        sub.setText(kn == null ? "-" : kn);
        Theme8.text(sub, 9, Theme8.GOLD);
        sub.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(sub, new LinearLayout.LayoutParams(dp(120), dp(54)));
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        row.setOnTouchListener((view, event) -> {
            int a = event.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) view.setBackground(touchHighlight(true));
            if (a == MotionEvent.ACTION_UP) {
                view.setBackground(touchHighlight(false));
                pickGameKey(btn, label);
            }
            if (a == MotionEvent.ACTION_CANCEL) view.setBackground(touchHighlight(false));
            return true;
        });
        row.setOnClickListener(v -> pickGameKey(btn, label));
        return row;
    }

    /** Centered single-choice picker of curated keys for one bind; on pick,
     *  writes the binding natively and rebuilds the Control Schemes page. */
    private void pickGameKey(final int btn, final String label) {
        String[] names = { "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K",
                "L", "M", "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X",
                "Y", "Z", "Up", "Down", "Left", "Right", "Space", "Enter", "Shift" };
        // Alphabetical keycodes (1..26) then allegro's arrows/space/enter/lshift.
        final int[] codes = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
                16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 84, 85, 82, 83, 75, 67, 115 };
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle(label)
            .setItems(names, (d, w) -> { nativeBindGameKey(btn, codes[w]); refreshEnginePage(10); })
            .setNegativeButton("Cancel", null));
    }

    private View ctrlBindRow(final int profile, final int keyCode, final String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(false);
        row.setClickable(true);
        row.setPadding(dp(20), 0, dp(12), 0);
        row.setMinimumHeight(dp(54));
        TextView title = new TextView(this);
        title.setText(label);
        Theme8.text(title, 11, Theme8.CREAM);
        title.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(title, new LinearLayout.LayoutParams(0, dp(54), 1f));
        TextView sub = new TextView(this);
        sub.setText(ctrlActionName(ctrlBinding(profile, keyCode)));
        Theme8.text(sub, 9, Theme8.GOLD);
        sub.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(sub, new LinearLayout.LayoutParams(dp(140), dp(54)));
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        row.setOnTouchListener((view, event) -> {
            int a = event.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) view.setBackground(touchHighlight(true));
            if (a == MotionEvent.ACTION_UP) {
                view.setBackground(touchHighlight(false));
                ctrlPickAction(profile, keyCode, label);
            }
            if (a == MotionEvent.ACTION_CANCEL) view.setBackground(touchHighlight(false));
            return true;
        });
        row.setOnClickListener(v -> ctrlPickAction(profile, keyCode, label));
        return row;
    }

    private void ctrlPickAction(final int profile, final int keyCode, String label) {
        String[] choices = new String[CTRL_ACTION_NAMES.length + 1];
        System.arraycopy(CTRL_ACTION_NAMES, 0, choices, 0, CTRL_ACTION_NAMES.length);
        choices[CTRL_ACTION_NAMES.length] = "None";
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle(label + " sends")
            .setItems(choices, (d, w) -> {
                ctrlBind(profile, keyCode, w < CTRL_ACTIONS.length ? CTRL_ACTIONS[w] : -1);
                refreshEnginePage(15);
            })
            .setNegativeButton("Cancel", null));
    }

    private View padBindRow(final int profile, final int slot, final String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(false);
        row.setClickable(true);
        row.setPadding(dp(20), 0, dp(12), 0);
        row.setMinimumHeight(dp(54));
        TextView title = new TextView(this);
        title.setText(label);
        Theme8.text(title, 11, Theme8.CREAM);
        title.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(title, new LinearLayout.LayoutParams(0, dp(54), 1f));
        TextView sub = new TextView(this);
        sub.setText(ctrlActionName(padBinding(profile, slot)));
        Theme8.text(sub, 9, Theme8.GOLD);
        sub.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(sub, new LinearLayout.LayoutParams(dp(140), dp(54)));
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        row.setOnTouchListener((view, event) -> {
            int a = event.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) view.setBackground(touchHighlight(true));
            if (a == MotionEvent.ACTION_UP) {
                view.setBackground(touchHighlight(false));
                padPickAction(profile, slot, label);
            }
            if (a == MotionEvent.ACTION_CANCEL) view.setBackground(touchHighlight(false));
            return true;
        });
        row.setOnClickListener(v -> padPickAction(profile, slot, label));
        return row;
    }

    private void padPickAction(final int profile, final int slot, String label) {
        String[] choices = new String[CTRL_ACTION_NAMES.length + 1];
        System.arraycopy(CTRL_ACTION_NAMES, 0, choices, 0, CTRL_ACTION_NAMES.length);
        choices[CTRL_ACTION_NAMES.length] = "None";
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle(label + " sends")
            .setItems(choices, (d, w) -> {
                padBind(profile, slot, w < CTRL_ACTIONS.length ? CTRL_ACTIONS[w] : -1);
                addTouchControls();
                refreshEnginePage(16);
            })
            .setNegativeButton("Cancel", null));
    }

    private View ctrlRightStickRow() {
        final boolean on = ctrlPrefs().getBoolean("ctrl-rs", true);
        return makeSettingsRow("Right stick: " + (on ? "ON" : "OFF"), () -> {
            ctrlPrefs().edit().putBoolean("ctrl-rs", !on).apply();
            refreshEnginePage(14);
        });
    }

    /** Runs an engine menu action on the game thread, then closes the menu. */
    private void engineAction(int id) {
        nativeMenuAction(id);
        dismissCogMenu();
    }

    /** Pad visibility before the cog modal opened, restored on close. */
    private boolean padWasVisible = true;
    /** True while the modal shows, so a paired F3 unfreezes on close. */
    private boolean cogMenuOpen = false;

    // Shoulder-row buttons and face diamond; repositioned once the native render
    // reports the real game bottom, so they sit on the black below the game.
    private TextView lBtn, rBtn, l2Btn, r2Btn;
    private FrameLayout facePad;
    private boolean padPortrait;
    private int padTopInset;

    // Gamepad navigation inside the cog menu + Select+Start chord to toggle it.
    private int currentPage = 0;
    private final java.util.List<View> navRows = new java.util.ArrayList<>();
    private int navIndex = -1;
    private final Map<View, android.graphics.drawable.Drawable> navBg = new HashMap<>();
    private boolean stickNavUp = false, stickNavDown = false;
    private boolean chordSelHeld = false, chordStartHeld = false;
    private boolean chordArmed = false, chordFired = false;
    private int chordPending = 0;
    private Runnable chordRunnable;

    private void rebuildNavRows(View page) {
        for (Map.Entry<View, android.graphics.drawable.Drawable> e : navBg.entrySet()) {
            e.getKey().setBackground(e.getValue());
        }
        navRows.clear();
        navBg.clear();
        navIndex = -1;
        if (page instanceof android.widget.ScrollView) {
            View child = ((android.widget.ScrollView) page).getChildAt(0);
            if (child instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) child;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View row = group.getChildAt(i);
                    if (row.isClickable()) navRows.add(row);
                }
            }
        }
    }

    private void navSelect(int idx) {
        if (navRows.isEmpty()) return;
        int clamped = Math.max(0, Math.min(navRows.size() - 1, idx));
        for (int i = 0; i < navRows.size(); i++) {
            View row = navRows.get(i);
            if (i == clamped) {
                if (!navBg.containsKey(row)) navBg.put(row, row.getBackground());
                row.setBackground(touchHighlight(true));
            } else if (navBg.containsKey(row)) {
                row.setBackground(navBg.remove(row));
            }
        }
        navIndex = clamped;
        View sel = navRows.get(clamped);
        sel.requestRectangleOnScreen(new android.graphics.Rect(0, 0, sel.getWidth(), sel.getHeight()), true);
    }

    private void navMove(int delta) {
        if (navRows.isEmpty()) return;
        navSelect(navIndex < 0 ? 0 : navIndex + delta);
    }

    private void navActivate() {
        if (navIndex < 0 || navIndex >= navRows.size()) return;
        navRows.get(navIndex).performClick();
    }

    private void menuBack() {
        if (!cogMenuOpen) return;
        if (currentPage == 0) dismissCogMenu();
        else showEnginePage(backPage(currentPage));
    }

    private void toggleCogMenu() {
        if (cogMenuOpen) dismissCogMenu();
        else openCogMenu();
    }

    private void chordKey(final int code, boolean down) {
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT) chordSelHeld = down;
        else chordStartHeld = down;
        if (down) {
            if (chordSelHeld && chordStartHeld) {
                cancelChordTimer();
                if (chordFired) {
                    ctrlApply(chordPending, false);
                    chordFired = false;
                }
                chordPending = 0;
                chordArmed = true;
                toggleCogMenu();
                return;
            }
            chordPending = code;
            chordFired = false;
            chordArmed = false;
            chordRunnable = () -> {
                if (chordPending != code || chordArmed) return;
                chordFired = true;
                ctrlApply(code, true);
            };
            mainHandler.postDelayed(chordRunnable, HOLD_MS);
            return;
        }
        cancelChordTimer();
        if (chordArmed) {
            chordArmed = false;
            chordPending = 0;
        } else if (chordPending == code) {
            chordPending = 0;
            if (chordFired) {
                chordFired = false;
                ctrlApply(code, false);
            } else {
                ctrlApply(code, true);
                mainHandler.postDelayed(() -> ctrlApply(code, false), TAP_RELEASE_MS);
            }
        }
    }

    private void cancelChordTimer() {
        if (chordRunnable != null) mainHandler.removeCallbacks(chordRunnable);
        chordRunnable = null;
    }

    /** Opens the cog as a centered, dimmed modal: pad hidden, game paused. */
    private void openCogMenu() {
        if (cogMenuOpen) return;
        cogMenuOpen = true;
        // The pad stays visible underneath the menu (user preference); only pause.
        renderToggles();
        for (View page : enginePages) if (page != null) page.scrollTo(0, 0);   // pages are kept; start at the top
        showEnginePage(0);
        nativeSetPaused(true);   // deterministic pause (not an F3 toggle)
    }

    /** Closes the modal: unfreezes the game (pad visibility is untouched). */
    private void dismissCogMenu() {
        hideEnginePages();
        for (Map.Entry<View, android.graphics.drawable.Drawable> e : navBg.entrySet()) {
            e.getKey().setBackground(e.getValue());
        }
        navRows.clear();
        navBg.clear();
        navIndex = -1;
        if (cogMenuOpen) {
            cogMenuOpen = false;
            nativeSetPaused(false);   // deterministic resume
        }
    }

    /** The cog opens straight into the native engine menu as a full modal. */
    private void toggleCog() {
        if (anyEnginePageVisible()) dismissCogMenu();
        else openCogMenu();
    }

    /** Centered confirm/cancel box; runs the engine action only if confirmed. */
    private void confirmAction(String title, String msg, int id) {
        Theme8.show(new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Yes", (d, w) -> engineAction(id)));
    }

    private void confirmRow(LinearLayout l, String label, String title, String msg, int id) {
        l.addView(makeSettingsRow(label, () -> confirmAction(title, msg, id)));
    }

    /** The .qst/quest files on this device, matching what the library shows. */
    private java.util.List<java.io.File> discoverQuests() {
        java.util.List<java.io.File> out = new java.util.ArrayList<>();
        java.util.Set<String> bundled = bundledQuestEntries();
        java.io.File questsDir = new java.io.File(getFilesDir(), "quests");
        java.io.File[] children = questsDir.isDirectory() ? questsDir.listFiles() : null;
        if (children != null) {
            for (java.io.File child : children) {
                if (bundled.contains(child.getName())) continue;
                if (child.isFile() && child.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".qst")) {
                    out.add(child);
                } else if (child.isDirectory()) {
                    java.io.File q = findFirstQst(child);
                    if (q != null) out.add(q);
                }
            }
        }
        java.util.Collections.sort(out, java.util.Comparator.comparing(java.io.File::getName, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    private java.io.File findFirstQst(java.io.File dir) {
        java.io.File[] files = dir.listFiles();
        if (files == null) return null;
        for (java.io.File f : files)
            if (f.isFile() && f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".qst")) return f;
        return null;
    }

    /** Top-level entries shipped inside the APK's resources/quests folder. */
    private java.util.Set<String> bundledQuestEntries() {
        java.util.Set<String> names = new java.util.HashSet<>();
        try {
            String[] children = getAssets().list("quests");
            if (children != null) java.util.Collections.addAll(names, children);
        } catch (Exception ignore) { /* same as an install that lost them */ }
        return names;
    }

    private static String stripQstSuffix(String name) {
        return name.replaceFirst("(?i)\\.qst$", "");
    }

    /** Pins the chosen quest for the next boot, then shuts the game down cleanly;
     *  the library (separate process) sees a marker FILE for the auto-relaunch —
     *  SharedPreferences are cached per-process and would not cross the boundary. */
    private void switchToQuest(java.io.File questFile) {
        try {
            java.io.File marker = new java.io.File(getFilesDir(), "selected-quest.txt");
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(marker)) {
                output.write(questFile.getAbsolutePath().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                output.write('\n');
            }
            new java.io.File(getFilesDir(), "pending-quest.txt").createNewFile();
            dismissCogMenu();
            returnToLibrary();
        } catch (Exception e) {
            Theme8.toast(this, "Could not load quest: " + e.getMessage(), true);
        }
    }

    /** Rebuilds an engine-menu page (so values refresh) and shows it. */
    private void refreshEnginePage(int n) {
        // Remember where the page was scrolled so a toggle rebuild doesn't yank the
        // user back to the top of a long settings list.
        android.widget.ScrollView cur = (n < enginePages.size() && enginePages.get(n) instanceof android.widget.ScrollView)
                ? (android.widget.ScrollView) enginePages.get(n) : null;
        final int scrollY = (cur != null) ? cur.getScrollY() : -1;
        hideEnginePages();
        if (enginePages.size() > n) {
            if (cur != null && cur.getParent() == menuOverlay) menuOverlay.removeView(cur);
            enginePages.set(n, null);
        }
        showEnginePage(n);
        android.widget.ScrollView next = (n < enginePages.size() && enginePages.get(n) instanceof android.widget.ScrollView)
                ? (android.widget.ScrollView) enginePages.get(n) : null;
        if (next != null && scrollY > 0) next.post(() -> next.scrollTo(0, scrollY));
    }

    private void rebuildControls() {
        releaseStick();
        nativeSetGameMouse(0, 0, false);
        if (controlsOverlay != null) {
            ViewGroup parent = (ViewGroup) controlsOverlay.getParent();
            if (parent != null) parent.removeView(controlsOverlay);
            controlsOverlay = null;
        }
        addTouchControls();
    }

    /** Left/top/right/bottom screen insets in px (cutout + status/gesture bars). */
    private int[] safeInsets() {
        int[] o = {0, 0, 0, 0};
        View decor = getWindow().getDecorView();
        WindowInsets ins = decor.getRootWindowInsets();
        if (ins == null) return o;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            Insets bar = ins.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            o[0] = bar.left; o[1] = bar.top; o[2] = bar.right; o[3] = bar.bottom;
            return o;
        }
        if (ins.getDisplayCutout() != null) {
            DisplayCutout cut = ins.getDisplayCutout();
            o[0] = cut.getSafeInsetLeft(); o[1] = cut.getSafeInsetTop();
            o[2] = cut.getSafeInsetRight(); o[3] = cut.getSafeInsetBottom();
        }
        o[0] = Math.max(o[0], ins.getSystemWindowInsetLeft());
        o[1] = Math.max(o[1], ins.getSystemWindowInsetTop());
        o[2] = Math.max(o[2], ins.getSystemWindowInsetRight());
        o[3] = Math.max(o[3], ins.getSystemWindowInsetBottom());
        return o;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onResume() {
        super.onResume();
        enterFullscreen();
        coverTimer.removeCallbacks(coverTick);
        coverTimer.postDelayed(coverTick, 8000);
    }

    private final Handler coverTimer = new Handler(Looper.getMainLooper());
    private final Runnable coverTick = new Runnable() {
        @Override public void run() {
            saveCover();
            coverTimer.postDelayed(this, 15000);
        }
    };

    private void saveCover() {
        String key = questKey();
        if (menuOpen() || returningToLibrary || "default".equals(key)) return;
        CoverSaver.save(getWindow().getDecorView(), new java.io.File(new java.io.File(getFilesDir(), "covers"), key + ".png"));
    }

    /** Hides the status + gesture bars so the game area is the whole screen. */
    private void enterFullscreen() {
        View dec = getWindow().getDecorView();
        dec.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** Out of sight the game stops completely: no progress, no sound, no battery use. */
    @Override
    public void onStop() {
        if (!returningToLibrary && !isFinishing()) nativeSetBackground(true);
        super.onStop();
    }

    @Override
    public void onStart() {
        super.onStart();
        nativeSetBackground(false);
    }

    @Override
    public void onDestroy() {
        nativeSetBackground(false);          // the engine has to run to shut down
        super.onDestroy();
    }

    @Override
    public void onPause() {
        coverTimer.removeCallbacks(coverTick);
        releaseStick();
        // A dialog spins on gui_mouse_b(); a button left down would hang it.
        nativeSetGameMouse(0, 0, false);
        for (View view : new java.util.ArrayList<>(heldEngine.keySet())) releaseEngineControl(view);
        
        // Release menu key if held
        if (menuHeld) {
            menuHeld = false;
            sendKey(KeyEvent.KEYCODE_ESCAPE, KeyEvent.ACTION_UP);
        }
        
        super.onPause();
    }
}