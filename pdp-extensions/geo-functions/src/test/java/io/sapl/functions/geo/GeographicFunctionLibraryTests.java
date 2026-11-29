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

import static io.sapl.functions.geo.GeographicFunctionLibrary.gml2ToGeoJSON;
import static io.sapl.functions.geo.GeographicFunctionLibrary.gml3ToGeoJSON;
import static io.sapl.functions.geo.GeographicFunctionLibrary.kmlToGeoJSON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class GeographicFunctionLibraryTests {

    @Test
    void libraryLoadsWithoutErrors() {
        var functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new GeographicFunctionLibrary())).doesNotThrowAnyException();
    }

    @TempDir
    Path tempDir;

    private enum XxeCase {
        KML,
        GML2,
        GML3
    }

    @ParameterizedTest
    @EnumSource(XxeCase.class)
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
        case KML        -> """
                <?xml version="1.0"?>
                <!DOCTYPE kml [ <!ENTITY xxe SYSTEM "%s"> ]>
                <kml xmlns="http://www.opengis.net/kml/2.2"><Placemark>
                <Point><coordinates>&xxe;</coordinates></Point></Placemark></kml>
                """.formatted(externalUri);
        case GML2, GML3 ->
            """
                    <?xml version="1.0"?>
                    <!DOCTYPE gml [ <!ENTITY xxe SYSTEM "%s"> ]>
                    <gml:Point xmlns:gml="http://www.opengis.net/gml" srsName="EPSG:4326"><gml:coordinates>&xxe;</gml:coordinates></gml:Point>
                    """
                    .formatted(externalUri);
        };

        val result = switch (xxeCase) {
        case KML  -> kmlToGeoJSON(Value.of(document));
        case GML2 -> gml2ToGeoJSON(Value.of(document));
        case GML3 -> gml3ToGeoJSON(Value.of(document));
        };

        assertThat(result.toString()).doesNotContain(injectedLon);
    }

    @ParameterizedTest
    @EnumSource(XxeCase.class)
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
            // The .xsd suffix is the only thing the suffix-based check looked at, so an
            // attacker-controlled internal URL ending in .xsd previously slipped past the
            // resolver and triggered an outbound fetch (blind SSRF). The hardened resolver
            // must never reach out to a remote host regardless of the suffix.
            val externalUri = "http://%s:%d/leak.xsd".formatted(server.getAddress().getHostString(),
                    server.getAddress().getPort());
            val document    = switch (xxeCase) {
                            case KML        -> """
                                    <?xml version="1.0"?>
                                    <!DOCTYPE kml [ <!ENTITY xxe SYSTEM "%s"> ]>
                                    <kml xmlns="http://www.opengis.net/kml/2.2"><Placemark>
                                    <Point><coordinates>&xxe;</coordinates></Point></Placemark></kml>
                                    """.formatted(externalUri);
                            case GML2, GML3 ->
                                """
                                        <?xml version="1.0"?>
                                        <!DOCTYPE gml [ <!ENTITY xxe SYSTEM "%s"> ]>
                                        <gml:Point xmlns:gml="http://www.opengis.net/gml" srsName="EPSG:4326"><gml:coordinates>&xxe;</gml:coordinates></gml:Point>
                                        """
                                        .formatted(externalUri);
                            };

            val result = switch (xxeCase) {
            case KML  -> kmlToGeoJSON(Value.of(document));
            case GML2 -> gml2ToGeoJSON(Value.of(document));
            case GML3 -> gml3ToGeoJSON(Value.of(document));
            };

            assertThat(requestCount).hasValue(0);
            assertThat(result.toString()).doesNotContain("133.7");
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(XxeCase.class)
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
            // xsi:schemaLocation is a separate fetch path from DOCTYPE entities. Geotools'
            // schema loader fetched it whenever the resolver did not throw. A function
            // library must never reach out, so this resolves to an error with no I/O.
            val externalUri = "http://%s:%d/leak.xsd".formatted(server.getAddress().getHostString(),
                    server.getAddress().getPort());
            val document    = switch (xxeCase) {
                            case KML        ->
                                """
                                        <?xml version="1.0"?>
                                        <kml xmlns="http://www.opengis.net/kml/2.2" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://attacker.example/ns %s">
                                        <Placemark><Point><coordinates>133.7,42.0,0</coordinates></Point></Placemark></kml>
                                        """
                                        .formatted(externalUri);
                            case GML2, GML3 ->
                                """
                                        <?xml version="1.0"?>
                                        <gml:Point xmlns:gml="http://www.opengis.net/gml" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://attacker.example/ns %s" srsName="EPSG:4326"><gml:coordinates>133.7,42.0</gml:coordinates></gml:Point>
                                        """
                                        .formatted(externalUri);
                            };

            val result = switch (xxeCase) {
            case KML  -> kmlToGeoJSON(Value.of(document));
            case GML2 -> gml2ToGeoJSON(Value.of(document));
            case GML3 -> gml3ToGeoJSON(Value.of(document));
            };

            assertThat(requestCount).hasValue(0);
            // No outbound fetch: resolution falls back to the bundled schema and the
            // document still parses.
            assertThat(result).isNotInstanceOf(ErrorValue.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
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
