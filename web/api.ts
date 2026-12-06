interface RequestOptions {
  method?: string;
  body?: unknown;
  signal?: AbortSignal;
}

function isAbortError(error: unknown) {
  return error instanceof DOMException && error.name === "AbortError";
}

function isJsonResponse(response: Response) {
  return (response.headers.get("content-type") ?? "").includes("application/json");
}

async function errorMessage(response: Response) {
  if (isJsonResponse(response)) {
    const data = await response.json().catch(() => null);
    if (data && typeof data.error === "string" && data.error) return data.error;
  }
  const text = await response.text().catch(() => "");
  return text.trim() || `Request failed (${response.status})`;
}

async function api<T>(path: string, { method = "GET", body, signal }: RequestOptions = {}): Promise<T> {
  let response: Response;
  try {
    response = await fetch(path, {
      method,
      signal,
      headers: body === undefined ? {} : { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch (error) {
    if (isAbortError(error)) throw error;
    throw new Error(navigator.onLine ? "Could not reach pinit server." : "You appear to be offline.");
  }
  if (!response.ok) throw new Error(await errorMessage(response));
  if (response.status === 204) return undefined as T;
  if (!isJsonResponse(response)) throw new Error("Unexpected response from server.");
  return response.json();
}

function query(params: Record<string, string | null | undefined>) {
  const entries = Object.entries(params).filter((entry): entry is [string, string] => Boolean(entry[1]));
  const search = new URLSearchParams(entries);
  return search.size ? `?${search}` : "";
}

export { api, query };
