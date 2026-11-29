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
package io.sapl.functions.geo;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.geo.GeoJson.ERROR_NESTING_TOO_DEEP;
import static io.sapl.functions.geo.GeoJson.MAX_NESTING_DEPTH;
import static io.sapl.functions.geo.Kml.ERROR_FAILED_TO_PARSE_KML;
import static io.sapl.functions.geo.ReferenceSystem.MAX_NAME_LENGTH;
import static io.sapl.functions.geo.XmlElement.MAX_ATTRIBUTES;
import static io.sapl.functions.geo.XmlElement.MAX_ELEMENTS;
import static io.sapl.functions.geo.XmlElement.MAX_ELEMENT_DEPTH;
import static io.sapl.functions.geo.XmlElement.MAX_NAMESPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Limits of documents")
class MarkupLimitsTests {

    private static final String POINT     = "<Placemark><Point><coordinates>1,2</coordinates></Point></Placemark>";
    private static final Value  POSITION  = json("""
            { "type": "Point", "coordinates": [1, 2] }""");
    private static final Value  MALFORMED = Value.error(ERROR_FAILED_TO_PARSE_KML);

    static Stream<Arguments> documents() {
        return Stream.of(arguments("elements at the limit", kml(elements(MAX_ELEMENTS - 4)), POSITION),
                arguments("elements beyond the limit", kml(elements(MAX_ELEMENTS - 3)), MALFORMED),
                arguments("depth at the limit", kml(nested("a", MAX_ELEMENT_DEPTH - 1, "")), POSITION),
                arguments("depth beyond the limit", kml(nested("a", MAX_ELEMENT_DEPTH, "")), MALFORMED),
                arguments("attributes at the limit", kml(attributes(MAX_ATTRIBUTES)), POSITION),
                arguments("attributes beyond the limit", kml(attributes(MAX_ATTRIBUTES + 1)), MALFORMED),
                arguments("namespaces at the limit", kml(namespaces(MAX_NAMESPACES / 2, 2)), POSITION),
                arguments("namespaces beyond the limit", kml(namespaces(MAX_NAMESPACES / 2 + 1, 2)), MALFORMED),
                arguments("namespaces on siblings", kml(namespaces(MAX_NAMESPACES, 1) + namespaces(MAX_NAMESPACES, 1)),
                        POSITION),
                arguments("nested geometries beyond the limit",
                        kml("<Placemark>" + nested("MultiGeometry", MAX_NESTING_DEPTH + 1,
                                "<Point><coordinates>1,2</coordinates></Point>") + "</Placemark>"),
                        Value.error(ERROR_NESTING_TOO_DEEP.formatted(MAX_NESTING_DEPTH))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documents")
    @DisplayName("a document within the limits is read and any other is refused")
    void whenDocumentIsLargeThenItsSizeDecides(String name, String document, Value expected) {
        assertThat(GeographicFunctionLibrary.kmlToGeoJSON(Value.of(document))).isEqualTo(expected);
    }

    private static String kml(String content) {
        return "<kml>" + content + POINT + "</kml>";
    }

    private static String elements(int count) {
        return "<a/>".repeat(count);
    }

    private static String nested(String name, int depth, String content) {
        return "<%s>".formatted(name).repeat(depth) + content + "</%s>".formatted(name).repeat(depth);
    }

    private static String namespaces(int count, int elements) {
        val start = IntStream.range(0, count).mapToObj("xmlns:a%d='u'"::formatted)
                .collect(Collectors.joining(" ", "<a ", ">"));
        return start.repeat(elements) + "</a>".repeat(elements);
    }

    @Test
    @DisplayName("documents at the depth limit are read with a small stack")
    void whenStackIsSmallThenDeepDocumentsAreRead() throws InterruptedException {
        val gml     = nested("a", MAX_ELEMENT_DEPTH - 2,
                "<Point xmlns='http://www.opengis.net/gml'><pos>1 2</pos></Point>");
        val results = new CopyOnWriteArrayList<Value>();
        val reader  = new Thread(null, () -> {
                        results.add(GeographicFunctionLibrary
                                .kmlToGeoJSON(Value.of(kml(nested("a", MAX_ELEMENT_DEPTH - 1, "")))));
                        results.add(GeographicFunctionLibrary.gmlToGeoJSON(Value.of(gml)));
                    },
                "reader", 256 * 1024L);
        reader.start();
        reader.join();
        assertThat(results).containsExactly(POSITION, POSITION);
    }

    static Stream<Arguments> contexts() {
        val longText = " ".repeat(MAX_NAME_LENGTH);
        return Stream.of(arguments("once", "srsName='OGC:CRS84' srsDimension='2'", true),
                arguments("a long name", "srsName='OGC:CRS84%s'".formatted(longText), false),
                arguments("a long dimension", "srsDimension='%s2'".formatted(longText), false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("contexts")
    @DisplayName("the reference system and the dimension of positions are short")
    void whenContextIsLongThenItIsRefused(String name, String attributes, boolean isRead) {
        val gml = "<LineString xmlns='http://www.opengis.net/gml' %s><posList>%s</posList></LineString>"
                .formatted(attributes, "0 0 ".repeat(90_000));
        assertThat(GeographicFunctionLibrary.gmlToGeoJSON(Value.of(gml)) instanceof ErrorValue).isNotEqualTo(isRead);
    }

    private static String attributes(int count) {
        return IntStream.range(0, count).mapToObj("a%d=''"::formatted).collect(Collectors.joining(" ", "<a ", "/>"));
    }
}
