# Kurt & Jambo Cashier — KJ-DEP-001 Firebase Release Isolation Report

**Date:** 2026-12-20  
**Stage:** Step 2A — Production Configuration Remediation (Phase 2)  
**Defect ID:** `KJ-DEP-001`  
**Final Status:** **CLOSED (Verified via Gradle Classpath, Merged Release Manifest, R8 Outputs & Automated Test)**

---

## 1. Root Cause Analysis

Before remediation, `app/build.gradle.kts` declared four Firebase template dependencies inside the unconditional `implementation(...)` scope:

- `implementation(platform(libs.firebase.bom))` (`35.1.0`)
- `implementation(libs.firebase.ai)` (`18.1.0`)
- `implementation(libs.firebase.appcheck.recaptcha)` (`20.0.0`)
- `implementation(libs.firebase.appcheck.debug)` (`20.0.0`)

Because `firebase-appcheck-debug:20.0.0` was declared via `implementation(...)` instead of being omitted or scoped to `debugImplementation(...)`, Android's manifest merger injected the following debug-only registrar and other unused Firebase components into the **release** merged manifest (`processReleaseManifest`, previously **139 lines / 6,396 bytes**):

- `com.google.firebase.appcheck.debug.FirebaseAppCheckDebugRegistrar` (**debug-only component leaked into release**)
- `com.google.firebase.appcheck.recaptcha.FirebaseAppCheckRecaptchaRegistrar`
- `com.google.firebase.ai.FirebaseAIRegistrar`
- `com.google.firebase.appcheck.FirebaseAppCheckKtxRegistrar`
- `com.google.firebase.appcheck.FirebaseAppCheckRegistrar`
- `com.google.firebase.FirebaseCommonKtxRegistrar`
- `com.google.firebase.components.ComponentDiscoveryService`
- `com.google.firebase.provider.FirebaseInitProvider` (`initOrder="100"`, cold-start overhead)
- `com.google.android.gms.common.api.GoogleApiActivity`
- `com.google.android.play.core.common.PlayCoreDialogWrapperActivity`
- `com.google.android.gms.version` metadata
- Transitive permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `com.google.android.providers.gsf.permission.READ_GSERVICES`

Source-code verification confirmed **0 imports and 0 references** to Firebase across `app/src/main/`, `app/src/debug/`, `app/src/release/`, `app/src/test/`, and `app/src/androidTest/`.

---

## 2. Remediation Applied

Commented out all four unused Firebase template declarations in `app/build.gradle.kts` (preserving the template's comment convention for future re-enablement and leaving `metadata.json` untouched per platform metadata rules):

- `// implementation(platform(libs.firebase.bom))`
- `// implementation(libs.firebase.ai)`
- `// implementation(libs.firebase.appcheck.recaptcha)`
- `// implementation(libs.firebase.appcheck.debug)`

`firebase-appcheck-debug` was commented out completely (not moved to `debugImplementation`) because zero production or debug features use Firebase App Check.

*(The `google-services` Gradle plugin remains configured with `MissingGoogleServicesStrategy.WARN` — non-blocking, pulls zero runtime dependencies, tracked separately as low-priority `KJ-CFG-001`.)*

---

## 3. Verification Evidence

### Merged Release Manifest (`app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml`)

| Metric / Component | Before Step 2A | After Step 2A |
| --- | ---: | ---: |
| Lines / bytes | 139 lines / 6,396 B | **88 lines / 3,450 B (-46.1%)** |
| `FirebaseAppCheckDebugRegistrar` | Present (**HIGH defect**) | **ABSENT** |
| `FirebaseAppCheckRecaptchaRegistrar` / `FirebaseAIRegistrar` | Present | **ABSENT** |
| `ComponentDiscoveryService` / `FirebaseInitProvider` | Present | **ABSENT** |
| `GoogleApiActivity` / `PlayCoreDialogWrapperActivity` | Present | **ABSENT** |
| `INTERNET` / `ACCESS_NETWORK_STATE` / `READ_GSERVICES` | Present (unused) | **ABSENT** |
| `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (`signature`) | Present | Present (standard AndroidX) |
| `MainActivity` (`LAUNCHER`), `InitializationProvider`, `MultiInstanceInvalidationService`, `ProfileInstallReceiver` | Present | Present (required) |

### Additional Checks

- **`releaseRuntimeClasspath`:** 0 `firebase`, `recaptcha`, `ktor`, or `play-services` artifacts resolved.
- **Merged debug manifest (`processDebugManifest`):** 3,808 bytes; 0 `Firebase*`, `INTERNET`, `ACCESS_NETWORK_STATE`, or `READ_GSERVICES` entries.
- **R8 outputs (`app/build/outputs/mapping/release/`):** `0` occurrences of `Firebase` in `seeds.txt`, `configuration.txt`, and `usage.txt`.
- **Debug APK contents:** `0` entries matching `firebase`, `recaptcha`, or `ktor`.
- **Automated regression test:** `KJStep2AProductionConfigTest.mergedReleaseManifest_excludesFirebaseDebugRegistrarAndUnusedComponents` — **PASS**.

## 4. Future Guidance

If Kurt & Jambo ever adopts Firebase in production:
- Scope `firebase-appcheck-debug` strictly to `debugImplementation(...)` (never `implementation(...)`).
- Scope production App Check attestation provider (`playintegrity` or approved provider) to `releaseImplementation(...)`.
- Supply genuine `google-services.json` matched to the final business-owned `applicationId`.
