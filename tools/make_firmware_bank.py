#!/usr/bin/env python3
"""Burger Studio: the built-in sounds of Drum X and Drumx stem, as audio for the app's library (VACUUM needs them).

    make_firmware_bank.py OUT_DIR KOTLIN_OUT  NAME=sounds_data.h  [NAME=sounds_data.h ...]

Reads each firmware's generated sounds_data.h (IMA ADPCM: the standard's tables, low nibble first, from predictor 0
and step index 0; or 16-bit PCM for a single cycle), decodes every sound, and for each one that STACK 4.x did not
have writes a FLAC into OUT_DIR. A sound with the same name and the same audio in two firmwares is one file; with the
same name and other audio, one file per firmware (the firmware's tag in the file name). KOTLIN_OUT gets the lines
for StackSounds.FIRMWARE_MAP: firmware tag -> name -> file, semitones, stand-in flag.
Audio only, as the firmwares' own sounds are (their licences: each firmware's SOUNDS.md).
"""
import hashlib, math, os, re, subprocess, sys, wave
import numpy as np

STEP = [7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97,
        107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871,
        5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623,
        27086, 29794, 32767]
INDEX = [-1, -1, -1, -1, 2, 4, 6, 8]
SF = {"SF_LOOP": 1, "SF_DRUM": 2, "SF_PCM": 4}


def ima(data, n):
    pred, idx, out = 0, 0, np.zeros(n, dtype=np.int32)
    for i in range(n):
        b = data[i >> 1]
        code = (b >> 4) & 15 if i & 1 else b & 15
        step = STEP[idx]
        d = step >> 3
        if code & 4: d += step
        if code & 2: d += step >> 1
        if code & 1: d += step >> 2
        pred += -d if code & 8 else d
        pred = max(-32768, min(32767, pred))
        idx = max(0, min(88, idx + INDEX[code & 7]))
        out[i] = pred
    return out


def parse(path):
    txt = open(path).read()
    arrays = {}
    for m in re.finditer(r"static const (uint8_t|int16_t) (SND_\d+)\[\d+\] = \{([^}]*)\};", txt):
        arrays[m.group(2)] = (m.group(1), [int(x) for x in m.group(3).replace("\n", " ").split(",") if x.strip()])
    out = []
    for m in re.finditer(r'\{"([^"]+)", (SND_\d+), (\d+)u, (\d+)u, (\d+)u, ([\d.]+)f, ([\d.]+)f, ([A-Z_|0-9 ]+), CAT_(\w+),', txt):
        name, snd, n, ls, le, rate, hz, fl, cat = m.groups()
        flags = 0
        for f in fl.split("|"):
            f = f.strip()
            flags |= SF[f] if f in SF else int(f)
        kind, d = arrays[snd]
        n = int(n)
        if flags & 4:
            if kind == "int16_t":
                pcm = np.array(d[:n], dtype=np.int32)
            else:
                pcm = np.array([(d[2 * i] | d[2 * i + 1] << 8) for i in range(n)], dtype=np.int32)
                pcm = np.where(pcm >= 32768, pcm - 65536, pcm)
        else:
            pcm = ima(d, n)
        out.append(dict(name=name, rate=int(float(rate)), hz=float(hz), flags=flags, cat=cat, pcm=pcm.astype(np.int16)))
    return out


def title(s):
    return " ".join(w if w.isdigit() else w.capitalize() for w in s.split())


def main():
    out_dir, kt = sys.argv[1], sys.argv[2]
    srcs = [a.split("=", 1) for a in sys.argv[3:]]
    stack_names = set(l.strip() for l in open(os.path.join(os.path.dirname(__file__), "stack_names.txt")))
    os.makedirs(out_dir, exist_ok=True)
    seen = {}      # name -> {sha: file}
    rows = {}      # tag -> [(name, file, semis)]
    for tag, path in srcs:
        rows[tag] = []
        for s in parse(path):
            if s["name"] in stack_names:
                continue
            sha = hashlib.sha1(s["pcm"].tobytes() + str(s["rate"]).encode()).hexdigest()
            by = seen.setdefault(s["name"], {})
            if sha in by:
                fn = by[sha]
            else:
                base = title(s["name"])
                fn = "Fw " + base + ("" if not by else " " + tag) + ".wav"
                by[sha] = fn
                wp = os.path.join(out_dir, fn)
                # the app plays a file at a whole number of semitones; what is left over (REESE's 65.0 Hz is 0.1
                # of one) is put into the file by telling its rate a little differently, so every sound sounds as
                # the firmware's does. The app's assets are 44.1 kHz (MakerBank writes them as such).
                ex = 12 * math.log2(261.626 / s["hz"])
                res = 0.0 if s["flags"] & 2 else ex - round(ex)
                with wave.open(wp, "wb") as w:
                    w.setnchannels(1); w.setsampwidth(2); w.setframerate(int(round(s["rate"] * 2 ** (res / 12))))
                    w.writeframes(s["pcm"].tobytes())
                subprocess.check_call(["ffmpeg", "-loglevel", "error", "-y", "-i", wp, "-ar", "44100",
                                       "-compression_level", "8", wp[:-4] + ".flac"])
                os.remove(wp)
            drum = bool(s["flags"] & 2)
            semis = 0 if drum else int(round(12 * math.log2(261.626 / s["hz"])))
            rows[tag].append((s["name"], fn.replace(".wav", ".wav"), semis, drum, s["hz"]))
    flat = {}
    for tag, rs in rows.items():
        for name, fn, semis, drum, hz in rs:
            if name in flat and flat[name] != (fn, semis):
                sys.exit("same name, other file: " + name)
            flat[name] = (fn, semis)
    with open(kt, "w") as f:
        for name, (fn, semis) in sorted(flat.items()):
            f.write(f'        "{name}" to Snd("{fn}", {semis}, false),\n')
    for tag, rs in rows.items():
        print(tag, len(rs), "sounds not in STACK")
    print(len(seen), "distinct names;", sum(len(v) for v in seen.values()), "files")


main()
