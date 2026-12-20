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

import static io.sapl.pdp.configuration.bundle.BundleParser.MAX_ENTRY_COUNT;
import static io.sapl.pdp.configuration.bundle.BundleParser.MAX_ENTRY_NAME_LENGTH;
import static io.sapl.pdp.configuration.bundle.BundleParser.readArchive;
import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.pdp.configuration.PDPConfigurationException;
import lombok.val;

@DisplayName("Reading unverified bundle entries for inspection")
class BundleArchiveTests {

    private static final String POLICY = "access.sapl";
    private static final byte[] PERMIT = "policy \"access\" permit".getBytes(UTF_8);

    @TempDir
    Path directory;

    @Test
    @DisplayName("Inspection preserves a legacy manifest and the exact text of its files")
    void whenManifestPredatesConfigurationIdsThenReturnOriginalEntries() throws IOException {
        val bundle  = directory.resolve("legacy.saplbundle");
        val entries = Map.of(BundleManifest.MANIFEST_FILENAME, "{}", "pdp.json", " { }\n", POLICY,
                new String(PERMIT, UTF_8), "ext-service.json", "[1,2]", "secrets.json", "{}");
        try (val zip = new ZipOutputStream(Files.newOutputStream(bundle))) {
            for (val entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(UTF_8));
            }
        }
        assertThat(readArchive(bundle)).containsExactlyInAnyOrderEntriesOf(entries);
    }

    static Stream<Arguments> invalidArchives() throws IOException {
        val valid   = archive(POLICY, PERMIT);
        val end     = valid.length - ZipEntry.ENDHDR;
        val central = ByteBuffer.wrap(valid).order(LITTLE_ENDIAN).getInt(end + ZipEntry.ENDOFF);
        val link    = ByteBuffer.wrap(valid.clone()).order(LITTLE_ENDIAN);
        link.put(central + ZipEntry.CENVEM + 1, (byte) 3);
        link.putInt(central + ZipEntry.CENATX, 0_120777 << 16);
        return Stream.of(arguments("plain text", PERMIT), arguments("empty file", new byte[0]),
                arguments("empty archive", policies(0)), arguments("missing directory", Arrays.copyOf(valid, central)),
                arguments("truncated end record", Arrays.copyOf(valid, valid.length - 1)),
                arguments("unlisted local name", changed(valid, ZipEntry.LOCHDR)),
                arguments("invalid UTF-8 name",
                        ByteBuffer.wrap(valid.clone()).put(central + ZipEntry.CENHDR, (byte) 0xff).array()),
                arguments("incorrect size", changed(valid, central + ZipEntry.CENLEN)),
                arguments("incorrect ZIP64 size", extendedDirectoryEntry(PERMIT.length + 1)),
                arguments("incorrect checksum", changed(valid, central + ZipEntry.CENCRC)),
                arguments("incorrect local offset", changed(valid, central + ZipEntry.CENOFF)),
                arguments("incorrect count", changed(valid, end + ZipEntry.ENDTOT)),
                arguments("split directory", changed(valid, end + Integer.BYTES)),
                arguments("entry on another disk", changed(valid, central + ZipEntry.CENDSK)),
                arguments("invalid local UTF-8 name",
                        ByteBuffer.wrap(valid.clone()).put(ZipEntry.LOCHDR, (byte) 0xff).array()),
                arguments("symbolic link", link.array()),
                arguments("invalid UTF-8 text", archive(POLICY, new byte[] { (byte) 0xff })),
                arguments("embedded NUL", archive("nul\0.sapl", PERMIT)),
                arguments("nested file", archive("policies/access.sapl", PERMIT)),
                arguments("unknown file", archive("notes.txt", PERMIT)),
                arguments("long name",
                        archive("x".repeat(MAX_ENTRY_NAME_LENGTH + 1 - POLICY.length()) + POLICY, PERMIT)),
                arguments("too many entries", policies(MAX_ENTRY_COUNT + 1)),
                arguments("excessive expansion", archive(POLICY, new byte[200_000])),
                arguments("unsealed value", archive("secrets.sealed.json", "{\"key\":1}".getBytes(UTF_8))),
                arguments("mixed secrets", mixedSecrets()));
    }

    @MethodSource("invalidArchives")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Inspection refuses inconsistent or unsafe archives")
    void whenArchiveIsInvalidThenInspectionFails(String description, byte[] bytes) throws IOException {
        val bundle = Files.write(directory.resolve("bad.saplbundle"), bytes);
        assertThatThrownBy(() -> readArchive(bundle)).isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("Inspection accepts an archive at the entry count limit")
    void whenEntryCountReachesLimitThenInspectionSucceeds() throws IOException {
        val bundle = Files.write(directory.resolve("full.saplbundle"), policies(MAX_ENTRY_COUNT));
        assertThat(readArchive(bundle)).hasSize(MAX_ENTRY_COUNT);
    }

    @ValueSource(strings = { "stored", "ZIP64 end", "ZIP64 placeholders", "ZIP64 entry" })
    @ParameterizedTest(name = "{0}")
    @DisplayName("Stored entries with comments and small ZIP64 bundles retain their contents")
    void whenArchiveIsValidThenInspectionPreservesTheText(String format) throws IOException {
        val bundle = switch (format) {
        case "stored"             -> storedWithComments();
        case "ZIP64 end"          -> withZip64End();
        case "ZIP64 placeholders" -> withZip64Placeholders();
        default                   ->
            Files.write(directory.resolve("entry.saplbundle"), extendedDirectoryEntry(PERMIT.length));
        };
        assertThat(readArchive(bundle)).containsOnlyKeys(POLICY).containsEntry(POLICY, new String(PERMIT, UTF_8));
    }

    @ParameterizedTest(name = "Inconsistent ZIP64 {0}")
    @ValueSource(strings = { "count", "directory size", "directory offset", "locator", "disk", "record length" })
    @DisplayName("ZIP64 end records and the locator must agree with the actual directory")
    void whenZip64EndDisagreesThenInspectionFails(String field) throws IOException {
        val bundle = withZip64End();
        val bytes  = ByteBuffer.wrap(Files.readAllBytes(bundle)).order(LITTLE_ENDIAN);
        val end    = bytes.limit() - ZipEntry.ENDHDR;
        val end64  = bytes.getInt(end + ZipEntry.ENDOFF) + bytes.getInt(end + ZipEntry.ENDSIZ);
        switch (field) {
        case "count"            -> bytes.putLong(end64 + 32, 2);
        case "directory size"   -> bytes.putLong(end64 + 40, 0);
        case "directory offset" -> bytes.putLong(end64 + 48, 0);
        case "locator"          -> bytes.putLong(end - 12, 0);
        case "disk"             -> bytes.putInt(end64 + 16, 1);
        case "record length"    -> bytes.putLong(end64 + 4, Long.MAX_VALUE);
        default                 -> throw new AssertionError(field);
        }
        Files.write(bundle, bytes.array());
        assertThatThrownBy(() -> readArchive(bundle)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(BundleParser.ERROR_FAILED_TO_PARSE_BUNDLE.formatted(bundle));
    }

    private Path storedWithComments() throws IOException {
        val bundle   = directory.resolve("stored.saplbundle");
        val checksum = new CRC32();
        checksum.update(PERMIT);
        try (val zip = new ZipOutputStream(Files.newOutputStream(bundle))) {
            zip.setComment("Policy bundle");
            val entry = new ZipEntry(POLICY);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(PERMIT.length);
            entry.setCrc(checksum.getValue());
            entry.setComment("Policy");
            zip.putNextEntry(entry);
            zip.write(PERMIT);
        }
        return bundle;
    }

    // Encode the sizes and local offset in a ZIP64 extra field even though they fit in 32 bits.
    private static byte[] extendedDirectoryEntry(long size) throws IOException {
        val original  = archive(POLICY, PERMIT);
        val end       = original.length - ZipEntry.ENDHDR;
        val extraSize = 2 * Short.BYTES + 3 * Long.BYTES;
        val bytes     = ByteBuffer.allocate(original.length + extraSize).order(LITTLE_ENDIAN);
        bytes.put(original, 0, end);
        val central = ByteBuffer.wrap(original).order(LITTLE_ENDIAN).getInt(end + ZipEntry.ENDOFF);
        bytes.putShort((short) 1).putShort((short) (3 * Long.BYTES));
        bytes.putLong(size).putLong(bytes.getInt(central + ZipEntry.CENSIZ)).putLong(0);
        bytes.putInt(central + ZipEntry.CENLEN, -1).putInt(central + ZipEntry.CENSIZ, -1);
        bytes.putInt(central + ZipEntry.CENOFF, -1).putShort(central + ZipEntry.CENEXT, (short) extraSize);
        bytes.put(original, end, ZipEntry.ENDHDR);
        bytes.putInt(end + extraSize + ZipEntry.ENDSIZ, end + extraSize - central);
        return bytes.array();
    }

    private Path withZip64End() throws IOException {
        val bundle = directory.resolve("extended.saplbundle");
        try (val zip = FileSystems.newFileSystem(bundle, Map.of("create", "true", "forceZIP64End", "true"))) {
            Files.write(zip.getPath(POLICY), PERMIT);
        }
        return bundle;
    }

    private Path withZip64Placeholders() throws IOException {
        val bundle = withZip64End();
        val bytes  = ByteBuffer.wrap(Files.readAllBytes(bundle)).order(LITTLE_ENDIAN);
        val end    = bytes.limit() - ZipEntry.ENDHDR;
        bytes.putShort(end + ZipEntry.ENDSUB, (short) -1).putShort(end + ZipEntry.ENDTOT, (short) -1);
        bytes.putInt(end + ZipEntry.ENDOFF, -1).putInt(end + ZipEntry.ENDSIZ, -1);
        return Files.write(bundle, bytes.array());
    }

    private static byte[] changed(byte[] original, int offset) {
        val bytes = original.clone();
        bytes[offset] ^= 0x7f;
        return bytes;
    }

    private static byte[] archive(String name, byte[] content) throws IOException {
        val bytes = new ByteArrayOutputStream();
        try (val zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content);
        }
        return bytes.toByteArray();
    }

    private static byte[] mixedSecrets() throws IOException {
        val bytes = new ByteArrayOutputStream();
        try (val zip = new ZipOutputStream(bytes)) {
            for (val name : new String[] { "secrets.json", "ext-db-secrets.sealed.json" }) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("{}".getBytes(UTF_8));
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] policies(int count) throws IOException {
        val bytes = new ByteArrayOutputStream();
        try (val zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < count; i++) {
                zip.putNextEntry(new ZipEntry(i + ".sapl"));
                zip.write(PERMIT);
            }
        }
        return bytes.toByteArray();
    }
}
