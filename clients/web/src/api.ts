export class ApiError extends Error {constructor(message: string, public status: number) {super(message); this.name = 'ApiError';}}
export async function api<T>(path: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(`/api${path}`, {
    ...options, credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', 'X-EX-Vision': '1', ...options.headers },
  });
  if (!response.ok) {
    const body = await response.json().catch(() => ({message: response.statusText}));
    if (response.status === 401 && !path.startsWith('/auth/')) window.dispatchEvent(new Event('vision:unauthorized'));
    throw new ApiError(body.message || body.detail || `HTTP ${response.status}`, response.status);
  }
  if (response.status === 204 || response.headers.get('Content-Length') === '0') return undefined as T;
  return await response.json() as T;
}
export function post<T>(path: string, value?: unknown) {return api<T>(path, {method: 'POST', body: JSON.stringify(value ?? {})});}
export function message(error: unknown): string {return error instanceof Error ? error.message : String(error);}
export function bytes(value = 0) {
  if (!Number.isFinite(value) || value < 0) return '—';
  const units = ['B','KB','MB','GB','TB','PB']; let unit = 0;
  while (value >= 1000 && unit < units.length - 1) {value /= 1000; unit++;}
  return `${value.toLocaleString(undefined, {maximumFractionDigits: unit > 1 ? 2 : 0})} ${units[unit]}`;
}
export function localDate(date = new Date()) {return `${date.getFullYear()}-${String(date.getMonth()+1).padStart(2,'0')}-${String(date.getDate()).padStart(2,'0')}`;}
export function localDateTime(date = new Date()) {return `${localDate(date)}T${String(date.getHours()).padStart(2,'0')}:${String(date.getMinutes()).padStart(2,'0')}:${String(date.getSeconds()).padStart(2,'0')}`;}
