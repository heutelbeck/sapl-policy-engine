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

import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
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

import lombok.val;
import picocli.CommandLine;

@DisplayName("Bundle archive input")
class BundleArchiveTests {

    private static final String POLICY = "access.sapl";
    private static final byte[] PERMIT = "policy \"access\" permit".getBytes(UTF_8);

    @TempDir
    Path directory;

    private final StringWriter out     = new StringWriter();
    private final StringWriter err     = new StringWriter();
    private final CommandLine  command = new CommandLine(new BundleCommand()).setOut(new PrintWriter(out))
            .setErr(new PrintWriter(err));

    @Test
    @DisplayName("Unpacking plain text fails without creating the output directory")
    void whenInputIsNotAnArchiveThenUnpackFailsBeforeWriting() throws IOException {
        val input  = Files.writeString(directory.resolve("bad.saplbundle"), "plain text");
        val output = directory.resolve("out");
        assertThat(command.execute("unpack", "-b", input.toString(), "-o", output.toString())).isEqualTo(1);
        assertThat(err.toString()).contains(BundleCommand.ERROR_NOT_A_BUNDLE.formatted(input));
        assertThat(out.toString()).isEmpty();
        assertThat(output).doesNotExist();
    }

    static Stream<Arguments> invalidArchives() throws IOException {
        val valid   = archive(POLICY, PERMIT);
        val end     = valid.length - ZipEntry.ENDHDR;
        val central = ByteBuffer.wrap(valid).order(LITTLE_ENDIAN).getInt(end + ZipEntry.ENDOFF);
        val link    = ByteBuffer.wrap(valid.clone()).order(LITTLE_ENDIAN);
        link.put(central + ZipEntry.CENVEM + 1, (byte) 3);
        link.putInt(central + ZipEntry.CENATX, 0120777 << 16);
        return Stream.of(arguments("missing directory", Arrays.copyOf(valid, central)),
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
                arguments("nested file", archive("policies/access.sapl", PERMIT)),
                arguments("unknown file", archive("notes.txt", PERMIT)),
                arguments("long name",
                        archive("x".repeat(BundleArchive.MAX_NAME_LENGTH + 1 - POLICY.length()) + POLICY, PERMIT)),
                arguments("too many entries", policies(BundleArchive.MAX_ENTRIES + 1)),
                arguments("excessive expansion", archive(POLICY, new byte[200_000])),
                arguments("unsealed value", archive("secrets.sealed.json", "{\"key\":1}".getBytes(UTF_8))),
                arguments("mixed secrets", mixedSecrets()));
    }

    @MethodSource("invalidArchives")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Inspection refuses inconsistent or unsafe archives before printing any contents")
    void whenArchiveIsInvalidThenInspectionFails(String description, byte[] bytes) throws IOException {
        val bundle = Files.write(directory.resolve("bad.saplbundle"), bytes);
        assertThat(command.execute("inspect", "-b", bundle.toString())).isEqualTo(1);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).isNotBlank();
    }

    @Test
    @DisplayName("Inspection accepts an archive at the entry count limit")
    void whenEntryCountReachesLimitThenInspectionSucceeds() throws IOException {
        val bundle = Files.write(directory.resolve("full.saplbundle"), policies(BundleArchive.MAX_ENTRIES));
        assertThat(command.execute("inspect", "-b", bundle.toString())).isZero();
        assertThat(err.toString()).isEmpty();
    }

    @ValueSource(strings = { "stored", "ZIP64 end", "ZIP64 entry" })
    @ParameterizedTest(name = "{0}")
    @DisplayName("Stored entries with comments and small ZIP64 bundles retain their contents")
    void whenArchiveIsValidThenUnpackPreservesTheText(String format) throws IOException {
        val bundle = switch (format) {
                   case "stored"    -> storedWithComments();
                   case "ZIP64 end" -> withZip64End();
                   default          ->
                       Files.write(directory.resolve("entry.saplbundle"), extendedDirectoryEntry(PERMIT.length));
                   };
        val output = directory.resolve("out");
        assertThat(command.execute("unpack", "-b", bundle.toString(), "-o", output.toString())).as("%s", err).isZero();
        assertThat(Files.readAllBytes(output.resolve(POLICY))).containsExactly(PERMIT);
    }

    @Test
    @DisplayName("The entry count in the ZIP64 end record must match the directory")
    void whenZip64CountDisagreesThenInspectionFails() throws IOException {
        val bundle = withZip64End();
        val bytes  = ByteBuffer.wrap(Files.readAllBytes(bundle)).order(LITTLE_ENDIAN);
        val end    = bytes.limit() - ZipEntry.ENDHDR;
        val end64  = bytes.getInt(end + ZipEntry.ENDOFF) + bytes.getInt(end + ZipEntry.ENDSIZ);
        bytes.putLong(end64 + 32, 2);
        Files.write(bundle, bytes.array());
        assertThat(command.execute("inspect", "-b", bundle.toString())).isEqualTo(1);
        assertThat(err.toString()).contains(BundleZipDirectory.ERROR_INCONSISTENT);
        assertThat(out.toString()).isEmpty();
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
