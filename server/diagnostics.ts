import { appendFile, mkdir, rename, rm, stat } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { DATA_DIR, ROOT } from "./paths.ts";

interface DiagnosticsReport {
  app: "pinit";
  version: string;
  commit: string;
  platform: string;
  bunVersion: string;
  uptimeSec: number;
  recentLogs: string[];
}

interface LoggerOptions {
  logFile?: string;
  maxBytes?: number;
  ringCapacity?: number;
}

const DEFAULT_MAX_LOG_BYTES = 2 * 1024 * 1024;
const DEFAULT_RING_CAPACITY = 200;

const SECRET_PATTERNS: Array<[RegExp, string]> = [
  [/\b(?:gh[pousr]_[A-Za-z0-9_]{10,}|github_pat_[A-Za-z0-9_]{10,})\b/g, "[REDACTED_TOKEN]"],
  [/\b(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}/gi, "$1[REDACTED]"],
  [/\b(Authorization\s*:\s*)[^\r\n,;]+/gi, "$1[REDACTED]"],
  [/\b((?:Set-)?Cookie\s*:\s*)[^\r\n]+/gi, "$1[REDACTED]"],
  [/\b(_pinterest_sess|csrftoken|access_token|refresh_token|api_key|password|secret)\s*=\s*[^&\s;,"']+/gi, "$1=[REDACTED]"],
  [/([A-Za-z]:[\\/]Users[\\/])[^\\/\s"']+/gi, "<HOME>"],
  [/(\/(?:Users|home)\/)[^/\s"']+/g, "<HOME>"],
];

function escapeRegExp(text: string): string {
  return text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function redactText(input: string): string {
  let output = input;
  const home = os.homedir();
  if (home) {
    const normalizedHome = home.replace(/\\/g, "/");
    output = output.replace(new RegExp(escapeRegExp(home), "gi"), "<HOME>");
    if (normalizedHome !== home) {
      output = output.replace(new RegExp(escapeRegExp(normalizedHome), "gi"), "<HOME>");
    }
  }
  for (const [pattern, replacement] of SECRET_PATTERNS) {
    output = output.replace(pattern, replacement);
  }
  return output;
}

function createRotatingLogger(options: LoggerOptions = {}) {
  const logFile = options.logFile ?? path.join(DATA_DIR, "logs", "pinit.log");
  const maxBytes = options.maxBytes ?? DEFAULT_MAX_LOG_BYTES;
  const ringCapacity = options.ringCapacity ?? DEFAULT_RING_CAPACITY;
  const ring: string[] = [];
  let writeChain = Promise.resolve();

  async function rotateIfNeeded(incomingBytes: number) {
    try {
      const info = await stat(logFile);
      if (info.size + incomingBytes < maxBytes) return;
      const rotated = `${logFile}.1`;
      await rm(rotated, { force: true });
      await rename(logFile, rotated);
    } catch {}
  }

  function record(level: "INFO" | "WARN" | "ERROR", message: string): Promise<void> {
    const clean = redactText(message).replace(/\r?\n/g, " ");
    const line = `[${new Date().toISOString()}] [${level}] ${clean}`;
    ring.push(line);
    if (ring.length > ringCapacity) ring.shift();

    const chunk = `${line}\n`;
    writeChain = writeChain
      .then(async () => {
        await mkdir(path.dirname(logFile), { recursive: true });
        await rotateIfNeeded(Buffer.byteLength(chunk));
        await appendFile(logFile, chunk, "utf8");
      })
      .catch(() => {});
    return writeChain;
  }

  function recent(): string[] {
    return [...ring];
  }

  return {
    info: (message: string) => record("INFO", message),
    warn: (message: string) => record("WARN", message),
    error: (message: string) => record("ERROR", message),
    recent,
    flush: () => writeChain,
  };
}

const defaultLogger = createRotatingLogger();

async function serverVersionAndCommit(rootDir = ROOT): Promise<{ version: string; commit: string }> {
  let version = "";
  try {
    const pkg = (await Bun.file(path.join(rootDir, "package.json")).json()) as { version?: unknown };
    if (typeof pkg.version === "string" && pkg.version.trim()) version = pkg.version.trim();
  } catch {}

  let commit = "";
  try {
    const proc = Bun.spawn(["git", "rev-parse", "--short", "HEAD"], { cwd: rootDir, stdout: "pipe", stderr: "ignore" });
    const [code, stdout] = await Promise.all([proc.exited, new Response(proc.stdout).text()]);
    if (code === 0) commit = stdout.trim();
  } catch {}

  return { version: version || "0.1.0", commit };
}

async function getDiagnostics(logger = defaultLogger): Promise<DiagnosticsReport> {
  const { version, commit } = await serverVersionAndCommit();
  return {
    app: "pinit",
    version,
    commit,
    platform: `${process.platform}-${process.arch}`,
    bunVersion: Bun.version,
    uptimeSec: Math.floor(process.uptime()),
    recentLogs: logger.recent(),
  };
}

export { createRotatingLogger, defaultLogger, getDiagnostics, redactText, type DiagnosticsReport };
