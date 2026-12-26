package com.wajeeh.swifttts;
import java.nio.file.*;

public class DialTest {
    public static void main(String[] a) throws Exception {
        int fail = 0;
        String[][] yes = {{"0", "0"}, {"1", "1"}, {"2, ABC", "2"}, {"2 A B C", "2"}, {"2 abc, button", "2"}, {"0 +", "0"},
                {"1, voicemail", "1"}, {"9 WXYZ Button", "9"}, {"*", "*"}, {"star", "*"}, {"#", "#"}, {"pound", "#"},
                {"number sign, button", "#"}, {"\u06F5", "5"}};
        for (String[] t : yes) if (DialPadKeys.keyOfLabel(t[0]) != t[1].charAt(0)) { fail++; System.out.println("FAIL " + t[0]); }
        for (String n : new String[]{"", " ", "12", "10:30", "2 messages", "one more", "\u062F\u0648", "Page 2", "button"})
            if (DialPadKeys.keyOfLabel(n) != 0) { fail++; System.out.println("FAIL should not ring: " + n); }
        for (String n : new String[]{"03001234567", "+92 300 1234567", "(0300) 123-4567", "Mobile, 0300 1234567", "03001234567, button",
                "Call me at 03001234567", "03001234567 at 5"})
            if (PhoneNumbers.soundNumbers(n).size() != 1) { fail++; System.out.println("FAIL number: " + n); }
        for (String n : new String[]{"1", "2", "123456789", "Rs 1000000000", "2026-12-26 14:30"})
            if (!PhoneNumbers.soundNumbers(n).isEmpty()) { fail++; System.out.println("FAIL should be silent: " + n); }
        for (String f : DialPadKeys.FILES) {
            byte[] p = DialPadWav.decode(Files.readAllBytes(Paths.get(a[0], "app/src/main/assets", DialPadKeys.FOLDER, f)), 48000);
            if (p == null || p.length < 9600) { fail++; System.out.println("FAIL sound " + f); }
        }
        System.out.println("dial pad failures: " + fail);
        if (fail > 0) System.exit(1);
    }
}
