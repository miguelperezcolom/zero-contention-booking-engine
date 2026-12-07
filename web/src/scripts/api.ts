// Client for the search node (easytravelapi v2 draft, see docs/api/easytravelapi-v2.md).

// In production the site calls its own origin: Netlify proxies /api/* to the search node (netlify.toml),
// so the browser only talks HTTPS to one host and no CORS or mixed content arises.
export const API_BASE: string = (import.meta.env.PUBLIC_API_BASE as string | undefined)
  ?? (import.meta.env.PROD ? '/api' : 'http://localhost:8080');

// Engine behind the search: the Java reference node (default) or the Rust port, picked with ?engine=rust.
// In production Netlify proxies /api/rust/* to the Rust node (netlify.toml); in dev PUBLIC_RUST_API_BASE.
export type Engine = 'java' | 'rust';
export const ENGINE: Engine = typeof location !== 'undefined'
  && new URLSearchParams(location.search).get('engine') === 'rust' ? 'rust' : 'java';
const RUST_API_BASE: string = (import.meta.env.PUBLIC_RUST_API_BASE as string | undefined)
  ?? (import.meta.env.PROD ? '/api/rust' : 'http://localhost:8081');
const BASE = ENGINE === 'rust' ? RUST_API_BASE : API_BASE;

export interface Money { cents: number; amount: number; currency: string; }
export interface Offer {
  type: 'EARLY_BOOKING' | 'LONG_STAY' | 'LAST_MINUTE' | 'FREE_NIGHTS' | 'OTHER';
  effect: 'PERCENT' | 'FREE_NIGHTS' | 'FIXED_PER_NIGHT' | 'FIXED_PER_STAY';
  value: number;
}
export interface CancellationTier { deadlineFrom: 'ARRIVAL' | 'BOOKING' | 'ABSOLUTE'; days: number; basis: 'NIGHTS' | 'PERCENT' | 'FLAT' | 'FULL'; value: number; }

export interface Destination { id: number; name: string; hotels: number; }
export interface DestinationsRS { destinations: Destination[]; firstDate: string; lastDate: string; }

export interface BestDeal {
  rateId: string; planId: number; planName: string; roomId: string; roomName: string; boardId: string; boardName: string;
  net: Money; selling: Money; tax: Money; total: Money; refundable: boolean; onRequest: boolean; offers: Offer[];
}
export interface AvailableHotel { hotelId: number; hotelName: string; stars: number; bestDeal: BestDeal; }
export interface AvailableRS {
  hotels: AvailableHotel[];
  minPrice?: Money; maxPrice?: Money;
  meta: { hotelsEvaluated: number; hotelsAvailable: number; offset: number; returned: number; computeNanos: number; repeat?: number; warmComputeNanos?: number };
}

export interface NightLine { date: string; base: Money; extraAdultsAmount: Money; children: Money; offer: Money; packages: Money; nightTotal: Money; }
export interface ValuationRS {
  rateId: string; hotelId: number; hotelName: string; planId: number; planName: string; roomId: string; roomName: string;
  boardId: string; boardName: string; rooms: number; extraAdults: number; refundable: boolean; onRequest: boolean;
  offers: Offer[]; nights: NightLine[]; stayOffer: Money; stayPackages: Money; net: Money; markup: Money;
  selling: Money; tax: Money; total: Money; cancellation: CancellationTier[];
}

export interface SearchParams { destination: string; checkin: string; checkout: string; occupancy: string; rooms: string; channel: string; limit?: string; offset?: string; }

export const CHANNELS = [
  { id: '0', name: 'Web' },
  { id: '1', name: 'Mobile app' },
  { id: '2', name: 'Online agency' },
  { id: '3', name: 'Wholesaler (B2B)' },
];

async function get<T>(path: string): Promise<T> {
  const rs = await fetch(BASE + path);
  const body = await rs.json().catch(() => ({}));
  if (!rs.ok) throw new Error((body as { error?: string }).error ?? `HTTP ${rs.status}`);
  return body as T;
}

export const api = {
  base: BASE,
  engine: ENGINE,
  destinations: () => get<DestinationsRS>('/v2/destinations'),
  available: (p: SearchParams) =>
    get<AvailableRS>(`/v2/hotel/available?${new URLSearchParams({ ...p }).toString()}`),
  valuation: (rateId: string) => get<ValuationRS>(`/v2/hotel/valuation?rateId=${encodeURIComponent(rateId)}`),
};

const eur = new Intl.NumberFormat('en-GB', { style: 'currency', currency: 'EUR' });
/** Formats from integer cents: the browser never does money arithmetic in floating point. */
export function money(m: Money | number): string {
  const cents = typeof m === 'number' ? m : m.cents;
  const sign = cents < 0 ? '-' : '';
  const abs = Math.abs(cents);
  // Intl formats an exact decimal string (ES2023), so no float ever touches the amount
  const exact = `${sign}${Math.trunc(abs / 100)}.${String(abs % 100).padStart(2, '0')}`;
  return eur.format(exact as unknown as number);
}

const OFFER_LABELS: Record<Offer['type'], string> = {
  EARLY_BOOKING: 'Early booking',
  LONG_STAY: 'Long stay',
  LAST_MINUTE: 'Last minute',
  FREE_NIGHTS: 'Free nights',
  OTHER: 'Offer',
};

export function offerText(o: Offer): string {
  const label = OFFER_LABELS[o.type];
  switch (o.effect) {
    case 'PERCENT': return `${label} −${(o.value / 100).toLocaleString('en-GB', { maximumFractionDigits: 2 })}%`;
    case 'FREE_NIGHTS': return label;
    case 'FIXED_PER_NIGHT': return `${label} −${money(o.value)}/night`;
    default: return `${label} −${money(o.value)}`;
  }
}

export function offersText(offers: Offer[]): string | null {
  return offers.length ? offers.map(offerText).join(' + ') : null;
}

export function cancellationText(tiers: CancellationTier[], refundable: boolean): string {
  if (!refundable) return 'Non-refundable: cancelling costs the full amount from the moment of booking.';
  if (!tiers.length) return 'Free cancellation.';
  return tiers.map((t) => {
    const when = t.deadlineFrom === 'ARRIVAL' ? `less than ${t.days} days before arrival`
      : t.deadlineFrom === 'BOOKING' ? `from ${t.days} days after booking` : 'from the given date';
    const cost = t.basis === 'NIGHTS' ? `${t.value} night(s)` : t.basis === 'PERCENT' ? `${t.value / 100}%`
      : t.basis === 'FLAT' ? money(t.value) : 'the full amount';
    return `Cancelling ${when}: ${cost}.`;
  }).join(' ');
}

export function nightsBetween(checkin: string, checkout: string): number {
  return Math.round((Date.parse(checkout) - Date.parse(checkin)) / 86_400_000);
}

/** Deterministic illustration per hotel: a gradient whose palette depends on the destination kind. */
export function hotelArt(hotelId: number, destinationId: number): string {
  const palettes = [
    ['#0f4c5c', '#5fa8d3', '#f4d58d'], // beach
    ['#3d405b', '#81b29a', '#f2cc8f'], // city
    ['#1d3557', '#a8dadc', '#f1faee'], // ski
  ];
  const [a, b, c] = palettes[destinationId % 3];
  const angle = (hotelId * 47) % 360;
  return `linear-gradient(${angle}deg, ${a}, ${b} 60%, ${c})`;
}
