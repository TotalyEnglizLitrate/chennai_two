import type { StopMasterEntry } from "@chennai-one/sdk";

const MAX_SUGGESTIONS = 8;

/**
 * Wires a plain text input to a filtered dropdown of stop names (8200+
 * stops is too many for a native <datalist> to stay responsive/legible).
 * Calls onSelect with the exact stop entry chosen; typing something that
 * doesn't match any suggestion leaves the caller with no selected stop.
 */
export function wireStopAutocomplete(
  input: HTMLInputElement,
  suggestionsEl: HTMLElement,
  stops: StopMasterEntry[],
  onSelect: (stop: StopMasterEntry) => void,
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

  input.addEventListener("input", () => {
    const query = input.value.trim().toLowerCase();
    if (query.length < 2) {
      suggestionsEl.hidden = true;
      return;
    }
    const matches = stops.filter((s) => s.nm.toLowerCase().includes(query)).slice(0, MAX_SUGGESTIONS);
    render(matches);
  });

  input.addEventListener("blur", () => {
    // Let a mousedown-triggered selection above run first.
    setTimeout(() => (suggestionsEl.hidden = true), 0);
  });
}
