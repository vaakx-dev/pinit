import { mkdir, rename, rm } from "node:fs/promises";
import path from "node:path";

function stripUtf8Bom(text: string): string {
  return text.startsWith("\uFEFF") ? text.slice(1) : text;
}

async function quarantineCorruptFile(filePath: string): Promise<void> {
  const corruptPath = `${filePath}.corrupt`;
  try {
    await rm(corruptPath, { force: true });
    await rename(filePath, corruptPath);
  } catch {}
}

async function writeJsonAtomic(filePath: string, value: unknown): Promise<void> {
  await mkdir(path.dirname(filePath), { recursive: true });
  const tempPath = `${filePath}.${crypto.randomUUID()}.tmp`;
  await Bun.write(tempPath, JSON.stringify(value, null, 2));
  await rename(tempPath, filePath);
}

async function readJsonSafe<T>(
  filePath: string,
  validate: (raw: unknown) => T | null,
  fallback: T,
): Promise<T> {
  const file = Bun.file(filePath);
  if (!(await file.exists())) return fallback;
  try {
    const rawText = stripUtf8Bom(await file.text());
    const parsed: unknown = JSON.parse(rawText);
    const valid = validate(parsed);
    if (valid !== null) return valid;
  } catch {}
  await quarantineCorruptFile(filePath);
  return fallback;
}

export { readJsonSafe, stripUtf8Bom, writeJsonAtomic };
