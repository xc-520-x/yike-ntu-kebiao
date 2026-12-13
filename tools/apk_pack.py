"""Build APK from an aapt2 .ap_ + d8 classes.dex + staged assets, without a zip library.

Why this exists: on this machine every general-purpose zip writer available
(.NET ZipFile update mode) wrote entries whose declared size did not match the
payload, and python zipfile on an aapt2 archive flipped the compression method
byte. So the archive is built from byte zero: local file headers, central
directory and EOCD are all written by hand, and resources.arsc stays STORED
(required for Android 11+).

usage: python apk_pack.py <linked.ap_> <classes.dex> <assets_dir> <out.apk>
"""
import os
import struct
import sys
import zlib

LFH = '<IHHHHHIIIHH'
CDH = '<IHHHHHHIIIHHHHHII'
EOCD = '<IHHHHIIH'
DOS_DATE = (0x21 << 9)          # 1980-01-01
DOS_TIME = 0


def raw_deflate(data):
    co = zlib.compressobj(9, zlib.DEFLATED, -15)
    return co.compress(data) + co.flush()


def walk_local_headers(data):
    """Yield (name, method, crc, comp, uncomp, payload) from a zip's local headers."""
    i = 0
    n = len(data)
    while True:
        j = data.find(b'PK\x03\x04', i)
        if j < 0 or j + 30 > n:
            return
        (sig, ver, flag, method, t, d, crc, comp, uncomp,
         nlen, elen) = struct.unpack(LFH, data[j:j + 30])
        name = data[j + 30:j + 30 + nlen]
        start = j + 30 + nlen + elen
        end = start + comp if method else start + uncomp
        yield name, method, crc, comp, uncomp, bytes(data[start:end])
        i = j + 4


def main():
    linked, dex, assets_dir, out = sys.argv[1:5]
    src = open(linked, 'rb').read()

    items = []      # (name, method, crc, comp, uncomp, payload)
    seen = set()
    for name, method, crc, comp, uncomp, payload in walk_local_headers(src):
        if name in seen:
            continue
        seen.add(name)
        if name.endswith(b'resources.arsc'):
            raw = payload if method == 0 else zlib.decompress(payload, -15)
            items.append((name, 0, zlib.crc32(raw) & 0xFFFFFFFF,
                          len(raw), len(raw), raw))
            continue
        items.append((name, method, crc, comp, uncomp, payload))

    dex_bytes = open(dex, 'rb').read()
    body = raw_deflate(dex_bytes)
    items.append((b'classes.dex', 8, zlib.crc32(dex_bytes) & 0xFFFFFFFF,
                  len(body), len(dex_bytes), body))

    base = assets_dir.rstrip('\\/')
    for root, _dirs, names in os.walk(base):
        for fn in sorted(names):
            full = os.path.join(root, fn)
            rel = 'assets/' + os.path.relpath(full, base).replace('\\', '/')
            raw = open(full, 'rb').read()
            body = raw_deflate(raw)
            items.append((rel.encode('utf-8'), 8, zlib.crc32(raw) & 0xFFFFFFFF,
                          len(body), len(raw), body))

    buf = bytearray()
    centrals = bytearray()
    for name, method, crc, comp, uncomp, payload in items:
        offset = len(buf)
        buf += struct.pack(LFH, 0x04034B50, 20, 0, method, DOS_TIME, DOS_DATE,
                           crc, comp, uncomp, len(name), 0)
        buf += name
        buf += payload
        centrals += struct.pack(CDH, 0x02014B50, 20, 20, 0, method, DOS_TIME, DOS_DATE,
                                crc, comp, uncomp, len(name), 0, 0, 0, 0, 0, offset)
        centrals += name
    cd_start = len(buf)
    buf += centrals
    buf += struct.pack(EOCD, 0x06054B50, 0, 0, len(items), len(items),
                       len(centrals), cd_start, 0)
    open(out, 'wb').write(bytes(buf))
    print('apk_pack: entries=%d size=%d' % (len(items), len(buf)))


if __name__ == '__main__':
    main()