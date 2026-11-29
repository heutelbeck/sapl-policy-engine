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

import lombok.Getter;
import lombok.val;
import lombok.experimental.Accessors;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Lineal;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.Puntal;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.locationtech.jts.geom.util.LinearComponentExtracter;
import org.locationtech.jts.operation.relateng.RelateNG;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A geometry that is compared with others, without members of different kinds,
 * and its indexes.
 */
@Accessors(fluent = true)
final class GeometryPart {

    private static final GeometryFactory FACTORY = new GeometryFactory();

    private static final int EDGES_OF_PIECE = 50;

    @Getter
    private final Geometry geometry;

    @Getter(lazy = true)
    private final EdgeIndex edges = EdgeIndex.of(List.of(geometry));

    @Getter(lazy = true)
    private final long closeEdges = edges().closePairs(GeometryWork.MAX_CLOSE_EDGES);

    @Getter(lazy = true)
    private final int rings = LinearComponentExtracter.getLines(geometry).size();

    @Getter(lazy = true)
    private final RelateNG relation = RelateNG.prepare(geometry);

    @Getter(lazy = true)
    private final PreparedGeometry prepared = PreparedGeometryFactory.prepare(geometry);

    @Getter(lazy = true)
    private final List<Geometry> pieces = piecesOf(geometry);

    GeometryPart(Geometry geometry) {
        this.geometry = geometry;
    }

    boolean isPoint() {
        return geometry instanceof Point;
    }

    boolean isPuntal() {
        return geometry instanceof Puntal;
    }

    boolean isLine() {
        return geometry instanceof Lineal;
    }

    boolean isArea() {
        return geometry instanceof Polygonal;
    }

    int positions() {
        return geometry.getNumPoints();
    }

    /**
     * @return short lines that together are a line
     */
    private static List<Geometry> piecesOf(Geometry geometry) {
        val pieces = new ArrayList<Geometry>();
        for (val line : LinearComponentExtracter.getLines(geometry)) {
            val positions = ((LineString) line).getCoordinates();
            for (var i = 0; i < positions.length - 1; i += EDGES_OF_PIECE) {
                val end = Math.min(i + EDGES_OF_PIECE + 1, positions.length);
                pieces.add(FACTORY.createLineString(Arrays.copyOfRange(positions, i, end)));
            }
        }
        return pieces;
    }
}
