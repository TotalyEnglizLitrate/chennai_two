import type { LatLon, RouteStop } from "@chennai-one/sdk";

export function haversineMeters(a: LatLon, b: LatLon): number {
  const R = 6371000;
  const toRad = (d: number) => (d * Math.PI) / 180;
  const dLat = toRad(b.lat - a.lat);
  const dLon = toRad(b.lon - a.lon);
  const sinDLat = Math.sin(dLat / 2);
  const sinDLon = Math.sin(dLon / 2);
  const h =
    sinDLat * sinDLat +
    Math.cos(toRad(a.lat)) * Math.cos(toRad(b.lat)) * sinDLon * sinDLon;
  return 2 * R * Math.asin(Math.sqrt(h));
}

/**
 * nearbyDrivers only returns vehicles within a radius of one point — it has
 * no notion of "route". A single circle around the route's start point (the
 * previous approach) misses every vehicle currently further along a route
 * that's longer than that radius, which is why routes kept showing 0-1 live
 * buses. This walks the route's stops and picks a run of centers spaced so
 * their search circles don't overlap (step >= 2*radius), covering the whole
 * route with the fewest calls instead of double-querying overlapping ground.
 * Capped at maxPoints so a very long route doesn't fan out into dozens of
 * parallel requests per poll.
 */
export function sampleRouteCenters(
  stops: RouteStop[],
  radius: number,
  maxPoints: number,
): LatLon[] {
  if (stops.length === 0) return [];
  const first = { lat: stops[0].lat, lon: stops[0].lon };
  const centers: LatLon[] = [first];
  let last = first;
  for (const stop of stops) {
    if (centers.length >= maxPoints) break;
    const pt = { lat: stop.lat, lon: stop.lon };
    if (haversineMeters(last, pt) >= radius * 2) {
      centers.push(pt);
      last = pt;
    }
  }
  return centers;
}
