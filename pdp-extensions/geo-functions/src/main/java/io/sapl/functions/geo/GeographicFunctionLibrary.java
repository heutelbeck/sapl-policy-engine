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

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.geotools.api.feature.Feature;
import org.geotools.api.feature.Property;
import org.geotools.feature.FeatureCollection;
import org.geotools.kml.v22.KMLConfiguration;
import org.geotools.xsd.Configuration;
import org.geotools.xsd.Parser;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Lineal;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.Puntal;
import org.locationtech.jts.geom.util.LineStringExtracter;
import org.locationtech.jts.geom.util.PolygonExtracter;
import org.locationtech.jts.operation.overlayng.OverlayNG;
import org.locationtech.jts.operation.overlayng.OverlayNGRobust;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.ext.EntityResolver2;

import javax.xml.parsers.ParserConfigurationException;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@FunctionLibrary(name = "geo", description = GeographicFunctionLibrary.DESCRIPTION, libraryDocumentation = GeographicFunctionLibrary.DOCUMENTATION)
public class GeographicFunctionLibrary {

    // GeoTools logs every intentionally blocked external reference at WARNING with
    // a full stack trace. The JDK holds loggers weakly, so the level only lasts
    // while this reference does.
    private static final Logger GEOTOOLS_XSD_LOGGER = Logger.getLogger("org.geotools.xsd");

    static {
        GEOTOOLS_XSD_LOGGER.setLevel(Level.SEVERE);
    }

    static final String DESCRIPTION   = "A function library to relate, measure, combine and convert geometries.";
    static final String DOCUMENTATION = """
            # Geographic Function Library

            This library relates, measures, combines and converts geometries. Geometries are GeoJSON objects (RFC 7946).

            ## Geometries

            - `Point`, `LineString`, `Polygon`, `MultiPoint`, `MultiLineString`, `MultiPolygon` and `GeometryCollection` are geometries. `Feature` and `FeatureCollection` are not.
            - Positions are longitude, then latitude, in degrees on WGS 84. Longitude must be in -180 to 180 and latitude in -90 to 90. Further ordinates must be numbers and are ignored.
            - A member `crs` is accepted if it names `EPSG:4326` or CRS84, both with the longitude first. Any other reference system is an error. Results have no member `crs`.
            - Rings of polygons must be closed and have at least four positions.
            - An empty array of coordinates is an empty line, polygon or multi geometry. A `Point` without a position is an error, and so is an empty member of a multi geometry.
            - Other members must be JSON values, without errors or undefined.
            - Results are rounded to eight decimals, about one millimeter.

            ## Model

            - Edges are straight in longitude and latitude. Between the same two positions, the shortest path on the ground can be kilometers away for edges of hundreds of kilometers. Use more positions for long edges.
            - All relations, measures and operations are planar in degrees, except `geodesicDistance` and `isWithinGeodesicDistance`, which measure in meters.
            - Geometries that cross the antimeridian must be split there. An area around a pole needs an edge along latitude 90 or -90.
            - Relations are exact on the given positions. Where the decision depends on less than 0.00000001 degrees, PDP implementations can differ. Measures and geodesic distances can differ in the last digits, buffers by 1 percent of their width.

            ## Geofences

            - `covers` and `coveredBy` include the edge of the fence. `contains` and `within` exclude it.
            - In `intersects`, `disjoint`, `within`, `contains`, `covers` and `coveredBy` the members of a `GeometryCollection` count on their own. A collection of areas is a list of fences.
            - The result of a relation on an invalid polygon is undefined. Check fences with `isValid`.

            ## Limits

            Geometries can come from authorization subscriptions and attributes. Every limit is an error when exceeded:

            - Text in WKT, KML or GML has at most 4 MB.
            - A geometry has at most 100,000 positions and 50,000 members, and collections nest at most 128 levels deep.
            - At most 1,000,000 pairs of members are compared, and planar distances take geometries whose numbers of positions multiply to at most 1,000,000.
            - A geodesic distance takes at most 500,000 measurements.
            """;

    static final String ERROR_BUFFER_WIDTH_OUT_OF_RANGE      = "The width of a buffer must be between -%1$d and %1$d degrees.";
    static final String ERROR_DISTANCE_COMPARISON_LIMIT      = "Geometry distance calculation exceeds the maximum of %d comparisons.";
    static final String ERROR_EMPTY_CENTROID                 = "An empty geometry has no centroid.";
    static final String ERROR_FAILED_TO_PARSE_GML            = "Failed to parse GML.";
    static final String ERROR_FAILED_TO_PARSE_KML            = "Failed to parse KML.";
    static final String ERROR_INCORRECT_NUMBER_OF_GEOMETRIES = "Input must be a GeometryCollection containing only one Geometry.";
    static final String ERROR_IS_CLOSED_NOT_APPLICABLE       = "Operation isClosed is only applicable to points and lines.";
    static final String ERROR_NOT_APPLICABLE_TO_COLLECTION   = "The operation is not applicable to a GeometryCollection.";
    static final String ERROR_NOT_A_GEOMETRY_COLLECTION      = "The second parameter of the geometryIsIn was not a geometry collection.";
    static final String ERROR_NO_GEOMETRIES_IN_GML           = "No geometries in GML.";
    static final String ERROR_NO_GEOMETRIES_IN_KML           = "No geometries in KML.";
    static final String ERROR_OPERATION_FAILED               = "The geometries cannot be processed.";
    static final String ERROR_OVERLAY_NOT_APPLICABLE         = "The operation is not applicable to geometries of these kinds.";
    static final String ERROR_TOO_MANY_COMPARISONS           = "Geometry collection comparison exceeds the maximum of %d pairwise checks.";

    static final int  MAX_BUFFER_WIDTH         = 360;
    static final long MAX_PAIRWISE_COMPARISONS = 1_000_000L;

    private static final GeometryFactory FACTORY = new GeometryFactory();

    // GeoTools Parser is stateful and not thread-safe. A fresh one is built per
    // call (see hardenedParser). gml2/gml3 GMLConfiguration share a class name,
    // hence the FQNs.
    private static final Configuration GML2_CONFIG = new org.geotools.gml2.GMLConfiguration();
    private static final Configuration GML3_CONFIG = new org.geotools.gml3.GMLConfiguration();
    private static final Configuration KML_CONFIG  = new KMLConfiguration();

    private static final double METERS_PER_DEGREE = 111_195.079_734_368_74; // Sphere with the mean radius of the earth.
    private static final double METERS_PER_MILE   = 1609.344;
    private static final double METERS_PER_YARD   = 0.9144;

    @Function(docs = """
            ```equalsExact(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether two geometries are of the same kind and have the same positions in the same order.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if kind, structure and positions are the same.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point1 = { "type": "Point", "coordinates": [10.0, 20.0] };
                var point2 = { "type": "Point", "coordinates": [10, 20] };
                geo.equalsExact(point1, point2) == true;
            ```

            **Notes:**

            - The same ring started at another vertex is not exactly equal.
            - Altitudes are not compared.
            """)
    public static Value equalsExact(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return related(thisGeometry, thatGeometry, Geometry::equalsExact);
    }

    @Function(docs = """
            ```disjoint(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether two geometries share no point.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the geometries share no point.
            - Returns `false` if they share a point.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var point = { "type": "Point", "coordinates": [20, 20] };
                geo.disjoint(polygon, point) == true;
            ```

            **Notes:**

            - The boundary is part of a geometry: a point on the edge of a polygon is not disjoint from it.
            - An empty geometry is disjoint from every geometry.
            """)
    public static Value disjoint(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry, (thiz, that) -> !GeometryRelations.intersects(thiz, that));
    }

    @Function(docs = """
            ```touches(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether two geometries meet only at their boundaries.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the geometries share a point but no interior points.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon1 = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var polygon2 = { "type": "Polygon", "coordinates": [[[10,0], [20,0], [20,10], [10,10], [10,0]]] };
                geo.touches(polygon1, polygon2) == true;
            ```

            **Notes:**

            - A point on the edge of a polygon touches it. Two points never touch.
            - A `GeometryCollection` is an error.
            """)
    public static Value touches(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return relatedWithoutCollections(thisGeometry, thatGeometry, Geometry::touches);
    }

    @Function(docs = """
            ```crosses(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether two geometries cross each other.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the geometries share some but not all interior points and what they share has a lower dimension than the geometry of the higher dimension.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var line1 = { "type": "LineString", "coordinates": [[0,0], [10,10]] };
                var line2 = { "type": "LineString", "coordinates": [[0,10], [10,0]] };
                geo.crosses(line1, line2) == true;
            ```

            **Notes:**

            - Two polygons never cross. Lines that only meet at their ends do not cross.
            - A `GeometryCollection` is an error.
            """)
    public static Value crosses(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return relatedWithoutCollections(thisGeometry, thatGeometry, Geometry::crosses);
    }

    @Function(docs = """
            ```within(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether a geometry is inside another geometry.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if no point of `thisGeometry` is outside `thatGeometry` and their interiors share a point.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point = { "type": "Point", "coordinates": [5, 5] };
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                geo.within(point, polygon) == true;
            ```

            **Notes:**

            - A point on the edge of a polygon is not within it. Use `coveredBy` for geofences that include their edge.
            - In a `GeometryCollection` each member counts on its own: each member of the inner geometry must be in a single member of the outer one.
            """)
    public static Value within(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry, (thiz, that) -> GeometryRelations.contains(that, thiz));
    }

    @Function(docs = """
            ```contains(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether a geometry contains another geometry.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if no point of `thatGeometry` is outside `thisGeometry` and their interiors share a point.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var point = { "type": "Point", "coordinates": [5, 5] };
                geo.contains(polygon, point) == true;
            ```

            **Notes:**

            - A polygon does not contain a point on its edge. Use `covers` for geofences that include their edge.
            - In a `GeometryCollection` each member counts on its own: each member of the inner geometry must be in a single member of the outer one.
            """)
    public static Value contains(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry, GeometryRelations::contains);
    }

    @Function(docs = """
            ```covers(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether a geometry covers another geometry.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if no point of `thatGeometry` is outside `thisGeometry`.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var point = { "type": "Point", "coordinates": [10, 5] };
                geo.covers(polygon, point) == true;
            ```

            **Notes:**

            - A polygon covers the points on its edge. Nothing covers an empty geometry.
            - In a `GeometryCollection` each member counts on its own: each member of the inner geometry must be in a single member of the outer one.
            """)
    public static Value covers(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry, GeometryRelations::covers);
    }

    @Function(docs = """
            ```coveredBy(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether a geometry is covered by another geometry.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if no point of `thisGeometry` is outside `thatGeometry`.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point = { "type": "Point", "coordinates": [10, 5] };
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                geo.coveredBy(point, polygon) == true;
            ```

            **Notes:**

            - A point on the edge of a polygon is covered by it. An empty geometry is covered by nothing.
            - In a `GeometryCollection` each member counts on its own: each member of the inner geometry must be in a single member of the outer one.
            """)
    public static Value coveredBy(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry, (thiz, that) -> GeometryRelations.covers(that, thiz));
    }

    @Function(docs = """
            ```overlaps(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether two geometries of the same dimension overlap.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the geometries share some but not all points and what they share has their dimension.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon1 = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var polygon2 = { "type": "Polygon", "coordinates": [[[5,5], [15,5], [15,15], [5,15], [5,5]]] };
                geo.overlaps(polygon1, polygon2) == true;
            ```

            **Notes:**

            - Polygons that share only an edge do not overlap.
            - A `GeometryCollection` is an error.
            """)
    public static Value overlaps(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return relatedWithoutCollections(thisGeometry, thatGeometry, Geometry::overlaps);
    }

    @Function(docs = """
            ```intersects(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Tests whether two geometries share a point.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the geometries share a point.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var line1 = { "type": "LineString", "coordinates": [[0,0], [10,10]] };
                var line2 = { "type": "LineString", "coordinates": [[0,10], [10,0]] };
                geo.intersects(line1, line2) == true;
            ```

            **Notes:**

            - The boundary is part of a geometry: a point on the edge of a polygon intersects it.
            - An empty geometry intersects nothing.
            """)
    public static Value intersects(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry, GeometryRelations::intersects);
    }

    @Function(docs = """
            ```isWithinDistance(GEOMETRY thisGeometry, GEOMETRY thatGeometry, NUMBER distance)```:
            Tests whether the planar distance of two geometries is at most a threshold.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.
            - `distance`: The threshold in degrees.

            **Output:**

            - Returns `true` if the distance is less than or equal to `distance`.
            - Returns `false` otherwise.
            - Returns an error if a geometry is empty or has an empty member.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point1 = { "type": "Point", "coordinates": [0, 0] };
                var point2 = { "type": "Point", "coordinates": [3, 4] };
                geo.isWithinDistance(point1, point2, 5.0) == true;
            ```

            **Notes:**

            - A degree of longitude is shorter than a degree of latitude away from the equator. Use `isWithinGeodesicDistance` for meters.
            - Geometries whose numbers of positions multiply to more than 1,000,000 are an error.
            """)
    public static Value isWithinDistance(ObjectValue thisGeometry, ObjectValue thatGeometry, NumberValue distance) {
        val limit = distance.value().doubleValue();
        return withinDistanceWork(thisGeometry, thatGeometry,
                (thiz, that) -> Value.of(thiz.isWithinDistance(that, limit)));
    }

    @Function(docs = """
            ```isWithinGeodesicDistance(GEOMETRY thisGeometry, GEOMETRY thatGeometry, NUMBER distance)```:
            Tests whether a point is within a distance in meters of a geometry.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.
            - `distance`: The threshold in meters.

            **Output:**

            - Returns `true` if the geodesic distance is less than or equal to `distance`.
            - Returns `false` otherwise.
            - Returns an error if a geometry is empty or has an empty member, or if no argument is a `Point`.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point1 = { "type": "Point", "coordinates": [0, 0] };
                var point2 = { "type": "Point", "coordinates": [0.001, 0.001] };
                geo.isWithinGeodesicDistance(point1, point2, 160) == true;
            ```

            **Notes:**

            - One argument must be a `Point`. The other can be any geometry.
            - Edges are straight in longitude and latitude, as in GeoJSON (RFC 7946). The distance is measured on the WGS 84 ellipsoid to the nearest position of any edge, also across the antimeridian and the poles.
            - The distance is 0 if the point is on the geometry or in its area.
            - A search that takes more than 500,000 distance measurements is an error. A geometry with many long edges can reach this limit.
            """)
    public static Value isWithinGeodesicDistance(ObjectValue thisGeometry, ObjectValue thatGeometry,
            NumberValue distance) {
        val limit = distance.value().doubleValue();
        return withGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> isAtMost(GeodesicDistance.between(thiz, that), limit));
    }

    @Function(docs = """
            ```isValid(GEOMETRY geometry)```:
            Tests whether a geometry is valid by the rules of the OGC simple features.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the geometry is valid.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var bowTie = { "type": "Polygon", "coordinates": [[[0,0], [10,10], [10,0], [0,10], [0,0]]] };
                geo.isValid(bowTie) == false;
            ```

            **Notes:**

            - The rings of a polygon must not cross, touch themselves or run back along themselves. Holes must lie in the shell. Polygons of a `MultiPolygon` must not share an area or an edge.
            """)
    public static Value isValid(ObjectValue geometry) {
        return withGeometry(geometry, parsed -> Value.of(parsed.isValid()));
    }

    @Function(docs = """
            ```isClosed(GEOMETRY geometry)```:
            Tests whether a line ends where it starts.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the line, or every line of a `MultiLineString`, ends where it starts. Points are closed.
            - Returns `false` otherwise.
            - Returns an error for polygons and geometry collections.

            **Example:**

            ```sapl
            policy "example"
            permit
                var ring = { "type": "LineString", "coordinates": [[0,0], [0,10], [10,10], [10,0], [0,0]] };
                geo.isClosed(ring) == true;
            ```

            **Notes:**

            - An empty line is not closed.
            """)
    public static Value isClosed(ObjectValue geometry) {
        return withGeometry(geometry, parsed -> switch (parsed) {
        case Puntal ignored        -> Value.TRUE;
        case LineString line       -> Value.of(line.isClosed());
        case MultiLineString lines -> Value.of(lines.isClosed());
        default                    -> Value.error(ERROR_IS_CLOSED_NOT_APPLICABLE);
        });
    }

    @Function(docs = """
            ```buffer(GEOMETRY geometry, NUMBER bufferWidth)```:
            Returns the area within a planar distance of a geometry.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.
            - `bufferWidth`: The width in degrees.

            **Output:**

            - Returns a `Polygon` or a `MultiPolygon`.
            - Returns an error if the area leaves the range of longitude and latitude, or the width is not in -360 to 360.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point = { "type": "Point", "coordinates": [0, 0] };
                geo.area(geo.buffer(point, 10.0)) > 300;
            ```

            **Notes:**

            - The buffer is planar: it has the same width in degrees in all directions. It is not a distance in meters. On the ground it becomes narrower from west to east with growing latitude. Use `isWithinGeodesicDistance` for proximity in meters.
            - Arcs are approximated by line segments, with a deviation of up to 1 percent of the width.
            - A negative width shrinks polygons and is an error for a `GeometryCollection`. A width of zero or less leaves nothing of points and lines.
            """)
    public static Value buffer(ObjectValue geometry, NumberValue bufferWidth) {
        val width = bufferWidth.value().doubleValue();
        if (Math.abs(width) > MAX_BUFFER_WIDTH) {
            return Value.error(ERROR_BUFFER_WIDTH_OUT_OF_RANGE.formatted(MAX_BUFFER_WIDTH));
        }
        return withGeometry(geometry,
                parsed -> width < 0 && GeoJson.isMixedCollection(parsed)
                        ? Value.error(ERROR_NOT_APPLICABLE_TO_COLLECTION)
                        : GeoJson.write(parsed.buffer(width)));
    }

    @Function(docs = """
            ```boundary(GEOMETRY geometry)```:
            Returns the boundary of a geometry.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns the rings of polygons as a `LineString` or a `MultiLineString`, the ends of lines as a `Point` or a `MultiPoint`, and an empty `GeometryCollection` for points.
            - Returns an error for a `GeometryCollection`.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                geo.length(geo.boundary(polygon)) == 40;
            ```

            **Notes:**

            - A position where an even number of lines of a `MultiLineString` end is not in the boundary. A closed line has an empty boundary.
            """)
    public static Value boundary(ObjectValue geometry) {
        return withGeometry(geometry,
                parsed -> GeoJson.isMixedCollection(parsed) ? Value.error(ERROR_NOT_APPLICABLE_TO_COLLECTION)
                        : GeoJson.write(parsed.getBoundary()));
    }

    @Function(docs = """
            ```centroid(GEOMETRY geometry)```:
            Returns the planar center of mass of a geometry.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns a `Point`.
            - Returns an error if the geometry is empty.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                geo.centroid(polygon) == { "type": "Point", "coordinates": [5, 5] };
            ```

            **Notes:**

            - Only the members of the highest dimension count.
            """)
    public static Value centroid(ObjectValue geometry) {
        return withGeometry(geometry,
                parsed -> parsed.isEmpty() ? Value.error(ERROR_EMPTY_CENTROID) : GeoJson.write(parsed.getCentroid()));
    }

    @Function(docs = """
            ```convexHull(GEOMETRY geometry)```:
            Returns the smallest convex area that covers a geometry.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns a `Polygon`, a `LineString` if all positions are on one line, a `Point` if there is one position, and an empty `GeometryCollection` if there is none.

            **Example:**

            ```sapl
            policy "example"
            permit
                var points = { "type": "MultiPoint", "coordinates": [[0,0], [0,10], [10,10], [10,0]] };
                geo.area(geo.convexHull(points)) == 100;
            ```
            """)
    public static Value convexHull(ObjectValue geometry) {
        return withGeometry(geometry, parsed -> GeoJson.write(parsed.convexHull()));
    }

    @Function(docs = """
            ```union(GEOMETRY... geometries)```:
            Returns the union of areas.

            **Inputs:**

            - `geometries`: Any number of `Polygon` or `MultiPolygon` objects in GeoJSON format.

            **Output:**

            - Returns a `Polygon` or a `MultiPolygon`, and an empty `GeometryCollection` without arguments.
            - Returns an error for geometries of other kinds.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon1 = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var polygon2 = { "type": "Polygon", "coordinates": [[[5,5], [15,5], [15,15], [5,15], [5,5]]] };
                geo.area(geo.union(polygon1, polygon2)) == 175;
            ```

            **Notes:**

            - Results consist of areas. Where areas only meet in an edge or a corner, they share no area.
            - Positions where edges cross are computed and rounded. Compare the result of an overlay with its inputs only with a margin of 0.000001 degrees.
            """)
    public static Value union(ObjectValue... geometries) {
        if (geometries.length == 0) {
            return GeoJson.write(FACTORY.createGeometryCollection());
        }
        return withAllGeometries(geometries, members -> {
            if (!members.stream().allMatch(Polygonal.class::isInstance)) {
                return Value.error(ERROR_OVERLAY_NOT_APPLICABLE);
            }
            var united = members.getFirst();
            for (val member : members.subList(1, members.size())) {
                united = overlay(united, member, OverlayNG.UNION);
            }
            return GeoJson.write(united);
        });
    }

    @Function(docs = """
            ```intersection(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Returns what two areas, or a line and an area, have in common.

            **Inputs:**

            - `thisGeometry`: A polygon, multi polygon, line or multi line in GeoJSON format.
            - `thatGeometry`: Another one. At least one of the two is a polygon or a multi polygon.

            **Output:**

            - Returns a `Polygon` or a `MultiPolygon` for two areas, a `LineString` or a `MultiLineString` for a line and an area.
            - Returns an error for two lines, points and geometry collections.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon1 = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var polygon2 = { "type": "Polygon", "coordinates": [[[5,5], [15,5], [15,15], [5,15], [5,5]]] };
                geo.area(geo.intersection(polygon1, polygon2)) == 25;
            ```

            **Notes:**

            - Results have the dimension of the input of the lower dimension: areas for two areas, lines for a line and an area. Where the inputs only meet in a lower dimension, the result is empty.
            - Positions where edges cross are computed and rounded. Compare the result of an overlay with its inputs only with a margin of 0.000001 degrees.
            - The parts of a line along the edge of an area belong to the intersection.
            """)
    public static Value intersection(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return withGeometries(thisGeometry, thatGeometry, (thiz, that) -> {
            if (thiz instanceof Polygonal && isLineOrArea(that) || isLineOrArea(thiz) && that instanceof Polygonal) {
                return GeoJson.write(overlay(thiz, that, OverlayNG.INTERSECTION));
            }
            return Value.error(ERROR_OVERLAY_NOT_APPLICABLE);
        });
    }

    @Function(docs = """
            ```difference(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Returns the part of an area or a line that is not in another area.

            **Inputs:**

            - `thisGeometry`: A polygon, multi polygon, line or multi line in GeoJSON format.
            - `thatGeometry`: A polygon or a multi polygon in GeoJSON format.

            **Output:**

            - Returns a `Polygon` or a `MultiPolygon` for an area, a `LineString` or a `MultiLineString` for a line.
            - Returns an error if `thatGeometry` is no area, and for points and geometry collections.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon1 = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var polygon2 = { "type": "Polygon", "coordinates": [[[5,5], [15,5], [15,15], [5,15], [5,5]]] };
                geo.area(geo.difference(polygon1, polygon2)) == 75;
            ```

            **Notes:**

            - Positions where edges cross are computed and rounded. Compare the result of an overlay with its inputs only with a margin of 0.000001 degrees.
            - The parts of a line along the edge of an area do not belong to the difference.
            """)
    public static Value difference(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return withGeometries(thisGeometry, thatGeometry, (thiz, that) -> {
            if (isLineOrArea(thiz) && that instanceof Polygonal) {
                return GeoJson.write(overlay(thiz, that, OverlayNG.DIFFERENCE));
            }
            return Value.error(ERROR_OVERLAY_NOT_APPLICABLE);
        });
    }

    @Function(docs = """
            ```symDifference(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Returns the parts of two areas that are in only one of them.

            **Inputs:**

            - `thisGeometry`: A `Polygon` or a `MultiPolygon` in GeoJSON format.
            - `thatGeometry`: Another `Polygon` or `MultiPolygon` in GeoJSON format.

            **Output:**

            - Returns a `Polygon` or a `MultiPolygon`.
            - Returns an error for geometries of other kinds.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon1 = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                var polygon2 = { "type": "Polygon", "coordinates": [[[5,5], [15,5], [15,15], [5,15], [5,5]]] };
                geo.area(geo.symDifference(polygon1, polygon2)) == 150;
            ```

            **Notes:**

            - Results consist of areas. Where areas only meet in an edge or a corner, they share no area.
            - Positions where edges cross are computed and rounded. Compare the result of an overlay with its inputs only with a margin of 0.000001 degrees.
            """)
    public static Value symDifference(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return withGeometries(thisGeometry, thatGeometry, (thiz, that) -> {
            if (thiz instanceof Polygonal && that instanceof Polygonal) {
                return GeoJson.write(overlay(thiz, that, OverlayNG.SYMDIFFERENCE));
            }
            return Value.error(ERROR_OVERLAY_NOT_APPLICABLE);
        });
    }

    @Function(docs = """
            ```distance(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Returns the shortest planar distance of two geometries in degrees.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns the distance.
            - Returns an error if a geometry is empty or has an empty member.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point1 = { "type": "Point", "coordinates": [0, 0] };
                var point2 = { "type": "Point", "coordinates": [3, 4] };
                geo.distance(point1, point2) == 5.0;
            ```

            **Notes:**

            - A degree of longitude is shorter than a degree of latitude away from the equator. Use `geodesicDistance` for meters.
            - Geometries whose numbers of positions multiply to more than 1,000,000 are an error.
            """)
    public static Value distance(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return withinDistanceWork(thisGeometry, thatGeometry, (thiz, that) -> Value.of(thiz.distance(that)));
    }

    @Function(docs = """
            ```geodesicDistance(GEOMETRY thisGeometry, GEOMETRY thatGeometry)```:
            Returns the shortest geodesic distance between a point and a geometry in meters.

            **Inputs:**

            - `thisGeometry`: A geometry object in GeoJSON format.
            - `thatGeometry`: Another geometry object in GeoJSON format.

            **Output:**

            - Returns the distance in meters.
            - Returns an error if a geometry is empty or has an empty member, or if no argument is a `Point`.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point1 = { "type": "Point", "coordinates": [0, 0] };
                var point2 = { "type": "Point", "coordinates": [0.001, 0.001] };
                geo.geodesicDistance(point1, point2) <= 157.25;
            ```

            **Notes:**

            - One argument must be a `Point`. The other can be any geometry.
            - Edges are straight in longitude and latitude, as in GeoJSON (RFC 7946). The distance is measured on the WGS 84 ellipsoid to the nearest position of any edge, also across the antimeridian and the poles.
            - The distance is 0 if the point is on the geometry or in its area.
            - A search that takes more than 500,000 distance measurements is an error. A geometry with many long edges can reach this limit.
            """)
    public static Value geodesicDistance(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return withGeometries(thisGeometry, thatGeometry, GeodesicDistance::between);
    }

    @Function(docs = """
            ```length(GEOMETRY geometry)```:
            Returns the planar length of lines or the perimeter of polygons in degrees.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns the length. It is 0 for points.

            **Example:**

            ```sapl
            policy "example"
            permit
                var line = { "type": "LineString", "coordinates": [[0,0], [0,10], [10,10], [10,0], [0,0]] };
                geo.length(line) == 40.0;
            ```
            """)
    public static Value length(ObjectValue geometry) {
        return withGeometry(geometry, parsed -> Value.of(parsed.getLength()));
    }

    @Function(docs = """
            ```area(GEOMETRY geometry)```:
            Returns the planar area of polygons in square degrees.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns the area. It is 0 for points and lines.

            **Example:**

            ```sapl
            policy "example"
            permit
                var polygon = { "type": "Polygon", "coordinates": [[[0,0], [10,0], [10,10], [0,10], [0,0]]] };
                geo.area(polygon) == 100.0;
            ```
            """)
    public static Value area(ObjectValue geometry) {
        return withGeometry(geometry, parsed -> Value.of(parsed.getArea()));
    }

    @Function(docs = """
            ```subset(GEOMETRYCOLLECTION thisGeometryCollection, GEOMETRYCOLLECTION thatGeometryCollection)```:
            Tests whether every member of a collection is a member of another collection.

            **Inputs:**

            - `thisGeometryCollection`: A geometry collection in GeoJSON format.
            - `thatGeometryCollection`: Another geometry collection in GeoJSON format.

            **Output:**

            - Returns `true` if each member of `thisGeometryCollection` equals a member of `thatGeometryCollection`.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var collection1 = { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [0, 0] }
                ] };
                var collection2 = { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [1, 1] },
                    { "type": "Point", "coordinates": [0, 0] }
                ] };
                geo.subset(collection1, collection2) == true;
            ```

            **Notes:**

            - Geometries are equal if they cover the same points, whatever the order of their vertices. Empty geometries equal none.
            - A `GeometryCollection` as a member is an error.
            - More than 1,000,000 pairs of members are an error.
            """)
    public static Value subset(ObjectValue thisGeometryCollection, ObjectValue thatGeometryCollection) {
        return comparedMembers(thisGeometryCollection, thatGeometryCollection,
                (thiz, that) -> thiz.stream().allMatch(member -> isMember(member, that)));
    }

    @Function(docs = """
            ```atLeastOneMemberOf(GEOMETRYCOLLECTION thisGeometryCollection, GEOMETRYCOLLECTION thatGeometryCollection)```:
            Tests whether two collections have a member in common.

            **Inputs:**

            - `thisGeometryCollection`: A geometry collection in GeoJSON format.
            - `thatGeometryCollection`: Another geometry collection in GeoJSON format.

            **Output:**

            - Returns `true` if a member of `thisGeometryCollection` equals a member of `thatGeometryCollection`.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var collection1 = { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [0, 0] }
                ] };
                var collection2 = { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [1, 1] },
                    { "type": "Point", "coordinates": [0, 0] }
                ] };
                geo.atLeastOneMemberOf(collection1, collection2) == true;
            ```

            **Notes:**

            - Geometries are equal if they cover the same points, whatever the order of their vertices. Empty geometries equal none.
            - A `GeometryCollection` as a member is an error.
            - More than 1,000,000 pairs of members are an error.
            """)
    public static Value atLeastOneMemberOf(ObjectValue thisGeometryCollection, ObjectValue thatGeometryCollection) {
        return comparedMembers(thisGeometryCollection, thatGeometryCollection,
                (thiz, that) -> thiz.stream().anyMatch(member -> isMember(member, that)));
    }

    @Function(docs = """
            ```bagSize(GEOMETRYCOLLECTION geometryCollection)```:
            Returns the number of members of a collection.

            **Inputs:**

            - `geometryCollection`: A geometry collection in GeoJSON format.

            **Output:**

            - Returns the number of members. It is 1 for a `Point`, a `LineString` or a `Polygon`.

            **Example:**

            ```sapl
            policy "example"
            permit
                var collection = { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [0, 0] },
                    { "type": "Point", "coordinates": [1, 1] }
                ] };
                geo.bagSize(collection) == 2;
            ```

            **Notes:**

            - A collection in a collection is one member.
            """)
    public static Value bagSize(ObjectValue geometryCollection) {
        return withGeometry(geometryCollection, parsed -> Value.of(parsed.getNumGeometries()));
    }

    @Function(docs = """
            ```oneAndOnly(GEOMETRYCOLLECTION geometryCollection)```:
            Returns the only member of a collection.

            **Inputs:**

            - `geometryCollection`: A geometry collection in GeoJSON format.

            **Output:**

            - Returns the member if the collection has exactly one.
            - Returns an error otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var collection = { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [0, 0] }
                ] };
                geo.oneAndOnly(collection) == { "type": "Point", "coordinates": [0, 0] };
            ```
            """)
    public static Value oneAndOnly(ObjectValue geometryCollection) {
        return withGeometry(geometryCollection,
                parsed -> parsed instanceof GeometryCollection && parsed.getNumGeometries() == 1
                        ? GeoJson.write(parsed.getGeometryN(0))
                        : Value.error(ERROR_INCORRECT_NUMBER_OF_GEOMETRIES));
    }

    @Function(docs = """
            ```geometryIsIn(GEOMETRY geometry, GEOMETRYCOLLECTION geometryCollection)```:
            Tests whether a geometry is a member of a collection.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.
            - `geometryCollection`: A geometry collection in GeoJSON format.

            **Output:**

            - Returns `true` if the geometry equals a member of the collection.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point = { "type": "Point", "coordinates": [0, 0] };
                var collection = { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [0, 0] }
                ] };
                geo.geometryIsIn(point, collection) == true;
            ```

            **Notes:**

            - Geometries are equal if they cover the same points, whatever the order of their vertices. Empty geometries equal none.
            - A `GeometryCollection` as a member is an error.
            """)
    public static Value geometryIsIn(ObjectValue geometry, ObjectValue geometryCollection) {
        return withGeometries(geometry, geometryCollection, (parsed, collection) -> {
            if (!(collection instanceof GeometryCollection)) {
                return Value.error(ERROR_NOT_A_GEOMETRY_COLLECTION);
            }
            return compared(List.of(parsed), membersOf(collection), (thiz, that) -> isMember(thiz.getFirst(), that));
        });
    }

    @Function(docs = """
            ```geometryBag(GEOMETRY... geometries)```:
            Combines geometries into a geometry collection.

            **Inputs:**

            - `geometries`: Any number of geometry objects in GeoJSON format.

            **Output:**

            - Returns a geometry collection of the geometries.

            **Example:**

            ```sapl
            policy "example"
            permit
                var point1 = { "type": "Point", "coordinates": [0, 0] };
                var point2 = { "type": "Point", "coordinates": [1, 1] };
                geo.geometryBag(point1, point2) == { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [0, 0] },
                    { "type": "Point", "coordinates": [1, 1] }
                ] };
            ```
            """)
    public static Value geometryBag(ObjectValue... geometries) {
        return withAllGeometries(geometries,
                members -> GeoJson.write(FACTORY.createGeometryCollection(members.toArray(Geometry[]::new))));
    }

    @Function(docs = """
            ```flattenGeometryBag(ARRAY geometriesArray)```:
            Combines an array of geometries into a geometry collection.

            **Inputs:**

            - `geometriesArray`: An array of geometry objects in GeoJSON format.

            **Output:**

            - Returns a geometry collection of the geometries.
            - Returns an error if the array has too many elements.

            **Example:**

            ```sapl
            policy "example"
            permit
                var geometries = [
                    { "type": "Point", "coordinates": [0, 0] },
                    { "type": "Point", "coordinates": [1, 1] }
                ];
                geo.flattenGeometryBag(geometries) == { "type": "GeometryCollection", "geometries": [
                    { "type": "Point", "coordinates": [0, 0] },
                    { "type": "Point", "coordinates": [1, 1] }
                ] };
            ```
            """)
    public static Value flattenGeometryBag(ArrayValue geometriesArray) {
        val geometries = new ObjectValue[geometriesArray.size()];
        for (int i = 0; i < geometries.length; i++) {
            if (!(geometriesArray.get(i) instanceof ObjectValue geometry)) {
                return Value.error(GeoJson.ERROR_INVALID_GEOJSON);
            }
            geometries[i] = geometry;
        }
        return geometryBag(geometries);
    }

    @Function(docs = """
            ```milesToMeter(NUMBER value)```:
            Converts international miles to meters.

            **Inputs:**

            - `value`: A distance in miles.

            **Output:**

            - Returns the distance in meters.

            **Example:**

            ```sapl
            policy "example"
            permit
                geo.milesToMeter(1) == 1609.344;
            ```

            **Notes:**

            - A mile is exactly 1609.344 meters.
            """)
    public static Value milesToMeter(NumberValue value) {
        return Value.of(value.value().doubleValue() * METERS_PER_MILE);
    }

    @Function(docs = """
            ```yardToMeter(NUMBER value)```:
            Converts international yards to meters.

            **Inputs:**

            - `value`: A distance in yards.

            **Output:**

            - Returns the distance in meters.

            **Example:**

            ```sapl
            policy "example"
            permit
                geo.yardToMeter(1) == 0.9144;
            ```

            **Notes:**

            - A yard is exactly 0.9144 meters.
            """)
    public static Value yardToMeter(NumberValue value) {
        return Value.of(value.value().doubleValue() * METERS_PER_YARD);
    }

    @Function(docs = """
            ```degreeToMeter(NUMBER value)```:
            Converts degrees of a great circle to meters.

            **Inputs:**

            - `value`: A distance in degrees.

            **Output:**

            - Returns the distance in meters.

            **Example:**

            ```sapl
            policy "example"
            permit
                geo.degreeToMeter(1) > 111000;
            ```

            **Notes:**

            - Takes the earth as a sphere with a radius of 6371.0087714 kilometers. A degree of longitude is shorter away from the equator.
            """)
    public static Value degreeToMeter(NumberValue value) {
        return Value.of(value.value().doubleValue() * METERS_PER_DEGREE);
    }

    @Function(docs = """
            ```kmlToGeoJSON(TEXT kml)```:
            Converts the geometries of a KML document to GeoJSON.

            **Inputs:**

            - `kml`: A KML document.

            **Output:**

            - Returns the geometry, or a `GeometryCollection` of several geometries.

            **Example:**

            ```sapl
            policy "example"
            permit
                var kmlData = "<kml><Placemark><Point><coordinates>10,20</coordinates></Point></Placemark></kml>";
                geo.kmlToGeoJSON(kmlData) == { "type": "Point", "coordinates": [10, 20] };
            ```

            **Notes:**

            - No external entity or schema is fetched. A third ordinate is ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90.
            """)
    public static Value kmlToGeoJSON(TextValue kml) {
        return markupToGeoJson(kml, KML_CONFIG, ERROR_FAILED_TO_PARSE_KML, ERROR_NO_GEOMETRIES_IN_KML);
    }

    @Function(docs = """
            ```wktToGeoJSON(TEXT wkt)```:
            Converts WKT to GeoJSON. The first ordinate is the longitude.

            **Inputs:**

            - `wkt`: A geometry in Well-Known Text (WKT).

            **Output:**

            - Returns the geometry.

            **Example:**

            ```sapl
            policy "example"
            permit
                var wktData = "POINT(10 20)";
                geo.wktToGeoJSON(wktData) == { "type": "Point", "coordinates": [10, 20] };
            ```

            **Notes:**

            - `POINT`, `LINESTRING`, `POLYGON`, `MULTIPOINT`, `MULTILINESTRING`, `MULTIPOLYGON` and `GEOMETRYCOLLECTION` are read. `LINEARRING` and a reference system prefix are errors.
            - A third and fourth ordinate need a tag such as in `POINT Z (1 2 3)`. They are ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90. Rings must be closed and have at least four positions. Empty points are errors, and so are empty members of a multi geometry.
            """)
    public static Value wktToGeoJSON(TextValue wkt) {
        return readWkt(wkt, false);
    }

    @Function(docs = """
            ```wktToGeoJSON(TEXT wkt, BOOLEAN swapAxes)```:
            Converts WKT to GeoJSON, with the latitude first if `swapAxes` is `true`.

            **Inputs:**

            - `wkt`: A geometry in Well-Known Text (WKT).
            - `swapAxes`: `true` if the first ordinate is the latitude, `false` if it is the longitude.

            **Output:**

            - Returns the geometry. Its first ordinate is always the longitude.

            **Example:**

            ```sapl
            policy "example"
            permit
                var wktData = "POINT(20 10)";
                geo.wktToGeoJSON(wktData, true) == { "type": "Point", "coordinates": [10, 20] };
            ```

            **Notes:**

            - `POINT`, `LINESTRING`, `POLYGON`, `MULTIPOINT`, `MULTILINESTRING`, `MULTIPOLYGON` and `GEOMETRYCOLLECTION` are read. `LINEARRING` and a reference system prefix are errors.
            - A third and fourth ordinate need a tag such as in `POINT Z (1 2 3)`. They are ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90. Rings must be closed and have at least four positions. Empty points are errors, and so are empty members of a multi geometry.
            """)
    public static Value wktToGeoJSON(TextValue wkt, BooleanValue swapAxes) {
        return readWkt(wkt, swapAxes.value());
    }

    @Function(docs = """
            ```gml3ToGeoJSON(TEXT gml)```:
            Converts the geometries of a GML 3 document to GeoJSON.

            **Inputs:**

            - `gml`: A GML 3 document.

            **Output:**

            - Returns the geometry, or a `GeometryCollection` of several geometries.

            **Example:**

            ```sapl
            policy "example"
            permit
                var gmlData = "<gml:Point xmlns:gml='http://www.opengis.net/gml'><gml:coordinates>10,20</gml:coordinates></gml:Point>";
                geo.gml3ToGeoJSON(gmlData) == { "type": "Point", "coordinates": [10, 20] };
            ```

            **Notes:**

            - No external entity or schema is fetched. A third ordinate is ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90.
            """)
    public static Value gml3ToGeoJSON(TextValue gml) {
        return markupToGeoJson(gml, GML3_CONFIG, ERROR_FAILED_TO_PARSE_GML, ERROR_NO_GEOMETRIES_IN_GML);
    }

    @Function(docs = """
            ```gml2ToGeoJSON(TEXT gml)```:
            Converts the geometries of a GML 2 document to GeoJSON.

            **Inputs:**

            - `gml`: A GML 2 document.

            **Output:**

            - Returns the geometry, or a `GeometryCollection` of several geometries.

            **Example:**

            ```sapl
            policy "example"
            permit
                var gmlData = "<gml:Point xmlns:gml='http://www.opengis.net/gml'><gml:coordinates>10,20</gml:coordinates></gml:Point>";
                geo.gml2ToGeoJSON(gmlData) == { "type": "Point", "coordinates": [10, 20] };
            ```

            **Notes:**

            - No external entity or schema is fetched. A third ordinate is ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90.
            """)
    public static Value gml2ToGeoJSON(TextValue gml) {
        return markupToGeoJson(gml, GML2_CONFIG, ERROR_FAILED_TO_PARSE_GML, ERROR_NO_GEOMETRIES_IN_GML);
    }

    @FunctionalInterface
    private interface GeometryOperation<T> {
        Value apply(T geometry);
    }

    private static Value withGeometry(ObjectValue geoJson, GeometryOperation<Geometry> operation) {
        val parsed = GeoJson.read(geoJson);
        if (parsed.error() != null) {
            return parsed.error();
        }
        try {
            return operation.apply(parsed.geometry());
        } catch (Exception e) {
            return Value.error(ERROR_OPERATION_FAILED);
        }
    }

    private static Value withGeometries(ObjectValue thisGeometry, ObjectValue thatGeometry,
            BiFunction<Geometry, Geometry, Value> operation) {
        return withGeometry(thisGeometry, thiz -> withGeometry(thatGeometry, that -> operation.apply(thiz, that)));
    }

    private static Value withAllGeometries(ObjectValue[] geoJsons, GeometryOperation<List<Geometry>> operation) {
        if (geoJsons.length > GeoJson.MAX_GEOMETRY_COUNT) {
            return GeoJson.tooComplex();
        }
        val geometries = new ArrayList<Geometry>(geoJsons.length);
        var vertices   = 0L;
        for (val geoJson : geoJsons) {
            val parsed = GeoJson.read(geoJson);
            if (parsed.error() != null) {
                return parsed.error();
            }
            vertices += parsed.geometry().getNumPoints();
            if (vertices > GeoJson.MAX_GEOMETRY_VERTICES) {
                return GeoJson.tooComplex();
            }
            geometries.add(parsed.geometry());
        }
        try {
            return operation.apply(geometries);
        } catch (Exception e) {
            return Value.error(ERROR_OPERATION_FAILED);
        }
    }

    private static Value related(ObjectValue thisGeometry, ObjectValue thatGeometry,
            BiPredicate<Geometry, Geometry> relation) {
        return withGeometries(thisGeometry, thatGeometry, (thiz, that) -> Value.of(relation.test(thiz, that)));
    }

    private static Value relatedWithoutCollections(ObjectValue thisGeometry, ObjectValue thatGeometry,
            BiPredicate<Geometry, Geometry> relation) {
        return withGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> GeoJson.isMixedCollection(thiz) || GeoJson.isMixedCollection(that)
                        ? Value.error(ERROR_NOT_APPLICABLE_TO_COLLECTION)
                        : Value.of(relation.test(thiz, that)));
    }

    private static Value comparedParts(ObjectValue thisGeometry, ObjectValue thatGeometry,
            BiPredicate<List<Geometry>, List<Geometry>> relation) {
        return withGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> comparedWithinBounds(GeometryRelations.partsOf(thiz), GeometryRelations.partsOf(that),
                        relation));
    }

    private static Value comparedMembers(ObjectValue thisGeometryCollection, ObjectValue thatGeometryCollection,
            BiPredicate<List<Geometry>, List<Geometry>> relation) {
        return withGeometries(thisGeometryCollection, thatGeometryCollection,
                (thiz, that) -> compared(membersOf(thiz), membersOf(that), relation));
    }

    private static Value compared(List<Geometry> members, List<Geometry> others,
            BiPredicate<List<Geometry>, List<Geometry>> relation) {
        if (Stream.concat(members.stream(), others.stream()).anyMatch(GeoJson::isMixedCollection)) {
            return Value.error(ERROR_NOT_APPLICABLE_TO_COLLECTION);
        }
        return comparedWithinBounds(members, others, relation);
    }

    private static Value comparedWithinBounds(List<Geometry> members, List<Geometry> others,
            BiPredicate<List<Geometry>, List<Geometry>> relation) {
        if ((long) members.size() * others.size() > MAX_PAIRWISE_COMPARISONS) {
            return Value.error(ERROR_TOO_MANY_COMPARISONS.formatted(MAX_PAIRWISE_COMPARISONS));
        }
        return Value.of(relation.test(members, others));
    }

    private static Value withinDistanceWork(ObjectValue thisGeometry, ObjectValue thatGeometry,
            BiFunction<Geometry, Geometry, Value> measurement) {
        return withGeometries(thisGeometry, thatGeometry, (thiz, that) -> {
            if (GeodesicDistance.hasEmptyMember(thiz) || GeodesicDistance.hasEmptyMember(that)) {
                return Value.error(GeodesicDistance.ERROR_EMPTY_DISTANCE);
            }
            if ((long) thiz.getNumPoints() * that.getNumPoints() > MAX_PAIRWISE_COMPARISONS) {
                return Value.error(ERROR_DISTANCE_COMPARISON_LIMIT.formatted(MAX_PAIRWISE_COMPARISONS));
            }
            return measurement.apply(thiz, that);
        });
    }

    private static Value isAtMost(Value distance, double limit) {
        return distance instanceof NumberValue(var meters) ? Value.of(meters.doubleValue() <= limit) : distance;
    }

    private static boolean isLineOrArea(Geometry geometry) {
        return geometry instanceof Lineal || geometry instanceof Polygonal;
    }

    private static boolean isMember(Geometry geometry, List<Geometry> members) {
        return members.stream().anyMatch(member -> GeometryRelations.areEqual(geometry, member));
    }

    private static List<Geometry> membersOf(Geometry geometry) {
        return IntStream.range(0, geometry.getNumGeometries()).mapToObj(geometry::getGeometryN).toList();
    }

    /**
     * Overlays two areas, or a line and an area. The result has the lower of their
     * dimensions.
     */
    private static Geometry overlay(Geometry thisGeometry, Geometry thatGeometry, int operation) {
        val result = OverlayNGRobust.overlay(thisGeometry, thatGeometry, operation);
        if (thisGeometry instanceof Polygonal && thatGeometry instanceof Polygonal) {
            val polygons = PolygonExtracter.getPolygons(result);
            return polygons.isEmpty() ? FACTORY.createPolygon() : FACTORY.buildGeometry(polygons);
        }
        val lines = LineStringExtracter.getLines(result);
        return lines.isEmpty() ? FACTORY.createLineString() : FACTORY.buildGeometry(lines);
    }

    private static Value readWkt(TextValue wkt, boolean swapAxes) {
        val parsed = WellKnownText.read(wkt.value(), swapAxes);
        return parsed.error() == null ? GeoJson.write(parsed.geometry()) : parsed.error();
    }

    /**
     * Resolves external entities and schema references against a fixed allowlist
     * of the XML Schema documents geotools bundles on the classpath for KML/GML
     * parsing, and resolves nothing else. This closes the XXE and external-entity
     * SSRF vector on caller-supplied documents: any entity or schema the document
     * declares is mapped to a bundled local resource if and only if it matches the
     * allowlist, otherwise resolution is rejected by throwing so nothing is ever
     * fetched. The resolver never returns
     * {@code null} for a non-null system identifier, because per the SAX
     * EntityResolver contract {@code null} tells the parser to fetch the URI
     * itself. An attacker-controlled URI such as
     * {@code http://169.254.169.254/x.xsd} or {@code file:///etc/passwd} is never
     * fetched regardless of its suffix, and resolution fails closed.
     * <p>
     * Geotools loads its own bundled schemas through its internal schema index
     * rather than through this resolver, so in normal operation the allowlist
     * branch is not exercised by legitimate documents. It exists to keep local
     * schema resolution available without ever permitting a remote or arbitrary
     * local fetch.
     * <p>
     * Implements {@link EntityResolver2} because geotools' parser consults the
     * four-argument resolution path; a plain {@code EntityResolver} is bypassed
     * for general external entities.
     */
    private static final class SchemaOnlyEntityResolver implements EntityResolver2 {

        private static final SchemaOnlyEntityResolver INSTANCE = new SchemaOnlyEntityResolver();

        private static final InputSource EMPTY_SOURCE = new InputSource(new StringReader(""));

        static final String ERROR_EXTERNAL_REFERENCE_BLOCKED = "External XML reference blocked (geo functions perform no I/O): %s.";

        // Bundled, classpath-local schema resources geotools ships for KML/GML.
        // Resolution is restricted to exactly these. Nothing else is fetched.
        private static final List<String> ALLOWED_LOCAL_SCHEMA_RESOURCES = List.of("org/geotools/kml/v22/ogckml22.xsd",
                "org/geotools/kml/kml21.xsd", "org/geotools/gml3/gml.xsd", "org/geotools/gml2/feature.xsd");

        @Override
        public InputSource getExternalSubset(String name, String baseUri) {
            return EMPTY_SOURCE;
        }

        @Override
        public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            return resolveEntity(null, publicId, null, systemId);
        }

        @Override
        public InputSource resolveEntity(String name, String publicId, String baseUri, String systemId)
                throws SAXException {
            if (systemId == null) {
                return EMPTY_SOURCE;
            }
            val resolved = resolveSystemId(baseUri, systemId);
            // Fail closed: a non-bundled reference is rejected (throws), so geotools never
            // fetches it.
            return bundledLocalSchema(resolved)
                    .orElseThrow(() -> new SAXException(ERROR_EXTERNAL_REFERENCE_BLOCKED.formatted(systemId)));
        }

        private static Optional<InputSource> bundledLocalSchema(String resolved) {
            val path = resolved.split("[?#]", 2)[0];
            return ALLOWED_LOCAL_SCHEMA_RESOURCES.stream().filter(path::endsWith)
                    .map(resource -> GeographicFunctionLibrary.class.getClassLoader().getResource(resource))
                    .filter(url -> url != null && path.equals(url.toString())).findFirst()
                    .map(url -> new InputSource(url.toString()));
        }

        private static String resolveSystemId(String baseUri, String systemId) {
            try {
                return baseUri == null ? URI.create(systemId).toString()
                        : URI.create(baseUri).resolve(systemId).toString();
            } catch (RuntimeException e) {
                return systemId;
            }
        }
    }

    private static Parser hardenedParser(Configuration configuration) {
        val parser = new Parser(configuration);
        parser.setEntityResolver(SchemaOnlyEntityResolver.INSTANCE);
        return parser;
    }

    private static Value markupToGeoJson(TextValue markup, Configuration configuration, String malformed,
            String withoutGeometries) {
        if (GeoJson.exceedsInputBound(markup.value())) {
            return GeoJson.tooLarge();
        }
        try {
            val geometries = collect(hardenedParser(configuration).parse(new StringReader(markup.value())));
            if (geometries.isEmpty()) {
                return Value.error(withoutGeometries);
            }
            if (!geometries.stream().allMatch(GeoJson::isWellFormed)) {
                return Value.error(malformed);
            }
            return GeoJson.write(geometries.size() == 1 ? geometries.getFirst()
                    : FACTORY.createGeometryCollection(geometries.toArray(Geometry[]::new)));
        } catch (IOException | SAXException | ParserConfigurationException | RuntimeException e) {
            return Value.error(malformed);
        }
    }

    private static List<Geometry> collect(Object o) {
        if (o instanceof Feature feature) {
            return collectGeometries(feature);
        } else if (o instanceof FeatureCollection<?, ?> featureCollection) {
            return collectGeometries(featureCollection);
        } else if (o instanceof List<?> featureList) {
            return collectGeometries(featureList);
        } else if (o instanceof Geometry geometry) {
            return List.of(geometry);
        }
        return List.of();
    }

    private static List<Geometry> collectGeometries(List<?> featureList) {
        var geometries = new ArrayList<Geometry>();
        for (var feature : featureList) {
            geometries.addAll(collect(feature));
        }
        return geometries;
    }

    private static List<Geometry> collectGeometries(FeatureCollection<?, ?> featureCollection) {
        var geometries = new ArrayList<Geometry>();
        try (var features = featureCollection.features()) {
            while (features.hasNext()) {
                geometries.addAll(collect(features.next()));
            }
        }
        return geometries;
    }

    private static List<Geometry> collectGeometries(Feature feature) {
        var geometries = new ArrayList<Geometry>();
        for (Property property : feature.getProperties()) {
            geometries.addAll(collect(property.getValue()));
        }
        return geometries;
    }
}
