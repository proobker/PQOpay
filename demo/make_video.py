"""Builds the 1:30 pqopay demo cut (1920x1080, captions, no audio) from demo/footage and the
hardware clips, following DEMO_SCRIPT.md. Record the voice-over against the result.

    python demo/make_video.py            -> demo/pqopay-demo.mp4

Each segment has a fixed length; a clip longer than its slot is sped up to fit, a shorter
one plays at normal speed and holds its last frame. Needs ffmpeg/ffprobe on PATH (or the
winget Gyan.FFmpeg install).
"""
import glob, json, os, shutil, subprocess, sys

DEMO = os.path.dirname(os.path.abspath(__file__))
FOOT = os.path.join(DEMO, "footage")
BUILD = os.path.join(DEMO, "build")
OUT = os.path.join(DEMO, "pqopay-demo.mp4")
W, H, FPS = 1920, 1080, 30
CREAM, INK, GREEN = "0xF3F0E8", "0x1A1A1A", "0x1F6B4A"

def tool(name):
    found = shutil.which(name)
    if found:
        return found
    hits = glob.glob(os.path.expandvars(
        rf"%LOCALAPPDATA%\Microsoft\WinGet\Packages\Gyan.FFmpeg*\*\bin\{name}.exe"))
    if not hits:
        sys.exit(f"{name} not found")
    return hits[0]

FFMPEG, FFPROBE = tool("ffmpeg"), tool("ffprobe")

def duration(path):
    out = subprocess.run([FFPROBE, "-v", "error", "-show_entries", "format=duration",
                          "-of", "json", path], capture_output=True, text=True, check=True)
    return float(json.loads(out.stdout)["format"]["duration"])

PAY_KEEP = [(6, 22), (68, 108)]

# Segments: (seconds, layout, clips, headline, subline). Clip = (file, start, end or None).
SEGMENTS = [
    (4,  "card",   [], "pqopay", "post-quantum offline pay"),
    (9,  "phone",  [("footage/signup_sita_sita.mp4", 0, None)],
         "New account", "Sita signs up. Her keys\nare made on the phone."),
    (8,  "phone",  [("footage/load_sita.mp4", 0, None)],
         "Add Rs 2,500", "Arrives as signed bonds:\n2 x 1,000 + 1 x 500\nvalid for 30 days"),
    (5,  "phone",  [("footage/signup_hari_hari.mp4", 0, None)],
         "Second phone", "Hari, a shopkeeper,\nsets up too. Balance 0."),
    (4,  "two",    [("footage/offline_sita.mp4", 0, None), ("footage/offline_hari.mp4", 0, None)],
         "Go offline", "Airplane mode\nWi-Fi off\nno network"),
    # pay: keep Hari's request (6-22 s) and scan-to-received (68-108 s); drops the
    # camera-permission prompt a fresh install shows. Same ranges on both, so they stay in sync.
    (26, "two",    [("footage/pay_sita.mp4", PAY_KEEP), ("footage/pay_hari.mp4", PAY_KEEP)],
         "Pay Rs 500 by QR", "Request signed with ML-DSA.\nSita scans and pays.\nHari scans the bond back:\nevery signature checked\noffline."),
    (5,  "tall",   [("IMG_9061.MOV", 2, 7)],
         "PQRelay hub", "ESP32 with its own Wi-Fi.\nNo internet. Stores what\nphones hand it."),
    (5,  "wide",   [("IMG_9063.MOV", 1, 6)],
         "Gateway", "Takes what the hub stores and sends it on to the server"),
    (9,  "phone",  [("footage/relay_hari.mp4", 0, None)],
         "Via relay", "Sealed with ML-KEM-768\n+ X25519. The hub only\ncarries ciphertext."),
    (9,  "phone",  [("footage/online_hari.mp4", 0, None)],
         "Back online", "Sync: already up to date.\nThe server got it from\nthe gateway, not the phone."),
    (6,  "card",   [], "pqopay", "ML-DSA-44 signatures · ML-KEM-768 sealing\n30-day bonds · Android SDK · ESP32 relays"),
]

def text_file(name, text):
    with open(os.path.join(BUILD, name), "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    return name

def fitted(i, seconds, clip, height):
    """ffmpeg input args and a filter chain fitting one clip into `seconds` at `height` px."""
    full = os.path.join(DEMO, clip[0])
    if isinstance(clip[1], list):   # several kept ranges, joined
        ranges = clip[1]
        length = sum(b - a for a, b in ranges)
        keep = "+".join(f"between(t,{a},{b})" for a, b in ranges)
        args = ["-i", full]
        head = f"fps={FPS},select='{keep}',setpts=N/{FPS}/TB,"
    else:
        _, start, end = clip
        length = (end or duration(full)) - start
        args = ["-ss", str(start), "-t", str(length), "-i", full]
        head = "setpts=PTS-STARTPTS,"
    speed = max(length / seconds, 1.0)
    chain = (f"{head}setpts=PTS/{speed:.4f},fps={FPS},scale=-2:{height},"
             f"tpad=stop_mode=clone:stop_duration={seconds}")
    return args, chain

def captions(i, x, y, head, sub, head_size=64, sub_size=36):
    h, s = text_file(f"h{i}.txt", head), text_file(f"s{i}.txt", sub)
    return (f"drawtext=fontfile=bold.ttf:textfile={h}:fontsize={head_size}:fontcolor={INK}:x={x}:y={y},"
            f"drawtext=fontfile=regular.ttf:textfile={s}:fontsize={sub_size}:fontcolor={GREEN}:"
            f"line_spacing=14:x={x}:y={y + head_size + 28}")

def build_segment(i, seconds, layout, clips, head, sub):
    out = f"seg{i:02d}.mp4"
    base = f"color=c={CREAM}:s={W}x{H}:r={FPS}:d={seconds}"
    inputs, graph = ["-f", "lavfi", "-i", base], []
    if layout == "card":
        h, s = text_file(f"h{i}.txt", head), text_file(f"s{i}.txt", sub)
        graph.append(f"[0]drawtext=fontfile=bold.ttf:textfile={h}:fontsize=150:fontcolor={INK}:"
                     f"x=(w-tw)/2:y=h/2-170,"
                     f"drawtext=fontfile=regular.ttf:textfile={s}:fontsize=44:fontcolor={GREEN}:"
                     f"line_spacing=18:x=(w-tw)/2:y=h/2+40[v]")
    elif layout == "phone":
        a, chain = fitted(i, seconds, clips[0], 980)
        inputs += a
        graph.append(f"[1]{chain}[p]")
        graph.append(f"[0][p]overlay=260:50:shortest=0,{captions(i, 900, 360, head, sub)}[v]")
    elif layout == "two":
        for n, clip in enumerate(clips):
            a, chain = fitted(i, seconds, clip, 940)
            inputs += a
            graph.append(f"[{n + 1}]{chain}[p{n}]")
        graph.append(f"[0][p0]overlay=110:70[t];[t][p1]overlay=600:70,"
                     f"{captions(i, 1140, 330, head, sub)}[v]")
    elif layout == "tall":
        a, chain = fitted(i, seconds, clips[0], H)
        inputs += a
        graph.append(f"[1]{chain}[p]")
        graph.append(f"[0][p]overlay=200:0,{captions(i, 960, 380, head, sub)}[v]")
    elif layout == "wide":
        a, chain = fitted(i, seconds, clips[0], H)
        inputs += a
        graph.append(f"[1]{chain},crop={W}:{H}[p]")
        graph.append(f"[0][p]overlay=0:0,drawbox=x=0:y=ih-200:w=iw:h=200:color={CREAM}@0.92:t=fill,"
                     f"{captions(i, 80, H - 175, head, sub, 52, 34)}[v]")
    cmd = [FFMPEG, "-v", "error", "-y", *inputs, "-filter_complex", ";".join(graph),
           "-map", "[v]", "-t", str(seconds), "-r", str(FPS), "-c:v", "libx264", "-preset", "medium",
           "-crf", "20", "-pix_fmt", "yuv420p", "-an", out]
    subprocess.run(cmd, cwd=BUILD, check=True)
    return out

def main():
    os.makedirs(BUILD, exist_ok=True)
    fonts = os.path.join(os.environ.get("WINDIR", r"C:\Windows"), "Fonts")
    shutil.copy(os.path.join(fonts, "segoeuib.ttf"), os.path.join(BUILD, "bold.ttf"))
    shutil.copy(os.path.join(fonts, "segoeui.ttf"), os.path.join(BUILD, "regular.ttf"))
    missing = [c[0] for s in SEGMENTS for c in s[2] if not os.path.exists(os.path.join(DEMO, c[0]))]
    if missing:
        sys.exit("missing footage: " + ", ".join(missing))
    parts, t = [], 0
    for i, seg in enumerate(SEGMENTS):
        print(f"{t // 60}:{t % 60:02d}  {seg[3]}")
        parts.append(build_segment(i, *seg))
        t += seg[0]
    text_file("parts.txt", "".join(f"file '{p}'\n" for p in parts))
    subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "concat", "-safe", "0", "-i", "parts.txt",
                    "-c", "copy", "-movflags", "+faststart", OUT], cwd=BUILD, check=True)
    print(f"{t // 60}:{t % 60:02d}  done -> {OUT} ({duration(OUT):.1f} s)")

if __name__ == "__main__":
    main()
