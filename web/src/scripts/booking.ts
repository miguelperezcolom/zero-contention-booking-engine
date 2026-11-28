// Client for the write side's booking API (phase 5, docs/api/easytravelapi-v2.md). TEST bookings only:
// every response carries `test: true` and a `notice`; nothing is reserved and nothing is charged.
//
// The site calls its own origin under /api/booking: `npm run dev` proxies it to the backoffice
// (ZCBE_BACKOFFICE, see astro.config.mjs). PUBLIC_BOOKING_API_BASE overrides it.
import type { CancellationTier, Money } from './api';

export const BOOKING_BASE: string = (import.meta.env.PUBLIC_BOOKING_API_BASE as string | undefined) ?? '/api/booking';

export const TEST_NOTICE = 'Demo only — fictional hotels, test bookings. Nothing is reserved and nothing is charged.';

interface TestResponse { test: true; notice: string; }

export interface Stay extends TestResponse {
  holdId: string; status: string; expiresAt: string;
  hotelId: number; hotelName: string; planId: number; planName: string; roomId: string; roomName: string;
  boardId: string; boardName: string; checkin: string; checkout: string; rooms: number; occupancy: string;
  onRequest: boolean; refundable: boolean; cancellation: CancellationTier[];
  net: Money; selling: Money; tax: Money; total: Money;
}

export interface PrebookRS extends Stay { holdSeconds: number; priceChanged: boolean; previousTotal?: Money; }

export interface BookingRS extends Stay {
  bookingId?: string; sagaState?: string; failureReason?: string; holder?: { name: string; email?: string };
  confirmation?: string; cancellationFee?: Money; refund?: Money;
}

export class BookingError extends Error {
  constructor(message: string, readonly status: number) { super(message); }
}

async function call<T>(method: 'GET' | 'POST', path: string, body?: unknown): Promise<T> {
  const rs = await fetch(BOOKING_BASE + path, {
    method,
    headers: body ? { 'Content-Type': 'application/json' } : undefined,
    body: body ? JSON.stringify(body) : undefined,
  });
  const json = await rs.json().catch(() => ({}));
  if (!rs.ok) throw new BookingError((json as { error?: string }).error ?? `HTTP ${rs.status}`, rs.status);
  return json as T;
}

export const booking = {
  prebook: (rateId: string, expectedTotalCents?: number) =>
    call<PrebookRS>('POST', '/v2/hotel/prebook', { rateId, expectedTotalCents }),
  release: (holdId: string) => call<BookingRS>('POST', '/v2/hotel/release', { holdId }),
  book: (holdId: string, name: string, email: string) =>
    call<BookingRS>('POST', '/v2/hotel/book', { holdId, holder: { name, email: email || undefined } }),
  get: (bookingId: string) => call<BookingRS>('GET', `/v2/hotel/booking?bookingId=${encodeURIComponent(bookingId)}`),
  cancel: (bookingId: string) => call<BookingRS>('POST', '/v2/hotel/cancel', { bookingId }),
};

/** Only example addresses: the backoffice refuses anything else, and never contacts them anyway. */
export const EXAMPLE_EMAIL = /^[A-Za-z0-9._%+-]{1,64}@(example\.(com|org|net)|[A-Za-z0-9.-]+\.(test|example))$/;
