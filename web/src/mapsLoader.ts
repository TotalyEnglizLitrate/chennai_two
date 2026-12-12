// Minimal loader for the Google Maps JS API (same map provider the original
// RN app uses via react-native-maps, so this A/B test compares the same
// underlying map engine — just driven directly instead of through RN's
// native-module bridge).
//
// Needs your own browser-restricted (HTTP referrer) API key in
// VITE_GOOGLE_MAPS_API_KEY — see web/.env.example. Do NOT reuse the key
// embedded in the Android app: it's restricted to that app's package name +
// signing certificate and won't work from a web origin anyway.

let loadPromise: Promise<typeof google> | null = null;

export function loadGoogleMaps(): Promise<typeof google> {
  if (loadPromise) return loadPromise;

  const apiKey = import.meta.env.VITE_GOOGLE_MAPS_API_KEY;
  if (!apiKey) {
    throw new Error(
      "Set VITE_GOOGLE_MAPS_API_KEY in web/.env (copy web/.env.example) — get your own key, " +
        "the Android app's key is restricted to its package name/cert and won't work here.",
    );
  }

  loadPromise = new Promise((resolve, reject) => {
    const script = document.createElement("script");
    script.src = `https://maps.googleapis.com/maps/api/js?key=${apiKey}&loading=async&libraries=marker&callback=__onGoogleMapsLoaded`;
    script.async = true;
    (window as any).__onGoogleMapsLoaded = () => resolve((window as any).google);
    script.onerror = () => reject(new Error("Failed to load Google Maps JS API"));
    document.head.appendChild(script);
  });

  return loadPromise;
}
