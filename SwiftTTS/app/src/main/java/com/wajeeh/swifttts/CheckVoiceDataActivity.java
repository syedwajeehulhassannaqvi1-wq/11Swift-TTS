package com.wajeeh.swifttts;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;

import java.util.ArrayList;

/** Tells the system which voices this engine offers (CHECK_TTS_DATA). */
public class CheckVoiceDataActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ArrayList<String> available = new ArrayList<>();
        for (Lang l : Lang.EVERY) {
            if (!Prefs.langActive(this, l)) continue;
            String c = l.locale.getISO3Country();
            available.add(l.locale.getISO3Language() + (c.isEmpty() ? "" : "-" + c));
        }
        Intent data = new Intent();
        data.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, available);
        data.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, new ArrayList<String>());
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, data);
        finish();
    }
}
