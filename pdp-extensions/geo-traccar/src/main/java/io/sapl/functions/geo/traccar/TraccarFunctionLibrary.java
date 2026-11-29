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
import io.sapl.functions.geo.GeodesicCircle;
import io.sapl.functions.geo.GeographicFunctionLibrary;
import io.sapl.pip.geo.traccar.TraccarSchemata;
import lombok.val;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Utility function library for extracting geometries from Traccar positions and
 * geofences.
 */
@FunctionLibrary(name = "traccar", description = TraccarFunctionLibrary.DESCRIPTION)
public class TraccarFunctionLibrary {

    static final String DESCRIPTION = "An utility function library for extracting geometries from Traccar positions and geofences.";

    static final String ERROR_CROSSES_ANTIMERIDIAN     = "The geofence crosses the antimeridian.";
    static final String ERROR_GEOFENCE_MISSING_AREA    = "The geofence object missing the 'area' field.";
    static final String ERROR_GEOMETRY_PROCESSING      = "Error processing geometry: %s";
    static final String ERROR_INVALID_CIRCLE           = "Invalid circle.";
    static final String ERROR_INVALID_DISTANCE         = "The 'polylineDistance' of a geofence must be a number that is not negative.";
    static final String ERROR_NOT_JSON                 = "The fields of a Traccar object must be JSON values.";
    static final String ERROR_NO_LINE                  = "The area of the geofence is not a line.";
    static final String ERROR_NO_VALID_LATITUDE_FIELD  = "Expected a Traccar position object, but there is no valid latitude field.";
    static final String ERROR_NO_VALID_LONGITUDE_FIELD = "Expected a Traccar position object, but there is no valid longitude field.";
    static final String ERROR_POSITION_OUT_OF_RANGE    = "Expected a Traccar position object, but the longitude or the latitude is out of range.";

    private static final String CIRCLE            = "CIRCLE";
    private static final String COORDINATES       = "coordinates";
    private static final String LINESTRING        = "LINESTRING";
    private static final String POLYGON           = "POLYGON ((%s, %s))";
    private static final String POLYLINE_DISTANCE = "polylineDistance";

    private static final String  NUMBER      = "[+-]?(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)(?:[eE][+-]?[0-9]++)?+";
    private static final String  SPACE       = "[ \\t\\r\\n]";
    private static final Pattern CIRCLE_AREA = Pattern.compile(
            "CIRCLE%2$s*+\\(%2$s*+(?<latitude>%1$s)%2$s++(?<longitude>%1$s)%2$s*+,%2$s*+(?<radius>%1$s)%2$s*+\\)%2$s*+"
                    .formatted(NUMBER, SPACE));

    private static final Pattern RING = Pattern
            .compile("POLYGON%1$s*+\\(\\((?<ring>[^()]*+)\\)\\)%1$s*+".formatted(SPACE));

    private static final double FAR_LONGITUDE   = 90.0;
    private static final int    MAX_AREA_LENGTH = 4 * 1024 * 1024; // Longer WKT is refused.

    private static final Value DEFAULT_POLYLINE_DISTANCE = Value.of(25);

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
        // The centroid is the point with the precision of the library, if it is on the globe.
        val point = GeographicFunctionLibrary.centroid(point(Value.ofArray(longitude, latitude)));
        if (!(point instanceof ObjectValue geometry) || !(geometry.get(COORDINATES) instanceof ArrayValue position)) {
            return Value.error(ERROR_POSITION_OUT_OF_RANGE);
        }
        if (traccarPosition.get(TraccarSchemata.ALTITUDE) instanceof NumberValue altitude) {
            return point(Value.ofArray(position.getFirst(), position.getLast(), altitude));
        }
        return point;
    }

    private static ObjectValue point(ArrayValue coordinates) {
        return ObjectValue.builder().put("type", Value.of("Point")).put(COORDINATES, coordinates).build();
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
            A `CIRCLE` with the latitude and longitude of its center and a radius in meters becomes a polygon of 128 corners.
            The corners lie on the circle, rounded to eight decimals, so that they are at most 2 millimeters beyond it. From a radius
            of 10 meters, the edges are at most 0.05 percent of the radius nearer to the center, or 2 percent if the circle almost
            reaches a pole. Smaller circles are less exact: up to 0.15 percent at 1 meter, 1.5 percent at 10 centimeters and 3 percent
            at 5 centimeters. A circle of less than 5 centimeters can be a polygon that is not valid, which relations refuse. The radius
            is greater than 0 and at most 1,000,000 meters. A circle that crosses the antimeridian or holds a pole is an error.
            A `POLYGON` whose ring is not closed is closed, as Traccar does. It needs at least three positions.
            A polygon or a line with a longitude above 90 and another one below -90 is an error, since Traccar takes it as one that
            crosses the antimeridian.
            A `LINESTRING` becomes a line. Traccar counts positions near the line as inside, see `traccarGeofenceDistance`.
            The attributes `floor` and `ceiling` and the calendar of the geofence are not considered.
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
        val area = areaOf(geofence);
        if (!(area instanceof TextValue text)) {
            return area;
        }
        val geometry = text.value().startsWith(CIRCLE) ? circle(text.value())
                : GeographicFunctionLibrary.wktToGeoJSON(closed(text), (BooleanValue) Value.TRUE);
        if (geometry instanceof ErrorValue error) {
            return Value.error(ERROR_GEOMETRY_PROCESSING.formatted(error.message()));
        }
        return isFarOnBothSides(geometry) ? Value.error(ERROR_CROSSES_ANTIMERIDIAN) : geometry;
    }

    /**
     * @return the text of an area in which the ring of a polygon ends where it
     * starts
     */
    private static TextValue closed(TextValue area) {
        val polygon = RING.matcher(area.value());
        if (area.value().length() > MAX_AREA_LENGTH || !polygon.matches()) {
            return area;
        }
        val ring      = polygon.group("ring");
        val positions = Arrays.stream(ring.split(",", -1)).map(String::trim).toList();
        return positions.size() < 3 || positions.getFirst().equals(positions.getLast()) ? area
                : Value.of(POLYGON.formatted(ring, positions.getFirst()));
    }

    private static boolean isFarOnBothSides(Value geometry) {
        val longitudes = longitudes(geometry).mapToDouble(BigDecimal::doubleValue).summaryStatistics();
        return longitudes.getMax() > FAR_LONGITUDE && longitudes.getMin() < -FAR_LONGITUDE;
    }

    private static Stream<BigDecimal> longitudes(Value content) {
        return switch (content) {
        case ArrayValue position when !position.isEmpty() && position
                .getFirst() instanceof NumberValue(var longitude)                                                      ->
            Stream.of(longitude);
        case ArrayValue parts                                                                                          ->
            parts.stream().flatMap(TraccarFunctionLibrary::longitudes);
        case ObjectValue member                                                                                        ->
            member.values().stream().flatMap(TraccarFunctionLibrary::longitudes);
        default                                                                                                        ->
            Stream.empty();
        };
    }

    private static Value areaOf(ObjectValue geofence) {
        if (!ValueJsonMarshaller.isJsonCompatible(geofence)) {
            return Value.error(ERROR_NOT_JSON);
        }
        return geofence.get(TraccarSchemata.AREA) instanceof TextValue area ? area
                : Value.error(ERROR_GEOFENCE_MISSING_AREA);
    }

    private static Value circle(String area) {
        val circle = CIRCLE_AREA.matcher(area);
        return area.length() <= MAX_AREA_LENGTH && circle.matches()
                ? GeodesicCircle.polygon(Double.parseDouble(circle.group("longitude")),
                        Double.parseDouble(circle.group("latitude")), Double.parseDouble(circle.group("radius")))
                : Value.error(ERROR_INVALID_CIRCLE);
    }

    /**
     * Returns the distance up to which a position is inside of a geofence that is a
     * line.
     *
     * @param geofence the Traccar geofence object containing an area field in WKT
     * format
     * @return the distance in meters, or an error if the geofence is no line
     */
    @Function(docs = """
            ```traccarGeofenceDistance(OBJECT geofence)```: Returns the distance in meters up to which a position counts as inside of
            a Traccar geofence that is a line.
            The function expects a Traccar geofence object whose `area` is a `LINESTRING`. The distance is the attribute
            `polylineDistance` of the geofence, or 25 meters as in Traccar if there is none. Any other area is an error.

            **Example:**

            ```sapl
            policy "example"
            permit
                 var geofence = {
                     "id": 790,
                     "name": "Delivery Route",
                     "area": "LINESTRING (51.36 7.48, 51.37 7.49)",
                     "attributes": { "polylineDistance": 50 }
                   };
                 var position = { "type": "Point", "coordinates": [7.4805, 51.36] };
                 var route = traccar.traccarGeofenceToGeoJson(geofence);
                 geo.isWithinGeodesicDistance(position, route, traccar.traccarGeofenceDistance(geofence));
            ```
            """)
    public static Value traccarGeofenceDistance(ObjectValue geofence) {
        val area = areaOf(geofence);
        if (!(area instanceof TextValue text)) {
            return area;
        }
        if (!text.value().startsWith(LINESTRING)) {
            return Value.error(ERROR_NO_LINE);
        }
        val distance = geofence.get(TraccarSchemata.ATTRIBUTES) instanceof ObjectValue attributes
                ? attributes.get(POLYLINE_DISTANCE)
                : null;
        if (distance == null) {
            return DEFAULT_POLYLINE_DISTANCE;
        }
        return distance instanceof NumberValue(var meters) && meters.signum() >= 0 ? distance
                : Value.error(ERROR_INVALID_DISTANCE);
    }

}
