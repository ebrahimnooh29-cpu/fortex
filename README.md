# FortexGuard v2.3

تطبيق أندرويد لمراقبة استهلاك الإنترنت بدقة مع دعم **وضعين متكاملين** يمكن التبديل بينهما من الإعدادات:
1. **وضع المودم (Modem Mode):** يتصل براوتر فورتكس عبر `get_user_data_limit_list` مع ربط الواي فاي، حفظ الكوكيز، الدخول التلقائي، والتقاط XHR المقيد بوقت الحارس.
2. **وضع نقطة البث (Hotspot Mode):** يقيس إجمالي استهلاك نقطة البث بدقة بالبايت عبر `NetworkStatsManager` (`UID_TETHERING`) بدون روت، مع خيار تفصيل كل جهاز عند توفر Root.

## البناء عبر GitHub Actions
ارفع محتويات المشروع إلى مستودعك `ebrahimnooh29-cpu/fortex` وسيعمل سير العمل `.github/workflows/build-apk.yml` تلقائياً لبناء وتوقيع `FortexGuard-v2.3.apk` باستخدام أسرار التوقيع (`FG_KEYSTORE_BASE64`, `FG_STORE_PASSWORD`, `FG_KEY_ALIAS`, `FG_KEY_PASSWORD`).
