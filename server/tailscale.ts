import os from "node:os";

const LOOPBACK = new Set(["127.0.0.1", "::1", "::ffff:127.0.0.1"]);
const VIRTUAL_INTERFACE = /wsl|vethernet|hyper-v|docker|virtual|loopback|tailscale/i;
const TAILSCALE_PATHS = ["C:/Program Files/Tailscale/tailscale.exe"];
const STATUS_TIMEOUT_MS = 1500;

function ipv4Octets(address: string): number[] | null {
  const parts = address.replace(/^::ffff:/, "").split(".");
  if (parts.length !== 4) return null;
  const octets = parts.map(Number);
  return octets.every((n) => Number.isInteger(n) && n >= 0 && n <= 255) ? octets : null;
}

function isTailscaleIp(address: string) {
  const octets = ipv4Octets(address);
  return octets !== null && octets[0] === 100 && octets[1]! >= 64 && octets[1]! <= 127;
}

function isPrivateLanIp(address: string) {
  const octets = ipv4Octets(address);
  if (octets !== null) {
    const [first, second] = octets;
    return first === 10 || (first === 172 && second! >= 16 && second! <= 31) || (first === 192 && second === 168);
  }
  const lower = address.toLowerCase();
  return lower.startsWith("fe80:") || lower.startsWith("fc") || lower.startsWith("fd");
}

function tailscaleAddress() {
  const addresses = Object.values(os.networkInterfaces()).flat();
  return addresses.find((entry) => entry?.family === "IPv4" && isTailscaleIp(entry.address))?.address ?? null;
}

function localNetworkAddress() {
  const interfaces = Object.entries(os.networkInterfaces());
  for (const [name, entries] of interfaces) {
    if (VIRTUAL_INTERFACE.test(name) || !entries) continue;
    const match = entries.find((entry) => entry.family === "IPv4" && !entry.internal && isPrivateLanIp(entry.address));
    if (match) return match.address;
  }
  return null;
}

function tailscaleBinary(): string | null {
  return Bun.which("tailscale") ?? TAILSCALE_PATHS.find((candidate) => Bun.file(candidate).size > 0) ?? null;
}

async function tailscaleMagicDns(): Promise<string | null> {
  const binary = tailscaleBinary();
  if (!binary) return null;
  try {
    const proc = Bun.spawn([binary, "status", "--json"], { stdout: "pipe", stderr: "ignore" });
    const timer = setTimeout(() => proc.kill(), STATUS_TIMEOUT_MS);
    try {
      const [exitCode, stdout] = await Promise.all([proc.exited, new Response(proc.stdout).text()]);
      if (exitCode !== 0) return null;
      const parsed = JSON.parse(stdout) as { Self?: { DNSName?: unknown } };
      const dnsName = typeof parsed.Self?.DNSName === "string" ? parsed.Self.DNSName.trim().replace(/\.$/, "") : "";
      return dnsName || null;
    } finally {
      clearTimeout(timer);
    }
  } catch {
    return null;
  }
}

function isAllowed(address: string | undefined) {
  return address !== undefined && (LOOPBACK.has(address) || isTailscaleIp(address) || isPrivateLanIp(address));
}

export { isAllowed, localNetworkAddress, tailscaleAddress, tailscaleMagicDns };
