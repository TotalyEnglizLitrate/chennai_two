import type { StopMasterEntry } from "@chennai-one/sdk";
import { nearestStop, searchPlaces } from "./places.js";
import { formatDistance } from "./nearby.js";

const MAX_SUGGESTIONS = 8;

/** Text input + filtered dropdown of stop names (a <datalist> is too slow for 8000+). */
export function wireStopAutocomplete(
  input: HTMLInputElement,
  suggestionsEl: HTMLElement,
  stops: StopMasterEntry[],
  onSelect: (stop: StopMasterEntry) => void,
  accept: (stop: StopMasterEntry) => boolean = () => true,
  /** Also offer an OpenStreetMap place search that snaps to the nearest stop of [mode]. */
  places?: { mode: () => string; say: (message: string) => void },
) {
  function render(matches: StopMasterEntry[]) {
    suggestionsEl.innerHTML = "";
    suggestionsEl.hidden = matches.length === 0;
    for (const stop of matches) {
      const item = document.createElement("button");
      item.type = "button";
      item.className = "suggestion";
      item.textContent = stop.pf ? `${stop.nm} — ${stop.pf}` : stop.nm;
      item.addEventListener("mousedown", (e) => {
        // mousedown (not click) fires before the input's blur hides the list
        e.preventDefault();
        input.value = stop.nm;
        suggestionsEl.hidden = true;
        onSelect(stop);
      });
      suggestionsEl.appendChild(item);
    }
  }

  function addPlaceRow(query: string) {
    if (!places || query.length < 3) return;
    const item = document.createElement("button");
    item.type = "button";
    item.className = "suggestion";
    item.textContent = `Search places for “${query}”`; // typed text: textContent only
    item.addEventListener("mousedown", (e) => {
      e.preventDefault();
      void runPlaceSearch(query);
    });
    suggestionsEl.appendChild(item);
    suggestionsEl.hidden = false;
  }

  let placeToken = 0;
  async function runPlaceSearch(query: string) {
    if (!places) return;
    const mine = ++placeToken;
    suggestionsEl.replaceChildren();
    suggestionsEl.hidden = true;
    places.say("Searching places…");
    try {
      const found = await searchPlaces(query);
      if (mine !== placeToken) return;
      const mode = places.mode();
      const snapped = found
        .map((place) => ({ place, near: nearestStop(stops, place, mode) }))
        .filter((r): r is { place: typeof r.place; near: NonNullable<typeof r.near> } => !!r.near);
      if (snapped.length === 0) {
        places.say(found.length ? "Found the place, but no stop of this type is close to it." : "No places found in the Chennai area.");
        return;
      }
      places.say("Pick a place; the nearest stop is used.");
      for (const { place, near } of snapped) {
        const item = document.createElement("button");
        item.type = "button";
        item.className = "suggestion";
        item.textContent = `${place.name} → ${near.stop.nm} (${formatDistance(near.distanceM)})`; // OSM text: textContent only
        item.addEventListener("mousedown", (e) => {
          e.preventDefault();
          input.value = near.stop.nm;
          suggestionsEl.hidden = true;
          places.say(`Using the stop "${near.stop.nm}", ${formatDistance(near.distanceM)} from ${place.name.split(",")[0]}.`);
          onSelect(near.stop);
        });
        suggestionsEl.appendChild(item);
      }
      suggestionsEl.hidden = false;
    } catch (err) {
      if (mine === placeToken) places.say(err instanceof Error ? err.message : "Place search failed.");
    }
  }

  input.addEventListener("input", () => {
    placeToken++; // an older place search must not overwrite what is typed now
    const raw = input.value.trim();
    const query = raw.toLowerCase();
    if (query.length < 2) {
      suggestionsEl.hidden = true;
      return;
    }
    const matches = stops.filter((s) => accept(s) && s.nm.toLowerCase().includes(query)).slice(0, MAX_SUGGESTIONS);
    render(matches);
    addPlaceRow(raw);
  });

  input.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && places && input.value.trim().length >= 3) {
      e.preventDefault();
      void runPlaceSearch(input.value.trim());
    }
  });

  input.addEventListener("blur", () => {
    // Let a mousedown-triggered selection above run first.
    setTimeout(() => (suggestionsEl.hidden = true), 0);
  });
}
