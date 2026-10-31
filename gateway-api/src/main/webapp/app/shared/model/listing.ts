// GET /api/listings/{id} (announce-management, listing sub-context): a crawled listing in any status.
// A GONE row is answered too, so the page can say the ad is no longer available at its source.
export type ListingStatus = 'ACTIVE' | 'STALE' | 'GONE';
export type SourceStatus = 'AVAILABLE' | 'SOLD' | 'ENDED' | 'REMOVED';

export interface ListingResponse {
  id: string;
  source: 'dba' | 'tradera' | string;
  domain: string;
  externalId: string;
  kind: string;
  title: string;
  brief: string;
  imageUrl: string | null;
  price: number | null;
  currency: string | null;
  saleType: 'FIXED_PRICE' | 'AUCTION' | string;
  endsAt: string | null;
  sourceCategory: string | null;
  categoryId: number | null;
  attributes: Record<string, string>;
  city: string | null;
  postalCode: string | null;
  regionId: number | null;
  publishedAt: string | null;
  firstSeenAt: string;
  lastSeenAt: string;
  status: ListingStatus;
  qualityGrade: string | null;
  sourceStatus: SourceStatus | null;
  sourceCheckedAt: string | null;
}
