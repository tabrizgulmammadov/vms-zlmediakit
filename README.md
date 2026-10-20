# VMS — ZLMediaKit Edition

Production-shaped Video Management System: Java 21 / Spring Boot 3 control plane,
ZLMediaKit media plane, PostgreSQL (partitioned), Kafka KRaft, MinIO, Redis, Kubernetes.

## Architecture

```
Camera (RTSP H.264)
   │  pull: ZLM addStreamProxy, RTSP/TCP, auto-reconnect
   ▼
zlm-origin-N  (StatefulSet, camera→pod via consistent hash ring)
   │
   ├── WebRTC (DTLS/SRTP, port 8000)
   │     Browser → POST /api/play/webrtc/{id}  ← vms-backend (WHEP proxy)
   │               backend generates play token → ZLM API → on_play hook validates → SDP answer
   │
   ├── HTTP-fMP4 → zlm-edge → grid view  (2–3 s latency)
   │
   └── MP4 DVR  (600 s chunks, /recordings volume)
          │  on_record_mp4 hook
          ▼
       vms-backend ──Kafka chunk-recorded──► uploader sidecar (in same pod)
                                                │  MinIO upload, delete local file
                                                ▼
                         Kafka chunk-stored ──► metadata writer ──► PostgreSQL
```

### Why ZLMediaKit

ZLMediaKit removes two pain points from the prior SRS design:

1. **API-driven ingest** (`addStreamProxy` / `delStreamProxy`) — no config-file reload, no stateless-origin workaround.
2. **Multi-threaded** (one poller per core) — one origin pod saturates the node; far more cameras and WebRTC viewers per pod than SRS's single-threaded ~300 RTC cap.

### Control plane

`StreamScheduler` is a declarative reconcile loop (runs every 10 s):

- **NodeRegistry** — origins self-register via `on_server_started`, heartbeat via `on_server_keepalive`; stale after 30 s → cameras reassigned.
- **ConsistentHashRing** (160 vnodes/node) — pod join/leave moves only ~1/N cameras.
- **Backpressure** — max 200 (re)assignments per cycle; a dead node's cameras fail over gradually.
- **ShedLock** (Redis) — prevents concurrent reconcile across ≥2 backend replicas.

### JWT token flow

```
Two token types, both HS256 (JWT_SECRET ≥ 64 chars):

API token  (issued by your auth service / pre-issued for dev):
  sub=userId  role=ADMIN|OPERATOR|VIEWER  type=api  exp=long-lived
  → presented as Authorization: Bearer <token> on every API call

Play token  (issued by backend at POST /api/play/webrtc/{cameraId}):
  sub=userId  type=play  cameraId=N  exp=5 min
  → embedded in ZLM API call (?token=…)
  → ZLM fires on_play hook ONCE at session start → backend validates token + cameraId match
  → after the DTLS/SRTP tunnel is up, RTP flows with no further token checks
  → the 5-min TTL only prevents a stolen token from opening a NEW session later
```

## Repo layout

```
backend/                 Spring Boot app
  src/main/java/com/vms/
    api/                 REST controllers (cameras, playback, archive, ZLM hooks)
    config/              SecurityConfig (JWT + CORS), VmsProperties, HttpConfig, …
    domain/              Camera, MediaNode, RecordingChunk JPA entities
    kafka/               Kafka producers/consumers (chunk pipeline)
    media/               ZlmClient (ZLMediaKit HTTP API)
    repo/                Spring Data repositories
    scheduler/           StreamScheduler (ShedLock), NodeRegistry, ConsistentHashRing
    security/            JwtService, JwtAuthFilter
    service/             PartitionMaintenance, UploaderSidecar

zlm/
  config.ini             ZLM origin config template — env vars override per pod
                         (externIP, mediaServerId, hook URLs, secret)

k8s/
  00-namespace.yaml      Namespace vms + ResourceQuota
  10-postgres.yaml       PostgreSQL 16 StatefulSet + headless service
  11-kafka.yaml          3-broker Kafka KRaft StatefulSet (publishNotReadyAddresses=true)
  12-minio.yaml          MinIO StatefulSet
  13-redis.yaml          Redis (ShedLock backend)
  20-zlm-origin.yaml     ZLM origin StatefulSet + uploader sidecar
  21-zlm-edge.yaml       ZLM edge Deployment + HPA
  30-backend.yaml        vms-backend Deployment (2 replicas)
  40-pdb.yaml            PodDisruptionBudgets
  50-network-policies.yaml  Default-deny namespace with explicit allow rules
  60-kafka-topics.yaml   KafkaTopic resources (or Job to create them)
  70-ingress.yaml        Ingress (NGINX)

scripts/
  create-secrets.sh      Reads .env.local, creates vms-secrets + vms-uploader-secrets

web/
  player.html            WebRTC WHEP player (calls backend proxy, no ZLM secret in browser)

gstreamer-worker/        Fallback RTSP→RTMP pusher for cameras ZLM cannot pull directly
```

## Local dev (Mac + kind)

### Prerequisites

- Docker Desktop, `kind`, `kubectl`, `mvn`, Java 21
- `ffmpeg` (for test stream)

### 1 — Secrets

Copy the example and fill in values (never commit `.env.local`):

```bash
cp .env.example .env.local   # edit with real values
```

`.env.local` must define:

```
POSTGRES_PASSWORD=<random>
MINIO_ACCESS_KEY=<random 20 chars>
MINIO_SECRET_KEY=<random 40 chars>
ZLM_SECRET=<random 40 chars>
JWT_SECRET=<random ≥64 chars>   # openssl rand -base64 64
```

### 2 — Create cluster and deploy

```bash
kind create cluster --name kuar-cluster
make k8s-apply      # creates secrets, loads image into kind, kubectl apply -f k8s/
kubectl -n vms get pods -w
```

All pods should reach `Running` in ~2 min. Kafka KRaft bootstrap takes the longest
because the headless service has `publishNotReadyAddresses: true` to allow DNS before
any broker is Ready.

### 3 — Port-forward (kind doesn't expose NodePorts to the Mac host)

Run these in separate terminals:

```bash
make k8s-pf        # backend → localhost:30080
make k8s-pf-zlm    # ZLM HTTP API → localhost:9080
# WebRTC media port (TCP/UDP):
kubectl -n vms port-forward pod/zlm-origin-0 8000:8000
```

### 4 — Add a camera and verify

```bash
# Generate an API token (HS256, sub=dev, role=ADMIN, no expiry for local dev)
# Or use your auth service; the token is validated by JwtAuthFilter.

curl -X POST http://localhost:30080/api/cameras \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <your-api-jwt>' \
  -d '{
    "name": "front door",
    "rtspUrl": "rtsp://user:pass@192.168.1.50:554/stream1",
    "rtspSubstreamUrl": "rtsp://user:pass@192.168.1.50:554/stream2"
  }'

# Within 10 s the scheduler assigns it:
curl -H 'Authorization: Bearer <your-api-jwt>' http://localhost:30080/api/cameras
```

### 5 — Test stream (no real camera)

```bash
# Push a test pattern as cam1 (stream name must start with "cam" — on_publish enforces this)
ffmpeg -re \
  -f lavfi -i "testsrc2=size=1280x720:rate=25" \
  -f lavfi -i "sine=f=1000" \
  -c:v libx264 -preset ultrafast -tune zerolatency -g 50 \
  -c:a aac -f flv \
  rtmp://localhost:1935/live/cam1
```

### 6 — Live view (WebRTC player)

Open `web/player.html` in a browser (or serve it: `python3 -m http.server 5500 --directory web`).

| Field | Value |
|---|---|
| Backend URL | `http://localhost:30080` |
| Camera ID | `1` (or the ID returned by the cameras API) |
| Profile | `main` |
| API token | your long-lived API JWT |

Click **▶ Play WebRTC**. Expect `connection: connected` within ~2 s.

**Flow under the hood:**
1. Browser creates SDP offer, waits for ICE gathering
2. `POST /api/play/webrtc/{cameraId}` with `Authorization: Bearer <api-jwt>`
3. Backend validates JWT → looks up camera's ZLM node → generates a 5-min play token → calls `POST /index/api/webrtc?token=<play-token>` on ZLM
4. ZLM fires `on_play` hook **once** → backend validates play token + cameraId match → allows
5. ZLM returns SDP answer → browser sets remote description → DTLS/SRTP on port 8000 → RTP flows indefinitely
6. The 5-min token expiry only prevents replay: a stolen token cannot open a *new* session after it expires, but the live stream that already connected is unaffected

### 7 — Archive

```bash
# After ~10 min of streaming:
curl -H 'Authorization: Bearer <your-api-jwt>' \
  "http://localhost:30080/api/archive/1?from=2026-06-15T00:00:00Z&to=2026-06-16T00:00:00Z"
# Returns chunks with presigned MinIO URLs — video bytes never transit the backend.
```

### Tear down

```bash
kind delete cluster --name kuar-cluster
```

## Makefile reference

| Target | What it does |
|---|---|
| `make k8s-secrets` | run `scripts/create-secrets.sh` |
| `make k8s-load` | `kind load docker-image vms-backend:1.0.0 --name kuar-cluster` |
| `make k8s-apply` | secrets + load + `kubectl apply -f k8s/` |
| `make k8s-pf` | port-forward backend → `localhost:30080` |
| `make k8s-pf-zlm` | port-forward ZLM origin headless → `localhost:9080` |

## Environment variables (K8s secrets)

`vms-secrets` (mounted by backend + ZLM origin pods):

| Variable | Notes |
|---|---|
| `JWT_SECRET` | HS256 key ≥64 chars |
| `ZLM_SECRET` | ZLM API secret, substituted into `config.ini` at pod start |
| `POSTGRES_PASSWORD` | |
| `MINIO_ACCESS_KEY` | |
| `MINIO_SECRET_KEY` | |

`vms-uploader-secrets` (mounted only by the uploader sidecar):

| Variable | Notes |
|---|---|
| `POSTGRES_PASSWORD` | |
| `MINIO_ACCESS_KEY` | |
| `MINIO_SECRET_KEY` | |

`CORS_ALLOWED_ORIGINS` env var on the backend (default `*` — set to exact frontend URL in production).

## Network policies

The `vms` namespace is default-deny. Explicit allow rules:

| Policy | Allowed traffic |
|---|---|
| `allow-backend` | ingress from ingress-nginx + ZLM hooks; egress to postgres/kafka/minio/redis/zlm-origin |
| `allow-postgres` | ingress from vms-backend + zlm-origin (uploader) |
| `allow-kafka` | ingress from vms-backend + zlm-origin; inter-broker on 9093 |
| `allow-minio` | ingress from vms-backend + zlm-origin |
| `allow-redis` | ingress from vms-backend + zlm-origin (ShedLock) |
| `allow-zlm-origin` | ingress: API from backend, pull from edge, RTSP/WebRTC from external; egress: hooks to backend, kafka/minio/postgres |
| `allow-zlm-edge` | ingress: viewers; egress: pull from origin, hooks to backend |

## Scaling to production

| Local | Production |
|---|---|
| 1 origin replica | `replicas = cameras / cameras-per-pod`; ring moves ~1/N cameras on scale-out, throttled to 200/cycle |
| Port-forward for WebRTC | `hostNetwork` or per-pod UDP LoadBalancer; set `rtc.externIP` = node public IP |
| 1 Kafka KRaft node | Strimzi, 3 brokers RF=3; partition `chunk-recorded` by nodeId, `chunk-stored` by cameraId |
| 1 backend replica | N replicas behind Service; ShedLock already prevents concurrent reconcile |
| 1 Postgres | Patroni / managed PG; daily partitions + BRIN already in schema; detach >90d to archive |
| `CORS_ALLOWED_ORIGINS=*` | Set to exact frontend origin(s) |
| Pre-issued API JWT | Wire up your auth service; `/api/play/token/{cameraId}` issues scoped play tokens |

## Failure modes

| Failure | Recovery |
|---|---|
| Origin pod dies | Keepalives stop → marked dead ≤30 s → ring rebuild → only that pod's cameras reassigned (≤200/cycle). Chunks already closed were uploaded. |
| Camera RTSP flap | ZLM proxy auto-reconnects — no scheduler involvement |
| Kafka unavailable | Hook returns fast (`code:0`); chunk events lost during outage only if produce fails — make hook synchronous for strict delivery |
| Uploader crash mid-upload | Local file retained; Kafka redelivers (consumer group offset); upload retried; PK deduplicates metadata |
| Backend restart | All state in PG + ZLM; first reconcile cycle reconverges |
