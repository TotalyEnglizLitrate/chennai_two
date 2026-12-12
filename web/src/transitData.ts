import type { ChennaiOneClient, RouteMasterSnapshot } from "@chennai-one/sdk";

export interface RouteVariant {
  code: string; // the routeCode the rest of the API needs
  longName: string; // e.g. "ISLAND GROUND To KILAMBAKKAM BUS TERMINUS" — shown to let the user pick
}

// Bump this suffix whenever Cached's shape changes — otherwise an old
// cache entry under the same key can pass the sha256 check (same server
// asset) while holding a stale, incompatible shape (this bit once: an
// earlier version cached plain route-code strings here; reading those back
// as {code, longName} objects silently produced `undefined` fields with a
// still-correct array length, which looked like "it mostly works").
const CACHE_KEY = "chennai-one-web-route-master-v2";

interface Cached {
  sha256: string;
  builtAt: number;
  // bus number (lowercased) -> every distinct route variant for that
  // number. A single bus number can legitimately cover several genuinely
  // different endpoint-pairs, not just a forward/reverse of one path (e.g.
  // "19" has 9 different destination pairs) — callers must let the user
  // pick rather than guessing one.
  byShortName: Record<string, RouteVariant[]>;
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

/**
 * The app's full offline route master list (every bus number -> every
 * route variant for it) — found via /assetManifest, hosted as a static
 * JSON snapshot on a CDN (not api.moving.tech). This is the real fix for
 * bus-number lookup: it doesn't depend on a vehicle currently being live
 * nearby, unlike the nearbyDrivers-scan approach it replaced (see
 * STACK.md). Cached in localStorage by sha256 since it's ~2.7MB and
 * doesn't change often.
 */
export async function loadRouteMaster(
  client: ChennaiOneClient,
): Promise<{ lookup: (busNumber: string) => RouteVariant[] | undefined }> {
  const manifest = await client.assetManifest(["PUBLIC_TRANSPORT_DATA"]);
  const asset = manifest.assets.find((a) => a.assetType === "PUBLIC_TRANSPORT_DATA");
  if (!asset) throw new Error("PUBLIC_TRANSPORT_DATA asset not found in manifest");

  const cachedRaw = localStorage.getItem(CACHE_KEY);
  if (cachedRaw) {
    const cached: Cached = JSON.parse(cachedRaw);
    if (cached.sha256 === asset.sha256) {
      return { lookup: (busNumber) => cached.byShortName[busNumber.trim().toLowerCase()] };
    }
  }

  const proxiedUrl = asset.url.replace("https://ny.assets.juspay.in", "/transit-assets");
  const res = await fetch(proxiedUrl);
  if (!res.ok) throw new Error(`Failed to fetch route master snapshot: ${res.status}`);
  const snapshot: RouteMasterSnapshot = await res.json();
  const byShortName = buildIndex(snapshot);

  const cached: Cached = { sha256: asset.sha256, builtAt: Date.now(), byShortName };
  try {
    localStorage.setItem(CACHE_KEY, JSON.stringify(cached));
  } catch {
    // localStorage quota exceeded (~2.7MB snapshot) — fine, just means this
    // session re-fetches next time instead of hitting the cache.
  }

  return { lookup: (busNumber) => byShortName[busNumber.trim().toLowerCase()] };
}
