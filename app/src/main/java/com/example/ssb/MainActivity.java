package com.example.ssb;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.android.apksig.ApkSigner;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "SSB_ApkBuilder";
    private static final int FILE_CHOOSER_RESULT_CODE = 1;
    private static final String SKELETON_ASSET_NAME = "skeleton.apk";
    private static final String CACHED_IMPORTED_APK_NAME = "imported_source.apk";
    private static final String KEY_FILE_NAME = "ssb_signer_key.pk8";
    private static final String CERT_FILE_NAME = "ssb_signer_cert.der";

    private static final int ADAPTIVE_CANVAS_SIZE = 720;

    // Podesivi parametri detekcije oblika i jednolične ivice
    private static final float BORDER_UNIFORM_THRESHOLD = 0.70f; // 60% - 80% preporučeno
    private static final int BORDER_COLOR_TOLERANCE = 40;        // tolerancija nijanse (RGB distanca)
    private static final int ALPHA_SOFT_TRIM_THRESHOLD = 16;     // prvi trim (do prvog piksela sa svih strana)
    private static final int ALPHA_SOLID_TRIM_THRESHOLD = 210;   // drugi trim (čvršći rub za proveru kruga)
    private static final int ALPHA_BORDER_SAMPLE_MIN = 220;      // ignoriši anti-alias/poluprovidne ivice
    private static final int ALPHA_SOLID_LUMA_MIN = 180;         // prag alfe za procenu pozadine (bela vs. crna)
    private static final double SOLID_LUMA_DARK_THRESHOLD = 140.0;  // ispod ovoga -> tamna pozadina, iznad -> bela
    private static final float THIN_STROKE_SOLID_RATIO_MAX = 0.14f; // ako je vidljivi/čvrsti deo <= 14%, tretiraj kao tanke linije/detalje
    private static final double THIN_STROKE_DARK_LUMA_MAX = 75.0;   // ako su tanke linije baš tamne (< 75), zadrži belu pozadinu
    private static final double CONTRAST_LUMA_DARK_THRESHOLD = 185.0; // viši prag za kontrastnu podlogu -> češće bela, crna samo za baš svetle

    // Parametri za krug prepoznat po spoljašnjoj geometriji i ivici (bez obzira šta je unutra)
    private static final float CIRCLE_MAX_ASPECT = 1.07f;           // bez jajastih/elipsastih oblika
    private static final float CIRCLE_MAX_OUTER_SPILL = 0.015f;     // van kruga najviše 1.5% piksela (odbacuje Messenger kvačicu)
    private static final float CIRCLE_MIN_CLOSED_RAYS = 0.96f;      // >= 96% pravaca ima čvrstu ivicu (odbacuje Thunderbird/Mozilla prekide)
    private static final float CIRCLE_MAX_RADIUS_DEVIATION = 0.06f; // odstupanje radijusa <= 6% po celom krugu (strogo okrugao oblik)
    private static final float CIRCLE_EDGE_UNIFORM_MIN = 0.88f;     // >= 88% piksela na spoljašnjem prstenu kruga iste boje
    private static final int CIRCLE_EDGE_COLOR_TOLERANCE = 26;      // tolerancija nijanse na prstenu kruga

    private static final float ELEMENT_TRANSPARENT_MIN = 0.25f;  // >= 25% providnih piksela na trimovanoj slici
    private static final float RAW_SURE_TRANSPARENT_MIN = 0.45f; // >= 45% providnih piksela na celoj slici pre trimovanja
    private static final float RAW_EDGE_TRANSPARENT_MIN = 0.35f; // >= 35% providnih piksela uz obod cele slike pre trimovanja

    private static final float SAFE_UNIFORM_RATIO = 0.64f;           // bezbedna zona kad postoji jednobojna ivica/pozadina
    private static final float SAFE_ELEMENT_RATIO = 0.42f;           // 0.40f - 0.48f sigurna zona za nepravilan objekat na pozadini
    private static final float SAFE_NON_UNIFORM_RATIO = 0.64f;       // režim kad ivica nije jednolična (razvlačenje ivica za SQUARE/RECTANGLE)
    private static final float SAFE_NON_UNIFORM_SOLID_RATIO = 0.48f; // sigurna zona kad krug/nepravilan oblik padne na jednobojnu pozadinu

    private static final int DEFAULT_BG_COLOR = Color.parseColor("#121212");
    private static final int FALLBACK_LIGHT_BG = Color.WHITE;
    private static final int FALLBACK_DARK_BG = Color.parseColor("#121212");

    private enum IconShape {
        CIRCLE,
        SQUARE,
        RECTANGLE
    }

    private static class IconRenderPlan {
        final byte[] foregroundBytes;
        final byte[] customBackgroundBytes; // null -> koristi jednobojnu backgroundColor pozadinu
        final int backgroundColor;
        final float scaleRatio;
        final String summaryLog;

        IconRenderPlan(
                byte[] foregroundBytes,
                byte[] customBackgroundBytes,
                int backgroundColor,
                float scaleRatio,
                String summaryLog
        ) {
            this.foregroundBytes = foregroundBytes;
            this.customBackgroundBytes = customBackgroundBytes;
            this.backgroundColor = backgroundColor;
            this.scaleRatio = scaleRatio;
            this.summaryLog = summaryLog;
        }
    }

    private static class CircleAnalysis {
        final boolean isCircle;
        final boolean hasUniformEdge;
        final int edgeColor;
        final float edgeUniformityRatio;

        CircleAnalysis(boolean isCircle, boolean hasUniformEdge, int edgeColor, float edgeUniformityRatio) {
            this.isCircle = isCircle;
            this.hasUniformEdge = hasUniformEdge;
            this.edgeColor = edgeColor;
            this.edgeUniformityRatio = edgeUniformityRatio;
        }
    }

    private static final String FALLBACK_CONFIG =
            "const config = {\n" +
            "external: [],\n" +
            "startURL: \"\",\n" +
            "broAgent: \"\",\n" +
            "portrait: true,\n" +
            "screenOn: false,\n" +
            "allowZoom: false,\n" +
            "forceDark: false,\n" +
            "refreshOn: false,\n" +
            "scrollBar: true,\n" +
            "mobilView: true,\n" +
            "background: false\n" +
            "};";

    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private ValueCallback<Uri[]> uploadMessage;
    private volatile boolean buildCancelled = false;
    private volatile String lastEffectivePkg;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webview);
        webView.setBackgroundColor(Color.BLACK);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(true);

        webView.addJavascriptInterface(new WebAppInterface(this), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                executor.execute(() -> {
                    File activeApk = getCachedImportedApkIfExists();
                    sendDefaultConfigToUi(activeApk);
                    sendSkeletonPackageLengthToUi(activeApk);
                });
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(
                    WebView webView,
                    ValueCallback<Uri[]> filePathCallback,
                    FileChooserParams fileChooserParams
            ) {
                if (uploadMessage != null) {
                    uploadMessage.onReceiveValue(null);
                    uploadMessage = null;
                }
                uploadMessage = filePathCallback;

                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("image/*");

                try {
                    startActivityForResult(intent, FILE_CHOOSER_RESULT_CODE);
                } catch (ActivityNotFoundException e) {
                    uploadMessage = null;
                    showAlert("Error", "No file picker application found.");
                    return false;
                }
                return true;
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent intent) {
        super.onActivityResult(requestCode, resultCode, intent);
        if (requestCode == FILE_CHOOSER_RESULT_CODE) {
            if (uploadMessage == null) return;
            Uri[] results = null;
            if (resultCode == RESULT_OK && intent != null && intent.getDataString() != null) {
                results = new Uri[]{Uri.parse(intent.getDataString())};
            }
            uploadMessage.onReceiveValue(results);
            uploadMessage = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        buildCancelled = true;
        executor.shutdownNow();
    }

    private File getCachedImportedApkIfExists() {
        File importedFile = new File(getCacheDir(), CACHED_IMPORTED_APK_NAME);
        return importedFile.exists() ? importedFile : null;
    }

    private void sendDefaultConfigToUi(File customApkFile) {
        String content = readDefaultConfigContent(customApkFile);
        String encoded = Base64.encodeToString(content.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        mainHandler.post(() -> webView.evaluateJavascript(
                "setDefaultConfigContent(decodeURIComponent(escape(atob('" + encoded + "'))));",
                null
        ));
    }

    private void sendSkeletonPackageLengthToUi(File customApkFile) {
        try {
            String detectedPkg = extractPackageNameFromApk(customApkFile);
            byte[] manifestBytes = readManifestBytesFromApk(customApkFile);
            String detectedLabel = detectCurrentLabel(manifestBytes);
            int labelLen = (detectedLabel != null && !detectedLabel.isEmpty()) ? detectedLabel.length() : 0;

            if (detectedPkg != null && !detectedPkg.isEmpty()) {
                String encodedPkg = Base64.encodeToString(detectedPkg.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                mainHandler.post(() -> webView.evaluateJavascript(
                        "setApkMetadata(" + labelLen + ", decodeURIComponent(escape(atob('" + encodedPkg + "'))));",
                        null
                ));
            }
        } catch (Exception ignored) {
        }
    }

    private String extractPackageNameFromApk(File customApkFile) throws IOException {
        byte[] manifestBytes = readManifestBytesFromApk(customApkFile);
        if (manifestBytes == null || manifestBytes.length == 0) return null;

        String[] candidates = new String[]{
                new String(manifestBytes, StandardCharsets.UTF_16LE),
                new String(manifestBytes, StandardCharsets.UTF_8)
        };

        for (String text : candidates) {
            Matcher mPerm = Pattern.compile("([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+)\\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
                    .matcher(text);
            if (mPerm.find()) return mPerm.group(1);

            Matcher mAuth = Pattern.compile("([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+)\\.androidx-startup")
                    .matcher(text);
            if (mAuth.find()) return mAuth.group(1);
        }
        return null;
    }

    private String detectCurrentLabel(byte[] manifestBytes) {
        if (manifestBytes == null || manifestBytes.length == 0) return null;

        String utf16 = new String(manifestBytes, StandardCharsets.UTF_16LE);
        String found16 = extractPrefixedToken(utf16, "dowpcnso");
        if (found16 != null && !found16.isEmpty()) return found16;

        String utf8 = new String(manifestBytes, StandardCharsets.UTF_8);
        String found8 = extractPrefixedToken(utf8, "dowpcnso");
        if (found8 != null && !found8.isEmpty()) return found8;

        return null;
    }

    private String extractPrefixedToken(String text, String prefix) {
        int start = text.indexOf(prefix);
        if (start < 0) return null;

        int end = start + prefix.length();
        while (end < text.length()) {
            char c = text.charAt(end);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                end++;
            } else {
                break;
            }
        }
        return text.substring(start, end);
    }

    private byte[] readManifestBytesFromApk(File customApkFile) throws IOException {
        if (customApkFile != null && customApkFile.exists()) {
            try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(customApkFile)))) {
                return readManifestEntry(zis);
            }
        } else {
            try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(getAssets().open(SKELETON_ASSET_NAME)))) {
                return readManifestEntry(zis);
            }
        }
    }

    private byte[] readManifestEntry(ZipInputStream zis) throws IOException {
        ZipEntry entry;
        while ((entry = zis.getNextEntry()) != null) {
            if ("AndroidManifest.xml".equals(entry.getName())) {
                byte[] data = readStreamToBytes(zis);
                zis.closeEntry();
                return data;
            }
            zis.closeEntry();
        }
        return null;
    }

    private String readDefaultConfigContent(File customApkFile) {
        String apkConfig = readConfigEntryFromApk(customApkFile);
        if (apkConfig != null && !apkConfig.trim().isEmpty()) {
            return apkConfig;
        }
        try (InputStream is = getAssets().open("appConfig.js")) {
            return readStreamToString(is);
        } catch (IOException ignored) {
            return FALLBACK_CONFIG;
        }
    }

    private String readConfigEntryFromApk(File customApkFile) {
        try {
            if (customApkFile != null && customApkFile.exists()) {
                try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(customApkFile)))) {
                    return readConfigEntry(zis);
                }
            } else {
                try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(getAssets().open(SKELETON_ASSET_NAME)))) {
                    return readConfigEntry(zis);
                }
            }
        } catch (IOException ignored) {
            return null;
        }
    }

    private String readConfigEntry(ZipInputStream zis) throws IOException {
        ZipEntry entry;
        while ((entry = zis.getNextEntry()) != null) {
            if ("assets/appConfig.js".equals(entry.getName())) {
                byte[] data = readStreamToBytes(zis);
                zis.closeEntry();
                return new String(data, StandardCharsets.UTF_8);
            }
            zis.closeEntry();
        }
        return null;
    }

    private String fitToExactUtf8Bytes(String input, String reference, char padChar) {
        if (input == null || reference == null || reference.isEmpty()) return input;
        byte[] targetUtf8 = reference.getBytes(StandardCharsets.UTF_8);
        int targetLen = targetUtf8.length;

        StringBuilder sb = new StringBuilder();
        int currentBytes = 0;

        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            int chBytes = String.valueOf(ch).getBytes(StandardCharsets.UTF_8).length;
            if (currentBytes + chBytes > targetLen) break;
            sb.append(ch);
            currentBytes += chBytes;
        }

        String padStr = String.valueOf(padChar);
        int padBytes = padStr.getBytes(StandardCharsets.UTF_8).length;
        while (currentBytes + padBytes <= targetLen) {
            sb.append(padChar);
            currentBytes += padBytes;
        }

        return sb.toString();
    }

    private void buildLocalApkWithArsclibAndSign(
            String appName,
            String packageName,
            String iconBase64,
            String startUrl,
            String configContent,
            String sdkMin,
            String sdkMax,
            String importedApkBase64
    ) {
        buildCancelled = false;
        try {
            if (packageName == null || !packageName.matches("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")) {
                throw new IllegalArgumentException("Invalid package name (e.g. com.example.myapp).");
            }

            String cleanLabel = appName != null ? appName.trim() : "";

            File workDir = new File(getCacheDir(), "local_build");
            if (workDir.exists()) deleteRecursive(workDir);
            //noinspection ResultOfMethodCallIgnored
            workDir.mkdirs();

            File sourceApk = prepareSourceApkFile(workDir, importedApkBase64);
            File rawPackagedApk = new File(workDir, "raw_packaged.apk");
            File signedOutApk = getOutputApkFile();

            String oldPackage = extractPackageNameFromApk(sourceApk);
            byte[] originalManifest = readManifestBytesFromApk(sourceApk);
            String currentLabel = detectCurrentLabel(originalManifest);

            String effectivePkg = packageName;
            if (oldPackage != null && !oldPackage.isEmpty()) {
                int targetLen = oldPackage.getBytes(StandardCharsets.UTF_8).length;
                String cleanBase = packageName.replaceAll("_+$", "");
                if (cleanBase.isEmpty()) {
                    cleanBase = packageName;
                }

                String withSep = cleanBase + "_";
                StringBuilder sb = new StringBuilder();

                for (int i = 0; i < withSep.length() && sb.length() < targetLen; i++) {
                    sb.append(withSep.charAt(i));
                }
                while (sb.length() < targetLen) {
                    sb.append('x');
                }

                if (sb.length() > cleanBase.length() + 1) {
                    int lastIdx = sb.length() - 1;
                    char nextEnd = (lastEffectivePkg != null && lastEffectivePkg.length() == sb.length()
                            && lastEffectivePkg.charAt(lastIdx) == 'x') ? '_' : 'x';
                    sb.setCharAt(lastIdx, nextEnd);
                }

                effectivePkg = sb.toString();
                lastEffectivePkg = effectivePkg;
            }

            String effectiveLabel = cleanLabel;
            if (!cleanLabel.isEmpty() && currentLabel != null && !currentLabel.isEmpty()) {
                effectiveLabel = fitToExactUtf8Bytes(cleanLabel, currentLabel, ' ');
            }

            int parsedMinSdk = parseSdkOrDefault(sdkMin, -1);
            int parsedTargetSdk = parseSdkOrDefault(sdkMax, -1);

            if (buildCancelled) return;

            byte[] rawIconBytes = decodeRawIconBytes(iconBase64);
            IconRenderPlan iconPlan = createIconRenderPlan(rawIconBytes);
            if (iconPlan != null && iconPlan.summaryLog != null) {
                logToUi(iconPlan.summaryLog);
            }

            byte[] mipmapIconBytes = iconPlan != null ? iconPlan.foregroundBytes : null;
            byte[] logoIconBytes = iconPlan != null ? iconPlan.foregroundBytes : null;
            int bgColor = iconPlan != null ? iconPlan.backgroundColor : DEFAULT_BG_COLOR;
            byte[] backIconBytes = (iconPlan != null && iconPlan.customBackgroundBytes != null)
                    ? iconPlan.customBackgroundBytes
                    : renderBackgroundForCanvas(bgColor);
            byte[] configBytes = buildFinalConfigBytes(configContent, startUrl, sourceApk);

            logToUi("[INFO] Updating AndroidManifest.xml, appConfig.js and icons..");
            updateZipEntries(
                    sourceApk,
                    rawPackagedApk,
                    configBytes,
                    mipmapIconBytes,
                    logoIconBytes,
                    backIconBytes,
                    oldPackage,
                    effectivePkg,
                    currentLabel,
                    effectiveLabel,
                    parsedMinSdk,
                    parsedTargetSdk
            );

            if (buildCancelled) return;

            logToUi("[INFO] Signing APK (V1 + V2 + V3) with Google ApkSigner..");
            int minSdkInt = Math.max(24, parsedMinSdk > 0 ? parsedMinSdk : 24);
            signApkWithGoogleApksig(rawPackagedApk, signedOutApk, minSdkInt);

            logToUi("[SUCCESS] Signed APK ready (" + signedOutApk.length() + " bytes): " + signedOutApk.getAbsolutePath());
            setReadyUi();
        } catch (Exception e) {
            if (buildCancelled) {
                logToUi("[INFO] Build cancelled.");
                return;
            }
            Log.e(TAG, "Build/Sign failed", e);
            setErrorUi(buildDetailedErrorMessage(e));
        }
    }

    private IconRenderPlan createIconRenderPlan(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return null;
        }

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPremultiplied = true;
        Bitmap decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
        if (decoded == null || decoded.isRecycled() || decoded.getWidth() <= 0 || decoded.getHeight() <= 0) {
            if (decoded != null && !decoded.isRecycled()) decoded.recycle();
            return new IconRenderPlan(
                    raw,
                    null,
                    FALLBACK_DARK_BG,
                    SAFE_NON_UNIFORM_SOLID_RATIO,
                    "[WARN] Icon decode fallback, keeping raw bytes."
            );
        }

        Bitmap firstTrimmed = null;
        Bitmap candidateCircle = null;

        try {
            boolean sureTransparentWhole = isSurelyTransparentWholeImage(decoded);

            // 1. Prvi trim: odsecanje viška providnih ivica
            Rect firstBounds = findAlphaBounds(decoded, ALPHA_SOFT_TRIM_THRESHOLD);
            firstTrimmed = cropSafe(decoded, firstBounds);
            Bitmap workingBitmap = firstTrimmed;

            int fw = workingBitmap.getWidth();
            int fh = workingBitmap.getHeight();
            float aspect = (float) Math.max(fw, fh) / Math.max(1, Math.min(fw, fh));

            IconShape shape;
            BorderCheckResult borderResult = new BorderCheckResult(false, DEFAULT_BG_COLOR, 0f);
            boolean isSparseElement = sureTransparentWhole;
            boolean matchedCircle = false;
            boolean circleHasUniformEdge = false;

            // 2. Provera kruga po spoljašnjoj konturi i spoljnom prstenu (unutrašnjost može imati rupe/tekst/znak)
            Rect secondBounds = findAlphaBounds(workingBitmap, ALPHA_SOLID_TRIM_THRESHOLD);
            if (secondBounds != null && secondBounds.width() >= 16 && secondBounds.height() >= 16) {
                candidateCircle = cropSafe(workingBitmap, secondBounds);
                CircleAnalysis circleAnalysis = analyzeCircleByOuterEdge(candidateCircle);
                if (circleAnalysis.isCircle) {
                    matchedCircle = true;
                    circleHasUniformEdge = circleAnalysis.hasUniformEdge;
                    shape = IconShape.CIRCLE;
                    workingBitmap = candidateCircle;
                    isSparseElement = false;
                    borderResult = new BorderCheckResult(
                            circleAnalysis.hasUniformEdge,
                            circleAnalysis.edgeColor,
                            circleAnalysis.edgeUniformityRatio
                    );
                } else {
                    shape = (aspect <= 1.15f) ? IconShape.SQUARE : IconShape.RECTANGLE;
                }
            } else {
                shape = (aspect <= 1.15f) ? IconShape.SQUARE : IconShape.RECTANGLE;
            }

            // 3. Ako nije prepoznat kao krug po ivici, primenjujemo standardne provere
            if (!matchedCircle) {
                if (sureTransparentWhole) {
                    shape = (aspect <= 1.15f) ? IconShape.SQUARE : IconShape.RECTANGLE;
                    isSparseElement = true;
                } else if (!isSparseEdgeTransparentElement(workingBitmap) && hasSolidEdgeCoverage(workingBitmap, 0.15f)) {
                    shape = (aspect <= 1.15f) ? IconShape.SQUARE : IconShape.RECTANGLE;
                    isSparseElement = false;
                    borderResult = measureUniformBorder(workingBitmap);
                } else {
                    shape = (aspect <= 1.15f) ? IconShape.SQUARE : IconShape.RECTANGLE;
                    isSparseElement = isSparseEdgeTransparentElement(workingBitmap);
                }
            }

            boolean uniformBorder = borderResult.uniform;
            int chosenBg;
            byte[] customBgBytes = null;
            float chosenRatio;
            String extraInfo = "";

            boolean isSquareOrRectangle = !matchedCircle && (shape == IconShape.SQUARE || shape == IconShape.RECTANGLE);

            if (matchedCircle && circleHasUniformEdge) {
                // Krug sa ujednačenom bojom spoljašnje ivice: pozadina iste boje, bez razvlačenja ivica
                chosenBg = borderResult.color;
                customBgBytes = null;
                chosenRatio = SAFE_UNIFORM_RATIO;
                extraInfo = " | circle uniform outer ring -> matching solid bg";
            } else if (isSparseElement) {
                chosenBg = chooseContrastBackdrop(workingBitmap);
                customBgBytes = null;
                chosenRatio = SAFE_ELEMENT_RATIO;
                extraInfo = sureTransparentWhole
                        ? " | sure transparent whole image -> contrast bg"
                        : " | transparent element -> contrast bg";
            } else if (uniformBorder) {
                chosenBg = borderResult.color;
                customBgBytes = null;
                chosenRatio = SAFE_UNIFORM_RATIO;
                extraInfo = " | uniform border -> solid edge color";
            } else if (isSquareOrRectangle) {
                chosenBg = chooseSolidBackdropForCircleOrFallback(workingBitmap);
                chosenRatio = SAFE_NON_UNIFORM_RATIO;
                customBgBytes = renderStretchedEdgeBackdrop(workingBitmap, chosenBg);
                extraInfo = " | non-uniform -> stretched edges (" + shape.name() + ")";
            } else {
                chosenBg = chooseSolidBackdropForCircleOrFallback(workingBitmap);
                chosenRatio = SAFE_NON_UNIFORM_SOLID_RATIO;
                String tone = (chosenBg == FALLBACK_DARK_BG) ? "dark" : "light";
                extraInfo = " | non-uniform -> solid " + tone + " bg (" + shape.name() + ")";
            }

            byte[] fgBytes = renderForegroundFromBitmap(workingBitmap, chosenRatio);

            String logLine = String.format(
                    Locale.US,
                    "[INFO] Icon shape: %s | border uniform: %s (%.0f%%)%s | ratio: %.2f",
                    shape.name(),
                    uniformBorder ? "YES" : "NO",
                    borderResult.matchRatio * 100f,
                    extraInfo,
                    chosenRatio
            );

            return new IconRenderPlan(fgBytes, customBgBytes, chosenBg, chosenRatio, logLine);
        } finally {
            if (candidateCircle != null && candidateCircle != decoded && candidateCircle != firstTrimmed && !candidateCircle.isRecycled()) {
                candidateCircle.recycle();
            }
            if (firstTrimmed != null && firstTrimmed != decoded && !firstTrimmed.isRecycled()) {
                firstTrimmed.recycle();
            }
            if (!decoded.isRecycled()) {
                decoded.recycle();
            }
        }
    }

    private CircleAnalysis analyzeCircleByOuterEdge(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) {
            return new CircleAnalysis(false, false, DEFAULT_BG_COLOR, 0f);
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 16 || h < 16) {
            return new CircleAnalysis(false, false, DEFAULT_BG_COLOR, 0f);
        }

        // 1. Mora biti približno 1:1 (bez jajastih/elipsastih oblika)
        float aspect = (float) Math.max(w, h) / Math.min(w, h);
        if (aspect > CIRCLE_MAX_ASPECT) {
            return new CircleAnalysis(false, false, DEFAULT_BG_COLOR, 0f);
        }

        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        float cx = (w - 1) / 2f;
        float cy = (h - 1) / 2f;
        float expectedR = Math.min(w, h) / 2f;

        // 2. Provera da van kruga nema nikakvih kvačica/repova (npr. Messenger oblačić)
        float outerLimitSq = (expectedR * 1.03f) * (expectedR * 1.03f);
        int outsideTotal = 0;
        int outsideSolid = 0;

        for (int y = 0; y < h; y++) {
            float dy = y - cy;
            for (int x = 0; x < w; x++) {
                float dx = x - cx;
                if (dx * dx + dy * dy > outerLimitSq) {
                    outsideTotal++;
                    int alpha = (pixels[y * w + x] >>> 24) & 0xFF;
                    if (alpha >= ALPHA_SOLID_TRIM_THRESHOLD) {
                        outsideSolid++;
                    }
                }
            }
        }

        float outerSpill = outsideTotal > 0 ? (float) outsideSolid / outsideTotal : 0f;
        if (outerSpill > CIRCLE_MAX_OUTER_SPILL) {
            return new CircleAnalysis(false, false, DEFAULT_BG_COLOR, 0f);
        }

        // 3. Radijalna provera spoljašnje ivice na 120 uglova (na svaka 3 stepena)
        // Gleda se samo spoljašnji rub -> rupe, slova i simboli u sredini ne smetaju
        int angles = 120;
        float[] outerRadii = new float[angles];
        int hitCount = 0;
        float sumR = 0f;
        int maxSearchStep = Math.round(expectedR) + 1;
        int minInnerStep = Math.max(1, Math.round(expectedR * 0.75f));

        for (int i = 0; i < angles; i++) {
            double rad = Math.toRadians(i * (360.0 / angles));
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);

            float foundR = -1f;
            for (int step = maxSearchStep; step >= minInnerStep; step--) {
                int pxX = Math.round((float) (cx + step * cos));
                int pxY = Math.round((float) (cy + step * sin));
                if (pxX < 0 || pxX >= w || pxY < 0 || pxY >= h) continue;

                int alpha = (pixels[pxY * w + pxX] >>> 24) & 0xFF;
                if (alpha >= ALPHA_SOLID_TRIM_THRESHOLD) {
                    foundR = step;
                    break;
                }
            }

            outerRadii[i] = foundR;
            if (foundR > 0f) {
                hitCount++;
                sumR += foundR;
            }
        }

        // Ako ima prekida na spoljnoj ivici (kao Thunderbird / Mozilla), hitCount pada
        float closedRatio = (float) hitCount / angles;
        if (closedRatio < CIRCLE_MIN_CLOSED_RAYS || hitCount == 0) {
            return new CircleAnalysis(false, false, DEFAULT_BG_COLOR, 0f);
        }

        float meanR = sumR / hitCount;
        int consistentAngles = 0;
        float maxDeviation = meanR * CIRCLE_MAX_RADIUS_DEVIATION;

        for (float r : outerRadii) {
            if (r > 0f && Math.abs(r - meanR) <= maxDeviation) {
                consistentAngles++;
            }
        }

        float shapeConsistency = (float) consistentAngles / hitCount;
        if (shapeConsistency < 0.94f) {
            return new CircleAnalysis(false, false, DEFAULT_BG_COLOR, 0f);
        }

        // 4. Uzorkovanje boje isključivo na spoljašnjem prstenu kruga (87% - 93% radijusa)
        List<Integer> ringSamples = new ArrayList<>();
        float[] ringFractions = new float[]{0.87f, 0.90f, 0.93f};

        for (int i = 0; i < angles; i++) {
            double rad = Math.toRadians(i * (360.0 / angles));
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);

            for (float frac : ringFractions) {
                float sampleR = meanR * frac;
                int pxX = Math.round((float) (cx + sampleR * cos));
                int pxY = Math.round((float) (cy + sampleR * sin));
                if (pxX >= 0 && pxX < w && pxY >= 0 && pxY < h) {
                    int px = pixels[pxY * w + pxX];
                    int alpha = (px >>> 24) & 0xFF;
                    if (alpha >= ALPHA_BORDER_SAMPLE_MIN) {
                        ringSamples.add(Color.rgb(Color.red(px), Color.green(px), Color.blue(px)));
                    }
                }
            }
        }

        if (ringSamples.size() < 30) {
            return new CircleAnalysis(true, false, DEFAULT_BG_COLOR, 0f);
        }

        int bestColor = ringSamples.get(0);
        int bestMatches = 0;
        int tolSq = CIRCLE_EDGE_COLOR_TOLERANCE * CIRCLE_EDGE_COLOR_TOLERANCE;

        for (int cand : ringSamples) {
            int r1 = Color.red(cand);
            int g1 = Color.green(cand);
            int b1 = Color.blue(cand);
            int matches = 0;

            for (int s : ringSamples) {
                int dr = r1 - Color.red(s);
                int dg = g1 - Color.green(s);
                int db = b1 - Color.blue(s);
                if (dr * dr + dg * dg + db * db <= tolSq) {
                    matches++;
                }
            }

            if (matches > bestMatches) {
                bestMatches = matches;
                bestColor = cand;
            }
        }

        float edgeUniformity = (float) bestMatches / ringSamples.size();
        boolean uniformEdge = edgeUniformity >= CIRCLE_EDGE_UNIFORM_MIN;

        return new CircleAnalysis(true, uniformEdge, bestColor, edgeUniformity);
    }

    private boolean isSurelyTransparentWholeImage(Bitmap rawBmp) {
        if (rawBmp == null || rawBmp.isRecycled()) return false;
        int w = rawBmp.getWidth();
        int h = rawBmp.getHeight();
        if (w < 4 || h < 4) return false;

        int[] pixels = new int[w * h];
        rawBmp.getPixels(pixels, 0, w, 0, 0, w, h);

        int totalTransparent = 0;
        for (int px : pixels) {
            if (((px >>> 24) & 0xFF) < 64) {
                totalTransparent++;
            }
        }
        float totalRatio = (float) totalTransparent / pixels.length;
        if (totalRatio < RAW_SURE_TRANSPARENT_MIN) {
            return false;
        }

        int edgeTransparent = 0;
        int edgeSamples = 0;
        int stepX = Math.max(1, w / 64);
        int stepY = Math.max(1, h / 64);

        for (int x = 0; x < w; x += stepX) {
            if (((pixels[x] >>> 24) & 0xFF) < 64) edgeTransparent++;
            if (((pixels[(h - 1) * w + x] >>> 24) & 0xFF) < 64) edgeTransparent++;
            edgeSamples += 2;
        }
        for (int y = 0; y < h; y += stepY) {
            if (((pixels[y * w] >>> 24) & 0xFF) < 64) edgeTransparent++;
            if (((pixels[y * w + (w - 1)] >>> 24) & 0xFF) < 64) edgeTransparent++;
            edgeSamples += 2;
        }

        float edgeRatio = edgeSamples > 0 ? (float) edgeTransparent / edgeSamples : 0f;
        return edgeRatio >= RAW_EDGE_TRANSPARENT_MIN;
    }

    private int chooseSolidBackdropForCircleOrFallback(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return FALLBACK_LIGHT_BG;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        long lumaSum = 0;
        int solidCount = 0;
        int sampledCount = 0;
        int step = Math.max(1, (w * h) / 4096);

        for (int i = 0; i < pixels.length; i += step) {
            sampledCount++;
            int px = pixels[i];
            int alpha = (px >>> 24) & 0xFF;
            if (alpha >= ALPHA_SOLID_LUMA_MIN) {
                double luma = 0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px);
                lumaSum += luma;
                solidCount++;
            }
        }

        if (solidCount == 0 || sampledCount == 0) {
            return FALLBACK_LIGHT_BG;
        }

        float solidRatio = (float) solidCount / sampledCount;
        double avgLuma = (double) lumaSum / solidCount;

        if (solidRatio <= THIN_STROKE_SOLID_RATIO_MAX && avgLuma >= THIN_STROKE_DARK_LUMA_MAX) {
            return FALLBACK_DARK_BG;
        }

        return avgLuma < SOLID_LUMA_DARK_THRESHOLD ? FALLBACK_DARK_BG : FALLBACK_LIGHT_BG;
    }

    private byte[] renderStretchedEdgeBackdrop(Bitmap src, int baseFallbackColor) {
        Bitmap bg = Bitmap.createBitmap(ADAPTIVE_CANVAS_SIZE, ADAPTIVE_CANVAS_SIZE, Bitmap.Config.ARGB_8888);
        if (src == null || src.isRecycled() || src.getWidth() <= 0 || src.getHeight() <= 0) {
            bg.eraseColor(baseFallbackColor);
            return bitmapToPngBytes(bg);
        }

        int w = src.getWidth();
        int h = src.getHeight();
        Canvas c = new Canvas(bg);

        c.drawColor(findFallbackEdgeColor(src, baseFallbackColor));

        int half = ADAPTIVE_CANVAS_SIZE / 2;

        Bitmap topStrip = Bitmap.createBitmap(src, 0, 0, w, 1);
        Bitmap topScaled = Bitmap.createScaledBitmap(topStrip, ADAPTIVE_CANVAS_SIZE, half, true);
        c.drawBitmap(topScaled, 0, 0, null);
        topStrip.recycle();
        topScaled.recycle();

        Bitmap bottomStrip = Bitmap.createBitmap(src, 0, h - 1, w, 1);
        Bitmap bottomScaled = Bitmap.createScaledBitmap(bottomStrip, ADAPTIVE_CANVAS_SIZE, ADAPTIVE_CANVAS_SIZE - half, true);
        c.drawBitmap(bottomScaled, 0, half, null);
        bottomStrip.recycle();
        bottomScaled.recycle();

        Bitmap leftStrip = Bitmap.createBitmap(src, 0, 0, 1, h);
        Bitmap leftScaled = Bitmap.createScaledBitmap(leftStrip, half, ADAPTIVE_CANVAS_SIZE, true);
        c.drawBitmap(leftScaled, 0, 0, null);
        leftStrip.recycle();
        leftScaled.recycle();

        Bitmap rightStrip = Bitmap.createBitmap(src, w - 1, 0, 1, h);
        Bitmap rightScaled = Bitmap.createScaledBitmap(rightStrip, ADAPTIVE_CANVAS_SIZE - half, ADAPTIVE_CANVAS_SIZE, true);
        c.drawBitmap(rightScaled, half, 0, null);
        rightStrip.recycle();
        rightScaled.recycle();

        return bitmapToPngBytes(bg);
    }

    private int findFallbackEdgeColor(Bitmap bmp, int defaultColor) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] candidates = {
                bmp.getPixel(0, 0),
                bmp.getPixel(w - 1, 0),
                bmp.getPixel(0, h - 1),
                bmp.getPixel(w - 1, h - 1),
                bmp.getPixel(w / 2, 0),
                bmp.getPixel(w / 2, h - 1),
                bmp.getPixel(0, h / 2),
                bmp.getPixel(w - 1, h / 2)
        };
        for (int px : candidates) {
            if (((px >>> 24) & 0xFF) >= 128) {
                return Color.rgb(Color.red(px), Color.green(px), Color.blue(px));
            }
        }
        return defaultColor;
    }

    private byte[] bitmapToPngBytes(Bitmap bmp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        bmp.recycle();
        return out.toByteArray();
    }

    private Rect findAlphaBounds(Bitmap bmp, int alphaThreshold) {
        if (bmp == null || bmp.isRecycled()) return null;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        int left = w, top = h, right = -1, bottom = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int alpha = (pixels[row + x] >>> 24) & 0xFF;
                if (alpha > alphaThreshold) {
                    if (x < left) left = x;
                    if (x > right) right = x;
                    if (y < top) top = y;
                    if (y > bottom) bottom = y;
                }
            }
        }

        if (right < left || bottom < top) {
            return new Rect(0, 0, w, h);
        }
        return new Rect(left, top, right + 1, bottom + 1);
    }

    private Bitmap cropSafe(Bitmap src, Rect bounds) {
        if (src == null || src.isRecycled() || bounds == null) return src;
        int x = Math.max(0, bounds.left);
        int y = Math.max(0, bounds.top);
        int w = Math.min(src.getWidth() - x, bounds.width());
        int h = Math.min(src.getHeight() - y, bounds.height());
        if (w <= 0 || h <= 0) return src;
        if (x == 0 && y == 0 && w == src.getWidth() && h == src.getHeight()) return src;
        return Bitmap.createBitmap(src, x, y, w, h);
    }

    private boolean hasSolidEdgeCoverage(Bitmap bmp, float minSolidRatio) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 2 || bmp.getHeight() < 2) {
            return false;
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        int stepX = Math.max(1, w / 64);
        int stepY = Math.max(1, h / 64);
        int total = 0;
        int solid = 0;

        for (int x = 0; x < w; x += stepX) {
            if (((pixels[x] >>> 24) & 0xFF) >= ALPHA_BORDER_SAMPLE_MIN) solid++;
            if (((pixels[(h - 1) * w + x] >>> 24) & 0xFF) >= ALPHA_BORDER_SAMPLE_MIN) solid++;
            total += 2;
        }
        for (int y = 0; y < h; y += stepY) {
            if (((pixels[y * w] >>> 24) & 0xFF) >= ALPHA_BORDER_SAMPLE_MIN) solid++;
            if (((pixels[y * w + (w - 1)] >>> 24) & 0xFF) >= ALPHA_BORDER_SAMPLE_MIN) solid++;
            total += 2;
        }

        return total > 0 && ((float) solid / total) >= minSolidRatio;
    }

    private static class BorderCheckResult {
        final boolean uniform;
        final int color;
        final float matchRatio;

        BorderCheckResult(boolean uniform, int color, float matchRatio) {
            this.uniform = uniform;
            this.color = color;
            this.matchRatio = matchRatio;
        }
    }

    private BorderCheckResult measureUniformBorder(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 2 || bmp.getHeight() < 2) {
            return new BorderCheckResult(false, DEFAULT_BG_COLOR, 0f);
        }

        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        int stepX = Math.max(1, w / 64);
        int stepY = Math.max(1, h / 64);
        List<Integer> samples = new ArrayList<>();

        for (int x = 0; x < w; x += stepX) {
            addSolidSample(samples, pixels[x]);
            addSolidSample(samples, pixels[(h - 1) * w + x]);
        }
        for (int y = 0; y < h; y += stepY) {
            addSolidSample(samples, pixels[y * w]);
            addSolidSample(samples, pixels[y * w + (w - 1)]);
        }

        if (samples.size() < 8) {
            return new BorderCheckResult(false, DEFAULT_BG_COLOR, 0f);
        }

        int bestColor = samples.get(0);
        int bestMatches = 0;
        int thresholdSq = BORDER_COLOR_TOLERANCE * BORDER_COLOR_TOLERANCE;

        for (int candidate : samples) {
            int r1 = Color.red(candidate);
            int g1 = Color.green(candidate);
            int b1 = Color.blue(candidate);
            int matches = 0;

            for (int s : samples) {
                int dr = r1 - Color.red(s);
                int dg = g1 - Color.green(s);
                int db = b1 - Color.blue(s);
                if (dr * dr + dg * dg + db * db <= thresholdSq) {
                    matches++;
                }
            }

            if (matches > bestMatches) {
                bestMatches = matches;
                bestColor = candidate;
            }
        }

        float ratio = (float) bestMatches / samples.size();
        return new BorderCheckResult(ratio >= BORDER_UNIFORM_THRESHOLD, bestColor, ratio);
    }

    private void addSolidSample(List<Integer> out, int px) {
        int alpha = (px >>> 24) & 0xFF;
        if (alpha >= ALPHA_BORDER_SAMPLE_MIN) {
            out.add(Color.rgb(Color.red(px), Color.green(px), Color.blue(px)));
        }
    }

    private boolean isSparseEdgeTransparentElement(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return false;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 4 || h < 4) return false;

        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        int transparentCount = 0;
        for (int px : pixels) {
            if (((px >>> 24) & 0xFF) < 64) {
                transparentCount++;
            }
        }
        float transparentRatio = (float) transparentCount / pixels.length;
        return transparentRatio >= ELEMENT_TRANSPARENT_MIN;
    }

    private int chooseContrastBackdrop(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return FALLBACK_LIGHT_BG;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        long sumLuma = 0;
        int count = 0;
        int sampledCount = 0;
        int step = Math.max(1, (w * h) / 4096);

        for (int i = 0; i < pixels.length; i += step) {
            sampledCount++;
            int px = pixels[i];
            int alpha = (px >>> 24) & 0xFF;
            if (alpha >= 128) {
                double luma = 0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px);
                sumLuma += luma;
                count++;
            }
        }

        if (count == 0 || sampledCount == 0) return FALLBACK_LIGHT_BG;
        float solidRatio = (float) count / sampledCount;
        double avgLuma = (double) sumLuma / count;

        if (solidRatio <= THIN_STROKE_SOLID_RATIO_MAX && avgLuma >= THIN_STROKE_DARK_LUMA_MAX) {
            return FALLBACK_DARK_BG;
        }

        return avgLuma > CONTRAST_LUMA_DARK_THRESHOLD ? FALLBACK_DARK_BG : FALLBACK_LIGHT_BG;
    }

    private byte[] renderBackgroundForCanvas(int color) {
        Bitmap bg = Bitmap.createBitmap(ADAPTIVE_CANVAS_SIZE, ADAPTIVE_CANVAS_SIZE, Bitmap.Config.ARGB_8888);
        bg.eraseColor(color);
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        bg.compress(Bitmap.CompressFormat.PNG, 100, pngOut);
        bg.recycle();
        return pngOut.toByteArray();
    }

    private byte[] renderForegroundFromBitmap(Bitmap bmp, float safeRatio) {
        if (bmp == null || bmp.isRecycled() || bmp.getWidth() <= 0 || bmp.getHeight() <= 0) return null;

        int origW = bmp.getWidth();
        int origH = bmp.getHeight();
        int maxOrig = Math.max(origW, origH);
        int minOrig = Math.min(origW, origH);

        float aspect = (minOrig > 0) ? ((float) maxOrig / minOrig) : 1f;
        float effectiveRatio = (aspect > 1.45f) ? Math.min(safeRatio, 0.58f) : safeRatio;
        int targetBox = Math.round(ADAPTIVE_CANVAS_SIZE * effectiveRatio);

        float scale = Math.min((float) targetBox / origW, (float) targetBox / origH);
        if (maxOrig <= 48 && aspect <= 1.35f) {
            int intMultiplier = Math.max(1, targetBox / Math.max(1, maxOrig));
            scale = intMultiplier;
        }

        int drawW = Math.max(1, Math.round(origW * scale));
        int drawH = Math.max(1, Math.round(origH * scale));
        boolean smooth = maxOrig > 48;

        Bitmap scaledBmp = (drawW == origW && drawH == origH)
                ? bmp
                : Bitmap.createScaledBitmap(bmp, drawW, drawH, smooth);

        int left = (ADAPTIVE_CANVAS_SIZE - drawW) / 2;
        int top = (ADAPTIVE_CANVAS_SIZE - drawH) / 2;

        Bitmap outCanvas = Bitmap.createBitmap(ADAPTIVE_CANVAS_SIZE, ADAPTIVE_CANVAS_SIZE, Bitmap.Config.ARGB_8888);
        outCanvas.eraseColor(Color.TRANSPARENT);
        Canvas finalCanvas = new Canvas(outCanvas);
        finalCanvas.drawBitmap(scaledBmp, left, top, null);

        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        outCanvas.compress(Bitmap.CompressFormat.PNG, 100, pngOut);

        if (scaledBmp != bmp && !scaledBmp.isRecycled()) scaledBmp.recycle();
        outCanvas.recycle();

        return pngOut.toByteArray();
    }

    private int parseSdkOrDefault(String sdkStr, int fallback) {
        if (sdkStr == null || sdkStr.trim().isEmpty()) return fallback;
        try {
            int val = Integer.parseInt(sdkStr.trim());
            return val > 0 ? val : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String buildDetailedErrorMessage(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable curr = e;
        while (curr != null) {
            if (sb.length() > 0) sb.append(" -> ");
            String m = curr.getMessage();
            sb.append(curr.getClass().getSimpleName());
            if (m != null && !m.trim().isEmpty()) sb.append(": ").append(m.trim());
            curr = curr.getCause();
        }
        return sb.toString();
    }

    private byte[] patchBinaryManifestFixedLength(
            byte[] manifestBytes,
            String oldPkg,
            String newPkg,
            String oldLabel,
            String newLabel,
            int minSdkOverride,
            int targetSdkOverride
    ) {
        if (manifestBytes == null) return null;
        byte[] out = manifestBytes.clone();

        if (oldPkg != null && newPkg != null && !oldPkg.isEmpty() && !newPkg.isEmpty() && !oldPkg.equals(newPkg)) {
            if (sameByteLengthsBothEncodings(oldPkg, newPkg)) {
                replaceStringBothEncodings(out, oldPkg, newPkg);

                String[] safeSuffixes = new String[]{
                        ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                        ".androidx-startup"
                };
                for (String suffix : safeSuffixes) {
                    replaceStringBothEncodings(out, oldPkg + suffix, newPkg + suffix);
                }

                replaceStringBothEncodings(out, newPkg + ".MainActivity", oldPkg + ".MainActivity");
                replaceStringBothEncodings(out, newPkg + ".MediaService", oldPkg + ".MediaService");
            } else {
                logToUi("[WARN] Package byte length mismatch, skipping package patch.");
            }
        }

        if (oldLabel != null && newLabel != null && !oldLabel.isEmpty() && !newLabel.isEmpty()) {
            if (sameByteLengthsBothEncodings(oldLabel, newLabel)) {
                int replacedCount = replaceStringBothEncodings(out, oldLabel, newLabel);
                logToUi("[INFO] Label replaced (" + replacedCount + " matches), len=" + oldLabel.length());
            } else {
                logToUi("[WARN] Label byte length mismatch: old=" + oldLabel.getBytes(StandardCharsets.UTF_8).length
                        + ", new=" + newLabel.getBytes(StandardCharsets.UTF_8).length);
            }
        } else {
            logToUi("[WARN] Label not found in manifest.");
        }

        if (minSdkOverride > 0) {
            int updatedMin = patchAxmlAttributeByName(out, "minSdkVersion", minSdkOverride);
            logToUi("[INFO] minSdkVersion updated (" + updatedMin + " attr) -> " + minSdkOverride);
        }

        if (targetSdkOverride > 0) {
            int updatedTarget = patchAxmlAttributeByName(out, "targetSdkVersion", targetSdkOverride);
            logToUi("[INFO] targetSdkVersion updated (" + updatedTarget + " attr) -> " + targetSdkOverride);
        }

        return out;
    }

    private int patchAxmlAttributeByName(byte[] axml, String attrName, int newSdkValue) {
        if (axml == null || axml.length < 36 || newSdkValue <= 0) return 0;

        int nameIndex = findStringPoolIndex(axml, attrName);
        if (nameIndex < 0) {
            logToUi("[WARN] String pool index not found for: " + attrName);
            return 0;
        }

        byte n0 = (byte) (nameIndex & 0xFF);
        byte n1 = (byte) ((nameIndex >>> 8) & 0xFF);
        byte n2 = (byte) ((nameIndex >>> 16) & 0xFF);
        byte n3 = (byte) ((nameIndex >>> 24) & 0xFF);

        int updated = 0;
        for (int i = 0; i <= axml.length - 20; i++) {
            if (axml[i + 4] == n0 && axml[i + 5] == n1 && axml[i + 6] == n2 && axml[i + 7] == n3) {
                int typedSize = (axml[i + 12] & 0xFF) | ((axml[i + 13] & 0xFF) << 8);
                if (typedSize == 8 && i + 19 < axml.length) {
                    axml[i + 12] = 0x08;
                    axml[i + 13] = 0x00;
                    axml[i + 14] = 0x00;
                    axml[i + 15] = 0x10;
                    axml[i + 16] = (byte) (newSdkValue & 0xFF);
                    axml[i + 17] = (byte) ((newSdkValue >>> 8) & 0xFF);
                    axml[i + 18] = (byte) ((newSdkValue >>> 16) & 0xFF);
                    axml[i + 19] = (byte) ((newSdkValue >>> 24) & 0xFF);
                    updated++;
                    i += 19;
                }
            }
        }
        return updated;
    }

    private int findStringPoolIndex(byte[] axml, String target) {
        for (int i = 0; i <= axml.length - 28; i++) {
            int chunkType = (axml[i] & 0xFF) | ((axml[i + 1] & 0xFF) << 8);
            if (chunkType == 0x0001) {
                int stringCount = readLeInt(axml, i + 8);
                int flags = readLeInt(axml, i + 16);
                int stringsStart = readLeInt(axml, i + 20);
                if (stringCount > 0 && stringCount < 10000 && stringsStart > 0 && i + stringsStart < axml.length) {
                    boolean isUtf8 = (flags & (1 << 8)) != 0;
                    int offsetsBase = i + 28;
                    int dataBase = i + stringsStart;

                    for (int idx = 0; idx < stringCount; idx++) {
                        int strOffset = readLeInt(axml, offsetsBase + idx * 4);
                        int pos = dataBase + strOffset;
                        String s = isUtf8 ? readAxmlUtf8String(axml, pos) : readAxmlUtf16String(axml, pos);
                        if (target.equals(s)) {
                            return idx;
                        }
                    }
                    break;
                }
            }
        }
        return -1;
    }

    private String readAxmlUtf16String(byte[] buf, int pos) {
        if (pos + 2 > buf.length) return null;
        int charLen = (buf[pos] & 0xFF) | ((buf[pos + 1] & 0xFF) << 8);
        int start = pos + 2;
        int byteLen = charLen * 2;
        if (start + byteLen > buf.length) return null;
        return new String(buf, start, byteLen, StandardCharsets.UTF_16LE);
    }

    private String readAxmlUtf8String(byte[] buf, int pos) {
        if (pos >= buf.length) return null;
        int p = pos;
        if ((buf[p] & 0x80) != 0) p += 2; else p += 1;
        if (p >= buf.length) return null;
        int utf8Len;
        if ((buf[p] & 0x80) != 0) {
            if (p + 1 >= buf.length) return null;
            utf8Len = ((buf[p] & 0x7F) << 8) | (buf[p + 1] & 0xFF);
            p += 2;
        } else {
            utf8Len = buf[p] & 0xFF;
            p += 1;
        }
        if (utf8Len < 0 || p + utf8Len > buf.length) return null;
        return new String(buf, p, utf8Len, StandardCharsets.UTF_8);
    }

    private int readLeInt(byte[] buf, int offset) {
        if (offset + 3 >= buf.length) return -1;
        return (buf[offset] & 0xFF)
                | ((buf[offset + 1] & 0xFF) << 8)
                | ((buf[offset + 2] & 0xFF) << 16)
                | ((buf[offset + 3] & 0xFF) << 24);
    }

    private boolean sameByteLengthsBothEncodings(String a, String b) {
        if (a == null || b == null) return false;
        byte[] aUtf8 = a.getBytes(StandardCharsets.UTF_8);
        byte[] bUtf8 = b.getBytes(StandardCharsets.UTF_8);
        byte[] aUtf16 = a.getBytes(StandardCharsets.UTF_16LE);
        byte[] bUtf16 = b.getBytes(StandardCharsets.UTF_16LE);
        return aUtf8.length == bUtf8.length && aUtf16.length == bUtf16.length;
    }

    private int replaceStringBothEncodings(byte[] data, String oldStr, String newStr) {
        if (oldStr == null || newStr == null || oldStr.isEmpty() || newStr.isEmpty()) return 0;
        int total = 0;

        byte[] oldUtf16 = oldStr.getBytes(StandardCharsets.UTF_16LE);
        byte[] newUtf16 = newStr.getBytes(StandardCharsets.UTF_16LE);
        if (oldUtf16.length == newUtf16.length) total += replaceByteSequence(data, oldUtf16, newUtf16);

        byte[] oldUtf8 = oldStr.getBytes(StandardCharsets.UTF_8);
        byte[] newUtf8 = newStr.getBytes(StandardCharsets.UTF_8);
        if (oldUtf8.length == newUtf8.length) total += replaceByteSequence(data, oldUtf8, newUtf8);

        return total;
    }

    private int replaceByteSequence(byte[] data, byte[] target, byte[] replacement) {
        if (target.length == 0 || target.length != replacement.length || data.length < target.length) return 0;
        int count = 0;
        for (int i = 0; i <= data.length - target.length; i++) {
            boolean match = true;
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                System.arraycopy(replacement, 0, data, i, replacement.length);
                count++;
                i += target.length - 1;
            }
        }
        return count;
    }

    private File prepareSourceApkFile(File workDir, String importedApkBase64) throws IOException {
        File outFile = new File(workDir, "source_skeleton.apk");
        if (importedApkBase64 != null && !importedApkBase64.isEmpty()) {
            byte[] bytes = Base64.decode(importedApkBase64, Base64.DEFAULT);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(bytes);
            }
            logToUi("[INFO] Using imported APK (" + bytes.length + " bytes).");
            return outFile;
        }

        try (InputStream is = getAssets().open(SKELETON_ASSET_NAME);
             FileOutputStream fos = new FileOutputStream(outFile)) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = is.read(buf)) != -1) fos.write(buf, 0, len);
        }
        logToUi("[INFO] Copied assets/" + SKELETON_ASSET_NAME + " to cache.");
        return outFile;
    }

    private byte[] decodeRawIconBytes(String iconBase64) {
        if (iconBase64 == null || iconBase64.trim().isEmpty()) return null;
        String trimmed = iconBase64.trim();

        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(trimmed);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                    return readStreamToBytes(in);
                }
            } catch (Exception e) {
                Log.w(TAG, "Failed to download icon URL in MainActivity", e);
                return null;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }

        String clean = trimmed.contains(",") ? trimmed.substring(trimmed.indexOf(",") + 1) : trimmed;
        try {
            return Base64.decode(clean, Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private byte[] buildFinalConfigBytes(String configContent, String startUrl, File sourceApk) {
        String cfg = (configContent != null && !configContent.trim().isEmpty())
                ? configContent
                : readDefaultConfigContent(sourceApk);
        if (startUrl != null && !startUrl.isEmpty()) {
            String escapedUrl = startUrl.replace("\\", "\\\\").replace("\"", "\\\"");
            cfg = cfg.replaceAll("(\\bstartURL\\s*:\\s*)([\"'])[^\"']*\\2", "$1\"" + escapedUrl + "\"");
        }
        return cfg.getBytes(StandardCharsets.UTF_8);
    }

    private static class CountingOutputStream extends FilterOutputStream {
        long bytesWritten = 0;

        CountingOutputStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            bytesWritten++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            bytesWritten += len;
        }
    }

    private void updateZipEntries(
            File inApk,
            File outApk,
            byte[] configBytes,
            byte[] mipmapIconBytes,
            byte[] logoIconBytes,
            byte[] backIconBytes,
            String oldPkg,
            String newPkg,
            String oldLabel,
            String newLabel,
            int minSdkOverride,
            int targetSdkOverride
    ) throws IOException {
        CountingOutputStream cos = new CountingOutputStream(new FileOutputStream(outApk));
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(inApk)));
             ZipOutputStream zos = new ZipOutputStream(cos)) {

            boolean wroteConfig = false;
            ZipEntry entry;

            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.US);

                if (name.startsWith("META-INF/") && (
                        lower.endsWith(".sf") || lower.endsWith(".rsa") || lower.endsWith(".dsa") || lower.endsWith(".ec")
                )) {
                    zis.closeEntry();
                    continue;
                }

                if (entry.isDirectory()) {
                    zos.putNextEntry(new ZipEntry(name));
                    zos.closeEntry();
                    zis.closeEntry();
                    continue;
                }

                byte[] entryBytes = readStreamToBytes(zis);

                if ("AndroidManifest.xml".equals(name)) {
                    entryBytes = patchBinaryManifestFixedLength(
                            entryBytes,
                            oldPkg,
                            newPkg,
                            oldLabel,
                            newLabel,
                            minSdkOverride,
                            targetSdkOverride
                    );
                }

                if ("assets/appConfig.js".equals(name)) {
                    writeEntryWithMethod(zos, cos, name, configBytes, ZipEntry.DEFLATED);
                    wroteConfig = true;
                    zis.closeEntry();
                    continue;
                }

                boolean isMipmapPng = name.startsWith("res/mipmap-") && lower.endsWith(".png");
                boolean isLogoPng = name.startsWith("res/drawable") && lower.endsWith(".png") && lower.contains("/logo");
                boolean isBackPng = name.startsWith("res/drawable") && lower.endsWith(".png") && lower.contains("/back");

                if (isMipmapPng && mipmapIconBytes != null) {
                    int method = (entry.getMethod() == ZipEntry.STORED) ? ZipEntry.STORED : ZipEntry.DEFLATED;
                    writeEntryWithMethod(zos, cos, name, mipmapIconBytes, method);
                    zis.closeEntry();
                    continue;
                }

                if (isLogoPng && logoIconBytes != null) {
                    int method = (entry.getMethod() == ZipEntry.STORED) ? ZipEntry.STORED : ZipEntry.DEFLATED;
                    writeEntryWithMethod(zos, cos, name, logoIconBytes, method);
                    zis.closeEntry();
                    continue;
                }

                if (isBackPng && backIconBytes != null) {
                    int method = (entry.getMethod() == ZipEntry.STORED) ? ZipEntry.STORED : ZipEntry.DEFLATED;
                    writeEntryWithMethod(zos, cos, name, backIconBytes, method);
                    zis.closeEntry();
                    continue;
                }

                int method = (entry.getMethod() == ZipEntry.STORED || "resources.arsc".equals(name) || lower.endsWith(".so"))
                        ? ZipEntry.STORED
                        : ZipEntry.DEFLATED;
                writeEntryWithMethod(zos, cos, name, entryBytes, method);
                zis.closeEntry();
            }

            if (!wroteConfig) {
                writeEntryWithMethod(zos, cos, "assets/appConfig.js", configBytes, ZipEntry.DEFLATED);
            }
        }
    }

    private void writeEntryWithMethod(
            ZipOutputStream zos,
            CountingOutputStream cos,
            String name,
            byte[] data,
            int method
    ) throws IOException {
        zos.flush();
        ZipEntry outEntry = new ZipEntry(name);
        if (method == ZipEntry.STORED) {
            CRC32 crc = new CRC32();
            crc.update(data);
            outEntry.setMethod(ZipEntry.STORED);
            outEntry.setSize(data.length);
            outEntry.setCompressedSize(data.length);
            outEntry.setCrc(crc.getValue());

            long headerSize = 30L + name.getBytes(StandardCharsets.UTF_8).length;
            long currentOffset = cos.bytesWritten + headerSize;
            int remainder = (int) (currentOffset % 4L);
            if (remainder != 0) {
                int padLen = 4 - remainder;
                outEntry.setExtra(new byte[padLen]);
            }
        } else {
            outEntry.setMethod(ZipEntry.DEFLATED);
        }
        zos.putNextEntry(outEntry);
        zos.write(data);
        zos.closeEntry();
    }

    private void signApkWithGoogleApksig(File inputApk, File outputApk, int minSdkVersion) throws Exception {
        if (outputApk.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outputApk.delete();
        }

        SignerCredentials creds = getOrCreateSignerCredentials();

        ApkSigner.SignerConfig signerConfig = new ApkSigner.SignerConfig.Builder(
                "ssb_signer", creds.privateKey, Collections.singletonList(creds.certificate))
                .build();

        try {
            new ApkSigner.Builder(Collections.singletonList(signerConfig))
                    .setInputApk(inputApk)
                    .setOutputApk(outputApk)
                    .setMinSdkVersion(minSdkVersion)
                    .setV1SigningEnabled(true)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .build()
                    .sign();
        } catch (Exception e) {
            Log.e(TAG, "ApkSigner failed", e);
            logToUi("[ERROR] ApkSigner failed: " + buildDetailedErrorMessage(e));
            throw e;
        }
    }

    private static class SignerCredentials {
        final PrivateKey privateKey;
        final X509Certificate certificate;

        SignerCredentials(PrivateKey privateKey, X509Certificate certificate) {
            this.privateKey = privateKey;
            this.certificate = certificate;
        }
    }

    private SignerCredentials getOrCreateSignerCredentials() throws Exception {
        File keyFile = new File(getFilesDir(), KEY_FILE_NAME);
        File certFile = new File(getFilesDir(), CERT_FILE_NAME);

        if (keyFile.exists() && certFile.exists()) {
            try {
                byte[] keyBytes = readStreamToBytes(new FileInputStream(keyFile));
                byte[] certBytes = readStreamToBytes(new FileInputStream(certFile));
                PrivateKey privateKey = KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
                X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(certBytes));
                cert.checkValidity(new Date());
                return new SignerCredentials(privateKey, cert);
            } catch (Exception e) {
                Log.w(TAG, "Cached signer credentials invalid, regenerating", e);
                //noinspection ResultOfMethodCallIgnored
                keyFile.delete();
                //noinspection ResultOfMethodCallIgnored
                certFile.delete();
            }
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair keyPair = kpg.generateKeyPair();
        X509Certificate cert = generateSelfSignedCert(keyPair);

        try (FileOutputStream fos = new FileOutputStream(keyFile)) {
            fos.write(keyPair.getPrivate().getEncoded());
        }
        try (FileOutputStream fos = new FileOutputStream(certFile)) {
            fos.write(cert.getEncoded());
        }

        return new SignerCredentials(keyPair.getPrivate(), cert);
    }

    private X509Certificate generateSelfSignedCert(KeyPair keyPair) throws Exception {
        long nowMs = System.currentTimeMillis();
        Date notBefore = new Date(nowMs - 24L * 60 * 60 * 1000);
        Date notAfter = new Date(nowMs + 50L * 365 * 24 * 60 * 60 * 1000);
        BigInteger serial = BigInteger.valueOf(Math.abs(nowMs));

        byte[] sigAlgId = derSequence(
                derOid(new int[]{1, 2, 840, 113549, 1, 1, 11}),
                derNull()
        );
        byte[] cnOid = derOid(new int[]{2, 5, 4, 3});
        byte[] name = derSequence(derSet(derSequence(cnOid, derUtf8String("SSB Local Signer"))));
        byte[] validity = derSequence(derUtcTime(notBefore), derUtcTime(notAfter));
        byte[] subjectPublicKeyInfo = keyPair.getPublic().getEncoded();
        byte[] version = derContextTag(0, derInteger(BigInteger.valueOf(2)));

        byte[] tbsCertificate = derSequence(
                version,
                derInteger(serial),
                sigAlgId,
                name,
                validity,
                name,
                subjectPublicKeyInfo
        );

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(keyPair.getPrivate());
        sig.update(tbsCertificate);
        byte[] signatureBytes = sig.sign();

        byte[] certDer = derSequence(
                tbsCertificate,
                sigAlgId,
                derBitString(signatureBytes)
        );

        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
    }

    private static byte[] derSequence(byte[]... items) throws IOException {
        return derWrap(0x30, concatBytes(items));
    }

    private static byte[] derSet(byte[]... items) throws IOException {
        return derWrap(0x31, concatBytes(items));
    }

    private static byte[] derContextTag(int tagNumber, byte[] content) throws IOException {
        return derWrap(0xA0 | (tagNumber & 0x1F), content);
    }

    private static byte[] derNull() {
        return new byte[]{0x05, 0x00};
    }

    private static byte[] derInteger(BigInteger val) throws IOException {
        return derWrap(0x02, val.toByteArray());
    }

    private static byte[] derUtf8String(String s) throws IOException {
        return derWrap(0x0C, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derUtcTime(Date date) throws IOException {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return derWrap(0x18, sdf.format(date).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derBitString(byte[] data) throws IOException {
        byte[] withUnusedBits = new byte[data.length + 1];
        withUnusedBits[0] = 0x00;
        System.arraycopy(data, 0, withUnusedBits, 1, data.length);
        return derWrap(0x03, withUnusedBits);
    }

    private static byte[] derOid(int[] arcs) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            writeBase128(out, arcs[i]);
        }
        return derWrap(0x06, out.toByteArray());
    }

    private static void writeBase128(ByteArrayOutputStream out, int value) {
        if (value < 128) {
            out.write(value);
            return;
        }
        byte[] tmp = new byte[5];
        int idx = tmp.length - 1;
        tmp[idx] = (byte) (value & 0x7F);
        value >>>= 7;
        while (value > 0) {
            idx--;
            tmp[idx] = (byte) (0x80 | (value & 0x7F));
            value >>>= 7;
        }
        out.write(tmp, idx, tmp.length - idx);
    }

    private static byte[] derWrap(int tag, byte[] content) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 128) {
            out.write(len);
        } else {
            byte[] lenBytes = new byte[4];
            int pos = 3;
            int temp = len;
            while (temp > 0) {
                lenBytes[pos--] = (byte) (temp & 0xFF);
                temp >>>= 8;
            }
            int numOctets = 3 - pos;
            out.write(0x80 | numOctets);
            out.write(lenBytes, pos + 1, numOctets);
        }
        out.write(content);
        return out.toByteArray();
    }

    private static byte[] concatBytes(byte[]... arrays) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] a : arrays) {
            if (a != null) out.write(a);
        }
        return out.toByteArray();
    }

    private byte[] readStreamToBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int len;
        while ((len = in.read(buf)) != -1) {
            out.write(buf, 0, len);
        }
        return out.toByteArray();
    }

    private File getOutputApkFile() {
        File outDir = getExternalFilesDir(null);
        if (outDir != null && !outDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outDir.mkdirs();
        }
        return new File(outDir, "output-signed.apk");
    }

    private void promptInstall() {
        File apkFile = getOutputApkFile();
        if (!apkFile.exists()) {
            showAlert("Error", "Signed APK file not found!");
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!getPackageManager().canRequestPackageInstalls()) {
                showAlert("Permission required", "Enable install unknown apps permission for this app.");
                Uri settingsUri = Uri.parse("package:" + getPackageName());
                Intent settingsIntent = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settingsUri);
                startActivity(settingsIntent);
                return;
            }
        }

        Intent intent = new Intent(Intent.ACTION_VIEW);
        Uri apkUri;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            apkUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", apkFile);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            apkUri = Uri.fromFile(apkFile);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    private String readStreamToString(InputStream is) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    private void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private void logToUi(String message) {
        mainHandler.post(() -> {
            String escaped = message
                    .replace("\\", "\\\\")
                    .replace("'", "\\'")
                    .replace("\n", "\\n");
            webView.evaluateJavascript("appendLog('" + escaped + "');", null);
        });
    }

    private void setReadyUi() {
        mainHandler.post(() -> webView.evaluateJavascript("setAppReadyForInstall();", null));
    }

    private void setErrorUi(String errorMsg) {
        mainHandler.post(() -> {
            String escaped = errorMsg
                    .replace("\\", "\\\\")
                    .replace("'", "\\'")
                    .replace("\n", "\\n");
            webView.evaluateJavascript("setBuildError('" + escaped + "');", null);
        });
    }

    private void showAlert(String title, String message) {
        mainHandler.post(() -> new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show());
    }

    public class WebAppInterface {
        Context mContext;

        WebAppInterface(Context c) {
            mContext = c;
        }

        @JavascriptInterface
        public void requestDefaultConfig() {
            executor.execute(() -> {
                File activeApk = getCachedImportedApkIfExists();
                sendDefaultConfigToUi(activeApk);
                sendSkeletonPackageLengthToUi(activeApk);
            });
        }

        @JavascriptInterface
        public void inspectImportedApk(String importedApkBase64) {
            if (importedApkBase64 == null || importedApkBase64.trim().isEmpty()) return;
            executor.execute(() -> {
                try {
                    File importedFile = new File(getCacheDir(), CACHED_IMPORTED_APK_NAME);
                    byte[] bytes = Base64.decode(importedApkBase64.trim(), Base64.DEFAULT);
                    try (FileOutputStream fos = new FileOutputStream(importedFile)) {
                        fos.write(bytes);
                    }
                    logToUi("[INFO] Cached imported APK (" + bytes.length + " bytes).");
                    sendDefaultConfigToUi(importedFile);
                    sendSkeletonPackageLengthToUi(importedFile);
                } catch (Exception e) {
                    logToUi("[WARN] Failed to cache imported APK: " + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void reloadSkeletonMetadata() {
            buildCancelled = true;
            executor.execute(() -> {
                File cachedImported = new File(getCacheDir(), CACHED_IMPORTED_APK_NAME);
                if (cachedImported.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    cachedImported.delete();
                }
                sendDefaultConfigToUi(null);
                sendSkeletonPackageLengthToUi(null);
            });
        }

        @JavascriptInterface
        public void startCreatingApp(
                String appName,
                String packageName,
                String iconBase64,
                String startUrl,
                String configContent,
                String sdkMin,
                String sdkMax,
                String importedApkBase64
        ) {
            executor.execute(() -> buildLocalApkWithArsclibAndSign(
                    appName != null ? appName.trim() : "",
                    packageName != null ? packageName.trim() : "",
                    iconBase64 != null ? iconBase64.trim() : "",
                    startUrl != null ? startUrl.trim() : "",
                    configContent != null ? configContent : "",
                    sdkMin != null ? sdkMin.trim() : "",
                    sdkMax != null ? sdkMax.trim() : "",
                    importedApkBase64 != null ? importedApkBase64.trim() : ""
            ));
        }

        @JavascriptInterface
        public void installApp() {
            mainHandler.post(() -> promptInstall());
        }

        @JavascriptInterface
        public void closeApp() {
            mainHandler.post(() -> finish());
        }
    }
}
