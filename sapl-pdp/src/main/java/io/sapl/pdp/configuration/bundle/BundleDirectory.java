/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.pdp.configuration.bundle;

import static java.lang.Integer.toUnsignedLong;
import static java.lang.Short.toUnsignedInt;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.zip.ZipEntry.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;

import org.jspecify.annotations.Nullable;

import lombok.val;

/**
 * Cross-checks the ZIP central directory against the entries actually inflated
 * and CRC-checked by the JDK. The streaming ZIP reader ignores this directory,
 * including its Unix file types.
 */
final class BundleDirectory {

    static final String ERROR_INCONSISTENT_ARCHIVE = "The bundle has an invalid ZIP directory or contains a symbolic link.";

    // The JDK exposes ZIP32 field offsets but keeps its ZIP64 constants private.
    private static final int ZIP64_EXTRA_ID          = 1;
    private static final int ZIP64_END_SIGNATURE     = 0x06064b50;
    private static final int ZIP64_LOCATOR_SIGNATURE = 0x07064b50;
    private static final int ZIP64_END_SIZE          = 56;
    private static final int ZIP64_LOCATOR_SIZE      = 20;
    private static final int UNIX_FILE_TYPE          = 0_170000;
    private static final int UNIX_LINK               = 0_120000;
    private static final int DATA_DESCRIPTOR         = 8;
    private static final int SIGNATURE_BYTES         = 4;
    private static final int DISK_NUMBER             = 4;
    private static final int DIRECTORY_DISK          = 6;

    @FunctionalInterface
    private interface Reader {
        ByteBuffer read(long offset, int length) throws IOException;
    }

    private final @Nullable FileChannel file;
    private final Reader                reader;
    private final long                  size;
    private final Map<Long, LocalEntry> localEntries = new HashMap<>();
    private long                        nextOffset;

    private record LocalEntry(ZipEntry entry, int flags) {}

    private record EntryLocation(long size, long compressedSize, long localOffset) {}

    BundleDirectory(byte[] bytes) {
        file   = null;
        size   = bytes.length;
        reader = (offset, length) -> ByteBuffer.wrap(bytes, (int) offset, length).slice();
    }

    BundleDirectory(FileChannel file) throws IOException {
        this.file = file;
        size      = file.size();
        // Positional reads leave the stream used by ZipInputStream at its current position.
        reader = (offset, length) -> {
            val result = ByteBuffer.allocate(length);
            while (result.hasRemaining()) {
                require(file.read(result, offset + result.position()) > 0);
            }
            return result.flip();
        };
    }

    long size() {
        return size;
    }

    void recordEntry(ZipEntry entry) throws IOException {
        val header = read(nextOffset, LOCHDR);
        require(unsigned(header, 0) == LOCSIG);
        val flags = field(header, LOCFLG);
        localEntries.put(nextOffset, new LocalEntry(entry, flags));
        nextOffset += LOCHDR + field(header, LOCNAM) + field(header, LOCEXT) + entry.getCompressedSize();
        if ((flags & DATA_DESCRIPTOR) != 0) {
            // The optional descriptor signature precedes the CRC and both sizes.
            val signature = unsigned(read(nextOffset, SIGNATURE_BYTES), 0);
            nextOffset += signature == EXTSIG ? EXTHDR : EXTHDR - SIGNATURE_BYTES;
        }
    }

    void verify() throws IOException {
        val start = nextOffset;
        val count = localEntries.size();
        while (!localEntries.isEmpty()) {
            verifyEntry();
        }
        val directorySize = nextOffset - start;
        val zip64         = read(nextOffset, SIGNATURE_BYTES).getInt() == ZIP64_END_SIGNATURE;
        if (zip64) {
            verifyZip64End(start, directorySize, count);
        }
        val end = read(nextOffset, ENDHDR);
        require(unsigned(end, 0) == ENDSIG && field(end, DISK_NUMBER) == 0 && field(end, DIRECTORY_DISK) == 0);
        require(matches(end.getShort(ENDSUB), count, zip64) && matches(end.getShort(ENDTOT), count, zip64));
        require(matches(end.getInt(ENDOFF), start, zip64) && matches(end.getInt(ENDSIZ), directorySize, zip64));
        require(nextOffset + ENDHDR + field(end, ENDCOM) == size);
        require(file == null || file.size() == size);
    }

    // ZIP64 permits an all-ones placeholder in the corresponding legacy field.
    private static boolean matches(long field, long expected, boolean zip64) {
        return field == expected || (zip64 && field == -1);
    }

    private void verifyZip64End(long start, long directorySize, int count) throws IOException {
        val end     = read(nextOffset, ZIP64_END_SIZE);
        val payload = end.getLong(4);
        // The size excludes the signature and the size field itself.
        val prefix = Integer.BYTES + Long.BYTES;
        require(payload >= ZIP64_END_SIZE - prefix && payload <= size - nextOffset - prefix);
        require(end.getInt(16) == 0 && end.getInt(20) == 0);
        require(end.getLong(24) == count && end.getLong(32) == count);
        require(end.getLong(40) == directorySize && end.getLong(48) == start);
        val locator = read(nextOffset + prefix + payload, ZIP64_LOCATOR_SIZE);
        require(locator.getInt(0) == ZIP64_LOCATOR_SIGNATURE && locator.getInt(4) == 0);
        require(locator.getLong(8) == nextOffset && locator.getInt(16) == 1);
        nextOffset += prefix + payload + ZIP64_LOCATOR_SIZE;
    }

    private void verifyEntry() throws IOException {
        val header = read(nextOffset, CENHDR);
        require(unsigned(header, 0) == CENSIG);
        require((field(header, CENATX + 2) & UNIX_FILE_TYPE) != UNIX_LINK);
        val location = entryLocation(header);
        val local    = localEntries.remove(location.localOffset());
        if (local == null) {
            throw new ZipException(ERROR_INCONSISTENT_ARCHIVE);
        }
        val entry = local.entry();
        require(field(header, CENFLG) == local.flags() && field(header, CENHOW) == entry.getMethod());
        require(unsigned(header, CENCRC) == entry.getCrc() && location.compressedSize() == entry.getCompressedSize()
                && location.size() == entry.getSize());
        val length = field(header, CENNAM);
        require(read(nextOffset + CENHDR, length).equals(UTF_8.encode(entry.getName())));
        nextOffset += CENHDR + length + field(header, CENEXT) + field(header, CENCOM);
    }

    private EntryLocation entryLocation(ByteBuffer header) throws IOException {
        val uncompressed = header.getInt(CENLEN);
        val compressed   = header.getInt(CENSIZ);
        val position     = header.getInt(CENOFF);
        val disk         = header.getShort(CENDSK);
        require(disk == 0 || disk == -1);
        if (uncompressed != -1 && compressed != -1 && position != -1 && disk == 0) {
            return new EntryLocation(toUnsignedLong(uncompressed), toUnsignedLong(compressed),
                    toUnsignedLong(position));
        }
        // Only fields with a placeholder occur in the extra block, in this order.
        val extra    = zip64Extra(header);
        val location = new EntryLocation(extendedValue(uncompressed, extra), extendedValue(compressed, extra),
                extendedValue(position, extra));
        if (disk == -1) {
            require(extra.remaining() >= Integer.BYTES && extra.getInt() == 0);
        }
        return location;
    }

    private static long extendedValue(int field, ByteBuffer extra) throws ZipException {
        if (field != -1) {
            return toUnsignedLong(field);
        }
        require(extra.remaining() >= Long.BYTES);
        return extra.getLong();
    }

    private ByteBuffer zip64Extra(ByteBuffer header) throws IOException {
        val start = nextOffset + CENHDR + field(header, CENNAM);
        val extra = read(start, field(header, CENEXT));
        while (extra.remaining() >= 2 * Short.BYTES) {
            val id     = toUnsignedInt(extra.getShort());
            val length = toUnsignedInt(extra.getShort());
            require(length <= extra.remaining());
            if (id == ZIP64_EXTRA_ID) {
                return extra.limit(extra.position() + length);
            }
            extra.position(extra.position() + length);
        }
        throw new ZipException(ERROR_INCONSISTENT_ARCHIVE);
    }

    private ByteBuffer read(long offset, int length) throws IOException {
        require(offset >= 0 && offset <= size - length);
        return reader.read(offset, length).order(LITTLE_ENDIAN);
    }

    private static long unsigned(ByteBuffer header, int offset) {
        return toUnsignedLong(header.getInt(offset));
    }

    private static int field(ByteBuffer header, int offset) {
        return toUnsignedInt(header.getShort(offset));
    }

    private static void require(boolean valid) throws ZipException {
        if (!valid) {
            throw new ZipException(ERROR_INCONSISTENT_ARCHIVE);
        }
    }
}
