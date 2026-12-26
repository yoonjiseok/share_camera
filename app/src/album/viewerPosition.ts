// Where the viewer goes when its list changed: the same photo, and when that is gone the
// nearest one that was next to it (the later one first).
export function stayOn(previous: string[], id: string, next: string[]): number {
  if (next.includes(id)) return next.indexOf(id);
  const old = previous.indexOf(id);
  for (let distance = 1; distance < previous.length; distance += 1) {
    for (const neighbour of [previous[old + distance], previous[old - distance]]) {
      const at = neighbour === undefined ? -1 : next.indexOf(neighbour);
      if (at >= 0) return at;
    }
  }
  return Math.max(0, Math.min(old, next.length - 1));
}
