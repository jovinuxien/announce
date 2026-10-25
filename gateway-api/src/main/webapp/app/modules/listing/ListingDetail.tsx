import { useEffect, useState } from 'react';
import { Alert, Badge, Button, Card, Col, Row, Spinner, Table } from 'react-bootstrap';
import { useTranslation } from 'react-i18next';
import { Link, useParams } from 'react-router-dom';
import { listingApi } from 'app/shared/api/listingApi';
import ProblemAlert from 'app/shared/components/ProblemAlert';
import { ListingResponse } from 'app/shared/model/listing';
import { formatDateTime } from 'app/shared/util/dates';
import { formatMoney } from 'app/shared/util/money';
import { describeError } from 'app/shared/util/problem';

/** The search with the same category (and kind) as the listing, for the way back from a gone ad. */
export function backToSearch(l: ListingResponse): string {
  const p = new URLSearchParams();
  p.set('kind', l.kind);
  if (l.categoryId != null) p.set('category_ids', String(l.categoryId));
  return `/search?${p.toString()}`;
}

/**
 * A crawled listing (source != local): the snippet the index holds, the attributes, and the way out to the source
 * through /out/{id} (a new tab). A STALE row says when the source last showed it; a GONE row (sold, ended or removed
 * at its source) says so instead of linking out, with a link back to the search of the same category.
 */
export default function ListingDetail() {
  const { id = '' } = useParams();
  const { t, i18n } = useTranslation('listing');
  const lang = i18n.language;
  const [l, setL] = useState<ListingResponse | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setL(null);
    setError(null);
    listingApi.get(id).then(setL).catch(e => setError(describeError(e, t('notFound'))));
  }, [id, t]);

  if (error) return <ProblemAlert message={error} />;
  if (!l) return <div className="text-center py-5"><Spinner animation="border" /></div>;

  const gone = l.status === 'GONE';
  const location = [l.postalCode, l.city].filter(Boolean).join(' ');
  const attributes = Object.entries(l.attributes ?? {});

  return (
    <Row className="g-4">
      <Col lg={7}>
        {l.imageUrl ? (
          <img src={l.imageUrl} alt={l.title} className="an-gallery-main rounded" />
        ) : (
          <div className="an-card-placeholder rounded" style={{ height: 320 }}>
            <i className="bi bi-image" />
          </div>
        )}
        {l.brief && (
          <Card className="mt-3">
            <Card.Body>
              <h2 className="h5">{t('snippet')}</h2>
              <p className="mb-0">{l.brief}</p>
              <div className="small text-muted mt-2">{t('snippetNote', { domain: l.domain })}</div>
            </Card.Body>
          </Card>
        )}
      </Col>
      <Col lg={5}>
        <div className="d-flex justify-content-between align-items-start">
          <div>
            <div className="small text-muted">
              {t(`common:kind.${l.kind}`)}
              {location && ` · ${location}`}
            </div>
            <h1 className="h3">{l.title}</h1>
          </div>
          <Badge bg="warning" text="dark" title={l.domain}>{l.domain}</Badge>
        </div>
        {gone ? (
          <Alert variant="warning" data-testid="listing-gone">
            <Alert.Heading as="h2" className="h5">{t('gone.title')}</Alert.Heading>
            <p className="mb-2">
              {t('gone.text', { domain: l.domain })}
              {l.sourceStatus && l.sourceStatus !== 'AVAILABLE' && <> {t(`gone.reason.${l.sourceStatus}`)}</>}
            </p>
            <Link to={backToSearch(l)} className="btn btn-outline-primary btn-sm">{t('gone.backToSearch')}</Link>
          </Alert>
        ) : (
          <>
            <div className="an-price fs-3">
              {l.saleType === 'AUCTION' ? `${t('common:saleType.AUCTION')} ${l.price != null ? formatMoney(l.price, l.currency, lang) : ''}` : formatMoney(l.price, l.currency, lang)}
            </div>
            {l.saleType === 'AUCTION' && l.endsAt && <div className="small text-muted">{t('auctionEnds', { date: formatDateTime(l.endsAt, lang) })}</div>}
            <div className="d-flex gap-2 mt-3 flex-wrap align-items-center">
              <Button as="a" href={listingApi.outUrl(l.id)} target="_blank" rel="noopener noreferrer nofollow" variant="primary">
                {t('openAt', { domain: l.domain })} <i className="bi bi-box-arrow-up-right" />
              </Button>
              {l.status === 'STALE' && (
                <span className="small text-muted" data-testid="listing-stale">{t('stale', { date: formatDateTime(l.lastSeenAt, lang) })}</span>
              )}
            </div>
          </>
        )}
        {attributes.length > 0 && (
          <Table size="sm" borderless className="mt-3 mb-2">
            <tbody>
              {attributes.map(([name, value]) => (
                <tr key={name}>
                  <th>{t(`attributes.${name}`, { defaultValue: name })}</th>
                  <td>{value}</td>
                </tr>
              ))}
            </tbody>
          </Table>
        )}
        <Card className="mt-3">
          <Card.Body>
            <h2 className="h6">{t('source.title')}</h2>
            <div className="small text-muted">{t('source.site', { domain: l.domain })}</div>
            {l.sourceCategory && <div className="small text-muted">{t('source.category', { category: l.sourceCategory })}</div>}
            {l.publishedAt && <div className="small text-muted">{t('source.published', { date: formatDateTime(l.publishedAt, lang) })}</div>}
            <div className="small text-muted">{t('source.lastSeen', { date: formatDateTime(l.lastSeenAt, lang) })}</div>
          </Card.Body>
        </Card>
      </Col>
    </Row>
  );
}
