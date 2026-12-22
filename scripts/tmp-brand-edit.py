import io

# 1. the brand constant
p = 'app/src/main/java/com/wolfcodes/offline/WolfCinematicIdentity.kt'
s = io.open(p, encoding='utf-8').read()
s = s.replace('/** Single source of truth for the approved WOLF CODE S cinematic signature. */',
              '/** Single source of truth for the approved «شفرة الذئب S» cinematic signature. */', 1)
s = s.replace('    const val BRAND_NAME = "WOLF CODE S"',
              '    const val BRAND_NAME = "شفرة الذئب S"', 1)
io.open(p, 'w', encoding='utf-8').write(s)
print('identity updated')

# 2. the intro drew the name twice once BRAND_NAME is Arabic
q = 'app/src/main/java/com/wolfcodes/offline/WolfCinematicIntroRenderer.kt'
t = io.open(q, encoding='utf-8').read()
old = '''            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textSize = (h * 0.027f).coerceIn(16f, 30f)
            paint.color = Color.argb(titleAlpha, 235, 42, 57)
            canvas.drawText(WolfCinematicIdentity.ARABIC_BRAND_NAME, cx, h * 0.875f + titleRise, paint)'''
new = '''            // The second line carried the Arabic name beside the Latin one. Now that the name
            // is Arabic on both, drawing it again would print the same words twice.
            if (WolfCinematicIdentity.ARABIC_BRAND_NAME != WolfCinematicIdentity.BRAND_NAME) {
                paint.typeface = Typeface.DEFAULT_BOLD
                paint.textSize = (h * 0.027f).coerceIn(16f, 30f)
                paint.color = Color.argb(titleAlpha, 235, 42, 57)
                canvas.drawText(WolfCinematicIdentity.ARABIC_BRAND_NAME, cx, h * 0.875f + titleRise, paint)
            }'''
assert old in t
t = t.replace(old, new, 1)
io.open(q, 'w', encoding='utf-8').write(t)
print('intro updated')

# 3. remove the burned watermark entirely from the old engine
r = 'app/src/main/java/com/wolfcodes/offline/OfflineProductionEngine.kt'
u = io.open(r, encoding='utf-8').read()
old_wm = '''                if (includeWatermark) {
                p.color=android.graphics.Color.WHITE
                p.textAlign=Paint.Align.CENTER
                p.textSize=(w * 0.037f).coerceIn(16f,24f)
                p.setShadowLayer(5f,0f,1f,android.graphics.Color.BLACK)
                c.drawText("WOLF CODE S",w/2f,h*.965f,p)
                p.clearShadowLayer()
                val centerX = w / 2f - p.measureText("WOLF CODE S") / 2f - 24f
                val centerY = h * .952f
                val wolf = Path().apply {
                    moveTo(centerX - 12f, centerY + 8f)
                    lineTo(centerX - 10f, centerY - 11f)
                    lineTo(centerX - 4f, centerY - 5f)
                    lineTo(centerX, centerY - 15f)
                    lineTo(centerX + 4f, centerY - 5f)
                    lineTo(centerX + 10f, centerY - 11f)
                    lineTo(centerX + 12f, centerY + 8f)
                    close()
                }
                p.color=android.graphics.Color.BLACK
                c.drawPath(wolf,p)
                p.color=android.graphics.Color.RED
                c.drawCircle(centerX - 4f, centerY, 1.8f, p)
                c.drawCircle(centerX + 4f, centerY, 1.8f, p)
                }
'''
new_wm = '''                // The burned watermark is gone (Mostafa, 22/12): it carried the other app's
                // name in Latin letters, and the decision is that this film's own name is the
                // only one in any output. The old engine keeps its toggle parameter for the
                // callers that still pass it; nothing is drawn for it any more.
'''
assert old_wm in u
u = u.replace(old_wm, new_wm, 1)
io.open(r, 'w', encoding='utf-8').write(u)
print('watermark removed')

# 4. the identity test asserted the Latin name
z = 'app/src/test/java/com/wolfcodes/offline/WolfCinematicIdentityTest.kt'
v = io.open(z, encoding='utf-8').read()
v = v.replace('assertEquals("WOLF CODE S", WolfCinematicIdentity.BRAND_NAME)',
              'assertEquals("شفرة الذئب S", WolfCinematicIdentity.BRAND_NAME)', 1)
io.open(z, 'w', encoding='utf-8').write(v)
print('test updated')
