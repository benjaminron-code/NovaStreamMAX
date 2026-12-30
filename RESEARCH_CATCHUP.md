# מחקר טכני – Catch-up, EPG ו-Xtream (ממצאים ותכנון)

מקורות: תיעוד Kodi `pvr.iptvsimple` (מפרט de-facto ל-M3U catch-up, נקרא בפועל בזמן הפיתוח), התנהגות ידועה של פאנלי Xtream Codes, מפרט XMLTV.
**לא נבדק מול ספק חי** – ראו TEST_REPORT.md.

## Xtream Codes
- `player_api.php?username&password` → `user_info` (auth/status/exp_date/max_connections) + `server_info` (timezone).
- `get_live_categories|get_live_streams`, `get_vod_*`, `get_series*`, `get_series_info`, `get_vod_info`.
- שדות ארכיון בערוץ: `tv_archive` (0/1) ו-`tv_archive_duration` (ימים).
- EPG: `xmltv.php` (XMLTV מלא) ו-`get_simple_data_table&stream_id=` (כותרות base64, `has_archive`, חותמות זמן).
- כתובות ארכיון (שתי משפחות נפוצות, האפליקציה מנסה אותן לפי הסדר):
  1. `{base}/timeshift/{user}/{pass}/{דקות}/{YYYY-MM-DD:HH-mm}/{stream_id}.ts`
  2. `{base}/streaming/timeshift.php?username&password&stream&start=YYYY-MM-DD:HH-mm&duration=דקות`
  (+ וריאנט `.m3u8`). שעת ההתחלה היא **בשעון השרת** (`server_info.timezone`) – לכן נעשית המרה מחותמת UTC.
- הפאנלים אינם אחידים → שכבת תאימות עם מספר מועמדים ומעבר אוטומטי בין כתובות בכשל.

## M3U Catch-up (לפי תיעוד Kodi)
תגיות: `catchup`, `catchup-source`, `catchup-days`, `tvg-id`, `tvg-name`, `tvg-shift`, גם בכותרת `#EXTM3U`.
מצבים: `default` (catchup-source = כתובת מלאה), `append` (מצורף לכתובת הערוץ), `shift` (`?utc={utc}&lutc={lutc}`), `flussonic`/`fs`, `xc`.
משתנים שמומשו: `{utc}` `${start}` `{lutc}` `${now}` `${timestamp}` `{utcend}` `${end}` `{duration}` `{duration:X}` `{offset}` `{offset:X}` `{Y}{m}{d}{H}{M}{S}` `{utc:YmdHMS}` ו-`${(b)yyyyMMddHHmmss|UTC}`.
**לא מומש:** `{catchup-id}` (מתוך XMLTV), `catchup-correction` (קיים כהגדרה "הפרש שעות לבקשת ארכיון").
אם אין תבנית ב-`default` – לא ממציאים כתובת; מוצגת הודעה.

## XMLTV
`<channel id>` + `<display-name>`, `<programme start stop channel>` עם היסט אזור זמן (`+0200`), gzip אוטומטי.
התאמה: `tvg-id` ↔ `id` (case-insensitive), ואחרת שם מנורמל. `tvg-shift` + הפרש משתמש מתווספים בקריאה (ה-DB שומר זמנים גולמיים).
נשמרים רק ערוצים שקיימים ברשימה, חלון 15 ימים אחורה עד 4 קדימה, כדי שהארכיון לא יאבד היסטוריה כשה-XML מכסה יומיים בלבד.

## טווח ארכיון: משתמש מול ספק
`min(טווח שהמשתמש בחר, טווח שהספק דיווח)`. כשהספק מסמן ארכיון בלי מספר ימים – משתמשים בהנחה (ברירת מחדל 48 שעות) והמסך אומר זאת במפורש.
תוכנית מוצגת כזמינה רק אם הסתיימה, בתוך הטווח, ו-`has_archive` אינו 0. אבחון → "בדיקת טווח ארכיון" מודד מה הספק *באמת* מגיש (6 בקשות של 2KB).
