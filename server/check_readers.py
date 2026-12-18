"""Integration test for every selectable OCR reader, including detection and batches.
Run with python server/check_readers.py. Uses Noto Sans, Noto CJK and Pillow with RAQM.
"""
import unicodedata
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw, ImageFont, features
from engine import Engine, OCR

SAMPLES = {
    'eslav': [('', 'Привет мир')],
    'cyrillic': [('', 'Добро утро')],
    'en': [('', 'Blue forest')],
    'latin': [('', 'Café mañana'), ('', 'São Paulo'), ('', 'Grüße'), ('', 'école')],
    'arabic': [('Arabic', 'مرحبا بالعالم')],
    'devanagari': [('Devanagari', 'नमस्ते दुनिया')],
    'el': [('', 'Καλημέρα')],
    'ta': [('Tamil', 'வணக்கம்')],
    'te': [('Telugu', 'తెలుగు భాష')],
    'th': [('Thai', 'สวัสดี')],
    'korean': [(1, '안녕하세요')],
    'cjk': [(2, '你好世界'), (0, 'こんにちは')]
}


def render(font, text):
    root = Path('/usr/share/fonts')
    if isinstance(font, int):
        face = ImageFont.truetype(root / 'opentype/noto/NotoSansCJK-Regular.ttc', 64, index=font)
    else:
        face = ImageFont.truetype(root / f'truetype/noto/NotoSans{font}-Regular.ttf', 64)
    x, y, r, b = face.getbbox(text)
    im = Image.new('RGB', (r-x+84, b-y+90), 'white')
    ImageDraw.Draw(im).text((42-x, 45-y), text, 'black', font=face)
    return np.array(im)


def normalized(text):
    return ''.join(unicodedata.normalize('NFC', text).split())


if __name__ == '__main__':
    assert features.check('raqm'), 'Use Pillow with RAQM for Arabic and Indic shaping'
    assert set(OCR) == SAMPLES.keys()
    for key, samples in SAMPLES.items():
        engine = Engine([key])
        for font, expected in samples:
            frame = render(font, expected)
            results = engine.process([frame, frame], [key])
            for result in results:
                assert normalized(result[key]) == normalized(expected), (key, expected, result)
            print(key, expected, 'OK')
