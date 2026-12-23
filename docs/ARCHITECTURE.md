# Architecture

The Android app is branded **KubeDeck** (`app_name` in `res/values/strings.xml`), with source
application id `dev.rafa.kubemobile`. One Gradle module, `:app` (`settings.gradle.kts` includes only
`:app`), namespace `dev.rafa.kubemobile`. All source lives under
`app/src/main/java/dev/rafa/kubemobile/`.

## Module and package layout

| Package | Files | Responsibility |
| --- | --- | --- |
| (root) | `MainActivity.kt`, `CrashLog.kt` | Single activity. Installs `CrashLog`, calls `enableEdgeToEdge()`, sets `KubeTheme { KubeRoot() }`, and obtains the one `AppViewModel` via `viewModel()`. `CrashLog` writes the stack trace of an uncaught exception to `filesDir/last_crash.txt`, which Settings shows after the next launch. |
| `config` | `ClusterProfile.kt`, `KubeconfigParser.kt`, `KeystoreCrypto.kt`, `CloudAuth.kt` | The persisted connection record and its security. `ClusterProfile` is the flattened `cluster` + `context` + `user` triple. `KubeconfigParser` turns kubeconfig YAML into profiles and collects warnings. `KeystoreCrypto` is the AES-256-GCM / AndroidKeyStore primitive. `CloudAuth` is a managed cluster's identity and credential at its provider, and `ExecPlugins` reads a kubeconfig `exec` block as one. |
| `data` | `ClusterStore.kt`, `KubeRepository.kt`, `Cancellation.kt` | Storage and orchestration. `ClusterStore` encrypts profiles into DataStore. `KubeRepository` owns the sessions, their discovery snapshots and every resource operation; `ClusterSession` is a live connection plus its catalog and namespace list. `runCatchingCancellable` is `runCatching` that rethrows a `CancellationException`, so a load that was replaced by a newer one never reports a failure. |
| `k8s` | `Http.kt`, `Api.kt`, `Json.kt`, `Yaml.kt`, `Pem.kt`, `Transport.kt`, `PortForward.kt`, `SpdyStream.kt`, `SpdyDictionary.kt` | The wire layer. TLS-configured OkHttp clients, REST verbs, API discovery, JSON/YAML utilities, PEM handling, and the streaming transports (logs, watch, exec, metrics) plus the SPDY/3.1 port-forward implementation. |
| `k8s/cloud` | `Cloud.kt`, `DigitalOcean.kt`, `AwsEks.kt`, `GoogleGke.kt`, `AzureAks.kt` | Sign-in to managed clusters without the provider's CLI: one `CloudBackend` per provider that lists clusters and mints the API server token, the plain HTTPS client they are asked through, and the in-memory token cache. See [Managed clusters](#managed-clusters). |
| `ops` | `Status.kt`, `HelmOps.kt`, `GitOps.kt` | Domain interpretation and controller operations. Health/condition interpretation, Helm 3 release decoding and uninstall (Helm 2 Tiller config maps are found by label, but their protobuf payload is not decoded), and Flux / Argo CD / workload-lifecycle / node (cordon, drain) actions — all as plain API-server calls. |
| `ui` | `Navigation.kt`, `AppViewModel.kt`, `ScreenViewModel.kt`, `UiSupport.kt`, `Theme.kt`, `components/Common.kt` | App shell, navigation graph, app-wide state, the central `Spacing` scale, formatting/errors/colour helpers, theme and shared composables. |
| `ui/*` | `clusters/`, `browse/`, `detail/`, `helm/`, `flux/`, `argo/`, `events/`, `settings/` | One directory per screen area, including the cluster-summary landing destination. `detail/WorkloadPods.kt` is the shared workload→pods resolver used by the detail screen's Pods tab and merged log view; `detail/StreamBatching.kt` is the batching the log and terminal view models share; `flux/DashboardLists.kt` is the cluster-wide list with a per-namespace fallback that the Flux and Argo CD dashboards share. See [FEATURES.md](FEATURES.md). |
| `ui/components` | `Common.kt`, `Dialogs.kt` | Shared primitives. `TabStrip` is one horizontally scrolling row of pill-shaped tabs, the selected one filled with `primaryContainer` and the others outlined; Object detail, Helm release detail and GitOps use it. `DetailTopBar`, `NamespaceChip` and `NamespaceSheet` are shared by Browse, the resource list and Events; `ConnectionGate` is what Cluster summary, Browse, the resource list, Object detail, the GitOps dashboards, Helm release detail and Events show without a session. `Dialogs.kt` holds `ConfirmActionDialog` and `ScaleDialog`, which Object detail uses. |
| `update` | `UpdateManager.kt`, `UpdateModels.kt` | Self-update outside an app store. `UpdateManager` asks `api.github.com/repos/rinci-labs/kubedeck/releases/latest`, compares the tag with `BuildConfig.VERSION_NAME`, downloads the release's `.apk` asset into the cache directory and, before handing it to the system installer through a `FileProvider`, checks its SHA-256 against the release's `SHA256SUMS.txt` (when the release has one), its package name, and its signing certificate against the installed app's. `AppViewModel` checks when it is created if the last check is 24 hours old; Settings has the manual check. |

```mermaid
flowchart TD
    A["Compose screens<br/>ui/&lt;area&gt;/*Screen.kt"] --> B["Screen view models<br/>ui/&lt;area&gt;/*ViewModel.kt"]
    B --> C["AppViewModel<br/>single live ClusterSession"]
    C --> D["KubeRepository<br/>sessions + discovery snapshots"]
    D --> E["KubeConnection<br/>auth headers, URL building"]
    E --> F["ClientFactory + OkHttp<br/>TLS, pool, proxy"]
    F --> G["Kubernetes API server"]
    D --> H["ops/Status, HelmOps, GitOps"]
    H --> E
    B --> I["k8s/Transport, PortForward<br/>logs, exec, watch, SPDY"]
    I --> E
```

## Request path

The path a normal read or write takes, in order:

1. **Screen.** A composable under `ui/<area>/` reads state from its view model with
   `collectAsStateWithLifecycle()`. Screens that need personal state build their view model with
   the `screenViewModel` helper (`ui/ScreenViewModel.kt`), which wires the app-wide `AppViewModel`
   and a `SavedStateHandle` into a factory built by `viewModelFactory { initializer { … } }`.
2. **Screen view model.** It resolves the resource identity into an `ApiResource` against the live
   catalog and calls the repository on `viewModelScope`. It never touches OkHttp.
3. **`AppViewModel`** (`ui/AppViewModel.kt`) holds the *single* live `ClusterSession` in
   `sessionState: StateFlow<SessionState>` (`Idle` / `Connecting` / `Ready` / `Failed`) and exposes
   `session`, `catalog`, `namespaces`, `profiles`, `activeId`. Its `connect(profile)` is
   mutex-guarded, so concurrent callers share one attempt, and it reuses the live session only
   while that session's profile still connects the same way (`connectsLike`: everything but the
   name, context name, default namespace, source and timestamps is equal). Screen view models
   reach the API as `app.repository.*` with `app.session`.
4. **`KubeRepository`** (`data/KubeRepository.kt`) is the only place that knows HTTP verbs for
   resources. It looks the resource up in `session.catalog`, builds the path from
   `ApiResource.basePath(namespace)` / `collectionPath(namespace)`, and calls
   `session.connection`. A change to an ordinary object touches no cache. After a successful
   `create`/`apply`/`replace`/`delete`/`patchField` on a CustomResourceDefinition or an APIService
   it drops that cluster's session and stored discovery (`discoveryMayHaveChanged`), so the next
   session discovers the cluster again.
5. **`KubeConnection`** (`k8s/Http.kt`) builds the URL (`url(path, query)` appends path segments to
   the profile's base URL), adds `Authorization` (bearer token, else HTTP Basic, else nothing) and a
   `User-Agent` (`kubemobile/1.0 (android)`), serialises the JSON body, and picks the ordinary or
   the streaming OkHttp client. `execute()` runs on `Dispatchers.IO`. A GET is cancelled together
   with its coroutine (`executeCancellable`), so leaving a screen stops the download it asked for;
   every other method runs to the end. A successful body is decoded from the response stream
   (`decodeFromStream`) rather than from one string.
6. **OkHttp.** `ClientFactory.shared` caches clients per cluster. A non-2xx response becomes a
   `KubeApiException(code, reason, bodyText)` carrying the Kubernetes `Status` message; `toUiError`
   then maps it to the user-facing title/detail shown by `ErrorState` and snackbars.

Reads go through `get`; writes through `post` / `put` / `patch` / `delete`. `patch` defaults to
`application/json-patch+json` (`KubeConnection.JSON_PATCH`), with
`application/merge-patch+json` (`MERGE_PATCH`) and `application/strategic-merge-patch+json`
(`STRATEGIC_MERGE_PATCH`) selected explicitly where the object's semantics require them.

## Discovery, and why it is cached

`Discovery.load(connection)` (`k8s/Api.kt`) walks the discovery documents:

1. `GET /api` → core `versions` (e.g. `v1`).
2. `GET /apis` → every API group with its `versions[]` and `preferredVersion`.
3. `GET /api/<version>` for each core version, and `GET /apis/<group>/<version>` for **every served
   version of every group** — not just the preferred one. This is deliberate: kinds that exist only
   in a non-preferred version (for example Flux `Alert`/`Provider` under
   `notification.toolkit.fluxcd.io/v1beta3`) would otherwise be invisible. Steps 1 and 2 are
   requested together and these resource lists at most eight at a time (`PARALLEL_REQUESTS`). The
   answers are joined in a fixed order, core first and then the groups as `/apis` lists them,
   because `dedupe` keeps the first of two equally ranked entries.
4. `parseResources` drops sub-resources (any name containing `/`, such as `pods/log`) and any
   resource that supports neither `list` nor `get`.
5. `dedupe` collapses the version union to exactly one `ApiResource` per
   `(group, plural name)`: the group's preferred version when it defines the resource, otherwise the
   most stable version by `versionRank` (`v2` > `v1` > `v1beta2` > `v1alpha1`). Keying on the plural
   name rather than the kind keeps distinct resources such as `replicationcontrollers` separate.
   Every caller — `ApiCatalog.forKind`/`forResource`, `create`/`apply`/`replace` and the UI's route
   key — assumes one addressable resource per kind, which is what makes this necessary.

Each group version is fetched independently inside `runCatchingCancellable`, so a version that
404s, is forbidden, or fails to parse contributes nothing instead of breaking the whole snapshot.
Cancellation is passed on, so an abandoned discovery never returns a catalog with holes in it.

Because discovery is a dozen-plus round trips and changes rarely, the resulting `ApiCatalog` is:

- held on the `ClusterSession` (`session.catalog`), and
- written to a JSON file at `context.filesDir/discovery/<profileId>.json`.

`KubeRepository.loadCatalog` uses a stored file whatever its age, so a cluster that was opened
before is usable at once; only a first visit or a forced reload waits for discovery. When the file
is older than **10 minutes** (`KubeRepository.CATALOG_TTL_MS`), discovery also runs in the
background on the repository's `refreshScope` (the `AppViewModel`'s `viewModelScope`). A refresh
that fails changes nothing. One that succeeds, for a session the repository still holds, rewrites
the file and, when the catalog differs, replaces `session.catalog` and emits the session on
`catalogRefreshed`; `AppViewModel` then publishes `SessionState.Ready` again so the screens read
the new catalog. When a discovery that was waited for fails (offline, forbidden), a stored file
that can still be read is used instead; otherwise the error surfaces. The catalog is what makes
**any CRD browsable without per-operator code** — the UI enumerates whatever the server advertises.

The Settings screen reports the snapshot size (`<n> API groups · <n> resource kinds`) and offers
*Reload discovery*, which calls `AppViewModel.reloadDiscovery()` →
`repository.invalidate(profileId)` → a forced re-fetch.

**Lists are not cached.** `KubeRepository.list` sends every call to the API server: one page of
`limit` objects (500 unless the caller says otherwise), with `continueToken` for the next.
`invalidate(clusterId)` drops that cluster's OkHttp clients, forgets its session and deletes its
discovery file. `AppViewModel` calls it when an edit or a re-import changes a profile's address,
TLS settings or credentials (`update`, `upsert`), when a cluster is removed, and for *Reload
discovery*. Without an id it drops every session and client and keeps the discovery files.

## Credential storage

Two layers, in `data/ClusterStore.kt` and `config/KeystoreCrypto.kt`:

1. **Serialisation** — the profile list is encoded with `kotlinx.serialization`
   (`KubeJson`, `ListSerializer(ClusterProfile.serializer())`).
2. **Encryption** — `KeystoreCrypto.encryptText` encrypts the JSON with `AES/GCM/NoPadding`, a
   256-bit key generated under alias `kubemobile.store.v1` in the `AndroidKeyStore`, a random
   12-byte IV, and a 128-bit tag. The stored blob is `iv || ciphertext||tag`; the caller Base64s it.
   The key is created on first use with `setRandomizedEncryptionRequired(true)` and never leaves the
   keystore.
3. **Persistence** — a DataStore Preferences file named `clusters`, under the keys
   `profiles.v1` (the Base64 blob) and `active.v1` (the active profile id).

Decoding is best-effort: a failure (for example a key that no longer exists) yields an empty list
rather than a crash. `upsert` replaces any existing entry with the same `server|contextName`
identity, so re-importing an evolving kubeconfig updates rather than duplicates. Mutations also
repair the active id if it no longer matches a stored profile.

Consequences worth knowing: `android:allowBackup="false"` means profiles are not backed up, and
because the key is per-install, a restored copy of the DataStore file on another device is
undecryptable by design.

## Managed clusters

A kubeconfig for a managed cluster has no credential in it. Its `user` is an `exec` block naming a
program that prints a short-lived bearer token, and a phone cannot run a program. KubeDeck does
what the program does, in `k8s/cloud`:

| Provider | Program replaced | Credential stored | How the token is made |
| --- | --- | --- | --- |
| DigitalOcean | `doctl kubernetes cluster kubeconfig exec-credential` | API token | `GET /v2/kubernetes/clusters/{id}/credentials?expiry_seconds=3600`, the call `doctl` makes, with a one-hour life asked for |
| Amazon EKS | `aws eks get-token`, `aws-iam-authenticator` | access key, optional session token | a presigned STS `GetCallerIdentity` URL (SigV4, `x-k8s-aws-id` signed), base64url-encoded after `k8s-aws-v1.`; nothing is sent to AWS |
| Google GKE | `gke-gcloud-auth-plugin` | service account key file | an RS256 JWT exchanged at `oauth2.googleapis.com/token` for an access token |
| Azure AKS | `kubelogin` | service principal (tenant, client id, secret) | OAuth 2.0 client credentials for the Entra ID server application of AKS-managed Entra ID (`CloudAuth.AKS_SERVER_ID`); a kubeconfig's own `--server-id` is not used |

**Where it plugs in.** `ClusterProfile.cloud` holds a `CloudAuth`. When it is set,
`ClientFactory.build` adds an application interceptor (`cloudSignIn`) that puts
`Authorization: Bearer <token>` on every request, so REST calls, log streams and the exec and
port-forward WebSockets are all signed the same way. A 401 drops the token and the request is
sent once more with a new one.

**Tokens** live in `CloudTokens`, in memory only, one per profile. A token is asked for when a
request needs one and the last is missing or within a minute of its end; concurrent requests share
one call to the provider. Nothing runs on a timer.

**Two ways in.** `ExecPlugins.recognise` maps the `exec` block of an imported kubeconfig to a
`CloudAuth` without a secret; the Clusters screen then asks for the credential before the first
connection (`ClusterProfile.needsCloudSecret`). Or the user enters a credential first and
`CloudBackend.clusters` lists what it can see: all of a DigitalOcean account, one AWS region, one
Google project, one or every Azure subscription. `CloudBackend.resolve` then fills in the endpoint
and CA where the list did not carry them.

**A credential on an imported cluster.** A kubeconfig says where the token is sent: its `server`,
under its own CA or with verification off. So `ClustersViewModel.saveCloudCredential` does not
store the credential as typed. It lists the provider's clusters with it, and `Cloud.adopt` accepts
the profile only if one of them is at the profile's host (compared without case, port or path);
otherwise the save fails and says so. The adopted profile gets the provider's `CloudAuth` for
that cluster and, where the provider supplies a CA (in the list, or through
`CloudBackend.resolve`), that CA with `insecureSkipTlsVerify` set to false. A cluster the provider
lists at another address than the kubeconfig uses cannot be adopted: for GKE only the `endpoint`
field of Google's list is read, so a private or DNS-based endpoint does not match.

**Trust.** The provider APIs are reached through a separate OkHttp client that trusts the system
certificate authorities only: a cluster's own CA or its *Skip TLS verification* switch never applies
to the cloud that hands out its tokens. The credential is part of the profile, so it is encrypted
at rest as described under [Credential storage](#credential-storage). When the same kubeconfig is
imported again over a cluster that has its credential, `ClusterStore.keepSignIn` keeps the stored
`CloudAuth` together with the stored CA, *Skip TLS verification* setting, TLS server name and
proxy, so a file that repeats the address and context name cannot move a stored credential under
trust settings of its own.

None of the four sign-ins has been run against its real provider; they are covered by unit tests
against a mock server and, for AWS, the published SigV4 test vectors.

## Transports

| Feature | Endpoint | Protocol |
| --- | --- | --- |
| List/get/create/replace/patch/delete/scale | `/api/...`, `/apis/...` | REST over HTTPS, JSON bodies. `pods/.../log` writes are not used; patches carry a JSON-patch, merge-patch or strategic-merge-patch content type. |
| Logs | `GET /api/v1/namespaces/<ns>/pods/<pod>/log` | **Plain-text streaming GET.** `follow`, `tailLines`, `timestamps`, `previous`, `container`, `sinceSeconds` are query parameters. `Logs.stream` runs the call on the streaming client and reads it line by line with `body.source().readUtf8Line()` (`lineStream`); cancelling the flow cancels the call, which is what releases a read blocked on a quiet pod. No `Accept` header is sent on purpose — asking for `text/plain` makes the API server answer 406. `Logs.streamMerged` runs one `stream` per pod into a `channelFlow`, optionally prefixing each line with `pod | `; a pod that ends or fails mid-stream only drops its own output, and a failure is rethrown only when no line was ever produced. |
| Watch | `GET <collection>?watch=true` | **Streaming GET**, one JSON document per line (`{"type":…,"object":…}`). `Watches.stream` in `k8s/Transport.kt` implements it; no screen uses it (see [../README.md](../README.md#what-it-deliberately-does-not-do)). |
| Exec | `GET /api/v1/namespaces/<ns>/pods/<pod>/exec` | **WebSocket**, subprotocol `v4.channel.k8s.io`. Binary frames are `[channel byte][payload]`: `0` stdin, `1` stdout, `2` stderr, `3` error, `4` resize, `-1`/close. `stdin`, `stdout`, `stderr`, `tty` and repeated `command` are query parameters. `Exec.start` waits for the upgrade (30 s) and surfaces an error-channel failure to the caller; a `Success` status on that channel is a normal exit and is ignored. A refusal, the timeout and a cancelled caller all cancel the socket. Output reaches its one collector through a channel of 512 frames; when it is full the socket's reader waits, so nothing is dropped. |
| Port forwarding | `GET /api/v1/namespaces/<ns>/pods/<pod>/portforward?ports=<n>` | **SPDY/3.1 frames inside a WebSocket**, negotiated via `Sec-WebSocket-Protocol: SPDY/3.1+portforward.k8s.io`. `SpdyMultiplexer` (`k8s/SpdyStream.kt`) owns framing: frame reassembly across WebSocket messages, header-block compression with zlib against the fixed SPDY/3.1 preset dictionary (`SpdyDictionary.kt`), and `SYN_STREAM`/`SYN_REPLY`/data/`RST_STREAM`/`PING`. |
| Metrics | `GET /apis/metrics.k8s.io/<version>/pods`, `/namespaces/<ns>/pods[/<name>]` and `/nodes` (version from discovery) | REST JSON. `Metrics.podMetrics` returns usage keyed `namespace/name` (summing `containers[].usage`) for one namespace or, without one, for the whole cluster; `Metrics.podMetric` reads one pod's object and returns null on a 404; `Metrics.nodeMetrics` returns usage keyed by node name (a node metric has one top-level `usage` block, not `containers[]`) and has no caller. `Metrics.parseQuantity` handles CPU (`n`/`u`/`m`/cores) and memory (`Ki`…`Ti`, `K`…`T`) suffixes; `Metrics.sumUsage` rolls readings up, leaving a metric null when no member reports it. The pod list asks for the namespace it is scoped to, Pod detail for its one pod, and the cluster summary for the whole cluster; the summary's allocatable denominator comes from node `status.allocatable`, not node metrics. |
| Eviction | `POST /api/v1/namespaces/<ns>/pods/<name>/eviction` | REST JSON with `policy/v1` `Eviction`. Used by node drain so PodDisruptionBudgets are honoured; a PDB-refused pod throws the API server's message. |

`SpdyMultiplexer` implements no flow control, matching the `moby/spdystream` peer: inbound
`SETTINGS`/`WINDOW_UPDATE` are accepted and ignored, and data is never written before the peer's
`SYN_REPLY` established the stream.

Port forwarding's per-connection semantics (in `k8s/PortForward.kt`) mirror `kubectl`:

- A loopback `ServerSocket` is bound **before** the tunnel opens, so the real local port is known
  and shown to the user.
- The server's `pods/portforward` endpoint expects one `error` + `data` stream pair per TCP
  connection, sharing a `requestID`, created `error` first and then `data`; the error stream is
  write-closed immediately. `PortForward.start` opens pair 0 as a probe and blocks until the server
  establishes the data stream — that is what proves the tunnel is usable.
- `Session.serve()` accepts local connections and gives each its own stream pair; `Link` pumps bytes
  in both directions and keeps up/down counters, which the UI polls once per second. Pod data for a
  local client waits in a queue of 256 chunks; while it is full the tunnel reader is held back, and
  a client that takes nothing for 15 s loses its connection rather than stalling the others.

TLS material is prepared by `Pem` (`k8s/Pem.kt`): `certificate-authority-data`,
`client-certificate-data` and `client-key-data` are decoded from the profile, private keys are
normalised to PKCS#8 (PKCS#1 RSA and SEC1 EC blocks are re-wrapped with a small DER writer because
Android's default provider rejects them), and the client keystore is a PKCS#12 loaded with the
password `kube`. `insecure-skip-tls-verify` installs a trust-all manager and a permissive hostname
verifier; `tls-server-name` installs a verifier that checks the presented certificate against that
name instead of the URL host; `proxy-url` becomes an HTTP proxy on the OkHttp client.

`ClientFactory` caches clients by a key covering the profile id, server, insecure flag, CA/client
cert/client key hash codes, proxy URL, TLS server name and the `CloudAuth` hash code, with separate
maps for the normal and streaming clients; `invalidate(clusterId)` evicts one cluster's clients.
All clients share one `ConnectionPool(8, 5, TimeUnit.MINUTES)` and one
`Dispatcher` with `maxRequestsPerHost = 12`. Timeouts: connect 20 s; call timeout disabled (0); read
90 s normally and unbounded for streaming; write 60 s; a 30 s WebSocket ping interval on the
streaming client.

## Status interpretation

`ops/Status.kt` is the app's whole model of "is this thing healthy?".

- `conditions(obj)` parses `status.conditions[]` into `Condition(type, status, reason, message,
  lastTransitionTime, observedGeneration)`.
- `readyCondition(obj)` picks, in order: a `Ready` condition, then `Synced`, then a true
  `Available`, then the first condition whose status is `False`.
- `isStale(obj)` compares `metadata.generation` with `status.observedGeneration`: true when the
  controller has not yet observed the current generation.
- `Status.health(obj, kind)` returns a `ResourceHealth(label, detail, tone, progress)`. The tone enum
  is `OK`, `WARN`, `BAD`, `PROGRESS`, `NEUTRAL`; `progress` is a 0..1 fraction. `ui/UiSupport.kt`
  maps tones to colours in `toneColors`: a fixed container/content pair per tone, each in a light
  and a dark variant (mint for `OK` and `PROGRESS`, amber for `WARN`, red for `BAD`, grey for
  `NEUTRAL`); none is taken from the Material scheme.

Dispatch is by kind:

| Kind | Interpretation |
| --- | --- |
| `Pod` | `status.phase` plus container readiness/restarts; container `state.waiting.reason` / `terminated.reason` wins the label when the pod is not healthy; a `deletionTimestamp` reads *Terminating*. |
| `Deployment`, `ReplicaSet`, `StatefulSet`, `DaemonSet`, `ReplicationController` | desired vs ready vs available vs updated, with `ReplicaFailure`, `Progressing` and `Available` conditions and the staleness check. A zero-replica workload reads *Scaled to 0*. |
| `Job` / `CronJob` | completions, active and failed counts; CronJob shows *Suspended* / *Active* / *Idle* and the last schedule time. |
| `PersistentVolumeClaim` | `status.phase` (`Bound`/`Lost`) and capacity. |
| `Node` | `Ready` condition plus `spec.unschedulable`, reading *Ready,SchedulingDisabled* when cordoned; shows derived `node-role.kubernetes.io/*` roles. |
| `Namespace` | `status.phase`. |
| `Service` | `spec.type`. |
| `HelmRelease` | Flux HelmRelease: `Ready` condition, `lastAppliedRevision`, suspend state and `status.failures`. |
| `Application`, `ApplicationSet` | Argo CD roll-up: `status.health.status` × `status.sync.status`, with a running/terminating `operationState` shown as progress. |
| `Event` | the event `type`. |
| everything else | `readyCondition` — the generic path that gives every CRD a meaningful badge without any per-operator code. |

`Status.detailRows(obj, kind)` adds the kind-specific rows shown on the detail screen's Summary tab
(pod node/IP/QoS, workload replica counts and strategy, service type and ports, ingress rules, PVC
class/capacity, node kubelet/OS/runtime, HelmRelease chart/source, Kustomization path/prune, Argo
Application project/sync/health). Every kind additionally gets `Created` and `Generation` from the
metadata, so no object's summary is ever empty.

## Notable design decisions in the code

- **One session, many screens.** `AppViewModel` keeps exactly one `ClusterSession`; a cluster switch
  is a single state change rather than a per-screen cache invalidation cascade. A screen view model
  can outlive its tab, so the resource list, Object detail, Events, Helm, Flux and Argo CD view
  models remember the cluster id they loaded from and start over when the session is another one.
- **Identity by resource key.** A route carries `group|version|plural|kind`
  (`UiSupport.RESOURCE_KEY_SEPARATOR`) rather than object state, and `ResourceRef.resolve` re-resolves
  it against a freshly loaded catalog so a route survives process death and discovery refresh.
- **Sentinel names.** `NO_NAMESPACE = "_none_"` stands in for cluster-scoped objects in routes and
  `ALL_NAMESPACES = "_all_"` for a cluster-wide list; both are values that cannot legally be a
  namespace name.
- **One workload→pods resolver.** `ui/detail/WorkloadPods.kt` resolves a workload's pods from its
  own `spec.selector.matchLabels` as a server-side `labelSelector` (falling back to
  `ownerReferences`, and stepping a Deployment through its ReplicaSets or a CronJob through its
  Jobs). The detail screen's Pods tab and the merged log view both call it, so the two can never
  disagree about what a workload contains.
- **Namespace memory is in-memory and split in two.** `AppViewModel` keeps a per-cluster
  Browse-scoped namespace (`browseNamespaces`) and a per-cluster, per-resource list namespace
  (`namespaceChoice`), both for the life of the process only. Browse names the profile's namespace
  until one is chosen there. Opening a kind from Browse records a namespace chosen on Browse for
  that kind, so the list opens where Browse was scoped; when none was chosen, the list keeps the
  namespace it remembers for that kind or starts in the profile's namespace.
- **Errors are values.** Failures become `UiError(titleRes, message, detail)` via `toUiError`, with a
  separate `discovery` mode for connection-time failures, so every screen renders the same
  `ErrorState`.
- **Serialisation is lenient.** `KubeJson` sets `ignoreUnknownKeys` and `isLenient`, and every JSON
  accessor resolves through `JsonObject.path()` returning `null` rather than throwing, so a
  malformed payload degrades a row instead of crashing a screen.
- **YAML round-trips without loss.** `YamlIo` uses SnakeYAML's `SafeConstructor` with a 32 MiB
  code-point limit, 200 aliases and duplicate keys allowed, and dumps in block style with indent 2
  and no line wrapping, so arbitrary CRD payloads survive a trip through the editor.
