package com.wajeeh.swifttts;

import android.speech.tts.TextToSpeech;
import java.util.ArrayList;
import java.util.List;

public class HubTest {
    static final String ELO = EngineProfile.ELOQUENCE_PKG, GOOGLE = "com.google.android.tts";
    static int failed;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) failed++;
    }

    static List<TextToSpeech> of(String pkg) {
        List<TextToSpeech> out = new ArrayList<>();
        synchronized (TextToSpeech.ALL) { for (TextToSpeech t : TextToSpeech.ALL) if (t.pkg.equals(pkg)) out.add(t); }
        return out;
    }

    static boolean say(EngineHub hub, Lang l) throws Exception {
        EngineHub.Job j = hub.submit(l, "hello", 1f, 1f);
        return j.done.await(3, java.util.concurrent.TimeUnit.SECONDS) && j.ok;
    }

    public static void main(String[] a) throws Exception {
        EngineHub hub = new EngineHub(new android.content.Context());
        check(say(hub, Lang.EN) && say(hub, Lang.UR) && say(hub, Lang.AR), "all three languages speak");
        Thread.sleep(100);
        TextToSpeech google = of(GOOGLE).get(0);
        int eloCount = of(ELO).size();

        TextToSpeech en = of(ELO).get(0);
        en.refuse = 1;
        check(say(hub, Lang.EN), "one refused call: the text is still spoken");
        check(of(ELO).size() == eloCount && !en.shut, "one refused call: no restart");

        for (TextToSpeech t : of(ELO)) t.disconnected = true;      // the Eloquence process died
        check(say(hub, Lang.EN), "Eloquence died: the English text is still spoken");
        Thread.sleep(600);
        check(of(ELO).size() == eloCount * 2, "both Eloquence instances were started again, once each (" + of(ELO).size() + ")");
        check(of(GOOGLE).size() == 1 && !google.shut && google.stops == 0, "Google was not touched");
        check(say(hub, Lang.AR) && say(hub, Lang.UR) && of(ELO).size() == eloCount * 2, "afterwards everything speaks, no more restarts");

        int before = google.renders;
        for (int i = 0; i < 20; i++) { hub.keepAwake(); Thread.sleep(10); }
        check(google.renders == before, "20 keep-awake ticks after recent speech: no extra render");

        for (int i = 0; i < 10; i++) {                             // an engine that dies again and again
            for (TextToSpeech t : of(ELO)) t.disconnected = true;
            say(hub, Lang.EN);
            Thread.sleep(50);
        }
        check(of(ELO).size() <= eloCount * 2 + 10 + 2 * KeepPolicy.MAX_RECOVERIES, "crash loop is limited (" + of(ELO).size() + " instances)");
        check(of(GOOGLE).size() == 1, "Google still has its first instance");

        check(KeepPolicy.pingDue(100, 0) && !KeepPolicy.pingDue(29999, 1) && KeepPolicy.pingDue(30001, 1), "one wake-up per 30 s");
        check(KeepPolicy.restartOnRetry(true) && !KeepPolicy.restartOnRetry(false), "only a hung engine is restarted for a failed piece");
        check(KeepPolicy.MIN_TICK_MS == 30000L, "shortest keep-awake turn is 30 s");

        say(hub, Lang.EN); say(hub, Lang.UR);
        Thread.sleep(200);
        int eloN = of(ELO).size(), googleN = of(GOOGLE).size();
        EngineHub.refreshEngine(ELO);
        say(hub, Lang.EN); say(hub, Lang.UR);
        check(of(ELO).size() > eloN && of(GOOGLE).size() == googleN && !google.shut, "Refresh of Eloquence leaves Google alone");

        check(KeepPolicy.NOT_WORKING_MS == 1000L, "a silent engine gets 1 second");
        TextToSpeech silent = null;
        for (TextToSpeech t : of(ELO)) if (!t.shut) silent = t;
        for (TextToSpeech t : of(ELO)) t.mute = true;
        EngineHub.Job mj = hub.submit(Lang.EN, "hello", 1f, 1f);
        long from = System.currentTimeMillis();
        mj.await(null, 0L, KeepPolicy.NOT_WORKING_MS, KeepPolicy.NOT_WORKING_MS);
        long waited = System.currentTimeMillis() - from;
        check(mj.stalled && waited >= 990 && waited < 1600, "silent engine is noticed after about 1 s (" + waited + " ms)");
        for (TextToSpeech t : of(ELO)) t.mute = false;

        // not its turn: the same engine app is still reading an earlier piece in another instance
        check(say(hub, Lang.EN) && say(hub, Lang.AR), "both Eloquence instances are running");
        List<TextToSpeech> live = new ArrayList<>();
        for (TextToSpeech t : of(ELO)) if (!t.shut) live.add(t);
        for (TextToSpeech t : live) t.startOnly = true;
        EngineHub.Job first = hub.submit(Lang.EN, "long article", 1f, 1f);
        Thread.sleep(50);
        for (TextToSpeech t : live) { t.startOnly = false; t.mute = true; }
        EngineHub.Job second = hub.submit(Lang.AR, "waiting", 1f, 1f);
        SwitcherService owner = new SwitcherService();
        owner.stopAt = System.currentTimeMillis() + 1800;
        second.await(owner, 0L, 1000L, 1000L);
        check(first.tEngStart != 0 && !second.stalled, "a piece waiting for its turn is not judged as crashed");
        first.cancel();
        for (TextToSpeech t : live) t.mute = false;

        check(!KeepPolicy.watchArticle(false, 5000), "box off: no watch");
        check(!KeepPolicy.watchArticle(true, 800), "800 characters or less: no watch");
        check(KeepPolicy.watchArticle(true, 801), "big article with the box ticked: watched");
        int langs = 0, noticed = 0;
        for (Lang l : Lang.EVERY) {
            check(say(hub, l), "speaks: " + l.code);
            for (TextToSpeech t : TextToSpeech.ALL) t.mute = true;
            EngineHub.Job q = hub.submit(l, "hello", 1f, 1f);
            q.await(null, 0L, KeepPolicy.NOT_WORKING_MS, KeepPolicy.NOT_WORKING_MS);
            langs++;
            if (q.stalled) noticed++;
            for (TextToSpeech t : TextToSpeech.ALL) t.mute = false;
        }
        check(noticed == langs, "silence is noticed in every language (" + noticed + " of " + langs + ")");

        // fast swiping: every text is stopped by the screen reader before 1 second, while the engine has not answered yet
        check(say(hub, Lang.EN), "speaks before swiping");
        for (TextToSpeech t : TextToSpeech.ALL) t.mute = true;
        int made = TextToSpeech.ALL.size(), judged = 0;
        for (int i = 0; i < 10; i++) {
            SwitcherService swipe = new SwitcherService();
            swipe.stopAt = System.currentTimeMillis() + 200;
            EngineHub.Job q = hub.submit(Lang.EN, "swiped away", 1f, 1f);
            q.await(swipe, 0L, KeepPolicy.NOT_WORKING_MS, KeepPolicy.NOT_WORKING_MS);
            if (q.stalled) judged++;
        }
        for (TextToSpeech t : TextToSpeech.ALL) t.mute = false;
        check(judged == 0 && TextToSpeech.ALL.size() == made, "10 fast swipes: nothing is judged as failed or restarted");

        // its turn has not come: earlier sound is still playing for 1.5 s, so the 1 s starts only after that
        check(say(hub, Lang.EN), "speaks before the turn test");
        for (TextToSpeech t : TextToSpeech.ALL) t.mute = true;
        EngineHub.Job turn = hub.submit(Lang.EN, "next in turn", 1f, 1f);
        long s0 = System.currentTimeMillis();
        turn.await(null, System.nanoTime() + 1500000000L, 1000L, 1000L);
        long w = System.currentTimeMillis() - s0;
        check(turn.stalled && w >= 2450 && w < 3200, "time counts only after the earlier sound ended (" + w + " ms)");

        // slow box only / stuck box only
        check(KeepPolicy.SLOW_MS == 2500L, "slow limit is 2.5 s");
        EngineHub.Job sl = hub.submit(Lang.EN, "slow", 1f, 1f);
        s0 = System.currentTimeMillis();
        sl.await(null, 0L, KeepPolicy.NEVER_MS, KeepPolicy.SLOW_MS);
        w = System.currentTimeMillis() - s0;
        check(sl.stalled && w >= 2450 && w < 3200, "slow box: no sound yet gets 2.5 s (" + w + " ms)");
        SwitcherService later = new SwitcherService();
        later.stopAt = System.currentTimeMillis() + 3000;
        EngineHub.Job st = hub.submit(Lang.EN, "slow, box off", 1f, 1f);
        st.await(later, 0L, KeepPolicy.NOT_WORKING_MS, KeepPolicy.NEVER_MS);
        check(!st.stalled, "stuck box alone leaves a slow engine alone");
        for (TextToSpeech t : TextToSpeech.ALL) { t.mute = false; t.partial = true; }
        EngineHub.Job half = hub.submit(Lang.EN, "stops half way", 1f, 1f);
        s0 = System.currentTimeMillis();
        half.await(null, 0L, KeepPolicy.NOT_WORKING_MS, KeepPolicy.NEVER_MS);
        w = System.currentTimeMillis() - s0;
        check(half.stalled && !half.stalledSilent && w >= 990 && w < 1600, "stuck box: sound that stops is noticed (" + w + " ms)");
        for (TextToSpeech t : TextToSpeech.ALL) t.partial = false;

        // every box choice with every kind of trouble: each box works only with its own time (0 = no restart)
        String[] box = {"no box", "stuck box only", "slow box only", "both boxes"};
        String[] trouble = {"call hangs", "no sound yet", "sound stops"};
        long[][] want = {{0, 0, 0}, {1000, 0, 1000}, {2500, 2500, 0}, {1000, 2500, 1000}};
        for (int b = 0; b < 4; b++) {
            for (int k = 0; k < 3; k++) {
                check(say(hub, Lang.EN), "speaks before: " + box[b] + ", " + trouble[k]);
                for (TextToSpeech t : TextToSpeech.ALL) { t.hang = k == 0; t.mute = k == 1; t.partial = k == 2; }
                EngineHub.Job q = hub.submitAsync(Lang.EN, "trouble", 1f, 1f);
                SwitcherService end = new SwitcherService();
                end.stopAt = System.currentTimeMillis() + 3600;
                s0 = System.currentTimeMillis();
                q.await(end, 0L, (b == 1 || b == 3) ? KeepPolicy.NOT_WORKING_MS : KeepPolicy.NEVER_MS,
                        (b == 2 || b == 3) ? KeepPolicy.SLOW_MS : KeepPolicy.NEVER_MS);
                w = System.currentTimeMillis() - s0;
                boolean good = want[b][k] == 0 ? !q.stalled : q.stalled && w >= want[b][k] - 50 && w < want[b][k] + 600;
                check(good, box[b] + ", " + trouble[k] + ": " + (q.stalled ? "restart after " + w + " ms" : "no restart"));
                for (TextToSpeech t : TextToSpeech.ALL) { t.hang = false; t.mute = false; t.partial = false; }
                Thread.sleep(50);
            }
        }

        int n = TextToSpeech.ALL.size();
        hub.shutdown();
        Thread.sleep(200);
        hub.keepAwake();
        Thread.sleep(100);
        boolean allShut = true;
        synchronized (TextToSpeech.ALL) { for (int i = n; i < TextToSpeech.ALL.size(); i++) allShut &= TextToSpeech.ALL.get(i).shut; }
        check(failed == 0 && allShut, "after shutdown nothing is left running");
        System.exit(failed == 0 && allShut ? 0 : 1);
    }
}
