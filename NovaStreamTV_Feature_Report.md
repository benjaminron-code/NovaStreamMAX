# דוח אימות תכונות ומגבלות — NovaStream TV

**תאריך:** 30 בדצמבר 2026  
**בסיס הפרויקט:** שימור ושדרוג של `AdvancedIPTV-restored-source.zip` שנמצא ב-Google Drive (שידור חי, Catch-up, EPG, Buffer, הצפנה).

---

## מגבלת סביבת הריצה (שקיפות מלאה)

בסביבת ה-VM שבה הוכן הפרויקט:
- מותקן **OpenJDK 17** בלבד.
- **אין** Android SDK (`ANDROID_HOME`), אין `gradle`, אין אמולטור/מכשיר פיזי, ואין גישה לרשת מה-VM.
- לכן **לא קומפל קובץ `.apk` בפועל בסשן זה**, ו**לא** הורצו בדיקות ה-JUnit החדשות בתוך Gradle.
- במקום זאת סופק קובץ **`.github/workflows/build.yml`** לקימפול אוטומטי בענן (GitHub Actions), שמריץ גם בדיקות יחידה וגם מפיק APK מוכן להתקנה.

---

## סטטוס תכונות לפי קטגוריות

### 1. מומש ונבדק בעבר (בבסיס `AdvancedIPTV-restored-source.zip`, JVM בלבד)
- מפענח **M3U / M3U8** כולל ירושת `catchup`, `tvg-id`, `tvg-logo`, `group-title`.
- לקוח **Xtream Codes API** (התחברות, ערוצים, קטגוריות, סרטים, סדרות, פרקים, EPG base64, דגלי ארכיון) — נבדק מול MockWebServer.
- מנוע **Catch-up** ל-6 משפחות כתובות (`Xtream`, `default`, `append`, `shift`, `flussonic`, `xc`).
- מפענח **XMLTV / XMLTV.GZ** בסטרימינג + היסט אזור זמן.
- מנוע **Buffer** מותאם אישית של Media3 (`LoadControl`).
- מסכי UI בעברית + RTL (שידור חי, ארכיון, מדריך שידורים, מועדפים, חיפוש, מקורות, הגדרות, אבחון).

### 2. מומש בקוד — **לא קומפל ולא נבדק על מכשיר פיזי בסשן זה**
- **ערכת עיצוב NovaStream TV:** פלטת Dark Cinematic (`#0B0E14`, `#101620`, `#141923`, `#232B3B`, Cyan `#22D3EE`, Gold `#F5B942`) ואנימציית Focus לשלט TV.
- **מנוע Stremio Add-on Protocol חדש (`vod/`):**
  - `VodModels.kt` — מודלים מלאים (`manifest`, `catalog`, `meta`, `stream`, `subtitles`, `UnifiedContentId`).
  - `DefaultAddonsConfig.kt` — הגדרת ברירת מחדל ל-`Cinemeta` ו-`OpenSubtitles v3`.
  - `StremioAddonClient.kt` — אימות manifest, חסימת SSRF, מטמון 5 דקות, הגבלת 5MB, סיווג מקורות (`DIRECT_HTTP`, `HLS`, `DASH`, `TORRENT_UNSUPPORTED`, `YOUTUBE_UNSUPPORTED`, `EXTERNAL_UNSUPPORTED`).
  - `VodDatabase.kt` — מסד Room נפרד (`vod.db`) לתוספים, התקדמות צפייה וספרייה אישית.
  - `VodRepository.kt` — ניהול תוספים, עדיפויות, איחוד כפילויות, דירוג `Auto-Play Best Stream`, ותעדוף כתוביות עברית/אנגלית.
- **מסכים חדשים ב-Compose:**
  - `AddonsManagerScreen` — אימות, התקנה, הפעלה/כיבוי, שינוי סדר עדיפויות, רענון והסרה עם אישור.
  - `DiscoverScreen` — קטלוגים דינמיים, חיפוש בתוספים, ו-**Source Picker**.
  - `MyLibraryScreen` — המשך צפייה וספרייה שמורה.
  - `QrConfiguratorScreen` — שרת HTTP מקומי (`LanQrConfigurator`) עם טוקן חד-פעמי, קוד PIN, תפוגת 10 דקות, הגבלת קצב, וכיבוי אוטומטי ביציאה.
- **עזרי כתוביות בעברית (`SubtitleUtils.kt`):** פענוח אוטומטי UTF-8 / Windows-1255, בידוד RTL/LTR לטקסט מעורב, תעדוף שפות (`he`/`heb`/`en`/`eng`), ופורמט היסט זמן.
- **גיבוי ושחזור (`BackupManager.kt`):** ייצוא/ייבוא JSON בטוח ללא סיסמאות בטקסט גלוי.
- **בדיקות יחידה חדשות (`NovaStreamVodTest.kt`):** כתובות ומוכנות להרצה ב-GitHub Actions / Android Studio.

### 3. מומש חלקית
- **Chromecast / נגן חיצוני:** לא שולב Google Cast SDK (מגבלת תלויות ודרישות Cast Receiver); נדרש הוספה עתידית לפי הצורך.
- **קוד QR גרפי:** מסך `QrConfiguratorScreen` מציג כרגע את כתובת ה-LAN וה-PIN בצורה ברורה ללא ספריית ZXing חיצונית (כדי לשמור על build קל וללא תלויות נוספות).

### 4. חסום / לא מומש (דורש שירות חיצוני או מפתחות API)
- **Debrid (Real-Debrid / AllDebrid / TorBox):** הוגדר ממשק מודולרי `DebridProvider` בלבד — לא מומש מול API אמיתי מאחר שאין הרשאות/מפתחות.
- **P2P / טורנטים:** הוגדר ממשק מודולרי `TorrentStreamEngine` (מושבת כברירת מחדל). מקורות טורנט מסווגים כ-`TORRENT_UNSUPPORTED` ומוצגים בהתאם.
- **בדיקה על Xiaomi TV Box / Samsung Galaxy Tab אמיתיים:** לא בוצעה (אין גישה לחומרה פיזית בסביבה).

---

## קבצי אבטחה שהוחרגו מהארכיון
בהתאם להנחיות, **הוסרו לחלוטין** מה-ZIP שנמסר:
- `keystore.properties`
- `local.properties`
- `signing/advanced-iptv-release.jks`
- תיקיות `build/`, `.gradle/`, `.idea/`
