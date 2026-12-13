# ميلستون فلمنت: لقطة واحدة ← MP4 حقيقي

الفرع: `milestone/filament-shot-mp4` — مفيش أي دفع على `main`.

## اللي اتبني

| الملف | الدور |
|---|---|
| `app/src/main/java/com/wolfcodes/offline/WolfFilamentShotRenderer.kt` | مشهد فلمنت: بيئة واحدة (أرضية + ٤ حوائط) وكيان واحد، كاميرا push-in، بيترندر جوه `Surface` بتاع `MediaCodec` نفسه. |
| `app/src/main/java/com/wolfcodes/offline/WolfFilamentShotExporter.kt` | المسار الكامل: فلمنت ← `MediaCodec` (AVC) ← `MediaMuxer` ← MP4، وبعده مسار التوقيت بتاع المشروع (`normalizeVideoTimestamps`) + مانيفست اللقطة. |
| `app/src/main/assets/materials/shot_lit.filamat` | مادة فلمنت مترجمة بـ`matc` من `materials/shot_lit.mat` (المصدر مرفوع معاها). |
| `app/src/androidTest/java/com/wolfcodes/offline/WolfFilamentShotMp4IntegrationTest.kt` | إثبات على الجهاز: يصدّر اللقطة، يفتح الملف بـ`MediaMetadataRetriever` و`MediaExtractor`، يعدّ الإطارات، ويتأكد إنها مش سودة، ويحفظ ٣ فريمات PNG. |
| `.github/workflows/filament-single-shot.yml` + `.github/scripts/filament-shot-emulator.sh` | تشغيل الاختبار على محاكي Android 12 حقيقي ورفع الـMP4 والفريمات على الفرع كدليل. |

## ربط بالمخطط (v3.2)

- **R-2.1/R-2.4:** فلمنت هو المحرك، ومسار واحد للمعاينة والتصدير (نفس باني المشهد ونفس الكاميرا).
- **R-2.6/R-2.7:** الفريم i بيتحسب من رقمه، ومفيش أي قراءة لساعة النظام في مسار الرندر.
- **R-11.1/R-11.8:** MP4 بـH.264 عن طريق `MediaCodec`/`MediaMuxer`، والتجميع والتوقيت بتوعنا، ومفيش FFmpeg ولا مكتبة ترميز خارجية.
- **R-11.3:** ١٠٨٠×١٩٢٠ (9:16) أو ١٩٢٠×١٠٨٠ (16:9).
- **R-11.9:** كل فريم بياخد وقته `i / 24` ثانية عن طريق `Renderer.setPresentationTime`، وبعدها مسار التطبيع بيتأكد إن الطوابع الزمنية متساوية التباعد.
- **R-11.12:** اسم الملف `WOLF_<series>_<entity>_<yyyyMMdd_HHmmss>_<ratio>.mp4`.
- **R-1.4/R-11.16:** `render_manifest.json` جنب الملف فيه `shot_id` و`clip_id` و`entity_id` و`shot_reveal_level` و`applied_camera_movement` و`start_ms` و`end_ms` و`frame_count` و`seed` و`possession_point`، ومعاهم `render_mode: single_shot` (استثناء R-1.2 لتصدير لقطة واحدة).
- **R-12.6:** تسجيل صامت لسطر واحد لكل تصدير، من غير أي قياس ملزم (R-12.5 لسه سارية).

## قرارات مؤقتة (reversible) مرتبطة بالأسئلة المفتوحة

- **س-٣ (تفعيل تخفيض التفاصيل):** متفعّلش. الطبقة بتسجّل بس، زي قرار التسجيل الصامت. لو اتقرر يتفعّل، بيتفعّل في `WolfFilamentShotRenderer` عند بناء المشهد.
- **س-٤ (سقوف الحجم والمثلثات):** مفيش سقف جديد اتحدد. اللقطة الحالية ~٨٠٠ مثلث ونداءات رسم ٧، بعيدة عن أي سقف. سقف المساحة المؤقتة (R-11.13) لسه زي ما هو، والميلستون بيستخدم ملف مؤقت واحد بيتمسح بعد التطبيع.

## حدود معروفة للميلستون ده

- المشهد بسيط بقصد: بيئة واحدة + كيان واحد، من غير ظلال ولا IBL ولا GLB. تحميل مجسمات GLB (gltfio) والظلال والإضاءة الحقيقية من R-9 خطوة تالية.
- الصوت (AAC) مش في الميلستون ده؛ الملف فيديو فقط.
- الحكم النهائي على الشكل بيتأخد من فريمات الـMP4 نفسه بعد تشغيل المحاكي، مش من الكود.
