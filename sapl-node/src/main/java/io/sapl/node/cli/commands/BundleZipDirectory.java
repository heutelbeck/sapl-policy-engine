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
package io.sapl.node.cli.commands;

import static java.lang.Integer.toUnsignedLong;
import static java.lang.Short.toUnsignedInt;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;

import lombok.RequiredArgsConstructor;
import lombok.val;

/**
 * ZipInputStream checks the local entries and their data descriptors but ignores
 * the central directory. Match each directory record to one physical entry,
 * including its offset, so a hidden or overlapping entry cannot pass.
 */
@RequiredArgsConstructor
final class BundleZipDirectory {

    static final String ERROR_INCONSISTENT = "The ZIP directory and the bundle entries do not agree.";
    static final String ERROR_LINK         = "Bundle entry '%s' is a symbolic link.";

    // The JDK exposes ZIP32 field offsets but keeps its ZIP64 constants private.
    private static final int ZIP64_EXTRA_ID          = 1;
    private static final int ZIP64_END_SIGNATURE     = 0x06064b50;
    private static final int ZIP64_LOCATOR_SIGNATURE = 0x07064b50;
    private static final int ZIP64_END_SIZE          = 56;
    private static final int ZIP64_LOCATOR_SIZE      = 20;
    private static final int END_DISKS               = Integer.BYTES;
    private static final int DATA_DESCRIPTOR         = 1 << 3;
    private static final int UNIX_FILE_TYPE          = 0170000;
    private static final int UNIX_SYMLINK            = 0120000;

    private final FileChannel           file;
    private final Map<Long, LocalEntry> entries = new HashMap<>();
    private long                        offset;

    private record LocalEntry(ZipEntry entry, int flags) {}

    private record EntryLocation(long size, long compressedSize, long localOffset) {}

    void record(ZipEntry entry) throws IOException {
        val local = read(offset, ZipEntry.LOCHDR);
        require(local.getInt(0) == ZipEntry.LOCSIG);
        val flags = toUnsignedInt(local.getShort(ZipEntry.LOCFLG));
        entries.put(offset, new LocalEntry(entry, flags));
        offset += ZipEntry.LOCHDR + toUnsignedInt(local.getShort(ZipEntry.LOCNAM))
                + toUnsignedInt(local.getShort(ZipEntry.LOCEXT)) + entry.getCompressedSize();
        if ((flags & DATA_DESCRIPTOR) != 0) {
            // The four-byte signature preceding a ZIP data descriptor is optional.
            val signed = read(offset, Integer.BYTES).getInt(0) == ZipEntry.EXTSIG;
            offset += signed ? ZipEntry.EXTHDR : ZipEntry.EXTHDR - Integer.BYTES;
        }
    }

    void verify(long length) throws IOException {
        val start = offset;
        val count = entries.size();
        while (!entries.isEmpty()) {
            verifyEntry();
        }
        val size  = offset - start;
        val zip64 = read(offset, Integer.BYTES).getInt() == ZIP64_END_SIGNATURE;
        if (zip64) {
            verifyZip64End(start, size, count, length);
        }
        val end = read(offset, ZipEntry.ENDHDR);
        require(end.getInt(0) == ZipEntry.ENDSIG && end.getInt(END_DISKS) == 0);
        require(matches(end.getShort(ZipEntry.ENDSUB), count, zip64));
        require(matches(end.getShort(ZipEntry.ENDTOT), count, zip64));
        require(matches(end.getInt(ZipEntry.ENDOFF), start, zip64));
        require(matches(end.getInt(ZipEntry.ENDSIZ), size, zip64));
        require(offset + ZipEntry.ENDHDR + toUnsignedInt(end.getShort(ZipEntry.ENDCOM)) == length
                && file.size() == length);
    }

    // A writer may include ZIP64 end records even when all entries fit in a small bundle.
    private void verifyZip64End(long start, long size, int count, long length) throws IOException {
        val end     = read(offset, ZIP64_END_SIZE);
        val payload = end.getLong(4);
        // The size excludes the signature and the size field itself.
        val prefix = Integer.BYTES + Long.BYTES;
        require(payload >= ZIP64_END_SIZE - prefix && payload <= length - offset - prefix);
        require(end.getInt(16) == 0 && end.getInt(20) == 0);
        require(end.getLong(24) == count && end.getLong(32) == count);
        require(end.getLong(40) == size && end.getLong(48) == start);
        val locator = read(offset + prefix + payload, ZIP64_LOCATOR_SIZE);
        require(locator.getInt(0) == ZIP64_LOCATOR_SIGNATURE && locator.getInt(4) == 0);
        require(locator.getLong(8) == offset && locator.getInt(16) == 1);
        offset += prefix + payload + ZIP64_LOCATOR_SIZE;
    }

    // ZIP64 permits an all-ones placeholder in the corresponding legacy field.
    private static boolean matches(long field, long expected, boolean zip64) {
        return field == expected || (zip64 && field == -1);
    }

    private void verifyEntry() throws IOException {
        val header = read(offset, ZipEntry.CENHDR);
        require(header.getInt(0) == ZipEntry.CENSIG);
        val location = entryLocation(header);
        val local    = entries.remove(location.localOffset());
        if (local == null) {
            throw new ZipException(ERROR_INCONSISTENT);
        }
        val entry = local.entry();
        val name  = entry.getName().getBytes(UTF_8);
        require(toUnsignedInt(header.getShort(ZipEntry.CENNAM)) == name.length);
        require(Arrays.equals(name, read(offset + ZipEntry.CENHDR, name.length).array()));
        require(toUnsignedInt(header.getShort(ZipEntry.CENFLG)) == local.flags());
        require(toUnsignedInt(header.getShort(ZipEntry.CENHOW)) == entry.getMethod());
        require(toUnsignedLong(header.getInt(ZipEntry.CENCRC)) == entry.getCrc());
        require(location.compressedSize() == entry.getCompressedSize() && location.size() == entry.getSize());
        val mode = toUnsignedInt(header.getShort(ZipEntry.CENATX + 2));
        if ((mode & UNIX_FILE_TYPE) == UNIX_SYMLINK) {
            throw new ZipException(ERROR_LINK.formatted(entry.getName()));
        }
        offset += ZipEntry.CENHDR + name.length + toUnsignedInt(header.getShort(ZipEntry.CENEXT))
                + toUnsignedInt(header.getShort(ZipEntry.CENCOM));
    }

    private EntryLocation entryLocation(ByteBuffer header) throws IOException {
        val size       = header.getInt(ZipEntry.CENLEN);
        val compressed = header.getInt(ZipEntry.CENSIZ);
        val position   = header.getInt(ZipEntry.CENOFF);
        val disk       = header.getShort(ZipEntry.CENDSK);
        require(disk == 0 || disk == -1);
        if (size != -1 && compressed != -1 && position != -1 && disk == 0) {
            return new EntryLocation(toUnsignedLong(size), toUnsignedLong(compressed), toUnsignedLong(position));
        }
        // Only fields with a placeholder occur in the extra block, in this order.
        val extra    = zip64Extra(header);
        val location = new EntryLocation(extendedValue(size, extra), extendedValue(compressed, extra),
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
        val start = offset + ZipEntry.CENHDR + toUnsignedInt(header.getShort(ZipEntry.CENNAM));
        val extra = read(start, toUnsignedInt(header.getShort(ZipEntry.CENEXT)));
        while (extra.remaining() >= 2 * Short.BYTES) {
            val id   = toUnsignedInt(extra.getShort());
            val size = toUnsignedInt(extra.getShort());
            require(size <= extra.remaining());
            if (id == ZIP64_EXTRA_ID) {
                return extra.limit(extra.position() + size);
            }
            extra.position(extra.position() + size);
        }
        throw new ZipException(ERROR_INCONSISTENT);
    }

    // Positional reads leave the stream that inflates the entries undisturbed.
    private ByteBuffer read(long position, int length) throws IOException {
        val bytes = ByteBuffer.allocate(length).order(LITTLE_ENDIAN);
        while (bytes.hasRemaining()) {
            require(file.read(bytes, position + bytes.position()) > 0);
        }
        return bytes.flip();
    }

    private static void require(boolean valid) throws ZipException {
        if (!valid) {
            throw new ZipException(ERROR_INCONSISTENT);
        }
    }
}
