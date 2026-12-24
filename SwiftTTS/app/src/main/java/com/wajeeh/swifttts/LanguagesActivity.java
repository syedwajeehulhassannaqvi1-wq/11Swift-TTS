package com.wajeeh.swifttts;

import android.app.Activity;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

/** "Choose languages" window: a checkbox per language. Only ticked languages are shown in the Voices tab. Back closes it. */
public class LanguagesActivity extends Activity {

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Languages");
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);

        for (final Lang l : Lang.EVERY) {
            CheckBox cb = new CheckBox(this);
            cb.setText(l.name);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            cb.setChecked(Prefs.langShown(this, l));
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                    Prefs.setLangShown(LanguagesActivity.this, l, on);
                    if (on && Prefs.engine(LanguagesActivity.this, l).isEmpty()) {
                        Toast.makeText(LanguagesActivity.this,
                                l.name + " is now shown in Voices. Choose its engine there to start using it.",
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
            root.addView(cb);
        }
        setContentView(sv);
    }
}
