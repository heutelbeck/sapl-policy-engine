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

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Overlays of areas with edges within the precision of results")
class GeometryOverlaysTests {

    static Stream<Arguments> closeAreas() {
        return Stream.of(arguments("edges of two areas cross at a small angle",
                """
                        [-112.56420934,41.38584082],[-112.58971129,41.37470535],[-112.58727326,41.3861288],[-112.6216036,41.38891522],[-112.59515633,41.35812146],[-112.56420934,41.38584082]""",
                """
                        [-112.56420933,41.38584082],[-112.58971129,41.37470536],[-112.63193626,41.38305144],[-112.56420933,41.38584082]"""),
                arguments("edges of two areas run beside each other",
                        """
                                [118.71350967,15.04902878],[118.66518438,15.06513721],[118.68129281,15.04902878],[118.69740124,14.98459505],[118.71350967,15.00070348],[118.72961811,15.00070348],[118.74572654,14.98459505],[118.72961811,15.01681192],[118.71350967,15.04902878]""",
                        """
                                [118.71350967,15.04902878],[118.66518438,15.06513721],[118.68129281,15.04902877],[118.68129281,15.04902878],[118.69740123,14.98459505],[118.71350968,15.00070349],[118.76535421,15.09454599],[118.71350967,15.04902878]"""));
    }

    @MethodSource("closeAreas")
    @ParameterizedTest(name = "{0}")
    @DisplayName("results are valid as they are written")
    void whenAreasAreCloseThenResultsAreValid(String name, String firstRing, String secondRing) {
        val first  = polygon(firstRing);
        val second = polygon(secondRing);
        assertThat(List.of(GeographicFunctionLibrary.union(first, second),
                GeographicFunctionLibrary.intersection(first, second),
                GeographicFunctionLibrary.difference(first, second),
                GeographicFunctionLibrary.symDifference(first, second)))
                .allSatisfy(result -> assertThat(result).isInstanceOfSatisfying(ObjectValue.class,
                        area -> assertThat(GeographicFunctionLibrary.isValid(area)).isEqualTo(Value.TRUE)));
    }

    private static ObjectValue polygon(String ring) {
        return (ObjectValue) json("""
                {"type":"Polygon","coordinates":[[%s]]}""".formatted(ring));
    }
}
