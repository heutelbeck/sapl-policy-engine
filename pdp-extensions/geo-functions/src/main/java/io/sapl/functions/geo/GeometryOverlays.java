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
import org.locationtech.jts.geom.CoordinateFilter;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Lineal;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.PrecisionModel;
import org.locationtech.jts.geom.util.GeometryFixer;
import org.locationtech.jts.geom.util.LinearComponentExtracter;
import org.locationtech.jts.operation.linemerge.LineMerger;
import org.locationtech.jts.operation.overlayng.OverlayNG;
import org.locationtech.jts.operation.overlayng.OverlayNGRobust;

import java.util.List;
import java.util.function.DoubleUnaryOperator;

/**
 * Overlays areas, and lines and areas. Results have the precision in which they
 * are written, so that they are valid as written.
 */
@UtilityClass
class GeometryOverlays {

    static final String ERROR_IMPRECISE_RESULT       = "The result is not valid with the precision of results.";
    static final String ERROR_OVERLAY_NOT_APPLICABLE = "The operation is not applicable to geometries of these kinds.";

    private static final GeometryFactory FACTORY = new GeometryFactory();
    private static final PrecisionModel  GRID    = new PrecisionModel(GeoJson.PRECISION);

    // The overlay on a grid takes up to the product of rings and positions.
    private static final long MAX_WORK_ON_GRID = 50_000_000L;

    /**
     * @param areas areas, at least one
     * @return their union, or an error if they are no areas, not valid, or too much
     * work
     */
    static ParsedGeometry union(List<Geometry> areas) {
        if (!areas.stream().allMatch(Polygonal.class::isInstance)) {
            return notApplicable();
        }
        var problem = GeometryValidity.problemOf(FACTORY.createGeometryCollection(areas.toArray(Geometry[]::new)));
        if (problem == null) {
            problem = GeometryWork.problemOfOverlay(areas, GeometryWork.MAX_CROSSING_EDGES);
        }
        return problem == null ? areaOf(OverlayNGRobust.union(areas)) : ParsedGeometry.failed(problem);
    }

    /**
     * @param geometry a valid geometry
     * @param other another one
     * @return what they have in common, or an error if they are no areas and not a
     * line and an area, or too much work
     */
    static ParsedGeometry intersection(Geometry geometry, Geometry other) {
        val isApplicable = geometry instanceof Polygonal && isLineOrArea(other)
                || isLineOrArea(geometry) && other instanceof Polygonal;
        return isApplicable ? overlay(geometry, other, OverlayNG.INTERSECTION) : notApplicable();
    }

    /**
     * @param geometry a valid geometry
     * @param removed another one
     * @return the part of an area or a line that is not in an area, or an error if
     * they are of other kinds or too much work
     */
    static ParsedGeometry difference(Geometry geometry, Geometry removed) {
        return isLineOrArea(geometry) && removed instanceof Polygonal ? overlay(geometry, removed, OverlayNG.DIFFERENCE)
                : notApplicable();
    }

    /**
     * @param geometry a valid geometry
     * @param other another one
     * @return the parts that are in only one of two areas, or an error if they are
     * no areas or too much work
     */
    static ParsedGeometry symmetricDifference(Geometry geometry, Geometry other) {
        return geometry instanceof Polygonal && other instanceof Polygonal
                ? overlay(geometry, other, OverlayNG.SYMDIFFERENCE)
                : notApplicable();
    }

    private static boolean isLineOrArea(Geometry geometry) {
        return geometry instanceof Lineal || geometry instanceof Polygonal;
    }

    private static ParsedGeometry notApplicable() {
        return ParsedGeometry.failed(Value.error(ERROR_OVERLAY_NOT_APPLICABLE));
    }

    private static ParsedGeometry overlay(Geometry geometry, Geometry other, int operation) {
        val problem = GeometryWork.problemOfOverlay(List.of(geometry, other), GeometryWork.MAX_CROSSING_EDGES);
        if (problem != null) {
            return ParsedGeometry.failed(problem);
        }
        if (geometry instanceof Polygonal && other instanceof Polygonal) {
            return areaOf(OverlayNGRobust.overlay(geometry, other, operation));
        }
        return lineOf(scaled(OverlayNGRobust.overlay(inUnits(geometry), inUnits(other), operation),
                ordinate -> ordinate / GeoJson.PRECISION));
    }

    /**
     * Decimals on a common line are not on one as floating point numbers, and an
     * overlay can take all of a line for inside of a thin area along it.
     *
     * @return the geometry in whole units of the precision of results, areas without
     * the spikes that only these units show
     */
    private static Geometry inUnits(Geometry geometry) {
        val inUnits = scaled(geometry, ordinate -> Math.rint(ordinate * GeoJson.PRECISION));
        return inUnits.isValid() ? inUnits : polygonsOf(GeometryFixer.fix(inUnits));
    }

    private static Geometry scaled(Geometry geometry, DoubleUnaryOperator scale) {
        val scaled = geometry.copy();
        scaled.apply((CoordinateFilter) position -> {
            position.x = scale.applyAsDouble(position.x);
            position.y = scale.applyAsDouble(position.y);
        });
        scaled.geometryChanged();
        return scaled;
    }

    /**
     * Rounding can let edges cross, which an overlay on the grid of rounded
     * positions resolves.
     *
     * @param result the result of an overlay
     * @return its area with the precision of results, or an error
     */
    static ParsedGeometry areaOf(Geometry result) {
        val area    = polygonsOf(result);
        val rounded = area.copy();
        rounded.apply((CoordinateFilter) GRID::makePrecise);
        rounded.geometryChanged();
        if (rounded.isValid()) {
            return ParsedGeometry.of(rounded);
        }
        val rings  = (long) LinearComponentExtracter.getLines(area).size();
        val onGrid = rings * area.getNumPoints() > MAX_WORK_ON_GRID ? rounded
                : polygonsOf(OverlayNG.overlay(area, FACTORY.createPolygon(), OverlayNG.UNION, GRID));
        return onGrid.isValid() ? ParsedGeometry.of(onGrid)
                : ParsedGeometry.failed(Value.error(ERROR_IMPRECISE_RESULT));
    }

    private static Geometry polygonsOf(Geometry result) {
        val polygons = GeometryRelations.polygonsOf(result);
        return polygons.isEmpty() ? FACTORY.createPolygon() : FACTORY.buildGeometry(polygons);
    }

    /**
     * Lines end where another one starts or crosses.
     */
    private static ParsedGeometry lineOf(Geometry result) {
        result.apply((CoordinateFilter) GRID::makePrecise);
        result.geometryChanged();
        val merger = new LineMerger();
        merger.add(result);
        val lines = merger.getMergedLineStrings();
        return ParsedGeometry.of(lines.isEmpty() ? FACTORY.createLineString() : FACTORY.buildGeometry(lines));
    }
}
