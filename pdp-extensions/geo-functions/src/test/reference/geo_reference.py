# Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
#
# SPDX-License-Identifier: Apache-2.0
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
"""Writes reference cases for the function library geo from Natural Earth data.

Usage: geo_reference.py <directory with the Natural Earth files> <case file to write>

Planar expectations come from GEOS through Shapely. Geodesic expectations come from the inverse
formulae of Vincenty on WGS 84 over densely sampled edges that are straight in longitude and
latitude. The same inputs always give the same file.
"""

import hashlib
import json
import math
import random
import sys
from pathlib import Path

import numpy
import shapely
from shapely.geometry import MultiPoint, Point, Polygon, box, mapping, shape

SHA256 = {
    "ne_10m_admin_0_countries": "239eec57ac17f100a11e2536cffc56752c318b50ae765b0918ff7aab4ce8f255",
    "ne_50m_admin_0_countries": "3e458fc036ad0a66411f2c1e6cac49c5d7bfb81cb1123bc513b22511a2b7fdeb",
    "ne_110m_admin_0_countries": "6866c877d39cba9c357620878839b336d569f8c662d3cfab4cb1dbe2d39c977f",
    "ne_10m_populated_places_simple": "fd3fa867a320cbd5c5b6bb5bc550afeec2939fb2cef688e508007282a55ac42f",
}

PREAMBLE = """\
Reference cases for the function library geo on real geometries: country polygons and populated
places of Natural Earth 5.1.2 (public domain), coordinates rounded to five decimals. Countries
are named by their three letter code and the scale of the data set in millions (LSO 50m).

The planar expectations were computed with GEOS, the geodesic ones with the inverse formulae of
Vincenty on WGS 84 over densely sampled edges. Edges are straight in longitude and latitude.
Points that are not on the boundary are at least 0.000001 degrees away from it."""

SEMI_MAJOR = 6378137.0
FLATTENING = 1 / 298.257223563
SEMI_MINOR = SEMI_MAJOR * (1 - FLATTENING)
DECIMALS = 5
NEAR = 1e-6
POINTS_PER_AREA = 40

cases = []


def emit(heading, function, arguments, outcome):
    lines = [f"=== {heading}", f"geo.{function}"]
    lines += [json.dumps(argument, separators=(",", ":")) for argument in arguments]
    cases.append("\n".join([*lines, "---", outcome]))


def geo_json(geometry):
    def plain(value):
        if isinstance(value, (list, tuple)):
            return [plain(element) for element in value]
        number = float(value)
        return int(number) if number.is_integer() else number

    mapped = mapping(geometry)
    if mapped["type"] == "GeometryCollection":
        raise ValueError("A reference geometry is a collection.")
    return {"type": mapped["type"], "coordinates": plain(mapped["coordinates"])}


def predicate(heading, function, first, second, expected=None):
    actual = bool(getattr(first, function)(second))
    if expected is not None and actual != expected:
        raise ValueError(f"{heading}: expected {expected}.")
    emit(heading, function, [geo_json(first), geo_json(second)], f"value: {json.dumps(actual)}")


def number(heading, function, arguments, value, tolerance):
    emit(heading, function, arguments, f"value within {tolerance:.12f}: {value!r}")


def areas(heading, function, arguments, geometry, tolerance="0.000001"):
    if geometry.geom_type not in ("Polygon", "MultiPolygon") or not geometry.is_valid:
        raise ValueError(f"{heading}: the result {geometry.geom_type} is not a valid area.")
    outcome = json.dumps(geo_json(geometry), separators=(",", ":"))
    emit(heading, function, arguments, f"geometry within {tolerance}: {outcome}")


def vincenty(longitude1, latitude1, longitude2, latitude2):
    """The length of the geodesic, by the iterative inverse formulae of Vincenty (1975)."""
    if longitude1 == longitude2 and latitude1 == latitude2:
        return 0.0
    difference = math.remainder(math.radians(longitude2 - longitude1), math.tau)
    u1 = math.atan((1 - FLATTENING) * math.tan(math.radians(latitude1)))
    u2 = math.atan((1 - FLATTENING) * math.tan(math.radians(latitude2)))
    sin1, cos1, sin2, cos2 = math.sin(u1), math.cos(u1), math.sin(u2), math.cos(u2)
    lam = difference
    for _ in range(200):
        sin_sigma = math.hypot(cos2 * math.sin(lam), cos1 * sin2 - sin1 * cos2 * math.cos(lam))
        if sin_sigma == 0:
            return 0.0
        cos_sigma = sin1 * sin2 + cos1 * cos2 * math.cos(lam)
        sigma = math.atan2(sin_sigma, cos_sigma)
        sin_alpha = cos1 * cos2 * math.sin(lam) / sin_sigma
        cos2_alpha = 1 - sin_alpha**2
        middle = cos_sigma - 2 * sin1 * sin2 / cos2_alpha if cos2_alpha else 0.0
        c = FLATTENING / 16 * cos2_alpha * (4 + FLATTENING * (4 - 3 * cos2_alpha))
        before = lam
        lam = difference + (1 - c) * FLATTENING * sin_alpha * (
            sigma + c * sin_sigma * (middle + c * cos_sigma * (2 * middle**2 - 1))
        )
        if abs(lam - before) < 1e-14:
            break
    else:
        raise ValueError("The inverse formulae do not converge.")
    squared = cos2_alpha * (SEMI_MAJOR**2 - SEMI_MINOR**2) / SEMI_MINOR**2
    a = 1 + squared / 16384 * (4096 + squared * (-768 + squared * (320 - 175 * squared)))
    b = squared / 1024 * (256 + squared * (-128 + squared * (74 - 47 * squared)))
    delta = b * sin_sigma * (
        middle
        + b / 4 * (
            cos_sigma * (2 * middle**2 - 1)
            - b / 6 * middle * (4 * sin_sigma**2 - 3) * (4 * middle**2 - 3)
        )
    )
    return SEMI_MINOR * a * (sigma - delta)


def cartesian(longitudes, latitudes):
    longitudes, latitudes = numpy.radians(longitudes), numpy.radians(latitudes)
    squared = FLATTENING * (2 - FLATTENING)
    normal = SEMI_MAJOR / numpy.sqrt(1 - squared * numpy.sin(latitudes) ** 2)
    return numpy.stack([
        normal * numpy.cos(latitudes) * numpy.cos(longitudes),
        normal * numpy.cos(latitudes) * numpy.sin(longitudes),
        normal * (1 - squared) * numpy.sin(latitudes),
    ], axis=-1)


def edges_of(geometry):
    for polygon in shapely.get_parts(geometry):
        for ring in [polygon.exterior, *polygon.interiors]:
            coordinates = numpy.array(ring.coords)
            yield from zip(coordinates[:-1], coordinates[1:])


def geodesic_distance(point, geometry):
    """The least distance of the point to the edges: coarse samples on the chord select the
    candidate edges, dense samples and a ternary search find the minimum on each of them."""
    if geometry.covers(point):
        return 0.0
    edges = numpy.array(list(edges_of(geometry)))
    starts, steps = edges[:, 0], edges[:, 1] - edges[:, 0]
    fractions = numpy.linspace(0, 1, 65)
    samples = starts[:, None] + steps[:, None] * fractions[None, :, None]
    here = cartesian(point.x, point.y)
    chords = numpy.linalg.norm(cartesian(samples[..., 0], samples[..., 1]) - here, axis=-1)
    nearest = chords.min(axis=1)
    spacing = numpy.linalg.norm(steps, axis=1) * 111_700 / 64
    candidates = numpy.nonzero(nearest - spacing <= nearest.min() * 1.02)[0]

    def least(edge):
        def at(fraction):
            x, y = starts[edge] + steps[edge] * fraction
            return vincenty(point.x, point.y, float(x), float(y))

        sampled = [at(index / 256) for index in range(257)]
        best = min(range(257), key=sampled.__getitem__)
        low, high = max(0, best - 1) / 256, min(256, best + 1) / 256
        for _ in range(100):
            third = (high - low) / 3
            if at(low + third) < at(high - third):
                high -= third
            else:
                low += third
        return min(sampled[best], at((low + high) / 2))

    order = sorted(candidates, key=lambda edge: nearest[edge])
    return min(least(edge) for edge in order[:400])


class NaturalEarth:
    def __init__(self, directory):
        self.directory = Path(directory)
        self.countries = {}
        self.places = self.read("ne_10m_populated_places_simple")

    def read(self, name):
        content = (self.directory / f"{name}.geojson").read_bytes()
        if hashlib.sha256(content).hexdigest() != SHA256[name]:
            raise ValueError(f"{name} is not the expected version.")
        return json.loads(content)["features"]

    def country(self, code, scale):
        if scale not in self.countries:
            self.countries[scale] = self.read(f"ne_{scale}_admin_0_countries")
        for feature in self.countries[scale]:
            if feature["properties"]["ADM0_A3"] == code:
                geometry = shape(feature["geometry"])
                return shapely.transform(geometry, lambda coordinates: coordinates.round(DECIMALS))
        raise ValueError(f"{code} is unknown.")

    def place(self, name, country):
        for feature in self.places:
            properties = feature["properties"]
            if properties["name"] == name and properties["adm0_a3"] == country:
                x, y = feature["geometry"]["coordinates"]
                return Point(round(x, DECIMALS), round(y, DECIMALS))
        raise ValueError(f"{name} is unknown.")


def random_points(area, wanted, inside):
    generator = random.Random(1)
    low_x, low_y, high_x, high_y = area.bounds
    margin = 0 if inside else 0.2 * max(high_x - low_x, high_y - low_y)
    points = []
    while len(points) < wanted:
        x = generator.uniform(low_x - margin, high_x + margin)
        y = generator.uniform(low_y - margin, high_y + margin)
        point = Point(round(min(max(x, -180), 180), DECIMALS), round(min(max(y, -90), 90), DECIMALS))
        if area.contains(point) == inside and area.boundary.distance(point) > NEAR:
            points.append(point)
    return MultiPoint(points)


def points_beside_edges(area, wanted, inside):
    edges = list(edges_of(area))
    generator = random.Random(2)
    points = []
    while len(points) < wanted:
        start, end = generator.choice(edges)
        step = end - start
        normal = numpy.array([-step[1], step[0]]) / numpy.hypot(*step)
        for side in (2 * NEAR, -2 * NEAR):
            point = Point(*((start + end) / 2 + normal * side))
            in_range = abs(point.x) <= 180 and abs(point.y) <= 90
            if in_range and area.contains(point) == inside and area.boundary.distance(point) >= NEAR:
                points.append(point)
                break
    return MultiPoint(points)


def vertices_of(area, wanted):
    vertices = [Point(*start) for start, _ in edges_of(area)]
    return MultiPoint(random.Random(3).sample(vertices, min(wanted, len(vertices))))


def midpoints_of_axis_parallel_edges(area):
    return [
        Point(*((start + end) / 2))
        for start, end in edges_of(area)
        if (start[0] == end[0]) != (start[1] == end[1])
    ]


def fences(name, area):
    inside = random_points(area, POINTS_PER_AREA, True).union(points_beside_edges(area, POINTS_PER_AREA, True))
    outside = random_points(area, POINTS_PER_AREA, False).union(points_beside_edges(area, POINTS_PER_AREA, False))
    vertices = vertices_of(area, POINTS_PER_AREA)
    predicate(f"{name} contains points inside and just inside its boundary", "contains", area, inside, True)
    predicate(f"{name} and points outside and just outside its boundary are disjoint", "disjoint", area, outside, True)
    predicate(f"{name} touches its own vertices", "touches", area, vertices, True)


def edge_cases(name, area):
    inside = random_points(area, POINTS_PER_AREA, True)
    outside = random_points(area, 1, False)
    vertex = vertices_of(area, 1).geoms[0]
    predicate(f"{name} does not contain a point on its boundary", "contains", area, vertex, False)
    predicate(f"{name} intersects a point on its boundary", "intersects", area, vertex, True)
    predicate(f"{name} does not contain points of which one is outside", "contains", area, inside.union(outside), False)


def singles(name, area):
    places = {
        "inside": random_points(area, 3, True),
        "outside": random_points(area, 3, False),
        "just inside": points_beside_edges(area, 3, True),
        "just outside": points_beside_edges(area, 3, False),
    }
    for where, points in places.items():
        for index, point in enumerate(points.geoms, 1):
            predicate(f"{name}, point {index} {where} is within", "within", point, area, "inside" in where)


def measures(name, area):
    argument = geo_json(area)
    emit(f"{name} is valid", "isValid", [argument], f"value: {json.dumps(bool(area.is_valid))}")
    number(f"the area of {name}", "area", [argument], area.area, area.area * 1e-9)
    number(f"the length of {name}", "length", [argument], area.length, area.length * 1e-9)
    center = json.dumps(geo_json(area.centroid), separators=(",", ":"))
    emit(f"the centroid of {name}", "centroid", [argument], f"geometry within 0.0000001: {center}")


def hull(name, area):
    areas(f"the convex hull of {name}", "convexHull", [geo_json(area)], area.convex_hull)


def overlays(name, first, second):
    arguments = [geo_json(first), geo_json(second)]
    areas(f"the intersection of {name}", "intersection", arguments, first.intersection(second))
    areas(f"the union of {name}", "union", arguments, first.union(second))
    areas(f"the difference of {name}", "difference", arguments, first.difference(second))
    areas(f"the symmetric difference of {name}", "symDifference", arguments, first.symmetric_difference(second))


def proximity(name, area, points, with_limits=True):
    argument = geo_json(area)
    for where, point in points.items():
        meters = geodesic_distance(point, area)
        position = geo_json(point)
        number(f"the geodesic distance of {where} to {name}", "geodesicDistance", [position, argument], meters, max(0.01, meters * 1e-5))
        if meters > 0 and with_limits:
            for factor, within in ((1.0001, True), (0.9999, False)):
                emit(
                    f"{where} is {'within' if within else 'not within'} {factor} times its distance to {name}",
                    "isWithinGeodesicDistance",
                    [argument, position, round(meters * factor, 3)],
                    f"value: {json.dumps(within)}",
                )


def planar_distance(name, first, second):
    meters = first.distance(second)
    arguments = [geo_json(first), geo_json(second)]
    number(f"the planar distance of {name}", "distance", arguments, meters, max(meters * 1e-9, 1e-12))
    for factor, within in ((1.0001, True), (0.9999, False)):
        emit(
            f"{name} are {'within' if within else 'not within'} {factor} times their planar distance",
            "isWithinDistance",
            [*arguments, round(meters * factor, 10)],
            f"value: {json.dumps(within)}",
        )


def relations(name, first, second, functions=("intersects", "disjoint", "touches", "overlaps", "within")):
    for function in functions:
        predicate(f"{name}: {function}", function, first, second)


def write_cases(earth):
    lesotho, south_africa = earth.country("LSO", "50m"), earth.country("ZAF", "50m")
    switzerland, liechtenstein = earth.country("CHE", "50m"), earth.country("LIE", "50m")
    luxembourg, belgium = earth.country("LUX", "50m"), earth.country("BEL", "50m")
    kyrgyzstan = earth.country("KGZ", "50m")
    fiji = earth.country("FJI", "50m")
    antarctica, greenland = earth.country("ATA", "110m"), earth.country("GRL", "110m")
    svalbard = shapely.get_parts(earth.country("NOR", "50m"))
    svalbard = max((part for part in svalbard if part.bounds[1] > 74), key=lambda part: part.area)

    for name, area in (
        ("KGZ 50m", kyrgyzstan),
        ("FJI 50m", fiji),
        ("ATA 110m", antarctica),
        ("SJM 50m", svalbard),
        ("LUX 10m", earth.country("LUX", "10m")),
    ):
        fences(name, area)
    edge_cases("LSO 50m", lesotho)
    for name, area in (("LSO 50m", lesotho), ("FJI 50m", fiji)):
        measures(name, area)
    hull("LSO 50m", lesotho)
    singles("LSO 50m", lesotho)
    singles("LIE 50m", liechtenstein)

    germany = max(shapely.get_parts(earth.country("DEU", "10m")), key=lambda part: part.area)
    predicate("DEU 10m, the main land, contains points inside", "contains", germany, random_points(germany, 200, True), True)
    for index, point in enumerate(midpoints_of_axis_parallel_edges(antarctica)[:1], 1):
        predicate(f"ATA 110m touches midpoint {index} of an axis parallel edge", "touches", antarctica, point, True)

    maseru, pretoria = earth.place("Maseru", "LSO"), earth.place("Pretoria", "ZAF")
    vatican, rome = earth.place("Vatican City", "VAT"), earth.place("Rome", "ITA")
    predicate("Maseru is within LSO 50m", "within", maseru, lesotho, True)
    predicate("Maseru is not within ZAF 50m, which surrounds it", "within", maseru, south_africa, False)

    relations("LSO 50m and ZAF 50m", lesotho, south_africa, ("touches",))
    relations("CHE 50m and LIE 50m", switzerland, liechtenstein)
    relations("LUX 50m and BEL 50m", luxembourg, belgium)
    relations("LUX 50m and CHE 50m", luxembourg, switzerland, ("disjoint",))
    shifted = shapely.transform(switzerland, lambda coordinates: (coordinates + 0.5).round(DECIMALS))
    relations("CHE 50m and CHE 50m moved", switzerland, shifted, ("overlaps", "touches"))

    overlays("LSO 50m and a box", lesotho, box(28.1, -29.9, 30.1, -28.1))
    kyrgyz_box = box(70.5, 39.1, 72.3, 40.6)
    areas("the intersection of KGZ 50m and a box", "intersection", [geo_json(kyrgyzstan), geo_json(kyrgyz_box)], kyrgyzstan.intersection(kyrgyz_box))
    areas("the union of LUX 50m and BEL 50m", "union", [geo_json(luxembourg), geo_json(belgium)], luxembourg.union(belgium))
    areas("the buffer of LIE 50m", "buffer", [geo_json(liechtenstein), 0.1], liechtenstein.buffer(0.1, quad_segs=8), "0.001")
    areas("the buffer of LSO 50m", "buffer", [geo_json(lesotho), 0.1], lesotho.buffer(0.1, quad_segs=8), "0.001")

    outcome = json.dumps(geo_json(lesotho), separators=(",", ":"))
    emit("LSO 50m read from WKT", "wktToGeoJSON", [shapely.to_wkt(lesotho, rounding_precision=DECIMALS)], f"geometry: {outcome}")

    planar_distance("LUX 50m and CHE 50m", luxembourg, switzerland)
    planar_distance("LSO 50m and Pretoria", lesotho, pretoria)

    proximity("LSO 50m", lesotho, {"Maseru": maseru, "Pretoria": pretoria, "Rome": rome})
    proximity("LIE 50m", liechtenstein, {
        "a point in Austria": Point(9.7, 47.2),
        "Bern": earth.place("Bern", "CHE"),
    })
    proximity("ZAF 50m", south_africa, {"Maseru": maseru}, False)
    proximity("SJM 50m", svalbard, {
        "a point north": Point(15.5, 80.5),
        "a point south": Point(12.25, 75.5),
        "a point across the pole": Point(-165.0, 88.0),
    }, False)
    proximity("FJI 50m", fiji, {
        "a point east of the date line": Point(-179.0, -17.2),
        "a point west of the date line": Point(178.9, -17.4),
        "a point on the date line": Point(180, -15.5),
    }, False)
    proximity("ATA 110m", antarctica, {
        "a point east of the date line": Point(-179.5, -76.0),
    }, False)
    proximity("GRL 110m", greenland, {"the north pole": Point(0, 90), "Reykjavik": earth.place("Reykjav\u00edk", "ISL")}, False)

    cities = [rome, vatican, maseru, pretoria, earth.place("Bern", "CHE"), earth.place("Suva", "FJI"), earth.place("Oslo", "NOR")]
    for index, first in enumerate(cities):
        second = cities[(index + 1) % len(cities)]
        number(f"the geodesic distance of city {index + 1} and the next", "geodesicDistance", [geo_json(first), geo_json(second)], vincenty(first.x, first.y, second.x, second.y), 0.001)


def main():
    directory, target = sys.argv[1:]
    write_cases(NaturalEarth(directory))
    Path(target).write_text("\n\n".join([PREAMBLE, *cases]) + "\n", encoding="ascii")
    print(f"{len(cases)} cases, shapely {shapely.__version__}, GEOS {shapely.geos_version_string}")


main()
