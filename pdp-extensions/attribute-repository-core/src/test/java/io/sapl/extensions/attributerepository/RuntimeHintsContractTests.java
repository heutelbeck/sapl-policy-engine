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
package io.sapl.extensions.attributerepository;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.core.io.support.SpringFactoriesLoader.FailureHandler;

import lombok.val;

/**
 * The guarantee of every module of the attribute repositories for a native
 * image: the Spring AOT processing of an application finds runtime hints on
 * the class path that let the image bind the settings of an instance. A
 * record is created through reflection, which a native image allows only for
 * the types it is told. A subclass names the records its module binds.
 */
@TestInstance(Lifecycle.PER_CLASS)
public abstract class RuntimeHintsContractTests {

    private static final String AOT_FACTORIES = "META-INF/spring/aot.factories";

    /**
     * @return the records that the module binds settings to
     */
    protected abstract Stream<Class<?>> boundRecords();

    @MethodSource("boundRecords")
    @ParameterizedTest(name = "{0}")
    @DisplayName("A native image can bind settings to the record and to the records among its components")
    void whenHintsRegisteredThenSettingsCanBeBound(Class<?> bound) {
        val hints   = registeredHints();
        val records = new LinkedHashSet<Class<?>>();
        collectRecords(bound, records);

        assertThat(records).contains(bound)
                .allSatisfy(type -> assertThat(
                        RuntimeHintsPredicates.reflection().onConstructorInvocation(type.getDeclaredConstructors()[0]))
                        .as("the constructor of %s can be invoked", type.getName()).accepts(hints));
    }

    /**
     * @return the hints of every registrar of the attribute repositories that
     * an {@code aot.factories} on the class path names
     */
    protected static RuntimeHints registeredHints() {
        val hints       = new RuntimeHints();
        val classLoader = RuntimeHintsContractTests.class.getClassLoader();
        val ownPackage  = RuntimeHintsContractTests.class.getPackageName();
        // A registrar of a library that the class path of a test cannot load is not what is asked here.
        SpringFactoriesLoader.forResourceLocation(AOT_FACTORIES, classLoader)
                .load(RuntimeHintsRegistrar.class, FailureHandler.handleMessage((message, failure) -> {})).stream()
                .filter(registrar -> registrar.getClass().getPackageName().startsWith(ownPackage))
                .forEach(registrar -> registrar.registerHints(hints, classLoader));
        return hints;
    }

    private static void collectRecords(Type type, Set<Class<?>> records) {
        if (type instanceof ParameterizedType parameterized) {
            for (val argument : parameterized.getActualTypeArguments()) {
                collectRecords(argument, records);
            }
        } else if (type instanceof Class<?> candidate && candidate.isRecord() && records.add(candidate)) {
            for (val component : candidate.getRecordComponents()) {
                collectRecords(component.getGenericType(), records);
            }
        }
    }
}
