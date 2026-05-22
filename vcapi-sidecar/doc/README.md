# Sidecar Documentation

## Softphone Performance

Measurements were taken of the Mizuphone softphone performance. These were taken with the trial version of the software, which does not support RTCP.

Various Linux tools were used to generate raw performance data and then analyze and render it. Refer to later sections on how to set this up.

### Executive summary
The Mizutech softphone is event-driven, and spends the vast majority of its time in low-level wait states or running native code. It's important to note that minimal Java code is executed during this time, which is critical for performance.

### Performance Artifacts

The `perf` tool captures all scheduling events that occur with the sidecar process. This data are stored in the `.data` file