# First-run sound effects

`app/src/main/res/raw/sfx_*.ogg` are Panko's own sounds, synthesised from scratch by `sfx.py` (no samples, no
third-party audio, nothing to license). To change one, edit its function and rebuild them all:

```
python3 sfx.py wav
for f in wav/*.wav; do ffmpeg -y -i $f -c:a libvorbis -q:a 4 ../../app/src/main/res/raw/$(basename $f .wav).ogg; done
```

| File | Where it plays |
|---|---|
| `sfx_spray` | Intro: the can is shaken, then the P is sprayed on |
| `sfx_pop` | Intro: each letter of "anko" pops up (played a little higher each time) |
| `sfx_chime` | Intro: the wordmark lands |
| `sfx_tap` | Setup: Next |
| `sfx_found` | Setup: the ring connected |
| `sfx_done` | Setup: all set |

The app plays them as interface sounds and stays quiet when the phone is on silent or vibrate.
