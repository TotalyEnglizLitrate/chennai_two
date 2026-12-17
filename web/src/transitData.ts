import type { ChennaiOneClient, RouteMasterSnapshot, StopMasterEntry } from "@chennai-one/sdk";

export interface RouteVariant {
  code: string; // the routeCode the rest of the API needs
  longName: string; // e.g. "ISLAND GROUND To KILAMBAKKAM BUS TERMINUS" — shown to let the user pick
}

// Bump when Cached's shape changes: an old entry under the same key still passes
// the sha256 check and would read back with the wrong fields.
const CACHE_KEY = "chennai-one-web-route-master-v3";

interface Cached {
  sha256: string;
  builtAt: number;
  // bus number (lowercased) -> route variants. One number can cover genuinely different
  // routes (e.g. "19" has 9), so callers must let the user pick.
  byShortName: Record<string, RouteVariant[]>;
  stops: StopMasterEntry[];
}

function buildIndex(snapshot: RouteMasterSnapshot): Record<string, RouteVariant[]> {
  const index: Record<string, RouteVariant[]> = {};
  for (const route of snapshot.rs) {
    const key = route.sN.trim().toLowerCase();
    const variants = (index[key] ??= []);
    if (!variants.some((v) => v.code === route.cd)) {
      variants.push({ code: route.cd, longName: route.lN });
    }
  }
  return index;
}

export interface RouteMaster {
  lookup: (busNumber: string) => RouteVariant[] | undefined;
  /** A route's long name ("A To B") by route code, for showing where a bus is heading. */
  nameOf: (routeCode: string) => string | undefined;
  stops: StopMasterEntry[];
}

function nameIndex(byShortName: Record<string, RouteVariant[]>): (routeCode: string) => string | undefined {
  const names = new Map<string, string>();
  for (const variants of Object.values(byShortName)) for (const v of variants) names.set(v.code, v.longName);
  return (code) => names.get(code);
}

/**
 * Route master: bus number -> route variants, plus every stop. A CDN snapshot
 * found via /assetManifest (~2.7MB), cached in localStorage by sha256. See STACK.md.
 */
export async function loadRouteMaster(client: ChennaiOneClient): Promise<RouteMaster> {
  const manifest = await client.assetManifest(["PUBLIC_TRANSPORT_DATA"]);
  const asset = manifest.assets.find((a) => a.assetType === "PUBLIC_TRANSPORT_DATA");
  if (!asset) throw new Error("PUBLIC_TRANSPORT_DATA asset not found in manifest");

  const cachedRaw = localStorage.getItem(CACHE_KEY);
  if (cachedRaw) {
    const cached: Cached = JSON.parse(cachedRaw);
    if (cached.sha256 === asset.sha256) {
      return {
        lookup: (busNumber) => cached.byShortName[busNumber.trim().toLowerCase()],
        nameOf: nameIndex(cached.byShortName),
        stops: cached.stops,
      };
    }
  }

  const proxiedUrl = asset.url.replace("https://ny.assets.juspay.in", "/transit-assets");
  const res = await fetch(proxiedUrl);
  if (!res.ok) throw new Error(`Failed to fetch route master snapshot: ${res.status}`);
  const snapshot: RouteMasterSnapshot = await res.json();
  const byShortName = buildIndex(snapshot);

  const cached: Cached = { sha256: asset.sha256, builtAt: Date.now(), byShortName, stops: snapshot.ss };
  try {
    localStorage.setItem(CACHE_KEY, JSON.stringify(cached));
  } catch {
    // Quota exceeded: skip caching.
  }

  return { lookup: (busNumber) => byShortName[busNumber.trim().toLowerCase()], nameOf: nameIndex(byShortName), stops: snapshot.ss };
}
