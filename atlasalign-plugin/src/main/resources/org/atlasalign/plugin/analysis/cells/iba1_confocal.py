"""Reproduce the original Leica Iba1 starter on a native nuclear/marker channel pair."""
import csv
import json
from pathlib import Path
import sys

import numpy as np
from scipy import ndimage as ndi
from skimage.morphology import h_maxima
from skimage.segmentation import watershed


def cells(image, pitch, model):
    sigma = np.asarray(model['nuclear_smoothing_zyx_um']) / pitch
    smooth = ndi.gaussian_filter(image[:, 0], sigma, output='float32')
    foreground = smooth > model['nuclear_threshold_adu']
    del smooth
    labels, _ = ndi.label(foreground)
    voxel_volume = pitch.prod()
    objects = []
    for group, bounds in enumerate(ndi.find_objects(labels), 1):
        region = labels[bounds] == group
        if region.sum() * voxel_volume < model['min_nuclear_volume_um3']:
            continue
        padded = np.pad(region, 1)
        distance = ndi.distance_transform_edt(padded, sampling=pitch)
        markers, count = ndi.label(h_maxima(distance, model['split_prominence_um']))
        if not count:
            continue
        pieces = watershed(-distance, markers, mask=padded)[1:-1, 1:-1, 1:-1]
        for piece, box in enumerate(ndi.find_objects(pieces), 1):
            local = pieces[box] == piece
            if local.sum() * voxel_volume < model['min_nuclear_volume_um3']:
                continue
            start = np.array([s.start + b.start for s, b in zip(bounds, box)])
            pos = np.column_stack(np.where(local)) + start
            z, y, x = pos.T
            signal = image[z, 1, y, x].astype(float)
            score = float(np.percentile(signal, 75))
            if score < model['iba1_count_threshold_adu']:
                continue
            z, y, x = np.average(pos, axis=0, weights=np.clip(signal, 1, max(1, score)))
            edge = np.any(pos.min(axis=0) == 0) or np.any(pos.max(axis=0) == np.array(foreground.shape) - 1)
            status = 'COUNTED' if score >= model['iba1_strong_threshold_adu'] else 'REVIEW'
            objects.append((status, x, y, z + 1, score, int(edge)))
    return sorted(objects, key=lambda a: (a[0], a[3], a[2], a[1]))


if __name__ == '__main__':
    raw, config, destination, depth, height, width, dz, dy, dx = sys.argv[1:]
    model = json.loads(Path(config).read_text())
    pitch = np.array([float(dz), float(dy), float(dx)])
    fitted = np.asarray(model['spacing_zyx_um'])
    if not np.allclose(pitch, fitted, rtol=.02):
        raise ValueError('This starter requires its original confocal acquisition scale.')
    if np.allclose(pitch, fitted, rtol=1e-6, atol=0):
        pitch = fitted
    img = np.memmap(raw, dtype='<u2', mode='r', shape=(int(depth), 2, int(height), int(width)))
    with open(destination, 'x', newline='') as stream:
        writer = csv.writer(stream)
        writer.writerows(cells(img, pitch, model))
