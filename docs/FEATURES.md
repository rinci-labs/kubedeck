# Screen reference

Twelve navigation destinations. Routes and arguments are quoted from `ui/Navigation.kt`
(`object Routes` and the `composable(...)` registrations); every screen composable lives under
`app/src/main/java/dev/rafa/kubemobile/ui/`.

## Destinations and routes

| # | Screen | Composable | Route pattern | Arguments |
| --- | --- | --- | --- | --- |
| 1 | Clusters | `clusters/ClustersScreen.kt` `ClustersScreen` | `clusters` | — |
| 2 | Cluster summary | `clusters/ClusterSummaryScreen.kt` `ClusterSummaryScreen` | `cluster/{profileId}` | `profileId: String` |
| 3 | Browse (catalog) | `browse/BrowseScreen.kt` `BrowseScreen` | `catalog` | — |
| 4 | Resource list | `browse/ResourceListScreen.kt` `ResourceListScreen` | `browse/{resourceKey}` | `resourceKey: String` |
| 5 | Object detail | `detail/ObjectDetailScreen.kt` `ObjectDetailScreen` | `object/{resourceKey}/{namespace}/{name}` | `resourceKey`, `namespace`, `name` — all `String` |
| 6 | Logs | `detail/LogsScreen.kt` `LogsScreen` | `logs/{namespace}/{pod}?container={container}&kind={kind}` | `namespace`, `pod` required; `container` and `kind` nullable, default `null` |
| 7 | Terminal | `detail/TerminalScreen.kt` `TerminalScreen` | `terminal/{namespace}/{pod}?container={container}` | `namespace`, `pod` required; `container` nullable, default `null` |
| 8 | Port forward | `detail/PortForwardScreen.kt` `PortForwardScreen` | `forward/{namespace}/{pod}` | `namespace`, `pod` |
| 9 | GitOps (Helm / Flux / Argo CD) | `helm/HelmScreen.kt`, `flux/FluxScreen.kt`, `argo/ArgoScreen.kt`, hosted by `GitOpsScreen` | `gitops?tab={tab}` | `tab` nullable `String` (`helm` \| `flux` \| `argo`) |
| 10 | Helm release detail | `helm/HelmDetailScreen.kt` `HelmDetailScreen` | `helm/{namespace}/{name}` | `namespace`, `name` |
| 11 | Events | `events/EventsScreen.kt` `EventsScreen` | `events` | — |
| 12 | Settings | `settings/SettingsScreen.kt` `SettingsScreen` | `settings` | — |

Destination #9 is one navigation destination but renders one of three dashboards: `GitOpsScreen`
hands the shared `TabStrip` to `HelmScreen`, `FluxScreen` or `ArgoScreen` as the header above its
body. The same component is used by Object detail and Helm release detail; it is one horizontally
scrolling row of pill-shaped tabs, so a long tab list or a large font never clips a label. The
bottom bar's GitOps item always lands on the concrete route `Routes.gitops(GitOpsTab.HELM)`
(`gitops?tab=helm`), not on the unfilled `?tab={tab}` pattern, so the navigation match cannot fail.

### Route helpers

From `Routes`:

```kotlin
fun resourceList(key: String)                                     // "browse/<key>"
fun clusterSummary(profileId: String)                             // "cluster/<profileId>"
fun objectDetail(key: String, namespace: String, name: String)    // "object/<key>/<ns>/<name>"
fun logs(namespace: String, pod: String, container: String? = null, kind: String? = null)
fun terminal(namespace: String, pod: String, container: String? = null)
fun portForward(namespace: String, pod: String)                   // "forward/<ns>/<pod>"
fun helmRelease(namespace: String, name: String)                  // "helm/<ns>/<name>"
fun gitops(tab: GitOpsTab = GitOpsTab.HELM)                       // "gitops?tab=<slug>"
```

All path segments and query values are `Uri.encode`d. `logs` builds its query from whichever of
`container`/`kind` are non-null and omits the `?` entirely when neither is set. `resourceKey` is
`group|version|plural|kind` (`UiSupport.routeKey()`), so `apps/v1/Deployment` becomes
`apps|v1|deployments|Deployment` and a core resource has an empty group field (e.g.
`|v1|pods|Pod`). Cluster-scoped objects pass `NO_NAMESPACE = "_none_"` as the namespace segment
(`ResourceListScreen`, `ObjectDetailScreen`, `FluxScreen`, `ArgoScreen`); `ObjectDetailScreen`
converts it back to `null` before use.

### Bottom bar

`TopDestination` (`ui/Navigation.kt`) defines five items. The bar remains visible on eight routes:
the two Clusters routes (`clusters`, `cluster/{profileId}`), the two Browse routes (`catalog`,
`browse/{resourceKey}`), GitOps, Helm release detail, Events and Settings. Object detail, logs,
terminal and port-forward are full-window pushed screens. The selected top tab stays lit on cluster
summary, resource list and Helm release detail.

| Label | Route family | Idle/selected icons |
| --- | --- | --- |
| Clusters | `clusters`, `cluster/{profileId}` | outlined/filled `Dns` |
| Browse | `catalog`, `browse/{resourceKey}` | outlined/filled `List` |
| GitOps | `gitops?tab=helm`, Helm release detail | outlined/filled `AccountTree` |
| Events | `events` | outlined/filled `Event` |
| Settings | `settings` | outlined/filled `Settings` |

`navigateToTop(route, restore = true)` pops to the graph's start destination with `saveState` and
`launchSingleTop`, and restores the tab's saved state unless `restore` is false, so tapping a
destination never stacks duplicates. The GitOps tiles on Browse and on the cluster summary pass
`restore = false`, so the dashboard the tile names opens instead of the one that was left last.
Tapping the destination that is already lit returns to that tab's first screen
(`returnToTabRoot`). Bottom-bar destinations use `BottomBarScreenInsets` (status bar + horizontal
cutout only); the root `Scaffold` owns the bottom edge, and its snackbar host adds the navigation
bar inset on the screens that have no bottom bar.

---

## 1. Clusters — `clusters`

**Shows.** The stored `ClusterProfile` list (`ClustersScreen`), one row per cluster with its
endpoint label (`host:port · namespace`), a connection chip (`Not connected`, `Connecting…`,
`Connected`, `Connection failed`), a one-word auth badge (`Cert`/`Token`/`Basic`/`None`, or the
provider for a managed cluster: `DO`/`EKS`/`GKE`/`AKS`), a `Needs credential` chip on a managed
cluster whose provider credential has not been entered, a TLS warning chip when verification is
disabled, and a `Warnings` chip when the profile carried an `exec` command KubeDeck cannot stand in
for or an `auth-provider`. The chips wrap. Two profiles that share a name get their `host:port`
appended to the headline. Until the stored clusters were read once (`AppViewModel.profilesLoaded`)
the screen shows a loading state, not the empty one. The empty state and the bar's **+** both open
one *Add a cluster* sheet with the three ways in. `ImportSheet` shows the parsed contexts with a
per-context checkbox, `Select all` / `None`, the parser warnings, and a confirm button labelled
with the number to add.

**Actions.** Tapping a row connects (if needed) and **navigates to that cluster's summary**
(`cluster/{profileId}`) — not the catalog.

- *Import kubeconfig* — paste YAML or choose a file with `ActivityResultContracts.OpenDocument`.
  `ClustersViewModel.importUri` reads the stream via the content resolver and delegates to the same
  `importText` path as paste. Every context becomes a `ClusterProfile`; colliding names are
  disambiguated by appending `host:port` (`disambiguateNames`), and a cluster already stored by
  server keeps its existing name.
- *From a cloud provider* — `CloudClustersDialog`, a full-screen form in two steps. First the
  provider (DigitalOcean, Amazon EKS, Google GKE, Azure AKS) and its credential; secrets are masked
  with a show/hide eye and a Google key can be picked as a file. *Find clusters* calls
  `CloudBackend.clusters`; the answer is a ticked list (name, region, version, state) in which
  clusters already stored are marked *Added* and start unticked. *Add n clusters* completes each
  one's endpoint and CA at the provider (`CloudBackend.resolve`) and stores it with the credential.
  Errors from the provider are shown inside the form.
- *Add cluster manually* — full-screen form with name, server URL, namespace, and credential
  section (token, username/password with a masked password, client certificate + key), optional
  custom CA, and a *Skip TLS certificate verification* switch. Name and server URL are required;
  the reminder appears once one of them was edited and left empty, and a failed save is shown in
  the form.
- A managed cluster that came from a kubeconfig (its `exec` block named `doctl`, `aws`,
  `gke-gcloud-auth-plugin` or `kubelogin`) has no credential yet. Tapping it opens
  `CloudCredentialDialog` instead of a connection that must fail. Before it is saved the
  credential is used to list the provider's clusters, and it is stored only on a cluster the
  provider lists at that address (`Cloud.adopt`); it can be applied to the other clusters of that
  provider that are still waiting for one, of which those it cannot see stay waiting.
- The row's three dots or a long press open one action sheet: *Connect*, *Set as active*,
  *Add / Update credential* (managed clusters), *Edit namespace*,
  *Duplicate* (copies the profile with a new id and a ` copy` suffix), *Remove cluster* (with confirm —
  removes credentials from the device only). A failed connect shows the error and a retry.

## 2. Cluster summary — `cluster/{profileId}`

The landing screen for a connected cluster: identity, live counts, resource usage and the handful
of things that are actually wrong. Reached by tapping a cluster; the bottom-bar Browse destination
still opens the full catalog. A deep link whose profile is not the live session reconnects in the
background before loading, so it never shows a stale cluster's numbers; until that session is
ready the screen shows the connection gate (connecting, or the failure with *Retry*).

**Shows**, top to bottom, in one `LazyColumn`:

- **Header card** — profile name, `host:port`, a connection chip derived from `SessionState`, and
  the server version (`GET /version` → `gitVersion`, rendered `Kubernetes <version>`, else
  *Kubernetes version unavailable*).
- **Stat grid** — four tiles, each `value/total` or `—` when not computable: *Nodes ready*
  (`status.conditions[Ready]`), *Namespaces*, *Pods running* (`status.phase == Running`),
  *Deployments ready* (`status.availableReplicas >= spec.replicas`).
- **Cluster usage** — CPU and memory used against allocatable, each as `used / total`, a
  percentage and a progress bar. Used is the sum of pod metrics (what workloads actually consume);
  the denominator is the sum of each node's `status.allocatable`. A missing metric renders `—`, not
  zero, and a percentage needs both sides.
- **Needs attention** — a green "everything looks healthy" row, or counts for pods not ready,
  deployments unavailable, Flux Kustomizations failing and Flux HelmReleases failing, plus the five
  most recent `Warning` events (reason, `Kind/name`, namespace, message) which open the Events feed.
  "All healthy" is only asserted once every source has answered; a source that could not be read is
  named. A cluster whose API server does not list the Flux groups has no Flux rows at all.
- **Quick links** — Browse, Events, and the Helm, Flux and Argo CD dashboards.

**Where the numbers come from.** Nodes, pods, `apps/deployments`, events,
`kustomize.toolkit.fluxcd.io/kustomizations` and `helm.toolkit.fluxcd.io/helmreleases` are read by
`ClusterSummaryViewModel.listAll`, which calls `KubeRepository.list` and follows continuation
tokens at 500 objects per page, up to 40 pages. Only `Warning` events are requested
(`fieldSelector=type=Warning`). The namespace count is the size of the namespace list the session
read on connecting; namespaces are listed here only when that list is empty. `GET /version`, the
lists and the metrics request are sent together (`ClusterSummaryViewModel.gather`), and the
counting runs on `Dispatchers.Default`. Health sources that fail or hit the page cap are reported
as unavailable, not silently treated as healthy. Pod metrics are read for the whole cluster when
discovery exposes `pods` under `metrics.k8s.io`.

**Honest degradation.** With metrics-server absent the Usage card prints *Metrics unavailable —
metrics-server not detected* plus a hint to install it. If the API is discovered but the metrics
request fails or is refused, it shows a separate request-failed state. A Flux object counts as
failing when its `Ready` condition is present and not `True` and it is not suspended; a suspended
object is never counted. Deployments intentionally scaled to zero count as available unless they
report `ReplicaFailure`.

**Actions.** Refresh (app-bar) and pull-to-refresh. Both re-run the full gather.

## 3. Browse — `catalog`

**Shows.** The API catalog for the connected cluster, resolved from the live discovery snapshot.
The top bar (`DetailTopBar`) reads *Browse* with the cluster's name as its second line.

- **Namespace chip row** — a `NamespaceChip` naming the namespace chosen here (*All namespaces*
  when that was chosen) or, until one is chosen, the profile's own namespace, plus the number of
  namespaces visible. It opens the shared `NamespaceSheet`. A namespace chosen here is the one a
  resource list opens in.
- **Search field** — matches kind, plural, group, short names and categories.
- **Scope filter** — `FilterChip`s for *All* / *Namespaced* / *Cluster*.
- **Groups filter** — a chip, labelled with the selected count when non-empty, opening a
  multi-select sheet with its own search and a *Clear* action.
- **Dashboards** — a grid (Helm, Flux, Argo CD, Events, Settings), shown only when nothing is
  filtered.
- **Recent** — the last six kinds opened on this cluster, newest first (shown only when the search
  box is empty).
- **Common** — a curated list of the plurals an engineer reaches for first (pods, deployments,
  statefulsets, daemonsets, replicasets, jobs, cronjobs, services, endpoints, ingresses, configmaps,
  secrets, PVCs, PVs, storageclasses, serviceaccounts, roles, rolebindings, clusterroles,
  clusterrolebindings, nodes, namespaces, events), resolved against the live catalog.
- **API groups** — one collapsible row per group (name plus a kind count), listing that group's
  resources in its preferred version; expansions are remembered across rotation.
- **Custom resources** — the catch-all list for non-core kinds that no API-group section covers
  (a group the server did not serve, or a non-preferred version), so no kind is unreachable.
- **Core v1** — every core resource.

When nothing matches, an empty state offers *Clear filters*. With no session, the connection gate
offers retry or a jump to Clusters.

**Actions.** Tap any resource row → `Routes.resourceList(resource.routeKey())`; when a namespace
was chosen on Browse, opening a namespaced kind also records it for that kind, so its list opens
where Browse was scoped. With no choice made on Browse the list keeps the namespace it remembers
for that kind. Tap a dashboard tile → that destination.

## 4. Resource list — `browse/{resourceKey}`

**Shows.** The top bar (`DetailTopBar`) carries the kind, a back arrow, the selector button and
Refresh. Without a session the connection gate comes first and the *Create* button is hidden; the
list loads once a session is ready. Below the bar a header row holds the `NamespaceChip`
(namespaced resources only; *Cluster-scoped* otherwise) and the count, the visible subset when a
name filter narrows it, and *First 500 shown* when the API returned a `continue` token (one page
of `ResourceListViewModel.PAGE_LIMIT` objects is read; there is no load-more action). Then a
`LazyColumn` of objects for the resolved resource, sorted by namespace and name. Each row is a
card with the name (up to two lines) and, below it, the health chip leading a secondary line
(namespace when the scope is cluster-wide or the resource is cluster-scoped, health detail, age,
and — for pods presented by metrics-server — a CPU/memory segment). Rows are built and sorted on
`Dispatchers.Default` and keep only the fields they draw, not the object. When a cluster-wide list
is refused with 401 or 403 the list is fetched namespace by namespace and a notice (`list_partial`)
explains the partial result. Pull to refresh is available. A refresh that fails keeps the rows of
the last good read under a banner with *Retry*; changing the namespace clears them. Empty states
distinguish "no objects in scope" (with an *All namespaces* escape hatch) from "no matches" (with a
*Clear* action).

**Actions.**

- Namespace chip (namespaced resources only) — the shared `NamespaceSheet`: *All namespaces* and
  every visible namespace, scrolling, with a search field above six namespaces and the profile's
  own namespace marked. Namespaced resources start in the namespace remembered for that cluster
  and resource (which a choice on Browse also sets), else the profile's namespace (never an
  accidental cluster-wide read); the choice is remembered in memory.
- Filter button — toggles a label-selector field (placeholder `app=nginx,tier=web`).
- Refresh, search-by-name filter, and pull-to-refresh.
- Row tap → object detail. The row's three dots and a long press open the same `ActionSheet` →
  *Summary* (open detail), *Scale* (kinds in
  `SCALABLE = {Deployment, StatefulSet, ReplicaSet, ReplicationController}`), *Rollout restart*
  (`RESTARTABLE = {Deployment, StatefulSet, DaemonSet}`, after a confirmation), *Delete*. Deleting
  a `Secret`, `PersistentVolumeClaim`, `Namespace` or `PersistentVolume` requires typing the
  object's name to confirm.
- Create FAB (when the resource supports `create`) — a YAML editor seeded with a minimal manifest
  generated for that kind (`UiSupport.minimalManifest`), submitted as a POST. A refusal is shown
  in a banner inside the editor.

Pod CPU/memory is fetched once per load with `Metrics.podMetrics`, for the namespace the list is
scoped to (the whole cluster under *All namespaces*), and keyed `namespace/name`; an absent
metrics-server leaves the map empty and rows render without a usage segment. A request failure is
shown in a separate error notice rather than confused with an absent metrics API.

## 5. Object detail — `object/{resourceKey}/{namespace}/{name}`

**Shows.** The app-bar subtitle gives kind and namespace. Without a session the connection gate
(retry, or a jump to Clusters) comes before everything else, and the object loads once a session
is ready. Below the bar is a header strip with the health chip, staleness note when
`metadata.generation` is ahead of `status.observedGeneration`, age and generation, then the shared
tab strip. Tab order follows the kind: a Pod gets
`Summary | YAML | Events | Containers | Controller`; a Deployment gets
`Summary | YAML | Events | Pods | Controller | ReplicaSets`; a CronJob gets
`Summary | YAML | Events | Pods | Controller | Jobs`; a Node gets
`Summary | YAML | Events | Pods | Controller`; other kinds get
`Summary | YAML | Events | Controller`.

**Tabs.** Every kind gets `Summary | YAML | Events | Controller`; the rest appear only when the
kind has them and the tab would render something meaningful (an empty tab is never offered). If the
object is re-kinded while open, the selection falls back to Summary.

| Tab | When | Contents |
| --- | --- | --- |
| Summary | always | Kind-specific status rows (`Status.detailRows`), a Pod's CPU/memory usage (one `Metrics.podMetric` read), a Node's allocatable and capacity, metadata (name, namespace, API version, UID, resource version, created, generation), conditions, labels and annotations, most with a copy button. A label or annotation is a `MetadataEntryRow`: the key above a full-width value that shows three lines until it is tapped. |
| YAML | always | The object as YAML, read-only until *Edit*. The text is produced when the tab is first opened (`ensureYaml`, on `Dispatchers.Default`), and the read-only view draws one lazily composed line per row inside one horizontal scroll. |
| Events | always | Events for this object (`involvedObject.kind`/`involvedObject.name` field selectors). |
| Pods | `Deployment`, `ReplicaSet`, `ReplicationController`, `StatefulSet`, `DaemonSet`, `Job`, `CronJob`, `Node` | The pods this object owns: readiness chip, phase, restarts, node, age, with *Logs* and *Shell* buttons; tapping opens the pod. For a Node the pods are found by the server-side field selector `spec.nodeName`; otherwise through the shared resolver (`WorkloadPods.kt`). |
| Containers | `Pod` | Per container: name, image, ready, restarts, state (`Waiting`/`Terminated`/`Running`/`Unknown`) with reason/exit code, start time, declared ports, and *Logs*/*Shell* buttons. |
| Controller | always | The controlling spec (see below), owner references (clickable when the owner kind resolves in the catalog), and any `created-by` annotation. Empty state when the object declares none of these. |
| ReplicaSets | `Deployment` | The Deployment's ReplicaSet revision history, newest first. |
| Jobs | `CronJob` | The Jobs the CronJob owns, newest first. |

**Controller spec rows** (`ObjectDetailViewModel.controllerRows`), only the fields that exist:

- `Deployment` — strategy type, max surge, max unavailable, revision history limit, progress
  deadline, minimum ready seconds.
- `StatefulSet` — update strategy type, revision history limit, pod management policy, minimum
  ready seconds.
- `DaemonSet` — update strategy type, max unavailable, revision history limit, minimum ready
  seconds.
- `ReplicaSet`, `ReplicationController` — revision history limit.
- `Job` — completions, parallelism, backoff limit.
- `CronJob` — schedule, concurrency policy, suspend, and the job template's completions/parallelism.
- `Node` — schedulable, and every taint as `key=value:Effect` (or *None*).
- Argo CD `Application` — sync policy (*Auto-sync* or *Manual*) and the current `operationState`
  phase/message.
- Flux kinds — suspend, interval, prune (when declared) and target namespace.
- Every kind additionally gets its selector when `spec.selector.matchLabels` exists.

**ReplicaSets tab.** The Deployment's ReplicaSets selected by its own `matchLabels`, each showing
revision, name, `desired · current · ready`, the first container image and age. The row whose
revision equals the Deployment's live `deployment.kubernetes.io/revision` annotation is tinted and
chipped *Current* — so the highlight follows the real rollout, not whichever ReplicaSet is newest.
Tapping a row opens that ReplicaSet.

**Jobs tab.** Each Job the CronJob owns: name, a chip (*Complete* / *Running* / its age), and
active/succeeded/failed counts. Tapping opens the Job.

**Actions.** Refresh reloads the object and the data of the tab that is open
(`load(reloadTab = tab)`). Overflow menu, conditioned on kind and the resource's supported verbs:

- *Logs* for a Pod (`resource.supports("get")`), and for a workload in `WORKLOAD_LOG_KINDS` the
  menu offers *Logs* only (merged; shell and port-forward stay pod-only). The route carries
  `kind = <kind>` for a workload so the logs screen enters merged mode.
- *Shell* and *Port-forward* for a Pod.
- *Scale* (`SCALABLE`, `update`; the shared `ScaleDialog`, pre-filled with the current count,
  zero included); *Rollout restart* (`RESTARTABLE`, `patch`; asks first through
  `ConfirmActionDialog`); *Rollout undo* for a Deployment (a revision picker of ReplicaSet history
  plus "the revision before the current one"; the picker and the ReplicaSets tab are filled by the
  same request, `loadReplicaSets`).
- *Reconcile* / *Suspend* / *Resume* (Flux groups `kustomize.toolkit.fluxcd.io`,
  `helm.toolkit.fluxcd.io`, `source.toolkit.fluxcd.io`).
- *Refresh*, *Hard refresh*, *Sync* (a dialog with optional revision, prune and dry run) and
  *Terminate* (asks first) for an Argo CD `Application`.
- *Cordon* / *Uncordon* and *Drain* for a Node (see below).
- *Delete* (typing the name for Secret, PVC, PV or Namespace); the screen then closes.

Each action reports its result in a snackbar.

The YAML tab offers *Edit*, *Copy* and *Share*, and while editing *Apply* (a PUT to the same name
after a confirmation — a document that renames or re-kinds the object is refused with a mismatch
warning), *Cancel* (drops the edits and fetches the object again) and *Refresh* (the same fetch,
from the editor). The pane uses `imePadding()`, so the editor ends above the keyboard.

**Node operations.**

- *Cordon*/*Uncordon* — the label follows the live spec, so it states what the tap will do. It
  merge-patches `spec.unschedulable` (`GitOps.setNodeSchedulable`); the Summary health then reads
  *Ready,SchedulingDisabled*.
- *Drain* — a destructive menu action opens a dialog offering *Also evict DaemonSet pods*. It lists
  the node's pods and uses the `policy/v1` Eviction subresource, so PodDisruptionBudgets are
  honoured: a protected pod can refuse eviction and the API server's message is surfaced. The code
  skips DaemonSet-owned pods unless the option is enabled, and skips Node-owned mirror pods. Drain
  does **not** cordon the node; completion reports the number of pods evicted.

## 6. Logs — `logs/{namespace}/{pod}?container={container}&kind={kind}`

**Shows.** The log tail as a scrollable list, colour-coded by `logSeverity`: a JSON `"level"`,
`"severity"` or `"lvl"` field decides when the line has one, otherwise lines containing
`ERROR`/`FATAL`/`panic`/`Exception` are severity 2 and `WARN`/`WARNING` severity 1. In a merged
view the `pod | ` tag is left out of that test. Title shows the target name and a subtitle with
namespace, container (hidden when lines are tagged), the time range when one is set, any merge-cap
note, streaming state and *Auto-scroll paused* when the reader has scrolled back. The last 5,000
lines are kept in memory (`MAX_LINES`, the largest tail option). Lines are classified and gathered
into batches off the main thread, about every 100 ms (`StreamBatching.kt`), and rows are keyed by
`LogLine.id`. A *Jump to latest* button appears when auto-scroll is paused; a stream that fails
after producing output keeps its lines on screen, with a banner over them that offers *Retry*.

**Single pod vs workload.** When `kind` is one of `WORKLOAD_LOG_KINDS` = {`Deployment`,
`StatefulSet`, `DaemonSet`, `ReplicaSet`, `ReplicationController`, `Job`, `CronJob`}, the screen
enters merged mode:

- The workload's pods are resolved with the shared `WorkloadPods.kt` resolver (selector first,
  `ownerReferences` fallback, one level through ReplicaSets/Jobs) and shown as a horizontally
  scrollable chip row: *All pods* plus one chip per pod, each with a tone dot (Running+ready = OK,
  Running = WARN, otherwise BAD).
- With *All pods* selected, `Logs.streamMerged` follows up to `MAX_MERGED_PODS = 20` pods at once
  and prefixes every line with `pod | `; a note above the list reports *Showing X of Y pods* when
  the cap truncates. Selecting a single pod streams just that pod, untagged.
- The options sheet states that a merged view always reads every container of each pod, so the
  container picker is hidden rather than silently dropping containers.
- A workload that currently owns no pods shows an explicit empty state instead of a silent stream.

**Actions.** The app bar has a search toggle and the *Stream options* button. Search opens a bar
with a text filter and a level filter (*All*, *Warnings+*, *Errors*) over the lines already
received; it never restarts the stream. The *Stream options* sheet has *Stop*/*Start*, *Refresh*,
*Clear*, *Copy* and *Share* (the whole transcript), *Wrap lines*, *Timestamps*, tail size (`100`,
`500`, `1000`, `5000`), a time range (*All*, `5m`, `15m`, `1h`, `6h`, `24h`, sent as
`sinceSeconds`), container (only when the target has more than one), *Follow* and *Previous
container*. Refresh, and every option that changes the request, restarts the stream and starts the
transcript over. Leaving the screen stops the stream. When the screen has been out of view for 3 s
(`LifecycleStartEffect` → `onScreenHidden`) the stream is closed, and it is reopened with a fresh
tail when the screen is shown again; a rotation is shorter than that and keeps the stream. Options
are remembered in the view model's `SavedStateHandle`, so they survive rotation.

## 7. Terminal — `terminal/{namespace}/{pod}?container={container}`

**Shows.** A monospaced scrollback of 2000 lines, with the shell banner (`$ <command>`) and a status
line (`Opening shell…`, connected, *Session closed*, error). The scrollback is built on
`Dispatchers.Default` and published at most every 50 ms. After a session ends, its output stays on
screen with a banner below it that offers *Reconnect*; a failure reported after output is added
as a last line. When a session ends with no output the screen instead explains that
distroless/scratch images ship no shell at the requested path and shows the API server's message,
and when no session was accepted at all it shows the error with a retry. A shell that exits
normally reads *Session closed*, not an error.

**Actions.** Control bar with the command field (`Send`) and Ctrl-C, Escape and Tab buttons, enabled
while the session is open. *Terminal options* sheet: shell (`/bin/sh`, `/bin/bash`, `/bin/ash`),
container (when more than one), and an *Allocate TTY* switch. Reconnect (app bar). Changing
container, shell or TTY reconnects immediately; showing the screen again (a rotation) does not.
Terminal resize is forwarded to the server once the size has settled.

**Limits.** The session is a transcript, not a screen. `TerminalScrollback` applies carriage return,
backspace, tabs, erasing, moving within the line and `clear`, and drops colours, titles and every
other control sequence. Programs that draw a full screen (`vim`, `top`) do not come out right.

## 8. Port forward — `forward/{namespace}/{pod}`

**Shows.** Active forwards as cards (local `127.0.0.1:<port>` → `pod:<remotePort>`, container,
protocol, up/down byte counters polled once per second, and any per-connection failure message), and
below them the pod's declared container ports with a *Forward* button each. If the pod declares no
ports it says so and points at the custom port action. A copy button copies `127.0.0.1:<localPort>`.

**Actions.** *Forward* on any declared port; *Custom remote port* dialog for an undeclared port;
*Stop* per forward. Every forward is bound to a loopback listener before the tunnel opens, so the
local port is shown immediately. All forwards are stopped when the screen is left. Starting the same
remote port twice is refused with a message.

## 9. GitOps — `gitops?tab={tab}` (default `helm`)

Each dashboard has an app bar titled *GitOps* and, below it, the shared `TabStrip` with the three
tabs, which stays above the connection gate too. `GitOpsTab.fromSlug` maps `helm`, `flux`, `argo`
and falls back to Helm for a missing or unknown slug. The Flux and Argo CD dashboards read their
kinds together through `listAcrossNamespaces` (`flux/DashboardLists.kt`): one cluster-wide page of
500 per kind and, only when that is refused with 401 or 403, the visible namespaces one by one,
with at most eight requests in flight per load; a partial result is flagged in its section.

### Helm tab — `helm/HelmScreen.kt`

**Shows.** One card per release, a `HelmReleaseSummary` of its newest revision: name, namespace,
chart and version, status, app version, revision and description, plus a scope strip of chips for
the namespaces searched (*All namespaces* when none is selected). The scope starts on the
profile's namespace when it has one. `HelmOps.listAll` first asks for a metadata-only list of the
`owner=helm` secrets and reads the newest `version` per `name` from their labels, then downloads
and decodes only those secrets, eight requests at a time; when the server does not answer that way
it reads the whole secret list in pages of 50. Tiller config maps (`OWNER=TILLER`) are listed as
well, but `decodeConfigMap` keeps one only if its payload decodes to JSON; its own comment says
Helm 2 stores protobuf, for which there is no decoder here, so Helm 2 releases are not expected to
appear. The empty state explains that release secrets (`owner=helm`) and Tiller config maps were
searched and offers *Refresh*; a search that matches nothing says so and offers *Clear*; a refresh
that fails over existing rows shows a banner with *Retry*.

**Actions.** Search (name, chart, namespace, app version), a multi-select namespace scope sheet
(Helm's own `ScopeSheet`, opened from the app bar or the scope strip), refresh (app bar and pull),
and tap a release → `Routes.helmRelease(namespace, name)`.

### Flux tab — `flux/FluxScreen.kt`

**Shows.** Summary tiles with a ready count, then sections for Kustomizations, HelmReleases and
Sources (GitRepository, OCIRepository, HelmRepository, Bucket), each row showing health, name,
namespace, revision, URL/source ref, interval and a *Suspended* marker. When none of the six Flux
CRDs resolve, a panel names the CRDs that were probed.

**Actions.** Refresh; per row, the three dots open a sheet with *Reconcile*, *Also reconcile the
source* (Kustomization and HelmRelease rows only) and *Suspend*/*Resume*, each answered with a
snackbar; tap a row → object detail.

### Argo CD tab — `argo/ArgoScreen.kt`

**Shows.** Applications and ApplicationSets, each row with health × sync, target revision,
destination and last operation, and an *Auto-sync* marker. A panel names
`applications.argoproj.io` and `applicationsets.argoproj.io` when Argo CD is absent.

**Actions.** Refresh; per row, the three dots open a sheet with *Refresh*, *Hard refresh*, *Sync*
(`ArgoSyncDialog` with optional revision, *Prune resources no longer in Git*, *Dry run*) and
*Terminate* (after `ArgoTerminateDialog` confirms), each answered with a snackbar; tap an
Application row → object detail. An ApplicationSet row is not tappable.

## 10. Helm release detail — `helm/{namespace}/{name}`

**Shows.** The app bar gives the release name over its namespace, chart and revision. Without a
session the connection gate comes first, and the release loads once a session is ready. One
request reads every stored revision (`HelmOps.history`: the `owner=helm,name=<name>` secrets, and
Tiller config maps only when there are none) and the newest is shown. Below the bar is the release
header (health chip, app version, last-deployed time, description), then tabs:

- **Overview** — a card with chart, version, app version, revision, namespace, updated, source and
  the storage object's name; *Overrides*, the keys the user set, each beside the chart's default;
  then *User values* and *Chart values* as YAML. Each of the three has a copy button.
- **Notes** — the release's stored notes.
- **Manifest** — two chips switch between *Resources*, a searchable list of the objects in the
  manifest (name; kind, namespace, apiVersion), and *YAML*, the manifest text.
- **History** — every stored revision, newest first. Tapping one shows that revision on Overview
  (`selectRevision`); the history is already decoded, so nothing is downloaded.

The manifest and the two value documents are drawn one lazily composed line per row with a shared
horizontal scroll. A line longer than 2,000 characters is cut with `…` on screen; copy and share
keep the full text.

**Actions.** Overflow menu: *Copy YAML* and *Share* (the shown revision's manifest), and
*Uninstall*, with an option to *Also delete the Kubernetes resources created by this release* — the
dialog states that Helm hooks are not re-run and that deletion follows the newest revision's
manifest. A clean uninstall sends a snackbar and returns to the Helm list, which is read again; one
that left problems lists them in a dialog first, and closing it returns the same way.

## 11. Events — `events`

**Shows.** The cluster event feed, newest first (`lastTimestamp`, else `eventTime`, else
`creationTimestamp`), each event an `EventCard` with reason, a type chip, the involved kind,
namespace and name, the message, the count when above one, age and source. Grouped by involved
object (most eventful objects first) by default. The top bar (`DetailTopBar`, no back arrow) shows
the number of events as its second line. The scope and the *Warnings* filter are applied by the
API server: the scope is the request's namespace and *Warnings* adds
`fieldSelector=type=Warning`. Pages of 500 are followed until the list ends or 2,000 events were
read (`EventsViewModel.MAX_EVENTS`), then sorted; when the cap is reached a banner says that only
the first 2,000 are shown and that the cluster does not send the newest first. A refresh that
fails keeps the last result under a banner with *Retry*.

**Actions.** A `NamespaceChip` opening the shared `NamespaceSheet` (*All namespaces* plus the
cluster's namespace list, or the namespaces seen in the last cluster-wide feed when that list is
empty), an *All* / *Warnings* chip pair, a *Group by object* chip switching between grouped and
chronological, pull-to-refresh, and *Copy* (one line per loaded event) and refresh in the app bar.

## 12. Settings — `settings`

**Shows.** Cluster information for the active cluster (name, server, namespace, auth kind or cloud
provider, context, source, TLS verification state, and the TLS server name and proxy when set), a
*Skip TLS verification* switch, a warning card when the profile's kubeconfig used an `exec`
credential plugin KubeDeck cannot stand in for (naming the command) or an `auth-provider`, or when
a managed cluster still needs its provider credential, diagnostics (`<n> API groups · <n> resource
kinds`, `<n> namespaces visible`), and an *App* card with the version, the update check and a note
that credentials are AES-GCM encrypted with an Android Keystore key and never leave the device
except as `Authorization` headers, and that a cloud provider credential is sent only to that
provider. "The active cluster" is the stored copy of the connected cluster, else the one last made
active, else the first stored; while it is connecting, or failed with no session, a status card
stands in for the cluster block. A card with the last crash report (`CrashLog`), with *Copy
report* and *Dismiss*, is shown first when there is one.

**Actions.** *Reload discovery* (forced re-fetch and rebuild of the client; enabled with a
session), *Remove cluster* (with confirm; removes stored credentials and cached discovery for this
cluster, and disconnects if it is active), and the TLS switch, which saves the profile and
rebuilds the connection because the trust manager changed, reconnecting a live session. All three
act on the cluster shown. *Check* in the App card asks GitHub Releases for a newer build
(`UpdateManager`); a found release can be downloaded, verified and handed to the installer.
