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
package io.sapl.pdp.configuration;

import static io.sapl.pdp.configuration.PDPConfigurationLoader.loadFromBundle;
import static io.sapl.pdp.configuration.PDPConfigurationLoader.loadFromContent;
import static io.sapl.pdp.configuration.PDPConfigurationLoader.loadFromDirectory;
import static java.nio.file.Files.writeString;
import static java.util.Arrays.stream;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.params.provider.Arguments;

import io.sapl.api.pdp.configuration.PDPConfiguration;

enum ConfigurationLoadingPath {
    DIRECTORY,
    RESOURCE_CONTENT,
    BUNDLE;

    static Stream<Arguments> withInputs(String... inputs) {
        return stream(values()).flatMap(path -> stream(inputs).map(input -> arguments(path, input)));
    }

    static Stream<Arguments> nonStringValues() {
        return withInputs("42", "true", "[]", "{}");
    }

    PDPConfiguration load(Path directory, String json) throws IOException {
        return switch (this) {
        case DIRECTORY        -> {
            writeString(directory.resolve("pdp.json"), json);
            yield loadFromDirectory(directory, "pdp");
        }
        case RESOURCE_CONTENT -> loadFromContent(json, Map.of(), "pdp", "resources");
        case BUNDLE           -> loadFromBundle(json, null, Map.of(), "pdp", "manifest-config");
        };
    }
}
