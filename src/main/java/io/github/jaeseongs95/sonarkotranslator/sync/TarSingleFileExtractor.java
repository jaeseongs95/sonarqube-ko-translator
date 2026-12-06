package io.github.jaeseongs95.sonarkotranslator.sync;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;

/**
 * Streaming USTAR/PAX/GNU single-file tar extractor for {@code docker cp <container>:<src> -}.
 * Rejects symbolic links, hard links, FIFOs, devices, directories, multi-entry archives, and oversized payloads
 * before any untrusted link or special file can touch the host filesystem.
 */
final class TarSingleFileExtractor {

    static final int BLOCK_SIZE = 512;
    private static final int MAX_METADATA_HEADERS = 8;
    private static final int MAX_PAX_BYTES = 64 * 1024;
    private static final int MAX_GNU_LONGNAME_BYTES = 16 * 1024;
    private static final int MAX_TRAILING_ZERO_BLOCKS = 16;

    private TarSingleFileExtractor() {
    }

    static void extractSingleRegularFile(
            InputStream tarStream,
            Path safeDest,
            long maxBytes,
            Runnable onAbort
    ) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be non-negative: " + maxBytes);
        }
        byte[] block = new byte[BLOCK_SIZE];
        Long paxSize = null;
        int metadataHeaders = 0;

        while (true) {
            readRequiredHeaderBlock(tarStream, block);
            byte typeFlag = block[156];
            if (isMetadataHeader(typeFlag)) {
                metadataHeaders = incrementMetadataCount(metadataHeaders, onAbort);
                paxSize = consumeMetadataPayload(tarStream, block, typeFlag, paxSize, onAbort);
                continue;
            }
            validateRegularHeader(block, typeFlag, onAbort);
            long entrySize = resolveValidatedEntrySize(block, paxSize, maxBytes, onAbort);
            writeRegularPayloadNoFollow(tarStream, safeDest, entrySize, onAbort);
            skipPadding(tarStream, entrySize);
            drainTrailingZeroBlocksAndRejectExtraEntries(tarStream, block, onAbort);
            return;
        }
    }

    private static void readRequiredHeaderBlock(InputStream tarStream, byte[] block) throws IOException {
        if (!readBlockOrEof(tarStream, block) || isZeroBlock(block)) {
            throw new IOException("Container archive contained no regular file entry");
        }
        verifyChecksum(block);
    }

    private static boolean isMetadataHeader(byte typeFlag) {
        return typeFlag == 'x' || typeFlag == 'g' || typeFlag == 'L';
    }

    private static int incrementMetadataCount(int current, Runnable onAbort) throws IOException {
        int next = current + 1;
        if (next > MAX_METADATA_HEADERS) {
            throw abort(onAbort, "Container archive exceeded maximum metadata headers");
        }
        return next;
    }

    private static Long consumeMetadataPayload(
            InputStream tarStream,
            byte[] block,
            byte typeFlag,
            Long currentPaxSize,
            Runnable onAbort
    ) throws IOException {
        long size = parseTarNumber(block, 124, 12);
        if (typeFlag == 'L') {
            if (size < 0 || size > MAX_GNU_LONGNAME_BYTES) {
                throw abort(onAbort, "GNU long-name header exceeds maximum allowed bytes");
            }
            skipExact(tarStream, size);
            skipPadding(tarStream, size);
            return currentPaxSize;
        }
        if (size < 0 || size > MAX_PAX_BYTES) {
            throw abort(onAbort, "PAX extended header exceeds maximum allowed bytes");
        }
        byte[] paxBytes = readExactBytes(tarStream, (int) size);
        skipPadding(tarStream, size);
        return typeFlag == 'x' ? parsePaxRecords(paxBytes, currentPaxSize, onAbort) : currentPaxSize;
    }

    private static void validateRegularHeader(byte[] block, byte typeFlag, Runnable onAbort) throws IOException {
        if (typeFlag != 0 && typeFlag != '0') {
            throw abort(onAbort, "Non-regular container entry rejected (type=" + describeTypeFlag(typeFlag) + ")");
        }
        if (hasNonNulByte(block, 157, 100)) {
            throw abort(onAbort, "Non-regular container entry rejected (non-empty linkname)");
        }
    }

    private static long resolveValidatedEntrySize(
            byte[] block,
            Long paxSize,
            long maxBytes,
            Runnable onAbort
    ) throws IOException {
        long entrySize = paxSize != null ? paxSize : parseTarNumber(block, 124, 12);
        if (entrySize < 0) {
            throw abort(onAbort, "Negative container entry size: " + entrySize);
        }
        if (entrySize > maxBytes) {
            throw abort(onAbort, "Container file exceeds maximum allowed bytes: " + maxBytes);
        }
        return entrySize;
    }

    private static void writeRegularPayloadNoFollow(
            InputStream in,
            Path safeDest,
            long entrySize,
            Runnable onAbort
    ) throws IOException {
        try (SeekableByteChannel channel = Files.newByteChannel(
                safeDest,
                Set.of(
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS
                )
        )) {
            streamBytesToChannel(in, channel, entrySize);
        } catch (IOException ex) {
            if (!(ex instanceof EOFException) && onAbort != null) {
                onAbort.run();
            }
            throw ex;
        }
    }

    private static void streamBytesToChannel(InputStream in, SeekableByteChannel channel, long entrySize)
            throws IOException {
        byte[] buf = new byte[(int) Math.min(8192L, Math.max(1L, entrySize))];
        long remaining = entrySize;
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n == -1) {
                throw new EOFException("Truncated container file payload");
            }
            ByteBuffer bb = ByteBuffer.wrap(buf, 0, n);
            while (bb.hasRemaining()) {
                channel.write(bb);
            }
            remaining -= n;
        }
    }

    private static void drainTrailingZeroBlocksAndRejectExtraEntries(
            InputStream in,
            byte[] block,
            Runnable onAbort
    ) throws IOException {
        for (int i = 0; i < MAX_TRAILING_ZERO_BLOCKS; i++) {
            if (!readBlockOrEof(in, block)) {
                return;
            }
            if (!isZeroBlock(block)) {
                throw abort(onAbort, "Container archive must contain exactly one regular file");
            }
        }
    }

    private static Long parsePaxRecords(byte[] paxBytes, Long currentSize, Runnable onAbort) throws IOException {
        Long resolvedSize = currentSize;
        String text = new String(paxBytes, StandardCharsets.UTF_8);
        int idx = 0;
        while (idx < text.length()) {
            int space = text.indexOf(' ', idx);
            if (space <= idx) {
                throw abort(onAbort, "Malformed PAX extended header record");
            }
            int recLen = parsePaxRecordLength(text, idx, space, onAbort);
            resolvedSize = applyPaxKeyValue(text.substring(space + 1, idx + recLen), resolvedSize, onAbort);
            idx += recLen;
        }
        return resolvedSize;
    }

    private static int parsePaxRecordLength(String text, int idx, int space, Runnable onAbort) throws IOException {
        int recLen;
        try {
            recLen = Integer.parseInt(text.substring(idx, space));
        } catch (NumberFormatException e) {
            throw abort(onAbort, "Invalid PAX record length");
        }
        if (recLen <= (space - idx + 1) || idx + recLen > text.length()) {
            throw abort(onAbort, "Out-of-bounds PAX record length");
        }
        return recLen;
    }

    private static Long applyPaxKeyValue(String rawKv, Long currentSize, Runnable onAbort) throws IOException {
        String kv = rawKv.endsWith("\n") ? rawKv.substring(0, rawKv.length() - 1) : rawKv;
        int eq = kv.indexOf('=');
        if (eq <= 0) {
            return currentSize;
        }
        String key = kv.substring(0, eq);
        String val = kv.substring(eq + 1);
        if ("linkpath".equals(key) && !val.isEmpty()) {
            throw abort(onAbort, "Non-regular container entry rejected (PAX linkpath)");
        }
        if (!"size".equals(key)) {
            return currentSize;
        }
        try {
            return Long.parseLong(val);
        } catch (NumberFormatException e) {
            throw abort(onAbort, "Invalid PAX size attribute");
        }
    }

    private static void verifyChecksum(byte[] header) throws IOException {
        long stored;
        try {
            stored = parseTarNumber(header, 148, 8);
        } catch (IOException e) {
            throw new IOException("Invalid tar header checksum field", e);
        }
        long unsignedSum = 0L;
        long signedSum = 0L;
        for (int i = 0; i < BLOCK_SIZE; i++) {
            byte b = (i >= 148 && i < 156) ? (byte) ' ' : header[i];
            unsignedSum += (b & 0xFF);
            signedSum += b;
        }
        if (stored != unsignedSum && stored != signedSum) {
            throw new IOException("Tar header checksum mismatch");
        }
    }

    static long parseTarNumber(byte[] buf, int offset, int length) throws IOException {
        if ((buf[offset] & 0x80) != 0) {
            return parseBinaryTarNumber(buf, offset, length);
        }
        return parseOctalTarNumber(buf, offset, length);
    }

    private static long parseBinaryTarNumber(byte[] buf, int offset, int length) throws IOException {
        if ((buf[offset] & 0x40) != 0) {
            throw new IOException("Negative binary tar header field");
        }
        long val = buf[offset] & 0x7FL;
        for (int i = 1; i < length; i++) {
            if ((val >>> 56) != 0) {
                throw new IOException("Binary tar header field overflow");
            }
            val = (val << 8) | (buf[offset + i] & 0xFFL);
        }
        return val;
    }

    private static long parseOctalTarNumber(byte[] buf, int offset, int length) throws IOException {
        int start = skipPaddingBytes(buf, offset, offset + length);
        int end = trimTrailingPaddingBytes(buf, start, offset + length);
        if (start == end) {
            return 0L;
        }
        long val = 0L;
        for (int i = start; i < end; i++) {
            int digit = buf[i] - '0';
            if (digit < 0 || digit > 7) {
                throw new IOException("Invalid octal digit in tar header");
            }
            val = (val << 3) + digit;
        }
        return val;
    }

    private static int skipPaddingBytes(byte[] buf, int start, int limit) {
        int idx = start;
        while (idx < limit && isHeaderSpaceOrNul(buf[idx])) {
            idx++;
        }
        return idx;
    }

    private static int trimTrailingPaddingBytes(byte[] buf, int start, int limit) {
        int idx = limit;
        while (idx > start && isHeaderSpaceOrNul(buf[idx - 1])) {
            idx--;
        }
        return idx;
    }

    private static boolean isHeaderSpaceOrNul(byte b) {
        return b == 0 || b == ' ';
    }

    private static boolean readBlockOrEof(InputStream in, byte[] block) throws IOException {
        int total = 0;
        while (total < BLOCK_SIZE) {
            int n = in.read(block, total, BLOCK_SIZE - total);
            if (n == -1) {
                if (total == 0) {
                    return false;
                }
                throw new EOFException("Truncated tar block (" + total + " of " + BLOCK_SIZE + " bytes)");
            }
            total += n;
        }
        return true;
    }

    private static byte[] readExactBytes(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int total = 0;
        while (total < len) {
            int n = in.read(out, total, len - total);
            if (n == -1) {
                throw new EOFException("Unexpected EOF while reading tar metadata");
            }
            total += n;
        }
        return out;
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        int rem = (int) (size % BLOCK_SIZE);
        if (rem != 0) {
            skipExact(in, BLOCK_SIZE - rem);
        }
    }

    private static void skipExact(InputStream in, long bytes) throws IOException {
        byte[] discard = new byte[(int) Math.min(4096L, Math.max(1L, bytes))];
        long remaining = bytes;
        while (remaining > 0) {
            int n = in.read(discard, 0, (int) Math.min(discard.length, remaining));
            if (n == -1) {
                throw new EOFException("Unexpected EOF while skipping tar padding");
            }
            remaining -= n;
        }
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte b : block) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasNonNulByte(byte[] buf, int offset, int len) {
        for (int i = offset; i < offset + len; i++) {
            if (buf[i] != 0) {
                return true;
            }
        }
        return false;
    }

    private static String describeTypeFlag(byte typeFlag) {
        return switch (typeFlag) {
            case '1' -> "hardlink";
            case '2' -> "symlink";
            case '3' -> "char-device";
            case '4' -> "block-device";
            case '5' -> "directory";
            case '6' -> "fifo";
            case 'K' -> "gnu-long-linkname";
            default -> "0x" + Integer.toHexString(typeFlag & 0xFF);
        };
    }

    private static IOException abort(Runnable onAbort, String message) {
        if (onAbort != null) {
            onAbort.run();
        }
        return new IOException(message);
    }
}
