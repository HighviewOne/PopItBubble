# tools

`generate_banner.py` draws `docs/assets/banner.png` for the README. It requires
Python 3, Pillow (`pip install pillow`) and the DejaVu Sans Bold font at
`/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf`.

Run it from the repository root, since the output path is relative to it:

```bash
python3 tools/generate_banner.py
```

The other images in `docs/assets/` (`screenshot.png`, `challenge_neon.png`,
`demo.gif`) are captures of the real app on a 1080×2340 phone, made with
`adb exec-out screencap -p` and `adb shell screenrecord`, with the status and
navigation bars cropped out.
