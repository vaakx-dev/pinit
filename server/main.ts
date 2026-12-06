import { rm } from "node:fs/promises";
import path from "node:path";
import { WEB_BUILD_DIR, WEB_ENTRY } from "./paths.ts";
import { forbidden, me, PORT, routes } from "./routes.ts";
import { syncPinterest } from "./sync.ts";
import { isAllowed, localNetworkAddress, tailscaleAddress } from "./tailscale.ts";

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

async function serveFile(file: string, cacheControl: string) {
  if (!(await Bun.file(file).exists())) return notFound();
  return new Response(Bun.file(file), { headers: { "Cache-Control": cacheControl } });
}

function openBrowser(url: string) {
  Bun.spawn(["cmd", "/c", "start", "", url], { stdout: "ignore", stderr: "ignore" });
}

await buildWeb();

Bun.serve({
  port: PORT,
  hostname: "::",
  routes,
  fetch(request, server) {
    if (!isAllowed(server.requestIP(request)?.address)) return forbidden();
    const { pathname } = new URL(request.url);
    if (pathname === "/") return serveFile(path.join(WEB_BUILD_DIR, "index.html"), "no-cache");
    if (/^\/[\w.-]+$/.test(pathname)) {
      return serveFile(path.join(WEB_BUILD_DIR, pathname.slice(1)), "max-age=31536000, immutable");
    }
    return notFound();
  },
});

const localUrl = `http://localhost:${PORT}`;
console.log(`Pinit is running at ${localUrl}`);
const lanAddress = localNetworkAddress();
if (lanAddress) console.log(`On your local network: http://${lanAddress}:${PORT}`);
const address = tailscaleAddress();
console.log(address ? `On your phone (Tailscale): http://${address}:${PORT}` : "Tailscale is not running on this PC.");
if (process.argv.includes("--open")) openBrowser(localUrl);
if ((await me()).loggedIn) syncPinterest();
