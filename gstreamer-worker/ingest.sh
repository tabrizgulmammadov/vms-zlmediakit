#!/usr/bin/env bash
# =============================================================================
# FALLBACK ingest worker. The PRIMARY ingest path is ZLM addStreamProxy
# (native RTSP pull with auto-reconnect, managed by the StreamScheduler).
#
# Use this worker only for cameras whose RTSP implementations ZLM cannot
# handle directly (broken keepalives, weird transports, B-frame-heavy
# encoders that need repackaging). It pulls RTSP and pushes RTMP to the
# camera's owning origin pod — assignment must still come from the scheduler
# so the stream lands on the node the hash ring expects.
#
#   env: RTSP_URL, STREAM_ID (camNN), ORIGIN_HOST (zlm-origin-X.headless...)
# =============================================================================
set -euo pipefail
: "${RTSP_URL:?}" "${STREAM_ID:?}" "${ORIGIN_HOST:?}"

while true; do
  echo "[ingest] $STREAM_ID <- $RTSP_URL -> rtmp://$ORIGIN_HOST/live/$STREAM_ID"
  gst-launch-1.0 -e \
    rtspsrc location="$RTSP_URL" protocols=tcp latency=200 drop-on-latency=true ! \
    rtph264depay ! h264parse config-interval=-1 ! \
    flvmux streamable=true ! \
    rtmpsink location="rtmp://$ORIGIN_HOST:1935/live/$STREAM_ID live=1" \
    || true
  echo "[ingest] pipeline exited; reconnecting in 3s (jittered)"
  sleep $(( 3 + RANDOM % 5 ))   # jitter: avoids reconnect storms when many cameras flap together
done