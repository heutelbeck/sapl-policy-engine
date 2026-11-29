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

import io.sapl.api.model.Value;
import io.sapl.functions.geo.GeoJson.ParsedGeometry;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Puntal;
import org.locationtech.jts.geom.util.LinearComponentExtracter;
import org.locationtech.jts.geom.util.PolygonExtracter;
import org.locationtech.jts.operation.overlayng.OverlayNG;
import org.locationtech.jts.operation.overlayng.OverlayNGRobust;

import java.util.ArrayList;
import java.util.List;

/**
 * Computes the area within a distance of a geometry. The area within a distance
 * of a segment is computed on its own, and all of them are joined. The offset
 * curve of a whole line fails where the line folds back.
 */
@UtilityClass
class GeometryBuffer {

    static final String ERROR_BUFFER_WIDTH_OUT_OF_RANGE = "The width of a buffer must be between -%1$d and %1$d degrees.";
    static final String ERROR_BUFFER_WIDTH_TOO_SMALL    = "The width of a buffer must be 0, or at least 0.0000001 degrees and the %dth part of the extent of the geometry.";
    static final String ERROR_TOO_MANY_BUFFERED_EDGES   = "Geometry exceeds the maximum of %d edges and points with a buffer.";

    static final int MAX_BUFFERED_EDGES   = 5_000;
    static final int MAX_CROSSINGS        = 2_500;
    static final int MAX_EXTENT_IN_WIDTHS = 1_000_000;
    static final int MAX_WIDTH            = 360;

    private static final GeometryFactory FACTORY = new GeometryFactory();

    private static final double MIN_WIDTH = 1e-7;

    /**
     * @param geometry a valid geometry
     * @param width the distance in degrees, negative to shrink areas
     * @return the area, or an error
     */
    static ParsedGeometry of(Geometry geometry, double width) {
        if (Math.abs(width) > MAX_WIDTH) {
            return failed(ERROR_BUFFER_WIDTH_OUT_OF_RANGE.formatted(MAX_WIDTH));
        }
        if (width < 0 && GeoJson.isMixedCollection(geometry)) {
            return failed(GeographicFunctionLibrary.ERROR_NOT_APPLICABLE_TO_COLLECTION);
        }
        val polygons = PolygonExtracter.getPolygons(geometry);
        val areas    = polygons.isEmpty() ? FACTORY.createPolygon() : OverlayNGRobust.union(polygons);
        if (width == 0 || width < 0 && polygons.isEmpty()) {
            return GeometryOverlays.areaOf(areas);
        }
        if (isTooNarrow(geometry, Math.abs(width))) {
            return failed(ERROR_BUFFER_WIDTH_TOO_SMALL.formatted(MAX_EXTENT_IN_WIDTHS));
        }
        val segments = segmentsOf(geometry);
        if (segments.size() > MAX_BUFFERED_EDGES) {
            return failed(ERROR_TOO_MANY_BUFFERED_EDGES.formatted(MAX_BUFFERED_EDGES));
        }
        val problem = GeometryWork.problemOfOverlay(GeometryRelations.partsOf(geometry), MAX_CROSSINGS);
        if (problem != null) {
            return ParsedGeometry.failed(problem);
        }
        val near = near(segments, Math.abs(width));
        return GeometryOverlays
                .areaOf(OverlayNGRobust.overlay(areas, near, width < 0 ? OverlayNG.DIFFERENCE : OverlayNG.UNION));
    }

    private static ParsedGeometry failed(String message) {
        return ParsedGeometry.failed(Value.error(message));
    }

    private static boolean isTooNarrow(Geometry geometry, double width) {
        val bounds = geometry.getEnvelopeInternal();
        return width < MIN_WIDTH || Math.max(bounds.getWidth(), bounds.getHeight()) > width * MAX_EXTENT_IN_WIDTHS;
    }

    /**
     * @return the points and the segments of lines and rings
     */
    private static List<Geometry> segmentsOf(Geometry geometry) {
        val segments = new ArrayList<Geometry>();
        for (val part : GeometryRelations.partsOf(geometry)) {
            if (part instanceof Puntal) {
                GeometryRelations.membersOf(part).forEach(segments::add);
            }
        }
        for (val line : LinearComponentExtracter.getLines(geometry)) {
            val positions = ((LineString) line).getCoordinates();
            for (var i = 1; i < positions.length; i++) {
                segments.add(segment(positions[i - 1], positions[i]));
            }
        }
        return segments;
    }

    private static Geometry segment(Coordinate start, Coordinate end) {
        return start.equals2D(end) ? FACTORY.createPoint(start)
                : FACTORY.createLineString(new Coordinate[] { start, end });
    }

    private static Geometry near(List<Geometry> segments, double width) {
        val areas = segments.stream().map(segment -> segment.buffer(width)).toList();
        return areas.isEmpty() ? FACTORY.createPolygon() : OverlayNGRobust.union(areas);
    }
}
