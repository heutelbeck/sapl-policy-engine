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

import io.sapl.api.model.Value;
import io.sapl.node.cli.options.JsonOptions;
import io.sapl.api.model.ObjectValue;
import lombok.val;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

/**
 * Lists the values a filter selects.
 */
@Command(name = "list", mixinStandardHelpOptions = true, description = "Lists the values a filter selects in the Attribute API of a running SAPL node.")
public class ListAttributeCommand extends BaseAttributeCommand {

    @Option(names = "--filter", converter = JsonOptions.JsonObject.class, description = "The filter as a JSON object, e.g. '{\"library\":\"user\",\"environment\":true}'. Omit it for all values.")
    Value filter;

    @Option(names = "--limit", description = "How many values to list at most")
    Integer limit;

    @Option(names = "--offset", description = "How many values to skip")
    Integer offset;

    @Mixin
    FileMixin output;

    @Override
    public Integer call() throws Exception {
        val body = ObjectValue.builder();
        if (filter != null) {
            body.put("filter", filter);
        }
        if (limit != null) {
            body.put("limit", Value.of(limit));
        }
        if (offset != null) {
            body.put("offset", Value.of(offset));
        }
        return output.run(() -> outcome(send("list", body.build()), answer -> print(output, answer)));
    }
}
