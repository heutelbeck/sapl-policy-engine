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

import lombok.AccessLevel;
import lombok.Getter;
import lombok.val;
import org.locationtech.jts.geom.IntersectionMatrix;
import org.locationtech.jts.geom.Location;

import java.util.function.Predicate;

/**
 * Where a line is with respect to an area. Short pieces of the line are decided
 * on their own, so that a line that crosses itself often takes no longer.
 */
@Getter(AccessLevel.PACKAGE)
final class LinePlace {

    private static final int STEPS_OF_POSITION = 2;

    private boolean met;
    private boolean inside;
    private boolean outside;

    private LinePlace() {
    }

    /**
     * @param line a line
     * @param area an area
     * @param work counts the steps
     * @param isEnough whether enough is known
     * @return where the line is, as far as that is known when enough is
     */
    static LinePlace of(GeometryPart line, GeometryPart area, ComparisonWork work, Predicate<LinePlace> isEnough) {
        val place = new LinePlace();
        if (!work.compareEdges(line.edges().pairsWith(area.edges(), work.remainingPairs()))) {
            return place;
        }
        for (val piece : line.pieces()) {
            if (area.prepared().containsProperly(piece)) {
                place.met    = true;
                place.inside = true;
            } else if (area.prepared().disjoint(piece)) {
                place.outside = true;
            } else if (work.locate((long) area.positions() * STEPS_OF_POSITION)) {
                place.add(area.relation().evaluate(piece));
            }
            if (isEnough.test(place)) {
                break;
            }
        }
        return place;
    }

    boolean isOnBothSides() {
        return inside && outside;
    }

    private void add(IntersectionMatrix areaAndPiece) {
        met      = true;
        inside  |= areaAndPiece.get(Location.INTERIOR, Location.INTERIOR) >= 0;
        outside |= areaAndPiece.get(Location.EXTERIOR, Location.INTERIOR) >= 0;
    }
}
