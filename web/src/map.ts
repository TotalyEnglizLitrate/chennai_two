import L from "leaflet";
import "leaflet/dist/leaflet.css";
import type { RouteStop, TrackedVehicle } from "@chennai-one/sdk";

export function createMap(elementId: string, center: { lat: number; lon: number }): L.Map {
  const map = L.map(elementId).setView([center.lat, center.lon], 14);
  // CARTO's "Positron, no labels" basemap: same OSM data, but a flat,
  // minimal style with the text/POI clutter stripped out — markers (stops,
  // buses) stay the focus instead of competing with street/place labels.
  L.tileLayer("https://{s}.basemaps.cartocdn.com/light_nolabels/{z}/{x}/{y}{r}.png", {
    attribution:
      '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors &copy; <a href="https://carto.com/attributions">CARTO</a>',
    maxZoom: 19,
  }).addTo(map);
  return map;
}

const stopIcon = L.divIcon({
  className: "stop-marker",
  iconSize: [10, 10],
});

function busIcon(label: string) {
  return L.divIcon({
    className: "bus-marker",
    html: label,
    iconSize: [28, 18],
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

  update(vehicles: TrackedVehicle[]) {
    const seen = new Set<string>();
    for (const v of vehicles) {
      seen.add(v.vehicleNumber);
      const pos: L.LatLngTuple = [v.currentLocation.lat, v.currentLocation.lon];
      let marker = this.markers.get(v.vehicleNumber);
      if (!marker) {
        marker = L.marker(pos, { icon: busIcon(v.shortName) })
          .bindTooltip(`${v.shortName} (${v.vehicleNumber})`)
          .addTo(this.map);
        this.markers.set(v.vehicleNumber, marker);
      } else {
        marker.setLatLng(pos); // move, don't recreate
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
