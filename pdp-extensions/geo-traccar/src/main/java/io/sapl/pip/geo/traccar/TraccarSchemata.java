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
package io.sapl.pip.geo.traccar;

import lombok.experimental.UtilityClass;

@UtilityClass
public class TraccarSchemata {

    public static final String ALTITUDE   = "altitude";
    public static final String AREA       = "area";
    public static final String ATTRIBUTES = "attributes";
    public static final String LATITUDE   = "latitude";
    public static final String LONGITUDE  = "longitude";

    public static final String SERVER_SCHEMA = """
            {
               "$id": "https://traccar.org/server.schema.json",
               "$schema": "https://json-schema.org/draft/2020-12/schema",
               "title": "Server",
               "type": "object",
               "properties": {
                 "id":               { "type": "integer" },
                 "attributes":       { "type": "object" },
                 "registration":     { "type": "boolean" },
                 "readonly":         { "type": "boolean" },
                 "deviceReadonly":   { "type": "boolean" },
                 "map":              { "type": ["string", "null"] },
                 "bingKey":          { "type": ["string", "null"] },
                 "mapUrl":           { "type": ["string", "null"] },
                 "latitude":         { "type": "number" },
                 "longitude":        { "type": "number" },
                 "zoom":             { "type": "integer" },
                 "forceSettings":    { "type": "boolean" },
                 "coordinateFormat": { "type": ["string", "null"] },
                 "limitCommands":    { "type": "boolean" },
                 "poiLayer":         { "type": ["string", "null"] },
                 "openIdEnabled":    { "type": "boolean" },
                 "openIdForce":      { "type": "boolean" },
                 "version":          { "type": "string" }
               }
             }
             """;

    public static final String DEVICES_SCHEMA = """
            {
               "$id": "https://traccar.org/devices.schema.json",
               "$schema": "https://json-schema.org/draft/2020-12/schema",
               "title": "Devices",
               "type": "array",
               "items": {
                   "type": "object",
                   "properties": {
                     "id":          { "type": "integer" },
                     "name":        { "type": "string" },
                     "uniqueId":    { "type": "string" },
                     "status":      { "type": "string" },
                     "disabled":    { "type": "boolean" },
                     "lastUpdate":  { "type": ["string", "null"], "format": "date-time" },
                     "positionId":  { "type": "integer" },
                     "groupId":     { "type": "integer" },
                     "phone":       { "type": ["string", "null"] },
                     "model":       { "type": ["string", "null"] },
                     "contact":     { "type": ["string", "null"] },
                     "category":    { "type": ["string", "null"] },
                     "attributes":  { "type": "object" }
                   }
               }
             }
             """;

    public static final String DEVICE_SCHEMA = """
            {
               "$id": "https://traccar.org/device.schema.json",
               "$schema": "https://json-schema.org/draft/2020-12/schema",
               "title": "Device",
               "type": "object",
               "properties": {
                 "id":          { "type": "integer" },
                 "name":        { "type": "string" },
                 "uniqueId":    { "type": "string" },
                 "status":      { "type": "string" },
                 "disabled":    { "type": "boolean" },
                 "lastUpdate":  { "type": ["string", "null"], "format": "date-time" },
                 "positionId":  { "type": "integer" },
                 "groupId":     { "type": "integer" },
                 "phone":       { "type": ["string", "null"] },
                 "model":       { "type": ["string", "null"] },
                 "contact":     { "type": ["string", "null"] },
                 "category":    { "type": ["string", "null"] },
                 "attributes":  { "type": "object" }
               }
             }
             """;

    public static final String POSITION_SCHEMA = """
            {
               "$id": "https://traccar.org/position.schema.json",
               "$schema": "https://json-schema.org/draft/2020-12/schema",
               "title": "Position",
               "type": "object",
               "properties": {
                 "id":          { "type": "integer" },
                 "deviceId":    { "type": "integer" },
                 "protocol":    { "type": "string" },
                 "deviceTime":  { "type": "string", "format": "date-time" },
                 "fixTime":     { "type": "string", "format": "date-time" },
                 "serverTime":  { "type": "string", "format": "date-time" },
                 "outdated":    { "type": "boolean" },
                 "valid":       { "type": "boolean" },
                 "latitude":    { "type": "number" },
                 "longitude":   { "type": "number" },
                 "altitude":    { "type": "number" },
                 "speed":       { "type": "number" },
                 "course":      { "type": "number" },
                 "address":     { "type": ["string", "null"] },
                 "accuracy":    { "type": "number" },
                 "network":     { "type": ["object", "null"] },
                 "geofenceIds": { "type": ["array", "null"], "items": { "type" : "integer" } },
                 "attributes":  { "type": "object" }
               }
             }
             """;

    public static final String GEOFENCE_SCHEMA = """
            {
              "$id": "https://traccar.org/geofence.schema.json",
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "type": "object",
              "properties": {
                "id":          { "type": "integer" },
                "name":        { "type": "string" },
                "description": { "type": "string" },
                "area":        { "type": "string" },
                "calendarId":  { "type": "integer" },
                "attributes":  { "type": "object" }
              }
            }
            """;

    public static final String POINT_SCHEMA = """
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "https://geojson.org/schema/GeoJSON.json",
              "title": "GeoJSON Point",
              "type": "object",
              "required": [
                "type",
                "coordinates"
              ],
              "properties": {
                "type": {
                  "type": "string",
                  "enum": [
                    "Point"
                  ]
                },
                "coordinates": {
                  "type": "array",
                  "minItems": 2,
                  "items": {
                    "type": "number"
                  }
                },
                "bbox": {
                  "type": "array",
                  "minItems": 4,
                  "items": {
                    "type": "number"
                  }
                }
              }
            }
            """;

    public static final String GEOFENCE_GEOMETRY_SCHEMA = """
            {
              "$id": "https://traccar.org/geofence-geometry.schema.json",
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$defs": {
                "coordinates": { "type": "object", "required": ["coordinates"], "properties": { "coordinates": { "type": "array" } } },
                "geometries":  { "type": "object", "required": ["geometries"], "properties": { "geometries": { "type": "array", "items": { "type": "object" } } } }
              },
              "oneOf": [
                { "$ref": "#/$defs/coordinates", "type": "object", "required": ["type"], "properties": { "type": { "const": "Point" } } },
                { "$ref": "#/$defs/coordinates", "type": "object", "required": ["type"], "properties": { "type": { "const": "LineString" } } },
                { "$ref": "#/$defs/coordinates", "type": "object", "required": ["type"], "properties": { "type": { "const": "Polygon" } } },
                { "$ref": "#/$defs/coordinates", "type": "object", "required": ["type"], "properties": { "type": { "const": "MultiPoint" } } },
                { "$ref": "#/$defs/coordinates", "type": "object", "required": ["type"], "properties": { "type": { "const": "MultiLineString" } } },
                { "$ref": "#/$defs/coordinates", "type": "object", "required": ["type"], "properties": { "type": { "const": "MultiPolygon" } } },
                { "$ref": "#/$defs/geometries", "type": "object", "required": ["type"], "properties": { "type": { "const": "GeometryCollection" } } }
              ]
            }
            """;

    public static final String GEOFENCES_SCHEMA = """
            {
              "$id": "https://traccar.org/geofences.schema.json",
                "$schema": "https://json-schema.org/draft/2020-12/schema",
                "type": "array",
                "items": {
                  "type": "object",
                  "properties": {
                    "id":          { "type": "integer" },
                    "name":        { "type": "string" },
                    "description": { "type": "string" },
                    "area":        { "type": "string" },
                    "calendarId":  { "type": "integer" },
                    "attributes":  { "type": "object" }
                  }
                }
              }
            """;
}
