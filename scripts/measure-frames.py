#!/usr/bin/env python3
"""Measures the frames of a rendered sequence: the same numbers the shot is judged on.

The tests report a frame's mean luminance and its peak-to-peak spread over a 24x24 sampled
grid; this repeats that definition so a frame taken out of the assembled MP4 can be quoted
against the same floor. It also measures the figure's torso, which is the surface the
garment-colour note was about: a fixed window over the chest, reported as a median so one
bright edge cannot move it.

  python3 scripts/measure-frames.py frame1.png frame2.png ...
"""

import sys

from PIL import Image
import numpy as np

GRID = 24
# The torso window, in pixels, on a 1920x1080 frame from the test sequence: the chest of the
# figure as it stands at 1.6 s of the house shot. It is fixed on purpose - the before and
# after numbers have to come from the same pixels.
TORSO = (1230, 420, 1350, 570)


def stats(path):
    image = np.asarray(Image.open(path).convert('RGB')).astype(float)
    height, width, _ = image.shape
    luma = 0.2126 * image[:, :, 0] + 0.7152 * image[:, :, 1] + 0.0722 * image[:, :, 2]
    step_x = max(width // GRID, 1)
    step_y = max(height // GRID, 1)
    grid = luma[::step_y, ::step_x]
    mean = float(grid.mean())
    spread = float(grid.max() - grid.min())
    x0, y0, x1, y1 = TORSO
    patch = image[y0:y1, x0:x1].reshape(-1, 3)
    torso = np.median(patch, axis=0) if patch.size else np.zeros(3)
    return mean, spread, torso


def main():
    for path in sys.argv[1:]:
        mean, spread, torso = stats(path)
        print('%-24s mean %6.1f  spread %6.1f  torso %5.1f/%5.1f/%5.1f'
              % (path.split('/')[-1], mean, spread, torso[0], torso[1], torso[2]))


if __name__ == '__main__':
    main()
