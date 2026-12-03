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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static org.assertj.core.api.Assertions.assertThat;

@Isolated
@ResourceLock(Resources.LOCALE)
@DisplayName("Geographic limits under a locale with non-ASCII digits")
class GeographicFunctionLibraryLocaleTests {

    private Locale previous;

    @BeforeEach
    void useArabicIndicDigits() {
        previous = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("ar-u-nu-arab"));
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(previous);
    }

    @Test
    @DisplayName("limits are reported in ASCII digits")
    void whenLimitIsExceededThenItsNumberHasAsciiDigits() {
        val point    = (ObjectValue) json("{ \"type\": \"Point\", \"coordinates\": [1, 2] }");
        val wide     = GeographicFunctionLibrary.buffer(point, (NumberValue) Value.of(GeometryBuffer.MAX_WIDTH + 1));
        val narrow   = GeographicFunctionLibrary.buffer(point, (NumberValue) json("1e-9"));
        val large    = GeographicFunctionLibrary.wktToGeoJSON(Value.of(" ".repeat(GeoJson.MAX_GEO_INPUT_BYTES + 1)));
        val deep     = GeographicFunctionLibrary.wktToGeoJSON(Value.of("(".repeat(GeoJson.MAX_NESTING_DEPTH + 1)));
        val members  = Value.ofArray(
                Stream.generate(() -> Value.EMPTY_ARRAY).limit(GeoJson.MAX_GEOMETRY_COUNT + 1).toArray(Value[]::new));
        val many     = GeographicFunctionLibrary
                .length(ObjectValue.builder().put("type", Value.of("MultiPoint")).put("coordinates", members).build());
        val expected = List.of(Value.error("The width of a buffer must be between -360 and 360 degrees."), Value.error(
                "The width of a buffer must be 0, or at least 0.0000001 degrees and the 1000000th part of the extent of the geometry."),
                Value.error("Geographic input exceeds the maximum size of 4194304 bytes."),
                Value.error("Geometry nesting exceeds the maximum of 128 levels."),
                Value.error("Geometry exceeds the maximum of 100000 vertices or 50000 members."));
        assertThat(List.of(wide, narrow, large, deep, many)).hasOnlyElementsOfType(ErrorValue.class)
                .isEqualTo(expected);
    }
}
