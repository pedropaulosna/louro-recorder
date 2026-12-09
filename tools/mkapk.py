"""Monta o APK sem SDK/aapt: AndroidManifest.xml binario (AXML), icone adaptativo (XML binario + 2 PNG),
resources.arsc feito a mao e o zip sem assinatura (resources.arsc guardado sem compressao e alinhado em 4 bytes,
como o Android exige para targetSdk >= 30).

Uso: python tools/mkapk.py <pasta de saida> <pasta com fg.png e bg.png do icone>
"""
import os, struct, sys, zipfile

ANDROID_NS = "http://schemas.android.com/apk/res/android"
RES = {"label": 0x01010001, "icon": 0x01010002, "name": 0x01010003, "permission": 0x01010006, "exported": 0x01010010,
       "drawable": 0x01010199, "minSdkVersion": 0x0101020c, "versionCode": 0x0101021b,
       "versionName": 0x0101021c, "targetSdkVersion": 0x01010270}
NONE = 0xFFFFFFFF
T_REFERENCE, T_STRING, T_INT_DEC, T_BOOL = 0x01, 0x03, 0x10, 0x12

class Ref(int):
    """Referencia a um recurso do app (@mipmap/...)."""

def A(n, v): return ("android", n, v)
def P(n, v): return (None, n, v)

PKG, APP = "com.louro.recorder", "Louro Recorder"
# recursos do app: tipo 1 = mipmap
MIPMAP = ["ic_launcher", "ic_launcher_fg", "ic_launcher_bg"]
ID = {n: Ref(0x7f010000 + i) for i, n in enumerate(MIPMAP)}
ARQ = {"ic_launcher": "res/mipmap-nodpi/ic_launcher.xml",
       "ic_launcher_fg": "res/mipmap-nodpi/ic_launcher_fg.png",
       "ic_launcher_bg": "res/mipmap-nodpi/ic_launcher_bg.png"}

manifest = ("manifest", [P("package", PKG), A("versionCode", 5), A("versionName", "1.4")], [
    ("uses-sdk", [A("minSdkVersion", 29), A("targetSdkVersion", 36)], []),
    ("uses-permission", [A("name", "android.permission.MANAGE_EXTERNAL_STORAGE")], []),
    ("application", [A("label", APP), A("icon", ID["ic_launcher"])], [
        ("activity", [A("label", APP), A("name", PKG + ".MainActivity"), A("exported", True)], [
            ("intent-filter", [], [
                ("action", [A("name", "android.intent.action.MAIN")], []),
                ("category", [A("name", "android.intent.category.LAUNCHER")], []),
            ]),
        ]),
        # le so a notificacao de chamada do WhatsApp (nome do contato); fica inativo ate liberar o acesso
        ("service", [A("label", APP), A("name", PKG + ".Ouvinte"),
                     A("permission", "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"), A("exported", True)], [
            ("intent-filter", [], [
                ("action", [A("name", "android.service.notification.NotificationListenerService")], []),
            ]),
        ]),
    ]),
])

icone = ("adaptive-icon", [], [
    ("background", [A("drawable", ID["ic_launcher_bg"])], []),
    ("foreground", [A("drawable", ID["ic_launcher_fg"])], []),
])


def pool(strs):
    """String pool UTF-16."""
    offs, data = [], b""
    for s in strs:
        offs.append(len(data))
        u = s.encode("utf-16-le")
        data += struct.pack("<H", len(u) // 2) + u + b"\0\0"
    data += b"\0" * (-len(data) % 4)
    start = 28 + 4 * len(strs)
    return (struct.pack("<HHIIIIII", 1, 28, start + len(data), len(strs), 0, 0, start, 0)
            + b"".join(struct.pack("<I", o) for o in offs) + data)


def axml(tree):
    used = set()
    def collect(n):
        for ns, name, v in n[1]:
            if ns == "android": used.add(name)
        for k in n[2]: collect(k)
    collect(tree)
    resnames = sorted(used, key=lambda x: RES[x])
    strings = list(resnames)
    def S(s):
        if s not in strings: strings.append(s)
        return strings.index(s)
    line = [0]
    def node(t, ext):
        line[0] += 1
        return struct.pack("<HHIII", t, 16, 16 + len(ext), line[0], NONE) + ext
    def elem(n):
        tag, attrs, kids = n
        recs = []
        for ns, name, v in attrs:
            nsi = S(ANDROID_NS) if ns == "android" else NONE
            ni = S(name)
            if isinstance(v, Ref):
                raw, typ, data = NONE, T_REFERENCE, int(v)
            elif isinstance(v, bool):
                raw, typ, data = NONE, T_BOOL, (NONE if v else 0)
            elif isinstance(v, int):
                raw, typ, data = NONE, T_INT_DEC, v
            else:
                raw = S(v); typ, data = T_STRING, raw
            rid = RES[name] if ns == "android" else 0
            recs.append((rid, struct.pack("<IIIHBBI", nsi, ni, raw, 8, 0, typ, data)))
        recs.sort(key=lambda r: r[0])
        ti = S(tag)
        ext = struct.pack("<IIHHHHHH", NONE, ti, 20, 20, len(recs), 0, 0, 0) + b"".join(r[1] for r in recs)
        out = node(0x0102, ext)
        for k in kids: out += elem(k)
        return out + node(0x0103, struct.pack("<II", NONE, ti))
    nsx = struct.pack("<II", S("android"), S(ANDROID_NS))
    body = node(0x0100, nsx) + elem(tree) + node(0x0101, nsx)
    rmap = struct.pack("<HHI", 0x0180, 8, 8 + 4 * len(resnames)) + b"".join(struct.pack("<I", RES[n]) for n in resnames)
    payload = pool(strings) + rmap + body
    return struct.pack("<HHI", 3, 8, 8 + len(payload)) + payload


def read_pool(b, off):
    n, sc, fl, ss, st = struct.unpack_from("<IIIII", b, off + 8)
    out = []
    for i in range(n):
        p = off + ss + struct.unpack_from("<I", b, off + 28 + 4 * i)[0]
        L = struct.unpack_from("<H", b, p)[0]
        out.append(b[p + 2:p + 2 + 2 * L].decode("utf-16-le"))
    return out


def decode(b):
    t, hs, size = struct.unpack_from("<HHI", b, 0)
    assert t == 3 and size == len(b)
    off, strs, rids, out, depth = 8, [], [], [], 0
    while off < len(b):
        t, hs, sz = struct.unpack_from("<HHI", b, off)
        if t == 1:
            strs = read_pool(b, off)
        elif t == 0x0180:
            rids = list(struct.unpack_from("<%dI" % ((sz - 8) // 4), b, off + 8))
        elif t == 0x0102:
            ns, name, ast, asz, cnt = struct.unpack_from("<IIHHH", b, off + 16)
            attrs, prev = [], -1
            for i in range(cnt):
                ans, an, raw, vs, r0, typ, data = struct.unpack_from("<IIIHBBI", b, off + 16 + ast + i * asz)
                rid = rids[an] if an < len(rids) else 0
                assert rid >= prev, "atributos fora de ordem"
                prev = rid
                if typ == T_STRING: val = strs[raw]
                elif typ == T_BOOL: val = "true" if data else "false"
                elif typ == T_REFERENCE: val = "@0x%08x" % data
                else: val = str(data)
                attrs.append('%s%s="%s"' % ("android:" if ans != NONE else "", strs[an], val))
            out.append("  " * depth + "<" + strs[name] + (" " + " ".join(attrs) if attrs else "") + ">")
            depth += 1
        elif t == 0x0103:
            depth -= 1
        off += sz
    return "\n".join(out)


def arsc():
    """resources.arsc com um pacote (0x7f), um tipo (mipmap) e uma configuracao (nodpi)."""
    values = pool([ARQ[n] for n in MIPMAP])
    types = pool(["mipmap"])
    keys = pool(MIPMAP)
    n = len(MIPMAP)
    spec = struct.pack("<HHI", 0x0202, 16, 16 + 4 * n) + struct.pack("<BBHI", 1, 0, 0, n) + b"\0" * (4 * n)
    config = bytearray(64)
    struct.pack_into("<I", config, 0, 64)
    struct.pack_into("<H", config, 14, 0xFFFF)   # densidade: nodpi (o sistema nao redimensiona ao carregar)
    entries = b"".join(struct.pack("<HHI", 8, 0, i) + struct.pack("<HBBI", 8, 0, T_STRING, i) for i in range(n))
    hdr = 20 + len(config)
    start = hdr + 4 * n
    tchunk = (struct.pack("<HHI", 0x0201, hdr, start + len(entries)) + struct.pack("<BBHII", 1, 0, 0, n, start)
              + bytes(config) + b"".join(struct.pack("<I", 16 * i) for i in range(n)) + entries)
    name = PKG.encode("utf-16-le").ljust(256, b"\0")
    body = types + keys + spec + tchunk
    pkg = (struct.pack("<HHI", 0x0200, 288, 288 + len(body)) + struct.pack("<I", 0x7f) + name
           + struct.pack("<IIIII", 288, 1, 288 + len(types), n, 0) + body)
    return struct.pack("<HHII", 2, 12, 12 + len(values) + len(pkg), 1) + values + pkg


def check_arsc(b):
    """Le o resources.arsc de volta e devolve {id: arquivo}."""
    t, hs, size, npk = struct.unpack_from("<HHII", b, 0)
    assert t == 2 and size == len(b) and npk == 1
    values = read_pool(b, 12)
    p = 12 + struct.unpack_from("<I", b, 16)[0]
    t, hs, psize = struct.unpack_from("<HHI", b, p)
    assert t == 0x0200 and hs == 288
    pid = struct.unpack_from("<I", b, p + 8)[0]
    tstr, _, kstr, _ = struct.unpack_from("<IIII", b, p + 268)
    keys = read_pool(b, p + kstr)
    off, out = p + 288, {}
    while off < p + psize:
        t, hs, sz = struct.unpack_from("<HHI", b, off)
        if t == 0x0201:
            tid, fl, _, cnt, start = struct.unpack_from("<BBHII", b, off + 8)
            dens = struct.unpack_from("<H", b, off + 20 + 14)[0]
            for i in range(cnt):
                eo = struct.unpack_from("<I", b, off + hs + 4 * i)[0]
                if eo == NONE: continue
                esz, efl, key = struct.unpack_from("<HHI", b, off + start + eo)
                vsz, r0, vt, vd = struct.unpack_from("<HBBI", b, off + start + eo + esz)
                rid = (pid << 24) | (tid << 16) | i
                out[rid] = (keys[key], values[vd], "dens=0x%04x" % dens)
        off += sz
    return out


def add_stored_aligned(z, arcname, data):
    """Entrada sem compressao com os dados comecando em multiplo de 4 (campo extra 0xD935, como o apksigner)."""
    zi = zipfile.ZipInfo(arcname, date_time=(2026, 12, 8, 0, 0, 0))
    zi.compress_type = zipfile.ZIP_STORED
    pos = z.fp.tell() + 30 + len(arcname.encode("utf-8"))
    extra_len = 6 + (-(pos + 6) % 4)
    zi.extra = struct.pack("<HHH", 0xD935, extra_len - 4, 4) + b"\0" * (extra_len - 6)
    z.writestr(zi, data)


outdir, icondir = sys.argv[1], sys.argv[2]
man = axml(manifest)
ico = axml(icone)
res = arsc()
with open(os.path.join(outdir, "AndroidManifest.xml"), "wb") as f:
    f.write(man)
print(decode(man))
print(decode(ico))
for rid, v in sorted(check_arsc(res).items()):
    print("0x%08x" % rid, *v)
apk = os.path.join(outdir, "louro-unsigned.apk")
with zipfile.ZipFile(apk, "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("AndroidManifest.xml", man)
    add_stored_aligned(z, "resources.arsc", res)
    z.write(os.path.join(outdir, "dex", "classes.dex"), "classes.dex")
    z.writestr(ARQ["ic_launcher"], ico)
    add_stored_aligned(z, ARQ["ic_launcher_fg"], open(os.path.join(icondir, "fg.png"), "rb").read())
    add_stored_aligned(z, ARQ["ic_launcher_bg"], open(os.path.join(icondir, "bg.png"), "rb").read())
with zipfile.ZipFile(apk) as z:
    for zi in z.infolist():
        data_off = zi.header_offset + 30 + len(zi.filename.encode("utf-8")) + len(zi.extra)
        print("  %-40s %s dados em %d%s" % (zi.filename, "guardado" if zi.compress_type == 0 else "comprimido",
                                           data_off, " (alinhado)" if data_off % 4 == 0 else ""))
print("APK sem assinatura:", os.path.getsize(apk), "bytes")
