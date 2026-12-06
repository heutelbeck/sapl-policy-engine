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
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.geo.GeoJson.ERROR_GEOMETRY_INPUT_TOO_LARGE;
import static io.sapl.functions.geo.GeoJson.ERROR_NESTING_TOO_DEEP;
import static io.sapl.functions.geo.GeoJson.MAX_GEO_INPUT_BYTES;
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

    @Test
    @Timeout(10)
    @DisplayName("an element with many declarations of namespaces is refused at once")
    void whenAnElementDeclaresManyNamespacesThenItIsRefusedInTime() {
        assertThat(GeographicFunctionLibrary.kmlToGeoJSON(Value.of(kml(namespaces(150_000, 1))))).isEqualTo(MALFORMED);
    }

    @Test
    @DisplayName("the size of a document counts in bytes")
    void whenDocumentHasFewCharactersOfManyBytesThenItIsRefused() {
        val document = kml("<a>%s</a>".formatted("\u20ac".repeat(MAX_GEO_INPUT_BYTES / 3)));
        assertThat(GeographicFunctionLibrary.kmlToGeoJSON(Value.of(document)))
                .isEqualTo(Value.error(ERROR_GEOMETRY_INPUT_TOO_LARGE, MAX_GEO_INPUT_BYTES));
    }

    @MethodSource("documents")
    @ParameterizedTest(name = "{0}")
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

    static Stream<Arguments> deepInputs() {
        val point      = "<Point><coordinates>1,2</coordinates></Point>";
        val folders    = kml(nested("Folder", MAX_ELEMENT_DEPTH - 1, ""));
        val geometries = "<kml><Placemark>" + nested("MultiGeometry", MAX_NESTING_DEPTH, point) + "</Placemark></kml>";
        val features   = nested("a", MAX_ELEMENT_DEPTH - 2,
                "<Point xmlns='http://www.opengis.net/gml'><pos>1 2</pos></Point>");
        val levels     = (MAX_ELEMENT_DEPTH - 3) / 2;
        val members    = "<MultiGeometry xmlns='http://www.opengis.net/gml'><geometryMember>".repeat(levels)
                + "<Point><pos>1 2</pos></Point>" + "</geometryMember></MultiGeometry>".repeat(levels);
        val wkt        = "GEOMETRYCOLLECTION(".repeat(MAX_NESTING_DEPTH - 1) + "POINT(1 2)"
                + ")".repeat(MAX_NESTING_DEPTH - 1);
        val geoJson    = (ObjectValue) json(
                "{\"type\":\"GeometryCollection\",\"geometries\":[".repeat(MAX_NESTING_DEPTH)
                        + "{\"type\":\"Point\",\"coordinates\":[1,2]}" + "]}".repeat(MAX_NESTING_DEPTH));
        return Stream.of(deep("folders of KML", () -> GeographicFunctionLibrary.kmlToGeoJSON(Value.of(folders))),
                deep("geometries of KML", () -> GeographicFunctionLibrary.kmlToGeoJSON(Value.of(geometries))),
                deep("features of GML", () -> GeographicFunctionLibrary.gmlToGeoJSON(Value.of(features))),
                deep("geometries of GML", () -> GeographicFunctionLibrary.gmlToGeoJSON(Value.of(members))),
                deep("geometries of WKT", () -> GeographicFunctionLibrary.wktToGeoJSON(Value.of(wkt))),
                deep("a relation", () -> GeographicFunctionLibrary.covers(geoJson, geoJson)),
                deep("a hull", () -> GeographicFunctionLibrary.convexHull(geoJson)),
                deep("a distance", () -> GeographicFunctionLibrary.geodesicDistance(geoJson, (ObjectValue) POSITION)),
                deep("a buffer", () -> GeographicFunctionLibrary.buffer(geoJson, (NumberValue) Value.of(1))));
    }

    private static Arguments deep(String name, Supplier<Value> call) {
        return arguments(name, call);
    }

    @MethodSource("deepInputs")
    @ParameterizedTest(name = "{0}")
    @DisplayName("what nests as deep as the limits allow is read with a stack of 512 KB")
    void whenStackIsSmallThenDeepInputsAreRead(String name, Supplier<Value> call) throws InterruptedException {
        val results = new CopyOnWriteArrayList<Value>();
        val reader  = new Thread(null, () -> results.add(call.get()), "reader", 512 * 1024L);
        reader.start();
        reader.join();
        assertThat(results).singleElement().isNotInstanceOf(ErrorValue.class);
    }

    static Stream<Arguments> contexts() {
        val longText = " ".repeat(MAX_NAME_LENGTH);
        return Stream.of(arguments("once", "srsName='OGC:CRS84' srsDimension='2'", true),
                arguments("a long name", "srsName='OGC:CRS84%s'".formatted(longText), false),
                arguments("a long dimension", "srsDimension='%s2'".formatted(longText), false));
    }

    @MethodSource("contexts")
    @ParameterizedTest(name = "{0}")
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
