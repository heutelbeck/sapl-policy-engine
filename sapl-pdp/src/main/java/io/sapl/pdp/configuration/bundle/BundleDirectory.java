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

import lombok.val;

/**
 * Cross-checks the ZIP central directory against the entries actually inflated
 * and CRC-checked by the JDK. The streaming ZIP reader ignores this directory,
 * including its Unix file types.
 */
final class BundleDirectory {

    static final String ERROR_INCONSISTENT_ARCHIVE = "The bundle has an invalid ZIP directory or contains a symbolic link.";

    private static final int MAX_COMMENT_BYTES = 0xffff;
    private static final int UNIX_FILE_TYPE    = 0170000;
    private static final int UNIX_LINK         = 0120000;
    private static final int DATA_DESCRIPTOR   = 8;
    private static final int SIGNATURE_BYTES   = 4;
    private static final int DISK_NUMBER       = 4;
    private static final int DIRECTORY_DISK    = 6;

    @FunctionalInterface
    private interface Reader {
        ByteBuffer read(long offset, int length) throws IOException;
    }

    private final Reader                reader;
    private final long                  size;
    private final Map<Long, LocalEntry> localEntries = new HashMap<>();
    private long                        nextOffset;

    private record LocalEntry(ZipEntry entry, int flags) {}

    BundleDirectory(byte[] bytes) {
        size   = bytes.length;
        reader = (offset, length) -> ByteBuffer.wrap(bytes, (int) offset, length).slice();
    }

    BundleDirectory(FileChannel file) throws IOException {
        size = file.size();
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

    void record(ZipEntry entry) throws IOException {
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
        val end = endRecord();
        require(field(end, DISK_NUMBER) == 0 && field(end, DIRECTORY_DISK) == 0);
        require(field(end, ENDSUB) == localEntries.size() && field(end, ENDTOT) == localEntries.size());
        val limit = size - ENDHDR - field(end, ENDCOM);
        require(unsigned(end, ENDOFF) == nextOffset && unsigned(end, ENDSIZ) == limit - nextOffset);
        var position = nextOffset;
        while (position < limit) {
            position = verifyEntry(position);
        }
        require(position == limit && localEntries.isEmpty());
    }

    private long verifyEntry(long position) throws IOException {
        val header = read(position, CENHDR);
        require(unsigned(header, 0) == CENSIG && field(header, CENDSK) == 0);
        require((field(header, CENATX + 2) & UNIX_FILE_TYPE) != UNIX_LINK);
        val local = localEntries.remove(unsigned(header, CENOFF));
        if (local == null) {
            throw new ZipException(ERROR_INCONSISTENT_ARCHIVE);
        }
        val entry = local.entry();
        require(field(header, CENFLG) == local.flags() && field(header, CENHOW) == entry.getMethod());
        require(unsigned(header, CENCRC) == entry.getCrc() && unsigned(header, CENSIZ) == entry.getCompressedSize()
                && unsigned(header, CENLEN) == entry.getSize());
        val length = field(header, CENNAM);
        require(read(position + CENHDR, length).equals(UTF_8.encode(entry.getName())));
        return position + CENHDR + length + field(header, CENEXT) + field(header, CENCOM);
    }

    private ByteBuffer endRecord() throws IOException {
        val length = (int) Math.min(size, ENDHDR + MAX_COMMENT_BYTES);
        val tail   = read(size - length, length);
        for (var offset = length - ENDHDR; offset >= 0; offset--) {
            if (unsigned(tail, offset) == ENDSIG && field(tail, offset + ENDCOM) == length - ENDHDR - offset) {
                return tail.slice(offset, ENDHDR).order(LITTLE_ENDIAN);
            }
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
