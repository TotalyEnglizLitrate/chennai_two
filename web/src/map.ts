import L from "leaflet";
import "leaflet/dist/leaflet.css";
import type { LatLon, RouteStop, StopMasterEntry } from "@chennai-one/sdk";

// The minimal shape LiveBusLayer needs — both TrackedVehicle (nearbyDrivers)
// and LiveRouteVehicle (routeServiceability) have these fields, just under
// different names, so callers map to this instead of the layer caring which
// source the data came from.
export interface DisplayVehicle {
  vehicleNumber: string;
  position: LatLon;
  bearing: number;
  label: string;
  /** e.g. "Ordinary" / "Executive" — shown in the tooltip. */
  tier?: string | null;
}

export function createMap(elementId: string, center: { lat: number; lon: number }): L.Map {
  const map = L.map(elementId).setView([center.lat, center.lon], 14);
  // Esri's "Light Gray Canvas" basemap: flat, minimal, no text/POI clutter —
  // and unlike CARTO's basemap tiles, doesn't require an API key. Markers
  // (stops, buses) stay the focus instead of competing with street labels.
  L.tileLayer(
    "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Light_Gray_Base/MapServer/tile/{z}/{y}/{x}",
    {
      attribution: "Tiles &copy; Esri",
      maxZoom: 16,
    },
  ).addTo(map);
  return map;
}

const stopIcon = L.divIcon({
  className: "stop-marker",
  iconSize: [10, 10],
});

// bearing is compass degrees (0 = north, clockwise) — matches a CSS
// rotate() applied to an upward-pointing arrow directly, no offset needed.
// Bus numbers run up to 5 characters (e.g. "515ET") — size the box to the
// label instead of a fixed width, or longer ones get clipped/misaligned.
function busIcon(label: string, bearing: number) {
  const width = 20 + label.length * 7;
  return L.divIcon({
    className: "bus-marker",
    html: `<span class="bus-arrow" style="transform: rotate(${bearing}deg)">&#9650;</span>${label}`,
    iconSize: [width, 18],
  });
}

/**
 * Keeps one marker per vehicle number and moves it, instead of clearing and
 * re-creating markers on every poll — the jank/clunkiness in the original
 * app's tracking screen looked like exactly this kind of thrash. This is the
 * main thing actually worth A/B-ing.
 */
export class LiveBusLayer {
  private markers = new Map<string, L.Marker>();

  constructor(private map: L.Map) {}

  update(vehicles: DisplayVehicle[]) {
    const seen = new Set<string>();
    for (const v of vehicles) {
      seen.add(v.vehicleNumber);
      const pos: L.LatLngTuple = [v.position.lat, v.position.lon];
      let marker = this.markers.get(v.vehicleNumber);
      if (!marker) {
        marker = L.marker(pos, { icon: busIcon(v.label, v.bearing) })
          .bindTooltip(`${v.label} (${v.vehicleNumber})${v.tier ? ` — ${v.tier}` : ""}`)
          .addTo(this.map);
        this.markers.set(v.vehicleNumber, marker);
      } else {
        marker.setLatLng(pos); // move, don't recreate
        marker.setTooltipContent(`${v.label} (${v.vehicleNumber})${v.tier ? ` — ${v.tier}` : ""}`);
        // Rotate the arrow directly instead of swapping the whole icon
        // (setIcon would tear down and rebuild the marker's DOM node).
        const arrow = marker.getElement()?.querySelector<HTMLElement>(".bus-arrow");
        if (arrow) arrow.style.transform = `rotate(${v.bearing}deg)`;
      }
    }
    // drop markers for vehicles no longer reported
    for (const [num, marker] of this.markers) {
      if (!seen.has(num)) {
        marker.remove();
        this.markers.delete(num);
      }
    }
  }

  /** Drops every marker — call when switching to a different route. */
  clear() {
    for (const marker of this.markers.values()) marker.remove();
    this.markers.clear();
  }
}

/** Clears the previous route's stop markers before drawing the new route's. */
export class StopLayer {
  private markers: L.Marker[] = [];

  constructor(private map: L.Map) {}

  setStops(stops: RouteStop[]) {
    for (const marker of this.markers) marker.remove();
    this.markers = stops.map((stop) =>
      L.marker([stop.lat, stop.lon], { icon: stopIcon }).bindTooltip(stop.name).addTo(this.map),
    );
  }
}

// Distinct, readable on the light-gray basemap; cycles if there are more
// candidate routes than colors (rare — routesBetweenStops results are
// capped well below this length, see main.ts).
export const ROUTE_OVERLAY_COLORS = [
  "#e6194b",
  "#3cb44b",
  "#4363d8",
  "#f58231",
  "#911eb4",
  "#42d4f4",
  "#f032e6",
  "#9a6324",
  "#808000",
  "#008080",
];

export interface OverlayRoute {
  code: string;
  shortName: string;
  stops: RouteStop[];
}

/**
 * Shows several routes' full paths at once, each in its own color — used by
 * point-to-point search ("what buses go from A to B"), where there can be
 * several genuinely different candidate routes to compare, unlike the
 * single-route live-tracking view.
 */
export class RouteOverlayLayer {
  private layers: L.Layer[] = [];

  constructor(private map: L.Map) {}

  show(routes: OverlayRoute[]) {
    this.clear();
    routes.forEach((route, i) => {
      const color = ROUTE_OVERLAY_COLORS[i % ROUTE_OVERLAY_COLORS.length];
      const ordered = [...route.stops].sort((a, b) => a.sequenceNum - b.sequenceNum);
      const latlngs: L.LatLngTuple[] = ordered.map((s) => [s.lat, s.lon]);
      this.layers.push(L.polyline(latlngs, { color, weight: 4, opacity: 0.7 }).addTo(this.map));
      for (const stop of ordered) {
        this.layers.push(
          L.circleMarker([stop.lat, stop.lon], {
            radius: 4,
            color,
            fillColor: color,
            fillOpacity: 0.9,
            weight: 1,
          })
            .bindTooltip(`${stop.name} — ${route.shortName}`)
            .addTo(this.map),
        );
      }
    });
    const allPoints = routes.flatMap((r) => r.stops.map((s): L.LatLngTuple => [s.lat, s.lon]));
    if (allPoints.length > 0) {
      this.map.fitBounds(L.latLngBounds(allPoints), { padding: [30, 30] });
    }
  }

  clear() {
    for (const layer of this.layers) layer.remove();
    this.layers = [];
  }
}

export type PinKind = "start" | "end";

/**
 * The two draggable start/end pins for pin-based route search. Pins are
 * placed by clicking the map while a kind is armed (arm()), and can then be
 * dragged to fine-tune. onChange fires whenever either pin is set or moved.
 */
export class PinLayer {
  private markers: Partial<Record<PinKind, L.Marker>> = {};
  private armed: PinKind | null = null;

  constructor(
    private map: L.Map,
    private onChange: () => void,
  ) {
    map.on("click", (e: L.LeafletMouseEvent) => {
      if (!this.armed) return;
      this.set(this.armed, { lat: e.latlng.lat, lon: e.latlng.lng });
      this.armed = null;
      map.getContainer().classList.remove("pin-armed");
    });
  }

  /** The next map click places this pin. */
  arm(kind: PinKind) {
    this.armed = kind;
    this.map.getContainer().classList.add("pin-armed");
  }

  set(kind: PinKind, pos: LatLon) {
    this.markers[kind]?.remove();
    const marker = L.marker([pos.lat, pos.lon], {
      draggable: true,
      icon: L.divIcon({
        className: `pin-marker pin-${kind}`,
        html: kind === "start" ? "A" : "B",
        iconSize: [24, 24],
        iconAnchor: [12, 12],
      }),
    }).addTo(this.map);
    marker.on("dragend", () => this.onChange());
    this.markers[kind] = marker;
    this.onChange();
  }

  get(kind: PinKind): LatLon | undefined {
    const ll = this.markers[kind]?.getLatLng();
    return ll ? { lat: ll.lat, lon: ll.lng } : undefined;
  }

  clear() {
    for (const m of Object.values(this.markers)) m?.remove();
    this.markers = {};
    this.armed = null;
    this.map.getContainer().classList.remove("pin-armed");
    this.onChange();
  }
}

/**
 * Every bus stop city-wide (8000+) as small dots — the idle backdrop shown
 * when no route or search is on screen. Drawn on a shared canvas renderer:
 * thousands of DOM markers would make panning sluggish.
 */
export class AllStopsLayer {
  private group = L.layerGroup();
  private visible = false;

  constructor(
    private map: L.Map,
    stops: StopMasterEntry[],
  ) {
    const renderer = L.canvas({ padding: 0.5 });
    for (const s of stops) {
      if (s.vt !== "BUS") continue;
      L.circleMarker([s.lt, s.ln], {
        renderer,
        radius: 3,
        color: "#555",
        fillColor: "#888",
        fillOpacity: 0.7,
        weight: 1,
      })
        .bindTooltip(s.pf ? `${s.nm} — ${s.pf}` : s.nm)
        .addTo(this.group);
    }
  }

  setVisible(visible: boolean) {
    if (visible === this.visible) return;
    this.visible = visible;
    if (visible) this.group.addTo(this.map);
    else this.group.remove();
  }
}
