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
  // fadeAnimation off: no per-tile opacity transitions (costly in phone WebViews).
  const map = L.map(elementId, { fadeAnimation: false }).setView([center.lat, center.lon], 14);
  L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    attribution: "&copy; OpenStreetMap contributors",
    maxZoom: 19,
    updateWhenZooming: false, // don't fetch tiles for the in-between zoom levels of a pinch
    keepBuffer: 3,
  }).addTo(map);
  // On phones the bottom sheet covers the bottom-right corner, and the OSM
  // attribution has to stay visible — move it to the top right.
  if (window.matchMedia("(max-width: 760px)").matches) map.attributionControl.setPosition("topright");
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

  isArmed(): boolean {
    return this.armed !== null;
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

// At this zoom and above, stops are drawn individually; below it they are
// grouped into count bubbles. Grid cell size in screen pixels.
const CLUSTER_MAX_ZOOM = 15;
const CLUSTER_CELL_PX = 50;

/**
 * Every bus stop city-wide (8000+) — the idle backdrop shown when no route
 * or search is on screen. Zoomed out, stops are grouped by a screen-space
 * grid into count bubbles (click one to zoom in); zoomed in they're small
 * dots on a shared canvas renderer. Only stops inside the padded viewport
 * are processed, so cost tracks what's visible, not the 8000 total.
 * (Hand-rolled instead of leaflet.markercluster to avoid another dependency.)
 */
export class AllStopsLayer {
  private group = L.layerGroup();
  private visible = false;
  // A padding of 0.5 makes the canvas 4x the viewport's pixels, which is heavy at
  // phone pixel ratios; 0.2 still covers a normal drag before moveend redraws it.
  private renderer = L.canvas({ padding: 0.2 });
  private stops: StopMasterEntry[];
  private rebuildBound = () => this.rebuild();
  // The cluster bubbles are DOM markers; animating ~200 of them through a zoom
  // is what hitches, so drop them for the animation and rebuild at moveend.
  private hideBound = () => this.group.clearLayers();

  constructor(
    private map: L.Map,
    stops: StopMasterEntry[],
    private onStopClick?: (stop: StopMasterEntry) => void,
  ) {
    this.stops = stops.filter((s) => s.vt === "BUS");
  }

  setVisible(visible: boolean) {
    if (visible === this.visible) return;
    this.visible = visible;
    if (visible) {
      this.group.addTo(this.map);
      this.map.on("moveend", this.rebuildBound); // also fires after zoom
      this.map.on("zoomstart", this.hideBound);
      this.rebuild();
    } else {
      this.map.off("moveend", this.rebuildBound);
      this.map.off("zoomstart", this.hideBound);
      this.group.clearLayers();
      this.group.remove();
    }
  }

  private dot(s: StopMasterEntry): L.CircleMarker {
    return L.circleMarker([s.lt, s.ln], {
      renderer: this.renderer,
      radius: 5,
      color: "#005fcc", // deep blue outline keeps the dot readable on any tile colour
      fillColor: "#00d9ff", // bright cyan
      fillOpacity: 1,
      weight: 2,
    })
      .bindTooltip(s.pf ? `${s.nm} — ${s.pf}` : s.nm)
      .on("click", () => this.onStopClick?.(s));
  }

  private rebuild() {
    this.group.clearLayers();
    const zoom = Math.round(this.map.getZoom());
    const bounds = this.map.getBounds().pad(0.3);
    const inView = this.stops.filter((s) => bounds.contains([s.lt, s.ln]));

    if (zoom > CLUSTER_MAX_ZOOM) {
      for (const s of inView) this.dot(s).addTo(this.group);
      return;
    }

    const cells = new Map<string, StopMasterEntry[]>();
    for (const s of inView) {
      const p = this.map.project([s.lt, s.ln], zoom);
      const key = `${Math.floor(p.x / CLUSTER_CELL_PX)}:${Math.floor(p.y / CLUSTER_CELL_PX)}`;
      const cell = cells.get(key);
      if (cell) cell.push(s);
      else cells.set(key, [s]);
    }

    for (const members of cells.values()) {
      if (members.length === 1) {
        this.dot(members[0]).addTo(this.group);
        continue;
      }
      const lat = members.reduce((a, s) => a + s.lt, 0) / members.length;
      const lng = members.reduce((a, s) => a + s.ln, 0) / members.length;
      const n = members.length;
      const size = n < 10 ? 12 : n < 100 ? 15 : n < 1000 ? 19 : 24;
      L.marker([lat, lng], {
        icon: L.divIcon({
          className: "stop-cluster",
          html: `<span>${members.length}</span>`,
          iconSize: [size, size],
        }),
      })
        .on("click", () => {
          const b = L.latLngBounds(members.map((s): L.LatLngTuple => [s.lt, s.ln]));
          // Stops at one spot would fit to max zoom; always at least zoom in.
          this.map.fitBounds(b, { padding: [40, 40], maxZoom: CLUSTER_MAX_ZOOM + 2 });
        })
        .addTo(this.group);
    }
  }
}

export type StopRole = "origin" | "destination";

/** Ringed markers for the stops picked as From/To for stop-to-stop search. */
export class StopSelectionLayer {
  private markers: Partial<Record<StopRole, L.CircleMarker>> = {};

  constructor(private map: L.Map) {}

  set(role: StopRole, stop: StopMasterEntry | undefined) {
    this.markers[role]?.remove();
    delete this.markers[role];
    if (!stop) return;
    const color = role === "origin" ? "#2e7d32" : "#c62828";
    this.markers[role] = L.circleMarker([stop.lt, stop.ln], {
      radius: 10,
      color,
      fillColor: color,
      fillOpacity: 0.25,
      weight: 3,
      interactive: false,
    })
      .bindTooltip(`${role === "origin" ? "From" : "To"}: ${stop.nm}`, { permanent: true, direction: "top", offset: [0, -8] })
      .addTo(this.map);
  }

  clear() {
    this.set("origin", undefined);
    this.set("destination", undefined);
  }
}
