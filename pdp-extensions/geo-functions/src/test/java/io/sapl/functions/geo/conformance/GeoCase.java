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
package io.sapl.functions.geo.conformance;

import static io.sapl.api.model.ValueJsonMarshaller.json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.sapl.api.model.Value;
import lombok.val;

/**
 * A call of a library function and what it returns, as a case file states it.
 *
 * @param heading what the case shows
 * @param function the qualified name of the function
 * @param arguments the arguments of the call
 * @param outcome the stated outcome, such as {@code value: true}
 */
record GeoCase(String heading, String function, List<Value> arguments, String outcome) {

    private static final String DIRECTORY = "/conformance/";
    private static final String HEADING = "=== ";
    private static final String SEPARATOR = "---";
    private static final String UNDEFINED = "undefined";
    private static final Pattern PLACEHOLDER = Pattern.compile("<(?:U\\+([0-9A-F]+)|(\\d+) times ([^>]*))>");

    /**
     * @param file the name of a case file in the test resources
     * @return its cases
     */
    static List<GeoCase> read(String file) {
        val lines = lines(file);
        val cases = new ArrayList<GeoCase>();
        for (var line = 0; line < lines.size(); line++) {
            if (lines.get(line).startsWith(HEADING)) {
                val separator = line + lines.subList(line, lines.size()).indexOf(SEPARATOR);
                val call      = lines.subList(line + 1, separator).stream().filter(text -> !text.isEmpty()).toList();
                val arguments = call.stream().skip(1).map(GeoCase::valueOf).toList();
                cases.add(new GeoCase(lines.get(line).substring(HEADING.length()), call.getFirst(), arguments,
                        withPlaceholdersReplaced(lines.get(separator + 1))));
            }
        }
        return cases;
    }

    /**
     * @param file the name of a file in the test resources
     * @return its lines
     */
    static List<String> lines(String file) {
        try (val stream = GeoCase.class.getResourceAsStream(DIRECTORY + file)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * @param written JSON or the word {@code undefined}
     * @return the value
     */
    static Value valueOf(String written) {
        val text = withPlaceholdersReplaced(written);
        return UNDEFINED.equals(text) ? Value.UNDEFINED : json(text);
    }

    private static String withPlaceholdersReplaced(String written) {
        return PLACEHOLDER.matcher(written)
                .replaceAll(match -> Matcher.quoteReplacement(
                        match.group(1) == null ? match.group(3).repeat(Integer.parseInt(match.group(2)))
                                : Character.toString(Integer.parseInt(match.group(1), 16))));
    }

    @Override
    public String toString() {
        return heading;
    }
}
