package typodev.keyboard;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lightweight GitHub Releases update checker for TypoDev Keyboard.
 * Automatically checks at most once every 12 hours when opening the app/settings
 * and supports manual "Check for Updates" from Settings -> About.
 */
public final class AppUpdateChecker
{
  public static final String GITHUB_RELEASES_API =
      "https://api.github.com/repos/ItsAsadullah/TypoDev/releases/latest";
  public static final String GITHUB_RELEASES_WEB =
      "https://github.com/ItsAsadullah/TypoDev/releases/latest";
  public static final String GITHUB_RELEASES_RAW_MANIFEST =
      "https://raw.githubusercontent.com/ItsAsadullah/TypoDev/master/releases/latest.json";
  private static final String GITHUB_TAG_PREFIX =
      "https://github.com/ItsAsadullah/TypoDev/releases/tag/";
  private static final String GITHUB_DOWNLOAD_PREFIX =
      "https://github.com/ItsAsadullah/TypoDev/releases/download/";

  private static final String PREF_LAST_CHECK_MS = "app_update_last_check_ms";
  private static final String PREF_SKIPPED_VERSION = "app_update_skipped_version";
  private static final long AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L; // 12 hours

  private static final ExecutorService _executor = Executors.newSingleThreadExecutor();
  private static final Handler _mainHandler = new Handler(Looper.getMainLooper());

  private AppUpdateChecker() {}

  public static final class ReleaseInfo
  {
    public final String version;
    public final String title;
    public final String notes;
    public final String downloadUrl;
    public final String releasePageUrl;

    public ReleaseInfo(String version, String title, String notes, String downloadUrl, String releasePageUrl)
    {
      this.version = version;
      this.title = title;
      this.notes = notes;
      this.downloadUrl = downloadUrl;
      this.releasePageUrl = releasePageUrl;
    }
  }

  public static String getCurrentVersionName(Context context)
  {
    if (context == null) return "2.1.10";
    try
    {
      PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
      if (info != null && info.versionName != null && !info.versionName.trim().isEmpty())
      {
        return normalizeVersion(info.versionName);
      }
    }
    catch (Throwable ignored) {}
    return "2.1.10";
  }

  public static String normalizeVersion(String raw)
  {
    if (raw == null) return "";
    String clean = raw.trim();
    if (clean.startsWith("v") || clean.startsWith("V"))
    {
      clean = clean.substring(1).trim();
    }
    int dash = clean.indexOf('-');
    if (dash > 0)
    {
      clean = clean.substring(0, dash).trim();
    }
    return clean;
  }

  public static boolean isNewerVersion(String remoteRaw, String currentRaw)
  {
    String remote = normalizeVersion(remoteRaw);
    String current = normalizeVersion(currentRaw);
    if (remote.isEmpty() || current.isEmpty()) return false;

    String[] rParts = remote.split("\\.");
    String[] cParts = current.split("\\.");
    int maxLen = Math.max(rParts.length, cParts.length);
    for (int i = 0; i < maxLen; i++)
    {
      int rVal = i < rParts.length ? parseDigits(rParts[i]) : 0;
      int cVal = i < cParts.length ? parseDigits(cParts[i]) : 0;
      if (rVal > cVal) return true;
      if (rVal < cVal) return false;
    }
    return false;
  }

  private static int parseDigits(String part)
  {
    if (part == null || part.isEmpty()) return 0;
    StringBuilder digits = new StringBuilder();
    for (int i = 0; i < part.length(); i++)
    {
      char c = part.charAt(i);
      if (Character.isDigit(c)) digits.append(c);
      else break;
    }
    if (digits.length() == 0) return 0;
    try
    {
      return Integer.parseInt(digits.toString());
    }
    catch (NumberFormatException e)
    {
      return 0;
    }
  }

  public static String buildDefaultApkUrl(String tagName)
  {
    if (tagName == null) return GITHUB_RELEASES_WEB;
    String cleanTag = tagName.trim();
    String ver = normalizeVersion(cleanTag);
    if (cleanTag.isEmpty() || ver.isEmpty()) return GITHUB_RELEASES_WEB;
    return GITHUB_DOWNLOAD_PREFIX + cleanTag + "/TypoDev-" + ver + "-release.apk";
  }

  public static ReleaseInfo parseReleaseFromRedirectUrl(String locationUrl)
  {
    if (locationUrl == null || locationUrl.trim().isEmpty()) return null;
    String clean = locationUrl.trim();
    int queryIdx = clean.indexOf('?');
    if (queryIdx >= 0) clean = clean.substring(0, queryIdx);
    int hashIdx = clean.indexOf('#');
    if (hashIdx >= 0) clean = clean.substring(0, hashIdx);
    while (clean.endsWith("/"))
    {
      clean = clean.substring(0, clean.length() - 1);
    }

    String marker = "/releases/tag/";
    int idx = clean.indexOf(marker);
    if (idx < 0) return null;
    String rawTag = clean.substring(idx + marker.length()).trim();
    int slashIdx = rawTag.indexOf('/');
    if (slashIdx >= 0) rawTag = rawTag.substring(0, slashIdx).trim();
    if (rawTag.isEmpty()) return null;

    String version = normalizeVersion(rawTag);
    if (version.isEmpty()) return null;

    String pageUrl = GITHUB_TAG_PREFIX + rawTag;
    String apkUrl = buildDefaultApkUrl(rawTag);
    return new ReleaseInfo(version, "TypoDev " + version, "", apkUrl, pageUrl);
  }

  public static ReleaseInfo selectBestRelease(ReleaseInfo a, ReleaseInfo b)
  {
    if (a == null) return b;
    if (b == null) return a;
    if (isNewerVersion(b.version, a.version)) return b;
    if (isNewerVersion(a.version, b.version)) return a;

    // Same version: merge richest title, notes, and direct APK URL.
    String title = pickRicherTitle(a.title, b.title, a.version);
    String notes = (b.notes != null && b.notes.length() > (a.notes != null ? a.notes.length() : 0))
        ? b.notes : (a.notes != null ? a.notes : "");
    String downloadUrl = pickBestDownloadUrl(a.downloadUrl, b.downloadUrl);
    String pageUrl = (a.releasePageUrl != null && !a.releasePageUrl.isEmpty()
        && !GITHUB_RELEASES_WEB.equals(a.releasePageUrl))
        ? a.releasePageUrl
        : (b.releasePageUrl != null && !b.releasePageUrl.isEmpty() ? b.releasePageUrl : GITHUB_RELEASES_WEB);
    return new ReleaseInfo(a.version, title, notes, downloadUrl, pageUrl);
  }

  private static String pickRicherTitle(String a, String b, String version)
  {
    String fallback = "TypoDev " + version;
    if (b != null && !b.trim().isEmpty() && !b.trim().equals(fallback) && !b.trim().equals("TypoDev v" + version))
    {
      return b.trim();
    }
    if (a != null && !a.trim().isEmpty()) return a.trim();
    if (b != null && !b.trim().isEmpty()) return b.trim();
    return fallback;
  }

  private static String pickBestDownloadUrl(String a, String b)
  {
    boolean aApk = a != null && a.toLowerCase(java.util.Locale.ROOT).endsWith(".apk");
    boolean bApk = b != null && b.toLowerCase(java.util.Locale.ROOT).endsWith(".apk");
    if (bApk) return b;
    if (aApk) return a;
    if (b != null && !b.isEmpty()) return b;
    if (a != null && !a.isEmpty()) return a;
    return GITHUB_RELEASES_WEB;
  }

  public static ReleaseInfo parseLatestReleaseJson(String jsonText)
  {
    if (jsonText == null || jsonText.trim().isEmpty()) return null;
    try
    {
      JSONObject obj = new JSONObject(jsonText);
      if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false))
      {
        return null;
      }
      String tagName = obj.optString("tag_name", "").trim();
      String version = normalizeVersion(tagName);
      if (version.isEmpty()) return null;

      String title = obj.optString("name", "").trim();
      if (title.isEmpty()) title = "TypoDev v" + version;

      String body = obj.optString("body", "").trim();
      String htmlUrl = obj.optString("html_url", "").trim();
      if (htmlUrl.isEmpty()) htmlUrl = GITHUB_TAG_PREFIX + tagName;

      String apkUrl = obj.optString("download_url", "").trim();
      JSONArray assets = obj.optJSONArray("assets");
      if (apkUrl.isEmpty() && assets != null)
      {
        for (int i = 0; i < assets.length(); i++)
        {
          JSONObject asset = assets.optJSONObject(i);
          if (asset == null) continue;
          String assetName = asset.optString("name", "").toLowerCase(java.util.Locale.ROOT);
          String dl = asset.optString("browser_download_url", "").trim();
          if (assetName.endsWith(".apk") && !dl.isEmpty())
          {
            apkUrl = dl;
            break;
          }
        }
      }
      if (apkUrl.isEmpty()) apkUrl = buildDefaultApkUrl(tagName);
      return new ReleaseInfo(version, title, body, apkUrl, htmlUrl);
    }
    catch (Exception e)
    {
      return null;
    }
  }

  public static void checkAutomatically(final Activity activity)
  {
    if (activity == null || activity.isFinishing()) return;
    if ("robolectric".equalsIgnoreCase(Build.FINGERPRINT)) return;
    if (DirectBootAwarePreferences.isDirectBootLocked(activity)) return;
    if (!isNetworkConnected(activity)) return;

    final SharedPreferences prefs = getSafePrefs(activity);
    if (prefs == null) return;
    long now = System.currentTimeMillis();
    long lastCheck = prefs.getLong(PREF_LAST_CHECK_MS, 0L);
    if (now - lastCheck < AUTO_CHECK_INTERVAL_MS) return;

    prefs.edit().putLong(PREF_LAST_CHECK_MS, now).apply();
    runCheckAsync(activity, false);
  }

  public static void checkManually(final Activity activity)
  {
    if (activity == null || activity.isFinishing()) return;
    if (!isNetworkConnected(activity))
    {
      Toast.makeText(activity, "No internet connection", Toast.LENGTH_SHORT).show();
      return;
    }
    Toast.makeText(activity, "Checking for updates...", Toast.LENGTH_SHORT).show();
    SharedPreferences prefs = getSafePrefs(activity);
    if (prefs != null)
    {
      prefs.edit().putLong(PREF_LAST_CHECK_MS, System.currentTimeMillis()).apply();
    }
    runCheckAsync(activity, true);
  }

  private static void runCheckAsync(final Activity activity, final boolean manual)
  {
    final Context appContext = activity.getApplicationContext();
    final String currentVersion = getCurrentVersionName(appContext);

    _executor.execute(new Runnable()
    {
      @Override
      public void run()
      {
        try
        {
          final ReleaseInfo release = fetchLatestRelease(currentVersion);
          if (release == null)
          {
            if (manual)
            {
              postToast(activity, "Could not check updates automatically. Opening releases page...");
              _mainHandler.post(new Runnable()
              {
                @Override
                public void run()
                {
                  openUrlSafely(activity, GITHUB_RELEASES_WEB);
                }
              });
            }
            return;
          }

          if (!isNewerVersion(release.version, currentVersion))
          {
            if (manual)
            {
              postToast(activity, "TypoDev is up to date (v" + currentVersion + ")");
            }
            return;
          }

          if (!manual)
          {
            SharedPreferences prefs = getSafePrefs(appContext);
            String skipped = prefs != null ? prefs.getString(PREF_SKIPPED_VERSION, "") : "";
            if (release.version.equals(skipped))
            {
              return;
            }
          }

          _mainHandler.post(new Runnable()
          {
            @Override
            public void run()
            {
              showUpdateDialog(activity, currentVersion, release, manual);
            }
          });
        }
        catch (Exception e)
        {
          if (manual)
          {
            postToast(activity, "Update check failed. Opening releases page...");
            _mainHandler.post(new Runnable()
            {
              @Override
              public void run()
              {
                openUrlSafely(activity, GITHUB_RELEASES_WEB);
              }
            });
          }
        }
      }
    });
  }

  private static ReleaseInfo fetchLatestRelease(String currentVersion)
  {
    // 1) Rate-limit-free GitHub web /releases/latest redirect (never hits api.github.com 60/hr IP limit).
    ReleaseInfo redirectInfo = fetchViaWebRedirect(currentVersion);

    // 2) Rate-limit-free CDN manifest for rich release notes & exact APK URL.
    ReleaseInfo manifestInfo = fetchViaRawManifest(currentVersion);

    ReleaseInfo best = selectBestRelease(redirectInfo, manifestInfo);

    // 3) Best-effort GitHub REST API fallback/enrichment ONLY if needed.
    //    If api.github.com returns HTTP 403 (IP rate limit), ignore it and keep `best`.
    boolean needsApi = (best == null)
        || (isNewerVersion(best.version, currentVersion)
            && (best.notes == null || best.notes.trim().isEmpty()));
    if (needsApi)
    {
      ReleaseInfo apiInfo = fetchViaGitHubApi(currentVersion);
      best = selectBestRelease(best, apiInfo);
    }
    return best;
  }

  private static ReleaseInfo fetchViaWebRedirect(String currentVersion)
  {
    HttpURLConnection conn = null;
    try
    {
      conn = (HttpURLConnection) new URL(GITHUB_RELEASES_WEB).openConnection();
      conn.setRequestMethod("HEAD");
      conn.setInstanceFollowRedirects(false);
      conn.setRequestProperty("User-Agent", "TypoDev-Keyboard/" + currentVersion);
      conn.setConnectTimeout(6000);
      conn.setReadTimeout(8000);

      int code = conn.getResponseCode();
      if (code >= 300 && code < 400)
      {
        String location = conn.getHeaderField("Location");
        return parseReleaseFromRedirectUrl(location);
      }
      if (code == 200 && conn.getURL() != null)
      {
        return parseReleaseFromRedirectUrl(conn.getURL().toString());
      }
    }
    catch (Exception ignored) {}
    finally
    {
      if (conn != null) conn.disconnect();
    }
    return null;
  }

  private static ReleaseInfo fetchViaRawManifest(String currentVersion)
  {
    HttpURLConnection conn = null;
    try
    {
      conn = (HttpURLConnection) new URL(GITHUB_RELEASES_RAW_MANIFEST).openConnection();
      conn.setRequestMethod("GET");
      conn.setRequestProperty("Accept", "application/json");
      conn.setRequestProperty("User-Agent", "TypoDev-Keyboard/" + currentVersion);
      conn.setConnectTimeout(6000);
      conn.setReadTimeout(8000);

      if (conn.getResponseCode() == 200)
      {
        String json = readStream(conn.getInputStream());
        return parseLatestReleaseJson(json);
      }
    }
    catch (Exception ignored) {}
    finally
    {
      if (conn != null) conn.disconnect();
    }
    return null;
  }

  private static ReleaseInfo fetchViaGitHubApi(String currentVersion)
  {
    HttpURLConnection conn = null;
    try
    {
      conn = (HttpURLConnection) new URL(GITHUB_RELEASES_API).openConnection();
      conn.setRequestMethod("GET");
      conn.setRequestProperty("Accept", "application/vnd.github+json");
      conn.setRequestProperty("User-Agent", "TypoDev-Keyboard/" + currentVersion);
      conn.setConnectTimeout(6000);
      conn.setReadTimeout(8000);

      if (conn.getResponseCode() == 200)
      {
        String json = readStream(conn.getInputStream());
        return parseLatestReleaseJson(json);
      }
    }
    catch (Exception ignored) {}
    finally
    {
      if (conn != null) conn.disconnect();
    }
    return null;
  }

  private static void showUpdateDialog(
      final Activity activity,
      final String currentVersion,
      final ReleaseInfo release,
      final boolean manual)
  {
    if (activity == null || activity.isFinishing()) return;
    if (Build.VERSION.SDK_INT >= 17 && activity.isDestroyed()) return;

    StringBuilder msg = new StringBuilder();
    msg.append("New version available: v").append(release.version)
        .append(" (installed: v").append(currentVersion).append(")");
    if (release.notes != null && !release.notes.isEmpty())
    {
      String trimmedNotes = release.notes.length() > 600
          ? release.notes.substring(0, 600) + "..."
          : release.notes;
      msg.append("\n\n").append(trimmedNotes);
    }

    AlertDialog.Builder builder = new AlertDialog.Builder(activity)
        .setTitle("Update Available — " + release.title)
        .setMessage(msg.toString())
        .setPositiveButton("Download APK", new DialogInterface.OnClickListener()
        {
          @Override
          public void onClick(DialogInterface dialog, int which)
          {
            openUrlSafely(activity, release.downloadUrl);
          }
        })
        .setNegativeButton("Later", null);

    if (!manual)
    {
      builder.setNeutralButton("Skip", new DialogInterface.OnClickListener()
      {
        @Override
        public void onClick(DialogInterface dialog, int which)
        {
          SharedPreferences prefs = getSafePrefs(activity);
          if (prefs != null)
          {
            prefs.edit().putString(PREF_SKIPPED_VERSION, release.version).apply();
          }
        }
      });
    }

    try
    {
      builder.show();
    }
    catch (Throwable ignored) {}
  }

  private static void openUrlSafely(Context context, String url)
  {
    try
    {
      Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
      if (!(context instanceof Activity))
      {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      }
      context.startActivity(intent);
    }
    catch (Throwable ignored) {}
  }

  private static void postToast(final Activity activity, final String message)
  {
    _mainHandler.post(new Runnable()
    {
      @Override
      public void run()
      {
        if (activity != null && !activity.isFinishing())
        {
          Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
        }
      }
    });
  }

  private static boolean isNetworkConnected(Context context)
  {
    try
    {
      ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
      if (cm == null) return false;
      NetworkInfo info = cm.getActiveNetworkInfo();
      return info != null && info.isConnected();
    }
    catch (Throwable t)
    {
      return false;
    }
  }

  private static SharedPreferences getSafePrefs(Context context)
  {
    if (context == null || DirectBootAwarePreferences.isDirectBootLocked(context)) return null;
    try
    {
      return PreferenceManager.getDefaultSharedPreferences(context);
    }
    catch (Throwable t)
    {
      return null;
    }
  }

  private static String readStream(InputStream is) throws Exception
  {
    if (is == null) return "";
    StringBuilder sb = new StringBuilder();
    BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
    try
    {
      String line;
      while ((line = br.readLine()) != null)
      {
        sb.append(line).append('\n');
      }
    }
    finally
    {
      try { br.close(); } catch (Exception ignored) {}
    }
    return sb.toString();
  }
}
