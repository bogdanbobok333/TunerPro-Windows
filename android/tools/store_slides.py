# -*- coding: utf-8 -*-
"""
Слайды для магазина в стиле AstroLight Pro:
1920×1080, сливовый фон с приглушённым узором, заголовок с засечками,
золотой разделитель «линия — ромб — линия», экран приложения в рамке.

Узор музыкальный: вместо зодиакального круга — шкала тюнера с делениями
и названиями нот. Раскладок три:
  phone  — текст с пунктами с одной стороны, телефон с другой;
  zoom   — то же, плюс увеличенная «лупа» на нужной части экрана;
  fan    — три телефона веером.
Стороны чередуются от слайда к слайду.

Запуск: py -3 tools/store_slides.py
Исходники — снимки телефона в «Картинки для программы»,
результат — в «Картинки для приложения».
"""
import math
import os
import random

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE = os.path.join(ROOT, "Картинки для программы")
FOLDER = os.path.join(ROOT, "Картинки для приложения")
ICON = os.path.join(ROOT, "app", "src", "main", "ic_launcher-playstore.png")
FONTS = r"C:\Windows\Fonts"

W, H = 1920, 1080
GOLD = (214, 170, 84)
WHITE = (255, 255, 255)
SOFT = (230, 216, 236)


def font(name, size):
    return ImageFont.truetype(os.path.join(FONTS, name), size)


F_HEAD = font("georgiab.ttf", 66)
F_SUB = font("segoeui.ttf", 31)
F_BUL = font("segoeui.ttf", 29)
F_NOTE = font("georgia.ttf", 38)
F_BRAND = font("segoeui.ttf", 40)
F_BRAND_B = font("segoeuib.ttf", 40)

# Снимки телефона (1080×2316). Координаты «луп» ниже — в пикселях этих снимков.
IDLE = "Screenshot_20260731_082326_Tuner Pro.jpg"
METRONOME = "Screenshot_20260731_082329_Tuner Pro.jpg"
SETTINGS = "Screenshot_20260731_082332_Tuner Pro.jpg"
E2 = "Screenshot_20260731_082527_Tuner Pro.jpg"
A2 = "Screenshot_20260731_082537_Tuner Pro.jpg"
D3 = "Screenshot_20260731_082552_Tuner Pro.jpg"
G3 = "Screenshot_20260731_082604_Tuner Pro.jpg"
B3 = "Screenshot_20260731_082615_Tuner Pro.jpg"
E4_RU = "Screenshot_20260731_082746_Tuner Pro.jpg"

# Области экрана для «луп».
NOTE_READOUT = (180, 1062, 900, 1256)
GAUGE = (0, 1062, 1080, 1450)
LOCK_PANEL = (20, 1460, 360, 1800)
SENS_PANEL = (700, 1480, 1060, 2160)
TUNINGS = (20, 412, 1060, 768)
INSTRUMENTS = (20, 240, 580, 510)
BEATS = (160, 1310, 920, 1620)
REFERENCE_A4 = (160, 250, 900, 540)
DISPLAY_SCALE = (160, 580, 900, 1060)
LANGUAGES = (160, 1350, 900, 2130)
STRING_CARDS = (20, 780, 1060, 1060)

# ── Что показать ──────────────────────────────────────────────────────
# kind, снимки, заголовок, подзаголовок, пункты, лупа (снимок, область)
SLIDES = [
    dict(kind="phone", shots=[E2], brand=True,
         title="Perfect tuning in seconds",
         sub="Play a string — Tuner Pro hears the note instantly",
         bullets=["The needle turns green when you're in tune",
                  "Exact frequency to a tenth of a hertz",
                  "Clean dark design, easy on the eyes"]),
    dict(kind="zoom", shots=[A2], zoom=(A2, NOTE_READOUT),
         title="Auto mode finds the string",
         sub="Just play — no need to pick a string first",
         bullets=["Recognises every string of your tuning",
                  "Highlights the string you are playing",
                  "Turn Auto off and tap a string to lock onto it"]),
    dict(kind="fan", shots=[D3, G3, B3],
         title="Every string in tune",
         sub="From the sixth string to the first in one smooth pass",
         bullets=["Standard E: E A D G B E",
                  "Target frequency for every string",
                  "Note strip shows where you are"]),
    dict(kind="zoom", shots=[D3], zoom=(D3, GAUGE),
         title="A steady, precise needle",
         sub="Smart filtering keeps the reading calm",
         bullets=["Median filter and smoothing stop the jumps",
                  "Overtone correction for low strings",
                  "Readings in cents or hertz"]),
    dict(kind="zoom", shots=[G3], zoom=(G3, LOCK_PANEL),
         title="Note lock",
         sub="The needle settles as soon as you're close",
         bullets=["Locks within 3 cents, 4 on the G string",
                  "Turn it off to follow every hundredth of a hertz",
                  "No flicker while the string rings out"]),
    dict(kind="zoom", shots=[B3], zoom=(B3, SENS_PANEL),
         title="Sensitivity that adapts",
         sub="Auto picks the right level for your room",
         bullets=["Auto, Low, Medium, High and Max",
                  "From a quiet acoustic to a loud amp",
                  "Calmer on Low, quicker on Max"]),
    dict(kind="zoom", shots=[IDLE], zoom=(IDLE, TUNINGS),
         title="Dozens of tunings",
         sub="Standard, Drop, Flat, Open and Alternative",
         bullets=["Drop D, Drop C, DADGAD, Open G and more",
                  "Russian seven-string tunings",
                  "6, 7 and 8-string guitars"]),
    dict(kind="zoom", shots=[IDLE], zoom=(IDLE, INSTRUMENTS),
         title="Guitar and bass",
         sub="Tune a bass just as easily",
         bullets=["4, 5 and 6-string basses",
                  "Standard, Drop, Flat and Open bass tunings",
                  "Switch instruments with one tap"]),
    dict(kind="phone", shots=[METRONOME],
         title="Built-in metronome",
         sub="Keep time without switching apps",
         bullets=["From 1 to 260 BPM",
                  "Accented first beat",
                  "Quick −5, −1, +1 and +5 steps"]),
    dict(kind="zoom", shots=[METRONOME], zoom=(METRONOME, BEATS),
         title="Any time signature",
         sub="From a simple 2/4 to 12/8",
         bullets=["2/4, 3/4, 4/4, 5/4 and 6/8",
                  "7/8, 3/8, 6/4, 9/8 and 12/8",
                  "Beat dots show where you are in the bar"]),
    dict(kind="zoom", shots=[SETTINGS], zoom=(SETTINGS, REFERENCE_A4),
         title="Calibrate to any pitch",
         sub="Reference A4 from 415 to 466 Hz",
         bullets=["Baroque 415 Hz or modern 440 Hz",
                  "Match a piano or your band",
                  "Fine control across the whole range"]),
    dict(kind="zoom", shots=[SETTINGS], zoom=(SETTINGS, DISPLAY_SCALE),
         title="Your view, your way",
         sub="Choose how the deviation is shown",
         bullets=["Cents or hertz",
                  "Two gauge styles",
                  "Sensitivity from Low to Max"]),
    # Телефон на русском, лупа — сетка языков из настроек.
    dict(kind="zoom", shots=[E4_RU], zoom=(SETTINGS, LANGUAGES),
         title="Speaks 20 languages",
         sub="The whole app in your language",
         bullets=["English, Spanish, German, French, Italian",
                  "Ukrainian, Russian, Polish, Czech, Greek",
                  "Arabic, Chinese, Japanese, Hindi, Turkish"]),
    dict(kind="zoom", shots=[G3], zoom=(G3, STRING_CARDS),
         title="Every string at a glance",
         sub="Target note and frequency of each string",
         bullets=["String number, note and hertz",
                  "The string you play lights up",
                  "Note strip from C to B"]),
    dict(kind="fan", shots=[A2, E2, B3], brand=True,
         title="Tune. Play. Enjoy.",
         sub="A precise tuner that's always in your pocket",
         bullets=["Guitar and bass, 4 to 8 strings",
                  "Metronome built in",
                  "Works without internet"]),
]


# ── Фон ───────────────────────────────────────────────────────────────
NOTES = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]


def dial(d, cx, cy, r, turn):
    """Шкала тюнера: кольца, мелкие и крупные деления, названия нот."""
    for rr, wdt in [(r, 3), (r - 90, 2), (r - 250, 2)]:
        d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], outline=(255, 255, 255, 22), width=wdt)
    for k in range(120):
        a = math.radians(k * 3 + turn)
        long_tick = k % 10 == 0
        r0 = r - (60 if long_tick else 28)
        d.line([(cx + math.cos(a) * r0, cy + math.sin(a) * r0),
                (cx + math.cos(a) * r, cy + math.sin(a) * r)],
               fill=(255, 255, 255, 30 if long_tick else 16), width=3 if long_tick else 2)
    for k, name in enumerate(NOTES):
        a = math.radians(k * 30 + 15 + turn)
        gx, gy = cx + math.cos(a) * (r - 125), cy + math.sin(a) * (r - 125)
        d.text((gx, gy), name, font=F_NOTE, fill=(255, 255, 255, 20), anchor="mm")
    # Стрелка тюнера, еле заметная.
    a = math.radians(-90 + turn * 0.3)
    d.line([(cx, cy), (cx + math.cos(a) * (r - 260), cy + math.sin(a) * (r - 260))],
           fill=(214, 170, 84, 30), width=4)


def background(seed):
    img = Image.new("RGB", (W, H))
    px = img.load()
    # Диагональный переход, как в образце: темнее слева вверху.
    c0, c1 = (38, 18, 44), (92, 44, 88)
    for y in range(H):
        for x in range(0, W, 4):
            t = (x / W) * 0.55 + (y / H) * 0.45
            c = tuple(int(c0[i] + (c1[i] - c0[i]) * t) for i in range(3))
            for dx in range(4):
                if x + dx < W:
                    px[x + dx, y] = c

    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    rnd = random.Random(seed)
    dial(d, -120 + seed * 37 % 200, 820, 560, seed * 7)
    dial(d, 1720, 170 + seed * 53 % 220, 470, seed * 11)
    for _ in range(260):
        x, y = rnd.randrange(W), rnd.randrange(H)
        s = rnd.choice([1, 1, 1, 2, 2, 3])
        d.ellipse([x - s, y - s, x + s, y + s], fill=(255, 240, 220, rnd.randrange(25, 90)))
    img = Image.alpha_composite(img.convert("RGBA"), layer)

    # Виньетка — края темнее, взгляд к середине.
    vig = Image.new("L", (W, H), 0)
    ImageDraw.Draw(vig).ellipse([-300, -250, W + 300, H + 250], fill=255)
    vig = vig.filter(ImageFilter.GaussianBlur(220))
    dark = Image.new("RGBA", (W, H), (20, 8, 24, 150))
    img = Image.composite(img, Image.alpha_composite(img, dark), vig)
    return img


# ── Экран телефона ────────────────────────────────────────────────────
TOP_CUT, BOTTOM_CUT = 100, 130  # строка состояния и кнопки навигации


def load_shot(name):
    return Image.open(os.path.join(SOURCE, name)).convert("RGB")


def prepare_screen(name):
    im = load_shot(name)
    w, h = im.size
    return im.crop((0, TOP_CUT, w, h - BOTTOM_CUT))


def rounded_mask(size, radius):
    m = Image.new("L", size, 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, size[0] - 1, size[1] - 1], radius, fill=255)
    return m


BEZEL = 16


def phone(screen, height):
    sw = int(screen.width * height / screen.height)
    screen = screen.resize((sw, height), Image.LANCZOS)
    fw, fh = sw + BEZEL * 2, height + BEZEL * 2
    frame = Image.new("RGBA", (fw, fh), (0, 0, 0, 0))
    fd = ImageDraw.Draw(frame)
    fd.rounded_rectangle([0, 0, fw - 1, fh - 1], 58, fill=(16, 10, 20, 255))
    fd.rounded_rectangle([1, 1, fw - 2, fh - 2], 57, outline=(120, 96, 120, 255), width=2)
    frame.paste(screen, (BEZEL, BEZEL), rounded_mask(screen.size, 44))
    return frame


def shadow(size, radius, blur=38, alpha=150):
    pad = blur * 3
    s = Image.new("RGBA", (size[0] + pad * 2, size[1] + pad * 2), (0, 0, 0, 0))
    ImageDraw.Draw(s).rounded_rectangle([pad, pad + 18, pad + size[0], pad + size[1] + 18],
                                        radius, fill=(8, 2, 10, alpha))
    return s.filter(ImageFilter.GaussianBlur(blur)), pad


def place_with_shadow(img, item, x, y, radius=58):
    sh, pad = shadow(item.size, radius)
    img.alpha_composite(sh, (x - pad, y - pad))
    img.alpha_composite(item, (x, y))


# ── Лупа ──────────────────────────────────────────────────────────────
def zoom_card(shot, box, max_w, max_h):
    crop = load_shot(shot).crop(box)
    k = min(max_w / crop.width, max_h / crop.height, 1.6)
    crop = crop.resize((int(crop.width * k), int(crop.height * k)), Image.LANCZOS)
    pad = 14
    cw, ch = crop.width + pad * 2, crop.height + pad * 2
    card = Image.new("RGBA", (cw, ch), (0, 0, 0, 0))
    cd = ImageDraw.Draw(card)
    cd.rounded_rectangle([0, 0, cw - 1, ch - 1], 34, fill=(16, 10, 20, 255))
    card.paste(crop, (pad, pad), rounded_mask(crop.size, 24))
    cd.rounded_rectangle([0, 0, cw - 1, ch - 1], 34, outline=GOLD + (230,), width=3)
    return card


# ── Текст ─────────────────────────────────────────────────────────────
def wrap(draw, text, fnt, width):
    words, lines, cur = text.split(), [], ""
    for w in words:
        test = (cur + " " + w).strip()
        if draw.textlength(test, font=fnt) <= width:
            cur = test
        else:
            lines.append(cur)
            cur = w
    if cur:
        lines.append(cur)
    return lines


def diamond(draw, cx, cy, r, fill):
    draw.polygon([(cx, cy - r), (cx + r, cy), (cx, cy + r), (cx - r, cy)], fill=fill)


_icon_cache = {}


def brand_mark(size=72):
    if size not in _icon_cache:
        icon = Image.open(ICON).convert("RGBA").resize((size, size), Image.LANCZOS)
        mask = rounded_mask(icon.size, size // 4)
        out = Image.new("RGBA", icon.size, (0, 0, 0, 0))
        out.paste(icon, (0, 0), mask)
        _icon_cache[size] = out
    return _icon_cache[size]


def text_height(img, width, spec):
    d = ImageDraw.Draw(img)
    head = wrap(d, spec["title"], F_HEAD, width)
    subl = wrap(d, spec["sub"], F_SUB, width)
    bul = [wrap(d, b, F_BUL, width - 32) for b in spec["bullets"]]
    brand_h = 110 if spec.get("brand") else 0
    return (brand_h + len(head) * 80 + 44 + len(subl) * 44 + 34
            + sum(len(b) * 42 + 8 for b in bul))


def text_centered(img, x, width, spec, y_center=H // 2):
    y = y_center - text_height(img, width, spec) // 2
    text_block(img, x, y, width, spec["title"], spec["sub"], spec["bullets"], spec.get("brand"))


def text_block(img, x, y, width, title, sub, bullets, brand=False):
    d = ImageDraw.Draw(img)
    head = wrap(d, title, F_HEAD, width)
    subl = wrap(d, sub, F_SUB, width)
    bul = [wrap(d, b, F_BUL, width - 32) for b in bullets]
    lh_head, lh_sub, lh_bul = 80, 44, 42
    brand_h = 110 if brand else 0
    if brand:
        icon = brand_mark(72)
        img.alpha_composite(icon, (x, y))
        d.text((x + 94, y + 36), "Tuner ", font=F_BRAND, fill=WHITE, anchor="lm")
        tx = x + 94 + d.textlength("Tuner ", font=F_BRAND)
        d.text((tx, y + 36), "Pro", font=F_BRAND_B, fill=WHITE, anchor="lm")
        y += brand_h
    for line in head:
        d.text((x, y), line, font=F_HEAD, fill=WHITE)
        y += lh_head
    # Золотой разделитель, как в образце.
    y += 14
    d.line([(x, y), (x + 70, y)], fill=GOLD, width=3)
    diamond(d, x + 84, y, 9, GOLD)
    d.line([(x + 98, y), (x + 168, y)], fill=GOLD, width=3)
    y += 30
    for line in subl:
        d.text((x, y), line, font=F_SUB, fill=SOFT)
        y += lh_sub
    y += 34
    for lines in bul:
        diamond(d, x + 8, y + 19, 7, GOLD)
        for line in lines:
            d.text((x + 32, y), line, font=F_BUL, fill=SOFT)
            y += lh_bul
        y += 8


# ── Раскладки ─────────────────────────────────────────────────────────
PHONE_H = 960


def layout_phone(img, spec, phone_left):
    ph = phone(prepare_screen(spec["shots"][0]), PHONE_H)
    px = 170 if phone_left else W - 170 - ph.width
    py = (H - ph.height) // 2
    place_with_shadow(img, ph, px, py)
    tx = px + ph.width + 150 if phone_left else 190
    tw = (W - tx - 150) if phone_left else (px - 150 - tx)
    text_centered(img, tx, tw, spec)


def layout_zoom(img, spec, phone_left):
    shot = spec["shots"][0]
    ph = phone(prepare_screen(shot), PHONE_H)
    px = 120 if phone_left else W - 120 - ph.width
    py = (H - ph.height) // 2
    place_with_shadow(img, ph, px, py)

    zshot, box = spec["zoom"]
    bw, bh = box[2] - box[0], box[3] - box[1]

    if bw / bh >= 1.6:
        # Широкая область: лупа крупно под текстом, в колонке текста.
        col_x = px + ph.width + 110 if phone_left else 150
        col_w = (W - 130 - col_x) if phone_left else (px - 110 - col_x)
        tw = min(col_w, 980)
        card = zoom_card(zshot, box, col_w - 28, 400)
        th = text_height(img, tw, spec)
        gap = 58
        top = (H - (th + gap + card.height)) // 2
        text_block(img, col_x, top, tw, spec["title"], spec["sub"], spec["bullets"], spec.get("brand"))
        place_with_shadow(img, card, col_x, top + th + gap, radius=34)
        return

    # Высокая область: лупа заходит на телефон со стороны текста
    # и встаёт на уровень своей области на экране.
    card = zoom_card(zshot, box, 560, 640)
    scale = PHONE_H / (2316 - TOP_CUT - BOTTOM_CUT)
    region_mid = py + BEZEL + ((box[1] + box[3]) / 2 - TOP_CUT) * scale
    overlap = int(ph.width * 0.38)
    cx = px + ph.width - overlap if phone_left else px + overlap - card.width
    cy = int(min(max(region_mid - card.height / 2, 70), H - 70 - card.height))
    place_with_shadow(img, card, cx, cy, radius=34)

    if phone_left:
        tx = cx + card.width + 90
        tw = W - tx - 120
    else:
        tx = 150
        tw = cx - 90 - tx
    text_centered(img, tx, tw, spec)


def layout_fan(img, spec, phone_left):
    left, center, right = spec["shots"]
    side_h, center_h = 760, 940
    spread = 250
    fan_cx = 1440 if not phone_left else 480
    for name, dx, angle in [(left, -spread, 9), (right, spread, -9)]:
        ph = phone(prepare_screen(name), side_h)
        sh, pad = shadow(ph.size, 58)
        canvas = Image.new("RGBA", (ph.width + pad * 2, ph.height + pad * 2), (0, 0, 0, 0))
        canvas.alpha_composite(sh, (0, 0))
        canvas.alpha_composite(ph, (pad, pad))
        canvas = canvas.rotate(angle, resample=Image.BICUBIC, expand=True)
        # Боковые телефоны чуть притушены — главный в центре.
        dim = Image.new("RGBA", canvas.size, (20, 8, 24, 0))
        dim.putalpha(canvas.getchannel("A").point(lambda a: int(a * 0.28)))
        canvas = Image.alpha_composite(canvas, dim)
        img.alpha_composite(canvas, (int(fan_cx + dx - canvas.width / 2),
                                     int(H / 2 + 30 - canvas.height / 2)))
    ph = phone(prepare_screen(center), center_h)
    place_with_shadow(img, ph, int(fan_cx - ph.width / 2), (H - ph.height) // 2)

    fan_left = fan_cx - spread - 230
    fan_right = fan_cx + spread + 230
    if phone_left:
        tx = fan_right + 80
        tw = W - tx - 120
    else:
        tx = 170
        tw = fan_left - 60 - tx
    text_centered(img, tx, tw, spec)


LAYOUTS = {"phone": layout_phone, "zoom": layout_zoom, "fan": layout_fan}


def slide(i, spec):
    img = background(i)
    LAYOUTS[spec["kind"]](img, spec, phone_left=(i % 2 == 1))
    return img.convert("RGB")


def main():
    os.makedirs(FOLDER, exist_ok=True)
    made = []
    for i, spec in enumerate(SLIDES):
        out = os.path.join(FOLDER, "store_%02d.png" % (i + 1))
        slide(i, spec).save(out, optimize=True)
        made.append(out)
        print("ok", os.path.basename(out), "-", spec["title"])
    # Общий просмотр, как в образце.
    cols = 3
    tw, th = 960, 540
    rows = (len(made) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * tw, rows * th))
    for k, f in enumerate(made):
        sheet.paste(Image.open(f).resize((tw, th), Image.LANCZOS), ((k % cols) * tw, (k // cols) * th))
    sheet.save(os.path.join(FOLDER, "store_all_preview.jpg"), quality=88)
    print("preview", sheet.size)


if __name__ == "__main__":
    main()
