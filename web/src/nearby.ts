import type { LatLon, PassingRoute, StopMasterEntry } from "@chennai-one/sdk";

/** How far from the rider a stop can be and still count as "near". */
export const NEARBY_RADIUS_M = 500;
/**
 * Each stop is one backend call per refresh, so only the closest few are queried
 * (a fan-out is what tripped the rate limit before; see STACK.md).
 */
export const NEARBY_MAX_STOPS = 8;

export interface NearbyStop {
  stop: StopMasterEntry;
  distanceM: number;
}

/** Great-circle distance in metres. */
export function distanceM(a: LatLon, b: LatLon): number {
  const R = 6_371_000;
  const rad = Math.PI / 180;
  const dLat = (b.lat - a.lat) * rad;
  const dLon = (b.lon - a.lon) * rad;
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * rad) * Math.cos(b.lat * rad) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** Bus stops within [radiusM] of [at], nearest first, at most [limit]. */
export function stopsWithin(
  stops: StopMasterEntry[],
  at: LatLon,
  radiusM = NEARBY_RADIUS_M,
  limit = NEARBY_MAX_STOPS,
): NearbyStop[] {
  const found: NearbyStop[] = [];
  for (const stop of stops) {
    if (stop.vt !== "BUS") continue;
    const d = distanceM(at, { lat: stop.lt, lon: stop.ln });
    if (d <= radiusM) found.push({ stop, distanceM: d });
  }
  return found.sort((a, b) => a.distanceM - b.distanceM).slice(0, limit);
}

export interface Arrival {
  routeCode: string;
  shortName: string;
  vehicleNumber: string;
  tier: string | null;
  etaSeconds: number;
}

/** Live buses still to reach the stop, soonest first. Routes that end at the stop, and vehicles without an ETA, are left out. */
export function arrivalsFrom(routes: PassingRoute[]): Arrival[] {
  const out: Arrival[] = [];
  for (const r of routes) {
    if (r.isLastStop) continue;
    for (const v of r.liveVehicles ?? []) {
      const eta = v.eta?.eta_seconds;
      if (typeof eta !== "number" || eta < 0) continue;
      out.push({
        routeCode: r.routeCode,
        shortName: r.routeShortName,
        vehicleNumber: v.vehicleNumber,
        tier: v.serviceTierName ?? v.serviceTierType ?? null,
        etaSeconds: eta,
      });
    }
  }
  return out.sort((a, b) => a.etaSeconds - b.etaSeconds);
}

/** "Due" under a minute, "7 min", "1 h 5 min". */
export function formatEta(seconds: number): string {
  const mins = Math.round(seconds / 60);
  if (seconds < 60) return "Due";
  if (mins < 60) return `${mins} min`;
  return `${Math.floor(mins / 60)} h ${mins % 60} min`;
}

export function formatDistance(m: number): string {
  return `${Math.round(m / 10) * 10} m`;
}
