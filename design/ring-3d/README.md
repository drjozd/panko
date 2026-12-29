# The ring, as a 3D model

The pictures of the ring in the app (`app/src/main/res/drawable-nodpi/ring_black.webp`, `ring_silver.webp`,
`ring_rose_gold.webp`) are renders of a model built by `ring.py`, not photos.

The model is a few revolved profiles, in millimetres: the metal shell (flat face, chamfered shoulders), the clear
lining you can see the electronics through, the flexible board with its parts, the sensor (two green lights, one red,
a photodiode between them) and the curved battery. Proportions come from the Large black ring (about 21 mm inside,
8 mm wide, 2.6 mm thick). The layout of the parts on the board is a fair likeness, not a survey of the real board.

To make the pictures again, and a `panko-ring.glb` you can open in any 3D viewer:

    pip install bpy pillow
    python3 ring.py out 640 200

Then crop each `out/ring_<colour>.png` to the square (40, 53)–(600, 613), scale to 512 px and save as WebP.
