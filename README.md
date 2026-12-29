<div dir="rtl">

# میگ‌میگ

فیلترشکن اندروید (نسخهٔ ۸ به بالا) روی سرور شخصی، با هستهٔ Xray.

## راه‌اندازی

### ۱. پروژه را روی GitHub بگذارید
یک مخزن **عمومی** بسازید و همهٔ فایل‌های این پوشه را، با پوشهٔ مخفی `.github`، در شاخهٔ `main` بارگذاری کنید. ساخت اول خطا می‌دهد، چون کلید امضا هنوز نیست. در دستورهای پایین به‌جای `USER/REPO` نام مخزن خودتان را بنویسید.

### ۲. سرور را نصب کنید
یک VPS خارج از ایران با Ubuntu 22.04 یا 24.04 بگیرید (۱ هسته و ۱ گیگ رم)، با SSH وارد شوید و این‌ها را اجرا کنید:

</div>

```bash
curl -fLO https://raw.githubusercontent.com/USER/REPO/main/server/migmig.py
sudo python3 migmig.py install --update-url https://raw.githubusercontent.com/USER/REPO/main/update.mig
```

<div dir="rtl">

آخر کار `Server is running: OK` را می‌بینید. **کد دعوت** را با `sudo python3 migmig.py show` ببینید. اگر شرکت سرور فایروال جدا دارد، پورت ۴۴۳ را برای TCP و UDP باز کنید.

### ۳. کلید امضای اپ را بسازید (فقط یک بار)

</div>

```bash
python3 migmig.py appkey
```

<div dir="rtl">

دو مقدار چاپ‌شده را در GitHub، بخش Settings ← Secrets and variables ← Actions، با نام‌های `KEYSTORE_PASSWORD` و `KEYSTORE_BASE64` ذخیره کنید. از فایل `migmig.p12` و رمزش نسخهٔ پشتیبان خصوصی بگیرید. بدون آن‌ها اپ نصب‌شده دیگر آپدیت نمی‌شود.

### ۴. فایل APK را بسازید
در GitHub: Actions ← Build APK ← Run workflow. فایل‌ها در بخش Releases می‌آیند. `MigMig-arm64.apk` برای بیشتر گوشی‌ها مناسب است و `MigMig.apk` روی همه نصب می‌شود. قدم آخر ساخت، سرور و اپ را با هم آزمایش می‌کند. اگر فقط همان قدم خطا داد، APK ساخته شده ولی قبل از پخش باید علت خطا بررسی شود.

### ۵. برای خانواده بفرستید
APK و کد دعوت را بفرستید. کد را کپی می‌کنند، اپ را باز می‌کنند و دکمه را می‌زنند. **کد دعوت مثل رمز است؛ آن را در کانال یا گروه عمومی نگذارید.** همه از یک کد مشترک استفاده می‌کنند، پس قطع دسترسی فقط یک نفر در این نسخه ممکن نیست.

## سرور دوم
روی سرور دوم با نام دیگر نصب کنید: `install --name S2`. کد آن را روی سرور اول اضافه کنید:

</div>

```bash
sudo python3 migmig.py add 'migmig1....'
sudo python3 migmig.py publish
```

<div dir="rtl">

فایل `update.mig` را در ریشهٔ مخزن بارگذاری کنید. اپ‌ها حداکثر هر ۱۲ ساعت یک بار آن را بررسی می‌کنند. اگر همهٔ مسیرها بسته باشند، زودتر و بدون تونل سراغش می‌روند. فایل رمزشده و امضاشده است.

## نسخهٔ جدید اپ
`versionCode` را در `app/build.gradle.kts` یک واحد زیاد کنید و بعد از ساخت، این را اجرا و `update.mig` را بارگذاری کنید:

</div>

```bash
sudo python3 migmig.py publish --app-version 2 --app-url https://github.com/USER/REPO/releases/latest
```

<div dir="rtl">

## مسیر پشتیبان از CDN (اختیاری)
یک دامنه در Cloudflare به IP سرور وصل کنید (ابر نارنجی، حالت SSL روی Full) و هنگام نصب `--cdn-domain cdn.example.com` را اضافه کنید. پورت 8443 TCP هم باید باز باشد. در این مسیر Cloudflare مقصد اتصال‌ها را می‌بیند.

## محدودیت‌ها
- در قطعی کامل اینترنت بین‌الملل، این نسخه وصل نمی‌ماند. تونل DNS هنوز اضافه نشده است.
- سایت‌های ‎.ir و چند سایت ایرانی مستقیم باز می‌شوند و IP واقعی شما را می‌بینند.
- سرور گزارش بازدیدها را ذخیره نمی‌کند، ولی شرکت ارائه‌دهندهٔ سرور می‌تواند ترافیک خروجی آن را ببیند.

مجوز: GPL-3.0. هستهٔ Xray مجوز MPL-2.0 و AndroidLibXrayLite مجوز LGPL-3.0 دارد.

</div>

## Very bad internet

`sudo python3 migmig.py weak` adds two routes to a server that is already installed. Old invite codes go on working;
send the new code (`show`) to get the new routes in the app.

- **اینترنت ضعیف**: the main route, but all apps share a few open connections, so pages need fewer round trips.
- **اضطراری**: data inside DNS questions (UDP port 53). Only for messages. The app uses it when nothing else works,
  and leaves it as soon as a normal route answers. With `--dns-domain t.example.com` (a name whose NS record points
  to the server) it also goes through public DNS servers.
