package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TarSingleFileExtractorTest {

    @Test
    void validatesMalformedHeadersTruncatedStreamsPaxAndBinaryNumbers(@TempDir Path tempDir) throws Exception {
        Path dest = tempDir.resolve("out.bin");

        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(new byte[0]), dest, -1L, null))
                .isInstanceOf(IllegalArgumentException.class);

        // Truncated header (<512 bytes) and empty stream
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(new byte[100]), dest, 1024L, null))
                .isInstanceOf(EOFException.class);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(new byte[0]), dest, 1024L, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no regular file");

        // Checksum mismatch & non-octal checksum field
        byte[] validTar = TestTarArchives.singleRegularFile("ok.txt", "hello".getBytes(StandardCharsets.UTF_8));
        byte[] badChecksum = Arrays.copyOf(validTar, validTar.length);
        badChecksum[0] ^= 0x01;
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(badChecksum), dest, 1024L, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("checksum");

        byte[] nonOctalChecksum = Arrays.copyOf(validTar, validTar.length);
        nonOctalChecksum[148] = (byte) '9';
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(nonOctalChecksum), dest, 1024L, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("checksum");

        // Regular typeflag '0' carrying unexpected non-empty linkname -> rejected and abort invoked
        byte[] regWithLinkname = buildCustomHeader("file.txt", (byte) '0', "evil-target", 0L);
        AtomicBoolean aborted = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(regWithLinkname), dest, 1024L, () -> aborted.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("linkname");
        assertThat(aborted.get()).isTrue();

        // Unknown non-regular typeflag ('Z')
        byte[] unknownType = buildCustomHeader("file.txt", (byte) 'Z', "", 0L);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(unknownType), dest, 1024L, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("0x5a");

        // Truncated payload & truncated padding
        byte[] truncatedPayload = Arrays.copyOf(validTar, 512 + 2);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(truncatedPayload), dest, 1024L, null))
                .isInstanceOf(EOFException.class);
        byte[] truncatedPadding = Arrays.copyOf(validTar, 512 + 10);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(truncatedPadding), dest, 1024L, null))
                .isInstanceOf(EOFException.class);

        // Malformed PAX records (missing space, non-integer length, out-of-bounds length, invalid size, negative size)
        for (String rawPax : new String[]{
                "malformed_no_space\n",
                "xx size=5\n",
                "999 size=5\n",
                "12 size=abc\n",
                "11 size=-5\n"
        }) {
            byte[] badPaxTar = buildRawPaxArchive(rawPax.getBytes(StandardCharsets.UTF_8));
            assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                    new ByteArrayInputStream(badPaxTar), dest, 1024L, null))
                    .isInstanceOf(IOException.class);
        }

        // Valid PAX archive carrying extra metadata (mtime, empty linkpath, key-less line) + trailing zero blocks
        ByteArrayOutputStream richPaxArchive = new ByteArrayOutputStream();
        byte[] richPaxRecords = "16 mtime=123456\n13 no_equals\n13 linkpath=\n9 size=5\n"
                .getBytes(StandardCharsets.UTF_8);
        richPaxArchive.write(buildCustomHeader("PaxHeaders.0/f", (byte) 'x', "", richPaxRecords.length));
        richPaxArchive.write(richPaxRecords);
        richPaxArchive.write(new byte[512 - (richPaxRecords.length % 512)]);
        richPaxArchive.write(buildCustomHeader("f", (byte) '0', "", 5L));
        richPaxArchive.write("hello".getBytes(StandardCharsets.UTF_8));
        richPaxArchive.write(new byte[512 - 5]);
        richPaxArchive.write(new byte[33 * 512]);
        TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(richPaxArchive.toByteArray()), dest, 1024L, null);
        assertThat(Files.readString(dest, StandardCharsets.UTF_8)).isEqualTo("hello");

        // Non-EOF IOException during channel write (dest is an existing directory) triggers onAbort
        Path dirDest = Files.createDirectory(tempDir.resolve("existing-dir"));
        AtomicBoolean writeAborted = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(validTar), dirDest, 1024L, () -> writeAborted.set(true)))
                .isInstanceOf(IOException.class);
        assertThat(writeAborted.get()).isTrue();

        // Excessive PAX header size (>64 KiB), excessive GNU longname (>16 KiB), and >8 metadata headers
        byte[] hugePaxHdr = buildCustomHeader("PaxHeader", (byte) 'x', "", 70_000L);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(hugePaxHdr), dest, 1024L, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("PAX");

        byte[] hugeGnuHdr = buildCustomHeader("././@LongLink", (byte) 'L', "", 20_000L);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(hugeGnuHdr), dest, 1024L, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("GNU");

        ByteArrayOutputStream manyMeta = new ByteArrayOutputStream();
        for (int i = 0; i < 9; i++) {
            manyMeta.write(buildCustomHeader("GlobalPax", (byte) 'g', "", 0L));
        }
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(manyMeta.toByteArray()), dest, 1024L, null))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("metadata headers");

        // Truncated PAX metadata payload
        byte[] shortPax = buildCustomHeader("PaxHeader", (byte) 'x', "", 32L);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(shortPax), dest, 1024L, null))
                .isInstanceOf(EOFException.class);

        // parseTarNumber binary negative, binary overflow, blank octal, and invalid octal digit
        byte[] negBin = new byte[12];
        negBin[0] = (byte) 0xC0;
        assertThatThrownBy(() -> TarSingleFileExtractor.parseTarNumber(negBin, 0, 12))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Negative");

        byte[] overflowBin = new byte[12];
        overflowBin[0] = (byte) 0x80;
        overflowBin[1] = (byte) 0x7F;
        assertThatThrownBy(() -> TarSingleFileExtractor.parseTarNumber(overflowBin, 0, 12))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("overflow");

        assertThat(TarSingleFileExtractor.parseTarNumber(new byte[12], 0, 12)).isZero();

        byte[] badOctal = "   89  \0".getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> TarSingleFileExtractor.parseTarNumber(badOctal, 0, badOctal.length))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("octal");
    }

    private static byte[] buildRawPaxArchive(byte[] rawPaxPayload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(buildCustomHeader("PaxHeaders.0/f", (byte) 'x', "", rawPaxPayload.length));
        out.write(rawPaxPayload);
        int rem = rawPaxPayload.length % 512;
        if (rem != 0) {
            out.write(new byte[512 - rem]);
        }
        out.write(buildCustomHeader("f", (byte) '0', "", 0L));
        out.write(new byte[1024]);
        return out.toByteArray();
    }

    private static byte[] buildCustomHeader(String name, byte typeFlag, String linkName, long size) {
        byte[] hdr = new byte[512];
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nb, 0, hdr, 0, Math.min(nb.length, 100));
        writeOctal(hdr, 100, 8, 0644);
        writeOctal(hdr, 124, 12, size);
        for (int i = 148; i < 156; i++) {
            hdr[i] = (byte) ' ';
        }
        hdr[156] = typeFlag;
        byte[] lb = linkName.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(lb, 0, hdr, 157, Math.min(lb.length, 100));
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
