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
    private static final int MAX_TRAILING_ZERO_BLOCKS = 32;
    private static final String ERR_NO_REGULAR_ENTRY = "Container archive contained no regular file entry";
    private static final String ERR_INVALID_PAX_SIZE = "Invalid PAX size attribute";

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
        Long globalPaxSize = null;
        Long entryPaxSize = null;
        int metadataHeaders = 0;

        while (true) {
            readRequiredHeaderBlock(tarStream, block, metadataHeaders == 0, onAbort);
            byte typeFlag = block[156];
            if (isMetadataHeader(typeFlag)) {
                metadataHeaders = incrementMetadataCount(metadataHeaders, onAbort);
                if (typeFlag == 'g') {
                    globalPaxSize = consumePaxHeader(tarStream, block, globalPaxSize, onAbort);
                } else if (typeFlag == 'x') {
                    entryPaxSize = consumePaxHeader(tarStream, block, entryPaxSize, onAbort);
                } else {
                    consumeGnuLongNameHeader(tarStream, block, onAbort);
                }
                continue;
            }
            validateRegularHeader(block, typeFlag, onAbort);
            Long effectivePaxSize = entryPaxSize != null ? entryPaxSize : globalPaxSize;
            long entrySize = resolveValidatedEntrySize(block, effectivePaxSize, maxBytes, onAbort);
            writeRegularPayloadNoFollow(tarStream, safeDest, entrySize, onAbort);
            skipPadding(tarStream, entrySize, onAbort);
            drainTrailingZeroBlocksAndRejectExtraEntries(tarStream, block, onAbort);
            return;
        }
    }

    private static void readRequiredHeaderBlock(
            InputStream tarStream,
            byte[] block,
            boolean firstBlock,
            Runnable onAbort
    ) throws IOException {
        int bytesRead = readBlock(tarStream, block);
        if (bytesRead == 0) {
            if (firstBlock) {
                throw new IOException(ERR_NO_REGULAR_ENTRY);
            }
            throw abort(onAbort, ERR_NO_REGULAR_ENTRY);
        }
        if (bytesRead < BLOCK_SIZE) {
            throw abortEof(onAbort, "Truncated tar block (" + bytesRead + " of " + BLOCK_SIZE + " bytes)");
        }
        if (isZeroBlock(block)) {
            throw abort(onAbort, ERR_NO_REGULAR_ENTRY);
        }
        verifyChecksum(block, onAbort);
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

    private static void consumeGnuLongNameHeader(InputStream tarStream, byte[] block, Runnable onAbort)
            throws IOException {
        long size = parseHeaderSize(block, onAbort);
        if (size > MAX_GNU_LONGNAME_BYTES) {
            throw abort(onAbort, "GNU long-name header exceeds maximum allowed bytes");
        }
        skipExact(tarStream, size, onAbort);
        skipPadding(tarStream, size, onAbort);
    }

    private static Long consumePaxHeader(
            InputStream tarStream,
            byte[] block,
            Long currentPaxSize,
            Runnable onAbort
    ) throws IOException {
        long size = parseHeaderSize(block, onAbort);
        if (size > MAX_PAX_BYTES) {
            throw abort(onAbort, "PAX extended header exceeds maximum allowed bytes");
        }
        byte[] paxBytes = readExactBytes(tarStream, (int) size, onAbort);
        skipPadding(tarStream, size, onAbort);
        return parsePaxRecords(paxBytes, currentPaxSize, onAbort);
    }

    private static long parseHeaderSize(byte[] block, Runnable onAbort) throws IOException {
        try {
            return parseTarNumber(block, 124, 12);
        } catch (IOException e) {
            throw abort(onAbort, "Invalid tar header size field", e);
        }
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
        long entrySize = paxSize != null ? paxSize : parseHeaderSize(block, onAbort);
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
            if (onAbort != null) {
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
        int zeroBlocks = 0;
        while (true) {
            int bytesRead = readBlock(in, block);
            if (bytesRead == 0) {
                return;
            }
            if (bytesRead < BLOCK_SIZE) {
                throw abortEof(onAbort, "Truncated trailing tar block (" + bytesRead + " of " + BLOCK_SIZE + " bytes)");
            }
            if (!isZeroBlock(block)) {
                throw abort(onAbort, "Container archive must contain exactly one regular file");
            }
            zeroBlocks++;
            if (zeroBlocks > MAX_TRAILING_ZERO_BLOCKS) {
                throw abort(onAbort, "Container archive exceeded maximum trailing zero blocks");
            }
        }
    }

    private static Long parsePaxRecords(byte[] paxBytes, Long currentSize, Runnable onAbort) throws IOException {
        Long resolvedSize = currentSize;
        int idx = 0;
        while (idx < paxBytes.length) {
            int space = indexOfByte(paxBytes, idx, paxBytes.length, (byte) ' ');
            if (space <= idx) {
                throw abort(onAbort, "Malformed PAX extended header record");
            }
            int recLen = parsePaxRecordLength(paxBytes, idx, space, onAbort);
            int recEnd = idx + recLen;
            if (paxBytes[recEnd - 1] != (byte) '\n') {
                throw abort(onAbort, "Malformed PAX extended header record (missing newline)");
            }
            resolvedSize = applyPaxKeyValue(paxBytes, space + 1, recEnd - 1, resolvedSize, onAbort);
            idx = recEnd;
        }
        return resolvedSize;
    }

    private static int parsePaxRecordLength(byte[] paxBytes, int idx, int space, Runnable onAbort) throws IOException {
        long recLen = 0L;
        for (int i = idx; i < space; i++) {
            int digit = paxBytes[i] - '0';
            if (digit < 0 || digit > 9) {
                throw abort(onAbort, "Invalid PAX record length");
            }
            recLen = recLen * 10L + digit;
            if (recLen > paxBytes.length - idx) {
                throw abort(onAbort, "Out-of-bounds PAX record length");
            }
        }
        int minLen = (space - idx) + 2;
        if (recLen < minLen) {
            throw abort(onAbort, "Out-of-bounds PAX record length");
        }
        return (int) recLen;
    }

    private static Long applyPaxKeyValue(
            byte[] paxBytes,
            int start,
            int end,
            Long currentSize,
            Runnable onAbort
    ) throws IOException {
        int eq = indexOfByte(paxBytes, start, end, (byte) '=');
        if (eq <= start) {
            throw abort(onAbort, "Malformed PAX extended header record (missing key=value)");
        }
        String key = new String(paxBytes, start, eq - start, StandardCharsets.UTF_8);
        int valStart = eq + 1;
        if ("linkpath".equals(key)) {
            if (end > valStart) {
                throw abort(onAbort, "Non-regular container entry rejected (PAX linkpath)");
            }
            return currentSize;
        }
        if (!"size".equals(key)) {
            return currentSize;
        }
        return parsePaxSize(paxBytes, valStart, end, onAbort);
    }

    private static long parsePaxSize(byte[] paxBytes, int start, int end, Runnable onAbort) throws IOException {
        if (start >= end) {
            throw abort(onAbort, ERR_INVALID_PAX_SIZE);
        }
        for (int i = start; i < end; i++) {
            if (paxBytes[i] < '0' || paxBytes[i] > '9') {
                throw abort(onAbort, ERR_INVALID_PAX_SIZE);
            }
        }
        String val = new String(paxBytes, start, end - start, StandardCharsets.US_ASCII);
        try {
            return Long.parseLong(val);
        } catch (NumberFormatException e) {
            throw abort(onAbort, ERR_INVALID_PAX_SIZE, e);
        }
    }

    private static int indexOfByte(byte[] data, int fromIndex, int toIndex, byte target) {
        for (int i = fromIndex; i < toIndex; i++) {
            if (data[i] == target) {
                return i;
            }
        }
        return -1;
    }

    private static void verifyChecksum(byte[] header, Runnable onAbort) throws IOException {
        long stored;
        try {
            stored = parseTarNumber(header, 148, 8);
        } catch (IOException e) {
            throw abort(onAbort, "Invalid tar header checksum field", e);
        }
        long unsignedSum = 0L;
        long signedSum = 0L;
        for (int i = 0; i < BLOCK_SIZE; i++) {
            byte b = (i >= 148 && i < 156) ? (byte) ' ' : header[i];
            unsignedSum += (b & 0xFF);
            signedSum += b;
        }
        if (stored != unsignedSum && stored != signedSum) {
            throw abort(onAbort, "Tar header checksum mismatch");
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
            if ((val >>> 55) != 0) {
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
            if ((val >>> 60) != 0) {
                throw new IOException("Octal tar header field overflow");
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

    private static int readBlock(InputStream in, byte[] block) throws IOException {
        int total = 0;
        while (total < BLOCK_SIZE) {
            int n = in.read(block, total, BLOCK_SIZE - total);
            if (n == -1) {
                return total;
            }
            total += n;
        }
        return total;
    }

    private static byte[] readExactBytes(InputStream in, int len, Runnable onAbort) throws IOException {
        byte[] out = new byte[len];
        int total = 0;
        while (total < len) {
            int n = in.read(out, total, len - total);
            if (n == -1) {
                throw abortEof(onAbort, "Unexpected EOF while reading tar metadata");
            }
            total += n;
        }
        return out;
    }

    private static void skipPadding(InputStream in, long size, Runnable onAbort) throws IOException {
        int rem = (int) (size % BLOCK_SIZE);
        if (rem != 0) {
            skipExact(in, BLOCK_SIZE - rem, onAbort);
        }
    }

    private static void skipExact(InputStream in, long bytes, Runnable onAbort) throws IOException {
        byte[] discard = new byte[(int) Math.min(4096L, Math.max(1L, bytes))];
        long remaining = bytes;
        while (remaining > 0) {
            int n = in.read(discard, 0, (int) Math.min(discard.length, remaining));
            if (n == -1) {
                throw abortEof(onAbort, "Unexpected EOF while skipping tar padding");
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

    private static IOException abort(Runnable onAbort, String message, Throwable cause) {
        if (onAbort != null) {
            onAbort.run();
        }
        return new IOException(message, cause);
    }

    private static EOFException abortEof(Runnable onAbort, String message) {
        if (onAbort != null) {
            onAbort.run();
        }
        return new EOFException(message);
    }
}
