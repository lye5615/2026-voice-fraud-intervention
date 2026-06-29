# CallGuard

CallGuard는 두 Android 단말 사이의 WebRTC 음성 통화를 제공하고, 통화 transcript에서 고유 보이스피싱 키워드를 누적해 사용자와 상대방에게 경고하는 시연용 앱입니다.

## 현재 제공 기능

- 같은 LAN의 signaling server와 room ID를 이용한 Android 2대 음성 통화
- 한 단말에서 동작하는 WebRTC loopback 테스트
- Vosk 한국어 일반 STT와 피싱 키워드 제한 문법 인식
- 고유 키워드 3개에서 최초 경고, 무시 후 새로운 고유 키워드마다 재경고
- 중복되지 않는 경고 팝업, 2회 진동, 강제 종료/계속 통화 선택
- 텍스트를 내 발화로 표시하고 한국어 TTS로 재생한 뒤 상대 기기에 전달하는 시연 모드
- WebRTC DataChannel을 통한 상대 transcript 및 원격 경고 TTS

## 1. Vosk 모델 설치

저장소에는 82MB 모델을 포함하지 않습니다. 최초 빌드 전에 macOS/Linux에서 다음을 실행합니다.

```bash
chmod +x scripts/setup-vosk-model.sh
./scripts/setup-vosk-model.sh
```

모델은 `app/src/main/assets/model-ko`에 설치됩니다. 모델 없이도 테스트 문장의 DataChannel 송수신은 동작하지만 실제 STT 상태는 `설치되지 않음`으로 표시됩니다.

## 2. Signaling server 실행

Node.js 18 이상이 필요합니다.

```bash
cd server
npm install
npm test
node signaling-server.js
```

서버는 `0.0.0.0:8080`에서 대기하며 사용 가능한 `ws://LAN_IP:8080` 주소를 출력합니다. 방은 첫 참가자가 자동 생성하고 최대 2명만 입장할 수 있습니다.

### 노트북 LAN IP 확인

- macOS: `ipconfig getifaddr en0`
- Linux: `hostname -I`
- Windows: `ipconfig`의 Wi-Fi `IPv4 Address`

노트북 방화벽에서 Node.js의 8080 포트 수신을 허용하고, 노트북과 두 폰을 같은 Wi-Fi에 연결합니다. Android 앱에는 `192.168.0.10`처럼 IP만 입력해도 `ws://192.168.0.10:8080`으로 변환됩니다.

## 3. Android 빌드 및 권한

```bash
./gradlew test
./gradlew assembleDebug
```

APK는 `app/build/outputs/apk/debug/CallGuard.apk`에 생성됩니다. 두 폰에 설치하고 마이크 권한을 허용합니다. Android 13 이상에서는 통화 foreground service 알림을 위해 알림 권한도 요청합니다. 시스템 오버레이 권한은 사용하지 않습니다.

## 4. 빌드 후 실기기 전체 테스트

아래 순서는 **서버 실행 → APK 빌드·설치 → 두 폰 연결 → 메시지·경고 검증**까지 한 번에 확인하는 절차입니다. 노트북과 Android 폰 두 대를 같은 Wi-Fi에 연결합니다.

### 4-1. Signaling server 실행

프로젝트 루트에서 새 터미널을 열고 실행합니다.

```bash
cd server
npm install
npm test
node signaling-server.js
```

다음과 비슷한 메시지가 나오면 서버가 정상 실행된 것입니다. 이 터미널은 테스트가 끝날 때까지 종료하지 않습니다.

```text
CallGuard signaling server listening on 0.0.0.0:8080
Android server address: ws://192.168.0.10:8080
```

`EADDRINUSE: address already in use 0.0.0.0:8080`이 나오면 이미 다른 프로그램이 8080 포트를 사용 중입니다.

```bash
lsof -nP -iTCP:8080 -sTCP:LISTEN
```

- 기존 CallGuard 서버가 실행 중이면 새 서버를 띄우지 않고 그대로 사용합니다.
- Docker나 다른 프로그램이 사용 중이면 해당 프로그램/컨테이너를 종료한 후 `node signaling-server.js`를 다시 실행합니다.
- 테스트 종료 시 서버 터미널에서 `Ctrl+C`를 누릅니다.

노트북 IP가 출력되지 않으면 macOS에서 직접 확인합니다.

```bash
ipconfig getifaddr en0
```

### 4-2. STT 모델 확인 및 APK 새로 빌드

다른 터미널에서 프로젝트 루트로 이동합니다.

```bash
./scripts/setup-vosk-model.sh
```

이미 설치된 경우 `Vosk Korean model is already installed`라고 표시됩니다. Android SDK 경로 오류를 피하려면 다음처럼 빌드합니다.

```bash
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew clean test assembleDebug
```

또는 프로젝트 루트의 `local.properties`에 SDK 경로를 한 번 설정할 수 있습니다.

```properties
sdk.dir=/Users/lye56/Library/Android/sdk
```

빌드 결과와 시간을 확인합니다.

```bash
ls -lhT app/build/outputs/apk/debug/CallGuard.apk
```

### 4-3. 두 Android 폰에 동일 APK 설치

두 폰 모두 기존 프로토콜의 APK가 남지 않도록 최신 `CallGuard.apk`를 다시 설치합니다.

```text
app/build/outputs/apk/debug/CallGuard.apk
```

ADB를 사용할 경우 각 기기의 serial을 확인한 후 설치합니다.

```bash
adb devices
adb -s <A폰_SERIAL> install -r app/build/outputs/apk/debug/CallGuard.apk
adb -s <B폰_SERIAL> install -r app/build/outputs/apk/debug/CallGuard.apk
```

앱을 실행하고 두 폰 모두 마이크 권한을 허용합니다. 시작 화면에서 `STT 모델: 준비됨 (일반 + 키워드 문법)` 상태를 확인합니다.

### 4-4. 같은 방에 연결

1. 두 폰에 서버가 출력한 동일한 노트북 IP를 입력합니다. 예: `192.168.0.10`
2. 두 폰에 동일한 Room ID를 입력합니다. 예: `demo-room`
3. A폰에서 `LAN 통화 시작`을 눌러 `상대방 대기 중`을 확인합니다.
4. B폰에서도 `LAN 통화 시작`을 누릅니다.
5. 양쪽에 `WebRTC 음성 통화 연결됨`이 표시되는지 확인합니다.
6. 양쪽에서 말해 실제 음성 송수신과 녹취 표시를 확인합니다.

### 4-5. 테스트 메시지와 경고 방향 검증

A폰에서 다음 문장을 차례로 `TTS 재생 + 탐지 입력`으로 전송합니다.

```text
계좌번호와 OTP를 알려주세요
지금 바로 송금해야 합니다
```

정상 결과:

- A폰: 각 문장이 `나: [테스트] ...`로 표시되고 피해자 경고 팝업은 뜨지 않습니다.
- B폰: 각 문장이 `상대방: [테스트] ...`로 표시됩니다.
- 첫 문장 후 B폰 누적 키워드는 `계좌`, `OTP` 2개입니다.
- 두 번째 문장 후 `지금 바로`, `송금`이 추가되어 B폰에 경고 팝업과 진동 2회가 발생합니다.
- 동시에 의심 발화자인 A폰에서 아래 안내 TTS가 재생됩니다.

> 이 통화는 녹음되고 있습니다. 개인정보 요구에 주의해주시기 바랍니다.

B폰에서 `경고 무시 및 통화 계속`을 누르고 A폰이 다음 문장을 전송합니다.

```text
원격제어 앱을 설치하세요
```

B폰에 새로운 키워드 `원격제어`, `앱 설치`가 누적되어 재경고가 발생해야 합니다.

반대 방향도 확인합니다. B폰에서 다음 문장을 전송합니다.

```text
검찰 수사 때문에 비밀번호가 필요합니다
```

- B폰에는 `나:`로 표시됩니다.
- A폰에는 `상대방:`으로 표시됩니다.
- A폰에 경고 팝업과 진동 2회가 발생합니다.
- 의심 발화자인 B폰에서 경고 TTS가 재생됩니다.

### 4-6. 종료 및 로그 확인

- 피해자 폰에서 `통화 강제 끊기`를 누르면 상대 폰도 통화 종료 상태가 되어야 합니다.
- `경고 무시 및 통화 계속`을 누르면 통화가 유지되어야 합니다.
- 문제가 발생하면 다음 로그를 확인합니다.

```bash
adb logcat -s CallService SignalingClient WebRtcManager VoskModelProvider VoskRecognizer
```

역할별 최종 기대 동작은 다음과 같습니다.

- 피해자 기기: 경고 팝업 + 진동 2회
- 의심 발화자 기기: 경고 안내 TTS

## 구조

- `domain/config`: 키워드, 별칭, 임계치, 경고 상태 머신
- `domain/pipeline`: 공유 Vosk 모델, 일반/키워드 Recognizer, transcript와 탐지 연결
- `data/signaling`: OkHttp WebSocket signaling codec/client
- `data/webrtc`: PeerConnection, ICE 큐, 오디오 트랙, DataChannel
- `domain/service`: foreground 통화 서비스, 진동, TTS, 경고 orchestration
- `presentation`: 서버/room 입력, 상태, 녹취, 탐지, 경고 UI
- `server`: 방당 2명인 Node.js `ws` signaling server

## 제한사항

- LAN 통화를 우선 대상으로 하며 TURN 서버가 없어 서로 다른 NAT/통신사 망에서는 연결을 보장하지 않습니다.
- Android용 prebuilt WebRTC 라이브러리는 송신 `AudioTrack`에 임의 PCM을 직접 주입하는 공개 API가 없습니다. 따라서 경고 음성을 마이크 PCM에 혼합하지 않고 DataChannel 이벤트를 받은 상대 앱이 로컬 TTS로 재생합니다. 추가 Android 권한은 필요하지 않습니다.
- 수신 WebRTC 트랙의 PCM도 공개 Java API로 직접 추출할 수 없습니다. 각 단말이 자기 마이크를 STT한 확정 transcript를 DataChannel로 상대에게 전달하고 상대 발화로 분석합니다. 두 참가자 모두 CallGuard 앱을 실행하는 시연 구조입니다.
- 테스트 문장은 송신 폰에서는 LOCAL 발화로만 기록되고 DataChannel로 전달된 뒤 수신 폰에서 REMOTE 발화로 탐지됩니다. 송신 폰의 TTS가 마이크 STT로 중복 수집되지 않도록 TTS 재생 중 로컬 STT 입력을 억제합니다.
- 공식 Vosk 한국어 small 모델의 일반 문장 정확도에는 한계가 있어 키워드 제한 문법 Recognizer를 병행합니다.
