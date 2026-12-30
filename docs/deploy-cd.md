# 자동 배포(CD) 안내

main에 머지하면 CI를 통과한 뒤 EC2의 앱이 새 버전으로 바뀐다 (NFR-05).
서버를 처음 만드는 일은 [deploy-ec2.md](deploy-ec2.md)에 있고, 이 문서는 그다음이다.

```
main 머지 → CI 통과 → 이미지 빌드 → GHCR에 올림
                                      ↓
GitHub Actions ─ OIDC로 임시 권한 ─→ AWS SSM ─→ EC2에서 deploy.sh
                                                 ├─ 정상: 완료
                                                 └─ 실패: 이전 버전으로 되돌림
```

| 말 | 뜻 |
| --- | --- |
| GHCR | GitHub의 Docker 이미지 저장소 |
| SSM | SSH 없이 AWS를 통해 서버에 명령을 보내는 서비스. 22번 포트를 더 열지 않아도 된다 |
| IAM 역할 | "누가 무엇을 할 수 있다"를 묶은 것. 비밀번호 없이 잠깐 빌려 쓴다 |
| OIDC | GitHub가 "이 저장소의 main에서 온 요청"임을 증명하는 방식. AWS 키를 GitHub에 저장하지 않아도 된다 |

- 파일: `.github/workflows/deploy.yml`(흐름), `scripts/deploy.sh`(서버에서 교체·되돌리기)
- DB 비밀번호와 JWT 키는 서버의 `.env`에만 있다. GitHub와 AWS에는 넣지 않는다

---

## 처음 한 번: AWS와 GitHub 설정

**머지하기 전에 1~5단계를 끝낸다.** `<계정ID>`는 콘솔 오른쪽 위의 숫자 12자리, `<인스턴스ID>`는 EC2 목록의 `i-`로 시작하는 값이다.

### 1. 서버가 SSM 명령을 받게 하기

1. AWS 콘솔 → **IAM** → **역할** → **역할 생성**
2. 신뢰할 수 있는 엔터티: **AWS 서비스**, 사용 사례: **EC2** → 다음
3. 권한에서 `AmazonSSMManagedInstanceCore`를 찾아 체크 → 다음
4. 이름 `datagate-ec2-role` → **역할 생성**
5. **EC2** → 인스턴스 `datagate` 선택 → **작업 → 보안 → IAM 역할 수정** → `datagate-ec2-role` → 업데이트
6. **[서버]** 에이전트가 새 권한을 바로 읽도록 다시 시작한다.

```bash
sudo snap restart amazon-ssm-agent
```

`snap "amazon-ssm-agent" is not installed`가 나오면 `sudo snap install amazon-ssm-agent --classic`으로 설치한다.

7. **Systems Manager** → **Fleet Manager**(지역은 서울)에 `datagate` 서버가 **온라인**으로 보이면 된다. 몇 분 걸릴 수 있다.

### 2. AWS가 GitHub를 믿게 하기

1. **IAM** → **자격 증명 공급자** → **공급자 추가**
2. 유형 **OpenID Connect**, 아래 값을 넣고 추가한다.

| 항목 | 값 |
| --- | --- |
| 공급자 URL | `https://token.actions.githubusercontent.com` |
| 대상 | `sts.amazonaws.com` |

### 3. 배포에 필요한 권한만 담은 정책

**IAM** → **정책** → **정책 생성** → **JSON**에 붙여 넣고 `<계정ID>`, `<인스턴스ID>`를 바꾼다. 이름은 `datagate-deploy`.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "RunCommandOnThisServerOnly",
      "Effect": "Allow",
      "Action": "ssm:SendCommand",
      "Resource": [
        "arn:aws:ec2:ap-northeast-2:<계정ID>:instance/<인스턴스ID>",
        "arn:aws:ssm:ap-northeast-2::document/AWS-RunShellScript"
      ]
    },
    {
      "Sid": "ReadStatus",
      "Effect": "Allow",
      "Action": ["ssm:GetCommandInvocation", "ec2:DescribeInstances"],
      "Resource": "*"
    }
  ]
}
```

아래쪽 두 개는 조회만 하는 권한이고, AWS가 대상을 좁히는 것을 지원하지 않아 `*`를 쓴다.

### 4. GitHub Actions가 빌려 쓸 역할

1. **IAM** → **역할** → **역할 생성** → **사용자 지정 신뢰 정책**
2. 아래를 붙여 넣고 `<계정ID>`를 바꾼다.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Principal": {
        "Federated": "arn:aws:iam::<계정ID>:oidc-provider/token.actions.githubusercontent.com"
      },
      "Action": "sts:AssumeRoleWithWebIdentity",
      "Condition": {
        "StringEquals": {
          "token.actions.githubusercontent.com:aud": "sts.amazonaws.com",
          "token.actions.githubusercontent.com:sub": "repo:yuseon7667@363765320/dataGate@1480057438:ref:refs/heads/main"
        }
      }
    }
  ]
}
```

3. 권한에서 `datagate-deploy`를 체크하고, 이름 `datagate-github-deploy`로 만든다.
4. 만든 역할을 열어 **ARN**(`arn:aws:iam::...:role/datagate-github-deploy`)을 복사해 둔다.

> `sub` 줄이 "이 저장소의 main에서만"을 정하는 부분이다. `StringLike`나 `*`로 넓히지 않는다.
> 2026-07-15 뒤에 만든 저장소는 이름 뒤에 `@숫자ID`가 붙는다. 인터넷의 예전 예시(`repo:소유자/저장소:...`)를 쓰면 거부된다.
> 확인: `gh api repos/yuseon7667/dataGate/actions/oidc/customization/sub`

### 5. GitHub에 값 두 개 넣기

GitHub 저장소 → **Settings → Secrets and variables → Actions → New repository secret**

| 이름 | 값 |
| --- | --- |
| `AWS_DEPLOY_ROLE_ARN` | 4단계의 역할 ARN |
| `EC2_INSTANCE_ID` | `<인스턴스ID>` |

비밀번호는 아니지만 공개 저장소의 로그에 보이지 않게 Secret으로 넣는다.

### 6. 첫 배포와 이미지 공개

1. PR을 머지하면 CI → Deploy가 차례로 돈다. **첫 배포는 `이미지를 받지 못했습니다`로 실패하는 것이 정상이다.** 새 이미지는 비공개로 만들어지기 때문이다. 앱은 그대로 돈다.
2. GitHub 프로필 → **Packages** → `datagate` → **Package settings** → **Change visibility** → **Public**. 이미지에는 `.env`가 들어 있지 않다. 한 번 공개하면 다시 비공개로 바꿀 수 없다.
3. 저장소 → **Actions** → **Deploy** → **Run workflow** (main)
4. 성공하면 내 PC에서 `scripts/smoke-test.ps1`을 실행해 확인한다.

---

## 평소 사용

- **배포**: main에 머지하면 된다. 문서만 고쳐 앱이 그대로면 앱을 재시작하지 않는다 (빌드 캐시가 남아 있을 때).
- **서버가 꺼져 있을 때**: 이미지만 올라가고 배포는 건너뛴다. 서버를 켠 뒤 **Actions → Deploy → Run workflow**를 누른다.
- **지금 버전 확인**: **[서버]** `grep APP_IMAGE ~/datagate/.env`
- **이전 버전으로 돌아가기**: 문제가 된 PR을 GitHub에서 **Revert**해 머지한다.

알아 둘 것
- 앱을 바꾸는 동안 1분 안팎 접속이 끊긴다. 앱이 한 대라서다.
- 되돌리기는 앱과 compose 파일만 한다. 새 버전의 Flyway 마이그레이션이 이미 적용됐다면 DB는 그대로 남는다. 컬럼 삭제처럼 이전 버전이 못 쓰게 되는 변경은 나눠서 배포한다.
- SSM 명령은 서버의 root 권한으로 실행된다. main에 머지할 수 있는 사람은 서버를 바꿀 수 있다.
- Actions 로그는 공개된다. `deploy.sh`에 앱 로그나 `.env`를 출력하는 줄을 넣지 않는다.

## 안 될 때

| 증상 | 확인할 것 |
| --- | --- |
| `Not authorized to perform sts:AssumeRoleWithWebIdentity` | 4단계 신뢰 정책의 `sub`와 `<계정ID>`, 2단계 공급자의 대상(`sts.amazonaws.com`) |
| `Could not assume role` / 역할 값이 비어 있음 | 5단계 Secret 이름과 값 |
| `InvalidInstanceId` | 1단계 역할이 서버에 붙었는지, Fleet Manager에서 온라인인지. 서버를 막 켰다면 1~2분 뒤 다시 |
| `AccessDeniedException ... ssm:SendCommand` | 3단계 정책의 계정 ID, 인스턴스 ID, 지역 |
| `이미지를 받지 못했습니다` | GHCR 패키지가 공개인지 (6단계) |
| `이전 버전으로 되돌렸습니다` | **[서버]** `less ~/datagate/deploy-failed.log`. 비밀값이 섞일 수 있으니 그대로 공유하지 않는다 |
| `되돌리기도 실패했습니다` | **[서버]** `cd ~/datagate && docker compose ps`, `docker compose logs --tail 100 app` |
