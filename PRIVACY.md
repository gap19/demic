# Privacy and Offline Guarantee

Demic is engineered to operate exclusively offline on the user's device.

## Technical Controls

1. **Zero Network Permissions**: `app/src/main/AndroidManifest.xml` explicitly removes both `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` using `tools:node="remove"`. As a result, Android blocks network sockets from the application process at the operating system level.
2. **Zero External APIs or Telemetry**: The application contains no analytics libraries, crash-reporting endpoints, advertisement networks, cloud storage connectors, or artificial intelligence API clients.
3. **Sandboxed Local Canvas**: The embedded reading WebView sets `blockNetworkLoads = true`, `allowFileAccess = false`, and `allowContentAccess = false`, loads local assets strictly via `androidx.webkit.WebViewAssetLoader`, and answers every request outside the local asset origin with an empty HTTP 403 response.
4. **Local-Only Storage**: Imported documents, cached HTML fragments, cropped figure images, and study annotations reside solely in the application's private local storage (`filesDir` and local SQLite database) with `android:allowBackup="false"`. On Android 12 and later, `res/xml/data_extraction_rules.xml` additionally excludes every storage domain from both cloud backup and device-to-device transfer.

## Independent Verification

Anyone can audit a compiled APK using Android SDK `aapt2`:

```bash
aapt2 dump permissions demic.apk
```

The permission list must contain neither `android.permission.INTERNET` nor `android.permission.ACCESS_NETWORK_STATE`.
