# The two frontend edges: `gateway-api` (customers) and `gateway-admin` (staff)

Status: design written 2026-09-26; both edges implemented 2026-09-26: `gateway-api` (section 9 records what was
built and the checklist run) and `gateway-admin` (section 4a records its decisions, section 7a its checklist).
Worktrees `gateway-api` and `gateway-admin` in `CLAUDE.md`. Model: litemall's `litemall-gateway-api` and
`litemall-gateway-admin` (`~/shopping_apps/litemall_app/litemall`), adapted to the announce
backend (`doc/announce-management-context.md`, `doc/crawled-listings.md`,
`doc/order-context.md`).

## 1. Shape

Each edge is one Maven module that is both the API gateway and the host of one single-page
application, exactly like litemall:

| | `gateway-api` | `gateway-admin` |
|---|---|---|
| Audience | members and visitors (buy, sell, search, chat) | staff (moderation, catalog, listings, orders, support) |
| Port | 8080 | 8081 |
| Java package | `org.linlinjava.announce.gatewayapi` | `org.linlinjava.announce.gatewayadmin` |
| Gateway | Spring Cloud Gateway (WebFlux), Eureka `lb://` routes, explicit routes only | same |
| SPA | `src/main/webapp`, npm package `@announce/customer-web` | `src/main/webapp`, `@announce/admin-web` |
| SPA stack | React 18, TypeScript 5, react-router 6, Redux Toolkit, axios, react-bootstrap 5, i18next (en, da, sv), webpack 5, jest | same |
| Build | `frontend-maven-plugin` in the `webapp` Maven profile (node v20.16.0 / npm 10.8.1 as in announce-management); `-P '!webapp'` skips it; `npm run webapp:dev` proxies `/api`, `/auth`, `/out`, `/ws` to the edge | same, proxy to 8081 |
| Identity | self-issued RS256 JWT for members over `announce_user` | self-issued RS256 JWT for staff over `announce_admin` + roles |

The existing `gateway` module (port 9001, routes `/goods/**` plus litemall's `/wx/**` and
`/admin/**`) is replaced by `gateway-api` and deleted in that worktree. `auth-server`
(legacy Boot 2) stays untouched and unused; an external identity provider can replace the
self-issued tokens later behind the same `IdentityForwardingFilter`.

## 2. Conventions shared by both edges

- **Deny by default.** `SecurityConfig` requires a valid Bearer token on every exchange except
  what `PublicPaths` enumerates. CSRF off (stateless JSON). The SPA keeps the access token in
  memory and the refresh token in an httpOnly cookie scoped to `/auth`.
- **No StripPrefix.** Backends keep their `/api/...` paths; routes are matched in declaration
  order, specific prefixes first.
- **Identity forwarding.** The edge strips every client-supplied `X-User-*` header, validates
  the token, and injects `X-User-Id`, `X-User-Type` (`MEMBER` or `ADMIN`) and, on the admin
  edge, `X-User-Roles`. The customer edge also strips `X-Staff-Id`, `X-Admin-Id`,
  `X-Seller-Id` and `X-Service-Token`. announce-management reads the owner of an announce
  from `X-User-Id` with `X-User-Type=MEMBER`; there is no `X-Seller-Id` any more (§10).
- **Machine token.** `MachineTokenRelayFilter` adds `X-Service-Token` (HMAC over the shared
  secret `ANNOUNCE_SERVICE_SECRET`) on the routes to our own services. The backends verify it
  and answer 401 to traffic that did not pass an edge (§10).
- **SPA history fallback.** A `WebFilter` rewrites every GET whose last path segment has no
  dot and that matches no route or public asset to `/index.html`, so deep links work.
- **Problem details pass through.** Backend `application/problem+json` bodies reach the SPA
  unchanged; the edge only maps its own auth failures (401 / 403) the same way.
- **Refresh tokens** live in a new table `announce_refresh_token` (`id`, `user_type`,
  `user_id`, `token_hash`, `expires_at`, `revoked`, `add_time`) in `db-reactive`, reactive
  mapper generated like the others.
- **Local dev.** Both edges register with Eureka and read the config server like the other
  modules. `docker/docker-compose.yml` gains the two edges once they build.

## 3. Customer edge routes (`gateway-api`, 8080)

| Path | Target | Auth |
|---|---|---|
| `/auth/login`, `/auth/register`, `/auth/refresh`, `/auth/logout`, `/auth/me` | local `AuthController` | public (`/auth/me` member) |
| `GET /api/announces/**`, `GET /api/categories/**`, `GET /api/brands/**` | `lb://announce-management` | public |
| `POST|PUT /api/announces/**` | `lb://announce-management` | member |
| `GET /out/**` | `lb://announce-management` | public (302 to the source listing) |
| `GET /api/listings/**` | `lb://announce-management` | public (one crawled listing in any status; the SPA page `/listing/{id}` reads it, `doc/crawled-listings.md` section 7) |
| `GET /api/search` | `http://searcher:8534`, `SetPath` to the OCS search API for tenant `announce_index` (`docker/cqrs`) | public |
| `GET /api/suggest` | `http://suggest:8536`, `SetPath` to the OCS suggest API for `announce_index` | public |
| `/api/auctions/**`, `/api/orders/**`, `/api/sellers/**` | `lb://order` | member |
| `POST /api/payments/webhook/**`, `POST /api/shipping/webhook/**` | `lb://order` | public (provider-signed; the service verifies) |
| `/api/conversations/**` | `lb://messaging` | member |
| `/ws/conversations/**`, `/ws/me` | `lb:ws://messaging` | member (token as `access_token` query parameter at handshake, injected as headers); `/ws/me` is the per-user notification channel (§15, 2026-10-26) |
| everything else | SPA fallback | public |

The search response is the OCS searcher JSON as is; the SPA's search module adapts it
(litemall's `modules/search/instantsearch` is the starting point).

## 4. Admin edge routes (`gateway-admin`, 8081)

| Path | Target | Auth |
|---|---|---|
| `/auth/**` | local admin `AuthController` | public |
| `/api/admin/listings/**` | `lb://announce-management` (exists: import, reindex) | ROLE_ADMIN |
| `/api/admin/announces/**` | `lb://announce-management` (new small controller: list all with filters, withdraw, expire, no owner header) | ROLE_ADMIN |
| `POST|PUT|PATCH|DELETE /api/categories/**`, `/api/brands/**` and their GETs | `lb://announce-management` | ROLE_ADMIN |
| `/api/admin/orders/**`, `/api/admin/bids/**`, `/api/admin/payouts/**` | `lb://order` | ROLE_ADMIN |
| `/api/admin/conversations/**`, `/api/admin/bulletins/**` | `lb://messaging` | ROLE_ADMIN |
| `/api/admin/users/**`, `/api/admin/admins/**`, `/api/admin/roles/**`, `/api/admin/permissions/**`, `/api/admin/regions/**`, `/api/admin/dashboard` | edge-hosted reactive controllers over `db-reactive` mappers (litemall's `EdgeAdmin*` pattern; there is no member context yet) | ROLE_ADMIN, `ROLE_SUPER` for admins and roles |
| everything else | SPA fallback | public |

Edge-hosted admin CRUD moves out to a member context when one exists; the SPA talks to the
same paths either way.

### 4a. Admin edge as built (2026-09-26)

- **Tokens.** RS256 through Nimbus (`spring-security-oauth2-jose`, no extra library). Claims `iss`/`aud`
  `announce-admin`, `sub` = admin id, `typ` `ADMIN`, `uid`, `username`, `avatar`, `roles`, `roleIds`, 2 h.
  Blank `announce.jwt.*-key-pem` selects the committed development pair `config/dev-admin-jwt-*.pem`
  with a warning; the `prod` profile refuses to start without real keys (`JwtKeyGuard`).
- **Roles to authorities.** `ROLE_ADMIN` for any account with at least one enabled, non-deleted role;
  `ROLE_SUPER` when one of those roles holds the permission `*` (seed: role 1, `admin123`). An account
  without an enabled role cannot sign in. Other permission strings are stored and editable
  (`PermissionCatalogue`) but not enforced yet.
- **Refresh tokens.** Opaque 256-bit value, SHA-256 stored in `announce_refresh_token` with
  `user_type=ADMIN` (table defined in `db-reactive/sql/announce_table.sql`, shared with `gateway-api`; id is a UUID chosen by the edge), 30 days,
  single use: `/auth/refresh` revokes and reissues, `/auth/logout` revokes, a reused token is 401 and the
  cookie is cleared. Cookie `announce_admin_refresh`: httpOnly, `Path=/auth`, `SameSite=Strict`,
  `Secure` under `prod`.
- **Route targets from properties.** Every route URI is `${announce.routes.<service>}` (default
  `lb://<service>`). The `dev` profile points announce-management at `http://localhost:8085` and
  messaging at `http://localhost:8086` because neither registers with Eureka yet; tests point them at
  MockWebServer. Eureka is off unless `ANNOUNCE_EUREKA_ENABLED=true`.
- **Machine token.** `X-Service-Token = v1.gateway-admin.<epochSeconds>.<hmacSha256(issuer:epochSeconds)>` over
  `announce.machine.secret` (the same layout and secret as the customer edge since 2026-10-01, §10); the staff
  JWT and the cookies are removed from every proxied request.
- **Edge controllers.** `/api/admin/users`, `/api/admin/admins`, `/api/admin/roles` (+ `/all`, `/{id}/permissions`),
  `/api/admin/permissions`, `/api/admin/regions`, `/api/admin/dashboard`, `/api/admin/listing-stats`
  (counts per source and status, recent GONE rows, most clicked; import and reindex stay in
  announce-management). REST-shaped, `{items, page, size, total}` pages, RFC 7807 problems with a `code`
  on conflicts (`username-taken`, `self-delete`, `role-in-use`, `role-name-taken`, `region-has-children`).
- **Moderation in announce-management.** New commands `ModerateWithdraw` and `ModerateExpire`
  (no owner check, mandatory reason, only on PUBLISHED); `AnnounceWithdrawn` and `AnnounceExpired`
  carry `moderatedBy` and `reason` (null for seller and scheduler actions); the read model gained
  `announce.moderated_by` / `moderation_reason`, cleared by the next transition. Exposed through
  `AnnounceAdminController` at `/api/admin/announces` (list in any status, `GET {id}`,
  `POST {id}/withdraw|expire {reason}` with the moderator from `X-User-Id`).
- **SPA dev server** on 9001 (the customer SPA keeps 9000), proxying `/api` and `/auth` to 8081.
- **Staff chat (2026-10-10, §11).** Routes `/api/conversations/**` and `/ws/**` to messaging, the token on a
  handshake as `?access_token=` (`WebSocketTokenFilter`), `ROLE_ADMIN` on `/ws/**`; `X-Staff-Id` and
  `X-Admin-Id` are stripped from clients, and every backend reads staff from `X-User-Id` + `X-User-Type=ADMIN`.

## 5. Customer SPA

Phase 1 codes against the backend that exists today (announce-management, crawled listings,
OCS). Phase 2 codes against the REST contracts in `doc/order-context.md` §8 and §9 behind
feature flags (`features.trade`, `features.chat`) with MSW mocks, so the screens are ready
when `order-reactive` and `messaging` land. (Since 2026-10-11 both flags default on: the chat screens run
against messaging, §15, and the trade screens against the order module, §16.)

Phase 1 modules (`app/modules/*`):

- **shell**: layout, header with kind tabs (Goods, Jobs, Events), search box with suggest,
  language switch, footer; auth guard; error boundary showing problem details.
- **auth**: login, register, logout, refresh on 401, profile (editable since 2026-10-11, §17).
- **home**: category roots per kind (from `/api/categories?kind=`), latest announces per kind
  (search sorted by `created_epoch`), region chooser.
- **search**: query, facets `kind`, `category_ids`, `price`, `region_id`/`city`, `condition`,
  `sale_type`, `source`, plus job facets (`contract_type`, salary) and event facets (dates),
  sort, pagination, result cards. A card with `source != local` shows the source domain and
  links through `/out/{id}` in a new tab.
- **announce**: detail page with one layout per kind (goods: price, condition, gallery,
  attributes; job: employer, contract, salary, deadline, how to apply; event: dates, venue,
  organizer, tickets), seller box, location map placeholder, share.
- **post**: wizard: kind, category (tree of that kind), kind-specific form (validation mirrors
  the aggregate invariants: event end after start and in the future, goods price unless
  giveaway or auction, no auction for jobs and events), gallery upload (URLs for now),
  location, preview, save draft, publish.
- **my-announces**: drafts, published, sold, withdrawn, expired; edit, publish, withdraw,
  mark sold.

Phase 2 modules (flagged): **auction** panel on a goods detail (current price, bid count, bid
form, snag-it, countdown, my bids), **buy** flow (request purchase, seller accept, pay with
the provider client secret, shipment tracking, confirm receipt, dispute), **orders** (buyer
and seller lists, detail with timeline), **chat** (conversation list, thread over WebSocket,
offer message, accept or decline, system messages).

## 6. Admin SPA

Phase 1: login; dashboard (counts of announces per kind and status, listings per source,
members) from the edge dashboard endpoint; categories per kind (tree, create, rename,
move, show or hide, delete); brands; announces moderation (filter by kind, status, seller,
region, text; detail; withdraw; expire); crawled listings (trigger import for a file,
reindex, counts per source and status, recent GONE rows, click counts); members (list,
search, status); admins, roles and permissions; regions.

Phase 2: auctions (list, bids, cancel a bid with reason), orders (list, detail with the
payment and shipment rows and a derived timeline, resolve dispute to release or refund) and
payouts overview read the order module through the edge since 2026-10-10 (§13; `features.trade`
defaults on). The support queue, the staff conversation screen and the bulletins read messaging's staff
routes and WebSockets through the edge since 2026-10-11 (§14, `features.chat` defaults on); `features.mocks`
puts every phase-2 screen on the fixtures.

## 7. Tests and acceptance

- Edge: `WebTestClient` route tests with MockWebServer as the backend. Public GET passes
  without token; write without token is 401; a valid token yields `X-User-Id` downstream and
  a spoofed client `X-User-Id` is dropped; the SPA fallback answers `/announce/abc` with
  `index.html` and `/app/main.js` with 404 when the asset is missing; `/api/search` reaches
  the searcher path for `announce_index`; the WebSocket route upgrades.
- SPA: jest for the post wizard validation per kind, the search facet state, the auth slice
  and the token refresh interceptor; `npm run i18n:check` passes for `en`, `da`, `sv`.
- Build: `mvn -pl gateway-api -P webapp -DskipTests package` produces a jar that serves the
  SPA; `mvn -pl gateway-api -P '!webapp' test` runs without node.
- Manual end to end, written as a checklist in this document once implemented: register,
  log in, post one announce of each kind, publish, find each in search with its kind facet,
  open a crawled listing and land on the source page; admin: log in, create a category of
  each kind, withdraw an announce, trigger a listings import.

### 7c. Auction schedule checklist (worktree `auction-schedule`, 2026-10-25)

Stack up with `scripts/start-stack.sh`. Steps and what was seen are recorded below once executed.

1. As a member, post a GOODS announce with sale type AUCTION; the wizard shows the two date
   pickers; set a start tomorrow and an end a week later; publish.
2. Open the announce detail: the goods section shows "Auction: starts {date}, ends {date}" and
   the auction panel shows the planned schedule (404 state while the seller has no payout account,
   otherwise the "not started" state with a disabled bid form).
3. Log in as another member and open the same announce: the bid form is disabled and says when
   bidding opens.
4. The result card of the announce (home, search, my announces) shows "Ends {date}".
5. Admin: Trade > Auctions lists the auction with a start and an end column.

Executed 2026-10-27 (03:00) on a stack started from this worktree's jars (`scripts/start-stack.sh
--no-build`) after the live database had been restored from the binary log (see the session report). The
steps were driven headlessly through the two edges with `curl`; the SPA rendering of the panel states is
covered by `AuctionPanel.spec.tsx`, and the bundle served at `/app/main.*.js` carries the new keys.

| Step | Result |
|---|---|
| Rules behind the wizard | `POST /api/announces` with end before start: 409 `auction-schedule-order`; a schedule on `FIXED_PRICE`: 409 `auction-schedule-not-allowed`. |
| 1. Post + publish | "Auction schedule check 7c" (`9608b514…`), AUCTION, start 2026-10-28 10:00, end 2026-11-04 10:00; publish 200. |
| 2. Detail | `GET /api/announces/{id}`: PUBLISHED, `goods.auctionStartsAt` / `auctionEndsAt` as posted, `expiresAt` 2026-12-26. While user123 had no payout account (first run, `ed0c20a0…`) the order log said "Seller 1 has no enabled payout account" and `GET /api/auctions/{id}` answered 404: the panel's 404 state with the planned schedule. After `POST /api/sellers/me/account` (fake provider: VERIFIED, payouts enabled) the next publish opened the auction: status OPEN, `startTime` / `endTime` equal to the announce's dates. |
| 3. Other member | As `exp21792849879`, `POST /api/auctions/{id}/bids` 20000: 409 `auction-not-started` "The auction starts at 2026-10-28T10:00" (the state in which the SPA disables the form). Extra: `PUT /api/announces/{id}` with the start one day later: 200, and `GET /api/auctions/{id}` shows `startTime` 2026-10-29 10:00 (RescheduleAuction driven by `AnnounceEditedV1`). |
| 4. Cards | `GET /api/announces?saleType=AUCTION&q=schedule check`: the row carries `auctionEndsAt` 2026-11-04T10:00. `GET /api/search?q=schedule check&limit=2`: one hit with `source=local`, `sale_type=AUCTION`, `starts_epoch` 1793268000, `ends_epoch` 1793786400; `sale_type=AUCTION&source=local&sort=starts_epoch` lists the local auctions in start order. |
| 5. Admin | `GET /api/admin/auctions`: `9608b514…` OPEN, start 2026-10-29T10:00, end 2026-11-04T10:00 (the data of the Starts and Ends columns). |
| Clean-up | The announces of the first two runs were withdrawn (their auctions CANCELLED); `9608b514…` stays published. |

Observed on the way, not part of this task: an announce published within about a second of the seller's
onboarding is still refused (the auction context's copy of `announce_seller_account` lags the onboarding
response); an unknown query parameter such as `size` is a field filter for the OCS searcher and yields zero
hits (the SPA sends `limit`); `AnnounceExpiryJob` fails every 15 minutes with
`CommandSubjectDoesNotExistException` for announce `2000018` (a seed row with no events) and `d3e5fad6…`.

### 7a. Admin edge checklist, executed 2026-09-26

Setup: live MySQL `announce_reactive_db`, `docker/cqrs` (EventSourcingDB, OCS indexer), announce-management
started from its jar on 8085, `gateway-admin` from its jar with `--spring.profiles.active=dev` on 8081
(routes to `http://localhost:8085`). Automated first: `mvn -pl db-reactive,gateway-admin -P '!webapp' test`
(19 tests: routes, auth flow, edge CRUD), `mvn -pl db-reactive,announce-management -P '!webapp' test`
(50 tests incl. the moderation end-to-end case), `npm test` (28), `npm run i18n:check` (421 keys, en/da/sv),
`mvn -pl db-reactive,gateway-admin -P webapp -DskipTests package` (jar contains `static/index.html` and
`static/assets/js/main.*.js`).

| Step | Result |
|---|---|
| `POST /auth/login` admin123 | 200, access token with `roles [ROLE_ADMIN, ROLE_SUPER]`, httpOnly cookie `announce_admin_refresh; Path=/auth` |
| `GET /auth/me`, `GET /api/admin/dashboard?days=7` | 200; 239 published goods, 54 active DBA listings, 2 members, 3 admins, 101 categories, 49 brands |
| Create a category of each kind (`POST /api/categories` GOODS, JOB, EVENT) | 201 x3; the EVENT root appears in `GET /api/categories?kind=EVENT` |
| Withdraw an announce as staff | post + publish a goods announce as seller 1, then `POST /api/admin/announces/{id}/withdraw {"reason":...}` through the edge: 200 WITHDRAWN; the admin listing shows `moderatedBy 1` and the reason within 4 s |
| Withdraw a seed row (`1006002`) | 404 `urn:announce:cqrs:subject-not-found`: the migrated seed rows exist only in the read model, they have no event stream. Expected; only announces posted through the API can be moderated |
| Trigger a listings import (`POST /api/admin/listings/import` with `done/dba_cars.json`) | 200 `{"seen":54,"inserted":0,"updated":0,"unchanged":54,"rejected":0}`; `POST .../reindex` 200; `GET /api/admin/listing-stats` lists the top clicked listing with its source url |
| Create a role with permissions and an admin holding it | role 201, `PUT /{id}/permissions` 200, admin 201 (password never returned); the new admin logs in with `roles [ROLE_ADMIN]`, gets 403 on `/api/admin/admins` and 200 on the dashboard; both deleted afterwards (204, 204) |
| SPA | `GET /` and `GET /announces/abc` answer `index.html` (200, text/html); `/assets/js/main.*.js` 200; `GET /api/admin/announces` without a token 401 problem |

Observations: announce-management's `/actuator/health` reports DOWN while the API works (a health
indicator of an unused binder; not caused by this change). The three "Checklist <KIND> 2026-09-26"
root categories were left in the database as visible evidence; hide them from the categories screen.

### 7b. Service descriptor checklist, executed 2026-10-24

Setup: live MySQL, `docker/cqrs` (EventSourcingDB 3000, Kafka 9094), announce-management from `spring-boot:run` on
8085 with `--announce.search.mode=noop`, messaging from `spring-boot:run` on 8086 with
`logging.level.org.springframework.web.reactive.function.client.ExchangeFunctions=TRACE` so every outbound call is
logged, the customer edge jar of worktree `gateway-api` (built 2026-10-11) on 8090 with the route overrides to 8085
and 8086. Service tokens stayed in `enforce` on both backends. The check of the worktree `service-descriptor` block:
a member opens a listing conversation and messaging resolves the seller through the shared descriptor
`org.linlinjava.announce.goods.api.AnnounceApi` instead of its deleted private copy.

| Step | Result |
|---|---|
| A new member registers through `/auth/register` and logs in | 201 (id 61), 200 |
| `GET /api/announces/2000001` through the edge, anonymous | 200, `kind GOODS, sellerId 1, status PUBLISHED`; the same call straight at 8085 without a token 401 |
| `POST /api/conversations {type: LISTING, announceId: 2000001}` as the member (REST) | 201, conversation `25c5615b-…` OPEN with participants buyer 61 and seller 1; a second POST answers the same id |
| messaging log | `HTTP GET http://localhost:8085/api/announces/2000001` then `Response 200 OK`, once per open (the descriptor client, signed with the service token) |
| `POST /api/conversations` for `no-such-announce` | messaging logs `Response 404 NOT_FOUND`; the member gets 404 problem `announce-not-found` |
| Customer SPA, headless Chromium: log in, open `/announce/2000001`, click "Message the seller" | `POST /api/conversations` 201, lands on `/messages/25c5615b-…` in 54 ms, thread header "Conversation about ad 2000001 · open · with member #1", socket "live"; messaging logs one more descriptor call with 200 |
| Read model | `announce_conversation` row `LISTING OPEN 2000001` |

Observations: the main checkout's `gateway-api/target` jar dates from 2026-09-26, before the edge trust change,
and answers every proxied call with 401 `service-token-invalid`; the worktree jar is the one to run. The member
(id 61) and the conversation were kept; their events live in the development store.

### 7c. Listing availability checklist, executed 2026-10-25

Setup: `scripts/start-stack.sh` from the `listing-availability` worktree (docker/cqrs started by the script, live
MySQL upgraded with `db-reactive/sql/migrations/2026-10-25_listing_availability.sql`: 590 age-only GONE rows became
STALE, 103 rows the probe had found dead stayed GONE as REMOVED), `announce.search.mode=ocs`, the crawler venv on
anaconda Python 3.9. The script printed the new warning: "newest crawl feed tradera_202610172301.jsonl is older than
max-feed-age (1 day)". The check of the worktree `listing-availability` block:

| Step | Result |
|---|---|
| Inventory before the crawl (admin edge, super token) | DBA active 0 / stale 190 / gone 103, TRADERA active 0 / stale 400; every row `index_state` NONE, `indexGap` 0; search facet `source` empty for dba and tradera |
| `crawler/run.sh` (5 pages each) | `dba_202610251954.jsonl` 238 items, `tradera_202610251954.jsonl` 400 items; the flow imported them within a minute: DBA 238 inserted, 238 GOOD, 238 indexed; TRADERA 400 inserted, 400 WEAK (`no_brief`: tradera had renamed its attribute spans since 2026-10-17; selector fixed, see `doc/crawled-listings.md` section 11), 400 indexed |
| `POST /api/admin/listings/reindex` | `{removed: 693, indexed: 638, failed: 0}` in 29 s: the documents of the pre-migration STALE and GONE rows left the index, the 638 ACTIVE rows were pushed again |
| Inventory after | DBA indexable 238 = indexed 238, TRADERA 400 = 400, `indexGap` 0 both; search facet `tradera 400, dba 238, local 27`; Elasticsearch document count 6689 |
| Customer SPA `/search?source=dba` (headless Chrome) | every card links to `/listing/dba-…`, no `/out/` link on the page |
| `/listing/dba-25739601` | heading "Toyota Corolla Verso", badge `dba.dk`, attributes Mileage / Model year / Fuel / Brand, button "Open at dba.dk" with `href=/out/dba-25739601` and `target=_blank`; no gone or stale note |
| "Open at dba.dk" | `GET /out/dba-25739601` 302 to `https://www.dba.dk/mobility/item/25739601`; that page answers 200 with the live ad (no SOLGT marker) |
| `POST /api/admin/listings/recheck-export` | `{DBA: 200, TRADERA: 200}`; `recheck/dba.urls` starts with the STALE rows (item 12184677 first, the one the survey found live) |
| `crawler/run.sh status` | 200 + 200 pages in about 10 minutes; dba 197×200 + 4×404 (AVAILABLE 168, SOLD 28, REMOVED 4), tradera 45 redirects to the category page (AVAILABLE 157, SOLD 21, ENDED 6, REMOVED 16) |
| Status feeds applied by the flow | DBA `reactivated 158, priceChanged 39, indexed 158`; TRADERA `reactivated 157, priceChanged 12, indexed 157`; inventory `sourceStatuses` DBA AVAILABLE 168 / SOLD 29 / REMOVED 107, TRADERA AVAILABLE 157 / SOLD 21 / ENDED 6 / REMOVED 16; `indexGap` 0 both |
| Row made GONE by hand (`dba-22807608`, `source_status` SOLD) + `POST /api/admin/listings/reconcile` | `{hiddenRemoved: 1}`; `GET /out/dba-22807608` 410; the document is gone from Elasticsearch (404) while a live row's is there (200); `/listing/dba-22807608` shows "This ad is no longer available at its source … It has been sold." with "Back to similar ads" to `/search?kind=GOODS` (no category mapped) and no "Open at" button |
| Tradera re-crawl with the fixed selector | `tradera_202610252012.jsonl`: 12 inserted, 387 updated, 378 GOOD, 21 WEAK, 399 indexed; end state DBA active 395 (393 GOOD), TRADERA active 569 (528 GOOD), `indexGap` 0, search facet `tradera 569, dba 395, local 27` |
| systemd user timers | `announce-crawler.timer` (05:00) and `announce-recheck.timer` (every 6 h at :30) enabled, linger on; `~/.config/announce-crawler.env` points at the worktree until the merge |

Observations: the search facet lagged the table by a few seconds while an import was running (the indexer commits in
bulk); timestamps from the spiders (`crawledAt`, `checkedAt`) are UTC and are stored as-is next to the service's
local times, an hour of slack the two-day staleness clock does not notice. The stack was left running.

**Addendum, rerun 2026-10-27 after the database restore.** The live `announce_reactive_db` was dropped by another
worktree session on 2026-10-25 22:15 (the bootstrap `announce_reactive_db.sql` starts with `DROP DATABASE`) and
replayed from the MySQL binary log on 2026-10-26 (`~/.announce-stack/restore-announce_reactive_db-2026-10-25.sh`).
The listing tables came back as left: 1343 rows, 962 ACTIVE all `INDEXED`, 200 STALE, 181 GONE, the migration
columns and keys present. In between the machine rebooted and the two timers, which are `Persistent=true`, ran their
catch-up passes (crawl feeds at 19:13, status feeds at 19:19 and 00:31); the other worktree's stack, running the
listing code from before this branch, imported `dba_202610261913.jsonl` (445 rows inserted and indexed without
bookkeeping, so `index_state` NONE) and rejected the status feeds into `failed/`. Rerun from this worktree at 03:06:

| Step | Result |
|---|---|
| Flow after the restart (feeds returned from `hold/` and `failed/`, one file per poll) | `dba_status_202610261913`: seen 200, available 163, sold 30, removed 7, reactivated 1, priceChanged 5, indexed 6, documentsRemoved 4; `dba_status_202610270031`: 161 / 31 / 8, documentsRemoved 2; `tradera_202610261913.jsonl`: 800 inserted (785 GOOD, 15 WEAK), 800 indexed; `tradera_status_202610261919`: available 150, sold 25, ended 6, removed 19, priceChanged 4, documentsRemoved 7; `tradera_status_202610270037`: same counts, nothing left to change |
| `POST /api/admin/listings/reindex` | `{removed: 5, indexed: 2189, failed: 0}` in 47 s: the 445 rows indexed without bookkeeping are `INDEXED`, the GONE rows that still claimed a document lost it |
| Inventory after | DBA active 827 = indexed 827, TRADERA active 1362 = indexed 1362, `indexGap` 0 both; search facet `tradera 1362, dba 827, local 27` (2216 matches) |
| Spot checks through the customer edge | `/api/listings/tradera-757877729` ACTIVE, GOOD, `/out` 302 to the tradera ad; `/api/listings/dba-25928764` GONE / SOLD from the 00:31 status feed, `/out` 410 |

Lessons: a timer stopped with `systemctl --user stop` is back at the next login because the unit is enabled and
persistent (disable it, or `systemctl --user mask`, for a real pause); while a stack without this branch's code runs
against the live database, its import flow takes the status feeds as crawl feeds (they end in `failed/`, intact) and
its crawl imports leave `index_state` NONE, which one reindex repairs. Timers restarted after this run; the stack was
stopped to free the ports.

### 7d. Chat notifications checklist (worktree `chat-notifications`, 2026-10-26, executed 2026-10-27)

What to run on the stack (`scripts/start-stack.sh`, accounts in `doc/stack-test-guide.pdf`): browser A and browser
B signed in as two members, B on any page but the thread; A writes to B about an announce: B sees the header badge
and a toast within a second, the title reads `(1) Announce`, the thread opens from the toast and the badge drops
once it is read. B opens a support conversation from the inbox: the admin browser's sidebar badge goes up by one
and a toast "New support request" appears; staff join from the queue: B gets the "support agent joined" toast; the
member writes again: the staff toast names the member and the preview.

| Step | Result |
|---|---|
| Manual run | **Executed 2026-10-27 03:34** on the stack started from this branch (jars of `ae3055d2`) against the live `announce_reactive_db` restored the day before. Three Chrome contexts driven by Playwright (system Chrome 131) stood in for three hand-operated windows; the script asserts the same things a person would look at. Member B (id 65, registered through `POST /auth/register` during the run) signed in, opened the listing conversation on announce 2000001 from "Message the seller", posted, and went to the home page; the seller `user123` answered from the thread: B's toast appeared 119 ms after the send with "Member #1" and the message, the header badge read 1, the title read `(1) Announce`, the toast opened the thread and the badge was gone once the thread had marked it read. `admin123` on the dashboard with a queue badge of 0: B sent a support request from the inbox and left the thread, the staff toast "New support request" appeared after 271 ms and the sidebar badge read 1; staff joined from the queue and B got "A support agent joined your conversation"; staff went back to the dashboard, B wrote again in the support thread, and the staff toast read "Member #65" with the message as preview 123 ms after the send. Thirteen of thirteen steps passed; the script and screenshots stayed in the session scratchpad (not committed). Two things to know when repeating it: `button[type="submit"]` matches the header search form before any page form in the customer SPA, and the stack's `/actuator/health` on announce-management answers 503 locally (Redis indicator), which `start-stack.sh` tolerates. |

## 8. Out of scope for the first iteration

Image upload to object storage (URLs only), SEO head rendering and sitemap (litemall has
them; port later), Google sign-in, password reset by mail, push notifications, a shared
`edge-common` module (the two edges duplicate the security package as litemall does; extract
when a third edge appears), Caddy or TLS, the OCS admin frontend.

## 9. `gateway-api`: what was built (2026-09-26) and the checklist run

Module `gateway-api` (root pom entry replaces `gateway`, which is deleted). Guide with the same content
as a PDF: `doc/gateway-api-guide.pdf`; module README: `gateway-api/README.md`.

**Edge.** `org.linlinjava.announce.gatewayapi`: `auth` (`AuthController` on `/auth/login|register|refresh|logout|me`
over `announce_user` through the ports `UserAccounts` / `RefreshTokenStore` and their R2DBC adapters; RS256
through Spring Security's Nimbus `JwtEncoder`/`JwtDecoder`, dev keypair in `application.yml`, blank keys mean
an ephemeral pair; refresh token = `<uuid>.<random>` with only the SHA-256 in `announce_refresh_token`, single
use, 30 days, httpOnly cookie `announce_refresh` on path `/auth`, `SameSite=Strict`), `security`
(`SecurityConfig` deny by default with problem-detail 401/403, `PublicPaths`, `IdentityForwardingFilter`
strips every client `X-User-*` and `X-Seller-Id` then injects `X-User-Id` + `X-User-Type=MEMBER`,
`WebSocketTokenFilter` turns `?access_token=` on `/ws/**` into the Bearer header), `machine`
(`X-Service-Token = v1.<service>.<epoch>.<hmacSha256(service:epoch)>` on routes whose metadata says
`serviceToken: true`), `gateway` (route filter `SellerHeader` copies `X-User-Id` into `X-Seller-Id` on the
announce-management routes only) and `web` (`SpaHistoryFallbackFilter`, `ProblemDetails`). Routes are the
table of §3 in `config/application.yml`, every target a property (`announce.routes.*`,
`announce.search.searcher-url|suggest-url`) so tests point them at MockWebServer and a local run needs no
Eureka. The `webapp` Maven profile (active by default) installs node v20.16.0 under `target/`, runs `npm ci`
and `npm run build`; webpack writes into `target/classes/static`.

**SPA** `@announce/customer-web` (React 18, TypeScript 5, react-router 6, Redux Toolkit, axios,
react-bootstrap, i18next en/da/sv, webpack 5, jest): shell with kind links, suggest box (`/api/suggest`)
and language switch; auth (login, register, profile; access token in memory only, silent single-flight
refresh on 401 through the cookie); home (category roots per kind from `/api/categories?kind=`, latest per
kind from search sorted by `created_epoch`); search (URL is the source of truth; facets rendered from the OCS
response: term facets as checkboxes, interval facets as min/max; `source` badge with the domain and
`/out/{id}` in a new tab for crawled listings; sort from `sortOptions`; pagination from `matchCount`);
announce detail per kind; post wizard (kind, category tree of that kind, kind form, location and picture
URLs, preview, save draft, publish) with `validation.ts` mirroring the aggregate rules; my announces with
edit, publish, withdraw and mark sold. Phase 2 behind `localStorage.announceFeatures`
(`{"trade":true,"chat":true,"mocks":true}`): auction panel, buy box and orders against the §8 contract,
contact-seller, inbox and thread (WebSocket with REST polling fallback) against §9, MSW handlers in
`app/mocks` (the WebSocket is not mocked; the thread polls). The chat screens were wired to messaging as built on
2026-10-11 (§15).

**Tests.** `mvn -pl gateway-api -P '!webapp' test`: 16 tests — `EdgeRoutesTest` (13, WebTestClient
against one MockWebServer standing in for every backend, in-memory auth stores: public GET without token,
write without token 401, valid token -> `X-User-Id`/`X-User-Type`/`X-Seller-Id` downstream, spoofed headers
dropped, order/messaging routes need a member and get no seller header, webhooks public POST only, click-out
public, search and suggest SetPath, SPA fallback and 404 for a missing asset, WebSocket handshake with the
query token, login/refresh rotation/logout revocation, problem details), `MachineTokensTest`,
`AuthPersistenceTest` (2, live MySQL). `db-reactive`: `AnnounceRefreshTokenMapperTest` plus the 39-mapper
smoke test. SPA: 29 jest tests (post validation per kind, search state/URL/OCS query, auth slice, refresh
interceptor incl. single flight, i18n parity), `npm run i18n:check` green.

**Checklist of §7, executed 2026-09-26** with announce-management on 8085 (`mvn -pl announce-management
-P '!webapp' spring-boot:run`), the live MySQL, `docker/cqrs` (ESDB, Elasticsearch, OCS indexer/searcher/
suggest; Kafka came from the litemall compose already holding 9092) and the edge jar started as
`java -jar gateway-api/target/gateway-api-0.0.1-SNAPSHOT.jar --server.port=8090 --eureka.client.enabled=false
--spring.cloud.config.enabled=false --announce.routes.announce-management=http://localhost:8085` (port 8090
because a Jenkins holds 8080 on the development machine; 8080 stays the configured default):

| Step | Result |
|---|---|
| `GET /` and `GET /announce/abc` serve the SPA `index.html` from the jar | OK |
| Register through `/auth/register`, log in, `/auth/me` | 201 / 200 / 200 (member 5) |
| Post one announce of each kind through `/api/announces` | 201 DRAFT ×3 |
| Publish each | 200 PUBLISHED ×3 |
| Event with end before start | 409 `An event must start before it ends` |
| Job with sale type AUCTION | 409 `A job announce cannot be auctioned` |
| Write without token | 401 problem detail, backend not called |
| Find each in `/api/search?q=…&kind=` with the kind facet | GOODS, JOB, EVENT found, `source=local`, facet `kind` = the kind |
| Crawled listings | announce-management's import job loaded `dba_cars.json` at start (54 rows); `/api/search?source=dba` lists them with `external_url` |
| `GET /out/dba-1117479380` through the edge | 302 to `https://www.dba.dk/toyota-aygo-10-benzin/id-1117479380/`, `click_count` 1; unknown id 404 |
| My announces (`seller=<me>&status=PUBLISHED`), withdraw the event | total 3, WITHDRAWN |
| Refresh with the cookie, logout, refresh again | 200 / 204 / 401 |

**Deviations and environment fixes.**
- `docker/cqrs`: the suggest container is published on host port **8536** (was 8081, the gateway-admin port);
  `application.search-service.yml` moved `weightedFields` out of `settings` (the current
  `ocs-search-service:latest` binds `settings` to an enum map and refused to start); the ESDB volume needed
  `chown 100:101` (image user `esdb`) on this machine. A fresh Elasticsearch has no `announce_index`: the
  indexer's `update` API refuses to create it (`langcode required for new index`), so bootstrap it once with
  `GET :8535/indexer-api/v1/full/start/announce_index?locale=en` then `POST …/full/done` with the returned
  session, or let a full listings reindex do it.
- Machine token: HMAC header on routes flagged by metadata (not "every `lb://` route"), so the same rule
  applies when a test or a local run points a route at a plain URL. The OCS routes carry no token.
- The edge answers its own 401/403 as `application/problem+json`; auth validation errors carry an `errors`
  array. Bad credentials are 401, a taken username 409, a disabled account 403.
- `/auth/me` reads `X-User-Id` injected by the identity filter, like every downstream service.
- The dev RSA keypair is committed in `application.yml` (like litemall); production must set
  `ANNOUNCE_JWT_PRIVATE_KEY_PEM` / `ANNOUNCE_JWT_PUBLIC_KEY_PEM` and `ANNOUNCE_MACHINE_SECRET`.
- Follow-ups done since: announce-management reads `X-User-Id` and the `SellerHeader` filter is gone, the
  backends verify `X-Service-Token` (both in §10), image upload (§9.1), `gateway-admin` (§4a). Still not done:
  profile editing, a real WebSocket mock for the chat screens. Where this section mentions `X-Seller-Id`,
  `SellerHeader` or `ANNOUNCE_MACHINE_SECRET`, §10 supersedes it.

### 9.1 Pictures and the reindex (2026-09-27)

After the first run the announces showed no pictures: the search index had been recreated empty and the
search projection only indexes on events, so the 240 seed announces (which carry CDN picture URLs) were
absent from home and search; the announces posted through the wizard had no pictures because it only
accepted pasted URLs. Two additions:

- announce-management: `AnnounceReindexService` + `POST /api/admin/announces/reindex` (on gateway-admin's
  `interfaces.rest.admin.AnnounceAdminController`, next to the moderation endpoints) walk the PUBLISHED
  rows of the read model and push every document again. Covered in `AnnounceKindsEndToEndTest`.
- gateway-api: package `storage` — `POST /api/storage/upload` (member, multipart `file`, images only,
  10 MB) stores under `announce.storage.dir` and in `announce_storage`, `GET /api/storage/fetch/{key}` is
  public; `StorageRoutesTest`. The wizard's gallery step got an uploader (pick files, reorder, remove, the
  first is the main picture) next to the URL box; the detail page renders HTML descriptions through
  DOMPurify (the migrated litemall goods carry `<p>` and `<img>`).

Build note: the worktrees share one local Maven repository, so whoever installs `db-reactive` last decides
which mappers the other worktrees' tests see; after a merge that removes mappers, `mvn -pl db-reactive clean
install` is needed, because a removed mapper XML survives in `target/classes` and gets packaged otherwise.

## 10. Edge trust: verified service token and one identity header (2026-10-01)

Until this step the backends trusted `X-User-Id` and friends from anyone who could reach their port, and the
customer edge copied `X-User-Id` into a second header for announce-management. Both are closed.

**The token.** Both edges sign every request they proxy to one of our services:

```
X-Service-Token = v1.<service>.<epochSeconds>.<hex hmacSha256(secret, service + ":" + epochSeconds)>
```

`<service>` is `gateway-api` or `gateway-admin` (or the name of a backend calling another backend). The secret
is one value for the whole system, `ANNOUNCE_SERVICE_SECRET` (dev default `dev-service-secret-change-me`;
`ANNOUNCE_MACHINE_SECRET` is gone). The admin edge used a three-part layout before; it now mints the same
layout as the customer edge. The edges do not depend on `cqrs-reactive`, so each keeps its own small minting
class; one test vector (secret `test-secret`, service `gateway-api`, epoch `1767225600`) is asserted in
`ServiceTokensTest` (cqrs-reactive) and in both edges' `MachineTokensTest`. The token is not bound to the
request: it only ever travels between our own processes and is refused when older than the allowed skew.

**The check.** `cqrs-reactive` has a `security` package (auto-configured, `doc/cqrs-reactive.md` §5a). In each
backend:

```yaml
announce:
  service-token:
    mode: enforce          # off | log | enforce
    secret: ${ANNOUNCE_SERVICE_SECRET:dev-service-secret-change-me}
```

| Mode | Behaviour |
|---|---|
| `off` | no check (the `test` profiles; a service run on its own) |
| `log` | the token is checked, a failure is logged, the request is served (for rolling the check out) |
| `enforce` | a missing, stale (more than 60 s off, `max-skew`) or forged token is answered 401 `application/problem+json` (`urn:announce:cqrs:service-token-required` / `-invalid`) |

`/actuator/**` stays open (`open-paths`; announce-management adds the API docs paths). The check covers the
WebSocket handshake of messaging. announce-management, order and messaging ship with `enforce`; under the
`prod` profile announce-management refuses to start without `ANNOUNCE_SERVICE_SECRET`.

**Service to service.** messaging looks an announce up in announce-management; its client opts in with
`cqrs.api.clients.announce-management.service-token: true` and then signs its calls as `messaging`. The
opt-in is per client so the token never goes to the OCS tier.

**Headers a client can no longer send.** The customer edge strips `X-User-*`, `X-Staff-Id`, `X-Admin-Id`,
`X-Seller-Id` and `X-Service-Token` from every request before it injects `X-User-Id` and
`X-User-Type=MEMBER`. Before, a signed-in member could add `X-Staff-Id` and messaging would treat the request
(and the WebSocket) as staff.

**One identity header in announce-management.** `interfaces.rest.Callers` reads the caller:

| Controller | Rule |
|---|---|
| `/api/announces` writes | `X-User-Id` with `X-User-Type=MEMBER`: 401 `no-principal` without an id, 403 `not-a-member` for another type |
| `/api/announces` reads | the same pair identifies the viewer (owners see their drafts); anyone else is a visitor |
| `/api/admin/announces/**` (all routes) | `X-User-Id` with `X-User-Type=ADMIN`: 401 without an id, 403 `not-staff` for a member |

`X-Seller-Id` is ignored and the edge's `SellerHeader` route filter is deleted. Member ids and staff ids are
different number spaces, which is why the type is checked on both sides.

**Working locally.** A direct `curl` to 8085 / 8083 / 8086 now answers 401. Go through an edge, or start the
service with `--announce.service-token.mode=off` and send the identity headers yourself:

```
curl -X POST http://localhost:8085/api/admin/announces/reindex -H 'X-User-Id: 1' -H 'X-User-Type: ADMIN'
```

**Deploying.** The edges and the backends must hold the same secret. announce-management must be deployed
before or together with the customer edge (an old announce-management still needs `X-Seller-Id`). To roll the
check out without a window of 401s, start the backends with `mode=log`, deploy the edges, then switch to
`enforce`.

**Tests.** `ServiceTokensTest`, `ServiceTokenWebFilterTest`, `HttpExchangeClientsTest` (cqrs-reactive);
`EdgeRequests` in the test kit signs a suite's requests, and the three end-to-end suites
(`AnnounceKindsEndToEndTest`, `OrderModuleEndToEndTest`, `MessagingEndToEndTest`) run with `enforce` and
assert the 401s, including an unsigned WebSocket handshake; `EdgeRoutesTest` of the customer edge asserts that
spoofed staff headers and a client's own service token never reach a backend.

**Manual check, executed 2026-10-01** with announce-management on 8085 (`enforce`, dev secret, import and
scheduled jobs off) and the customer edge on 8090, both from this branch's classes, on the live MySQL and
`docker/cqrs`:

| Step | Result |
|---|---|
| Direct `GET :8085/api/announces`, no token | 401 `service-token-required` |
| Direct `GET :8085/api/admin/announces` with `X-User-Id: 1`, `X-User-Type: ADMIN` | 401 |
| Direct call with a well-formed token that is old and signed with another secret | 401 |
| Direct `POST :8085/api/announces` with member headers | 401 |
| Direct `GET :8085/actuator/health` | answered (503: the legacy Redis probe is down, as before), not 401 |
| `GET :8090/api/announces` through the edge, anonymous | 200 |
| `POST :8090/api/announces` through the edge, not signed in | 401 |
| Register and log in through the edge | 201 / 200 (member 26, `edgetrust_1001`) |
| Post a goods draft through the edge while sending `X-User-Id: 1`, `X-Seller-Id: 1`, `X-User-Type: ADMIN` | 201 DRAFT, `sellerId` 26 |
| Owner reads the draft and lists `seller=26&status=DRAFT` through the edge | 200 DRAFT; total 1 |
| Visitor reads the draft, asks for the same listing | 404; total 0 |
| `/api/admin/announces` through the customer edge as that member | 404 (not routed) |

The check left member 26 and one DRAFT announce (`42dabea8-691b-469c-bafa-77354fc2f24d`, titled "Edge trust
check (draft, safe to delete)") in the development database; a draft cannot be withdrawn.

**Not part of this step.** The admin edge forwarded staff as `X-User-Id` + `X-User-Type=ADMIN`, while the
admin routes of order read `X-Admin-Id` and those of messaging read `X-Staff-Id`; closed in §11.
`/api/admin/listings/**` in announce-management has no caller check of its own.

Build note: `announce-management/src/main/resources/config/application-prod.yml` was an empty file and is not
any more. A `target/` built before this change holds an empty copy, and `maven-resources-plugin` 3.3.0 then
fails with `copy-resources failed: newPosition < 0`. Delete
`announce-management/target/classes/config/application-prod.yml` (or run `mvn -pl announce-management clean`) once.

## 11. Staff identity: one caller convention for every backend (2026-10-10)

After §10 the admin edge forwarded staff as `X-User-Id` + `X-User-Type=ADMIN` + `X-User-Roles`, but the staff
routes of order still read `X-Admin-Id` and those of messaging `X-Staff-Id`, so nothing staff did on those two
services worked through the admin edge; and the admin edge had no route for the staff chat at all. Both are
closed, "according to our backend": the backends keep the convention announce-management already had, and the
admin edge is completed around it. Nothing here involves an outside party: two edges, three backends, one
header pair.

**The convention.** `cqrs-reactive` (`security` package) has a `Caller` record and a `Callers` helper
(`doc/cqrs-reactive.md` §5a). Every service reads its callers through it:

| Call | Who passes | Otherwise |
|---|---|---|
| `Callers.member(headers)` | `X-User-Type=MEMBER` | 401 `no-principal` without an id, 403 `not-a-member` for staff |
| `Callers.staff(headers)` | `X-User-Type=ADMIN` | 401 `no-principal`, 403 `not-staff` for a member |
| `Callers.any(headers)` | either | 401 `no-principal` |
| `Callers.memberIfAny(headers)` | a member, else empty | never fails for a visitor or staff |

An id with a missing or unknown type is 403 `unknown-caller-type`; a non-numeric id is 400. `X-Seller-Id`,
`X-Staff-Id` and `X-Admin-Id` are read nowhere.

**Per module.**

| Module | Change |
|---|---|
| order | The six staff routes (`/api/admin/bids/{id}/cancel`, `/api/admin/auctions/{announceId}/cancel`, `/api/admin/auctions/close-due`, `/api/admin/orders/{id}` GET, `/resolve-dispute`, `/release`) read `Callers.staff`; the seventeen member parameters read `Callers.member`, so a staff id is no longer taken for the member with the same number. `X-Admin-Id` gone. |
| messaging | `Principals` is a thin layer over `Callers` (viewer, member, staff); `AdminMessagingController`, `/ws/staff` and `/ws/conversations/{id}` read the same pair. `X-Staff-Id` gone. |
| announce-management | its `Callers` delegates to the framework; behaviour unchanged. |
| gateway-admin | routes `/api/conversations/**` (staff read, post in and close the support conversations they joined) and `/ws/**` (`/ws/staff` bulletins, `/ws/conversations/{id}`) to messaging; `WebSocketTokenFilter` turns `?access_token=` into the bearer header, as on the customer edge; `ROLE_ADMIN` on `/ws/**`; `X-Staff-Id` / `X-Admin-Id` stripped from clients; the `dev` profile points order at 8083 and the WebSocket route at `ws://localhost:8086`. |

**Tests.** `CallersTest` (framework); `OrderModuleEndToEndTest` sends members and staff as the edges do and
asserts the two 403s and that `X-Admin-Id` is not an identity; `MessagingEndToEndTest` and
`ConversationControllerTest` the same for messaging, including the staff WebSocket handshake;
`EdgeRoutesTest` of the admin edge proves the staff identity reaches order and messaging, that the former staff
headers are dropped, and that the `/ws/staff` handshake with the query token is forwarded with the identity and
without the JWT. The load driver `ChatLoadDriver` sends the pair too.

**Manual run.** Not executed: the plan ended with a run through the admin edge against a local messaging
service, but another session was running messaging on port 8086 against the shared EventSourcingDB, Kafka and
MySQL, and a second node would have joined its consumer groups. While that instance ran, `MessagingEndToEndTest`
(whose read model is the live database) stalled because the instance kept overwriting the checkpoint rows the
suite had reset; it passed as soon as the instance stopped. Run the suite when no messaging instance uses
`announce_reactive_db`.

**Still open.** Roles are forwarded but not checked inside the backends (the edge enforces `ROLE_ADMIN`, and
`ROLE_SUPER` on its own admin, role and permission routes). The list endpoints the admin SPA's mocks call exist
since §12; wiring the screens to them is separate work (done: trade in §13, chat in §14).

## 12. Admin lists in the order module (2026-10-10)

The admin SPA's trade screens (auctions, orders, payouts) ran on mocks because the order module had no list
endpoints. It has them now, "according to the backend": each context serves its own read-model rows, as the
member endpoints return them, in the admin envelope `{items, page, size, total}` (1-based `page`, `size` capped
at 100), newest first. Staff identity as in §11; a member gets 403.

| Endpoint | Context | Filters | Answer |
|---|---|---|---|
| `GET /api/admin/auctions` | auction | `status`, `seller`, `q` (title) | page of `announce_auction` rows |
| `GET /api/admin/auctions/{announceId}` | auction | | `{auction, bids}` with every bid, cancelled and retracted included |
| `GET /api/admin/orders` | order | `status`, `seller`, `buyer`, `q` (title) | page of `announce_order` rows |
| `GET /api/admin/orders/{id}` | order | | the row (existed) |
| `GET /api/admin/orders/{id}/payment` | payment | | the `announce_payment` row |
| `GET /api/admin/orders/{id}/shipment` | shipping | | the `announce_shipment` row |
| `GET /api/admin/payouts` | order | `status` (payout status), `seller` | `{totals, page}` |

**Payouts.** There is no payout table. The order row holds the money for the seller (`payout_amount`), the fee,
the dispute state and every timestamp, and the order context has its own copy of the seller gate
(`announce_order_seller`). `Payouts` derives one line per order that holds or held money:

| Payout status | Order statuses | `releaseDueAt` |
|---|---|---|
| `PENDING_RELEASE` | PAID, SHIPPED, DELIVERED | delivered + delivery grace; shipped + dispatch grace (or + delivery grace when releasing on dispatch); none while only paid |
| `BLOCKED_DISPUTE` | DISPUTED | none |
| `RELEASING` | RELEASING | none |
| `SENT` | SETTLED | none |
| `REFUNDED` | REFUNDING, REFUNDED | none |

Each line carries the amounts, `sellerAccountStatus` and `payoutsEnabled` from the gate, the order status, and
the paid / released / settled / dispute timestamps. The totals cover every live order, not the page: pending,
blocked, releasing, sent and refunded amounts with their counts, `feesCollected` (settled deals) and
`feesPending`, from one hand-written aggregate query (`AnnounceOrderMapper.sumByStatus`, db-reactive). The
provider's `payout_ref` is the payment context's and comes with the payment endpoint.

**For the SPA wiring (done 2026-10-10, §13).** The mock types in `app/shared/api/{auctionsApi,ordersApi,payoutsApi}.ts`
differed from the real rows: amounts are decimals (`agreedPrice: 95.00`), not cents; the auction row says `title`,
`bidIncrement`, `autoExtendSec`, `startTime` / `endTime`, `closedTime` and the closed-by-buy-now status is
`CLOSED_SNAGGED`; the order row says `title` and has no `payment` / `shipment` / `timeline` (two more calls, no
timeline); the payouts answer is `{totals, page}` with the fields above (`feesCollected` means settled deals, the
mock summed every row). Bid rows say `bidTime` and `cancelledBy`.

**Tests.** `PayoutsTest` (derivation and totals), `AnnounceOrderTotalsTest` (the aggregate query, live MySQL),
and `OrderModuleEndToEndTest` lists the auctions, orders and payouts the scenarios produced, with the filters,
the paging guard, the payment and shipment details and the 403 for a member.


## 13. Admin SPA on the order endpoints (2026-10-10)

The trade screens of the admin SPA (`gateway-admin/src/main/webapp/app/modules/trade`) now read the order
module's admin endpoints of §12 through the admin edge instead of the MSW sketch. "According to the backend":
the SPA's types are the read-model rows as the contexts return them, nothing is reshaped on the way.

**Clients (`app/shared/api`).** `auctionsApi.ts`: `AuctionRow` (`announce_auction`: `title`, `bidIncrement`,
`autoExtendSec`, `startTime` / `endTime` / `closedTime`, decimal amounts, status `CLOSED_SNAGGED`), `BidRow`
(`bidTime`, `cancelledBy`), `AuctionView {auction, bids}`. `ordersApi.ts`: `OrderRow` (`announce_order`, with
`DECLINED`), `PaymentRow` and `ShipmentRow` behind their own queries (`GET /api/admin/orders/{id}/payment` and
`/shipment`; a 404 means "none yet" and is not an error), `ResolutionRequest {resolution, note}` as
`OrderController` takes it (the sketch sent `reason`). `payoutsApi.ts`: `PayoutOverview {totals, page}` with
`Payouts.PayoutRow` and `Payouts.PayoutTotals` field for field. The two mutations answer the domain record (cents,
other names); the SPA ignores the body and refetches through the RTK Query tags. Amounts go through
`formatMoney` (decimal); `formatCents` is no longer used by these screens.

**Screens.** One filter bar (`TradeFilterBar`) with the filters the endpoints accept: status plus seller id and
title words on auctions, status plus seller id, buyer id and title words on orders, status plus seller id on
payouts; the draft is applied on submit and kept in the URL (`usePaging.setFilters`). The auction panel shows the
increment, reserve, buy-now price, auto-extend and close time, every bid with its max amount, the cancelling
staff member, and lets staff cancel a bid only while the auction is OPEN. The order detail combines three calls and
derives its timeline from the rows' timestamps (`app/shared/api/orderTimeline.ts`: agreed, paid, shipped,
delivered, receipt confirmed, dispute opened, released, settled, closed, refund sent, last carrier event); there is
no event-timeline endpoint and the screens never read the event store. The payouts page shows the five totals of
`PayoutTotals` with their order counts, the fees collected and pending, and one line per order that holds or held
money with the order status under the payout status and the seller gate (`payoutsDisabled`).

**Flags and mocks (`app/config/features.ts`).** `trade` defaults on, `chat` stayed off until §14, and the MSW worker starts
only with `features.mocks` (`?features=trade,mocks`); before, any phase-2 flag started it outside production,
which would have hijacked the real trade calls in development. The fixtures (`app/mocks/tradeFixtures.ts`) are
in the real shapes, the handlers apply the real filters and the 404 rule for payment and shipment, and the payout
lines and totals are derived from the fixture orders the way `Payouts` does. The mock banner shows only with the
flag.

**Tests.** `npm test` runs 47 tests (28 before): `features.test.ts` (defaults, overrides, the mocks-only rule),
`orderTimeline.test.ts`, `tradeFilters.test.ts`, and one rendering test file per page (`AuctionsPage`,
`OrdersPage`, `OrderDetailPage`, `PayoutsPage`) over `msw/node` serving the same handlers and fixtures as the
browser, through RTK Query and the real base query. For that, jest got `customExportConditions: ['']`, the
polyfills borrow `fetch`, `Request`, `Response`, `Headers` and `FormData` from `undici` (new dev dependency) and
the base query uses the page's origin as an absolute base URL (same-origin as before). `npm run i18n:check`
passes with 457 keys in `en`, `da` and `sv`.

### 13a. Checklist, executed 2026-10-10

Setup: live MySQL, `docker/cqrs` (EventSourcingDB, Kafka 9094), the order service from its jar on 8083 (service
token enforced, every call went through the edge), `gateway-admin` from `mvn -pl db-reactive,gateway-admin -P
webapp -DskipTests package` with `--spring.profiles.active=dev` on 8081. The development database held one OPEN
auction with one bid and one PROPOSED fixed-price order from the 27 September stack run, nothing else, so the
rich states (disputes, payouts) were covered by the page tests over the fixtures. Automated first: `npm run
typecheck`, `npm run i18n:check` (457 keys), `npm test` (47), the jar contains `static/index.html`,
`static/assets/js/main.*.js` and `mockServiceWorker.js`.

| Step | Result |
|---|---|
| `GET /api/admin/auctions` | 200, one row with `title`, status OPEN, `currentPrice 120.0`, `bidIncrement 10.0`, `autoExtendSec 120`; `status=CANCELLED` total 0; `size=500` capped, 200 |
| `GET /api/admin/auctions/{announceId}` | 200, `{auction, bids}` with one ACTIVE bid (`bidTime`, `amount 120.0`) |
| `GET /api/admin/orders` | 200, one PROPOSED fixed-price row at 1250.0 (buyer 14, seller 10); `status=DISPUTED` and `q=zzzz` total 0 |
| `GET /api/admin/orders/{id}`, `/payment`, `/shipment` | row 200; payment 404, shipment 404 (none yet) |
| `GET /api/admin/payouts` | 200, every total 0 with 0 orders, currency DKK, empty page; `status=FAILED` 400 |
| Edge | no token 401; `GET /` and `GET /payouts` answer `index.html`; `main.*.js` 200 with the trade flag on and the body `{resolution, note}` |
| Auctions screen (headless Chromium) | one row, no problem alert, no mock banner; the bids panel opens with the increment line and the bid |
| Orders screen and detail | one row linking to its detail; summary, "No payment started", "No shipment requested", empty timeline (no timestamp on a PROPOSED order); no alert |
| Payouts screen | five tiles at DKK 0.00 with 0 orders, the fees line, the empty state; no alert |
| Filters | status DISPUTED on the orders screen writes `?status=DISPUTED&page=1` and shows the empty state |

Observations: the payment and shipment 404s come as Spring's default JSON, not problem+json (the SPA only looks
at the status). The browser console shows the expected 401 of the first silent refresh before login and the
two 404s.

## 14. Admin SPA on messaging's staff routes (2026-10-11)

The two chat screens of the admin SPA (support queue at `/support`, bulletins at `/bulletins`) were built on a
sketch of messaging written before the module existed and ran on the service worker's fixtures. Messaging ships
the staff side (`AdminMessagingController`, `ConversationController` for what a staff member does inside a
conversation, `/ws/staff` and `/ws/conversations/{id}`) and the admin edge routes it since §11. This round
wires the screens to it, adds the screen that was missing, and keeps the mocks for `features.mocks` only. No
edge or backend change.

**Where the sketch and the backend disagreed, and what the SPA does now.**

| Sketch | Backend | SPA now |
|---|---|---|
| conversation row with `openedBy`, `lastMessagePreview`, `staffId`, `participantIds` | `ConversationQueries.ConversationView`: `buyerId`, `subject`, `lastMessageSeq`, `lastMessageAt`, `messageCount`, `participants[{type,id,role,lastReadSeq,joinedAt}]`, `createdAt`, `closedAt`, `blockedReason`; no preview | types mirror the view; the queue shows subject, member, opened time, last activity with the count, the staff who joined |
| status filter with "All" | one status per call, `WAITING` by default, oldest first | one status at a time, WAITING first; the page polls every 15 s and refetches at once on a `queue` frame (since 2026-10-26, below) |
| page with `total` | `MessagingDtos.PageResponse {items, page, size}` | `Pagination` has an unknown-total mode: "Page n · k rows on this page", Next enabled while a full page came back |
| bulletin with `title`, `clientType` ALL/WEB/MOBILE, `postedBy`, `postedAt` | `Bulletins.BulletinView {id, adminId, audience, clientType, content, expiresAt, createdAt}`; content up to 1023 chars; client type a free string, empty = every client; audience STAFF or MEMBERS | form: content (first line = heading), audience, client type every / web / mobile sent lowercase, optional expiry; list per audience, newest first |
| join answers the list row | join, close and block answer the aggregate state (`ConversationResponse`); idempotent for a staff member already in; 409 `conversation-closed` / `conversation-blocked` | the answers are ignored, the row refetches through the query tag |
| no conversation screen | staff may read any conversation, and post once joined (`not-participant` otherwise); live frames `message`, `status`, `ack`, `error`, `pong` | new `/support/:id` screen |

**The conversation screen (`SupportThreadPage`).** Row from `GET /api/conversations/{id}`, history from
`GET {id}/messages?after=`, then `/ws/conversations/{id}?access_token=` through the edge (`WebSocketTokenFilter`
turns the query token into the bearer header). `message` frames are appended with the same de-duplication the
customer screen uses (message id, then client message id), `status` frames refetch the row, `ack` catches up the
history, `error` frames show in an alert. The composer posts a `post` frame and falls back to
`POST {id}/messages` when the socket is not open; while the socket is not open the screen polls every 5 s. The
read marker is raised with a `read` frame (REST fallback) once the staff member is a participant. Staff actions:
join (shown while WAITING or OPEN and not yet a participant), close, block with a reason in a modal. Bubbles:
member left, staff right (the signed-in admin in blue as "You"), SYSTEM centred. The hook `useSocket` is a port
of the customer SPA's `useConversationSocket` (reconnect with backoff, `unavailable` after three failures) with
the path and query parameters as arguments; the bulletins page used it on `/ws/staff?clientType=web` and
prepended a `bulletin` frame of the shown audience to the list.

**Notifications (2026-10-26, worktree `chat-notifications`).** The `/ws/staff?clientType=web` socket moved from
the bulletins page into the shell (`useStaffSocket`, one per session) and feeds a `notifications` slice:
`bulletin` frames (the bulletins page reads them from the slice and merges them with its list as before),
`queue` frames (messaging pushes one for every support conversation opened) and `activity` frames (a message in
a conversation this staff member joined). The sidebar entry "Support queue" carries the WAITING count from
`GET /api/admin/conversations/summary` (`{waiting, myUnread}`, fetched on load, polled every minute, invalidated by
a join) and goes up by one on a `queue` frame until the next summary sets it straight. Toasts bottom right: a
queue item ("New support request: subject", click opens the queue where Join lives) and an activity item (sender
and preview, click opens the conversation), except for the conversation on screen. The queue page keeps its 15 s
poll and refetches on a `queue` frame, so a new request shows within a second. i18n `chat.notifications.*`,
`common.nav.queueBadge` in en, da, sv. Tests: `Notifications.test.tsx` (badge from the summary, badge and toast
on a `queue` frame, refetch of the queue, activity toast and none for the open conversation) and the bulletins
live test rendered inside the shell.

**Flags and mocks.** `chat` defaults on (`?features=trade,chat` is the way back to the defaults after a
`?features=` reset). The chat fixtures (`app/mocks/chatFixtures.ts`) and handlers are in the real shapes with
the real rules: one status per call, size capped at 200, no total, join idempotent, 409 on a closed or blocked
row, 403 `not-participant` for a post before joining, duplicate `clientMsgId` answered as `duplicate: true`,
`POST /read` 204, bulletins by audience and expiry. Join, close and block change the row only: the backend
pushes a `status` frame and posts no message (SYSTEM messages come from order events through
`OrderEventsSubscriber`); the first fixtures assumed otherwise and were corrected after the run against the
backend. The live frames are not mocked in the browser; the screens poll.

**Tests.** `SupportQueuePage`, `SupportThreadPage` and `BulletinsPage` page tests over msw/node (the trade
test utilities moved to `app/test/testUtils.tsx`), a `FakeWebSocket` double in `app/test/fakeWebSocket.ts`
(records the URL and the sent frames, opens on the next tick or never, lets a test push server frames), and
`chatHelpers.test.ts` for the frame mappers, the socket URL and the bulletin helpers. The suite is 65 tests in
17 files (47 before). `npm run typecheck`, `npm run lint` and `npm run i18n:check` (493 keys in en, da, sv)
are clean.

### 14a. Checklist, executed 2026-10-11

Setup: live MySQL, `docker/cqrs` Kafka 9094, `gateway-admin` from `mvn -pl db-reactive,cqrs-reactive,gateway-admin
-P webapp -DskipTests package` with `--spring.profiles.active=dev` on 8081, messaging from
`mvn -pl messaging spring-boot:run` on 8086 after installing the sibling modules from this worktree. Two
deviations from the plain recipe: the development EventSourcingDB on port 3000 still hangs on every streaming
read (ping 200, `read-events` never answers; the state noted on 10 October), so messaging ran against a
throwaway `eventsourcingdb:1.2.0` on port 3001 with `--data-directory-temporary`, its four read-side checkpoint
rows (`conversation-read-model` 0 and 1, `messaging-live`, `messaging-public`, all at event 36) deleted before
and restored after the run; and messaging ran with `--announce.service-token.mode=off` so the member side could
be driven with curl directly (`X-User-Id` + `X-User-Type=MEMBER`) without the customer edge. Every staff call
went through the admin edge. The three support conversations and two bulletins the run wrote were deleted from
the development database afterwards, because their events live in the throwaway store.

| Step | Result |
|---|---|
| Member 42 opens a support conversation and posts | 201 both; `GET /api/admin/conversations?status=WAITING` through the edge answers the row with `subject`, one USER participant, `{items, page, size}` without total |
| Support queue screen | one WAITING row: subject, member `#88` linking to the member, opened time, "1 messages", Waiting badge, Join; "Page 1 · 1 rows on this page"; no alert, no mock banner |
| Join from the queue | navigates to `/support/{id}`; header "Open · Member #88 · Staff #1 · Opened …", composer shown; the WAITING list is empty afterwards and the OPEN list holds the row |
| Conversation screen | history rendered (member bubble left), socket badge "Live" on `ws://localhost:8081/ws/conversations/{id}?access_token=…`, `read` frame sent |
| Staff reply through the socket | "Hello, I am looking at the payment now." appears as "You" (pushed back through `messaging.live`) |
| Member reply over REST while the screen is open | arrives live in 66 ms; the member's `GET …/messages` lists all three messages |
| Bulletins screen | socket "Live" on `/ws/staff?clientType=web`; posting content, client type web → "Bulletin posted.", one row with heading, body, "Web", author #1 |
| Bulletin posted by another client (curl through the edge) | prepended live in 94 ms; list order newest first (New PostNord labels, Planned maintenance) |
| Close from the screen | footer "This conversation is Closed.", badge Closed, Close and Block gone; `/support?status=CLOSED` lists it |
| Block with a reason (edge) | 200; the row reads BLOCKED with `blockedReason` "Abusive language" |
| Rules | join on the closed conversation 409 `conversation-closed` (problem+json); a member post into it 409 as well |
| Console | one expected 401 (the silent refresh before login); nothing else |

## 15. Customer SPA on messaging's member routes (2026-10-11)

The customer SPA's chat (contact-seller button on an announce, inbox at `/messages`, thread at `/messages/:id`)
was written on 26 September against the §9 sketch, before messaging existed, and ran on the service worker's
fixtures. The customer edge already routes `/api/conversations/**` and `/ws/conversations/**` to messaging with
the service token, and `WebSocketTokenFilter` turns the `access_token` query parameter into the bearer header.
This round corrects the client to messaging as built, closes the gaps the comparison found, adds the way to reach
support, and verifies the screens against the running service. No edge or backend change.

**Where the sketch and the backend disagreed, and what the SPA does now.**

| Sketch | Backend | SPA now |
|---|---|---|
| a `message` frame is the REST row (`id`, `offerAmount`, `offerCurrency`) | `MessageLive`: `messageId`, `offerAmountCents`, `currency` | `messageOfFrame` maps the frame before it is appended; de-duplication on message id, then client message id |
| own messages recognised by `senderType === 'MEMBER'` | `SenderType` is `USER`, `ADMIN` or `SYSTEM` | `isMine`: `USER` plus the signed-in id; `ADMIN` lines carry a "Support" label, `SYSTEM` lines are centred |
| open, accept, decline and close answer the row | they answer the aggregate (`ConversationResponse`: `lastSeq`, offers in cents, participants without read markers) | typed as such; used for the id (open) and for the status and offers (accept, decline), the row is refetched afterwards |
| the composer only on OPEN | a member may post while WAITING (support, before staff joins); 409 `conversation-closed` / `conversation-blocked` otherwise | `isWritable`: OPEN or WAITING; closed and blocked rows show why |
| no way to open a SUPPORT conversation | `POST /api/conversations {type: SUPPORT, subject}` opens WAITING; the first message is what the staff queue shows | the inbox has a "Contact support" form: subject and first message, then the thread |
| row refetched on every frame | the live topic outruns the read-model projection by tens of milliseconds | the row is updated from the frame first (open offer from an OFFER message; status, joined staff, accepted offer, closed time from a `status` frame) and refetched once, one second later |
| a just-opened conversation is read at once | the row appears a moment after the command | the first misses on `GET /api/conversations/{id}` are retried quietly every second; the alert shows after five |
| `openOffer.amountCents` on the row | `OfferView {messageId, amount, currency, at}` with a decimal amount | the row's offers are decimals, the aggregate's cents; both typed |

**Screens.** `Thread`: row and history over REST, `/ws/conversations/{id}?access_token=` through the edge,
`post` and `offer` frames with the REST fallback, `read` frames as messages arrive, polling every 5 s while the
socket is not open, the accept / decline box for the seller while an offer is open, the offer composer for the
buyer of a listing while none is, and a notice for each `status` change (joined, offer accepted or declined,
closed, blocked). The header links a listing conversation to its announce and names the other member or the
support agents. `Inbox`: the member's conversations latest first (status, other member, open-offer badge, unread
count), polled every 30 s and moved at once by the notification frames (below), plus the support form. `ContactSeller`: the same button; a second click lands in the
same conversation because messaging derives the id from the announce and the buyer; 409 `buyer-is-seller` and
404 `announce-not-found` show as problem alerts.

**Flags and mocks.** `chat` defaults on; `trade` stays off because the trade screens still code against §8 and
were never checked against the order module. The chat fixtures moved to `app/mocks/chatData.ts` in messaging's
shapes and rules (deterministic listing ids, WAITING support rows, 403 `not-participant`, 409 rules, duplicate
client message ids, no message posted by open, accept, decline or close). The mock seller's auto-reply stays for
the browser (`features.mocks`) and is off in the tests. The service worker script was regenerated for the pinned
msw version.

**Tests.** The customer SPA had unit specs only. The admin SPA's render helper (store signed in as member #1,
router, msw/node over the same handlers) and `FakeWebSocket` double were ported to `app/test/`; axios goes
through jsdom's `XMLHttpRequest`, which msw intercepts, so the handlers keep relative paths. Page specs for
`Thread` (history and live frames, own bubbles, socket post with echo, REST fallback, buyer offer with the row
update, seller accept, CLOSED status frame, WAITING support with a JOINED frame, closed support read-only, the
quiet retry of a not-yet-projected row), `Inbox` (order, unread, support form, empty) and `ContactSeller`
(request body and navigation, 409, 404), plus `chat.spec.ts` for the helpers and `features.spec.ts`. The suite is
50 tests in 10 files (31 in 5 before). `npm run typecheck` and `npm run i18n:check` are clean (chat namespace
rewritten in en, da, sv). Two dependency pins: `msw` 2.7.0 (2.15 pulls an ES-module dependency jest cannot load)
and `undici` 6.21.0 (undici 7 opens a `MessagePort` at load time that keeps the jest worker alive).

**Notifications (2026-10-26, worktree `chat-notifications`).** The layout opens one `/ws/me?access_token=`
socket per signed-in session (`useMeSocket`, same reconnect and backoff as the thread socket; while it is not
open the counts are polled every 60 s). Every `activity` frame (a message by somebody else in one of the member's
conversations, or staff joining a support conversation) lands in a `notifications` slice: the header shows a
badge with the unread conversation count next to the account menu and on the Messages entry, from
`GET /api/conversations/unread` (`{conversations, messages}`, fetched when the socket opens and after every
read marker) and bumped by the frames until the next fetch; the document title is prefixed `(n) ` while n > 0
(the base title is a constant, never read back); a toast bottom right shows the sender and the preview (a
generic line for an offer, a picture or a join) and opens the thread, except for the thread on screen; the
inbox row moves at once (unread, time, a preview line) and the thread's read marker refreshes the count. The
inbox has a "Desktop notifications" switch: the browser permission is requested on the click only, the choice
lives in `localStorage` (`announce.desktopNotifications`), and a `Notification` is shown only while the tab is
hidden (click focuses the tab and opens the thread). i18n `chat:toast.*`, `chat:desktop.*`,
`common:header.unread` in en, da, sv. Tests: `Notifications.spec.tsx` (badge and title from the count endpoint,
toast and navigation from an `activity` frame, no toast for the open thread, the generic lines and
de-duplication, inbox row update and the opt-in).

### 15a. Checklist, executed 2026-10-11

Setup: live MySQL, `docker/cqrs` Kafka 9094, the customer edge jar (`mvn -pl gateway-api -P webapp -DskipTests
package`) on 8090 with the route overrides to announce-management 8085 and messaging 8086, the admin edge jar
with `--spring.profiles.active=dev` on 8081, messaging and announce-management from `spring-boot:run`. Service
tokens stayed in `enforce` on both backends: every member call went through the customer edge, every staff
call through the admin edge. Two deviations: the development EventSourcingDB on port 3000 still hangs on every
streaming read, so both backends ran against a throwaway `eventsourcingdb:1.2.0` on port 3001
(`--data-directory-temporary`), with the seven read-side checkpoint rows of messaging (`conversation-read-model`
0 and 1, `messaging-live`, `messaging-public`, at 37) and announce-management (`announce-public`,
`announce-read-model`, `announce-search`, at 2613) deleted before and restored after; and announce-management ran
with `--announce.search.mode=noop` so the test announce never reached the search index. The two members, the
announce and the two conversations the run wrote were deleted from the development database afterwards, because
their events live in the throwaway store. One build gotcha on the way: the shared `~/.m2` held a `cqrs-reactive`
jar without `security.Callers` (installed by another worktree), so the first announce POST failed with
`NoClassDefFoundError` until `mvn -pl cqrs-reactive clean install` from this worktree.

| Step | Result |
|---|---|
| Seller and buyer register through `/auth/register`; the seller posts a GOODS announce and publishes it | 201, 201, 201, 200; the row reads PUBLISHED with the seller's id |
| The seller opens their own announce | no "Message the seller" button (owner sees Edit) |
| The buyer clicks "Message the seller" | `POST /api/conversations {type: LISTING, announceId}` 201, lands on `/messages/{id}`, socket "live" on `ws://localhost:8090/ws/conversations/{id}?access_token=…`; a second click lands on the same id |
| The buyer writes | `post` frame; the echo renders as an own bubble (right, blue) |
| Seller's inbox | the row "Ad … · open · with member #37", unread badge 1, latest first |
| Seller's thread | the buyer's line left, no offer composer for the seller; reply over the socket arrives on the buyer's screen in 157 ms |
| The buyer offers 4 200 | `offer` frame in cents; the seller's Accept / Decline box appears in 137 ms (from the frame, before the row); the buyer sees "Your offer of 4.200 kr. is waiting for the seller" and no offer composer |
| The seller accepts | the buyer gets the `OFFER_ACCEPTED` notice in 197 ms, the offer line reads "(accepted)", the seller's box is gone; messaging relays `OfferAcceptedV1` |
| The buyer contacts support from the inbox | `POST /api/conversations {type: SUPPORT, subject}` then the first message; thread WAITING with the waiting hint, composer enabled, the row in the staff queue (`GET /api/admin/conversations?status=WAITING` through the admin edge) |
| Staff joins, replies and closes through the admin edge | JOINED notice and "Support agent #1" in 105 ms, status open; the staff line with the "Support" label in 108 ms; the member's answer listed on the staff side; close in 121 ms, composer disabled, "This conversation is closed." |
| Buyer's inbox afterwards | the support row closed, the listing row open with member #36 |
| Rules | a post into the closed conversation 409 `conversation-closed`; the seller contacting their own announce 409 `buyer-is-seller` |
| Console | the expected 401 (silent refresh before login) and one 404 on the buyer: the quiet row retry right after opening |

Left open: an unread badge in the header, image attachments, the customer trade screens on the order module,
push notifications.

**Re-run on the development store (2026-10-11, evening).** After `docker restart announce_esdb` the same drive ran
with messaging, announce-management and both edges on the real store (no throwaway store, no checkpoint reset, the
members, the announce and the two conversations kept, the announce withdrawn through the edge afterwards). Every
step above passed again; the live arrivals were faster (seller reply 125 ms, offer box 135 ms, offer accepted
117 ms, staff joined 77 ms, staff reply 76 ms, close 70 ms) and the console showed only the expected 401, no 404:
the rows were already projected when the screens read them. The store itself was never the problem: with no
consumer attached, curl streams all 13 582 events in about a second, twice in a row. What wedges it is what the
10 October note described from the other side: when the services' event processors replay a long stretch and the
store's writes to a slow consumer time out (`write tcp … i/o timeout` in the container log), several broken
streams in a row leave the store answering `ping` but never another `read-events`, for every client, including
one inside the container. It happened again right after the first restart, when messaging and announce-management
attached while the store was still reporting `health: starting` and replayed together; a second restart, waiting
for `healthy`, then attaching messaging alone (its three processors replayed to the head in two and a half
minutes with one broken stream that recovered) and announce-management afterwards, held. A workaround, not a
fix; the store (eventsourcingdb 1.2.0, evaluation licence) or the framework's consumption pace is the place to
look.

## 16. Customer SPA on the order module's member routes (2026-10-11)

The trade screens of the customer SPA (auction panel and buy box on the announce page, orders list, order detail)
were written on 26 September against the §8 sketch and ran on the service worker's fixtures. The customer edge
routes `/api/auctions/**`, `/api/orders/**`, `/api/sellers/**` and the provider webhooks to the order module with
the service token. This round corrects the client to the module as built (the same rows the admin SPA reads since
§13), adds the two pieces a member could not do, and verifies the screens against the running module. No edge or
backend change.

**Where the sketch and the backend disagreed, and what the SPA does now.**

| Sketch | Backend | SPA now |
|---|---|---|
| cents and sketch names (`amountCents`, `announceTitle`, `currentBidCents`, `endsAt`) | the read-model rows: decimals, `title`, `agreedPrice`, `feeAmount`, `payoutAmount`, `currentPrice`, `bidIncrement`, `endTime`, timestamps per step | `app/shared/model/trade.ts` holds the rows field for field (same types as the admin SPA) and the request records in cents |
| ten order statuses from REQUESTED | thirteen: PROPOSED, AGREED, PAYMENT_PENDING, PAID, SHIPPED, DELIVERED, RELEASING, SETTLED, DISPUTED, REFUNDING, REFUNDED, CANCELLED, DECLINED; auctions close as CLOSED_WON, CLOSED_UNSOLD, CLOSED_SNAGGED | every status named and coloured; actions keyed on the module's rules |
| the auction read is the row | `{auction, bids}`; the row's `bidCount`, `currentPrice`, `bidIncrement` give the minimum next bid (`Auction.minimumNextBidCents`); the route needs a member token at the edge | panel on the row and the bids: minimum, countdown, own standing bid, retraction, outcome; a visitor sees the invitation to log in; a 404 means no auction is open yet (seller not payable) |
| the orders list is a page with a timeline per order | a plain array, 0-based page, no timeline | list newest first; the detail combines the order, payment and shipment rows (404 = none yet) and derives the timeline from their timestamps (`orderTimeline`, ported from the admin SPA) |
| commands answer the row | they answer the aggregate (cents) | typed as such; the screens refetch the rows |
| no payout account | AcceptPurchase and OpenAuction refused with `seller-not-payable` until `POST /api/sellers/me/account` | `PayoutsCard` on the seller tab of the orders page and on the profile; the refusal links to it |
| "Pay (fake provider)" posted the webhook from the browser | the webhook is HMAC-signed with the backend's secret; the real flow is the provider's checkout with the payment row's client secret | the detail shows "waiting for your payment through <provider>" and the payment row; nothing to click until a provider is wired |
| an empty shipment request | `{service, parcelSize, fromAddress, toAddress}`; the row carries the label URL and the carrier's last event | a four-field form for the seller on PAID; the label link for the seller only |
| the row read right after a command | the projection lands a moment after the aggregate answers (seen: 1 s for the seller account) | commands show the aggregate's answer where they can (payouts) and refetch once more a second later; a just-created order is retried quietly up to eight times |

**Screens.** `AuctionPanel` (polls every 15 s while open), `BuyBox`, `Orders` (role in the URL, `?role=seller`
with the payouts card), `OrderDetail` (polls every 5 s while the order moves, since payment and carrier facts
arrive by webhook; seller accept / decline on PROPOSED, cancel before payment by either party, shipment form on
PAID, confirm receipt on SHIPPED or DELIVERED, dispute while paid and not disputed; payment, shipment and timeline
cards), `PayoutsCard`. The fee line shows once the deal is agreed (the row carries no fee before).

**Flags and mocks.** `trade` defaults on (both phase-2 flags do now). The trade fixtures moved to
`app/mocks/tradeData.ts` in the rows' shapes with the module's rules (409 `own-announce`, `not-proposed`,
`already-paid`, `seller-not-payable`, `bid-below-minimum`, `seller-cannot-bid`, `auction-not-open`, `not-paid`;
403 `not-seller`, `not-buyer`, `not-party`; 404 for a payment or shipment that does not exist yet; the fee computed
at accept). The browser mock's carrier dispatches 1.5 s after booking; the tests switch that off.

**Tests.** Page specs for `AuctionPanel` (row, minimum, refused and accepted bid with retraction, owner, not open
yet, closed and won, visitor), `BuyBox`, `Orders` (both roles, payouts onboarding, empty), `OrderDetail` (buyer
proposed and cancel, seller refused then accepted, carrier booking, pay hint and dispute form, receipt
confirmation to settlement, dispute, settled read-only, quiet retry of a just-created order) and the timeline
helper; the render helper can sign nobody in. The suite is 70 tests in 15 files (50 in 10 after §15).
`npm run typecheck` and `npm run i18n:check` are clean (trade namespace rewritten in en, da, sv).

### 16a. Checklist, executed 2026-10-11

Setup: live MySQL, `docker/cqrs` Kafka 9094, the customer edge jar on **8092** (8090 and 8091 were taken by the
achatglasses stack of another session that afternoon; the first attempt registered two members in that stack's
database through its edge, which were removed there), announce-management and the order service from jars built
with the framework in the same reactor (`mvn -pl db-reactive,cqrs-reactive,order,announce-management -P webapp
-Dskip.npm=true -Dskip.installnodenpm=true -Dmaven.test.skip=true -DskipTests package`), because the shared
`~/.m2` had received a `cqrs-reactive` without `security.Callers` from another worktree at 15:52 and both services
started from it hung on their first member request (`NoClassDefFoundError` inside the handler; the edge then
never answers). Service tokens in `enforce`; every member call through the customer edge; the provider and carrier
webhooks posted by the driver, signed, through the edge's public webhook routes. Deviations as in §15a: the
development EventSourcingDB on port 3000 still hangs on reads, so both backends ran against a throwaway store on
port 3001 with the nine read-side checkpoint rows of announce-management and the order module deleted before and
restored after (the order module's `AuctionClosingJob` logs an error every minute for the auction row of
27 September whose events are not in that store); announce-management with the search indexer off. The members,
announces, orders, auction, bids, payment, shipment, seller account and gate rows the runs wrote were deleted
afterwards, as was the order the module created from the chat round's accepted offer when it caught up on
`messaging.v1`, and the snapshot rows of today's deleted announces.

| Step | Result |
|---|---|
| Seller sets up payouts on `/orders?role=seller` | "Payouts enabled · FAKE · VERIFIED · Account acct_fake_46" from the aggregate's answer; the row answers 200 a moment later; the order and auction gate rows followed within 18 ms this time (1 s and about 90 s in two earlier runs) |
| Seller posts and publishes a fixed-price and an AUCTION announce | 201 / 200 ×2; the auction row is OPEN 1.3 s after publishing (start price 100, increment 10) |
| Buyer clicks Buy | `POST /api/orders {announceId}` 201, lands on the PROPOSED order at the first attempt: "Waiting for the seller to accept", Cancel, no payment, no shipment |
| Seller's orders list and detail | row "Trade run fixed · Fixed price · member #47 · 1.250 kr. · Proposed"; Accept → "Awaiting payment", payment card "awaiting payment · 1.250 kr. · FAKE · Reference pi_fake_1" |
| Buyer's screen | picks the change up by polling in 5.8 s; "Waiting for your payment through FAKE." |
| Provider webhook CONFIRMED (signed, through the edge) | 204; the buyer sees Paid in 9.9 s, the payment card "confirmed", the dispute form appears |
| Seller books the carrier | form MyPack Collect / M / Vamdrup 6580 → København 2100; shipment card "FAKE · MyPack Collect FAKE00000001 · Booked" with the label link; the row REQUESTED |
| Carrier webhooks DISPATCHED then DELIVERED | 204 ×2; the buyer sees Shipped in 8.9 s and Delivered in 9.9 s; no label link for the buyer |
| Buyer confirms receipt | "Releasing payout"; the payment row RELEASING with `payoutRef tr_fake_2`; after the provider's PAYOUT_SENT webhook, Settled in 8.4 s; timeline Agreed, Paid, Shipped, Delivered, Receipt confirmed, Payout released, Settled; payment card "paid out"; no button left |
| Auction, bid below the minimum (REST through the edge) | 409 `bid-below-minimum`, "The bid must be at least 10000 minor units (current price 10000)" |
| Auction panel, buyer | "100 kr. · 0 bids · ends in 6d 23h · Minimum 100 kr. (increment 10 kr.)"; bid 100 → "Your bid: 100 kr. (leading)"; bid 110 → "110 kr. · 2 bids · Minimum 120 kr." with "Retract my bid"; the row holds both bids (110 ACTIVE, 100 OUTBID) |
| Auction panel, owner | "This is your auction.", no bid input |
| Seller buys their own announce (REST) | 409 (`announce-not-available` from the snapshot rule, ahead of `own-announce`) |
| Buyer's orders list | one row, Settled |
| Console | the expected 401 of the silent refresh before login, and the 404s of the payment and shipment reads before they exist and of the quiet row retries |

Observations: the trade screens poll, so a change made by the other party or by a webhook shows within the poll
interval (5 s on the detail, 15 s on the auction panel); the live push the chat has would need the order module to
expose one. `GET /api/auctions/{id}` needs a member token at the edge, so visitors do not see the auction's state
on the announce page; opening that read in `PublicPaths` is a one-line edge change for a later round.

Left open: a real payment provider and its checkout, carrier booking beyond the fake, proxy bidding, auction
closing from the SPA (the end time is days away), refund and dispute resolution screens on the customer side.

**Re-run on the development store (2026-10-11, evening).** The same drive ran with announce-management, the order
module and the customer edge on the real store, attached one at a time after the store reported healthy. The order
module's two `payment-*` groups read the whole log from their old checkpoints (6617 and 6277 of 13 599) and the
store wedged again a minute into that replay, the way §15a describes; one more `docker restart announce_esdb`
let the running processors resume and reach the head within seconds, and the store stayed readable from then on,
through the run and after it. Every step of the table above passed again. The buyer's screen followed the other
side's changes by polling in 2.8 to 4.8 s (the detail polls every 5 s since the first run); the seller's fee line
appeared with the accept ("you receive 1.145 kr. (fee 105 kr.)"), none before it, as the module writes the fee when
the deal is agreed. The members, the announces, the order, the auction with its two bids and the seller account
stay in the database, since their events are in the real store; the auction announce was withdrawn through the
edge afterwards (the auction follows as CANCELLED), the fixed-price one ended SOLD with the settled order. A first
attempt had failed on the driver's side only (it still expected the fee line on the proposed order); its member
pair, two announces and proposed order were cancelled and withdrawn through the edge as well.

## 17. Profile editing at the customer edge (2026-10-11)

The last open item of the §9 follow-ups. The edge owns member identity (`/auth/login|register|refresh|logout|me`
over `announce_user`), and until now `GET /auth/me` was the only read of a member's own row and nothing wrote it;
the SPA's profile page printed the row and said editing would come later. This round adds the two routes and the
screen. The edge is the only module touched.

**Routes (member token).**

| Route | Body | Answer |
|---|---|---|
| `PUT /auth/me` | `ProfileUpdateRequest {nickname ≤63, mobile ≤20 digits/+/space, avatar ≤255 (a URL), gender 0..2, birthday (past or today)}`; blank mobile and null birthday clear them, a blank nickname falls back to the username | `UserResponse`, now with `gender` and `birthday`; 400 with `errors` on invalid values, 409 when another member holds the mobile, 401 without a token |
| `POST /auth/password` | `PasswordChangeRequest {currentPassword, newPassword ≥8}` | `TokenResponse` with a fresh access token and a fresh refresh cookie; 401 `current password does not match` (BCrypt off the event loop as at login); every other refresh token of the member is revoked first, so other devices must log in again while this one carries on |

The username stays the login and the unique key (announces, orders and conversations refer to the member by id);
changing it is out of scope. `UserAccounts` gained `updateProfile` (uniqueness check on the mobile against the other
rows, then a full-row update so a cleared birthday is written as null) and `changePassword`; `RefreshTokenStore`
gained `revokeAllForUser`; `RefreshTokenService.replaceAll` revokes and issues. `Account` carries `gender` and
`birthday` (the old seven-argument shape remains for the token issuer and the tests).

**Screen (`app/modules/auth/Profile.tsx`).** Two forms. Profile: picture (uploaded through the edge's storage route
like the announce gallery, previewed, removable), username read-only with the member id, display name, mobile,
gender, birthday; save updates the signed-in user in the store, so the header shows the new name and the avatar at
once. Password: current, new, repeated; the client refuses a short or mismatching pair before the call; success
stores the new access token, replaces the user in the store and clears the fields. The payouts card of §16 sits
below. Strings in en, da, sv (`auth:profile.*`).

**Tests.** `EdgeRoutesTest.memberEditsProfileAndChangesPassword` over the in-memory stores: the update and its
echo on `GET /auth/me`, 401 without a token, 400 on gender 7 and a future birthday, 409 on another member's mobile,
clearing mobile and birthday, 401 on a wrong current password, 400 on a short new one, and a change that keeps the
caller's new cookie, kills both earlier cookies, refuses the old password and accepts the new one.
`AuthPersistenceTest` gained the update (with the 409 and the clearing) and the password change against the live
MySQL, and the revocation of every token of a member. The edge suite is 24 tests (20 before). SPA:
`Profile.spec.tsx` (4) over msw handlers declared in the spec, the storage client stubbed because multipart through
jsdom's `XMLHttpRequest` does not reach msw; the suite is 74 tests in 16 files. Typecheck and i18n clean.

### 17a. Checklist, executed 2026-10-11

Setup: the customer edge jar on 8092 and the live MySQL only (no backend needed; the throwaway event store was not
involved). A member registered through the edge, logged in in a headless browser and once more over REST as a
second device; a second member registered with a mobile. Both members, their tokens, the storage record and the
uploaded file were deleted afterwards.

| Step | Result |
|---|---|
| `/me` after login | username shown read-only with "the username is your login", display name "Before", header "Before" |
| Save with the other member's mobile | alert "mobile already registered" (409 problem detail), nothing saved |
| Picture, display name, mobile, gender, birthday, Save | upload answered `/api/storage/fetch/<key>.png` and the preview showed it; "Profile saved."; the header reads "After Name" with the avatar image; `GET /auth/me` over REST answers the five fields; the avatar URL serves `image/png` |
| Wrong current password | alert "current password does not match" (401) |
| Password change | "Password changed. Your other devices were signed out."; the second device's refresh cookie answers 401; login with the old password 401, with the new one 200; the browser's own session survives a full reload and shows "After Name" |
| Console | the expected 401 of the silent refresh before login, the 409 and the 401 the two refused calls produced |

Left open: username change, e-mail with verification, password reset by mail, account deletion.

