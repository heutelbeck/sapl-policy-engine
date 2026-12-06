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

import com.sun.net.httpserver.HttpServer;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static io.sapl.functions.geo.GeographicFunctionLibrary.gmlToGeoJSON;
import static io.sapl.functions.geo.GeographicFunctionLibrary.kmlToGeoJSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("GeographicFunctionLibrary")
class GeographicFunctionLibraryTests {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("the library loads into a function broker without errors")
    void libraryLoadsWithoutErrors() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new GeographicFunctionLibrary())).doesNotThrowAnyException();
    }

    private enum XxeCase {
        KML,
        GML
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(XxeCase.class)
    @DisplayName("an external entity in a document is not resolved")
    void whenDocumentReferencesExternalEntityThenContentIsNotResolved(XxeCase xxeCase) throws IOException {
        val payloadFile = tempDir.resolve("xxe-payload.txt");
        // The entity is referenced inside the coordinates, so a parser that
        // resolved it would surface this injected longitude in the output
        // geometry. The hardened parser must not resolve the external entity,
        // so this value must never appear in the result.
        val injectedLon = "133.7";
        val fileContent = xxeCase == XxeCase.KML ? injectedLon + ",42.0,0" : injectedLon + ",42.0";
        Files.writeString(payloadFile, fileContent);
        val externalUri = payloadFile.toUri().toString();

        val document = switch (xxeCase) {
        case KML -> """
                <?xml version="1.0"?>
                <!DOCTYPE kml [ <!ENTITY xxe SYSTEM "%s"> ]>
                <kml xmlns="http://www.opengis.net/kml/2.2"><Placemark>
                <Point><coordinates>&xxe;</coordinates></Point></Placemark></kml>
                """.formatted(externalUri);
        case GML ->
            """
                    <?xml version="1.0"?>
                    <!DOCTYPE gml [ <!ENTITY xxe SYSTEM "%s"> ]>
                    <gml:Point xmlns:gml="http://www.opengis.net/gml" srsName="OGC:CRS84"><gml:coordinates>&xxe;</gml:coordinates></gml:Point>
                    """
                    .formatted(externalUri);
        };

        val result = switch (xxeCase) {
        case KML -> kmlToGeoJSON(Value.of(document));
        case GML -> gmlToGeoJSON(Value.of(document));
        };

        assertThat(result.toString()).doesNotContain(injectedLon);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(XxeCase.class)
    @DisplayName("an external entity with the address of a schema causes no outbound request")
    void whenDocumentReferencesRemoteSchemaWithXsdSuffixThenNoOutboundRequestIsIssued(XxeCase xxeCase)
            throws IOException {
        val requestCount = new AtomicInteger();
        val server       = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requestCount.incrementAndGet();
            val body = "133.7,42.0,0".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (val responseBody = exchange.getResponseBody()) {
                responseBody.write(body);
            }
        });
        server.start();
        try {
            // The address looks like that of a schema. No document makes the library reach
            // out to a host.
            val externalUri = "http://%s:%d/leak.xsd".formatted(server.getAddress().getHostString(),
                    server.getAddress().getPort());
            val document    = switch (xxeCase) {
                            case KML -> """
                                    <?xml version="1.0"?>
                                    <!DOCTYPE kml [ <!ENTITY xxe SYSTEM "%s"> ]>
                                    <kml xmlns="http://www.opengis.net/kml/2.2"><Placemark>
                                    <Point><coordinates>&xxe;</coordinates></Point></Placemark></kml>
                                    """.formatted(externalUri);
                            case GML ->
                                """
                                        <?xml version="1.0"?>
                                        <!DOCTYPE gml [ <!ENTITY xxe SYSTEM "%s"> ]>
                                        <gml:Point xmlns:gml="http://www.opengis.net/gml" srsName="OGC:CRS84"><gml:coordinates>&xxe;</gml:coordinates></gml:Point>
                                        """
                                        .formatted(externalUri);
                            };

            val result = switch (xxeCase) {
            case KML -> kmlToGeoJSON(Value.of(document));
            case GML -> gmlToGeoJSON(Value.of(document));
            };

            assertThat(requestCount).hasValue(0);
            assertThat(result.toString()).doesNotContain("133.7");
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(XxeCase.class)
    @DisplayName("a schema location in a document causes no outbound request")
    void whenDocumentReferencesRemoteSchemaViaSchemaLocationThenNoOutboundRequestIsIssued(XxeCase xxeCase)
            throws IOException {
        val requestCount = new AtomicInteger();
        val server       = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requestCount.incrementAndGet();
            val body = "<schema/>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (val responseBody = exchange.getResponseBody()) {
                responseBody.write(body);
            }
        });
        server.start();
        try {
            // A schema location is only a hint where a schema is. A function library must
            // never reach out.
            val externalUri = "http://%s:%d/leak.xsd".formatted(server.getAddress().getHostString(),
                    server.getAddress().getPort());
            val document    = switch (xxeCase) {
                            case KML ->
                                """
                                        <?xml version="1.0"?>
                                        <kml xmlns="http://www.opengis.net/kml/2.2" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://attacker.example/ns %s">
                                        <Placemark><Point><coordinates>133.7,42.0,0</coordinates></Point></Placemark></kml>
                                        """
                                        .formatted(externalUri);
                            case GML ->
                                """
                                        <?xml version="1.0"?>
                                        <gml:Point xmlns:gml="http://www.opengis.net/gml" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://attacker.example/ns %s" srsName="OGC:CRS84"><gml:coordinates>133.7,42.0</gml:coordinates></gml:Point>
                                        """
                                        .formatted(externalUri);
                            };

            val result = switch (xxeCase) {
            case KML -> kmlToGeoJSON(Value.of(document));
            case GML -> gmlToGeoJSON(Value.of(document));
            };

            assertThat(requestCount).hasValue(0);
            assertThat(result).isNotInstanceOf(ErrorValue.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("KML conversion gives the same result under concurrent calls")
    void kmlToGeoJSONIsThreadSafeUnderConcurrentCalls() {
        val kml      = Value.of("""
                <?xml version="1.0" encoding="UTF-8"?>
                <kml xmlns="http://www.opengis.net/kml/2.2">
                  <Placemark><Point><coordinates>10,20,0</coordinates></Point></Placemark>
                </kml>
                """);
        val expected = kmlToGeoJSON(kml);
        assertThat(expected).isNotInstanceOf(ErrorValue.class);

        val allMatch = IntStream.range(0, 500).parallel().allMatch(i -> kmlToGeoJSON(kml).equals(expected));

        assertThat(allMatch).isTrue();
    }
}
