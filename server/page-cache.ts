const LIFETIME_MS = 5 * 60_000;
const CAPACITY = 40;

const pages = new Map<string, { value: unknown; savedAt: number }>();

export async function cachedPage<T>(key: string, load: () => Promise<T>): Promise<T> {
  const hit = pages.get(key);
  if (hit && Date.now() - hit.savedAt < LIFETIME_MS) return hit.value as T;
  const value = await load();
  pages.delete(key);
  pages.set(key, { value, savedAt: Date.now() });
  const oldest = pages.keys().next().value;
  if (pages.size > CAPACITY && oldest !== undefined) pages.delete(oldest);
  return value;
}
