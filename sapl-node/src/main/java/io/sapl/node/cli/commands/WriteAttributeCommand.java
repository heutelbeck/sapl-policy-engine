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

import java.nio.file.Path;

import io.sapl.api.model.Value;
import io.sapl.node.cli.options.JsonOptions;
import picocli.CommandLine.ArgGroup;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.ValueJsonMarshaller;
import picocli.CommandLine.ParameterException;
import lombok.val;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Writes and deletes values in one transaction.
 */
@Command(name = "write", mixinStandardHelpOptions = true, description = "Writes and deletes values in one transaction in the Attribute API of a running SAPL node.", footerHeading = "%nExamples:%n", footer = {
        "  sapl attributes write --entity '\"alice\"' --name user.role --value '\"admin\"'",
        "  sapl attributes write --name site.mode --value '\"maintenance\"' --ttl 600",
        "  sapl attributes write -f operations.json", "", "  operations.json:",
        "  {\"operations\": [{\"entity\": \"alice\", \"name\": \"user.role\", \"value\": \"admin\"},",
        "                  {\"op\": \"delete\", \"name\": \"site.mode\"}]}" })
public class WriteAttributeCommand extends BaseAttributeCommand {

    static final String ERROR_FILE_NOT_JSON   = "The file %s is no JSON: %s";
    static final String ERROR_FILE_UNREADABLE = "The file %s cannot be read.";

    private static final Path STDIN = Path.of("-");

    @ArgGroup(exclusive = true, multiplicity = "1")
    Input input;

    /** Either one write given by options, or a file of operations. */
    static class Input {

        @ArgGroup(exclusive = false)
        Single single;

        @Option(names = { "-f",
                "--file" }, description = "A JSON file with the operations, as the Attribute API takes them in /api/attributes/write. Use - for stdin.")
        Path file;
    }

    /** One write given by options. */
    static class Single {

        @ArgGroup(exclusive = false, multiplicity = "1")
        AddressOptions address;

        @Option(names = "--value", required = true, converter = JsonOptions.JsonValue.class, description = "The value as JSON, e.g. 42, true, '\"admin\"' or '{\"level\":3}'.")
        Value value;

        @Option(names = "--ttl", description = "The time to live as a whole number of seconds, at least 1. Omit it for a value that stays until it is deleted.")
        Long ttl;
    }

    @Override
    public Integer call() {
        if (input.file != null) {
            return outcome(send("write", operationsOf(input.file)), answer -> {});
        }
        val operation = input.single.address.toObject().put("value", input.single.value);
        if (input.single.ttl != null) {
            operation.put("ttl", Value.of(input.single.ttl));
        }
        val body = ObjectValue.builder().put("operations", Value.ofArray(operation.build())).build();
        return outcome(send("write", body), answer -> {});
    }

    /**
     * Reads the operations of a file as they are written. A file that cannot
     * be read or is no JSON is a usage error.
     */
    private String operationsOf(Path file) {
        final String text;
        try {
            text = STDIN.equals(file) ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8)
                    : Files.readString(file);
        } catch (IOException e) {
            throw new ParameterException(spec.commandLine(), ERROR_FILE_UNREADABLE.formatted(file), e);
        }
        if (ValueJsonMarshaller.json(text) instanceof ErrorValue error) {
            throw new ParameterException(spec.commandLine(), ERROR_FILE_NOT_JSON.formatted(file, error.message()));
        }
        return text;
    }
}
