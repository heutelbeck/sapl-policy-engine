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
package io.sapl.node;

import static java.util.Arrays.stream;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.Bean;

import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.functions.DefaultLibraries;
import io.sapl.node.cli.SaplNodeCli;
import lombok.val;
import picocli.CommandLine;
import picocli.CommandLine.Model.ArgGroupSpec;
import picocli.CommandLine.Model.CommandSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Native node plugin reflection metadata")
class NativeReflectionMetadataTests {

    @MethodSource("bundledPluginTypes")
    @DisplayName("registers methods of bundled function libraries and extension PIPs")
    @ParameterizedTest(name = "supports broker method discovery and invocation for {0}")
    void whenNodeLoadsBundledPluginThenMethodsAreRegistered(Class<?> pluginType) throws IOException {
        val metadata = reflectionMetadata();
        assertThat(metadata).extractingByKey(pluginType.getName()).as(pluginType.getName()).isNotNull()
                .satisfies(entry -> assertThat(entry.path("allDeclaredMethods").asBoolean()).isTrue());
    }

    private static Stream<Class<?>> bundledPluginTypes() {
        val defaults   = DefaultLibraries.defaults().stream().map(Object::getClass);
        val extensions = new SaplExtensionsConfiguration().extensionFunctionLibraries().functionLibraries().stream()
                .map(Object::getClass);
        val pips       = stream(SaplExtensionsConfiguration.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Bean.class)).map(Method::getReturnType)
                .filter(type -> type.isAnnotationPresent(PolicyInformationPoint.class));
        return Stream.concat(Stream.concat(defaults, extensions), pips).distinct();
    }

    @MethodSource("commandLineTypes")
    @ParameterizedTest(name = "supports picocli for {0}")
    @DisplayName("registers constructors, methods and fields of commands, mixins and argument groups")
    void whenNodeParsesCommandLineThenItsTypesAreRegistered(Class<?> commandLineType) throws IOException {
        val metadata = reflectionMetadata();
        assertThat(metadata).extractingByKey(commandLineType.getName()).as(commandLineType.getName()).isNotNull()
                .satisfies(entry -> assertThat(
                        Stream.of("allDeclaredConstructors", "allDeclaredMethods", "allDeclaredFields"))
                        .allMatch(access -> entry.path(access).asBoolean()));
    }

    private static Stream<Class<?>> commandLineTypes() {
        return typesOf(new CommandLine(new SaplNodeCli()).getCommandSpec())
                .filter(type -> type.getName().startsWith("io.sapl.")).distinct();
    }

    private static Stream<Class<?>> typesOf(CommandSpec command) {
        val own         = Stream.<Class<?>>of(command.userObject().getClass());
        val mixins      = command.mixins().values().stream().flatMap(NativeReflectionMetadataTests::typesOf);
        val groups      = command.argGroups().stream().flatMap(NativeReflectionMetadataTests::typesOf);
        val subcommands = command.subcommands().values().stream().map(CommandLine::getCommandSpec)
                .flatMap(NativeReflectionMetadataTests::typesOf);
        return Stream.of(own, mixins, groups, subcommands).flatMap(Function.identity());
    }

    private static Stream<Class<?>> typesOf(ArgGroupSpec group) {
        val own       = Stream.<Class<?>>of(group.typeInfo().getType());
        val subgroups = group.subgroups().stream().flatMap(NativeReflectionMetadataTests::typesOf);
        return Stream.concat(own, subgroups);
    }

    private Map<String, JsonNode> reflectionMetadata() throws IOException {
        val resource = "/META-INF/native-image/io.sapl/sapl-node/reflect-config.json";
        try (val stream = getClass().getResourceAsStream(resource)) {
            assertThat(stream).isNotNull();
            val metadata = new HashMap<String, JsonNode>();
            for (val entry : JsonMapper.shared().readTree(stream)) {
                metadata.put(entry.path("name").asString(), entry);
            }
            return metadata;
        }
    }
}
