export interface Money { cents: number; amount: number; currency: string }

export interface Offer { type: string; effect: string; value: number }

export interface HotelOption {
  hotelId: number;
  hotelName: string;
  bestDeal: {
    rateId: string; planId: number; planName: string; roomId: string; roomName: string;
    boardId: string; boardName: string; net: Money; selling: Money; tax: Money; total: Money;
    refundable: boolean; onRequest: boolean; offers: Offer[];
  };
}

export interface AvailablePage {
  hotels: HotelOption[];
  minPrice?: Money;
  maxPrice?: Money;
  meta: { hotelsEvaluated: number; hotelsAvailable: number; offset: number; returned: number; computeNanos: number };
  error?: string;
  status?: number;
}

export interface SearchParams {
  destination: number;
  checkin: string;          // yyyy-mm-dd
  checkout: string;         // yyyy-mm-dd, 1..60 nights after checkin
  occupancy: string;        // adults[-childAge]*, e.g. "2-5-9"
  rooms?: number;
  channel?: number;
  market?: number;
  bookingDate?: string;     // default: today
  // model v3 (all optional)
  bookingMinute?: number;   // booking instant, epoch minutes (overrides bookingDate)
  extraRooms?: string;      // mixed occupancies: rooms after the first, "adults/age.age;adults/" (rooms is then ignored)
  client?: number;          // buyer: client and client group ids (0 = anonymous), agent type, sale scope (0..63)
  clientGroup?: number;
  agentType?: number;
  saleScope?: number;
  promo?: number;           // promo code index (0 = none)
  loyalty?: number;         // loyalty tier (0 = not a member, 1..63)
  extras?: string;          // optional extras "code:quantity;..."
  limit?: number;           // 1..1000, default 50
  offset?: number;
}

export interface BenchResult {
  searches: number; hotels: number; nights: number; totalMs: number;
  usPerSearch: number; nsPerHotel: number; searchesPerSecond: number; checksum: number;
}

export declare class Engine {
  destination: number;
  hotels: number;
  loadCatalog(source: string | URL | Response | ArrayBuffer | Uint8Array): Promise<{ hotels: number; destination: number; ms: number }>;
  search(params: SearchParams | string): AvailablePage;
  searchCsv(params: SearchParams | string): string;
  bench(n?: number, options?: { nights?: number; destination?: number; warmup?: number }): BenchResult;
}

export declare function createEngine(wasm?: string | URL | Response | ArrayBuffer | Uint8Array | WebAssembly.Module): Promise<Engine>;
