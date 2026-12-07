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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.SequenceInputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import lombok.val;
import picocli.CommandLine;

@DisplayName("output of the attribute commands")
class FileMixinTests {

    private static final String ANSWER = "{\"value\":\"café\"}";

    private final StringWriter out   = new StringWriter();
    private final FileMixin    mixin = new FileMixin();

    @TempDir
    Path dir;

    @BeforeEach
    void setUp() {
        val cli = new CommandLine(new ReadAttributeCommand());
        cli.setOut(new PrintWriter(out));
        mixin.spec = cli.getCommandSpec();
    }

    private static InputStream answer(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    // Gives the start of the answer, then fails as a connection does that breaks off.
    private static InputStream brokenOffAnswer() {
        return new SequenceInputStream(answer(ANSWER), new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("Broken off.");
            }
        });
    }

    @Test
    @DisplayName("without a file the answer and a line break go to the console")
    void whenNoFileThenAnswerGoesToConsole() throws IOException {
        mixin.write(answer(ANSWER), StandardCharsets.UTF_8);

        assertThat(out).hasToString(ANSWER + System.lineSeparator());
    }

    @Test
    @DisplayName("with a file the answer and a line break replace what it held")
    void whenFileThenAnswerReplacesItsContent() throws IOException {
        mixin.file = Files.writeString(dir.resolve("answer.json"), "earlier answer that was longer");

        mixin.write(answer(ANSWER), StandardCharsets.UTF_8);

        assertThat(mixin.file).hasContent(ANSWER + System.lineSeparator());
        assertThat(out.toString()).isEmpty();
    }

    @Test
    @DisplayName("an answer that breaks off keeps the file as it was and leaves nothing behind")
    void whenAnswerBreaksOffThenFileUnchanged() throws IOException {
        val file = Files.writeString(dir.resolve("answer.json"), "earlier answer");
        mixin.file = file;
        val broken = brokenOffAnswer();

        assertThatThrownBy(() -> mixin.write(broken, StandardCharsets.UTF_8)).isInstanceOf(IOException.class);
        assertThat(file).hasContent("earlier answer");
        assertThat(dir).isDirectoryNotContaining(path -> !path.equals(file));
    }

    @Test
    @DisplayName("an answer that breaks off creates no file that did not exist")
    void whenAnswerBreaksOffThenNoFileCreated() {
        mixin.file = dir.resolve("answer.json");
        val broken = brokenOffAnswer();

        assertThatThrownBy(() -> mixin.write(broken, StandardCharsets.UTF_8)).isInstanceOf(IOException.class);
        assertThat(dir).isEmptyDirectory();
    }

    @Test
    @DisplayName("an output that names no file, as the root of the file system, is refused")
    void whenOutputNamesNoFileThenRefused() {
        val root = dir.getRoot();
        mixin.file = root;
        val whole = answer(ANSWER);

        assertThatThrownBy(() -> mixin.write(whole, StandardCharsets.UTF_8)).isInstanceOf(IOException.class)
                .hasMessage(FileMixin.ERROR_OUTPUT_NAMES_NO_FILE.formatted(root));
    }
}
