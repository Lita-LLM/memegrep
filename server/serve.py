"""MemeGrep Wi-Fi companion. Single inference queue, bounded batches, authenticated TLS."""
import argparse
import datetime
import hashlib
import ipaddress
import json
import os
import secrets
import ssl
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from engine import Engine, VISION, OCR, LEGACY, decode
from models import ROOT


def pairing(folder):
    folder.mkdir(mode=0o700, exist_ok=True)
    cert, key, token = (folder / n for n in ('server.pem', 'server.key', 'token'))
    if not cert.exists():
        private = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, 'MemeGrep')])
        now = datetime.datetime.now(datetime.timezone.utc)
        public = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
                  .public_key(private.public_key()).serial_number(x509.random_serial_number())
                  .not_valid_before(now-datetime.timedelta(days=1))
                  .not_valid_after(now+datetime.timedelta(days=1825))
                  .sign(private, hashes.SHA256()))
        key.write_bytes(private.private_bytes(serialization.Encoding.PEM,
                        serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
        cert.write_bytes(public.public_bytes(serialization.Encoding.PEM))
    if not token.exists():
        token.write_text(secrets.token_hex(24))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(cert, key)
    der = ssl.PEM_cert_to_DER_cert(cert.read_text())
    return context, hashlib.sha256(der).hexdigest(), token.read_text().strip()


def analyze(engine, legacy, data, batch):
    frames = data['frames']
    if not isinstance(frames, list) or not 1 <= len(frames) <= (3 if legacy else 24):
        raise ValueError('bad frame count')
    if legacy:
        if data['model'] != LEGACY:
            raise ValueError('incorrect index version')
        wanted = ['clip'] + (['eslav'] if data['ocr'] else [])
    else:
        wanted = data['models']
    if not isinstance(wanted, list) or not set(wanted) <= engine.models:
        raise ValueError('unknown models')
    results = []
    for start in range(0, len(frames), batch):
        images = [decode(s) for s in frames[start:start+batch]]
        results.extend(engine.process(images, wanted))
    if legacy:
        return dict(model=LEGACY, results=[dict(vector=r['clip'], text=r.get('eslav',''))
                                           for r in results])
    return dict(version=2, models=wanted, results=results)


class Listener(HTTPServer):
    def get_request(self):
        conn, addr = super().get_request()
        conn.settimeout(20)
        return self.context.wrap_socket(conn, server_side=True), addr


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def send_json(self, code, body):
        raw = json.dumps(body, ensure_ascii=False, allow_nan=False).encode()
        self.send_response(code)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(raw)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(raw)

    def do_POST(self):
        auth = self.headers.get('Authorization', '').encode()
        if not secrets.compare_digest(auth, ('Bearer '+self.server.token).encode()):
            return self.send_json(401, {})
        if self.path not in ['/frames', '/v2', '/status']:
            return self.send_json(404, {})
        engine = self.server.engine
        if self.path == '/status':
            return self.send_json(200, dict(version=2, models=sorted(engine.models),
                                            vlm=engine.vlm))
        try:
            size = int(self.headers.get('Content-Length', -1))
            if not 0 < size <= 32*1024**2:
                return self.send_json(413, {})
            start = time.monotonic()
            answer = analyze(engine, self.path == '/frames', json.loads(self.rfile.read(size)),
                             self.server.batch)
            elapsed = time.monotonic()-start
            print(f'{len(answer["results"])} frames in {elapsed:.2f}s', flush=True)
        except (ValueError, TypeError, KeyError, OSError):
            return self.send_json(400, {'error':'Invalid frames or unsupported models'})
        except Exception as error:
            print('Processing failed:', type(error).__name__, flush=True)
            return self.send_json(500, {'error':'Inference failed'})
        self.send_json(200, answer)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--bind', default='127.0.0.1')
    parser.add_argument('--models', nargs='+', choices=VISION+OCR, default=['clip','eslav'])
    parser.add_argument('--cuda', action='store_true')
    parser.add_argument('--device', type=int, default=0)
    parser.add_argument('--threads', type=int, default=2)
    parser.add_argument('--batch', type=int, choices=range(1,25), default=8)
    parser.add_argument('--side', type=int, choices=(480,640,960,1280), default=640)
    parser.add_argument('--vlm', default='')
    parser.add_argument('--vlm-port', type=int, default=8080)
    args = parser.parse_args()
    address = ipaddress.IPv4Address(args.bind)
    if not (address.is_loopback or any(address in ipaddress.ip_network(net)
            for net in ('10.0.0.0/8','172.16.0.0/12','192.168.0.0/16'))):
        parser.error('Use a private LAN IPv4 address')
    engine = Engine(args.models, args.cuda, args.device, args.threads,
                    args.side, args.vlm, args.vlm_port)
    os.umask(0o077)
    with Listener((args.bind, 9443), Handler) as server:
        server.context, pin, server.token = pairing(ROOT / 'pairing')
        server.batch, server.engine = args.batch, engine
        print(f'IP {args.bind}\nSHA-256 {pin}\nKey {server.token}', flush=True)
        server.serve_forever()


if __name__ == '__main__':
    main()
