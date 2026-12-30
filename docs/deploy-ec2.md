# EC2 수동 배포 안내

DataGate를 AWS EC2 서버 한 대에 올려 `http://<공인 IP>/swagger-ui.html`로 접속되게 하는 순서다.
처음 하는 사람 기준으로 적었고, 1~2시간쯤 잡으면 된다. AWS 화면의 글자는 조금씩 바뀔 수 있다.

```
내 PC                              EC2 (Ubuntu)
이미지 빌드 → 파일로 저장 ─ scp →  이미지 불러오기 → docker compose up
                                   ├─ app    (80 포트, 외부 공개)
브라우저 ───── http ────────────→  ├─ mysql  (외부에서 접속 불가)
                                   └─ redis  (외부에서 접속 불가)
```

## 먼저 알아둘 말

| 말 | 뜻 |
| --- | --- |
| EC2 인스턴스 | AWS에서 빌린 서버(가상 컴퓨터) 한 대 |
| AMI | 서버에 처음 깔 OS 이미지. 여기서는 Ubuntu |
| t3.small | 서버 사양. CPU 2개, 메모리 2GB |
| EBS | 서버에 붙는 디스크 |
| 키 페어 | 비밀번호 대신 쓰는 접속용 열쇠 파일(`.pem`) |
| 보안 그룹 | 서버 앞의 방화벽. 어떤 포트를 누구에게 열지 정한다 |
| 탄력적 IP | 서버를 껐다 켜도 바뀌지 않는 공인 IP |
| SSH / scp | 서버에 접속해 명령을 치는 도구 / 파일을 보내는 도구 |

명령 앞의 표시를 꼭 확인한다.
- **[내 PC]**: Windows PowerShell에서, `C:\datagate` 폴더에서 실행
- **[서버]**: SSH로 EC2에 접속한 창에서 실행

## 지킬 것

- `.pem` 파일과 `.env`는 Git에 올리거나 다른 사람(AI 포함)에게 보내지 않는다.
- HTTPS가 없어 비밀번호와 API 키가 암호화되지 않고 오간다. **가짜 데이터만** 넣고, 평소 쓰는 비밀번호는 쓰지 않는다.
- 서버를 켜 두는 동안 요금이 나간다. 쓰지 않을 때는 [끄기와 비용](#끄기와-비용)을 본다.

---

## 1. EC2 서버 만들기 (AWS 콘솔)

1. AWS 콘솔에 **IAM 사용자**로 로그인한다 (루트 계정은 쓰지 않는다).
2. 오른쪽 위 지역을 **아시아 태평양(서울) ap-northeast-2**로 바꾼다. 지역이 다르면 만든 서버가 목록에 안 보인다.
3. 위 검색창에서 `EC2`를 찾아 들어가 **인스턴스 시작(Launch instance)** 을 누른다.
4. 아래처럼 채운다.

| 항목 | 값 | 이유 |
| --- | --- | --- |
| 이름 | `datagate` | 목록에서 알아보기 위한 이름 |
| OS 이미지(AMI) | Quick Start → **Ubuntu** → Ubuntu Server **26.04 LTS** | 아래 명령이 Ubuntu 기준이다 |
| 아키텍처 | **64비트(x86)** | PC에서 만든 이미지가 x86용이다. Arm을 고르면 앱이 실행되지 않는다 |
| 인스턴스 유형 | **t3.small** | 메모리 2GB. micro(1GB)는 부족하다 |
| 키 페어 | **새 키 페어 생성** → 이름 `datagate-key`, RSA, **.pem** | 다운로드는 **이때 한 번만** 된다 |

5. **네트워크 설정**에서 **편집**을 누르고 보안 그룹을 정한다.
   - 퍼블릭 IP 자동 할당: **활성화**
   - **보안 그룹 생성**, 이름 `datagate-sg`
   - 규칙은 아래 두 개만 둔다.

| 유형 | 포트 | 소스 | 뜻 |
| --- | --- | --- | --- |
| SSH | 22 | **내 IP** | 서버 접속은 내 PC에서만 |
| HTTP | 80 | **위치 무관** (0.0.0.0/0) | 앱은 누구나 접속 |

   3306(MySQL)과 6379(Redis)는 **추가하지 않는다**. 인터넷에 열린 DB는 금방 공격 대상이 된다.

6. **스토리지 구성**을 **30GiB, gp3**로 바꾼다. 기본값(8GiB)으로는 다운로드 파일이 쌓이면 부족하다.
7. **인스턴스 시작**을 누르고, 인스턴스 목록에서 상태가 **실행 중**, 상태 검사가 **통과**가 될 때까지 기다린다 (몇 분).

## 2. 고정 IP 붙이기 (AWS 콘솔)

기본 공인 IP는 서버를 껐다 켜면 바뀐다. 탄력적 IP를 붙이면 그대로 유지된다.

1. EC2 왼쪽 메뉴 **네트워크 및 보안 → 탄력적 IP** → **탄력적 IP 주소 할당** → **할당**
2. 만들어진 IP를 선택 → **작업 → 탄력적 IP 주소 연결**
3. 인스턴스에서 `datagate`를 고르고 **연결**
4. 이 IP를 적어 둔다. 아래에서 `<공인IP>`라고 쓴 자리에 넣는다.

## 3. 서버에 접속하기

**[내 PC]** 내려받은 키를 `.ssh` 폴더로 옮기고, 나만 읽을 수 있게 권한을 줄인다. 권한이 넓으면 SSH가 키를 거부한다.

```powershell
New-Item -ItemType Directory -Force "$HOME\.ssh" | Out-Null
Move-Item "$HOME\Downloads\datagate-key.pem" "$HOME\.ssh\datagate-key.pem"
icacls "$HOME\.ssh\datagate-key.pem" /inheritance:r /grant:r "${env:USERNAME}:R"
```

IP를 변수에 넣고 접속한다. PowerShell 창을 새로 열면 첫 줄부터 다시 한다.

```powershell
$IP = "<공인IP>"
$KEY = "$HOME\.ssh\datagate-key.pem"
ssh -i $KEY ubuntu@$IP
```

- 처음에는 `Are you sure you want to continue connecting`이라고 묻는다. `yes`를 입력한다.
- 프롬프트가 `ubuntu@ip-...:~$`로 바뀌면 성공이다. 이제부터 이 창이 **[서버]** 다.
- 나올 때는 `exit`.

## 4. 서버 준비: 스왑과 Docker

**[서버]** 스왑 2GB를 만든다. 스왑은 메모리가 모자랄 때 디스크를 대신 쓰는 공간이다. 없으면 메모리가 찼을 때 앱이나 MySQL이 강제로 종료될 수 있다.

```bash
sudo fallocate -l 2G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
free -h
```

`free -h`의 Swap 줄이 `2.0Gi`면 됐다.

**[서버]** Docker를 설치한다 ([공식 문서](https://docs.docker.com/engine/install/ubuntu/)의 apt 방식).

```bash
sudo apt update
sudo apt install -y ca-certificates curl
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc

sudo tee /etc/apt/sources.list.d/docker.sources <<EOF
Types: deb
URIs: https://download.docker.com/linux/ubuntu
Suites: $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}")
Components: stable
Architectures: $(dpkg --print-architecture)
Signed-By: /etc/apt/keyrings/docker.asc
EOF

sudo apt update
sudo apt install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
```

`sudo` 없이 `docker`를 쓰게 하고, 적용되도록 한 번 나갔다가 다시 접속한다.

```bash
sudo usermod -aG docker ubuntu
exit
```

PowerShell 창을 새로 열었다면 변수가 비어 있으므로 3단계의 `$IP`, `$KEY` 두 줄을 먼저 다시 넣는다.

```powershell
ssh -i $KEY ubuntu@$IP
```

**[서버]** 확인한다. 둘 다 버전이 나오고 오류가 없으면 된다.

```bash
docker version
docker compose version
```

## 5. 비밀값 만들기

**[서버]** 비밀번호를 직접 짓지 않고 무작위로 만들어 `.env`에 넣는다. 로컬 `.env`는 복사하지 않는다.

```bash
mkdir -p ~/datagate && cd ~/datagate
umask 077
cat > .env <<EOF
DB_USERNAME=datagate
DB_PASSWORD=$(openssl rand -hex 24)
DB_ROOT_PASSWORD=$(openssl rand -hex 24)
JWT_SECRET=$(openssl rand -hex 48)
EOF
ls -l .env
```

`-rw-------`로 시작하면 나만 읽을 수 있는 상태다.

> **이 명령은 처음 한 번만 실행한다.** MySQL은 처음 뜰 때의 비밀번호를 저장해 두므로, 나중에 `.env`만 다시 만들면 앱이 DB에 접속하지 못한다.

## 6. 이미지를 보내고 실행하기

서버에서 직접 빌드하지 않는다. 메모리 2GB에서 Gradle 빌드는 빠듯하다.

**[내 PC]** 새 PowerShell 창을 `C:\datagate`에서 열고 3단계의 `$IP`, `$KEY` 두 줄을 다시 넣은 뒤 실행한다. main 브랜치의 최신 코드인지 먼저 확인한다.

```powershell
docker compose --profile app build app
docker save -o "$HOME\datagate-app.tar" datagate-app:local
scp -i $KEY "$HOME\datagate-app.tar" "ubuntu@${IP}:datagate/"
scp -i $KEY docker-compose.prod.yml "ubuntu@${IP}:datagate/docker-compose.yml"
```

- 이미지 파일은 약 150MB라 회선에 따라 몇 분 걸릴 수 있다.
- compose 파일은 서버에서 `docker-compose.yml`이라는 이름으로 저장된다. 그래서 서버에서는 `-f` 없이 쓴다.

**[서버]** 이미지를 불러오고 실행한다.

```bash
cd ~/datagate
docker load -i datagate-app.tar
docker compose up -d --wait
docker compose ps
```

처음에는 MySQL·Redis 이미지를 받고 DB를 초기화하느라 몇 분 걸릴 수 있다. 세 개가 모두 `(healthy)`면 성공이다.

## 7. 확인하기

**[내 PC]**

```powershell
curl.exe "http://$IP/actuator/health/readiness"
```

`{"status":"UP"}`이 나오면 브라우저에서 `http://<공인IP>/swagger-ui.html`을 연다. 주소는 `https`가 아니라 `http`다.

DB 포트가 막혀 있는지도 확인한다. `TcpTestSucceeded`가 둘 다 `False`여야 한다.

```powershell
Test-NetConnection $IP -Port 3306
Test-NetConnection $IP -Port 6379
```

**[내 PC]** API 흐름 전체(회원가입 → 업로드 → 키 발급 → 조회 → 다운로드)를 시험한다. 마지막 줄이 `실패 0`이면 된다. 실행할 때마다 가짜 테넌트 2개가 DB에 남는다.

```powershell
powershell -ExecutionPolicy Bypass -File scripts\smoke-test.ps1 -BaseUrl "http://$IP"
```

**[서버]** 재부팅해도 저절로 뜨는지 본다. 접속이 끊기고, 1~3분 뒤 위 확인을 다시 하면 된다.

```bash
sudo reboot
```

---

## 새 버전 올리기

자동 배포를 설정했으면([deploy-cd.md](deploy-cd.md)) main에 머지하기만 하면 된다. 아래는 자동 배포를 쓰기 전의 방법이다. 자동 배포를 한 번이라도 했다면 `.env`의 `APP_IMAGE`가 우선이라 아래 방법으로는 앱이 바뀌지 않는다.

6단계를 다시 하면 된다. `docker compose up -d --wait`가 이미지가 바뀐 앱만 다시 만들고, 데이터는 볼륨에 남는다. 예전 이미지는 디스크를 차지하므로 가끔 지운다.

```bash
docker image prune -f
```

`docker compose down`에 **`-v`를 붙이지 않는다**. DB까지 모두 지워진다.

## 안 될 때

| 증상 | 확인할 것 |
| --- | --- |
| SSH가 `Connection timed out` | 내 IP가 바뀌었을 수 있다(카페, 공유기 재시작). **[내 PC]** `curl.exe https://checkip.amazonaws.com`으로 지금 IP를 확인하고, 보안 그룹의 22번 규칙 소스를 **사용자 지정** → `<확인한 IP>/32`로 저장한다. 콘솔의 **내 IP**는 브라우저 기준이라 VPN 등을 쓰면 SSH가 나가는 IP와 다를 수 있다 |
| SSH가 `Identity file ubuntu@ not accessible` | `$IP`, `$KEY`가 비어 있다. 3단계의 두 줄을 다시 넣는다 |
| SSH가 `UNPROTECTED PRIVATE KEY FILE` | 3단계의 `icacls` 명령을 다시 실행한다 |
| SSH가 `Permission denied (publickey)` | 사용자 이름이 `ubuntu`인지, 키 파일이 맞는지 본다 |
| 브라우저에서 접속 안 됨 | 주소가 `http`인지, 보안 그룹에 80번이 있는지, `docker compose ps`가 healthy인지 순서대로 본다 |
| `docker`가 `permission denied` | 4단계 `usermod` 뒤에 나갔다가 다시 접속했는지 본다 |
| 앱이 계속 재시작됨 | `docker compose logs --tail 100 app`에서 `ERROR` 줄을 본다 |
| 앱 로그에 `exec format error` | 서버를 Arm으로 만들었다. x86으로 다시 만든다 |
| 앱 로그에 `Access denied for user` | `.env`를 다시 만들었다. **아직 데이터가 없을 때만** `docker compose down -v` 후 다시 실행한다 |
| 갑자기 느리거나 꺼짐 | `free -h`(메모리), `df -h`(디스크), `docker stats --no-stream`을 본다 |

로그를 다른 곳에 붙여 넣을 때는 비밀번호나 키가 없는지 먼저 본다.

## 끄기와 비용

요금은 서버(t3.small) + 디스크(30GB) + 공인 IP로 나간다. 계속 켜 두면 월 25달러 안팎으로 **어림잡은 값**이니, 만들기 전에 [AWS 요금 계산기](https://calculator.aws/)에서 서울 지역으로 확인한다.

| 할 일 | 방법 | 남는 요금 |
| --- | --- | --- |
| 잠시 끄기 | 인스턴스 선택 → 인스턴스 상태 → **중지** | 디스크와 탄력적 IP는 계속 나간다 |
| 완전히 없애기 | 인스턴스 **종료(삭제)** 후 탄력적 IP **릴리스** | 없음. **DB 데이터도 사라진다** |

탄력적 IP는 서버에 붙어 있지 않아도 요금이 나가므로, 서버를 없앨 때 꼭 릴리스한다.
