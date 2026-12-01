// k6 load test: dashboard reads plus proposals, against a running stack.
//
//   docker compose up -d
//   k6 run loadtest/propose-and-read.js                       (or: docker run --rm -i --network host grafana/k6 run - < loadtest/propose-and-read.js)
//   BASE=http://localhost:8080 VUS=50 k6 run loadtest/propose-and-read.js
//
// Each virtual user signs in once, then loops: list portfolios (v2, paged), read holdings and the
// first page of trades, and every tenth iteration queue a proposal. Proposals return 202 at once;
// the solve happens on the workers, so the API's latency should stay flat while the queue absorbs
// the burst. Watch Grafana (http://localhost:3001) while it runs: request rate, p95, outbox backlog.
import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE = __ENV.BASE || 'http://localhost:8080';

export const options = {
  stages: [
    { duration: '30s', target: Number(__ENV.VUS || 20) },
    { duration: '1m', target: Number(__ENV.VUS || 20) },
    { duration: '15s', target: 0 },
  ],
  thresholds: {
    http_req_failed: ['rate<0.01'],                   // under 1% errors
    'http_req_duration{kind:read}': ['p(95)<500'],    // reads p95 under 500 ms
    'http_req_duration{kind:propose}': ['p(95)<300'], // queuing a proposal is just two inserts
  },
};

export function setup() {
  const res = http.post(`${BASE}/api/v1/auth/login`,
    JSON.stringify({ email: 'demo@rebalancer.local', password: 'demo1234' }),
    { headers: { 'Content-Type': 'application/json' } });
  check(res, { 'signed in': (r) => r.status === 200 });
  return { token: res.json('token') };
}

export default function (data) {
  const auth = { headers: { Authorization: `Bearer ${data.token}`, 'Content-Type': 'application/json' } };
  const read = { ...auth, tags: { kind: 'read' } };

  const list = http.get(`${BASE}/api/v2/portfolios?size=20`, read);
  check(list, { 'portfolios 200': (r) => r.status === 200 });
  const items = list.json('items') || [];
  if (items.length === 0) return;
  const id = items[Math.floor(Math.random() * items.length)].id;

  check(http.get(`${BASE}/api/v1/portfolios/${id}/holdings`, read), { 'holdings 200': (r) => r.status === 200 });
  check(http.get(`${BASE}/api/v2/portfolios/${id}/trades?limit=50`, read), { 'trades 200': (r) => r.status === 200 });

  if (__ITER % 10 === 0) {
    const res = http.post(`${BASE}/api/v1/portfolios/${id}/optimizations`, JSON.stringify({ lambdaTax: 0.05 }),
      { ...auth, tags: { kind: 'propose' } });
    check(res, { 'proposal accepted': (r) => r.status === 202 });
  }
  sleep(1);
}
