import type { LatLon, PassingRoute, StopMasterEntry } from "@chennai-one/sdk";

/** How far from the rider a stop can be and still count as "near". */
export const NEARBY_RADIUS_M = 500;
/**
 * Each stop is one backend call per refresh, so only the closest few are queried
 * (a fan-out is what tripped the rate limit before; see STACK.md).
 */
export const NEARBY_MAX_STOPS = 8;

/** Most stops the rider can pin; they're queried on top of the nearby ones, so the cap keeps the fan-out small. */
export const MAX_PICKED_STOPS = 5;
const PICKED_KEY = "nearby-picked-stops";

export interface NearbyStop {
  stop: StopMasterEntry;
  /** From the rider; null when their location isn't known. */
  distanceM: number | null;
  /** Chosen by the rider rather than found by distance. */
  picked?: boolean;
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
  const found: { stop: StopMasterEntry; distanceM: number }[] = [];
  for (const stop of stops) {
    if (stop.vt !== "BUS") continue;
    const d = distanceM(at, { lat: stop.lt, lon: stop.ln });
    if (d <= radiusM) found.push({ stop, distanceM: d });
  }
  return found.sort((a, b) => a.distanceM - b.distanceM).slice(0, limit);
}

/**
 * What to query: the picked stops first (in the order picked), then the stops within the radius of [at]
 * that aren't already picked. A picked stop gets its distance when [at] is known.
 */
export function stopsToQuery(stops: StopMasterEntry[], at: LatLon | undefined, picked: StopMasterEntry[]): NearbyStop[] {
  const pinned: NearbyStop[] = picked.map((stop) => ({
    stop,
    distanceM: at ? distanceM(at, { lat: stop.lt, lon: stop.ln }) : null,
    picked: true,
  }));
  if (!at) return pinned;
  const have = new Set(picked.map((s) => s.cd));
  return [...pinned, ...stopsWithin(stops, at).filter((n) => !have.has(n.stop.cd))];
}

/** Picked stop codes survive reloads; unknown codes (a stop list update) are dropped. */
export function loadPickedStops(stops: StopMasterEntry[]): StopMasterEntry[] {
  try {
    const codes: unknown = JSON.parse(localStorage.getItem(PICKED_KEY) ?? "[]");
    if (!Array.isArray(codes)) return [];
    const byCode = new Map(stops.map((s) => [s.cd, s]));
    return codes.flatMap((c) => (typeof c === "string" && byCode.has(c) ? [byCode.get(c)!] : [])).slice(0, MAX_PICKED_STOPS);
  } catch {
    return [];
  }
}

export function savePickedStops(picked: StopMasterEntry[]) {
  localStorage.setItem(PICKED_KEY, JSON.stringify(picked.map((s) => s.cd)));
}

/** Where a route ends, from its long name ("A To B" gives "B"); null when the name doesn't say. */
export function destinationOf(longName: string | undefined): string | null {
  if (!longName) return null;
  const parts = longName.split(/\s+to\s+/i);
  const last = parts.length > 1 ? parts[parts.length - 1].trim() : "";
  return last || null;
}

/** Looks up a route's destination by its code. */
export type DestinationOf = (routeCode: string) => string | null;

export interface Arrival {
  routeCode: string;
  shortName: string;
  destination: string | null;
  vehicleNumber: string;
  tier: string | null;
  etaSeconds: number;
}

/** Live buses still to reach the stop, soonest first. Routes that end at the stop, and vehicles without an ETA, are left out. */
export function arrivalsFrom(routes: PassingRoute[], destOf: DestinationOf = () => null): Arrival[] {
  const out: Arrival[] = [];
  for (const r of routes) {
    if (r.isLastStop) continue;
    for (const v of r.liveVehicles ?? []) {
      const eta = v.eta?.eta_seconds;
      if (typeof eta !== "number" || eta < 0) continue;
      out.push({
        routeCode: r.routeCode,
        shortName: r.routeShortName,
        destination: destOf(r.routeCode),
        vehicleNumber: v.vehicleNumber,
        tier: v.serviceTierName ?? v.serviceTierType ?? null,
        etaSeconds: eta,
      });
    }
  }
  return out.sort((a, b) => a.etaSeconds - b.etaSeconds);
}

export interface Scheduled {
  routeCode: string;
  shortName: string;
  destination: string | null;
  tier: string | null;
  /** When the timetable says it reaches the stop, in ms since the epoch. */
  atMs: number;
}

/** Scheduled times can arrive in seconds or milliseconds; tell them apart by size. */
function unixToMs(t: number): number {
  return t > 1e12 ? t : t * 1000;
}

/**
 * Timetabled buses for the stop that aren't already running (no live vehicle with the same number), soonest
 * first. A time already more than a minute past is dropped. Routes that end at the stop are left out.
 */
export function scheduledFrom(routes: PassingRoute[], nowMs: number, destOf: DestinationOf = () => null): Scheduled[] {
  const out: Scheduled[] = [];
  for (const r of routes) {
    if (r.isLastStop) continue;
    const live = new Set((r.liveVehicles ?? []).map((v) => v.vehicleNumber).filter(Boolean));
    for (const v of r.schedules ?? []) {
      if (v.vehicleNumber && live.has(v.vehicleNumber)) continue;
      const unix = v.eta?.arrival_time_unix;
      const eta = v.eta?.eta_seconds;
      const atMs =
        typeof unix === "number" && unix > 0 ? unixToMs(unix) : typeof eta === "number" && eta > 0 ? nowMs + eta * 1000 : null;
      if (atMs === null || atMs < nowMs - 60_000) continue;
      out.push({ routeCode: r.routeCode, shortName: r.routeShortName, destination: destOf(r.routeCode), tier: v.serviceTierName ?? v.serviceTierType ?? null, atMs });
    }
  }
  return out.sort((a, b) => a.atMs - b.atMs);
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
