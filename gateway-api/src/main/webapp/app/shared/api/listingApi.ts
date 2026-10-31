import { http } from 'app/config/http';
import { ListingResponse } from 'app/shared/model/listing';

const BASE = '/api/listings';

/** Crawled listings (dba.dk, tradera.com): the public read behind /listing/{id}; the click-out itself is GET /out/{id}. */
export const listingApi = {
  get: (id: string) => http.get<ListingResponse>(`${BASE}/${encodeURIComponent(id)}`).then(r => r.data),
  outUrl: (id: string) => `/out/${encodeURIComponent(id)}`,
};
