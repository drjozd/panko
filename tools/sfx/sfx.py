"""
Panko's first-run sound effects, synthesised from scratch (no samples), so they are Panko's own.
Run: python3 sfx.py <out_dir>   -> writes 44.1 kHz mono WAVs; encode to .ogg with ffmpeg afterwards.
"""
import sys, wave, os
import numpy as np

SR = 44100
rng = np.random.default_rng(7)


def t(sec):
    return np.arange(int(SR * sec)) / SR


def env_adsr(n, a, d, s, r, sus_level=0.6):
    a, d, r = int(a * SR), int(d * SR), int(r * SR)
    s = max(0, n - a - d - r)
    e = np.concatenate([np.linspace(0, 1, a, endpoint=False), np.linspace(1, sus_level, d, endpoint=False),
                        np.full(s, sus_level), np.linspace(sus_level, 0, r)])
    return np.pad(e, (0, max(0, n - len(e))))[:n]


def one_pole_lp(x, cutoff):
    a = np.exp(-2 * np.pi * cutoff / SR)
    y = np.zeros_like(x)
    acc = 0.0
    for i, v in enumerate(x):
        acc = (1 - a) * v + a * acc
        y[i] = acc
    return y


def bandpass(x, lo, hi):
    """Crude FFT band-pass with soft edges."""
    X = np.fft.rfft(x)
    f = np.fft.rfftfreq(len(x), 1 / SR)
    w = 1 / (1 + ((lo / np.maximum(f, 1)) ** 4)) * 1 / (1 + (f / hi) ** 4)
    return np.fft.irfft(X * w, len(x))


def bell(freq, dur, bright=1.0, decay=3.0):
    """A soft glockenspiel-like bell: a sine fundamental plus the bar's upper partials (2.76x, 5.40x), which fade
    much faster, so the attack sparkles and the tail is pure."""
    x = t(dur)
    s = np.sin(2 * np.pi * freq * x) * np.exp(-x * decay)
    for ratio, g, k in ((2.756, 0.45, 3.2), (5.404, 0.22, 6.0), (4.0, 0.08, 2.0)):
        if freq * ratio < SR / 2 - 1000:
            s += bright * g * np.sin(2 * np.pi * freq * ratio * x) * np.exp(-x * decay * k)
    return s * np.minimum(1, x / 0.003)


def place(buf, sig, at, gain=1.0):
    i = int(at * SR)
    end = min(len(buf), i + len(sig))
    buf[i:end] += sig[: end - i] * gain


def room(x, taps=((0.031, 0.35), (0.047, 0.28), (0.071, 0.22), (0.113, 0.16), (0.173, 0.11), (0.241, 0.07))):
    """A small, soft room: a few early reflections, lowpassed."""
    y = x.copy()
    for d, g in taps:
        n = int(d * SR)
        y[n:] += x[:-n] * g
    return y


def norm(x, peak=0.89):
    x = x - np.mean(x)
    return x / (np.max(np.abs(x)) + 1e-9) * peak


def fade(x, ms=8):
    n = int(SR * ms / 1000)
    x[:n] *= np.linspace(0, 1, n)
    x[-n:] *= np.linspace(1, 0, n)
    return x


# ---- sounds ------------------------------------------------------------------------------------

def spray():
    """Shake-shake, then a short spray-can psssht that opens up and trails off."""
    dur = 1.25
    buf = np.zeros(int(SR * dur))
    # two rattles of the mixing ball: short, metallic clicks
    for at in (0.0, 0.11):
        n = int(0.05 * SR)
        k = rng.standard_normal(n) * np.exp(-np.arange(n) / (0.006 * SR))
        k = bandpass(k, 2500, 7000) + 0.5 * np.sin(2 * np.pi * 3100 * np.arange(n) / SR) * np.exp(-np.arange(n) / (0.01 * SR))
        place(buf, k, at, 0.55)
    # the spray: white noise, band-limited, with a quick swell and a sweep up as the nozzle opens
    n = int(0.95 * SR)
    noise = rng.standard_normal(n)
    hiss = bandpass(noise, 3500, 11000)
    shaped = env_adsr(n, 0.05, 0.2, 0, 0.45, sus_level=0.7)
    hiss *= shaped
    # a gentle flutter, like a hand moving the can
    hiss *= 1 + 0.18 * np.sin(2 * np.pi * 7 * np.arange(n) / SR)
    place(buf, hiss, 0.24, 0.9)
    return fade(norm(buf, 0.7))


def pop():
    """A round, bubbly pop: pitch drops fast, a click on top."""
    dur = 0.16
    x = t(dur)
    f = 260 + 820 * np.exp(-x * 45)
    phase = 2 * np.pi * np.cumsum(f) / SR
    s = np.sin(phase) * np.exp(-x * 30) * np.minimum(1, x / 0.002)
    click = rng.standard_normal(len(x)) * np.exp(-x * 900) * 0.25
    return fade(norm(s + click, 0.8), 3)


def chime():
    """The reveal: a sparkly E-major arpeggio of soft bells, a warm pad underneath, and a few high glints."""
    dur = 2.4
    buf = np.zeros(int(SR * dur))
    notes = [659.25, 830.61, 987.77, 1318.51]  # E5 G#5 B5 E6
    for i, f in enumerate(notes):
        place(buf, bell(f, 1.8, bright=0.8, decay=2.6), 0.0 + i * 0.085, 0.55)
    # glints: very high, very short bells
    for at, f in ((0.38, 2637.0), (0.52, 3135.96), (0.66, 3951.07), (0.83, 2637.0)):
        place(buf, bell(f, 0.5, bright=0.3, decay=9), at, 0.18)
    # pad: soft saw-ish chord, lowpassed, swells in and out
    x = t(dur)
    pad = sum(np.sin(2 * np.pi * f * x) + 0.3 * np.sin(2 * np.pi * 2 * f * x) for f in (164.81, 246.94, 329.63, 415.30))
    pad *= env_adsr(len(x), 0.35, 0.3, 0, 1.2, sus_level=0.6) * 0.12
    buf += pad
    return fade(norm(room(buf), 0.85), 20)


def tap():
    """A soft wooden tick for Next."""
    dur = 0.09
    x = t(dur)
    s = np.sin(2 * np.pi * 1450 * x) * np.exp(-x * 90) + 0.5 * np.sin(2 * np.pi * 2380 * x) * np.exp(-x * 140)
    s += rng.standard_normal(len(x)) * np.exp(-x * 1200) * 0.2
    return fade(norm(s, 0.45), 2)


def found():
    """Ring found: two bright bells, up a fifth."""
    dur = 1.3
    buf = np.zeros(int(SR * dur))
    place(buf, bell(1046.5, 1.0, 0.7, 3.5), 0.0, 0.6)   # C6
    place(buf, bell(1567.98, 1.1, 0.7, 3.0), 0.12, 0.7)  # G6
    return fade(norm(room(buf), 0.8), 15)


def done():
    """All set: a quick rising run that lands on a chord, with a sparkle tail."""
    dur = 2.2
    buf = np.zeros(int(SR * dur))
    run = [523.25, 659.25, 783.99, 1046.5]  # C5 E5 G5 C6
    for i, f in enumerate(run):
        place(buf, bell(f, 0.9, 0.6, 4.5), i * 0.07, 0.45)
    for f in (1046.5, 1318.51, 1567.98):
        place(buf, bell(f, 1.8, 0.9, 2.2), 0.32, 0.4)
    for i in range(10):
        place(buf, bell(float(rng.uniform(2600, 4800)), 0.35, 0.2, 12), 0.38 + i * 0.07 + rng.uniform(0, 0.03), 0.12)
    return fade(norm(room(buf), 0.85), 20)


def write(path, x):
    pcm = (np.clip(x, -1, 1) * 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm.tobytes())


if __name__ == "__main__":
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    for name, fn in (("sfx_spray", spray), ("sfx_pop", pop), ("sfx_chime", chime), ("sfx_tap", tap), ("sfx_found", found), ("sfx_done", done)):
        write(os.path.join(out, name + ".wav"), fn())
        print(name)
