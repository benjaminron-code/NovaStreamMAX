# ScreenSphere

אפליקציית Android מקורית (Kotlin, Jetpack Compose, Media3 ExoPlayer, Room, DataStore) לטאבלט Samsung ולסטרימר Xiaomi (Android TV / Google TV).
עברית ו-RTL כברירת מחדל, M3U/M3U8, Xtream Codes, EPG (XMLTV), ארכיון Catch-up עד 14 ימים (בכפוף לספק), BUFFER מתכוונן, Cache, בקרת הורים, אבחון.
**האפליקציה אינה כוללת תוכן. השתמשו רק במקורות שאתם מורשים לצפות בהם.**

## קבצים
- `dist/AdvancedIPTV-1.0.0-release.apk` – חתום (APK Signature v2), `com.advancediptv.app`, minSdk 26 (Android 8+), כולל ARM64/ARMv7.
- `dist/AdvancedIPTV-1.0.0-debug.apk` – לבדיקות.
- `signing/advanced-iptv-release.jks` + `keystore.properties` – **מפתח החתימה. גבו אותו!** בלעדיו אי אפשר לעדכן את האפליקציה מעל ההתקנה הקיימת. (שנו את הסיסמה/הסירו מ-Git לפני שיתוף הפרויקט.)
- `docs/` – מדריך משתמש, מחקר ארכיון, דוח בדיקות.

## בנייה (Android Studio)
1. Android Studio Ladybug+ ← Open ← תיקיית הפרויקט. JDK 17+. SDK 35.
2. `local.properties`: `sdk.dir=/נתיב/ל/Android/sdk`
3. Debug: Run. Release חתום: `./gradlew :app:assembleRelease` → `app/build/outputs/apk/release/`.
4. בדיקות: `./gradlew :app:testDebugUnitTest`

## התקנה – טאבלט Samsung
העתיקו את ה-APK (USB/ענן) ← פתחו בקובץ "הקבצים שלי" ← אשרו "התקנה ממקורות לא ידועים" לאפליקציה שפתחה אותו ← התקן.
או: `adb install -r AdvancedIPTV-1.0.0-release.apk`

## התקנה – סטרימר Xiaomi / Android TV
1. הגדרות ← העדפות מכשיר ← אבטחה ← מקורות לא ידועים (לאפליקציית הקבצים/Downloader).
2. התקינו "Downloader" או "File Commander", או: הפעילו ADB במצב מפתחים ואז `adb connect <IP>` ו-`adb install -r ...apk`.
3. האפליקציה מופיעה בלאנצ'ר של Android TV (Leanback).

## עדכון
בנו עם אותו מפתח וגרסה גבוהה יותר (`versionCode` ב-`app/build.gradle.kts`) והתקינו מעל – הנתונים נשמרים.

## ארכיטקטורה (חבילות)
`ui` · `data` (Room, Repo, הצפנה) · `iptv` (M3U, Xtream) · `epg` (XMLTV) · `catchup` · `player` (PlayerHub, BufferManager, CacheManager) · `settings` · `diagnostics`.
