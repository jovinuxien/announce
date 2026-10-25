import { screen } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import ListingDetail, { backToSearch } from './ListingDetail';
import { renderPage, server, useMockServer } from 'app/test/testUtils';
import { ListingResponse } from 'app/shared/model/listing';

useMockServer();

const listing = (over: Partial<ListingResponse> = {}): ListingResponse => ({
  id: 'dba-25925994',
  source: 'dba',
  domain: 'dba.dk',
  externalId: '25925994',
  kind: 'GOODS',
  title: 'Peugeot 308',
  brief: 'BlueHDi 120 Allure SW · 2015 · 223.000 km',
  imageUrl: 'https://images.dbastatic.dk/x.jpg',
  price: 46000,
  currency: 'DKK',
  saleType: 'FIXED_PRICE',
  endsAt: null,
  sourceCategory: 'Cars/Private Car',
  categoryId: 1005001,
  attributes: { km: '223000', model_year: '2015' },
  city: 'Lystrup',
  postalCode: '8520',
  regionId: null,
  publishedAt: '2026-10-17T18:00:00',
  firstSeenAt: '2026-10-17T21:01:00',
  lastSeenAt: '2026-10-25T05:02:00',
  status: 'ACTIVE',
  qualityGrade: 'GOOD',
  sourceStatus: null,
  sourceCheckedAt: null,
  ...over,
});

function serve(l: ListingResponse) {
  server.use(http.get('/api/listings/:id', ({ params }) => (params.id === l.id ? HttpResponse.json(l) : HttpResponse.json({ status: 404 }, { status: 404 }))));
}

describe('ListingDetail', () => {
  it('shows an available listing with its price, attributes and the click-out to the source in a new tab', async () => {
    serve(listing());
    renderPage(<ListingDetail />, '/listing/:id', '/listing/dba-25925994', { anonymous: true });
    expect(await screen.findByRole('heading', { name: 'Peugeot 308' })).toBeInTheDocument();
    const open = screen.getByRole('button', { name: /Open at dba.dk/ });
    expect(open).toHaveAttribute('href', '/out/dba-25925994');
    expect(open).toHaveAttribute('target', '_blank');
    expect(screen.getByText('Mileage')).toBeInTheDocument();
    expect(screen.getByText('223000')).toBeInTheDocument();
    expect(screen.getByText(/46[  .,]?000/)).toBeInTheDocument();
    expect(screen.queryByTestId('listing-gone')).not.toBeInTheDocument();
    expect(screen.queryByTestId('listing-stale')).not.toBeInTheDocument();
  });

  it('says when a STALE listing was last seen and still offers the click-out', async () => {
    serve(listing({ status: 'STALE' }));
    renderPage(<ListingDetail />, '/listing/:id', '/listing/dba-25925994', { anonymous: true });
    expect(await screen.findByTestId('listing-stale')).toHaveTextContent(/Last seen at the source/);
    expect(screen.getByRole('button', { name: /Open at dba.dk/ })).toHaveAttribute('href', '/out/dba-25925994');
  });

  it('shows "no longer available" instead of the click-out for a GONE listing, with a way back to the search', async () => {
    serve(listing({ status: 'GONE', sourceStatus: 'SOLD' }));
    renderPage(<ListingDetail />, '/listing/:id', '/listing/dba-25925994', { anonymous: true });
    expect(await screen.findByTestId('listing-gone')).toHaveTextContent('This ad is no longer available at its source');
    expect(screen.getByTestId('listing-gone')).toHaveTextContent('sold');
    expect(screen.queryByRole('button', { name: /Open at/ })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Back to similar ads' })).toHaveAttribute('href', '/search?kind=GOODS&category_ids=1005001');
    expect(backToSearch(listing({ categoryId: null }))).toBe('/search?kind=GOODS');
  });

  it('shows the problem for an unknown id', async () => {
    serve(listing());
    renderPage(<ListingDetail />, '/listing/:id', '/listing/dba-0', { anonymous: true });
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });
});
