#!/usr/bin/env python3
"""Genera las plantillas de RANGO (13) y PALO (4) a partir de las 52 cartas de assets/cards.

Por qué: comparar el parche completo (rango+palo) confunde cartas parecidas (6/8, Qs/Qc: correlación
cruzada 0.95-0.97). Separando rango y palo la discriminación mejora de forma drástica.

Uso:  python3 tools/build_templates.py          (requiere opencv-python y numpy)
Salida: app/src/main/assets/templates/rank_<A23456789TJQK>.png  y  suit_<cdhs>.png
"""
import os
import cv2
import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CARDS = os.path.join(ROOT, "app/src/main/assets/cards")
OUT = os.path.join(ROOT, "app/src/main/assets/templates")
SPLIT = 161      # fila que separa rango (arriba) y palo (abajo); franja libre en todas las cartas: y=156..166
MARGIN = 8       # px de fondo alrededor del glifo (necesario para correlación normalizada)


def load_gray(code):
    return cv2.cvtColor(cv2.imread(os.path.join(CARDS, code + ".png")), cv2.COLOR_BGR2GRAY)


def ink_bbox(g):
    """Caja de tinta ignorando motas sueltas (componentes < 8 % de la tinta total)."""
    bg = int(np.percentile(g, 90))
    mask = (np.abs(g.astype(int) - bg) > 60).astype(np.uint8)
    n, _, st, _ = cv2.connectedComponentsWithStats(mask, connectivity=8)
    total = st[1:, 4].sum()
    keep = [i for i in range(1, n) if st[i, 4] >= 0.08 * total]
    x0 = min(st[i, 0] for i in keep); y0 = min(st[i, 1] for i in keep)
    x1 = max(st[i, 0] + st[i, 2] for i in keep); y1 = max(st[i, 1] + st[i, 3] for i in keep)
    return x0, y0, x1, y1


def crop(g):
    x0, y0, x1, y1 = ink_bbox(g)
    h, w = g.shape
    return g[max(0, y0 - MARGIN):min(h, y1 + MARGIN), max(0, x0 - MARGIN):min(w, x1 + MARGIN)]


def main():
    os.makedirs(OUT, exist_ok=True)
    for rank in "A23456789TJQK":
        # la correlación normalizada es invariante a ganancia: basta una versión (negra, picas) por rango
        cv2.imwrite(os.path.join(OUT, f"rank_{rank}.png"), crop(load_gray(rank + "s")[:SPLIT]))
    for suit in "cdhs":
        cv2.imwrite(os.path.join(OUT, f"suit_{suit}.png"), crop(load_gray("A" + suit)[SPLIT:]))
    print("plantillas escritas en", OUT)


if __name__ == "__main__":
    main()
