#!/usr/bin/env python3
"""Films scripts/showcase/films/*.txt and compares them with docs/ (see README.md here)."""
import argparse
import atexit
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import urllib.request
from datetime import date, timedelta
from pathlib import Path

from PIL import Image, ImageChops

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
FILMS = HERE / "films"
OUT = ROOT / "build/showcase"
PKG = "eu.bradshaw.seidr.demo"
MUSIC = Path(os.environ.get("SEIDR_SHOWCASE_MUSIC", Path.home() / ".local/share/seidr-clips/music.tar.xz"))
PORT = 14533
BOX = "seidr-showcase"
# Wrapped!'s year: from February the app puts last year's away, so the clip moves on with it.
YEAR = str((date.today() - timedelta(days=31)).year)
IMAGE = "docker.io/deluan/navidrome:latest"
# The Fold's framing on the phone emulator; the crop takes off the status bar and the gesture pill.
SIZE, DENSITY, CROP = "1248x2033", "420", (0, 117, 1248, 1966)
# A 270x400 picture has changed if any 10 px square is off by this much on average (0-255). In a still, nothing
# is over 7 by itself and a missing caption is 18. In a clip, compression and text half a pixel off reach the
# 30s, so only bigger things show: a missing icon is about 45 to 120.
BLOCK, STILL, CLIP = 10, 12, 40
SETTLED = 22  # a film's still when a quarter of a second changes no square by more than this
SEAM = 8  # a loop jumps if its seam is off by this much more than the frames beside it
RESTLESS = 60  # squares a "restless" film may have out of place (6% of it)


NO_MARKS = "FAILED: the film has no start or end marks"


def die(msg):
    sys.exit(f"showcase: {msg}")


def run(*cmd, **kw):
    r = subprocess.run([str(c) for c in cmd], capture_output=True, text=True, **kw)
    if r.returncode:
        die(f"{' '.join(map(str, cmd))[:200]}\n{r.stdout[-1500:]}{r.stderr[-1500:]}")
    return r.stdout


class Film:
    """A script: what the app plays (demo.txt), and what to do with the film here."""

    def __init__(self, path):
        self.name = path.stem
        self.manual = self.still = self.small = self.steady = self.restless = False
        self.loop = None
        self.within = 0.5
        self.steps = []
        for line in path.read_text().splitlines():
            w = line.split()
            if not w or w[0].startswith("#"):
                continue
            if w[0] == "manual":
                self.manual = True
            elif w[0] == "still":
                self.still = True
            elif w[0] == "steady":  # shows nothing an earlier film could have changed
                self.steady = True
            elif w[0] == "restless":  # has bits drifting about that are never in the same place
                self.restless = True
            elif w[0] == "small":  # filmed at the size it's shown, in real time (the visualiser)
                self.small = True
            elif w[0] == "within":  # how many seconds a moment may slip by in a check
                self.within = float(w[1])
            elif w[0] == "loop":  # loop START FADE A:B[,A:B…], in frames
                self.loop = (int(w[1]), int(w[2]), [tuple(map(int, s.split(":"))) for s in w[3].split(",")])
            else:
                self.steps.append(line.strip().replace("YEAR", YEAR))
        self.end = next((float(s.split()[1]) for s in self.steps if s.startswith("end ")), 0)

    @property
    def limit(self):
        return STILL if self.still else CLIP

    @property
    def published(self):
        return ROOT / (f"docs/screenshots/{self.name}.webp" if self.still else f"docs/clips/{self.name}.mp4")


class Phone:
    def __init__(self, shared):
        r = subprocess.run(["android-emu", "serial", "phone"], capture_output=True, text=True)
        running = r.stdout.strip() if r.returncode == 0 else ""
        if running and not shared:
            die("the phone emulator is already running, perhaps for someone else: stop it, or use --shared")
        if not running:
            print("starting the emulator…", flush=True)
            running = run("android-emu", "start", "phone").strip().splitlines()[-1]
            atexit.register(lambda: subprocess.run(["android-emu", "stop", "phone"], capture_output=True))
        self.serial = running
        self.signed_in = False

    def adb(self, *a, **kw):
        return run("adb", "-s", self.serial, *a, **kw)

    def sh(self, cmd, **kw):
        return self.adb("shell", cmd, **kw)

    def prepare(self, apk):
        def restore():
            for c in ("wm size reset", "wm density reset", "settings put system font_scale 1.0",
                      f"am force-stop {PKG}"):
                subprocess.run(["adb", "-s", self.serial, "shell", c], capture_output=True)
            subprocess.run(["adb", "-s", self.serial, "reverse", "--remove", f"tcp:{PORT}"], capture_output=True)
        atexit.register(restore)
        self.adb("install", "-r", apk)
        self.adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
        self.size(SIZE, DENSITY)
        self.sh("settings put system font_scale 1.1; cmd media_session volume --stream 3 --set 0; "
                f"cmd deviceidle whitelist +{PKG}; pm grant {PKG} android.permission.POST_NOTIFICATIONS")
        # Refused, and not asked for: filming mustn't reach the real devices around it.
        for p in ("ACCESS_LOCAL_NETWORK", "BLUETOOTH_SCAN", "BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT"):
            self.sh(f"pm revoke {PKG} android.permission.{p}; pm set-permission-flags {PKG} android.permission.{p} user-set user-fixed")

    def size(self, size, density):
        self.sh(f"wm size {size}; wm density {density}")

    def put(self, name, text):
        self.sh(f"run-as {PKG} sh -c 'mkdir -p files; cat > files/{name}'", input=text)

    def fresh(self):
        """As first installed, but for the visualiser's presets (36 MB)."""
        self.sh(f"am force-stop {PKG}; run-as {PKG} sh -c 'rm -rf files shared_prefs databases cache no_backup/androidx.work*'")
        # Announcements are for whoever had an older version, and would be in every picture of Home.
        self.sh(f"run-as {PKG} sh -c 'mkdir -p shared_prefs; cat > shared_prefs/device.xml'",
                input='<map><long name="firstVersion" value="999999999" /></map>')

    def start(self):
        self.sh(f"am start -W -n {PKG}/eu.bradshaw.seidr.MainActivity")

    def account(self, *args):
        r = subprocess.run([ROOT / "scripts/debug-account.sh", "-s", self.serial, *args, "-"],
                           input="demo\n", capture_output=True, text=True, env={**os.environ, "SEIDR_PKG": PKG})
        if r.returncode:
            die(f"signing in: {r.stdout}{r.stderr}")

    def play(self, steps, seconds):
        self.put("demo.txt", "\n".join(steps) + "\n")
        self.adb("logcat", "-c")
        self.sh(f"am broadcast -a eu.bradshaw.seidr.DEMO -n {PKG}/eu.bradshaw.seidr.DemoReceiver -f 0x20")
        until = time.time() + seconds
        while time.time() < until:
            m = re.search(r"Demo\s*: (DONE|FAILED.*)", self.adb("logcat", "-d", "-s", "Demo:I"))
            if m:
                return None if m[1] == "DONE" else m[1]
            time.sleep(0.4)
        return "FAILED: it never finished"


class Server:
    """A Navidrome of our own, put back to how it began before each film."""

    def __init__(self):
        if not MUSIC.is_file():
            die(f"no music at {MUSIC} (or SEIDR_SHOWCASE_MUSIC)")
        self.dir = Path(tempfile.mkdtemp(prefix="seidr-showcase-"))
        atexit.register(shutil.rmtree, self.dir, True)
        atexit.register(self.stop)
        run("tar", "xJf", MUSIC, "-C", self.dir)
        self.stop()
        # A day's old at most, as Hot goes by when songs were played.
        kept = OUT / "server"
        made = hashlib.sha256((HERE / "library.py").read_bytes() + str(MUSIC.stat().st_mtime_ns).encode() + str(time.time() // 86400).encode()
                              + run("podman", "image", "inspect", "--format", "{{.Id}}", IMAGE).encode()).hexdigest()
        if (kept / "made").is_file() and (kept / "made").read_text() == made:
            shutil.copytree(kept / "clean", self.dir / "clean")
            self.playlists = json.loads((kept / "playlists.json").read_text())
            (self.dir / "data").mkdir()
            return
        (self.dir / "data").mkdir()
        print("filling the music server…", flush=True)
        self.start()
        self.wait_for_songs()
        run(sys.executable, HERE / "library.py", self.url, self.dir / "playlists.json", YEAR, cwd=self.dir)
        self.playlists = json.loads((self.dir / "playlists.json").read_text())
        self.stop()
        shutil.copytree(self.dir / "data", self.dir / "clean")
        shutil.rmtree(kept, ignore_errors=True)
        kept.mkdir()
        shutil.copytree(self.dir / "clean", kept / "clean")
        shutil.copy(self.dir / "playlists.json", kept)
        (kept / "made").write_text(made)

    url = f"http://127.0.0.1:{PORT}"

    def start(self):
        subprocess.run(["podman", "rm", "-f", "-t", "2", BOX], capture_output=True)
        run("podman", "run", "-d", "--rm", "--pull=never", "--name", BOX, "--security-opt", "label=disable",
            "-p", f"127.0.0.1:{PORT}:4533", "-v", f"{self.dir}/data:/data", "-v", f"{self.dir}/music:/music:ro",
            "-e", "ND_DEVAUTOCREATEADMINPASSWORD=demo", "-e", "ND_ENABLEEXTERNALSERVICES=false",
            "-e", "ND_ENABLEINSIGHTSCOLLECTOR=false", IMAGE)
        for _ in range(100):
            try:
                urllib.request.urlopen(self.url + "/ping", timeout=2)
                return
            except OSError:
                time.sleep(0.2)
        die("Navidrome didn't start")

    def wait_for_songs(self):
        q = "u=admin&p=demo&v=1.16.1&c=showcase&f=json"
        for _ in range(200):
            r = json.load(urllib.request.urlopen(f"{self.url}/rest/getScanStatus.view?{q}"))["subsonic-response"]
            s = r.get("scanStatus", {})
            if s.get("count", 0) > 0 and not s.get("scanning"):
                return
            time.sleep(0.3)
        die("Navidrome found no music")

    def stop(self):
        subprocess.run(["podman", "stop", "-t", "3", BOX], capture_output=True)

    def fresh(self):
        self.stop()
        shutil.rmtree(self.dir / "data")
        shutil.copytree(self.dir / "clean", self.dir / "data")
        self.start()


def ready(phone, server, film):
    """Signed in, in red, with Home's playlists in the usual order."""
    phone.sh(f"am force-stop {PKG}")
    if film.steady and phone.signed_in:
        phone.start()
        return
    server.fresh()
    phone.fresh()
    phone.start()
    phone.account("signin", server.url, "demo")
    for kid in ("merry", "pippin"):
        phone.account("add-kid", kid)
    order = [server.playlists[n] for n in ("Rock Favorites", "Morning Mix")] + ["loved"] + \
        [server.playlists[n] for n in ("On Repeat", "Chill Mix", "Focus Mix", "Roadtrip", "Synthwave")]
    err = phone.play([f"before settings red {YEAR}", "before plays " + " ".join(order),
                      "before tap Library", "before tap \"Rock Favorites\"", "before tap \"Play in order\"", "before sleep 1", "before pause"], 30)
    if err:
        die(f"setting up: {err}")
    phone.sh(f"am force-stop {PKG}")
    phone.start()
    phone.signed_in = True


def frames(path, size, fps=None, start=0.0, count=None):
    """A film's frames, scaled, as pictures."""
    vf = (f"fps={fps}," if fps else "") + f"scale={size[0]}:{size[1]}:flags=area,format=rgb24"
    cmd = ["ffmpeg", "-v", "error", "-ss", str(start), "-i", str(path), "-vf", vf]
    if count:
        cmd += ["-frames:v", str(count)]
    data = subprocess.run(cmd + ["-f", "rawvideo", "-"], capture_output=True, check=True).stdout
    n = size[0] * size[1] * 3
    return [Image.frombytes("RGB", size, data[i:i + n]) for i in range(0, len(data) - n + 1, n)]


def difference(a, b, ignore=0):
    """How far apart two pictures are where they differ most (but for the worst [ignore] squares): a square's average, 0-255."""
    r, g, b_ = ImageChops.difference(a, b).split()
    d = ImageChops.lighter(ImageChops.lighter(r, g), b_)
    return sorted(d.resize((d.width // BLOCK, d.height // BLOCK), Image.BOX).tobytes())[-1 - ignore]


def side_by_side(old, new, path):
    s = Image.new("RGB", (old.width * 2 + 12, old.height), "white")
    s.paste(old, (0, 0))
    s.paste(new, (old.width + 12, 0))
    s.save(path)


def shoot(phone, film):
    err = phone.play(film.steps, 90)
    if err:
        return err, None
    raw = OUT / f"{film.name}.raw.png"
    with open(raw, "wb") as f:
        subprocess.run(["adb", "-s", phone.serial, "exec-out", "screencap", "-p"], stdout=f, check=True)
    out = OUT / f"{film.name}.png"
    Image.open(raw).convert("RGB").crop(CROP).resize((1080, 1600), Image.LANCZOS).save(out)
    raw.unlink()
    return None, out


def record(phone, film, slow):
    """Films it [slow] times slower, and speeds it back up to 60 fps."""
    before = [s for s in film.steps if s.split()[0] in ("before", "presets")]
    steps = [f"slow {slow}"] + [s for s in film.steps if s not in before]
    err = phone.play(before, 90)
    if err:
        return err, None
    if film.small:
        phone.size("624x1060", "210")
        time.sleep(3)
    scales = ("animator_duration_scale", "transition_animation_scale", "window_animation_scale")
    limit = int(slow * film.end + 15)
    try:
        phone.sh("; ".join(f"settings put global {k} {slow}" for k in scales))
        rec = subprocess.Popen(["adb", "-s", phone.serial, "shell",
                                f"screenrecord --bit-rate 100000000 --time-limit {limit} /sdcard/showcase.mp4"])
        time.sleep(2)
        err = phone.play(steps, limit + 5)
        time.sleep(0.5)
        subprocess.run(["adb", "-s", phone.serial, "shell", "pkill -INT screenrecord"], capture_output=True)
        rec.wait(20)
    finally:
        phone.sh("; ".join(f"settings put global {k} 1" for k in scales))
        if film.small:
            phone.size(SIZE, DENSITY)
    if err:
        return err, None
    raw = OUT / f"{film.name}.raw.mp4"
    phone.adb("pull", "/sdcard/showcase.mp4", raw)
    phone.sh("rm /sdcard/showcase.mp4")
    return retime(film, raw, slow)


def retime(film, raw, slow):
    pts = [float(x.strip(",")) for x in run("ffprobe", "-v", "error", "-select_streams", "v", "-show_entries",
                                             "frame=pts_time", "-of", "csv=p=0", raw).split()]
    w = 624 if film.small else 1248
    px = subprocess.run(["ffmpeg", "-v", "error", "-i", raw, "-fps_mode", "passthrough", "-vf",
                         f"crop=16:16:{w // 2}:20,scale=1:1,format=rgb24", "-f", "rawvideo", "-"],
                        capture_output=True, check=True).stdout
    # Between the two magenta flashes.
    mag = [px[i] > 200 and px[i + 1] < 60 and px[i + 2] > 200 for i in range(0, len(px), 3)]
    try:
        first = mag.index(False, mag.index(True))
        last = mag.index(True, first)
    except ValueError:
        return NO_MARKS, None
    # A late frame among prompt ones is a stutter. (A long gap is only a still screen: nothing's recorded then.)
    gaps = [(b - a) / slow * 60 for a, b in zip(pts[first:last], pts[first + 1:last + 1])]
    late = sum(1.6 < g < 5 and p < 1.3 and n < 1.3 for p, g, n in zip(gaps, gaps[1:], gaps[2:]))
    crop = "624:924:0:90" if film.small else "1248:1849:0:117:exact=1"
    size = "540:800" if film.small or slow == 1 else "1080:1600"
    full = OUT / f"{film.name}.full.mkv"
    run("ffmpeg", "-v", "error", "-y", "-i", raw, "-vf",
        f"trim=start={pts[first] - 0.0005},setpts=(PTS-{pts[first]}/TB)/{slow},fps=60:start_time=0,format=gbrp,"
        f"crop={crop},scale={size}:flags=lanczos", "-frames:v", round(film.end * 60), "-c:v", "ffv1", full)
    raw.unlink()
    out = OUT / f"{film.name}.mkv"
    if film.loop:
        join(full, out, *film.loop)
        full.unlink()
    else:
        full.replace(out)
    if slow > 1 and late:
        print(f"  {film.name}: {late} late frames; film it again if it stutters")
    return None, out


def join(src, out, start, fade, parts):
    """Joins frame ranges with crossfades, the last into the first, then begins at frame [start]."""
    cuts = []
    for j, (a, b) in enumerate(parts):
        na = parts[(j + 1) % len(parts)][0]
        cuts += [(a + fade, b - fade), (b - fade, b), (na, na + fade)]
    f = [f"[0]split={len(cuts)}" + "".join(f"[s{x}]" for x in range(len(cuts)))]
    f += [f"[s{x}]trim=start_frame={a}:end_frame={b},setpts=PTS-STARTPTS,fps=60[c{x}]" for x, (a, b) in enumerate(cuts)]
    order = []
    for j in range(len(parts)):
        f.append(f"[c{3 * j + 1}][c{3 * j + 2}]blend=all_expr='A+(B-A)*(N+1)/{fade + 1}'[x{j}]")
        order += [f"[c{3 * j}]", f"[x{j}]"]
    f.append("".join(order) + f"concat=n={len(order)}" + (",split[p][q]" if start else "[v]"))
    if start:
        f += [f"[p]trim=start_frame={start},setpts=PTS-STARTPTS[p1]", f"[q]trim=end_frame={start},setpts=PTS-STARTPTS[q1]",
              "[p1][q1]concat=n=2,fps=60[v]"]
    run("ffmpeg", "-v", "error", "-y", "-i", src, "-filter_complex", ";".join(f), "-map", "[v]", "-c:v", "ffv1", out)


def seam(film, new):
    """Clips play round and round: the last frame has to run into the first, as any two in a row do. What's wrong, or None."""
    n = int(run("ffprobe", "-v", "error", "-count_packets", "-select_streams", "v", "-show_entries", "stream=nb_read_packets",
                "-of", "csv=p=0", new).strip().strip(","))
    size = (270, 400)
    first = frames(new, size, count=4)
    last = frames(new, size, start=(n - 4) / 60 - 0.004)[-4:]
    usual = max(difference(a, b) for f in (first, last) for a, b in zip(f, f[1:]))
    jump = difference(last[-1], first[0])
    if jump <= usual + SEAM:
        return None
    path = OUT / f"{film.name}-seam.png"
    side_by_side(last[-1], first[0], path)
    return f"FAILED: it doesn't loop: the end jumps to the start by {jump}, where frames there move by {usual} (last and first in {path})"


def compare(film, new):
    """How much it differs from what's published, with the worst moment side by side."""
    old = film.published
    if not old.is_file():
        return None
    size = (270, 400)
    diff = OUT / f"{film.name}-changed.png"
    diff.unlink(missing_ok=True)
    if film.still:
        a, b = (Image.open(p).convert("RGB").resize(size, Image.BOX) for p in (old, new))
        worst, pair = difference(a, b), (a, b)
    else:
        # Four moments a second, but only settled ones: how far through a fade or a scroll a frame falls differs
        # every time. Each is looked for a little either side, as a tap can land early or late.
        olds, news = frames(old, size, fps=12), frames(new, size, fps=24)
        moving = {i: max(difference(olds[i], olds[(i + k) % len(olds)]) for k in (-3, -1, 1, 3)) for i in range(0, len(olds), 3)}
        calm = [i for i in moving if moving[i] < SETTLED]
        if len(calm) < 8:  # it never stops (lyrics): the calmest will do
            calm = sorted(moving, key=moving.get)[:8]
        worst, pair = 0, None
        for i in calm:
            a = olds[i]
            d, b = 256, None
            for k in sorted(range(-round(film.within * 24), round(film.within * 24) + 1), key=abs):
                c = news[(i * 2 + k) % len(news)]
                if (e := difference(a, c, RESTLESS if film.restless else 0)) < d:
                    d, b = e, c
                if d < film.limit // 4:
                    break
            if d > worst:
                worst, pair = d, (a, b)
            if worst >= film.limit * 2:
                break  # no doubt about it
        length = [float(run("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", p)) for p in (old, new)]
        if abs(length[0] - length[1]) > 0.1:
            worst = 255
    if worst >= film.limit and pair:
        side_by_side(*pair, diff)
    return worst


def publish(film, new):
    if film.still:
        Image.open(new).save(film.published, quality=82, method=6)
        return
    d = film.published.parent
    colour = ["-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-color_range", "tv"]
    scale = "scale=540:800:flags=lanczos,scale=out_color_matrix=bt709:out_range=tv"
    crf = (40, 26) if film.manual else (30, 20)
    ff = ["ffmpeg", "-v", "error", "-y", "-i", str(new)]
    jobs = [
        ff + ["-vf", scale + ",format=yuv420p", *colour, "-c:v", "libx264", "-preset", "veryslow", "-crf", str(crf[1]),
              "-movflags", "+faststart", "-an", str(d / f"{film.name}.mp4")],
        ff + ["-vf", scale + ",format=yuv420p10le", *colour, "-c:v", "libsvtav1", "-preset", "3", "-crf", str(crf[0]),
              "-g", "600", "-movflags", "+faststart", "-an", str(d / f"{film.name}.av1.mp4")],
        ff + ["-frames:v", "1", "-vf", "scale=540:800:flags=lanczos,format=yuv420p", "-c:v", "libwebp", "-quality", "85",
              str(d / f"{film.name}.webp")],
    ]
    for p in [subprocess.Popen(j, stderr=subprocess.PIPE, text=True) for j in jobs]:
        err = p.communicate()[1]
        if p.returncode:
            die(f"encoding {film.name}: {err[-800:]}")
    if film.manual:  # the clips play by themselves, so nothing may flash
        print("  " + run(sys.executable, HERE / "flash.py", d / f"{film.name}.mp4").strip())


def main():
    films = {p.stem: Film(p) for p in sorted(FILMS.glob("*.txt"))}
    ap = argparse.ArgumentParser(description="Checks the README's stills and the website's clips against the app.")
    ap.add_argument("names", nargs="*", metavar="NAME", help=", ".join(films))
    ap.add_argument("--update", action="store_true", help="put new ones in docs/: those that changed, or those named")
    ap.add_argument("--no-build", action="store_true", help="use the last build")
    ap.add_argument("--shared", action="store_true", help="use the phone emulator even if it's already running")
    a = ap.parse_args()
    if unknown := set(a.names) - set(films):
        die(f"no such film: {', '.join(unknown)}")
    todo = [films[n] for n in a.names] or [f for f in films.values() if not f.manual]
    OUT.mkdir(parents=True, exist_ok=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))  # so what's cleaned up at exit still is

    apk = OUT / "app/outputs/apk/debug/app-debug.apk"
    if not a.no_build:
        print("building…", flush=True)
        cmd = "./gradlew --console=plain -q :app:assembleDebug -Pseidr.demo"
        if shutil.which("java"):
            run("bash", "-c", cmd, cwd=ROOT)
        else:
            run("distrobox", "enter", "androidbuild", "--", "bash", "-c", f"export ANDROID_HOME=$HOME/.android-sdk; {cmd}", cwd=ROOT)
    server = Server()
    phone = Phone(a.shared)
    phone.prepare(apk)

    changed, failed = [], []
    for film in todo:
        t = time.time()
        # A check needn't be smooth, so it films in real time; what's published is filmed four times slower.
        final = a.update and (a.names or film.manual)
        for slow in ([1] if film.small else [4] if final else [1, 4] if a.update else [1]):
            ready(phone, server, film)
            err, new = shoot(phone, film) if film.still else record(phone, film, slow)
            if err == NO_MARKS:  # the recorder started late: a busy computer, not the app
                ready(phone, server, film)
                err, new = record(phone, film, slow)
            if not err and not film.still:
                err = seam(film, new)
            if err:
                break
            d = None if film.manual else compare(film, new)
            if d is not None and d < film.limit and not a.names:
                break
            if film.still:
                break
        if err:
            failed.append(film.name)
            print(f"✗ {film.name}: {err}", flush=True)
            continue
        is_changed = d is None or d >= film.limit
        say = "by eye only" if film.manual else "not published yet" if d is None else f"changed ({d})" if is_changed else f"the same ({d})"
        if a.update and (a.names or is_changed):
            publish(film, new)
            say += ", updated"
        elif is_changed and not film.manual:
            changed.append(film.name)
            if d is not None:
                say += f": old and new in {OUT / (film.name + '-changed.png')}"
        print(f"{'•' if is_changed else '✓'} {film.name}: {say} [{time.time() - t:.0f}s]", flush=True)
    if not a.names:
        shown = {p.stem for d in ("screenshots", "clips") for p in (ROOT / "docs" / d).glob("*.webp")}
        by_eye = sorted({f.name for f in films.values() if f.manual} | shown - set(films))
        print(f"Not checked, so look at them yourself: {', '.join(by_eye)}")
    if failed:
        print("Failed: the app has probably changed under the script, or a loop no longer meets. Fix scripts/showcase/films/NAME.txt.")
    if changed:
        print(f"To replace them: scripts/showcase.sh --update {' '.join(changed)}")
    sys.exit(2 if failed else 1 if changed else 0)


if __name__ == "__main__":
    main()
