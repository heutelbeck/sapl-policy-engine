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

import picocli.CommandLine.ArgGroup;
import java.net.HttpURLConnection;

import lombok.val;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;

/**
 * Reads the value at an address.
 */
@Command(name = "read", mixinStandardHelpOptions = true, description = "Reads the value at an address in the Attribute API of a running SAPL node.", footerHeading = "%nExamples:%n", footer = {
        "  sapl attributes read --entity '\"alice\"' --name user.role",
        "  sapl attributes read --name site.mode --arguments '[42, \"eu\"]'" })
public class ReadAttributeCommand extends BaseAttributeCommand {

    @ArgGroup(exclusive = false, multiplicity = "1")
    AddressOptions address;

    @Mixin
    FileMixin output;

    @Override
    public Integer call() throws Exception {
        return output.run(() -> {
            val response = send("read", address.toObject().build());
            if (response.getStatusCode().value() == HttpURLConnection.HTTP_NOT_FOUND) {
                spec.commandLine().getErr().println(ERROR_LINE.formatted(ERROR_NO_VALUE));
                return 1;
            }
            return outcome(response, value -> print(output, value));
        });
    }
}
