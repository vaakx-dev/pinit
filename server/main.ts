import { rm } from "node:fs/promises";
import path from "node:path";
import { compressResponse } from "./compress.ts";
import { WEB_BUILD_DIR, WEB_DIR, WEB_ENTRY } from "./paths.ts";
import { forbidden, me, PORT, routes } from "./routes.ts";
import { syncPinterest } from "./sync.ts";
import { isAllowed, localNetworkAddress, tailscaleAddress, tailscaleMagicDns } from "./tailscale.ts";

const PWA_FILES = new Set([
  "manifest.webmanifest",
  "sw.js",
  "icon.svg",
  "icon-192.png",
  "icon-512.png",
  "icon-maskable-512.png",
  "apple-touch-icon.png",
]);

const notFound = () => new Response("Not found", { status: 404 });

async function buildWeb() {
  await rm(WEB_BUILD_DIR, { recursive: true, force: true });
  const build = Bun.spawnSync([process.execPath, "build", WEB_ENTRY, "--outdir", WEB_BUILD_DIR, "--minify"], {
    stdout: "ignore",
    stderr: "pipe",
  });
  if (!build.success) {
    console.error(build.stderr.toString());
    process.exit(1);
  }
}

async function serveFile(request: Request, file: string, cacheControl: string): Promise<Response> {
  const asset = Bun.file(file);
  if (!(await asset.exists())) return notFound();
  const headers: Record<string, string> = { "Cache-Control": cacheControl };
  if (file.endsWith(".webmanifest")) headers["Content-Type"] = "application/manifest+json; charset=utf-8";
  return compressResponse(request, new Response(asset, { headers }));
}

async function servePwaFile(request: Request, name: string): Promise<Response> {
  const built = path.join(WEB_BUILD_DIR, name);
  if (await Bun.file(built).exists()) return serveFile(request, built, "no-cache");
  return serveFile(request, path.join(WEB_DIR, name), "no-cache");
}

function serveStatic(request: Request): Promise<Response> | Response {
  const { pathname } = new URL(request.url);
  if (pathname === "/") return serveFile(request, path.join(WEB_BUILD_DIR, "index.html"), "no-cache");
  const name = pathname.slice(1);
  if (PWA_FILES.has(name)) return servePwaFile(request, name);
  if (/^\/[\w.-]+$/.test(pathname)) {
    return serveFile(request, path.join(WEB_BUILD_DIR, name), "max-age=31536000, immutable");
  }
  return notFound();
}

function openBrowser(url: string) {
  Bun.spawn(["cmd", "/c", "start", "", url], { stdout: "ignore", stderr: "ignore" });
}

async function startServer() {
  await buildWeb();

  Bun.serve({
    port: PORT,
    hostname: "::",
    routes,
    fetch(request, server) {
      if (!isAllowed(server.requestIP(request)?.address)) return forbidden();
      return serveStatic(request);
    },
  });

  const localUrl = `http://localhost:${PORT}`;
  console.log(`Pinit is running at ${localUrl}`);
  const lanAddress = localNetworkAddress();
  if (lanAddress) console.log(`On your local network: http://${lanAddress}:${PORT}`);
  const address = tailscaleAddress();
  const magicDns = await tailscaleMagicDns();
  console.log(address ? `On your phone (Tailscale): http://${address}:${PORT}` : "Tailscale is not running on this PC.");
  if (magicDns) console.log(`Tailscale MagicDNS: https://${magicDns}`);
  if (process.argv.includes("--open")) openBrowser(localUrl);
  if ((await me()).loggedIn) syncPinterest();
}

if (import.meta.main) await startServer();

export { serveStatic };
