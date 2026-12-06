package io.github.jaeseongs95.sonarkotranslator.sync;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

final class TestTarArchives {

    private TestTarArchives() {
    }

    static byte[] singleRegularFile(String name, byte[] payload) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeEntry(out, name, (byte) '0', "", payload, payload.length, false);
            out.write(new byte[1024]);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] paxRegularFile(String name, byte[] payload, String extraPaxKeyValue) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            StringBuilder pax = new StringBuilder();
            appendPaxRecord(pax, "size=" + payload.length);
            if (extraPaxKeyValue != null && !extraPaxKeyValue.isEmpty()) {
                appendPaxRecord(pax, extraPaxKeyValue);
            }
            byte[] paxBytes = pax.toString().getBytes(StandardCharsets.UTF_8);
            writeEntry(out, "PaxHeaders.0/" + name, (byte) 'x', "", paxBytes, paxBytes.length, false);
            writeEntry(out, name, (byte) '0', "", payload, 0L, false);
            out.write(new byte[1024]);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] gnuLongNameRegularFile(String longName, byte[] payload) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] nameBytes = (longName + "\0").getBytes(StandardCharsets.UTF_8);
            writeEntry(out, "././@LongLink", (byte) 'L', "", nameBytes, nameBytes.length, true);
            writeEntry(out, longName.substring(0, Math.min(99, longName.length())), (byte) '0', "",
                    payload, payload.length, true);
            out.write(new byte[1024]);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] nonRegularEntry(String name, byte typeFlag, String linkTarget) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeEntry(out, name, typeFlag, linkTarget, new byte[0], 0L, false);
            out.write(new byte[1024]);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] declaredSizeHeaderOnly(String name, long declaredSize) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(buildHeader(name, (byte) '0', "", declaredSize, false));
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] twoRegularFiles(String name1, byte[] payload1, String name2, byte[] payload2) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeEntry(out, name1, (byte) '0', "", payload1, payload1.length, false);
            writeEntry(out, name2, (byte) '0', "", payload2, payload2.length, false);
            out.write(new byte[1024]);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void appendPaxRecord(StringBuilder out, String keyEqVal) {
        String suffix = " " + keyEqVal + "\n";
        int suffixBytes = suffix.getBytes(StandardCharsets.UTF_8).length;
        int len = String.valueOf(suffixBytes + 1).length() + suffixBytes;
        while (String.valueOf(len).length() + suffixBytes != len) {
            len = String.valueOf(len).length() + suffixBytes;
        }
        out.append(len).append(suffix);
    }

    private static void writeEntry(
            ByteArrayOutputStream out,
            String name,
            byte typeFlag,
            String linkName,
            byte[] payload,
            long headerSize,
            boolean binarySize
    ) throws IOException {
        out.write(buildHeader(name, typeFlag, linkName, headerSize, binarySize));
        if (payload.length > 0) {
            out.write(payload);
            int rem = payload.length % 512;
            if (rem != 0) {
                out.write(new byte[512 - rem]);
            }
        }
    }

    private static byte[] buildHeader(
            String name,
            byte typeFlag,
            String linkName,
            long size,
            boolean binarySize
    ) {
        byte[] hdr = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, hdr, 0, Math.min(nameBytes.length, 100));
        writeOctal(hdr, 100, 8, 0644);
        writeOctal(hdr, 108, 8, 0);
        writeOctal(hdr, 116, 8, 0);
        if (binarySize) {
            hdr[124] = (byte) 0x80;
            long v = size;
            for (int i = 11; i >= 1; i--) {
                hdr[124 + i] = (byte) (v & 0xFF);
                v >>>= 8;
            }
        } else {
            writeOctal(hdr, 124, 12, size);
        }
        writeOctal(hdr, 136, 12, 1_700_000_000L);
        for (int i = 148; i < 156; i++) {
            hdr[i] = (byte) ' ';
        }
        hdr[156] = typeFlag;
        if (linkName != null && !linkName.isEmpty()) {
            byte[] linkBytes = linkName.getBytes(StandardCharsets.UTF_8);
            System.arraycopy(linkBytes, 0, hdr, 157, Math.min(linkBytes.length, 100));
        }
        byte[] magic = "ustar\00000".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, hdr, 257, magic.length);
        long sum = 0;
        for (int i = 0; i < 512; i++) {
            sum += (hdr[i] & 0xFF);
        }
        writeOctal(hdr, 148, 7, sum);
        hdr[155] = (byte) ' ';
        return hdr;
    }

    private static void writeOctal(byte[] buf, int offset, int len, long value) {
        String oct = Long.toOctalString(value);
        int pad = len - 1 - oct.length();
        for (int i = 0; i < pad; i++) {
            buf[offset + i] = (byte) '0';
        }
        byte[] digits = oct.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(digits, 0, buf, offset + Math.max(0, pad), digits.length);
        buf[offset + len - 1] = 0;
    }
}
