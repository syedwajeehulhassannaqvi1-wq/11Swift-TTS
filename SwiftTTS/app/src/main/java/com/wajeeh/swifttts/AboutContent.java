package com.wajeeh.swifttts;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The About tab: name, developer, links, and a beginner-friendly guide to every feature.
 * It is shown as the third tab (bottom right) of the main screen.
 */
final class AboutContent {

    private static final String TELEGRAM_URL = "https://t.me/csrusefulresources";
    private static final String WHATSAPP_URL = "https://wa.me/923116674054";

    private final Activity act;
    private final LinearLayout root;

    private AboutContent(Activity act, LinearLayout root) {
        this.act = act;
        this.root = root;
    }

    /** Builds the whole About page into `page`. */
    static void fill(Activity act, LinearLayout page) {
        new AboutContent(act, page).build();
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    private TextView heading(String s, int sp) {
        TextView tv = new TextView(act);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setPadding(0, dp(16), 0, dp(4));
        if (Build.VERSION.SDK_INT >= 28) tv.setAccessibilityHeading(true);
        root.addView(tv);
        return tv;
    }

    private TextView body(String s) {
        TextView tv = new TextView(act);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setPadding(0, dp(4), 0, dp(4));
        root.addView(tv);
        return tv;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(act);
        b.setText(label);
        b.setAllCaps(false);
        b.setMinHeight(dp(48));
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    private void openLink(String url, String failMessage) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            Toast.makeText(act, failMessage, Toast.LENGTH_LONG).show();
            try { root.announceForAccessibility(failMessage); } catch (Throwable ignored) { }
        }
    }

    private String versionText() {
        try {
            PackageInfo pi = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return "Version " + pi.versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    private void build() {
        heading("Swift TTS", 24);
        body("Created by Syed Wajeeh ul Hassan Naqvi");
        String v = versionText();
        if (!v.isEmpty()) body(v);

        button("Join CSR Useful Resources Telegram Channel", new View.OnClickListener() {
            @Override public void onClick(View view) {
                openLink(TELEGRAM_URL, "The Telegram link could not be opened. Install Telegram or a web browser and try again.");
            }
        });
        button("Send Feedback to Developer", new View.OnClickListener() {
            @Override public void onClick(View view) {
                openLink(WHATSAPP_URL, "WhatsApp or a web browser could not be opened. Install one of them and try again.");
            }
        });

        heading("User guide", 22);
        body("This guide explains every feature of Swift TTS step by step. It is written for a beginner who uses a screen reader.");

        heading("What Swift TTS does", 20);
        body("Swift TTS is a text-to-speech engine for TalkBack, Jieshuo and other screen readers. It does not have a voice of its own. "
                + "You choose one installed engine and voice for each language, and while the screen reader is speaking, Swift TTS "
                + "looks at the text and sends every part to the voice of its own language: English, Urdu, Arabic, Hindi, Chinese and the extra "
                + "languages you add.");

        heading("First setup", 20);
        body("1. Open the Voices tab. Press a language name, for example Urdu. Choose an engine, then a voice, then press Test.\n"
                + "2. Do the same for every language you need. A language with no engine chosen is skipped.\n"
                + "3. Open the phone Settings, then Text-to-speech output, then Preferred engine, and choose Swift TTS. "
                + "In Settings, the button Open phone text-to-speech settings in More options takes you there.\n"
                + "4. The Voices tab has Add Language at the top (tick the languages you need), then the list of your languages, and Test configured languages at the end.");

        heading("Automatic Urdu and Arabic switching", 20);
        body("Urdu and Arabic use the same letters, so Swift TTS checks every word. It uses these steps, in this order:\n"
                + "1. Word Voice Rules. A word you saved is always read by the voice you chose (with or without marks).\n"
                + "2. Urdu-only letters. A word with a letter that only Urdu has (pe, tte, che, ddal, rre, zhe, gaf, noon ghunna, bari ye) is read by the Urdu voice, "
                + "even if it has zabar, zer or pesh.\n"
                + "3. The built-in Urdu word library. About 6800 common Urdu words (dil, dukhi, tum, farman, jaan ...) are looked up without their marks, so an Urdu word "
                + "with a pronunciation mark, or with the izafat zer (farman-e-Mustafa), stays with the Urdu voice.\n"
                + "4. Diacritics. A word with two or more Arabic marks (zabar, zer, pesh, shadda, sukun, tanween), or an al- word with a mark, is read by the Arabic voice. "
                + "One single mark on a word is not enough by itself.\n"
                + "5. Special letters. A word with letters used only in Arabic is read by the Arabic voice.\n"
                + "6. Arabic words without marks. Common Arabic words are known and go to the Arabic voice. A word that both languages use "
                + "(for example salam or kitab) follows the words around it. A word with no sign at all is read by the language chosen in the Settings tab, press Urdu and Arabic.\n"
                + "This works when the check box Use Urdu and Arabic reading fix, in the Settings tab under Urdu and Arabic, is ticked. It is ticked on a new install. "
                + "Words next to each other in the same language are read together, so the voice changes only when the language really changes.");

        heading("Speech rate", 20);
        body("Open the Voices tab, press a language name and find the Speed slider. The default is 30. Move the slider to the right to speak faster "
                + "and to the left to speak slower. Every language has its own speed. The same window has Pitch and Volume sliders.");

        heading("Test configured languages", 20);
        body("In the Voices tab, press Test configured languages. Swift TTS speaks one sample sentence for each language that has an engine chosen. "
                + "The languages with their own letters (English, Urdu, Arabic, Hindi, Chinese) are spoken together in one text, so the switching is fast; "
                + "extra languages that share letters with them (for example German or French) follow one after the other. "
                + "Languages with no engine chosen are not spoken. If you hear nothing for a language, choose its engine in the Voices tab.");

        heading("Resume reading from where I stopped", 20);
        body("In the Settings tab, press Reading and tick Resume reading from where I stopped. When a long text is cut off, for example because you touched something else, "
                + "touching the same text again goes on from where it stopped. It works with explore by touch too: touch the text, move your finger to another item, "
                + "come back to the first text, and it goes on from where you left it.\n"
                + "Only texts longer than the limit are remembered. Choose the limit in Remember texts longer than: 500, 800 (the default), 1000 or 2000 characters, "
                + "or Custom, then type your own number (50 to 100000) and press Save custom limit. A shorter text is always read from the start.\n"
                + "When reading goes on, start from lets you choose how far back it begins: 1 word back, 3 words back, the start of the sentence that was being read "
                + "(the default, so a text never goes on from the middle of a sentence), one sentence before that sentence, "
                + "Characters back or Words back (you type how many; the reading then starts at the beginning of a word, never inside a word). "
                + "If you heard 95 percent or more of a text, it counts as read to the end, and the next touch starts it again.\n"
                + "The place is kept only in the phone's memory, for 5 or 10 minutes, as you choose.");

        heading("Auto start", 20);
        body("Auto start is a check box with a number from 1 to 100, in the Settings tab under Reading. It works together with Resume reading from where I stopped. "
                + "Every touch or focus on the same long text is counted, also a quick touch before the text finished, so swiping back and forth works too. "
                + "The number is the touch number at which the text is read from the beginning. The first reading is touch 1. "
                + "With 3: touch 1 reads the text, touch 2 goes on from where it stopped, touch 3 starts from the beginning, and counting starts again. "
                + "Switch Auto start off if you always want to go on from where you stopped.");

        heading("Safe Urdu and Arabic switching", 20);
        body("If your Urdu voice and your Arabic voice come from the same engine app (for example Microsoft TTS) and sometimes the wrong voice reads a word, "
                + "keep Safe Urdu and Arabic switching ticked in the Settings tab under Urdu and Arabic. The app then waits for the engine between an Urdu piece and an Arabic piece and loads the right voice again. "
                + "Other languages never wait. Turn it off for the fastest switching. If the wrong voice still reads, the engine app chooses the voice by itself; "
                + "then use two different engine apps for Urdu and Arabic, or switch off the Urdu voice in that engine app.");

        heading("Refresh voices", 20);
        body("In a language window of the Voices tab, the Refresh button starts the chosen engine again and shows its real state. "
                + "If an engine (for example Google TTS) crashed or was stopped and started again while this app was open, press Refresh and its voices appear again.");

        heading("Keeping Swift TTS alive and starting after restart", 20);
        body("Android may close apps in the background. In the Settings tab, press Keep Awake, then Permissions and keep-alive setup and allow notifications, phone state "
                + "and unrestricted battery use. Keep the button for the keep-alive notification on: Swift TTS then shows a quiet notification, starts again after the phone "
                + "restarts or after an update, and stays active. If your phone has an autostart or background setting for apps, "
                + "press Open app settings (autostart and background), then allow autostart and choose No restrictions for battery.");

        heading("Numbers, emoji and phone numbers", 20);
        body("Numbers: tick Read numbers in a chosen language, then choose the language. Every number, in any digit form, is read by that language.\n"
                + "Emoji: tick Read emoji in a chosen language, then choose the language. Every emoji is read by it.\n"
                + "Phone numbers: tick Read phone numbers with pauses (10 digits or more), then choose how many digits are read between two pauses: 1 (digit by digit), 2, 3 or 4. "
                + "Only a number with 10 digits or more is a phone number. A shorter number is read quickly, without any pause. You can also choose the language that reads phone numbers.");

        heading("Punctuation and Symbols", 20);
        body("In the Settings tab, press Symbols and Punctuation, open the combo box and choose how much is read aloud and where the voice pauses:\n"
                + "Engine decides (no processing): the text is not changed; the voice engine reads or skips symbols and pauses as it likes. This is the default.\n"
                + "None (no symbol is read): no symbol is read and there is no pause at all. Every symbol, dot, comma, question mark and line break is turned into a space, "
                + "so the text runs on without stops. A dot inside a number (3.5), the comma in 1,000 and the colon in a time (10:30) stay.\n"
                + "Some: symbols that change the meaning are said by name, for example @ # $ % & + = < >. The dot, comma, question mark and exclamation mark stay only "
                + "as pauses, and only one mark at a time: a row like !!! or ... or ?! becomes one pause, and a semicolon, colon or ellipsis becomes a short comma pause.\n"
                + "Most: also slash, star, underscore, brackets, quotes, dashes, bullets and arrows are said.\n"
                + "All: everything is said, also the dot, comma, colon, question mark and exclamation mark. No pause mark is left in the text.\n"
                + "The names are said in the language of the voice that reads the text (English, Urdu, Arabic or Hindi; other languages get the English names), "
                + "so the voice does not change for a symbol. Emoji have their own setting.\n"
                + "At every level, also Engine decides, decoration (frames, shapes, most arrows, invisible characters) is removed and a row of marks like ----- or ===== or !!!!! becomes one mark, "
                + "before the text is cut into pieces. This is why a text with many symbols is not cut into many small pieces and does not make you wait. "
                + "Stars and check marks are named at Most and All. A single symbol, read by word navigation, is still spoken (except at None).");

        heading("Pauses", 20);
        body("Long silences are cut so the reading does not stop between words. The silence at the start and the end of every piece of speech is removed, "
                + "and a pause inside a piece (at a comma, a full stop or a line break) is shortened to about 60 milliseconds at normal speed and about 40 at fast speed. "
                + "Empty lines and double spaces are made single before reading. If you want no pause at all for punctuation, use Punctuation and Symbols: None.");

        heading("Sound", 20);
        body("The Sound button in the Settings tab opens a window where you can switch on a short bell before items like Read more, links, phone numbers, "
                + "edit boxes, attachments and emoji. There are 10 bells, and they sound clearly different from each other. Choose the bell for each kind and press Play to hear it.");

        heading("Word Voice Rules", 20);
        body("Use Word Voice Rules when one word is read by the wrong voice. Open the Settings tab, press Urdu and Arabic, then Word Voice Rules.\n"
                + "Add a rule: type or paste the word in the box Enter or paste word. In Select Voice Language choose Arabic or Urdu (or another language that has an engine chosen). Press Save Rule. "
                + "The rule works at once. If you paste several words, each word gets its own rule.\n"
                + "A rule for a word without marks also catches the same word with marks. A rule for a word with marks is checked first, exactly as you wrote it.\n"
                + "Edit or delete: every saved rule is in the list with an Edit and a Delete button. Press Edit, change the word or the language, then press Save Rule.\n"
                + "Export: press Export Rules. The file swift_tts_voice_rules.json is saved in the Downloads folder, inside the folder SwiftTTS.\n"
                + "Share: press Share Rules File and choose WhatsApp, Telegram or any other app to send the file to a friend.\n"
                + "Open with: when a friend sends you a rules file on WhatsApp or Telegram, touch the file and choose Swift TTS in Open with (or use Share and choose Swift TTS). "
                + "The rules are imported at once.\n"
                + "Import: press Import Rules and choose a rules file from any folder, for example Downloads, WhatsApp or Telegram. "
                + "The rules are added to your own rules; nothing you saved is deleted. Your rules and the rules you received are together in the list. If a word is in both, it follows the file you received. "
                + "A file that is not a Swift TTS rules file is refused and nothing changes.");

        heading("Dial Pad sounds", 20);
        body("In the Settings tab press Sound and tick Play Dial Pad sounds (off by default). When the focus moves to a key of a dial pad, "
                + "its own tone is played and then the key is read. No accessibility permission is needed. A single digit read anywhere "
                + "else also plays its tone. Single keys play nothing on the lock screen. Swift TTS must be the voice of your screen reader.\n"
                + "Play sounds for 10 or more digits (off by default): every phone number, wherever it is (also on the lock screen), "
                + "plays a tone for each digit. Dates, times, money amounts and single digits play nothing from this option.");

        heading("Backup and Restore", 20);
        body("In the Settings tab, press Backup and Restore, then Backup Settings to save all settings and Word Voice Rules in Internal storage, "
                + "Download, TTS Backup. The app remembers the file. Only one backup file is kept: the next backup replaces it, after a warning.\n"
                + "Press Restore Settings to restore that file at once. Press Other restore options for an older backup, a file from "
                + "another phone, or the settings from before the last restore.\n"
                + "Phone permissions, battery settings, the accessibility switch and the preferred TTS engine belong to the phone and are not part of a backup.");

        heading("Logs", 20);
        body("In More options you can switch logs on or off, share the log with the developer, and delete all logs. A shared log helps the developer to find a problem.");

        heading("Contact", 20);
        body("Use the buttons at the top of this screen to join the Telegram channel or to send feedback to the developer on WhatsApp.");
    }
}
