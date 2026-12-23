# KubeDeck

KubeDeck is an Android Kubernetes client for inspecting and operating clusters from a phone,
built with Kotlin, Jetpack Compose and Material 3.

**[Visit the KubeDeck website](https://kubedeck.rin.ci/)** · **[Download the latest APK](https://github.com/rinci-labs/kubedeck/releases/latest)**

One Gradle module, `:app`. Checked-in release configuration sets application id
`dev.rafa.kubemobile`, `minSdk 26`, `targetSdk`/`compileSdk 37`, and `versionName 0.1.0`.
The APK at `app/build/outputs/apk/release/app-release.apk` reports `versionName 0.1.0` and
`versionCode 17` in the readable binary-manifest strings. The checked-in build file says
`versionCode 1`; that mismatch is reported here. The source resource label is KubeDeck; binary
manifest text exposed the label attribute but not its resolved string value.

## Features

### Clusters

- **Multi-cluster management** — every stored cluster is one `ClusterProfile`; the active one is
  selected on the Clusters screen and remembered across launches.
- **Kubeconfig import** — paste the YAML or pick a file with the system document picker
  (`ActivityResultContracts.OpenDocument`). Every `contexts[]` entry becomes its own profile, so
  one file holding staging + prod yields two switchable clusters, matching
  `kubectl config get-contexts`. Contexts are listed for review and can be deselected
  individually or all at once before import.
- **Manual cluster entry** — name, server URL, namespace, and auth by bearer token, username +
  password, or client certificate + key, with an optional custom CA.
- **Managed clusters without their CLI** — a kubeconfig for DigitalOcean Kubernetes, Amazon EKS,
  Google GKE or Azure AKS holds no credential: it names a program (`doctl`, `aws`,
  `gke-gcloud-auth-plugin`, `kubelogin`) that prints a short-lived token. A phone cannot run it, so
  KubeDeck asks the provider for the token itself, with a credential you enter once: a
  DigitalOcean API token, an AWS access key, a Google service account key, or an Azure service
  principal. *Add cluster → From a cloud provider* lists the clusters that credential can see and
  adds the ones you tick; an imported kubeconfig that names one of the four programs is recognised
  and asks for the credential instead of failing. See
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#managed-clusters).
- **Encrypted credential storage** — profiles are serialised to JSON, encrypted with AES-256-GCM
  under a hardware-backed AndroidKeyStore key, and written to DataStore (see
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#credential-storage)).
- **Transport options** — custom CA / client certificates, `insecure-skip-tls-verify`,
  `tls-server-name`, and `proxy-url` are honoured from the kubeconfig; TLS verification can also
  be toggled per cluster from Settings.
- **Cluster summary** — tapping a connected cluster opens `cluster/{profileId}`: a header with the
  connection chip and `GET /version` Kubernetes version, four stat tiles (nodes ready, namespaces,
  pods running, deployments available), cluster CPU/memory used against the sum of the nodes'
  `status.allocatable`, a *Needs attention* card (pods not ready, deployments unavailable, failing
  Flux Kustomizations/HelmReleases, the five most recent `Warning` events) and quick links to
  Browse, Events and the three GitOps tabs. Every number comes from a list call (the namespace
  count reuses the list read on connecting), the sources are requested together and each is
  independent, so a 403 on one kind leaves its tile as `—` rather than zero. It is honest about a
  cluster with no metrics-server (an explicit "metrics unavailable" state and a hint, never zeroes).
  Tiles and usage are pull-to-refreshable and the whole card set re-derives from a live reload.

### Browsing

- **Dynamic API discovery** — the browse catalog is built from `/api`, `/apis` and every served
  group version. Any CRD (Flux, Argo CD, cert-manager, Istio, any operator) is browsable with no
  per-operator code. Duplicate versions of a resource collapse to one addressable version.
- **Browse catalog** — a namespace selector, a search field (kind, plural, group, short names,
  categories), a scope filter (*All* / namespaced / cluster-scoped), a multi-select API-group
  filter, and dashboard tiles shown only when nothing is filtered. Below them: *Recent* (the last
  six kinds opened on this cluster, newest first), *Common* (a curated list of the plurals an
  engineer reaches for first), collapsible *API groups* (preferred version per group, with a kind
  count) and *Core v1*. A grouped kind whose group document was missing still appears under
  *Custom resources*, so nothing is unreachable. Filters and expanded groups survive rotation.
- **Resource lists** — name filter, label selector, a 500-object page with truncation flagged,
  pull-to-refresh, and namespace scoping. Namespaced resources start in the namespace chosen on
  Browse or remembered for that kind, else the profile's namespace, and can be switched to any
  single namespace or to *All namespaces*; cluster-scoped resources ignore the choice. If a
  cluster-wide list is refused by RBAC, the list is assembled namespace by namespace and the
  partial result is flagged. Pods rows carry CPU/memory usage when metrics-server is present.
- **Resource detail** — a tab row of `Summary | YAML | Events | Controller` for every kind, with
  kind-specific tabs inserted: `Pods` for workloads (Deployment, ReplicaSet, ReplicationController,
  StatefulSet, DaemonSet, Job, CronJob) and Nodes, `Containers` for a Pod, `Jobs` for a CronJob,
  and `ReplicaSets` for a Deployment. A header above the tabs has the health chip; Summary has
  kind-specific status rows, conditions, labels and annotations; Controller has the controlling
  spec and clickable owner references; ReplicaSets is a Deployment's revision history with the
  live revision flagged.
- **Health chips and conditions** — interpreted per kind for built-in workloads and generically
  from the `status.conditions[]` convention for CRDs; see
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#status-interpretation).
- **Create / YAML apply** — the create action seeds a valid starting manifest per kind; the YAML
  tab is read-only until *Edit*, then *Apply* round-trips through the API.
- **Scale** — `spec.replicas` via the `scale` subresource, so HPA-managed workloads stay sane.
- **Rollout restart** — stamps `kubectl.kubernetes.io/restartedAt` on the pod template.
- **Rollout undo** — picks a target ReplicaSet from the deployment's ReplicaSet history
  (newest-first list, or "the revision before the current one") and re-points the pod template.
- **Delete** — per object, with a confirmation dialog.

### Inspect and connect

- **Events** — cluster-wide feed, newest first, grouped by involved object, with an
  *All* / *Warnings* chip pair, a *Group by object* chip, a namespace scope, and copy (a count of
  loaded events in the subtitle). The namespace and the *Warnings* filter are applied by the API
  server (`fieldSelector=type=Warning`); pages are followed up to 2,000 events, and a banner says
  so when the cap is reached.
- **Logs** — follow, tail size (100 / 500 / 1000 / 5000), timestamps, previous container, and
  container selection; auto-scroll pauses when you scroll back, copy-whole-log and share. The last
  5,000 lines are kept, and a stream whose screen has been out of view for 3 s is closed and
  reopened with a fresh tail on return. A workload's logs (Deployment, StatefulSet, DaemonSet,
  ReplicaSet, ReplicationController, Job, CronJob) are merged from the pods it owns, resolved from
  the object's own selector; a per-pod chip row switches between *All pods* and a single pod, and
  merged lines are prefixed with `pod |`. At most 20 pods are followed at once and the screen says
  how many were skipped.
- **Metrics in the UI** — with metrics-server installed, pod CPU/memory appear on the pods list
  and a Pod's Summary tab. The cluster summary shows cluster-wide pod usage against summed node
  allocatable CPU/memory. A Node's Summary shows its `status.allocatable` and `status.capacity`
  (not live per-node usage). The UI distinguishes an absent metrics API from a failed or refused
  metrics request rather than substituting zeroes.
- **Node operations** — Cordon/Uncordon (a merge patch of `spec.unschedulable`) and Drain, both on
  the node detail screen. Drain uses the `policy/v1` Eviction subresource, so PodDisruptionBudgets
  are honoured and a refused eviction surfaces the API server's message. DaemonSet-owned pods are
  skipped unless the dialog option includes them; Node-owned mirror pods are skipped. Drain does
  not cordon the node by itself.
- **Interactive terminal** — `pods/exec` over the `v4.channel.k8s.io` WebSocket protocol, with
  container selection, shell selection (`/bin/sh`, `/bin/bash`, `/bin/ash`), optional TTY, control
  keys (Ctrl-C, Esc, Tab), and terminal resize forwarding. It is a line transcript without colours:
  full-screen programs such as `vim` or `top` are not drawn correctly.
- **Port forwarding** — `pods/portforward` over `SPDY/3.1+portforward.k8s.io` (SPDY/3.1 frames
  inside a WebSocket). Binds a loopback port per forward, lists the pod's declared container ports
  with a *Forward* button each, accepts a custom remote port, shows up/down byte counters, and
  stops forwards individually or all at once.
- **Helm releases** — reads Helm 3 release secrets (`owner=helm`), decoding
  `base64(gzip(json))`. Helm 2 Tiller config maps (`OWNER=TILLER`) are searched too, but
  `HelmOps.decodeConfigMap` keeps a payload only if it decodes to JSON, and there is no decoder
  for the protobuf its comment says Helm 2 stores, so Helm 2 releases are not expected to appear.
  Shows overview, the user's overrides beside the chart defaults, user and chart values, notes,
  the manifest as a searchable resource list or as YAML, and full revision history. Uninstall can
  optionally delete the resources in the newest revision's manifest first.
- **Flux dashboard** — Kustomizations, HelmReleases and sources (GitRepository, OCIRepository,
  HelmRepository, Bucket), with ready-count summary tiles, reconcile (for a Kustomization or
  HelmRelease optionally with the source), and suspend/resume.
- **Argo CD dashboard** — Applications and ApplicationSets, with refresh, hard refresh, sync
  (optional revision, prune, dry run) and terminate operation.
- **Flux/Argo from the object detail screen** — Reconcile and Suspend/Resume for an object in a
  Flux group, and Refresh, Hard refresh, Sync and Terminate for an Argo CD `Application`, appear
  when the object's kind and group match. There are no Helm actions there.

### Presentation

- **Multi-namespace and cluster-scoped browsing** throughout the resource, Helm, Flux, Argo and
  events surfaces.
- **Dark / light in one fixed palette** — the scheme follows the system's dark or light setting but
  not its wallpaper: `Theme.kt` deliberately does not use Android's dynamic colour, so the app
  looks the same on every device.
- **Shared layout rhythm and tabs** — screens use the central `Spacing` scale in `UiSupport.kt`;
  Object detail, Helm release detail and GitOps use the shared `TabStrip` in
  `ui/components/Common.kt`, one horizontally scrolling row of pill-shaped tabs.
- **Edge-to-edge layout**, per-destination top app bar, bottom navigation bar, snackbar messages.

## What it deliberately does not do

- **Run `exec` credential plugins.** The parser cannot and does not run a binary. Four programs
  are recognised and replaced by a sign-in of KubeDeck's own (`doctl`, `aws eks get-token` /
  `aws-iam-authenticator`, `gke-gcloud-auth-plugin`, `kubelogin`); see *Managed clusters* above.
  Any other `exec` block is reported as a warning ("cannot run on Android") rather than silently
  ignored, the command and args are still stored on the profile so the import is lossless, and
  Settings repeats the warning. Such a context needs a static token or certificate instead.
- **Interactive cloud logins.** The cloud sign-ins use long-lived machine credentials only. There
  is no browser or device-code login, no AWS SSO or assumed role, no Google user account, and no
  Azure user or managed identity; an AKS cluster must use Microsoft Entra ID with a service
  principal. A managed cluster imported from a kubeconfig must be at an address its provider
  lists for the credential, or the credential is not saved; for GKE only the `endpoint` field of
  the cluster list is compared, so a kubeconfig that points at a private or DNS-based endpoint
  does not match.
- **Interactive OIDC / `auth-provider` flows.** The parser extracts a token that is already present
  in the config (`access-token`, `id-token`, `token`) and warns when only an auth-provider is
  present. It does not perform a device-code or browser login, and does not refresh an expired
  token.
- **Encrypted private keys.** `Pem.privateKey` rejects `BEGIN ENCRYPTED PRIVATE KEY` with an
  explicit error; decrypt the key before importing.
- **`--watch` live lists.** A streaming watch client exists in `k8s/Transport.kt`
  (`Watches.stream`), but no screen subscribes to it; lists refresh on demand or by pull-to-refresh.
- **Reach a cluster other than through its API server.** There is no SSH, no direct pod access, no
  `kubectl` passthrough, and no Helm/Flux/Argo binaries: every action on a cluster is a plain
  API-server call, so it works only as far as your RBAC allows. Besides API servers, the app's
  own code contacts only a managed cluster's provider, to list clusters and get tokens, and
  GitHub Releases, for the update check and download (once a day at start, and from Settings).
- **Cleartext HTTP.** `android:usesCleartextTraffic="false"` and there is no network security config
  exempting hosts, so an `http://` API server will be blocked by the platform.

## Status and limitations

The previous release APK was device-tested before some of the latest UI additions. The final
KubeDeck-branded release is being installed on a Xiaomi device now; no result from that installation
is available for this documentation pass, so final-device verification remains pending.

**Previously reported as verified in development**

- The debug build was exercised on an Android device, and a JVM harness is reported to have proven
  14 capabilities against a live cluster (cluster connect and discovery, resource list/get,
  create/apply/replace/delete, scale, rollout restart/undo, logs, exec, port-forward, Helm release
  decoding, Flux and Argo CD operations).

**Not verifiable from this repository**

- **The harness is not committed.** `app/src/test` holds JVM unit tests for kubeconfig reading and
  the cloud sign-ins, which CI runs; they talk to a mock server and check AWS request signing
  against AWS's published vectors, never a cluster or a cloud account. There is no `androidTest/`
  and no fixture cluster, so nothing in this tree exercises the app against a live API server and
  none of the reported results above can be reproduced from the source as committed. No cloud
  sign-in has been run against its real provider.
- The **build** itself is reproducible: the Gradle wrapper is committed (`gradlew` / `gradlew.bat`,
  pinned to Gradle 9.7.1 with a verified distribution checksum). See
  [docs/BUILD.md](docs/BUILD.md).

**Verification status**

- The earlier release APK device run predates some of the latest cluster-summary/attention
  handling, compact Browse filters, shared tab/spacing consolidation and final brand identity.
  Those additions are not claimed covered by that run. Final-device verification is pending the
  current Xiaomi installation report.
- The release is minified (`isMinifyEnabled = true`) and resource-shrunk
  (`isShrinkResources = true`); shrinking and obfuscation can change behaviour.
- No claim about behaviour against a live cluster is checked by anything in this repository.

## Building

See [docs/BUILD.md](docs/BUILD.md) for exact toolchain versions and commands.

## Documentation

- [docs/BUILD.md](docs/BUILD.md) — toolchain, build and install commands, AGP 9 caveats.
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — package layout, request path, discovery,
  credential storage, transports, status model.
- [docs/FEATURES.md](docs/FEATURES.md) — screen-by-screen reference with routes and arguments.
