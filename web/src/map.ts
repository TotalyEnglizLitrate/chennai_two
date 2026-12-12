import type { RouteStop, TrackedVehicle } from "@chennai-one/sdk";

/**
 * Keeps one marker per vehicle number and moves it, instead of clearing and
 * re-creating markers on every poll — the jank/clunkiness in the original
 * app's tracking screen looked like exactly this kind of thrash. This is the
 * main thing actually worth A/B-ing.
 */
export class LiveBusLayer {
  private markers = new Map<string, google.maps.marker.AdvancedMarkerElement>();

  constructor(private map: google.maps.Map) {}

  update(vehicles: TrackedVehicle[]) {
    const seen = new Set<string>();
    for (const v of vehicles) {
      seen.add(v.vehicleNumber);
      const pos = { lat: v.currentLocation.lat, lng: v.currentLocation.lon };
      let marker = this.markers.get(v.vehicleNumber);
      if (!marker) {
        const el = document.createElement("div");
        el.className = "bus-marker";
        el.textContent = v.shortName;
        marker = new google.maps.marker.AdvancedMarkerElement({
          map: this.map,
          position: pos,
          content: el,
          title: `${v.shortName} (${v.vehicleNumber})`,
        });
        this.markers.set(v.vehicleNumber, marker);
      } else {
        marker.position = pos; // move, don't recreate
      }
    }
    // drop markers for vehicles no longer reported
    for (const [num, marker] of this.markers) {
      if (!seen.has(num)) {
        marker.map = null;
        this.markers.delete(num);
      }
    }
  }
}

export function addStopMarkers(map: google.maps.Map, stops: RouteStop[]) {
  for (const stop of stops) {
    const el = document.createElement("div");
    el.className = "stop-marker";
    new google.maps.marker.AdvancedMarkerElement({
      map,
      position: { lat: stop.lat, lng: stop.lon },
      content: el,
      title: stop.name,
    });
  }
}
