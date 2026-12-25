// Photo addresses are short-lived and change on every reload. Showing the new address
// each time would re-download every thumbnail whenever the album polls, so the first
// address seen for a photo is reused for a few minutes.
const REUSE_MS = 4 * 60_000;
const seen = new Map<string, { url: string; at: number }>();

export function stableUrl(key: string, url: string): string {
  const entry = seen.get(key);
  if (entry && Date.now() - entry.at < REUSE_MS) return entry.url;
  seen.set(key, { url, at: Date.now() });
  return url;
}

// Call when an image failed to load: its remembered address may have expired.
export function forgetUrl(key: string): void {
  seen.delete(key);
}
