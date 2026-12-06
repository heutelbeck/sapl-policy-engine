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
import io.sapl.functions.geo.GeoJson.ParsedGeometry;
import lombok.val;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.Puntal;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static io.sapl.functions.geo.SpatialRelation.CONTAINS;
import static io.sapl.functions.geo.SpatialRelation.COVERS;
import static io.sapl.functions.geo.SpatialRelation.CROSSES;
import static io.sapl.functions.geo.SpatialRelation.EQUALS;
import static io.sapl.functions.geo.SpatialRelation.INTERSECTS;
import static io.sapl.functions.geo.SpatialRelation.OVERLAPS;
import static io.sapl.functions.geo.SpatialRelation.TOUCHES;

@FunctionLibrary(name = "geo", description = GeographicFunctionLibrary.DESCRIPTION, libraryDocumentation = GeographicFunctionLibrary.DOCUMENTATION)
public class GeographicFunctionLibrary {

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
            - Positions are rounded to eight decimals, about one millimeter, when they are read and when they are written. A geometry is valid if it is valid after that, which some areas of less than 1 meter are not. Lengths, widths and distances are not rounded.

            ## Model

            - Edges are straight in longitude and latitude. Between the same two positions, the shortest path on the ground can be kilometers away for edges of hundreds of kilometers. Use more positions for long edges.
            - All relations, measures and operations are planar in degrees, except `geodesicDistance` and `isWithinGeodesicDistance`, which measure in meters.
            - Geometries that cross the antimeridian must be split there. An area around a pole needs an edge along latitude 90 or -90.
            - Relations are decided on the rounded positions. They are exact where positions, edges and their crossings are at least 0.00000001 degrees apart. Where the decision depends on less, the answer can be that for a geometry that is that close, and PDP implementations can differ. Whether lines run along each other or along an edge, and whether areas share an edge, depends on less. Do not rely on it, for example on `covers`, `overlaps` or `touches` for such geometries. Parts of an area that are narrower than that count or do not count in overlays.
            - Measures and geodesic distances can differ in the last digits between PDP implementations, buffers by 1 percent of their width and by 0.00000001 degrees, overlays by 0.0000005 degrees.

            ## Formats

            - `wktToGeoJSON`, `kmlToGeoJSON`, `gmlToGeoJSON` read text. Several geometries of a document are a `GeometryCollection` in their order. Anything that cannot be read inside a geometry is an error for the whole document, so no geometry is lost.
            - KML is always longitude, then latitude. KML 2.0 to 2.3 is read: `Point`, `LineString`, `LinearRing`, `Polygon` and `MultiGeometry` of the placemarks. A `MultiGeometry` of polygons is a `MultiPolygon` if that is valid, else, for example if they share an edge, a `GeometryCollection`. `Model`, `Track`, `MultiTrack`, `NetworkLink` and geometries outside of placemarks are errors.
            - GML 2 and 3 are read: `Point`, `LineString`, `LinearRing`, `Polygon`, `Curve` with `LineStringSegment`, `Surface` and `PolyhedralSurface` with `patches` of `PolygonPatch`, and the `Multi` kinds of these. A surface of several patches is the area of them, a `Polygon` or a `MultiPolygon`, so that the edges between patches are not edges of it. Other patches, the `polygonPatches` of GML 3.1 and patches that are not valid are errors. Arcs and other curved edges, oriented and composite geometries, solids and grids are errors, with or without content. Convert them to lines and polygons where the document enters, before it gets to the PDP. Errors are also `additionalObjects` of WFS, which are no part of the answer.
            - A reference by `xlink:href` is never followed. It is an error if it is to a geometry of the document, or on any element of GML, other than its metadata, to what is not in the document.
            - Positions outside of a geometry that is read are an error, whatever their namespace. In KML, so are elements with the name of a geometry.
            - A geometry of KML or GML without any content is left out if the document has another one.
            - The reference system of a GML geometry is its `srsName`, else that of the geometry around it or of the bounds of its feature. Without any, it is longitude and latitude on WGS 84. A feature with several bounds is an error if a geometry would take over theirs.
            - Reference systems are 4326, 4258, 3857, 25828 to 25838, 32601 to 32660 and 32701 to 32760 of EPSG, 4979 and 4937 as the first two with heights, CRS84, and `urn:adv:crs:ETRS89_UTM31` to `ETRS89_UTM33`. One of them may be the horizontal part of a compound such as `EPSG:25832+7837`, `urn:ogc:def:crs,crs:EPSG::25832,crs:EPSG::7837` or `urn:adv:crs:ETRS89_UTM32*DE_DHHN2016_NH`. Heights are ignored. ETRS89 is taken as WGS 84, which is off by less than a meter. Any other is an error, and so is a name of more than 200 characters.
            - A list of positions has as many ordinates for each position as `srsDimension` or else the reference system says. A `srsDimension` around another `srsName` must be the dimension of that reference system, else positions are errors.
            - `urn:ogc:def:crs:EPSG::4326` and `http://www.opengis.net/def/crs/EPSG/0/4326` mean latitude first, and the same holds for 4258, 4979 and 4937. `EPSG:4326` and `http://www.opengis.net/gml/srs/epsg.xml#4326` do not state an order, so that they and the same forms of the other three are an error without `swapAxes`. With `swapAxes`, they have the longitude first if it is `false` and the latitude first if it is `true`. All others have east first, and `swapAxes` puts the first two ordinates in the other order.
            - Ordinates out of the range of their reference system are errors: eastings from 0 to 1,000,000 and northings from 0 to 10,000,000 in UTM.

            ## Geofences

            - `covers` and `coveredBy` include the edge of the fence. `contains` and `within` exclude it: a position on the edge is not in the fence, and a line that only runs along the edge is not either. `intersects` is `true` and `disjoint` is `false` on the edge, where distances are 0.
            - A position of another kind than `Point` can satisfy a condition with a part of it. `intersects`, `isWithinDistance` and `isWithinGeodesicDistance` are `true` if the nearest part of a line, an area or a collection is near enough. A policy that gets positions from a subscription checks that `type` is `"Point"`.
            - Hostile or broken geometries are errors. An error in a policy that denies in a fence makes that policy indeterminate. Combine it with an algorithm in which errors propagate, or write a policy that permits outside of the fence instead, so that an error does not permit.
            - In a policy that denies in a fence, use `intersects`, so that its edge and every part of a geometry count.
            - In `intersects`, `disjoint`, `within`, `contains`, `covers` and `coveredBy` the members of a `GeometryCollection` count on their own. A collection of areas is a list of fences.
            - An empty geometry, or one with an empty member, is an error in all relations but `equalsExact`, in distances and in `subset`. Empty geometries are equal to no member in `geometryIsIn` and `atLeastOneMemberOf`. Use `isEmpty` to find out whether a geometry is empty.
            - To check that a geometry lies in a fence, use `covers`. The area of what is left of it outside of the fence says nothing about lines and points, whose area is 0, and neither does `isEmpty` of a geometry that is refused.
            - A geometry that is not valid, such as an area whose edges cross or a line without two distinct positions, is an error in all relations, distances, overlays and comparisons of members, and in `area`, `centroid`, `buffer` and `convexHull`. Nothing is repaired. Check fences with `isValid`.

            ## Limits

            Geometries can come from authorization subscriptions and attributes. Every limit is an error when exceeded:

            - Text in WKT, KML or GML has at most 4 MB.
            - A geometry has at most 100,000 positions and 50,000 members, and collections nest at most 128 levels deep.
            - At most 1,000,000 pairs of members are compared, and planar distances take geometries whose numbers of positions multiply to at most 1,000,000.
            - Comparisons take at most 200,000,000 steps. Locating a point takes a step for each position of the other geometry. Pairs of edges whose bounding rectangles meet, and the positions of two areas whose edges may meet, take 200 steps each. The edges of one geometry count among themselves in comparisons of two lines, where a pair takes twice as many steps, and of two areas, where each pair of edges that overlap from west to east takes a step more. Lines are compared with areas in pieces of 50 edges, of which each that touches an edge of the area takes two steps for each position of the area. Geometries whose bounding rectangles do not meet take none.
            - An overlay takes at most 1,000,000 pairs of edges whose bounding rectangles meet, and 50,000 pairs that cross. A buffer takes at most 21,000 edges and points, 50,000 pairs that meet and 2,500 that cross. In both, at most 50,000,000 pairs of a ring or line and an edge overlap from south to north.
            - A result has at most 100,000 positions and 50,000 members. The buffer of an area of many positions reaches that if its width is small against its details.
            - A geodesic distance takes at most 500,000 measurements.
            - KML and GML documents have at most 200,000 elements, nested at most 200 levels deep, with at most 100 attributes each. At most 128 declarations of namespaces are in scope.
            - Areas are validated with at most 1,000,000 pairs of edges whose bounding rectangles meet, and rings whose bounding rectangles meet are compared with at most 100,000,000 positions. An area beyond these limits is an error wherever a geometry must be valid.
            """;

    static final String ERROR_DISTANCE_COMPARISON_LIMIT      = "Geometry distance calculation exceeds the maximum of %s comparisons.";
    static final String ERROR_EMPTY_CENTROID                 = "An empty geometry has no centroid.";
    static final String ERROR_INCORRECT_NUMBER_OF_GEOMETRIES = "Input must be a GeometryCollection containing only one Geometry.";
    static final String ERROR_IS_CLOSED_NOT_APPLICABLE       = "Operation isClosed is only applicable to points and lines.";
    static final String ERROR_NOT_APPLICABLE_TO_COLLECTION   = "The operation is not applicable to a GeometryCollection.";
    static final String ERROR_NOT_A_GEOMETRY_COLLECTION      = "The second parameter of the geometryIsIn was not a geometry collection.";
    static final String ERROR_OPERATION_FAILED               = "The geometries cannot be processed.";
    static final String ERROR_TOO_MANY_COMPARISONS           = "Geometry collection comparison exceeds the maximum of %s pairwise checks.";

    static final long MAX_PAIRWISE_COMPARISONS = 1_000_000L;

    private static final GeometryFactory FACTORY = new GeometryFactory();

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
        return withGeometry(thisGeometry, thiz -> withGeometry(thatGeometry, that -> Value.of(thiz.equalsExact(that))));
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
            - An empty geometry is an error.
            """)
    public static Value disjoint(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry,
                (thiz, that, work) -> !GeometryRelations.any(thiz, that, INTERSECTS, work));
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
        return relatedWithoutCollections(thisGeometry, thatGeometry, TOUCHES);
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
        return relatedWithoutCollections(thisGeometry, thatGeometry, CROSSES);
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
        return comparedParts(thisGeometry, thatGeometry,
                (thiz, that, work) -> GeometryRelations.each(that, thiz, CONTAINS, work));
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
        return comparedParts(thisGeometry, thatGeometry,
                (thiz, that, work) -> GeometryRelations.each(thiz, that, CONTAINS, work));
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

            - A polygon covers the points on its edge. An empty geometry is an error.
            - In a `GeometryCollection` each member counts on its own: each member of the inner geometry must be in a single member of the outer one.
            """)
    public static Value covers(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry,
                (thiz, that, work) -> GeometryRelations.each(thiz, that, COVERS, work));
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

            - A point on the edge of a polygon is covered by it. An empty geometry is an error.
            - In a `GeometryCollection` each member counts on its own: each member of the inner geometry must be in a single member of the outer one.
            """)
    public static Value coveredBy(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry,
                (thiz, that, work) -> GeometryRelations.each(that, thiz, COVERS, work));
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
        return relatedWithoutCollections(thisGeometry, thatGeometry, OVERLAPS);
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
            - An empty geometry is an error.
            """)
    public static Value intersects(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return comparedParts(thisGeometry, thatGeometry,
                (thiz, that, work) -> GeometryRelations.any(thiz, that, INTERSECTS, work));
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
            - The distance is 0 if the point is in the area of the geometry or is one of its positions. The distance to an edge is up to 1 millimeter larger than the shortest one, also for a point on the edge.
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

            - The rings of a polygon must not cross, touch themselves or run back along themselves. Holes must lie in the shell and leave its interior in one piece. Polygons of a `MultiPolygon` must not share an area or an edge.
            - The work of the validation is limited, see the limits of the library.
            """)
    public static Value isValid(ObjectValue geometry) {
        return withGeometry(geometry, GeometryValidity::isValid);
    }

    @Function(docs = """
            ```isEmpty(GEOMETRY geometry)```:
            Tests whether a geometry has no position.

            **Inputs:**

            - `geometry`: A geometry object in GeoJSON format.

            **Output:**

            - Returns `true` if the geometry has no position, such as the empty result of an overlay.
            - Returns `false` otherwise.

            **Example:**

            ```sapl
            policy "example"
            permit
                var first = { "type": "Polygon", "coordinates": [[[0,0], [1,0], [1,1], [0,0]]] };
                var second = { "type": "Polygon", "coordinates": [[[5,5], [6,5], [6,6], [5,5]]] };
                geo.isEmpty(geo.intersection(first, second));
            ```

            **Notes:**

            - A collection is empty if all of its members are. A collection with an empty member and another one is not empty, but an error in relations and distances.
            - The geometry need not be valid.
            """)
    public static Value isEmpty(ObjectValue geometry) {
        return withGeometry(geometry, parsed -> Value.of(parsed.isEmpty()));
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
            - Returns an error if the area leaves the range of longitude and latitude, or the width is not in -360 to 360 or too small.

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
            - A width other than 0 must be at least 0.0000001 degrees and the millionth part of the extent of the geometry. Results are rounded to 0.00000001 degrees, which shows in buffers narrower than 0.000001 degrees.
            """)
    public static Value buffer(ObjectValue geometry, NumberValue bufferWidth) {
        val width = bufferWidth.value().doubleValue();
        return withValidGeometry(geometry, parsed -> written(GeometryBuffer.of(parsed, width)));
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
        return withValidGeometry(geometry,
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
        return withValidGeometry(geometry, parsed -> GeoJson.write(parsed.convexHull()));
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
        return withAllGeometries(geometries, members -> written(GeometryOverlays.union(members)));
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
            - The parts of a line along the edge of an area belong to the intersection. What a line runs over more than once along the same straight edge is in the result once. Parts that run beside each other within 0.00000001 degrees can both be in it. Lines of the result end where they cross or branch.
            """)
    public static Value intersection(ObjectValue thisGeometry, ObjectValue thatGeometry) {
        return withGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> written(GeometryOverlays.intersection(thiz, that)));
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
        return withGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> written(GeometryOverlays.difference(thiz, that)));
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
        return withGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> written(GeometryOverlays.symmetricDifference(thiz, that)));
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
            - The distance is 0 if the point is in the area of the geometry or is one of its positions. The distance to an edge is up to 1 millimeter larger than the shortest one, also for a point on the edge.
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
        return withValidGeometry(geometry, parsed -> Value.of(parsed.getArea()));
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

            - Geometries are equal if they cover the same points, whatever the order of their vertices. An empty collection or member is an error.
            - A `GeometryCollection` as a member is an error.
            - More than 1,000,000 pairs of members are an error.
            """)
    public static Value subset(ObjectValue thisGeometryCollection, ObjectValue thatGeometryCollection) {
        return withNonemptyGeometries(thisGeometryCollection, thatGeometryCollection,
                (thiz, that) -> compared(membersOf(thiz), membersOf(that),
                        (members, others, work) -> GeometryRelations.each(others, members, EQUALS, work)));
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
                (thiz, that, work) -> GeometryRelations.any(thiz, that, EQUALS, work));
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
            return compared(List.of(parsed), membersOf(collection),
                    (thiz, that, work) -> GeometryRelations.any(thiz, that, EQUALS, work));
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

            - No entity is expanded and no schema is fetched. A document type is an error. A third ordinate is ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90. Rings must be closed and have at least four positions.
            """)
    public static Value kmlToGeoJSON(TextValue kml) {
        return written(Kml.read(kml.value()));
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
        return written(WellKnownText.read(wkt.value(), false));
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
        return written(WellKnownText.read(wkt.value(), swapAxes.value()));
    }

    @Function(docs = """
            ```gmlToGeoJSON(TEXT gml)```:
            Converts the geometries of a GML 2 or 3 document to GeoJSON.

            **Inputs:**

            - `gml`: A GML 2 or 3 document.

            **Output:**

            - Returns the geometry, or a `GeometryCollection` of several geometries.

            **Example:**

            ```sapl
            policy "example"
            permit
                var gmlData = "<gml:Point xmlns:gml='http://www.opengis.net/gml'><gml:coordinates>10,20</gml:coordinates></gml:Point>";
                geo.gmlToGeoJSON(gmlData) == { "type": "Point", "coordinates": [10, 20] };
            ```

            **Notes:**

            - No entity is expanded and no schema is fetched. A document type is an error. A third ordinate is ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90. Rings must be closed and have at least four positions.
            """)
    public static Value gmlToGeoJSON(TextValue gml) {
        return written(Gml.read(gml.value()));
    }

    @Function(docs = """
            ```gmlToGeoJSON(TEXT gml, BOOLEAN swapAxes)```:
            Converts the geometries of a GML 2 or 3 document to GeoJSON, with the axes in the other order if `swapAxes` is `true`.

            **Inputs:**

            - `gml`: A GML 2 or 3 document.
            - `swapAxes`: `true` if the first two ordinates are in the other order than the reference system says, else `false`. For `EPSG:4326` and other names that do not state an order, `true` if the latitude is first.

            **Output:**

            - Returns the geometry, or a `GeometryCollection` of several geometries.

            **Example:**

            ```sapl
            policy "example"
            permit
                var gmlData = "<gml:Point xmlns:gml='http://www.opengis.net/gml' srsName='EPSG:4326'><gml:coordinates>20,10</gml:coordinates></gml:Point>";
                geo.gmlToGeoJSON(gmlData, true) == { "type": "Point", "coordinates": [10, 20] };
            ```

            **Notes:**

            - No entity is expanded and no schema is fetched. A document type is an error. A third ordinate is ignored.
            - Longitude must be in -180 to 180 and latitude in -90 to 90. Rings must be closed and have at least four positions.
            """)
    public static Value gmlToGeoJSON(TextValue gml, BooleanValue swapAxes) {
        return written(Gml.read(gml.value(), swapAxes.value()));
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
        } catch (RuntimeException e) {
            return Value.error(ERROR_OPERATION_FAILED);
        }
    }

    private static Value withValidGeometry(ObjectValue geoJson, GeometryOperation<Geometry> operation) {
        return withGeometry(geoJson, geometry -> {
            val problem = GeometryValidity.problemOf(geometry);
            return problem == null ? operation.apply(geometry) : problem;
        });
    }

    private static Value withGeometries(ObjectValue thisGeometry, ObjectValue thatGeometry,
            BiFunction<Geometry, Geometry, Value> operation) {
        return withValidGeometry(thisGeometry,
                thiz -> withValidGeometry(thatGeometry, that -> operation.apply(thiz, that)));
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
        } catch (RuntimeException e) {
            return Value.error(ERROR_OPERATION_FAILED);
        }
    }

    private static Value relatedWithoutCollections(ObjectValue thisGeometry, ObjectValue thatGeometry,
            SpatialRelation relation) {
        return withNonemptyGeometries(thisGeometry, thatGeometry, (thiz, that) -> compared(List.of(thiz), List.of(that),
                (parts, others, work) -> GeometryRelations.any(parts, others, relation, work)));
    }

    private static Value withNonemptyGeometries(ObjectValue thisGeometry, ObjectValue thatGeometry,
            BiFunction<Geometry, Geometry, Value> operation) {
        return withGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> GeodesicDistance.hasEmptyMember(thiz) || GeodesicDistance.hasEmptyMember(that)
                        ? Value.error(GeodesicDistance.ERROR_EMPTY_DISTANCE)
                        : operation.apply(thiz, that));
    }

    @FunctionalInterface
    private interface Comparison {
        boolean holds(List<GeometryPart> parts, List<GeometryPart> others, ComparisonWork work);
    }

    private static Value comparedParts(ObjectValue thisGeometry, ObjectValue thatGeometry, Comparison comparison) {
        return withNonemptyGeometries(thisGeometry, thatGeometry,
                (thiz, that) -> comparedWithinBounds(GeometryRelations.partsOf(thiz), GeometryRelations.partsOf(that),
                        comparison));
    }

    private static Value comparedMembers(ObjectValue thisGeometryCollection, ObjectValue thatGeometryCollection,
            Comparison comparison) {
        return withGeometries(thisGeometryCollection, thatGeometryCollection,
                (thiz, that) -> compared(membersOf(thiz), membersOf(that), comparison));
    }

    private static Value compared(List<Geometry> members, List<Geometry> others, Comparison comparison) {
        if (Stream.concat(members.stream(), others.stream()).anyMatch(GeoJson::isMixedCollection)) {
            return Value.error(ERROR_NOT_APPLICABLE_TO_COLLECTION);
        }
        return comparedWithinBounds(members, others, comparison);
    }

    private static Value comparedWithinBounds(List<Geometry> members, List<Geometry> others, Comparison comparison) {
        if ((long) members.size() * others.size() > MAX_PAIRWISE_COMPARISONS) {
            return Value.error(ERROR_TOO_MANY_COMPARISONS, MAX_PAIRWISE_COMPARISONS);
        }
        val work  = new ComparisonWork();
        val holds = comparison.holds(members.stream().map(GeometryPart::new).toList(),
                others.stream().map(GeometryPart::new).toList(), work);
        return work.resultOf(holds);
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

    private static List<Geometry> membersOf(Geometry geometry) {
        return GeometryRelations.membersOf(geometry).toList();
    }

    private static Value written(ParsedGeometry parsed) {
        return parsed.error() == null ? GeoJson.write(parsed.geometry()) : parsed.error();
    }
}
