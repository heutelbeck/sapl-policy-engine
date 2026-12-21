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
package io.sapl.functions;

import static io.sapl.documentation.LibraryDocumentationExtractor.extractFunctionLibrary;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.documentation.LibraryDocumentation;
import lombok.val;

@DisplayName("Documentation of the default function libraries")
class DefaultLibrariesDocumentationTests {

    private static final Pattern CODE        = Pattern.compile("(?s)```.*?```|`[^`\\n]*`");
    private static final Pattern INLINE_LINK = Pattern.compile("\\[[^\\]\\n]*]\\(([^)\\n]*)\\)");

    static Stream<Arguments> libraries() {
        return DefaultLibraries.defaults().stream().map(library -> extractFunctionLibrary(library.getClass()))
                .map(documentation -> arguments(documentation.name(), documentation));
    }

    @MethodSource("libraries")
    @ParameterizedTest(name = "{0}")
    @DisplayName("renders a Markdown link only where the text links to a web page")
    void whenRenderedThenEveryLinkPointsToAWebPage(String ignoredName, LibraryDocumentation library) {
        val texts   = Stream.concat(Stream.of(library.documentation()),
                library.entries().stream().map(EntryDocumentation::documentation));
        val targets = texts.flatMap(text -> INLINE_LINK.matcher(CODE.matcher(text).replaceAll("")).results())
                .map(link -> link.group(1));
        assertThat(targets).allSatisfy(target -> assertThat(target).startsWith("https://"));
    }
}
