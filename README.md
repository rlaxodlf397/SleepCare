# 스마트 수면 케어 에이전트 (SleepCare)

`sleepcare-yamnet-v2.apk`의 구조(화면·서비스·권한·YAMNet 모델)를 바탕으로 다시 만든 Kotlin 프로젝트입니다.
원본 APK의 소스가 아니라 **동작을 맞춰 새로 작성한 코드**예요.

## 열기
1. Android Studio(Koala 이상 권장) → **Open** → 이 폴더(`SleepCare`) 선택
2. Gradle Sync가 끝나면 실제 폰(마이크·센서 필요)을 연결하고 ▶ Run
   - JDK 17 필요 (Android Studio 내장 JBR 사용하면 됨)

## 구성 (app/src/main/java/com/example/sleepcare)
| 파일 | 역할 |
|---|---|
| MainActivity | 메인 화면(수면 시작/종료, 소음 기준 슬라이더, 소리 목록, 설정) |
| ReportActivity, Charts | 수면 리포트, 수면 단계 그래프, 소음 그래프 |
| SleepTrackingService | 마이크 + 가속도 센서 측정, 진동 개입, 알람 예약 |
| AudioMonitor | dB 측정, 기준 초과 시 10초 녹음 → 소리 분류 |
| Classifier | YAMNet(TFLite) 분류, 모델 없으면 규칙 기반 |
| Alarms | 기상 알람 서비스, 취침 알림 |
| Model, Store | 에이전트 계획·분석 로직, 저장(암호화 포함) |

## 모델
`app/src/main/assets/`의 `*.tflite`(첫 번째 파일)과 `yamnet_label_list.txt`를 사용합니다.
