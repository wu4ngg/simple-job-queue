import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || "http://api:8080"
const RECEIVER_URL = __ENV.RECEIVER_URL || 'http://test-receiver:8080/test-receiver'
const EVENTS_COUNT = Number(__ENV.EVENTS_COUNT || 600)
const VUS = Number(__ENV.VUS || 10)

export const options = {
    scenarios: {
        ingest: {
            executor: 'shared-iterations',
            vus: VUS,
            iterations: EVENTS_COUNT,
        },
    },
    thresholds: {
        http_req_failed: ['rate==0'],
        checks: ['rate==1']
    }
}

export function setup() {
    const res = http.post(`${BASE_URL}/endpoints`, JSON.stringify({ url: RECEIVER_URL }), { headers: { 'Content-Type': 'application/json' } })
    if (res.status !== 201) {
        throw new Error("Failed to create endpoint")
    }
    const endpointId = res.json('id')
    console.log(`endpointId: ${endpointId}`)
    return {endpointId}
}

export default function (data) {
    const res = http.post(`${BASE_URL}/endpoints/${data.endpointId}/events`, JSON.stringify({ vu: __VU, iter: __ITER }), { headers: { 'Content-Type': 'application/json' } })
    check(res, { 'status is 202': (r) => r.status === 202 })
}