package com.wajeeh.swifttts;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;

/** Gives the system a sample sentence in the requested language (GET_SAMPLE_TEXT). */
public class GetSampleTextActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String code = getIntent().getStringExtra("language");
        Lang l = Lang.fromAndroid(code);
        if (l == null) l = Lang.extraFromAndroid(code);
        Intent data = new Intent();
        data.putExtra("sampleText", (l != null ? l : Lang.EN).sample);
        setResult(TextToSpeech.LANG_AVAILABLE, data);
        finish();
    }
}
