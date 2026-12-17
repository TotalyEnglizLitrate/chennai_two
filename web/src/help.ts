/**
 * The Help dialog's text. Most of it is the same everywhere; an item can instead carry a different wording
 * per platform where the interaction differs (click vs tap, where the tabs live), and an item or whole
 * section can be left out of one platform. The Android app has its own copy of this in HelpScreen.kt:
 * keep the shared wording in step.
 */
export type Platform = "desktop" | "mobile";

/** One bullet: the same text everywhere, a wording per platform, or null to leave it out on that platform. */
type Item = string | { desktop: string | null; mobile: string | null };
interface Section {
  title: string;
  items: Item[];
}

const same = (text: string): Item => text;
const by = (desktop: string | null, mobile: string | null): Item => ({ desktop, mobile });

const SECTIONS: Section[] = [
  {
    title: "Getting started",
    items: [
      same("Browsing the map and its stops needs no account. Searching, live buses, Nearby and tickets use your Chennai One account: log in with your phone number and the code you are sent."),
      by(
        "The map fills the left and the panel on the right has three tabs: Plan & book, Nearby and My tickets. The menu button (top left) opens the themes, this help and About.",
        "The menus fill the screen and the map is a drawer: pull the Map handle down to open it (once for half, again for full), push it up to close it. The tabs along the bottom switch between Plan & book, Nearby and My tickets. The menu button (top left) opens the themes, this help and About.",
      ),
    ],
  },
  {
    title: "The map",
    items: [
      same("The filter strip toggles bus, metro and train stops. The coloured bar under each icon is the colour of that kind of stop."),
      same("The locate button shows where you are on the map. It only reads your location while it is on."),
      same("Two theme buttons in the menu switch light and dark: one for the map alone, one for the whole app."),
      by(
        "Click a stop to use it as From, click another for To. A third click starts over.",
        "Tap a stop to use it as From, tap another for To. A third tap starts over.",
      ),
    ],
  },
  {
    title: "Track a bus",
    items: [
      same("Type a bus number (19, 7H, 515) or route code and press Track bus. If the number has several variants, choose one."),
      by(
        "The route is drawn and its live buses move on the map, refreshed every few seconds. Click a bus for its details and to show only that bus.",
        "The route is drawn and its live buses move on the map, refreshed every few seconds. Tap a bus for its details and to show only that bus.",
      ),
    ],
  },
  {
    title: "Find routes between two stops",
    items: [
      same("Choose Bus, Metro or Train, then type stop names in From and To and pick from the list."),
      same("Not sure of the stop name? Choose “Search places for …” (or press Enter): the text you typed goes to OpenStreetMap, and the stop nearest to the place you pick is used."),
      by(
        "Results list each route in its own colour on the map. Quit search (or Esc) clears the results and brings every stop back.",
        "Results list each route in its own colour on the map. Quit search clears the results and brings every stop back.",
      ),
    ],
  },
  {
    title: "Find buses between two map points",
    items: [
      by(
        "Press Start (A) or End (B), then click the map. Drag a pin to adjust it, Clear removes both, and Find buses lists the routes between them. A journey that needs a transfer or a walk is flagged in the results.",
        "Press Start (A) or End (B), then tap the map. Drag a pin to adjust it, Clear removes both, and Find buses lists the routes between them. A journey that needs a transfer or a walk is flagged in the results.",
      ),
    ],
  },
  {
    title: "Buy a ticket",
    items: [
      same("From a result, choose where to get on and off, the bus type and the number of tickets (up to 4), then Check fare."),
      same("Pay and book charges real money to your Chennai One account; the payment happens on the official hosted page. Check the fare first. Train tickets and taxi or auto rides can't be booked here."),
    ],
  },
  {
    title: "My tickets",
    items: [
      same("Active tickets are listed first, with a count on the tab. Past and expired ones are folded away. Refresh reloads the list."),
      same("Activating a ticket is explicit and cannot be undone, so you are asked to confirm first."),
      same("On a booked ticket, “Track bus” puts that bus on the map."),
    ],
  },
  {
    title: "Nearby",
    items: [
      same("Shows the buses heading to bus stops within 500 m of you, soonest first, refreshed every 30 seconds while the tab is open. It asks for your location when you open it. Under the live buses, a Scheduled list shows timetabled buses that haven't started yet, with the time the timetable gives for that stop."),
      by(
        "A computer's location is often only approximate, so watching a stop is the more reliable way to use this tab.",
        null,
      ),
      same("Each bus shows where its route ends; use Going to to keep only the buses heading to one destination. From a route search, the Nearby button on a result (or “Show this route in Nearby” when tracking a bus) switches here showing only that route, and watches the stop you searched from; “Show all” clears it."),
      same("Add a stop to watch follows a stop anywhere in the city (up to 5, remembered on this device). It works without location, and Remove stops watching it."),
      same("Only the closest few stops are queried, to stay within the server's rate limit. If it rate-limits you, the list pauses for about a minute."),
    ],
  },
  {
    title: "The Android app",
    items: [
      same("The Android app is the recommended way to use Chennai Two. It talks to Chennai One directly, with no server in between, can save the Chennai map for offline use, and can check for new releases (off by default)."),
    ],
  },
];

/** The sections as they read on [platform]: items left out for it are dropped, and so are sections left empty. */
export function helpFor(platform: Platform): { title: string; items: string[] }[] {
  return SECTIONS.map((s) => ({
    title: s.title,
    items: s.items.map((i) => (typeof i === "string" ? i : i[platform])).filter((t): t is string => t !== null),
  })).filter((s) => s.items.length > 0);
}

/** Phones and small windows get the drawer-and-tabs layout, so they get its wording. */
export function currentPlatform(): Platform {
  return matchMedia("(max-width: 760px)").matches ? "mobile" : "desktop";
}

const slug = (title: string) => "help-" + title.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");

/** Fills the Help dialog's contents list and body for the current platform. Text goes in via textContent. */
export function renderHelp(toc: HTMLElement, body: HTMLElement, platform: Platform = currentPlatform()) {
  const sections = helpFor(platform);
  const list = document.createElement("ol");
  const nodes: Node[] = [];
  for (const s of sections) {
    const li = document.createElement("li");
    const a = document.createElement("a");
    a.href = `#${slug(s.title)}`;
    a.textContent = s.title;
    li.append(a);
    list.append(li);

    const h = document.createElement("h3");
    h.className = "about-sub";
    h.id = slug(s.title);
    h.textContent = s.title;
    const ul = document.createElement("ul");
    ul.className = "about-disclaimers";
    for (const text of s.items) {
      const item = document.createElement("li");
      item.textContent = text;
      ul.append(item);
    }
    nodes.push(h, ul);
  }
  toc.replaceChildren(list);
  body.replaceChildren(...nodes);
}
