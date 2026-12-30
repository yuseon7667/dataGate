#!/usr/bin/env bash
# EC2에서 CSV 적재(FR-04)와 다운로드 파일 생성(NFR-04) 시간을 다시 잰다.
#
# 운영 DB를 건드리지 않도록 별도 프로젝트(dgperf)로 임시 DB·앱을 띄워 재고, 끝나면 볼륨까지 지운다.
# 메모리가 2GB라 재는 동안 운영 컨테이너를 멈추고, 끝나거나 중간에 실패해도 다시 켠다.
#
# 사용 (서버의 ~/datagate): bash ec2-perf.sh
#   COMPOSE=파일   운영 compose 파일 (기본 docker-compose.yml)
#   KEEP_MAIN=1    운영 컨테이너를 멈추지 않는다 (로컬 확인용)
#   BATCHES, REPEAT 배치 크기 목록과 반복 횟수 (기본 "500 1000 5000", 3)
set -euo pipefail

COMPOSE=${COMPOSE:-docker-compose.yml}
KEEP_MAIN=${KEEP_MAIN:-0}
BATCHES=${BATCHES:-"500 1000 5000"}
REPEAT=${REPEAT:-3}
URL=http://127.0.0.1:18080
WORK=$(mktemp -d)
MAIN_STOPPED=0

perf() { docker compose -p dgperf --env-file "$WORK/perf.env" -f "$COMPOSE" -f "$WORK/override.yml" "$@"; }

cleanup() {
    local code=$?
    trap - EXIT
    echo "== 정리: 임시 DB·앱 삭제"
    perf down -v >/dev/null 2>&1 || echo "임시 환경을 지우지 못했습니다: docker compose -p dgperf ls 로 확인하세요"
    rm -rf "$WORK"
    if [ "$MAIN_STOPPED" = 1 ]; then
        echo "== 운영 컨테이너 다시 켜기"
        docker compose -f "$COMPOSE" up -d --wait >/dev/null 2>&1 && echo "운영 앱 정상" || echo "운영 앱을 켜지 못했습니다: docker compose up -d --wait 를 실행하세요"
    fi
    exit $code
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

die() { echo "실패: $*" >&2; exit 1; }
field() { grep -oE "\"$1\":(\"[^\"]*\"|[0-9]+)" | head -1 | sed -E 's/^"[^"]*"://; s/"//g'; }
api() { curl -sS --fail-with-body --max-time 300 "$@" || die "API 호출 실패"; }
json() { local method=$1 path=$2 body=$3; shift 3; api -X "$method" "$URL$path" -H 'Content-Type: application/json' -d "$body" "$@"; }
random_hex() { od -An -N24 -tx1 /dev/urandom | tr -d ' \n'; }

# 기존 측정(DatasetUploadPerfSupport)과 같은 형태의 8컬럼 CSV
make_csv() {
    TZ=UTC awk -v n="$1" 'BEGIN {
        print "대여소명,station_code,rack_cnt,lat,lng,open_date,in_use,memo"
        for (i = 1; i <= n; i++)
            printf "대여소 %d,ST-%06d,%d,%.4f,%.4f,%s,%s,\"비고 %d, 메모\"\n", i, i, i % 40, 37.4 + (i % 1000) / 10000, 126.9 + (i % 1000) / 10000, strftime("%Y-%m-%d", 1577836800 + (i % 2000) * 86400), (i % 3 ? "true" : "false"), i
    }' > "$WORK/$2"
}

signup() { # 코드 → 토큰
    local pw; pw=$(random_hex)
    json POST /api/auth/signup "{\"tenantName\":\"perf\",\"tenantCode\":\"$1\",\"email\":\"o@$1.example.com\",\"password\":\"$pw\"}" >/dev/null
    json POST /api/auth/login "{\"tenantCode\":\"$1\",\"email\":\"o@$1.example.com\",\"password\":\"$pw\"}" | field accessToken
}

new_dataset() { json POST /api/datasets "{\"name\":\"$1\"}" -H "Authorization: Bearer $OWNER" | field datasetId; }

upload() { # 데이터셋 파일 → 앱 로그의 scanMs loadMs totalMs
    (cd "$WORK" && api -X POST "$URL/api/datasets/$1/upload" -H "Authorization: Bearer $OWNER" -F "file=@$2;type=text/csv") >/dev/null
    perf logs --no-log-prefix app | grep "dataset upload: datasetId=$1," | tail -1 | sed -E 's/.*batchSize=([0-9]+), scanMs=([0-9]+), loadMs=([0-9]+), totalMs=([0-9]+).*/\1 \2 \3 \4/'
}

start_app() { UPLOAD_BATCH=$1 perf up -d --wait >"$WORK/up.log" 2>&1 || { tail -20 "$WORK/up.log"; die "임시 앱이 뜨지 않았습니다"; }; }

docker compose version >/dev/null || die "docker compose가 필요합니다"
[ -f "$COMPOSE" ] || die "$COMPOSE 파일이 없습니다. ~/datagate 에서 실행하세요"

cat > "$WORK/perf.env" <<EOF
DB_USERNAME=datagate
DB_PASSWORD=$(random_hex)
DB_ROOT_PASSWORD=$(random_hex)
JWT_SECRET=$(random_hex)$(random_hex)
EOF
# 자동 배포 뒤에는 운영 이미지가 .env의 APP_IMAGE에 있다. 같은 이미지로 잰다
[ ! -f .env ] || grep "^APP_IMAGE=" .env >> "$WORK/perf.env" || true
cat > "$WORK/override.yml" <<'EOF'
services:
  mysql: { restart: "no" }
  redis: { restart: "no" }
  app:
    restart: "no"
    ports: !override ["127.0.0.1:18080:8080"]
    environment:
      DATAGATE_UPLOAD_BATCHSIZE: ${UPLOAD_BATCH:-5000}
EOF

echo "== 준비: 가짜 CSV 만들기"
make_csv 100000 100k.csv
make_csv 500000 500k.csv
ls -l "$WORK"/*.csv | awk '{printf "   %s %.1f MB\n", $NF, $5 / 1048576}' | sed -E 's#[^ ]*/##'

if [ "$KEEP_MAIN" != 1 ]; then
    echo "== 운영 컨테이너 멈추기 (끝나면 다시 켭니다)"
    MAIN_STOPPED=1
    docker compose -f "$COMPOSE" stop >/dev/null 2>&1
fi

echo
echo "== 1. CSV 10만 행 적재 (배치 크기마다 앱을 새로 띄우고, 예열 뒤 ${REPEAT}번)"
echo "| 배치 크기 | 회차 | 1차 읽기 ms | 적재 ms | 전체 ms |"
echo "| --- | --- | --- | --- | --- |"
OWNER=""
for batch in $BATCHES; do
    start_app "$batch"
    [ -n "$OWNER" ] || { OWNER=$(signup perf-owner); [ -n "$OWNER" ] || die "로그인 토큰이 없습니다"; }
    upload "$(new_dataset "warm-$batch")" 100k.csv >/dev/null
    for r in $(seq $REPEAT); do
        read -r used scan load total <<<"$(upload "$(new_dataset "b$batch-r$r")" 100k.csv)"
        [ "$used" = "$batch" ] || die "배치 크기가 적용되지 않았습니다 (기대 $batch, 실제 ${used:-없음})"
        echo "| $batch | $r | $scan | $load | $total |"
    done
done

echo
echo "== 2. 50만 행 다운로드 파일 생성 (현재 설정, 첫 회는 예열 전)"
big=$(new_dataset big)
read -r _ scan load total <<<"$(upload "$big" 500k.csv)"
echo "50만 행 업로드: 1차 읽기 ${scan} ms, 적재 ${load} ms, 전체 ${total} ms"
api -X POST "$URL/api/datasets/$big/publish" -H "Authorization: Bearer $OWNER" >/dev/null
USER_TOKEN=$(signup perf-user)
app_id=$(json POST "/api/catalog/datasets/$big/applications" '{"reason":"perf"}' -H "Authorization: Bearer $USER_TOKEN" | field applicationId)
api -X POST "$URL/api/applications/$app_id/approve" -H "Authorization: Bearer $OWNER" >/dev/null
KEY=$(api -X POST "$URL/api/applications/$app_id/api-key" -H "Authorization: Bearer $USER_TOKEN" | field apiKey)

echo "| 형식 | 회차 | 생성 초 | 파일 MB |"
echo "| --- | --- | --- | --- |"
for r in 1 2; do
    for format in CSV ZIP; do
        job=$(json POST "/open-api/v1/datasets/$big/exports" "{\"format\":\"$format\"}" -H "X-API-Key: $KEY" -H "Idempotency-Key: perf-$format-$r" | field jobId)
        status=PENDING
        for _ in $(seq 300); do
            res=$(api "$URL/open-api/v1/exports/$job" -H "X-API-Key: $KEY")
            status=$(field status <<<"$res")
            case $status in COMPLETED | FAILED) break ;; esac
            sleep 1
        done
        [ "$status" = COMPLETED ] || die "다운로드 작업이 끝나지 않았습니다 ($status)"
        size=$(api "$URL/open-api/v1/exports/$job/file" -H "X-API-Key: $KEY" | wc -c)
        ms=$(perf logs --no-log-prefix app | grep "export 완료: jobId=$job," | tail -1 | sed -E 's/.*elapsedMs=([0-9]+).*/\1/')
        [ -n "$ms" ] || die "로그에서 다운로드 생성 시간을 찾지 못했습니다"
        awk -v ms="$ms" -v s="$size" -v f="$format" -v r="$r" 'BEGIN { printf "| %s | %d | %.1f | %.1f |\n", f, r, ms / 1000, s / 1048576 }'
    done
done

echo
echo "== 3. 측정 직후 메모리"
docker stats --no-stream --format '{{.Name}} {{.MemUsage}}' $(perf ps -q)
command -v free >/dev/null && free -m
echo
echo "측정 완료"
