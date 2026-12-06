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
package io.sapl.node.cli.options;

import io.sapl.api.model.Value;
import picocli.CommandLine.Option;

public class NamedSubscriptionOptions {

    @Option(names = { "-s",
            "--subject" }, required = true, converter = JsonOptions.JsonValue.class, description = "Subject as a JSON value (string, number, object, or array)")
    public Value subject;

    @Option(names = { "-a",
            "--action" }, required = true, converter = JsonOptions.JsonValue.class, description = "Action as a JSON value (string, number, object, or array)")
    public Value action;

    @Option(names = { "-r",
            "--resource" }, required = true, converter = JsonOptions.JsonValue.class, description = "Resource as a JSON value (string, number, object, or array)")
    public Value resource;

    @Option(names = { "-e",
            "--environment" }, converter = JsonOptions.JsonValue.class, description = "Environment as a JSON value (optional context for policy evaluation)")
    public Value environment;

    @Option(names = "--secrets", converter = JsonOptions.JsonObject.class, description = "Secrets as a JSON object, in clear text or sealed with sapl secrets seal. Only PIPs receive them, policies cannot read them.")
    public Value secrets;

}
