"""Подпись APK (схема v2, Android 7+) на чистом Python, без Java.
python sign.py ключ.json вход.apk выход.apk    — если файла ключа нет, он создаётся.
Файл ключа секретный: без него нельзя выпустить обновление, с ним его может выпустить любой."""
import base64, datetime, hashlib, json, os, secrets, struct, sys

E = 65537
u32 = lambda n: struct.pack('<I', n)
u64 = lambda n: struct.pack('<Q', n)
lp = lambda b: u32(len(b)) + b


def prime(bits):
    small = [p for p in range(3, 2000, 2) if all(p % q for q in range(3, int(p ** .5) + 1, 2))]
    while True:
        n = secrets.randbits(bits) | (3 << (bits - 2)) | 1
        if any(n % p == 0 for p in small) or (n - 1) % E == 0:
            continue
        d, s = n - 1, 0
        while d % 2 == 0:
            d, s = d // 2, s + 1
        for _ in range(40):
            x = pow(secrets.randbelow(n - 3) + 2, d, n)
            if x in (1, n - 1):
                continue
            for _ in range(s - 1):
                x = x * x % n
                if x == n - 1:
                    break
            else:
                break
        else:
            return n


def der(tag, *parts):
    b = b''.join(parts)
    n = len(b)
    if n < 128:
        return bytes([tag, n]) + b
    k = (n.bit_length() + 7) // 8
    return bytes([tag, 128 | k]) + n.to_bytes(k, 'big') + b


num = lambda n: der(2, n.to_bytes(n.bit_length() // 8 + 1, 'big'))
SHA_RSA = der(0x30, bytes.fromhex('06092a864886f70d01010b0500'))


def rsa_sign(key, data):
    n, d = int(key['n'], 16), int(key['d'], 16)
    k = (n.bit_length() + 7) // 8
    t = bytes.fromhex('3031300d060960864801650304020105000420') + hashlib.sha256(data).digest()
    m = int.from_bytes(b'\0\1' + b'\xff' * (k - len(t) - 3) + b'\0' + t, 'big')
    s = pow(m, d, n)
    assert pow(s, E, n) == m
    return s.to_bytes(k, 'big')


def new_key():
    p, q = prime(1536), prime(1536)
    n = p * q
    key = {'n': hex(n), 'd': hex(pow(E, -1, (p - 1) * (q - 1)))}
    spki = der(0x30, der(0x30, bytes.fromhex('06092a864886f70d0101010500')), der(3, b'\0', der(0x30, num(n), num(E))))
    name = der(0x30, der(0x31, der(0x30, bytes.fromhex('0603550403'), der(0x0c, b'Chess Bit'))))
    now = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=1)
    span = der(0x30, der(0x17, now.strftime('%y%m%d%H%M%SZ').encode()), der(0x18, b'20560101000000Z'))
    tbs = der(0x30, der(0xa0, num(2)), num(secrets.randbits(120) | 1), SHA_RSA, name, span, name, spki)
    key['spki'] = base64.b64encode(spki).decode()
    key['cert'] = base64.b64encode(der(0x30, tbs, SHA_RSA, der(3, b'\0', rsa_sign(key, tbs)))).decode()
    return key


def sign(key, apk):
    eocd = apk.rfind(b'PK\5\6')
    assert eocd >= 0 and eocd + 22 + struct.unpack_from('<H', apk, eocd + 20)[0] == len(apk), 'это не APK'
    size, cd = struct.unpack_from('<II', apk, eocd + 12)
    assert cd + size == eocd and apk[cd - 16:cd] != b'APK Sig Block 42', 'APK уже подписан'
    # в этот отпечаток конец архива входит с адресом оглавления, равным месту подписи, то есть исходному
    chunks = [part[i:i + 2 ** 20] for part in (apk[:cd], apk[cd:eocd], apk[eocd:]) for i in range(0, len(part), 2 ** 20)]
    top = hashlib.sha256(b'\x5a' + u32(len(chunks)) + b''.join(hashlib.sha256(b'\xa5' + lp(c)).digest() for c in chunks)).digest()
    alg = u32(0x0103)
    data = lp(lp(alg + lp(top))) + lp(lp(base64.b64decode(key['cert']))) + lp(b'')
    signer = lp(data) + lp(lp(alg + lp(rsa_sign(key, data)))) + lp(base64.b64decode(key['spki']))
    value = u32(0x7109871a) + lp(lp(signer))
    pairs = u64(len(value)) + value
    total = u64(len(pairs) + 24)
    block = total + pairs + total + b'APK Sig Block 42'
    end = bytearray(apk[eocd:])
    struct.pack_into('<I', end, 16, cd + len(block))
    return apk[:cd] + block + apk[cd:eocd] + bytes(end)


if __name__ == '__main__':
    kf, src, dst = sys.argv[1:]
    if not os.path.exists(kf):
        with open(kf, 'x') as f:
            json.dump(new_key(), f)
        print('Создан новый ключ')
    with open(kf) as f:
        k = json.load(f)
    with open(src, 'rb') as f:
        res = sign(k, f.read())
    with open(dst, 'wb') as f:
        f.write(res)
    print('Подписан', os.path.basename(dst), len(res), 'байт; отпечаток ключа', hashlib.sha256(base64.b64decode(k['cert'])).hexdigest())
