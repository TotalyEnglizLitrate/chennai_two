import { splitOverlaps } from "./routeOverlap.js";
import L from "leaflet";
import "leaflet/dist/leaflet.css";
import "maplibre-gl/dist/maplibre-gl.css";
import { maplibreGL } from "@maplibre/maplibre-gl-leaflet";
import { setWorkerUrl, type StyleSpecification } from "maplibre-gl";
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?url";

// MapLibre finds its web worker by resolving "./maplibre-gl-worker.mjs" next to its own module. Once bundled
// into /assets/index-*.js that file doesn't exist there (blank map in production), so hand it the emitted URL.
setWorkerUrl(workerUrl);
import type { LatLon, RouteStop, StopMasterEntry, VehicleMode } from "@chennai-one/sdk";

// Common shape for both vehicle sources (nearbyDrivers, routeServiceability).
export interface DisplayVehicle {
  vehicleNumber: string;
  position: LatLon;
  bearing: number;
  label: string;
  /** e.g. "Ordinary" / "Executive" — shown in the tooltip. */
  tier?: string | null;
  availableSeats?: number | null;
  occupiedSeats?: number | null;
  /** True for a bus that hasn't started its trip yet. */
  startsLater?: boolean;
  /** ISO time of the last position fix. */
  updatedAt?: string | null;
  /** Its next stops, soonest first. */
  next?: { name: string; minutes: number }[];
}

/** The info shown for a bus, on hover and in its click popup. API strings go in as text, never HTML. */
function busInfo(v: DisplayVehicle, only: boolean, onToggle?: () => void): HTMLElement {
  const box = document.createElement("div");
  box.className = "bus-info";
  const line = (text: string, cls = "") => {
    const d = document.createElement("div");
    if (cls) d.className = cls;
    d.textContent = text;
    box.appendChild(d);
  };
  line(`${v.label} (${v.vehicleNumber})`, "bus-info-title");
  line([v.tier ?? "Unknown type", v.startsLater ? "starts later" : ""].filter(Boolean).join(" · "));
  const seats = [
    v.availableSeats != null ? `${v.availableSeats} seats free` : "",
    v.occupiedSeats != null ? `${v.occupiedSeats} occupied` : "",
  ].filter(Boolean);
  if (seats.length) line(seats.join(" · "));
  if (v.updatedAt) {
    const age = Math.max(0, Math.round((Date.now() - new Date(v.updatedAt).getTime()) / 1000));
    if (Number.isFinite(age)) line(`Position ${age < 60 ? `${age} s` : `${Math.round(age / 60)} min`} ago`, "bus-info-dim");
  }
  for (const n of v.next ?? []) line(`Next: ${n.name} · ${n.minutes} min`, "bus-info-dim");
  if (onToggle) {
    const b = document.createElement("button");
    b.type = "button";
    b.textContent = only ? "Show all buses" : "Track only this bus";
    b.addEventListener("click", onToggle);
    box.appendChild(b);
  }
  return box;
}

// Dark basemap = the light "positron" style (same fonts, label sizes, which places/roads show) with only the
// colours swapped, so it is as legible as the light map. Geometry colours are set per layer id; every text
// layer gets light text on a dark halo.
const DARK_COLOURS: Record<string, Record<string, string>> = {
  background: { "background-color": "#16171f" },
  park: { "fill-color": "#1c2824" },
  landcover_wood: { "fill-color": "#1c2824" },
  water: { "fill-color": "#1b2c42" },
  waterway: { "line-color": "#1b2c42" },
  landuse_residential: { "fill-color": "#1a1b25" },
  building: { "fill-color": "#1f2030", "fill-outline-color": "#292b3e" },
  tunnel_motorway_casing: { "line-color": "#12131a" },
  tunnel_motorway_inner: { "line-color": "#1f212e" },
  "aeroway-taxiway": { "line-color": "#1f212e" },
  "aeroway-runway-casing": { "line-color": "#1f212e" },
  "aeroway-area": { "fill-color": "#232536" },
  "aeroway-runway": { "line-color": "#343750" },
  road_area_pier: { "fill-color": "#16171f" },
  road_pier: { "line-color": "#16171f" },
  highway_path: { "line-color": "#1d1f2b" },
  highway_minor: { "line-color": "#1f212e" },
  highway_major_casing: { "line-color": "#121319" },
  highway_major_inner: { "line-color": "#2d3044" },
  highway_major_subtle: { "line-color": "#22243a" },
  highway_motorway_casing: { "line-color": "#121319" },
  highway_motorway_inner: { "line-color": "#363a52" },
  highway_motorway_subtle: { "line-color": "#22243a" },
  highway_motorway_bridge_casing: { "line-color": "#121319" },
  highway_motorway_bridge_inner: { "line-color": "#363a52" },
  railway_transit: { "line-color": "#262839" },
  railway_transit_dashline: { "line-color": "#16171f" },
  railway_service: { "line-color": "#262839" },
  railway_service_dashline: { "line-color": "#16171f" },
  railway: { "line-color": "#262839" },
  railway_dashline: { "line-color": "#16171f" },
  boundary_3: { "line-color": "#3a3d57" },
  boundary_2: { "line-color": "#3a3d57" },
  boundary_disputed: { "line-color": "#3a3d57" },
};

const DARK_TEXT = "#f2f5ff";
const DARK_TEXT_SOFT = "#bcc4e6"; // the light style's grey (minor/path/waterway) labels
const DARK_WATER_TEXT = "#8fb4ff";
const DARK_HALO = "rgba(15,16,22,0.9)";

// Major roads read heavy in dark; thin them a tad. Zoom-driven widths are ["interpolate", type, ["zoom"], z, w, ...],
// and a zoom expression has to stay at the top level, so scale each stop's width rather than wrapping it.
const DARK_MAJOR_ROAD_WIDTH = 0.8;
const isMajorRoad = (id: string) => /^(highway_major|highway_motorway|tunnel_motorway)/.test(id);
function scaleWidth(width: unknown, k: number): unknown {
  if (typeof width === "number") return width * k;
  if (Array.isArray(width) && width[0] === "interpolate") {
    return width.map((v, i) => (i >= 4 && i % 2 === 0 && typeof v === "number" ? v * k : v));
  }
  return width;
}

function recolourDark(style: StyleSpecification): StyleSpecification {
  for (const layer of style.layers) {
    const paint = (layer.paint ??= {}) as Record<string, unknown>;
    Object.assign(paint, DARK_COLOURS[layer.id]);
    if (layer.type === "line" && isMajorRoad(layer.id) && paint["line-width"] !== undefined) {
      paint["line-width"] = scaleWidth(paint["line-width"], DARK_MAJOR_ROAD_WIDTH);
    }
    if (layer.type === "symbol" && typeof paint["text-color"] === "string") {
      paint["text-color"] = /^(highway-name-path|highway-name-minor|highway-name-major|waterway_line_label|airport)$/.test(layer.id)
        ? DARK_TEXT_SOFT // checked first: waterway_line_label also starts with "water"
        : layer.id.startsWith("water")
          ? DARK_WATER_TEXT
          : DARK_TEXT;
      paint["text-halo-color"] = DARK_HALO;
    }
  }
  return style;
}

export function createMap(
  elementId: string,
  center: { lat: number; lon: number },
  themeButton: HTMLButtonElement,
): L.Map {
  // fadeAnimation off: no per-tile opacity transitions (costly in phone WebViews).
  const map = L.map(elementId, { fadeAnimation: false }).setView([center.lat, center.lon], 14);
  // OpenFreeMap vector tiles (no key, no rate limit): roads, area names and soft land-use blocks without
  // raster terrain detail. "positron" is the clean light style. Its "dark" style is near-black on black,
  // so we recolour the light style instead (see recolourDark). Follows the site theme toggle unless pinned below.
  const STYLES = "https://tiles.openfreemap.org/styles";
  const styleFor = async (theme: string | undefined): Promise<string | StyleSpecification> => {
    if (theme !== "dark") return `${STYLES}/positron`;
    try {
      return recolourDark(await (await fetch(`${STYLES}/positron`)).json());
    } catch {
      return `${STYLES}/positron`;
    }
  };
  const base = maplibreGL({ style: `${STYLES}/positron` }).addTo(map);

  // The map's theme can follow the site's toggle ("site") or be pinned light/dark independently of it.
  type MapTheme = "site" | "light" | "dark";
  const MAP_THEME_KEY = "chennai-two-map-theme";
  let pref: MapTheme = "site";
  try {
    const saved = localStorage.getItem(MAP_THEME_KEY);
    if (saved === "light" || saved === "dark") pref = saved;
  } catch {
    // storage unavailable: stay on "site"
  }
  const effectiveTheme = () => (pref === "site" ? document.documentElement.dataset.theme : pref);
  let applied: string | undefined = "light"; // the stock style above is the light one
  let applySeq = 0;
  const applyTheme = async () => {
    const theme = effectiveTheme() === "dark" ? "dark" : "light";
    if (theme === applied) return;
    const seq = ++applySeq;
    const style = await styleFor(theme);
    if (seq !== applySeq) return; // a newer choice superseded this one while the style loaded
    applied = theme;
    base.getMaplibreMap().setStyle(style);
  };
  void applyTheme();

  // One header button cycles site -> light -> dark; its glyph shows the current pick.
  const THEME_CYCLE: { value: MapTheme; glyph: string; label: string }[] = [
    { value: "site", glyph: "◐", label: "Map follows the site theme" },
    { value: "light", glyph: "☀", label: "Map pinned light" },
    { value: "dark", glyph: "☾", label: "Map pinned dark" },
  ];
  const paintThemeButton = () => {
    const cur = THEME_CYCLE.find((o) => o.value === pref)!;
    const next = THEME_CYCLE[(THEME_CYCLE.indexOf(cur) + 1) % THEME_CYCLE.length];
    themeButton.textContent = `▦${cur.glyph}`;
    themeButton.title = `${cur.label}. Click for: ${next.label.toLowerCase()}`;
    themeButton.setAttribute("aria-label", `${cur.label}. Switch to: ${next.label.toLowerCase()}`);
  };
  themeButton.addEventListener("click", () => {
    pref = THEME_CYCLE[(THEME_CYCLE.findIndex((o) => o.value === pref) + 1) % THEME_CYCLE.length].value;
    try {
      if (pref === "site") localStorage.removeItem(MAP_THEME_KEY);
      else localStorage.setItem(MAP_THEME_KEY, pref);
    } catch {
      // not persisted
    }
    paintThemeButton();
    void applyTheme();
  });
  paintThemeButton();
  map.attributionControl.addAttribution(
    '&copy; <a href="https://openfreemap.org">OpenFreeMap</a> &copy; <a href="https://www.openmaptiles.org/">OpenMapTiles</a> Data from <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>',
  );
  new MutationObserver(() => void applyTheme()).observe(document.documentElement, {
    attributes: true,
    attributeFilter: ["data-theme"],
  });
  // The phone bottom sheet covers the bottom-right; keep the required attribution visible.
  if (window.matchMedia("(max-width: 760px)").matches) map.attributionControl.setPosition("topright");
  return map;
}

/**
 * "Locate me" button (top-right, under the zoom buttons). Location is off until it is pressed: the first press makes
 * the browser ask for permission, then a precise (GPS) watch moves a dot and an accuracy circle, and the first fix
 * centres the map. Pressing again stops the watch and removes the dot.
 */
export function addLocateControl(map: L.Map, say: (message: string) => void) {
  const Locate = L.Control.extend({
    onAdd() {
      const box = L.DomUtil.create("div", "leaflet-bar leaflet-control locate-control");
      const btn = L.DomUtil.create("button", "locate-btn", box) as HTMLButtonElement;
      btn.type = "button";
      L.DomEvent.disableClickPropagation(box);

      let watchId: number | undefined;
      let dot: L.CircleMarker | undefined;
      let ring: L.Circle | undefined;
      let centred = false;

      const paint = () => {
        const on = watchId !== undefined;
        btn.textContent = "\u25CE"; // ◎
        btn.classList.toggle("on", on);
        btn.setAttribute("aria-pressed", String(on));
        const label = on ? "Stop showing my location" : "Show my location";
        btn.title = label;
        btn.setAttribute("aria-label", label);
      };
      const stop = () => {
        if (watchId !== undefined) navigator.geolocation.clearWatch(watchId);
        watchId = undefined;
        dot?.remove();
        ring?.remove();
        dot = ring = undefined;
        paint();
      };
      const onFix = (pos: GeolocationPosition) => {
        const at = L.latLng(pos.coords.latitude, pos.coords.longitude);
        if (!dot) {
          ring = L.circle(at, { radius: pos.coords.accuracy, interactive: false, className: "locate-ring" }).addTo(map);
          dot = L.circleMarker(at, { radius: 8, interactive: false, className: "locate-dot" }).addTo(map);
        } else {
          dot.setLatLng(at);
          ring!.setLatLng(at).setRadius(pos.coords.accuracy);
        }
        if (!centred) {
          centred = true;
          map.setView(at, Math.max(map.getZoom(), 16));
        }
      };
      const onError = (err: GeolocationPositionError) => {
        if (err.code === err.TIMEOUT) return; // keep waiting for a fix
        stop();
        say(
          err.code === err.PERMISSION_DENIED
            ? "Location is blocked for this site. Allow it in your browser's site settings to use Locate."
            : "Couldn't work out where you are. Check that location is turned on for your device.",
        );
      };

      btn.addEventListener("click", () => {
        if (watchId !== undefined) return stop();
        if (!("geolocation" in navigator)) return say("This browser can't share your location.");
        centred = false;
        watchId = navigator.geolocation.watchPosition(onFix, onError, { enableHighAccuracy: true, maximumAge: 5000, timeout: 20000 });
        paint();
      });
      paint();
      return box;
    },
  });
  new Locate({ position: "topright" }).addTo(map);
}

const stopIcon = L.divIcon({
  className: "stop-marker",
  iconSize: [10, 10],
});

// bearing is compass degrees, used as a CSS rotate on an up-pointing arrow.
// Labels run up to 5 characters ("515ET"), so the box is sized to fit.
function busIcon(label: string, bearing: number) {
  const width = 20 + label.length * 7;
  return L.divIcon({
    className: "bus-marker",
    html: `<span class="bus-arrow" style="transform: rotate(${bearing}deg)">&#9650;</span>${label}`,
    iconSize: [width, 18],
  });
}

/** One marker per vehicle, moved in place instead of recreated on every poll. */
export class LiveBusLayer {
  private markers = new Map<string, L.Marker>();
  private last: DisplayVehicle[] = [];
  /** When set, only this bus is drawn (a ticketed bus tracked on its own). Survives route changes. */
  private only: string | null = null;
  /** Called when the popup's button flips the single-bus mode, so the UI can mirror it. */
  onOnlyChange: (only: string | null) => void = () => {};

  constructor(private map: L.Map) {}

  get trackedOnly() {
    return this.only;
  }

  setOnly(number: string | null) {
    this.only = number;
    this.update(this.last);
    this.onOnlyChange(number);
  }

  update(vehicles: DisplayVehicle[]) {
    this.last = vehicles;
    const seen = new Set<string>();
    for (const v of vehicles) {
      if (this.only && v.vehicleNumber !== this.only) continue;
      seen.add(v.vehicleNumber);
      const pos: L.LatLngTuple = [v.position.lat, v.position.lon];
      const toggle = () => this.setOnly(this.only === v.vehicleNumber ? null : v.vehicleNumber);
      const isOnly = this.only === v.vehicleNumber;
      let marker = this.markers.get(v.vehicleNumber);
      if (!marker) {
        marker = L.marker(pos, { icon: busIcon(v.label, v.bearing) })
          .bindTooltip(busInfo(v, isOnly), { direction: "top", offset: [0, -8] })
          .bindPopup(busInfo(v, isOnly, toggle))
          .addTo(this.map);
        this.markers.set(v.vehicleNumber, marker);
      } else {
        marker.setLatLng(pos); // move, don't recreate
        marker.setTooltipContent(busInfo(v, isOnly));
        marker.setPopupContent(busInfo(v, isOnly, toggle));
        // Rotate in place; setIcon would rebuild the marker's DOM node.
        const arrow = marker.getElement()?.querySelector<HTMLElement>(".bus-arrow");
        if (arrow) arrow.style.transform = `rotate(${v.bearing}deg)`;
      }
    }
    for (const [num, marker] of this.markers) {
      if (!seen.has(num)) {
        marker.remove();
        this.markers.delete(num);
      }
    }
  }

  /** The route changed or was cleared: drop the markers (single-bus mode is kept; use setOnly(null) to end it). */
  clear() {
    for (const marker of this.markers.values()) marker.remove();
    this.markers.clear();
    this.last = [];
  }

  /** Centre the map on [number] if it's currently drawn. */
  focus(number: string) {
    const m = this.markers.get(number);
    if (m) this.map.setView(m.getLatLng(), Math.max(this.map.getZoom(), 15));
  }
}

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

// Readable on the basemap; cycles if there are more routes than colors.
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
  /** Fixed line colour (metro); otherwise one is picked from the palette. */
  color?: string;
}

/** Several routes' paths at once, one color each (point-to-point search). */
export class RouteOverlayLayer {
  private layers: L.Layer[] = [];

  constructor(private map: L.Map) {}

  show(routes: OverlayRoute[]) {
    this.clear();
    const colorOf = (i: number) => routes[i].color ?? ROUTE_OVERLAY_COLORS[i % ROUTE_OVERLAY_COLORS.length];
    const orderedStops = routes.map((r) => [...r.stops].sort((a, b) => a.sequenceNum - b.sequenceNum));
    // Where routes overlap, each gets a dashed copy of the shared stretch and the dashes interleave, so every
    // colour shows one after another along the line; stretches only one route uses stay solid.
    const DASH = 10;
    for (const piece of splitOverlaps(orderedStops.map((st) => st.map((s): L.LatLngTuple => [s.lat, s.lon])))) {
      const k = piece.routes.length;
      piece.routes.forEach((r, i) => {
        const style: L.PolylineOptions = { color: colorOf(r), weight: 4, opacity: 0.7 };
        if (k > 1) {
          style.dashArray = `${DASH} ${DASH * (k - 1)}`;
          style.dashOffset = String(i * DASH);
          style.lineCap = "butt";
        }
        this.layers.push(L.polyline(piece.coords, style).addTo(this.map));
      });
    }
    routes.forEach((route, i) => {
      const color = colorOf(i);
      const ordered = orderedStops[i];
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

/** Draggable start/end pins: arm() one, then click the map to place it. */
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

// Above this zoom stops are individual dots; at or below it they group into count bubbles (cell size in screen px).
const CLUSTER_MAX_ZOOM = 15;
const CLUSTER_CELL_PX = 50;

/** Stop modes: label + two colours (fill / outline) picked to stay distinct from each other on the map. */
export const MODES: { mode: VehicleMode; label: string; fill: string; outline: string }[] = [
  { mode: "BUS", label: "Bus", fill: "#00d9ff", outline: "#005fcc" },
  { mode: "METRO", label: "Metro", fill: "#ffa000", outline: "#7a4a00" },
  { mode: "SUBWAY", label: "Train (MRTS & suburban)", fill: "#e040fb", outline: "#6a1b9a" },
];
const svg = (body: string) =>
  `<svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${body}</svg>`;
const MODE_ICONS: Record<VehicleMode, string> = {
  BUS: svg('<rect x="4" y="3" width="16" height="15" rx="2.5"/><path d="M4 11h16M8 21v-3M16 21v-3"/><circle cx="8" cy="14.5" r=".6"/><circle cx="16" cy="14.5" r=".6"/>'),
  METRO: svg('<rect x="5" y="3" width="14" height="14" rx="4"/><path d="M5 11h14M9 21l2-4M15 21l-2-4"/><circle cx="9" cy="14" r=".6"/><circle cx="15" cy="14" r=".6"/>'),
  SUBWAY: svg('<path d="M6 3h12a1 1 0 0 1 1 1v11a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V4a1 1 0 0 1 1-1z"/><path d="M5 9h14M7 21l2-4M17 21l-2-4"/><circle cx="8.5" cy="13" r=".6"/><circle cx="15.5" cy="13" r=".6"/>'),
};
const modeStyle = (mode: string) => MODES.find((m) => m.mode === mode) ?? MODES[0];

/**
 * All stops (8000+, bus/metro/train) as the idle backdrop, each mode toggleable. Only stops in the padded
 * viewport are processed. Clustering is hand-rolled to avoid a dependency.
 */
export class AllStopsLayer {
  private group = L.layerGroup();
  private visible = false;
  // Padding 0.5 makes the canvas 4x the viewport's pixels, heavy on phones.
  private renderer = L.canvas({ padding: 0.2 });
  private stops: StopMasterEntry[];
  private enabled = new Set<VehicleMode>(["BUS"]);
  private rebuildBound = () => this.rebuild();
  // Animating ~200 DOM cluster markers through a zoom hitches; drop them, rebuild at moveend.
  private hideBound = () => this.group.clearLayers();

  constructor(
    private map: L.Map,
    stops: StopMasterEntry[],
    private onStopClick?: (stop: StopMasterEntry) => void,
  ) {
    this.stops = stops.filter((s) => MODES.some((m) => m.mode === s.vt));
  }

  /** Which modes are drawn; any combination. */
  setModes(modes: Iterable<VehicleMode>) {
    this.enabled = new Set(modes);
    if (this.visible) this.rebuild();
  }

  /** A translucent strip of square icon buttons, one per mode; each lights up in its colour when on. */
  addToggleControl(onChange?: (modes: Set<VehicleMode>) => void) {
    const control = new L.Control({ position: "topright" });
    control.onAdd = () => {
      const strip = L.DomUtil.create("div", "mode-toggle");
      for (const m of MODES) {
        const btn = L.DomUtil.create("button", "mode-btn", strip);
        btn.type = "button";
        btn.title = m.label;
        btn.setAttribute("aria-label", m.label);
        btn.style.setProperty("--mode-fill", m.fill);
        btn.style.setProperty("--mode-outline", m.outline);
        btn.innerHTML = MODE_ICONS[m.mode];
        const sync = () => btn.setAttribute("aria-pressed", String(this.enabled.has(m.mode)));
        sync();
        btn.addEventListener("click", () => {
          const next = new Set(this.enabled);
          if (!next.delete(m.mode)) next.add(m.mode);
          this.setModes(next);
          sync();
          onChange?.(next);
        });
      }
      L.DomEvent.disableClickPropagation(strip);
      return strip;
    };
    control.addTo(this.map);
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
      color: modeStyle(s.vt).outline, // dark outline keeps the dot readable on any tile colour
      fillColor: modeStyle(s.vt).fill,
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
    const inView = this.stops.filter((s) => this.enabled.has(s.vt as VehicleMode) && bounds.contains([s.lt, s.ln]));

    if (zoom > CLUSTER_MAX_ZOOM) {
      for (const s of inView) this.dot(s).addTo(this.group);
      return;
    }

    const cells = new Map<string, StopMasterEntry[]>();
    for (const s of inView) {
      const p = this.map.project([s.lt, s.ln], zoom);
      const key = `${s.vt}:${Math.floor(p.x / CLUSTER_CELL_PX)}:${Math.floor(p.y / CLUSTER_CELL_PX)}`;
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
          className: `stop-cluster stop-cluster-${members[0].vt.toLowerCase()}`,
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

/** Ringed markers for the From/To stops. */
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
