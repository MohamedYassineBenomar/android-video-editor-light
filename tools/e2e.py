#!/usr/bin/env python3
"""Uses the app on an emulator like a person, and measures the films it makes.  e2e.py <folder with the apks> <folder with the films>"""
import atexit, re, subprocess, sys, time, xml.etree.ElementTree as ET
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent))
import cases, films

APKS, FILMS = Path(sys.argv[1]), Path(sys.argv[2])
OUT = Path("e2e-out"); OUT.mkdir(exist_ok=True); APP = "app.videoeditorlight"; ALBUM = "/sdcard/Movies/Video Editor Light"; failed = []

def adb(*a, binary=False):
    r = subprocess.run(["adb", *a], capture_output=True, timeout=300); return r.stdout if binary else r.stdout.decode(errors="replace")
def shell(c): return adb("shell", c)
def shot(name): (OUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))
def check(name, ok, text=""):
    print(("ok    " if ok else "FAIL  ") + name + (": " + str(text) if text else ""), flush=True)
    if not ok: failed.append(name); shot("fail-" + re.sub(r"\W+", "-", name))
    return ok
atexit.register(lambda: ((OUT / "log.txt").write_text(adb("logcat", "-d")[-900000:]), (OUT / "crash.txt").write_text(adb("logcat", "-d", "-b", "crash"))))

def nodes():
    shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml")
    try: root = ET.fromstring(adb("exec-out", "cat", "/sdcard/ui.xml"))
    except ET.ParseError: return []
    return [(n.get("text") or n.get("content-desc") or "", list(map(int, re.findall(r"\d+", n.get("bounds"))))) for n in root.iter("node")]
def find(pattern, wait=40):
    end = time.time() + wait
    while True:
        for text, box in nodes():
            if text and re.search(pattern, text): return text, box
        if time.time() > end: return None
        time.sleep(.7)
def tap(pattern, wait=40):
    hit = find(pattern, wait)
    if hit: x1, y1, x2, y2 = hit[1]; shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"); time.sleep(.4)
    else: check("tap " + pattern, False, [t for t, _ in nodes() if t][:25])
    return hit
def where(pattern):
    """The place of something that has to be there. Without it nothing after it can be judged."""
    hit = find(pattern)
    if hit: return hit[1]
    shot("lost"); print(shell("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|Window #'")[:3000]); sys.exit(f"FAIL  {pattern} is not on the screen: {[t for t, _ in nodes() if t][:25]}")
def install(apk):
    for _ in range(6):
        r = subprocess.run(["adb", "install", "-r", "-t", str(apk)], capture_output=True, text=True)
        if "Success" in r.stdout: return
        time.sleep(15)
    sys.exit(f"{apk} could not be installed: {r.stdout}{r.stderr}")

def made(): return [x.strip() for x in shell(f"ls -t '{ALBUM}' 2>/dev/null").splitlines() if x.strip()]  # the newest first
def ids(): return dict(reversed(x) for x in re.findall(r"_id=(\d+), _display_name=([^\n\r,]+)", shell("content query --uri content://media/external/video/media --projection _id:_display_name")))
def put(path, name):
    adb("push", str(path), f"/sdcard/Movies/{name}")
    if API < 30: shell(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/{name}")
    else: shell("content call --uri content://media --method scan_volume --arg external_primary")
    for _ in range(40):
        if name in ids(): return
        time.sleep(1)
    sys.exit(f"{name} did not get into the gallery")
def share(name):
    uri = f"content://media/external/video/media/{ids()[name]}"
    shell(f"am start -W -a android.intent.action.SEND -t video/mp4 -d {uri} --eu android.intent.extra.STREAM {uri} --grant-read-uri-permission -n {APP}/.MainActivity")
    time.sleep(3)

def strip(part, low=False):
    """The place on the screen of a moment, as a share of the film. [low]: of the grips."""
    x1, y1, x2, _ = TIMELINE; return round(x1 + 18 * DP + (x2 - x1 - 36 * DP) * part), round(y1 + (79 if low else 35) * DP)
def go(part): x, y = strip(part); shell(f"input tap {x} {y}"); time.sleep(.8)
def pull(a, b): (x1, y), (x2, _) = strip(a, True), strip(b, True); shell(f"input swipe {x1} {y} {x2} {y} 900"); time.sleep(.8)
def now():
    hit = find(r"^\d+:\d\d\.\d\d / ", 20); m = re.match(r"(\d+):(\d\d\.\d\d)", hit[0]) if hit else None
    return int(m[1]) * 60 + float(m[2]) if m else -1
def note(pattern, name): hit = find(pattern, 15); return check(name, bool(hit), hit[0] if hit else [t for t, _ in nodes() if t])

def results(): return re.findall(r"done in (\d+) ms, (copied|encoded)(, silent)?: (\S+(?: crop=\S+)?(?: mute)?)", adb("logcat", "-d", "-s", "Light"))
def wait_done(count, wait=300):
    end = time.time() + wait
    while time.time() < end:
        r = results()
        if len(r) >= count: return r[-1]
        if re.search(r"Light *: failed", adb("logcat", "-d", "-s", "Light")): break
        time.sleep(.5)
def judge(name, source, said, rate=30):
    """The newest film in the gallery against what the app said it was asked to make."""
    if not said: return check(name, False, "nothing was saved: " + adb("logcat", "-d", "-s", "Light")[-1500:])
    files = made(); adb("pull", f"{ALBUM}/{files[0]}", str(OUT / f"{name}.mp4")); i = films.about(source)
    wrong, text = cases.judge(OUT / f"{name}.mp4", rate, said[3], i["seconds"], i["turn"], i["sound"], i["size"], (0, i["seconds"]), round(i["video"] * rate), source)
    check(name, not wrong, f"{files[0]}, {said[1]} in {said[0]} ms, {said[3]}; {text} {wrong or ''}")

# ---------------------------------------------------------------- the engine, with every kind of film
API = int(shell("getprop ro.build.version.sdk"))
shell("settings put global hide_error_dialogs 1; am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS; settings put system screen_off_timeout 1800000; logcat -G 16M; logcat -c; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
adb("root"); time.sleep(3); adb("wait-for-device")
engine = OUT / "engine"; engine.mkdir(exist_ok=True)
install(APKS / "app-debug.apk"); install(APKS / "app-debug-androidTest.apk")
for f in FILMS.iterdir(): adb("push", str(f), f"/data/local/tmp/{f.name}")
shell("chmod 644 /data/local/tmp/*.mp4 /data/local/tmp/*.webm /data/local/tmp/cases.txt")
try: said = adb("shell", "am instrument -w app.videoeditorlight.test/androidx.test.runner.AndroidJUnitRunner")
except subprocess.TimeoutExpired: said = "it did not come to an end"
(engine / "log.txt").write_text(adb("logcat", "-d", "-s", "Case", "Light", "AndroidRuntime", "MPEG4Writer")); check("engine ran", "OK (1 test)" in said, said.strip()[-1500:])
adb("pull", f"/sdcard/Android/data/{APP}/files/.", str(engine))
r = subprocess.run([sys.executable, "tools/cases.py", "judge", str(FILMS), str(engine), str(API)], capture_output=True, text=True); print(r.stdout + r.stderr[-3000:], flush=True)
if r.returncode: failed.append("engine")
adb("uninstall", "app.videoeditorlight.test"); adb("uninstall", APP); shell("rm -f /data/local/tmp/*.mp4 /data/local/tmp/*.webm")
adb("unroot"); time.sleep(3); adb("wait-for-device")          # root may not hand films to an app

# ---------------------------------------------------------------- the app that people get
install(APKS / "app-release.apk"); install(APKS / "fakegram-debug.apk")
film, long = FILMS / "phone.mp4", FILMS / "fullhd.mp4"; put(film, "beach.mp4")
shell("logcat -c")
took = shell(f"am start -W -n {APP}/.MainActivity"); ok = bool(find("^Choose a video$", 90)); check("start", ok, re.findall(r"TotalTime: \d+", took)); shot("1-start")
if not ok: sys.exit("the app is not on the screen")
if API >= 33:
    tap("^Choose a video$"); time.sleep(4); shot("2-picker")
    if tap(r"(?i)^(video|media|photo).*(taken|20\d\d)|beach", 40):
        for _ in range(3):
            if find("^Cut here$", 8): break
            if find(r"^(Add|Done|Select).*", 3): tap(r"^(Add|Done|Select).*", 3)
    check("picked", bool(find("^Cut here$", 20)))
share("beach.mp4")
hit = find("^Timeline$"); check("opened", bool(hit))
if not hit: sys.exit("the film did not open")
TIMELINE = hit[1]; DP = int(re.findall(r"\d+", shell("wm density"))[-1]) / 160; time.sleep(2); shot("3-open")

# cut a part out: between two complete pictures nothing has to be encoded
tap("^Cut here$"); shot("4-toast"); go(3 / 12); check("the line", abs(now() - 3) < .02, now()); tap("^Cut here$"); go(5 / 12); tap("^Cut here$"); shot("5-two-cuts"); tap("^Remove$"); shot("6-removed")
note("New length 0:10.00.*saves at once", "says the new length"); check("can be put back", bool(find("^Put back$", 5)))
n = len(results()); tap("^Save"); said = wait_done(n + 1); note(r"^Saved in your gallery in", "says saved"); shot("7-saved"); judge("cut", film, said)
check("saved at once", said and said[1] == "copied" and said[3] == "0-3000000@1.0,5000000-12000000@1.0", said)

# the preview jumps over the hole
go(2.4 / 12); a = now(); x1, y1, x2, y2 = where("^Picture$"); middle = f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}"; began = time.time(); shell(middle); time.sleep(1.5); shell(middle); took = time.time() - began; b = now()
check("the preview leaves it out", 4.95 < b < a + 2 + took + .5 and a < 2.6, f"{a} -> {b} in {took:.1f} s"); shot("8-preview")

# speed: the end three times as fast, the start ten times as slow, then straight into the story
go(10 / 12); tap("^3×$"); go(1.4 / 12); tap("^0.1×$"); note("New length 0:32.33", "length with speeds"); shot("9-speeds")
n = len(results()); before = len(made()); tap("^Instagram Story$"); time.sleep(.3); shot("10-saving"); said = wait_done(n + 1); time.sleep(3); shot("11-story"); judge("speeds", film, said)
size = re.findall(r" (\d+) ", shell(f"stat -c ' %s ' '{ALBUM}/{made()[0]}'")); gram = re.findall(r"FakeGram: (.*)", adb("logcat", "-d", "-s", "FakeGram"))
check("the story got the whole film", gram and gram[-1].startswith(f"StoryShareHandlerActivity got {size[0]} bytes video/mp4"), f"{gram} {size}")
shell("input keyevent KEYCODE_BACK"); time.sleep(1); tap("^Instagram Story$"); time.sleep(3)
gram = re.findall(r"FakeGram: (.*)", adb("logcat", "-d", "-s", "FakeGram")); check("a second time it is not saved again", len(gram) == 2 and len(made()) == before + 1, f"{gram} {made()}")
shell("input keyevent KEYCODE_BACK"); time.sleep(1)
tap("^Share$"); time.sleep(3); shot("12-share"); check("share sheet", "ResolverActivity" in shell("dumpsys activity activities") or "ChooserActivity" in shell("dumpsys activity activities")); shell("input keyevent KEYCODE_BACK"); time.sleep(1)

# undo everything, then an exact cut: picture by picture, and by sliding on the picture
for _ in range(5): tap("^Undo$")
note("Slide on the picture", "undo")
go(6 / 12); a = now(); tap("^One picture on$"); tap("^One picture on$"); b = now(); tap("^One picture back$"); c = now(); check("picture by picture", .05 < b - a < .08 and .02 < b - c < .05, f"{a} {b} {c}")
x1, y1, x2, y2 = where("^Picture$"); shell(f"input swipe {(x1 + x2) // 2} {(y1 + y2) // 2} {(x1 + x2) // 2 + (x2 - x1) // 4} {(y1 + y2) // 2} 700"); time.sleep(1); d = now(); check("slide on the picture", .6 < d - c < 1.1, f"{c} -> {d}"); shot("13-exact")
tap("^Cut here$"); go(2 / 12); tap("^Remove$"); tap("^Sound$"); note("^No sound$", "no sound")
n = len(results()); tap("^Save"); said = wait_done(n + 1); judge("exact", film, said); check("encoded", said and said[1] == "encoded", said)

# pull the ends
tap("^No sound$"); tap("^Undo$"); tap("^Undo$"); tap("^Undo$"); tap("^Undo$"); pull(1, .5); pull(0, .25); shot("14-pulled"); note("New length 0:03.00", "pulled ends")
n = len(results()); tap("^Save"); said = wait_done(n + 1); judge("pulled", film, said)

# crop: a shape, moved upwards, then a corner pulled
def frame(f):
    """Where a piece lies on the screen while it is being chosen."""
    x1, y1, x2, y2 = where("^Picture$"); e = 22 * DP; s = 720 / 1280; w = min(x2 - x1 - 2 * e, (y2 - y1 - 2 * e) * s); h = w / s; x, y = (x1 + x2 - w) / 2, (y1 + y2 - h) / 2
    return x + f[0] * w, y + f[1] * h, x + f[2] * w, y + f[3] * h
def drag(x, y, dx, dy): shell(f"input swipe {round(x)} {round(y)} {round(x + dx)} {round(y + dy)} 800"); time.sleep(.6)
share("beach.mp4"); go(1 / 12); tap("^Crop$"); time.sleep(1); shot("20-crop"); tap("^1:1$"); note("720×720", "says the size"); x1, y1, x2, y2 = frame((0, 0, 1, 1)); drag((x1 + x2) / 2, (y1 + y2) / 2, 0, -(y2 - y1) * .1); shot("21-square"); tap("^Done$"); time.sleep(1); shot("22-cropped")
check("cropped", bool(find("^Cropped$", 5)) and bool(find("^Save$", 5))); n = len(results()); tap("^Save$"); said = wait_done(n + 1); judge("square", film, said); c = cases.crop_of(said[3]) if said else None
check("the frame moved", c and c[0] == 0 and c[2] == 1 and .09 < c[1] < .17, c)
tap("^Cropped$"); tap("^Free$"); x1, y1, x2, y2 = frame(c or (0, 0, 1, 1)); drag(x1 + 4, y1 + 4, (x2 - x1) * .3, (y2 - y1) * .2); shot("23-corner"); tap("^Done$"); tap("^3×$"); n = len(results()); tap("^Save$"); said = wait_done(n + 1); judge("corner", film, said); d = cases.crop_of(said[3]) if said else None
check("only the corner moved", c and d and d[2:] == c[2:] and .2 < d[0] < .35 and d[1] > c[1] + .05, f"{c} -> {d}")
tap("^Cropped$"); tap("^16:9$"); tap("^Cancel$"); check("cancel a crop", find("^Cropped$", 5) and not find("^Done$", 0)); tap("^Undo$"); tap("^Undo$"); tap("^Undo$"); check("undo a crop", bool(find("^Crop$", 5)))

# the whole screen
def screen(): return [int(v) for v in re.findall(r"cur=(\d+)x(\d+)", shell("dumpsys window displays"))[0]]
W, H = screen(); tap("^Full screen$"); time.sleep(2); shot("24-first-time")
# The first time on a phone Android lays its own hint "Viewing full screen" over any app that does this. It goes with "Got it".
print("      over the app:", [t for t, _ in nodes() if t])
if find("^Got it$", 3): tap("^Got it$")
else: shell("settings put secure immersive_mode_confirmations confirmed")   # newer phones do not let a test read or tap it
time.sleep(1.5)
if not find("^(Back to editing|Full screen)$", 5): shell("input keyevent KEYCODE_BACK"); time.sleep(1)
if find("^Full screen$", 2): tap("^Full screen$"); time.sleep(2)
x1, y1, x2, y2 = where("^Picture$"); shot("24-full"); check("full screen", x2 - x1 == W and y2 - y1 > .9 * H and not find("^Cut here$", 0), f"{x2 - x1}x{y2 - y1} of {W}x{H}")
a = now(); shell(f"input tap {W // 2} {H // 3}"); time.sleep(1.5); shot("25-full-playing"); shell(f"input tap {W // 2} {H // 3}"); b = now(); check("it plays there", b > a + .7, f"{a} -> {b}")
shell("input keyevent KEYCODE_BACK"); check("back to editing", bool(find("^Cut here$", 10)))

# a long film: cancel, and leave the app while it saves
put(long, "party.mp4"); share("party.mp4"); tap("^0.5×$"); tap("^Undo$"); tap("^Full screen$"); time.sleep(3); x1, y1, x2, y2 = where("^Picture$"); shot("26-full-wide"); check("a wide film lies down", x2 - x1 > 1.5 * (y2 - y1) and x2 - x1 > .85 * max(screen()), f"{x2 - x1}x{y2 - y1} of {screen()}"); tap("^Back to editing$"); time.sleep(2); check("and up again", bool(find("^Cut here$", 10)) and screen() == [W, H], screen())
tap("^3×$"); before = len(made()); n = len(results())
x1, y1, x2, y2 = where("^Share$"); tap("^Save"); time.sleep(1); shot("15-long"); shell(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")   # Cancel lies there while it saves; the moving bar keeps the list of what is on the screen from being read
check("cancel", bool(find("^Save( ⚡)?$", 30)) and len(results()) == n and len(made()) <= before and "pending" not in shell(f"ls -a '{ALBUM}'"), shell(f"ls -a '{ALBUM}'").split())
tap("^Save( ⚡)?$"); time.sleep(1); shell("input keyevent KEYCODE_HOME"); said = wait_done(n + 1); judge("left", long, said)
shell(f"am start -W -n {APP}/.MainActivity"); note(r"^Saved in your gallery in", "still there")
adb("uninstall", "com.instagram.android"); tap("^Instagram Story$"); time.sleep(3); shot("16-no-instagram"); check("without Instagram", "ChooserActivity" in shell("dumpsys activity activities") or "ResolverActivity" in shell("dumpsys activity activities")); shell("input keyevent KEYCODE_BACK")

check("no crash", APP not in adb("logcat", "-d", "-b", "crash")); check("never stuck", f"ANR in {APP}" not in adb("logcat", "-d"))
print("FAILED: " + ", ".join(failed) if failed else "ALL GOOD"); sys.exit(bool(failed))
