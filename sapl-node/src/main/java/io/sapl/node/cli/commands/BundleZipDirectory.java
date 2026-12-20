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

    // The end record starts with its signature and two disk numbers.
    private static final int END_DISKS       = Integer.BYTES;
    private static final int DATA_DESCRIPTOR = 1 << 3;
    private static final int UNIX_FILE_TYPE  = 0170000;
    private static final int UNIX_SYMLINK    = 0120000;

    private final FileChannel           file;
    private final Map<Long, LocalEntry> entries = new HashMap<>();
    private long                        offset;

    private record LocalEntry(ZipEntry entry, int flags) {}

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
        val end = read(offset, ZipEntry.ENDHDR);
        require(end.getInt(0) == ZipEntry.ENDSIG && end.getInt(END_DISKS) == 0);
        require(toUnsignedInt(end.getShort(ZipEntry.ENDSUB)) == count
                && toUnsignedInt(end.getShort(ZipEntry.ENDTOT)) == count);
        require(toUnsignedLong(end.getInt(ZipEntry.ENDOFF)) == start
                && toUnsignedLong(end.getInt(ZipEntry.ENDSIZ)) == offset - start);
        require(offset + ZipEntry.ENDHDR + toUnsignedInt(end.getShort(ZipEntry.ENDCOM)) == length
                && file.size() == length);
    }

    private void verifyEntry() throws IOException {
        val header = read(offset, ZipEntry.CENHDR);
        require(header.getInt(0) == ZipEntry.CENSIG && header.getShort(ZipEntry.CENDSK) == 0);
        val local = entries.remove(toUnsignedLong(header.getInt(ZipEntry.CENOFF)));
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
        require(toUnsignedLong(header.getInt(ZipEntry.CENSIZ)) == entry.getCompressedSize());
        require(toUnsignedLong(header.getInt(ZipEntry.CENLEN)) == entry.getSize());
        val mode = toUnsignedInt(header.getShort(ZipEntry.CENATX + 2));
        if ((mode & UNIX_FILE_TYPE) == UNIX_SYMLINK) {
            throw new ZipException(ERROR_LINK.formatted(entry.getName()));
        }
        offset += ZipEntry.CENHDR + name.length + toUnsignedInt(header.getShort(ZipEntry.CENEXT))
                + toUnsignedInt(header.getShort(ZipEntry.CENCOM));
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
