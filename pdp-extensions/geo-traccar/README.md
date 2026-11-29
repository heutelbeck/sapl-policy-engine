# Traccar for SAPL PDPs

This module connects policies with [Traccar](https://www.traccar.org/) GPS tracking servers.

- The policy information point `traccar` offers devices, positions and geofences of servers that the operator configures. Positions and geofences come in the form of Traccar or as GeoJSON for the function library `geo`.
- The function library `traccar` converts positions and geofences that are already in an authorization subscription or an attribute.

| Function | Result |
| --- | --- |
| `traccar.traccarPositionToGeoJSON(position)` | A `Point` with the longitude first and the altitude, if there is one. |
| `traccar.traccarGeofenceToGeoJson(geofence)` | The geometry of the geofence with the longitude first. A `CIRCLE` becomes a polygon that is never larger than the circle, a `LINESTRING` stays a line. |
| `traccar.traccarGeofenceDistance(geofence)` | The distance in meters up to which a position near a `LINESTRING` counts as inside. |

```sapl
policy "at the depot"
permit
    var position = subject.device.<traccar.position>;
    var fence    = resource.depot.<traccar.geofenceGeometry>;
    geo.covers(fence, position);

policy "on the route"
permit
    var route    = resource.route.<traccar.traccarGeofence>;
    var position = subject.device.<traccar.position>;
    geo.isWithinGeodesicDistance(position, traccar.traccarGeofenceToGeoJson(route), traccar.traccarGeofenceDistance(route));
```

The configuration of servers and credentials is described in the documentation of the policy information point.
