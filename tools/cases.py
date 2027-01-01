#!/usr/bin/env python3
"""cases.py make <folder>: the films and the list for CasesTest.  cases.py judge <films> <made>: is every picture and sound where it belongs?"""
import re, sys
from pathlib import Path
import numpy as np
sys.path.insert(0, str(Path(__file__).parent))
import films

RATE = {"phone": 30, "web": 25, "hevc": 60, "quiet": 30, "late": 30, "round": 30, "fullhd": 30, "vp8": 30, "turn0": 30, "turn180": 30, "turn270": 30}
#  name            film         parts in microseconds @ speed                                   expected: copied or encoded
CASES = """
whole            phone.mp4    0-end@1                                                          copied
cut-on-keys      phone.mp4    0-3000000@1,5000000-9000000@1                                    copied
cut-anywhere     phone.mp4    1433333-4100000@1,6700000-10033333@1                             encoded
many-cuts        phone.mp4    0-1000000@1,2000000-3000000@1,4000000-5000000@1,6000000-7000000@1,8000000-9000000@1,10000000-11000000@1  copied
fast3            phone.mp4    0-end@3                                                          encoded
double           phone.mp4    0-end@2                                                          copied
slow01           phone.mp4    2000000-4000000@0.1                                              copied
slow01-anywhere  phone.mp4    2433333-3433333@0.1                                              encoded
everything       phone.mp4    500000-2000000@1,2000000-5000000@3,5500000-6500000@0.25,8000000-end@1.5  encoded
mute             phone.mp4    0-4000000@1 mute                                                 copied
web-whole        web.mp4      0-end@1                                                          copied
web-key          web.mp4      3000000-6000000@1,9000000-end@1                                  copied
web-anywhere     web.mp4      0-2520000@1,7000000-10000000@1                                   encoded
web-fast         web.mp4      1000000-10000000@3                                               encoded
hevc-key         hevc.mp4     2000000-5000000@1                                                copied
hevc-mixed       hevc.mp4     500000-3500000@2,4000000-6000000@0.5                             encoded
quiet            quiet.mp4    1100000-2000000@0.5,3000000-5000000@3                            encoded
late             late.mp4     0-5000000@1,8000000-end@0.5                                      encoded
round            round.mp4    1000000-5000000@1.5                                              copied
webm             vp8.webm     1000000-2500000@1,3500000-5500000@2                              encoded
crop-phone       phone.mp4    0-4000000@1 crop=0.1000,0.2000,0.7500,0.9000                      encoded
crop-fast        phone.mp4    1500000-7500000@3 crop=0.0000,0.3000,1.0000,0.6000 mute           encoded
crop-flat        turn0.mp4    0-end@1 crop=0.0500,0.1500,0.4500,0.8500                          encoded
crop-turn180     turn180.mp4  0-end@1 crop=0.0500,0.1500,0.4500,0.8500                          encoded
crop-turn270     turn270.mp4  0-end@1 crop=0.3000,0.1000,1.0000,0.5000                          encoded
crop-web         web.mp4      3000000-6000000@1 crop=0.2500,0.0000,0.7500,1.0000                encoded
crop-hevc        hevc.mp4     1000000-3000000@1 crop=0.5000,0.5000,1.0000,1.0000                encoded
crop-tiny        turn0.mp4    1000000-2000000@1 crop=0.4000,0.4000,0.5200,0.5200                encoded
fullhd-cut       fullhd.mp4   0-9000000@1,12000000-end@1                                       copied
fullhd-fast      fullhd.mp4   0-end@3                                                          encoded
"""
cases = [re.split(r"\s{2,}", l.strip()) for l in CASES.strip().splitlines()]

def crop_of(what): return next((tuple(map(float, x[5:].split(","))) for x in what.split() if x.startswith("crop=")), None)
def parts_of(what, seconds):
    out = []
    for p in what.split()[0].split(","):
        time, speed = p.split("@"); a, b = time.split("-"); out.append((int(a) / 1e6, seconds if b == "end" else int(b) / 1e6, float(speed)))
    return out

def compare(made, source, crop, seen, origin, rate):
    """Does a cropped film show exactly that piece of the original, upright, at the right moment?"""
    wrong = []; picks = sorted({len(seen) * k // 7 for k in range(7)}); shown = films.upright(made, picks)
    wanted = [int(np.ceil(origin(seen[k][0] + .0005)[0] * rate - .05)) for k in picks]
    first = {n: p for n, p in zip(sorted(set(wanted)), films.upright(source, sorted(set(wanted))))}
    H, W = next(iter(first.values())).shape; h, w = shown[0].shape; l, t, r, b = crop; scale = max(1, round(w / ((r - l) * W)))
    if abs(w / scale - (r - l) * W) > 4 or abs(h / scale - (b - t) * H) > 4: return [f"the piece is {w}x{h} instead of {(r - l) * W:.0f}x{(b - t) * H:.0f}"], ""
    if scale > 1: shown = shown[:, :h // scale * scale, :w // scale * scale].reshape(len(shown), h // scale, scale, w // scale, scale).mean((2, 4)); h //= scale; w //= scale
    x, y = round((l + r) / 2 * W - w / 2), round((t + b) / 2 * H - h / 2); m = 6; off = []
    for p, n in zip(shown, wanted):
        best = min((np.abs(p[m:h - m, m:w - m] - first[n][y + dy + m:y + dy + h - m, x + dx + m:x + dx + w - m]).mean(), abs(dx) + abs(dy), dx, dy)
                   for dx in range(-4, 5) for dy in range(-4, 5) if 0 <= y + dy + m and y + dy + h - m <= H and 0 <= x + dx + m and x + dx + w - m <= W)
        off.append(best)
        if best[0] > 7 or max(abs(best[2]), abs(best[3])) > 2: wrong.append(f"picture {n} differs by {best[0]:.1f} and is {best[2]},{best[3]} pixels off")
    return wrong, f"piece {w}x{h}" + (f" shown {scale} times as large" if scale > 1 else "") + f", differs by {max(o[0] for o in off):.1f} of 255, at most {max(max(abs(o[2]), abs(o[3])) for o in off)} pixels off; "

def judge(made, rate, what, seconds, turn, sounds, size=None, heard=(0, 1e9), count=10 ** 9, source=None):
    """A list of what is wrong, and a line of numbers."""
    wrong = []; parts = parts_of(what, seconds); i = films.about(made); seen, sound = films.read(made)
    length = sum((b - a) / s for a, b, s in parts); mute = "mute" in what.split() or not sounds; crop = crop_of(what); piece = ""
    if i["turn"] != turn: wrong.append(f"turned {i['turn']} instead of {turn}")
    if size and not crop and i["size"] != size: wrong.append(f"size {i['size']}")
    if abs(i["video"] - length) > .08 * max(1, 1 / parts[-1][2] * .5): wrong.append(f"pictures last {i['video']:.2f} s instead of {length:.2f}")
    if i["seconds"] > length + .25: wrong.append(f"lasts {i['seconds']:.2f} s instead of {length:.2f}")
    def origin(t):
        base = 0
        for a, b, s in parts:
            if t < base + (b - a) / s: return a + (t - base) * s, s, min(t - base, base + (b - a) / s - t)
            base += (b - a) / s
        return parts[-1][1], parts[-1][2], 0
    off = [(t, n, origin(t + .0005)[0] * rate) for t, n in seen]
    far = [(round(t, 3), n, round(e, 2)) for t, n, e in off if not e - 1.05 <= n <= e + 1.05]
    if far and not crop: wrong.append(f"{len(far)} of {len(seen)} pictures at the wrong time, such as {far[:4]}")
    wanted = {n for a, b, s in parts for n in range(int(np.ceil(a * rate - .05)), int(np.ceil(b * rate - .05))) if s * rate <= 62 and s <= 1}
    extra = [n for t, n in seen if not any(a * rate - .05 <= n < b * rate - .05 for a, b, s in parts)]
    if extra and not crop: wrong.append(f"removed pictures are still there: {extra[:6]}")
    missing = {n for n in wanted if n < count} - {n for _, n in seen}
    if missing == {count - 1}: missing = set()               # Android 10 may leave out the very last one of a shuffled film
    if missing and not crop: wrong.append(f"{len(missing)} pictures are missing: {sorted(missing)[:6]}")
    if crop:
        bad, piece = compare(made, source, crop, seen, origin, rate); wrong += bad
        if wanted and abs(len(seen) - len(wanted)) > 1: wrong.append(f"{len(seen)} pictures instead of {len(wanted)}")
    gaps = np.diff([t for t, _ in seen]); slowest = min(s for *_, s in parts)
    if len(gaps) and gaps.max() > 1.6 / rate / min(1, slowest) + .002: wrong.append(f"the picture stands still for {gaps.max():.3f} s")
    drift = []
    if mute:
        if i["sound"]: wrong.append("there is sound")
    elif not sound: wrong.append("there is no sound")
    else:
        end = sound[-1][0]
        if end < length - .3: wrong.append(f"the sound ends at {end:.2f} of {length:.2f} s")
        for t, m in sound:
            e, s, edge = origin(t)
            if edge < .12 or not heard[0] + .15 < e < heard[1] - .15: continue
            drift.append(9 if m is None else (m - e) / max(s, 1))   # slow sound repeats its waves, which blurs the pitch: there it is counted in seconds of the original
        d = np.array(drift)
        if len(d) and (abs(np.median(d)) > .06 or (np.abs(d) > .12).mean() > .04): wrong.append(f"the sound is off by {np.median(d) * 1000:.0f} ms, {100 * (np.abs(d) > .12).mean():.0f}% of it by more than 120 ms")
    return wrong, piece + f"{len(seen)} pictures, {i['video']:.2f} s, {i['rate'] / 1e6:.1f} Mbit/s, sound {np.median(drift) * 1000 if drift else 0:+.0f} ms (±{np.percentile(np.abs(np.array(drift) - np.median(drift)), 95) * 1000 if drift else 0:.0f})"

if __name__ == "__main__":
    folder = Path(sys.argv[2])
    if sys.argv[1] == "make":
        films.make(folder); (folder / "cases.txt").write_text("".join(f"{n}|{f}|{w}\n" for n, f, w, _ in cases)); sys.exit()
    log = (Path(sys.argv[3]) / "log.txt").read_text(); bad = 0; android = int(sys.argv[4])
    for name, film, what, how in cases:
        made = Path(sys.argv[3]) / f"{name}.mp4"; i = films.about(folder / film); said = re.search(rf" {name} (copied|encoded) (\w+) (\d+) ms label=(\w+)", log)
        if not said: print(f"FAIL  {name}: the phone made nothing: " + " / ".join(l for l in log.splitlines() if f" {name} " in l)); bad += 1; continue
        seconds = float(re.search(rf" {name} .*micros=(\d+)", log)[1]) / 1e6
        try: wrong, text = judge(made, RATE[Path(film).stem], what, seconds, i["turn"], i["sound"], i["size"], ((1, 7) if android > 29 else (0, 0)) if film == "late.mp4" else (0, i["seconds"]), round(i["video"] * RATE[Path(film).stem]), folder / film)   # Android 10 itself does not know that the sound of a film can begin later
        except Exception as e: wrong, text = [repr(e)], ""
        if said[1] != how: wrong.append(f"{said[1]} instead of {how}")
        if (said[4] == "true") != (said[1] == "copied"): wrong.append("the lightning on the button is wrong")
        print(("FAIL  " if wrong else "ok    ") + f"{name}: {said[1]} in {said[3]} ms; {text}" + "".join("\n        " + w for w in wrong)); bad += bool(wrong)
    print(f"{bad} of {len(cases)} wrong" if bad else "ALL GOOD"); sys.exit(bool(bad))
