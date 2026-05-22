#!/bin/bash

if [ "$#" -lt 2 ]; then
    echo "Usage: $0 time-seconds output-file-stemname"
    exit 1
fi

RECORD_DURATION=$1
TIMESTAMP=$(date +%Y%m%d_%H%M%S)
PERF_OUTPUT=$2_$TIMESTAMP

# --- Configuration ---
# Path to your sidecar jar or execution command
SIDECAR_CMD="java -XX:+PreserveFramePointer -jar VCAPI-Sidecar-0.1.0.jar"

# --- 1. Launch the Sidecar ---
echo "[1/5] Launching sidecar..."
# Run in background, redirecting output to a log file
$SIDECAR_CMD > sidecar_output.log 2>&1 &
SIDECAR_PID=$!

# Quick check if it actually started
if ! ps -p $SIDECAR_PID > /dev/null; then
    echo "Error: Sidecar failed to start. Check sidecar_output.log"
    exit 1
fi

echo "Sidecar started with PID: $SIDECAR_PID"

# --- 2. Launch Perf ---
echo "[2/5] Attaching perf for ${RECORD_DURATION}s..."

# -g: call graph, -F 99: frequency, -p: PID
# We use sudo because perf requires kernel-level access
sudo perf record -g -e sched:sched_switch,sched:sched_wakeup,sched:sched_process_exit,cpu-cycles -p $SIDECAR_PID -o $PERF_OUTPUT.data -- sleep $RECORD_DURATION
sudo chown ${USER}:${USER} $PERF_OUTPUT.data

# --- 3. Wrap Up ---
echo "[3/5] Recording complete."
echo "Raw data saved to: $PERF_OUTPUT.data"

# --- 4. Generate visualizations
echo "[4/5] Generate visualizations."
perf timechart -i $PERF_OUTPUT.data -o $PERF_OUTPUT.timeline.svg
echo "Timeline SVG: $PERF_OUTPUT.timeline.svg"

perf script -i $PERF_OUTPUT.data > $PERF_OUTPUT.perf
stackcollapse-perf.pl $PERF_OUTPUT.perf > $PERF_OUTPUT.folded
flamegraph.pl $PERF_OUTPUT.folded > $PERF_OUTPUT.flame.svg
echo "Flame call SVG: $PERF_OUTPUT.flame.svg"

# Optional: Keep the sidecar running or kill it
echo "[5/5] Sidecar cleanup."
read -p "Would you like to stop the sidecar now? (y/n) " -n 1 -r
echo
if [[ $REPLY =~ ^[Yy]$ ]]; then
    kill $SIDECAR_PID
    echo "Sidecar stopped."
fi

zip $PERF_OUTPUT.zip $PERF_OUTPUT.{data,timeline.svg,perf,folded,flame.svg}
rm $PERF_OUTPUT.{data,timeline.svg,perf,folded,flame.svg}

