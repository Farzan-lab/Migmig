<div dir="rtl">

# میگ‌میگ برای آیفون

iOS 16 به بالا. همان کد دعوت و همان سرور اندروید را استفاده می‌کند.

## ساخت
با هر تغییر در پوشهٔ `ios`، گیت‌هاب کد را روی مک کامپایل می‌کند و با یک سرور واقعی Xray آزمایش می‌کند: Actions ← Build iPhone app.

## نصب روی گوشی
به عضویت پولی Apple Developer Program نیاز دارد. بعد از عضویت:

1. در App Store Connect یک کلید API با نقش Admin بسازید.
2. در developer.apple.com، بخش Identifiers، دو شناسه بسازید: مثلاً `com.example.migmig` و `com.example.migmig.tunnel`. قابلیت **Network Extensions** را برای هر دو روشن کنید.
3. در App Store Connect یک اپ جدید با شناسهٔ اول بسازید.
4. این‌ها را در GitHub، بخش Secrets and variables ← Actions، ثبت کنید:

| نوع | نام | مقدار |
|---|---|---|
| Secret | `APPLE_TEAM_ID` | شناسهٔ تیم |
| Secret | `APPLE_API_KEY` | متن کامل فایل ‎.p8 |
| Secret | `APPLE_API_KEY_ID` | شناسهٔ کلید |
| Secret | `APPLE_API_ISSUER_ID` | Issuer ID |
| Variable | `APPLE_APP_ID` | شناسهٔ اول، مثل `com.example.migmig` |

5. Build iPhone app را دوباره اجرا کنید. نسخه در TestFlight می‌آید.

کلید API مثل رمز است. آن را در مخزن یا چت نگذارید.

## آزمایش نشده
مصرف حافظه روی گوشی واقعی. iOS افزونهٔ VPN را حدود ۵۰ مگابایت می‌بندد، پس تست زیر بار لازم است.

</div>
