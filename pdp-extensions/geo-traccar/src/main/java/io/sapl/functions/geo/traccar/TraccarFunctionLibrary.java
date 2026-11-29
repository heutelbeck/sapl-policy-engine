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
package io.sapl.functions.geo.traccar;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.functions.geo.GeographicFunctionLibrary;
import io.sapl.pip.geo.traccar.TraccarSchemata;
import lombok.val;

/**
 * Utility function library for extracting geometries from Traccar positions and
 * geofences.
 */
@FunctionLibrary(name = "traccar", description = TraccarFunctionLibrary.DESCRIPTION)
public class TraccarFunctionLibrary {

    static final String DESCRIPTION = "An utility function library for extracting geometries from Traccar positions and geofences.";

    static final String ERROR_GEOFENCE_MISSING_AREA    = "The geofence object missing the 'area' field.";
    static final String ERROR_GEOMETRY_PROCESSING      = "Error processing geometry: %s";
    static final String ERROR_NOT_JSON                 = "The fields of a Traccar object must be JSON values.";
    static final String ERROR_NO_VALID_LATITUDE_FIELD  = "Expected a Traccar position object, but there is no valid latitude field.";
    static final String ERROR_NO_VALID_LONGITUDE_FIELD = "Expected a Traccar position object, but there is no valid longitude field.";
    static final String ERROR_POSITION_OUT_OF_RANGE    = "Expected a Traccar position object, but the longitude or the latitude is out of range.";

    /**
     * Converts a Traccar position object to a GeoJSON Point.
     *
     * @param traccarPosition the Traccar position object containing latitude,
     * longitude, and optionally altitude
     * @return a GeoJSON Point value, or an error if conversion fails
     */
    @Function(docs = """
            ```traccarPositionToGeoJSON(OBJECT traccarPosition)```: Converts a Traccar position object to a GeoJSON geometry object
            representing a Point.
            The function expects a Traccar position object as input, which must contain at least the `latitude` and
            `longitude` fields.
            If the position object also contains an `altitude` field, this will be included in the GeoJSON output.
            The coordinates of the Point are longitude, latitude and optional altitude. Longitude must be in -180 to 180 and
            latitude in -90 to 90.

            **Example:**

            ```sapl
            policy "example"
            permit
                var position = {
                    "id": 123,
                    "deviceId": 456,
                    "type": "position",
                    "protocol": "h02",
                    "latitude": 37.7749,
                    "longitude": -122.4194,
                    "altitude": 100.0,
                    "speed": 0.0,
                    "course": 0.0,
                    "accuracy": 5.0,
                    "timestamp": "2024-03-08T12:00:00Z",
                    "serverTime": "2024-03-08T12:00:05Z",
                    "valid": true,
                    "attributes": {
                      "battery": 95.5,
                      "motion": false
                      }
                };
                traccar.traccarPositionToGeoJSON(position) == {"type":"Point","coordinates":[-122.4194,37.7749,100.0]};
            ```
            """)
    public static Value traccarPositionToGeoJSON(ObjectValue traccarPosition) {
        if (!ValueJsonMarshaller.isJsonCompatible(traccarPosition)) {
            return Value.error(ERROR_NOT_JSON);
        }
        if (!(traccarPosition.get(TraccarSchemata.LONGITUDE) instanceof NumberValue longitude)) {
            return Value.error(ERROR_NO_VALID_LONGITUDE_FIELD);
        }
        if (!(traccarPosition.get(TraccarSchemata.LATITUDE) instanceof NumberValue latitude)) {
            return Value.error(ERROR_NO_VALID_LATITUDE_FIELD);
        }
        val point = point(Value.ofArray(longitude, latitude));
        // The library refuses a point that is not on the globe.
        if (GeographicFunctionLibrary.isClosed(point) instanceof ErrorValue) {
            return Value.error(ERROR_POSITION_OUT_OF_RANGE);
        }
        if (traccarPosition.get(TraccarSchemata.ALTITUDE) instanceof NumberValue altitude) {
            return point(Value.ofArray(longitude, latitude, altitude));
        }
        return point;
    }

    private static ObjectValue point(ArrayValue coordinates) {
        return ObjectValue.builder().put("type", Value.of("Point")).put("coordinates", coordinates).build();
    }

    /**
     * Converts a Traccar geofence object to a GeoJSON geometry.
     *
     * @param geofence the Traccar geofence object containing an area field in WKT
     * format
     * @return a GeoJSON geometry value, or an error if conversion fails
     */
    @Function(docs = """
            ```traccarGeofenceToGeoJson(OBJECT geofence)```: Converts a Traccar geofence object to a GeoJSON geometry object
            representing the geofence's geometry.
            The function expects a Traccar geofence object as input, which must contain an `area` field. The `area` field
            represents the geofence's geometry in Well-Known Text (WKT) format.
            The WKT input is bounded by size and nesting depth before parsing.
            A third ordinate needs a tag such as in `POINT Z (1 2 3)`. It is ignored.
            The function will flip the coordinates within the WKT to match the GeoJSON convention of [longitude, latitude].
            The output is a plain GeoJSON geometry as RFC 7946 defines it, in WGS84 coordinates.

            **Example:**

            ```sapl
            policy "example"
            permit
                 var geofence = {
                     "id": 789,
                     "name": "Test Geofence",
                     "calendarId": 1,
                     "description": "A test geofence",
                     "area": "POLYGON ((30 10, 40 40, 20 40, 10 20, 30 10))",
                     "attributes": {
                          "type": "polygon"
                      }
                   };
                 traccar.traccarGeofenceToGeoJson(geofence) == {"type":"Polygon","coordinates":[[[10.0,30.0],[40.0,40.0],[40.0,20.0],[20.0,10.0],[10.0,30.0]]]};
            ```
            """)
    public static Value traccarGeofenceToGeoJson(ObjectValue geofence) {
        if (!ValueJsonMarshaller.isJsonCompatible(geofence)) {
            return Value.error(ERROR_NOT_JSON);
        }
        if (!(geofence.get(TraccarSchemata.AREA) instanceof TextValue area)) {
            return Value.error(ERROR_GEOFENCE_MISSING_AREA);
        }
        val geometry = GeographicFunctionLibrary.wktToGeoJSON(area, (BooleanValue) Value.TRUE);
        return geometry instanceof ErrorValue error ? Value.error(ERROR_GEOMETRY_PROCESSING.formatted(error.message()))
                : geometry;
    }

}
