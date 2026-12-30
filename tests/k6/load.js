import http from 'k6/http';
import { check, sleep } from 'k6';

// Drives load through Kong (not directly at services) to exercise BFF,
// Catalog, Search, Circulation borrow and return, and to trigger the HPA
// targets for bff and catalog. Rate defaults stay under Kong's per-route
// 10/s (service routes) and 20/s (BFF route) per-IP limits.
//
// Tunables (environment variables):
//   K6_BASE_URL     default http://localhost:8000
//   K6_HOLD         load duration, default 2m
//   K6_BFF_RATE     authenticated /api/bff/home requests/sec, default 10
//   K6_CATALOG_RATE catalog list+detail iterations/sec, default 4 (8 req/s)
//   K6_SEARCH_RATE  search requests/sec, default 8
//   K6_CREATE_RATE  catalog book creations per 10s, default 1 (invalidates cache)

const BASE = __ENV.K6_BASE_URL || 'http://localhost:8000';
const HOLD = __ENV.K6_HOLD || '2m';
const BFF_RATE = Number(__ENV.K6_BFF_RATE || 10);
const CATALOG_RATE = Number(__ENV.K6_CATALOG_RATE || 4);
const SEARCH_RATE = Number(__ENV.K6_SEARCH_RATE || 8);
const CREATE_RATE = Number(__ENV.K6_CREATE_RATE || 1);

export const options = {
  scenarios: {
    bff_home: {
      executor: 'constant-arrival-rate',
      exec: 'bffHome',
      rate: BFF_RATE,
      timeUnit: '1s',
      duration: HOLD,
      preAllocatedVUs: 20,
      maxVUs: 40,
    },
    catalog_read: {
      executor: 'constant-arrival-rate',
      exec: 'catalogRead',
      rate: CATALOG_RATE,
      timeUnit: '1s',
      duration: HOLD,
      preAllocatedVUs: 10,
      maxVUs: 20,
      startTime: '0s',
    },
    search_read: {
      executor: 'constant-arrival-rate',
      exec: 'searchRead',
      rate: SEARCH_RATE,
      timeUnit: '1s',
      duration: HOLD,
      preAllocatedVUs: 10,
      maxVUs: 20,
    },
    borrow_return: {
      executor: 'constant-vus',
      exec: 'borrowReturn',
      vus: 1,
      duration: HOLD,
    },
    catalog_create: {
      executor: 'constant-arrival-rate',
      exec: 'createBook',
      rate: CREATE_RATE,
      timeUnit: '10s',
      duration: HOLD,
      preAllocatedVUs: 1,
      maxVUs: 2,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.05'],
    http_req_duration: ['p(95)<5000'],
  },
};

function tokenRequest(username, password) {
  const body = [
    'grant_type=password',
    'client_id=library-spa',
    `username=${encodeURIComponent(username)}`,
    `password=${encodeURIComponent(password)}`,
  ].join('&');
  const response = http.post(`${BASE}/auth/realms/library/protocol/openid-connect/token`, body, {
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    tags: { name: 'token' },
  });
  if (response.status !== 200) {
    throw new Error(`token request for ${username} failed: HTTP ${response.status} ${response.body}`);
  }
  return response.json('access_token');
}

function isbnFor(seed) {
  const digits = String(seed).replace(/\D/g, '').padStart(10, '0').slice(-10);
  return `978${digits}`;
}

function createBookRequest(token, title) {
  const payload = JSON.stringify({
    title,
    author: 'k6 Load Generator',
    isbn: isbnFor(Date.now()),
    subject: 'Load Testing',
    description: 'Created by tests/k6/load.js to drive HPA load',
  });
  return http.post(`${BASE}/api/catalog/books`, payload, {
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
    },
  });
}

export function setup() {
  const memberToken = tokenRequest(
    __ENV.K6_MEMBER_USER || 'member1',
    __ENV.K6_MEMBER_PASSWORD || 'member-demo-pass',
  );
  const librarianToken = tokenRequest(
    __ENV.K6_LIBRARIAN_USER || 'librarian1',
    __ENV.K6_LIBRARIAN_PASSWORD || 'librarian-demo-pass',
  );
  const created = createBookRequest(librarianToken, `k6 Load Book ${Date.now()}`);
  if (created.status !== 201) {
    throw new Error(`load book creation failed: HTTP ${created.status} ${created.body}`);
  }
  return {
    memberToken,
    librarianToken,
    bookId: created.json('id'),
  };
}

export function bffHome(data) {
  const response = http.get(`${BASE}/api/bff/home`, {
    headers: { Authorization: `Bearer ${data.memberToken}` },
    tags: { name: 'bff_home' },
  });
  check(response, { 'bff home 200': (r) => r.status === 200 });
}

export function catalogRead(data) {
  const list = http.get(`${BASE}/api/catalog/books`, { tags: { name: 'catalog_list' } });
  check(list, { 'catalog list 200': (r) => r.status === 200 });
  const detail = http.get(`${BASE}/api/catalog/books/${data.bookId}`, {
    tags: { name: 'catalog_detail' },
  });
  check(detail, { 'catalog detail 200': (r) => r.status === 200 });
}

export function searchRead() {
  const queries = ['clean', 'library', 'design', 'patterns', 'testing'];
  const query = queries[Math.floor(Math.random() * queries.length)];
  const response = http.get(`${BASE}/api/search/books?q=${query}&limit=20`, {
    tags: { name: 'search_read' },
  });
  check(response, { 'search 200': (r) => r.status === 200 });
}

export function borrowReturn(data) {
  const idempotencyKey = `k6-${__VU}-${__ITER}-${Date.now()}`;
  const borrow = http.post(
    `${BASE}/api/circulation/loans`,
    JSON.stringify({ bookId: data.bookId }),
    {
      headers: {
        Authorization: `Bearer ${data.memberToken}`,
        'Content-Type': 'application/json',
        'Idempotency-Key': idempotencyKey,
      },
      tags: { name: 'borrow' },
    },
  );
  check(borrow, { 'borrow 201': (r) => r.status === 201 });
  if (borrow.status === 201) {
    const loanId = borrow.json('id');
    const returned = http.post(`${BASE}/api/circulation/loans/${loanId}/return`, null, {
      headers: { Authorization: `Bearer ${data.memberToken}` },
      tags: { name: 'return' },
    });
    check(returned, { 'return 200': (r) => r.status === 200 });
  }
  sleep(1.5);
}

export function createBook(data) {
  const response = createBookRequest(data.librarianToken, `k6 Cache Bust ${Date.now()}-${__ITER}`);
  check(response, { 'create book 201': (r) => r.status === 201 });
}

export default function () {}
