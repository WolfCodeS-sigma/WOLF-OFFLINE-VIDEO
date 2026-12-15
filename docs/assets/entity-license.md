# سجل أصول الكيانات (R-3.32 / P-32)

كل أصل هنا مسجّل بمصدره ورخصته وتاريخ دخوله المشروع. القاعدة: صفر أصل من غير سطر هنا.

| الأصل | الملف | المصدر | الرخصة | تاريخ | الاستخدام |
|---|---|---|---|---|---|
| ذئب (Wolf) | `app/src/main/assets/entity/wolf-entity.glb` | Quaternius — `animals_pack/Wolf.glb` عبر `https://raw.githubusercontent.com/trebeljahr/quaternius-showcase/main/public/glb/animals_pack/Wolf.glb` | Quaternius: استخدام تجاري مسموح، وممنوع إعادة بيع الأصول كأصول | ١٦/١٢/٢٠٢٦ | كيان المشهد: يقف في إطار الباب ويبص للراوي |
| عنكبوت (Spider) | `app/src/main/assets/entity/spider-entity.glb` | Quaternius — `easy_enemies_pack/Spider.glb` عبر `https://raw.githubusercontent.com/trebeljahr/quaternius-showcase/main/public/glb/easy_enemies_pack/Spider.glb` | نفس رخصة Quaternius | ١٦/١٢/٢٠٢٦ | كيان بديل: على الحيطة أو على الأرض |

**الأرقام المقاسة من الملفات نفسها:**
- الذئب: ٧٠ عقدة، سكين واحد بـ٥١ عظمة، ١٢ أنيميشن (منها `AnimalArmature|Idle`)، مجسم واحد.
- العنكبوت: ٦٢ عقدة، سكين واحد، ٥ أنيميشن (منها `SpiderArmature|Idle`).

**ملاحظة على مقياس الأصول:** المكتبة بتصدّر المجسم بمقياس داخلي كبير (عقدة المجسم بمقياس ١٠٠)، فالمقاس في المشهد بيتحدد ببارامتر `entityScale` في اللقطة، مش بتعديل الملف.
