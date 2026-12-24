"""Collect gfxinfo buffer timings in a separate diagnostic pass on a test AVD."""
import csv
import io
import shutil
import subprocess
import sys
import time
from pathlib import Path

def capture(serial, dest, passes):
    adb = [shutil.which('adb') or 'adb', '-s', serial]
    if not serial.startswith('emulator-'):
        raise SystemExit("Only run on an isolated emulator.")
    dest.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(adb + ['shell', 'dumpsys', 'gfxinfo', 'com.alky.aide', 'reset'],
                   stdout=subprocess.DEVNULL, check=True)
    fields = ['IntendedVsync', 'Vsync', 'FrameStartTime', 'HandleInputStart', 'SyncQueued',
              'SyncStart', 'IssueDrawCommandsStart', 'SwapBuffers', 'SwapBuffersCompleted',
              'DequeueBufferDuration', 'QueueBufferDuration', 'GpuCompleted',
              'FrameCompleted', 'CommandSubmissionCompleted']
    data = {}
    with dest.with_suffix('.log').open('wb') as log:
        cmd = adb + ['shell', 'am', 'instrument', '-w', '--user', '0',
                     '-e', 'frameProbe', 'yes', '-e', 'passes', str(passes),
                     '-e', 'scenes', 'app', '-e', 'class', 'com.alky.aide.UiFrameBenchmark',
                     'com.alky.aide.test/androidx.test.runner.AndroidJUnitRunner']
        with subprocess.Popen(cmd, stdout=log) as proc:
            while proc.poll() is None:
                time.sleep(1.25)
                dump = subprocess.check_output(adb + ['shell', 'dumpsys', 'gfxinfo',
                                                      'com.alky.aide', 'framestats'])
                header = None
                for row in csv.reader(io.StringIO(dump.decode(errors='ignore'))):
                    if row and row[0] == 'Flags':
                        header = row
                    elif header and row and row[0].isdigit() and len(row) >= len(header):
                        frame = dict(zip(header, row))
                        if not all(key in frame for key in fields):
                            continue
                        if int(frame['FrameCompleted']) > 0 and int(frame['IntendedVsync']) > 0:
                            data[int(frame['IntendedVsync'])] = [frame[k] for k in fields]
    if 'OK (1 test)' not in dest.with_suffix('.log').read_text(encoding='utf8') or not data:
        raise SystemExit("Missing test results or gfxinfo fields.")
    with dest.with_suffix('.csv').open('w', newline='') as fp:
        writer = csv.writer(fp)
        writer.writerow(fields)
        writer.writerows(data[k] for k in sorted(data))
    print(len(data), "frames collected (including warmup and idle periods)")


if __name__ == '__main__':
    if len(sys.argv) not in (3, 4):
        sys.exit("Usage: python tools/ui-buffer-probe.py emulator-5582 dest [passes]")
    capture(sys.argv[1], Path(sys.argv[2]), int(sys.argv[3]) if len(sys.argv) == 4 else 2)
