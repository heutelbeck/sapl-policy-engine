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

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.node.cli.options.JsonOptions;
import lombok.val;
import picocli.CommandLine.Option;

/**
 * The address of an attribute value, as the Attribute API takes it. An address
 * without entity is an environment attribute.
 */
public class AddressOptions {

    @Option(names = "--entity", converter = JsonOptions.JsonValue.class, description = "The entity as JSON, e.g. '\"alice\"' or '{\"id\":7}'. Omit it for an environment attribute.")
    Value entity;

    @Option(names = "--name", required = true, description = "The fully qualified attribute name, a library and a name, e.g. user.role.")
    String name;

    @Option(names = "--arguments", converter = JsonOptions.JsonArray.class, description = "The arguments as a JSON array, e.g. '[42, \"eu\"]'. Omit it for an attribute without arguments.")
    Value arguments;

    /**
     * @return a builder of a JSON object that holds the address
     */
    ObjectValue.Builder toObject() {
        val address = ObjectValue.builder();
        if (entity != null) {
            address.put("entity", entity);
        }
        address.put("name", Value.of(name));
        if (arguments != null) {
            address.put("arguments", arguments);
        }
        return address;
    }
}
