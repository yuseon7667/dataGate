#!/usr/bin/env bash
# 서버에서 앱을 새 이미지로 교체하고, 정상이 되지 않으면 이전 이미지와 compose로 되돌린다 (NFR-05).
# 자동 배포(.github/workflows/deploy.yml)가 SSM으로 이 파일과 새 compose 파일을 서버에 보내고 실행한다.
#
# 사용: bash deploy.sh <이미지@sha256:...> <새 compose 파일>
#
# 주의: 이 출력은 공개 저장소의 Actions 로그에 그대로 보인다. 앱 로그나 .env 내용은 출력하지 않는다.
set -euo pipefail

APP_DIR=${APP_DIR:-$HOME/datagate}
WAIT_SECONDS=${WAIT_SECONDS:-240}
IMAGE=${1:-}
NEW_COMPOSE=$(realpath "${2:-/dev/null}")

die() { echo "배포 실패: $*"; exit 1; }

# 태그는 나중에 다른 이미지를 가리킬 수 있어 다이제스트만 받는다
[[ $IMAGE =~ ^[a-z0-9./:_-]+@sha256:[0-9a-f]{64}$ ]] || die "이미지는 이름@sha256:... 형식이어야 합니다"
[ -s "$NEW_COMPOSE" ] || die "compose 파일이 없습니다"
cd "$APP_DIR"
[ -f .env ] || die ".env가 없습니다"
[ -f docker-compose.yml ] || die "docker-compose.yml이 없습니다. 첫 배포는 docs/deploy-ec2.md대로 한다"

exec 9>.deploy.lock
flock -n 9 || die "다른 배포가 진행 중입니다"

# .env의 APP_IMAGE 줄만 바꾼다. 비밀값은 그대로 옮기고, 임시 파일도 나만 읽을 수 있게 만든다
set_image() {
    (
        umask 077
        grep -v '^APP_IMAGE=' .env >.env.new || true
        # 마지막 줄에 줄바꿈이 없으면 비밀값 뒤에 붙어 버린다
        [ -z "$(tail -c1 .env.new)" ] || echo >>.env.new
        [ -z "$1" ] || echo "APP_IMAGE=$1" >>.env.new
    )
    mv .env.new .env
}

# 셸에 APP_IMAGE가 있으면 .env보다 우선하므로 지우고 실행한다
start() { env -u APP_IMAGE docker compose up -d --wait --wait-timeout "$WAIT_SECONDS" >.deploy.log 2>&1; }

previous=$(sed -n 's/^APP_IMAGE=//p' .env | tail -1)
echo "이전: ${previous:-compose 기본 이미지}"
echo "새로: $IMAGE"

# 운영 중인 앱을 건드리기 전에 확인할 수 있는 것은 먼저 확인한다
APP_IMAGE=$IMAGE docker compose --project-directory "$APP_DIR" -f "$NEW_COMPOSE" config -q 2>/dev/null || die "새 compose 파일이 올바르지 않습니다"
docker pull -q "$IMAGE" >/dev/null || die "이미지를 받지 못했습니다 (GHCR 패키지가 공개인지 확인)"

cp docker-compose.yml docker-compose.yml.prev
cp "$NEW_COMPOSE" docker-compose.yml
set_image "$IMAGE"

if start; then
    echo "배포 성공"
    # 지금 것과 바로 이전 것만 남긴다. 30GB 디스크가 이미지로 차지 않게
    repo=${IMAGE%@*}
    docker image ls --digests --format '{{.Repository}}@{{.Digest}}' "$repo" | sort -u | while read -r old; do
        case $old in "$IMAGE" | "$previous" | *'<none>') ;; *) docker rmi "$old" >/dev/null 2>&1 || true ;; esac
    done
    exit 0
fi

echo "새 버전이 정상이 되지 않아 되돌립니다. 원인은 서버의 $APP_DIR/deploy-failed.log 에 있습니다"
(umask 077; { cat .deploy.log; docker compose logs --no-color --tail 200 app; } >deploy-failed.log 2>&1) || true
mv docker-compose.yml.prev docker-compose.yml
set_image "$previous"
if start; then
    die "이전 버전으로 되돌렸습니다. 서비스는 정상입니다"
fi
die "되돌리기도 실패했습니다. 서버에 접속해 확인하세요"
