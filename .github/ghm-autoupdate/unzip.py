# GitHub Manager: extract uploaded zip files inside the repository (kit version 10).
# Runs in GitHub Actions after the zip was uploaded: unpacks it safely, deletes the zip, commits and pushes.
import os
import subprocess
import sys
import time
import zipfile

zips = [z.strip().strip("/") for z in (os.environ.get("GHM_ZIPS") or "").split("|") if z.strip()]
dest = (os.environ.get("GHM_DEST") or "").strip().strip("/")
flatten = (os.environ.get("GHM_FLATTEN") or "true").strip().lower() == "true"
root = os.getcwd()
IGNORED = ("__MACOSX/", ".git/")
MAX_FILE = 95 * 1024 * 1024


def fail(msg):
    print("::error::" + msg)
    print(msg)
    sys.exit(1)


def clean(name):
    n = name.replace("\\", "/").lstrip("/")
    parts = [p for p in n.split("/") if p not in ("", ".")]
    if not parts or ".." in parts or ":" in parts[0]:
        return None
    n = "/".join(parts)
    if any(n.startswith(i) or ("/" + i) in ("/" + n) for i in IGNORED) or parts[-1] == ".DS_Store":
        return None
    return n


def git(*args, check=True):
    print("$ git", *args)
    r = subprocess.run(["git"] + list(args), cwd=root)
    if check and r.returncode != 0:
        fail("git " + " ".join(args) + " failed")
    return r.returncode


if not zips:
    fail("No zip file was given.")

total = 0
names = []
for z in zips:
    zp = os.path.join(root, *z.split("/"))
    if not os.path.isfile(zp):
        fail("The zip file was not found in the repository: " + z)
    try:
        zf = zipfile.ZipFile(zp)
    except zipfile.BadZipFile:
        fail(z + " is not a valid zip file.")
    with zf:
        entries = []
        for info in zf.infolist():
            if info.is_dir():
                continue
            n = clean(info.filename)
            if n is None:
                continue
            if info.file_size > MAX_FILE:
                fail("%s is larger than 95 MB: GitHub does not accept files over 100 MB." % n)
            entries.append((info, n))
        tops = {n.split("/")[0] for _, n in entries if "/" in n}
        single = ""
        if flatten and len(tops) == 1 and all("/" in n for _, n in entries):
            single = next(iter(tops)) + "/"
        base = os.path.join(root, *dest.split("/")) if dest else root
        for info, n in entries:
            rel = n[len(single):] if single and n.startswith(single) else n
            if not rel:
                continue
            target = os.path.realpath(os.path.join(base, *rel.split("/")))
            if not target.startswith(os.path.realpath(base) + os.sep):
                fail("Unsafe path in the zip: " + info.filename)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with zf.open(info) as src, open(target, "wb") as out:
                out.write(src.read())
            total += 1
            names.append(rel)
    os.remove(zp)
    print("Extracted", z)

print("Files written:", total)
git("config", "user.name", "github-actions[bot]")
git("config", "user.email", "41898282+github-actions[bot]@users.noreply.github.com")
git("add", "-A")
if git("diff", "--cached", "--quiet", check=False) == 0:
    print("Nothing changed.")
    sys.exit(0)
git("commit", "-m", "Extract %s [skip ci]" % ", ".join(os.path.basename(z) for z in zips))
for _ in range(3):
    subprocess.run(["git", "pull", "--rebase", "--autostash"], cwd=root)
    if subprocess.run(["git", "push"], cwd=root).returncode == 0:
        print("Done.")
        sys.exit(0)
    time.sleep(3)
fail("Could not push the extracted files.")
