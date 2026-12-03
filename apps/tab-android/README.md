# Smart Chanting Tab Android App (`apps/tab-android`)

Client skeleton (Step 3, Milestone 1) targeting `minSdk = 27` (`compileSdk` 37 minor API level 1, `targetSdk = 37`), Kotlin, Jetpack Compose in landscape orientation, OkHttp, and `kotlinx.serialization`.

## 1. Configure `API_BASE_URL` (Single Place)
Set `API_BASE_URL` in `apps/tab-android/local.properties` ending with `/api/v1`:

```properties
API_BASE_URL=https://<your-host>/api/v1