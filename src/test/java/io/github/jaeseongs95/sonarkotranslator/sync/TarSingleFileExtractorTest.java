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

        // Truncated header (<512 bytes) invokes onAbort; pure 0-byte first-block EOF does not invoke onAbort
        AtomicBoolean truncAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(new byte[100]), dest, 1024L, () -> truncAbort.set(true)))
                .isInstanceOf(EOFException.class);
        assertThat(truncAbort.get()).isTrue();

        AtomicBoolean cleanEofAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(new byte[0]), dest, 1024L, () -> cleanEofAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no regular file");
        assertThat(cleanEofAbort.get()).isFalse();

        // All-zero first block and EOF after metadata header both invoke onAbort
        AtomicBoolean zeroFirstAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(new byte[512]), dest, 1024L, () -> zeroFirstAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no regular file");
        assertThat(zeroFirstAbort.get()).isTrue();

        AtomicBoolean afterMetaEofAbort = new AtomicBoolean();
        byte[] metaOnly = buildCustomHeader("PaxHeader", (byte) 'x', "", 0L);
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(metaOnly), dest, 1024L, () -> afterMetaEofAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no regular file");
        assertThat(afterMetaEofAbort.get()).isTrue();

        // Checksum mismatch & non-octal checksum field both invoke onAbort
        byte[] validTar = TestTarArchives.singleRegularFile("ok.txt", "hello".getBytes(StandardCharsets.UTF_8));
        byte[] badChecksum = Arrays.copyOf(validTar, validTar.length);
        badChecksum[0] ^= 0x01;
        AtomicBoolean badChecksumAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(badChecksum), dest, 1024L, () -> badChecksumAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("checksum");
        assertThat(badChecksumAbort.get()).isTrue();

        byte[] nonOctalChecksum = Arrays.copyOf(validTar, validTar.length);
        nonOctalChecksum[148] = (byte) '9';
        AtomicBoolean nonOctalAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(nonOctalChecksum), dest, 1024L, () -> nonOctalAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("checksum");
        assertThat(nonOctalAbort.get()).isTrue();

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

        // Truncated payload & truncated padding both invoke onAbort
        byte[] truncatedPayload = Arrays.copyOf(validTar, 512 + 2);
        AtomicBoolean truncPayloadAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(truncatedPayload), dest, 1024L, () -> truncPayloadAbort.set(true)))
                .isInstanceOf(EOFException.class);
        assertThat(truncPayloadAbort.get()).isTrue();

        byte[] truncatedPadding = Arrays.copyOf(validTar, 512 + 10);
        AtomicBoolean truncPadAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(truncatedPadding), dest, 1024L, () -> truncPadAbort.set(true)))
                .isInstanceOf(EOFException.class);
        assertThat(truncPadAbort.get()).isTrue();

        // Malformed PAX records (missing space, non-integer length, out-of-bounds, too-short, missing newline,
        // missing '=', empty key, invalid/negative/empty/overflow size)
        for (String rawPax : new String[]{
                "malformed_no_space\n",
                "xx size=5\n",
                "999 size=5\n",
                "2 x\n",
                "9 size=5X",
                "13 no_equals\n",
                "8 =val\n",
                "8 size=\n",
                "12 size=abc\n",
                "11 size=-5\n",
                "11 size=+5\n",
                "29 size=99999999999999999999\n"
        }) {
            byte[] badPaxTar = buildRawPaxArchive((byte) 'x', rawPax.getBytes(StandardCharsets.UTF_8), 0L, new byte[0]);
            AtomicBoolean paxBadAbort = new AtomicBoolean();
            assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                    new ByteArrayInputStream(badPaxTar), dest, 1024L, () -> paxBadAbort.set(true)))
                    .isInstanceOf(IOException.class);
            assertThat(paxBadAbort.get()).isTrue();
        }

        // Valid PAX archive carrying extra metadata (mtime, empty linkpath) + standard 20-block (10 KiB) & 32-block padding
        byte[] richPaxRecords = "16 mtime=123456\n13 linkpath=\n9 size=5\n".getBytes(StandardCharsets.UTF_8);
        byte[] rich20 = buildArchiveWithTrailingZeroBlocks(
                buildPaxHeaderAndFile((byte) 'x', richPaxRecords, "f", 5L, "hello".getBytes(StandardCharsets.UTF_8)),
                20
        );
        TarSingleFileExtractor.extractSingleRegularFile(new ByteArrayInputStream(rich20), dest, 1024L, null);
        assertThat(Files.readString(dest, StandardCharsets.UTF_8)).isEqualTo("hello");

        byte[] rich32 = buildArchiveWithTrailingZeroBlocks(
                buildPaxHeaderAndFile((byte) 'x', richPaxRecords, "f", 5L, "hello".getBytes(StandardCharsets.UTF_8)),
                32
        );
        TarSingleFileExtractor.extractSingleRegularFile(new ByteArrayInputStream(rich32), dest, 1024L, null);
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

        // parseTarNumber binary negative, binary overflow (bit 55 & high bits), exact Long.MAX_VALUE, blank & invalid octal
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

        // Bit-55 sign-shift boundary: 2^63 must throw overflow instead of returning Long.MIN_VALUE
        byte[] bit55Overflow = new byte[]{(byte) 0x80, 0, 0, 0, (byte) 0x80, 0, 0, 0, 0, 0, 0, 0};
        assertThatThrownBy(() -> TarSingleFileExtractor.parseTarNumber(bit55Overflow, 0, 12))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Binary tar header field overflow");

        byte[] maxSignedBin = new byte[]{(byte) 0x80, 0, 0, 0, 0x7F, -1, -1, -1, -1, -1, -1, -1};
        assertThat(TarSingleFileExtractor.parseTarNumber(maxSignedBin, 0, 12)).isEqualTo(Long.MAX_VALUE);

        // Header carrying binary overflow in size field with valid checksum invokes onAbort
        byte[] overflowSizeHeader = buildHeaderWithRawSizeField("f.js", (byte) '0', bit55Overflow);
        AtomicBoolean badSizeAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(overflowSizeHeader), dest, 1024L, () -> badSizeAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Invalid tar header size field");
        assertThat(badSizeAbort.get()).isTrue();

        assertThat(TarSingleFileExtractor.parseTarNumber(new byte[12], 0, 12)).isZero();

        byte[] badOctal = "   89  \0".getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> TarSingleFileExtractor.parseTarNumber(badOctal, 0, badOctal.length))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("octal");

        // Octal 64-bit signed overflow boundary: 21 sevens (and leading-zero 22-byte) == Long.MAX_VALUE;
        // 2^63 ("1" + 21 zeros) and 22 sevens must throw Octal tar header field overflow instead of wrapping negative
        byte[] maxOctal = "777777777777777777777".getBytes(StandardCharsets.US_ASCII);
        assertThat(TarSingleFileExtractor.parseTarNumber(maxOctal, 0, maxOctal.length)).isEqualTo(Long.MAX_VALUE);

        byte[] maxOctalLeadingZero = "0777777777777777777777".getBytes(StandardCharsets.US_ASCII);
        assertThat(TarSingleFileExtractor.parseTarNumber(maxOctalLeadingZero, 0, maxOctalLeadingZero.length))
                .isEqualTo(Long.MAX_VALUE);

        byte[] octalSignOverflow = "1000000000000000000000".getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> TarSingleFileExtractor.parseTarNumber(octalSignOverflow, 0, octalSignOverflow.length))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Octal tar header field overflow");

        byte[] octal22Sevens = "7777777777777777777777".getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> TarSingleFileExtractor.parseTarNumber(octal22Sevens, 0, octal22Sevens.length))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Octal tar header field overflow");
    }

    @Test
    void enforcesByteBasedUtf8PaxRecordsGlobalPaxHeadersAndFullTrailingStreamValidation(@TempDir Path tempDir)
            throws Exception {
        Path dest = tempDir.resolve("utf8-out.bin");

        // 1) Valid UTF-8 multi-byte PAX path ('path=한글.js') + 'size=5' succeeds
        byte[] validUtf8Pax = concat(
                paxRecordBytes("path=한글.js"),
                paxRecordBytes("size=5")
        );
        byte[] validUtf8Archive = buildRawPaxArchive(
                (byte) 'x', validUtf8Pax, 0L, "hello".getBytes(StandardCharsets.UTF_8));
        TarSingleFileExtractor.extractSingleRegularFile(new ByteArrayInputStream(validUtf8Archive), dest, 1024L, null);
        assertThat(Files.readString(dest, StandardCharsets.UTF_8)).isEqualTo("hello");

        // 2) Multi-byte UTF-8 PAX record smuggling subsequent linkpath=/etc/pwn! -> REJECTED + onAbort
        byte[] smuggledLinkpathPax = concat(
                paxRecordBytes("path=가나다라마바사아자차카"),
                paxRecordBytes("linkpath=/etc/pwn!"),
                paxRecordBytes("size=5")
        );
        byte[] smuggledLinkpathTar = buildRawPaxArchive(
                (byte) 'x', smuggledLinkpathPax, 0L, "hello".getBytes(StandardCharsets.UTF_8));
        AtomicBoolean smuggleLinkAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(smuggledLinkpathTar), dest, 1024L, () -> smuggleLinkAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("PAX linkpath");
        assertThat(smuggleLinkAbort.get()).isTrue();

        // 3) Multi-byte UTF-8 PAX record smuggling oversized size -> REJECTED + onAbort
        byte[] smuggledSizePax = concat(
                paxRecordBytes("path=가나다라마바사아자차카"),
                paxRecordBytes("size=9999999")
        );
        byte[] smuggledSizeTar = buildRawPaxArchive(
                (byte) 'x', smuggledSizePax, 5L, "hello".getBytes(StandardCharsets.UTF_8));
        AtomicBoolean smuggleSizeAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(smuggledSizeTar), dest, 1024L, () -> smuggleSizeAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(smuggleSizeAbort.get()).isTrue();

        // 4) PAX global header ('g') with linkpath or malformed syntax -> REJECTED + onAbort
        byte[] globalLinkpathTar = buildRawPaxArchive(
                (byte) 'g', paxRecordBytes("linkpath=/etc/passwd"), 5L, "hello".getBytes(StandardCharsets.UTF_8));
        AtomicBoolean globalLinkAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(globalLinkpathTar), dest, 1024L, () -> globalLinkAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("PAX linkpath");
        assertThat(globalLinkAbort.get()).isTrue();

        byte[] globalMalformedTar = buildRawPaxArchive(
                (byte) 'g', "bad_global_pax\n".getBytes(StandardCharsets.UTF_8), 5L,
                "hello".getBytes(StandardCharsets.UTF_8));
        AtomicBoolean globalBadAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(globalMalformedTar), dest, 1024L, () -> globalBadAbort.set(true)))
                .isInstanceOf(IOException.class);
        assertThat(globalBadAbort.get()).isTrue();

        // 5) PAX global header ('g') applies default size (including ceiling check) and can be overridden by 'x'
        byte[] globalSizeOkTar = buildRawPaxArchive(
                (byte) 'g', paxRecordBytes("size=5"), 0L, "world".getBytes(StandardCharsets.UTF_8));
        TarSingleFileExtractor.extractSingleRegularFile(new ByteArrayInputStream(globalSizeOkTar), dest, 64L, null);
        assertThat(Files.readString(dest, StandardCharsets.UTF_8)).isEqualTo("world");

        byte[] globalSizeOverTar = buildRawPaxArchive(
                (byte) 'g', paxRecordBytes("size=4096"), 0L, "world".getBytes(StandardCharsets.UTF_8));
        AtomicBoolean globalOverAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(globalSizeOverTar), dest, 64L, () -> globalOverAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(globalOverAbort.get()).isTrue();

        ByteArrayOutputStream globalThenEntryOverride = new ByteArrayOutputStream();
        writePaddedEntry(globalThenEntryOverride, "GlobalPax", (byte) 'g', "", paxRecordBytes("size=4096"));
        writePaddedEntry(globalThenEntryOverride, "PaxHeaders.0/f", (byte) 'x', "", paxRecordBytes("size=5"));
        writePaddedEntry(globalThenEntryOverride, "f", (byte) '0', "", "over!".getBytes(StandardCharsets.UTF_8), 0L);
        globalThenEntryOverride.write(new byte[1024]);
        TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(globalThenEntryOverride.toByteArray()), dest, 64L, null);
        assertThat(Files.readString(dest, StandardCharsets.UTF_8)).isEqualTo("over!");

        // 6) Hidden 2nd symlink entry after 16 zero blocks -> REJECTED + onAbort
        ByteArrayOutputStream hiddenSecondEntry = new ByteArrayOutputStream();
        writePaddedEntry(hiddenSecondEntry, "a.js", (byte) '0', "", "hello".getBytes(StandardCharsets.UTF_8));
        hiddenSecondEntry.write(new byte[16 * 512]);
        hiddenSecondEntry.write(buildCustomHeader("evil-link", (byte) '2', "/etc/passwd", 0L));
        hiddenSecondEntry.write(new byte[1024]);
        AtomicBoolean hiddenEntryAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(hiddenSecondEntry.toByteArray()), dest, 1024L, () -> hiddenEntryAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exactly one regular file");
        assertThat(hiddenEntryAbort.get()).isTrue();

        // 7) Excessive trailing zero-block flood (>32 blocks) -> REJECTED + onAbort
        ByteArrayOutputStream zeroFlood = new ByteArrayOutputStream();
        writePaddedEntry(zeroFlood, "a.js", (byte) '0', "", "hello".getBytes(StandardCharsets.UTF_8));
        zeroFlood.write(new byte[33 * 512]);
        AtomicBoolean zeroFloodAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(zeroFlood.toByteArray()), dest, 1024L, () -> zeroFloodAbort.set(true)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("trailing zero blocks");
        assertThat(zeroFloodAbort.get()).isTrue();

        // 8) Truncated trailing block (<512 bytes) -> REJECTED + onAbort
        ByteArrayOutputStream truncatedTrailing = new ByteArrayOutputStream();
        writePaddedEntry(truncatedTrailing, "a.js", (byte) '0', "", "hello".getBytes(StandardCharsets.UTF_8));
        truncatedTrailing.write(new byte[100]);
        AtomicBoolean truncTrailAbort = new AtomicBoolean();
        assertThatThrownBy(() -> TarSingleFileExtractor.extractSingleRegularFile(
                new ByteArrayInputStream(truncatedTrailing.toByteArray()), dest, 1024L, () -> truncTrailAbort.set(true)))
                .isInstanceOf(EOFException.class)
                .hasMessageContaining("Truncated trailing tar block");
        assertThat(truncTrailAbort.get()).isTrue();
    }

    private static byte[] paxRecordBytes(String keyEqVal) {
        byte[] suffix = (" " + keyEqVal + "\n").getBytes(StandardCharsets.UTF_8);
        int len = String.valueOf(suffix.length + 1).length() + suffix.length;
        while (String.valueOf(len).length() + suffix.length != len) {
            len = String.valueOf(len).length() + suffix.length;
        }
        byte[] prefix = String.valueOf(len).getBytes(StandardCharsets.US_ASCII);
        return concat(prefix, suffix);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    private static byte[] buildRawPaxArchive(byte paxType, byte[] rawPaxPayload, long fileHeaderSize, byte[] filePayload)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writePaddedEntry(out, "PaxHeaders.0/f", paxType, "", rawPaxPayload);
        writePaddedEntry(out, "f", (byte) '0', "", filePayload, fileHeaderSize);
        out.write(new byte[1024]);
        return out.toByteArray();
    }

    private static byte[] buildPaxHeaderAndFile(
            byte paxType, byte[] rawPaxPayload, String name, long fileHeaderSize, byte[] filePayload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writePaddedEntry(out, "PaxHeaders.0/" + name, paxType, "", rawPaxPayload);
        writePaddedEntry(out, name, (byte) '0', "", filePayload, fileHeaderSize);
        return out.toByteArray();
    }

    private static byte[] buildArchiveWithTrailingZeroBlocks(byte[] prefix, int zeroBlocks) {
        return concat(prefix, new byte[zeroBlocks * 512]);
    }

    private static void writePaddedEntry(
            ByteArrayOutputStream out, String name, byte typeFlag, String linkName, byte[] payload) throws IOException {
        writePaddedEntry(out, name, typeFlag, linkName, payload, payload.length);
    }

    private static void writePaddedEntry(
            ByteArrayOutputStream out, String name, byte typeFlag, String linkName, byte[] payload, long headerSize)
            throws IOException {
        out.write(buildCustomHeader(name, typeFlag, linkName, headerSize));
        if (payload.length > 0) {
            out.write(payload);
            int rem = payload.length % 512;
            if (rem != 0) {
                out.write(new byte[512 - rem]);
            }
        }
    }

    private static byte[] buildHeaderWithRawSizeField(String name, byte typeFlag, byte[] rawSize12) {
        byte[] hdr = new byte[512];
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nb, 0, hdr, 0, Math.min(nb.length, 100));
        writeOctal(hdr, 100, 8, 0644);
        System.arraycopy(rawSize12, 0, hdr, 124, 12);
        for (int i = 148; i < 156; i++) {
            hdr[i] = (byte) ' ';
        }
        hdr[156] = typeFlag;
        long sum = 0;
        for (int i = 0; i < 512; i++) {
            sum += (hdr[i] & 0xFF);
        }
        writeOctal(hdr, 148, 7, sum);
        hdr[155] = (byte) ' ';
        return hdr;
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
