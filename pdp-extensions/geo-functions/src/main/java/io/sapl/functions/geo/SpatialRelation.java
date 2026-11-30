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

import lombok.RequiredArgsConstructor;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.operation.relateng.RelateNG;
import org.locationtech.jts.operation.relateng.RelatePredicate;
import org.locationtech.jts.operation.relateng.TopologyPredicate;

import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The spatial relations of two geometries. Two areas are not compared with
 * {@link RelateNG}, which takes areas that share an edge for overlapping if a
 * hole touches that edge between its ends. Whether lines cover lines is decided
 * for each edge, since {@link RelateNG} fails where a line crosses itself
 * between the ends of an edge of the other one.
 */
@RequiredArgsConstructor
enum SpatialRelation {

    CONTAINS(
            RelatePredicate::contains,
            PreparedGeometry::contains,
            LinePlace::isOutside,
            place -> place.isInside() && !place.isOutside(),
            SpatialRelation::isAround,
            false),
    COVERS(
            RelatePredicate::covers,
            PreparedGeometry::covers,
            LinePlace::isOutside,
            place -> !place.isOutside(),
            SpatialRelation::isAround,
            false),
    CROSSES(
            RelatePredicate::crosses,
            PreparedGeometry::crosses,
            LinePlace::isOnBothSides,
            LinePlace::isOnBothSides,
            Envelope::intersects,
            true),
    EQUALS(
            RelatePredicate::equalsTopo,
            SpatialRelation::areEqual,
            place -> true,
            place -> false,
            Envelope::equals,
            true),
    INTERSECTS(
            RelatePredicate::intersects,
            PreparedGeometry::intersects,
            LinePlace::isMet,
            LinePlace::isMet,
            Envelope::intersects,
            true),
    OVERLAPS(
            RelatePredicate::overlaps,
            PreparedGeometry::overlaps,
            place -> true,
            place -> false,
            Envelope::intersects,
            true),
    TOUCHES(
            RelatePredicate::touches,
            PreparedGeometry::touches,
            LinePlace::isInside,
            place -> place.isMet() && !place.isInside(),
            Envelope::intersects,
            true);

    private final Supplier<TopologyPredicate>             predicate;
    private final BiPredicate<PreparedGeometry, Geometry> predicateOfAreas;
    private final Predicate<LinePlace>                    isPlaceDecided;
    private final Predicate<LinePlace>                    isPlaceRelated;
    private final BiPredicate<Envelope, Envelope>         relationOfBounds;
    private final boolean                                 isSymmetric;

    private static boolean isAround(Envelope outer, Envelope inner) {
        return outer.covers(inner);
    }

    private static boolean areEqual(PreparedGeometry area, Geometry other) {
        return area.getGeometry().equalsTopo(other);
    }

    /**
     * @param part a geometry
     * @param other another geometry
     * @param work counts the steps
     * @return whether they are in this relation, which is not known if the work is
     * exceeded
     */
    boolean holds(GeometryPart part, GeometryPart other, ComparisonWork work) {
        if (!relationOfBounds.test(part.geometry().getEnvelopeInternal(), other.geometry().getEnvelopeInternal())) {
            return false;
        }
        if (isSymmetric && !part.isArea() && other.isArea()) {
            return holdsOfClose(other, part, work);
        }
        return holdsOfClose(part, other, work);
    }

    private boolean holdsOfClose(GeometryPart part, GeometryPart other, ComparisonWork work) {
        if (part.isArea() && other.isLine()) {
            return isPlaceRelated.test(LinePlace.of(other, part, work, isPlaceDecided));
        }
        if ((this == CONTAINS || this == COVERS) && part.isLine() && other.isLine()) {
            return part.edges().covers(other.edges(), work);
        }
        if (!work.compare(part, other)) {
            return false;
        }
        if (part.isArea() && other.isArea()) {
            return predicateOfAreas.test(part.prepared(), other.geometry());
        }
        if (other.isPoint()) {
            return RelateNG.relate(part.geometry(), other.geometry(), predicate.get());
        }
        return part.relation().evaluate(other.geometry(), predicate.get());
    }
}
