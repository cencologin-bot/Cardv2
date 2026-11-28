#!/usr/bin/env python3
"""Especificación ejecutable de CardMatcher.kt (mismos parámetros y mismos pasos).

Sirve para (1) calibrar umbrales sin dispositivo y (2) validar con escenas sintéticas que el algoritmo
funciona antes de compilar el APK.  Ejecutar:  python3 tools/reference_matcher.py
Si cambias una constante aquí, cámbiala también en CardMatcher.kt (y viceversa).
"""
import math, os, time
import cv2
import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TPL = os.path.join(ROOT, "app/src/main/assets/templates")
CARDS = os.path.join(ROOT, "app/src/main/assets/cards")

# ---- constantes (idénticas a CardMatcher.kt) -------------------------------------------------
RANKS = "A23456789TJQK"
SUITS = "cdhs"
LEVEL_HEIGHTS = [14, 17, 20, 24, 29, 35, 42, 50, 60, 72, 86, 104]
REFERENCE_CROP_HEIGHT = 153.0
RANK_THRESHOLD = 0.80
SUIT_THRESHOLD = 0.70
MAX_PEAKS_PER_RANK = 3
NMS_OVERLAP = 0.25
MAX_SEARCH_SIDE = 720
FULL_SWEEP_EVERY = 10
# --- seguimiento (tracking) ---
DIFF_PIXEL = 32            # |diferencia| de gris a partir de la cual un píxel cuenta como cambiado
MIN_CHANGED_FRACTION = 0.002
MIN_CHANGED_PIXELS = 40
TRACK_MARGIN = 0.35        # margen de la ventana de verificación (x alto del rango)
SCAN_GAP = 2               # mín. fotogramas entre búsquedas disparadas por cambios fuera de las cartas
RESCAN_EVERY = 12          # búsqueda de seguridad aunque no se detecten cambios


def _gray(path):
    return cv2.imread(path, cv2.IMREAD_GRAYSCALE)


def _scaled(src, s):
    w = max(4, int(math.floor(src.shape[1] * s + 0.5)))
    h = max(4, int(math.floor(src.shape[0] * s + 0.5)))
    return cv2.resize(src, (w, h), interpolation=cv2.INTER_AREA)


class Matcher:
    def __init__(self):
        base_r = {r: _gray(f"{TPL}/rank_{r}.png") for r in RANKS}
        base_s = {s: _gray(f"{TPL}/suit_{s}.png") for s in SUITS}
        self.levels = []
        for h in LEVEL_HEIGHTS:
            s = h / REFERENCE_CROP_HEIGHT
            self.levels.append(({r: _scaled(t, s) for r, t in base_r.items()},
                                {k: _scaled(t, s) for k, t in base_s.items()}))
        self.locked = -1
        self.since_full = 0
        self.tracks = []
        self.prev = None
        self.last = []
        self.shape = None
        self.since_scan = 0
        self.pending_scan = False

    def reset(self):
        self.locked = -1
        self.since_full = 0
        self.tracks, self.prev, self.last, self.shape, self.since_scan = [], None, [], None, 0
        self.pending_scan = False

    def _scan(self, gray, factor):
        full = self.locked < 0 or self.since_full >= FULL_SWEEP_EVERY
        idx = range(len(self.levels)) if full else range(max(0, self.locked - 1), min(len(self.levels) - 1, self.locked + 1) + 1)
        self.since_full = 0 if full else self.since_full + 1

        cands = []
        for li in idx:
            ranks, _ = self.levels[li]
            for r, t in ranks.items():
                if t.shape[0] > gray.shape[0] or t.shape[1] > gray.shape[1]:
                    continue
                res = np.nan_to_num(cv2.matchTemplate(gray, t, cv2.TM_CCOEFF_NORMED), nan=0.0, posinf=0.0, neginf=0.0)
                for _ in range(MAX_PEAKS_PER_RANK):
                    _, mx, _, loc = cv2.minMaxLoc(res)
                    if not math.isfinite(mx) or mx < RANK_THRESHOLD:
                        break
                    cands.append(dict(rank=r, score=min(float(mx), 1.0), x=loc[0], y=loc[1], w=t.shape[1], h=t.shape[0], level=li))
                    hx, hy = t.shape[1] // 2, t.shape[0] // 2
                    x0, y0 = max(0, loc[0] - hx), max(0, loc[1] - hy)
                    res[y0:min(res.shape[0], loc[1] + hy + 1), x0:min(res.shape[1], loc[0] + hx + 1)] = -1.0

        kept = []
        for d in sorted(cands, key=lambda c: -c["score"]):
            dup = False
            for k in kept:
                ix = max(0, min(d["x"] + d["w"], k["x"] + k["w"]) - max(d["x"], k["x"]))
                iy = max(0, min(d["y"] + d["h"], k["y"] + k["h"]) - max(d["y"], k["y"]))
                if ix * iy / min(d["w"] * d["h"], k["w"] * k["h"]) > NMS_OVERLAP:
                    dup = True
                    break
            if not dup:
                kept.append(d)

        out = []
        for c in kept:
            x0 = max(0, int(c["x"] - 0.6 * c["w"])); x1 = min(gray.shape[1], int(c["x"] + 1.6 * c["w"]))
            y0 = max(0, int(c["y"] + 0.6 * c["h"])); y1 = min(gray.shape[0], int(c["y"] + 2.6 * c["h"]))
            if x1 - x0 < 4 or y1 - y0 < 4:
                continue
            win = gray[y0:y1, x0:x1]
            best, best_s = -1.0, None
            for su, t in self.levels[c["level"]][1].items():
                if t.shape[0] > win.shape[0] or t.shape[1] > win.shape[1]:
                    continue
                m = float(np.nan_to_num(cv2.matchTemplate(win, t, cv2.TM_CCOEFF_NORMED)).max())
                if m > best:
                    best, best_s = m, su
            if best_s is not None and best >= SUIT_THRESHOLD:
                out.append(dict(code=c["rank"] + best_s, rank_score=c["score"], suit_score=min(best, 1.0), level=c["level"],
                                sx=c["x"], sy=c["y"], sw=c["w"], sh=c["h"]))
        self.locked = max(out, key=lambda d: min(d["rank_score"], d["suit_score"]))["level"] if out else -1
        return out

    def _verify(self, gray, t):
        """Comprueba en una ventana pequeña que la carta seguida sigue ahí (mismo rango y palo). Devuelve pista nueva o None."""
        m = max(4, int(TRACK_MARGIN * t["sh"]))
        x0 = max(0, t["sx"] - m); x1 = min(gray.shape[1], t["sx"] + t["sw"] + m)
        y0 = max(0, t["sy"] - m); y1 = min(gray.shape[0], t["sy"] + t["sh"] + m)
        tpl = self.levels[t["level"]][0][t["code"][0]]
        win = gray[y0:y1, x0:x1]
        if tpl.shape[0] > win.shape[0] or tpl.shape[1] > win.shape[1]:
            return None
        res = np.nan_to_num(cv2.matchTemplate(win, tpl, cv2.TM_CCOEFF_NORMED), nan=0.0, posinf=0.0, neginf=0.0)
        _, mx, _, loc = cv2.minMaxLoc(res)
        if not math.isfinite(mx) or mx < RANK_THRESHOLD:
            return None
        sx, sy = x0 + loc[0], y0 + loc[1]
        sx0 = max(0, int(sx - 0.6 * t["sw"])); sx1 = min(gray.shape[1], int(sx + 1.6 * t["sw"]))
        sy0 = max(0, int(sy + 0.6 * t["sh"])); sy1 = min(gray.shape[0], int(sy + 2.6 * t["sh"]))
        if sx1 - sx0 < 4 or sy1 - sy0 < 4:
            return None
        swin = gray[sy0:sy1, sx0:sx1]
        tpl_s = self.levels[t["level"]][1][t["code"][1]]
        if tpl_s.shape[0] > swin.shape[0] or tpl_s.shape[1] > swin.shape[1]:
            return None
        sm = float(np.nan_to_num(cv2.matchTemplate(swin, tpl_s, cv2.TM_CCOEFF_NORMED)).max())
        # el palo seguido debe seguir siendo el mejor de los 4 (si la carta cambió de palo, se pierde la pista)
        for su, ts in self.levels[t["level"]][1].items():
            if su == t["code"][1] or ts.shape[0] > swin.shape[0] or ts.shape[1] > swin.shape[1]:
                continue
            if float(np.nan_to_num(cv2.matchTemplate(swin, ts, cv2.TM_CCOEFF_NORMED)).max()) > sm:
                return None
        if sm < SUIT_THRESHOLD:
            return None
        return dict(t, rank_score=min(float(mx), 1.0), suit_score=min(sm, 1.0), sx=sx, sy=sy)

    def detect(self, gray):
        factor = 1.0
        long_side = max(gray.shape)
        if long_side > MAX_SEARCH_SIDE:
            factor = MAX_SEARCH_SIDE / long_side
            gray = cv2.resize(gray, None, fx=factor, fy=factor, interpolation=cv2.INTER_AREA)
        if self.shape != gray.shape:                      # región nueva o redimensionada: se olvida todo
            self.tracks, self.prev, self.last, self.shape = [], None, [], gray.shape
            self.locked = -1

        changed_outside = False
        if self.prev is not None:
            changed = cv2.absdiff(gray, self.prev) > DIFF_PIXEL
            total = int(changed.sum())
            if total == 0 and not self.pending_scan and self.since_scan < RESCAN_EVERY:
                self.since_scan += 1
                self.prev = gray.copy()
                return self.last                          # nada cambió: respuesta inmediata
            for t in self.tracks:
                pad = max(4, int(TRACK_MARGIN * t["sh"]))
                changed[max(0, t["sy"] - pad):t["sy"] + t["sh"] + pad, max(0, t["sx"] - pad):t["sx"] + t["sw"] + pad] = False
            changed_outside = int(changed.sum()) >= max(MIN_CHANGED_PIXELS, int(MIN_CHANGED_FRACTION * gray.size))
            if changed_outside:
                self.pending_scan = True                  # se buscará en cuanto pasen SCAN_GAP fotogramas, aunque dejen de llegar cambios

        need_scan = self.prev is None or not self.tracks
        verified = []
        if not need_scan:
            for t in self.tracks:
                v = self._verify(gray, t)
                if v is None:
                    need_scan = True
                    break
                verified.append(v)
        if not need_scan and ((self.pending_scan and self.since_scan >= SCAN_GAP) or self.since_scan >= RESCAN_EVERY):
            need_scan = True
        if need_scan:
            self.tracks = self._scan(gray, factor)
            self.since_scan = 0
            self.pending_scan = False
        else:
            self.tracks = verified
            self.since_scan += 1
        out = [dict(code=t["code"], rank_score=t["rank_score"], suit_score=t["suit_score"], level=t["level"],
                    x=int(t["sx"] / factor), y=int(t["sy"] / factor)) for t in self.tracks]
        out.sort(key=lambda d: (d["x"], d["y"]))
        self.last = out
        self.prev = gray.copy()
        return out




# ---- escenas sintéticas ---------------------------------------------------------------------
def scene(rng, codes, glyph_h, W=520, H=260, noise=6, blur=0.6, jitter=0.08, jpeg=None, card_bg=240, table=70):
    f = np.full((H, W), table, np.uint8)
    x = 20
    for c in codes:
        t = cv2.cvtColor(cv2.imread(f"{CARDS}/{c}.png"), cv2.COLOR_BGR2GRAY)
        s = (glyph_h / REFERENCE_CROP_HEIGHT) * (1 + rng.uniform(-jitter, jitter))
        r = cv2.resize(t, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
        pw, ph = r.shape[1] + 12, r.shape[0] + 12
        if x + pw > W or ph > H:
            break
        f[10:10 + ph, x:x + pw] = card_bg
        f[16:16 + r.shape[0], x + 6:x + 6 + r.shape[1]] = np.minimum(r, card_bg)
        x += pw + 14
    f = f.astype(np.float32)
    if blur:
        f = cv2.GaussianBlur(f, (0, 0), blur)
    f = np.clip(f + rng.normal(0, noise, f.shape), 0, 255).astype(np.uint8)
    if jpeg:
        f = cv2.imdecode(cv2.imencode(".jpg", f, [cv2.IMWRITE_JPEG_QUALITY, jpeg])[1], 0)
    return f


def evaluate(label, glyph_heights=(18, 26, 34, 44, 58, 75, 95), n=12, seed=11, **kw):
    rng = np.random.default_rng(seed)
    codes_all = [r + s for r in RANKS for s in SUITS]
    m = Matcher()
    tp = fp = fn = tot = 0
    t0 = time.time(); frames = 0
    for gh in glyph_heights:
        for _ in range(n):
            cs = list(rng.choice(codes_all, 3, replace=False))
            m.reset()
            got = [d["code"] for d in m.detect(scene(rng, cs, gh, **kw))]
            tot += 3; tp += len(set(got) & set(cs)); fp += len(set(got) - set(cs)); fn += len(set(cs) - set(got)); frames += 1
    neg = 0
    for _ in range(40):
        g = np.full((260, 520), 70, np.uint8)
        for _ in range(12):
            txt = "".join(rng.choice(list("ABCDEFGHJKLMNPRSTUVWXYZ0123456789"), 5))
            cv2.putText(g, txt, (int(rng.integers(0, 400)), int(rng.integers(20, 250))), cv2.FONT_HERSHEY_SIMPLEX, float(rng.uniform(0.5, 2)), 200, 2)
        g = np.clip(g + rng.normal(0, 6, g.shape), 0, 255).astype(np.uint8)
        m.reset()
        neg += len(m.detect(g)); frames += 1
    ms = (time.time() - t0) / frames * 1000
    print(f"{label:<34} aciertos {tp}/{tot}  FP {fp}  perdidas {fn}  | FP sin cartas {neg}/40 | {ms:.0f} ms/frame")
    return tp, tot, fp, neg


if __name__ == "__main__":
    evaluate("base (ruido 6, blur 0.6)")
    evaluate("ruido alto (12) + blur 1.0", noise=12, blur=1.0)
    evaluate("JPEG calidad 60", jpeg=60)
    evaluate("fondo de carta gris (200)", card_bg=200, table=40)
