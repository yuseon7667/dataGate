#!/usr/bin/env bash
# k6 부하 측정(NFR-03)용 임시 앱을 EC2에 띄운다. 부하는 내 PC에서 scripts/k6/open-api.js 로 준다.
#
# 운영 DB를 건드리지 않도록 별도 프로젝트(dgk6)를 쓰고, 끝나면 볼륨까지 지운다.
# 80 포트와 메모리를 쓰려고 운영 컨테이너를 멈추고, 끝나거나 중간에 실패해도 다시 켠다.
#
# 사용 (서버의 ~/datagate): bash ec2-k6-env.sh   → "준비됐습니다"가 나오면 PC에서 k6 실행 → 끝나면 Enter
#   COMPOSE=파일     운영 compose 파일 (기본 docker-compose.yml)
#   PORT=80          임시 앱을 열 주소
#   KEEP_MAIN=1      운영 컨테이너를 멈추지 않는다 (로컬 확인용. PORT도 바꾼다)
#   MAX_MINUTES=40   Enter를 누르지 않아도 이 시간이 지나면 정리한다
set -euo pipefail

COMPOSE=${COMPOSE:-docker-compose.yml}
PORT=${PORT:-80}
KEEP_MAIN=${KEEP_MAIN:-0}
MAX_MINUTES=${MAX_MINUTES:-40}
WORK=$(mktemp -d)
MAIN_STOPPED=0
STATS_PID=""

perf() { docker compose -p dgk6 --env-file "$WORK/perf.env" -f "$COMPOSE" -f "$WORK/override.yml" "$@"; }

cleanup() {
    local code=$?
    trap - EXIT
    [ -z "$STATS_PID" ] || kill "$STATS_PID" 2>/dev/null || true
    echo "== 정리: 임시 DB·앱 삭제"
    perf down -v >/dev/null 2>&1 || echo "임시 환경을 지우지 못했습니다: docker compose ls 로 확인하세요"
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
random_hex() { od -An -N24 -tx1 /dev/urandom | tr -d ' \n'; }

docker compose version >/dev/null || die "docker compose가 필요합니다"
[ -f "$COMPOSE" ] || die "$COMPOSE 파일이 없습니다. ~/datagate 에서 실행하세요"

# 재는 동안 자동 배포가 운영 앱을 켜지 않게 deploy.sh와 같은 잠금을 잡는다
if command -v flock >/dev/null; then
    exec 9>.deploy.lock
    flock -n 9 || die "배포가 진행 중입니다. 끝난 뒤 다시 실행하세요"
fi

cat > "$WORK/perf.env" <<EOF
DB_USERNAME=datagate
DB_PASSWORD=$(random_hex)
DB_ROOT_PASSWORD=$(random_hex)
JWT_SECRET=$(random_hex)$(random_hex)
EOF
# 운영과 같은 이미지로 잰다
[ ! -f .env ] || grep "^APP_IMAGE=" .env >> "$WORK/perf.env" || true
# SERVER_SERVERHEADER는 k6가 운영 앱이 아닌지 확인하는 표시다
cat > "$WORK/override.yml" <<EOF
services:
  mysql: { restart: "no" }
  redis: { restart: "no" }
  app:
    restart: "no"
    ports: !override ["$PORT:8080"]
    environment:
      SERVER_SERVERHEADER: datagate-perf
      DATAGATE_RATELIMIT_DAILYLIMITS_FREE: 1000000000
EOF

if [ "$KEEP_MAIN" != 1 ]; then
    echo "== 운영 컨테이너 멈추기 (끝나면 다시 켭니다)"
    MAIN_STOPPED=1
    docker compose -f "$COMPOSE" stop >/dev/null 2>&1
fi

echo "== 임시 앱 띄우기 (1~2분)"
perf up -d --wait >"$WORK/up.log" 2>&1 || { tail -20 "$WORK/up.log"; die "임시 앱이 뜨지 않았습니다"; }

# 병목을 볼 수 있게 컨테이너별 CPU·메모리를 기록한다. 측정에 영향을 주지 않도록 10초에 한 번만
ids=$(perf ps -q)
(while :; do docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' $ids >> "$WORK/stats" 2>/dev/null || true; sleep 10; done) 9>&- &
STATS_PID=$!

echo
echo "준비됐습니다. 이 창은 그대로 두고 내 PC에서 k6를 실행하세요."
echo "k6가 끝나면 여기로 돌아와 Enter를 누르세요. (${MAX_MINUTES}분이 지나면 자동으로 정리합니다)"
read -r -t $((MAX_MINUTES * 60)) _ || echo "입력이 없어 정리를 시작합니다"

echo
echo "== 컨테이너별 사용량 (10초마다 기록, CPU 100% = vCPU 1개)"
echo "| 컨테이너 | CPU 상위 10% 지점 | CPU 최대 | 마지막 메모리 |"
echo "| --- | --- | --- | --- |"
for name in $(cut -d' ' -f1 "$WORK/stats" | sort -u); do
    grep "^$name " "$WORK/stats" | tr -d '%' | awk '{print $2}' | sort -n > "$WORK/cpu"
    mem=$(grep "^$name " "$WORK/stats" | tail -1 | awk '{print $3}')
    awk -v n="$name" -v m="$mem" '{v[NR] = $1} END {i = int(NR * 0.9); if (i < 1) i = 1; printf "| %s | %.0f%% | %.0f%% | %s |\n", n, v[i], v[NR], m}' "$WORK/cpu"
done
command -v free >/dev/null && free -m || true
