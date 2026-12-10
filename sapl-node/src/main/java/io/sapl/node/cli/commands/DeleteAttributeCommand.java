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
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import picocli.CommandLine.Command;

/**
 * Deletes the value at an address.
 */
@Command(name = "delete", mixinStandardHelpOptions = true, description = "Deletes the value at an address in the Attribute API of a running SAPL node. Deleting where there is no value is no error.", footerHeading = "%nExamples:%n", footer = {
        "  sapl attributes delete --attribute-repository volatile --entity '\"alice\"' --name user.role" })
public class DeleteAttributeCommand extends BaseAttributeCommand {

    @ArgGroup(exclusive = false, multiplicity = "1")
    AddressOptions address;

    @Override
    public Integer call() {
        val body = ObjectValue.builder().put("addresses", Value.ofArray(address.toObject().build())).build();
        return send("delete", body, null);
    }
}
