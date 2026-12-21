export function encodeBase64(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary);
}

export async function hmacSha1Base64(message: string, secret: string): Promise<string> {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secret),
    { name: "HMAC", hash: "SHA-1" }, false, ["sign"]);
  const signature = await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(message));
  return encodeBase64(new Uint8Array(signature));
}

export async function createTurnCredential(userId: string, secret: string, expiresAt: number) {
  if (!userId || !Number.isSafeInteger(expiresAt) || expiresAt <= 0) {
    throw new Error("Invalid TURN credential identity or expiry");
  }
  const username = String(expiresAt) + ":" + userId;
  return { username, credential: await hmacSha1Base64(username, secret) };
}

function validIceUrl(value: string): boolean {
  const match = /^(stun|stuns|turn|turns):([^/?#\s]+)(?:\?transport=(udp|tcp))?$/i.exec(value);
  if (!match) return false;
  const scheme = match[1].toLowerCase();
  const authority = match[2];
  if ((scheme === "stun" || scheme === "stuns") && match[3]) return false;
  if (authority.includes("@")) return false;
  let hostname: string;
  let port: string | undefined;
  if (authority.startsWith("[")) {
    const ipv6 = /^\[([0-9a-f:.]+)\](?::(\d+))?$/i.exec(authority);
    if (!ipv6) return false;
    hostname = ipv6[1];
    port = ipv6[2];
  } else {
    const host = /^([a-z0-9.-]+)(?::(\d+))?$/i.exec(authority);
    if (!host) return false;
    hostname = host[1];
    port = host[2];
    if (hostname.length > 253 || hostname.startsWith(".") || hostname.endsWith(".") ||
        hostname.split(".").some(label => !label || label.length > 63 ||
          !/^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/i.test(label))) return false;
  }
  if (port && (Number(port) < 1 || Number(port) > 65535)) return false;
  return hostname.length > 0;
}

export function parseIceUrls(raw: string, label: string): string[] {
  const urls = raw.split(",").map(value => value.trim()).filter(Boolean);
  if (!urls.length || urls.some(url => !validIceUrl(url))) throw new Error("Invalid " + label + " configuration");
  return urls;
}

export interface IceServerConfig {
  urls: string | string[];
  username?: string;
  credential?: string;
}

export async function fetchMeteredIceServers(domain: string, apiKey: string, fetcher: typeof fetch = fetch): Promise<IceServerConfig[]> {
  if (!apiKey.trim()) throw new Error("Metered credential API key is missing");
  const normalizedDomain = domain.trim().replace(/^https:\/\//i, "").replace(/\/$/, "");
  if (!/^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.metered\.live$/i.test(normalizedDomain)) throw new Error("Invalid Metered domain");
  const endpoint = new URL("https://" + normalizedDomain + "/api/v1/turn/credentials");
  endpoint.searchParams.set("apiKey", apiKey);
  const response = await fetcher(endpoint.toString(), {
    method: "GET", headers: { "Accept": "application/json" }, signal: AbortSignal.timeout(10000),
  });
  if (!response.ok) throw new Error("Metered credential request failed (" + response.status + ")");
  const payload: unknown = await response.json();
  if (!Array.isArray(payload) || payload.length === 0) throw new Error("Metered returned an empty ICE server configuration");
  const servers: IceServerConfig[] = [];
  for (const entry of payload) {
    if (!entry || typeof entry !== "object") throw new Error("Metered returned an invalid ICE server");
    const server = entry as Record<string, unknown>;
    const urls = typeof server.urls === "string" ? [server.urls]
      : Array.isArray(server.urls) && server.urls.every(url => typeof url === "string") ? server.urls as string[] : [];
    if (!urls.length || urls.some(url => !validIceUrl(url))) throw new Error("Metered returned an invalid ICE server URL");
    const hasTurn = urls.some(url => /^(turn|turns):/i.test(url));
    if (hasTurn && (typeof server.username !== "string" || !server.username ||
      typeof server.credential !== "string" || !server.credential)) throw new Error("Metered TURN server is missing credentials");
    servers.push({ urls: urls.length === 1 ? urls[0] : urls,
      ...(typeof server.username === "string" ? { username: server.username } : {}),
      ...(typeof server.credential === "string" ? { credential: server.credential } : {}) });
  }
  if (!servers.some(server => (Array.isArray(server.urls) ? server.urls : [server.urls]).some(url => /^(turn|turns):/i.test(url)))) {
    throw new Error("Metered returned no TURN relay servers");
  }
  return servers;
}
