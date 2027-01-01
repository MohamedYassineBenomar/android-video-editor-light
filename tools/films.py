"""Test films in which every picture shows its own number, and the pitch of the sound tells the time."""
import json, subprocess, sys
from pathlib import Path
import numpy as np

BITS = 10
def run(*a, **k): return subprocess.run(a, check=True, **k)

def pictures(w, h, count):
    """The number as black and white blocks over the upper half, something that moves below."""
    x = np.arange(w)[None, :]; y = np.arange(h)[:, None]; cell = w // BITS
    for i in range(count):
        f = ((np.sin((x + 6 * i) / 23) + np.cos((y * 2 + x + 3 * i) / 31)) * 50 + 128).astype(np.uint8)
        for b in range(BITS): f[:h // 2, b * cell:(b + 1) * cell] = 225 if i >> b & 1 else 30
        yield np.broadcast_to(f, (h, w)).tobytes()

def number(grey):
    h, w = grey.shape; cell = w // BITS
    return sum(1 << b for b in range(BITS) if grey[h // 8:3 * h // 8, b * cell + cell // 4:(b + 1) * cell - cell // 4].mean() > 127)

LOW, SLOPE = 500, 400                                        # hertz at the start, and more per second
def film(path, seconds, rate, size, video, audio=None, turn=0, hz=48000, channels=2, late=0.0, heard=None):
    w, h = size; raw = Path(str(path) + ".raw.mkv" if str(path).endswith("webm") else str(path) + ".t.mp4")
    cmd = ["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "gray", "-s", f"{w}x{h}", "-r", str(rate), "-i", "-"]
    if audio:
        t = heard or seconds
        cmd += ["-itsoffset", str(late), "-f", "lavfi", "-i", f"aevalsrc='0.4*sin(2*PI*({LOW}*(t+{late})+{SLOPE / 2}*(t+{late})*(t+{late})))':s={hz}:d={t}"]
    cmd += ["-pix_fmt", "yuv420p", *video, *(["-ac", str(channels), *audio] if audio else []), str(raw)]
    p = subprocess.Popen(cmd, stdin=subprocess.PIPE)
    for f in pictures(w, h, round(seconds * rate)): p.stdin.write(f)
    p.stdin.close(); assert p.wait() == 0, path
    if turn: run("ffmpeg", "-v", "error", "-y", "-display_rotation", str(turn), "-i", str(raw), "-c", "copy", str(path)); raw.unlink()
    else: raw.rename(path)

PHONE = ["-c:v", "libx264", "-preset", "veryfast", "-bf", "0", "-sc_threshold", "0", "-b:v", "6M"]
def make(folder):
    folder = Path(folder); folder.mkdir(exist_ok=True)
    aac = ["-c:a", "aac", "-b:a", "128k"]
    film(folder / "phone.mp4", 12, 30, (1280, 720), [*PHONE, "-g", "30"], aac, turn=90)
    film(folder / "web.mp4", 12, 25, (640, 360), ["-c:v", "libx264", "-preset", "veryfast", "-bf", "3", "-g", "75", "-sc_threshold", "0", "-crf", "20"], aac, hz=44100, channels=1)
    film(folder / "hevc.mp4", 8, 60, (960, 544), ["-c:v", "libx265", "-preset", "ultrafast", "-x265-params", "log-level=error:bframes=0:keyint=60:min-keyint=60:scenecut=0", "-crf", "20", "-tag:v", "hvc1"], aac)
    film(folder / "quiet.mp4", 6, 30, (640, 360), [*PHONE, "-g", "30"])
    film(folder / "late.mp4", 10, 30, (640, 360), [*PHONE, "-g", "300"], aac, late=1.0, heard=6)
    film(folder / "round.mp4", 6, 30, (640, 360), [*PHONE, "-g", "30"], ["-c:a", "aac", "-b:a", "320k"], channels=6)
    film(folder / "vp8.webm", 6, 30, (640, 360), ["-c:v", "libvpx", "-deadline", "realtime", "-cpu-used", "8", "-b:v", "3M", "-g", "60"], ["-c:a", "libopus"])
    for turn in (0, 180, 270): film(folder / f"turn{turn}.mp4", 4, 30, (854, 480), [*PHONE, "-g", "30"], aac, turn=turn)
    film(folder / "fullhd.mp4", 30, 30, (1920, 1080), ["-c:v", "libx264", "-preset", "ultrafast", "-bf", "0", "-g", "30", "-b:v", "17M"], aac)

def about(path):
    d = json.loads(run("ffprobe", "-v", "error", "-show_streams", "-show_format", "-of", "json", str(path), capture_output=True, text=True).stdout)
    v = next(s for s in d["streams"] if s["codec_type"] == "video"); a = [s for s in d["streams"] if s["codec_type"] == "audio"]
    turn = next((int(x["rotation"]) for x in v.get("side_data_list", []) if "rotation" in x), 0) % 360
    return dict(size=(v["width"], v["height"]), codec=v["codec_name"], turn=turn, seconds=float(d["format"]["duration"]), video=float(v.get("duration") or 0), sound=a[0]["codec_name"] if a else None, rate=int(d["format"]["bit_rate"]))

def upright(path, numbers):
    """These pictures of a film as a person sees them, in grey, at full size."""
    i = about(path); w, h = i["size"] if i["turn"] % 180 == 0 else i["size"][::-1]
    raw = run("ffmpeg", "-v", "error", "-i", str(path), "-map", "0:v:0", "-vf", "select='" + "+".join(f"eq(n,{n})" for n in numbers) + "'", "-fps_mode", "passthrough", "-pix_fmt", "gray", "-f", "rawvideo", "-", capture_output=True).stdout
    return np.frombuffer(raw, np.uint8).reshape(-1, h, w).astype(int)

def read(path):
    """[(time, number of the picture)], and the sound as [(time, moment of the original it comes from)]."""
    d = json.loads(run("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "frame=best_effort_timestamp_time", "-of", "json", str(path), capture_output=True, text=True).stdout)
    times = [float(f["best_effort_timestamp_time"]) for f in d["frames"]]
    i = about(path); w, h = i["size"]
    raw = run("ffmpeg", "-v", "error", "-noautorotate", "-i", str(path), "-map", "0:v:0", "-fps_mode", "passthrough", "-vf", "scale=320:180", "-pix_fmt", "gray", "-f", "rawvideo", "-", capture_output=True).stdout
    shown = np.frombuffer(raw, np.uint8).reshape(-1, 180, 320)
    seen = list(zip(times, map(number, shown))); assert len(times) == len(shown), (len(times), len(shown))
    if not i["sound"]: return seen, []
    hz = 48000; n = 2048
    pcm = np.frombuffer(run("ffmpeg", "-v", "error", "-i", str(path), "-map", "0:a:0", "-af", "aresample=async=1:first_pts=0", "-ac", "1", "-ar", str(hz), "-f", "f32le", "-", capture_output=True).stdout, np.float32)
    heard = []
    for at in range(0, len(pcm) - n, hz // 20):
        piece = pcm[at:at + n]
        if np.sqrt((piece ** 2).mean()) < .02: heard.append(((at + n / 2) / hz, None)); continue
        s = np.abs(np.fft.rfft(piece * np.hanning(n), 4 * n)); heard.append(((at + n / 2) / hz, (s.argmax() * hz / (4 * n) - LOW) / SLOPE))
    return seen, heard

if __name__ == "__main__": make(sys.argv[1])
