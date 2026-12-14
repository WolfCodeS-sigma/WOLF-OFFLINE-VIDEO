

emulator-5554primaryò
õ
"WolfFilamentShotMp4IntegrationTestcom.wolfcodes.offline)testSingleFilamentShotProducesPlayableMp42®ß˝ÿ¿√ì:Øß˝ÿÄ¨∆¬B
emulator-5554primaryŸ
¯
java.util.concurrent.ExecutionException: java.nio.BufferOverflowException
at java.util.concurrent.FutureTask.report(FutureTask.java:123)
at java.util.concurrent.FutureTask.get(FutureTask.java:207)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest.testSingleFilamentShotProducesPlayableMp4(WolfFilamentShotMp4IntegrationTest.kt:75)
... 32 trimmed
Caused by: java.nio.BufferOverflowException
at com.google.android.filament.Renderer.readPixels(Renderer.java:652)
at com.wolfcodes.offline.WolfFilamentShotRenderer.renderFrame(WolfFilamentShotRenderer.kt:176)
at com.wolfcodes.offline.WolfFilamentShotExporter.encodeFrames(WolfFilamentShotExporter.kt:157)
at com.wolfcodes.offline.WolfFilamentShotExporter.export(WolfFilamentShotExporter.kt:86)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest.testSingleFilamentShotProducesPlayableMp4$lambda$1(WolfFilamentShotMp4IntegrationTest.kt:61)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest.$r8$lambda$C2bJRTlPDAhMrqOhBhAp8BYHToI(Unknown Source:0)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest$$ExternalSyntheticLambda2.call(D8$$SyntheticClass:0)
at java.util.concurrent.FutureTask.run(FutureTask.java:266)
at java.util.concurrent.ThreadPoolExecutor.runWorker(ThreadPoolExecutor.java:1167)
at java.util.concurrent.ThreadPoolExecutor$Worker.run(ThreadPoolExecutor.java:641)
at java.lang.Thread.run(Thread.java:920)
ajava.nio.BufferOverflowException
at com.google.android.filament.Renderer.readPixels(Renderer.java¯
java.util.concurrent.ExecutionException: java.nio.BufferOverflowException
at java.util.concurrent.FutureTask.report(FutureTask.java:123)
at java.util.concurrent.FutureTask.get(FutureTask.java:207)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest.testSingleFilamentShotProducesPlayableMp4(WolfFilamentShotMp4IntegrationTest.kt:75)
... 32 trimmed
Caused by: java.nio.BufferOverflowException
at com.google.android.filament.Renderer.readPixels(Renderer.java:652)
at com.wolfcodes.offline.WolfFilamentShotRenderer.renderFrame(WolfFilamentShotRenderer.kt:176)
at com.wolfcodes.offline.WolfFilamentShotExporter.encodeFrames(WolfFilamentShotExporter.kt:157)
at com.wolfcodes.offline.WolfFilamentShotExporter.export(WolfFilamentShotExporter.kt:86)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest.testSingleFilamentShotProducesPlayableMp4$lambda$1(WolfFilamentShotMp4IntegrationTest.kt:61)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest.$r8$lambda$C2bJRTlPDAhMrqOhBhAp8BYHToI(Unknown Source:0)
at com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest$$ExternalSyntheticLambda2.call(D8$$SyntheticClass:0)
at java.util.concurrent.FutureTask.run(FutureTask.java:266)
at java.util.concurrent.ThreadPoolExecutor.runWorker(ThreadPoolExecutor.java:1167)
at java.util.concurrent.ThreadPoolExecutor$Worker.run(ThreadPoolExecutor.java:641)
at java.lang.Thread.run(Thread.java:920)
"á

logcatandroidÒ
Ó/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/androidTest-results/connected/debug/emulator-5554 - 12/logcat-com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest-testSingleFilamentShotProducesPlayableMp4.txt"≠

device-infoandroidí
è/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/androidTest-results/connected/debug/emulator-5554 - 12/device-info.pb"Æ

device-info.meminfoandroidã
à/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/androidTest-results/connected/debug/emulator-5554 - 12/meminfo"Æ

device-info.cpuinfoandroidã
à/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/androidTest-results/connected/debug/emulator-5554 - 12/cpuinfo*í
c
test-results.logOcom.google.testing.platform.runtime.android.driver.AndroidInstrumentationDriverú
ô/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/androidTest-results/connected/debug/emulator-5554 - 12/testlog/test-results.log 2
text/plain