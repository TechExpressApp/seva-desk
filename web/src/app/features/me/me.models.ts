/** What the app's own pages get from /api/me (see MyController.java). */

export interface FamilyMember {
  name: string | null;
  birthDate: string | null;
}

export interface MyProfile {
  email: string;
  firstName: string;
  lastName: string | null;
  phone: string | null;
  addressLine1: string | null;
  addressLine2: string | null;
  city: string | null;
  state: string | null;
  zip: string | null;
  country: string | null;
  birthDate: string | null;
  initiatedName: string | null;
  family: { spouse: FamilyMember | null; children: FamilyMember[] };
  okToEmail: boolean;
  okToWhatsapp: boolean;
}

export interface UpcomingEvent {
  id: string;
  slug: string;
  title: string;
  summary: string | null;
  description: string | null;
  startsAt: string;
  endsAt: string | null;
  location: string | null;
  pictureUrl: string | null;
  registered: boolean;
}

export interface MyRegistration {
  eventName: string;
  eventId: string | null;
  registeredAt: string;
  eventStartsAt: string | null;
}

export interface DonateOptions {
  options: { index: number; label: string; amount: number }[];
  allowOther: boolean;
  frequencies: string[];
  coverFees: boolean;
  cardEnabled: boolean;
  testMode: boolean;
  otherWays: { label: string; detail: string }[];
  currency: string;
}

export interface Song {
  key: string;
  title: string;
  body: string;
}

/** "One time", "Monthly", … */
export function frequencyLabel(f: string): string {
  return f === 'ONE_TIME' ? 'One time' : f.charAt(0) + f.slice(1).toLowerCase();
}

/** One of your paid gift shop orders (GET /api/me/orders). */
export interface MyOrder {
  orderNumber: string;
  placedAt: string;
  status: 'PAID' | 'PROCESSING' | 'READY_FOR_PICKUP' | 'SHIPPED' | 'COMPLETED' | 'CANCELLED';
  statusLabel: string;
  delivery: 'PICKUP' | 'SHIP';
  /** Maha Prasad pre-orders: the Sunday to collect it */
  pickup: string | null;
  shippingAddress: string | null;
  trackingNumber: string | null;
  items: { name: string; quantity: number; unitPrice: number; lineTotal: number }[];
  subtotal: number;
  discount: number;
  couponCode: string | null;
  shipping: number;
  total: number;
  currency: string;
}
