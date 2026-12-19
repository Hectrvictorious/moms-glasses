"""A pretend Swan's Island Boat for the desk and the test phone: its site's conditions.json, and the family's messages
sealed as the boat app seals them (site/index.html, "Shared data": AES-GCM under the family key, the envelope's clear
fields bound in as "v1|fp|id|k|ts"), with a throwaway family key.
"""
import base64, datetime, hashlib, json, os

from cryptography.hazmat.primitives.ciphers.aead import AESGCM


def b64u(b):
    return base64.urlsafe_b64encode(b).decode().rstrip('=')


class Family:
    """A throwaway family key, its fingerprint, and the family link the boat app's Info tab sends."""

    def __init__(self):
        self.key = os.urandom(32)
        self.raw = b64u(self.key)
        self.fp = hashlib.sha256(self.key).hexdigest()[:8]
        self.link = 'https://hectrvictorious.github.io/swans-island-boat/#join=%s&who=sarah' % self.raw
        self.n = 0

    def seal(self, k, payload, ts):
        self.n += 1
        env = {'v': 1, 'fp': self.fp, 'id': 'e2e%09d' % self.n, 'k': k, 'ts': ts}
        iv = os.urandom(12)
        aad = ('v1|%s|%s|%s|%s' % (env['fp'], env['id'], k, ts)).encode()
        env['iv'] = b64u(iv)
        env['ct'] = b64u(AESGCM(self.key).encrypt(iv, json.dumps(payload).encode(), aad))
        return env


def conditions(now, wind=9, gust=14, deg=315):
    """The site's conditions.json as of [now] (a datetime with its zone): the same made-up wind every hour for three
    days, and a 511 notice."""
    hour = int(now.timestamp()) // 3600
    return {
        'generatedAt': now.astimezone(datetime.timezone.utc).isoformat(),
        'marine': {'zone': 'ANZ052', 'updated': (now - datetime.timedelta(hours=1)).isoformat(), 'periods': []},
        'alerts': [],
        'hourly': [],
        'grid': [{'h': h, 'w': wind, 'g': gust, 'd': deg, 'f': 30, 'x': None} for h in range(hour - 3, hour + 80)],
        'tides': [],
        'ferry511': [
            {'id': '2971', 'route': 'Swans Island to Bass Harbor', 'status': '', 'notices': [], 'icon': 'green'},
            {'id': '2972', 'route': 'Bass Harbor to Swans Island', 'status': 'Delayed',
             'notices': ['The 3:00 PM is running 30 minutes late (made up).'], 'icon': 'yellow'},
        ],
    }


def site(root, now, family, events):
    """The boat app's site in [root]: conditions.json, and data/sync.json holding [events] as its saved copy."""
    os.makedirs(os.path.join(root, 'data'), exist_ok=True)
    with open(os.path.join(root, 'conditions.json'), 'w') as fh: json.dump(conditions(now), fh)
    with open(os.path.join(root, 'data', 'sync.json'), 'w') as fh:
        json.dump({'v': 1, 'note': 'made up for the test', 'events': events}, fh)
