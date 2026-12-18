import base64
import http.client
import json
import os
from pathlib import Path
import ssl
import tempfile
import threading
import unittest
from serve import Listener, Handler, pairing, analyze
from engine import Engine, LEGACY, VISION, OCR
import numpy as np


class Stub:
    models = {'clip', 'eslav'}
    vlm = ''


class Tests(unittest.TestCase):
    def test_tls_auth(self):
        with tempfile.TemporaryDirectory() as temp, Listener(('127.0.0.1', 0), Handler) as srv:
            srv.context, pin, srv.token = pairing(Path(temp))
            self.assertEqual(pairing(Path(temp))[1:], (pin,srv.token))
            srv.engine = Stub()
            thread = threading.Thread(target=srv.serve_forever, daemon=True)
            thread.start()
            try:
                for token, status in [('invalid',401), (srv.token,200)]:
                    ctx = ssl.create_default_context(cafile=str(Path(temp)/'server.pem'))
                    ctx.check_hostname = False
                    c = http.client.HTTPSConnection('127.0.0.1', srv.server_port, context=ctx, timeout=5)
                    c.request('POST','/status',headers={'Authorization':'Bearer '+token})
                    result = c.getresponse()
                    self.assertEqual(result.status, status)
                    if status == 200:
                        self.assertEqual(json.load(result)['models'], ['clip','eslav'])
                    c.close()
            finally:
                srv.shutdown()
                thread.join()

    def test_reject(self):
        for frames in [[], ['X']*25, ['invalid']]:
            with self.assertRaises(ValueError):
                analyze(Stub(), False, dict(models=['clip'],frames=frames), 1)

    @unittest.skipUnless(os.getenv('TEST_IMAGE'), 'Set TEST_IMAGE to run inference')
    def test_models(self):
        engine = Engine(VISION+OCR)
        image = base64.b64encode(Path(os.environ['TEST_IMAGE']).read_bytes()).decode()
        old = analyze(engine, True, dict(model=LEGACY, frames=[image], ocr=True), 1)
        new = analyze(engine, False, dict(models=list(VISION+OCR), frames=[image]*3), 2)
        self.assertEqual(len(new['results']),3)
        for row in new['results']:
            self.assertEqual([len(row[k]) for k in VISION], [512,768])
            self.assertGreater(np.dot(row['clip'],old['results'][0]['vector']),.97)
            for k in OCR:
                self.assertIsInstance(row[k], str)
                # The integration fixture is Cyrillic. Other scripts get their own
                # ground truth in check_readers.py.
                expected = os.getenv('EXPECTED_' + k.upper())
                if k in ('eslav', 'cyrillic'):
                    expected = expected or os.getenv('EXPECTED_TEXT')
                if expected:
                    self.assertIn(expected, row[k])
