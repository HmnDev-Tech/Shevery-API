# Shevery-API

**Shevery-API** is the official, low-latency Privilege API for [Shevery](https://github.com/HmnDev-Tech/shevery). It provides direct access to privileged Binder transactions, one-shot bounded shell execution (`execFast`), `UserService` processes, interactive `rish` PTY sessions, and system properties under ADB (`UID 2000`) or Root (`UID 0`) without relying on the legacy Shizuku `API_V23` permission stack.

## Architecture & Permission Separation

| Channel | Permission | Owner Package | Provider Authority |
| :--- | :--- | :--- | :--- |
| **Shevery Native API** | `com.hamondev.shevery.permission.PRIVILEGED_API` | `com.hamondev.shevery` | `${applicationId}.shevery` |
| **Shizuku Legacy Stub** | `moe.shizuku.manager.permission.API_V23` | `moe.shizuku.privileged.api` (Stub) | `${applicationId}.shizuku` |

### Key Capabilities & Hardening

- **Fast-Pull Binder Acquisition (`SheveryPrivilege.connectFast(context)`)**: Unlike legacy Shizuku clients that passively wait for `IActivityManager` process/UID observers and retry backoffs, `SheveryProvider` and `SheveryPrivilege.connectFast(context)` pull the active server binder directly from `content://com.hamondev.shevery.shevery` (`METHOD_REQUEST_BINDER`) via a provider call. The subsequent attach handshake is asynchronous.
- **Zero-Stub Raw Parcel Codec (`LegacyParcelCodec`)**: Inspects raw `BUNDLE_MAGIC_NATIVE` (`0x4C444E42`) parcel bytes (including Android 13+ lazy parcelables) before `BaseBundle.unparcel()` is triggered, preventing `ClassNotFoundException` / `BadParcelableException` across isolated classloaders.
- **One-Shot Fast Execution (`SheveryPrivilege.execFast`)**: Executes short-lived commands over a single flat Parcel transaction (`BINDER_TRANSACTION_execFast`) with bounded output (`256 KB` max per stream) and configurable timeout (`30s` default) without spawning 3 separate `ParcelFileDescriptor` pipe transfer threads.
- **Fine-Grained Capability Bitmasks (`CAP_*`)**: Supports per-capability enforcement and inspection (`CAP_SHELL_EXEC`, `CAP_BINDER_PROXY`, `CAP_USER_SERVICE`, `CAP_SYSTEM_PROPS`).
- **Hardened Server & IPC Security**:
  - **Direct Process Execution**: Executes command arrays directly via `Runtime.exec(cmd, env, dir)` without shell interpolation (`sh -c`) or command-line concatenation.
  - **Self-Binder Privilege Escalation Guard**: Rejects `transactRemote` calls targeting local `Binder` instances of the server process itself so normal granted clients cannot invoke manager-only endpoints after `Binder.clearCallingIdentity()`.
  - **Untrusted Bundle Confinement**: Confines incoming server `Bundle` arguments to the framework `ClassLoader` (`Bundle.class.getClassLoader()`) prior to unparceling.
  - **Multi-User `UserService` Isolation & JNI Abort Protection**: Keys `UserServiceRecord` entries by `userId:packageName:tagOrClass`, caches `interfaceDescriptor` on binder attach to avoid synchronous round-trips or `writeInterfaceToken(null)` JNI aborts during `destroy()`, and initializes `ActivityThread$AppBindData` prior to `LoadedApk.makeApplication()`.
  - **Hardened `rish` PTY Lifecycle**: Fixes `stderr` pipe descriptor routing, closes PTY master descriptors (`ptmx`) on process exit, detaches native transfer pthreads (`pthread_detach`), monitors output pipe reader loss via `poll()`, terminates child process groups cleanly via `waitid` + `kill(-pid, SIGKILL)`, and reaps uncollected exited hosts.

## Integration Guide

### 1. Gradle Dependencies

Add the Shevery-API Maven repository in `settings.gradle` (or `settings.gradle.kts`):

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://raw.githubusercontent.com/HmnDev-Tech/Shevery-API/maven") }
    }
}
```

Then add the dependencies in your module's `build.gradle` (or `build.gradle.kts`):

```groovy
dependencies {
    implementation "com.hamondev.shevery.api:api:14.6.4"
    implementation "com.hamondev.shevery.api:provider:14.6.4"
}
```

### 2. Register `SheveryProvider` in `AndroidManifest.xml`

```xml
<uses-permission android:name="com.hamondev.shevery.permission.PRIVILEGED_API" />

<application>
    <provider
        android:name="com.hamondev.shevery.api.SheveryProvider"
        android:authorities="${applicationId}.shevery"
        android:multiprocess="false"
        android:enabled="true"
        android:exported="true" />
</application>
```

### 3. Acquire Binder, Check Capabilities & Execute Commands (14.7 candidate)

```java
import android.content.pm.PackageManager;
import com.hamondev.shevery.api.SheveryApiConstants;
import com.hamondev.shevery.api.SheveryPrivilege;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_CODE_SHEVERY = 100;
    private final ExecutorService ipc = Executors.newSingleThreadExecutor();

    private final SheveryPrivilege.OnPermissionResultListener permListener =
            (requestCode, grantResult) -> {
                if (requestCode == REQ_CODE_SHEVERY &&
                        grantResult == PackageManager.PERMISSION_GRANTED) {
                    ipc.execute(this::runPrivilegedTask);
                }
            };

    private final SheveryPrivilege.OnBinderReceivedListener readyListener = () ->
            ipc.execute(() -> {
                if (SheveryPrivilege.isGranted()) {
                    runPrivilegedTask();
                } else {
                    SheveryPrivilege.requestPermission(REQ_CODE_SHEVERY);
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SheveryPrivilege.addPermissionResultListener(permListener);
        SheveryPrivilege.addBinderReceivedListenerSticky(readyListener);
        SheveryPrivilege.connectAsync(this);
    }

    private void runPrivilegedTask() {
        if (SheveryPrivilege.hasCapability(SheveryApiConstants.CAP_SHELL_EXEC)) {
            SheveryPrivilege.ExecResult res = SheveryPrivilege.execFast(new String[]{"id"});
            if (!res.timedOut && res.exitCode == 0) {
                String out = res.getOutputText();
            }
        }
    }

    @Override
    protected void onDestroy() {
        SheveryPrivilege.removePermissionResultListener(permListener);
        SheveryPrivilege.removeBinderReceivedListener(readyListener);
        ipc.shutdownNow();
        super.onDestroy();
    }
}
```

### 4. Wrap System Services (`SheveryBinderWrapper`)

```java
IBinder rawBinder = SheveryPrivilege.getSystemService("package");
IPackageManager pm = IPackageManager.Stub.asInterface(rawBinder);
```

## Next SDK candidate (14.7.0)

The published stable coordinates above remain 14.6.4 until the next release is verified.
The candidate introduces a single connection snapshot shared by both Java facades.
Observe state changes with `SheveryPrivilege.observe()` and close the subscription when
the owner is destroyed. `connectFast()` reports success only after the handshake.
Use `connectAsync()` plus a sticky listener for non-blocking initialization.
Run command execution, permission queries, and other synchronous IPC off the main thread.

Capability bits are observations from the last server callback, and do not authorize
operations. Unknown capabilities are masked. Servers that omit the capability field
are treated conservatively. `hasAllCapabilities()` requires a nonzero mask.
The server continues to enforce privileges on every operation.

| Client | Server | Behavior |
|---|---|---|
| 14.7 candidate | 14.7 server | Shared session, capability negotiation, batched property reads |
| 14.7 candidate | Earlier Shevery | Compatible attach and individual property reads |
| Earlier client | 14.7 server | Existing AIDL descriptors and transaction IDs retained |

Optional Kotlin module `com.hamondev.shevery.api:flow:14.7.0` (candidate):

```kotlin
val state = lifecycleScope.connectionState()
lifecycleScope.launch {
    val snapshot = applicationContext.awaitReady(timeoutMillis = 10_000)
    // A ready transport can still require permission.
}
```

Import the extensions from `com.hamondev.shevery.api.flow`. The caller owns
the coroutine scope. Cancelling a wait closes its observer but does not cancel an
already running Binder transaction. Reconnect attempts are bounded, and no command
or UserService operation is automatically replayed. UserService identity remains
package plus an explicit stable tag (or the class name when omitted), scoped to
the Android user on the server. Use distinct tags for distinct services. A
version upgrade rotates the local callback so the previous service cannot
disconnect the replacement.

`SheverySystemProperties.getAll(keys, cancellation)` reads up to 32 ordered properties
using one negotiated read-only transaction. Older servers use individual reads.
Cancellation discards the result or prevents further fallback reads. A batch is not
atomic, and any failed read fails the call. Java callers can continue to use the
existing single-property methods.

## Github Workflows

### 1. Releases

Pushes to `main` and `dev` use conventional commits to determine the next
version. `main` releases are stable and update `manifest.gradle`.
Both publish to the `maven` branch and GitHub Packages, then create a GitHub
release. The Maven branch retains older versions.
The release script publishes the `aidl`, `shared`, `api`, and `provider`
modules; add any new publishable modules to that list.

Publishing is not atomic across GitHub Packages, the Maven branch, and GitHub
Releases. If publishing fails after a tag is created, inspect the failed run and
the three destinations before repairing or retrying the affected publication;
rerunning semantic-release alone will not republish an already tagged version.

### 2. Forks

Before enabling the workflow, create `dev` and `maven` in the repository,
populate `maven` with the existing Maven repository, and import the existing
`vX.Y.Z` release tags into the repository. The latest reachable tag must
represent the last published release else version on fork will not match main
repo.

## Credits & Acknowledgements

Shevery-API builds upon the Android privileged IPC ecosystem and incorporates architectural and security improvements from the following projects:

- **[kerneldroid / Nightzuku API](https://github.com/kerneldroid/nightzuku-api)** (`kerneldroid`):
  - Zero-stub raw `Parcel` inspection (`LegacyParcelCodec`) with Android 13+ lazy-parcelable support.
  - One-shot bounded command execution (`execFast` / `ExecResult`) and fine-grained capability bitmasks (`CAP_SHELL_EXEC`, `CAP_BINDER_PROXY`, `CAP_USER_SERVICE`, `CAP_SYSTEM_PROPS`).
  - `ActivityThread$AppBindData` reflection initialization in `UserService` for reliable `Application.onCreate()` execution under `app_process`.
  - Cross-API `IContentProviderUtils.callCompat` with `AttributionSource` support and `LinkageError` fallback.
  - Thread-safe `SystemServiceHelper` binder liveness validation (`pingBinder()`) and `RemoteProcessHolder` `unlinkTokenToDeath()` cleanup.
  - Client-side `RishTerminal` `stderr` descriptor fix, `setWindowSize` reply parcel fix, and pipe descriptor cleanup.
- **[d4rken-org / Porter API](https://github.com/d4rken-org/porter-api)** (`d4rken-org`):
  - `transactRemote` local server-binder privilege escalation check (`targetBinder instanceof Binder`).
  - Untrusted `Bundle` framework `ClassLoader` confinement (`confineToFramework`).
  - `UserServiceRecord` cached `interfaceDescriptor` lookup (preventing `writeInterfaceToken(null)` JNI aborts and wedged-binder round-trips on `destroy()`), `broadcastBinderDied()` notification on pre-attach failure, and multi-user (`userId`) service key isolation in `UserServiceManager`.
  - Native `rish` (`porsh`) PTY/process-group hardening: `O_CLOEXEC` / `FD_CLOEXEC` descriptor hygiene, `F_DUPFD_CLOEXEC` per-thread `ptmx` duplication, `poll()` output reader failure detection (`watch_out`), `waitid` + `kill(-pid, SIGKILL)` process-group termination, dual `stdout`/`stderr` drain synchronization (`atomic_int pending`), `routable(tty)` pipe routing, and uncollected exited host reaping in `RishService` / `RishHost`.
- **[RikkaApps / Shizuku-API](https://github.com/RikkaApps/Shizuku-API)** (`RikkaW` and contributors):
  - Original Shizuku AIDL interfaces, `UserService` concept, `rish` foundation, and compatibility layer.

## License

MIT License
