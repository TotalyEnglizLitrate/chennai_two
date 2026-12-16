import type { StopMasterEntry, VehicleMode } from "@chennai-one/sdk";
import { distanceM } from "./nearby.js";

/**
 * Place-name search through OpenStreetMap's public Nominatim, so "T Nagar" or "Marina Beach" can stand in for a
 * stop name. Only the typed text is sent, and only on an explicit search (its usage policy bans autocomplete
 * and wants at most one request a second). Results are limited to the Chennai area.
 */
export interface Place {
  name: string;
  lat: number;
  lon: number;
}

const ENDPOINT = "https://nominatim.openstreetmap.org/search";
// left,top,right,bottom around Chennai and its suburbs
const VIEWBOX = "79.95,13.4,80.45,12.7";
const MIN_GAP_MS = 1100;

let lastCall = 0;
const cache = new Map<string, Place[]>();

export async function searchPlaces(query: string, signal?: AbortSignal): Promise<Place[]> {
  const q = query.trim();
  if (q.length < 3) return [];
  const hit = cache.get(q.toLowerCase());
  if (hit) return hit;
  const wait = lastCall + MIN_GAP_MS - Date.now();
  lastCall = Date.now() + Math.max(0, wait);
  if (wait > 0) await new Promise((r) => setTimeout(r, wait));
  const url = `${ENDPOINT}?${new URLSearchParams({
    q,
    format: "jsonv2",
    limit: "5",
    countrycodes: "in",
    viewbox: VIEWBOX,
    bounded: "1",
    "accept-language": "en",
  })}`;
  const res = await fetch(url, { signal, referrerPolicy: "origin" });
  if (!res.ok) throw new Error(`Place search failed (${res.status})`);
  const rows: { display_name: string; lat: string; lon: string }[] = await res.json();
  const places = rows
    .map((r) => ({ name: r.display_name, lat: Number(r.lat), lon: Number(r.lon) }))
    .filter((p) => Number.isFinite(p.lat) && Number.isFinite(p.lon));
  cache.set(q.toLowerCase(), places);
  return places;
}

/** How far a place may be from the stop it snaps to: stations of rail and metro are much sparser than bus stops. */
export function maxSnapM(mode: VehicleMode | string): number {
  return mode === "BUS" ? 1500 : 5000;
}

export function nearestStop(
  stops: StopMasterEntry[],
  at: { lat: number; lon: number },
  mode: string,
  maxM = maxSnapM(mode),
): { stop: StopMasterEntry; distanceM: number } | undefined {
  let best: { stop: StopMasterEntry; distanceM: number } | undefined;
  for (const stop of stops) {
    if (stop.vt !== mode) continue;
    const d = distanceM(at, { lat: stop.lt, lon: stop.ln });
    if (d <= maxM && (!best || d < best.distanceM)) best = { stop, distanceM: d };
  }
  return best;
}
