import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.Arrays;

/** Assina um APK com o esquema v2 (RSA PKCS#1 v1.5 + SHA-256). Uso: ApkSignV2 entrada.apk saida.apk chave.p12 senha.txt alias */
public class ApkSignV2 {
    public static void main(String[] a) throws Exception {
        byte[] apk = Files.readAllBytes(Paths.get(a[0]));
        char[] pw = new String(Files.readAllBytes(Paths.get(a[3])), "UTF-8").trim().toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(a[2])) { ks.load(in, pw); }
        PrivateKey key = (PrivateKey) ks.getKey(a[4], pw);
        X509Certificate cert = (X509Certificate) ks.getCertificate(a[4]);

        int eocd = -1;
        for (int i = apk.length - 22; i >= 0; i--) if (u32(apk, i) == 0x06054b50L) { eocd = i; break; }
        if (eocd < 0) throw new IllegalStateException("fim do zip nao encontrado");
        int cdSize = (int) u32(apk, eocd + 12), cdOff = (int) u32(apk, eocd + 16);
        if (cdOff + cdSize != eocd) throw new IllegalStateException("zip com formato inesperado");

        byte[] digest = contentDigest(new byte[][] {
                Arrays.copyOfRange(apk, 0, cdOff),
                Arrays.copyOfRange(apk, cdOff, eocd),
                Arrays.copyOfRange(apk, eocd, apk.length) });
        final int alg = 0x0103; // RSASSA-PKCS1-v1_5 com SHA2-256
        byte[] signedData = cat(lp(lp(cat(le32(alg), lp(digest)))), lp(lp(cert.getEncoded())), lp(new byte[0]));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(key);
        s.update(signedData);
        byte[] signer = cat(lp(signedData), lp(lp(cat(le32(alg), lp(s.sign())))), lp(cert.getPublicKey().getEncoded()));
        byte[] pair = cat(le32(0x7109871a), lp(lp(signer)));
        byte[] pairs = cat(le64(pair.length), pair);
        long size = pairs.length + 8 + 16;
        byte[] block = cat(le64(size), pairs, le64(size), "APK Sig Block 42".getBytes("US-ASCII"));

        byte[] tail = Arrays.copyOfRange(apk, eocd, apk.length);
        System.arraycopy(le32(cdOff + block.length), 0, tail, 16, 4);
        try (OutputStream o = new FileOutputStream(a[1])) {
            o.write(apk, 0, cdOff);
            o.write(block);
            o.write(apk, cdOff, eocd - cdOff);
            o.write(tail);
        }
        System.out.println("assinado (v2): " + a[1]);
    }

    static byte[] contentDigest(byte[][] sections) throws Exception {
        ByteArrayOutputStream chunks = new ByteArrayOutputStream();
        int count = 0;
        for (byte[] sec : sections) {
            for (int p = 0; p < sec.length; p += 1 << 20) {
                int n = Math.min(1 << 20, sec.length - p);
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                md.update((byte) 0xa5);
                md.update(le32(n));
                md.update(sec, p, n);
                chunks.write(md.digest());
                count++;
            }
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update((byte) 0x5a);
        md.update(le32(count));
        md.update(chunks.toByteArray());
        return md.digest();
    }

    static long u32(byte[] b, int o) {
        return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16 | (b[o + 3] & 0xffL) << 24;
    }

    static byte[] le32(long v) { return new byte[] { (byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24) }; }

    static byte[] le64(long v) {
        byte[] r = new byte[8];
        for (int i = 0; i < 8; i++) r[i] = (byte) (v >> (8 * i));
        return r;
    }

    static byte[] lp(byte[] x) { return cat(le32(x.length), x); }

    static byte[] cat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }
}
