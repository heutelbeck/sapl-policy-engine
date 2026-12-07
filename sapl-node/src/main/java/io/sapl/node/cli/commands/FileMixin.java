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

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

import lombok.val;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Picocli mixin for the additional {@code --output} option for the attribute
 * commands. Commands write their result into the given file. Otherwise they
 * write it directly into the console.
 */
public class FileMixin {
    static final String ERROR_OUTPUT_NAMES_NO_FILE = "The output '%s' names no file.";

    @Spec
    CommandSpec spec;

    @Option(names = "--output", paramLabel = "<file>", description = "Writes the answer to this file instead of the console.")
    Path file;

    /**
     * Writes an answer and a line break to the output as it arrives. A file
     * gets the answer only once it arrived whole, so an answer that breaks off
     * keeps the file as it was.
     *
     * @param answer the body of the answer
     * @param charset the charset of the answer
     * @throws IOException if the answer breaks off or the output cannot be
     * written
     */
    void write(InputStream answer, Charset charset) throws IOException {
        val text = new InputStreamReader(answer, charset);
        if (file == null) {
            val console = spec.commandLine().getOut();
            text.transferTo(console);
            console.println();
            console.flush();
            return;
        }
        val target = file.toAbsolutePath();
        val folder = target.getParent();
        val name   = target.getFileName();
        if (folder == null || name == null) {
            throw new IOException(ERROR_OUTPUT_NAMES_NO_FILE.formatted(target));
        }
        val part = Files.createTempFile(folder, name.toString(), ".part");
        try {
            try (val written = Files.newBufferedWriter(part)) {
                text.transferTo(written);
                written.newLine();
            }
            Files.move(part, target, REPLACE_EXISTING, ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(part);
        }
    }
}
