// Open API 행 조회 부하 측정 (NFR-03). 가상 사용자 50명이 5분 동안 쉬지 않고 호출한다.
//
// 먼저 서버에서 scripts/ec2-k6-env.sh 로 임시 앱을 띄운다. 운영 앱에는 실행되지 않는다(아래 setup의 첫 확인).
// 실행 (내 PC, 저장소 폴더):
//   docker run --rm -v "${PWD}/scripts/k6:/scripts:ro" grafana/k6:2.4.0 run -e BASE_URL=http://<공인IP> /scripts/open-api.js
//
// 환경변수: VUS(50), DURATION(300초), WARMUP(60초), FILTER_VUS(5), FILTER_DURATION(60초), ROWS(100000), TARGET_P95_MS(500)
import http from 'k6/http';
import { check, fail } from 'k6';
import { randomBytes } from 'k6/crypto';
import encoding from 'k6/encoding';

const BASE_URL = (__ENV.BASE_URL || '').replace(/\/$/, '');
const VUS = Number(__ENV.VUS || 50);
const DURATION = Number(__ENV.DURATION || 300);
const WARMUP = Number(__ENV.WARMUP || 60);
const FILTER_VUS = Number(__ENV.FILTER_VUS || 5);
const FILTER_DURATION = Number(__ENV.FILTER_DURATION || 60);
const ROWS = Number(__ENV.ROWS || 100000);
const PAGE_SIZE = 100;
const TARGET_P95_MS = Number(__ENV.TARGET_P95_MS || 500);
const GAP = 5; // 앞 시나리오의 마지막 요청이 다음 결과에 섞이지 않게 띄우는 시간(초)

const scenario = (vus, duration, startTime, exec) => ({
    executor: 'constant-vus', vus, duration: `${duration}s`, startTime: `${startTime}s`, gracefulStop: `${GAP}s`, exec,
});

export const options = {
    setupTimeout: '5m',
    summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
    scenarios: {
        warmup: scenario(VUS, WARMUP, 0, 'pages'),
        main: scenario(VUS, DURATION, WARMUP + GAP, 'pages'),
        filter: scenario(FILTER_VUS, FILTER_DURATION, WARMUP + DURATION + 2 * GAP, 'rareFilter'),
    },
    // 목표(NFR-03): 본 측정 p95 500ms 이하, 실패 0건. 넘으면 k6가 실패로 끝난다.
    // 나머지는 목표가 아니다. 태그별 수치는 threshold가 있어야 요약에 나오므로 항상 통과하는 값을 둔다
    thresholds: {
        'http_req_duration{scenario:main}': [`p(95)<=${TARGET_P95_MS}`],
        'http_req_duration{scenario:main,page:first}': ['p(95)>=0'],
        'http_req_duration{scenario:main,page:next}': ['p(95)>=0'],
        'http_req_duration{scenario:filter}': ['p(95)>=0'],
        'http_req_duration{page:ping}': ['p(95)>=0'],
        'http_reqs{scenario:main}': ['count>=0'],
        'http_reqs{scenario:filter}': ['count>=0'],
        'checks{scenario:main}': ['rate==1'],
        'checks{scenario:filter}': ['rate==1'],
    },
};

// 본문에는 토큰이나 키가 있을 수 있어 상태 코드만 보여 준다
function must(res, status, what) {
    if (res.status !== status) fail(`${what} 실패 (HTTP ${res.status})`);
    return res;
}

function call(method, path, body, token) {
    const headers = { 'Content-Type': 'application/json' };
    if (token) headers.Authorization = `Bearer ${token}`;
    return http.request(method, `${BASE_URL}${path}`, body ? JSON.stringify(body) : null, { headers });
}

function newTenant(code) {
    const email = `owner@${code}.example.com`;
    const password = encoding.b64encode(randomBytes(24));
    must(call('POST', '/api/auth/signup', { tenantName: code, tenantCode: code, email, password }), 201, '회원가입');
    return must(call('POST', '/api/auth/login', { tenantCode: code, email, password }), 200, '로그인').json('accessToken');
}

// 기존 측정(scripts/ec2-perf.sh)과 같은 형태의 8컬럼 CSV
function makeCsv(rows) {
    const lines = ['대여소명,station_code,rack_cnt,lat,lng,open_date,in_use,memo'];
    for (let i = 1; i <= rows; i++) {
        const offset = (i % 1000) / 10000;
        const openDate = new Date(1577836800000 + (i % 2000) * 86400000).toISOString().slice(0, 10);
        lines.push(`대여소 ${i},ST-${String(i).padStart(6, '0')},${i % 40},${(37.4 + offset).toFixed(4)},${(126.9 + offset).toFixed(4)},${openDate},${i % 3 ? 'true' : 'false'},"비고 ${i}, 메모"`);
    }
    return lines.join('\n') + '\n';
}

// 가짜 테넌트 2개를 만들어 업로드 → 공개 → 신청 → 승인 → 키 발급까지 한다
export function setup() {
    if (!BASE_URL) fail('BASE_URL이 필요합니다');
    const ready = must(http.get(`${BASE_URL}/actuator/health/readiness`), 200, '접속 확인');
    if (ready.headers.Server !== 'datagate-perf') {
        fail('측정용 임시 앱이 아닙니다. 서버에서 ec2-k6-env.sh를 먼저 실행하세요');
    }

    const run = Date.now();
    const owner = newTenant(`k6-p-${run}`);
    const user = newTenant(`k6-c-${run}`);

    const id = must(call('POST', '/api/datasets', { name: 'k6' }, owner), 201, '데이터셋 생성').json('datasetId');
    const upload = http.post(`${BASE_URL}/api/datasets/${id}/upload`,
        { file: http.file(makeCsv(ROWS), 'k6.csv', 'text/csv') },
        { headers: { Authorization: `Bearer ${owner}` }, timeout: '240s' });
    if (must(upload, 200, 'CSV 업로드').json('rowCount') !== ROWS) fail('업로드한 행 수가 다릅니다');
    must(call('POST', `/api/datasets/${id}/publish`, null, owner), 200, '공개');

    const application = must(call('POST', `/api/catalog/datasets/${id}/applications`, { reason: 'k6' }, user), 201, '활용 신청').json('applicationId');
    must(call('POST', `/api/applications/${application}/approve`, null, owner), 200, '승인');
    const key = must(call('POST', `/api/applications/${application}/api-key`, null, user), 201, '키 발급').json('apiKey');

    const meta = must(http.get(`${BASE_URL}/open-api/v1/datasets/${id}`, { headers: { 'X-API-Key': key } }), 200, '메타데이터 조회');
    if (Number(meta.headers['X-Ratelimit-Limit']) < 100000000) fail('호출 한도가 늘어나 있지 않습니다');
    // 코드 컬럼의 표준 컬럼명은 앱이 정하므로 응답에서 찾는다
    const column = meta.json('columns').map((c) => c.stdName).find((name) => name.startsWith('station'));
    if (!column) fail('필터에 쓸 컬럼을 찾지 못했습니다');

    // 인터넷 왕복 시간을 가늠하는 기준값. DB를 쓰지 않는 요청이다
    for (let i = 0; i < 20; i++) http.get(`${BASE_URL}/actuator/health/readiness`, { tags: { page: 'ping' } });
    return { rowsUrl: `${BASE_URL}/open-api/v1/datasets/${id}/rows`, key, column };
}

function getRows(data, query, page) {
    return http.get(`${data.rowsUrl}?${query}`, { headers: { 'X-API-Key': data.key }, tags: { page, name: `rows ${page}` } });
}

// 첫 페이지를 받고 커서로 다음 페이지를 하나 더 받는다
export function pages(data) {
    const first = getRows(data, `size=${PAGE_SIZE}`, 'first');
    const ok = check(first, { '첫 페이지 100행': (r) => r.status === 200 && r.json('rows.#') === PAGE_SIZE });
    if (!ok) return;
    const next = getRows(data, `size=${PAGE_SIZE}&cursor=${encodeURIComponent(first.json('nextCursor'))}`, 'next');
    check(next, { '다음 페이지 100행': (r) => r.status === 200 && r.json('rows.#') === PAGE_SIZE });
}

// 마지막 행 하나만 맞는 필터. 인덱스가 없어 데이터셋 전체를 훑는 가장 나쁜 경우다
export function rareFilter(data) {
    const res = getRows(data, `filter.${data.column}=ST-${String(ROWS).padStart(6, '0')}`, 'filter');
    check(res, { '필터 1행': (r) => r.status === 200 && r.json('rows.#') === 1 });
}

export function handleSummary(data) {
    const values = (name) => (data.metrics[name] || { values: {} }).values;
    const ms = (v) => (v === undefined ? '-' : v.toFixed(1));
    const row = (label, tag, scenarioTag, seconds) => {
        const d = values(`http_req_duration{${tag}}`);
        const tps = scenarioTag ? ((values(`http_reqs{${scenarioTag}}`).count || 0) / seconds).toFixed(1) : '-';
        return `| ${label} | ${tps} | ${ms(d.med)} | ${ms(d['p(95)'])} | ${ms(d['p(99)'])} | ${ms(d.max)} |`;
    };
    const failed = (name) => {
        const v = values(`checks{scenario:${name}}`);
        return `${v.fails === undefined ? '-' : v.fails} / ${(v.passes || 0) + (v.fails || 0)}`;
    };
    const p95 = values('http_req_duration{scenario:main}')['p(95)'];
    const checks = values('checks{scenario:main}');
    // 준비 단계에서 멈추면 요청이 0건이다. 이때를 만족으로 보지 않는다
    const met = checks.passes > 0 && checks.fails === 0 && p95 <= TARGET_P95_MS;
    // data에는 setup이 돌려준 API 키도 들어 있으므로 통째로 출력하지 않는다
    return {
        stdout: [
            '',
            `조건: ${ROWS}행, size ${PAGE_SIZE}, 본 측정 VU ${VUS} × ${DURATION}초 (예열 ${WARMUP}초 제외), 필터 VU ${FILTER_VUS} × ${FILTER_DURATION}초`,
            '',
            '| 구분 | TPS | p50 ms | p95 ms | p99 ms | 최대 ms |',
            '| --- | --- | --- | --- | --- | --- |',
            row('행 조회 전체', 'scenario:main', 'scenario:main', DURATION),
            row('- 첫 페이지', 'scenario:main,page:first'),
            row('- 다음 페이지', 'scenario:main,page:next'),
            row('드문 값 필터', 'scenario:filter', 'scenario:filter', FILTER_DURATION),
            row('왕복 시간 기준', 'page:ping'),
            '',
            `실패한 확인: 본 측정 ${failed('main')}, 필터 ${failed('filter')}`,
            `목표 (본 측정 p95 ${TARGET_P95_MS}ms 이하, 실패 0): ${met ? '만족' : '미달'}`,
            '',
        ].join('\n'),
    };
}
