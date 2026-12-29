package com.wajeeh.swifttts;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/**
 * "Sound" screen: for each kind of item (Read more, link, phone number, edit box, attach, emoji)
 * a checkbox and a combo box with 60 very short bells. The bells are made by code, nothing is stored.
 */
public class SoundActivity extends Activity {

    private LinearLayout root;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Sound");
        ScrollView sv = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);
        setContentView(sv);

        android.widget.Button back = new android.widget.Button(this);
        back.setText("Back");
        back.setAllCaps(false);
        back.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) { finish(); }
        });
        root.addView(back);
        heading("Sound");
        body("A very short bell (20 to 30 milliseconds) is played just before the screen reader reads "
                + "a Read more button, a link, a phone number, an edit box, an Attach button, an emoji, a check box or a combo box. "
                + "Tick the box of the kind you want; its bell combo box and Play button then appear, and you choose the bell there. "
                + "Every kind can have a different bell. When you choose a bell you hear it once. "
                + "The 10 bells are made by the app itself; no audio file is used. "
                + "A kind is found from the words and symbols that the screen reader sends to Swift TTS.");

        for (int k = 0; k < SoundDetector.COUNT; k++) addKind(k);
        addDialPad();
    }

    private TextView heading(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(18), 0, dp(4));
        if (Build.VERSION.SDK_INT >= 28) tv.setAccessibilityHeading(true);
        root.addView(tv);
        return tv;
    }

    private TextView body(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setPadding(0, dp(4), 0, dp(4));
        root.addView(tv);
        return tv;
    }

    /** Check box: the tone of a dial pad key when the screen reader focus is on it. Off by default. */
    private void addDialPad() {
        heading("Dial Pad sounds");
        body("When the focus moves to a key 0 to 9, star or pound, its own tone is played and then the key is read. "
                + "No accessibility permission is needed. Swift TTS must be the voice of your screen reader. "
                + "A single digit read anywhere else also plays its tone. Nothing is played on the lock screen.");
        final CheckBox box = new CheckBox(this);
        box.setText("Play Dial Pad sounds");
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.dialPadOn(this));
        root.addView(box);
        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setDialPadOn(SoundActivity.this, on);
                Toast.makeText(SoundActivity.this, on ? "Dial Pad sounds are on." : "Dial Pad sounds are off.",
                        Toast.LENGTH_SHORT).show();
            }
        });
        final CheckBox longBox = new CheckBox(this);
        longBox.setText("Play sounds for 10 or more digits");
        longBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        longBox.setChecked(Prefs.dialPadLongOn(this));
        root.addView(longBox);
        body("Every phone number of 10 to 15 digits plays a tone for each digit, wherever it is: alone, in a chat, "
                + "in the call log, inside a sentence, or on the lock screen. Dates, times and money amounts play no tone. "
                + "You can tick one of the two boxes or both.");
        longBox.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setDialPadLongOn(SoundActivity.this, on);
                Toast.makeText(SoundActivity.this, on ? "Sounds for 10 or more digits are on."
                        : "Sounds for 10 or more digits are off.", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void addKind(final int kind) {
        final String title = SoundDetector.TITLES[kind];
        heading(title);

        final CheckBox box = new CheckBox(this);
        box.setText("Play a bell for " + title);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        box.setChecked(Prefs.soundOn(this, kind));
        root.addView(box);

        // The combo box and the Play button stay hidden until the checkbox is ticked.
        final LinearLayout extra = new LinearLayout(this);
        extra.setOrientation(LinearLayout.VERTICAL);
        extra.setVisibility(box.isChecked() ? View.VISIBLE : View.GONE);
        root.addView(extra, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView label = new TextView(this);
        label.setText(title + " bell");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        label.setPadding(0, dp(8), 0, 0);
        extra.addView(label);

        final Spinner sp = new Spinner(this);
        sp.setId(View.generateViewId());
        label.setLabelFor(sp.getId());
        extra.addView(sp);

        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, SoundBank.names());
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        final int saved = Prefs.soundBell(this, kind);
        sp.setSelection(saved, false);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            int last = saved;
            @Override public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos == last) return;
                last = pos;
                Prefs.setSoundBell(SoundActivity.this, kind, pos);
                SoundPlayer.play(pos);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        sp.setEnabled(box.isChecked());

        final Button play = new Button(this);
        play.setText("Play " + title + " bell");
        play.setAllCaps(false);
        play.setEnabled(box.isChecked());
        play.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                SoundPlayer.play(Prefs.soundBell(SoundActivity.this, kind));
            }
        });
        extra.addView(play);

        box.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                Prefs.setSoundOn(SoundActivity.this, kind, on);
                sp.setEnabled(on);
                play.setEnabled(on);
                extra.setVisibility(on ? View.VISIBLE : View.GONE);
                Toast.makeText(SoundActivity.this,
                        on ? title + " bell is on." : title + " bell is off.", Toast.LENGTH_SHORT).show();
                if (on) SoundPlayer.play(Prefs.soundBell(SoundActivity.this, kind));
            }
        });
    }
}
