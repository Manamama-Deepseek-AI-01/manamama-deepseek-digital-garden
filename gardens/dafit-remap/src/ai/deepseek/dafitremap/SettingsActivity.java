package ai.deepseek.dafitremap;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The module's settings screen.
 *
 * Runs in the module's own process; the hooks run inside Da Fit's. The two do
 * NOT talk through XSharedPreferences — that needs a world-readable file in a
 * directory another app cannot traverse, so it silently returns defaults here.
 * Instead the values are written to this app's ordinary preference file, and
 * "dafitd" (root, started at boot) reads that file and serves it to the hook
 * over a loopback socket.
 *
 * Layout is built in code on purpose: no resources, so the APK stays javac +
 * dx + aapt2.
 */
public class SettingsActivity extends Activity {

    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(Remap.PREFS, Context.MODE_PRIVATE);

        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        LinearLayout root = column();

        root.addView(title("Da Fit Watch Remap"));
        root.addView(body("Reinterprets the buttons on the watch's \"Player\" screen, "
                + "inside the Da Fit app.\n\nThe watch is not a keyboard: it has no HID "
                + "interface at all. Every press is a Bluetooth packet that Da Fit turns "
                + "into an Android API call, so that call is what gets rewritten here."));

        // ---- arrows -------------------------------------------------------
        root.addView(heading("Arrows  (\u23EE and \u23ED)"));
        root.addView(body("Da Fit sends these as ordinary media keys — "
                + "\"previous track\" and \"next track\". What that is worth depends "
                + "entirely on the app in front of you:"));

        RadioGroup arrows = new RadioGroup(this);
        arrows.setOrientation(RadioGroup.VERTICAL);

        RadioButton page = new RadioButton(this);
        page.setId(1);
        page.setText("Page keys  (Page Up / Page Down)");
        RadioButton media = new RadioButton(this);
        media.setId(2);
        media.setText("Leave alone  (media previous / next)");

        arrows.addView(page);
        arrows.addView(media);
        root.addView(arrows);

        root.addView(hint("Page keys \u2014 good for anything that scrolls: browsers "
                + "(Kiwi), readers, documents. A page key means \"one screenful\"; "
                + "mpv will answer \"Chapter: (unavailable)\" on files without chapters.\n\n"
                + "Leave alone \u2014 good for players and readers with their own idea of "
                + "next: mpv's playlist, VLC, and com.hyperionics.avar, where next/previous "
                + "moves to the next sentence being read aloud."));

        boolean isPage = "page".equals(prefs.getString(Remap.KEY_ARROW_MODE, "page"));
        page.setChecked(isPage);
        media.setChecked(!isPage);
        arrows.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                prefs.edit().putString(Remap.KEY_ARROW_MODE,
                        id == 1 ? "page" : "media").apply();
                toastRestart();
            }
        });

        // ---- volume -------------------------------------------------------
        root.addView(heading("Volume dots  ( \u25CF \u25CF )"));
        root.addView(body("Always remapped, and not optional — the app calls "
                + "setStreamVolume(), which this ROM refuses while audio is playing "
                + "(\"do not setStreamVolume in playing\", baked into framework.jar). "
                + "The module answers with adjustStreamVolume() instead, walking around "
                + "the guard. Without it the dots do nothing at all."));

        // ---- extra buttons ------------------------------------------------
        root.addView(heading("Extra buttons"));
        root.addView(body("Da Fit's SDK exposes more than the Player screen. These were "
                + "found by reading its own listener interfaces, and only the ones that "
                + "are genuine button events are offered:"));

        root.addView(boolBox(Remap.KEY_CAMERA_ON, false,
                "Shutter button  \u2192  a key of your choice", null));
        root.addView(hint("The watch's camera button. In the SDK this is "
                + "CRPCameraOperationListener.onTakePhoto(), implemented in the app by an "
                + "obfuscated class that changes name with every Da Fit update (Du in "
                + "2.9.26). The module does not hardcode it: it follows the app's own "
                + "setCameraOperationListener() call and hooks whatever class arrives."));
        root.addView(keyRow(Remap.KEY_CAMERA_KEY, 27, "Key code (27 = CAMERA)"));
        root.addView(boolBox(Remap.KEY_CAMERA_REPLACE, true,
                "Replace Da Fit's own camera", null));
        root.addView(hint("Tick to swallow Da Fit's action so only your key is sent. "
                + "Untick to do both: Da Fit opens its camera and your key fires as well."));

        root.addView(boolBox(Remap.KEY_RING_ON, false,
                "Find-phone button  \u2192  a key of your choice", null));
        root.addView(hint("The watch's \"find my phone\" button — "
                + "CRPFindPhoneListener.onFindPhone(), found the same way. "
                + "Leave the key at 0 to send nothing."));
        root.addView(keyRow(Remap.KEY_RING_KEY, 0, "Key code (0 = send nothing)"));
        root.addView(boolBox(Remap.KEY_RING_REPLACE, false,
                "Replace the phone ringing", null));
        root.addView(hint("Off by default: the phone still rings and your key is extra."));

        root.addView(boolBox(Remap.KEY_LOG_OPS, false,
                "Log unknown operations to logcat", null));
        root.addView(hint("Da Fit also has a generic callback, "
                + "CRPPhoneOperationListener.onOperationChange(int). "
                + "Nobody knows what its numbers mean yet. Tick this and every value the "
                + "watch sends is written to logcat as \"DaFitRemap: onOperationChange(n)\" "
                + "— the way to find out whether a button press reaches the app at all."));

        // ---- notifications chosen by hand ---------------------------------
        root.addView(heading("Notifications forwarded by hand"));
        root.addView(body("Da Fit's own notification list is fixed, plus one "
                + "all-or-nothing \"Others\" switch — so an app it does not know cannot be "
                + "selected. The module works around that: it hands the \"Others\" code "
                + "straight to the packages ticked here, WITHOUT turning Others on, so "
                + "nothing else leaks through."));
        root.addView(boolBox(Remap.KEY_NOTIFY_TERMUX, true,
                "Termux:API  (com.termux.api)", null));
        root.addView(hint("How you push text from Termux to the watch with "
                + "termux-notification. One vibration per message, like SMS."));
        root.addView(boolBox(Remap.KEY_NOTIFY_FAIREMAIL, true,
                "FairEmail  (eu.faircode.email)", null));
        root.addView(hint("FairEmail posts an aggregate notification, so the watch tends to "
                + "show \"N new messages\" rather than each subject — usually better left "
                + "off; SMS is a cleaner text channel."));

        // ---- what is NOT offered, and why ---------------------------------
        root.addView(heading("Not offered, and why"));
        root.addView(body("\u2022 CRPCustomKeyChangeListener \u2014 the name suggests a "
                + "button, but it is configuration: onSupportFeatureList / onSupportGameList / "
                + "onSupportTrainingList report which shortcut functions the watch can be "
                + "assigned, and onSendResult reports whether that config was accepted. "
                + "There is no press event in it.\n\n"
                + "\u2022 CRPMusicChangeListener \u2014 music file transfer progress "
                + "(onMusicName, onAvailableSize), not playback buttons.\n\n"
                + "\u2022 The accelerometer \u2014 the whole 424-method SDK has exactly one "
                + "accelerometer entry, sendGsensorCalibration(), which is fire-and-forget. "
                + "The watch cannot report motion."));

        root.addView(heading("If something stops working"));
        root.addView(body("Updates to Da Fit rename the obfuscated classes behind the extra "
                + "buttons. That no longer breaks them: the module hooks the SDK's own "
                + "setCameraOperationListener / setFindPhoneListener calls and attaches to "
                + "whatever class the app passes in, so a rename is followed automatically. "
                + "If a hook does go quiet, logcat says \"hooked …\" or \"… has no … "
                + "(renamed again?)\". The arrows and volume are on stable Android APIs and "
                + "are unaffected either way."));

        Button save = new Button(this);
        save.setText("Save settings");
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // commit() rather than apply(): report failure out loud instead of
                // letting a rejected write look like success.
                boolean ok = prefs.edit().commit();
                Toast.makeText(SettingsActivity.this,
                        ok ? "Saved to " + getPackageName() + "/shared_prefs/"
                                + Remap.PREFS + ".xml"
                           : "SAVE FAILED — the prefs file is not writable",
                        Toast.LENGTH_LONG).show();
            }
        });
        root.addView(save);

        Button reload = new Button(this);
        reload.setText("How to apply changes");
        reload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Toast.makeText(SettingsActivity.this,
                        "Force-stop Da Fit, then reopen it.\n\n"
                                + "Termux:  sudo /system/bin/am force-stop " + Remap.TARGET,
                        Toast.LENGTH_LONG).show();
            }
        });
        root.addView(reload);

        ScrollView sv = new ScrollView(this);
        sv.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);
    }

    // ------------------------------------------------------------- widgets

    private LinearLayout column() {
        int pad = (int) (18 * getResources().getDisplayMetrics().density);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(pad, pad, pad, pad);
        return l;
    }

    private TextView title(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(24);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView heading(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        int pad = (int) (10 * getResources().getDisplayMetrics().density);
        t.setPadding(0, pad * 2, 0, pad);
        return t;
    }

    private TextView body(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14);
        return t;
    }

    private TextView hint(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(12);
        int pad = (int) (6 * getResources().getDisplayMetrics().density);
        t.setPadding(pad * 2, 0, 0, pad);
        t.setAlpha(0.75f);
        return t;
    }

    /**
     * A labelled integer field bound to a preference key.
     *
     * Saved on every keystroke: the first version saved on focus loss only, so
     * typing a value and leaving the app discarded it.
     */
    private LinearLayout keyRow(final String key, final int def, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int pad = (int) (6 * getResources().getDisplayMetrics().density);

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(13);
        l.setPadding(pad * 2, pad, pad, pad);
        row.addView(l);

        final EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(String.valueOf(prefs.getInt(key, def)));
        e.setWidth((int) (90 * getResources().getDisplayMetrics().density));
        e.addTextChangedListener(new TextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                try {
                    prefs.edit().putInt(key, Integer.parseInt(s.toString().trim())).apply();
                } catch (Exception ignored) {
                    // half-typed or empty: keep the last good value
                }
            }

            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }
        });
        row.addView(e);
        return row;
    }

    /** A checkbox bound to a boolean preference. */
    private CheckBox boolBox(final String key, boolean def, String label,
                             String explanation) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setChecked(prefs.getBoolean(key, def));
        cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                prefs.edit().putBoolean(key, on).apply();
                toastRestart();
            }
        });
        return cb;
    }

    private void toastRestart() {
        Toast.makeText(this, "Saved — force-stop Da Fit to apply",
                Toast.LENGTH_SHORT).show();
    }
}
