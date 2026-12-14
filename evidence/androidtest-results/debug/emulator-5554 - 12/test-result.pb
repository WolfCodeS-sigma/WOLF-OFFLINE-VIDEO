

emulator-5554primary"äà
Å@
com.google.testing.platformÒPLUGIN_ERROR"TEST*åErrorName: UNKNOWN
NameSpace: DdmlibAndroidDeviceController
ErrorCode: 1
ErrorType: TEST
Message: Failed to install split APK(s): [/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/apk/debug/app-debug.apk]:¤>com.google.testing.platform.core.error.UtpException: ErrorName: PLUGIN_ERROR
NameSpace: com.google.testing.platform
ErrorCode: 2002
ErrorType: TEST
Message: ErrorName: UNKNOWN
NameSpace: DdmlibAndroidDeviceController
ErrorCode: 1
ErrorType: TEST
Message: Failed to install split APK(s): [/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/apk/debug/app-debug.apk]
	at com.google.testing.platform.plugin.PluginLifecycleKt.invokeOrThrow(PluginLifecycle.kt:553)
	at com.google.testing.platform.plugin.PluginLifecycleKt.invokeOrThrow$default(PluginLifecycle.kt:519)
	at com.google.testing.platform.plugin.PluginLifecycle$onBeforeAll$1$1.invoke(PluginLifecycle.kt:241)
	at com.google.testing.platform.plugin.PluginLifecycle$onBeforeAll$1$1.invoke(PluginLifecycle.kt:235)
	at com.google.testing.platform.core.telemetry.common.noop.NoopDiagnosticsScope.recordEvent(NoopDiagnosticsScope.kt:35)
	at com.google.testing.platform.core.telemetry.SequentialEventRecordRequest.record$java_com_google_testing_platform_core_telemetry_telemetry_api(EventRecordRequest.kt:71)
	at com.google.testing.platform.core.telemetry.DiagnosticsExtKt.record(DiagnosticsExt.kt:27)
	at com.google.testing.platform.core.telemetry.TelemetryKt.createEvent(Telemetry.kt:60)
	at com.google.testing.platform.plugin.PluginLifecycle.onBeforeAll(PluginLifecycle.kt:233)
	at com.google.testing.platform.executor.SingleDeviceExecutor$execute$2$1.invoke(SingleDeviceExecutor.kt:170)
	at com.google.testing.platform.executor.SingleDeviceExecutor$execute$2$1.invoke(SingleDeviceExecutor.kt:170)
	at com.google.testing.platform.lib.cancellation.ProcessCancellationContext.runUnlessCancelled(ProcessCancellationContext.kt:159)
	at com.google.testing.platform.executor.SingleDeviceExecutor.execute(SingleDeviceExecutor.kt:170)
	at com.google.testing.platform.RunnerImpl.run(RunnerImpl.kt:132)
	at com.google.testing.platform.server.strategy.NonInteractiveServerStrategy$run$exitCode$1$2.invoke(NonInteractiveServerStrategy.kt:126)
	at com.google.testing.platform.server.strategy.NonInteractiveServerStrategy$run$exitCode$1$2.invoke(NonInteractiveServerStrategy.kt:126)
	at com.google.testing.platform.core.telemetry.common.noop.NoopDiagnosticsScope.recordEvent(NoopDiagnosticsScope.kt:35)
	at com.google.testing.platform.core.telemetry.SequentialEventRecordRequest.record$java_com_google_testing_platform_core_telemetry_telemetry_api(EventRecordRequest.kt:71)
	at com.google.testing.platform.core.telemetry.DiagnosticsExtKt.record(DiagnosticsExt.kt:27)
	at com.google.testing.platform.core.telemetry.TelemetryKt.createEvent(Telemetry.kt:60)
	at com.google.testing.platform.server.strategy.NonInteractiveServerStrategy.run(NonInteractiveServerStrategy.kt:123)
	at com.google.testing.platform.main.MainKt$main$3.invokeSuspend(Main.kt:74)
	at kotlin.coroutines.jvm.internal.BaseContinuationImpl.resumeWith(ContinuationImpl.kt:33)
	at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)
	at java.base/java.util.concurrent.ThreadPoolExecutor.runWorker(ThreadPoolExecutor.java:1136)
	at java.base/java.util.concurrent.ThreadPoolExecutor$Worker.run(ThreadPoolExecutor.java:635)
	at java.base/java.lang.Thread.run(Thread.java:840)
Caused by: com.google.testing.platform.core.error.UtpException: ErrorName: UNKNOWN
NameSpace: DdmlibAndroidDeviceController
ErrorCode: 1
ErrorType: TEST
Message: Failed to install split APK(s): [/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/apk/debug/app-debug.apk]
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDeviceController$executeAsync$deferred$1.invokeSuspend(DdmlibAndroidDeviceController.kt:290)
	at kotlin.coroutines.jvm.internal.BaseContinuationImpl.resumeWith(ContinuationImpl.kt:33)
	at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)
	at kotlinx.coroutines.scheduling.CoroutineScheduler.runSafely(CoroutineScheduler.kt:584)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.executeTask(CoroutineScheduler.kt:793)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.runWorker(CoroutineScheduler.kt:697)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.run(CoroutineScheduler.kt:684)
Caused by: com.android.ddmlib.InstallException: 'package install-create -r -t --user 0 -S 61181975' returns error 'Unknown failure: Exception occurred while executing 'install-create':
java.lang.IllegalStateException: Cannot access system provider: 'settings' before system providers are installed!
at com.android.server.am.ContentProviderHelper.getContentProviderImpl(ContentProviderHelper.java:337)
at com.android.server.am.ContentProviderHelper.getContentProvider(ContentProviderHelper.java:125)
at com.android.server.am.ActivityManagerService.getContentProvider(ActivityManagerService.java:6002)
at android.app.ActivityThread.acquireProvider(ActivityThread.java:6973)
at android.app.ContextImpl$ApplicationContentResolver.acquireProvider(ContextImpl.java:3318)
at android.content.ContentResolver.acquireProvider(ContentResolver.java:2510)
at android.provider.Settings$ContentProviderHolder.getProvider(Settings.java:2737)
at android.provider.Settings$NameValueCache.getStringForUser(Settings.java:2910)
at android.provider.Settings$Global.getStringForUser(Settings.java:15036)
at android.provider.Settings$Global.getString(Settings.java:15024)
at android.provider.Settings$Global.getInt(Settings.java:15229)
at com.android.internal.content.PackageHelper$1.getForceAllowOnExternalSetting(PackageHelper.java:108)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:187)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:147)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:162)
at com.android.server.pm.PackageInstallerService.createSessionInternal(PackageInstallerService.java:776)
at com.android.server.pm.PackageInstallerService.createSession(PackageInstallerService.java:561)
at com.android.server.pm.PackageManagerShellCommand.doCreateSession(PackageManagerShellCommand.java:3143)
at com.android.server.pm.PackageManagerShellCommand.runInstallCreate(PackageManagerShellCommand.java:1456)
at com.android.server.pm.PackageManagerShellCommand.onCommand(PackageManagerShellCommand.java:204)
at com.android.modules.utils.BasicShellCommandHandler.exec(BasicShellCommandHandler.java:97)
at android.os.ShellCommand.exec(ShellCommand.java:38)
at com.android.server.pm.PackageManagerService.onShellCommand(PackageManagerService.java:24627)
at android.os.Binder.shellCommand(Binder.java:950)
at android.os.Binder.onTransact(Binder.java:834)
at android.content.pm.IPackageManager$Stub.onTransact(IPackageManager.java:4818)
at com.android.server.pm.PackageManagerService.onTransact(PackageManagerService.java:8506)
at android.os.Binder.execTransactInternal(Binder.java:1184)
at android.os.Binder.execTransact(Binder.java:1143)'
	at com.android.ddmlib.SplitApkInstallerBase.createMultiInstallSession(SplitApkInstallerBase.java:124)
	at com.android.ddmlib.SplitApkInstaller.install(SplitApkInstaller.java:68)
	at com.android.ddmlib.IDeviceSharedImpl.installPackages(IDeviceSharedImpl.java:395)
	at com.android.ddmlib.internal.DeviceImpl.lambda$installPackages$34(DeviceImpl.java:1491)
	at com.android.ddmlib.internal.DeviceImpl.logRun3(DeviceImpl.java:1833)
	at com.android.ddmlib.internal.DeviceImpl.installPackages(DeviceImpl.java:1488)
	at com.android.ddmlib.internal.DeviceImpl.lambda$installPackages$35(DeviceImpl.java:1503)
	at com.android.ddmlib.internal.DeviceImpl.logRun3(DeviceImpl.java:1833)
	at com.android.ddmlib.internal.DeviceImpl.installPackages(DeviceImpl.java:1499)
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDevice.installPackages(DdmlibAndroidDevice.kt:76)
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDeviceController$executeAsync$deferred$1.invokeSuspend(DdmlibAndroidDeviceController.kt:259)
	... 6 more
•]
Î&
DdmlibAndroidDeviceControllerUNKNOWN"TEST*ƒFailed to install split APK(s): [/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/apk/debug/app-debug.apk]:“%com.google.testing.platform.core.error.UtpException: ErrorName: UNKNOWN
NameSpace: DdmlibAndroidDeviceController
ErrorCode: 1
ErrorType: TEST
Message: Failed to install split APK(s): [/home/runner/work/WOLF-OFFLINE-VIDEO/WOLF-OFFLINE-VIDEO/app/build/outputs/apk/debug/app-debug.apk]
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDeviceController$executeAsync$deferred$1.invokeSuspend(DdmlibAndroidDeviceController.kt:290)
	at kotlin.coroutines.jvm.internal.BaseContinuationImpl.resumeWith(ContinuationImpl.kt:33)
	at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)
	at kotlinx.coroutines.scheduling.CoroutineScheduler.runSafely(CoroutineScheduler.kt:584)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.executeTask(CoroutineScheduler.kt:793)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.runWorker(CoroutineScheduler.kt:697)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.run(CoroutineScheduler.kt:684)
Caused by: com.android.ddmlib.InstallException: 'package install-create -r -t --user 0 -S 61181975' returns error 'Unknown failure: Exception occurred while executing 'install-create':
java.lang.IllegalStateException: Cannot access system provider: 'settings' before system providers are installed!
at com.android.server.am.ContentProviderHelper.getContentProviderImpl(ContentProviderHelper.java:337)
at com.android.server.am.ContentProviderHelper.getContentProvider(ContentProviderHelper.java:125)
at com.android.server.am.ActivityManagerService.getContentProvider(ActivityManagerService.java:6002)
at android.app.ActivityThread.acquireProvider(ActivityThread.java:6973)
at android.app.ContextImpl$ApplicationContentResolver.acquireProvider(ContextImpl.java:3318)
at android.content.ContentResolver.acquireProvider(ContentResolver.java:2510)
at android.provider.Settings$ContentProviderHolder.getProvider(Settings.java:2737)
at android.provider.Settings$NameValueCache.getStringForUser(Settings.java:2910)
at android.provider.Settings$Global.getStringForUser(Settings.java:15036)
at android.provider.Settings$Global.getString(Settings.java:15024)
at android.provider.Settings$Global.getInt(Settings.java:15229)
at com.android.internal.content.PackageHelper$1.getForceAllowOnExternalSetting(PackageHelper.java:108)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:187)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:147)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:162)
at com.android.server.pm.PackageInstallerService.createSessionInternal(PackageInstallerService.java:776)
at com.android.server.pm.PackageInstallerService.createSession(PackageInstallerService.java:561)
at com.android.server.pm.PackageManagerShellCommand.doCreateSession(PackageManagerShellCommand.java:3143)
at com.android.server.pm.PackageManagerShellCommand.runInstallCreate(PackageManagerShellCommand.java:1456)
at com.android.server.pm.PackageManagerShellCommand.onCommand(PackageManagerShellCommand.java:204)
at com.android.modules.utils.BasicShellCommandHandler.exec(BasicShellCommandHandler.java:97)
at android.os.ShellCommand.exec(ShellCommand.java:38)
at com.android.server.pm.PackageManagerService.onShellCommand(PackageManagerService.java:24627)
at android.os.Binder.shellCommand(Binder.java:950)
at android.os.Binder.onTransact(Binder.java:834)
at android.content.pm.IPackageManager$Stub.onTransact(IPackageManager.java:4818)
at com.android.server.pm.PackageManagerService.onTransact(PackageManagerService.java:8506)
at android.os.Binder.execTransactInternal(Binder.java:1184)
at android.os.Binder.execTransact(Binder.java:1143)'
	at com.android.ddmlib.SplitApkInstallerBase.createMultiInstallSession(SplitApkInstallerBase.java:124)
	at com.android.ddmlib.SplitApkInstaller.install(SplitApkInstaller.java:68)
	at com.android.ddmlib.IDeviceSharedImpl.installPackages(IDeviceSharedImpl.java:395)
	at com.android.ddmlib.internal.DeviceImpl.lambda$installPackages$34(DeviceImpl.java:1491)
	at com.android.ddmlib.internal.DeviceImpl.logRun3(DeviceImpl.java:1833)
	at com.android.ddmlib.internal.DeviceImpl.installPackages(DeviceImpl.java:1488)
	at com.android.ddmlib.internal.DeviceImpl.lambda$installPackages$35(DeviceImpl.java:1503)
	at com.android.ddmlib.internal.DeviceImpl.logRun3(DeviceImpl.java:1833)
	at com.android.ddmlib.internal.DeviceImpl.installPackages(DeviceImpl.java:1499)
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDevice.installPackages(DdmlibAndroidDevice.kt:76)
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDeviceController$executeAsync$deferred$1.invokeSuspend(DdmlibAndroidDeviceController.kt:259)
	... 6 more
Á6
¾6*ù'package install-create -r -t --user 0 -S 61181975' returns error 'Unknown failure: Exception occurred while executing 'install-create':
java.lang.IllegalStateException: Cannot access system provider: 'settings' before system providers are installed!
at com.android.server.am.ContentProviderHelper.getContentProviderImpl(ContentProviderHelper.java:337)
at com.android.server.am.ContentProviderHelper.getContentProvider(ContentProviderHelper.java:125)
at com.android.server.am.ActivityManagerService.getContentProvider(ActivityManagerService.java:6002)
at android.app.ActivityThread.acquireProvider(ActivityThread.java:6973)
at android.app.ContextImpl$ApplicationContentResolver.acquireProvider(ContextImpl.java:3318)
at android.content.ContentResolver.acquireProvider(ContentResolver.java:2510)
at android.provider.Settings$ContentProviderHolder.getProvider(Settings.java:2737)
at android.provider.Settings$NameValueCache.getStringForUser(Settings.java:2910)
at android.provider.Settings$Global.getStringForUser(Settings.java:15036)
at android.provider.Settings$Global.getString(Settings.java:15024)
at android.provider.Settings$Global.getInt(Settings.java:15229)
at com.android.internal.content.PackageHelper$1.getForceAllowOnExternalSetting(PackageHelper.java:108)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:187)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:147)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:162)
at com.android.server.pm.PackageInstallerService.createSessionInternal(PackageInstallerService.java:776)
at com.android.server.pm.PackageInstallerService.createSession(PackageInstallerService.java:561)
at com.android.server.pm.PackageManagerShellCommand.doCreateSession(PackageManagerShellCommand.java:3143)
at com.android.server.pm.PackageManagerShellCommand.runInstallCreate(PackageManagerShellCommand.java:1456)
at com.android.server.pm.PackageManagerShellCommand.onCommand(PackageManagerShellCommand.java:204)
at com.android.modules.utils.BasicShellCommandHandler.exec(BasicShellCommandHandler.java:97)
at android.os.ShellCommand.exec(ShellCommand.java:38)
at com.android.server.pm.PackageManagerService.onShellCommand(PackageManagerService.java:24627)
at android.os.Binder.shellCommand(Binder.java:950)
at android.os.Binder.onTransact(Binder.java:834)
at android.content.pm.IPackageManager$Stub.onTransact(IPackageManager.java:4818)
at com.android.server.pm.PackageManagerService.onTransact(PackageManagerService.java:8506)
at android.os.Binder.execTransactInternal(Binder.java:1184)
at android.os.Binder.execTransact(Binder.java:1143)':¿!com.android.ddmlib.InstallException: 'package install-create -r -t --user 0 -S 61181975' returns error 'Unknown failure: Exception occurred while executing 'install-create':
java.lang.IllegalStateException: Cannot access system provider: 'settings' before system providers are installed!
at com.android.server.am.ContentProviderHelper.getContentProviderImpl(ContentProviderHelper.java:337)
at com.android.server.am.ContentProviderHelper.getContentProvider(ContentProviderHelper.java:125)
at com.android.server.am.ActivityManagerService.getContentProvider(ActivityManagerService.java:6002)
at android.app.ActivityThread.acquireProvider(ActivityThread.java:6973)
at android.app.ContextImpl$ApplicationContentResolver.acquireProvider(ContextImpl.java:3318)
at android.content.ContentResolver.acquireProvider(ContentResolver.java:2510)
at android.provider.Settings$ContentProviderHolder.getProvider(Settings.java:2737)
at android.provider.Settings$NameValueCache.getStringForUser(Settings.java:2910)
at android.provider.Settings$Global.getStringForUser(Settings.java:15036)
at android.provider.Settings$Global.getString(Settings.java:15024)
at android.provider.Settings$Global.getInt(Settings.java:15229)
at com.android.internal.content.PackageHelper$1.getForceAllowOnExternalSetting(PackageHelper.java:108)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:187)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:147)
at com.android.internal.content.PackageHelper.resolveInstallVolume(PackageHelper.java:162)
at com.android.server.pm.PackageInstallerService.createSessionInternal(PackageInstallerService.java:776)
at com.android.server.pm.PackageInstallerService.createSession(PackageInstallerService.java:561)
at com.android.server.pm.PackageManagerShellCommand.doCreateSession(PackageManagerShellCommand.java:3143)
at com.android.server.pm.PackageManagerShellCommand.runInstallCreate(PackageManagerShellCommand.java:1456)
at com.android.server.pm.PackageManagerShellCommand.onCommand(PackageManagerShellCommand.java:204)
at com.android.modules.utils.BasicShellCommandHandler.exec(BasicShellCommandHandler.java:97)
at android.os.ShellCommand.exec(ShellCommand.java:38)
at com.android.server.pm.PackageManagerService.onShellCommand(PackageManagerService.java:24627)
at android.os.Binder.shellCommand(Binder.java:950)
at android.os.Binder.onTransact(Binder.java:834)
at android.content.pm.IPackageManager$Stub.onTransact(IPackageManager.java:4818)
at com.android.server.pm.PackageManagerService.onTransact(PackageManagerService.java:8506)
at android.os.Binder.execTransactInternal(Binder.java:1184)
at android.os.Binder.execTransact(Binder.java:1143)'
	at com.android.ddmlib.SplitApkInstallerBase.createMultiInstallSession(SplitApkInstallerBase.java:124)
	at com.android.ddmlib.SplitApkInstaller.install(SplitApkInstaller.java:68)
	at com.android.ddmlib.IDeviceSharedImpl.installPackages(IDeviceSharedImpl.java:395)
	at com.android.ddmlib.internal.DeviceImpl.lambda$installPackages$34(DeviceImpl.java:1491)
	at com.android.ddmlib.internal.DeviceImpl.logRun3(DeviceImpl.java:1833)
	at com.android.ddmlib.internal.DeviceImpl.installPackages(DeviceImpl.java:1488)
	at com.android.ddmlib.internal.DeviceImpl.lambda$installPackages$35(DeviceImpl.java:1503)
	at com.android.ddmlib.internal.DeviceImpl.logRun3(DeviceImpl.java:1833)
	at com.android.ddmlib.internal.DeviceImpl.installPackages(DeviceImpl.java:1499)
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDevice.installPackages(DdmlibAndroidDevice.kt:76)
	at com.android.tools.utp.plugins.deviceprovider.ddmlib.DdmlibAndroidDeviceController$executeAsync$deferred$1.invokeSuspend(DdmlibAndroidDeviceController.kt:259)
	at kotlin.coroutines.jvm.internal.BaseContinuationImpl.resumeWith(ContinuationImpl.kt:33)
	at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)
	at kotlinx.coroutines.scheduling.CoroutineScheduler.runSafely(CoroutineScheduler.kt:584)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.executeTask(CoroutineScheduler.kt:793)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.runWorker(CoroutineScheduler.kt:697)
	at kotlinx.coroutines.scheduling.CoroutineScheduler$Worker.run(CoroutineScheduler.kt:684)
