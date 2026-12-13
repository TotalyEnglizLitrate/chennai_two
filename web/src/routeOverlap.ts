
/** A stretch of map line and the routes (indices into the input, ascending) that run along all of it. */
export interface LinePiece {
  coords: L.LatLngTuple[];
  routes: number[];
}

type Pt = L.LatLngTuple;
// Points within ~1 m count as the same point.
const key = (p: Pt) => `${Math.round(p[0] * 1e5)},${Math.round(p[1] * 1e5)}`;
const segKey = (a: string, b: string) => (a <= b ? `${a}|${b}` : `${b}|${a}`);

/**
 * Splits routes so that stretches several routes share can be drawn together, dashed in each route's colour side
 * by side, while stretches only one route uses stay solid. A stretch is shared whichever way each route travels it,
 * and is emitted once, by the first route using it. Mirrors the Android app's RouteOverlap.
 */
export function splitOverlaps(paths: Pt[][]): LinePiece[] {
  const users = new Map<string, Set<number>>();
  paths.forEach((path, r) => {
    for (let i = 0; i + 1 < path.length; i++) {
      const a = key(path[i]);
      const b = key(path[i + 1]);
      if (a === b) continue;
      const k = segKey(a, b);
      if (!users.has(k)) users.set(k, new Set());
      users.get(k)!.add(r);
    }
  });
  const out: LinePiece[] = [];
  paths.forEach((path, r) => {
    let run: Pt[] = [];
    let sig: number[] | null = null;
    const flush = () => {
      if (sig && run.length > 1 && sig[0] === r) {
        const f = key(run[0]);
        const l = key(run[run.length - 1]);
        out.push({ coords: f <= l ? run : [...run].reverse(), routes: sig });
      }
      run = [];
      sig = null;
    };
    for (let i = 0; i + 1 < path.length; i++) {
      const a = key(path[i]);
      const b = key(path[i + 1]);
      if (a === b) continue;
      const s = [...users.get(segKey(a, b))!].sort((x, y) => x - y);
      if (!sig || s.join() !== sig.join()) {
        flush();
        sig = s;
        run.push(path[i]);
      }
      run.push(path[i + 1]);
    }
    flush();
  });
  return out;
}
