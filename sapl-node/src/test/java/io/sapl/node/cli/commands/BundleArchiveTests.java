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

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Arrays.copyOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;
import picocli.CommandLine;

@DisplayName("Bundle archive input")
class BundleArchiveTests {

    private static final String POLICY = "access.sapl";
    private static final byte[] PERMIT = """
            policy "access" permit""".getBytes(UTF_8);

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
        assertThat(err.toString().lines()).containsExactly(BundleCommand.ERROR_NOT_A_BUNDLE.formatted(input));
        assertThat(out.toString()).isEmpty();
        assertThat(output).doesNotExist();
    }

    static Stream<Arguments> invalidArchives() throws IOException {
        val valid = archive(POLICY, PERMIT);
        return Stream
                .of(new InvalidArchive("truncated directory", copyOf(valid, valid.length - 1)),
                        new InvalidArchive("invalid text", archive(POLICY, new byte[] { (byte) 0xff })),
                        new InvalidArchive("nested file", archive("policies/access.sapl", PERMIT)),
                        new InvalidArchive("embedded NUL", archive("nul\0.sapl", PERMIT)),
                        new InvalidArchive("excessive expansion", archive(POLICY, new byte[200_000])),
                        new InvalidArchive("unsealed value", archive("secrets.sealed.json", """
                                {"key":1}""".getBytes(UTF_8))))
                .flatMap(input -> Stream.of(arguments("inspect", input.description(), input.bytes()),
                        arguments("unpack", input.description(), input.bytes())));
    }

    @MethodSource("invalidArchives")
    @ParameterizedTest(name = "{0} rejects {1}")
    @DisplayName("Unsafe archives cannot be displayed or extracted")
    void whenArchiveIsInvalidThenRejectItBeforeOutput(String operation, String description, byte[] bytes)
            throws IOException {
        val       bundle = Files.write(directory.resolve("bad.saplbundle"), bytes);
        val       output = directory.resolve("out");
        final int exit;
        if ("unpack".equals(operation)) {
            exit = command.execute(operation, "-b", bundle.toString(), "-o", output.toString());
        } else {
            exit = command.execute(operation, "-b", bundle.toString());
        }
        assertThat(exit).isEqualTo(1);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).isNotBlank();
        assertThat(output).doesNotExist();
    }

    @Test
    @DisplayName("Unpacking preserves the original text of a ZIP64 archive without a manifest")
    void whenArchiveUsesZip64ThenUnpackPreservesTheText() throws IOException {
        val bundle = directory.resolve("extended.saplbundle");
        try (val zip = FileSystems.newFileSystem(bundle, Map.of("create", "true", "forceZIP64End", "true"))) {
            Files.write(zip.getPath(POLICY), PERMIT);
        }
        val output = directory.resolve("out");
        assertThat(command.execute("unpack", "-b", bundle.toString(), "-o", output.toString())).as("%s", err).isZero();
        assertThat(Files.readAllBytes(output.resolve(POLICY))).containsExactly(PERMIT);
    }

    private static byte[] archive(String name, byte[] content) throws IOException {
        val bytes = new ByteArrayOutputStream();
        try (val zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content);
        }
        return bytes.toByteArray();
    }

    private record InvalidArchive(String description, byte[] bytes) {}
}
