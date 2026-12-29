# GitHub Manager Auto Update (kit version 10): runs inside the GitHub Actions build, before the APK is compiled.
# It adds the update checker to the app module for this build only. Your repository files are not changed.
# If something does not fit, it only prints a warning: the APK is still built (without Auto Update) and no release is made.
import glob
import os
import re
import sys

repo = os.environ.get("GITHUB_REPOSITORY", "")
run = int(os.environ.get("GITHUB_RUN_NUMBER", "1") or 1)
version = re.sub(r"[^0-9A-Za-z._+-]", "", (os.environ.get("GHM_VERSION", "") or "").strip())
kit = os.path.dirname(os.path.abspath(__file__))
root = os.getcwd()
SKIPDIRS = {".git", "build", ".gradle", "node_modules", "APK", "ghm_dist"}
APP_MARKS = ("com.android.application", "android.application", "androidApplication", "applicationId")


def give_up(msg):
    print("::warning::Auto Update was not added to this build: " + msg)
    print("Auto Update was not added to this build: " + msg)
    env = os.environ.get("GITHUB_ENV")
    if env:
        with open(env, "a") as f:
            f.write("GHM_INJECT=failed\n")
    sys.exit(0)


def read(p):
    with open(p, encoding="utf-8", errors="ignore") as f:
        return f.read()


def gradle_of(d):
    for n in ("build.gradle.kts", "build.gradle"):
        p = os.path.join(d, n)
        if os.path.isfile(p):
            return p
    return None


def main():
    found = []
    for dp, dn, fn in os.walk(root):
        dn[:] = [x for x in dn if x not in SKIPDIRS]
        if "AndroidManifest.xml" not in fn:
            continue
        norm = dp.replace("\\", "/")
        if norm.endswith("/src/main"):
            mod = os.path.dirname(os.path.dirname(dp))
            java_root = os.path.join(dp, "java")
        else:
            src = os.path.join(dp, "src")  # old layout: AndroidManifest.xml in the module folder, code in src/
            if os.path.isdir(src) and not os.path.isdir(os.path.join(src, "main")):
                mod, java_root = dp, src
            else:
                continue
        g = gradle_of(mod)
        if not g:
            continue
        score = (2 if any(m in read(g) for m in APP_MARKS) else 0) + (1 if "<application" in read(os.path.join(dp, "AndroidManifest.xml")) else 0)
        if score == 0:
            continue
        found.append((-score, mod.count(os.sep), mod, dp, java_root, g))
    if not found:
        give_up("no Android app module was found (a folder with build.gradle and AndroidManifest.xml). Auto Update works with Android Gradle apps.")
    found.sort()
    _, _, mod, mdir, java_root, gradle = found[0]
    print("Auto Update: app module =", mod)

    # 1. manifest: permissions, provider, background job, "Check for updates" screen
    mf = os.path.join(mdir, "AndroidManifest.xml")
    t = read(mf)
    if "com.ghm.autoupdate" not in t:
        perms = ""
        for p in ("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
                  "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.POST_NOTIFICATIONS",
                  "android.permission.RECEIVE_BOOT_COMPLETED"):
            if p not in t:
                perms += '\n    <uses-permission android:name="' + p + '" />'
        t = re.sub(r"(<manifest[^>]*>)", lambda m: m.group(1) + perms, t, count=1)
        prefs_filter = ""
        if "APPLICATION_PREFERENCES" not in t:
            prefs_filter = ('\n            <intent-filter>\n                <action android:name="android.intent.action.APPLICATION_PREFERENCES" />'
                            '\n                <category android:name="android.intent.category.DEFAULT" />\n            </intent-filter>\n        ')
        block = (
            '\n        <provider android:name="com.ghm.autoupdate.GhmProvider" android:authorities="${applicationId}.ghm.autoupdate" android:exported="false" android:grantUriPermissions="true" />'
            '\n        <service android:name="com.ghm.autoupdate.GhmJobService" android:permission="android.permission.BIND_JOB_SERVICE" android:exported="false" />'
            '\n        <activity android:name="com.ghm.autoupdate.GhmSettingsActivity" android:label="Check for updates" android:exported="true" android:theme="@android:style/Theme.DeviceDefault.Light">'
            + prefs_filter + '</activity>\n    '
        )
        if "</application>" not in t:
            give_up("AndroidManifest.xml has no application element.")
        t = t.replace("</application>", block + "</application>", 1)
        with open(mf, "w", encoding="utf-8") as f:
            f.write(t)

    # 2. the update checker itself
    d = os.path.join(java_root, "com", "ghm", "autoupdate")
    os.makedirs(d, exist_ok=True)
    for n in ("GhmProvider.java", "GhmSettingsActivity.java", "GhmJobService.java"):
        src = read(os.path.join(kit, n)).replace("__GHM_REPO__", repo)
        with open(os.path.join(d, n), "w", encoding="utf-8") as f:
            f.write(src)

    # 3. version name and build number (every build is higher than the one before)
    gt = read(gradle)
    kts = gradle.endswith(".kts")
    extra = []
    if version:
        m = re.search(r"(?m)^(\s*versionName\s*=?\s*[\"'])([^\"'\n$]*)([\"'])", gt)
        if m:
            gt = gt[: m.start(2)] + version + gt[m.end(2):]
            print("Auto Update: versionName ->", version)
        else:
            extra.append(("versionName", '"' + version + '"'))
    m = re.search(r"(?m)^(\s*versionCode\s*=?\s*)(\d+)", gt)
    if m:
        new = int(m.group(2)) + run
        gt = gt[: m.start(2)] + str(new) + gt[m.end(2):]
        print("Auto Update: versionCode", m.group(2), "->", new)
    else:
        # versionCode comes from a variable or a version catalog: set it in an extra block at the end of the file
        extra.append(("versionCode", str(10000 + run)))
        print("Auto Update: versionCode is not a plain number, it is set to", 10000 + run)
    if extra:
        lines = "".join("        %s %s%s\n" % (k, "= " if kts else "", v) for k, v in extra)
        gt = gt.rstrip("\n") + "\n\nandroid {\n    defaultConfig {\n" + lines + "    }\n}\n"
    with open(gradle, "w", encoding="utf-8") as f:
        f.write(gt)
    print("Auto Update: added for", repo)


try:
    main()
except SystemExit:
    raise
except Exception as e:
    give_up("unexpected problem (%s: %s)" % (e.__class__.__name__, e))
